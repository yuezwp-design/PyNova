package com.yuez.yupy;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Dev-workflow tools for v1.9.0 (tool-gap A1/A4/A5), split out
 * like ExtraEditTools/ExtraRunTools: isExtra(name) to route,
 * addSchemas(tools) to offer them to the model, handle(ctx,
 * confirmer, name, args) to execute. Every result is a JSON
 * object string; handle() never throws.
 *
 * - run_tests: real unittest discover (pattern, per-test
 *   pass/fail/error/skip + duration + failure detail) or pytest
 *   (preinstalled 8.3.5; junitxml parsed back into the same
 *   shape). framework=auto runs unittest first and falls back
 *   to pytest when unittest discovers nothing. coverage=true
 *   wraps the run in coverage.py (preinstalled 7.6.10) and
 *   returns per-file percent + uncovered line numbers. Test
 *   code is user code, so this is CAT_TERMINAL and gates like
 *   the other run tools.
 * - git_status / git_log / git_diff: read-only dulwich (already
 *   preinstalled; the sh git stub stays a stub). A directory
 *   that is not a repo (discover walks up) returns error
 *   no_repo with a git_init hint instead of ide.py's silent
 *   auto-init, which is wrong for a read tool.
 * - git_init / git_commit: writes, CAT_FILE, ask-confirm in ask
 *   mode. Commit stages everything by default, or only the
 *   given paths; identity honours repo config, then the same
 *   PyNova default ide.py uses.
 * - read_crash_log: read-only view of CrashLog's redacted
 *   filesDir/crash_logs entries.
 *
 * Python work runs through ExtraRunTools.runHelperScript (the
 * :run RunnerService headless protocol); config travels as one
 * JSON argv so env values never appear in a command line the
 * audit log could echo (BuiltinTools.argsSummary also masks
 * env). Available in both client and dev builds; self_check
 * stays dev-only in ExtraRunTools.
 */
public final class ExtraDevTools {

    private ExtraDevTools() {}

    private static final int DEFAULT_TIMEOUT = 60;
    private static final int MAX_TIMEOUT = 600;

    /** Display catalogue: {name, chinese label, description}. */
    public static final String[][] CATALOG = {
            {"run_tests", "运行测试", "unittest discover 真跑测试（pytest 需先 pip_install），结构化结果，可带 coverage 未覆盖行"},
            {"git_status", "Git 状态", "dulwich 查分支/暂存/未暂存/未跟踪（只读）"},
            {"git_log", "Git 提交历史", "dulwich 查最近提交（只读）"},
            {"git_diff", "Git 差异", "dulwich 看已跟踪文件相对 HEAD 的 unified diff（只读）"},
            {"git_init", "初始化 Git 仓库", "dulwich 在项目目录建 .git"},
            {"git_commit", "Git 提交", "dulwich 暂存并提交（默认全部，可指定 paths）"},
            {"read_crash_log", "读崩溃日志", "读 App 最近崩溃/异常日志（已脱敏，只读）"},
            {"fetch_url", "抓取 URL", "GET http/https 返回状态/类型/正文（截断保护）"},
            {"insert_at_cursor", "插入到光标", "把文本插入编辑器光标处（回编辑器页生效）"},
            {"replace_selection", "替换选区", "用文本替换编辑器当前选区（无选区不改）"},
            {"data_preview", "数据预览", "csv/json/jsonl/txt 列名+前 N 行+总行数（只读）"},
            {"apply_unified_diff", "应用 diff", "把 unified diff 应用到项目文件，上下文对不上不改"},
            {"pip_check", "依赖检查", "按 dist-info 检查已装包缺失依赖（只读）"},
            {"rename_symbol", "重命名符号", "项目 .py 内词边界重命名，可先 preview"},
            {"list_conversations", "列会话", "AI 历史会话清单：标题/模型/条数/更新时间（只读）"},
            {"read_conversation", "读会话", "读某个 AI 会话最近消息（截断保护，只读）"},
            {"get_ai_settings", "读 AI 设置", "默认模型/思考深度/联网/保留条数等（不含 Key 与地址）"},
            {"set_ai_settings", "改 AI 设置", "改思考深度/联网/保留条数/通知/token 行（不改供应商与 Key）"},
    };

    public static boolean isExtra(String name) {
        if (name == null) return false;
        for (String[] row : CATALOG) {
            if (row[0].equals(name)) return true;
        }
        return false;
    }

    /** Permission category of a tool (AiStore.CAT_*). */
    public static String categoryOf(String name) {
        if (name == null) return AiStore.CAT_READ;
        switch (name) {
            case "run_tests":
                return AiStore.CAT_TERMINAL;
            case "git_init":
            case "git_commit":
            case "insert_at_cursor":
            case "replace_selection":
            case "apply_unified_diff":
            case "rename_symbol":
                return AiStore.CAT_FILE;
            case "set_ai_settings":
                return AiStore.CAT_SETTINGS;
            default:
                return AiStore.CAT_READ;
        }
    }

    // ---------- schemas (same shape as BuiltinTools.schemas) ----------

    public static void addSchemas(JSONArray tools) throws Exception {
        JSONObject testProps = new JSONObject();
        testProps.put("path", stringProp(
                "可选：测试文件或目录（项目内相对或绝对路径）；不填跑当前项目根目录"));
        testProps.put("framework", enumProp(
                "可选：auto（默认，先 unittest discover，没发现测试再用 pytest）/ unittest / pytest",
                "auto", "unittest", "pytest"));
        testProps.put("pattern", stringProp(
                "可选：unittest discover 的文件名模式，默认 test*.py（如 test_*.py、*_test.py）"));
        testProps.put("coverage", boolProp(
                "可选：true 时用 coverage 统计覆盖率，返回每文件 percent 与未覆盖行号 missingLines"));
        testProps.put("argv", argvProp());
        testProps.put("env", envProp());
        testProps.put("cwd", cwdProp());
        testProps.put("timeoutSeconds", intProp(
                "超时秒数 1-600，默认 60（测试套件通常比单文件运行慢）"));
        tools.put(tool("run_tests",
                "真运行项目测试并返回结构化结果：passed/failed/errors/skipped/total、"
                        + "durationMs、details 每条含 name/status/message/durationMs、"
                        + "frameworkUsed 说明实际用的框架。unittest 走 discover，"
                        + "pytest/coverage 未预置，需先 pip_install 安装后才能跑 test_* 函数；未装时 auto 走 unittest。coverage=true 附未覆盖行（需已装 coverage）。"
                        + "改完代码验证、用户说跑测试时用它，不要只看代码猜结果。"
                        + "受终端权限等级控制",
                testProps, new JSONArray()));

        JSONObject gitPathProps = new JSONObject();
        gitPathProps.put("path", stringProp(
                "可选：仓库目录（项目内相对或绝对路径，子目录也可，会向上找 .git）；不填用当前项目目录"));
        tools.put(tool("git_status",
                "查 Git 状态（只读，dulwich 实现，sh 里没有 git 命令）：branch/head/"
                        + "staged/unstaged/untracked/clean。不是仓库时返回 no_repo 并提示 git_init",
                gitPathProps, new JSONArray()));

        JSONObject gitLogProps = new JSONObject();
        gitLogProps.put("path", stringProp(
                "可选：仓库目录（相对或绝对，子目录也可）；不填用当前项目目录"));
        gitLogProps.put("limit", intProp("可选：返回最近多少条提交，1-200，默认 20"));
        tools.put(tool("git_log",
                "查 Git 提交历史（只读）：commits 每条含 commit/short/message/author/time。"
                        + "不是仓库时返回 no_repo 并提示 git_init",
                gitLogProps, new JSONArray()));

        JSONObject gitDiffProps = new JSONObject();
        gitDiffProps.put("path", stringProp(
                "可选：仓库目录（相对或绝对，子目录也可）；不填用当前项目目录"));
        gitDiffProps.put("file", stringProp(
                "可选：只看这一个已跟踪文件的 diff（仓库内相对路径，如 main.py）"));
        tools.put(tool("git_diff",
                "看已跟踪文件相对 HEAD 的 unified diff（只读，暂存+未暂存合并；"
                        + "未跟踪文件只列在 untracked 不进 diff）。不是仓库时返回 no_repo",
                gitDiffProps, new JSONArray()));

        JSONObject gitInitProps = new JSONObject();
        gitInitProps.put("path", stringProp(
                "可选：要初始化的目录（相对或绝对）；不填用当前项目目录。已是仓库时不重复初始化"));
        tools.put(tool("git_init",
                "在目录里初始化 Git 仓库（dulwich 建 .git）。受文件权限等级控制，询问权限下先确认",
                gitInitProps, new JSONArray()));

        JSONObject gitCommitProps = new JSONObject();
        gitCommitProps.put("message", stringProp("提交信息，不能为空"));
        gitCommitProps.put("path", stringProp(
                "可选：仓库目录（相对或绝对，子目录也可）；不填用当前项目目录"));
        JSONObject pathsProp = new JSONObject();
        pathsProp.put("type", "array");
        JSONObject pathsItems = new JSONObject();
        pathsItems.put("type", "string");
        pathsProp.put("items", pathsItems);
        pathsProp.put("description",
                "可选：只暂存并提交这些文件（仓库内相对路径数组）；不填暂存全部改动（git add -A 语义）");
        gitCommitProps.put("paths", pathsProp);
        gitCommitProps.put("authorName", stringProp(
                "可选：提交者名；不填用仓库 user.name 配置，再不填用 PyNova 默认身份"));
        gitCommitProps.put("authorEmail", stringProp(
                "可选：提交者邮箱（与 authorName 一起填才生效）"));
        tools.put(tool("git_commit",
                "暂存并提交（dulwich）：默认全部改动，paths 指定则只提交那些文件；"
                        + "没有可提交改动时 committed=false。不是仓库时返回 no_repo 提示先 git_init。"
                        + "受文件权限等级控制，询问权限下先确认",
                gitCommitProps, new JSONArray().put("message")));

        JSONObject crashProps = new JSONObject();
        crashProps.put("limit", intProp(
                "可选：返回最近多少条崩溃记录，1-5，默认 3"));
        tools.put(tool("read_crash_log",
                "读 App 最近的崩溃/异常日志（只读，已脱敏）：每条含 time/thread/exception/"
                        + "message/stack。用户说 App 闪退/崩溃时先用它取证；没有记录时 count=0 并说明"
                        + "捕获范围，不要凭空猜崩溃原因",
                crashProps, new JSONArray()));

        JSONObject fetchProps = new JSONObject();
        fetchProps.put("url", stringProp("http/https 地址"));
        fetchProps.put("maxChars", intProp("可选：正文最多返回字符，默认 100000，上限 500000"));
        tools.put(tool("fetch_url", "GET 抓取 URL 正文（状态码/contentType/text，超长截断）",
                fetchProps, new JSONArray().put("url")));
        JSONObject insertProps = new JSONObject();
        insertProps.put("text", stringProp("要插入/替换的文本"));
        tools.put(tool("insert_at_cursor", "把文本排队插入编辑器光标处，回到编辑器页自动插入",
                insertProps, new JSONArray().put("text")));
        tools.put(tool("replace_selection", "把文本排队替换编辑器当前选区，无选区时不改",
                insertProps, new JSONArray().put("text")));
        JSONObject dataProps = new JSONObject();
        dataProps.put("path", stringProp("数据文件路径（项目内相对或绝对）"));
        dataProps.put("rows", intProp("可选：预览行数，默认 20，上限 200"));
        tools.put(tool("data_preview", "预览 csv/tsv/json/txt：列名、前 N 行、总行数/大小（只读）",
                dataProps, new JSONArray().put("path")));
        JSONObject diffProps = new JSONObject();
        diffProps.put("path", stringProp("目标文件路径（项目内）"));
        diffProps.put("diff", stringProp("unified diff 文本（@@ hunk）"));
        tools.put(tool("apply_unified_diff", "应用 unified diff 到文件；任一 hunk 上下文对不上则整体不改",
                diffProps, new JSONArray().put("path").put("diff")));
        tools.put(tool("pip_check", "检查已安装包的依赖完整性（dist-info Requires-Dist），报告缺失依赖",
                new JSONObject(), new JSONArray()));
        JSONObject renameProps = new JSONObject();
        renameProps.put("path", stringProp("文件或目录（项目内）；目录递归 .py"));
        renameProps.put("oldName", stringProp("旧标识符"));
        renameProps.put("newName", stringProp("新标识符"));
        renameProps.put("preview", boolProp("可选：true 只统计不修改"));
        tools.put(tool("rename_symbol", "词边界重命名标识符（字符串/注释内同名也会改），可 preview 先看影响",
                renameProps, new JSONArray().put("path").put("oldName").put("newName")));
        JSONObject convProps = new JSONObject();
        convProps.put("limit", intProp("可选：返回最近多少个会话，默认 20，上限 100"));
        tools.put(tool("list_conversations",
                "列 AI 历史会话（只读）：id/title/model/messageCount/updatedAt，不含消息正文",
                convProps, new JSONArray()));
        JSONObject readConvProps = new JSONObject();
        readConvProps.put("id", stringProp("会话 id（list_conversations 返回）"));
        readConvProps.put("limit", intProp("可选：读最近多少条消息，默认 20，上限 100，每条截断 2000 字"));
        tools.put(tool("read_conversation",
                "读某个 AI 会话最近消息（只读，role+content 截断；不含系统提示与思考原文）",
                readConvProps, new JSONArray().put("id")));
        tools.put(tool("get_ai_settings",
                "读 AI 设置（只读）：默认供应商名/模型、思考深度、联网开关、上下文保留条数、完成通知、token 行。不返回 API Key 与接口地址",
                new JSONObject(), new JSONArray()));
        JSONObject setAiProps = new JSONObject();
        setAiProps.put("thinkingDepth", intProp("可选：思考深度 0-100"));
        setAiProps.put("webSearchOn", boolProp("可选：联网搜索开关"));
        setAiProps.put("contextKeepRecent", intProp("可选：上下文保留最近条数，0=不限（同时决定首屏渲染条数）"));
        setAiProps.put("notifyOnDone", boolProp("可选：生成完成通知"));
        setAiProps.put("showTokenRow", boolProp("可选：显示 token 行"));
        tools.put(tool("set_ai_settings",
                "改 AI 设置（思考深度/联网/保留条数/通知/token 行）；供应商、模型与 Key 不在此改。受设置权限等级控制",
                setAiProps, new JSONArray()));
    }

    private static JSONObject argvProp() throws Exception {
        JSONObject p = new JSONObject();
        p.put("type", "array");
        JSONObject items = new JSONObject();
        items.put("type", "string");
        p.put("items", items);
        p.put("description",
                "可选：命令行参数数组，运行时进 sys.argv[1:]（如 [\"--verbose\",\"data.txt\"]）");
        return p;
    }

    private static JSONObject envProp() throws Exception {
        JSONObject p = new JSONObject();
        p.put("type", "object");
        JSONObject values = new JSONObject();
        values.put("type", "string");
        p.put("additionalProperties", values);
        p.put("description",
                "可选：环境变量对象，如 {\"DEBUG\":\"1\"}；值只传给运行进程，"
                        + "不进工具日志明文（日志只记变量名）");
        return p;
    }

    private static JSONObject cwdProp() throws Exception {
        return stringProp(
                "可选：运行工作目录（项目内相对或绝对路径）；不填用当前项目目录");
    }

    private static JSONObject stringProp(String description) throws Exception {
        JSONObject p = new JSONObject();
        p.put("type", "string");
        p.put("description", description);
        return p;
    }

    private static JSONObject boolProp(String description) throws Exception {
        JSONObject p = new JSONObject();
        p.put("type", "boolean");
        p.put("description", description);
        return p;
    }

    private static JSONObject intProp(String description) throws Exception {
        JSONObject p = new JSONObject();
        p.put("type", "integer");
        p.put("description", description);
        return p;
    }

    private static JSONObject enumProp(String description, String... values)
            throws Exception {
        JSONObject p = new JSONObject();
        p.put("type", "string");
        p.put("description", description);
        JSONArray options = new JSONArray();
        for (String v : values) options.put(v);
        p.put("enum", options);
        return p;
    }

    private static JSONObject tool(String name, String description,
                                   JSONObject properties,
                                   JSONArray required) throws Exception {
        JSONObject params = new JSONObject();
        params.put("type", "object");
        params.put("properties", properties);
        params.put("required", required);
        params.put("additionalProperties", false);
        JSONObject fn = new JSONObject();
        fn.put("name", name);
        fn.put("description", description);
        fn.put("parameters", params);
        JSONObject entry = new JSONObject();
        entry.put("type", "function");
        entry.put("function", fn);
        return entry;
    }

    // ---------- execution ----------

    /**
     * Runs one dev-workflow tool. Always returns a JSON object
     * string; never throws. The caller owns the per-tool enable
     * switch and the audit log entry (same as BuiltinTools).
     */
    public static String handle(Context ctx,
                                BuiltinTools.ActionConfirmer confirmer,
                                String name, JSONObject args) {
        if (args == null) args = new JSONObject();
        if (ctx == null) return errorJson("no_context", "没有可用的 Context");
        Context app = ctx.getApplicationContext();
        CrashLog.install(app);
        try {
            switch (name == null ? "" : name) {
                case "run_tests":
                    return runTests(app, confirmer, args);
                case "git_status":
                    return git(app, confirmer, "status", args);
                case "git_log":
                    return git(app, confirmer, "log", args);
                case "git_diff":
                    return git(app, confirmer, "diff", args);
                case "git_init":
                    return git(app, confirmer, "init", args);
                case "git_commit":
                    return git(app, confirmer, "commit", args);
                case "read_crash_log":
                    return readCrashLog(app, args.optInt("limit", 3));
                case "fetch_url":
                    return fetchUrl(args.optString("url", ""),
                            args.optInt("maxChars", 0));
                case "insert_at_cursor":
                case "replace_selection":
                    return queueEditorInsert(app, confirmer, name,
                            args.optString("text", ""));
                case "data_preview":
                    return dataPreview(app, args.optString("path", ""),
                            args.optInt("rows", 0));
                case "apply_unified_diff":
                    return applyUnifiedDiff(app, confirmer,
                            args.optString("path", ""),
                            args.optString("diff", ""));
                case "pip_check":
                    return pipCheck(app);
                case "list_conversations":
                    return listConversations(app, args.optInt("limit", 20));
                case "read_conversation":
                    return readConversation(app, args.optString("id", ""),
                            args.optInt("limit", 20));
                case "get_ai_settings":
                    return getAiSettings(app);
                case "set_ai_settings":
                    return setAiSettings(app, confirmer, args);
                case "rename_symbol":
                    return renameSymbol(app, confirmer,
                            args.optString("path", ""),
                            args.optString("oldName", ""),
                            args.optString("newName", ""),
                            args.optBoolean("preview", false));
                default:
                    return errorJson("unknown_tool", "未知工具：" + name);
            }
        } catch (Exception e) {
            String msg = e.getMessage();
            return errorJson("exception",
                    msg == null || msg.isEmpty()
                            ? e.getClass().getSimpleName() : msg);
        }
    }

    private static String listConversations(Context ctx, int limit)
            throws Exception {
        AiStore store = new AiStore(ctx);
        java.util.List<AiStore.Conversation> all = store.conversations();
        all.sort((a, b) -> Long.compare(b.updatedAt, a.updatedAt));
        int n = Math.max(1, Math.min(100, limit <= 0 ? 20 : limit));
        JSONArray rows = new JSONArray();
        for (int i = 0; i < Math.min(n, all.size()); i++) {
            AiStore.Conversation c = all.get(i);
            JSONObject row = new JSONObject();
            row.put("id", c.id);
            row.put("title", c.title);
            row.put("model", c.model);
            row.put("messageCount",
                    c.messages == null ? 0 : c.messages.length());
            row.put("updatedAt", c.updatedAt);
            rows.put(row);
        }
        JSONObject o = okJson();
        o.put("total", all.size());
        o.put("conversations", rows);
        return o.toString();
    }

    private static String readConversation(Context ctx, String id,
                                           int limit) throws Exception {
        if (id == null || id.trim().isEmpty()) {
            return errorJson("bad_id", "需要会话 id，先用 list_conversations 查");
        }
        AiStore store = new AiStore(ctx);
        AiStore.Conversation c = store.conversation(id.trim());
        if (c == null) return errorJson("not_found", "会话不存在：" + id);
        int total = c.messages == null ? 0 : c.messages.length();
        int n = Math.max(1, Math.min(100, limit <= 0 ? 20 : limit));
        JSONArray rows = new JSONArray();
        for (int i = Math.max(0, total - n); i < total; i++) {
            JSONObject m = c.messages.optJSONObject(i);
            if (m == null) continue;
            String role = m.optString("role", "");
            if ("system".equals(role)) continue;
            Object content = m.opt("content");
            String text = content instanceof String ? (String) content
                    : content == null ? "" : content.toString();
            if (text.length() > 2000) {
                text = text.substring(0, 2000) + "…（已截断）";
            }
            JSONObject row = new JSONObject();
            row.put("role", role);
            row.put("content", text);
            rows.put(row);
        }
        JSONObject o = okJson();
        o.put("id", c.id);
        o.put("title", c.title);
        o.put("total", total);
        o.put("messages", rows);
        return o.toString();
    }

    private static String getAiSettings(Context ctx) throws Exception {
        AiStore store = new AiStore(ctx);
        AiStore.Provider provider = store.provider(store.defaultProviderId());
        JSONObject o = okJson();
        o.put("defaultProvider", provider == null ? "" : provider.name);
        o.put("defaultModel", store.defaultModel());
        o.put("thinkingDepth", store.thinkingDepth());
        o.put("webSearchOn", store.webSearchOn());
        o.put("contextKeepRecent", store.contextKeepRecent());
        o.put("notifyOnDone", store.notifyOnDone());
        o.put("showTokenRow", store.showTokenRow());
        return o.toString();
    }

    private static String setAiSettings(Context ctx,
            BuiltinTools.ActionConfirmer confirmer, JSONObject args)
            throws Exception {
        String denied = ExtraRunTools.gate(ctx, confirmer,
                "set_ai_settings", AiStore.CAT_SETTINGS,
                "AI 想修改 AI 设置", "工具：set_ai_settings " + args.toString(), true);
        if (denied != null) return denied;
        AiStore store = new AiStore(ctx);
        JSONObject changed = new JSONObject();
        if (args.has("thinkingDepth")) {
            int v = Math.max(0, Math.min(100, args.optInt("thinkingDepth", 50)));
            store.setThinkingDepth(v);
            changed.put("thinkingDepth", v);
        }
        if (args.has("webSearchOn")) {
            boolean v = args.optBoolean("webSearchOn", false);
            store.setWebSearchOn(v);
            changed.put("webSearchOn", v);
        }
        if (args.has("contextKeepRecent")) {
            int v = Math.max(0, args.optInt("contextKeepRecent", 0));
            store.setContextKeepRecent(v);
            changed.put("contextKeepRecent", v);
        }
        if (args.has("notifyOnDone")) {
            boolean v = args.optBoolean("notifyOnDone", false);
            store.setNotifyOnDone(v);
            changed.put("notifyOnDone", v);
        }
        if (args.has("showTokenRow")) {
            boolean v = args.optBoolean("showTokenRow", true);
            store.setShowTokenRow(v);
            changed.put("showTokenRow", v);
        }
        if (changed.length() == 0) {
            return errorJson("no_change",
                    "没有可改的字段：thinkingDepth/webSearchOn/contextKeepRecent/notifyOnDone/showTokenRow");
        }
        JSONObject o = okJson();
        o.put("changed", changed);
        return o.toString();
    }

    private static JSONObject okJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", true);
        } catch (Exception ignored) {
        }
        return o;
    }

    private static String errorJson(String code, String message) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false);
            o.put("error", code);
            o.put("message", message == null ? "" : message);
        } catch (Exception ignored) {
        }
        return o.toString();
    }

    /** Repo/test target: explicit path resolved + allow-listed,
     *  else the project work dir. Returns null + errorOut filled. */
    private static File resolveTarget(Context ctx, String path,
                                      String[] errorOut) {
        JSONObject snap = ExtraRunTools.snapshot(ctx);
        if (path == null || path.trim().isEmpty()) {
            return ExtraRunTools.workDir(ctx, snap);
        }
        File target = ExtraRunTools.resolvePath(ctx, snap, path.trim());
        if (!ExtraRunTools.isAllowedPath(ctx, snap, target)) {
            errorOut[0] = errorJson("outside_project",
                    "不允许访问项目外路径 " + path);
            return null;
        }
        return target;
    }

    // ---------- run_tests ----------

    private static String runTests(Context ctx,
                                   BuiltinTools.ActionConfirmer confirmer,
                                   JSONObject args) throws Exception {
        String framework = args.optString("framework", "auto")
                .trim().toLowerCase(java.util.Locale.US);
        if (!framework.equals("auto") && !framework.equals("unittest")
                && !framework.equals("pytest")) {
            return errorJson("bad_framework",
                    "framework 只能是 auto/unittest/pytest，收到：" + framework);
        }
        String pattern = args.optString("pattern", "test*.py").trim();
        if (pattern.isEmpty()) pattern = "test*.py";
        boolean coverage = args.optBoolean("coverage", false);
        BuiltinTools.RunConfig runCfg = BuiltinTools.parseRunConfig(args);
        if (runCfg.error != null) return runCfg.error;

        String[] errorOut = new String[1];
        File target = resolveTarget(ctx, args.optString("path", ""), errorOut);
        if (target == null) return errorOut[0];
        if (!target.exists()) {
            return errorJson("not_found",
                    "测试路径不存在：" + target.getAbsolutePath());
        }
        File work = ExtraRunTools.workDir(ctx, ExtraRunTools.snapshot(ctx));
        File cwd = BuiltinTools.resolveRunCwd(ctx, runCfg.cwd, work);
        if (cwd == null) {
            return errorJson("bad_cwd",
                    "cwd 不存在或不在项目内：" + runCfg.cwd);
        }

        String denied = ExtraRunTools.gate(ctx, confirmer, "run_tests",
                AiStore.CAT_TERMINAL, "AI 想运行测试",
                "工具：run_tests\n路径：" + target.getAbsolutePath()
                        + "\n框架：" + framework
                        + (coverage ? "（带 coverage）" : "")
                        + runCfg.confirmSuffix()
                        + "\n后台无界面执行测试代码，结果回对话。", true);
        if (denied != null) return denied;

        JSONObject cfg = new JSONObject();
        cfg.put("path", target.getAbsolutePath());
        cfg.put("workDir", cwd.getAbsolutePath());
        cfg.put("framework", framework);
        cfg.put("pattern", pattern);
        cfg.put("coverage", coverage);
        if (runCfg.env != null) cfg.put("env", runCfg.env);
        if (runCfg.argv != null) cfg.put("argv", runCfg.argvJson());
        int timeout = Math.max(1, Math.min(MAX_TIMEOUT,
                args.optInt("timeoutSeconds", DEFAULT_TIMEOUT) <= 0
                        ? DEFAULT_TIMEOUT
                        : args.optInt("timeoutSeconds", DEFAULT_TIMEOUT)));
        List<String> argv = new ArrayList<>();
        argv.add(cfg.toString());
        JSONObject[] rawOut = new JSONObject[1];
        JSONObject parsed = ExtraRunTools.runHelperScript(ctx, TEST_SCRIPT,
                "__YUPY_TESTS__", argv, timeout, cwd, rawOut);
        if (parsed == null) {
            JSONObject raw = rawOut[0];
            if (raw != null && !raw.optBoolean("ok", false)) {
                return raw.toString();
            }
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", "test_run_failed");
            o.put("message", raw != null && raw.optBoolean("timedOut", false)
                    ? "测试运行超时（" + timeout + " 秒）已终止，可调大 timeoutSeconds"
                    : "测试进程没有返回结构化结果");
            o.put("output", ExtraRunTools.truncateOutputLines(
                    raw == null ? "" : raw.optString("output", ""), 4000).text);
            return o.toString();
        }
        parsed.put("argv", runCfg.argvJson());
        parsed.put("envKeys", runCfg.envKeysJson());
        parsed.put("cwd", cwd.getAbsolutePath());
        return parsed.toString();
    }

    // ---------- git (dulwich) ----------

    private static String git(Context ctx,
                              BuiltinTools.ActionConfirmer confirmer,
                              String action, JSONObject args)
            throws Exception {
        boolean write = action.equals("init") || action.equals("commit");
        String tool = "git_" + action;
        String[] errorOut = new String[1];
        File repo = resolveTarget(ctx, args.optString("path", ""), errorOut);
        if (repo == null) return errorOut[0];
        if (write) {
            String detail = "工具：" + tool + "\n目录："
                    + repo.getAbsolutePath();
            if (action.equals("commit")) {
                String message = args.optString("message", "").trim();
                if (message.isEmpty()) {
                    return errorJson("empty_message", "提交信息不能为空");
                }
                detail += "\n提交信息：" + message;
                JSONArray paths = args.optJSONArray("paths");
                detail += "\n范围：" + (paths == null || paths.length() == 0
                        ? "全部改动" : paths.toString());
            } else {
                detail += "\n将在此目录创建 .git 仓库（已是仓库则不重复初始化）";
            }
            String denied = ExtraRunTools.gate(ctx, confirmer, tool,
                    AiStore.CAT_FILE,
                    action.equals("commit") ? "AI 想提交 Git" : "AI 想初始化 Git 仓库",
                    detail, true);
            if (denied != null) return denied;
            if (!repo.exists()) repo.mkdirs();
        } else if (!repo.exists()) {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", "no_repo");
            o.put("isRepo", false);
            o.put("repo", repo.getAbsolutePath());
            o.put("message", repo.getAbsolutePath()
                    + " 不存在，还不是 Git 仓库。先用 git_init 初始化，"
                    + "或把 path 指向已有仓库目录。");
            return o.toString();
        }
        JSONObject cfg = new JSONObject();
        cfg.put("action", action);
        cfg.put("repo", repo.getAbsolutePath());
        if (action.equals("log")) {
            cfg.put("limit", Math.max(1, Math.min(200,
                    args.optInt("limit", 20))));
        }
        if (action.equals("diff")) {
            cfg.put("file", args.optString("file", ""));
        }
        if (action.equals("commit")) {
            cfg.put("message", args.optString("message", "").trim());
            JSONArray paths = args.optJSONArray("paths");
            if (paths != null && paths.length() > 0) {
                JSONArray clean = new JSONArray();
                for (int i = 0; i < paths.length(); i++) {
                    String p = paths.optString(i, "").trim();
                    if (!p.isEmpty()) clean.put(p);
                }
                if (clean.length() > 0) cfg.put("paths", clean);
            }
            cfg.put("authorName", args.optString("authorName", ""));
            cfg.put("authorEmail", args.optString("authorEmail", ""));
        }
        List<String> argv = new ArrayList<>();
        argv.add(cfg.toString());
        JSONObject[] rawOut = new JSONObject[1];
        JSONObject parsed = ExtraRunTools.runHelperScript(ctx, GIT_SCRIPT,
                "__YUPY_GIT__", argv, action.equals("commit") ? 120 : 60,
                repo.isDirectory() ? repo : null, rawOut);
        if (parsed == null && !write) {
            // First call can fail while the helper process cold-starts;
            // read-only git actions retry once automatically.
            parsed = ExtraRunTools.runHelperScript(ctx, GIT_SCRIPT,
                    "__YUPY_GIT__", argv, 60,
                    repo.isDirectory() ? repo : null, rawOut);
        }
        if (parsed == null) {
            JSONObject raw = rawOut[0];
            if (raw != null && !raw.optBoolean("ok", false)) {
                return raw.toString();
            }
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", "git_failed");
            o.put("message", tool + " 进程没有返回结果");
            o.put("output", ExtraRunTools.truncateOutputLines(
                    raw == null ? "" : raw.optString("output", ""), 2000).text);
            return o.toString();
        }
        return parsed.toString();
    }

    // ---------- read_crash_log ----------

    private static String readCrashLog(Context ctx, int limit)
            throws Exception {
        JSONObject o = okJson();
        JSONArray entries = CrashLog.readEntries(ctx, limit);
        o.put("count", CrashLog.count(ctx));
        o.put("entries", entries);
        o.put("handlerInstalled", CrashLog.isInstalled());
        if (entries.length() == 0) {
            o.put("note", "没有崩溃记录：要么没崩过，要么崩溃发生在崩溃捕获"
                    + "安装之前（捕获在 AI 工具首次使用时安装，之后的主进程"
                    + "未捕获异常会落盘到 filesDir/crash_logs 并脱敏）。"
                    + "不要据此断言从未闪退");
        }
        return o.toString();
    }

    // ---------- embedded Python helpers (verified offline) ----------

    private static final String TEST_SCRIPT =
            "import io, json, os, sys, time, traceback, warnings\n"
            + "warnings.filterwarnings(\"ignore\")\n"
            + "\n"
            + "cfg = json.loads(sys.argv[1])\n"
            + "path = os.path.abspath(cfg.get(\"path\") or \".\")\n"
            + "work = os.path.abspath(cfg.get(\"workDir\") or (path if os.path.isdir(path) else os.path.dirname(path)))\n"
            + "framework = cfg.get(\"framework\") or \"auto\"\n"
            + "pattern = cfg.get(\"pattern\") or \"test*.py\"\n"
            + "want_cov = bool(cfg.get(\"coverage\"))\n"
            + "for k, v in (cfg.get(\"env\") or {}).items():\n"
            + "    os.environ[str(k)] = str(v)\n"
            + "sys.argv = [path] + [str(a) for a in (cfg.get(\"argv\") or [])]\n"
            + "out = {\"framework\": framework, \"path\": path, \"workDir\": work, \"pattern\": pattern}\n"
            + "details = []\n"
            + "stream = io.StringIO()\n"
            + "started = time.time()\n"
            + "cov = None\n"
            + "cov_note = \"\"\n"
            + "if want_cov:\n"
            + "    try:\n"
            + "        from coverage import Coverage\n"
            + "        cov = Coverage(source=[work], omit=[\"*/test_*.py\", \"*/test*.py\", \"*/tests/*\", \"*/__pycache__/*\"])\n"
            + "        cov.start()\n"
            + "    except Exception as e:\n"
            + "        cov = None\n"
            + "        cov_note = \"coverage 不可用（\" + type(e).__name__ + \": \" + str(e) + \"），可用 pip_install 安装 coverage 后重试\"\n"
            + "\n"
            + "\n"
            + "def run_unittest():\n"
            + "    import unittest\n"
            + "    for entry in (work, path if os.path.isdir(path) else os.path.dirname(path)):\n"
            + "        if entry and entry not in sys.path:\n"
            + "            sys.path.insert(0, entry)\n"
            + "    # Purge modules loaded from this tree so re-runs see fresh code.\n"
            + "    local_names = set()\n"
            + "    if os.path.isdir(work):\n"
            + "        for entry in os.listdir(work):\n"
            + "            if entry.endswith(\".py\"):\n"
            + "                local_names.add(entry[:-3])\n"
            + "            elif os.path.isdir(os.path.join(work, entry)):\n"
            + "                local_names.add(entry)\n"
            + "    for mod_name in list(sys.modules):\n"
            + "        if mod_name.split(\".\")[0] in local_names:\n"
            + "            del sys.modules[mod_name]\n"
            + "    loader = unittest.TestLoader()\n"
            + "    suite = unittest.TestSuite()\n"
            + "    if os.path.isdir(path):\n"
            + "        suite.addTests(loader.discover(path, pattern=pattern, top_level_dir=work))\n"
            + "        tests_dir = os.path.join(path, \"tests\")\n"
            + "        if os.path.isdir(tests_dir) and not os.path.isfile(os.path.join(tests_dir, \"__init__.py\")):\n"
            + "            suite.addTests(loader.discover(tests_dir, pattern=pattern, top_level_dir=tests_dir))\n"
            + "    else:\n"
            + "        suite.addTests(loader.discover(os.path.dirname(path), pattern=os.path.basename(path), top_level_dir=work))\n"
            + "    timings = {}\n"
            + "\n"
            + "    class Result(unittest.TextTestResult):\n"
            + "        def startTest(self, test):\n"
            + "            super().startTest(test)\n"
            + "            timings[id(test)] = time.time()\n"
            + "\n"
            + "        def _done(self, test, status, message=\"\"):\n"
            + "            details.append({\"name\": str(test), \"status\": status,\n"
            + "                            \"message\": message[-2000:],\n"
            + "                            \"durationMs\": int((time.time() - timings.get(id(test), time.time())) * 1000)})\n"
            + "\n"
            + "        def addSuccess(self, test):\n"
            + "            super().addSuccess(test)\n"
            + "            self._done(test, \"passed\")\n"
            + "\n"
            + "        def addFailure(self, test, err):\n"
            + "            super().addFailure(test, err)\n"
            + "            self._done(test, \"failed\", self._exc_info_to_string(err, test))\n"
            + "\n"
            + "        def addError(self, test, err):\n"
            + "            super().addError(test, err)\n"
            + "            self._done(test, \"error\", self._exc_info_to_string(err, test))\n"
            + "\n"
            + "        def addSkip(self, test, reason):\n"
            + "            super().addSkip(test, reason)\n"
            + "            self._done(test, \"skipped\", str(reason))\n"
            + "\n"
            + "    old = os.getcwd()\n"
            + "    try:\n"
            + "        if os.path.isdir(work):\n"
            + "            os.chdir(work)\n"
            + "        result = unittest.TextTestRunner(stream=stream, verbosity=2, resultclass=Result).run(suite)\n"
            + "    finally:\n"
            + "        try:\n"
            + "            os.chdir(old)\n"
            + "        except Exception:\n"
            + "            pass\n"
            + "    failed = len(result.failures)\n"
            + "    errors = len(result.errors)\n"
            + "    skipped = len(result.skipped)\n"
            + "    total = result.testsRun\n"
            + "    return {\"passed\": max(0, total - failed - errors - skipped), \"failed\": failed,\n"
            + "            \"errors\": errors, \"skipped\": skipped, \"total\": total}\n"
            + "\n"
            + "\n"
            + "def run_pytest():\n"
            + "    try:\n"
            + "        import pytest\n"
            + "    except Exception as e:\n"
            + "        return None, \"pytest 未安装（\" + type(e).__name__ + \"），可用 pip_install 安装 pytest，或改用 framework=unittest\"\n"
            + "    import tempfile\n"
            + "    import xml.etree.ElementTree as ET\n"
            + "    fd, junit = tempfile.mkstemp(prefix=\"yupy_junit_\", suffix=\".xml\")\n"
            + "    os.close(fd)\n"
            + "    args = [path, \"-q\", \"--capture=sys\", \"-p\", \"no:cacheprovider\",\n"
            + "            \"--junitxml=\" + junit, \"--rootdir=\" + work]\n"
            + "    if pattern and pattern != \"test*.py\":\n"
            + "        args += [\"-o\", \"python_files=\" + pattern]\n"
            + "    old_out, old_err, old_cwd = sys.stdout, sys.stderr, os.getcwd()\n"
            + "    try:\n"
            + "        if os.path.isdir(work):\n"
            + "            os.chdir(work)\n"
            + "        sys.stdout = stream\n"
            + "        sys.stderr = stream\n"
            + "        code = int(pytest.main(args))\n"
            + "    except SystemExit as e:\n"
            + "        code = int(e.code or 0)\n"
            + "    finally:\n"
            + "        sys.stdout, sys.stderr = old_out, old_err\n"
            + "        try:\n"
            + "            os.chdir(old_cwd)\n"
            + "        except Exception:\n"
            + "            pass\n"
            + "    counts = {\"passed\": 0, \"failed\": 0, \"errors\": 0, \"skipped\": 0, \"total\": 0}\n"
            + "    try:\n"
            + "        root = ET.parse(junit).getroot()\n"
            + "        suites = [root] if root.tag == \"testsuite\" else list(root.iter(\"testsuite\"))\n"
            + "        for suite in suites:\n"
            + "            for case in suite.iter(\"testcase\"):\n"
            + "                counts[\"total\"] += 1\n"
            + "                name = ((case.get(\"classname\") or \"\") + \"::\" + (case.get(\"name\") or \"\")).strip(\":\")\n"
            + "                dur = int(float(case.get(\"time\") or 0) * 1000)\n"
            + "                fail = case.find(\"failure\")\n"
            + "                err = case.find(\"error\")\n"
            + "                skip = case.find(\"skipped\")\n"
            + "                if fail is not None:\n"
            + "                    counts[\"failed\"] += 1\n"
            + "                    details.append({\"name\": name, \"status\": \"failed\",\n"
            + "                                    \"message\": ((fail.get(\"message\") or \"\") + \"\\n\" + (fail.text or \"\"))[-2000:],\n"
            + "                                    \"durationMs\": dur})\n"
            + "                elif err is not None:\n"
            + "                    counts[\"errors\"] += 1\n"
            + "                    details.append({\"name\": name, \"status\": \"error\",\n"
            + "                                    \"message\": ((err.get(\"message\") or \"\") + \"\\n\" + (err.text or \"\"))[-2000:],\n"
            + "                                    \"durationMs\": dur})\n"
            + "                elif skip is not None:\n"
            + "                    counts[\"skipped\"] += 1\n"
            + "                    details.append({\"name\": name, \"status\": \"skipped\",\n"
            + "                                    \"message\": skip.get(\"message\") or \"\", \"durationMs\": dur})\n"
            + "                else:\n"
            + "                    counts[\"passed\"] += 1\n"
            + "                    details.append({\"name\": name, \"status\": \"passed\", \"message\": \"\", \"durationMs\": dur})\n"
            + "    except Exception:\n"
            + "        pass\n"
            + "    finally:\n"
            + "        try:\n"
            + "            os.remove(junit)\n"
            + "        except Exception:\n"
            + "            pass\n"
            + "    counts[\"exitCode\"] = code\n"
            + "    return counts, \"\"\n"
            + "\n"
            + "\n"
            + "try:\n"
            + "    if not os.path.exists(path):\n"
            + "        out.update({\"ok\": False, \"error\": \"not_found\", \"message\": \"路径不存在：\" + path})\n"
            + "    else:\n"
            + "        counts = None\n"
            + "        used = framework\n"
            + "        if framework == \"pytest\":\n"
            + "            counts, err = run_pytest()\n"
            + "            if counts is None:\n"
            + "                out.update({\"ok\": False, \"error\": \"pytest_missing\", \"message\": err})\n"
            + "        elif framework == \"unittest\":\n"
            + "            counts = run_unittest()\n"
            + "        else:\n"
            + "            counts = run_unittest()\n"
            + "            used = \"unittest\"\n"
            + "            if counts[\"total\"] == 0:\n"
            + "                del details[:]\n"
            + "                stream.seek(0)\n"
            + "                stream.truncate(0)\n"
            + "                pcounts, err = run_pytest()\n"
            + "                if pcounts is not None and pcounts[\"total\"] > 0:\n"
            + "                    counts = pcounts\n"
            + "                    used = \"pytest\"\n"
            + "                elif pcounts is None:\n"
            + "                    out[\"note\"] = \"unittest 未发现测试；\" + err\n"
            + "        if counts is not None:\n"
            + "            out.update(counts)\n"
            + "            out[\"frameworkUsed\"] = used\n"
            + "            out[\"success\"] = counts[\"failed\"] == 0 and counts[\"errors\"] == 0 and counts[\"total\"] > 0\n"
            + "            out[\"ok\"] = True\n"
            + "            if counts[\"total\"] == 0 and \"note\" not in out:\n"
            + "                out[\"note\"] = \"没有发现测试（pattern=\" + pattern + \"；unittest 找 test*.py 里的 TestCase，pytest 找 test_*.py 里的 test_* 函数）\"\n"
            + "except BaseException:\n"
            + "    out.update({\"ok\": False, \"error\": \"test_run_failed\",\n"
            + "                \"message\": traceback.format_exc()[-2000:]})\n"
            + "finally:\n"
            + "    if cov is not None:\n"
            + "        try:\n"
            + "            cov.stop()\n"
            + "            files = []\n"
            + "            total_stmts = 0\n"
            + "            total_missed = 0\n"
            + "            for fname in sorted(cov.get_data().measured_files()):\n"
            + "                try:\n"
            + "                    _fn, stmts, _excl, missing, _fmt = cov.analysis2(fname)\n"
            + "                except Exception:\n"
            + "                    continue\n"
            + "                if not stmts:\n"
            + "                    continue\n"
            + "                total_stmts += len(stmts)\n"
            + "                total_missed += len(missing)\n"
            + "                files.append({\"file\": os.path.relpath(fname, work),\n"
            + "                              \"statements\": len(stmts),\n"
            + "                              \"missed\": len(missing),\n"
            + "                              \"percent\": round(100.0 * (len(stmts) - len(missing)) / len(stmts), 1),\n"
            + "                              \"missingLines\": list(missing)[:200]})\n"
            + "            out[\"coverage\"] = {\"available\": True,\n"
            + "                               \"percent\": round(100.0 * (total_stmts - total_missed) / total_stmts, 1) if total_stmts else 0.0,\n"
            + "                               \"statements\": total_stmts, \"missed\": total_missed,\n"
            + "                               \"files\": files[:50]}\n"
            + "        except Exception as e:\n"
            + "            out[\"coverage\"] = {\"available\": False, \"note\": \"coverage 统计失败：\" + str(e)}\n"
            + "    elif want_cov:\n"
            + "        out[\"coverage\"] = {\"available\": False, \"note\": cov_note}\n"
            + "out[\"durationMs\"] = int((time.time() - started) * 1000)\n"
            + "out[\"details\"] = details[:200]\n"
            + "text = stream.getvalue()\n"
            + "out[\"output\"] = text[-6000:]\n"
            + "out[\"outputTruncated\"] = len(text) > 6000\n"
            + "print(\"__YUPY_TESTS__\" + json.dumps(out, ensure_ascii=False))\n";
    private static final String GIT_SCRIPT =
            "import difflib, json, os, sys, traceback\n"
            + "\n"
            + "cfg = json.loads(sys.argv[1])\n"
            + "action = cfg.get(\"action\") or \"\"\n"
            + "repo_path = os.path.abspath(cfg.get(\"repo\") or \".\")\n"
            + "out = {\"action\": action, \"repo\": repo_path}\n"
            + "\n"
            + "\n"
            + "def s(v):\n"
            + "    if v is None:\n"
            + "        return \"\"\n"
            + "    if isinstance(v, bytes):\n"
            + "        return v.decode(\"utf-8\", \"replace\")\n"
            + "    return str(v)\n"
            + "\n"
            + "\n"
            + "try:\n"
            + "    from dulwich import porcelain\n"
            + "    from dulwich.repo import Repo\n"
            + "except Exception as e:\n"
            + "    out.update({\"ok\": False, \"error\": \"missing_dependency\",\n"
            + "                \"message\": \"dulwich 不可用（\" + type(e).__name__ + \": \" + str(e) + \"），Git 工具无法使用\"})\n"
            + "    print(\"__YUPY_GIT__\" + json.dumps(out, ensure_ascii=False))\n"
            + "    sys.exit(0)\n"
            + "\n"
            + "\n"
            + "def open_repo():\n"
            + "    try:\n"
            + "        return Repo.discover(repo_path)\n"
            + "    except Exception:\n"
            + "        return None\n"
            + "\n"
            + "\n"
            + "def head_info(r):\n"
            + "    branch = \"\"\n"
            + "    head = \"\"\n"
            + "    try:\n"
            + "        ref = r.refs.read_ref(b\"HEAD\")\n"
            + "        if ref and ref.startswith(b\"ref: \"):\n"
            + "            branch = s(ref[5:])\n"
            + "            if branch.startswith(\"refs/heads/\"):\n"
            + "                branch = branch[len(\"refs/heads/\"):]\n"
            + "    except Exception:\n"
            + "        pass\n"
            + "    try:\n"
            + "        head = s(r.head())\n"
            + "    except Exception:\n"
            + "        head = \"\"\n"
            + "    return branch, head\n"
            + "\n"
            + "\n"
            + "def status_dict(r):\n"
            + "    st = porcelain.status(r.path)\n"
            + "    staged = {}\n"
            + "    for key, paths in (st.staged or {}).items():\n"
            + "        staged[s(key)] = sorted(s(p) for p in paths)\n"
            + "    return {\"staged\": staged,\n"
            + "            \"unstaged\": sorted(s(p) for p in (st.unstaged or [])),\n"
            + "            \"untracked\": sorted(s(p) for p in (st.untracked or []))}\n"
            + "\n"
            + "\n"
            + "def no_repo():\n"
            + "    out.update({\"ok\": False, \"error\": \"no_repo\", \"isRepo\": False,\n"
            + "                \"message\": repo_path + \" 还不是 Git 仓库（向上也未找到 .git）。\"\n"
            + "                           \"先用 git_init 初始化，或把 path 指向已有仓库目录。\"})\n"
            + "\n"
            + "\n"
            + "try:\n"
            + "    if action == \"init\":\n"
            + "        existing = open_repo()\n"
            + "        if existing is not None and os.path.abspath(existing.path) == repo_path:\n"
            + "            branch, head = head_info(existing)\n"
            + "            out.update({\"ok\": True, \"isRepo\": True, \"initialized\": False,\n"
            + "                        \"branch\": branch, \"head\": head,\n"
            + "                        \"message\": \"已经是 Git 仓库，未重复初始化\"})\n"
            + "        else:\n"
            + "            os.makedirs(repo_path, exist_ok=True)\n"
            + "            r = porcelain.init(repo_path)\n"
            + "            if r is None:\n"
            + "                r = Repo(repo_path)\n"
            + "            branch, head = head_info(r)\n"
            + "            out.update({\"ok\": True, \"isRepo\": True, \"initialized\": True,\n"
            + "                        \"branch\": branch, \"head\": head,\n"
            + "                        \"message\": \"已初始化 Git 仓库（dulwich），可用 git_status/git_commit\"})\n"
            + "    else:\n"
            + "        r = open_repo()\n"
            + "        if r is None:\n"
            + "            no_repo()\n"
            + "        else:\n"
            + "            out[\"repo\"] = r.path\n"
            + "            out[\"isRepo\"] = True\n"
            + "            branch, head = head_info(r)\n"
            + "            out[\"branch\"] = branch\n"
            + "            out[\"head\"] = head\n"
            + "            if action == \"status\":\n"
            + "                st = status_dict(r)\n"
            + "                out.update(st)\n"
            + "                out[\"clean\"] = not (st[\"unstaged\"] or st[\"untracked\"]\n"
            + "                                    or any(st[\"staged\"].values()))\n"
            + "                out[\"ok\"] = True\n"
            + "            elif action == \"log\":\n"
            + "                limit = max(1, min(200, int(cfg.get(\"limit\") or 20)))\n"
            + "                commits = []\n"
            + "                if head:\n"
            + "                    for entry in r.get_walker(max_entries=limit):\n"
            + "                        c = entry.commit\n"
            + "                        commits.append({\"commit\": s(c.id), \"short\": s(c.id)[:8],\n"
            + "                                        \"message\": s(c.message).strip(),\n"
            + "                                        \"author\": s(c.author),\n"
            + "                                        \"time\": int(getattr(c, \"commit_time\", 0) or 0)})\n"
            + "                out.update({\"ok\": True, \"commits\": commits, \"count\": len(commits)})\n"
            + "                if not commits:\n"
            + "                    out[\"message\"] = \"仓库还没有任何提交，先 git_commit 提交一次\"\n"
            + "            elif action == \"diff\":\n"
            + "                from dulwich.index import iter_tree_contents\n"
            + "                only = (cfg.get(\"file\") or \"\").strip().replace(os.sep, \"/\")\n"
            + "                head_files = {}\n"
            + "                if head:\n"
            + "                    try:\n"
            + "                        tree_id = r[head.encode()].tree\n"
            + "                        for entry in iter_tree_contents(r.object_store, tree_id):\n"
            + "                            head_files[s(entry.path)] = entry.sha\n"
            + "                    except Exception:\n"
            + "                        head_files = {}\n"
            + "                st = status_dict(r)\n"
            + "                changed = set(st[\"unstaged\"])\n"
            + "                for paths in st[\"staged\"].values():\n"
            + "                    changed.update(paths)\n"
            + "                for p in head_files:\n"
            + "                    if not os.path.isfile(os.path.join(r.path, p)):\n"
            + "                        changed.add(p)\n"
            + "                if only:\n"
            + "                    changed = set(p for p in changed if p == only)\n"
            + "                chunks = []\n"
            + "                for p in sorted(changed):\n"
            + "                    old = b\"\"\n"
            + "                    if p in head_files:\n"
            + "                        try:\n"
            + "                            old = r.object_store[head_files[p]].data\n"
            + "                        except Exception:\n"
            + "                            old = b\"\"\n"
            + "                    full = os.path.join(r.path, p)\n"
            + "                    new = b\"\"\n"
            + "                    if os.path.isfile(full):\n"
            + "                        with open(full, \"rb\") as fh:\n"
            + "                            new = fh.read()\n"
            + "                    if old == new:\n"
            + "                        continue\n"
            + "                    chunks.append(\"diff --git a/%s b/%s\\n\" % (p, p))\n"
            + "                    if b\"\\x00\" in old[:8192] or b\"\\x00\" in new[:8192]:\n"
            + "                        chunks.append(\"Binary files differ\\n\")\n"
            + "                        continue\n"
            + "                    chunks.extend(difflib.unified_diff(\n"
            + "                        old.decode(\"utf-8\", \"replace\").splitlines(keepends=True),\n"
            + "                        new.decode(\"utf-8\", \"replace\").splitlines(keepends=True),\n"
            + "                        fromfile=\"a/\" + p, tofile=\"b/\" + p))\n"
            + "                diff = \"\".join(chunks)\n"
            + "                cap = 20000\n"
            + "                out.update({\"ok\": True, \"diff\": diff[:cap],\n"
            + "                            \"truncated\": len(diff) > cap,\n"
            + "                            \"changedFiles\": sorted(changed),\n"
            + "                            \"untracked\": st[\"untracked\"],\n"
            + "                            \"clean\": not diff and not st[\"untracked\"]})\n"
            + "            elif action == \"commit\":\n"
            + "                message = (cfg.get(\"message\") or \"\").strip()\n"
            + "                if not message:\n"
            + "                    out.update({\"ok\": False, \"error\": \"empty_message\",\n"
            + "                                \"message\": \"提交信息不能为空\"})\n"
            + "                else:\n"
            + "                    paths = cfg.get(\"paths\") or []\n"
            + "                    if paths:\n"
            + "                        targets = []\n"
            + "                        for p in paths:\n"
            + "                            full = p if os.path.isabs(p) else os.path.join(r.path, p)\n"
            + "                            targets.append(os.path.abspath(full))\n"
            + "                        porcelain.add(r.path, paths=targets)\n"
            + "                        rel = [os.path.relpath(t, r.path) for t in targets]\n"
            + "                        try:\n"
            + "                            r.stage(rel)\n"
            + "                        except Exception:\n"
            + "                            pass\n"
            + "                    else:\n"
            + "                        worktree = []\n"
            + "                        for dirpath, dirnames, filenames in os.walk(r.path):\n"
            + "                            dirnames[:] = [d for d in dirnames if d != \".git\"]\n"
            + "                            for name in filenames:\n"
            + "                                worktree.append(os.path.join(dirpath, name))\n"
            + "                        if worktree:\n"
            + "                            porcelain.add(r.path, paths=worktree)\n"
            + "                        try:\n"
            + "                            tracked = [s(p) for p in r.open_index().paths()]\n"
            + "                        except Exception:\n"
            + "                            tracked = []\n"
            + "                        if tracked:\n"
            + "                            r.stage(tracked)\n"
            + "                    st = status_dict(r)\n"
            + "                    if not any(st[\"staged\"].values()):\n"
            + "                        out.update({\"ok\": True, \"committed\": False,\n"
            + "                                    \"message\": \"没有可提交的改动\"})\n"
            + "                    else:\n"
            + "                        author = None\n"
            + "                        name = (cfg.get(\"authorName\") or \"\").strip()\n"
            + "                        email = (cfg.get(\"authorEmail\") or \"\").strip()\n"
            + "                        if name and email:\n"
            + "                            author = (name + \" <\" + email + \">\").encode(\"utf-8\")\n"
            + "                        else:\n"
            + "                            try:\n"
            + "                                conf = r.get_config()\n"
            + "                                n = conf.get((b\"user\",), b\"name\")\n"
            + "                                e2 = conf.get((b\"user\",), b\"email\")\n"
            + "                                if n and e2:\n"
            + "                                    author = n + b\" <\" + e2 + b\">\"\n"
            + "                            except Exception:\n"
            + "                                author = None\n"
            + "                        if author is None:\n"
            + "                            author = b\"PyNova <yupy@localhost>\"\n"
            + "                        sha = porcelain.commit(r.path, message=message.encode(\"utf-8\"),\n"
            + "                                               author=author, committer=author)\n"
            + "                        branch, head = head_info(r)\n"
            + "                        out.update({\"ok\": True, \"committed\": True,\n"
            + "                                    \"commit\": s(sha), \"short\": s(sha)[:8],\n"
            + "                                    \"branch\": branch, \"head\": head or s(sha),\n"
            + "                                    \"commitMessage\": message,\n"
            + "                                    \"staged\": st[\"staged\"]})\n"
            + "            else:\n"
            + "                out.update({\"ok\": False, \"error\": \"unknown_action\",\n"
            + "                            \"message\": \"未知 git 动作：\" + action})\n"
            + "except BaseException:\n"
            + "    out.update({\"ok\": False, \"error\": \"git_failed\",\n"
            + "                \"message\": traceback.format_exc()[-2000:]})\n"
            + "print(\"__YUPY_GIT__\" + json.dumps(out, ensure_ascii=False))\n";
    // ---------- fetch_url / data_preview / diff / pip_check /
    // rename_symbol / editor insert ----------

    /** CGNAT, documentation, benchmarking, ULA and other
     *  non-public ranges Java's isSiteLocal misses. */
    private static boolean isReservedAddress(java.net.InetAddress addr) {
        byte[] b = addr.getAddress();
        if (b.length == 4) {
            int a = b[0] & 0xFF, c = b[1] & 0xFF;
            if (a == 100 && c >= 64 && c <= 127) return true;
            if (a == 192 && c == 0) return true;
            if (a == 198 && (c == 18 || c == 19 || c == 51)) return true;
            if (a == 203 && c == 0) return true;
            if (a >= 240) return true;
            return false;
        }
        if (b.length == 16) {
            int a = b[0] & 0xFF;
            if ((a & 0xFE) == 0xFC) return true;
            // IPv4-mapped ::ffff:a.b.c.d recheck as IPv4.
            boolean mapped = true;
            for (int i = 0; i < 10; i++) if (b[i] != 0) mapped = false;
            if (mapped && (b[10] & 0xFF) == 0xFF && (b[11] & 0xFF) == 0xFF) {
                try {
                    return isReservedAddress(java.net.InetAddress
                            .getByAddress(new byte[]{b[12], b[13], b[14], b[15]}))
                            || (b[12] & 0xFF) == 127 || (b[12] & 0xFF) == 10
                            || ((b[12] & 0xFF) == 172
                                && (b[13] & 0xFF) >= 16 && (b[13] & 0xFF) <= 31)
                            || ((b[12] & 0xFF) == 192 && (b[13] & 0xFF) == 168)
                            || ((b[12] & 0xFF) == 169 && (b[13] & 0xFF) == 254);
                } catch (Exception ignored) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * SSRF-safe fetch: resolve once, validate every address, then
     * connect to the validated IP directly (DNS rebinding / TOCTOU
     * between check and connect cannot swap in a private address).
     * HTTPS keeps SNI + hostname verification against the original
     * host. Redirects re-run the whole validation per hop.
     */
    private static String fetchUrl(String url, int maxChars) throws Exception {
        if (url == null || !(url.startsWith("http://")
                || url.startsWith("https://"))) {
            return errorJson("bad_url", "只支持 http/https URL");
        }
        String current = url;
        for (int hop = 0; hop <= 5; hop++) {
            java.net.URL u = new java.net.URL(current);
            String host = u.getHost();
            if (host == null || host.isEmpty()) {
                return errorJson("bad_url", "URL 缺少主机名");
            }
            java.net.InetAddress[] addrs =
                    java.net.InetAddress.getAllByName(host);
            for (java.net.InetAddress addr : addrs) {
                if (addr.isLoopbackAddress() || addr.isSiteLocalAddress()
                        || addr.isLinkLocalAddress()
                        || addr.isAnyLocalAddress()
                        || addr.isMulticastAddress()
                        || isReservedAddress(addr)) {
                    return errorJson("private_address",
                            "拒绝访问内网/本机地址：" + host);
                }
            }
            boolean https = "https".equals(u.getProtocol());
            int port = u.getPort() >= 0 ? u.getPort()
                    : (https ? 443 : 80);
            String path = u.getFile();
            if (path == null || path.isEmpty()) path = "/";
            java.net.Socket socket = new java.net.Socket();
            try {
                socket.connect(new java.net.InetSocketAddress(
                        addrs[0], port), 15000);
                socket.setSoTimeout(30000);
                if (https) {
                    javax.net.ssl.SSLSocketFactory factory =
                            (javax.net.ssl.SSLSocketFactory)
                                    javax.net.ssl.SSLSocketFactory
                                            .getDefault();
                    javax.net.ssl.SSLSocket ssl =
                            (javax.net.ssl.SSLSocket) factory.createSocket(
                                    socket, host, port, true);
                    javax.net.ssl.SSLParameters params =
                            ssl.getSSLParameters();
                    params.setServerNames(java.util.Collections
                            .singletonList(
                                    new javax.net.ssl.SNIHostName(host)));
                    params.setEndpointIdentificationAlgorithm("HTTPS");
                    ssl.setSSLParameters(params);
                    ssl.startHandshake();
                    socket = ssl;
                }
                String hostHeader = host.contains(":")
                        ? "[" + host + "]" : host;
                if (u.getPort() >= 0) hostHeader += ":" + port;
                String request = "GET " + path + " HTTP/1.1\r\n"
                        + "Host: " + hostHeader + "\r\n"
                        + "User-Agent: PyNova/" + BuildConfig.VERSION_NAME
                        + "\r\nAccept-Encoding: identity\r\n"
                        + "Connection: close\r\n\r\n";
                java.io.OutputStream out = socket.getOutputStream();
                out.write(request.getBytes(
                        java.nio.charset.StandardCharsets.UTF_8));
                out.flush();
                java.io.InputStream in = new java.io.BufferedInputStream(
                        socket.getInputStream());
                String statusLine = readHttpLine(in);
                if (statusLine == null) {
                    return errorJson("fetch_failed", "服务器无响应");
                }
                String[] parts = statusLine.split(" ", 3);
                int code = parts.length > 1
                        ? Integer.parseInt(parts[1]) : 0;
                java.util.Map<String, String> headers =
                        new java.util.HashMap<>();
                String line;
                int headerCount385 = 0;
                while ((line = readHttpLine(in)) != null
                        && !line.isEmpty()) {
                    // vc385: endless header lines from a hostile
                    // server grew the map until the read timeout.
                    if (++headerCount385 > 100) {
                        return errorJson("fetch_failed",
                                "响应头过多");
                    }
                    int colon = line.indexOf(':');
                    if (colon > 0) {
                        headers.put(line.substring(0, colon).trim()
                                        .toLowerCase(java.util.Locale.US),
                                line.substring(colon + 1).trim());
                    }
                }
                if (code == 301 || code == 302 || code == 303
                        || code == 307 || code == 308) {
                    String loc = headers.get("location");
                    if (loc == null || hop == 5) {
                        return errorJson("redirect",
                                "重定向过多或无 Location");
                    }
                    current = new java.net.URL(u, loc).toString();
                    continue;
                }
                int limit = maxChars <= 0 ? 100000
                        : Math.min(500000, maxChars);
                int cap = Math.max(1000, limit) * 3;
                byte[] bodyBytes = readHttpBody(in, headers, cap);
                String body = new String(bodyBytes,
                        java.nio.charset.StandardCharsets.UTF_8);
                boolean truncated = body.length() > limit
                        || bodyBytes.length >= cap;
                if (body.length() > limit) {
                    body = body.substring(0, limit);
                }
                JSONObject o = okJson();
                o.put("url", url);
                o.put("status", code);
                o.put("contentType",
                        headers.getOrDefault("content-type", ""));
                o.put("truncated", truncated);
                o.put("text", body);
                return o.toString();
            } finally {
                try { socket.close(); } catch (Exception ignored) {}
            }
        }
        return errorJson("redirect", "重定向过多");
    }

    private static String readHttpLine(java.io.InputStream in)
            throws Exception {
        java.io.ByteArrayOutputStream buf =
                new java.io.ByteArrayOutputStream();
        int b;
        boolean any = false;
        while ((b = in.read()) >= 0) {
            any = true;
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
            if (buf.size() > 16384) break;
        }
        if (!any && buf.size() == 0) return null;
        return buf.toString("UTF-8");
    }

    private static byte[] readHttpBody(java.io.InputStream in,
            java.util.Map<String, String> headers, int cap)
            throws Exception {
        java.io.ByteArrayOutputStream out =
                new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        String encoding = headers.getOrDefault(
                "transfer-encoding", "");
        if (encoding.toLowerCase(java.util.Locale.US)
                .contains("chunked")) {
            while (out.size() < cap) {
                String sizeLine = readHttpLine(in);
                if (sizeLine == null) break;
                int semi = sizeLine.indexOf(';');
                if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
                int size;
                try {
                    size = Integer.parseInt(sizeLine.trim(), 16);
                } catch (NumberFormatException e) {
                    break;
                }
                if (size <= 0) break;
                int remaining = size;
                while (remaining > 0 && out.size() < cap) {
                    int n = in.read(buf, 0,
                            Math.min(buf.length, remaining));
                    if (n < 0) break;
                    out.write(buf, 0,
                            Math.min(n, cap - out.size()));
                    remaining -= n;
                }
                readHttpLine(in); // trailing CRLF
            }
            return out.toByteArray();
        }
        long length = -1;
        try {
            length = Long.parseLong(
                    headers.getOrDefault("content-length", "-1"));
        } catch (NumberFormatException ignored) {}
        long read = 0;
        int n;
        while (out.size() < cap
                && (length < 0 || read < length)
                && (n = in.read(buf, 0, (int) Math.min(buf.length,
                        length < 0 ? buf.length : length - read))) > 0) {
            out.write(buf, 0, Math.min(n, cap - out.size()));
            read += n;
        }
        return out.toByteArray();
    }

    private static String dataPreview(Context ctx, String path, int rows)
            throws Exception {
        String[] err = new String[1];
        File f = resolveTarget(ctx, path, err);
        if (f == null) return err[0];
        if (!f.isFile()) return errorJson("not_found", "文件不存在：" + path);
        String text;
        try (java.io.InputStream in = new java.io.FileInputStream(f)) {
            text = Io.stripBom(new String(Io.readUpTo(in, 2L * 1024 * 1024),
                    java.nio.charset.StandardCharsets.UTF_8));
        }
        int limit = rows <= 0 ? 20 : Math.min(200, rows);
        JSONObject o = okJson();
        o.put("path", f.getAbsolutePath());
        o.put("sizeBytes", f.length());
        String lower = f.getName().toLowerCase(java.util.Locale.US);
        if (lower.endsWith(".json")) {
            Object parsed = new org.json.JSONTokener(text).nextValue();
            if (parsed instanceof JSONArray) {
                JSONArray arr = (JSONArray) parsed;
                o.put("kind", "json-array");
                o.put("totalRows", arr.length());
                JSONArray head = new JSONArray();
                for (int i = 0; i < Math.min(limit, arr.length()); i++) {
                    head.put(arr.opt(i));
                }
                o.put("rows", head);
                if (arr.length() > 0 && arr.optJSONObject(0) != null) {
                    JSONArray cols = new JSONArray();
                    java.util.Iterator<String> keys =
                            arr.optJSONObject(0).keys();
                    while (keys.hasNext()) cols.put(keys.next());
                    o.put("columns", cols);
                }
            } else if (parsed instanceof JSONObject) {
                o.put("kind", "json-object");
                JSONArray cols = new JSONArray();
                java.util.Iterator<String> keys =
                        ((JSONObject) parsed).keys();
                while (keys.hasNext()) cols.put(keys.next());
                o.put("columns", cols);
                o.put("preview", text.length() > 4000
                        ? text.substring(0, 4000) : text);
            }
            return o.toString();
        }
        String[] lines = text.split("\n", -1);
        o.put("totalLines", lines.length);
        JSONArray head = new JSONArray();
        for (int i = 0; i < Math.min(limit, lines.length); i++) {
            head.put(lines[i]);
        }
        o.put("rows", head);
        if (lower.endsWith(".csv") || lower.endsWith(".tsv")) {
            o.put("kind", lower.endsWith(".tsv") ? "tsv" : "csv");
            if (lines.length > 0) {
                String sep = lower.endsWith(".tsv") ? "\t" : ",";
                JSONArray cols = new JSONArray();
                for (String c : lines[0].split(sep, -1)) cols.put(c.trim());
                o.put("columns", cols);
            }
        } else {
            o.put("kind", "text");
        }
        return o.toString();
    }

    private static String applyUnifiedDiff(Context ctx,
            BuiltinTools.ActionConfirmer confirmer, String path,
            String diff) throws Exception {
        if (diff == null || diff.trim().isEmpty()) {
            return errorJson("missing_arg", "缺少 diff");
        }
        String[] err = new String[1];
        File f = resolveTarget(ctx, path, err);
        if (f == null) return err[0];
        if (!f.isFile()) return errorJson("not_found", "文件不存在：" + path);
        String denied = ExtraRunTools.gate(ctx, confirmer,
                "apply_unified_diff", AiStore.CAT_FILE, "AI 想应用 diff",
                "工具：apply_unified_diff\n文件：" + f.getAbsolutePath()
                        + "\ndiff " + diff.length() + " 字符", true);
        if (denied != null) return denied;
        java.util.List<String> lines = new ArrayList<>(
                java.util.Arrays.asList(Io.read(f, 8L * 1024 * 1024).split("\n", -1)));
        // Drop trailing empty from final newline; re-added on write.
        boolean trailingNl = !lines.isEmpty()
                && lines.get(lines.size() - 1).isEmpty();
        if (trailingNl) lines.remove(lines.size() - 1);
        String[] dl = diff.split("\n", -1);
        int i = 0;
        int hunks = 0;
        int offset = 0;
        while (i < dl.length) {
            String line = dl[i];
            if (!line.startsWith("@@")) { i++; continue; }
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                    "@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@")
                    .matcher(line);
            if (!m.find()) return errorJson("bad_diff", "hunk 头无法解析：" + line);
            int oldStart = Integer.parseInt(m.group(1));
            i++;
            java.util.List<String> oldBlock = new ArrayList<>();
            java.util.List<String> newBlock = new ArrayList<>();
            while (i < dl.length && !dl[i].startsWith("@@")
                    && !dl[i].startsWith("--- ")
                    && !dl[i].startsWith("+++ ")) {
                String l = dl[i++];
                if (l.startsWith("\\")) continue;
                if (l.startsWith("-")) oldBlock.add(l.substring(1));
                else if (l.startsWith("+")) newBlock.add(l.substring(1));
                else {
                    String ctxLine = l.startsWith(" ") ? l.substring(1) : l;
                    oldBlock.add(ctxLine);
                    newBlock.add(ctxLine);
                }
            }
            int at = oldStart - 1 + offset;
            if (at < 0 || at + oldBlock.size() > lines.size()
                    || !lines.subList(at, at + oldBlock.size())
                            .equals(oldBlock)) {
                return errorJson("diff_mismatch",
                        "diff 与文件内容对不上（hunk @@ -" + oldStart
                                + "），未修改任何内容");
            }
            lines.subList(at, at + oldBlock.size()).clear();
            lines.addAll(at, newBlock);
            offset += newBlock.size() - oldBlock.size();
            hunks++;
        }
        if (hunks == 0) return errorJson("bad_diff", "diff 里没有 hunk");
        String backupId = ExtraEditTools.backupFile(ctx, f);
        if (backupId == null) {
            return errorJson("backup_failed", "备份原文件失败，未应用 diff");
        }
        StringBuilder sb = new StringBuilder();
        for (String l : lines) sb.append(l).append('\n');
        Io.write(f, sb.toString());
        JSONObject o = okJson();
        o.put("path", f.getAbsolutePath());
        o.put("hunks", hunks);
        o.put("lines", lines.size());
        o.put("backupId", backupId);
        return o.toString();
    }

    private static String pipCheck(Context ctx) throws Exception {
        PipCore core = new PipCore(ctx);
        java.util.Map<String, String> installed =
                new java.util.HashMap<>();
        for (String[] row : core.listInstalled()) {
            installed.put(PipCore.normalize(row[0]), row[1]);
        }
        File site = new Prefs(ctx).sitePackagesDir();
        JSONArray problems = new JSONArray();
        java.util.Set<String> reported = new java.util.HashSet<>();
        File[] dists = site.listFiles((d, n) -> n.endsWith(".dist-info"));
        int checked = 0;
        if (dists != null) {
            for (File dist : dists) {
                File meta = new File(dist, "METADATA");
                if (!meta.isFile()) continue;
                checked++;
                for (String line : Io.read(meta).split("\n")) {
                    if (!line.startsWith("Requires-Dist:")) continue;
                    String req = line.substring(14).trim();
                    // Skip optional extras / non-matching env markers:
                    // reporting them as missing was a false positive.
                    String marker = req.contains(";")
                            ? req.substring(req.indexOf(';') + 1) : "";
                    String mk = marker.replace("'", "\"");
                    if (mk.contains("extra ==") || mk.contains("extra !=")
                            || mk.contains("win32") || mk.contains("darwin")
                            || mk.contains("sys_platform == \"win")
                            || mk.contains("sys_platform == \"darwin")
                            || mk.contains("platform_system == \"Windows\"")
                            || mk.contains("platform_system == \"Darwin\"")
                            || mk.contains("os_name == \"nt\"")
                            || mk.contains("python_version <")
                            || mk.contains("python_full_version <")
                            || mk.contains("implementation_name !=")) {
                        continue;
                    }
                    String name = req.split("[\\s;(<>=!~\\[]")[0].trim();
                    if (name.isEmpty()) continue;
                    String key = PipCore.normalize(name);
                    if (!installed.containsKey(key)
                            && !PipCore.isRuntimeProvided(name)
                            && !core.packProvides(name)
                            && !PipCore.BUILTIN.contains(key)
                            && reported.add(key)) {
                        JSONObject p = new JSONObject();
                        p.put("package", dist.getName());
                        p.put("missing", name);
                        p.put("requirement", req);
                        problems.put(p);
                    }
                }
            }
        }
        JSONObject o = okJson();
        o.put("installedCount", installed.size());
        o.put("checkedDistInfo", checked);
        o.put("problems", problems);
        // No user-installed dist-info means nothing was actually
        // checked (builtins are prebuilt into the APK, not
        // dist-info dirs): never report a fake "healthy".
        boolean unchecked = checked == 0;
        o.put("status", problems.length() > 0 ? "problems"
                : unchecked ? "unchecked_no_user_packages" : "healthy");
        o.put("healthy", !unchecked && problems.length() == 0);
        o.put("note", problems.length() > 0
                ? "有缺失依赖，可用 pip_install 补装 missing 里的包"
                : unchecked
                ? "没有自己安装的包，本次未实际核对任何 dist-info；"
                        + "内置预置包随 App 打包，不在此检查范围，"
                        + "可用 check_import 实测某个包能否导入"
                : "依赖完整（按 dist-info Requires-Dist 检查；版本范围未逐条校验）");
        return o.toString();
    }

    private static String renameSymbol(Context ctx,
            BuiltinTools.ActionConfirmer confirmer, String path,
            String oldName, String newName, boolean preview)
            throws Exception {
        if (oldName == null || !oldName.matches("[A-Za-z_\\u4e00-\\u9fff]"
                + "[A-Za-z0-9_\\u4e00-\\u9fff]*")
                || newName == null || !newName.matches(
                        "[A-Za-z_\\u4e00-\\u9fff][A-Za-z0-9_\\u4e00-\\u9fff]*")) {
            return errorJson("bad_name", "oldName/newName 必须是合法标识符");
        }
        String[] err = new String[1];
        File target = resolveTarget(ctx, path, err);
        if (target == null) return err[0];
        java.util.List<File> files = new ArrayList<>();
        collectPy(target, files);
        java.util.regex.Pattern pat = java.util.regex.Pattern.compile(
                "(?<![A-Za-z0-9_])" + java.util.regex.Pattern.quote(oldName)
                        + "(?![A-Za-z0-9_])");
        JSONArray hits = new JSONArray();
        int total = 0;
        java.util.Map<File, String> rewritten =
                new java.util.LinkedHashMap<>();
        long renameBudget = 16L * 1024 * 1024;
        for (File f : files) {
            if (f.length() > 2L * 1024 * 1024 || f.length() > renameBudget) continue;
            renameBudget -= f.length();
            String text = Io.read(f, 2L * 1024 * 1024);
            java.util.regex.Matcher m = pat.matcher(text);
            int count = 0;
            while (m.find()) count++;
            if (count == 0) continue;
            total += count;
            JSONObject h = new JSONObject();
            h.put("path", f.getAbsolutePath());
            h.put("occurrences", count);
            hits.put(h);
            rewritten.put(f, m.replaceAll(
                    java.util.regex.Matcher.quoteReplacement(newName)));
        }
        JSONObject o = okJson();
        o.put("oldName", oldName);
        o.put("newName", newName);
        o.put("totalOccurrences", total);
        o.put("files", hits);
        o.put("preview", preview);
        if (preview || total == 0) return o.toString();
        String denied = ExtraRunTools.gate(ctx, confirmer,
                "rename_symbol", AiStore.CAT_FILE, "AI 想重命名符号",
                "工具：rename_symbol\n" + oldName + " → " + newName
                        + "\n共 " + total + " 处、" + hits.length() + " 个文件",
                true);
        if (denied != null) return denied;
        JSONArray backupIds = new JSONArray();
        for (File f : rewritten.keySet()) {
            String bid = ExtraEditTools.backupFile(ctx, f);
            if (bid == null) {
                return errorJson("backup_failed",
                        "备份失败，未重命名任何文件：" + f.getAbsolutePath());
            }
            backupIds.put(bid);
        }
        for (java.util.Map.Entry<File, String> e : rewritten.entrySet()) {
            Io.write(e.getKey(), e.getValue());
        }
        o.put("renamed", true);
        o.put("backupIds", backupIds);
        o.put("note", "按词边界文本替换（字符串/注释里的同名也会改），改完建议 run_lint 复查");
        return o.toString();
    }

    private static void collectPy(File f, java.util.List<File> out) {
        if (f.isFile()) {
            if (f.getName().endsWith(".py")) out.add(f);
            return;
        }
        File[] kids = f.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (k.isDirectory() && (k.getName().startsWith(".")
                    || k.getName().equals("__pycache__"))) continue;
            collectPy(k, out);
            if (out.size() > 500) return;
        }
    }

    private static String queueEditorInsert(Context ctx,
            BuiltinTools.ActionConfirmer confirmer, String tool,
            String text) throws Exception {
        if (text == null || text.isEmpty()) {
            return errorJson("missing_arg", "缺少 text");
        }
        String denied = ExtraRunTools.gate(ctx, confirmer, tool,
                AiStore.CAT_FILE, "AI 想写入编辑器",
                "工具：" + tool + "\n" + text.length() + " 字符", true);
        if (denied != null) return denied;
        String file = "replace_selection".equals(tool)
                ? "pending_replace_selection.txt" : "pending_insert.txt";
        Io.write(new File(ctx.getFilesDir(), file), text);
        JSONObject o = okJson();
        o.put("queued", true);
        o.put("chars", text.length());
        o.put("note", "回到编辑器页时自动"
                + ("replace_selection".equals(tool)
                        ? "替换当前选区（无选区则不改）" : "插入到光标处"));
        return o.toString();
    }
}
