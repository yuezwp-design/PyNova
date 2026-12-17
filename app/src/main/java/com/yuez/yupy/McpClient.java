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
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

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
    private volatile boolean initialized = false;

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
    public synchronized JSONArray listTools() throws Exception {
        ensureInitialized();
        JSONArray tools = new JSONArray();
        String cursor = null;
        for (int page = 0; page < 10; page++) {
            JSONObject params = new JSONObject();
            if (cursor != null && !cursor.isEmpty()) params.put("cursor", cursor);
            JSONObject result = rpc("tools/list", params);
            JSONArray listed = result == null ? null : result.optJSONArray("tools");
            if (listed != null) {
                for (int i = 0; i < listed.length(); i++) {
                    JSONObject tool = listed.optJSONObject(i);
                    if (tool == null) continue;
                    String original = tool.optString("name", "");
                    if (original.isEmpty()) continue;
                    String prefixed = prefixToolName(
                            server == null ? "" : server.id, original);
                    prefixedToOriginal.put(prefixed, original);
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
            if (cursor.isEmpty()) break;
        }
        return tools;
    }

    /**
     * Calls a tool by its prefixed (or original) name and returns the
     * concatenated text content. Throws with the server's message
     * when the tool reports isError.
     */
    public synchronized String callTool(String toolName, JSONObject args) throws Exception {
        ensureInitialized();
        String original = prefixedToOriginal.get(toolName);
        if (original == null) {
            String[] parts = splitToolName(toolName);
            original = parts == null ? toolName : parts[1];
        }
        JSONObject params = new JSONObject();
        params.put("name", original);
        params.put("arguments", args == null ? new JSONObject() : args);
        JSONObject result = rpc("tools/call", params);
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
            throw new Exception(text.length() == 0
                    ? "MCP 工具执行失败：" + original : text.toString());
        }
        return text.toString();
    }

    /** Connects and lists tools; returns a human-readable summary. */
    public String testConnection() throws Exception {
        JSONArray tools = listTools();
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
        conn.setReadTimeout(60000);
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
            if (body.trim().isEmpty()) return new JSONObject();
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

    private static String snippet(String body) {
        String s = body == null ? "" : body.trim().replace('\n', ' ');
        return s.length() > 160 ? s.substring(0, 160) : s;
    }

}
