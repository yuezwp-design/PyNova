package com.yuez.yupy;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.DocumentsContract;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Built-in ("in-app MCP") tools the model can call against the whole
 * app: read the editor/project/console, edit/create/delete project
 * files, run shell commands, install/uninstall pip packages, read and
 * change whitelisted settings, open pages, run the current file and
 * maintain the code library. Every result is a JSON object string
 * ({ok:true,...} or {ok:false,error,message}).
 *
 * Read tools serve the snapshot Main/Console write to
 * filesDir/ai_context.json (currentFile, currentPath, currentUri,
 * projectName, projectDir, treeUri, code, selection, cursorLine,
 * openFiles, projectFiles, consoleOutput, consoleExit, consoleFile),
 * falling back to reading the real file when needed.
 *
 * Permissions (AiStore, user-set): readonly refuses every write /
 * execute / install / setting change; ask (default) confirms first —
 * propose_edit via its diff dialog, everything else via the generic
 * ActionConfirmer; full runs without asking. File / terminal / pip /
 * settings categories can override the global level. A hard floor of
 * dangerous shell commands is refused at every level, full included.
 * Every call is recorded in the local tool log (AiStore).
 *
 * propose_edit backs the old content up to filesDir/ai_undo.json
 * before writing, so undoLastEdit() can restore it (delete_file of an
 * internal file uses the same backup).
 */
public final class BuiltinTools {

    public interface EditConfirmer {
        /** Blocks until the user decides; true = apply the edit. */
        boolean confirm(String path, String diff, String newContent);
    }

    public interface ActionConfirmer {
        /** Blocks until the user decides; true = run the action. */
        boolean confirm(String tool, String title, String detail);
    }

    static final int MAX_FILE_CHARS = 60000;
    static final int MAX_PROJECT_FILES = 200;
    static final int MAX_CONSOLE_CHARS = 20000;
    static final int MAX_WRITE_CHARS = 1000000;
    static final int MAX_COMMAND_OUTPUT = 30000;
    static final int DEFAULT_COMMAND_TIMEOUT = 30;
    static final int MAX_COMMAND_TIMEOUT = 600;

    private final Context ctx;
    private final EditConfirmer confirmer;
    private final ActionConfirmer actionConfirmer;
    private final AiStore store;
    private final Prefs prefs;

    public BuiltinTools(Context ctx, EditConfirmer confirmer) {
        this(ctx, confirmer, null);
    }

    public BuiltinTools(Context ctx, EditConfirmer confirmer,
                        ActionConfirmer actionConfirmer) {
        this.ctx = ctx.getApplicationContext();
        this.confirmer = confirmer;
        this.actionConfirmer = actionConfirmer;
        this.store = new AiStore(this.ctx);
        this.prefs = new Prefs(this.ctx);
        // Crash capture (read_crash_log): ideal call site is
        // YuPyApp.onCreate; installing here covers everything
        // after the AI page first opens. Idempotent.
        CrashLog.install(this.ctx);
    }

    // ---------- tool catalogue ----------

    /** Permission category of a tool (AiStore.CAT_*). */
    public static String categoryOf(String name) {
        if (name == null) return AiStore.CAT_READ;
        // Sensitive reads are gated even though they write nothing:
        // shared-storage files, clipboard, chat history and arbitrary
        // URL fetch are the exfiltration chain prompt injection needs.
        switch (name) {
            case "read_external_file":
            case "read_clipboard":
            case "read_conversation":
            case "list_conversations":
            case "fetch_url":
                return AiStore.CAT_SENSITIVE;
            default:
                break;
        }
        if (ExtraEditTools.isExtra(name)) return ExtraEditTools.categoryOf(name);
        if (ExtraRunTools.isExtra(name)) return ExtraRunTools.categoryOf(name);
        if (ExtraDevTools.isExtra(name)) return ExtraDevTools.categoryOf(name);
        if (BuildConfig.DEV_TOOLS && LayoutTools.isExtra(name)) return LayoutTools.categoryOf(name);
        switch (name) {
            case "propose_edit":
            case "create_file":
            case "write_file":
            case "delete_file":
            case "add_snippet":
            case "delete_snippet":
                return AiStore.CAT_FILE;
            case "run_terminal_command":
            case "run_python_code":
            case "run_python_file":
            case "run_current_file":
                return AiStore.CAT_TERMINAL;
            case "pip_install":
            case "pip_uninstall":
                return AiStore.CAT_PIP;
            case "set_setting":
                return AiStore.CAT_SETTINGS;
            case "open_page":
                return AiStore.CAT_APP;
            case "browser_control":
                // vc373: was missing here and in isBuiltin, so it
                // classified as CAT_READ and the MCP-panel off
                // switch never refused execution.
                return AiStore.CAT_TERMINAL;
            default:
                return AiStore.CAT_READ;
        }
    }

    public static boolean isBuiltin(String name) {
        if (name == null) return false;
        if (ExtraEditTools.isExtra(name) || ExtraRunTools.isExtra(name)) return true;
        if (ExtraDevTools.isExtra(name)) return true;
        if (BuildConfig.DEV_TOOLS && LayoutTools.isExtra(name)) return true;
        switch (name) {
            case "get_current_code":
            case "list_project_files":
            case "read_project_file":
            case "get_console_output":
            case "list_installed_packages":
            case "propose_edit":
            case "create_file":
            case "write_file":
            case "delete_file":
            case "run_terminal_command":
            case "pip_install":
            case "pip_uninstall":
            case "pip_list":
            case "get_settings":
            case "set_setting":
            case "open_page":
            case "run_python_code":
            case "run_python_file":
            case "run_current_file":
            case "add_snippet":
            case "delete_snippet":
            case "web_search":
            case "browser_control":
                return true;
            default:
                return false;
        }
    }

    /** Display catalogue: {name, chinese label, description}. The MCP
     *  page and the chat MCP panel render from this one list. */
    private static final String[][] BASE_CATALOG = {
            {"get_current_code", "读当前代码", "当前文件代码、光标行与选区"},
            {"list_project_files", "列项目文件", "当前项目的文件清单"},
            {"read_project_file", "读项目文件", "读取项目里某个文件"},
            {"get_console_output", "读控制台输出", "最近一次运行的输出与退出码"},
            {"list_installed_packages", "列已装包", "已安装的 Python 包及版本"},
            {"pip_list", "Pip 列表", "pip 已装包与当前装包源"},
            {"get_settings", "读设置", "主题、字号、Pip 源等设置"},
            {"propose_edit", "修改文件", "生成 diff，确认后写入，可撤销"},
            {"create_file", "新建文件", "在当前项目里新建文件"},
            {"write_file", "写入文件", "写入/覆盖项目文件（先备份）"},
            {"delete_file", "删除文件", "删除项目里一个文件（先备份）"},
            {"run_python_code", "执行 Python 代码", "后台单次执行，输出回对话"},
            {"run_python_file", "执行 Python 文件", "后台运行项目文件，输出回对话"},
            {"run_current_file", "运行当前文件", "后台运行编辑器当前文件"},
            {"run_terminal_command", "终端命令", "执行 sh 命令并返回输出"},
            {"pip_install", "安装包", "pip 安装纯 Python 包"},
            {"pip_uninstall", "卸载包", "卸载 pip 安装的包"},
            {"set_setting", "改设置", "修改白名单内的 App 设置"},
            {"open_page", "打开页面", "打开 App 内的页面"},
            {"add_snippet", "存入代码库", "把代码存进代码库「我的」"},
            {"delete_snippet", "删代码库条目", "删除代码库「我的」一条"},
            {"web_search", "联网搜索", "联网查最新资料（联网开关开启时可用）"},
            {"browser_control", "浏览器操控", "打开页面/click/fill/拿文字/截图/配置切换"},
    };

    /** Full catalogue incl. v1.8 extra tools (edit/read/run/pip/device). */
    public static final String[][] CATALOG = mergeCatalog();

    private static String[][] mergeCatalog() {
        java.util.List<String[]> all = new ArrayList<>();
        for (String[] row : BASE_CATALOG) all.add(row);
        for (String[] row : ExtraEditTools.CATALOG) all.add(row);
        for (String[] row : ExtraRunTools.CATALOG) {
            if (!BuildConfig.DEV_TOOLS && "self_check".equals(row[0])) continue;
            all.add(row);
        }
        for (String[] row : ExtraDevTools.CATALOG) all.add(row);
        if (BuildConfig.DEV_TOOLS) {
            for (String[] row : LayoutTools.CATALOG) all.add(row);
        }
        return all.toArray(new String[0][]);
    }

    // ---------- schemas ----------

    /** Schemas for tools the user has switched on (MCP panel). */
    public JSONArray enabledSchemas() {
        JSONArray all = schemas();
        JSONArray out = new JSONArray();
        for (int i = 0; i < all.length(); i++) {
            JSONObject entry = all.optJSONObject(i);
            JSONObject fn = entry == null ? null : entry.optJSONObject("function");
            String name = fn == null ? "" : fn.optString("name", "");
            if (store.builtinToolEnabled(name)) out.put(entry);
        }
        return out;
    }

    private static String schemasCacheRaw;

    /**
     * Tool schemas, built once and deep-copied per call: building
     * ~60 tool definitions (three catalogues) on every chat send
     * was pure repeated JSON construction. The copy keeps callers
     * free to mutate what they got.
     */
    public static synchronized JSONArray schemas() {
        if (schemasCacheRaw != null) {
            try {
                return new JSONArray(schemasCacheRaw);
            } catch (Exception ignored) {
            }
        }
        JSONArray tools = buildSchemas();
        schemasCacheRaw = tools.toString();
        try {
            return new JSONArray(schemasCacheRaw);
        } catch (Exception ignored) {
            return tools;
        }
    }

    private static JSONArray buildSchemas() {
        JSONArray tools = new JSONArray();
        try {
            tools.put(tool("get_current_code",
                    "获取编辑器当前打开文件的代码、文件名、光标行和选区（只读）；有文件打开时 path 与 uri 保证非空可读写，未保存文件 path 是临时快照副本（pathIsSnapshot=true，accessNote 说明用法）。"
                            + "结果带 diskPath/diskChars/differs：磁盘源文件路径/字符数/与编辑器快照是否不一致，改文件前先核对，differs=true 说明有未保存修改或快照过期",
                    new JSONObject(), new JSONArray()));
            JSONObject listProps = new JSONObject();
            listProps.put("area", enumProp(
                    "可选：project 只列项目文件（默认）/ temp 只列 cache 临时运行区 / all 两者都列",
                    "project", "temp", "all"));
            listProps.put("includeTemp", boolProp(
                    "可选：true 时附带临时运行区文件清单 tempFiles（等同 area=all）"));
            tools.put(tool("list_project_files",
                    "列出当前项目的文件（名称和路径，只读）；area=temp 或 includeTemp=true 可列 cache/临时运行 区的快照与运行产物",
                    listProps, new JSONArray()));
            JSONObject readProps = new JSONObject();
            readProps.put("name", stringProp("文件名或项目内相对路径，如 main.py"));
            readProps.put("offset", intProp("可选：起始行号（1-based），按行区间读大文件"));
            readProps.put("limit", intProp("可选：最多读多少行（与 offset 配合）"));
            tools.put(tool("read_project_file",
                    "读取项目中某个文件的内容（只读）；大文件用 offset/limit 按行区间读，省 token",
                    readProps, new JSONArray().put("name")));
            JSONObject consoleProps = new JSONObject();
            consoleProps.put("lines", intProp(
                    "可选：返回行数；不填 offset 时取最后 N 行，填 offset 时从 offset 起取 N 行（都不填返回尾部约 6000 字符，整行截断）"));
            consoleProps.put("offset", intProp(
                    "可选：从第几行起返回（1-based），配合 lines 分页读长输出；结果带 totalLines/omittedLines/startLine/endLine"));
            tools.put(tool("get_console_output",
                    "获取最近一次运行的控制台输出和退出码（只读），可指定最后 N 行或 offset+lines 分页",
                    consoleProps, new JSONArray()));
            tools.put(tool("list_installed_packages",
                    "读取已安装的 Python 包列表及版本，含内置预装包（只读）。"
                            + "用户问装了什么包、有没有某个包、已安装列表时必须调用本工具"
                            + "或 pip_list 真查，不要只说「我先看看」就结束",
                    new JSONObject(), new JSONArray()));
            tools.put(tool("pip_list",
                    "读取 pip 已安装包列表、版本（内置/自己装的）和当前装包源（只读）。"
                            + "涉及已安装包的问题必须调用本工具拿到真实列表再回答，"
                            + "禁止凭记忆猜、禁止只预告要查而不调用",
                    new JSONObject(), new JSONArray()));
            tools.put(tool("get_settings",
                    "读取 App 设置：主题、字号、Tab、Pip 源、解释器名等，"
                            + "并列出 set_setting 可改的键和值域（只读）",
                    new JSONObject(), new JSONArray()));

            JSONObject editProps = new JSONObject();
            editProps.put("path", stringProp(
                    "要修改的文件路径或 uri（用 list_project_files / get_current_code 返回的 path 或 uri）"));
            editProps.put("newContent", stringProp("修改后的完整文件内容"));
            editProps.put("reason", stringProp("修改原因，简短说明给用户看"));
            editProps.put("allowEmpty", boolProp(
                    "可选：true 才允许用空内容覆盖非空文件（默认禁止，防空快照误覆盖源文件）"));
            tools.put(tool("propose_edit",
                    "直接修改一个已有文件：用户让改/修代码时必须调用本工具生成 diff 并写入，"
                            + "不要口头问要不要改、不要只把代码贴在回复里；询问权限下 App 会弹"
                            + "权限窗口让用户允许/拒绝，完全权限下直接写入（可撤销）。"
                            + "禁止用其他方式改已有文件",
                    editProps, new JSONArray().put("path").put("newContent").put("reason")));

            JSONObject createProps = new JSONObject();
            createProps.put("name", stringProp(
                    "项目内相对路径，如 utils.py 或 lib/helper.py（外部项目仅支持根目录文件名）"));
            createProps.put("content", stringProp("文件完整内容"));
            createProps.put("overwrite", boolProp(
                    "文件已存在时是否覆盖，默认 false（覆盖会先备份，可撤销）"));
            createProps.put("allowEmpty", boolProp(
                    "可选：true 才允许用空内容覆盖非空文件（默认禁止，防空快照误覆盖源文件）"));
            tools.put(tool("create_file",
                    "在当前项目里新建文件（受文件权限等级控制）",
                    createProps, new JSONArray().put("name").put("content")));

            JSONObject deleteProps = new JSONObject();
            deleteProps.put("name", stringProp(
                    "要删除的项目内文件名或相对路径（仅限当前项目内单个文件）"));
            tools.put(tool("delete_file",
                    "删除当前项目里的一个文件（受文件权限等级控制；内部文件删除前备份可撤销）",
                    deleteProps, new JSONArray().put("name")));

            JSONObject termProps = new JSONObject();
            termProps.put("command", stringProp("要执行的 sh 命令，如 ls -la；注意 python/pip/git/zip 在 sh 子进程里无法真执行（stderr 中文提示 + 退出码 127，zip 替代用 Python zipfile），跑 Python 用 run_python_code/run_python_file，装包用 pip_install"));
            termProps.put("stdin", stringProp(
                    "可选：喂给命令标准输入的文本，多行用换行分隔；喂完即关闭 stdin（读输入的命令如 cat/read 用它）"));
            termProps.put("timeoutSeconds", intProp(
                    "超时秒数，1-600，默认 30；超时会终止命令并在 message/lastOutputLine 报最后输出行"));
            tools.put(tool("run_terminal_command",
                    "在终端里执行一条 sh 命令（工作目录 cwd 为当前项目，无项目用默认项目，结果带 cwd），返回退出码和输出（整行截断，带 omittedLines/totalLines）。"
                            + "危险命令（删系统目录、mkfs、写块设备、关机重启等）任何权限下都拒绝",
                    termProps, new JSONArray().put("command")));

            JSONObject pipInstallProps = new JSONObject();
            pipInstallProps.put("name", stringProp("包名，如 flask 或 requests"));
            pipInstallProps.put("version", stringProp("可选：指定版本，如 2.3.0；不填装最新纯 Python 版"));
            tools.put(tool("pip_install",
                    "用 pip 真正安装一个纯 Python 包（源用设置里的选择，受 Pip 权限等级控制）",
                    pipInstallProps, new JSONArray().put("name")));

            JSONObject pipUninstallProps = new JSONObject();
            pipUninstallProps.put("name", stringProp("要卸载的包名（预装包不能卸载）"));
            tools.put(tool("pip_uninstall",
                    "卸载一个 pip 安装的包（受 Pip 权限等级控制）",
                    pipUninstallProps, new JSONArray().put("name")));

            JSONObject setProps = new JSONObject();
            setProps.put("key", stringProp(
                    "设置键（白名单）：theme_mode/editor_theme/font_family/font_size/"
                            + "terminal_font_size/tab_width/line_numbers/completion/pip_source/"
                            + "interpreter_name/max_line_length/omp_threads/analysis_fatal/"
                            + "analysis_error/analysis_warning/analysis_convention/analysis_refactor"));
            setProps.put("value", stringProp(
                    "新值：布尔填 true/false，数字填数字，枚举填对应字符串；"
                            + "值域见 get_settings 返回的 writable_keys"));
            tools.put(tool("set_setting",
                    "修改一个 App 设置并持久化（白名单键、校验值域，受设置权限等级控制）",
                    setProps, new JSONArray().put("key").put("value")));

            JSONObject pageProps = new JSONObject();
            pageProps.put("page", enumProp("要打开的页面",
                    "editor", "terminal", "repl", "pip", "settings",
                    "projects", "directory", "symbol_bar", "examples", "snippets", "ai", "ai_settings", "about", "learn"));
            tools.put(tool("open_page",
                    "打开 App 内的一个页面：editor 编辑器/terminal 终端/repl 解释器/"
                            + "pip 装包/settings 设置/projects 项目/examples 示例/"
                            + "snippets 代码库/ai AI 聊天/ai_settings AI 设置/about 关于/learn 学习。"
                            + "跳页不中断聊天生成，跳下一页前先退出上一个页面、不叠栈，本轮执行完会自动退回 AI 对话页；"
                            + (BuildConfig.DEV_TOOLS ? "自检逐页检查时也可跳页" : "需要查看其他页面时也可跳页"),
                    pageProps, new JSONArray().put("page")));

            JSONObject runCurProps = new JSONObject();
            runCurProps.put("stdin", stringProp("可选：预置标准输入，依次喂给 input()；不够时结果 note 会提示补 stdin"));
            runCurProps.put("argv", argvProp());
            runCurProps.put("env", envProp());
            runCurProps.put("cwd", cwdProp());
            runCurProps.put("timeoutSeconds", intProp("超时秒数 1-600，默认 30"));
            tools.put(tool("run_current_file",
                    "后台无界面运行编辑器当前文件（不打开控制台），输出与退出码直接返回；受终端权限等级控制",
                    runCurProps, new JSONArray()));

            JSONObject writeProps = new JSONObject();
            writeProps.put("name", stringProp(
                    "项目内相对路径，如 main.py 或 lib/helper.py"));
            writeProps.put("content", stringProp("要写入的完整内容"));
            writeProps.put("allowEmpty", boolProp(
                    "可选：true 才允许用空内容覆盖非空文件（默认禁止，防空快照误覆盖源文件）"));
            tools.put(tool("write_file",
                    "直接把内容写入当前项目文件（不存在则新建，存在则覆盖并先备份可撤销；"
                            + "用户让写/新建文件时直接调用不要口头问，询问权限下 App 弹权限窗口；"
                            + "后台完成，结果回对话，受文件权限等级控制）",
                    writeProps, new JSONArray().put("name").put("content")));

            JSONObject runCodeProps = new JSONObject();
            runCodeProps.put("code", stringProp("要执行的 Python 代码（完整片段）"));
            runCodeProps.put("argv", argvProp());
            runCodeProps.put("env", envProp());
            runCodeProps.put("cwd", cwdProp());
            runCodeProps.put("stdin", stringProp(
                    "可选：预置标准输入，多行用换行分隔，依次喂给 input()；用完后 input() 抛 EOFError"));
            runCodeProps.put("timeoutSeconds", intProp("超时秒数 1-600，默认 30，超时自动停并返回已产生输出"));
            tools.put(tool("run_python_code",
                    "后台无界面单次执行一段 Python 代码（不打开控制台），"
                            + "stdout/stderr/退出码直接作为工具结果返回；受终端权限等级控制",
                    runCodeProps, new JSONArray().put("code")));

            JSONObject runFileProps = new JSONObject();
            runFileProps.put("name", stringProp("项目内文件名或相对路径，如 main.py"));
            runFileProps.put("argv", argvProp());
            runFileProps.put("env", envProp());
            runFileProps.put("cwd", cwdProp());
            runFileProps.put("stdin", stringProp(
                    "可选：预置标准输入，多行用换行分隔，依次喂给 input()；不够时结果 note 会提示补 stdin"));
            runFileProps.put("timeoutSeconds", intProp("超时秒数 1-600，默认 30"));
            tools.put(tool("run_python_file",
                    "后台无界面运行当前项目里的一个 Python 文件（不打开控制台），"
                            + "stdout/stderr/退出码直接返回；受终端权限等级控制",
                    runFileProps, new JSONArray().put("name")));

            JSONObject snippetProps = new JSONObject();
            snippetProps.put("title", stringProp("代码库条目标题（同名会覆盖更新）"));
            snippetProps.put("code", stringProp("代码内容"));
            tools.put(tool("add_snippet",
                    "把一段代码存入代码库「我的」（受文件权限等级控制）",
                    snippetProps, new JSONArray().put("title").put("code")));

            JSONObject delSnippetProps = new JSONObject();
            delSnippetProps.put("title", stringProp("要删除的代码库条目标题（仅「我的」里的）"));
            tools.put(tool("delete_snippet",
                    "删除代码库「我的」里的一条（受文件权限等级控制）",
                    delSnippetProps, new JSONArray().put("title")));

            JSONObject webProps = new JSONObject();
            webProps.put("query", stringProp("要联网搜索的关键词或问题"));
                        JSONObject browserProps = new JSONObject();
            browserProps.put("action", enumProp("goto/click/fill/text/screenshot/evaluate", "goto", "click", "fill", "text", "screenshot", "evaluate"));
            browserProps.put("url", stringProp("要打开的网址；单步 click/fill/text/screenshot/evaluate 也必须带 url（每次调用都是新页面，不保留上次状态）"));
            browserProps.put("selector", stringProp("click/fill/text 的 CSS 选择器"));
            browserProps.put("value", stringProp("fill 的值 / evaluate 的 JS"));
            browserProps.put("profile", stringProp("可选浏览器配置名"));
            JSONObject stepProps = new JSONObject();
            stepProps.put("action", enumProp("goto/click/fill/text/screenshot/evaluate", "goto", "click", "fill", "text", "screenshot", "evaluate"));
            stepProps.put("url", stringProp("goto 的网址"));
            stepProps.put("selector", stringProp("click/fill/text 的 CSS 选择器"));
            stepProps.put("value", stringProp("fill 的值 / evaluate 的 JS"));
            JSONObject stepItems = new JSONObject();
            stepItems.put("type", "object");
            stepItems.put("properties", stepProps);
            stepItems.put("additionalProperties", false);
            JSONObject stepsProp = new JSONObject();
            stepsProp.put("type", "array");
            stepsProp.put("items", stepItems);
            stepsProp.put("description", "多步同会话：[{action:goto,url:...},{action:fill,selector:...,value:...},{action:click,selector:...},{action:text,selector:body}]，表单流程必须用 steps 一次调用完成，不要分多次调用");
            browserProps.put("steps", stepsProp);
            tools.put(tool("browser_control",
                    "操控内置浏览器（pynova_browser/playwright 写法）：goto 打开页面、click/fill 操作、text 拿文字、screenshot 截图（存 Download 并返回绝对路径）、evaluate 执行 JS，可带 profile 配置。每次调用都是新页面、表单状态不保留；多步流程用 steps 在同一次调用里顺序执行",
                    browserProps, new JSONArray()));
tools.put(tool("web_search",
                    "联网搜索最新资料并返回标题、摘要和来源链接（只读）。"
                            + "用户要求联网搜索、问最新/实时信息、或本地知识"
                            + "可能过时时必须调用本工具真查，禁止声称没有"
                            + "联网工具；搜索失败时如实说明失败原因",
                    webProps, new JSONArray().put("query")));
            ExtraEditTools.addSchemas(tools);
            ExtraRunTools.addSchemas(tools);
            ExtraDevTools.addSchemas(tools);
            if (BuildConfig.DEV_TOOLS) LayoutTools.addSchemas(tools);
        } catch (Exception ignored) {
        }
        return tools;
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

    /** argv: array of strings -> sys.argv[1:] (A3). */
    static JSONObject argvProp() throws Exception {
        JSONObject p = new JSONObject();
        p.put("type", "array");
        JSONObject items = new JSONObject();
        items.put("type", "string");
        p.put("items", items);
        p.put("description",
                "可选：命令行参数数组，运行时进 sys.argv[1:]（如 [\"--verbose\",\"data.txt\"]）");
        return p;
    }

    /** env: object of strings -> os.environ (A3). Values never
     *  reach the audit log; argsSummary keeps only the names. */
    static JSONObject envProp() throws Exception {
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

    static JSONObject cwdProp() throws Exception {
        return stringProp(
                "可选：运行工作目录（项目内相对或绝对路径）；不填用当前项目目录");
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
     * Runs one tool and records it in the local tool log. Always
     * returns a JSON object string; never throws to the caller.
     */
    public String execute(String name, JSONObject args) {
        if (args == null) args = new JSONObject();
        if (name != null && isBuiltin(name) && !store.builtinToolEnabled(name)) {
            String denied = errorJson("tool_disabled",
                    "工具 " + name + " 已被用户在 MCP 面板关闭，未执行。");
            store.addToolLog(name, argsSummary(args), "denied", "disabled");
            return denied;
        }
        String result;
        long startedAt = System.currentTimeMillis();
        try {
            String invalid = validateArgs(name, args);
            result = invalid != null ? invalid
                    : executeInner(name == null ? "" : name, args);
        } catch (Exception e) {
            String msg = e.getMessage();
            result = errorJson("exception",
                    msg == null || msg.isEmpty() ? e.getClass().getSimpleName() : msg);
        }
        String category = categoryOf(name);
        String permission = AiStore.CAT_READ.equals(category)
                ? "read" : store.effectiveToolPermission(category);
        String message = "";
        try {
            JSONObject r = new JSONObject(result);
            message = r.optString("message", "");
            if (message.isEmpty()) message = r.optString("error", "");
        } catch (Exception ignored) {}
        if (message.length() > 200) message = message.substring(0, 200);
        store.addToolLog(name == null ? "" : name, argsSummary(args),
                statusOf(result), permission, message,
                System.currentTimeMillis() - startedAt);
        return result;
    }


    /**
     * Strict schema validation before any tool runs. Schemas declare
     * additionalProperties=false, but execution used optString/optInt
     * coercion: a numeric path, object content, string boolean or
     * unknown key was silently reinterpreted instead of rejected.
     * Known snake_case/camelCase aliases the handlers accept stay
     * allowed; everything else must match the published schema.
     * Returns an error JSON string, or null when valid/unknown tool.
     */
    static String validateArgs(String name, JSONObject args) {
        if (name == null || args == null) return null;
        JSONObject params = null;
        JSONArray all = schemas();
        for (int i = 0; i < all.length(); i++) {
            JSONObject fn = all.optJSONObject(i) == null ? null
                    : all.optJSONObject(i).optJSONObject("function");
            if (fn != null && name.equals(fn.optString("name"))) {
                params = fn.optJSONObject("parameters");
                break;
            }
        }
        if (params == null) return null; // unknown_tool handled later
        JSONObject props = params.optJSONObject("properties");
        if (props == null) props = new JSONObject();
        JSONArray required = params.optJSONArray("required");
        if (required != null) {
            for (int i = 0; i < required.length(); i++) {
                String key = required.optString(i);
                if (!args.has(key) || args.isNull(key)) {
                    return errorJson("invalid_arguments",
                            "工具 " + name + " 缺少必填参数 " + key);
                }
            }
        }
        java.util.Iterator<String> keys = args.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object value = args.opt(key);
            if (value == null || value == JSONObject.NULL) {
                return errorJson("invalid_arguments",
                        "工具 " + name + " 参数 " + key + " 不能为 null");
            }
            JSONObject spec = props.optJSONObject(key);
            if (spec == null) spec = props.optJSONObject(aliasOf(key));
            if (spec == null) {
                return errorJson("invalid_arguments",
                        "工具 " + name + " 不接受未知参数 " + key);
            }
            String err = checkType(name, key, value, spec);
            if (err != null) return err;
        }
        return null;
    }

    private static String aliasOf(String key) {
        // include_temp<->includeTemp, allow_empty<->allowEmpty,
        // dry_run<->dryRun and any future snake/camel pair.
        if (key.contains("_")) {
            StringBuilder out = new StringBuilder();
            boolean up = false;
            for (char c : key.toCharArray()) {
                if (c == '_') { up = true; continue; }
                out.append(up ? Character.toUpperCase(c) : c);
                up = false;
            }
            return out.toString();
        }
        StringBuilder out = new StringBuilder();
        for (char c : key.toCharArray()) {
            if (Character.isUpperCase(c)) {
                out.append('_').append(Character.toLowerCase(c));
            } else out.append(c);
        }
        return out.toString();
    }

    private static String checkType(String tool, String key,
                                    Object value, JSONObject spec) {
        String type = spec.optString("type", "");
        boolean ok;
        switch (type) {
            case "string": ok = value instanceof String; break;
            case "boolean": ok = value instanceof Boolean; break;
            case "integer":
                // Reject beyond int range: handlers use optInt,
                // which would wrap 4294967297 to 1.
                ok = value instanceof Number
                        && ((Number) value).doubleValue()
                        == Math.floor(((Number) value).doubleValue())
                        && ((Number) value).doubleValue()
                        >= Integer.MIN_VALUE
                        && ((Number) value).doubleValue()
                        <= Integer.MAX_VALUE;
                break;
            case "number": ok = value instanceof Number; break;
            case "array": {
                ok = value instanceof JSONArray;
                if (ok) {
                    JSONObject items = spec.optJSONObject("items");
                    JSONArray arr = (JSONArray) value;
                    if (arr.length() > 1000) {
                        return errorJson("invalid_arguments",
                                "工具 " + tool + " 参数 " + key + " 项数过多");
                    }
                    if (items != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            String err = checkType(tool, key + "[" + i + "]",
                                    arr.opt(i), items);
                            if (err != null) return err;
                        }
                    }
                }
                break;
            }
            case "object": {
                ok = value instanceof JSONObject;
                if (ok) {
                    JSONObject add = spec.optJSONObject("additionalProperties");
                    JSONObject obj = (JSONObject) value;
                    if (obj.length() > 200) {
                        return errorJson("invalid_arguments",
                                "工具 " + tool + " 参数 " + key + " 键数过多");
                    }
                    if (add != null) {
                        java.util.Iterator<String> ks = obj.keys();
                        while (ks.hasNext()) {
                            String k = ks.next();
                            String err = checkType(tool, key + "." + k,
                                    obj.opt(k), add);
                            if (err != null) return err;
                        }
                    }
                    // Nested object schema (e.g. edits[] items):
                    // properties / required / additionalProperties.
                    JSONObject nprops = spec.optJSONObject("properties");
                    if (nprops != null) {
                        JSONArray nreq = spec.optJSONArray("required");
                        if (nreq != null) {
                            for (int i = 0; i < nreq.length(); i++) {
                                String rk = nreq.optString(i);
                                if (!obj.has(rk) || obj.isNull(rk)) {
                                    return errorJson("invalid_arguments",
                                            "工具 " + tool + " 参数 " + key
                                            + " 缺少必填字段 " + rk);
                                }
                            }
                        }
                        boolean noExtra = spec.has("additionalProperties")
                                && !spec.optBoolean(
                                        "additionalProperties", true);
                        java.util.Iterator<String> ks = obj.keys();
                        while (ks.hasNext()) {
                            String k = ks.next();
                            JSONObject fs = nprops.optJSONObject(k);
                            if (fs == null) {
                                if (noExtra) {
                                    return errorJson("invalid_arguments",
                                            "工具 " + tool + " 参数 " + key
                                            + " 不接受未知字段 " + k);
                                }
                                continue;
                            }
                            if (obj.opt(k) == JSONObject.NULL) {
                                return errorJson("invalid_arguments",
                                        "工具 " + tool + " 参数 " + key
                                        + "." + k + " 不能为 null");
                            }
                            String err = checkType(tool, key + "." + k,
                                    obj.opt(k), fs);
                            if (err != null) return err;
                        }
                    }
                }
                break;
            }
            default: ok = true; break;
        }
        if (!ok) {
            return errorJson("invalid_arguments",
                    "工具 " + tool + " 参数 " + key + " 类型应为 " + type);
        }
        int stringCap = key.endsWith("content") || key.endsWith("code")
                || key.endsWith("new_text") || key.endsWith("text")
                ? 1000000 : 600000;
        if (value instanceof String
                && ((String) value).length() > stringCap) {
            return errorJson("invalid_arguments",
                    "工具 " + tool + " 参数 " + key + " 过长");
        }
        JSONArray options = spec.optJSONArray("enum");
        if (options != null && value instanceof String) {
            boolean found = false;
            for (int i = 0; i < options.length(); i++) {
                if (value.equals(options.optString(i))) found = true;
            }
            if (!found) {
                return errorJson("invalid_arguments",
                        "工具 " + tool + " 参数 " + key + " 值不在可选范围内");
            }
        }
        return null;
    }

    private String executeInner(String name, JSONObject args) throws Exception {
        // Readonly refuses write/execute tools up front with a clear
        // reason. run_terminal_command is exempt here so a dangerous
        // command still gets its specific refusal first; its gate
        // then applies readonly before anything runs.
        String category = categoryOf(name);
        boolean notesRead = "project_notes".equals(name)
                && "read".equals(args.optString("action", "read"));
        // format_code preview/code mode and cleanup_backups dry_run
        // write nothing, so readonly must not block them; their
        // write paths gate themselves in ExtraEditTools.
        boolean formatPreview = "format_code".equals(name)
                && (args.has("code") && !args.optBoolean("apply", false)
                        || args.has("apply")
                                && !args.optBoolean("apply", true));
        boolean cleanupDryRun = "cleanup_backups".equals(name)
                && (args.optBoolean("dry_run", false)
                        || args.optBoolean("dryRun", false));
        if (!AiStore.CAT_READ.equals(category)
                && !notesRead && !formatPreview && !cleanupDryRun
                && !"run_terminal_command".equals(name)
                && AiStore.PERM_READONLY.equals(
                        store.effectiveToolPermission(category))) {
            return errorJson("permission_denied",
                    "当前" + AiStore.categoryLabel(category)
                            + "权限为只读，已拒绝 " + name
                            + "。用户可在 AI 设置的「工具权限」里改等级。");
        }
        // Sensitive-read gate: unconditional tools above, plus
        // path-aware escalation for generic read tools touching
        // secret-looking names, paths outside the projects tree, or
        // secret-search queries. Project-internal ordinary reads stay
        // ungated so normal coding is not interrupted.
        String privateDeny = privateDataDeny(name, args);
        if (privateDeny != null) return privateDeny;
        if (AiStore.CAT_SENSITIVE.equals(category)
                || (AiStore.CAT_READ.equals(category)
                        && sensitiveRead(name, args))) {
            String denied = gate(name, AiStore.CAT_SENSITIVE,
                    "敏感读取", sensitiveDetail(name, args));
            if (denied != null) return denied;
        }
        switch (name) {
            case "get_current_code":
                return getCurrentCode();
            case "list_project_files":
                return listProjectFiles(
                        args.optString("area", ""),
                        args.optBoolean("includeTemp", false)
                                || args.optBoolean("include_temp", false));
            case "read_project_file":
                return readProjectFile(args.optString("name", ""),
                        args.optInt("offset", 0), args.optInt("limit", 0));
            case "get_console_output":
                return getConsoleOutput(args.optInt("lines", 0),
                        args.optInt("offset", 0));
            case "list_installed_packages":
            case "pip_list":
                return pipList();
            case "get_settings":
                return getSettings();
            case "propose_edit":
                return proposeEdit(args.optString("path", ""),
                        args.optString("newContent", ""),
                        args.optString("reason", ""),
                        args.optBoolean("allowEmpty", false)
                                || args.optBoolean("allow_empty", false));
            case "create_file":
                return createFile(args.optString("name", ""),
                        args.optString("content", ""),
                        args.optBoolean("overwrite", false),
                        args.optBoolean("allowEmpty", false)
                                || args.optBoolean("allow_empty", false));
            case "write_file":
                return createFile(args.optString("name", ""),
                        args.optString("content", ""), true,
                        args.optBoolean("allowEmpty", false)
                                || args.optBoolean("allow_empty", false));
            case "delete_file":
                return deleteFile(args.optString("name", ""));
            case "run_terminal_command":
                return runTerminalCommand(args.optString("command", ""),
                        args.has("stdin") ? args.optString("stdin", "") : null,
                        args.optInt("timeoutSeconds", DEFAULT_COMMAND_TIMEOUT));
            case "pip_install":
                return pipInstall(args.optString("name", ""),
                        args.optString("version", ""));
            case "pip_uninstall":
                return pipUninstall(args.optString("name", ""));
            case "set_setting":
                return setSetting(args.optString("key", ""), args.opt("value"));
            case "open_page":
                return openPage(args.optString("page", ""));
            case "run_current_file":
                return runCurrentFile(args.optString("stdin", ""),
                        args.optInt("timeoutSeconds", DEFAULT_COMMAND_TIMEOUT),
                        args);
            case "run_python_code":
                return runPythonCode(args.optString("code", ""),
                        args.optString("stdin", ""),
                        args.optInt("timeoutSeconds", DEFAULT_COMMAND_TIMEOUT),
                        args);
            case "run_python_file":
                return runPythonFile(args.optString("name", ""),
                        args.optString("stdin", ""),
                        args.optInt("timeoutSeconds", DEFAULT_COMMAND_TIMEOUT),
                        args);
            case "add_snippet":
                return addSnippet(args.optString("title", ""),
                        args.optString("code", ""));
            case "delete_snippet":
                return deleteSnippet(args.optString("title", ""));
            case "web_search":
                return webSearch(args.optString("query", ""));
            case "browser_control":
                return browserControl(args);
            default:
                if (ExtraEditTools.isExtra(name)) {
                    return ExtraEditTools.handle(ctx, actionConfirmer, name, args);
                }
                if (!BuildConfig.DEV_TOOLS && "self_check".equals(name)) {
                    return errorJson("unknown_tool", "客户端版不含自检工具");
                }
                if (ExtraRunTools.isExtra(name)) {
                    return ExtraRunTools.handle(ctx, actionConfirmer, name, args);
                }
                if (ExtraDevTools.isExtra(name)) {
                    return ExtraDevTools.handle(ctx, actionConfirmer, name, args);
                }
                if (BuildConfig.DEV_TOOLS && LayoutTools.isExtra(name)) {
                    return LayoutTools.handle(ctx, actionConfirmer, name, args);
                }
                return errorJson("unknown_tool", "未知工具：" + name);
        }
    }

    /** Python string literal without JSONObject.quote's \/ escapes
     *  (those produced SyntaxWarning: invalid escape sequence in
     *  every generated browser script). */
    private static String pyQuote(String v) {
        StringBuilder sb = new StringBuilder("\"");
        for (char ch : (v == null ? "" : v).toCharArray()) {
            switch (ch) {
                case '\\': sb.append("\\\\"); break;
                case '"': sb.append("\\\""); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (ch < 0x20) sb.append(String.format("\\u%04x", (int) ch));
                    else sb.append(ch);
            }
        }
        return sb.append("\"").toString();
    }

    private static String browserStepPy(String action, String url,
                                        String sel, String val,
                                        boolean[] navigated) {
        StringBuilder py = new StringBuilder();
        if ("goto".equals(action)) {
            if (url.isEmpty()) return null;
            py.append("    page.goto(").append(pyQuote(url)).append(")\n");
            py.append("    print(page.title())\n");
            py.append("    print(page.inner_text('body')[:2000])\n");
            navigated[0] = true;
            return py.toString();
        }
        if (!navigated[0]) {
            if (url.isEmpty()) return null;
            py.append("    page.goto(").append(pyQuote(url)).append(")\n");
            navigated[0] = true;
        }
        switch (action) {
            case "click":
                py.append("    page.click(").append(pyQuote(sel)).append(")\n");
                py.append("    print(page.inner_text('body')[:2000])\n");
                break;
            case "fill":
                py.append("    page.fill(").append(pyQuote(sel))
                        .append(",").append(pyQuote(val)).append(")\n");
                py.append("    print('filled')\n");
                break;
            case "text":
                py.append("    print(page.inner_text(")
                        .append(pyQuote(sel)).append(")[:4000])\n");
                break;
            case "screenshot": {
                String path = "/storage/emulated/0/Download/pynova-browser-"
                        + System.currentTimeMillis() + ".png";
                py.append("    _p=").append(pyQuote(path)).append("\n");
                py.append("    page.screenshot(path=_p, full_page=True)\n");
                py.append("    import os as _os\n");
                py.append("    print('screenshot', _p, _os.path.getsize(_p))\n");
                break;
            }
            case "evaluate":
                py.append("    print(page.evaluate(")
                        .append(pyQuote(val)).append("))\n");
                break;
            default:
                return null;
        }
        return py.toString();
    }

    private String browserControl(JSONObject args) throws Exception {
        String profile = args.optString("profile", "");
        StringBuilder py = new StringBuilder();
        py.append("from pynova_browser import sync_playwright\n");
        py.append("import json\n");
        py.append("with sync_playwright() as pw:\n");
        py.append("    b=pw.chromium.launch()\n");
        py.append(profile.isEmpty() ? "    ctx=b.new_context()\n"
                : "    ctx=b.new_context(profile=" + pyQuote(profile) + ")\n");
        py.append("    page=ctx.new_page()\n");
        boolean[] navigated = {false};
        JSONArray steps = args.optJSONArray("steps");
        if (steps != null && steps.length() > 0) {
            if (steps.length() > 20) {
                return errorJson("invalid_arguments",
                        "browser_control steps 最多 20 步");
            }
            for (int i = 0; i < steps.length(); i++) {
                JSONObject st = steps.optJSONObject(i);
                if (st == null) {
                    return errorJson("invalid_arguments",
                            "browser_control steps[" + i + "] 不是对象");
                }
                String stepPy = browserStepPy(
                        st.optString("action", "goto"),
                        st.optString("url", ""),
                        st.optString("selector", "body"),
                        st.optString("value", ""), navigated);
                if (stepPy == null) {
                    return errorJson("invalid_arguments",
                            "browser_control steps[" + i + "] 无效："
                                    + "goto 必须带 url，未打开页面前不能"
                                    + " click/fill/text/screenshot/evaluate");
                }
                py.append("    print('[step ").append(i + 1).append("]')\n");
                py.append(stepPy);
            }
        } else {
            String action = args.optString("action", "goto");
            String stepPy = browserStepPy(action,
                    args.optString("url", ""),
                    args.optString("selector", "body"),
                    args.optString("value", ""), navigated);
            if (stepPy == null) {
                return errorJson("invalid_arguments",
                        "browser_control 必须带 url：每次调用都是新页面，"
                                + "不保留上次状态，也不会默认打开 example.com。"
                                + "多步表单流程请用 steps 一次调用完成");
            }
            py.append(stepPy);
        }
        // vc373: gate as browser_control itself with every
        // step visible. The old path fell through to
        // run_python_code, whose 300-char preview was mostly
        // the generated header -- url/click/fill/evaluate
        // steps past it were approved unseen.
        String denied = gate("browser_control",
                AiStore.CAT_TERMINAL, "AI 想操控浏览器",
                browserConfirmDetail(args));
        if (denied != null) return denied;
        return runPythonCodeInternal(py.toString(), "", 60, args,
                true);
    }

    private static String clipStep(String v) {
        String s = v == null ? "" : v.trim();
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }

    private static String browserConfirmDetail(JSONObject args) {
        StringBuilder sb = new StringBuilder(
                "工具：browser_control\n内置浏览器新页面执行：");
        String profile = args.optString("profile", "");
        if (!profile.isEmpty()) {
            sb.append("\n配置：").append(clipStep(profile));
        }
        JSONArray steps = args.optJSONArray("steps");
        if (steps != null && steps.length() > 0) {
            for (int i = 0; i < steps.length(); i++) {
                JSONObject st = steps.optJSONObject(i);
                if (st == null) continue;
                sb.append("\n").append(i + 1).append(". ")
                        .append(clipStep(st.optString(
                                "action", "goto")));
                String url = clipStep(st.optString("url", ""));
                String sel = clipStep(st.optString("selector", ""));
                String val = clipStep(st.optString("value", ""));
                if (!url.isEmpty()) sb.append(" ").append(url);
                if (!sel.isEmpty()) {
                    sb.append(" 选择器=").append(sel);
                }
                if (!val.isEmpty()) sb.append(" 值=").append(val);
            }
        } else {
            sb.append("\n").append(clipStep(
                    args.optString("action", "goto")));
            String url = clipStep(args.optString("url", ""));
            String sel = clipStep(args.optString("selector", ""));
            String val = clipStep(args.optString("value", ""));
            if (!url.isEmpty()) sb.append(" ").append(url);
            if (!sel.isEmpty()) sb.append(" 选择器=").append(sel);
            if (!val.isEmpty()) sb.append(" 值=").append(val);
        }
        return sb.toString();
    }

    private String webSearch(String query) {
        if (!store.webSearchOn()) {
            return errorJson("web_search_off",
                    "联网搜索未开启：请用户点输入框旁的「联网」开关开启后再查。");
        }
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) return errorJson("empty_query", "搜索内容为空");
        try {
            String result = WebSearch.search(store.webSearchProvider(), q);
            JSONObject o = okJson();
            o.put("provider", WebSearch.providerLabel(store.webSearchProvider()));
            o.put("query", q);
            o.put("results", result);
            return o.toString();
        } catch (Exception e) {
            String msg = e.getMessage();
            return errorJson("web_search_failed",
                    "联网搜索失败：" + (msg == null || msg.isEmpty()
                            ? "网络异常" : msg)
                            + "。可换搜索提供商（Bing/DuckDuckGo/搜狗）重试。");
        }
    }

    // ---------- JSON result helpers ----------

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

    /** Log status derived from a JSON result. */
    private static String statusOf(String result) {
        try {
            JSONObject o = new JSONObject(result);
            // A run that died (exitCode=-1) or failed must not be
            // logged ok just because the tool itself returned JSON.
            if (o.has("exitCode") && o.optInt("exitCode", 0) != 0) {
                return "error";
            }
            if (o.has("success") && !o.optBoolean("success", true)) {
                return "error";
            }
            if (o.optBoolean("timedOut", false)) return "error";
            if (o.optBoolean("ok", false)) return "ok";
            String error = o.optString("error", "");
            if ("permission_denied".equals(error) || "user_rejected".equals(error)
                    || "dangerous_command".equals(error)) {
                return "denied";
            }
            return "error";
        } catch (Exception e) {
            return "error";
        }
    }

    /** Args for the log, with long content fields replaced by lengths. */
    private static String argsSummary(JSONObject args) {
        try {
            JSONObject copy = new JSONObject(args.toString());
            // env values may be secrets: log names only (A3).
            JSONObject envObj = copy.optJSONObject("env");
            if (envObj != null) {
                JSONArray names = new JSONArray();
                java.util.Iterator<String> keys = envObj.keys();
                while (keys.hasNext()) names.put(keys.next());
                JSONObject masked = new JSONObject();
                masked.put("keys", names);
                copy.put("env", masked);
            }
            String[] longKeys = {"content", "newContent", "code", "old_text", "new_text", "new_content", "text"};
            for (String key : longKeys) {
                Object v = copy.opt(key);
                if (v instanceof String) {
                    copy.put(key, "<" + ((String) v).length() + " 字符>");
                }
            }
            String text = copy.toString();
            return text.length() > 240 ? text.substring(0, 240) + "…" : text;
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Permission gate for write/execute actions. Returns null when the
     * action may proceed, otherwise a JSON denial to return as-is.
     * propose_edit does not use this: its ask-mode confirmation is the
     * diff dialog (see proposeEdit).
     */
    public String gateExternal(String tool, String detail) {
        return gate(tool, AiStore.CAT_APP, "外部 MCP 工具", detail);
    }

    private String gate(String tool, String category, String title, String detail) {
        String level = store.effectiveToolPermission(category);
        if (AiStore.PERM_FULL.equals(level)) return null;
        if (AiStore.PERM_READONLY.equals(level)) {
            return errorJson("permission_denied",
                    "当前" + AiStore.categoryLabel(category)
                            + "权限为只读，已拒绝 " + tool
                            + "。用户可在 AI 设置的「工具权限」里改等级。");
        }
        if (actionConfirmer == null
                || !actionConfirmer.confirm(tool, title, detail)) {
            return errorJson("user_rejected", "用户拒绝了 " + tool);
        }
        return null;
    }

    // ---------- sensitive-read classification ----------

    private static String argPath(JSONObject args) {
        String p = args.optString("path", "");
        if (p.isEmpty()) p = args.optString("name", "");
        if (p.isEmpty()) p = args.optString("file", "");
        return p == null ? "" : p.trim();
    }

    private static boolean secretLookingName(String path) {
        String base = path.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        String lower = base.toLowerCase(java.util.Locale.ROOT);
        return lower.startsWith(".env") || lower.endsWith(".pem")
                || lower.endsWith(".key") || lower.endsWith(".p12")
                || lower.endsWith(".pfx") || lower.startsWith("id_rsa")
                || lower.startsWith("id_ed25519")
                || lower.startsWith("credentials")
                || lower.equals(".git-credentials")
                || lower.equals("netrc") || lower.equals(".netrc")
                || path.replace('\\', '/').contains("/.git/config");
    }

    /** Generic file tools must never reach AI private data stores. */
    private String privateDataDeny(String name, JSONObject args) {
        switch (name) {
            case "read_file_range": case "read_binary": case "file_info":
            case "preview_edit": case "outline": case "data_preview":
            case "show_image": case "read_project_file":
            case "read_external_file":
                break;
            default:
                return null;
        }
        String rawPath = argPath(args);
        java.io.File resolved = rawPath.startsWith("/")
                ? new java.io.File(rawPath)
                : new java.io.File(workDirPath(), rawPath);
        if (!rawPath.isEmpty() && Io.isAppPrivateData(ctx, resolved)) {
            return errorJson("permission_denied",
                    "该路径是 App 私有数据（会话/备份/草稿），文件工具不开放；"
                            + "会话请用 read_conversation。");
        }
        String p = rawPath.replace('\\', '/');
        if (p.contains("/ai_conversations/") || p.contains("/ai_backups/")
                || p.contains("/drafts/") || p.endsWith("/ai_context.json")
                || p.endsWith("/terminal_history.txt")
                || p.equals("ai_context.json")
                || p.equals("terminal_history.txt")) {
            return errorJson("permission_denied",
                    "该路径是 App 私有数据（会话/备份/草稿），文件工具不开放；"
                            + "会话请用 read_conversation。");
        }
        return null;
    }

    private boolean sensitiveRead(String name, JSONObject args) {
        switch (name) {
            case "read_file_range": case "read_binary": case "file_info":
            case "preview_edit": case "outline": case "data_preview":
            case "show_image": case "git_status": case "git_log":
            case "git_diff": case "run_lint": case "read_project_file":
                break;
            case "search_project": {
                String q = args.optString("query",
                        args.optString("pattern", ""))
                        .toLowerCase(java.util.Locale.ROOT);
                return q.contains("api_key") || q.contains("apikey")
                        || q.contains("password") || q.contains("secret")
                        || q.contains("private_key") || q.contains("token");
            }
            default:
                return false;
        }
        String p = argPath(args);
        if (p.isEmpty()) return false;
        if (secretLookingName(p)) return true;
        String norm = p.replace('\\', '/');
        if (norm.contains("/../") || norm.startsWith("../")
                || norm.endsWith("/..")) return true;
        if (norm.startsWith("/")) {
            try {
                String projects = new File(ctx.getFilesDir(), "projects")
                        .getCanonicalPath().replace('\\', '/');
                String canon = new File(p).getCanonicalPath()
                        .replace('\\', '/');
                return !canon.equals(projects)
                        && !canon.startsWith(projects + "/");
            } catch (Exception e) {
                return true;
            }
        }
        return false;
    }

    private static String sensitiveDetail(String name, JSONObject args) {
        String p = argPath(args);
        if (!p.isEmpty()) return name + " 将读取：" + p;
        String url = args.optString("url", "");
        if (!url.isEmpty()) return name + " 将访问：" + url;
        if ("read_clipboard".equals(name)) return "将读取剪贴板全文";
        if ("read_conversation".equals(name)
                || "list_conversations".equals(name)) {
            return "将读取历史会话内容";
        }
        return name;
    }

    private JSONObject snapshot() {
        return snapshotCached(ctx);
    }

    // ai_context.json carries the editor code + console output and
    // is re-read several times per tool call (createFile alone read
    // it twice); parsing ~100KB of JSON each time is wasted work.
    // Cache keyed by (path, mtime, length); callers must treat the
    // result as read-only (all current callers do).
    private static JSONObject snapshotCache;
    private static String snapshotCachePath = "";
    private static long snapshotCacheStamp = -1L;

    static synchronized JSONObject snapshotCached(Context context) {
        try {
            File f = new File(context.getApplicationContext()
                    .getFilesDir(), "ai_context.json");
            if (!f.exists()) {
                snapshotCache = null;
                snapshotCacheStamp = -1L;
                return new JSONObject();
            }
            long stamp = f.lastModified() * 31L + f.length();
            if (snapshotCache != null && stamp == snapshotCacheStamp
                    && f.getAbsolutePath().equals(snapshotCachePath)) {
                return snapshotCache;
            }
            JSONObject parsed = new JSONObject(Io.read(f, 8L * 1024 * 1024) /*vc389*/);
            snapshotCache = parsed;
            snapshotCacheStamp = stamp;
            snapshotCachePath = f.getAbsolutePath();
            return parsed;
        } catch (Exception ignored) {
        }
        return new JSONObject();
    }

    /**
     * D5 guard, BuiltinTools side: empty content must not silently
     * overwrite a non-empty source (empty editor snapshot mistaken
     * for the file). Returns an error JSON, or null to proceed.
     */
    private static String emptyOverwriteError(String oldContent,
                                              String newContent,
                                              boolean allowEmpty,
                                              String display) {
        if (!allowEmpty && oldContent != null
                && !oldContent.trim().isEmpty()
                && (newContent == null || newContent.trim().isEmpty())) {
            return errorJson("empty_overwrite_blocked",
                    "已阻止空内容覆盖非空文件 " + display + "（原 "
                            + oldContent.length() + " 字符）：这通常是空快照"
                            + "误当源文件。先 get_current_code 核对 "
                            + "diskPath/diskChars/differs；确要清空请传 "
                            + "allowEmpty=true，或用 delete_file 删除");
        }
        return null;
    }

    // ---------- read tools ----------

    private String getCurrentCode() throws Exception {
        JSONObject snap = snapshot();
        String code = snap.optString("code", "");
        String currentFile = snap.optString("currentFile", "");
        String currentPath = snap.optString("currentPath", "");
        String currentUri = snap.optString("currentUri", "");
        boolean unsaved = snap.optBoolean("unsaved", false);
        boolean pathIsSnapshot = snap.optBoolean("currentPathIsSnapshot", false);
        // D5 snapshot/source consistency: locate the real disk
        // source (not the snapshot copy) and compare. An empty
        // snapshot over a non-empty source is a stale/broken
        // snapshot, never proof the file is empty: recover the
        // code from disk and say so, instead of handing the model
        // "" that a later write would push back over the source.
        String diskPath = "";
        if (!pathIsSnapshot && !currentPath.isEmpty()) {
            diskPath = currentPath;
        } else if (currentUri.startsWith("file://")) {
            String decoded = Uri.parse(currentUri).getPath();
            if (decoded != null && !decoded.isEmpty()
                    && !TempFiles.isTempPath(decoded)) {
                diskPath = decoded;
            }
        }
        String diskCode = null;
        if (!diskPath.isEmpty()) {
            try {
                File f = new File(diskPath);
                if (f.isFile()) diskCode = Io.read(f, 8L * 1024 * 1024) /*vc389*/;
            } catch (Exception ignored) {
            }
        }
        boolean snapshotEmpty = code.trim().isEmpty();
        boolean recoveredFromDisk = false;
        if (snapshotEmpty && diskCode != null
                && !diskCode.trim().isEmpty()) {
            code = diskCode;
            recoveredFromDisk = true;
        }
        if (code.isEmpty() && currentFile.isEmpty()
                && currentPath.isEmpty() && currentUri.isEmpty()) {
            return errorJson("no_open_file", "当前没有打开的文件（编辑器快照为空）");
        }
        // Guarantee: with a file open, path AND uri are non-empty
        // and usable. Path-only file: uri is its file:// form.
        // Uri-only (SAF) or unsaved file: path is a snapshot copy
        // of the current code under 临时运行 (pathIsSnapshot=true),
        // uri keeps the original (or the copy's file:// form).
        if (pathIsSnapshot && !currentPath.isEmpty()
                && !new File(currentPath).isFile()) {
            // Snapshot copy was cleaned / legacy temp path: recreate
            // it from the snapshot code so path is always readable.
            File copy = new File(currentPath);
            File parent = copy.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            Io.write(copy, code);
        }
        if (currentPath.isEmpty()) {
            File copy = new File(tempRunDir(),
                    "快照-" + Integer.toHexString((currentFile + code).hashCode()) + "-" + Io.sanitizeName(
                            currentFile.isEmpty() ? "main.py" : currentFile,
                            "main.py"));
            Io.write(copy, code);
            currentPath = copy.getAbsolutePath();
            pathIsSnapshot = true;
            if (currentUri.isEmpty()) {
                currentUri = Uri.fromFile(copy).toString();
                unsaved = true;
            }
        } else if (currentUri.isEmpty()) {
            currentUri = Uri.fromFile(new File(currentPath)).toString();
        }
        JSONObject o = okJson();
        o.put("file", currentFile);
        o.put("path", currentPath);
        o.put("uri", currentUri);
        o.put("unsaved", unsaved);
        o.put("dirty", snap.optBoolean("dirty", false));
        o.put("pathIsSnapshot", pathIsSnapshot);
        o.put("isSnapshot", pathIsSnapshot);
        o.put("snapshotLabel", pathIsSnapshot
                ? "运行快照（临时副本）" : "原文件");
        o.put("accessNote", pathIsSnapshot
                ? "path 是当前代码的临时快照副本（可直接读写该副本），uri 是原文件/副本地址；"
                        + "改编辑器当前标签请用 propose_edit 传此 path 或 uri（会直达编辑器），"
                        + "不要只改副本就以为原文件已保存"
                : "path 与 uri 指向同一文件（uri 为 file:// 或 SAF 形式），"
                        + "propose_edit / read_project_file 传 path 或 uri 都可读写");
        o.put("project", snap.optString("projectName", ""));
        o.put("projectDir", Io.displayPath(snap.optString("projectDir", "")));
        if (snap.has("cursorLine")) o.put("cursorLine", snap.optInt("cursorLine", 0));
        String selection = snap.optString("selection", "");
        if (!selection.isEmpty()) o.put("selection", truncate(selection, 2000));
        o.put("code", truncate(code, MAX_FILE_CHARS));
        o.put("codeChars", code.length());
        o.put("diskPath", diskPath);
        o.put("diskChars", diskCode == null ? -1 : diskCode.length());
        o.put("snapshotChars", snap.optString("code", "").length());
        o.put("differs", diskCode != null
                && !diskCode.equals(snap.optString("code", "")));
        if (recoveredFromDisk) {
            o.put("recoveredFromDisk", true);
            o.put("consistencyNote", "编辑器快照为空但磁盘源文件非空"
                    + "（diskChars=" + diskCode.length() + "），code 已从"
                    + "磁盘源文件恢复；不要把空快照写回覆盖源文件");
        } else if (diskCode != null
                && !diskCode.equals(snap.optString("code", ""))) {
            o.put("consistencyNote", "编辑器快照与磁盘源文件不一致"
                    + "（differs=true，多为未保存修改）；code 是编辑器"
                    + "当前内容，diskChars 是磁盘上的字符数");
        }
        o.put("empty", code.isEmpty());
        if (code.isEmpty()) {
            o.put("emptyNote", "当前文件为空（0 字符），不是读取失败；"
                    + "要写代码直接用 propose_edit/write_file 写入即可");
        }
        o.put("truncated", code.length() > MAX_FILE_CHARS
                || snap.optBoolean("codeTruncated", false));
        o.put("codeTotalLines",
                AiContextSnapshotWriter.countLines(code));
        if (snap.has("codeTotalChars")) {
            o.put("snapshotTotalChars", snap.optInt("codeTotalChars", -1));
            o.put("snapshotTotalLines", snap.optInt("codeTotalLines", -1));
            o.put("snapshotShownLines", snap.optInt("codeShownLines", -1));
        }
        return o.toString();
    }

    private String listProjectFiles(String area, boolean includeTemp)
            throws Exception {
        String a = area == null ? "" : area.trim().toLowerCase(Locale.US);
        boolean wantTemp = includeTemp || a.equals("temp") || a.equals("all")
                || a.equals("临时运行");
        boolean tempOnly = a.equals("temp") || a.equals("临时运行");
        JSONObject snap = snapshot();
        JSONObject o = okJson();
        o.put("project", snap.optString("projectName", ""));
        o.put("projectDir", Io.displayPath(snap.optString("projectDir", "")));
        o.put("area", tempOnly ? "temp" : wantTemp ? "all" : "project");
        if (!tempOnly) {
            JSONArray files = liveProjectFiles(snap);
            if (files == null) files = snap.optJSONArray("projectFiles");
            if (files == null || files.length() == 0) {
                files = snap.optJSONArray("openFiles");
            }
            JSONArray out = new JSONArray();
            int total = files == null ? 0 : files.length();
            int show = Math.min(total, MAX_PROJECT_FILES);
            for (int i = 0; i < show; i++) {
                JSONObject f = files.optJSONObject(i);
                if (f == null) continue;
                JSONObject entry = new JSONObject();
                entry.put("name", f.optString("name", ""));
                entry.put("path", f.optString("path", ""));
                entry.put("uri", f.optString("uri", ""));
                if (f.optBoolean("isDir", false)) entry.put("isDir", true);
                out.put(entry);
            }
            o.put("files", out);
            o.put("note", "目录以 / 结尾并带 isDir（含 media、__pycache__）；"
                    + "__pycache__/.git 只列目录不展开内部文件");
            o.put("total", total);
            o.put("truncated", total > show);
        }
        if (wantTemp) {
            // D6: cache/临时运行 (snapshots + run outputs). Listing
            // uses peekDir, so it never triggers cleanup deletes.
            java.util.List<Object[]> rows =
                    TempFiles.listTemp(ctx, MAX_PROJECT_FILES + 1);
            JSONArray tempOut = new JSONArray();
            int show = Math.min(rows.size(), MAX_PROJECT_FILES);
            for (int i = 0; i < show; i++) {
                Object[] row = rows.get(i);
                JSONObject entry = new JSONObject();
                entry.put("name", row[0]);
                entry.put("relativePath", row[1]);
                entry.put("path", row[2]);
                entry.put("uri", Uri.fromFile(new File((String) row[2]))
                        .toString());
                entry.put("size", row[3]);
                entry.put("modified", row[4]);
                entry.put("temp", true);
                entry.put("area", "临时运行");
                tempOut.put(entry);
            }
            o.put("tempDir", TempFiles.peekDir(ctx).getAbsolutePath());
            o.put("tempFiles", tempOut);
            o.put("tempTotal", rows.size());
            o.put("tempTruncated", rows.size() > show);
            if (tempOnly) {
                o.put("files", tempOut);
                o.put("total", rows.size());
                o.put("truncated", rows.size() > show);
            }
            o.put("tempNote", "临时运行区是 cache 里的快照/运行产物，"
                    + "系统可回收、App 会定期清理，不是项目源文件；"
                    + "改源文件请用项目文件 path");
        }
        return o.toString();
    }


    /** Live filesystem scan so deleted/created files (by tools or
     *  run outputs) never show stale snapshot entries. Returns
     *  null for SAF/unknown dirs, caller falls back to snapshot. */
    private JSONArray liveProjectFiles(JSONObject snap) {
        try {
            String dir = snap.optString("projectDir", "");
            if (dir.isEmpty()) return null;
            File rootDir = new File(dir);
            if (!rootDir.isDirectory()) return null;
            JSONArray out = new JSONArray();
            collectLive(rootDir, rootDir, 0, out, new int[]{MAX_PROJECT_FILES});
            return out;
        } catch (Exception e) { return null; }
    }
    private void collectLive(File rootDir, File f, int depth,
                             JSONArray out, int[] budget) throws Exception {
        if (budget[0] <= 0 || depth > 6) return;
        File[] kids = f.listFiles();
        if (kids == null) return;
        // Stat once per child (307 hot-path10): the sort
        // comparator called isDirectory() (a stat syscall)
        // up to four times per comparison, and the loop
        // below stat'ed and getName()'d every child again.
        // Index sort with the original index as tie-break
        // reproduces the stable Arrays.sort order exactly.
        int kidCountH10 = kids.length;
        boolean[] kidDirH10 = new boolean[kidCountH10];
        String[] kidNameH10 = new String[kidCountH10];
        Integer[] kidOrderH10 = new Integer[kidCountH10];
        for (int i = 0; i < kidCountH10; i++) {
            kidDirH10[i] = kids[i].isDirectory();
            kidNameH10[i] = kids[i].getName();
            kidOrderH10[i] = i;
        }
        java.util.Arrays.sort(kidOrderH10, (a, b) -> {
            if (kidDirH10[a] != kidDirH10[b]) {
                return kidDirH10[a] ? -1 : 1;
            }
            int cmpH10 = kidNameH10[a]
                    .compareToIgnoreCase(kidNameH10[b]);
            return cmpH10 != 0 ? cmpH10 : Integer.compare(a, b);
        });
        for (int idxH10 : kidOrderH10) {
            if (budget[0] <= 0) return;
            File k = kids[idxH10];
            String n = kidNameH10[idxH10];
            JSONObject e = new JSONObject();
            e.put("name", n);
            e.put("path", Io.displayPath(k.getAbsolutePath()));
            e.put("uri", Uri.fromFile(k).toString());
            if (kidDirH10[idxH10]) e.put("isDir", true);
            out.put(e); budget[0]--;
            if (kidDirH10[idxH10] && !n.equals("__pycache__")
                    && !n.equals(".git")) {
                collectLive(rootDir, k, depth + 1, out, budget);
            }
        }
    }

    private String readProjectFile(String name, int offset, int limit) throws Exception {
        if (name == null || name.trim().isEmpty()) {
            return errorJson("missing_arg", "缺少文件名");
        }
        String wanted = name.trim();
        JSONObject snap = snapshot();
        if (wanted.startsWith("file://")) {
            String decoded = Uri.parse(wanted).getPath();
            if (decoded != null && !decoded.isEmpty()) wanted = decoded;
        }
        JSONObject entry = findEntry(snap, wanted);
        if (entry != null) {
            String content = readEntry(entry);
            if (content == null) {
                return errorJson("read_failed", "无法读取文件 " + wanted);
            }
            JSONObject o = okJson();
            o.put("name", entry.optString("name", wanted));
            o.put("path", entry.optString("path", ""));
            o.put("uri", entry.optString("uri", ""));
            putContentRange(o, content, offset, limit);
            return o.toString();
        }
        // Direct path only inside the project dir or app files dir.
        File direct = new File(wanted);
        if (direct.isAbsolute() && direct.exists() && isAllowedPath(snap, direct)) {
            String content = Io.read(direct, 4L * 1024 * 1024); /*vc388*/
            JSONObject o = okJson();
            o.put("name", direct.getName());
            o.put("path", direct.getAbsolutePath());
            putContentRange(o, content, offset, limit);
            return o.toString();
        }
        return errorJson("not_found",
                "项目里找不到文件 " + wanted + "，先用 list_project_files 确认文件名");
    }

    /** Full content, or a 1-based line range when offset/limit given. */
    private static void putContentRange(JSONObject o, String content,
                                        int offset, int limit) throws Exception {
        o.put("chars", content.length());
        o.put("empty", content.isEmpty());
        if (content.isEmpty()) {
            o.put("emptyNote", "该文件为空（0 字符），不是读取失败");
        }
        String[] lines = content.split("\n", -1);
        o.put("totalLines", lines.length);
        if (offset > 0 || limit > 0) {
            int from = Math.max(1, offset);
            int count = limit > 0 ? limit : 200;
            int to = Math.min(lines.length, from + count - 1);
            StringBuilder sb = new StringBuilder();
            for (int i = from; i <= to; i++) {
                if (i > from) sb.append("\n");
                sb.append(lines[i - 1]);
            }
            String slice = sb.toString();
            o.put("content", truncate(slice, MAX_FILE_CHARS));
            o.put("startLine", from);
            o.put("endLine", to);
            o.put("truncated", slice.length() > MAX_FILE_CHARS || to < lines.length);
        } else {
            o.put("content", truncate(content, MAX_FILE_CHARS));
            o.put("truncated", content.length() > MAX_FILE_CHARS);
        }
    }

    private String getConsoleOutput(int lines, int offset) throws Exception {
        JSONObject snap = snapshot();
        String raw = snap.optString("consoleOutput", "");
        String[] all = splitOutputLines(raw);
        int total = all.length;
        int from;
        int to;
        if (offset > 0) {
            // 1-based start line, then `lines` lines (or to the end).
            from = Math.min(total, offset - 1);
            to = lines > 0 ? Math.min(total, from + lines) : total;
        } else if (lines > 0) {
            from = Math.max(0, total - lines);
            to = total;
        } else {
            from = 0;
            to = total;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            if (i > from) sb.append("\n");
            sb.append(all[i]);
        }
        String slice = sb.toString();
        if (raw.endsWith("\n") && to == total && !slice.isEmpty()) {
            slice += "\n";
        }
        // Char cap on whole lines only, never mid-line.
        LineTrunc t = truncateOutputLines(slice, MAX_CONSOLE_CHARS);
        int returned = countOutputLines(t.text)
                - (t.omittedLines > 0 ? 1 : 0);
        JSONObject o = okJson();
        o.put("file", snap.optString("consoleFile", ""));
        if (snap.has("consoleExit")) o.put("exitCode", snap.optInt("consoleExit", 0));
        String cwd = snap.optString("consoleCwd", "");
        if (!cwd.isEmpty()) o.put("cwd", Io.displayPath(cwd));
        o.put("output", t.text);
        o.put("totalLines", total);
        o.put("omittedLines", Math.max(0, total - Math.max(0, returned)));
        o.put("startLine", total == 0 ? 0 : from + 1);
        o.put("endLine", to);
        o.put("truncated", t.truncated || from > 0 || to < total);
        if (raw.isEmpty()) o.put("note", "控制台暂无输出（可能还没运行过）");
        else if (offset > total) {
            o.put("note", "offset 超出总行数 " + total + "，无内容返回");
        }
        return o.toString();
    }

    private String pipList() throws Exception {
        PipCore pip = new PipCore(ctx);
        JSONObject o = okJson();
        o.put("source", pip.sourceName());
        o.put("sourceUrl", pip.sourceUrl());
        JSONArray packages = new JSONArray();
        for (String[] row : pip.listInstalled()) {
            JSONObject entry = new JSONObject();
            entry.put("name", row[0]);
            String ver = row.length > 1 ? row[1] : "";
            // Real version, not the 内置/库包 sentinel.
            entry.put("version", "内置".equals(ver) || "已禁用".equals(ver)
                    ? PipCore.builtinVersion(row[0])
                    : "库包".equals(ver) ? pip.installedVersion(row[0])
                    : ver);
            boolean builtin = "内置".equals(ver) || "已禁用".equals(ver);
            entry.put("builtin", builtin);
            entry.put("kind", "已禁用".equals(ver) ? "内置已禁用"
                    : builtin ? "内置预装"
                    : "库包".equals(ver) ? "GitHub 库包" : "pip 已安装");
            packages.put(entry);
        }
        o.put("packages", packages);
        o.put("total", packages.length());
        return o.toString();
    }

    // ---------- propose_edit / undo ----------

    private static String baseName(String path) {
        if (path == null) return "";
        String t = path.trim().replace('\\', '/');
        int slash = t.lastIndexOf('/');
        return slash >= 0 ? t.substring(slash + 1) : t;
    }

    /** Target is the editor's current tab and it has no writable path
     *  (unsaved / Chinese name / no project) or unsaved changes: the
     *  edit must go straight into the editor content instead of a
     *  file path that does not exist. */
    private boolean isEditorDirectTarget(JSONObject snap, String target) {
        String currentFile = snap.optString("currentFile", "");
        if (currentFile.isEmpty()) return false;
        String wanted = target == null ? "" : target.trim();
        boolean same = wanted.isEmpty() || wanted.equals(currentFile)
                || baseName(wanted).equals(currentFile)
                || wanted.equals(snap.optString("currentPath", ""))
                || wanted.equals(snap.optString("currentUri", ""));
        if (!same) return false;
        String currentPath = snap.optString("currentPath", "");
        String currentUri = snap.optString("currentUri", "");
        // External files (MT管理器 / SAF uri, /storage/emulated/0/...)
        // often arrive with a read-only grant: writing the uri/path
        // directly is blocked by the provider. The editor already
        // holds the content, so edit it there and let the editor's
        // own save write back to the original place (with its
        // re-authorization flow if the grant really is missing).
        // A file:// uri is just the path's other form (filled in so
        // path/uri are both non-empty), not an external grant.
        boolean external = currentUri.startsWith("content://")
                || currentPath.startsWith("/storage/")
                || currentPath.startsWith("/sdcard/");
        return external
                || snap.optBoolean("unsaved", false)
                || snap.optBoolean("dirty", false)
                || (currentPath.isEmpty() && currentUri.isEmpty());
    }

    /** Apply a whole-file edit to the editor tab via pending_replace;
     *  MainActivity consumes it on resume and syncs the editor. */
    private String applyEditorEdit(JSONObject snap, String display,
                                   String newContent, String reason,
                                   boolean diffConfirm) throws Exception {
        return applyEditorEdit(snap, display, newContent, reason,
                diffConfirm, false, false);
    }

    private String applyEditorEdit(JSONObject snap, String display,
                                   String newContent, String reason,
                                   boolean diffConfirm,
                                   boolean alreadyConfirmed) throws Exception {
        return applyEditorEdit(snap, display, newContent, reason,
                diffConfirm, alreadyConfirmed, false);
    }

    private String applyEditorEdit(JSONObject snap, String display,
                                   String newContent, String reason,
                                   boolean diffConfirm,
                                   boolean alreadyConfirmed,
                                   boolean allowEmpty) throws Exception {
        String oldContent = snap.optString("code", "");
        // D5: compare against both the snapshot and the disk
        // source before writing; an empty snapshot must not turn
        // into an empty editor buffer over a non-empty file.
        String guardOld = oldContent;
        String diskPath = snap.optBoolean("currentPathIsSnapshot", false)
                ? "" : snap.optString("currentPath", "");
        if (guardOld.trim().isEmpty() && !diskPath.isEmpty()) {
            try {
                File disk = new File(diskPath);
                if (disk.isFile()) guardOld = Io.read(disk, 8L * 1024 * 1024) /*vc389*/;
            } catch (Exception ignored) {
            }
        }
        String emptyErr = emptyOverwriteError(guardOld, newContent,
                allowEmpty, display);
        if (emptyErr != null) return emptyErr;
        String diff = unifiedDiff(oldContent, newContent, display);
        if (diff.isEmpty()) {
            JSONObject o = okJson();
            o.put("applied", false);
            o.put("name", display);
            o.put("editor", true);
            o.put("note", "内容无变化，未修改");
            return o.toString();
        }
        String level = store.effectiveToolPermission(AiStore.CAT_FILE);
        if (alreadyConfirmed) {
            // Permission/diff already confirmed by the caller.
        } else if (diffConfirm) {
            if (!AiStore.PERM_FULL.equals(level)
                    && (confirmer == null || !confirmer.confirm(
                            display, diff, newContent))) {
                return errorJson("user_rejected", "用户拒绝了修改 " + display);
            }
        } else {
            String denied = gate("write_file", AiStore.CAT_FILE,
                    "AI 想修改当前文件",
                    "工具：write_file\n修改编辑器当前文件：" + display
                            + "\n内容：" + newContent.length() + " 字符"
                            + "\n修改前会备份，可撤销。");
            if (denied != null) return denied;
        }
        try {
            JSONObject undo = new JSONObject();
            undo.put("editor", true);
            undo.put("path", "");
            undo.put("uri", "");
            undo.put("name", display);
            undo.put("oldContent", oldContent);
            undo.put("time", System.currentTimeMillis());
            Io.write(new File(ctx.getFilesDir(), "ai_undo.json"), undo.toString());
            JSONObject pending = new JSONObject();
            pending.put("name", display);
            pending.put("newContent", newContent);
            pending.put("time", System.currentTimeMillis());
            Io.write(new File(ctx.getFilesDir(), "pending_replace.json"),
                    pending.toString());
            AiContextSnapshotWriter.syncAfterWrite(ctx, "", display,
                    newContent, true);
        } catch (Exception e) {
            return errorJson("editor_apply_failed",
                    "修改编辑器文件 " + display + " 失败：" + e.getMessage());
        }
        JSONObject o = okJson();
        o.put("applied", true);
        o.put("editor", true);
        o.put("name", display);
        o.put("permission", level);
        o.put("undoable", true);
        o.put("note", "已直接修改编辑器当前文件，返回编辑器即同步显示；点保存写回原处");
        if (reason != null && !reason.trim().isEmpty()) o.put("reason", reason.trim());
        o.put("diff", truncate(diff, 4000));
        return o.toString();
    }


    private String proposeEdit(String path, String newContent,
                               String reason, boolean allowEmpty)
            throws Exception {
        if (path == null || path.trim().isEmpty()) {
            return errorJson("missing_arg", "缺少文件路径");
        }
        if (newContent == null) newContent = "";
        if (newContent.length() > MAX_WRITE_CHARS) {
            return errorJson("too_large", "新内容超过 " + MAX_WRITE_CHARS + " 字符上限");
        }
        String level = store.effectiveToolPermission(AiStore.CAT_FILE);
        if (AiStore.PERM_READONLY.equals(level)) {
            return errorJson("permission_denied",
                    "当前文件权限为只读，已拒绝修改。用户可在 AI 设置的「工具权限」里改等级。");
        }
        String target = path.trim();
        if (target.startsWith("file://")) {
            String decoded = Uri.parse(target).getPath();
            if (decoded != null && !decoded.isEmpty()) target = decoded;
        }
        JSONObject snap = snapshot();
        if (isEditorDirectTarget(snap, target)) {
            return applyEditorEdit(snap,
                    snap.optString("currentFile", baseName(target)),
                    newContent, reason, true, false, allowEmpty);
        }
        JSONObject entry = findEntry(snap, target);

        String writePath = "";
        String writeUri = "";
        String display = target;
        if (entry != null) {
            writePath = entry.optString("path", "");
            writeUri = entry.optString("uri", "");
            display = entry.optString("name", target);
            if (writePath.isEmpty() && writeUri.isEmpty()) {
                // Open tab without a path (unsaved): edit it in place.
                return applyEditorEdit(snap, display, newContent, reason,
                        true, false, allowEmpty);
            }
        } else if (target.startsWith("content://")) {
            writeUri = target;
        } else {
            File direct = new File(target);
            if (!direct.isAbsolute()) {
                String projectDir = snap.optString("projectDir", "");
                if (!projectDir.isEmpty()) direct = new File(projectDir, target);
            }
            if (!isAllowedPath(snap, direct)) {
                return errorJson("outside_project", "不允许修改项目外文件 " + target);
            }
            writePath = direct.getAbsolutePath();
            display = direct.getName();
        }

        String oldContent = readTarget(writePath, writeUri);
        if (oldContent == null) oldContent = "";
        String emptyErr = emptyOverwriteError(oldContent, newContent,
                allowEmpty, display);
        if (emptyErr != null) return emptyErr;
        String diff = unifiedDiff(oldContent, newContent, display);
        if (diff.isEmpty()) {
            JSONObject o = okJson();
            o.put("applied", false);
            o.put("name", display);
            o.put("note", "内容无变化，未修改");
            return o.toString();
        }

        // Ask mode keeps the diff confirmation; full mode applies
        // directly (the undo backup below is still written).
        if (!AiStore.PERM_FULL.equals(level)
                && (confirmer == null || !confirmer.confirm(
                        writePath.isEmpty() ? writeUri : writePath, diff, newContent))) {
            return errorJson("user_rejected", "用户拒绝了修改");
        }

        // Back up before writing so undoLastEdit can restore,
        // and into ai_backups so list_backups/restore_backup
        // see every AI write, not only ExtraEditTools writes.
        String backupId = null;
        if (!writePath.isEmpty()) {
            File existing = new File(writePath);
            if (existing.isFile()) {
                backupId = ExtraEditTools.backupFile(ctx, existing);
            }
        }
        try {
            JSONObject undo = new JSONObject();
            undo.put("path", writePath);
            undo.put("uri", writeUri);
            undo.put("name", display);
            undo.put("oldContent", oldContent);
            undo.put("time", System.currentTimeMillis());
            Io.write(new File(ctx.getFilesDir(), "ai_undo.json"), undo.toString());
        } catch (Exception e) {
            return errorJson("backup_failed", "备份原文件失败，未写入：" + e.getMessage());
        }
        try {
            writeTarget(writePath, writeUri, newContent);
        } catch (Exception writeError) {
            // No write grant for this uri/path (e.g. opened from
            // MT管理器): if it is the editor's current file, apply
            // through the editor instead of failing / asking the
            // user to copy code by hand.
            boolean isCurrent = display.equals(snap.optString("currentFile", ""))
                    || (!writeUri.isEmpty()
                            && writeUri.equals(snap.optString("currentUri", "")))
                    || (!writePath.isEmpty()
                            && writePath.equals(snap.optString("currentPath", "")));
            if (!isCurrent) throw writeError;
            return applyEditorEdit(snap, display, newContent, reason,
                    true, true, allowEmpty);
        }
        AiContextSnapshotWriter.syncAfterWrite(ctx, writePath, display,
                newContent, false);
        JSONObject o = okJson();
        o.put("applied", true);
        o.put("name", display);
        o.put("path", writePath);
        o.put("uri", writeUri);
        o.put("permission", level);
        o.put("undoable", true);
        if (backupId != null) o.put("backupId", backupId);
        if (reason != null && !reason.trim().isEmpty()) o.put("reason", reason.trim());
        o.put("diff", truncate(diff, 4000));
        return o.toString();
    }

    /** Restores the file saved by the last confirmed propose_edit. */
    public static String undoLastEdit(Context context) {
        Context ctx = context.getApplicationContext();
        File undoFile = new File(ctx.getFilesDir(), "ai_undo.json");
        if (!undoFile.exists()) return "没有可撤销的修改";
        try {
            JSONObject undo = new JSONObject(Io.read(undoFile));
            String path = undo.optString("path", "");
            String uri = undo.optString("uri", "");
            String oldContent = undo.optString("oldContent", "");
            String name = undo.optString("name", path.isEmpty() ? uri : path);
            if (undo.optBoolean("editor", false)) {
                JSONObject pending = new JSONObject();
                pending.put("name", name);
                pending.put("newContent", oldContent);
                pending.put("time", System.currentTimeMillis());
                Io.write(new File(ctx.getFilesDir(), "pending_replace.json"),
                        pending.toString());
                undoFile.delete();
                return "已撤销对 " + name + " 的修改，返回编辑器同步";
            }
            if (!path.isEmpty()) {
                Io.write(new File(path), oldContent);
            } else if (!uri.isEmpty()) {
                try (OutputStream out = ctx.getContentResolver()
                        .openOutputStream(Uri.parse(uri), "wt")) {
                    if (out == null) return "撤销失败：无法打开 " + name;
                    out.write(oldContent.getBytes(StandardCharsets.UTF_8));
                }
            } else {
                return "撤销失败：备份记录缺少路径";
            }
            undoFile.delete();
            return "已撤销对 " + name + " 的修改";
        } catch (Exception e) {
            return "撤销失败：" + e.getMessage();
        }
    }

    // ---------- create / delete file ----------

    private String createFile(String name, String content,
                              boolean overwrite, boolean allowEmpty)
            throws Exception {
        if (name == null || name.trim().isEmpty()) {
            return errorJson("missing_arg", "缺少文件名");
        }
        if (content == null) content = "";
        if (content.length() > MAX_WRITE_CHARS) {
            return errorJson("too_large", "内容超过 " + MAX_WRITE_CHARS + " 字符上限");
        }
        String rel = name.trim().replace('\\', '/');
        JSONObject snapEarly = snapshot();
        if (isEditorDirectTarget(snapEarly, name.trim())) {
            return applyEditorEdit(snapEarly,
                    snapEarly.optString("currentFile", baseName(rel)),
                    content, "", false, false, allowEmpty);
        }
        if (rel.startsWith("/") || rel.contains("://")
                || rel.equals("..") || rel.startsWith("../") || rel.contains("/../")
                || rel.endsWith("/..")) {
            return errorJson("bad_path", "文件名必须是项目内相对路径：" + name);
        }
        JSONObject snap = snapshot();
        String projectDir = snap.optString("projectDir", "");
        String treeUri = snap.optString("treeUri", "");

        if (isEditorDirectTarget(snap, rel)) {
            return applyEditorEdit(snap,
                    snap.optString("currentFile", baseName(rel)),
                    content, "", false, false, allowEmpty);
        }
        if (projectDir.isEmpty() && treeUri.isEmpty()) {
            // No project open: write into the default projects dir
            // instead of failing with no_project.
            projectDir = prefs.projectsDir().getAbsolutePath();
        }

        if (!projectDir.isEmpty()) {
            File root = new File(projectDir);
            File target = new File(root, rel);
            String rootPath = root.getCanonicalPath();
            String targetPath = target.getCanonicalPath();
            if (!targetPath.startsWith(rootPath + File.separator)) {
                return errorJson("outside_project", "不允许在项目外创建文件：" + name);
            }
            boolean exists = target.exists();
            if (exists && target.isDirectory()) {
                return errorJson("is_directory", rel + " 已存在且是文件夹");
            }
            if (exists && !overwrite) {
                return errorJson("already_exists",
                        rel + " 已存在；改已有文件请用 propose_edit，或传 overwrite=true 覆盖");
            }
            if (exists) {
                String emptyErr = emptyOverwriteError(
                        readTarget(targetPath, ""), content, allowEmpty, rel);
                if (emptyErr != null) return emptyErr;
            }
            String denied = gate("create_file", AiStore.CAT_FILE,
                    exists ? "AI 想覆盖文件" : "AI 想新建文件",
                    "工具：create_file\n" + (exists ? "覆盖" : "新建") + "文件：" + rel
                            + "\n位置：" + targetPath
                            + "\n内容：" + content.length() + " 字符"
                            + (exists ? "\n覆盖前会备份原内容，可在菜单撤销。" : ""));
            if (denied != null) return denied;
            if (exists) backupForUndo(targetPath, "", target.getName(),
                    readTarget(targetPath, ""));
            Io.write(target, content);
            AiContextSnapshotWriter.syncAfterWrite(ctx, targetPath,
                    target.getName(), content, false);
            JSONObject o = okJson();
            o.put("created", !exists);
            o.put("overwritten", exists);
            o.put("name", rel);
            o.put("path", targetPath);
            o.put("chars", content.length());
            o.put("undoable", exists);
            return o.toString();
        }

        if (!treeUri.isEmpty()) {
            // External (SAF) project: root-level files only.
            if (rel.contains("/")) {
                return errorJson("unsupported",
                        "外部项目只支持在根目录新建文件（不支持子路径 " + rel + "）");
            }
            JSONObject existing = findEntry(snap, rel);
            if (existing != null) {
                String emptyErr = emptyOverwriteError(
                        readEntry(existing), content, allowEmpty, rel);
                if (emptyErr != null) return emptyErr;
            }
            if (existing != null && !overwrite) {
                return errorJson("already_exists",
                        rel + " 已存在；改已有文件请用 propose_edit，或传 overwrite=true 覆盖");
            }
            String denied = gate("create_file", AiStore.CAT_FILE,
                    existing != null ? "AI 想覆盖文件" : "AI 想新建文件",
                    "工具：create_file\n" + (existing != null ? "覆盖" : "新建")
                            + "外部项目文件：" + rel
                            + "\n内容：" + content.length() + " 字符");
            if (denied != null) return denied;
            if (existing != null) {
                String uri = existing.optString("uri", "");
                backupForUndo("", uri, rel, readTarget("", uri));
                try {
                    writeTarget("", uri, content);
                } catch (Exception writeError) {
                    boolean isCurrent = rel.equals(snap.optString("currentFile", ""))
                            || uri.equals(snap.optString("currentUri", ""));
                    if (!isCurrent) throw writeError;
                    return applyEditorEdit(snap, rel, content, "",
                            false, true, allowEmpty);
                }
                JSONObject o = okJson();
                o.put("created", false);
                o.put("overwritten", true);
                o.put("name", rel);
                o.put("uri", uri);
                o.put("chars", content.length());
                o.put("undoable", true);
                return o.toString();
            }
            Uri tree = Uri.parse(treeUri);
            Uri parentDoc = DocumentsContract.buildDocumentUriUsingTree(
                    tree, DocumentsContract.getTreeDocumentId(tree));
            String mime = rel.endsWith(".py") ? "text/x-python"
                    : rel.endsWith(".txt") || rel.endsWith(".md") ? "text/plain"
                    : "application/octet-stream";
            Uri created = DocumentsContract.createDocument(
                    ctx.getContentResolver(), parentDoc, mime, rel);
            if (created == null) {
                return errorJson("create_failed", "在外部项目里创建 " + rel + " 失败");
            }
            writeTarget("", created.toString(), content);
            JSONObject o = okJson();
            o.put("created", true);
            o.put("name", rel);
            o.put("uri", created.toString());
            o.put("chars", content.length());
            o.put("undoable", false);
            return o.toString();
        }

        return errorJson("no_project",
                "当前没有打开项目且默认项目目录不可用，无法新建文件 " + rel);
    }

    private String deleteFile(String name) throws Exception {
        if (name == null || name.trim().isEmpty()) {
            return errorJson("missing_arg", "缺少文件名");
        }
        String wanted = name.trim();
        JSONObject snap = snapshot();
        JSONObject entry = findEntry(snap, wanted);
        String path = entry != null ? entry.optString("path", "") : "";
        String uri = entry != null ? entry.optString("uri", "") : "";
        String display = entry != null ? entry.optString("name", wanted) : wanted;
        String projectDir = snap.optString("projectDir", "");

        if (path.isEmpty() && uri.isEmpty() && !projectDir.isEmpty()
                && !new File(wanted).isAbsolute()) {
            File candidate = new File(projectDir, wanted);
            if (candidate.isFile()) path = candidate.getAbsolutePath();
        }
        if (path.isEmpty() && uri.isEmpty()) {
            return errorJson("not_found",
                    "项目里找不到文件 " + wanted + "，先用 list_project_files 确认");
        }
        if (!path.isEmpty() && path.equals(snap.optString("currentPath", ""))) {
            return errorJson("file_open",
                    display + " 是编辑器当前打开的文件，不能删除；先让用户关闭它");
        }
        if (!uri.isEmpty() && uri.equals(snap.optString("currentUri", ""))) {
            return errorJson("file_open",
                    display + " 是编辑器当前打开的文件，不能删除；先让用户关闭它");
        }

        if (!path.isEmpty()) {
            File target = new File(path);
            if (!target.isFile()) {
                return errorJson("not_found", "文件不存在或不是普通文件：" + display);
            }
            // Internal deletes stay inside the current project dir.
            if (projectDir.isEmpty()
                    || !target.getCanonicalPath().startsWith(
                            new File(projectDir).getCanonicalPath() + File.separator)) {
                return errorJson("outside_project",
                        "只允许删除当前项目内的文件：" + display);
            }
            String oldContent = readTarget(path, "");
            boolean undoable = oldContent != null
                    && oldContent.length() <= MAX_WRITE_CHARS;
            String denied = gate("delete_file", AiStore.CAT_FILE, "AI 想删除文件",
                    "工具：delete_file\n删除文件：" + display + "\n位置：" + path
                            + "\n大小：" + Io.humanSize(target.length())
                            + (undoable ? "\n删除前会备份内容，可在菜单撤销。"
                                        : "\n文件较大，不备份，删除后不可撤销。"));
            if (denied != null) return denied;
            if (undoable) backupForUndo(path, "", display, oldContent);
            String backupId = ExtraEditTools.backupFile(ctx, target);
            if (!target.delete()) {
                return errorJson("delete_failed", "删除失败：" + display);
            }
            JSONObject o = okJson();
            o.put("deleted", true);
            o.put("name", display);
            o.put("path", path);
            o.put("undoable", undoable);
            if (backupId != null) o.put("backupId", backupId);
            return o.toString();
        }

        String denied = gate("delete_file", AiStore.CAT_FILE, "AI 想删除文件",
                "工具：delete_file\n删除外部项目文件：" + display
                        + "\n外部文件删除后不可撤销。");
        if (denied != null) return denied;
        boolean deleted = DocumentsContract.deleteDocument(
                ctx.getContentResolver(), Uri.parse(uri));
        if (!deleted) return errorJson("delete_failed", "删除失败：" + display);
        JSONObject o = okJson();
        o.put("deleted", true);
        o.put("name", display);
        o.put("uri", uri);
        o.put("undoable", false);
        return o.toString();
    }

    /** Same backup format propose_edit uses, so undoLastEdit restores it. */
    private void backupForUndo(String path, String uri, String name,
                               String oldContent) throws Exception {
        JSONObject undo = new JSONObject();
        undo.put("path", path == null ? "" : path);
        undo.put("uri", uri == null ? "" : uri);
        undo.put("name", name == null ? "" : name);
        undo.put("oldContent", oldContent == null ? "" : oldContent);
        undo.put("time", System.currentTimeMillis());
        Io.write(new File(ctx.getFilesDir(), "ai_undo.json"), undo.toString());
    }

    // ---------- output / temp / shell helpers ----------

    /** Whole-line truncation result: text never cuts a line in half. */
    static final class LineTrunc {
        String text = "";
        int totalLines;
        int omittedLines;
        boolean truncated;
    }

    static String[] splitOutputLines(String s) {
        if (s == null || s.isEmpty()) return new String[0];
        String[] parts = s.split("\n", -1);
        if (s.endsWith("\n")) {
            String[] trimmed = new String[parts.length - 1];
            System.arraycopy(parts, 0, trimmed, 0, trimmed.length);
            return trimmed;
        }
        return parts;
    }

    static int countOutputLines(String s) {
        return splitOutputLines(s).length;
    }

    /** Keep head + tail whole lines within max chars; the middle is
     *  replaced by a marker naming how many lines were omitted. A
     *  single line longer than the budget is omitted whole rather
     *  than cut mid-line (lastOutputLine still reports it). */
    static LineTrunc truncateOutputLines(String s, int max) {
        LineTrunc t = new LineTrunc();
        String text = s == null ? "" : s;
        String[] lines = splitOutputLines(text);
        t.totalLines = lines.length;
        if (text.length() <= max) {
            t.text = text;
            return t;
        }
        t.truncated = true;
        int half = Math.max(0, max / 2);
        int headEnd = 0;
        int used = 0;
        while (headEnd < lines.length
                && used + lines[headEnd].length() + 1 <= half) {
            used += lines[headEnd].length() + 1;
            headEnd++;
        }
        int tailStart = lines.length;
        used = 0;
        while (tailStart > headEnd
                && used + lines[tailStart - 1].length() + 1 <= half) {
            used += lines[tailStart - 1].length() + 1;
            tailStart--;
        }
        t.omittedLines = Math.max(0, tailStart - headEnd);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < headEnd; i++) sb.append(lines[i]).append("\n");
        sb.append("…（输出过长，已省略中间 ").append(t.omittedLines)
                .append(" 行，共 ").append(t.totalLines).append(" 行）…");
        for (int i = tailStart; i < lines.length; i++) {
            sb.append("\n").append(lines[i]);
        }
        if (text.endsWith("\n") && tailStart < lines.length) sb.append("\n");
        t.text = sb.toString();
        return t;
    }

    static String lastOutputLine(String s) {
        String[] lines = splitOutputLines(s == null ? "" : s);
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].trim();
            if (!line.isEmpty()) {
                return line.length() > 1000
                        ? line.substring(0, 1000) + "…" : line;
            }
        }
        return "";
    }

    /** Temp run dir (TempFiles rules: bounded + aged cleanup). */
    private File tempRunDir() {
        return TempFiles.dir(ctx);
    }

    /** Explicit snapshot labelling in run results. */
    private static void putSnapshotFields(JSONObject o, boolean isTemp)
            throws Exception {
        o.put("isSnapshot", isTemp);
        o.put("pathIsSnapshot", isTemp);
        o.put("snapshotLabel", isTemp
                ? "运行快照（临时副本）" : "原文件");
    }

    /** Stubs for python/pip/git/zip: see ShellStubs (stderr + 127). */
    private File ensureWrapperBin() {
        return ShellStubs.ensureBin(ctx);
    }

    private void applyShellEnv(ProcessBuilder pb) {
        pb.environment().put("TERM", "xterm-256color");
        pb.environment().put("HOME", ctx.getFilesDir().getAbsolutePath());
        pb.environment().put("PYTHONPATH", RunnerService.sitePackagesPath(ctx));
        File bin = ensureWrapperBin();
        String oldPath = pb.environment().get("PATH");
        pb.environment().put("PATH", bin.getAbsolutePath() + ":"
                + (oldPath == null || oldPath.isEmpty()
                        ? "/system/bin:/system/xbin" : oldPath));
        if (prefs.ompThreads() > 0) {
            pb.environment().put("OMP_NUM_THREADS",
                    String.valueOf(prefs.ompThreads()));
        }
    }

    // Guard patterns compiled once (303 hot-path6): the
    // dangerous-command floor runs on every shell tool call
    // and recompiled six regexes per command, two of them
    // per token. Patterns are byte-identical to the old
    // inline ones.
    private static final java.util.regex.Pattern ECHO_DASH_E =
            java.util.regex.Pattern.compile(
                    "^echo\\s+-([en]+)(?:\\s+('[^']*'"
                            + "|\"[^\"]*\"|\\S+))?\\s*$");
    private static final java.util.regex.Pattern WS_RUN_H6 =
            java.util.regex.Pattern.compile("\\s+");
    private static final java.util.regex.Pattern REDIR_DEV =
            java.util.regex.Pattern.compile(
                    "(?s).*>{1,2}\\s*/dev/"
                            + "(?!null\\b|stdout\\b|stderr\\b).*");
    private static final java.util.regex.Pattern REDIR_SYS =
            java.util.regex.Pattern.compile(
                    "(?s).*>{1,2}\\s*/"
                            + "(system|vendor|proc|sys|boot)/.*");
    private static final java.util.regex.Pattern SEGMENT_SPLIT =
            java.util.regex.Pattern.compile("&&|\\|\\||[;|\\n]");
    private static final java.util.regex.Pattern TOKEN_LEAD =
            java.util.regex.Pattern.compile("^[('\"`]+");
    private static final java.util.regex.Pattern TOKEN_TAIL =
            java.util.regex.Pattern.compile("[)'\"`,]+$");
    private static final java.util.regex.Pattern ENV_ASSIGN =
            java.util.regex.Pattern.compile(
                    "[A-Za-z_][A-Za-z0-9_]*=.*");

    /** Lone `echo -e/-n/-en <one arg>` -> printf %b (Android sh
     *  echo -e is unreliable); anything else passes through. */
    static String rewriteEchoDashE(String cmd) {
        java.util.regex.Matcher m = ECHO_DASH_E.matcher(cmd);
        if (!m.matches()) return cmd;
        boolean newline = !m.group(1).contains("n");
        String arg = m.group(2);
        if (arg == null) return newline ? "printf '\\n'" : "printf ''";
        return "printf '%b" + (newline ? "\\n" : "") + "' " + arg;
    }

    // ---------- terminal ----------

    private String runTerminalCommand(String command, String stdin,
                                      int timeoutSeconds)
            throws Exception {
        if (command == null || command.trim().isEmpty()) {
            return errorJson("missing_arg", "缺少命令");
        }
        String cmd = command.trim();
        JSONObject snap = snapshot();
        String projectDir = snap.optString("projectDir", "");
        List<String> protectedRoots = new ArrayList<>();
        protectedRoots.add(ctx.getFilesDir().getAbsolutePath());
        protectedRoots.add(prefs.projectsDir().getAbsolutePath());
        if (!projectDir.isEmpty()) protectedRoots.add(projectDir);
        String danger = dangerousCommandReason(cmd, protectedRoots);
        if (danger != null) {
            return errorJson("dangerous_command",
                    "危险命令已被拒绝（任何权限等级都不执行）：" + danger);
        }
        int timeout = Math.max(1, Math.min(MAX_COMMAND_TIMEOUT, timeoutSeconds));
        File workDir = new File(workDirPath());
        String denied = gate("run_terminal_command", AiStore.CAT_TERMINAL,
                "AI 想执行终端命令",
                "工具：run_terminal_command\n命令：" + cmd
                        + "\n工作目录：" + workDir.getAbsolutePath()
                        + (stdin == null ? "" : "\n标准输入：" + stdin.length() + " 字符")
                        + "\n超时：" + timeout + " 秒");
        if (denied != null) return denied;

        String shell = prefs.shellPath();
        if (shell == null || !new File(shell).exists()) shell = "/system/bin/sh";
        ProcessBuilder pb = new ProcessBuilder(shell, "-c", rewriteEchoDashE(cmd));
        pb.directory(workDir);
        pb.redirectErrorStream(false);
        applyShellEnv(pb);
        long started = System.currentTimeMillis();
        Process process = pb.start();
        // Feed stdin (if any) on a side thread so a command that
        // never reads cannot block us; closing gives it EOF.
        Thread feeder = new Thread(() -> {
            try (OutputStream out = process.getOutputStream()) {
                if (stdin != null && !stdin.isEmpty()) {
                    out.write(stdin.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
            } catch (Exception ignored) {
            }
        });
        feeder.setDaemon(true);
        feeder.start();
        // stdout/stderr read separately (no pipe deadlock); output
        // stays the merged view, stderr also returned on its own so
        // stub failures (stderr + exit 127) are recognisable.
        StringBuilder captured = new StringBuilder();
        StringBuilder capturedErr = new StringBuilder();
        List<Thread> readers = new ArrayList<>();
        for (boolean isErr : new boolean[]{false, true}) {
            Thread reader = new Thread(() -> {
                try (BufferedReader in = new BufferedReader(
                        new InputStreamReader(isErr
                                ? process.getErrorStream()
                                : process.getInputStream(),
                                StandardCharsets.UTF_8))) {
                    char[] buf = new char[2048];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        synchronized (captured) {
                            if (captured.length()
                                    < MAX_COMMAND_OUTPUT * 4) {
                                captured.append(buf, 0, n);
                            }
                            if (isErr && capturedErr.length()
                                    < MAX_COMMAND_OUTPUT * 4) {
                                capturedErr.append(buf, 0, n);
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            });
            reader.setDaemon(true);
            reader.start();
            readers.add(reader);
        }
        // minSdk 24: poll exitValue instead of Process.waitFor(timeout).
        long deadline = System.currentTimeMillis() + timeout * 1000L;
        boolean finished = false;
        while (System.currentTimeMillis() < deadline) {
            try {
                process.exitValue();
                finished = true;
                break;
            } catch (IllegalThreadStateException stillRunning) {
                Thread.sleep(100);
            }
        }
        boolean timedOut = !finished;
        if (timedOut) {
            process.destroy();
            long killDeadline = System.currentTimeMillis() + 2000;
            while (System.currentTimeMillis() < killDeadline) {
                try {
                    process.exitValue();
                    break;
                } catch (IllegalThreadStateException stillRunning) {
                    Thread.sleep(100);
                }
            }
        }
        for (Thread r : readers) r.join(1500);
        String rawOutput;
        String rawStderr;
        synchronized (captured) {
            rawOutput = captured.toString();
            rawStderr = capturedErr.toString();
        }
        LineTrunc t = truncateOutputLines(rawOutput, MAX_COMMAND_OUTPUT);
        LineTrunc te = truncateOutputLines(rawStderr, MAX_COMMAND_OUTPUT);
        JSONObject o = okJson();
        o.put("executed", true);
        o.put("command", cmd);
        o.put("cwd", workDir.getAbsolutePath());
        o.put("exitCode", timedOut ? -1 : process.exitValue());
        o.put("success", !timedOut && process.exitValue() == 0);
        o.put("timedOut", timedOut);
        o.put("timeoutSeconds", timeout);
        o.put("durationMs", System.currentTimeMillis() - started);
        o.put("output", t.text);
        o.put("stderr", te.text);
        o.put("stderrTruncated", te.truncated);
        o.put("truncated", t.truncated);
        o.put("omittedLines", t.omittedLines);
        o.put("totalLines", t.totalLines);
        o.put("lastOutputLine", lastOutputLine(rawOutput));
        o.put("stdinProvided", stdin != null);
        if (!timedOut && process.exitValue() != 0) {
            o.put("message", "命令以非 0 退出码 " + process.exitValue()
                    + " 结束，stderr 见 stderr 字段"
                    + (rawStderr.trim().isEmpty() ? ""
                            : "：" + lastOutputLine(rawStderr)));
        }
        if (timedOut) {
            o.put("message", "命令超时（" + timeout + " 秒）已终止；最后输出行："
                    + (lastOutputLine(rawOutput).isEmpty()
                            ? "（无输出）" : lastOutputLine(rawOutput)));
        }
        // D8: `which python` / `command -v pip` resolving to the
        // hint stub must not read as "installed".
        String stubNote = ShellStubs.stubNoteFor(cmd);
        if (stubNote != null) {
            o.put("stubNote", stubNote);
            o.put("output", t.text + (t.text.endsWith("\n") || t.text.isEmpty()
                    ? "" : "\n") + stubNote);
        }
        return o.toString();
    }

    /**
     * Hard floor: returns a refusal reason for commands that must
     * never run, whatever the permission level, or null when allowed.
     * Pure string logic (protectedRoots may be null) so it is testable
     * offline.
     */
    static String dangerousCommandReason(String command, List<String> protectedRoots) {
        if (command == null) return null;
        String squashed = WS_RUN_H6.matcher(command).replaceAll("");
        if (squashed.contains(":(){") || squashed.contains(":|:&")) {
            return "fork 炸弹";
        }
        String lower = command.toLowerCase(Locale.US);
        if (REDIR_DEV.matcher(lower).matches()) {
            return "重定向写入设备文件";
        }
        if (REDIR_SYS.matcher(lower).matches()) {
            return "重定向写入系统目录";
        }
        String[] segments = SEGMENT_SPLIT.split(command);
        for (String segment : segments) {
            String reason = dangerousSegment(segment.trim(), protectedRoots);
            if (reason != null) return reason;
        }
        return null;
    }

    private static final String[] SYSTEM_PREFIXES = {
            "/system", "/data", "/vendor", "/proc", "/sys", "/dev", "/etc",
            "/bin", "/sbin", "/usr", "/boot", "/recovery", "/apex",
            "/product", "/odm", "/oem", "/firmware"};

    private static boolean isSystemPath(String target) {
        for (String prefix : SYSTEM_PREFIXES) {
            if (target.equals(prefix) || target.startsWith(prefix + "/")) return true;
        }
        return false;
    }

    private static String dangerousSegment(String segment, List<String> protectedRoots) {
        if (segment.isEmpty()) return null;
        String[] rawTokens = WS_RUN_H6.split(segment);
        List<String> tokens = new ArrayList<>();
        for (String t : rawTokens) {
            String token = TOKEN_TAIL.matcher(
                    TOKEN_LEAD.matcher(t).replaceAll(""))
                    .replaceAll("");
            if (!token.isEmpty()) tokens.add(token);
        }
        int i = 0;
        while (i < tokens.size()) {
            String t = tokens.get(i);
            if (t.equals("sudo") || t.equals("command") || t.equals("exec")
                    || t.equals("nohup") || t.equals("time") || t.equals("busybox")
                    || ENV_ASSIGN.matcher(t).matches()) {
                i++;
            } else {
                break;
            }
        }
        if (i >= tokens.size()) return null;
        String cmd = tokens.get(i);
        int slash = cmd.lastIndexOf('/');
        if (slash >= 0) cmd = cmd.substring(slash + 1);
        cmd = cmd.toLowerCase(Locale.US);
        List<String> args = tokens.subList(i + 1, tokens.size());

        if (cmd.startsWith("mkfs") || cmd.equals("mke2fs") || cmd.equals("wipefs")
                || cmd.equals("blkdiscard") || cmd.equals("fdisk")
                || cmd.equals("sfdisk") || cmd.equals("parted")
                || cmd.equals("sgdisk") || cmd.equals("flash_erase")
                || cmd.equals("fastboot")) {
            return "格式化/刷机类命令 " + cmd;
        }
        if (cmd.equals("reboot") || cmd.equals("poweroff") || cmd.equals("shutdown")
                || cmd.equals("halt")) {
            return "关机/重启类命令 " + cmd;
        }
        if (cmd.equals("init") && (args.contains("0") || args.contains("6"))) {
            return "关机/重启类命令 init";
        }
        if (cmd.equals("adb") && args.contains("reboot")) return "关机/重启类命令 adb reboot";
        if (cmd.equals("svc") && args.contains("power")) return "电源控制命令 svc power";
        if (cmd.equals("setprop")) {
            for (String a : args) {
                if (a.contains("powerctl")) return "电源控制属性 " + a;
            }
        }
        if (cmd.equals("dd")) {
            for (String a : args) {
                String low = a.toLowerCase(Locale.US);
                if (low.startsWith("of=/dev/") && !low.equals("of=/dev/null")) {
                    return "dd 写入块设备 " + a;
                }
                if (low.startsWith("of=") && isSystemPath(low.substring(3))) {
                    return "dd 写入系统路径 " + a;
                }
            }
        }
        if (cmd.equals("kill") && (args.contains("1") || args.contains("-1"))) {
            return "kill init 进程";
        }
        if ((cmd.equals("killall") || cmd.equals("pkill"))
                && (args.contains("system_server") || args.contains("zygote")
                        || args.contains("init"))) {
            return "杀系统进程 " + cmd;
        }
        if (cmd.equals("rm")) {
            boolean recursive = false;
            boolean force = false;
            boolean noMoreFlags = false;
            for (String a : args) {
                if (!noMoreFlags && a.equals("--")) {
                    noMoreFlags = true;
                    continue;
                }
                if (!noMoreFlags && a.startsWith("--")) {
                    if (a.equals("--recursive")) recursive = true;
                    if (a.equals("--force")) force = true;
                    continue;
                }
                if (!noMoreFlags && a.startsWith("-") && a.length() > 1) {
                    if (a.contains("r") || a.contains("R")) recursive = true;
                    if (a.contains("f")) force = true;
                    continue;
                }
                String target = a;
                String reason = dangerousRmTarget(target, recursive, force,
                        protectedRoots);
                if (reason != null) return reason;
            }
            return null;
        }
        if (cmd.equals("chmod") || cmd.equals("chown") || cmd.equals("chgrp")) {
            boolean recursive = false;
            for (String a : args) {
                if (a.equals("-R") || a.equals("--recursive")
                        || (a.startsWith("-") && a.contains("R"))) {
                    recursive = true;
                }
            }
            if (recursive) {
                for (String a : args) {
                    if (a.equals("/") || a.equals("/*") || isSystemPath(a)) {
                        return cmd + " 递归改系统路径 " + a;
                    }
                }
            }
            return null;
        }
        if (cmd.equals("mv") || cmd.equals("cp")) {
            for (String a : args) {
                if (!a.startsWith("-") && isSystemPath(a)) {
                    return cmd + " 目标是系统路径 " + a;
                }
            }
            return null;
        }
        if (cmd.equals("shred")) {
            for (String a : args) {
                if (a.startsWith("/dev/")) return "shred 设备文件 " + a;
            }
        }
        return null;
    }

    private static String dangerousRmTarget(String target, boolean recursive,
                                            boolean force,
                                            List<String> protectedRoots) {
        String t = target;
        if (t.length() > 1 && t.endsWith("/")) t = t.substring(0, t.length() - 1);
        if (isSystemPath(t)) return "删除系统路径 " + target;
        if (!recursive) return null;
        switch (t) {
            case "/":
            case "/*":
            case "~":
            case "$HOME":
            case "${HOME}":
            case ".":
            case "..":
            case "*":
            case "./*":
            case "../*":
                return "递归删除 " + target;
            default:
                break;
        }
        if (t.startsWith("~/") || t.startsWith("$HOME/")
                || t.startsWith("${HOME}/")) {
            return "递归删除主目录内容 " + target;
        }
        if (t.startsWith("../")) return "递归删除上级目录 " + target;
        if (force && t.startsWith("/")) {
            String[] parts = t.split("/");
            int depth = 0;
            for (String part : parts) if (!part.isEmpty()) depth++;
            if (depth <= 1) return "递归强删根目录下 " + target;
            if ((t.startsWith("/storage") || t.startsWith("/sdcard")) && depth <= 3) {
                return "递归强删存储根目录 " + target;
            }
        }
        if (protectedRoots != null && t.startsWith("/")) {
            for (String root : protectedRoots) {
                if (root == null || root.isEmpty()) continue;
                if (t.equals(root) || root.startsWith(t + "/")) {
                    return "递归删除 App/项目目录 " + target;
                }
            }
        }
        return null;
    }

    // ---------- pip ----------

    private static boolean validPackageName(String name) {
        return name != null
                && name.matches("[A-Za-z0-9][A-Za-z0-9._-]*(\\[[A-Za-z0-9,._-]+\\])?");
    }

    private String pipInstall(String name, String version) throws Exception {
        String pkg = name == null ? "" : name.trim();
        if (!validPackageName(pkg)) {
            return errorJson("bad_package", "包名不合法：" + name);
        }
        String ver = version == null ? "" : version.trim();
        if (!ver.isEmpty() && !ver.matches("[A-Za-z0-9.!+_-]+")) {
            return errorJson("bad_version", "版本号不合法：" + version);
        }
        PipCore pip = new PipCore(ctx);
        String denied = gate("pip_install", AiStore.CAT_PIP, "AI 想安装 pip 包",
                "工具：pip_install\n安装：" + pkg
                        + (ver.isEmpty() ? "（最新纯 Python 版）" : "==" + ver)
                        + "\n来源：" + pip.sourceName() + "（" + pip.sourceUrl() + "）");
        if (denied != null) return denied;
        List<String> notes = new ArrayList<>();
        try {
            notes.addAll(pip.install(pkg, ver.isEmpty() ? null : ver, notes::add));
        } catch (Exception e) {
            String alt = PipCore.nativeAlternative(pkg);
            return errorJson("pip_failed", "安装 " + pkg + " 失败："
                    + PipCore.friendlyError(e)
                    + (alt.isEmpty()
                            || PipCore.friendlyError(e).contains("替代：")
                            ? "" : "。" + alt));
        }
        JSONObject o = okJson();
        o.put("installed", true);
        o.put("package", pkg);
        if (!ver.isEmpty()) o.put("version", ver);
        o.put("source", pip.sourceName());
        JSONArray arr = new JSONArray();
        for (String note : notes) arr.put(note);
        o.put("notes", arr);
        StringBuilder log = new StringBuilder();
        for (String note : notes) log.append(note).append("\n");
        o.put("log", log.toString().trim());
        JSONObject verify = ExtraRunTools.verifyImportAfterInstall(ctx, pkg);
        o.put("importVerify", verify);
        if (!verify.optBoolean("importable", false)) {
            o.put("warning", "安装完成但导入校验未通过，见 importVerify");
        }
        return o.toString();
    }

    private String pipUninstall(String name) throws Exception {
        String pkg = name == null ? "" : name.trim();
        if (!validPackageName(pkg)) {
            return errorJson("bad_package", "包名不合法：" + name);
        }
        if (PipCore.BUILTIN.contains(PipCore.normalize(pkg))) {
            return errorJson("builtin_package", pkg + " 是预装包，不能卸载");
        }
        String denied = gate("pip_uninstall", AiStore.CAT_PIP, "AI 想卸载 pip 包",
                "工具：pip_uninstall\n卸载：" + pkg + "\n会删除它在 site-packages 里的文件。");
        if (denied != null) return denied;
        boolean removed = new PipCore(ctx).uninstall(pkg);
        if (!removed) {
            return errorJson("not_installed", pkg + " 没有通过 pip 安装，无需卸载");
        }
        JSONObject o = okJson();
        o.put("uninstalled", true);
        o.put("package", pkg);
        return o.toString();
    }

    // ---------- settings ----------

    private String getSettings() throws Exception {
        JSONObject settings = new JSONObject();
        settings.put("theme_mode", prefs.themeMode());
        settings.put("editor_theme", prefs.editorThemeMode());
        settings.put("font_family", prefs.codeFont());
        settings.put("font_size", prefs.fontSize());
        settings.put("terminal_font_size", prefs.termFontSize());
        settings.put("tab_width", prefs.tabWidth());
        settings.put("line_numbers", prefs.lineNumbers());
        settings.put("completion", prefs.completion());
        settings.put("pip_source", prefs.pipSource());
        settings.put("pip_source_name", new PipCore(ctx).sourceName());
        settings.put("interpreter_name", prefs.interpreterName());
        settings.put("max_line_length", prefs.maxLineLength());
        settings.put("omp_threads", prefs.ompThreads());
        JSONObject analysis = new JSONObject();
        analysis.put("fatal", prefs.analysis(Analyzer.FATAL));
        analysis.put("error", prefs.analysis(Analyzer.ERROR));
        analysis.put("warning", prefs.analysis(Analyzer.WARNING));
        analysis.put("convention", prefs.analysis(Analyzer.CONVENTION));
        analysis.put("refactor", prefs.analysis(Analyzer.REFACTOR));
        settings.put("analysis", analysis);

        JSONArray writable = new JSONArray();
        writable.put(settingSpec("theme_mode", "string", "system/light/dark（跟随系统/浅色/深色）"));
        writable.put(settingSpec("editor_theme", "string", "dark/light（深色/浅色）"));
        writable.put(settingSpec("font_family", "string", "monospace/sans/serif"));
        writable.put(settingSpec("font_size", "number", "12-22"));
        writable.put(settingSpec("terminal_font_size", "number", "11-20"));
        writable.put(settingSpec("tab_width", "integer", "2-8"));
        writable.put(settingSpec("line_numbers", "boolean", "true/false"));
        writable.put(settingSpec("completion", "boolean", "true/false"));
        writable.put(settingSpec("pip_source", "string", "tsinghua/aliyun/douban/ustc/huawei/tencent/official（清华源/阿里云/豆瓣/中科大/华为云/腾讯云/官方源）"));
        writable.put(settingSpec("interpreter_name", "string", "1-40 字符，非空"));
        writable.put(settingSpec("max_line_length", "integer", "60-160"));
        writable.put(settingSpec("omp_threads", "integer", "0-8，0 为自动"));
        writable.put(settingSpec("analysis_fatal", "boolean", "true/false"));
        writable.put(settingSpec("analysis_error", "boolean", "true/false"));
        writable.put(settingSpec("analysis_warning", "boolean", "true/false"));
        writable.put(settingSpec("analysis_convention", "boolean", "true/false"));
        writable.put(settingSpec("analysis_refactor", "boolean", "true/false"));

        JSONObject o = okJson();
        o.put("settings", settings);
        o.put("writable_keys", writable);
        o.put("tool_permission", store.toolPermissionSummary());
        return o.toString();
    }

    private static JSONObject settingSpec(String key, String type, String range)
            throws Exception {
        JSONObject spec = new JSONObject();
        spec.put("key", key);
        spec.put("type", type);
        spec.put("values", range);
        return spec;
    }

    private static Boolean asBool(Object raw) {
        if (raw instanceof Boolean) return (Boolean) raw;
        if (raw instanceof Number) return ((Number) raw).doubleValue() != 0;
        if (raw instanceof String) {
            String v = ((String) raw).trim().toLowerCase(Locale.US);
            if (v.equals("true") || v.equals("1") || v.equals("开") || v.equals("是")) {
                return Boolean.TRUE;
            }
            if (v.equals("false") || v.equals("0") || v.equals("关") || v.equals("否")) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    private static Double asNumber(Object raw) {
        if (raw instanceof Number) return ((Number) raw).doubleValue();
        if (raw instanceof String) {
            try {
                return Double.parseDouble(((String) raw).trim());
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }

    private static String asText(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    /**
     * Whitelist validation + normalization for set_setting. Returns
     * the normalized value (String/Boolean/Double/Integer), or null
     * when the key is not writable or the value is out of range.
     * Pure logic, testable offline.
     */
    static Object normalizeSettingValue(String key, Object raw) {
        if (key == null) return null;
        switch (key.trim()) {
            case "theme_mode": {
                String v = asText(raw).toLowerCase(Locale.US);
                if (v.equals("system") || v.equals("跟随系统")) return "system";
                if (v.equals("light") || v.equals("浅色")) return "light";
                if (v.equals("dark") || v.equals("深色")) return "dark";
                return null;
            }
            case "editor_theme": {
                String v = asText(raw).toLowerCase(Locale.US);
                if (v.equals("dark") || v.equals("深色")) return "dark";
                if (v.equals("light") || v.equals("浅色")) return "light";
                if (v.equals("follow") || v.equals("跟随")) return "follow";
                return null;
            }
            case "font_family": {
                String v = asText(raw).toLowerCase(Locale.US);
                if (v.equals("monospace") || v.equals("sans") || v.equals("serif")) {
                    return v;
                }
                return null;
            }
            case "font_size": {
                Double v = asNumber(raw);
                return v != null && v >= 12 && v <= 22 ? v : null;
            }
            case "terminal_font_size": {
                Double v = asNumber(raw);
                return v != null && v >= 11 && v <= 20 ? v : null;
            }
            case "tab_width": {
                Double v = asNumber(raw);
                return v != null && v == Math.floor(v) && v >= 2 && v <= 8
                        ? (Object) Integer.valueOf(v.intValue()) : null;
            }
            case "line_numbers":
            case "completion":
            case "analysis_fatal":
            case "analysis_error":
            case "analysis_warning":
            case "analysis_convention":
            case "analysis_refactor":
                return asBool(raw);
            case "pip_source":
                return PipCore.resolveSourceId(asText(raw));
            case "interpreter_name": {
                String v = asText(raw);
                return !v.isEmpty() && v.length() <= 40 ? v : null;
            }
            case "max_line_length": {
                Double v = asNumber(raw);
                return v != null && v == Math.floor(v) && v >= 60 && v <= 160
                        ? (Object) Integer.valueOf(v.intValue()) : null;
            }
            case "omp_threads": {
                Double v = asNumber(raw);
                return v != null && v == Math.floor(v) && v >= 0 && v <= 8
                        ? (Object) Integer.valueOf(v.intValue()) : null;
            }
            default:
                return null;
        }
    }

    static boolean isWritableSetting(String key) {
        if (key == null) return false;
        switch (key.trim()) {
            case "theme_mode":
            case "editor_theme":
            case "font_family":
            case "font_size":
            case "terminal_font_size":
            case "tab_width":
            case "line_numbers":
            case "completion":
            case "pip_source":
            case "interpreter_name":
            case "max_line_length":
            case "omp_threads":
            case "analysis_fatal":
            case "analysis_error":
            case "analysis_warning":
            case "analysis_convention":
            case "analysis_refactor":
                return true;
            default:
                return false;
        }
    }

    private Object currentSettingValue(String key) {
        switch (key) {
            case "theme_mode": return prefs.themeMode();
            case "editor_theme": return prefs.editorThemeMode();
            case "font_family": return prefs.fontFamily();
            case "font_size": return prefs.fontSize();
            case "terminal_font_size": return prefs.termFontSize();
            case "tab_width": return prefs.tabWidth();
            case "line_numbers": return prefs.lineNumbers();
            case "completion": return prefs.completion();
            case "pip_source": return prefs.pipSource();
            case "interpreter_name": return prefs.interpreterName();
            case "max_line_length": return prefs.maxLineLength();
            case "omp_threads": return prefs.ompThreads();
            case "analysis_fatal": return prefs.analysis(Analyzer.FATAL);
            case "analysis_error": return prefs.analysis(Analyzer.ERROR);
            case "analysis_warning": return prefs.analysis(Analyzer.WARNING);
            case "analysis_convention": return prefs.analysis(Analyzer.CONVENTION);
            case "analysis_refactor": return prefs.analysis(Analyzer.REFACTOR);
            default: return null;
        }
    }

    private void applySetting(String key, Object value) {
        switch (key) {
            case "theme_mode":
                prefs.setThemeMode((String) value);
                break;
            case "editor_theme":
                prefs.setEditorThemeMode((String) value);
                break;
            case "font_family":
                prefs.setCodeFont((String) value);
                break;
            case "font_size":
                prefs.setFontSize(((Number) value).floatValue());
                break;
            case "terminal_font_size":
                prefs.setTermFontSize(((Number) value).floatValue());
                break;
            case "tab_width":
                prefs.setTabWidth(((Number) value).intValue());
                break;
            case "line_numbers":
                prefs.setLineNumbers((Boolean) value);
                break;
            case "completion":
                prefs.setCompletion((Boolean) value);
                break;
            case "pip_source":
                prefs.setPipSource((String) value);
                break;
            case "interpreter_name":
                prefs.setInterpreterName((String) value);
                break;
            case "max_line_length":
                prefs.setMaxLineLength(((Number) value).intValue());
                break;
            case "omp_threads":
                prefs.setOmpThreads(((Number) value).intValue());
                break;
            case "analysis_fatal":
                prefs.setAnalysis(Analyzer.FATAL, (Boolean) value);
                break;
            case "analysis_error":
                prefs.setAnalysis(Analyzer.ERROR, (Boolean) value);
                break;
            case "analysis_warning":
                prefs.setAnalysis(Analyzer.WARNING, (Boolean) value);
                break;
            case "analysis_convention":
                prefs.setAnalysis(Analyzer.CONVENTION, (Boolean) value);
                break;
            case "analysis_refactor":
                prefs.setAnalysis(Analyzer.REFACTOR, (Boolean) value);
                break;
            default:
                break;
        }
    }

    private String setSetting(String key, Object rawValue) throws Exception {
        String k = key == null ? "" : key.trim();
        if (!isWritableSetting(k)) {
            return errorJson("not_writable",
                    "设置 " + k + " 不在白名单里，不能改；可改的键见 get_settings");
        }
        Object value = normalizeSettingValue(k, rawValue);
        if (value == null) {
            return errorJson("bad_value",
                    "值 " + String.valueOf(rawValue) + " 对 " + k
                            + " 不合法或超出值域，见 get_settings 的 writable_keys");
        }
        Object old = currentSettingValue(k);
        String denied = gate("set_setting", AiStore.CAT_SETTINGS, "AI 想修改设置",
                "工具：set_setting\n设置：" + k + "\n" + String.valueOf(old)
                        + " → " + String.valueOf(value));
        if (denied != null) return denied;
        applySetting(k, value);
        JSONObject o = okJson();
        o.put("key", k);
        o.put("oldValue", old == null ? JSONObject.NULL : old);
        o.put("newValue", value);
        o.put("note", "已保存；主题类设置在进入/返回页面时生效");
        return o.toString();
    }

    // ---------- app actions ----------

    /** Page key for an activity class; same mapping as
     *  LayoutTools.PAGES so open_page/navigate_page agree. */
    private static String pageKeyForClass(Class<?> cls) {
        if (cls == MainActivity.class) return "editor";
        if (cls == TerminalActivity.class) return "terminal";
        if (cls == ConsoleActivity.class) return "repl";
        if (cls == PipActivity.class) return "pip";
        if (cls == SettingsActivity.class) return "settings";
        if (cls == ProjectsActivity.class) return "directory";
        if (cls == DirectoryActivity.class) return "directory";
        if (cls == SymbolBarActivity.class) return "symbol_bar";
        if (cls == ExamplesActivity.class) return "examples";
        if (cls == SnippetsActivity.class) return "snippets";
        if (cls == AiActivity.class) return "ai";
        if (cls == AiSettingsActivity.class) return "ai_settings";
        if (cls == AboutActivity.class) return "about";
        if (cls == LearnActivity.class) return "learn";
        if (cls == OutlineActivity.class) return "outline";
        if (cls == ImportAnalysisActivity.class) return "import_analysis";
        if (cls == HtmlPreviewActivity.class) return "html_preview";
        return null;
    }

    private String openPage(String page) throws Exception {
        String target = page == null ? "" : page.trim().toLowerCase(Locale.US);
        Class<?> activity;
        String label;
        Intent intent;
        switch (target) {
            case "editor":
                activity = MainActivity.class;
                label = "编辑器";
                intent = new Intent(ctx, activity);
                break;
            case "terminal":
                activity = TerminalActivity.class;
                label = "终端";
                intent = new Intent(ctx, activity);
                break;
            case "repl":
                activity = ConsoleActivity.class;
                label = "解释器";
                intent = new Intent(ctx, activity);
                intent.putExtra("mode", "repl");
                intent.putExtra("workDir", workDirPath());
                break;
            case "pip":
                activity = PipActivity.class;
                label = "Pip 装包";
                intent = new Intent(ctx, activity);
                break;
            case "settings":
                activity = SettingsActivity.class;
                label = "设置";
                intent = new Intent(ctx, activity);
                break;
            case "projects":
            case "directory":
                // Project page was deleted: opening a folder is
                // the project. Go straight to file management
                // (ProjectsActivity only forwards there and the
                // resume poll then never confirmed).
                activity = DirectoryActivity.class;
                label = "文件管理";
                intent = new Intent(ctx, activity);
                break;
            case "symbol_bar":
                activity = SymbolBarActivity.class;
                label = "底栏快捷键";
                intent = new Intent(ctx, activity);
                break;
            case "examples":
                activity = ExamplesActivity.class;
                label = "示例";
                intent = new Intent(ctx, activity);
                break;
            case "snippets":
                activity = SnippetsActivity.class;
                label = "代码库";
                intent = new Intent(ctx, activity);
                break;
            case "ai":
                activity = AiActivity.class;
                label = "AI 聊天";
                intent = new Intent(ctx, activity);
                break;
            case "ai_settings":
                activity = AiSettingsActivity.class;
                label = "AI 设置";
                intent = new Intent(ctx, activity);
                break;
            case "about":
                activity = AboutActivity.class;
                label = "关于";
                intent = new Intent(ctx, activity);
                break;
            case "learn":
                activity = LearnActivity.class;
                label = "学习";
                intent = new Intent(ctx, activity);
                break;
            case "outline":
            case "import_analysis": {
                // Both pages need the current code on disk, same
                // hand-off MainActivity uses; snapshot code is the
                // editor's latest (incl. unsaved) text.
                JSONObject snap = snapshot();
                String code = snap.optString("code", "");
                boolean outline = "outline".equals(target);
                File f = new File(ctx.getFilesDir(), outline
                        ? "outline-code.txt" : "import-analysis.txt");
                Io.write(f, code);
                activity = outline ? OutlineActivity.class
                        : ImportAnalysisActivity.class;
                label = outline ? "代码大纲" : "导入分析";
                intent = new Intent(ctx, activity);
                intent.putExtra("codePath", f.getAbsolutePath());
                intent.putExtra("name",
                        snap.optString("currentFile", "main.py"));
                if (!outline) {
                    String cp = snap.optString("currentPath", "");
                    String parent = cp.isEmpty() ? ""
                            : new File(cp).getParent();
                    intent.putExtra("projectDir",
                            parent == null ? "" : parent);
                }
                break;
            }
            default:
                return errorJson("bad_page",
                        "未知页面 " + page + "；可选 editor/terminal/repl/pip/settings/"
                                + "projects/directory/symbol_bar/examples/snippets/ai/ai_settings/about/learn/outline/import_analysis");
        }
        String denied = gate("open_page", AiStore.CAT_APP, "AI 想打开页面",
                "工具：open_page\n打开页面：" + label + "（" + target + "）");
        if (denied != null) return denied;
        // Start from the foreground page when there is one: an
        // unconditional NEW_TASK from the app context can land the
        // target in a different task than the chat, and then the
        // chat's auto-return reorders a task nobody is looking at
        // (multi-page self-check ended stranded on the last page).
        android.app.Activity current = YuPyApp.currentActivity();
        String fromPage = current == null ? null
                : pageKeyForClass(current.getClass());
        Context base = current != null && !current.isFinishing()
                && !current.isDestroyed() ? current : ctx;
        if (base == ctx) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        // REORDER_TO_FRONT for every target (not CLEAR_TOP):
        // CLEAR_TOP would destroy AiActivity above the target and
        // cancel the running generation. Reordering keeps the chat
        // alive underneath, reuses an existing page instance
        // instead of stacking duplicates, and lets AiActivity
        // reorder itself back to front when the turn ends.
        intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        // Multi-page AI jumps exit the previously visited page
        // first instead of stacking every page; the chat and
        // editor home are never exited.
        String exitedPage = YuPyApp.exitPreviousAiPage(activity);
        base.startActivity(intent);
        boolean confirmed = false;
        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline) {
            android.app.Activity now = YuPyApp.currentActivity();
            if (now != null && now.getClass() == activity
                    && !now.isFinishing() && !now.isDestroyed()) {
                confirmed = true;
                break;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        YuPyApp.noteAiVisitedPage(activity);
        JSONObject o = okJson();
        o.put("resumedConfirmed", confirmed);
        o.put("opened", target);
        o.put("label", label);
        o.put("exitedPreviousPage", exitedPage == null
                ? JSONObject.NULL : exitedPage);
        android.app.Activity nowPage = YuPyApp.currentActivity();
        String currentPage = nowPage == null ? null
                : pageKeyForClass(nowPage.getClass());
        o.put("currentPage", currentPage == null
                ? JSONObject.NULL : currentPage);
        o.put("fromPage", fromPage == null
                ? JSONObject.NULL : fromPage);
        o.put("note", "已跳到该页面，聊天生成不中断；跳多页时先退出上一个页面再跳，不叠栈；"
                + "本轮执行完会自动退回 AI 对话页，无需手动返回");
        return o.toString();
    }

    /** Unified cwd for every run/terminal tool: the current
     *  project dir, else 默认项目 (created if needed), else the
     *  projects root. Never the file's parent or the temp dir. */
    private String workDirPath() {
        String projectDir = snapshot().optString("projectDir", "");
        if (!projectDir.isEmpty() && new File(projectDir).isDirectory()) {
            return projectDir;
        }
        File def = new File(prefs.projectsDir(), "默认项目");
        if (!def.exists()) def.mkdirs();
        return def.isDirectory() ? def.getAbsolutePath()
                : prefs.projectsDir().getAbsolutePath();
    }

    /**
     * Parsed argv/env/cwd run parameters (A3), shared by the run
     * tools here, ExtraRunTools (run_and_locate/run_python_image)
     * and ExtraDevTools (run_tests). env values are secrets until
     * proven otherwise: they travel only into the runner bundle /
     * helper config, never into confirm dialogs, results or the
     * audit log (names only there).
     */
    static final class RunConfig {
        List<String> argv;
        JSONObject env;
        String cwd = "";
        String error;

        JSONArray argvJson() throws Exception {
            JSONArray a = new JSONArray();
            if (argv != null) for (String v : argv) a.put(v);
            return a;
        }

        JSONArray envKeysJson() throws Exception {
            JSONArray a = new JSONArray();
            if (env != null) {
                java.util.Iterator<String> keys = env.keys();
                while (keys.hasNext()) a.put(keys.next());
            }
            return a;
        }

        /** Confirm-dialog suffix: argv + env names + cwd, no values. */
        String confirmSuffix() {
            StringBuilder sb = new StringBuilder();
            try {
                if (argv != null && !argv.isEmpty()) {
                    sb.append("\n参数 argv：").append(argvJson());
                }
                if (env != null && env.length() > 0) {
                    sb.append("\n环境变量：").append(envKeysJson())
                            .append("（值不显示）");
                }
                if (!cwd.isEmpty()) {
                    sb.append("\n工作目录 cwd：").append(cwd);
                }
            } catch (Exception ignored) {
            }
            return sb.toString();
        }
    }

    static RunConfig parseRunConfig(JSONObject args) {
        RunConfig cfg = new RunConfig();
        try {
            Object rawArgv = args.opt("argv");
            if (rawArgv != null && rawArgv != JSONObject.NULL) {
                if (!(rawArgv instanceof JSONArray)) {
                    cfg.error = errorJson("bad_argv",
                            "argv 必须是字符串数组，如 [\"--verbose\",\"data.txt\"]");
                    return cfg;
                }
                JSONArray arr = (JSONArray) rawArgv;
                if (arr.length() > 64) {
                    cfg.error = errorJson("bad_argv", "argv 最多 64 项");
                    return cfg;
                }
                cfg.argv = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    Object v = arr.opt(i);
                    if (v == null || v == JSONObject.NULL
                            || v instanceof JSONObject
                            || v instanceof JSONArray) {
                        cfg.error = errorJson("bad_argv",
                                "argv[" + i + "] 必须是字符串");
                        return cfg;
                    }
                    String text = String.valueOf(v);
                    if (text.length() > 4096) {
                        cfg.error = errorJson("bad_argv",
                                "argv[" + i + "] 超过 4096 字符");
                        return cfg;
                    }
                    cfg.argv.add(text);
                }
            }
            Object rawEnv = args.opt("env");
            if (rawEnv != null && rawEnv != JSONObject.NULL) {
                if (!(rawEnv instanceof JSONObject)) {
                    cfg.error = errorJson("bad_env",
                            "env 必须是对象，如 {\"DEBUG\":\"1\"}");
                    return cfg;
                }
                JSONObject envObj = (JSONObject) rawEnv;
                if (envObj.length() > 64) {
                    cfg.error = errorJson("bad_env", "env 最多 64 项");
                    return cfg;
                }
                cfg.env = new JSONObject();
                java.util.Iterator<String> keys = envObj.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    if (!key.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                        cfg.error = errorJson("bad_env",
                                "环境变量名不合法：" + key);
                        return cfg;
                    }
                    Object v = envObj.opt(key);
                    if (v == null || v == JSONObject.NULL
                            || v instanceof JSONObject
                            || v instanceof JSONArray) {
                        cfg.error = errorJson("bad_env",
                                "env." + key + " 必须是字符串");
                        return cfg;
                    }
                    String text = String.valueOf(v);
                    if (text.length() > 8192) {
                        cfg.error = errorJson("bad_env",
                                "env." + key + " 超过 8192 字符");
                        return cfg;
                    }
                    cfg.env.put(key, text);
                }
            }
            cfg.cwd = args.optString("cwd", "").trim();
        } catch (Exception e) {
            cfg.error = errorJson("bad_run_config",
                    "argv/env/cwd 解析失败：" + e.getMessage());
        }
        return cfg;
    }

    /**
     * Resolve a run cwd: empty = defaultWork; relative resolves
     * against defaultWork; must exist and stay inside the allowed
     * roots (project/files/current-file folder). Null = reject.
     */
    static File resolveRunCwd(Context ctx, String cwd, File defaultWork) {
        if (cwd == null || cwd.trim().isEmpty()) return defaultWork;
        String p = cwd.trim();
        if (p.startsWith("file://")) {
            String decoded = Uri.parse(p).getPath();
            if (decoded != null && !decoded.isEmpty()) p = decoded;
        }
        File dir = new File(p);
        if (!dir.isAbsolute()) dir = new File(defaultWork, p);
        if (!dir.isDirectory()) return null;
        JSONObject snap = snapshotCached(ctx);
        if (!ExtraRunTools.isAllowedPath(ctx, snap, dir)) return null;
        return dir;
    }

    private String runCurrentFile(String stdin, int timeoutSeconds,
                                  JSONObject args)
            throws Exception {
        JSONObject snap = snapshot();
        String currentFile = snap.optString("currentFile", "");
        String currentPath = snap.optString("currentPath", "");
        String code = snap.optString("code", "");
        boolean codeTruncated = snap.optBoolean("codeTruncated", false);
        if (currentFile.isEmpty() && currentPath.isEmpty() && code.isEmpty()) {
            return errorJson("no_open_file",
                    "当前没有打开的文件，无法运行；先让用户在编辑器打开一个文件");
        }
        String display = currentFile.isEmpty()
                ? new File(currentPath).getName() : currentFile;
        RunConfig runCfg = parseRunConfig(args);
        if (runCfg.error != null) return runCfg.error;
        String denied = gate("run_current_file", AiStore.CAT_TERMINAL,
                "AI 想运行当前文件",
                "工具：run_current_file\n运行文件：" + display
                        + runCfg.confirmSuffix()
                        + "\n后台无界面执行，输出直接回对话，不打开控制台。");
        if (denied != null) return denied;

        File runFile = null;
        // Unified cwd: project dir (or 默认项目), whatever file runs.
        String workDir = workDirPath();
        String note = "";
        boolean pathIsSnapshot = snap.optBoolean("currentPathIsSnapshot", false);
        File current = currentPath.isEmpty() ? null : new File(currentPath);
        if (current != null && current.isFile() && !pathIsSnapshot) {
            String saved = null;
            try {
                saved = Io.read(current, 8L * 1024 * 1024) /*vc389*/;
            } catch (Exception ignored) {
            }
            if (!code.isEmpty() && !codeTruncated && saved != null
                    && !code.equals(saved)) {
                // Unsaved editor edits: run the snapshot code from a
                // scratch copy instead of silently running stale code
                // or silently saving over the user's file.
                runFile = new File(tempRunDir(),
                        Io.sanitizeName(display, "main.py"));
                Io.write(runFile, code.endsWith("\n") ? code : code + "\n");
                note = "编辑器有未保存修改，运行的是快照代码的临时副本，原文件未保存";
            } else {
                runFile = current;
                if (codeTruncated) note = "快照代码过长，运行的是已保存的文件内容";
            }
        } else if (!code.isEmpty() && !codeTruncated) {
            runFile = new File(tempRunDir(),
                    Io.sanitizeName(display, "main.py"));
            Io.write(runFile, code.endsWith("\n") ? code : code + "\n");
            note = "当前文件未保存/无本地原路径，运行的是快照代码的临时副本";
        } else if (current != null && current.isFile()) {
            // Snapshot copy on disk but code unavailable/truncated.
            runFile = current;
            note = "运行的是当前文件的临时快照副本";
        }
        if (runFile == null) {
            return errorJson("unsupported",
                    "当前文件没有可运行的本地路径且快照代码不可用，无法真运行");
        }
        File cwdDir = resolveRunCwd(ctx, runCfg.cwd, new File(workDir));
        if (cwdDir == null) {
            return errorJson("bad_cwd",
                    "cwd 不存在或不在项目内：" + runCfg.cwd);
        }
        JSONObject o = runHeadless(runFile, cwdDir, stdin,
                timeoutSeconds, runCfg);
        putSnapshotFields(o, !note.isEmpty()
                && note.contains("临时副本"));
        o.put("file", display);
        o.put("path", runFile.getAbsolutePath());
        if (!note.isEmpty()) {
            String existing = o.optString("note", "");
            o.put("note", existing.isEmpty() ? note : note + " " + existing);
        }
        return o.toString();
    }

    // ---------- headless Python execution ----------
    // Single-shot, no UI: binds the :run RunnerService process, feeds
    // preset stdin lines to input() in order (EOF after), collects
    // stdout/stderr, kills the process on timeout. The result JSON
    // (output + exitCode) goes straight back to the model.

    private String runPythonCode(String code, String stdin, int timeoutSeconds,
                                 JSONObject args)
            throws Exception {
        return runPythonCodeInternal(code, stdin, timeoutSeconds,
                args, false);
    }

    private String runPythonCodeInternal(String code, String stdin,
            int timeoutSeconds, JSONObject args, boolean alreadyGated)
            throws Exception {
        if (code == null || code.trim().isEmpty()) {
            return errorJson("missing_arg", "缺少要执行的代码");
        }
        if (code.length() > MAX_WRITE_CHARS) {
            return errorJson("too_large", "代码超过 " + MAX_WRITE_CHARS + " 字符上限");
        }
        String preview = code.trim();
        if (preview.length() > 300) preview = preview.substring(0, 300) + "…";
        RunConfig runCfg = parseRunConfig(args);
        if (runCfg.error != null) return runCfg.error;
        if (!alreadyGated) {
            String denied = gate("run_python_code",
                    AiStore.CAT_TERMINAL, "AI 想执行 Python 代码",
                    "工具：run_python_code\n后台无界面单次执行，输出回对话。"
                            + runCfg.confirmSuffix()
                            + "\n\n" + preview);
            if (denied != null) return denied;
        }
        File dir = tempRunDir();
        File tmp = new File(dir, "ai_run_" + System.currentTimeMillis() + ".py");
        Io.write(tmp, code.endsWith("\n") ? code : code + "\n");
        String workDir = workDirPath();
        File work = workDir.isEmpty() ? dir : new File(workDir);
        File cwdDir = resolveRunCwd(ctx, runCfg.cwd, work);
        if (cwdDir == null) {
            tmp.delete();
            return errorJson("bad_cwd",
                    "cwd 不存在或不在项目内：" + runCfg.cwd);
        }
        try {
            JSONObject o = runHeadless(tmp, cwdDir, stdin, timeoutSeconds,
                    runCfg);
            putSnapshotFields(o, true);
            o.put("note", "运行的是运行快照（临时副本），代码未保存为文件");
            o.put("codeChars", code.length());
            return o.toString();
        } finally {
            tmp.delete();
        }
    }

    private String runPythonFile(String name, String stdin, int timeoutSeconds,
                                 JSONObject args)
            throws Exception {
        if (name == null || name.trim().isEmpty()) {
            return errorJson("missing_arg", "缺少文件名");
        }
        JSONObject snap = snapshot();
        String projectDir = snap.optString("projectDir", "");
        File target = new File(name.trim());
        if (!target.isAbsolute()) {
            if (projectDir.isEmpty()) {
                return errorJson("no_project",
                        "当前没有本地项目目录，无法定位文件 " + name);
            }
            target = new File(projectDir, name.trim());
        }
        if (!isAllowedPath(snap, target)) {
            return errorJson("outside_project", "不允许运行项目外文件 " + name);
        }
        if (!target.isFile()) {
            return errorJson("not_found", "文件不存在：" + name);
        }
        RunConfig runCfg = parseRunConfig(args);
        if (runCfg.error != null) return runCfg.error;
        String denied = gate("run_python_file", AiStore.CAT_TERMINAL,
                "AI 想执行 Python 文件",
                "工具：run_python_file\n运行文件：" + target.getName()
                        + runCfg.confirmSuffix()
                        + "\n后台无界面执行，输出回对话，不打开控制台。");
        if (denied != null) return denied;
        File cwdDir = resolveRunCwd(ctx, runCfg.cwd,
                new File(workDirPath()));
        if (cwdDir == null) {
            return errorJson("bad_cwd",
                    "cwd 不存在或不在项目内：" + runCfg.cwd);
        }
        JSONObject o = runHeadless(target, cwdDir,
                stdin, timeoutSeconds, runCfg);
        o.put("file", target.getName());
        o.put("path", target.getAbsolutePath());
        return o.toString();
    }

    private JSONObject runHeadless(File runFile, File workDir, String stdin,
                                   int timeoutSeconds, RunConfig runCfg)
            throws Exception {
        JSONObject o = runHeadlessOnce(runFile, workDir, stdin,
                timeoutSeconds, runCfg);
        boolean died = "runner_unavailable".equals(o.optString("error", ""))
                || (o.optInt("exitCode", 0) == -1
                        && !o.optBoolean("timedOut", false));
        if (died) {
            // Runner process died / never came up: restart it once
            // and retry, instead of handing back a bare -1.
            Thread.sleep(800);
            JSONObject retry = runHeadlessOnce(runFile, workDir, stdin,
                    timeoutSeconds, runCfg);
            retry.put("retriedAfterRunnerDeath", true);
            retry.put("firstAttemptExitCode", o.optInt("exitCode", -1));
            return retry;
        }
        return o;
    }

    private JSONObject runHeadlessOnce(File runFile, File workDir,
                                       String stdin,
                                       int timeoutSeconds, RunConfig runCfg)
            throws Exception {
        int timeout = Math.max(1, Math.min(MAX_COMMAND_TIMEOUT,
                timeoutSeconds <= 0 ? DEFAULT_COMMAND_TIMEOUT : timeoutSeconds));
        final StringBuilder captured = new StringBuilder();
        final boolean[] inputEof = {false};
        final boolean[] captureTruncated = {false};
        final java.util.ArrayDeque<String> stdinLines =
                new java.util.ArrayDeque<>();
        if (stdin != null && !stdin.isEmpty()) {
            for (String line : stdin.split("\n", -1)) stdinLines.add(line);
        }
        final java.util.concurrent.CountDownLatch connected =
                new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch exited =
                new java.util.concurrent.CountDownLatch(1);
        final int[] exitCode = {-1};
        final android.os.Messenger[] service = new android.os.Messenger[1];

        android.os.Handler handler = new android.os.Handler(
                android.os.Looper.getMainLooper()) {
            @Override
            public void handleMessage(android.os.Message msg) {
                android.os.Bundle data = msg.getData();
                if (msg.what == RunnerService.MSG_OUTPUT) {
                    String text = data == null ? "" : data.getString("text", "");
                    synchronized (captured) {
                        if (captured.length() < MAX_COMMAND_OUTPUT * 4) {
                            captured.append(text);
                        } else {
                            captureTruncated[0] = true;
                        }
                    }
                } else if (msg.what == RunnerService.MSG_INPUT_REQUEST) {
                    // Preset stdin, in order; EOF once exhausted.
                    String line = stdinLines.poll();
                    android.os.Message reply = android.os.Message.obtain(
                            null, RunnerService.MSG_INPUT);
                    android.os.Bundle b = new android.os.Bundle();
                    if (line == null) {
                        inputEof[0] = true;
                        b.putBoolean("eof", true);
                    } else {
                        b.putString("text", line);
                        synchronized (captured) {
                            captured.append(line).append("\n");
                        }
                    }
                    reply.setData(b);
                    try {
                        if (service[0] != null) service[0].send(reply);
                    } catch (Exception ignored) {}
                } else if (msg.what == RunnerService.MSG_EXIT) {
                    exitCode[0] = data == null ? -1 : data.getInt("code", -1);
                    exited.countDown();
                }
            }
        };
        android.os.Messenger client = new android.os.Messenger(handler);
        android.content.ServiceConnection connection =
                new android.content.ServiceConnection() {
                    @Override
                    public void onServiceConnected(android.content.ComponentName n,
                                                   android.os.IBinder binder) {
                        service[0] = new android.os.Messenger(binder);
                        connected.countDown();
                    }
                    @Override
                    public void onServiceDisconnected(android.content.ComponentName n) {
                        exited.countDown();
                    }
                };
        long started = System.currentTimeMillis();
        boolean bound = ctx.bindService(
                new Intent(ctx, RunnerService.class), connection,
                Context.BIND_AUTO_CREATE);
        if (!bound) {
            JSONObject o = okJson();
            o.put("ok", false);
            o.put("error", "runner_unavailable");
            o.put("message", "无法启动 Python 运行进程");
            return o;
        }
        boolean timedOut = false;
        try {
            if (!connected.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Python 运行进程连接超时");
            }
            android.os.Message run = android.os.Message.obtain(
                    null, RunnerService.MSG_RUN);
            run.replyTo = client;
            android.os.Bundle b = new android.os.Bundle();
            b.putString("path", runFile.getAbsolutePath());
            b.putString("workDir", workDir.getAbsolutePath());
            b.putString("sitePackages", RunnerService.sitePackagesPath(ctx));
            b.putInt("ompThreads", prefs.ompThreads());
            // A3: runner.py already honours args/env/cwd (run
            // config); env travels as a JSON string in the bundle
            // only, never into logs or results.
            if (runCfg != null && runCfg.argv != null
                    && !runCfg.argv.isEmpty()) {
                b.putStringArrayList("args", new ArrayList<>(runCfg.argv));
            }
            if (runCfg != null && runCfg.env != null
                    && runCfg.env.length() > 0) {
                b.putString("env", runCfg.env.toString());
            }
            b.putString("cwd", workDir.getAbsolutePath());
            run.setData(b);
            service[0].send(run);
            timedOut = !exited.await(timeout, TimeUnit.SECONDS);
            if (timedOut) {
                try {
                    android.os.Message stop = android.os.Message.obtain(
                            null, RunnerService.MSG_STOP);
                    stop.replyTo = client;
                    service[0].send(stop);
                } catch (Exception ignored) {}
                exited.await(2, TimeUnit.SECONDS);
            }
        } finally {
            try {
                ctx.unbindService(connection);
            } catch (Exception ignored) {}
        }
        String rawOutput;
        synchronized (captured) {
            rawOutput = captured.toString();
        }
        LineTrunc t = truncateOutputLines(rawOutput, MAX_COMMAND_OUTPUT);
        JSONObject o = okJson();
        o.put("executed", true);
        o.put("headless", true);
        o.put("cwd", workDir.getAbsolutePath());
        if (runCfg != null) {
            o.put("argv", runCfg.argvJson());
            o.put("envKeys", runCfg.envKeysJson());
        }
        o.put("exitCode", timedOut ? -1 : exitCode[0]);
        o.put("success", !timedOut && exitCode[0] == 0);
        o.put("timedOut", timedOut);
        o.put("timeoutSeconds", timeout);
        o.put("durationMs", System.currentTimeMillis() - started);
        o.put("output", t.text);
        o.put("truncated", t.truncated || captureTruncated[0]);
        o.put("omittedLines", t.omittedLines);
        o.put("totalLines", t.totalLines);
        o.put("lastOutputLine", lastOutputLine(rawOutput));
        StringBuilder note = new StringBuilder();
        if (inputEof[0]) {
            o.put("inputEof", true);
            note.append("程序调用了 input()，但预置 stdin 已用完（EOF，input() 抛 EOFError）："
                    + "请在工具参数 stdin 里传够行数，多行用换行分隔，再重试。");
        }
        if (captureTruncated[0]) {
            if (note.length() > 0) note.append(" ");
            note.append("输出量过大，采集阶段已截断，totalLines 只统计已采集部分。");
        }
        if (note.length() > 0) o.put("note", note.toString());
        if (timedOut) {
            o.put("message", "运行超时（" + timeout + " 秒）已终止；最后输出行："
                    + (lastOutputLine(rawOutput).isEmpty()
                            ? "（无输出）" : lastOutputLine(rawOutput)));
        }
        return o;
    }

    // ---------- code library (snippets.json, same file SnippetsActivity uses) ----------

    private File snippetsFile() {
        return new File(ctx.getFilesDir(), "snippets.json");
    }

    private JSONArray loadSnippets() throws Exception {
        File f = snippetsFile();
        if (!f.isFile() || f.length() == 0) return new JSONArray();
        // vc373: a corrupt snippets.json used to read as empty,
        // so the next add/delete rewrote the file and silently
        // destroyed every existing entry. Fail instead.
        return new JSONArray(Io.read(f, 8L * 1024 * 1024)); /*vc388*/
    }

    private String addSnippet(String title, String code) throws Exception {
        String t = title == null ? "" : title.trim();
        if (t.isEmpty() || t.length() > 60) {
            return errorJson("bad_title", "标题不能为空且不超过 60 字符");
        }
        if (code == null || code.trim().isEmpty()) {
            return errorJson("missing_arg", "代码不能为空");
        }
        if (code.length() > MAX_WRITE_CHARS) {
            return errorJson("too_large", "代码超过 " + MAX_WRITE_CHARS + " 字符上限");
        }
        synchronized (BuiltinTools.class) {
            JSONArray all = loadSnippets();
            boolean exists = false;
            for (int i = 0; i < all.length(); i++) {
                JSONObject o = all.optJSONObject(i);
                if (o != null && t.equals(o.optString("title", ""))) exists = true;
            }
            String denied = gate("add_snippet", AiStore.CAT_FILE,
                    exists ? "AI 想更新代码库条目" : "AI 想存入代码库",
                    "工具：add_snippet\n" + (exists ? "覆盖更新" : "新建")
                            + "「我的」条目：" + t + "\n代码：" + code.length() + " 字符");
            if (denied != null) return denied;
            String stored = code.endsWith("\n") ? code : code + "\n";
            // vc373: code library lists newest first (manual
            // add/import insert at 0); AI add appended at the
            // bottom, and same-title duplicates all got the
            // new code. Collapse to one entry on top.
            JSONArray kept = new JSONArray();
            boolean replaced = false;
            for (int i = 0; i < all.length(); i++) {
                JSONObject o = all.optJSONObject(i);
                if (o != null && t.equals(o.optString("title", ""))) {
                    replaced = true;
                } else {
                    kept.put(all.opt(i));
                }
            }
            JSONObject entry = new JSONObject();
            entry.put("title", t);
            entry.put("code", stored);
            JSONArray next = new JSONArray();
            next.put(entry);
            for (int i = 0; i < kept.length(); i++) {
                next.put(kept.opt(i));
            }
            all = next;
            Io.write(snippetsFile(), all.toString());
            JSONObject o = okJson();
            o.put("saved", true);
            o.put("title", t);
            o.put("updated", replaced);
            o.put("totalMine", all.length());
            return o.toString();
        }
    }

    private String deleteSnippet(String title) throws Exception {
        String t = title == null ? "" : title.trim();
        if (t.isEmpty()) return errorJson("missing_arg", "缺少标题");
        synchronized (BuiltinTools.class) {
            JSONArray all = loadSnippets();
            int index = -1;
            for (int i = 0; i < all.length(); i++) {
                JSONObject o = all.optJSONObject(i);
                if (o != null && t.equals(o.optString("title", ""))) index = i;
            }
            if (index < 0) {
                return errorJson("not_found",
                        "代码库「我的」里没有条目 " + t + "（内置条目不能删）");
            }
            String denied = gate("delete_snippet", AiStore.CAT_FILE,
                    "AI 想删除代码库条目",
                    "工具：delete_snippet\n删除「我的」条目：" + t);
            if (denied != null) return denied;
            // vc373: duplicates (batch import allows them)
            // survived a delete that reported success.
            JSONArray kept = new JSONArray();
            int removed = 0;
            for (int i = 0; i < all.length(); i++) {
                JSONObject e = all.optJSONObject(i);
                if (e != null && t.equals(e.optString("title", ""))) {
                    removed++;
                } else {
                    kept.put(all.opt(i));
                }
            }
            Io.write(snippetsFile(), kept.toString());
            JSONObject o = okJson();
            o.put("deleted", true);
            o.put("removed", removed);
            o.put("title", t);
            o.put("totalMine", kept.length());
            return o.toString();
        }
    }

    // ---------- target resolution helpers ----------

    /** Finds a snapshot file entry by name, path, uri or path suffix. */
    private JSONObject findEntry(JSONObject snap, String wanted) {
        List<JSONObject> candidates = new ArrayList<>();
        String currentPath = snap.optString("currentPath", "");
        String currentUri = snap.optString("currentUri", "");
        String currentFile = snap.optString("currentFile", "");
        if (!currentPath.isEmpty() || !currentUri.isEmpty()) {
            try {
                JSONObject cur = new JSONObject();
                cur.put("name", currentFile);
                cur.put("path", currentPath);
                cur.put("uri", currentUri);
                candidates.add(cur);
            } catch (Exception ignored) {
            }
        }
        JSONArray projectFiles = snap.optJSONArray("projectFiles");
        if (projectFiles != null) {
            for (int i = 0; i < projectFiles.length(); i++) {
                JSONObject f = projectFiles.optJSONObject(i);
                if (f != null) candidates.add(f);
            }
        }
        JSONArray openFiles = snap.optJSONArray("openFiles");
        if (openFiles != null) {
            for (int i = 0; i < openFiles.length(); i++) {
                JSONObject f = openFiles.optJSONObject(i);
                if (f != null) candidates.add(f);
            }
        }
        for (JSONObject f : candidates) {
            if (wanted.equals(f.optString("path", ""))
                    || wanted.equals(f.optString("uri", ""))
                    || wanted.equals(f.optString("name", ""))) {
                return f;
            }
        }
        for (JSONObject f : candidates) {
            String p = f.optString("path", "");
            if (!p.isEmpty() && (p.endsWith("/" + wanted)
                    || wanted.endsWith("/" + f.optString("name", "\0")))) {
                return f;
            }
        }
        return null;
    }

    private String readEntry(JSONObject entry) {
        return readTarget(entry.optString("path", ""), entry.optString("uri", ""));
    }

    /** Reads by file path first, then SAF uri; null when unreadable. */
    private String readTarget(String path, String uri) {
        if (path != null && !path.isEmpty()) {
            try {
                File f = new File(path);
                if (f.exists()) return Io.read(f, 4L * 1024 * 1024); /*vc388*/
            } catch (Exception ignored) {
            }
        }
        if (uri != null && !uri.isEmpty()) {
            try (InputStream in = ctx.getContentResolver()
                    .openInputStream(Uri.parse(uri))) {
                if (in != null) {
                    return new String(Io.readAll(in, 4L * 1024 * 1024), StandardCharsets.UTF_8);
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private void writeTarget(String path, String uri, String content) throws Exception {
        if (path != null && !path.isEmpty()) {
            Io.write(new File(path), content);
            return;
        }
        try (OutputStream out = ctx.getContentResolver()
                .openOutputStream(Uri.parse(uri), "wt")) {
            if (out == null) throw new Exception("无法打开文件写入：" + uri);
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Direct paths must stay under the project dir or app files dir. */
    private boolean isAllowedPath(JSONObject snap, File file) {
        try {
            String canonical = file.getCanonicalPath();
            String projectDir = snap.optString("projectDir", "");
            if (!projectDir.isEmpty()) {
                String pd = new File(projectDir).getCanonicalPath();
                if (canonical.equals(pd)
                        || canonical.startsWith(pd + File.separator)) {
                    return true;
                }
            }
            String filesDir = ctx.getFilesDir().getCanonicalPath();
            return canonical.equals(filesDir)
                    || canonical.startsWith(filesDir + File.separator);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Cut at a line boundary and say exactly which lines are
     * shown, so line numbers in the shown part stay true and the
     * reader knows the rest exists (mid-line cuts at a char cap
     * made 805-line files look shorter and shifted nothing but
     * trust in every later line reference).
     */
    private static String truncate(String s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        int cut = s.lastIndexOf('\n', max);
        String shown = cut > 0 ? s.substring(0, cut + 1)
                : s.substring(0, max);
        return shown + "…（已截断：显示前 "
                + AiContextSnapshotWriter.countLines(shown) + " / 共 "
                + AiContextSnapshotWriter.countLines(s) + " 行，共 "
                + s.length() + " 字符；其余用 read_project_file "
                + "带 startLine/endLine 分段读）";
    }

    // ---------- unified diff ----------

    /**
     * Simple line-based unified diff with 3 lines of context.
     * Returns "" when the texts are identical.
     */
    public static String unifiedDiff(String oldText, String newText, String fileName) {
        String a = oldText == null ? "" : oldText;
        String b = newText == null ? "" : newText;
        if (a.equals(b)) return "";
        String[] oldLines = splitLines(a);
        String[] newLines = splitLines(b);

        // Trim common prefix/suffix so the LCS table stays small.
        int prefix = 0;
        while (prefix < oldLines.length && prefix < newLines.length
                && oldLines[prefix].equals(newLines[prefix])) prefix++;
        int suffix = 0;
        while (suffix < oldLines.length - prefix
                && suffix < newLines.length - prefix
                && oldLines[oldLines.length - 1 - suffix]
                        .equals(newLines[newLines.length - 1 - suffix])) suffix++;

        // Only materialise ops for the changed region plus the
        // 3-line context a hunk can show: building a prefixed
        // string per line of an 8000-line file for a 2-line edit
        // was the diff hot spot. Lines before opsBase are identical
        // in both texts, so hunk line numbers offset by opsBase.
        final int contextLines = 3;
        int prefixCtx = Math.min(prefix, contextLines);
        // 2*context+1 suffix ops: the hunk loop below breaks after
        // seeing context*2+1 trailing context lines, so keeping
        // that many preserves its exact output; more can never
        // appear in any hunk.
        int suffixCtx = Math.min(suffix, contextLines * 2 + 1);
        int opsBase = prefix - prefixCtx;
        List<String> ops = new ArrayList<>(); // " "/"-"/"+" + line
        for (int i = opsBase; i < prefix; i++) ops.add(" " + oldLines[i]);
        int oldMid = oldLines.length - prefix - suffix;
        int newMid = newLines.length - prefix - suffix;
        if ((long) oldMid * (long) newMid <= 4000000L) {
            appendLcsOps(ops, oldLines, prefix, oldMid, newLines, prefix, newMid);
        } else {
            for (int i = 0; i < oldMid; i++) ops.add("-" + oldLines[prefix + i]);
            for (int i = 0; i < newMid; i++) ops.add("+" + newLines[prefix + i]);
        }
        for (int i = 0; i < suffixCtx; i++) {
            ops.add(" " + oldLines[oldLines.length - suffix + i]);
        }

        String name = fileName == null || fileName.isEmpty() ? "file" : fileName;
        StringBuilder sb = new StringBuilder();
        sb.append("--- a/").append(name).append('\n');
        sb.append("+++ b/").append(name).append('\n');

        final int context = 3;
        int idx = 0;
        while (idx < ops.size()) {
            // Skip leading context beyond what the next hunk needs.
            int firstChange = idx;
            while (firstChange < ops.size()
                    && ops.get(firstChange).charAt(0) == ' ') firstChange++;
            if (firstChange >= ops.size()) break;
            int hunkStart = Math.max(idx, firstChange - context);
            int hunkEnd = firstChange;
            int trailingContext = 0;
            while (hunkEnd < ops.size()) {
                if (ops.get(hunkEnd).charAt(0) == ' ') {
                    trailingContext++;
                    if (trailingContext > context * 2) break;
                } else {
                    trailingContext = 0;
                }
                hunkEnd++;
            }
            hunkEnd = Math.min(ops.size(), hunkEnd - Math.max(0, trailingContext - context));
            if (hunkEnd <= hunkStart) hunkEnd = Math.min(ops.size(), firstChange + 1);

            int oldStart = 1 + opsBase;
            int newStart = 1 + opsBase;
            for (int i = 0; i < hunkStart; i++) {
                char t = ops.get(i).charAt(0);
                if (t != '+') oldStart++;
                if (t != '-') newStart++;
            }
            int oldCount = 0;
            int newCount = 0;
            for (int i = hunkStart; i < hunkEnd; i++) {
                char t = ops.get(i).charAt(0);
                if (t != '+') oldCount++;
                if (t != '-') newCount++;
            }
            sb.append("@@ -").append(oldCount == 0 ? oldStart - 1 : oldStart)
                    .append(',').append(oldCount)
                    .append(" +").append(newCount == 0 ? newStart - 1 : newStart)
                    .append(',').append(newCount).append(" @@\n");
            for (int i = hunkStart; i < hunkEnd; i++) sb.append(ops.get(i)).append('\n');
            idx = hunkEnd;
        }
        return sb.toString().trim();
    }

    private static String[] splitLines(String text) {
        if (text.isEmpty()) return new String[0];
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        String[] parts = normalized.split("\n", -1);
        if (parts.length > 0 && parts[parts.length - 1].isEmpty()) {
            String[] trimmed = new String[parts.length - 1];
            System.arraycopy(parts, 0, trimmed, 0, trimmed.length);
            return trimmed;
        }
        return parts;
    }

    private static void appendLcsOps(List<String> ops,
                                     String[] oldLines, int oldFrom, int oldCount,
                                     String[] newLines, int newFrom, int newCount) {
        int[][] dp = new int[oldCount + 1][newCount + 1];
        for (int i = oldCount - 1; i >= 0; i--) {
            for (int j = newCount - 1; j >= 0; j--) {
                dp[i][j] = oldLines[oldFrom + i].equals(newLines[newFrom + j])
                        ? dp[i + 1][j + 1] + 1
                        : Math.max(dp[i + 1][j], dp[i][j + 1]);
            }
        }
        int i = 0;
        int j = 0;
        while (i < oldCount && j < newCount) {
            if (oldLines[oldFrom + i].equals(newLines[newFrom + j])) {
                ops.add(" " + oldLines[oldFrom + i]);
                i++;
                j++;
            } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                ops.add("-" + oldLines[oldFrom + i]);
                i++;
            } else {
                ops.add("+" + newLines[newFrom + j]);
                j++;
            }
        }
        while (i < oldCount) ops.add("-" + oldLines[oldFrom + i++]);
        while (j < newCount) ops.add("+" + newLines[newFrom + j++]);
    }
}
