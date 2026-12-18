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
import java.util.ArrayList;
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

    private final AiStore store;
    private final AiStore.Provider provider;
    private final String model;

    public volatile boolean cancelled = false;
    /** Live snapshot of the turn history (assistant/tool
     *  round-trips so far). Stop/error paths adopt this so
     *  completed thinking and tool cards keep their order
     *  instead of collapsing into one merged blob. */
    public volatile JSONArray workSnapshot;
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
        return provider != null && provider.responseApi;
    }

    private String chatUrl() {
        String path = provider == null || provider.chatPath == null
                || provider.chatPath.trim().isEmpty()
                ? "/chat/completions" : provider.chatPath.trim();
        if (!path.startsWith("/")) path = "/" + path;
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
                        || "tools".equals(key)) continue;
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
        for (int i = 0; i < futures.size(); i++) {
            try {
                codes[i] = futures.get(i).get(60,
                        java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception e) {
                codes[i] = -1;
            }
        }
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
        if (obj == null || out.size() >= MAX_TOOL_IMAGES) return;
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
        base64 = base64.replaceAll("\\s+", "");
        if (!isPlausibleBase64(base64)) return;
        if (mime.isEmpty() || !mime.startsWith("image/")) {
            mime = "image/png";
        }
        if (name.isEmpty()) {
            name = "图片." + mime.substring("image/".length())
                    .replace("jpeg", "jpg");
        }
        out.add(new ToolImage(name, mime, base64));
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
            return result.replaceAll(
                    "(\"base64\"\\s*:\\s*\")[A-Za-z0-9+/=_\\-\\s]{200,}(\")",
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
     * gateways reject unknown message fields). Only marked
     * messages are copied; image payloads are shared by reference.
     */
    private static JSONArray wireMessages(JSONArray work) {
        JSONArray out = new JSONArray();
        for (int i = 0; i < work.length(); i++) {
            JSONObject m = work.optJSONObject(i);
            if (m == null || !m.has(TOOL_IMAGE_MARKER)) {
                out.put(work.opt(i));
                continue;
            }
            JSONObject copy = new JSONObject();
            java.util.Iterator<String> keys = m.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if (TOOL_IMAGE_MARKER.equals(key)) continue;
                try {
                    copy.put(key, m.opt(key));
                } catch (Exception ignored) {
                }
            }
            out.put(copy);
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
    }

    /** HTTP failure carrying its status for retry decisions. */
    private static final class HttpStatusException extends Exception {
        final int code;
        HttpStatusException(int code, String message) {
            super(message);
            this.code = code;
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
        // stripReasoning/wireMessages copy-on-write the few existing
        // ones they change, so shared messages are never mutated.
        JSONArray work = new JSONArray();
        if (messages != null) {
            for (int i = 0; i < messages.length(); i++) {
                work.put(messages.opt(i));
            }
        }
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
                RoundResult r = null;
                // Transient failures (connection drop, 408/429/5xx)
                // retry with backoff instead of killing the turn:
                // gateways and mobile networks hiccup constantly
                // during long tool chains, and one hiccup used to
                // end the whole generation ("容易中断"). A round
                // that already streamed visible content is never
                // replayed (duplication); mid-stream drops are
                // handled by auto-continue below instead.
                for (int attempt = 0; ; attempt++) {
                    streamedThisRound = 0;
                    try {
                        r = requestRound(work,
                                useTools ? toolsOrNull : null, cb);
                        break;
                    } catch (CancelledException
                            | ToolsUnsupportedException e) {
                        throw e;
                    } catch (Exception e) {
                        if (cancelled || streamedThisRound > 0
                                || attempt >= 3 || !retryable(e)) {
                            throw e;
                        }
                        Thread.sleep(attempt == 0 ? 1500
                                : attempt == 1 ? 4000 : 9000);
                        if (cancelled) {
                            finishCancelled(cb, fullText, work, "");
                            return;
                        }
                    }
                }
                if (r.dropped && r.toolCalls.isEmpty()
                        && autoContinues < 3 && !cancelled) {
                    // Mid-stream drop: keep the partial text and
                    // ask the model to continue from the break
                    // point in the next round instead of ending
                    // the turn half-written.
                    autoContinues++;
                    fullText.append(r.content);
                    JSONObject partialMsg = new JSONObject();
                    partialMsg.put("role", "assistant");
                    partialMsg.put("content", r.content);
                    if (!r.reasoning.isEmpty()) {
                        partialMsg.put("reasoning_content", r.reasoning);
                    }
                    work.put(partialMsg);
                    JSONObject cont = new JSONObject();
                    cont.put("role", "user");
                    cont.put("content", "（网络中断，上一条回复被截断）"
                            + "请从截断处继续，不要重复已输出的内容，"
                            + "也不要提及这次中断。");
                    work.put(cont);
                    reportUsage(r, promptSnapshot, cb);
                    Thread.sleep(1200);
                    continue;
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
                workSnapshot = snapshotOf(work);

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
                        work.put(nudge);
                        RoundResult retry = requestRound(work,
                                useTools ? toolsOrNull : null, cb);
                        fullText.append(retry.content);
                        JSONObject retryAssistant = new JSONObject();
                        retryAssistant.put("role", "assistant");
                        retryAssistant.put("content", retry.content);
                        if (!retry.reasoning.isEmpty()) {
                            retryAssistant.put("reasoning_content", retry.reasoning);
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
                    workSnapshot = snapshotOf(work);
                    if (!images.isEmpty()) {
                        pendingImageMsgs.add(toolImageMessage(name, images));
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
                    } catch (Exception ignored) {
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
            if (m != null && (m.has("reasoning_content")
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

    private static JSONArray snapshotOf(JSONArray work) {
        JSONArray copy = new JSONArray();
        for (int i = 0; i < work.length(); i++) copy.put(work.opt(i));
        return copy;
    }

    private void finishCancelled(Callback cb, StringBuilder fullText,
                                 JSONArray work, String partial) {
        workSnapshot = snapshotOf(work);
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
        while (true) {
            JSONObject payload = new JSONObject();
            payload.put("model", model);
            payload.put("stream", true);
            if (responseApi()) {
                payload.put("input", responsesInput(work));
                if (tools != null) payload.put("tools", responsesTools(tools));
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
            if (includeEffort && store != null && reasoningEnabled()) {
                int depth = store.thinkingDepth();
                payload.put("reasoning_effort",
                        depth < 25 ? "low" : depth < 60 ? "medium" : "high");
            }
            applyCustomBody(payload);

            HttpURLConnection conn = connect(chatUrl(), "POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Accept", "text/event-stream");
            // No gzip / proxy buffering: tokens must arrive (and render)
            // one by one, not in decompressed batches.
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Accept", "text/event-stream");
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setRequestProperty("X-Accel-Buffering", "no");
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
                            && lower.contains("reasoning")) {
                        includeEffort = false;
                        continue;
                    }
                    if (tools != null && code == 400
                            && (lower.contains("tool") || lower.contains("function"))) {
                        throw new ToolsUnsupportedException(friendly(code, body));
                    }
                    throw new Exception(friendly(code, body));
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

    private RoundResult readStream(HttpURLConnection conn, Callback cb) throws Exception {
        RoundResult result = new RoundResult();
        StringBuilder content = new StringBuilder();
        StringBuilder reasoningAll = new StringBuilder();
        TreeMap<Integer, JSONObject> callsByIndex = new TreeMap<>();
        StringBuilder raw = new StringBuilder();
        boolean sawSse = false;
        boolean sawDone = false;
        boolean streamError = false;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                conn.getInputStream(), StandardCharsets.UTF_8), 1024)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (cancelled) throw new CancelledException(content.toString());
                if (raw.length() < 200000) raw.append(line).append('\n');
                String trimmed = Io.stripBom(line.trim());
                if (!trimmed.startsWith("data:")) continue;
                sawSse = true;
                String data = trimmed.substring(5).trim();
                if (data.equals("[DONE]")) { sawDone = true; break; }
                if (data.isEmpty()) continue;
                JSONObject chunk;
                try {
                    chunk = new JSONObject(data);
                } catch (Exception ignored) {
                    continue;
                }
                applyUsage(chunk, result);
                if (responseApi()) {
                    parseResponsesEvent(chunk, result, content, reasoningAll,
                            callsByIndex, cb);
                    continue;
                }
                JSONArray choices = chunk.optJSONArray("choices");
                if (choices == null || choices.length() == 0) continue;
                JSONObject choice = choices.optJSONObject(0);
                if (choice == null) continue;
                if (!choice.isNull("finish_reason")
                        && !choice.optString("finish_reason", "")
                                .isEmpty()) {
                    sawDone = true;
                }
                JSONObject delta = choice.optJSONObject("delta");
                if (delta == null) delta = choice.optJSONObject("message");
                if (delta == null) continue;
                String reasoning = optText(delta, "reasoning_content");
                if (reasoning.isEmpty()) reasoning = optText(delta, "reasoning");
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
            throw e;
        } catch (Exception e) {
            if (cancelled) throw new CancelledException(content.toString());
            if (content.length() == 0 && callsByIndex.isEmpty()
                    && reasoningAll.length() == 0) throw e;
            // Mid-stream drop after partial content: keep what
            // arrived and flag it so the caller auto-continues
            // instead of treating the truncation as the end.
            streamError = true;
        }
        if (!sawSse && content.length() == 0 && callsByIndex.isEmpty()) {
            parseWholeJson(raw.toString(), result, content, callsByIndex, cb);
        }
        result.content = content.toString();
        result.reasoning = reasoningEnabled()
                ? reasoningAll.toString() : "";
        result.toolCalls = new ArrayList<>(callsByIndex.values());
        // Truncated tool calls (arguments cut mid-JSON by a drop)
        // must not execute: drop them and auto-continue so the
        // model re-issues the call whole.
        boolean badCall = false;
        for (JSONObject call : result.toolCalls) {
            JSONObject fn = call.optJSONObject("function");
            String name = fn == null ? "" : fn.optString("name", "");
            String args = fn == null ? "" : fn.optString("arguments", "");
            if (name.isEmpty()) { badCall = true; break; }
            if (!args.trim().isEmpty()) {
                try { new JSONObject(args); }
                catch (Exception bad) { badCall = true; break; }
            }
        }
        if (badCall) result.toolCalls.clear();
        result.dropped = sawSse && (streamError || badCall
                || (!sawDone && !responseApi()
                        && (content.length() > 0
                                || !callsByIndex.isEmpty())));
        if (result.dropped && !result.toolCalls.isEmpty()
                && !badCall && !streamError) {
            // Clean close with complete tool calls but no DONE
            // marker (some gateways): the calls are whole, run
            // them; only text truncation needs auto-continue.
            result.dropped = false;
        }
        return result;
    }

    // ---------- OpenAI Responses API ----------

    /** Chat messages -> Responses input items. */
    private static JSONArray responsesInput(JSONArray work) throws Exception {
        JSONArray input = new JSONArray();
        for (int i = 0; i < work.length(); i++) {
            JSONObject m = work.optJSONObject(i);
            if (m == null) continue;
            String role = m.optString("role", "user");
            if ("tool".equals(role)) {
                JSONObject item = new JSONObject();
                item.put("type", "function_call_output");
                item.put("call_id", m.optString("tool_call_id", ""));
                item.put("output", optText(m, "content"));
                input.put(item);
                continue;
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
                input.put(item);
            } else if (!text.isEmpty() || !"assistant".equals(role)) {
                JSONObject item = new JSONObject();
                item.put("role", role);
                item.put("content", text);
                input.put(item);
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
                    input.put(item);
                }
            }
        }
        return input;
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
                String delta = optText(chunk, "delta");
                if (!delta.isEmpty()) {
                    reasoningAll.append(delta);
                    emitReasoning(cb, delta);
                }
            } else if ("response.output_item.done".equals(type)) {
                JSONObject item = chunk.optJSONObject("item");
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
            } else if ("response.completed".equals(type)
                    || "response.done".equals(type)) {
                JSONObject response = chunk.optJSONObject("response");
                if (response != null) {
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
                                TreeMap<Integer, JSONObject> callsByIndex,
                                Callback cb) {
        try {
            JSONObject json = new JSONObject(Io.stripBom(body.trim()));
            applyUsage(json, result);
            if (responseApi()) {
                String text = responsesOutputText(json);
                if (!text.isEmpty()) {
                    content.append(text);
                    emitToken(cb, text);
                }
                JSONArray output = json.optJSONArray("output");
                if (output != null) {
                    for (int i = 0; i < output.length(); i++) {
                        JSONObject item = output.optJSONObject(i);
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
            return usage.optInt("cache_read_input_tokens", -1);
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
            result.promptTokens = usage.optInt("input_tokens", -1);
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
                        fn.put("name", fn.optString("name", "") + name);
                    }
                    String args = fnFragment.optString("arguments", "");
                    if (!args.isEmpty()) {
                        fn.put("arguments", fn.optString("arguments", "") + args);
                    }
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
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append('\n');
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
        if (o == null || o.isNull(key)) return "";
        String v = o.optString(key, "");
        return "null".equals(v) ? "" : v;
    }

    private void emitToken(Callback cb, String token) {
        if (token != null) streamedThisRound += token.length();
        cb.onToken(token);
    }

    private void emitReasoning(Callback cb, String token) {
        if (!reasoningEnabled()) return;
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
        String low = m.toLowerCase(java.util.Locale.ROOT);
        if (low.contains("cleartext")) {
            return "接口是 http 明文地址，系统拦截了明文流量；"
                    + "更新到最新版 PyNova 后可直接使用，或把 Base URL 改成 https。";
        }
        if (e instanceof java.net.UnknownHostException
                || low.contains("unable to resolve host")) {
            return "找不到这个地址，检查 Base URL 的域名/IP 是否写对、网络是否通。";
        }
        if (e instanceof java.net.SocketTimeoutException
                || low.contains("timed out") || low.contains("timeout")) {
            return "连接超时，接口没响应；检查地址、端口和网络，或稍后重试。";
        }
        if (e instanceof java.net.ConnectException
                || low.contains("connection refused")
                || low.contains("failed to connect")) {
            return "连不上这个地址（连接被拒绝），检查 IP/端口对不对、"
                    + "网关服务有没有启动、手机和网关是否在同一网络。";
        }
        if (low.contains("ssl") || low.contains("certificate")
                || low.contains("handshake")) {
            return "https 证书校验失败；如果是自签证书或局域网网关，"
                    + "可以改用 http 地址。";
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
