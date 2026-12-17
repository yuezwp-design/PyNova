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
    private static final int MAX_TIMEOUT = 120;

    /** Display catalogue: {name, chinese label, description}. */
    public static final String[][] CATALOG = {
            {"run_tests", "运行测试", "unittest discover / pytest 真跑测试，结构化结果，可带 coverage 未覆盖行"},
            {"git_status", "Git 状态", "dulwich 查分支/暂存/未暂存/未跟踪（只读）"},
            {"git_log", "Git 提交历史", "dulwich 查最近提交（只读）"},
            {"git_diff", "Git 差异", "dulwich 看已跟踪文件相对 HEAD 的 unified diff（只读）"},
            {"git_init", "初始化 Git 仓库", "dulwich 在项目目录建 .git"},
            {"git_commit", "Git 提交", "dulwich 暂存并提交（默认全部，可指定 paths）"},
            {"read_crash_log", "读崩溃日志", "读 App 最近崩溃/异常日志（已脱敏，只读）"},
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
                return AiStore.CAT_FILE;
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
                "超时秒数 1-120，默认 60（测试套件通常比单文件运行慢）"));
        tools.put(tool("run_tests",
                "真运行项目测试并返回结构化结果：passed/failed/errors/skipped/total、"
                        + "durationMs、details 每条含 name/status/message/durationMs、"
                        + "frameworkUsed 说明实际用的框架。unittest 走 discover，"
                        + "pytest 已预置可直接跑 test_* 函数；coverage=true 附未覆盖行。"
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
            + "print(\"__YUPY_GIT__\" + json.dumps(out, ensure_ascii=False))\n";}
