package com.yuez.yupy;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;

/**
 * OpenAI-compatible chat client bound to one AiStore.Provider + model.
 * Supports streaming SSE (content + tool_calls fragments + usage) and
 * multi-round tool calling: when the model emits tool_calls they are
 * executed through the caller's ToolExecutor, appended as role=tool
 * messages, and the request repeats, up to 8 request rounds.
 *
 * chat() runs on the caller's thread (call it from a background
 * thread); callbacks fire on that thread. Write-operation confirmation
 * is the executor's job: execute() may block waiting for the user.
 */
public final class AiClient {

    public interface ToolExecutor {
        /** Returns the tool result text handed back to the model. */
        String execute(String name, JSONObject args) throws Exception;
    }

    public interface Callback {
        void onToken(String t);
        /** Reasoning/thinking tokens (delta.reasoning_content or
         *  delta.reasoning) when the endpoint streams them; never
         *  called when it does not. Not part of onDone's fullText. */
        default void onReasoning(String token) {}
        void onToolCall(String name, String argsJson);
        void onToolResult(String name, String result, boolean ok);
        void onUsage(int prompt, int completion, int cached,
                boolean estimated);
        /** fullText is everything streamed via onToken across all rounds;
         *  updatedMessages is the complete context incl. tool round-trips. */
        void onDone(String fullText, JSONArray updatedMessages);
        /** Tools rejected by the model/endpoint arrive prefixed with
         *  "TOOLS_UNSUPPORTED:" so the UI can retry without tools. */
        void onError(String message);
        /** Full work array (incl. tool round-trips) on error, so
         *  the UI can preserve the turn instead of dropping it. */
        default void onErrorHistory(JSONArray work) {}
    }

    private static final int MAX_ROUNDS = 96;
    /** Streamed response budget per round (chars on the wire):
     *  the non-stream path caps at 32M, the SSE path used to be
     *  unbounded, so one endless/broken stream OOMed the app. */
    private static final long MAX_STREAM_CHARS = 32_000_000L;
    /** Tool calls executed per round; excess calls get a stub
     *  result instead of running (a model emitting hundreds of
     *  short write calls bypassed the result-size budget). */
    private static final int MAX_TOOL_CALLS_PER_ROUND = 32;

    private final AiStore store;
    private final AiStore.Provider provider;
    private final String model;

    public volatile boolean cancelled = false;
    /** Live snapshot of the turn history (assistant/tool
     *  round-trips so far). Stop/error paths adopt this so
     *  completed thinking and tool cards keep their order
     *  instead of collapsing into one merged blob. */
    public volatile JSONArray workSnapshot;
    // Lazy snapshot: copying every message reference after each
    // tool result was O(messages x tools). Keep ref + length and
    // materialise only when stop/error actually reads it.
    private volatile JSONArray workRef;
    private volatile int workSnapshotLen;

    private void markSnapshot(JSONArray work) {
        workRef = work;
        workSnapshotLen = work == null ? 0 : work.length();
    }

    /** Materialised snapshot as of the last completed round. */
    public JSONArray snapshot() {
        JSONArray work = workRef;
        if (work == null) return workSnapshot;
        int n = Math.min(workSnapshotLen, work.length());
        JSONArray copy = new JSONArray();
        for (int i = 0; i < n; i++) copy.put(work.opt(i));
        return copy;
    }

    // Converted tool definitions are identical every round of a
    // turn (same JSONArray instance): cache by identity+length
    // instead of re-converting 80+ schemas per tool round.
    private JSONArray cachedToolsSrc;
    private int cachedToolsLen = -1;
    private JSONArray cachedAnthropicTools;
    private JSONArray cachedResponsesTools;
    // Converted-message prefix caches, one per wire protocol.
    // A tool turn appends assistant/tool messages and re-sends
    // the whole history every round; converting all of it each
    // time (tool-arg JSON re-parse, image data-URI substring,
    // text re-concat) was O(rounds x history). Each entry is
    // keyed by message-object identity plus a structural
    // fingerprint (see fingerprintOf), so an unchanged prefix
    // is reused and only appended/edited messages reconvert.
    // Instance-scoped on purpose: one AiClient serves one turn,
    // so nothing (least of all image payloads) is retained
    // across conversations in a static cache. Only ever touched
    // from the chat() thread, like the rest of the turn state.
    private final PrefixCache wireCache = new PrefixCache();
    private final PrefixCache anthropicCache = new PrefixCache();
    private final PrefixCache anthropicSystemCache = new PrefixCache();
    private final PrefixCache responsesCache = new PrefixCache();
    /** Last assembled Anthropic system string + the segment
     *  objects it was built from (identity-compared). */
    private List<Object> cachedSystemSegments;
    private String cachedSystemText;
    /** Chars streamed in the current round (retry guard). */
    private volatile int streamedThisRound;
    private volatile HttpURLConnection current;

    public AiClient(AiStore store, AiStore.Provider provider, String model) {
        this.store = store;
        this.provider = provider;
        this.model = model == null ? "" : model.trim();
    }

    public boolean configured() {
        return provider != null
                && provider.baseUrl != null && !provider.baseUrl.trim().isEmpty()
                && !model.isEmpty();
    }

    /** Stops generation: flags cancellation and disconnects in flight. */
    public void cancel() {
        cancelled = true;
        HttpURLConnection conn = current;
        if (conn != null) {
            try {
                conn.disconnect();
            } catch (Exception ignored) {
            }
        }
    }

    // ---------- endpoints / connection ----------

    private AiStore.ModelConfig modelConfig() {
        return provider == null ? null : provider.configFor(model);
    }

    /** Model config 推理 switch: off means no reasoning params
     *  sent and no thinking row shown/stored. */
    boolean reasoningEnabled() {
        AiStore.ModelConfig cfg = modelConfig();
        return cfg != null && cfg.capReasoning;
    }

    private String baseUrl() {
        return baseUrl(false);
    }

    /** Provider-level base URL. Model discovery/balance must use this,
     *  never a per-model override, or fetching models queries whatever
     *  endpoint the currently selected model was rewritten to. */
    private String baseUrl(boolean providerOnly) {
        String base = provider == null || provider.baseUrl == null
                ? "" : provider.baseUrl.trim();
        if (!providerOnly) {
            AiStore.ModelConfig cfg = modelConfig();
            if (cfg != null && cfg.baseUrlOverride != null
                    && !cfg.baseUrlOverride.trim().isEmpty()) {
                base = cfg.baseUrlOverride.trim();
            }
        }
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        return base;
    }

    private boolean responseApi() {
        return provider != null && provider.responseApi && !anthropicApi();
    }

    private boolean anthropicApi() {
        return provider != null && provider.protocol != null
                && provider.protocol.toLowerCase(Locale.US).contains("anthropic");
    }

    private String chatUrl() {
        String path = provider == null || provider.chatPath == null
                || provider.chatPath.trim().isEmpty()
                ? "/chat/completions" : provider.chatPath.trim();
        if (!path.startsWith("/")) path = "/" + path;
        if (anthropicApi() && path.endsWith("/chat/completions")) {
            path = path.substring(0, path.length()
                    - "/chat/completions".length()) + "/messages";
        }
        if (responseApi() && path.endsWith("/chat/completions")) {
            path = path.substring(0, path.length()
                    - "/chat/completions".length()) + "/responses";
        }
        return baseUrl() + path;
    }

    /** Apply "Name: value" header lines (provider, then model). */
    private void applyCustomHeaders(HttpURLConnection conn) {
        applyHeaderLines(conn, provider == null ? "" : provider.customHeaders);
        AiStore.ModelConfig cfg = modelConfig();
        if (cfg != null) applyHeaderLines(conn, cfg.customHeaders);
    }

    private static void applyHeaderLines(HttpURLConnection conn, String raw) {
        if (raw == null) return;
        for (String line : raw.split("\n")) {
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String name = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            if (!name.isEmpty() && !value.isEmpty()) {
                conn.setRequestProperty(name, value);
            }
        }
    }

    /** Merge custom body JSON fields (provider, then model); the
     *  core routing fields always win. */
    private void applyCustomBody(JSONObject payload) {
        mergeBodyJson(payload, provider == null ? "" : provider.customBody);
        AiStore.ModelConfig cfg = modelConfig();
        if (cfg != null) mergeBodyJson(payload, cfg.customBody);
    }

    private static void mergeBodyJson(JSONObject payload, String raw) {
        if (raw == null || raw.trim().isEmpty()) return;
        try {
            JSONObject extra = new JSONObject(raw.trim());
            java.util.Iterator<String> keys = extra.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if ("model".equals(key) || "messages".equals(key)
                        || "input".equals(key) || "stream".equals(key)
                        || "tools".equals(key) || "system".equals(key)
                        || "reasoning".equals(key)
                        || "reasoning_effort".equals(key)
                        || "enable_thinking".equals(key)
                        || "thinking".equals(key)
                        || "chat_template_kwargs".equals(key)
                        || "stream_options".equals(key)) continue;
                payload.put(key, extra.opt(key));
            }
        } catch (Exception ignored) {
            // Invalid custom JSON is ignored rather than failing chat;
            // the settings UI validates it on save.
        }
    }

    private HttpURLConnection connect(String url, String method) throws Exception {
        Proxy proxy = parseProxy(provider == null ? "" : provider.proxy);
        HttpURLConnection conn = (HttpURLConnection) (proxy == null
                ? new URL(url).openConnection()
                : new URL(url).openConnection(proxy));
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(300000);
        // Never serve model lists / chat from an HTTP cache: gateways
        // and CDNs happily cache GET /models, which made "获取模型"
        // keep returning the old list.
        conn.setUseCaches(false);
        conn.setDefaultUseCaches(false);
        conn.setRequestProperty("Cache-Control", "no-cache, no-store");
        conn.setRequestProperty("Pragma", "no-cache");
        conn.setRequestMethod(method);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        String key = store == null ? "" : store.apiKey(provider).trim();
        if (!key.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + key);
            String protocol = provider == null || provider.protocol == null
                    ? "" : provider.protocol.toLowerCase(Locale.US);
            if (protocol.contains("anthropic")) {
                conn.setRequestProperty("x-api-key", key);
                conn.setRequestProperty("anthropic-version", "2023-06-01");
            }
        }
        applyCustomHeaders(conn);
        return conn;
    }

    /** Parses "host:port" (optional http:// prefix) into an HTTP proxy. */
    static Proxy parseProxy(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        int scheme = s.indexOf("://");
        if (scheme >= 0) s = s.substring(scheme + 3);
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash);
        int at = s.lastIndexOf('@');
        if (at >= 0) s = s.substring(at + 1);
        int colon = s.lastIndexOf(':');
        if (colon <= 0 || colon == s.length() - 1) return null;
        try {
            int port = Integer.parseInt(s.substring(colon + 1).trim());
            String host = s.substring(0, colon).trim();
            if (host.isEmpty() || port <= 0 || port > 65535) return null;
            return new Proxy(Proxy.Type.HTTP, new InetSocketAddress(host, port));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * GET {baseUrl}/models -> the real model ids the gateway returns.
     * The list is extracted correctly across gateway shapes (see
     * parseModelList) and followed across pages when the endpoint
     * paginates, so a long model list is complete, not truncated to
     * the first page. Throws readable errors; an empty/unrecognized
     * list is an error, never a silent empty replacement.
     */
    public List<String> fetchModels() throws Exception {
        if (provider == null || baseUrl(true).isEmpty()) {
            throw new Exception("先填写 Base URL");
        }
        java.util.LinkedHashMap<String, Integer> entries =
                new java.util.LinkedHashMap<>();
        String pageParam = "";
        String pageValue = "";
        for (int page = 0; page < 20; page++) {
            String url = baseUrl(true) + "/models?_t="
                    + System.currentTimeMillis();
            if (!pageParam.isEmpty()) {
                url += "&" + pageParam + "="
                        + java.net.URLEncoder.encode(pageValue,
                                StandardCharsets.UTF_8.name());
            }
            HttpURLConnection conn;
            try {
                // Cache-busting query as well as no-cache headers:
                // some gateways cache by URL and ignore headers.
                conn = connect(url, "GET");
            } catch (Exception e) {
                throw new Exception(friendlyError(e));
            }
            current = conn;
            String body;
            try {
                int code = conn.getResponseCode();
                body = readAll(conn, code);
                if (code < 200 || code >= 300) {
                    throw new HttpStatusException(code, friendly(code, body));
                }
            } catch (java.io.IOException e) {
                throw new Exception(friendlyError(e));
            } finally {
                current = null;
                conn.disconnect();
            }
            int before = entries.size();
            for (java.util.Map.Entry<String, Integer> e
                    : parseModelEntries(body).entrySet()) {
                Integer old = entries.get(e.getKey());
                if (old == null || e.getValue() > old) {
                    entries.put(e.getKey(), e.getValue());
                }
            }
            String[] next = nextPageToken(body);
            // Stop when there is no next page, or the gateway ignored
            // the cursor and returned the same page again.
            if (next == null || entries.size() == before) break;
            pageParam = next[0];
            pageValue = next[1];
        }
        if (entries.isEmpty()) {
            throw new Exception("接口返回的模型列表为空或格式无法识别");
        }
        // Only models this Key can actually use: positively marked
        // entries win outright; unmarked catalogs are verified by
        // probing instead of being passed off as the available list.
        List<String> positive = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (java.util.Map.Entry<String, Integer> e : entries.entrySet()) {
            if (e.getValue() > 0) positive.add(e.getKey());
            else if (e.getValue() == 0) unknown.add(e.getKey());
        }
        if (!positive.isEmpty()) return positive;
        if (unknown.isEmpty()) {
            throw new Exception("接口返回的模型都未启用，这把 Key 没有可用模型");
        }
        return verifyAvailableModels(unknown);
    }


    /**
     * Verify an unmarked catalog against this Key: first the model
     * detail endpoint (GET /models/{id} — many gateways 404 models the
     * Key has not enabled), then, when that cannot tell them apart, a
     * 1-token chat probe per model. Only models that actually answer
     * are kept; a full catalog is never passed off as available.
     * Official access-scoped lists (Anthropic/Gemini protocol, or a
     * very large catalog) are returned as returned.
     */
    private List<String> verifyAvailableModels(List<String> ids)
            throws Exception {
        if (ids.size() <= 1) return ids;
        String protocol = provider == null || provider.protocol == null
                ? "" : provider.protocol.toLowerCase(Locale.US);
        if (protocol.contains("anthropic") || protocol.contains("gemini")
                || ids.size() > 80) {
            return ids;
        }
        // 1) Detail endpoint.
        int[] detail = probeAll(ids, true);
        int detailOk = 0;
        int detailDenied = 0;
        for (int code : detail) {
            if (code >= 200 && code < 300) detailOk++;
            else if (code == 401 || code == 403 || code == 404
                    || code == 410) detailDenied++;
        }
        if (detailOk > 0 && detailDenied > 0) {
            List<String> kept = new ArrayList<>();
            for (int i = 0; i < ids.size(); i++) {
                if (detail[i] >= 200 && detail[i] < 300) kept.add(ids.get(i));
            }
            return kept;
        }
        // 2) Chat probe (detail endpoint could not distinguish).
        int[] chat = probeAll(ids, false);
        List<String> kept = new ArrayList<>();
        int auth = 0;
        int denied = 0;
        int inconclusive = 0;
        for (int i = 0; i < ids.size(); i++) {
            int code = chat[i];
            if ((code >= 200 && code < 300) || code == 429) {
                kept.add(ids.get(i));
            } else if (code == 401) {
                auth++;
            } else if (code == 400 || code == 403 || code == 404
                    || code == 410 || code == 422) {
                denied++;
            } else {
                inconclusive++;
            }
        }
        if (!kept.isEmpty()) return kept;
        if (auth > 0 && denied == 0) {
            throw new Exception("这把 Key 无效或没有调用权限（HTTP 401），"
                    + "检查 API Key");
        }
        if (inconclusive > denied) {
            throw new Exception("无法核实哪些模型可用（探测请求大多失败），"
                    + "已保留原模型列表，检查网络后重试");
        }
        throw new Exception("接口返回了 " + ids.size()
                + " 个目录模型，但这把 Key 一个都调用不了："
                + "先在网关后台启用模型，或换一把已开通模型的 Key");
    }

    /** Probe every id in parallel (bounded), HTTP codes in order. */
    private int[] probeAll(List<String> ids, boolean detail) {
        int[] codes = new int[ids.size()];
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(
                        Math.min(detail ? 6 : 4, ids.size()));
        List<java.util.concurrent.Future<Integer>> futures =
                new ArrayList<>();
        for (String id : ids) {
            futures.add(pool.submit(() -> detail
                    ? probeModelDetail(id) : probeModelChat(id)));
        }
        pool.shutdown();
        // Total deadline, not 60s per model: a long catalog with a
        // dead gateway used to probe for many minutes. Remaining
        // futures are cancelled and reported as inconclusive (-1).
        long deadline = System.nanoTime()
                + java.util.concurrent.TimeUnit.SECONDS.toNanos(90);
        for (int i = 0; i < futures.size(); i++) {
            long left = deadline - System.nanoTime();
            try {
                if (left <= 0) throw new java.util.concurrent
                        .TimeoutException();
                codes[i] = futures.get(i).get(left,
                        java.util.concurrent.TimeUnit.NANOSECONDS);
            } catch (Exception e) {
                codes[i] = -1;
                futures.get(i).cancel(true);
            }
        }
        pool.shutdownNow();
        return codes;
    }

    private int probeModelDetail(String id) {
        HttpURLConnection conn = null;
        try {
            StringBuilder path = new StringBuilder();
            for (String segment : id.split("/", -1)) {
                if (path.length() > 0) path.append('/');
                path.append(java.net.URLEncoder.encode(segment,
                        StandardCharsets.UTF_8.name()).replace("+", "%20"));
            }
            conn = connect(baseUrl(true) + "/models/" + path, "GET");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(15000);
            int code = conn.getResponseCode();
            readAll(conn, code);
            return code;
        } catch (Exception e) {
            return -1;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private int probeModelChat(String id) {
        int code = probeChatOnce(id, true);
        // Some models reject max_tokens (want max_completion_tokens or
        // no cap at all): a 400 about the parameter is not proof the
        // model is unavailable, so retry once without the cap.
        if (code == 400) code = probeChatOnce(id, false);
        return code;
    }

    private int probeChatOnce(String id, boolean capTokens) {
        HttpURLConnection conn = null;
        try {
            String path = provider == null || provider.chatPath == null
                    || provider.chatPath.trim().isEmpty()
                    ? "/chat/completions" : provider.chatPath.trim();
            if (!path.startsWith("/")) path = "/" + path;
            boolean responses = responseApi();
            if (responses && path.endsWith("/chat/completions")) {
                path = path.substring(0, path.length()
                        - "/chat/completions".length()) + "/responses";
            }
            JSONObject payload = new JSONObject();
            payload.put("model", id);
            payload.put("stream", false);
            if (responses) {
                payload.put("input", "ping");
                if (capTokens) payload.put("max_output_tokens", 16);
            } else {
                JSONArray messages = new JSONArray();
                JSONObject msg = new JSONObject();
                msg.put("role", "user");
                msg.put("content", "ping");
                messages.put(msg);
                payload.put("messages", messages);
                if (capTokens) payload.put("max_tokens", 1);
            }
            conn = connect(baseUrl(true) + path, "POST");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(30000);
            conn.setDoOutput(true);
            byte[] body = payload.toString()
                    .getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body);
            }
            int code = conn.getResponseCode();
            readAll(conn, code);
            return code;
        } catch (Exception e) {
            return -1;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** {param, value} for the next page, or null when done. */
    private static String[] nextPageToken(String body) {
        try {
            JSONObject json = new JSONObject(body);
            if (json.optBoolean("has_more", false)) {
                String last = json.optString("last_id", "").trim();
                if (!last.isEmpty()) return new String[]{"after_id", last};
            }
            String[] keys = {"next_cursor", "next_page_token",
                    "nextPageToken", "cursor"};
            for (String key : keys) {
                String value = json.optString(key, "").trim();
                if (!value.isEmpty() && !"null".equals(value)) {
                    return new String[]{key, value};
                }
            }
            JSONObject data = json.optJSONObject("data");
            if (data != null && data.optBoolean("has_more", false)) {
                String last = data.optString("last_id", "").trim();
                if (!last.isEmpty()) return new String[]{"after_id", last};
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Extract callable model ids from a /models response body.
     * Handles the shapes real gateways return:
     *   {"data":[{"id":"gpt-..."}]}            OpenAI / Anthropic
     *   {"data":["gpt-..."]}                   plain string arrays
     *   {"models":[{"name":"llama..."}]}       Ollama-style
     *   {"models":[{"name":"models/gemini"}]}  Gemini-style prefix
     *   {"data":{"gpt-...":{...}}}             id-keyed map
     *   {"code":0,"data":{"models":[...]}}     wrapped envelopes
     *   [{"id":"..."}]                         bare top-level array
     * Only the callable id is taken (id, then model/model_id, then
     * name) — never display_name/title. Empty, duplicate, disabled
     * and syntactically invalid entries are dropped, order kept.
     */
    static List<String> parseModelList(String body) {
        java.util.Map<String, Integer> entries = parseModelEntries(body);
        List<String> positive = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (java.util.Map.Entry<String, Integer> e : entries.entrySet()) {
            if (e.getValue() > 0) positive.add(e.getKey());
            else if (e.getValue() == 0) unknown.add(e.getKey());
        }
        return positive.isEmpty() ? unknown : positive;
    }

    /**
     * Model ids with availability markers: 1 = explicitly enabled /
     * available for this Key, -1 = explicitly disabled / unavailable,
     * 0 = no marker in the response (catalog entry, unverified).
     */
    static java.util.LinkedHashMap<String, Integer> parseModelEntries(
            String body) {
        java.util.LinkedHashMap<String, Integer> out =
                new java.util.LinkedHashMap<>();
        if (body == null || body.trim().isEmpty()) return out;
        try {
            Object root = new org.json.JSONTokener(body.trim()).nextValue();
            collectModelEntries(root, out, 0);
        } catch (Exception ignored) {
            // Unparseable body -> empty; caller reports it clearly.
        }
        return out;
    }

    private static void putEntry(
            java.util.LinkedHashMap<String, Integer> out,
            String id, int marker) {
        if (id == null || id.isEmpty()) return;
        Integer old = out.get(id);
        // vc386: a gateway returning a huge model list must not
        // turn into an unbounded UI list.
        if (old == null && out.size() >= 2000) return;
        if (old == null || marker > old) out.put(id, marker);
    }

    private static void collectModelEntries(Object node,
            java.util.LinkedHashMap<String, Integer> out, int depth) {
        if (node == null || depth > 5) return;
        if (node instanceof JSONArray) {
            JSONArray array = (JSONArray) node;
            for (int i = 0; i < array.length(); i++) {
                Object item = array.opt(i);
                if (item instanceof String) {
                    putEntry(out, cleanModelId((String) item), 0);
                } else if (item instanceof JSONObject) {
                    JSONObject obj = (JSONObject) item;
                    String id = extractModelId(obj);
                    if (!id.isEmpty()) {
                        putEntry(out, id, availabilityMarker(obj));
                    } else {
                        collectModelEntries(obj, out, depth + 1);
                    }
                }
            }
            return;
        }
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            for (String key : MODEL_CONTAINER_KEYS) {
                Object value = obj.opt(key);
                if (value instanceof JSONArray) {
                    collectModelEntries(value, out, depth + 1);
                    return;
                }
                if (value instanceof JSONObject) {
                    JSONObject inner = (JSONObject) value;
                    if (hasModelContainer(inner)) {
                        collectModelEntries(inner, out, depth + 1);
                        return;
                    }
                    String single = extractModelId(inner);
                    if (!single.isEmpty()) {
                        putEntry(out, single, availabilityMarker(inner));
                        return;
                    }
                    List<String> mapIds = new ArrayList<>();
                    java.util.Iterator<String> keys = inner.keys();
                    while (keys.hasNext()) {
                        String id = cleanModelId(keys.next());
                        if (!id.isEmpty()) mapIds.add(id);
                    }
                    java.util.Collections.sort(mapIds);
                    for (String id : mapIds) {
                        JSONObject detail = inner.optJSONObject(id);
                        putEntry(out, id, detail == null ? 0
                                : availabilityMarker(detail));
                    }
                    return;
                }
            }
            String id = extractModelId(obj);
            if (!id.isEmpty()) putEntry(out, id, availabilityMarker(obj));
        }
    }

    private static final String[] AVAIL_BOOL_KEYS = {
            "enabled", "enable", "is_enabled", "available",
            "is_available", "accessible", "is_accessible", "active",
            "is_active", "allowed", "allow", "can_use", "usable",
            "is_usable", "in_group", "has_access", "authorized"};

    /** 1 enabled, -1 disabled, 0 unmarked. */
    private static int availabilityMarker(JSONObject item) {
        if (item == null) return 0;
        for (String key : AVAIL_BOOL_KEYS) {
            if (!item.has(key) || item.isNull(key)) continue;
            Object value = item.opt(key);
            if (value instanceof Boolean) {
                return (Boolean) value ? 1 : -1;
            }
            if (value instanceof Number) {
                return ((Number) value).doubleValue() != 0 ? 1 : -1;
            }
            if (value instanceof String) {
                String v = ((String) value).trim().toLowerCase(Locale.US);
                if (v.equals("true") || v.equals("yes") || v.equals("1")
                        || v.equals("enabled") || v.equals("available")
                        || v.equals("active") || v.equals("online")) {
                    return 1;
                }
                if (v.equals("false") || v.equals("no") || v.equals("0")
                        || v.equals("disabled") || v.equals("unavailable")
                        || v.equals("inactive") || v.equals("offline")) {
                    return -1;
                }
            }
        }
        String[] statusKeys = {"status", "state", "availability",
                "health", "access_status"};
        for (String key : statusKeys) {
            Object value = item.opt(key);
            if (value instanceof String) {
                String v = ((String) value).trim().toLowerCase(Locale.US)
                        .replace(' ', '_').replace('-', '_');
                if (v.equals("enabled") || v.equals("available")
                        || v.equals("active") || v.equals("online")
                        || v.equals("ready") || v.equals("up")
                        || v.equals("ok") || v.equals("normal")) {
                    return 1;
                }
                if (v.equals("disabled") || v.equals("unavailable")
                        || v.equals("not_available") || v.equals("inactive")
                        || v.equals("offline") || v.equals("down")
                        || v.equals("closed") || v.equals("banned")
                        || v.equals("maintenance")) {
                    return -1;
                }
            }
        }
        for (String key : new String[]{"permission", "access",
                "availability_info"}) {
            JSONObject nested = item.optJSONObject(key);
            if (nested != null) {
                int marker = availabilityMarker(nested);
                if (marker != 0) return marker;
            }
        }
        return 0;
    }

    private static final String[] MODEL_CONTAINER_KEYS = {
            "data", "models", "items", "result", "results",
            "model_list", "modelList", "list"};

    private static boolean hasModelContainer(JSONObject obj) {
        for (String key : MODEL_CONTAINER_KEYS) {
            Object value = obj.opt(key);
            if (value instanceof JSONArray || value instanceof JSONObject) {
                return true;
            }
        }
        return false;
    }

    /** Callable id of one model object, "" when none/invalid. */
    private static String extractModelId(JSONObject item) {
        if (item == null) return "";
        // Explicitly disabled entries still parse (marker -1) so the
        // caller can tell a marked catalog from an unmarked one; they
        // are filtered out before anything is shown or stored.
        String object = item.optString("object", "").trim();
        if (!object.isEmpty() && !"model".equals(object)
                && !"models".equals(object)) {
            return "";
        }
        String[] idKeys = {"id", "model", "model_id", "modelId", "name"};
        for (String key : idKeys) {
            Object value = item.opt(key);
            if (value instanceof String) {
                String id = cleanModelId((String) value);
                if (!id.isEmpty()) return id;
            } else if (value instanceof JSONObject) {
                String id = extractModelId((JSONObject) value);
                if (!id.isEmpty()) return id;
            }
        }
        return "";
    }

    /**
     * Normalize one raw id: trim, strip a Gemini-style "models/"
     * prefix, and reject empty/placeholder/whitespace-bearing or
     * otherwise non-callable values. Vendor prefixes ("openai/gpt")
     * and namespace colons ("cmcc:auto") are kept as-is.
     */
    private static String cleanModelId(String raw) {
        if (raw == null) return "";
        String id = raw.trim();
        if (id.startsWith("models/")) id = id.substring("models/".length());
        if (id.isEmpty() || id.length() > 200) return "";
        String lower = id.toLowerCase(Locale.US);
        if ("null".equals(lower) || "undefined".equals(lower)
                || "none".equals(lower)) {
            return "";
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)
                    || c == '{' || c == '}' || c == '[' || c == ']'
                    || c == '"' || c == '\'') {
                return "";
            }
        }
        if (id.contains("://")) return "";
        return id;
    }

    /**
     * Best-effort account balance. Tries the common balance routes
     * (DeepSeek-style /user/balance, OpenAI-style credit grants,
     * generic /balance) and returns a readable summary. Throws with
     * a clear message when the endpoint exposes no balance route.
     */
    public String fetchBalance() throws Exception {
        if (provider == null || baseUrl(true).isEmpty()) {
            throw new Exception("先填写 Base URL");
        }
        String[] paths = {"/user/balance", "/dashboard/billing/credit_grants",
                "/balance", "/user/info", "/account/balance"};
        Exception last = null;
        for (String path : paths) {
            try {
                HttpURLConnection conn = connect(baseUrl(true) + path, "GET");
                current = conn;
                try {
                    int code = conn.getResponseCode();
                    String body = readAll(conn, code);
                    if (code < 200 || code >= 300) {
                        last = new Exception(friendly(code, body));
                        continue;
                    }
                    String summary = balanceSummary(new JSONObject(body));
                    if (!summary.isEmpty()) return summary;
                    last = new Exception("接口没有返回余额字段");
                } finally {
                    current = null;
                    conn.disconnect();
                }
            } catch (Exception e) {
                last = e;
            }
        }
        throw new Exception("这个接口没有提供余额查询"
                + (last == null ? "" : "（" + friendlyError(last) + "）"));
    }

    private static String balanceSummary(JSONObject json) {
        JSONObject data = json.optJSONObject("data");
        JSONObject root = data != null && !json.has("balance_infos") ? data : json;
        JSONArray infos = root.optJSONArray("balance_infos");
        if (infos != null && infos.length() > 0) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < infos.length(); i++) {
                JSONObject info = infos.optJSONObject(i);
                if (info == null) continue;
                if (sb.length() > 0) sb.append("；");
                sb.append(info.optString("currency", ""))
                        .append(" 总余额 ").append(info.optString("total_balance", "?"))
                        .append("，赠送 ").append(info.optString("granted_balance", "?"))
                        .append("，充值 ").append(info.optString("topped_up_balance", "?"));
            }
            if (sb.length() > 0) return sb.toString();
        }
        String[] fields = {"total_available", "total_balance", "balance",
                "available_balance", "remaining", "quota", "credit", "amount"};
        for (String field : fields) {
            if (root.has(field) && !root.isNull(field)) {
                String currency = root.optString("currency", "");
                return "余额 " + root.opt(field)
                        + (currency.isEmpty() ? "" : " " + currency);
            }
        }
        if (data != null && data != root) return balanceSummary(data);
        return "";
    }

    // ---------- tool image results (multimodal hand-back) ----------

    /** Marker field on the synthetic user message that carries tool
     *  images back to the model. The UI uses it to render the images
     *  inside the reply instead of as a fake user bubble; it is
     *  stripped before anything goes on the wire. */
    public static final String TOOL_IMAGE_MARKER = "yupy_tool_image";

    /** One image returned by a tool: {name, mime, base64}. */
    public static final class ToolImage {
        public final String name;
        public final String mime;
        public final String base64;

        ToolImage(String name, String mime, String base64) {
            this.name = name;
            this.mime = mime;
            this.base64 = base64;
        }

        public String dataUrl() {
            return "data:" + mime + ";base64," + base64;
        }
    }

    private static final int MAX_TOOL_IMAGES = 6;
    private static final int MAX_TOOL_IMAGE_CHARS = 8_000_000;

    /**
     * Images embedded in a tool result JSON: a top-level
     * image:{name,mime,base64} and/or images:[{...}, ...]
     * (show_image / run_python_image / read_binary). base64 may
     * also arrive as a full data: URI. Anything that is not
     * plausible base64 (e.g. an already-stripped placeholder) is
     * ignored, so re-parsing a stripped result yields no images.
     */
    public static List<ToolImage> parseToolImages(String result) {
        List<ToolImage> out = new ArrayList<>();
        if (result == null) return out;
        // Cheap gate first: history results are already stripped,
        // and re-parsing a huge JSON tool result on every render
        // just to find no images is pure waste. trim() also copied
        // the whole string.
        if (!result.contains("\"base64\"")) return out;
        String trimmed = result.trim();
        if (!trimmed.startsWith("{")) return out;
        try {
            JSONObject root = new JSONObject(trimmed);
            addToolImage(out, root.optJSONObject("image"));
            JSONArray images = root.optJSONArray("images");
            if (images != null) {
                for (int i = 0; i < images.length()
                        && out.size() < MAX_TOOL_IMAGES; i++) {
                    addToolImage(out, images.optJSONObject(i));
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static void addToolImage(List<ToolImage> out, JSONObject obj) {
        if (obj == null || out.size() >= MAX_TOOL_IMAGES || obj.optBoolean("truncated", false)) return;
        String name = obj.optString("name", "").trim();
        String mime = obj.optString("mime", "").trim();
        String base64 = obj.optString("base64", "").trim();
        if (base64.startsWith("data:")) {
            int comma = base64.indexOf(',');
            if (comma > 5) {
                String head = base64.substring(5, comma);
                int semi = head.indexOf(';');
                String declared = (semi >= 0
                        ? head.substring(0, semi) : head).trim();
                if (mime.isEmpty() && declared.startsWith("image/")) {
                    mime = declared;
                }
                base64 = base64.substring(comma + 1).trim();
            }
        }
        base64 = stripWhitespace302(base64);
        if (!isPlausibleBase64(base64)) return;
        int used = 0;
        for (ToolImage existing : out) used += existing.base64.length();
        if (used + base64.length() > MAX_TOOL_IMAGE_CHARS) return;
        if (mime.isEmpty() || !mime.startsWith("image/")) {
            mime = "image/png";
        }
        if (name.isEmpty()) {
            name = "图片." + mime.substring("image/".length())
                    .replace("jpeg", "jpg");
        }
        out.add(new ToolImage(name, mime, base64));
    }

    /** s.replaceAll("\\s+", "") without the regex engine
     *  over a possibly multi-MB payload (302 hot-path
     *  batch 5): \\s is [ \t\n\u000B\f\r]; the common
     *  no-whitespace payload returns as-is, no copy. */
    private static String stripWhitespace302(String s) {
        int firstWs302 = -1;
        for (int i302 = 0; i302 < s.length(); i302++) {
            char c302 = s.charAt(i302);
            if (c302 == ' ' || c302 == '\t' || c302 == '\n'
                    || c302 == '\u000B' || c302 == '\f'
                    || c302 == '\r') {
                firstWs302 = i302;
                break;
            }
        }
        if (firstWs302 < 0) return s;
        StringBuilder clean302 = new StringBuilder(s.length());
        clean302.append(s, 0, firstWs302);
        for (int i302 = firstWs302 + 1; i302 < s.length(); i302++) {
            char c302 = s.charAt(i302);
            if (!(c302 == ' ' || c302 == '\t' || c302 == '\n'
                    || c302 == '\u000B' || c302 == '\f'
                    || c302 == '\r')) {
                clean302.append(c302);
            }
        }
        return clean302.toString();
    }

    private static boolean isPlausibleBase64(String s) {
        if (s == null || s.length() < 64) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '+' || c == '/'
                    || c == '=' || c == '-' || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    // Compiled once (302): the defensive sweep recompiled
    // this per tool result carrying a base64 payload.
    private static final java.util.regex.Pattern
            BASE64_SWEEP_P302 = java.util.regex.Pattern.compile(
                    "(\"base64\"\\s*:\\s*\")"
                            + "[A-Za-z0-9+/=_\\-\\s]{200,}(\")");

    /**
     * Tool result with every image base64 payload replaced by a
     * "[图片已回传: name]" placeholder. This stripped text is what
     * goes into the tool message (and what the UI may display):
     * the raw base64 would otherwise flood the context and any
     * result view. Non-JSON results pass through unchanged, except
     * a defensive sweep for a stray long "base64":"..." value in
     * text that failed to parse as JSON.
     */
    public static String stripToolImageData(String result) {
        if (result == null) return "";
        if (!result.contains("\"base64\"")) return result;
        int first = 0;
        while (first < result.length()
                && Character.isWhitespace(result.charAt(first))) first++;
        if (first < result.length() && result.charAt(first) == '{') {
            try {
                JSONObject root = new JSONObject(result);
                boolean changed = stripImageObject(
                        root.optJSONObject("image"));
                JSONArray images = root.optJSONArray("images");
                if (images != null) {
                    for (int i = 0; i < images.length(); i++) {
                        changed |= stripImageObject(
                                images.optJSONObject(i));
                    }
                }
                if (changed) return root.toString();
                return result;
            } catch (Exception ignored) {
                // Fall through to the regex sweep below.
            }
        }
        if (result.contains("\"base64\"")) {
            return BASE64_SWEEP_P302.matcher(result).replaceAll(
                    "$1[图片已回传]$2");
        }
        return result;
    }

    private static boolean stripImageObject(JSONObject obj) {
        if (obj == null || !obj.has("base64")) return false;
        String value = obj.optString("base64", "");
        if (value.length() < 64) return false;
        String name = obj.optString("name", "").trim();
        try {
            obj.put("base64", "[图片已回传"
                    + (name.isEmpty() ? "" : ": " + name) + "]");
        } catch (Exception ignored) {
            return false;
        }
        return true;
    }

    /** Synthetic user message carrying tool images to the model. */
    private static JSONObject toolImageMessage(String toolName,
                                               List<ToolImage> images)
            throws Exception {
        StringBuilder names = new StringBuilder();
        for (ToolImage image : images) {
            if (names.length() > 0) names.append("、");
            names.append(image.name);
        }
        JSONArray content = new JSONArray();
        JSONObject text = new JSONObject();
        text.put("type", "text");
        text.put("text", "【工具图片回传】工具 " + toolName
                + " 返回了 " + images.size() + " 张图片（" + names
                + "），图片内容如下，请结合图片继续分析。");
        content.put(text);
        for (ToolImage image : images) {
            JSONObject imageUrl = new JSONObject();
            imageUrl.put("url", image.dataUrl());
            JSONObject part = new JSONObject();
            part.put("type", "image_url");
            part.put("image_url", imageUrl);
            content.put(part);
        }
        JSONObject msg = new JSONObject();
        msg.put("role", "user");
        msg.put("content", content);
        msg.put(TOOL_IMAGE_MARKER, true);
        return msg;
    }

    /**
     * Messages as they go on the wire for chat/completions: the
     * local tool-image marker never leaves the device (strict
     * gateways reject unknown message fields). Conversion
     * deep-copies into the prefix cache (see wireMessage);
     * image payload strings themselves are shared, being
     * immutable.
     */
    private static boolean hasLocalField(JSONObject m) {
        java.util.Iterator<String> keys = m.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (TOOL_IMAGE_MARKER.equals(key) || key.startsWith("_")) return true;
        }
        return false;
    }

    /** Stop mid-tool-execution can persist assistant tool_calls
     *  without every tool result; strict endpoints then 400 the
     *  next turn. Stub the missing results in-place. */
    private static void repairMissingToolResults(JSONArray work) {
        try {
            for (int i = 0; i < work.length(); i++) {
                JSONObject m = work.optJSONObject(i);
                if (m == null) continue;
                JSONArray calls = m.optJSONArray("tool_calls");
                if (calls == null || calls.length() == 0) continue;
                java.util.Set<String> answered = new java.util.HashSet<>();
                int j = i + 1;
                while (j < work.length()) {
                    JSONObject n = work.optJSONObject(j);
                    if (n == null || !"tool".equals(n.optString("role"))) break;
                    answered.add(n.optString("tool_call_id", ""));
                    j++;
                }
                java.util.List<JSONObject> stubs = new java.util.ArrayList<>();
                for (int k = 0; k < calls.length(); k++) {
                    JSONObject call = calls.optJSONObject(k);
                    if (call == null) continue;
                    String id = call.optString("id", "");
                    if (!id.isEmpty() && !answered.contains(id)) {
                        JSONObject stub = new JSONObject();
                        stub.put("role", "tool");
                        stub.put("tool_call_id", id);
                        stub.put("content",
                                "用户已停止生成，工具未执行或结果未返回");
                        stubs.add(stub);
                    }
                }
                for (JSONObject stub : stubs) {
                    // JSONArray has no insert; rebuild tail.
                    java.util.List<Object> tail = new java.util.ArrayList<>();
                    for (int t = j; t < work.length(); t++) tail.add(work.opt(t));
                    while (work.length() > j) work.remove(work.length() - 1);
                    work.put(stub);
                    for (Object o : tail) work.put(o);
                    j++;
                }
                i = j - 1;
            }
        } catch (Exception ignored) { }
    }

    // ---------- converted-message prefix cache ----------

    /** One message -> its converted segment for one protocol.
     *  Segment shape is protocol-private (wire: the message
     *  object; Anthropic: AnthropicSegment or null; Responses:
     *  List of items; Anthropic system: String or null) and is
     *  never handed to a caller directly: assembly deep-copies
     *  out of it, so payload mutation cannot poison the cache. */
    private interface SegmentConverter {
        Object convert(Object raw) throws Exception;
    }

    private static final class CachedSegment {
        /** The exact work-array element this entry converted. */
        final Object source;
        /** Structural fingerprint of source at conversion time;
         *  null when the message is uncacheable (too deep, too
         *  many nodes, or a mutable non-JSON leaf), in which
         *  case it reconverts every round. */
        final List<Object> fingerprint;
        final Object segment;

        CachedSegment(Object source, List<Object> fingerprint,
                      Object segment) {
            this.source = source;
            this.fingerprint = fingerprint;
            this.segment = segment;
        }
    }

    /** Entries aligned by work-array index. */
    private static final class PrefixCache {
        final ArrayList<CachedSegment> entries = new ArrayList<>();
    }

    /** Anthropic segment before same-role merging: merging is an
     *  assembly step over segments, because whether a message
     *  merges depends on its predecessor, while its blocks do
     *  not. Caching pre-merge blocks keeps an appended tool
     *  result from mutating the cached prefix it merges into. */
    private static final class AnthropicSegment {
        final String role;
        final JSONArray blocks;

        AnthropicSegment(String role, JSONArray blocks) {
            this.role = role;
            this.blocks = blocks;
        }
    }

    /**
     * Segments for every message in work, reusing the cached
     * prefix. A position hits only when the element is the same
     * object AND its fingerprint still matches, so in-place
     * edits (content replaced, image URL swapped, tool args
     * rewritten, nested part changed) and element replacement
     * both miss and reconvert exactly that message; neighbours
     * keep their entries because segments are per-message
     * independent (Anthropic merging happens at assembly).
     * Truncation drops the tail entries outright, releasing the
     * removed messages instead of resurrecting them if the
     * array later regrows with different content.
     */
    private List<Object> cachedSegments(PrefixCache cache,
                                        JSONArray work,
                                        SegmentConverter converter)
            throws Exception {
        int n = work.length();
        while (cache.entries.size() > n) {
            cache.entries.remove(cache.entries.size() - 1);
        }
        List<Object> segments = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            Object raw = work.opt(i);
            CachedSegment hit = i < cache.entries.size()
                    ? cache.entries.get(i) : null;
            if (hit != null && hit.source == raw
                    && hit.fingerprint != null
                    && fingerprintMatches(hit.fingerprint, raw)) {
                segments.add(hit.segment);
                continue;
            }
            // Fingerprint first: it describes the state being
            // converted, so a mutation landing mid-conversion
            // mismatches next round and reconverts instead of
            // being silently adopted as the cached state.
            List<Object> fingerprint = fingerprintOf(raw);
            Object segment = converter.convert(raw);
            CachedSegment entry =
                    new CachedSegment(raw, fingerprint, segment);
            if (i < cache.entries.size()) cache.entries.set(i, entry);
            else cache.entries.add(entry);
            segments.add(segment);
        }
        return segments;
    }

    /** Depth/node caps for fingerprinting. Past them the
     *  message is uncacheable rather than risking unbounded
     *  recursion on a cyclic or pathological JSON tree. Real
     *  messages are a handful of levels and nodes. */
    private static final int MAX_FINGERPRINT_DEPTH = 64;
    private static final int MAX_FINGERPRINT_NODES = 65536;

    /**
     * Exact structural fingerprint as a flat preorder token
     * list: container identity + size, then key identities and
     * child subtrees; leaves by identity. Identity is exact
     * here, not a hash: Strings/Numbers/Booleans are immutable,
     * so the same leaf object cannot have changed content, and
     * any replacement (even with equal text, e.g. an edited
     * message or a swapped image data URI) is a different
     * object and misses. That also keeps validation O(nodes)
     * with no character scanning, so a multi-MB image string
     * costs one reference compare per round, not a re-hash.
     * Key order is part of the fingerprint; a reorder misses
     * and reconverts, which is safe. Returns null when
     * uncacheable (caps exceeded, or a mutable non-JSON leaf
     * whose in-place mutation identity could not detect).
     */
    private static List<Object> fingerprintOf(Object root) {
        List<Object> tokens = new ArrayList<>();
        int[] nodes = {0};
        return fingerprintInto(root, 0, tokens, nodes) ? tokens : null;
    }

    private static boolean fingerprintInto(Object node, int depth,
                                           List<Object> tokens,
                                           int[] nodes) {
        if (++nodes[0] > MAX_FINGERPRINT_NODES) return false;
        if (node instanceof JSONObject) {
            if (depth > MAX_FINGERPRINT_DEPTH) return false;
            JSONObject obj = (JSONObject) node;
            tokens.add(obj);
            tokens.add(Integer.valueOf(obj.length()));
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                tokens.add(key);
                if (!fingerprintInto(obj.opt(key), depth + 1,
                        tokens, nodes)) return false;
            }
            return true;
        }
        if (node instanceof JSONArray) {
            if (depth > MAX_FINGERPRINT_DEPTH) return false;
            JSONArray array = (JSONArray) node;
            tokens.add(array);
            tokens.add(Integer.valueOf(array.length()));
            for (int i = 0; i < array.length(); i++) {
                if (!fingerprintInto(array.opt(i), depth + 1,
                        tokens, nodes)) return false;
            }
            return true;
        }
        if (!isImmutableLeaf(node)) return false;
        tokens.add(node);
        return true;
    }

    private static boolean fingerprintMatches(List<Object> tokens,
                                              Object root) {
        int[] cursor = {0};
        return fingerprintMatchInto(tokens, cursor, root, 0)
                && cursor[0] == tokens.size();
    }

    private static boolean fingerprintMatchInto(List<Object> tokens,
                                                int[] cursor,
                                                Object node, int depth) {
        if (depth > MAX_FINGERPRINT_DEPTH + 1
                || cursor[0] >= tokens.size()) return false;
        Object token = tokens.get(cursor[0]++);
        if (node instanceof JSONObject) {
            // A container where a leaf was cached (or a different
            // container object) mismatches on identity alone.
            if (token != node || cursor[0] >= tokens.size()) return false;
            Object size = tokens.get(cursor[0]++);
            JSONObject obj = (JSONObject) node;
            if (!(size instanceof Integer)
                    || ((Integer) size).intValue() != obj.length()) {
                return false;
            }
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if (cursor[0] >= tokens.size()
                        || tokens.get(cursor[0]++) != key) return false;
                if (!fingerprintMatchInto(tokens, cursor,
                        obj.opt(key), depth + 1)) return false;
            }
            return true;
        }
        if (node instanceof JSONArray) {
            if (token != node || cursor[0] >= tokens.size()) return false;
            Object size = tokens.get(cursor[0]++);
            JSONArray array = (JSONArray) node;
            if (!(size instanceof Integer)
                    || ((Integer) size).intValue() != array.length()) {
                return false;
            }
            for (int i = 0; i < array.length(); i++) {
                if (!fingerprintMatchInto(tokens, cursor,
                        array.opt(i), depth + 1)) return false;
            }
            return true;
        }
        return token == node;
    }

    private static boolean isImmutableLeaf(Object node) {
        return node == null || node == JSONObject.NULL
                || node instanceof String
                || node instanceof Boolean
                || node instanceof Character
                || node instanceof Byte || node instanceof Short
                || node instanceof Integer || node instanceof Long
                || node instanceof Float || node instanceof Double
                || node instanceof java.math.BigInteger
                || node instanceof java.math.BigDecimal;
    }

    /** Deep copy of a JSON tree; immutable leaves are shared.
     *  Iterative so a deeply nested tool-arg object cannot blow
     *  the stack here (payload serialization is the caller's
     *  existing recursion). This is what assembly hands out:
     *  mutating a returned payload never reaches the cache. */
    private static Object deepCopyJson(Object node) throws Exception {
        if (!(node instanceof JSONObject)
                && !(node instanceof JSONArray)) return node;
        Object rootCopy = node instanceof JSONObject
                ? new JSONObject() : new JSONArray();
        // Containers on the current path, for cycle detection:
        // a self-referencing tree must fail here instead of
        // looping forever (shared non-cyclic subtrees are fine,
        // they leave the path when their frame pops).
        java.util.Set<Object> path = java.util.Collections
                .newSetFromMap(new java.util.IdentityHashMap<>());
        path.add(node);
        ArrayDeque<Object[]> stack = new ArrayDeque<>();
        stack.push(new Object[]{node, rootCopy, null, 0});
        while (!stack.isEmpty()) {
            Object[] frame = stack.peek();
            Object src = frame[0];
            if (src instanceof JSONObject) {
                Iterator<String> keys = (Iterator<String>) frame[2];
                if (keys == null) {
                    keys = ((JSONObject) src).keys();
                    frame[2] = keys;
                }
                if (!keys.hasNext()) {
                    stack.pop();
                    path.remove(src);
                    continue;
                }
                String key = keys.next();
                Object child = ((JSONObject) src).opt(key);
                Object childCopy = shallowCopyJson(child);
                ((JSONObject) frame[1]).put(key,
                        childCopy == null ? JSONObject.NULL : childCopy);
                if (childCopy != child) {
                    if (!path.add(child)) {
                        throw new IllegalStateException(
                                "cyclic JSON message");
                    }
                    stack.push(new Object[]{child, childCopy, null, 0});
                }
            } else {
                JSONArray srcArray = (JSONArray) src;
                int index = (Integer) frame[3];
                if (index >= srcArray.length()) {
                    stack.pop();
                    path.remove(src);
                    continue;
                }
                frame[3] = index + 1;
                Object child = srcArray.opt(index);
                Object childCopy = shallowCopyJson(child);
                ((JSONArray) frame[1]).put(childCopy);
                if (childCopy != child) {
                    if (!path.add(child)) {
                        throw new IllegalStateException(
                                "cyclic JSON message");
                    }
                    stack.push(new Object[]{child, childCopy, null, 0});
                }
            }
        }
        return rootCopy;
    }

    /** Empty container for containers, the leaf itself otherwise;
     *  identity change signals "needs filling" to deepCopyJson. */
    private static Object shallowCopyJson(Object node) {
        if (node instanceof JSONObject) return new JSONObject();
        if (node instanceof JSONArray) return new JSONArray();
        return node;
    }

    /** One message as it goes on the wire for chat/completions:
     *  local fields stripped, everything else deep-copied so
     *  the cached segment shares no container with the source
     *  history (previously unmarked messages were shared by
     *  reference into the payload). */
    private static Object wireMessage(Object raw) throws Exception {
        if (!(raw instanceof JSONObject)) return raw;
        JSONObject m = (JSONObject) raw;
        if (!hasLocalField(m)) return deepCopyJson(m);
        JSONObject copy = new JSONObject();
        Iterator<String> keys = m.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (TOOL_IMAGE_MARKER.equals(key)
                    || key.startsWith("_")) continue;
            Object value = deepCopyJson(m.opt(key));
            copy.put(key, value == null ? JSONObject.NULL : value);
        }
        return copy;
    }

    private JSONArray wireMessages(JSONArray work) throws Exception {
        JSONArray out = new JSONArray();
        for (Object segment : cachedSegments(
                wireCache, work, AiClient::wireMessage)) {
            out.put(deepCopyJson(segment));
        }
        return out;
    }

    // ---------- chat with tool loop ----------

    private static final class RoundResult {
        String content = "";
        String reasoning = "";
        List<JSONObject> toolCalls = new ArrayList<>();
        int promptTokens = -1;
        int completionTokens = -1;
        int cachedTokens = -1;
        /** Stream ended abnormally (drop / truncated tool call):
         *  the turn must auto-continue instead of ending here. */
        boolean dropped;
        String streamErrorMessage = "";
        boolean incomplete;
        /** Why a dropped round was cut: "length" (token limit),
         *  "badcall" (tool arguments incomplete) or "" (stream
         *  drop). The auto-continue prompt must name the real
         *  cause: telling the model "network dropped" after a
         *  length cut or a malformed tool call misleads it
         *  (vc360 mock audit). */
        String dropReason = "";
        boolean terminal;
        boolean fatalError;
        String reasoningSource = "";
        /** Anthropic thinking-block signature, replayed verbatim. */
        String thinkingSignature = "";
        /** Raw Responses reasoning items (JSON array text) for replay. */
        String responsesReasoning = "";
    }

    /** HTTP failure carrying its status for retry decisions. */
    private static final class HttpStatusException extends Exception {
        final int code;
        HttpStatusException(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    /** Backoff that wakes within 100ms of a stop tap instead of
     *  sleeping out the full 1.5/4/9s with WakeLock held. */
    private void sleepCancellable(long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (!cancelled) {
            long left = end - System.currentTimeMillis();
            if (left <= 0) return;
            Thread.sleep(Math.min(100, left));
        }
    }

    private static boolean retryable(Throwable e) {
        if (isConnectionError(e)) return true;
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof HttpStatusException) {
                int c = ((HttpStatusException) t).code;
                return c == 408 || c == 429 || c >= 500;
            }
        }
        return false;
    }

    /**
     * One round with transient-failure retries (connection drop,
     * 408/429/5xx) and backoff. A round that already streamed
     * visible content is never replayed (duplication); mid-stream
     * drops are handled by auto-continue in chat() instead.
     * Cancellation during backoff surfaces as CancelledException
     * so every caller settles the same way (vc360: the nudge
     * round after a silent tool result bypassed this and one
     * gateway hiccup killed the whole turn).
     */
    private RoundResult requestWithRetries(JSONArray work,
            JSONArray tools, Callback cb) throws Exception {
        for (int attempt = 0; ; attempt++) {
            streamedThisRound = 0;
            try {
                return requestRound(work, tools, cb);
            } catch (CancelledException
                    | ToolsUnsupportedException e) {
                throw e;
            } catch (Exception e) {
                // Walk causes: a wrapped timeout must get the
                // same retry-once treatment, not four 90s waits.
                boolean timeout = false;
                for (Throwable t = e; t != null; t = t.getCause()) {
                    if (t instanceof java.net.SocketTimeoutException) {
                        timeout = true;
                        break;
                    }
                }
                if (cancelled || streamedThisRound > 0
                        || attempt >= 3 || !retryable(e)
                        || (timeout && attempt >= 1)) {
                    // First-byte timeouts retry once, then
                    // surface a clear error in-chat instead
                    // of four silent 45s waits.
                    if (timeout) throw new Exception(
                            "AI 接口长时间没有返回内容"
                            + "（已自动重试一次），"
                            + "可能是模型思考太久或网关卡住，"
                            + "换个模型或稍后重试。");
                    throw e;
                }
                sleepCancellable(attempt == 0 ? 1500
                        : attempt == 1 ? 4000 : 9000);
                if (cancelled) throw new CancelledException("");
            }
        }
    }

    public void chat(JSONArray messages, JSONArray toolsOrNull,
                     ToolExecutor exec, Callback cb) {
        // Never reset cancelled here: a stop tapped before chat()
        // entered must still stop this turn. Each turn gets a
        // fresh AiClient, so the flag starts false anyway.
        if (cancelled) {
            finishCancelled(cb, new StringBuilder(), messages, "");
            return;
        }
        // Shallow array copy only: message objects are shared with
        // the caller's history (a serialize+reparse deep copy of a
        // long, image-carrying context was a multi-MB transient on
        // every send). The tool loop only appends new messages and
        // stripReasoning copies-on-write the few existing ones it
        // changes, so shared messages are never mutated; wire
        // conversion deep-copies into the prefix cache instead of
        // sharing them into the payload.
        JSONArray work = new JSONArray();
        if (messages != null) {
            for (int i = 0; i < messages.length(); i++) {
                work.put(messages.opt(i));
            }
        }
        repairMissingToolResults(work);
        if (!configured()) {
            cb.onError("AI 未配置：先在设置里填供应商 Base URL 并选择模型");
            return;
        }
        if (provider == null || !provider.passReasoning
                || !reasoningEnabled()) {
            stripReasoning(work);
        }
        boolean useTools = toolsOrNull != null && toolsOrNull.length() > 0;
        StringBuilder fullText = new StringBuilder();
        int autoContinues = 0;
        try {
            for (int round = 0; round < MAX_ROUNDS; round++) {
                if (cancelled) {
                    finishCancelled(cb, fullText, work, "");
                    return;
                }
                JSONArray promptSnapshot = work;
                RoundResult r;
                try {
                    r = requestWithRetries(work,
                            useTools ? toolsOrNull : null, cb);
                } catch (CancelledException cancelledRound) {
                    finishCancelled(cb, fullText, work,
                            cancelledRound.partial);
                    return;
                }
                if (r.fatalError) {
                    fullText.append(r.content);
                    try { cb.onErrorHistory(work); } catch (Exception ignored) {}
                    cb.onError(r.streamErrorMessage.isEmpty()
                            ? "接口返回错误" : r.streamErrorMessage);
                    return;
                }
                if (r.dropped && autoContinues < 5 && !cancelled) {
                    // Truncated/filtered stream: tool calls in it
                    // are not confirmed complete, never execute
                    // them; auto-continue re-issues whole.
                    r.toolCalls.clear();
                    // Mid-stream drop: keep the partial text and
                    // ask the model to continue from the break
                    // point in the next round instead of ending
                    // the turn half-written.
                    autoContinues++;
                    fullText.append(r.content);
                    JSONObject partialMsg = new JSONObject();
                    partialMsg.put("role", "assistant");
                    partialMsg.put("content", r.content.isEmpty()
                            ? "（上一条回复未完整输出）" : r.content);
                    if (!r.reasoning.isEmpty()) {
                        partialMsg.put("reasoning_content", r.reasoning);
                    }
                    if (!r.thinkingSignature.isEmpty()) {
                        partialMsg.put("_thinking_signature",
                                r.thinkingSignature);
                    }
                    work.put(partialMsg);
                    JSONObject cont = new JSONObject();
                    cont.put("role", "user");
                    cont.put("content", "badcall".equals(r.dropReason)
                            ? "（上一条工具调用参数不完整，未执行）"
                                    + "请重新发起完整的工具调用，"
                                    + "参数必须是完整合法的 JSON；"
                                    + "不要重复已输出的内容。"
                            : "length".equals(r.dropReason)
                            ? "（上一条回复因长度上限被截断）"
                                    + "请从截断处继续，不要重复已输出的内容，"
                                    + "也不要提及这次截断。"
                            : "（网络中断，上一条回复被截断）"
                                    + "请从截断处继续，不要重复已输出的内容，"
                                    + "也不要提及这次中断。");
                    cont.put("_auto_continue", true);
                    work.put(cont);
                    reportUsage(r, promptSnapshot, cb);
                    sleepCancellable(1200);
                    continue;
                }
                if (!r.dropped) autoContinues = 0;
                else if (autoContinues >= 5) {
                    r.content = r.content
                            + "\n\n（回复多次中断，以上内容可能不完整）";
                }
                fullText.append(r.content);

                JSONObject assistant = new JSONObject();
                assistant.put("role", "assistant");
                assistant.put("content", r.content);
                // Persist reasoning for display regardless of the
                // pass-back switch: passReasoning only controls
                // whether it is sent to the model next round.
                // Gating storage on it made every thinking row
                // vanish when generation finished (Yue).
                if (!r.reasoning.isEmpty()) {
                    assistant.put("reasoning_content", r.reasoning);
                }
                if (!r.thinkingSignature.isEmpty()) {
                    assistant.put("_thinking_signature", r.thinkingSignature);
                }
                if (!r.responsesReasoning.isEmpty()) {
                    assistant.put("_responses_reasoning",
                            r.responsesReasoning);
                }
                if (!r.toolCalls.isEmpty()) {
                    JSONArray calls = new JSONArray();
                    for (int i = 0; i < r.toolCalls.size(); i++) {
                        JSONObject call = r.toolCalls.get(i);
                        if (call.optString("id", "").isEmpty()) {
                            call.put("id", "call_" + round + "_" + i);
                        }
                        calls.put(call);
                    }
                    assistant.put("tool_calls", calls);
                }
                work.put(assistant);
                markSnapshot(work);

                reportUsage(r, promptSnapshot, cb);

                if (r.toolCalls.isEmpty()) {
                    if (r.content.isEmpty() && round > 0) {
                        // Model went silent after a tool result
                        // (often a failed tool): nudge it once to
                        // handle the result instead of ending here.
                        JSONObject nudge = new JSONObject();
                        nudge.put("role", "user");
                        nudge.put("content", "工具已经返回结果（可能失败）。"
                                + "请根据结果继续处理：分析失败原因，"
                                + "修正后重试或换方法；实在无法完成就说明原因"
                                + "和下一步。不要空回复。");
                        // Synthetic prompt: never render as a
                        // fake user bubble (vc360 mock audit
                        // showed it verbatim in the history).
                        nudge.put("_auto_continue", true);
                        work.put(nudge);
                        // Same transient retry as a normal round
                        // (vc360 mock audit): a single 500 on the
                        // nudge used to kill the whole turn even
                        // though every tool had already succeeded.
                        RoundResult retry = requestWithRetries(work,
                                useTools ? toolsOrNull : null, cb);
                        fullText.append(retry.content);
                        JSONObject retryAssistant = new JSONObject();
                        retryAssistant.put("role", "assistant");
                        retryAssistant.put("content", retry.content);
                        if (!retry.reasoning.isEmpty()) {
                            retryAssistant.put("reasoning_content", retry.reasoning);
                        }
                        if (!retry.thinkingSignature.isEmpty()) {
                            retryAssistant.put("_thinking_signature",
                                    retry.thinkingSignature);
                        }
                        if (!retry.responsesReasoning.isEmpty()) {
                            retryAssistant.put("_responses_reasoning",
                                    retry.responsesReasoning);
                        }
                        if (!retry.toolCalls.isEmpty()) {
                            // The nudge worked and the model wants
                            // to keep calling tools (e.g. jump to
                            // the next page): do not swallow the
                            // calls and end the turn. Re-enter the
                            // normal tool loop with this round.
                            JSONArray retryCalls = new JSONArray();
                            for (int i = 0; i < retry.toolCalls.size(); i++) {
                                JSONObject call = retry.toolCalls.get(i);
                                if (call.optString("id", "").isEmpty()) {
                                    call.put("id", "call_" + round
                                            + "_nudge_" + i);
                                }
                                retryCalls.put(call);
                            }
                            retryAssistant.put("tool_calls", retryCalls);
                            work.put(retryAssistant);
                            reportUsage(retry, work, cb);
                            r = retry;
                        } else {
                            work.put(retryAssistant);
                            reportUsage(retry, work, cb);
                            if (!retry.content.isEmpty()
                                    || fullText.length() > 0) {
                                cb.onDone(fullText.toString(), work);
                                return;
                            }
                        }
                    }
                    if (r.toolCalls.isEmpty()) {
                        if (r.content.isEmpty() && fullText.length() == 0) {
                            cb.onError("接口没有返回内容，检查模型名是否正确");
                            return;
                        }
                        cb.onDone(fullText.toString(), work);
                        return;
                    }
                    // else: nudge retry supplied tool calls; fall
                    // through into tool execution below.
                }

                // Image results are handed to the model as a user
                // multimodal message AFTER every tool message of
                // this round: a user message wedged between tool
                // results of one assistant turn is rejected by
                // strict OpenAI-compatible endpoints.
                List<JSONObject> pendingImageMsgs = new ArrayList<>();
                long roundImageChars = 0;
                for (JSONObject call : r.toolCalls) {
                    JSONObject fn = call.optJSONObject("function");
                    String name = fn == null ? "" : fn.optString("name", "");
                    String argsJson = fn == null ? "{}" : fn.optString("arguments", "{}");
                    if (argsJson == null || argsJson.trim().isEmpty()) argsJson = "{}";
                    cb.onToolCall(name, argsJson);
                    long toolStartedAt = System.currentTimeMillis();
                    String result;
                    boolean ok = true;
                    if (cancelled) {
                        result = "用户已停止生成，工具未执行";
                        ok = false;
                    } else if (exec == null) {
                        result = "工具不可用：" + name;
                        ok = false;
                    } else {
                        try {
                            JSONObject args;
                            try {
                                args = new JSONObject(argsJson);
                            } catch (Exception badJson) {
                                args = new JSONObject();
                                args.put("_raw", argsJson);
                            }
                            result = exec.execute(name, args);
                            if (result == null) result = "";
                        } catch (Exception e) {
                            result = "工具执行失败：" + messageOf(e);
                            ok = false;
                        }
                    }
                    cb.onToolResult(name, result, ok);
                    JSONObject toolMsg = new JSONObject();
                    toolMsg.put("role", "tool");
                    toolMsg.put("tool_call_id", call.optString("id", ""));
                    toolMsg.put("name", name);
                    toolMsg.put("_tool_ms", Math.max(0,
                            System.currentTimeMillis() - toolStartedAt));
                    // Image payloads (image:{...} / images:[...])
                    // never ride inside the tool message as base64
                    // text: that would blow up the context as raw
                    // characters. The tool content keeps a short
                    // placeholder; the pixels follow as a real
                    // multimodal user message so the model sees them.
                    List<ToolImage> images = parseToolImages(result);
                    String modelResult = stripToolImageData(result);
                    if (!ok || result.contains("\"ok\":false")
                            || result.contains("失败")) {
                        modelResult = modelResult + "\n[提示] 工具失败不要结束对话："
                                + "分析原因后修正参数重试、换其他工具，"
                                + "或向用户说明原因和下一步。";
                    }
                    toolMsg.put("content", modelResult);
                    work.put(toolMsg);
                    markSnapshot(work);
                    if (!images.isEmpty()) {
                        // Per-result cap exists in parseToolImages;
                        // aggregate per round too, or many calls
                        // each under the cap blow the context.
                        long imgChars = 0;
                        for (ToolImage im : images) {
                            imgChars += im.base64.length();
                        }
                        if (roundImageChars + imgChars
                                <= MAX_TOOL_IMAGE_CHARS) {
                            roundImageChars += imgChars;
                            pendingImageMsgs.add(
                                    toolImageMessage(name, images));
                        }
                    }
                }
                for (JSONObject imageMsg : pendingImageMsgs) {
                    work.put(imageMsg);
                }
                if (cancelled) {
                    finishCancelled(cb, fullText, work, "");
                    return;
                }
                if (round == MAX_ROUNDS - 1) {
                    // Tool round-trip cap hit: one last no-tools
                    // round so the model reports progress / failure
                    // instead of the conversation just stopping.
                    try {
                        JSONObject nudge = new JSONObject();
                        nudge.put("role", "user");
                        nudge.put("content", "工具调用轮次已达上限。"
                                + "请根据已有工具结果汇报进展：完成了什么、"
                                + "失败在哪、下一步建议。不要再调用工具。");
                        nudge.put("_auto_continue", true);
                        work.put(nudge);
                        RoundResult last = requestRound(work, null, cb);
                        fullText.append(last.content);
                        JSONObject lastAssistant = new JSONObject();
                        lastAssistant.put("role", "assistant");
                        lastAssistant.put("content", last.content);
                        if (!last.reasoning.isEmpty()) {
                            lastAssistant.put("reasoning_content", last.reasoning);
                        }
                        work.put(lastAssistant);
                        reportUsage(last, work, cb);
                    } catch (Exception summaryFailed) {
                        // Never end silently at the cap (vc360):
                        // the user must see the turn stopped here
                        // and why there is no summary.
                        String capNote = "\n\n（工具调用轮次已达上限，"
                                + "汇报生成失败："
                                + friendlyError(summaryFailed) + "）";
                        fullText.append(capNote);
                        JSONObject capAssistant = new JSONObject();
                        capAssistant.put("role", "assistant");
                        capAssistant.put("content", capNote.trim());
                        work.put(capAssistant);
                    }
                    cb.onDone(fullText.toString(), work);
                    return;
                }
            }
        } catch (CancelledException e) {
            finishCancelled(cb, fullText, work, e.partial);
        } catch (ToolsUnsupportedException e) {
            cb.onError("TOOLS_UNSUPPORTED:" + e.getMessage());
        } catch (Exception e) {
            if (cancelled) {
                finishCancelled(cb, fullText, work, "");
            } else {
                try { cb.onErrorHistory(work); } catch (Exception ignored) {}
                cb.onError(friendlyError(e));
            }
        }
    }

    /**
     * Cancellation keeps whatever text already streamed: it is appended
     * as a plain assistant message so the conversation can continue,
     * then onDone fires as the terminal callback.
     */
    private static void stripReasoning(JSONArray messages) {
        if (messages == null) return;
        for (int i = 0; i < messages.length(); i++) {
            JSONObject m = messages.optJSONObject(i);
            // Assistant messages carrying tool_calls keep their
            // reasoning regardless of the pass-back switch:
            // DeepSeek-class providers 400 when a tool round's
            // reasoning_content is dropped, and Anthropic signed
            // thinking must replay with its tool_use.
            boolean signedToolThinking = m != null
                    && m.optJSONArray("tool_calls") != null
                    && m.optJSONArray("tool_calls").length() > 0;
            if (m != null && !signedToolThinking
                    && (m.has("reasoning_content")
                    || m.has("reasoning"))) {
                // Copy-on-write: work shares message objects with
                // the stored history, which keeps its reasoning.
                try {
                    messages.put(i, AiStore.shallowCopy(m,
                            "reasoning_content", "reasoning"));
                } catch (Exception ignored) {
                }
            }
        }
    }


    private void finishCancelled(Callback cb, StringBuilder fullText,
                                 JSONArray work, String partial) {
        markSnapshot(work);
        try {
            if (partial != null && !partial.isEmpty()) {
                fullText.append(partial);
                JSONObject assistant = new JSONObject();
                assistant.put("role", "assistant");
                assistant.put("content", partial);
                work.put(assistant);
            }
        } catch (Exception ignored) {
        }
        cb.onDone(fullText.toString(), work);
    }

    private void reportUsage(RoundResult r, JSONArray promptMessages, Callback cb) {
        // Token counts come ONLY from the provider's usage object
        // (OpenAI-compatible stream_options.include_usage, or the
        // Responses/whole-JSON usage). No usage returned = no
        // count recorded or displayed; never estimate and pass it
        // off as usage. Each tool round reports its own usage and
        // the caller accumulates across rounds.
        if (r.promptTokens < 0 && r.completionTokens < 0) {
            cb.onUsage(0, 0, 0, false);
            return;
        }
        int prompt = Math.max(0, r.promptTokens);
        int completion = Math.max(0, r.completionTokens);
        int cached = Math.max(0, r.cachedTokens);
        if (store != null) store.addUsage(prompt, completion, false);
        cb.onUsage(prompt, completion, cached, false);
    }

    /** Rough token estimate from character count (CJK-heavy text runs
     *  denser than English; chars/2 is a middle-ground guess). */
    static int estimateTokens(int chars) {
        if (chars <= 0) return 0;
        return Math.max(1, (chars + 1) / 2);
    }

    private static final class CancelledException extends Exception {
        final String partial;
        CancelledException(String partial) {
            super("cancelled");
            this.partial = partial == null ? "" : partial;
        }
    }

    private static final class ToolsUnsupportedException extends Exception {
        ToolsUnsupportedException(String message) {
            super(message);
        }
    }

    /**
     * One streaming request. Retries once without stream_options when
     * the endpoint rejects that field, and once as a plain non-stream
     * parse when the endpoint ignores stream=true and returns JSON.
     */
    private RoundResult requestRound(JSONArray work, JSONArray tools,
                                     Callback cb) throws Exception {
        if (cancelled) throw new CancelledException("");
        boolean includeUsage = true;
        boolean includeEffort = true;
        boolean includeDisable = true;
        AiStore.ModelConfig cfg0 = modelConfig();
        int anthropicCap = cfg0 != null && cfg0.contextLength > 0
                ? Math.max(4096, Math.min(32768,
                        cfg0.contextLength / 2))
                : 32768;
        while (true) {
            JSONObject payload = new JSONObject();
            payload.put("model", model);
            payload.put("stream", true);
            if (anthropicApi()) {
                payload.put("max_tokens", anthropicCap);
                String system = anthropicSystem(work);
                if (!system.isEmpty()) payload.put("system", system);
                payload.put("messages", anthropicMessages(work));
                if (tools != null) {
                    if (cachedToolsSrc != tools
                            || cachedToolsLen != tools.length()
                            || cachedAnthropicTools == null) {
                        cachedToolsSrc = tools;
                        cachedToolsLen = tools.length();
                        cachedAnthropicTools = anthropicTools(tools);
                        cachedResponsesTools = null;
                    }
                    payload.put("tools", cachedAnthropicTools);
                }
            } else if (responseApi()) {
                payload.put("input", responsesInput(work));
                if (tools != null) {
                    if (cachedToolsSrc != tools
                            || cachedToolsLen != tools.length()
                            || cachedResponsesTools == null) {
                        cachedToolsSrc = tools;
                        cachedToolsLen = tools.length();
                        cachedResponsesTools = responsesTools(tools);
                        cachedAnthropicTools = null;
                    }
                    payload.put("tools", cachedResponsesTools);
                }
            } else {
                payload.put("messages", wireMessages(work));
                if (includeUsage) {
                    JSONObject options = new JSONObject();
                    options.put("include_usage", true);
                    payload.put("stream_options", options);
                }
                if (tools != null) {
                    payload.put("tools", tools);
                    payload.put("tool_choice", "auto");
                }
            }
            if (store != null && reasoningEnabled()) {
                if (includeEffort) {
                    int depth = store.thinkingDepth();
                    String effort = depth < 25 ? "low"
                            : depth < 60 ? "medium" : "high";
                    if (responseApi()) {
                        JSONObject reasoning = new JSONObject();
                        reasoning.put("effort", effort);
                        payload.put("reasoning", reasoning);
                        // Stateless tool rounds must replay the
                        // reasoning item; encrypted_content is the
                        // only portable form of it.
                        payload.put("include", new JSONArray()
                                .put("reasoning.encrypted_content"));
                    } else if (anthropicApi()) {
                        JSONObject thinking = new JSONObject();
                        thinking.put("type", "enabled");
                        int budget = "low".equals(effort) ? 1024
                                        : "medium".equals(effort) ? 4096 : 8192;
                        budget = Math.max(1024,
                                Math.min(budget, anthropicCap - 1024));
                        thinking.put("budget_tokens", budget);
                        payload.put("thinking", thinking);
                        payload.put("max_tokens", anthropicCap);
                    } else {
                        payload.put("reasoning_effort", effort);
                    }
                }
            } else if (includeDisable && responseApi()) {
                JSONObject reasoning = new JSONObject();
                reasoning.put("effort", "none");
                payload.put("reasoning", reasoning);
            } else if (includeDisable && !anthropicApi()) {
                // Thinking switch off must actually stop the model
                // thinking, not just hide it: previously no param
                // was sent, reasoning models streamed minutes of
                // reasoning_content that emitReasoning dropped,
                // so the reply looked blank/non-streaming until
                // content finally arrived (Yue, real device).
                // Cover the common gateway conventions; a 400
                // naming any of them retries without them below.
                payload.put("enable_thinking", false);
                JSONObject thinking = new JSONObject();
                thinking.put("type", "disabled");
                payload.put("thinking", thinking);
                JSONObject kwargs = new JSONObject();
                kwargs.put("enable_thinking", false);
                payload.put("chat_template_kwargs", kwargs);
            }
            applyCustomBody(payload);

            HttpURLConnection conn = connect(chatUrl(), "POST");
            // First-byte deadline: a gateway that accepts the
            // request then goes silent used to hang the turn for
            // the full 300s read timeout with a blank reply.
            // 45s to response headers; readStream then relaxes
            // to a 120s idle timeout once data is flowing.
            conn.setReadTimeout(90_000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Accept", "text/event-stream");
            // No gzip / proxy buffering: tokens must arrive (and render)
            // one by one, not in decompressed batches.
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setRequestProperty("X-Accel-Buffering", "no");
            current = conn;
            try {
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(payload.toString().getBytes(StandardCharsets.UTF_8));
                }
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    String body = readAll(conn, code);
                    String lower = body.toLowerCase(Locale.US);
                    if (includeUsage && code == 400
                            && (lower.contains("stream_options")
                                    || lower.contains("include_usage"))) {
                        includeUsage = false;
                        continue;
                    }
                    if (includeEffort && code == 400
                            && (lower.contains("reasoning")
                                    || lower.contains("thinking")
                                    || lower.contains("budget_tokens"))) {
                        includeEffort = false;
                        continue;
                    }
                    if (includeDisable && code == 400
                            && (lower.contains("enable_thinking")
                                    || lower.contains("thinking")
                                    || lower.contains("reasoning")
                                    || lower.contains(
                                            "chat_template"))) {
                        includeDisable = false;
                        continue;
                    }
                    if (anthropicApi() && code == 400
                            && lower.contains("max_tokens")
                            && anthropicCap > 4096) {
                        anthropicCap = Math.max(4096,
                                anthropicCap / 2);
                        continue;
                    }
                    if (tools != null && code == 400
                            && (lower.contains("tool") || lower.contains("function"))) {
                        throw new ToolsUnsupportedException(friendly(code, body));
                    }
                    throw new HttpStatusException(code, friendly(code, body));
                }
                return readStream(conn, cb);
            } catch (CancelledException | ToolsUnsupportedException e) {
                throw e;
            } catch (Exception e) {
                if (cancelled) throw new CancelledException("");
                throw e;
            } finally {
                current = null;
                conn.disconnect();
            }
        }
    }

    /**
     * Block line reader for the SSE stream (300 hot-path
     * batch 3): BufferedReader.read() is synchronized per
     * char, so a long stream paid one locked virtual call
     * per character. This fills an 8k char block per read
     * and appends whole runs between \r/\n. Semantics are
     * the old readBoundedLine's exactly: \r dropped
     * anywhere, \n ends the line, EOF returns the partial
     * line if any char was seen (even a lone \r), null at
     * clean EOF, and a line over 8M chars throws.
     */
    private static final class LineReader300 {
        private final BufferedReader reader;
        private final char[] buf = new char[8192];
        private int pos;
        private int len;
        // Reused across lines (302 hot-path batch 5): a
        // fresh StringBuilder (16-char array, grown by
        // copying) was allocated per SSE chunk. Sequential
        // single-thread use only, as before; an oversized
        // line's capacity is dropped instead of retained
        // for the rest of the stream.
        private StringBuilder line302 = new StringBuilder(256);

        LineReader300(BufferedReader reader) {
            this.reader = reader;
        }

        String readLine300() throws Exception {
            if (line302.capacity() > 65536) {
                line302 = new StringBuilder(256);
            }
            line302.setLength(0);
            StringBuilder line = line302;
            boolean any = pos < len;
            while (true) {
                if (pos >= len) {
                    len = reader.read(buf);
                    pos = 0;
                    if (len < 0) {
                        len = 0;
                        return any ? line.toString() : null;
                    }
                    if (len == 0) continue;
                    any = true;
                }
                int runStart = pos;
                while (pos < len) {
                    char c = buf[pos];
                    if (c == '\n' || c == '\r') break;
                    pos++;
                }
                if (pos > runStart) {
                    line.append(buf, runStart, pos - runStart);
                    if (line.length() > 8_000_000) {
                        throw new java.io.IOException(
                                "响应单行过大，已中止读取");
                    }
                }
                if (pos < len) {
                    char c = buf[pos++];
                    if (c == '\n') return line.toString();
                    // \r: dropped, keep scanning this line.
                }
            }
        }
    }

    private RoundResult readStream(HttpURLConnection conn, Callback cb) throws Exception {
        RoundResult result = new RoundResult();
        StringBuilder content = new StringBuilder();
        StringBuilder reasoningAll = new StringBuilder();
        TreeMap<Integer, JSONObject> callsByIndex = new TreeMap<>();
        StringBuilder raw = new StringBuilder();
        boolean sawSse = false;
        boolean sawDone = false;
        boolean streamError = false;
        boolean anthropic300 = false;
        boolean responses300 = false;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                conn.getInputStream(), StandardCharsets.UTF_8), 8192)) {
            String line;
            LineReader300 lineReader300 = new LineReader300(reader);
            // Protocol kind is fixed by the request that opened
            // this stream (300 batch 3): anthropicApi()/
            // responseApi() re-lowercased the protocol string
            // on every chunk.
            anthropic300 = anthropicApi();
            responses300 = !anthropic300 && provider != null
                    && provider.responseApi;
            long streamChars = 0;
            StringBuilder pendingData = new StringBuilder();
            boolean fromPending = false;
            boolean firstLine = true;
            while ((line = lineReader300.readLine300()) != null) {
                streamChars += line.length() + 1L;
                if (streamChars > MAX_STREAM_CHARS) {
                    throw new java.io.IOException(
                            "响应过大（上限 32MB），已中止读取");
                }
                if (firstLine) {
                    firstLine = false;
                    conn.setReadTimeout(120_000);
                }
                if (cancelled) throw new CancelledException(content.toString());
                if (!sawSse) raw.append(line).append('\n');
                String data;
                if (line.startsWith("data:")) {
                    // Fast path (300 batch 3): the common SSE
                    // line needed no trim+BOM-strip copy of the
                    // whole line before the same substring+trim.
                    fromPending = false;
                    sawSse = true;
                    // One substring, not substring+trim copies
                    // (302): trim bounds are chars <= ' '.
                    int ds302 = 5;
                    int de302 = line.length();
                    while (ds302 < de302
                            && line.charAt(ds302) <= ' ') {
                        ds302++;
                    }
                    while (de302 > ds302
                            && line.charAt(de302 - 1) <= ' ') {
                        de302--;
                    }
                    data = line.substring(ds302, de302);
                } else {
                    String trimmed = Io.stripBom(line.trim());
                    fromPending = false;
                    if (trimmed.isEmpty()) {
                        if (pendingData.length() == 0) continue;
                        trimmed = "data:" + pendingData.toString();
                        pendingData.setLength(0);
                        fromPending = true;
                    }
                    if (!trimmed.startsWith("data:")) continue;
                    sawSse = true;
                    data = trimmed.substring(5).trim();
                }
                if (data.equals("[DONE]")) { if (pendingData.length() > 0) streamError = true; sawDone = true; break; }
                if (data.isEmpty()) continue;
                JSONObject chunk;
                try {
                    chunk = new JSONObject(data);
                    // vc374: a standalone-valid line supersedes
                    // any half-joined pending event; leaving
                    // it dispatched a stale duplicate at the
                    // blank line / flagged [DONE] as error.
                    if (pendingData.length() > 0 && !fromPending) {
                        pendingData.setLength(0);
                    }
                } catch (Exception ignored) {
                    if (fromPending) {
                        // Bad event dispatched at blank line: drop
                        // it, never poison the next event.
                        streamError = true;
                        continue;
                    }
                    // SSE allows one event split over several
                    // data: lines; join until JSON parses.
                    if (pendingData.length() > 0) pendingData.append('\n');
                    pendingData.append(data);
                    try {
                        chunk = new JSONObject(pendingData.toString());
                        pendingData.setLength(0);
                    } catch (Exception stillBad) {
                        if (pendingData.length() > 1000000) {
                            pendingData.setLength(0);
                        }
                        continue;
                    }
                }
                applyUsage(chunk, result);
                JSONObject chunkError = chunk.optJSONObject("error");
                if (chunkError != null) {
                    result.fatalError = true;
                    result.terminal = true;
                    result.streamErrorMessage =
                            chunkError.optString("message", "stream error");
                    if (content.length() == 0 && callsByIndex.isEmpty()) {
                        throw new java.io.IOException(
                                result.streamErrorMessage);
                    }
                    // vc374: fatal error chunk ends the round;
                    // continuing waited out the 120s idle
                    // timeout on a keep-alive gateway.
                    break;
                }
                if (anthropic300) {
                    parseAnthropicEvent(chunk, result, content, reasoningAll,
                            callsByIndex, cb);
                    if (result.terminal) break;
                    continue;
                }
                if (responses300) {
                    parseResponsesEvent(chunk, result, content, reasoningAll,
                            callsByIndex, cb);
                    if (result.terminal) break;
                    continue;
                }
                JSONArray choices = chunk.optJSONArray("choices");
                if (choices == null || choices.length() == 0) continue;
                JSONObject choice = choices.optJSONObject(0);
                if (choice == null) continue;
                String finish = choice.optString("finish_reason", "");
                if (!choice.isNull("finish_reason") && !finish.isEmpty()) {
                    if ("length".equals(finish)
                            || "content_filter".equals(finish)) {
                        // Truncated by token limit: auto-continue
                        // instead of ending mid-answer.
                        result.incomplete = true;
                    } else if ("error".equals(finish)) {
                        streamError = true;
                    } else {
                        sawDone = true;
                        // Usage usually follows immediately; do not
                        // wait the full idle timeout if the gateway
                        // keeps the connection open without [DONE].
                        conn.setReadTimeout(2000);
                    }
                }
                JSONObject delta = choice.optJSONObject("delta");
                if (delta == null) delta = choice.optJSONObject("message");
                if (delta == null) continue;
                String reasoning = optText(delta, "reasoning_content");
                if (reasoning.isEmpty()) reasoning = optText(delta, "reasoning");
                if (reasoning.isEmpty()) reasoning = optText(delta, "reasoning_text");
                if (reasoning.isEmpty()) reasoning = optText(delta, "thinking");
                if (!reasoning.isEmpty()) {
                    reasoningAll.append(reasoning);
                    emitReasoning(cb, reasoning);
                }
                String token = deltaText(delta);
                if (!token.isEmpty()) {
                    content.append(token);
                    emitToken(cb, token);
                }
                JSONArray fragments = delta.optJSONArray("tool_calls");
                if (fragments != null) mergeToolFragments(callsByIndex, fragments);
            }
        } catch (CancelledException e) {
            flushToolArguments(callsByIndex.values());
            throw e;
        } catch (Exception e) {
            flushToolArguments(callsByIndex.values());
            if (cancelled) throw new CancelledException(content.toString());
            if (sawDone || result.terminal) {
                // Terminal already received; keep-alive timeout
                // after completion is not a truncation.
            } else if (content.length() == 0 && callsByIndex.isEmpty()
                    && reasoningAll.length() == 0) throw e;
            // Mid-stream drop after partial content: keep what
            // arrived and flag it so the caller auto-continues
            // instead of treating the truncation as the end.
            if (!sawDone && !result.terminal) streamError = true;
        }
        if (!sawSse && content.length() == 0 && callsByIndex.isEmpty()) {
            parseWholeJson(raw.toString(), result, content, reasoningAll, callsByIndex, cb);
        }
        result.content = content.toString();
        result.reasoning = reasoningAll.toString();
        flushToolArguments(callsByIndex.values());
        result.toolCalls = new ArrayList<>(callsByIndex.values());
        // Truncated tool calls (arguments cut mid-JSON by a drop)
        // must not execute: drop them and auto-continue so the
        // model re-issues the call whole.
        boolean badCall = false;
        for (JSONObject call : result.toolCalls) {
            JSONObject fn = call.optJSONObject("function");
            String name = fn == null ? "" : fn.optString("name", "");
            String args = fn == null ? "" : fn.optString("arguments", "");
            if (name.isEmpty() || (fn != null && fn.optBoolean("_args_too_large"))) { badCall = true; break; }
            if (!args.trim().isEmpty()) {
                try { new JSONObject(args); }
                catch (Exception bad) { badCall = true; break; }
            }
        }
        if (badCall) {
            result.toolCalls.clear();
            result.dropReason = "badcall";
        } else if (result.incomplete) {
            result.dropReason = "length";
        }
        if (sawSse && (responses300 || anthropic300)
                && !result.terminal) result.incomplete = true;
        result.dropped = (result.incomplete && !result.fatalError)
                || (sawSse && (streamError || badCall
                || (!sawDone && !responses300 && !anthropic300
                        && (content.length() > 0
                                || !callsByIndex.isEmpty()))));
        if (result.dropped && !result.toolCalls.isEmpty()
                && !badCall && !streamError && !result.incomplete
                && !result.fatalError) {
            // Clean close with complete tool calls but no DONE
            // marker (some gateways): the calls are whole, run
            // them; only text truncation needs auto-continue.
            result.dropped = false;
        }
        return result;
    }


    // ---------- Anthropic Messages API ----------

    /** System-text contribution of one message, or null. */
    private static Object anthropicSystemSegment(Object raw) {
        if (!(raw instanceof JSONObject)) return null;
        JSONObject m = (JSONObject) raw;
        if (!"system".equals(m.optString("role", ""))) return null;
        String text = deltaText(m);
        return text.isEmpty() ? null : text;
    }

    private String anthropicSystem(JSONArray work) throws Exception {
        List<Object> segments = cachedSegments(anthropicSystemCache,
                work, AiClient::anthropicSystemSegment);
        // Segments are identity-stable across cache hits, so an
        // unchanged system prefix reuses the assembled string
        // instead of re-concatenating it every round/retry.
        if (cachedSystemText != null && cachedSystemSegments != null
                && cachedSystemSegments.size() == segments.size()) {
            boolean same = true;
            for (int i = 0; i < segments.size(); i++) {
                if (cachedSystemSegments.get(i) != segments.get(i)) {
                    same = false;
                    break;
                }
            }
            if (same) return cachedSystemText;
        }
        StringBuilder sb = new StringBuilder();
        for (Object segment : segments) {
            if (segment == null) continue;
            if (sb.length() > 0) sb.append("\n\n");
            sb.append((String) segment);
        }
        cachedSystemSegments = new ArrayList<>(segments);
        cachedSystemText = sb.toString();
        return cachedSystemText;
    }

    private JSONArray anthropicMessages(JSONArray work) throws Exception {
        JSONArray out = new JSONArray();
        for (Object rawSegment : cachedSegments(
                anthropicCache, work, AiClient::anthropicSegment)) {
            if (rawSegment == null) continue;
            AnthropicSegment segment = (AnthropicSegment) rawSegment;
            // Anthropic requires alternating roles; merge
            // consecutive same-role segments (tool results +
            // image hand-backs) at assembly. Blocks are deep-
            // copied out of the cache, so merging an appended
            // segment never mutates a cached prefix entry.
            JSONObject prev = out.length() == 0 ? null
                    : out.optJSONObject(out.length() - 1);
            JSONArray target;
            if (prev != null
                    && segment.role.equals(prev.optString("role"))) {
                target = prev.optJSONArray("content");
            } else {
                JSONObject item = new JSONObject();
                item.put("role", segment.role);
                target = new JSONArray();
                item.put("content", target);
                out.put(item);
            }
            for (int j = 0; j < segment.blocks.length(); j++) {
                target.put(deepCopyJson(segment.blocks.opt(j)));
            }
        }
        return out;
    }

    /** One message -> pre-merge Anthropic blocks, or null for
     *  system/empty/non-object messages. A tool result is a
     *  user segment, matching the merge it used to do inline. */
    private static Object anthropicSegment(Object raw) throws Exception {
        if (!(raw instanceof JSONObject)) return null;
        JSONObject m = (JSONObject) raw;
        String role = m.optString("role", "user");
        if ("system".equals(role)) return null;
        JSONArray blocks = new JSONArray();
        if ("tool".equals(role)) {
            JSONObject block = new JSONObject();
            block.put("type", "tool_result");
            block.put("tool_use_id", m.optString("tool_call_id", ""));
            block.put("content", optText(m, "content"));
            blocks.put(block);
            return new AnthropicSegment("user", blocks);
        }
        // Anthropic extended thinking + tools: the thinking block
        // (with its signature) must be replayed verbatim before
        // tool_use in the same turn, or the API rejects the round.
        // Unsigned reasoning is never fabricated into a block.
        if ("assistant".equals(role)) {
            String sig = m.optString("_thinking_signature", "");
            String think = m.optString("reasoning_content", "");
            if (!sig.isEmpty() && !think.isEmpty()) {
                JSONObject tb = new JSONObject();
                tb.put("type", "thinking");
                tb.put("thinking", think);
                tb.put("signature", sig);
                blocks.put(tb);
            }
        }
        JSONArray parts = m.optJSONArray("content");
        if (parts != null) {
            for (int j = 0; j < parts.length(); j++) {
                JSONObject part = parts.optJSONObject(j);
                if (part == null) continue;
                String type = part.optString("type", "");
                if ("image_url".equals(type)) {
                    JSONObject imageUrl = part.optJSONObject("image_url");
                    String url = imageUrl == null
                            ? part.optString("image_url", "")
                            : imageUrl.optString("url", "");
                    JSONObject block = anthropicImageBlock(url);
                    if (block != null) blocks.put(block);
                } else {
                    String text = optText(part, "text");
                    if (!text.isEmpty()) {
                        JSONObject block = new JSONObject();
                        block.put("type", "text");
                        block.put("text", text);
                        blocks.put(block);
                    }
                }
            }
        } else {
            String text = deltaText(m);
            if (!text.isEmpty()) {
                JSONObject block = new JSONObject();
                block.put("type", "text");
                block.put("text", text);
                blocks.put(block);
            }
        }
        JSONArray calls = m.optJSONArray("tool_calls");
        if (calls != null) {
            for (int j = 0; j < calls.length(); j++) {
                JSONObject call = calls.optJSONObject(j);
                JSONObject fn = call == null ? null : call.optJSONObject("function");
                if (fn == null) continue;
                JSONObject block = new JSONObject();
                block.put("type", "tool_use");
                block.put("id", call.optString("id", ""));
                block.put("name", fn.optString("name", ""));
                String args = fn.optString("arguments", "{}");
                try { block.put("input", new JSONObject(args)); }
                catch (Exception bad) { block.put("input", new JSONObject()); }
                blocks.put(block);
            }
        }
        if (blocks.length() == 0) return null;
        return new AnthropicSegment(
                "assistant".equals(role) ? "assistant" : "user",
                blocks);
    }

    private static JSONObject anthropicImageBlock(String url) throws Exception {
        if (url == null || url.isEmpty()) return null;
        JSONObject source = new JSONObject();
        if (url.startsWith("data:")) {
            int comma = url.indexOf(',');
            int semi = url.indexOf(';');
            if (comma < 0 || semi < 0) return null;
            source.put("type", "base64");
            source.put("media_type", url.substring(5, semi));
            source.put("data", url.substring(comma + 1));
        } else {
            source.put("type", "url");
            source.put("url", url);
        }
        JSONObject block = new JSONObject();
        block.put("type", "image");
        block.put("source", source);
        return block;
    }

    private static JSONArray anthropicTools(JSONArray tools) throws Exception {
        JSONArray out = new JSONArray();
        for (int i = 0; i < tools.length(); i++) {
            JSONObject entry = tools.optJSONObject(i);
            JSONObject fn = entry == null ? null : entry.optJSONObject("function");
            if (fn == null) continue;
            JSONObject tool = new JSONObject();
            tool.put("name", fn.optString("name", ""));
            tool.put("description", fn.optString("description", ""));
            JSONObject schema = fn.optJSONObject("parameters");
            tool.put("input_schema", schema == null
                    ? new JSONObject().put("type", "object") : schema);
            out.put(tool);
        }
        return out;
    }

    private void parseAnthropicEvent(JSONObject chunk, RoundResult result,
                                     StringBuilder content,
                                     StringBuilder reasoningAll,
                                     TreeMap<Integer, JSONObject> callsByIndex,
                                     Callback cb) {
        String type = chunk.optString("type", "");
        try {
            if ("content_block_start".equals(type)) {
                JSONObject block = chunk.optJSONObject("content_block");
                if (block != null && "tool_use".equals(block.optString("type", ""))) {
                    int index = chunk.optInt("index", callsByIndex.size());
                    JSONObject call = new JSONObject();
                    call.put("id", block.optString("id", ""));
                    call.put("type", "function");
                    JSONObject fn = new JSONObject();
                    fn.put("name", block.optString("name", ""));
                    JSONObject input = block.optJSONObject("input");
                    fn.put("arguments", input == null || input.length() == 0
                            ? "" : input.toString());
                    call.put("function", fn);
                    callsByIndex.put(index, call);
                }
            } else if ("content_block_delta".equals(type)) {
                JSONObject delta = chunk.optJSONObject("delta");
                if (delta == null) return;
                String deltaType = delta.optString("type", "");
                if ("text_delta".equals(deltaType)) {
                    String text = optText(delta, "text");
                    if (!text.isEmpty()) {
                        content.append(text);
                        emitToken(cb, text);
                    }
                } else if ("thinking_delta".equals(deltaType)) {
                    String text = optText(delta, "thinking");
                    if (!text.isEmpty()) {
                        reasoningAll.append(text);
                        emitReasoning(cb, text);
                    }
                } else if ("signature_delta".equals(deltaType)) {
                    result.thinkingSignature += optText(delta, "signature");
                } else if ("input_json_delta".equals(deltaType)) {
                    int index = chunk.optInt("index", -1);
                    JSONObject call = callsByIndex.get(index);
                    JSONObject fn = call == null ? null : call.optJSONObject("function");
                    if (fn != null) {
                        appendToolArguments(fn,
                                optText(delta, "partial_json"));
                    }
                }
            } else if ("message_delta".equals(type)) {
                JSONObject delta = chunk.optJSONObject("delta");
                String stop = delta == null ? "" : delta.optString("stop_reason", "");
                if ("max_tokens".equals(stop)) result.incomplete = true;
                else if (!stop.isEmpty()) result.terminal = true;
                JSONObject usage = chunk.optJSONObject("usage");
                if (usage != null) {
                    int out = usage.optInt("output_tokens", -1);
                    if (out >= 0) result.completionTokens = out;
                }
            } else if ("message_stop".equals(type)) {
                result.terminal = true;
                flushToolArguments(callsByIndex.values());
                for (JSONObject call : callsByIndex.values()) {
                    JSONObject fn = call.optJSONObject("function");
                    if (fn != null && fn.optString("arguments", "").trim().isEmpty()) {
                        fn.put("arguments", "{}");
                    }
                }
            } else if ("error".equals(type)) {
                JSONObject err = chunk.optJSONObject("error");
                result.streamErrorMessage = err == null ? "stream error"
                        : err.optString("message", "stream error");
                result.fatalError = true;
                result.terminal = true;
            }
        } catch (Exception ignored) {
        }
    }

    // ---------- OpenAI Responses API ----------

    /** Chat messages -> Responses input items. */
    private JSONArray responsesInput(JSONArray work) throws Exception {
        JSONArray input = new JSONArray();
        for (Object rawSegment : cachedSegments(
                responsesCache, work, AiClient::responsesSegment)) {
            for (Object item : (List<?>) rawSegment) {
                input.put(deepCopyJson(item));
            }
        }
        return input;
    }

    /** One message -> its Responses items (message item plus
     *  one function_call per tool call; empty for non-objects). */
    private static Object responsesSegment(Object raw) throws Exception {
        List<JSONObject> items = new ArrayList<>();
        if (!(raw instanceof JSONObject)) return items;
        JSONObject m = (JSONObject) raw;
        String role = m.optString("role", "user");
        if ("tool".equals(role)) {
            JSONObject item = new JSONObject();
            item.put("type", "function_call_output");
            item.put("call_id", m.optString("tool_call_id", ""));
            item.put("output", optText(m, "content"));
            items.add(item);
            return items;
        }
        if ("assistant".equals(role)) {
            String rawReasoning = m.optString("_responses_reasoning", "");
            if (!rawReasoning.isEmpty()) {
                try {
                    JSONArray arr = new JSONArray(rawReasoning);
                    for (int j = 0; j < arr.length(); j++) {
                        JSONObject item = arr.optJSONObject(j);
                        if (item != null) items.add(item);
                    }
                } catch (Exception ignored) {
                }
            }
        }
        String text = deltaText(m);
        JSONArray parts = m.optJSONArray("content");
        boolean hasImage = false;
        if (parts != null) {
            for (int j = 0; j < parts.length(); j++) {
                JSONObject part = parts.optJSONObject(j);
                if (part != null && "image_url".equals(
                        part.optString("type", ""))) hasImage = true;
            }
        }
        if (hasImage) {
            // Multimodal user message (uploaded photos and
            // tool image hand-backs alike): keep the original
            // part order, text -> input_text and image_url ->
            // input_image with the data URI as image_url.
            JSONArray content = new JSONArray();
            for (int j = 0; j < parts.length(); j++) {
                JSONObject part = parts.optJSONObject(j);
                if (part == null) continue;
                String type = part.optString("type", "");
                if ("image_url".equals(type)) {
                    String url = "";
                    JSONObject imageUrl =
                            part.optJSONObject("image_url");
                    if (imageUrl != null) {
                        url = imageUrl.optString("url", "");
                    } else {
                        url = part.optString("image_url", "");
                    }
                    if (url.isEmpty()) continue;
                    JSONObject ip = new JSONObject();
                    ip.put("type", "input_image");
                    ip.put("image_url", url);
                    content.put(ip);
                } else if ("text".equals(type)
                        || "input_text".equals(type)) {
                    String partText = optText(part, "text");
                    if (partText.isEmpty()) continue;
                    JSONObject tp = new JSONObject();
                    tp.put("type", "input_text");
                    tp.put("text", partText);
                    content.put(tp);
                }
            }
            if (content.length() == 0 && !text.isEmpty()) {
                JSONObject tp = new JSONObject();
                tp.put("type", "input_text");
                tp.put("text", text);
                content.put(tp);
            }
            JSONObject item = new JSONObject();
            item.put("role", role);
            item.put("content", content);
            items.add(item);
        } else if (!text.isEmpty() || !"assistant".equals(role)) {
            JSONObject item = new JSONObject();
            item.put("role", role);
            item.put("content", text);
            items.add(item);
        }
        JSONArray calls = m.optJSONArray("tool_calls");
        if (calls != null) {
            for (int j = 0; j < calls.length(); j++) {
                JSONObject call = calls.optJSONObject(j);
                JSONObject fn = call == null ? null
                        : call.optJSONObject("function");
                if (fn == null) continue;
                JSONObject item = new JSONObject();
                item.put("type", "function_call");
                item.put("call_id", call.optString("id", ""));
                item.put("name", fn.optString("name", ""));
                item.put("arguments", fn.optString("arguments", "{}"));
                items.add(item);
            }
        }
        return items;
    }

    /** Chat tools ({type:function,function:{...}}) -> Responses tools. */
    private static JSONArray responsesTools(JSONArray tools) throws Exception {
        JSONArray out = new JSONArray();
        for (int i = 0; i < tools.length(); i++) {
            JSONObject entry = tools.optJSONObject(i);
            JSONObject fn = entry == null ? null : entry.optJSONObject("function");
            if (fn == null) continue;
            JSONObject tool = new JSONObject();
            tool.put("type", "function");
            tool.put("name", fn.optString("name", ""));
            tool.put("description", fn.optString("description", ""));
            if (fn.optJSONObject("parameters") != null) {
                tool.put("parameters", fn.optJSONObject("parameters"));
            }
            out.put(tool);
        }
        return out;
    }

    private void parseResponsesEvent(JSONObject chunk, RoundResult result,
                                     StringBuilder content,
                                     StringBuilder reasoningAll,
                                     TreeMap<Integer, JSONObject> callsByIndex,
                                     Callback cb) {
        String type = chunk.optString("type", "");
        try {
            if ("response.output_text.delta".equals(type)) {
                String delta = optText(chunk, "delta");
                if (!delta.isEmpty()) {
                    content.append(delta);
                    emitToken(cb, delta);
                }
            } else if (type.contains("reasoning") && type.endsWith(".delta")) {
                String source = type.contains("summary") ? "summary" : "text";
                if (result.reasoningSource.isEmpty()) {
                    result.reasoningSource = source;
                }
                if (!source.equals(result.reasoningSource)) return;
                String delta = optText(chunk, "delta");
                if (!delta.isEmpty()) {
                    reasoningAll.append(delta);
                    emitReasoning(cb, delta);
                }
            } else if ("response.output_item.done".equals(type)) {
                JSONObject item = chunk.optJSONObject("item");
                if (item != null && "reasoning".equals(item.optString("type", ""))) {
                    addResponsesReasoning(result, item);
                }
                if (item != null && "function_call".equals(item.optString("type", ""))) {
                    JSONObject call = new JSONObject();
                    call.put("id", item.optString("call_id",
                            item.optString("id", "")));
                    call.put("type", "function");
                    JSONObject fn = new JSONObject();
                    fn.put("name", item.optString("name", ""));
                    fn.put("arguments", item.optString("arguments", "{}"));
                    call.put("function", fn);
                    callsByIndex.put(callsByIndex.size(), call);
                }
            } else if ("response.failed".equals(type)
                    || "error".equals(type)) {
                JSONObject err = chunk.optJSONObject("error");
                JSONObject resp = chunk.optJSONObject("response");
                if (err == null && resp != null) err = resp.optJSONObject("error");
                result.streamErrorMessage = err == null
                        ? "response failed"
                        : err.optString("message", "response failed");
                result.fatalError = true;
                result.terminal = true;
            } else if ("response.incomplete".equals(type)) {
                result.incomplete = true;
                result.terminal = true;
                JSONObject resp = chunk.optJSONObject("response");
                if (resp != null) collectResponsesCalls(resp, callsByIndex, result);
                if (resp != null && content.length() == 0) {
                    String text = responsesOutputText(resp);
                    if (!text.isEmpty()) {
                        content.append(text);
                        emitToken(cb, text);
                    }
                }
            } else if ("response.refusal.delta".equals(type)) {
                String delta = optText(chunk, "delta");
                if (!delta.isEmpty()) {
                    content.append(delta);
                    emitToken(cb, delta);
                }
            } else if ("response.completed".equals(type)
                    || "response.done".equals(type)) {
                result.terminal = true;
                JSONObject response = chunk.optJSONObject("response");
                if (response != null) {
                    collectResponsesCalls(response, callsByIndex, result);
                    JSONObject usage = response.optJSONObject("usage");
                    if (usage != null) {
                        result.promptTokens = usage.optInt("input_tokens",
                                usage.optInt("prompt_tokens", -1));
                        result.completionTokens = usage.optInt("output_tokens",
                                usage.optInt("completion_tokens", -1));
                        int cached = cachedFromUsage(usage);
                        if (cached >= 0) result.cachedTokens = cached;
                    }
                    if (content.length() == 0) {
                        String text = responsesOutputText(response);
                        if (!text.isEmpty()) {
                            content.append(text);
                            emitToken(cb, text);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    /** Some gateways only send function_call inside the final
     *  response.output[] (no output_item.done): collect those,
     *  deduped by call id against already-collected calls. */
    private static void addResponsesReasoning(RoundResult result,
                                              JSONObject item) {
        try {
            JSONArray arr = result.responsesReasoning.isEmpty()
                    ? new JSONArray()
                    : new JSONArray(result.responsesReasoning);
            String id = item.optString("id", "");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject old = arr.optJSONObject(i);
                if (old != null && !id.isEmpty()
                        && id.equals(old.optString("id", ""))) return;
            }
            arr.put(new JSONObject(item.toString()));
            result.responsesReasoning = arr.toString();
        } catch (Exception ignored) {
        }
    }

    private static void collectResponsesCalls(JSONObject response,
            TreeMap<Integer, JSONObject> callsByIndex,
            RoundResult result) throws Exception {
        JSONArray output = response.optJSONArray("output");
        if (output == null) return;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (JSONObject c : callsByIndex.values()) {
            seen.add(c.optString("id", ""));
        }
        for (int i = 0; i < output.length(); i++) {
            JSONObject item = output.optJSONObject(i);
            if (item != null && "reasoning".equals(
                    item.optString("type", ""))) {
                addResponsesReasoning(result, item);
                continue;
            }
            if (item == null || !"function_call".equals(
                    item.optString("type", ""))) continue;
            String id = item.optString("call_id", item.optString("id", ""));
            if (!id.isEmpty() && seen.contains(id)) continue;
            JSONObject call = new JSONObject();
            call.put("id", id);
            call.put("type", "function");
            JSONObject fn = new JSONObject();
            fn.put("name", item.optString("name", ""));
            fn.put("arguments", item.optString("arguments", "{}"));
            call.put("function", fn);
            callsByIndex.put(callsByIndex.size(), call);
            seen.add(id);
        }
    }

    private static String responsesOutputText(JSONObject response) {
        String direct = optText(response, "output_text");
        if (!direct.isEmpty()) return direct;
        StringBuilder sb = new StringBuilder();
        JSONArray output = response.optJSONArray("output");
        if (output != null) {
            for (int i = 0; i < output.length(); i++) {
                JSONObject item = output.optJSONObject(i);
                JSONArray parts = item == null ? null : item.optJSONArray("content");
                if (parts == null) continue;
                for (int j = 0; j < parts.length(); j++) {
                    JSONObject part = parts.optJSONObject(j);
                    if (part != null) sb.append(optText(part, "text"));
                }
            }
        }
        return sb.toString();
    }

    /** Endpoints that ignore stream=true return one JSON body. */
    private void parseWholeJson(String body, RoundResult result,
                                StringBuilder content,
                                StringBuilder reasoningAll,
                                TreeMap<Integer, JSONObject> callsByIndex,
                                Callback cb) {
        try {
            JSONObject json = new JSONObject(Io.stripBom(body.trim()));
            applyUsage(json, result);
            JSONObject topErr = json.optJSONObject("error");
            if (topErr != null) {
                result.fatalError = true;
                result.terminal = true;
                result.streamErrorMessage =
                        topErr.optString("message", "接口返回错误");
            }
            if ("incomplete".equals(json.optString("status", ""))) {
                result.incomplete = true;
            }
            if (anthropicApi()) {
                JSONArray blocks = json.optJSONArray("content");
                if (blocks != null) {
                    for (int i = 0; i < blocks.length(); i++) {
                        JSONObject block = blocks.optJSONObject(i);
                        if (block == null) continue;
                        String type = block.optString("type", "");
                        if ("text".equals(type)) {
                            String text = optText(block, "text");
                            if (!text.isEmpty()) {
                                content.append(text);
                                emitToken(cb, text);
                            }
                        } else if ("thinking".equals(type)) {
                            String text = optText(block, "thinking");
                            if (!text.isEmpty()) {
                                reasoningAll.append(text);
                                emitReasoning(cb, text);
                            }
                            result.thinkingSignature +=
                                    block.optString("signature", "");
                        } else if ("tool_use".equals(type)) {
                            JSONObject call = new JSONObject();
                            call.put("id", block.optString("id", ""));
                            call.put("type", "function");
                            JSONObject fn = new JSONObject();
                            fn.put("name", block.optString("name", ""));
                            JSONObject input = block.optJSONObject("input");
                            fn.put("arguments", input == null ? "{}" : input.toString());
                            call.put("function", fn);
                            callsByIndex.put(callsByIndex.size(), call);
                        }
                    }
                }
                if ("max_tokens".equals(json.optString("stop_reason", ""))) {
                    result.incomplete = true;
                }
                result.terminal = true;
            } else if (responseApi()) {
                String text = responsesOutputText(json);
                if (!text.isEmpty()) {
                    content.append(text);
                    emitToken(cb, text);
                }
                JSONArray output = json.optJSONArray("output");
                if (output != null) {
                    for (int i = 0; i < output.length(); i++) {
                        JSONObject item = output.optJSONObject(i);
                        if (item != null && "reasoning".equals(
                                item.optString("type", ""))) {
                            addResponsesReasoning(result, item);
                        }
                        if (item != null && "function_call".equals(
                                item.optString("type", ""))) {
                            JSONObject call = new JSONObject();
                            call.put("id", item.optString("call_id",
                                    item.optString("id", "")));
                            call.put("type", "function");
                            JSONObject fn = new JSONObject();
                            fn.put("name", item.optString("name", ""));
                            fn.put("arguments",
                                    item.optString("arguments", "{}"));
                            call.put("function", fn);
                            callsByIndex.put(callsByIndex.size(), call);
                        }
                    }
                }
                JSONObject usage = json.optJSONObject("usage");
                if (usage != null) {
                    result.promptTokens = usage.optInt("input_tokens",
                            result.promptTokens);
                    result.completionTokens = usage.optInt("output_tokens",
                            result.completionTokens);
                    int cached = cachedFromUsage(usage);
                    if (cached >= 0) result.cachedTokens = cached;
                }
                return;
            }
            JSONArray choices = json.optJSONArray("choices");
            if (choices == null || choices.length() == 0) return;
            String finish = choices.getJSONObject(0)
                    .optString("finish_reason", "");
            if ("length".equals(finish) || "content_filter".equals(finish)) {
                result.incomplete = true;
            }
            JSONObject message = choices.getJSONObject(0).optJSONObject("message");
            if (message == null) return;
            String reasoning = optText(message, "reasoning_content");
            if (reasoning.isEmpty()) reasoning = optText(message, "reasoning");
            if (!reasoning.isEmpty()) {
                // Persist too: emit-only reasoning vanished on
                // reload for non-streaming gateways.
                result.reasoning = reasoning;
                emitReasoning(cb, reasoning);
            }
            String text = deltaText(message);
            if (!text.isEmpty()) {
                content.append(text);
                emitToken(cb, text);
            }
            JSONArray calls = message.optJSONArray("tool_calls");
            if (calls != null) mergeToolFragments(callsByIndex, calls);
        } catch (Exception ignored) {
        }
    }

    /** delta/message content as text: plain string, or an array of
     *  {type:"text",text:"..."} parts some gateways stream instead. */
    private static String deltaText(JSONObject delta) {
        if (delta == null) return "";
        Object content = delta.opt("content");
        if (content instanceof String) return (String) content;
        if (content instanceof JSONArray) {
            StringBuilder sb = new StringBuilder();
            JSONArray parts = (JSONArray) content;
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part != null) sb.append(optText(part, "text"));
                else sb.append(parts.optString(i, ""));
            }
            return sb.toString();
        }
        return "";
    }

    /** Cached-input tokens from whichever field the gateway uses:
     *  OpenAI prompt_tokens_details.cached_tokens, Responses
     *  input_tokens_details.cached_tokens, DeepSeek
     *  prompt_cache_hit_tokens, Anthropic cache_read_input_tokens. */
    static int cachedFromUsage(JSONObject usage) {
        if (usage == null) return -1;
        JSONObject d = usage.optJSONObject("prompt_tokens_details");
        if (d != null && d.has("cached_tokens")) {
            return d.optInt("cached_tokens", -1);
        }
        d = usage.optJSONObject("input_tokens_details");
        if (d != null && d.has("cached_tokens")) {
            return d.optInt("cached_tokens", -1);
        }
        if (usage.has("prompt_cache_hit_tokens")) {
            return usage.optInt("prompt_cache_hit_tokens", -1);
        }
        if (usage.has("cache_read_input_tokens")) {
            return Math.max(0, usage.optInt("cache_read_input_tokens", 0));
        }
        if (usage.has("cached_tokens")) {
            return usage.optInt("cached_tokens", -1);
        }
        return -1;
    }

    private static void applyUsage(JSONObject chunk, RoundResult result) {
        JSONObject usage = chunk.optJSONObject("usage");
        if (usage == null) {
            // Anthropic native: message_start {message:{usage}},
            // message_delta {usage} handled above.
            JSONObject msg = chunk.optJSONObject("message");
            if (msg != null) usage = msg.optJSONObject("usage");
        }
        if (usage == null) return;
        int cached = cachedFromUsage(usage);
        if (cached >= 0) result.cachedTokens = cached;
        if (usage.has("prompt_tokens")) {
            result.promptTokens = usage.optInt("prompt_tokens", -1);
        } else if (usage.has("input_tokens")) {
            // Anthropic input_tokens excludes cache read/creation;
            // total prompt is the sum (all supplier numbers).
            result.promptTokens = usage.optInt("input_tokens", -1)
                    + Math.max(0, usage.optInt("cache_read_input_tokens", 0))
                    + Math.max(0, usage.optInt("cache_creation_input_tokens", 0));
        }
        if (usage.has("completion_tokens")) {
            result.completionTokens = usage.optInt("completion_tokens", -1);
        } else if (usage.has("output_tokens")) {
            result.completionTokens = usage.optInt("output_tokens", -1);
        }
        // total-only gateways: derive the missing side only from
        // returned numbers, never from text estimation.
        if (usage.has("total_tokens")) {
            int total = usage.optInt("total_tokens", -1);
            if (total >= 0 && result.promptTokens >= 0
                    && result.completionTokens < 0) {
                result.completionTokens =
                        Math.max(0, total - result.promptTokens);
            } else if (total >= 0 && result.completionTokens >= 0
                    && result.promptTokens < 0) {
                result.promptTokens =
                        Math.max(0, total - result.completionTokens);
            }
        }
    }

    // Streamed tool arguments accumulate in builders keyed by the
    // function object: concatenating the whole string per fragment
    // is O(n^2) on a large write_file (1M-char cap, tiny fragments).
    // flushToolArguments materialises them before any reader runs.
    private static final java.util.Map<JSONObject, StringBuilder>
            TOOL_ARG_BUILDERS = java.util.Collections.synchronizedMap(
                    new java.util.IdentityHashMap<>());

    static void appendToolArguments(JSONObject fn, String piece) {
        if (fn == null || piece == null || piece.isEmpty()) return;
        StringBuilder b = TOOL_ARG_BUILDERS.get(fn);
        if (b == null) {
            b = new StringBuilder(fn.optString("arguments", ""));
            TOOL_ARG_BUILDERS.put(fn, b);
        }
        // vc375: some gateways stream cumulative arguments
        // (full-so-far each fragment, like the repeated name
        // fixed in vc374); appending spliced
        // {"path":{"path":"a.py"} and the call was dropped as
        // bad JSON. A piece that starts with everything so
        // far replaces it; an exact repeat is a no-op. The
        // length gate keeps normal deltas O(1).
        if (b.length() > 0 && piece.length() >= b.length()
                && piece.startsWith(b.toString())) {
            if (piece.length() > 4_000_000) {
                try { fn.put("_args_too_large", true); }
                catch (Exception ignored) { }
                return;
            }
            b.setLength(0);
            b.append(piece);
            return;
        }
        if (b.length() + piece.length() <= 4_000_000) {
            b.append(piece);
        } else {
            try { fn.put("_args_too_large", true); }
            catch (Exception ignored) { }
        }
    }

    static void flushToolArguments(
            java.util.Collection<JSONObject> calls) {
        for (JSONObject call : calls) {
            JSONObject fn = call == null ? null
                    : call.optJSONObject("function");
            if (fn == null) continue;
            StringBuilder b = TOOL_ARG_BUILDERS.remove(fn);
            if (b != null) {
                try { fn.put("arguments", b.toString()); }
                catch (Exception ignored) { }
            }
        }
    }

    /**
     * Merges streamed tool_calls fragments (keyed by index; id and
     * function.name usually arrive once, arguments in pieces) into
     * complete {id, type:function, function:{name, arguments}} calls.
     */
    static void mergeToolFragments(TreeMap<Integer, JSONObject> byIndex,
                                   JSONArray fragments) {
        for (int i = 0; i < fragments.length(); i++) {
            JSONObject fragment = fragments.optJSONObject(i);
            if (fragment == null) continue;
            int index = fragment.has("index") ? fragment.optInt("index", i) : i;
            JSONObject call = byIndex.get(index);
            if (call == null && byIndex.size()
                    >= MAX_TOOL_CALLS_PER_ROUND) {
                continue;
            }
            if (call == null) {
                call = new JSONObject();
                try {
                    call.put("id", "");
                    call.put("type", "function");
                    JSONObject fn = new JSONObject();
                    fn.put("name", "");
                    fn.put("arguments", "");
                    call.put("function", fn);
                } catch (Exception ignored) {
                }
                byIndex.put(index, call);
            }
            try {
                String id = fragment.optString("id", "");
                if (!id.isEmpty()) call.put("id", id);
                String type = fragment.optString("type", "");
                if (!type.isEmpty()) call.put("type", type);
                JSONObject fnFragment = fragment.optJSONObject("function");
                if (fnFragment != null) {
                    JSONObject fn = call.optJSONObject("function");
                    String name = fnFragment.optString("name", "");
                    if (!name.isEmpty()) {
                        String cur374 = fn.optString("name", "");
                        // vc374: some gateways repeat the full
                        // name in every fragment instead of
                        // streaming it once; appending made
                        // read_fileread_file and the tool
                        // lookup failed.
                        if (cur374.isEmpty()) {
                            fn.put("name", name);
                        } else if (!name.equals(cur374)
                                && !cur374.endsWith(name)) {
                            fn.put("name", cur374 + name);
                        }
                    }
                    String args = fnFragment.optString("arguments", "");
                    if (!args.isEmpty()) appendToolArguments(fn, args);
                }
            } catch (Exception ignored) {
            }
        }
    }

    private String readAll(HttpURLConnection conn, int code) {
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
                    // Non-stream bodies were unbounded: a broken
                    // gateway streaming forever OOMed the app.
                    // 32M chars still covers long replies and
                    // base64 tool images.
                    if (sb.length() > 32_000_000) {
                        return "{\"error\":{\"message\":"
                                + "\"响应过大（上限 32MB），已中止读取\"}}";
                    }
                }
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String messageOf(Exception e) {
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }

    public static String friendly(int code, String body) {
        String detail = "";
        try {
            JSONObject json = new JSONObject(body);
            JSONObject error = json.optJSONObject("error");
            if (error != null) {
                detail = error.optString("message", "");
            } else if (json.has("error")) {
                detail = json.optString("error", "");
            }
            if (detail.isEmpty()) detail = json.optString("message", "");
        } catch (Exception ignored) {
            detail = body == null ? "" : body.trim();
        }
        if (detail.length() > 200) detail = detail.substring(0, 200);
        switch (code) {
            case 400:
                return "请求被接口拒绝（HTTP 400），检查模型名和参数" + suffix(detail);
            case 401:
            case 403:
                return "API Key 无效或没有权限（HTTP " + code + "）" + suffix(detail);
            case 404:
                return "接口地址或模型不存在（HTTP 404），检查 Base URL 和模型名" + suffix(detail);
            case 429:
                return "请求太频繁或额度不足（HTTP 429）" + suffix(detail);
            default:
                if (code >= 500) return "AI 服务端错误（HTTP " + code + "）" + suffix(detail);
                if (code > 0) return "请求失败（HTTP " + code + "）" + suffix(detail);
                return "连不上 AI 接口，检查 Base URL 和网络" + suffix(detail);
        }
    }

    /** Map raw network exceptions to a Chinese explanation. */
    /** optString returns the literal "null" for JSON null; never
     *  let that leak into streamed reasoning/content. */
    static String optText(JSONObject o, String key) {
        if (o == null) return "";
        // One map lookup (302): isNull + optString hashed
        // the key twice, four reasoning keys per SSE chunk.
        // optString is opt() + toString() with "" fallback;
        // JSONObject.NULL stringifies to "null", which the
        // old body also mapped to "".
        Object raw302 = o.opt(key);
        if (raw302 == null || raw302 == JSONObject.NULL) {
            return "";
        }
        String v = raw302 instanceof String
                ? (String) raw302 : raw302.toString();
        return "null".equals(v) ? "" : v;
    }

    private void emitToken(Callback cb, String token) {
        if (token != null) streamedThisRound += token.length();
        cb.onToken(token);
    }

    private void emitReasoning(Callback cb, String token) {
        // Even with the thinking switch off: if the gateway
        // ignores the disable params and streams reasoning
        // anyway, show it live instead of a blank reply that
        // only appears when content starts.
        if (token != null) streamedThisRound += token.length();
        cb.onReasoning(token);
    }

    static boolean isConnectionError(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.UnknownHostException
                    || t instanceof java.net.SocketTimeoutException
                    || t instanceof java.net.ConnectException
                    || t instanceof java.net.SocketException) {
                return true;
            }
            String m = t.getMessage();
            if (m != null) {
                String low = m.toLowerCase(java.util.Locale.ROOT);
                if (low.contains("unable to resolve host")
                        || low.contains("failed to connect")
                        || low.contains("connection refused")
                        || low.contains("connection reset")
                        || low.contains("timed out")
                        || low.contains("no route to host")
                        || low.contains("network is unreachable")
                        || m.contains("连接超时") || m.contains("连不上")
                        || m.contains("找不到这个地址")
                        || m.contains("网络不通")) {
                    return true;
                }
            }
        }
        return false;
    }

    public static String friendlyError(Exception e) {
        String m = messageOf(e);
        // vc395: classify on the whole cause chain -- a
        // wrapped UnknownHost/SSL/timeout used to fall
        // through to the generic message.
        StringBuilder chain = new StringBuilder(m);
        for (Throwable t = e; t != null; t = t.getCause()) {
            chain.append(' ').append(t.getClass().getSimpleName());
            if (t.getMessage() != null) {
                chain.append(' ').append(t.getMessage());
            }
            if (t.getCause() == t) break;
        }
        String low = chain.toString()
                .toLowerCase(java.util.Locale.ROOT);
        if (low.contains("cleartext")) {
            return "接口是 http 明文地址，系统拦截了明文流量；"
                    + "更新到最新版 PyNova 后可直接使用，或把 Base URL 改成 https。";
        }
        if (low.contains("unknownhostexception")
                || low.contains("unable to resolve host")
                || low.contains("no address associated")) {
            return "找不到这个地址，检查 Base URL 的域名/IP 是否写对、网络是否通。";
        }
        if (low.contains("sockettimeoutexception")
                || low.contains("timed out") || low.contains("timeout")) {
            return "连接超时，接口没响应；检查地址、端口和网络，或稍后重试。";
        }
        if (low.contains("connectexception")
                || low.contains("connection refused")
                || low.contains("failed to connect")
                || low.contains("connection reset")
                || low.contains("broken pipe")
                || low.contains("software caused connection abort")
                || low.contains("eofexception")
                || low.contains("unexpected end of stream")) {
            return "连不上这个地址（连接被拒绝），检查 IP/端口对不对、"
                    + "网关服务有没有启动、手机和网关是否在同一网络。";
        }
        if (low.contains("ssl") || low.contains("certificate")
                || low.contains("handshake")) {
            return "https 证书校验失败；如果是自签证书或局域网网关，"
                    + "可以改用 http 地址。";
        }
        if (low.contains("malformedurlexception")
                || low.contains("no protocol")
                || low.contains("unknown protocol")) {
            return "Base URL 格式不对，检查是否带 http:// 或 https:// 前缀。";
        }
        if (low.contains("too many redirects")
                || low.contains("protocolexception")) {
            return "接口重定向异常，检查 Base URL 是否写对。";
        }
        if (low.contains("no route to host") || low.contains("network is unreachable")) {
            return "网络不通，检查手机网络和网关是否在同一局域网。";
        }
        // Already-Chinese messages from this class pass through.
        for (int i = 0; i < m.length(); i++) {
            char c = m.charAt(i);
            if (c >= '\u4e00' && c <= '\u9fff') return m;
        }
        return "连接失败，检查 Base URL 和网络。详情：" + m;
    }

    private static String suffix(String detail) {
        return detail == null || detail.isEmpty() ? "" : "：" + detail;
    }
}
