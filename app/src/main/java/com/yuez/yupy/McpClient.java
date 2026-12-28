package com.yuez.yupy;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * External HTTP MCP client (streamable HTTP transport, JSON-RPC 2.0).
 *
 * One instance talks to one AiStore.McpServer: initialize
 * (protocolVersion 2025-03-26) + notifications/initialized, then
 * tools/list and tools/call. The Mcp-Session-Id response header is
 * captured and echoed on later requests; an expired session (HTTP
 * 404) triggers one transparent re-initialize and retry. Responses
 * may be plain JSON or SSE (data: lines); both are parsed.
 *
 * Tools are exposed in OpenAI tools format with names prefixed
 * mcp__&lt;serverIdShort&gt;__&lt;toolName&gt; so several servers (and
 * the builtin tools) can share one tool list. Keep the same instance
 * for listTools() then callTool() so sanitised names map back to the
 * server's original tool names.
 */
public final class McpClient {

    private static final String PROTOCOL_VERSION = "2025-03-26";
    private static final String PREFIX = "mcp__";

    private final AiStore.McpServer server;
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final Map<String, String> prefixedToOriginal = new HashMap<>();
    private volatile String sessionId = null;
    // Process-wide tools/list cache with stale-while-revalidate:
    // every send builds a fresh client, and once the 5-minute entry
    // expired the send used to block on initialize + tools/list per
    // enabled server (callTool rebuilt the name map the same way).
    // Now an entry up to TOOLS_STALE_MAX_MS old is served
    // immediately and refreshed on a background thread; only a
    // missing/older entry, or forceRefresh (testConnection), fetches
    // synchronously. A failed background refresh keeps serving the
    // old entry and backs off before retrying. Keyed by
    // id+url+name+auth fingerprint; cached JSON is deep-copied
    // in/out so callers mutating entries cannot poison the cache.
    private static final long TOOLS_CACHE_MS = 5 * 60_000L;
    private static final long TOOLS_STALE_MAX_MS = 30 * 60_000L;
    private static final long REFRESH_FAILURE_BACKOFF_MS = 60_000L;
    private static final Map<String, Object[]> TOOLS_CACHE =
            java.util.Collections.synchronizedMap(new HashMap<>());
    // Keys with a background refresh queued or running (dedup), and
    // keys whose last background refresh failed recently (backoff).
    private static final java.util.Set<String> REFRESH_IN_FLIGHT =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private static final Map<String, Long> REFRESH_RETRY_AFTER =
            java.util.Collections.synchronizedMap(new HashMap<>());
    // Bumped by invalidateToolsCache() so a refresh scheduled before
    // a config change/delete cannot resurrect the cleared entry.
    private static final AtomicLong CACHE_GENERATION = new AtomicLong();
    // Single thread: refreshes for different servers serialise
    // rather than stampeding; the daemon thread starts on first use.
    private static final ExecutorService REFRESH_EXECUTOR =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "mcp-tools-refresh");
                t.setDaemon(true);
                return t;
            });

    private String cacheKey() {
        return cacheKeyOf(server);
    }

    private static String cacheKeyOf(AiStore.McpServer s) {
        if (s == null) return "";
        String auth = s.authHeader == null ? "" : s.authHeader;
        return s.id + "|" + s.url + "|" + s.name
                + "|" + auth.length() + ":" + auth.hashCode();
    }

    // ---------- honest connection status ----------
    // listTools() returning tools is NOT proof of a live connection:
    // the SWR path serves a 5-30min-old entry without contacting the
    // server, and even a fresh hit only proves contact within the
    // last TOOLS_CACHE_MS. Callers must not stamp "已连接" on any
    // non-throwing listTools(); use statusTextFor(server) (or this
    // instance's lastStatus()) instead. The static table is keyed
    // like the tools cache, so a background refresh finishing after
    // the requesting instance was discarded still updates the status
    // the next reader sees; it also writes the original server
    // object's lastStatus (in memory only - persisting it stays the
    // caller's job, as before).
    public enum ToolsSource {
        /** Nothing attempted yet for this server config. */
        NONE,
        /** initialize + tools/list (or a tools/call) just succeeded live. */
        LIVE,
        /** Served from cache < TOOLS_CACHE_MS old; not re-verified now. */
        FRESH_CACHE,
        /** SWR: served a stale entry, background refresh pending/running. */
        STALE_CACHE,
        /** SWR entry still served, but its background refresh failed. */
        STALE_CACHE_REFRESH_FAILED,
        /** A synchronous fetch was attempted and failed. */
        FAILED
    }

    /** Immutable status snapshot; atMs is when the tools were fetched live. */
    public static final class ToolsStatus {
        public final ToolsSource source;
        public final long atMs;

        ToolsStatus(ToolsSource source, long atMs) {
            this.source = source;
            this.atMs = atMs;
        }

        /** UI text; only LIVE may read plain "已连接". */
        public String text() {
            switch (source) {
                case LIVE: return "已连接";
                case FRESH_CACHE: return "已连接（缓存）";
                case STALE_CACHE: return "缓存工具（未验证连接）";
                case STALE_CACHE_REFRESH_FAILED:
                    return "缓存工具（刷新失败）";
                case FAILED: return "连接失败";
                default: return "";
            }
        }
    }

    private static final Map<String, ToolsStatus> STATUS_BY_KEY =
            java.util.Collections.synchronizedMap(new HashMap<>());
    private volatile ToolsStatus lastStatus =
            new ToolsStatus(ToolsSource.NONE, 0L);

    /** Latest status for this server config, across instances/refreshes. */
    public static ToolsStatus statusFor(AiStore.McpServer s) {
        String key = cacheKeyOf(s);
        ToolsStatus st = key.isEmpty() ? null : STATUS_BY_KEY.get(key);
        return st == null ? new ToolsStatus(ToolsSource.NONE, 0L) : st;
    }

    /** Drop-in replacement for stamping "已连接" after listTools(). */
    public static String statusTextFor(AiStore.McpServer s) {
        return statusFor(s).text();
    }

    /** This instance's latest status (listTools/callTool/refresh). */
    public ToolsStatus lastStatus() {
        return lastStatus;
    }

    /**
     * Records a status in the static table + this instance, and
     * mirrors its text onto the server object so existing
     * lastStatus readers show cache vs connected honestly.
     * writeServer=false for the background-refresh snapshot client,
     * whose server is a throwaway copy (scheduleToolsRefresh
     * mirrors onto the original object itself).
     */
    private void recordStatus(String key, ToolsSource source, long atMs,
                              boolean writeServer) {
        ToolsStatus st = new ToolsStatus(source, atMs);
        lastStatus = st;
        if (key != null && !key.isEmpty()) STATUS_BY_KEY.put(key, st);
        if (writeServer && server != null) server.lastStatus = st.text();
    }

    public static void invalidateToolsCache() {
        CACHE_GENERATION.incrementAndGet();
        TOOLS_CACHE.clear();
        REFRESH_RETRY_AFTER.clear();
        // Config changed/deleted: the old config's status must not
        // be read back for the new one. A refresh still in flight
        // is generation-guarded and cannot resurrect either map.
        STATUS_BY_KEY.clear();
        // REFRESH_IN_FLIGHT is left alone: queued/running refreshes
        // remove their own key, and clearing it here would let a
        // duplicate refresh for the same key start alongside them.
        // The generation bump stops them writing back.
    }

    private volatile boolean initialized = false;
    // Live connections so stop-generation can interrupt a blocked
    // MCP read instead of waiting out the read timeout.
    private static final java.util.Set<HttpURLConnection> CURRENT =
            java.util.Collections.synchronizedSet(
                    java.util.Collections.newSetFromMap(
                            new java.util.IdentityHashMap<>()));

    public static void cancelAll() {
        java.util.List<HttpURLConnection> copy;
        synchronized (CURRENT) { copy = new ArrayList<>(CURRENT); }
        for (HttpURLConnection c : copy) {
            try { c.disconnect(); } catch (Exception ignored) { }
        }
    }

    public McpClient(AiStore.McpServer server) {
        this.server = server;
    }

    // ---------- tool name prefixing ----------

    /** Short, tool-name-safe form of the server id used in prefixes. */
    public static String serverShort(String serverId) {
        if (serverId == null) return "srv";
        String clean = serverId.replaceAll("[^A-Za-z0-9]", "");
        if (clean.isEmpty()) return "srv";
        return clean.length() > 8 ? clean.substring(0, 8) : clean;
    }

    public static String prefixToolName(String serverId, String toolName) {
        String safe = toolName == null ? "" : toolName.replaceAll("[^A-Za-z0-9_-]", "_");
        return PREFIX + serverShort(serverId) + "__" + safe;
    }

    /**
     * Splits mcp__&lt;short&gt;__&lt;tool&gt; into {short, tool};
     * returns null when the name is not an MCP-prefixed tool name.
     */
    public static String[] splitToolName(String prefixed) {
        if (prefixed == null || !prefixed.startsWith(PREFIX)) return null;
        String rest = prefixed.substring(PREFIX.length());
        int sep = rest.indexOf("__");
        if (sep <= 0 || sep + 2 >= rest.length()) return null;
        return new String[]{rest.substring(0, sep), rest.substring(sep + 2)};
    }

    // ---------- public API ----------

    /**
     * Initializes the session if needed and returns the server's tools
     * in OpenAI tools format with prefixed names.
     */
    public JSONArray listTools() throws Exception {
        return listTools(false);
    }

    public synchronized JSONArray listTools(boolean forceRefresh)
            throws Exception {
        String key = cacheKey();
        if (!forceRefresh && !key.isEmpty()) {
            Object[] hit = TOOLS_CACHE.get(key);
            if (hit != null) {
                long age = System.currentTimeMillis() - (Long) hit[0];
                if (age >= 0 && age < TOOLS_CACHE_MS) {
                    JSONArray fresh = cachedToolsCopy(hit);
                    if (fresh != null) {
                        // No server contact on this path: cache,
                        // not a fresh "已连接".
                        recordStatus(key, ToolsSource.FRESH_CACHE,
                                (Long) hit[0], true);
                        return fresh;
                    }
                } else if (age <= TOOLS_STALE_MAX_MS) {
                    // Stale (or the clock moved backwards): serve
                    // the old tools now and refresh behind the
                    // send instead of blocking it on initialize +
                    // tools/list. Status stays cache until that
                    // refresh actually succeeds (it then flips the
                    // static table + server.lastStatus to LIVE).
                    JSONArray stale = cachedToolsCopy(hit);
                    if (stale != null) {
                        recordStatus(key, ToolsSource.STALE_CACHE,
                                (Long) hit[0], true);
                        scheduleToolsRefresh(key);
                        return stale;
                    }
                }
                // Older than the stale cap (or unparseable): fall
                // through to a synchronous fetch. The old entry
                // stays until replaced, so callTool can still map
                // names through it if this fetch fails.
            }
        }
        // No usable cache, or forceRefresh (testConnection): fetch
        // synchronously and let failures propagate, so a forced
        // check still proves the live server. fetchTools records
        // LIVE on success; a failure here is a real 连接失败 (the
        // background path records its own cache-flavoured failure
        // in scheduleToolsRefresh instead of coming through here).
        try {
            return fetchTools(key, CACHE_GENERATION.get(), true);
        } catch (Exception e) {
            recordStatus(key, ToolsSource.FAILED,
                    System.currentTimeMillis(), true);
            throw e;
        }
    }

    /** Deep copy of a cache entry; also restores the name map. */
    private JSONArray cachedToolsCopy(Object[] hit) {
        JSONArray copy;
        try {
            copy = new JSONArray((String) hit[1]);
        } catch (Exception e) {
            return null;
        }
        prefixedToOriginal.clear();
        @SuppressWarnings("unchecked")
        Map<String, String> names = (Map<String, String>) hit[2];
        prefixedToOriginal.putAll(names);
        return copy;
    }

    /**
     * Queues one background initialize + tools/list for this server
     * unless one is already queued/running for the same cache key
     * or the last one failed within the backoff window. Runs on a
     * snapshot of the server config in a fresh client instance, so
     * it cannot race the caller's session or name map (the caller
     * may go on to callTool on this instance) and a config edit
     * mid-queue cannot store tools under the wrong key. Failures
     * are swallowed: the stale entry keeps being served.
     */
    private void scheduleToolsRefresh(String key) {
        if (key == null || key.isEmpty() || server == null) return;
        Long retryAfter = REFRESH_RETRY_AFTER.get(key);
        if (retryAfter != null
                && System.currentTimeMillis() < retryAfter) return;
        if (!REFRESH_IN_FLIGHT.add(key)) return;
        final long generation = CACHE_GENERATION.get();
        final AiStore.McpServer snapshot = snapshotServer();
        // The caller's real server object: the refresh runs on a
        // snapshot client, so without this the success would only
        // land on the throwaway copy and the displayed status
        // would stay "缓存工具…" forever.
        final AiStore.McpServer origin = server;
        try {
            REFRESH_EXECUTOR.execute(() -> {
                try {
                    // Config changed / server deleted while queued:
                    // the cache was cleared, do not resurrect it.
                    if (generation != CACHE_GENERATION.get()) return;
                    new McpClient(snapshot).fetchTools(key, generation, false);
                    // Live again: fetchTools already recorded LIVE
                    // in the static table; mirror onto the original
                    // object unless the config changed mid-fetch.
                    if (generation == CACHE_GENERATION.get()
                            && origin != null) {
                        origin.lastStatus = statusTextFor(origin);
                    }
                } catch (Exception ignored) {
                    // Keep serving the stale entry; just do not
                    // hammer a dead server on every send. Status
                    // says cache + refresh failed, never 已连接.
                    REFRESH_RETRY_AFTER.put(key,
                            System.currentTimeMillis()
                                    + REFRESH_FAILURE_BACKOFF_MS);
                    if (generation == CACHE_GENERATION.get()) {
                        Object[] hit = TOOLS_CACHE.get(key);
                        ToolsStatus st = new ToolsStatus(
                                ToolsSource.STALE_CACHE_REFRESH_FAILED,
                                hit == null ? 0L : (Long) hit[0]);
                        STATUS_BY_KEY.put(key, st);
                        if (origin != null) origin.lastStatus = st.text();
                    }
                } finally {
                    REFRESH_IN_FLIGHT.remove(key);
                }
            });
        } catch (RuntimeException e) {
            REFRESH_IN_FLIGHT.remove(key);
        }
    }

    private AiStore.McpServer snapshotServer() {
        AiStore.McpServer copy = new AiStore.McpServer();
        copy.id = server.id;
        copy.name = server.name;
        copy.url = server.url;
        copy.authHeader = server.authHeader;
        copy.enabled = server.enabled;
        return copy;
    }

    /**
     * Synchronous initialize + tools/list; the only path that talks
     * to the server for the tool list. On success it replaces the
     * name map and (unless the cache was invalidated mid-fetch) the
     * cache entry; on failure both keep their previous contents, so
     * a failed refresh never loses the stale tools or mappings.
     * markInFlight claims the dedup slot for the duration so a
     * stale hit on another instance does not queue a duplicate
     * background refresh behind this fetch; the background path
     * passes false because scheduleToolsRefresh already claimed it.
     * A background refresh already running when a forced fetch
     * starts is not cancelled: both fetch and the later write wins.
     */
    private synchronized JSONArray fetchTools(String key, long generation,
                                              boolean markInFlight)
            throws Exception {
        boolean claimed = markInFlight && key != null && !key.isEmpty()
                && REFRESH_IN_FLIGHT.add(key);
        try {
            ensureInitialized();
            JSONArray tools = new JSONArray();
            Map<String, String> names = new HashMap<>();
            java.util.Set<String> seenCursors = new java.util.HashSet<>();
            java.util.Set<String> seenNames = new java.util.HashSet<>();
            String cursor = null;
            for (int page = 0; page < 10; page++) {
                JSONObject params = new JSONObject();
                if (cursor != null && !cursor.isEmpty()) params.put("cursor", cursor);
                JSONObject result = rpc("tools/list", params);
                JSONArray listed = result == null ? null : result.optJSONArray("tools");
                if (listed != null) {
                    for (int i = 0; i < listed.length()
                            && tools.length() < 500; i++) {
                        // vc386: cap total tools across pages.
                        JSONObject tool = listed.optJSONObject(i);
                        if (tool == null) continue;
                        String original = tool.optString("name", "");
                        if (original.isEmpty()) continue;
                        String prefixed = prefixToolName(
                                server == null ? "" : server.id, original);
                        if (!seenNames.add(prefixed)) continue;
                        names.put(prefixed, original);
                        JSONObject fn = new JSONObject();
                        fn.put("name", prefixed);
                        String description = tool.optString("description", "");
                        if (description.isEmpty()) description = original;
                        if (server != null && server.name != null && !server.name.isEmpty()) {
                            description = "[" + server.name + "] " + description;
                        }
                        fn.put("description", description);
                        JSONObject schema = tool.optJSONObject("inputSchema");
                        if (schema == null) {
                            schema = new JSONObject();
                            schema.put("type", "object");
                            schema.put("properties", new JSONObject());
                        }
                        fn.put("parameters", schema);
                        JSONObject entry = new JSONObject();
                        entry.put("type", "function");
                        entry.put("function", fn);
                        tools.put(entry);
                    }
                }
                cursor = result == null ? "" : result.optString("nextCursor", "");
                if (cursor.isEmpty() || !seenCursors.add(cursor)) break;
            }
            prefixedToOriginal.clear();
            prefixedToOriginal.putAll(names);
            long fetchedAt = System.currentTimeMillis();
            boolean generationCurrent =
                    generation == CACHE_GENERATION.get();
            if (key != null && !key.isEmpty() && generationCurrent) {
                TOOLS_CACHE.put(key, new Object[]{
                        fetchedAt, tools.toString(),
                        new HashMap<>(names)});
                REFRESH_RETRY_AFTER.remove(key);
            }
            // The one path that proves a live connection for the
            // tool list. A stale generation records only on this
            // instance (key=null), never resurrecting the cleared
            // static status; the background snapshot client passes
            // markInFlight=false and scheduleToolsRefresh mirrors
            // the text onto the original server object.
            recordStatus(generationCurrent ? key : null,
                    ToolsSource.LIVE, fetchedAt, markInFlight);
            return tools;
        } finally {
            if (claimed) REFRESH_IN_FLIGHT.remove(key);
        }
    }

    /**
     * Calls a tool by its prefixed (or original) name and returns the
     * concatenated text content. Throws with the server's message
     * when the tool reports isError.
     */
    public synchronized String callTool(String toolName, JSONObject args) throws Exception {
        ensureInitialized();
        String original = prefixedToOriginal.get(toolName);
        if (original == null && splitToolName(toolName) != null) {
            // Fresh instance (execution path): rebuild the
            // prefixed->original map so cleaned names resolve
            // back to the server's real tool name. The cache entry
            // is used however old it is - a name mapping does not
            // need a blocking re-list - and a stale entry also
            // queues a background refresh for the next send. Only
            // when the cache cannot map the name (no entry, or the
            // tool appeared after it) fall back to listTools(),
            // which itself serves stale / fetches synchronously
            // when there is no usable entry.
            String key = cacheKey();
            Object[] hit = key.isEmpty() ? null : TOOLS_CACHE.get(key);
            if (prefixedToOriginal.isEmpty() && hit != null
                    && cachedToolsCopy(hit) != null) {
                long age = System.currentTimeMillis() - (Long) hit[0];
                if (age < 0 || age >= TOOLS_CACHE_MS) {
                    scheduleToolsRefresh(key);
                }
                original = prefixedToOriginal.get(toolName);
            }
            if (original == null) {
                try { listTools(); } catch (Exception ignored) {}
                original = prefixedToOriginal.get(toolName);
            }
        }
        if (original == null) {
            String[] parts = splitToolName(toolName);
            original = parts == null ? toolName : parts[1];
        }
        JSONObject params = new JSONObject();
        params.put("name", original);
        params.put("arguments", args == null ? new JSONObject() : args);
        JSONObject result = rpc("tools/call", params);
        // The server answered live (even an isError result below
        // proves the connection; only the tool failed), so a
        // status left at "缓存工具…" by the SWR list path is
        // upgraded here.
        recordStatus(cacheKey(), ToolsSource.LIVE,
                System.currentTimeMillis(), true);
        if (result == null) return "";
        StringBuilder text = new StringBuilder();
        JSONArray content = result.optJSONArray("content");
        if (content != null) {
            for (int i = 0; i < content.length(); i++) {
                JSONObject item = content.optJSONObject(i);
                if (item == null) continue;
                if ("text".equals(item.optString("type", ""))) {
                    if (text.length() > 0) text.append('\n');
                    text.append(item.optString("text", ""));
                } else if ("image".equals(item.optString("type", ""))) {
                    JSONObject img = new JSONObject();
                    img.put("name", "mcp-image");
                    img.put("mime", item.optString("mimeType", "image/png"));
                    img.put("base64", item.optString("data", ""));
                    JSONObject wrap = new JSONObject();
                    wrap.put("image", img);
                    if (text.length() > 0) text.append('\n');
                    text.append(wrap.toString());
                } else if (item.has("text")) {
                    if (text.length() > 0) text.append('\n');
                    text.append(item.optString("text", ""));
                } else {
                    if (text.length() > 0) text.append('\n');
                    text.append(item.toString());
                }
            }
        }
        if (text.length() == 0 && result.has("structuredContent")) {
            text.append(result.opt("structuredContent").toString());
        }
        if (result.optBoolean("isError", false)) {
            String err = text.toString().replaceAll("\\\"(?:data|base64|blob)\\\"\\s*:\\s*\\\"[A-Za-z0-9+/=_\\-]{200,}\\\"", "\"[图片数据已省略]\"");
            throw new Exception(err.length() == 0
                    ? "MCP 工具执行失败：" + original : err);
        }
        return text.toString();
    }

    /** Connects and lists tools; returns a human-readable summary. */
    public String testConnection() throws Exception {
        JSONArray tools = listTools(true);
        StringBuilder sb = new StringBuilder("连接成功，共 ")
                .append(tools.length()).append(" 个工具");
        if (tools.length() > 0) {
            sb.append("：");
            int show = Math.min(tools.length(), 8);
            for (int i = 0; i < show; i++) {
                if (i > 0) sb.append("、");
                JSONObject fn = tools.getJSONObject(i).optJSONObject("function");
                String prefixed = fn == null ? "" : fn.optString("name", "");
                String original = prefixedToOriginal.get(prefixed);
                sb.append(original == null ? prefixed : original);
            }
            if (tools.length() > show) sb.append(" 等");
        }
        return sb.toString();
    }

    // ---------- JSON-RPC plumbing ----------

    private synchronized void ensureInitialized() throws Exception {
        if (initialized) return;
        if (server == null || server.url == null || server.url.trim().isEmpty()) {
            throw new Exception("MCP 服务器地址为空");
        }
        JSONObject params = new JSONObject();
        params.put("protocolVersion", PROTOCOL_VERSION);
        params.put("capabilities", new JSONObject());
        JSONObject clientInfo = new JSONObject();
        clientInfo.put("name", "PyNova");
        clientInfo.put("version", BuildConfig.VERSION_NAME);
        params.put("clientInfo", clientInfo);
        rpcRaw("initialize", params, true);
        try {
            rpcRaw("notifications/initialized", new JSONObject(), false);
        } catch (Exception ignored) {
            // Some servers answer 202/empty or reject the notification;
            // tools/list is the real proof the session works.
        }
        initialized = true;
    }

    private JSONObject rpc(String method, JSONObject params) throws Exception {
        try {
            return rpcRaw(method, params, true);
        } catch (SessionExpiredException e) {
            sessionId = null;
            initialized = false;
            ensureInitialized();
            return rpcRaw(method, params, true);
        }
    }

    private static final class SessionExpiredException extends Exception {
    }

    /**
     * Sends one JSON-RPC message. With expectResponse, returns the
     * result object (or an empty object); notifications return null.
     */
    private JSONObject rpcRaw(String method, JSONObject params,
                              boolean expectResponse) throws Exception {
        int id = expectResponse ? nextId.getAndIncrement() : -1;
        JSONObject payload = new JSONObject();
        payload.put("jsonrpc", "2.0");
        if (expectResponse) payload.put("id", id);
        payload.put("method", method);
        payload.put("params", params == null ? new JSONObject() : params);

        HttpURLConnection conn = (HttpURLConnection)
                new URL(server.url.trim()).openConnection();
        conn.setConnectTimeout(15000);
        // tools/call can be a long build/search; list/init are quick.
        conn.setReadTimeout("tools/call".equals(method) ? 300000 : 30000);
        CURRENT.add(conn);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Accept", "application/json, text/event-stream");
        conn.setRequestProperty("MCP-Protocol-Version", PROTOCOL_VERSION);
        if (sessionId != null && !sessionId.isEmpty()) {
            conn.setRequestProperty("Mcp-Session-Id", sessionId);
        }
        applyAuth(conn);
        try {
            try (OutputStream out = conn.getOutputStream()) {
                out.write(payload.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            String newSession = conn.getHeaderField("Mcp-Session-Id");
            if (newSession != null && !newSession.isEmpty()) sessionId = newSession;
            String body = readAll(conn, code);
            if (code == 404 && sessionId != null && initialized) {
                throw new SessionExpiredException();
            }
            if (code < 200 || code >= 300) {
                String detail = body.trim();
                if (detail.length() > 200) detail = detail.substring(0, 200);
                throw new Exception("MCP 服务器返回 HTTP " + code
                        + (detail.isEmpty() ? "" : "：" + detail));
            }
            if (!expectResponse) return null;
            if (body.trim().isEmpty()) throw new Exception("MCP 服务器返回空响应");
            JSONObject response = parseRpcResponse(body, id);
            if (response == null) {
                throw new Exception("MCP 响应无法解析：" + snippet(body));
            }
            JSONObject error = response.optJSONObject("error");
            if (error != null) {
                throw new Exception("MCP 错误 " + error.optInt("code", 0)
                        + "：" + error.optString("message", "未知错误"));
            }
            JSONObject result = response.optJSONObject("result");
            return result == null ? new JSONObject() : result;
        } catch (java.io.IOException e) {
            throw new Exception(AiClient.friendlyError(e));
        } finally {
            CURRENT.remove(conn);
            conn.disconnect();
        }
    }

    /**
     * Parses a JSON-RPC response body that may be plain JSON, a JSON
     * array, or an SSE stream of data: lines (possibly interleaved
     * with notifications). Returns the response object matching
     * expectId, else the last object carrying result/error.
     */
    static JSONObject parseRpcResponse(String body, int expectId) {
        if (body == null) return null;
        String trimmed = body.trim();
        if (trimmed.isEmpty()) return null;
        JSONObject fallback = null;
        // Plain JSON first.
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            try {
                if (trimmed.startsWith("[")) {
                    JSONArray batch = new JSONArray(trimmed);
                    for (int i = 0; i < batch.length(); i++) {
                        JSONObject item = batch.optJSONObject(i);
                        if (item == null) continue;
                        if (item.optInt("id", Integer.MIN_VALUE) == expectId) return item;
                        if (item.has("result") || item.has("error")) fallback = item;
                    }
                    return fallback;
                }
                JSONObject single = new JSONObject(trimmed);
                if (single.has("result") || single.has("error")
                        || single.optInt("id", Integer.MIN_VALUE) == expectId) {
                    return single;
                }
                fallback = single;
            } catch (Exception ignored) {
                // Fall through to SSE parsing.
            }
        }
        // SSE: collect data: payloads.
        StringBuilder data = new StringBuilder();
        for (String line : body.split("\n")) {
            String t = line.trim();
            if (t.startsWith("data:")) {
                if (data.length() > 0) data.append('\n');
                data.append(t.substring(5).trim());
            } else if (t.isEmpty() && data.length() > 0) {
                JSONObject hit = matchResponse(data.toString(), expectId);
                if (hit != null && hit.optInt("id", Integer.MIN_VALUE) == expectId) {
                    return hit;
                }
                if (hit != null) fallback = hit;
                data.setLength(0);
            }
        }
        if (data.length() > 0) {
            JSONObject hit = matchResponse(data.toString(), expectId);
            if (hit != null && hit.optInt("id", Integer.MIN_VALUE) == expectId) {
                return hit;
            }
            if (hit != null) fallback = hit;
        }
        return fallback;
    }

    private static JSONObject matchResponse(String json, int expectId) {
        try {
            JSONObject o = new JSONObject(json.trim());
            if (o.optInt("id", Integer.MIN_VALUE) == expectId) return o;
            if (o.has("result") || o.has("error")) return o;
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * authHeader forms: "Bearer xxx" / raw token -> Authorization;
     * "X-Api-Key: xxx" / "Authorization: Bearer xxx" -> that header.
     */
    private void applyAuth(HttpURLConnection conn) {
        if (server == null || server.authHeader == null) return;
        String auth = server.authHeader.trim();
        if (auth.isEmpty()) return;
        int colon = auth.indexOf(':');
        if (colon > 0) {
            String name = auth.substring(0, colon).trim();
            boolean looksLikeHeader = !name.contains(" ")
                    && (name.contains("-")
                            || name.equalsIgnoreCase("Authorization"));
            if (looksLikeHeader) {
                conn.setRequestProperty(name, auth.substring(colon + 1).trim());
                return;
            }
        }
        conn.setRequestProperty("Authorization", auth);
    }

    private String readAll(HttpURLConnection conn, int code) throws Exception {
        try {
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) return "";
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8))) {
                char[] buf = new char[8192];
                int read;
                while ((read = r.read(buf)) > 0) {
                    sb.append(buf, 0, read);
                    if (sb.length() > 16_000_000) {
                        throw new java.io.IOException(
                                "MCP 响应过大（上限 16MB）");
                    }
                }
            }
            return sb.toString();
        } catch (Exception e) {
            // Timeout/disconnect must not become an empty success.
            throw e;
        }
    }

    private static String snippet(String body) {
        String s = body == null ? "" : body.trim().replace('\n', ' ');
        return s.length() > 160 ? s.substring(0, 160) : s;
    }

}
