package com.yuez.yupy;

import android.app.ActivityManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.StatFs;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extra run / pip / device tools for v1.8.0, split out of
 * BuiltinTools so the parent can wire them in with three calls:
 * isExtra(name) to route, addSchemas(tools) to offer them to the
 * model, handle(ctx, confirmer, name, args) to execute. Every
 * result is a JSON object string ({ok:true,...} or
 * {ok:false,error,message,...}); handle() never throws.
 *
 * Permissions mirror BuiltinTools.gate: readonly refuses every
 * write / execute / install, ask confirms once through the
 * ActionConfirmer, full runs straight through. Read-only tools
 * (run_lint, pip_probe, read_clipboard, show_image,
 * get_runtime_info, get_permission_level, get_audit_log and
 * export_requirements without save) never gate. A few tools are
 * deliberately gate-light: repl_send / repl_close / poll_process /
 * kill_process act on a session whose start already passed the
 * gate, and pip_backup only writes a backup copy, so it refuses
 * readonly but does not pop a confirmation in ask mode.
 *
 * Headless Python runs bind the :run RunnerService exactly like
 * BuiltinTools.runHeadless (MSG_RUN, preset stdin lines, timeout
 * sends MSG_STOP). Because a finished MSG_RUN kills the :run
 * process, headless runs refuse while a repl_* session is alive
 * (error repl_active) instead of silently destroying its
 * variables; repl_close first.
 */
public final class ExtraRunTools {

    private ExtraRunTools() {}

    private static final int MAX_OUTPUT = 30000;
    private static final int MAX_CODE_CHARS = 200000;
    private static final int DEFAULT_TIMEOUT = 30;
    private static final int MAX_TIMEOUT = 600;
    private static final long MAX_IMAGE_BYTES = 4L * 1024 * 1024;

    /** Display catalogue: {name, chinese label, description}. */
    public static final String[][] CATALOG = {
            {"run_lint", "语法检查", "ast+pyflakes 检查当前文件/指定文件/目录/glob 批量/代码，精确到行列（只读）"},
            {"run_and_locate", "运行并定位报错", "运行后解析 traceback，返回每层文件/行号/代码"},
            {"repl_start", "启动 REPL 会话", "持久 Python 会话，变量跨次保留"},
            {"repl_send", "REPL 发送代码", "向持久 REPL 发代码并等结果"},
            {"repl_close", "关闭 REPL 会话", "结束持久 REPL 并释放进程"},
            {"start_process", "启动长任务", "后台 sh 长任务，立即返回会话 id"},
            {"poll_process", "查看长任务输出", "按偏移取长任务新输出与状态"},
            {"kill_process", "终止长任务", "杀掉 start_process 的会话"},
            {"write_stdin", "交互输入", "给 start_process 会话写 stdin（可关闭）"},
            {"check_import", "检查能否导入", "真 import 一个模块，看版本/路径/是否纯 Python（会执行模块顶层代码）"},
            {"pip_probe", "装包预检", "查候选版本、纯 wheel 与依赖可装性（只读）"},
            {"pip_install_log", "安装包并看日志", "pip 安装并返回完整安装日志"},
            {"pip_install_requirements", "按 requirements 装包", "逐行安装 requirements.txt 并汇报每行结果"},
            {"export_requirements", "导出已装包清单", "name==version 文本，可选存到项目（只读/存时过门）"},
            {"pip_backup", "备份已装包", "把已装包文件备份到 pip_backups（不弹确认）"},
            {"pip_rollback", "回滚已装包", "从备份恢复某个包的旧版本"},
            {"pip_uninstall_backup", "备份后卸载", "卸载前自动备份，可再回滚"},
            {"read_clipboard", "读剪贴板", "读取系统剪贴板文本（只读）"},
            {"write_clipboard", "写剪贴板", "把文本写入系统剪贴板"},
            {"show_image", "查看图片文件", "读图片返回 base64（限 4MB，只读）"},
            {"run_python_image", "运行并取生成图片", "运行代码后收集新生成的图片 base64"},
            {"get_runtime_info", "运行环境信息", "Python/架构/内存/磁盘/sys.path 等（只读）"},
            {"get_permission_level", "查工具权限", "全局与各分类权限等级（只读）"},
            {"get_audit_log", "查工具调用日志", "最近的工具调用审计记录（只读）"},
            {"self_check", "AI 自检取证", "一键收集缺陷/环境/功能/错误证据包（只读）"},
    };

    public static boolean isExtra(String name) {
        if (name == null) return false;
        for (String[] row : CATALOG) {
            if (row[0].equals(name)) return true;
        }
        return false;
    }

    /** Permission category of a tool (AiStore.CAT_*). Note
     *  export_requirements is read here; with save:true handle()
     *  additionally gates it as CAT_PIP. */
    public static String categoryOf(String name) {
        if (name == null) return AiStore.CAT_READ;
        switch (name) {
            case "run_and_locate":
            case "repl_start":
            case "repl_send":
            case "repl_close":
            case "start_process":
            case "poll_process":
            case "kill_process":
            case "write_stdin":
            case "run_python_image":
            case "check_import":
                return AiStore.CAT_TERMINAL;
            case "pip_install_log":
            case "pip_install_requirements":
            case "pip_backup":
            case "pip_rollback":
            case "pip_uninstall_backup":
                return AiStore.CAT_PIP;
            case "write_clipboard":
                return AiStore.CAT_APP;
            default:
                return AiStore.CAT_READ;
        }
    }

    // ---------- schemas (same shape as BuiltinTools.schemas) ----------

    public static void addSchemas(JSONArray tools) throws Exception {
        JSONObject lintProps = new JSONObject();
        lintProps.put("path", stringProp(
                "可选：项目内相对路径或绝对路径，如 main.py；也可以是目录（如 src 或 .，递归查全部 .py）"
                        + "或 glob（如 src/*.py、**/*.py、tests/test_*.py）批量检查；不填检查编辑器当前文件"));
        lintProps.put("code", stringProp("可选：直接检查这段代码（与 path 二选一，优先 code）"));
        tools.put(tool("run_lint",
                "用 Python ast+pyflakes 真检查（只读，不执行代码）：单文件返回 errors/warnings 数组，"
                        + "每条含 file/line/col/category/message/sourceLine 精确行列，valid 表示无错；"
                        + "path 是目录或 glob 时批量返回 files 数组逐文件汇总 + totalFiles/errorCount/"
                        + "warningCount/categories 总计。改完代码或用户说报错时先用它定位问题",
                lintProps, new JSONArray()));

        JSONObject locateProps = new JSONObject();
        locateProps.put("path", stringProp(
                "可选：要运行的项目文件（相对或绝对路径）；不填运行编辑器当前文件"));
        locateProps.put("code", stringProp("可选：直接运行这段代码（与 path 二选一，优先 code）"));
        locateProps.put("stdin", stringProp(
                "可选：预置标准输入，多行换行分隔，依次喂给 input()；用完抛 EOFError"));
        locateProps.put("argv", BuiltinTools.argvProp());
        locateProps.put("env", BuiltinTools.envProp());
        locateProps.put("cwd", BuiltinTools.cwdProp());
        locateProps.put("timeoutSeconds", intProp("超时秒数 1-600，默认 30"));
        tools.put(tool("run_and_locate",
                "后台运行 Python 并解析 traceback：返回 output/exitCode 和 frames 数组"
                        + "（每层 file/line/code/func，topFrame 是最内层报错处）。"
                        + "定位运行时错误用它；受终端权限等级控制",
                locateProps, new JSONArray()));

        tools.put(tool("repl_start",
                "启动持久 REPL 会话（变量、import 跨 repl_send 保留），返回 sessionId。"
                        + "已有会话时直接返回现有会话不重启。受终端权限等级控制，"
                        + "只在 start 时确认一次。注意：REPL 活着时其他后台运行"
                        + "（run_lint/run_and_locate 等）会拒绝，先 repl_close",
                new JSONObject(), new JSONArray()));

        JSONObject replSendProps = new JSONObject();
        replSendProps.put("code", stringProp(
                "要执行的代码，可多行；多行块（def/if/for 等）末尾留空行或再发一次空 code 结束。"
                        + "返回 more=true 表示还在等续行。REPL 内 input() 不支持，会抛 EOFError"));
        replSendProps.put("timeoutSeconds", intProp("等待结果的超时秒数 1-600，默认 30"));
        tools.put(tool("repl_send",
                "向 repl_start 的持久会话发送代码并等输出（不重复弹权限确认）。"
                        + "适合交互式试代码、查变量值；没有会话时先 repl_start",
                replSendProps, new JSONArray().put("code")));

        tools.put(tool("repl_close",
                "关闭持久 REPL 会话并释放运行进程（不重复弹权限确认）",
                new JSONObject(), new JSONArray()));

        JSONObject startProcProps = new JSONObject();
        startProcProps.put("command", stringProp(
                "要后台长跑的 sh 命令，如 while true; do date; sleep 5; done；注意 python/pip/git 在 sh 子进程里无法真执行（会得到中文提示）"));
        startProcProps.put("stdin", stringProp(
                "可选：启动时喂给命令标准输入的文本；传了喂完即关闭，不传则保持打开可用 write_stdin 交互输入"));
        tools.put(tool("start_process",
                "在项目目录（cwd，无项目用默认项目）后台启动一个长任务 sh 命令，立即返回 id，之后用 poll_process "
                        + "看输出、kill_process 终止。危险命令任何权限都拒绝；受终端权限等级控制",
                startProcProps, new JSONArray().put("command")));

        JSONObject pollProps = new JSONObject();
        pollProps.put("id", stringProp("start_process 返回的 id"));
        pollProps.put("offset", intProp(
                "可选：从哪个字符偏移开始取输出；不填接着上次 poll 的位置取新输出"));
        tools.put(tool("poll_process",
                "取长任务的新输出：返回 output/nextOffset/running/exitCode。"
                        + "下次把 nextOffset 传回 offset 或不填 offset 都能续看",
                pollProps, new JSONArray().put("id")));

        JSONObject killProps = new JSONObject();
        killProps.put("id", stringProp("start_process 返回的 id"));
        tools.put(tool("kill_process",
                "终止一个长任务会话（不重复弹权限确认，start 时已确认）",
                killProps, new JSONArray().put("id")));

        JSONObject stdinProps = new JSONObject();
        stdinProps.put("id", stringProp("start_process 返回的 id"));
        stdinProps.put("text", stringProp("要写入 stdin 的文本（需要换行自己带 \n）"));
        stdinProps.put("close", boolProp("可选：true 写完关闭 stdin（EOF）"));
        tools.put(tool("write_stdin",
                "交互式给长任务写标准输入：start_process 不传 stdin 时 stdin 保持打开，"
                        + "用本工具逐段喂输入，再 poll_process 看输出；close=true 发送 EOF",
                stdinProps, new JSONArray().put("id")));

        JSONObject importProps = new JSONObject();
        importProps.put("name", stringProp("模块名，如 requests、numpy、PIL.Image"));
        tools.put(tool("check_import",
                "真 import 一个模块检查能否导入（只读）：返回 importable/version/file/"
                        + "purePython（纯 Python 还是原生扩展）。装包前/报 ModuleNotFound 时先查。"
                        + "首次失败会自动重试 1 次并延长等待（matplotlib.pyplot 等冷导入慢），"
                        + "结果带 attempts/retried 说明是否重试过",
                importProps, new JSONArray().put("name")));

        JSONObject probeProps = new JSONObject();
        probeProps.put("name", stringProp("包名，如 flask"));
        probeProps.put("version", stringProp("可选：想装的指定版本；不填按最新版预检"));
        tools.put(tool("pip_probe",
                "装包前预检（只读，不安装）：查候选版本列表、目标版本有无纯 Python wheel、"
                        + "requires_dist 每个依赖有无纯 wheel/是否预装，给出 installable 结论和 blockers",
                probeProps, new JSONArray().put("name")));

        JSONObject installLogProps = new JSONObject();
        installLogProps.put("name", stringProp("包名，如 flask"));
        installLogProps.put("version", stringProp("可选：指定版本；不填装最新纯 Python 版"));
        tools.put(tool("pip_install_log",
                "pip 真安装一个纯 Python 包并返回完整日志 log（查询/下载进度/依赖/结果），"
                        + "失败时也带 log 说明原因。受 Pip 权限等级控制",
                installLogProps, new JSONArray().put("name")));

        JSONObject reqProps = new JSONObject();
        reqProps.put("path", stringProp(
                "requirements.txt 路径（项目内相对或绝对）；不填用项目根目录 requirements.txt"));
        tools.put(tool("pip_install_requirements",
                "读 requirements.txt 逐行真安装（只确认一次），返回每行结果 results 和完整 log。"
                        + "仅 == 固定版本生效，其他版本约束装最新纯版并注明。受 Pip 权限等级控制",
                reqProps, new JSONArray()));

        JSONObject exportProps = new JSONObject();
        exportProps.put("save", boolProp(
                "可选：true 时把清单写到项目 requirements.txt（这时受 Pip 权限等级控制）；默认只返回文本"));
        tools.put(tool("export_requirements",
                "导出已 pip 安装的包清单 name==version 文本（不含预装包，只读）；"
                        + "save=true 时存为项目 requirements.txt",
                exportProps, new JSONArray()));

        JSONObject backupProps = new JSONObject();
        backupProps.put("name", stringProp("已 pip 安装的包名"));
        tools.put(tool("pip_backup",
                "把已装包的全部文件备份到 pip_backups/<包>-<版本>/，之后可 pip_rollback。"
                        + "只写备份副本，询问权限下不弹确认（只读权限仍拒绝）",
                backupProps, new JSONArray().put("name")));

        JSONObject rollbackProps = new JSONObject();
        rollbackProps.put("name", stringProp("要回滚的包名"));
        rollbackProps.put("version", stringProp("可选：回滚到哪个备份版本；不填用最近一次备份"));
        tools.put(tool("pip_rollback",
                "从 pip_backup 的备份恢复某个包（覆盖当前安装）。受 Pip 权限等级控制",
                rollbackProps, new JSONArray().put("name")));

        JSONObject uninstallBackupProps = new JSONObject();
        uninstallBackupProps.put("name", stringProp("要卸载的包名（预装包不能卸载）"));
        tools.put(tool("pip_uninstall_backup",
                "先自动备份再卸载一个 pip 包（只确认一次），卸错了可 pip_rollback 恢复。"
                        + "受 Pip 权限等级控制",
                uninstallBackupProps, new JSONArray().put("name")));

        tools.put(tool("read_clipboard",
                "读取系统剪贴板文本（只读）。App 不在前台时系统可能返回空，note 会说明",
                new JSONObject(), new JSONArray()));

        JSONObject writeClipProps = new JSONObject();
        writeClipProps.put("text", stringProp("要写入剪贴板的文本"));
        tools.put(tool("write_clipboard",
                "把文本写入系统剪贴板，用户可直接粘贴到别处。受 App 动作权限等级控制",
                writeClipProps, new JSONArray().put("text")));

        JSONObject showImageProps = new JSONObject();
        showImageProps.put("path", stringProp("图片路径（项目内相对或绝对），png/jpg/gif/webp/bmp，限 4MB"));
        tools.put(tool("show_image",
                "读取一张图片文件并返回 base64（image.name/mime/base64，只读），"
                        + "让模型能看到图。超过 4MB 会拒绝并说明大小",
                showImageProps, new JSONArray().put("path")));

        JSONObject runImageProps = new JSONObject();
        runImageProps.put("code", stringProp(
                "要执行的 Python 代码，如用 matplotlib 画图 savefig 到项目目录"));
        runImageProps.put("stdin", stringProp("可选：预置标准输入，依次喂给 input()"));
        runImageProps.put("argv", BuiltinTools.argvProp());
        runImageProps.put("env", BuiltinTools.envProp());
        runImageProps.put("cwd", BuiltinTools.cwdProp());
        runImageProps.put("timeoutSeconds", intProp("超时秒数 1-600，默认 30"));
        tools.put(tool("run_python_image",
                "后台运行代码，运行前后对比项目目录，收集新生成/更新的图片（最多 3 张，"
                        + "每张 name/mime/base64/path）连同 output 一起返回。受终端权限等级控制",
                runImageProps, new JSONArray().put("code")));

        tools.put(tool("get_runtime_info",
                "查运行环境（只读）：Python 版本、架构、内存、磁盘、cwd、sys.path、"
                        + "白名单环境变量、设备与 Android 版本",
                new JSONObject(), new JSONArray()));

        tools.put(tool("get_permission_level",
                "查当前工具权限（只读）：全局等级和文件/终端/Pip/设置/App 动作各分类的生效等级。"
                        + "被权限拒绝时用它确认现状，不要猜",
                new JSONObject(), new JSONArray()));

        JSONObject auditProps = new JSONObject();
        auditProps.put("limit", intProp("可选：返回最近多少条，1-100，默认 20"));
        if (BuildConfig.DEV_TOOLS) tools.put(tool("self_check",
                "AI 自检取证（只读）：一键收集 App 版本、权限、工具清单、已装包、"
                        + "最近工具日志与错误数、编辑器/控制台状态、目录与内存磁盘证据包。"
                        + "用户要求自检/检测缺陷环境功能错误便利性时必须先调用本工具取证，"
                        + "再按证据包 instruction 的结构输出，每条结论标注 [实测]/[推测]",
                new JSONObject(), new JSONArray()));

        tools.put(tool("get_audit_log",
                "查最近的工具调用审计日志（只读）：时间/工具/参数摘要/状态/当时权限等级，新到旧",
                auditProps, new JSONArray()));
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
     * Runs one extra tool. Always returns a JSON object string;
     * never throws to the caller. The caller is responsible for
     * the per-tool enable switch and the audit log entry (same as
     * BuiltinTools.execute does for its own tools).
     */
    public static String handle(Context ctx,
                                BuiltinTools.ActionConfirmer confirmer,
                                String name, JSONObject args) throws Exception {
        if (args == null) args = new JSONObject();
        if (ctx == null) return errorJson("no_context", "没有可用的 Context");
        Context app = ctx.getApplicationContext();
        try {
            switch (name == null ? "" : name) {
                case "run_lint":
                    return runLint(app, args.optString("path", ""),
                            args.has("code") ? args.optString("code", "") : null);
                case "run_and_locate":
                    return runAndLocate(app, confirmer, args.optString("path", ""),
                            args.has("code") ? args.optString("code", "") : null,
                            args.optString("stdin", ""),
                            args.optInt("timeoutSeconds", DEFAULT_TIMEOUT),
                            args);
                case "repl_start":
                    return replStart(app, confirmer);
                case "repl_send":
                    return replSend(args.optString("code", ""),
                            args.optInt("timeoutSeconds", DEFAULT_TIMEOUT));
                case "repl_close":
                    return replClose();
                case "start_process":
                    return startProcess(app, confirmer,
                            args.optString("command", ""),
                            args.has("stdin") ? args.optString("stdin", "") : null);
                case "poll_process":
                    return pollProcess(args.optString("id", ""),
                            args.has("offset") ? args.optInt("offset", -1) : -1);
                case "kill_process":
                    return killProcess(args.optString("id", ""));
                case "write_stdin":
                    return writeStdin(args.optString("id", ""),
                            args.optString("text", ""),
                            args.optBoolean("close", false));
                case "check_import": {
                    // Real import executes module top-level code:
                    // gate as terminal (readonly refuses, ask
                    // confirms) instead of never gating.
                    String denied = gate(app, confirmer, "check_import",
                            AiStore.CAT_TERMINAL, "检查能否导入",
                            "真 import " + args.optString("name", "")
                                    + "，会执行模块顶层代码", true);
                    if (denied != null) return denied;
                    return checkImport(app, args.optString("name", ""));
                }
                case "pip_probe":
                    return pipProbe(app, args.optString("name", ""),
                            args.optString("version", ""));
                case "pip_install_log":
                    return pipInstallLog(app, confirmer,
                            args.optString("name", ""),
                            args.optString("version", ""));
                case "pip_install_requirements":
                    return pipInstallRequirements(app, confirmer,
                            args.optString("path", ""));
                case "export_requirements":
                    return exportRequirements(app, confirmer,
                            args.optBoolean("save", false));
                case "pip_backup":
                    return pipBackup(app, args.optString("name", ""));
                case "pip_rollback":
                    return pipRollback(app, confirmer,
                            args.optString("name", ""),
                            args.optString("version", ""));
                case "pip_uninstall_backup":
                    return pipUninstallBackup(app, confirmer,
                            args.optString("name", ""));
                case "read_clipboard":
                    return readClipboard(app);
                case "write_clipboard":
                    return writeClipboard(app, confirmer,
                            args.optString("text", ""));
                case "show_image":
                    return showImage(app, args.optString("path", ""));
                case "run_python_image":
                    return runPythonImage(app, confirmer,
                            args.optString("code", ""),
                            args.optString("stdin", ""),
                            args.optInt("timeoutSeconds", DEFAULT_TIMEOUT),
                            args);
                case "get_runtime_info":
                    return runtimeInfo(app);
                case "get_permission_level":
                    return permissionLevel(app);
                case "get_audit_log":
                    return auditLog(app, args.optInt("limit", 20));
                case "self_check":
                    if (!BuildConfig.DEV_TOOLS) {
                        return errorJson("unknown_tool",
                                "客户端版不含自检工具");
                    }
                    return SelfCheck.collect(app);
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

    // ---------- JSON / permission helpers (mirror BuiltinTools) ----------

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

    /**
     * Permission gate. Returns null when the action may proceed,
     * otherwise a JSON denial to return as-is. confirmInAsk=false
     * is the gate-light variant (pip_backup): readonly still
     * refuses, ask does not pop a confirmation.
     */
    static String gate(Context ctx,
                               BuiltinTools.ActionConfirmer confirmer,
                               String tool, String category,
                               String title, String detail,
                               boolean confirmInAsk) {
        String level = new AiStore(ctx).effectiveToolPermission(category);
        if (AiStore.PERM_FULL.equals(level)) return null;
        if (AiStore.PERM_READONLY.equals(level)) {
            return errorJson("permission_denied",
                    "当前" + AiStore.categoryLabel(category)
                            + "权限为只读，已拒绝 " + tool
                            + "。用户可在 AI 设置的「工具权限」里改等级。");
        }
        if (!confirmInAsk) return null;
        if (confirmer == null || !confirmer.confirm(tool, title, detail)) {
            return errorJson("user_rejected", "用户拒绝了 " + tool);
        }
        return null;
    }

    static JSONObject snapshot(Context ctx) {
        return BuiltinTools.snapshotCached(ctx);
    }

    /** Unified cwd: current project dir, else 默认项目. */
    static File workDir(Context ctx, JSONObject snap) {
        String projectDir = snap.optString("projectDir", "");
        if (!projectDir.isEmpty() && new File(projectDir).isDirectory()) {
            return new File(projectDir);
        }
        Prefs prefs = new Prefs(ctx);
        File def = new File(prefs.projectsDir(), "默认项目");
        if (!def.exists()) def.mkdirs();
        return def.isDirectory() ? def : prefs.projectsDir();
    }

    /** Temp run dir (TempFiles rules: bounded + aged cleanup). */
    private static File tempRunDir(Context ctx) {
        return TempFiles.dir(ctx);
    }

    /** Explicit snapshot labelling in every run/check result. */
    private static void putSnapshotFields(JSONObject o, boolean isTemp)
            throws Exception {
        o.put("isSnapshot", isTemp);
        o.put("pathIsSnapshot", isTemp);
        o.put("snapshotLabel", isTemp
                ? "运行快照（临时副本）" : "原文件");
        if (isTemp) {
            String note = o.optString("note", "");
            String label = "运行的是运行快照（临时副本），不是原文件；"
                    + "改原文件请用编辑工具，不要改临时副本。";
            o.put("note", note.isEmpty() ? label : label + " " + note);
        }
    }

    /** Relative paths resolve against the project dir (falling back
     *  to the projects root); absolute paths pass through. */
    static File resolvePath(Context ctx, JSONObject snap, String path) {
        String p = path.trim();
        if (p.startsWith("file://")) {
            String decoded = android.net.Uri.parse(p).getPath();
            if (decoded != null && !decoded.isEmpty()) p = decoded;
        }
        File f = new File(p);
        if (f.isAbsolute()) return f;
        return new File(workDir(ctx, snap), p);
    }

    /** Direct paths must stay under the project dir, the app files
     *  dir, or the current file's folder (external projects opened
     *  from /storage/...), or match a snapshot file entry exactly. */
    static boolean isAllowedPath(Context ctx, JSONObject snap, File file) {
        try {
            if (Io.isAppPrivateData(ctx, file)) return false;
            String canonical = file.getCanonicalPath();
            List<String> roots = new ArrayList<>();
            String projectDir = snap.optString("projectDir", "");
            if (!projectDir.isEmpty()) roots.add(projectDir);
            roots.add(ctx.getFilesDir().getAbsolutePath());
            String currentPath = snap.optString("currentPath", "");
            if (!currentPath.isEmpty()) {
                File parent = new File(currentPath).getParentFile();
                if (parent != null) roots.add(parent.getAbsolutePath());
                if (canonical.equals(new File(currentPath).getCanonicalPath())) {
                    return true;
                }
            }
            for (String root : roots) {
                String rootCanonical = new File(root).getCanonicalPath();
                if (canonical.equals(rootCanonical)
                        || canonical.startsWith(rootCanonical + File.separator)) {
                    return true;
                }
            }
            JSONArray files = snap.optJSONArray("projectFiles");
            if (files != null) {
                for (int i = 0; i < files.length(); i++) {
                    JSONObject entry = files.optJSONObject(i);
                    if (entry == null) continue;
                    String p = entry.optString("path", "");
                    if (!p.isEmpty()
                            && canonical.equals(new File(p).getCanonicalPath())) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /** Whole-line truncation result: text never cuts a line. */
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

    /** Keep head + tail whole lines within max chars; the marker
     *  names how many lines were omitted. A single line longer
     *  than the budget is omitted whole, not cut mid-line. */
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

    private static String truncate(String s, int max) {
        return truncateOutputLines(s, max).text;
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

    /** Copies run meta (timeout/EOF/last line) from a headless raw
     *  result and applies whole-line display truncation. */
    private static void putRunOutput(JSONObject o, JSONObject raw,
                                     String output, int max)
            throws Exception {
        LineTrunc t = truncateOutputLines(output, max);
        o.put("output", t.text);
        o.put("truncated", t.truncated
                || (raw != null && raw.optBoolean("truncated", false)));
        o.put("omittedLines", t.omittedLines);
        o.put("totalLines", Math.max(t.totalLines,
                raw == null ? 0 : raw.optInt("totalLines", 0)));
        String last = raw == null ? "" : raw.optString("lastOutputLine", "");
        o.put("lastOutputLine", last.isEmpty() ? lastOutputLine(output) : last);
        if (raw != null) {
            if (raw.optBoolean("inputEof", false)) o.put("inputEof", true);
            String note = raw.optString("note", "");
            if (!note.isEmpty() && !o.has("note")) o.put("note", note);
            String message = raw.optString("message", "");
            if (!message.isEmpty()) o.put("message", message);
        }
    }

    /** Stubs for python/pip/git/zip: see ShellStubs (stderr + 127). */
    private static File ensureWrapperBin(Context ctx) {
        return ShellStubs.ensureBin(ctx);
    }

    /** Lone `echo -e/-n/-en <one arg>` -> printf %b. */
    static String rewriteEchoDashE(String cmd) {
        Matcher m = Pattern.compile(
                "^echo\\s+-([en]+)(?:\\s+('[^']*'|\"[^\"]*\"|\\S+))?\\s*$")
                .matcher(cmd);
        if (!m.matches()) return cmd;
        boolean newline = !m.group(1).contains("n");
        String arg = m.group(2);
        if (arg == null) return newline ? "printf '\\n'" : "printf ''";
        return "printf '%b" + (newline ? "\\n" : "") + "' " + arg;
    }

    private static int clampTimeout(int timeoutSeconds) {
        return Math.max(1, Math.min(MAX_TIMEOUT,
                timeoutSeconds <= 0 ? DEFAULT_TIMEOUT : timeoutSeconds));
    }

    private static boolean validPackageName(String name) {
        return name != null
                && name.matches("[A-Za-z0-9][A-Za-z0-9._-]*(\\[[A-Za-z0-9,._-]+\\])?");
    }

    private static boolean validVersion(String version) {
        return version != null && version.matches("[A-Za-z0-9.!+_-]+");
    }

    // ---------- headless Python execution ----------
    // Same protocol as BuiltinTools.runHeadless: bind the :run
    // RunnerService, MSG_RUN, preset stdin lines fed to input() in
    // order (EOF after), collect stdout/stderr, MSG_STOP on
    // timeout. captureCap bounds how much output is kept; display
    // truncation is the caller's job. Extra "args" ride along so
    // helper scripts can take parameters via sys.argv.

    static JSONObject runHeadless(Context ctx, File runFile, File work,
                                  String stdin, int timeoutSeconds,
                                  int captureCap,
                                  List<String> argv) throws Exception {
        return runHeadless(ctx, runFile, work, stdin, timeoutSeconds,
                captureCap, argv, null);
    }

    /** env (A3) travels as a JSON string in the runner bundle
     *  only; work is the cwd. Env values never enter results. */
    static JSONObject runHeadless(Context ctx, File runFile, File work,
                                  String stdin, int timeoutSeconds,
                                  int captureCap, List<String> argv,
                                  JSONObject env) throws Exception {
        JSONObject o = runHeadlessOnce(ctx, runFile, work, stdin,
                timeoutSeconds, captureCap, argv, env);
        boolean died = "runner_unavailable".equals(o.optString("error", ""))
                || (o.optInt("exitCode", 0) == -1
                        && !o.optBoolean("timedOut", false)
                        && !"repl_active".equals(o.optString("error", "")));
        if (died) {
            Thread.sleep(800);
            JSONObject retry = runHeadlessOnce(ctx, runFile, work, stdin,
                    timeoutSeconds, captureCap, argv, env);
            retry.put("retriedAfterRunnerDeath", true);
            retry.put("firstAttemptExitCode", o.optInt("exitCode", -1));
            return retry;
        }
        return o;
    }

    private static JSONObject runHeadlessOnce(Context ctx, File runFile,
                                  File work, String stdin,
                                  int timeoutSeconds, int captureCap,
                                  List<String> argv,
                                  JSONObject env) throws Exception {
        if (replSession != null) {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", "repl_active");
            o.put("message", "持久 REPL 会话还开着，后台运行会杀掉它并丢失变量；"
                    + "先 repl_close 再运行，或直接用 repl_send 在会话里执行。");
            return o;
        }
        int timeout = clampTimeout(timeoutSeconds);
        Prefs prefs = new Prefs(ctx);
        final StringBuilder captured = new StringBuilder();
        final boolean[] captureTruncated = {false};
        final boolean[] inputEof = {false};
        final ArrayDeque<String> stdinLines = new ArrayDeque<>();
        if (stdin != null && !stdin.isEmpty()) {
            for (String line : stdin.split("\n", -1)) stdinLines.add(line);
        }
        final CountDownLatch connected = new CountDownLatch(1);
        final CountDownLatch exited = new CountDownLatch(1);
        final int[] exitCode = {-1};
        final Messenger[] service = new Messenger[1];

        Handler handler = new Handler(Looper.getMainLooper()) {
            @Override
            public void handleMessage(Message msg) {
                Bundle data = msg.getData();
                if (msg.what == RunnerService.MSG_OUTPUT) {
                    String text = data == null ? "" : data.getString("text", "");
                    synchronized (captured) {
                        if (captured.length() < captureCap) {
                            captured.append(text);
                        } else {
                            captureTruncated[0] = true;
                        }
                    }
                } else if (msg.what == RunnerService.MSG_INPUT_REQUEST) {
                    String line = stdinLines.poll();
                    Message reply = Message.obtain(null, RunnerService.MSG_INPUT);
                    Bundle b = new Bundle();
                    if (line == null) {
                        inputEof[0] = true;
                        b.putBoolean("eof", true);
                    } else {
                        b.putString("text", line);
                        synchronized (captured) {
                            if (captured.length() < captureCap) {
                                captured.append(line).append("\n");
                            }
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
        Messenger client = new Messenger(handler);
        ServiceConnection connection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName n, IBinder binder) {
                service[0] = new Messenger(binder);
                connected.countDown();
            }
            @Override
            public void onServiceDisconnected(ComponentName n) {
                exited.countDown();
            }
        };
        long started = System.currentTimeMillis();
        boolean bound = ctx.bindService(new Intent(ctx, RunnerService.class),
                connection, Context.BIND_AUTO_CREATE);
        if (!bound) {
            JSONObject o = new JSONObject();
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
            Message run = Message.obtain(null, RunnerService.MSG_RUN);
            run.replyTo = client;
            Bundle b = new Bundle();
            b.putString("path", runFile.getAbsolutePath());
            b.putString("workDir", work.getAbsolutePath());
            b.putString("sitePackages", RunnerService.sitePackagesPath(ctx));
            b.putInt("ompThreads", prefs.ompThreads());
            if (argv != null && !argv.isEmpty()) {
                b.putStringArrayList("args", new ArrayList<>(argv));
            }
            if (env != null && env.length() > 0) {
                b.putString("env", env.toString());
            }
            b.putString("cwd", work.getAbsolutePath());
            run.setData(b);
            service[0].send(run);
            timedOut = !exited.await(timeout, TimeUnit.SECONDS);
            if (timedOut) {
                try {
                    Message stop = Message.obtain(null, RunnerService.MSG_STOP);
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
        String output;
        synchronized (captured) {
            output = captured.toString();
        }
        JSONObject o = okJson();
        o.put("executed", true);
        o.put("headless", true);
        o.put("cwd", work.getAbsolutePath());
        o.put("exitCode", timedOut ? -1 : exitCode[0]);
        o.put("success", !timedOut && exitCode[0] == 0);
        o.put("timedOut", timedOut);
        o.put("timeoutSeconds", timeout);
        o.put("durationMs", System.currentTimeMillis() - started);
        // Output stays raw here (helper scripts parse markers in
        // it); display callers apply whole-line truncation via
        // putRunOutput, which also carries these fields through.
        o.put("output", output);
        o.put("truncated", captureTruncated[0] || output.length() > captureCap);
        o.put("totalLines", splitOutputLines(output).length);
        o.put("omittedLines", 0);
        o.put("lastOutputLine", lastOutputLine(output));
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
        if (!timedOut && exitCode[0] == -1) {
            o.put("exitCodeNote", output.trim().isEmpty()
                    ? "exitCode=-1 且无输出：运行进程未正常回报退出码"
                            + "（可能被系统回收/崩溃/被停止），"
                            + "不代表代码执行成功；请重试或用控制台运行看报错"
                    : "exitCode=-1：运行进程未正常回报退出码"
                            + "（可能被系统回收/崩溃/被停止），"
                            + "输出可能不完整");
        } else if (!timedOut && exitCode[0] == 0
                && output.trim().isEmpty()) {
            o.put("exitCodeNote",
                    "exitCode=0 且无输出：代码执行完成但没有任何输出"
                            + "（文件为空或没有 print）");
        }
        if (timedOut) {
            o.put("message", "运行超时（" + timeout + " 秒）已终止；最后输出行："
                    + (lastOutputLine(output).isEmpty()
                            ? "（无输出）" : lastOutputLine(output)));
        }
        return o;
    }

    /** Runs a helper Python script (written to a temp file) and
     *  parses the JSON object it prints after the marker. Returns
     *  null when the marker/JSON is missing; raw holds the run. */
    static JSONObject runHelperScript(Context ctx, String script,
                                      String marker, List<String> argv,
                                      int timeoutSeconds,
                                      JSONObject[] rawOut) throws Exception {
        return runHelperScript(ctx, script, marker, argv, timeoutSeconds,
                null, rawOut);
    }

    /** workOverride = cwd for the helper (null = project work dir). */
    static JSONObject runHelperScript(Context ctx, String script,
                                      String marker, List<String> argv,
                                      int timeoutSeconds, File workOverride,
                                      JSONObject[] rawOut) throws Exception {
        File dir = tempRunDir(ctx);
        File tmp = new File(dir, "extra_helper_" + System.nanoTime() + ".py");
        Io.write(tmp, script);
        try {
            File work = workOverride != null && workOverride.isDirectory()
                    ? workOverride : workDir(ctx, snapshot(ctx));
            JSONObject raw = runHeadless(ctx, tmp, work,
                    "", timeoutSeconds, 262144, argv);
            if (rawOut != null && rawOut.length > 0) rawOut[0] = raw;
            String output = raw.optString("output", "");
            int at = output.lastIndexOf(marker);
            if (at < 0) return null;
            String json = output.substring(at + marker.length()).trim();
            int nl = json.indexOf('\n');
            if (nl >= 0) json = json.substring(0, nl).trim();
            return new JSONObject(json);
        } finally {
            tmp.delete();
        }
    }

    /** Code/path/current-file resolution shared by lint and locate.
     *  Returns {fileToRunOrRead, displayName, isTemp} or fills
     *  errorOut[0] with a JSON denial and returns null. */
    private static Object[] resolveCodeTarget(Context ctx, String path,
                                              String code, boolean forRun,
                                              String[] errorOut) throws Exception {
        JSONObject snap = snapshot(ctx);
        if (code != null && !code.trim().isEmpty()) {
            if (code.length() > MAX_CODE_CHARS) {
                errorOut[0] = errorJson("too_large",
                        "代码超过 " + MAX_CODE_CHARS + " 字符上限");
                return null;
            }
            File tmp = new File(tempRunDir(ctx),
                    "extra_code_" + System.nanoTime() + ".py");
            Io.write(tmp, code.endsWith("\n") ? code : code + "\n");
            return new Object[]{tmp, "<code>", Boolean.TRUE, ""};
        }
        if (path != null && !path.trim().isEmpty()) {
            File target = resolvePath(ctx, snap, path);
            if (!isAllowedPath(ctx, snap, target)) {
                errorOut[0] = errorJson("outside_project",
                        "不允许访问项目外文件 " + path);
                return null;
            }
            if (!target.isFile()) {
                errorOut[0] = errorJson("not_found", "文件不存在：" + path);
                return null;
            }
            return new Object[]{target, target.getName(), Boolean.FALSE,
                    target.getAbsolutePath()};
        }
        String currentFile = snap.optString("currentFile", "");
        String currentPath = snap.optString("currentPath", "");
        String snapCode = snap.optString("code", "");
        boolean snapTruncated = snap.optBoolean("codeTruncated", false);
        File current = currentPath.isEmpty() ? null : new File(currentPath);
        if (current != null && current.isFile()) {
            String saved = null;
            try {
                saved = Io.read(current, 8L * 1024 * 1024) /*vc389*/;
            } catch (Exception ignored) {
            }
            if (!snapCode.isEmpty() && !snapTruncated && saved != null
                    && !snapCode.equals(saved)) {
                // Unsaved editor edits: check/run the snapshot code
                // from a scratch copy, never silently save or use
                // stale on-disk content.
                File tmp = new File(tempRunDir(ctx), Io.sanitizeName(
                        currentFile.isEmpty() ? current.getName() : currentFile,
                        "main.py"));
                Io.write(tmp, snapCode.endsWith("\n") ? snapCode : snapCode + "\n");
                return new Object[]{tmp,
                        currentFile.isEmpty() ? current.getName() : currentFile,
                        Boolean.TRUE, current.getAbsolutePath()};
            }
            return new Object[]{current,
                    currentFile.isEmpty() ? current.getName() : currentFile,
                    Boolean.FALSE, current.getAbsolutePath()};
        }
        if (!snapCode.isEmpty() && !snapTruncated) {
            String display = currentFile.isEmpty() ? "main.py" : currentFile;
            File tmp = new File(tempRunDir(ctx), Io.sanitizeName(display, "main.py"));
            Io.write(tmp, snapCode.endsWith("\n") ? snapCode : snapCode + "\n");
            return new Object[]{tmp, display, Boolean.TRUE, currentPath};
        }
        errorOut[0] = errorJson("no_open_file",
                "没有指定 path/code，编辑器也没有打开的文件");
        return null;
    }

    // ---------- run_lint / run_and_locate / check_import ----------

    private static final String LINT_MARKER = "__YUPY_LINT__";
    private static final String LINT_SCRIPT =
            "import ast, json, sys, warnings\n"
            + "path = sys.argv[1]\n"
            + "display = sys.argv[2]\n"
            + "errors = []\n"
            + "warns = []\n"
            + "src = None\n"
            + "try:\n"
            + "    with open(path, 'rb') as fh:\n"
            + "        raw = fh.read()\n"
            + "    src = raw.decode('utf-8')\n"
            + "except UnicodeDecodeError as e:\n"
            + "    line = e.object[:e.start].count(b'\\n') + 1\n"
            + "    col = e.start - e.object.rfind(b'\\n', 0, e.start)\n"
            + "    errors.append({'file': display, 'line': line, 'col': col,\n"
            + "                   'category': 'encoding',\n"
            + "                   'message': '文件不是合法 UTF-8：' + str(e.reason),\n"
            + "                   'sourceLine': ''})\n"
            + "except OSError as e:\n"
            + "    errors.append({'file': display, 'line': 0, 'col': 0,\n"
            + "                   'category': 'io',\n"
            + "                   'message': '读不到文件：' + str(e), 'sourceLine': ''})\n"
            + "if src is not None:\n"
            + "    lines = src.splitlines()\n"
            + "    try:\n"
            + "        with warnings.catch_warnings(record=True) as caught:\n"
            + "            warnings.simplefilter('always')\n"
            + "            tree = ast.parse(src, filename=display)\n"
            + "            compile(tree, display, 'exec')\n"
            + "        for w in caught:\n"
            + "            ln = int(getattr(w, 'lineno', 0) or 0)\n"
            + "            warns.append({'file': display, 'line': ln, 'col': 0,\n"
            + "                          'category': 'warning',\n"
            + "                          'message': str(w.message),\n"
            + "                          'sourceLine': lines[ln - 1].strip() if 0 < ln <= len(lines) else ''})\n"
            + "        try:\n"
            + "            from pyflakes import api as _pf\n"
            + "            class _Rep:\n"
            + "                def flake(self, m):\n"
            + "                    ln = int(getattr(m, 'lineno', 0) or 0)\n"
            + "                    _cls = type(m).__name__\n"
            + "                    _cat = {'UndefinedName': 'undefined-name',\n"
            + "                            'UnusedImport': 'unused-import',\n"
            + "                            'UnusedVariable': 'unused-variable',\n"
            + "                            'RedefinedWhileUnused': 'redefined',\n"
            + "                            'ImportStarUsed': 'import-star'}.get(_cls, 'pyflakes')\n"
            + "                    warns.append({'file': display, 'line': ln,\n"
            + "                                  'col': int(getattr(m, 'col', 0) or 0) + 1,\n"
            + "                                  'category': _cat,\n"
            + "                                  'message': 'pyflakes: ' + (m.message % m.message_args),\n"
            + "                                  'sourceLine': lines[ln - 1].strip() if 0 < ln <= len(lines) else ''})\n"
            + "                def syntaxError(self, *a): pass\n"
            + "                def unexpectedError(self, *a): pass\n"
            + "            _pf.checkPath(path, _Rep())\n"
            + "        except Exception:\n"
            + "            pass\n"
            + "    except SyntaxError as e:\n"
            + "        line = int(e.lineno or 0)\n"
            + "        col = int(e.offset or 0)\n"
            + "        source_line = (e.text or '').strip()\n"
            + "        if not source_line and 0 < line <= len(lines):\n"
            + "            source_line = lines[line - 1].strip()\n"
            + "        errors.append({'file': display, 'line': line, 'col': col,\n"
            + "                       'category': 'syntax',\n"
            + "                       'message': str(e.msg), 'sourceLine': source_line})\n"
            + "    except ValueError as e:\n"
            + "        errors.append({'file': display, 'line': 0, 'col': 0,\n"
            + "                       'category': 'syntax',\n"
            + "                       'message': str(e), 'sourceLine': ''})\n"
            + "print('" + LINT_MARKER + "' + json.dumps(\n"
            + "    {'errors': errors, 'warnings': warns}, ensure_ascii=False))\n";

    private static final String LINT_BATCH_MARKER = "__YUPY_LINT_BATCH__";
    private static final String LINT_BATCH_SCRIPT =
            "import ast, json, sys, warnings\n"
            + "\n"
            + "cfg = json.loads(sys.argv[1])\n"
            + "results = []\n"
            + "for path, display in cfg.get(\"files\") or []:\n"
            + "    errors = []\n"
            + "    warns = []\n"
            + "    src = None\n"
            + "    try:\n"
            + "        with open(path, \"rb\") as fh:\n"
            + "            raw = fh.read()\n"
            + "        src = raw.decode(\"utf-8\")\n"
            + "    except UnicodeDecodeError as e:\n"
            + "        line = e.object[:e.start].count(b\"\\n\") + 1\n"
            + "        col = e.start - e.object.rfind(b\"\\n\", 0, e.start)\n"
            + "        errors.append({\"file\": display, \"line\": line, \"col\": col,\n"
            + "                       \"category\": \"encoding\",\n"
            + "                       \"message\": \"文件不是合法 UTF-8：\" + str(e.reason),\n"
            + "                       \"sourceLine\": \"\"})\n"
            + "    except OSError as e:\n"
            + "        errors.append({\"file\": display, \"line\": 0, \"col\": 0,\n"
            + "                       \"category\": \"io\",\n"
            + "                       \"message\": \"读不到文件：\" + str(e), \"sourceLine\": \"\"})\n"
            + "    if src is not None:\n"
            + "        lines = src.splitlines()\n"
            + "        try:\n"
            + "            with warnings.catch_warnings(record=True) as caught:\n"
            + "                warnings.simplefilter(\"always\")\n"
            + "                tree = ast.parse(src, filename=display)\n"
            + "                compile(tree, display, \"exec\")\n"
            + "            for w in caught:\n"
            + "                ln = int(getattr(w, \"lineno\", 0) or 0)\n"
            + "                warns.append({\"file\": display, \"line\": ln, \"col\": 0,\n"
            + "                              \"category\": \"warning\",\n"
            + "                              \"message\": str(w.message),\n"
            + "                              \"sourceLine\": lines[ln - 1].strip() if 0 < ln <= len(lines) else \"\"})\n"
            + "            try:\n"
            + "                from pyflakes import api as _pf\n"
            + "\n"
            + "                class _Rep:\n"
            + "                    def flake(self, m):\n"
            + "                        ln = int(getattr(m, \"lineno\", 0) or 0)\n"
            + "                        _cls = type(m).__name__\n"
            + "                        _cat = {\"UndefinedName\": \"undefined-name\",\n"
            + "                                \"UnusedImport\": \"unused-import\",\n"
            + "                                \"UnusedVariable\": \"unused-variable\",\n"
            + "                                \"RedefinedWhileUnused\": \"redefined\",\n"
            + "                                \"ImportStarUsed\": \"import-star\"}.get(_cls, \"pyflakes\")\n"
            + "                        warns.append({\"file\": display, \"line\": ln,\n"
            + "                                      \"col\": int(getattr(m, \"col\", 0) or 0) + 1,\n"
            + "                                      \"category\": _cat,\n"
            + "                                      \"message\": \"pyflakes: \" + (m.message % m.message_args),\n"
            + "                                      \"sourceLine\": lines[ln - 1].strip() if 0 < ln <= len(lines) else \"\"})\n"
            + "\n"
            + "                    def syntaxError(self, *a):\n"
            + "                        pass\n"
            + "\n"
            + "                    def unexpectedError(self, *a):\n"
            + "                        pass\n"
            + "\n"
            + "                _pf.checkPath(path, _Rep())\n"
            + "            except Exception:\n"
            + "                pass\n"
            + "        except SyntaxError as e:\n"
            + "            line = int(e.lineno or 0)\n"
            + "            col = int(e.offset or 0)\n"
            + "            source_line = (e.text or \"\").strip()\n"
            + "            if not source_line and 0 < line <= len(lines):\n"
            + "                source_line = lines[line - 1].strip()\n"
            + "            errors.append({\"file\": display, \"line\": line, \"col\": col,\n"
            + "                           \"category\": \"syntax\",\n"
            + "                           \"message\": str(e.msg), \"sourceLine\": source_line})\n"
            + "        except ValueError as e:\n"
            + "            errors.append({\"file\": display, \"line\": 0, \"col\": 0,\n"
            + "                           \"category\": \"syntax\",\n"
            + "                           \"message\": str(e), \"sourceLine\": \"\"})\n"
            + "    results.append({\"file\": display, \"path\": path,\n"
            + "                    \"valid\": not errors,\n"
            + "                    \"errorCount\": len(errors), \"errors\": errors[:50],\n"
            + "                    \"warningCount\": len(warns), \"warnings\": warns[:50]})\n"
            + "print(\"__YUPY_LINT_BATCH__\" + json.dumps({\"files\": results}, ensure_ascii=False))\n";

    private static final int MAX_LINT_FILES = 100;
    private static final java.util.Set<String> LINT_SKIP_DIRS =
            new java.util.HashSet<>(java.util.Arrays.asList(
                    ".git", "__pycache__", ".venv", "venv", "node_modules",
                    ".idea", ".mypy_cache", ".pytest_cache"));

    private static boolean isGlobPath(String path) {
        return path != null && (path.contains("*") || path.contains("?")
                || path.contains("["));
    }

    /** Collect .py files under a directory (recursive, skip dirs). */
    private static void collectPyFiles(File dir, List<File> out) {
        if (out.size() >= MAX_LINT_FILES) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        java.util.Arrays.sort(children,
                Comparator.comparing(File::getName));
        for (File child : children) {
            if (out.size() >= MAX_LINT_FILES) return;
            if (child.isDirectory()) {
                if (!LINT_SKIP_DIRS.contains(child.getName())) {
                    collectPyFiles(child, out);
                }
            } else if (child.getName().endsWith(".py")) {
                out.add(child);
            }
        }
    }

    /**
     * Expand a glob against the project: static prefix before the
     * first wildcard segment is the walk root, the whole pattern
     * matches root-relative paths via PathMatcher (glob syntax,
     * ** crosses directories). Only .py files are linted.
     */
    /** Glob to regex (API 24 safe; ** crosses dirs, * and ? do not). */
    private static java.util.regex.Pattern globPattern(String glob) {
        StringBuilder re = new StringBuilder();
        for (int k = 0; k < glob.length(); k++) {
            char c = glob.charAt(k);
            if (c == '*') {
                if (k + 1 < glob.length() && glob.charAt(k + 1) == '*') {
                    re.append(".*"); k++;
                    if (k + 1 < glob.length() && glob.charAt(k + 1) == '/') k++;
                } else re.append("[^/]*");
            } else if (c == '?') re.append("[^/]");
            else if ("\\.+()|[]{}^$".indexOf(c) >= 0) re.append('\\').append(c);
            else re.append(c);
        }
        return java.util.regex.Pattern.compile(re.toString());
    }

    private static List<File> expandGlob(Context ctx, JSONObject snap,
                                         String pattern) throws Exception {
        String p = pattern.trim().replace('\\', '/');
        boolean absolute = p.startsWith("/");
        String[] segments = p.split("/");
        StringBuilder base = new StringBuilder(absolute ? "/" : "");
        int i = 0;
        for (; i < segments.length; i++) {
            String seg = segments[i];
            if (seg.isEmpty() || seg.equals(".")) continue;
            if (isGlobPath(seg)) break;
            if (base.length() > 0 && !base.toString().endsWith("/")) {
                base.append("/");
            }
            base.append(seg);
        }
        File root = absolute ? new File(base.toString())
                : base.length() == 0 ? workDir(ctx, snap)
                : new File(workDir(ctx, snap), base.toString());
        List<File> out = new ArrayList<>();
        if (!root.isDirectory()) return out;
        String relPattern = absolute
                ? p.substring(base.toString().length()).replaceFirst("^/", "")
                : p;
        // Match against root-relative paths; a pattern with a
        // static prefix (src/*.py) still matches via the suffix.
        java.util.regex.Pattern matcher = globPattern(relPattern);
        java.util.regex.Pattern suffixMatcher = null;
        if (!absolute && base.length() > 0 && i < segments.length) {
            StringBuilder rest = new StringBuilder();
            for (int j = i; j < segments.length; j++) {
                if (rest.length() > 0) rest.append("/");
                rest.append(segments[j]);
            }
            suffixMatcher = globPattern(rest.toString());
        }
        List<File> all = new ArrayList<>();
        collectPyFiles(root, all);
        String rootPath = root.getAbsolutePath();
        for (File file : all) {
            String rel = file.getAbsolutePath().substring(rootPath.length() + 1)
                    .replace('\\', '/');
            boolean hit = matcher.matcher(rel).matches()
                    || (suffixMatcher != null && suffixMatcher.matcher(rel).matches());
            // "*.py" should also match nested files for lint
            // purposes only when written as **/*.py; plain *.py
            // stays top-level, matching shell glob semantics.
            if (hit && out.size() < MAX_LINT_FILES) out.add(file);
        }
        return out;
    }

    /** Batch lint (A2): one helper run for many files. */
    private static String runLintBatch(Context ctx, List<File> files,
                                       String requested) throws Exception {
        JSONObject snap = snapshot(ctx);
        File work = workDir(ctx, snap);
        JSONObject cfg = new JSONObject();
        JSONArray list = new JSONArray();
        for (File file : files) {
            JSONArray pair = new JSONArray();
            pair.put(file.getAbsolutePath());
            String display = file.getAbsolutePath();
            String workPath = work.getAbsolutePath();
            if (display.startsWith(workPath + File.separator)) {
                display = display.substring(workPath.length() + 1);
            }
            pair.put(display);
            list.put(pair);
        }
        cfg.put("files", list);
        List<String> argv = new ArrayList<>();
        argv.add(cfg.toString());
        JSONObject[] rawOut = new JSONObject[1];
        JSONObject parsed = runHelperScript(ctx, LINT_BATCH_SCRIPT,
                LINT_BATCH_MARKER, argv, 120, rawOut);
        if (parsed == null) {
            JSONObject raw = rawOut[0];
            if (raw != null && !raw.optBoolean("ok", false)) {
                return raw.toString();
            }
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", "lint_failed");
            o.put("message", "批量语法检查进程没有返回结果");
            o.put("output", truncate(
                    raw == null ? "" : raw.optString("output", ""), 2000));
            return o.toString();
        }
        JSONArray results = parsed.optJSONArray("files");
        if (results == null) results = new JSONArray();
        int errorCount = 0;
        int warningCount = 0;
        int invalidFiles = 0;
        JSONObject categories = new JSONObject();
        for (int i = 0; i < results.length(); i++) {
            JSONObject entry = results.optJSONObject(i);
            if (entry == null) continue;
            errorCount += entry.optInt("errorCount", 0);
            warningCount += entry.optInt("warningCount", 0);
            if (!entry.optBoolean("valid", true)) invalidFiles++;
            JSONArray errs = entry.optJSONArray("errors");
            if (errs != null) {
                for (int j = 0; j < errs.length(); j++) {
                    JSONObject e = errs.optJSONObject(j);
                    String c = e == null ? "syntax"
                            : e.optString("category", "syntax");
                    categories.put(c, categories.optInt(c, 0) + 1);
                }
            }
            JSONArray warns = entry.optJSONArray("warnings");
            if (warns != null) {
                for (int j = 0; j < warns.length(); j++) {
                    JSONObject w = warns.optJSONObject(j);
                    String c = w == null ? "pyflakes"
                            : w.optString("category", "pyflakes");
                    categories.put(c, categories.optInt(c, 0) + 1);
                }
            }
        }
        JSONObject o = okJson();
        o.put("batch", true);
        o.put("requested", requested);
        o.put("totalFiles", results.length());
        o.put("valid", errorCount == 0);
        o.put("invalidFiles", invalidFiles);
        o.put("errorCount", errorCount);
        o.put("warningCount", warningCount);
        o.put("categories", categories);
        o.put("files", results);
        if (files.size() >= MAX_LINT_FILES) {
            o.put("note", "文件数达到上限 " + MAX_LINT_FILES
                    + "，只检查了前 " + MAX_LINT_FILES + " 个 .py 文件");
        }
        return o.toString();
    }

    /** CAT_READ: ast.parse + compile + pyflakes in the runner, exact line/col. */
    private static String runLint(Context ctx, String path, String code)
            throws Exception {
        // A2: directory or glob path -> batch over .py files.
        if ((code == null || code.trim().isEmpty())
                && path != null && !path.trim().isEmpty()) {
            JSONObject snap = snapshot(ctx);
            String requested = path.trim();
            if (isGlobPath(requested)) {
                List<File> files = expandGlob(ctx, snap, requested);
                List<File> allowed = new ArrayList<>();
                for (File file : files) {
                    if (isAllowedPath(ctx, snap, file)) allowed.add(file);
                }
                if (allowed.isEmpty()) {
                    return errorJson("no_match",
                            "glob 没有匹配到项目内的 .py 文件：" + requested
                                    + "（示例：*.py、src/*.py、**/*.py）");
                }
                return runLintBatch(ctx, allowed, requested);
            }
            File target = resolvePath(ctx, snap, requested);
            if (target.isDirectory()) {
                if (!isAllowedPath(ctx, snap, target)) {
                    return errorJson("outside_project",
                            "不允许访问项目外目录 " + requested);
                }
                List<File> files = new ArrayList<>();
                collectPyFiles(target, files);
                if (files.isEmpty()) {
                    JSONObject o = okJson();
                    o.put("batch", true);
                    o.put("requested", requested);
                    o.put("totalFiles", 0);
                    o.put("valid", true);
                    o.put("errorCount", 0);
                    o.put("warningCount", 0);
                    o.put("files", new JSONArray());
                    o.put("note", "目录里没有 .py 文件：" + requested);
                    return o.toString();
                }
                return runLintBatch(ctx, files, requested);
            }
        }
        String[] errorOut = new String[1];
        Object[] target = resolveCodeTarget(ctx, path, code, false, errorOut);
        if (target == null) return errorOut[0];
        File file = (File) target[0];
        String display = (String) target[1];
        boolean isTemp = (Boolean) target[2];
        try {
            List<String> argv = new ArrayList<>();
            argv.add(file.getAbsolutePath());
            argv.add(display);
            JSONObject[] rawOut = new JSONObject[1];
            JSONObject parsed = runHelperScript(ctx, LINT_SCRIPT, LINT_MARKER,
                    argv, DEFAULT_TIMEOUT, rawOut);
            if (parsed == null) {
                JSONObject raw = rawOut[0];
                if (raw != null && !raw.optBoolean("ok", false)) {
                    return raw.toString();
                }
                JSONObject o = new JSONObject();
                o.put("ok", false);
                o.put("error", "lint_failed");
                o.put("message", "语法检查进程没有返回结果");
                o.put("output", truncate(
                        raw == null ? "" : raw.optString("output", ""), 2000));
                return o.toString();
            }
            JSONArray errors = parsed.optJSONArray("errors");
            if (errors == null) errors = new JSONArray();
            JSONArray warns = parsed.optJSONArray("warnings");
            if (warns == null) warns = new JSONArray();
            JSONObject o = okJson();
            o.put("file", display);
            if (!isTemp) o.put("path", file.getAbsolutePath());
            putSnapshotFields(o, isTemp);
            o.put("valid", errors.length() == 0);
            o.put("errorCount", errors.length());
            o.put("errors", errors);
            o.put("warningCount", warns.length());
            o.put("warnings", warns);
            JSONObject categories = new JSONObject();
            for (int i = 0; i < errors.length(); i++) {
                String c = errors.optJSONObject(i) == null ? "syntax"
                        : errors.optJSONObject(i).optString(
                                "category", "syntax");
                categories.put(c, categories.optInt(c, 0) + 1);
            }
            for (int i = 0; i < warns.length(); i++) {
                String c = warns.optJSONObject(i) == null ? "pyflakes"
                        : warns.optJSONObject(i).optString(
                                "category", "pyflakes");
                categories.put(c, categories.optInt(c, 0) + 1);
            }
            o.put("categories", categories);
            return o.toString();
        } finally {
            if (isTemp) file.delete();
        }
    }

    private static final Pattern FRAME_PATTERN = Pattern.compile(
            "(?m)^\\s*File \"(.+)\", line (\\d+)(?:, in (.+?))?\\s*$");

    /** CAT_TERMINAL: run, then parse the traceback into frames. */
    private static String runAndLocate(Context ctx,
                                       BuiltinTools.ActionConfirmer confirmer,
                                       String path, String code, String stdin,
                                       int timeoutSeconds, JSONObject args)
            throws Exception {
        JSONObject snap = snapshot(ctx);
        String what;
        if (code != null && !code.trim().isEmpty()) {
            String preview = code.trim();
            if (preview.length() > 300) preview = preview.substring(0, 300) + "…";
            what = "代码：\n" + preview;
        } else if (path != null && !path.trim().isEmpty()) {
            what = "运行文件：" + path.trim();
        } else {
            String current = snap.optString("currentFile", "");
            what = "运行当前文件：" + (current.isEmpty() ? "(未打开)" : current);
        }
        BuiltinTools.RunConfig runCfg = BuiltinTools.parseRunConfig(args);
        if (runCfg.error != null) return runCfg.error;
        String denied = gate(ctx, confirmer, "run_and_locate",
                AiStore.CAT_TERMINAL, "AI 想运行并定位报错",
                "工具：run_and_locate\n" + what + runCfg.confirmSuffix()
                        + "\n后台无界面执行，输出与报错位置回对话。", true);
        if (denied != null) return denied;

        String[] errorOut = new String[1];
        Object[] target = resolveCodeTarget(ctx, path, code, true, errorOut);
        if (target == null) return errorOut[0];
        File file = (File) target[0];
        String display = (String) target[1];
        boolean isTemp = (Boolean) target[2];
        String originalPath = target.length > 3
                ? String.valueOf(target[3]) : "";
        try {
            File work = BuiltinTools.resolveRunCwd(ctx, runCfg.cwd,
                    workDir(ctx, snap));
            if (work == null) {
                return errorJson("bad_cwd",
                        "cwd 不存在或不在项目内：" + runCfg.cwd);
            }
            JSONObject raw = runHeadless(ctx, file, work, stdin,
                    timeoutSeconds, MAX_OUTPUT * 4, runCfg.argv,
                    runCfg.env);
            if (!raw.optBoolean("ok", false)) return raw.toString();
            String output = raw.optString("output", "");
            // Map snapshot frames back to the original file: the
            // snapshot is a verbatim copy, so line numbers are
            // already original line numbers; only the path lied.
            if (isTemp) {
                output = output.replace(file.getAbsolutePath(),
                        originalPath.isEmpty() ? display : originalPath);
            }
            JSONArray frames = new JSONArray();
            JSONObject topFrame = null;
            Matcher m = FRAME_PATTERN.matcher(output);
            while (m.find()) {
                JSONObject frame = new JSONObject();
                String frameFile = m.group(1);
                boolean mapped = isTemp && (frameFile.equals(
                        file.getAbsolutePath())
                        || frameFile.equals(originalPath));
                frame.put("file", mapped
                        ? (originalPath.isEmpty() ? display : originalPath)
                        : frameFile);
                if (mapped) {
                    frame.put("originalFile", originalPath.isEmpty()
                            ? display : originalPath);
                    frame.put("mappedFromSnapshot", true);
                }
                frame.put("line", Integer.parseInt(m.group(2)));
                frame.put("originalLine",
                        Integer.parseInt(m.group(2)));
                frame.put("func", m.group(3) == null ? "" : m.group(3).trim());
                String codeLine = "";
                int nl = output.indexOf('\n', m.end());
                if (nl >= 0) {
                    int end = output.indexOf('\n', nl + 1);
                    String next = output.substring(nl + 1,
                            end >= 0 ? end : output.length()).trim();
                    if (!next.startsWith("File \"")
                            && !next.startsWith("Traceback")) {
                        codeLine = next;
                    }
                }
                frame.put("code", codeLine);
                if (frames.length() < 30) frames.put(frame);
                topFrame = frame;
            }
            JSONObject o = okJson();
            o.put("file", display);
            if (!originalPath.isEmpty()) {
                o.put("originalPath", originalPath);
            }
            if (!isTemp) o.put("path", file.getAbsolutePath());
            putSnapshotFields(o, isTemp);
            o.put("cwd", raw.optString("cwd", ""));
            o.put("argv", runCfg.argvJson());
            o.put("envKeys", runCfg.envKeysJson());
            o.put("exitCode", raw.optInt("exitCode", -1));
            o.put("success", raw.optBoolean("success", false));
            o.put("timedOut", raw.optBoolean("timedOut", false));
            o.put("timeoutSeconds", raw.optInt("timeoutSeconds", DEFAULT_TIMEOUT));
            o.put("durationMs", raw.optLong("durationMs", 0));
            putRunOutput(o, raw, output, MAX_OUTPUT);
            o.put("frames", frames);
            if (topFrame != null) o.put("topFrame", topFrame);
            if (!raw.optBoolean("success", false)) {
                String[] lines = output.split("\n");
                for (int i = lines.length - 1; i >= 0; i--) {
                    if (!lines[i].trim().isEmpty()) {
                        o.put("exception", lines[i].trim());
                        break;
                    }
                }
            }
            return o.toString();
        } finally {
            if (isTemp) file.delete();
        }
    }

    private static final String IMPORT_MARKER = "__YUPY_IMPORT__";
    private static final String IMPORT_SCRIPT =
            "import importlib, json, sys\n"
            + "name = sys.argv[1]\n"
            + "out = {'name': name, 'importable': False}\n"
            + "try:\n"
            + "    mod = importlib.import_module(name)\n"
            + "    out['importable'] = True\n"
            + "    f = getattr(mod, '__file__', None) or ''\n"
            + "    out['file'] = f\n"
            + "    spec = getattr(mod, '__spec__', None)\n"
            + "    origin = (getattr(spec, 'origin', None) or '') if spec else ''\n"
            + "    out['origin'] = origin\n"
            + "    loader = type(spec.loader).__name__ if spec is not None and spec.loader is not None else ''\n"
            + "    out['loader'] = loader\n"
            + "    out['isPackage'] = bool(getattr(mod, '__path__', None))\n"
            + "    ver = getattr(mod, '__version__', None)\n"
            + "    if not ver:\n"
            + "        try:\n"
            + "            import importlib.metadata as md\n"
            + "            ver = md.version(name.split('.')[0])\n"
            + "        except Exception:\n"
            + "            ver = ''\n"
            + "    out['version'] = str(ver or '')\n"
            + "    low = (f or origin).lower()\n"
            + "    out['extensionModule'] = (low.endswith('.so') or '.so.' in low\n"
            + "        or low.endswith('.pyd') or loader == 'ExtensionFileLoader')\n"
            + "    out['purePython'] = (low.endswith('.py')\n"
            + "        or (not low and out['isPackage'])) and not out['extensionModule']\n"
            + "except BaseException as e:\n"
            + "    out['errorType'] = type(e).__name__\n"
            + "    out['message'] = str(e)\n"
            + "print('" + IMPORT_MARKER + "' + json.dumps(out, ensure_ascii=False))\n";

    // Cold imports (matplotlib.pyplot pulls the whole plotting
    // stack + font cache on first use) routinely blow the default
    // 30s helper timeout on a slow phone, and the old single-shot
    // check reported that as "cannot import". D1: first failure
    // retries once with a longer wait; the retry also benefits
    // from whatever the first attempt warmed up.
    private static final int IMPORT_TIMEOUT_FIRST = 45;
    private static final int IMPORT_TIMEOUT_RETRY = 90;

    /** CAT_TERMINAL gated: real import in the runner process, one auto-retry. */
    private static String checkImport(Context ctx, String name) throws Exception {
        String mod = name == null ? "" : name.trim();
        if (!mod.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*")) {
            return errorJson("bad_module", "模块名不合法：" + name);
        }
        List<String> argv = new ArrayList<>();
        argv.add(mod);
        String firstFailure = "";
        for (int attempt = 1; attempt <= 2; attempt++) {
            int timeout = attempt == 1
                    ? IMPORT_TIMEOUT_FIRST : IMPORT_TIMEOUT_RETRY;
            JSONObject[] rawOut = new JSONObject[1];
            JSONObject parsed = runHelperScript(ctx, IMPORT_SCRIPT,
                    IMPORT_MARKER, argv, timeout, rawOut);
            boolean importable = parsed != null
                    && parsed.optBoolean("importable", false);
            if (parsed != null && importable) {
                JSONObject o = okJson();
                o.put("name", mod);
                o.put("importable", true);
                o.put("version", parsed.optString("version", ""));
                o.put("file", parsed.optString("file", ""));
                o.put("origin", parsed.optString("origin", ""));
                o.put("loader", parsed.optString("loader", ""));
                o.put("isPackage", parsed.optBoolean("isPackage", false));
                o.put("purePython", parsed.optBoolean("purePython", false));
                o.put("extensionModule",
                        parsed.optBoolean("extensionModule", false));
                o.put("attempts", attempt);
                o.put("retried", attempt > 1);
                if (attempt > 1) {
                    o.put("note", "首次导入检查失败（" + firstFailure
                            + "），已自动重试 1 次并延长等待至 "
                            + IMPORT_TIMEOUT_RETRY + " 秒，重试成功"
                            + "（冷导入慢，如 matplotlib.pyplot，属正常）");
                }
                return o.toString();
            }
            // Failure shape: no result at all, or a real import error.
            String failure;
            if (parsed == null) {
                JSONObject raw = rawOut[0];
                failure = raw != null && !raw.optBoolean("ok", false)
                        ? raw.optString("message", "导入检查进程没有返回结果")
                        : "导入检查进程没有返回结果（可能超时，等待 "
                                + timeout + " 秒）";
                if (attempt == 2) {
                    JSONObject o = new JSONObject();
                    o.put("ok", false);
                    o.put("error", "check_import_failed");
                    o.put("name", mod);
                    o.put("importable", false);
                    o.put("attempts", 2);
                    o.put("retried", true);
                    o.put("message", failure + "。已自动重试 1 次"
                            + "（第二次等待延长至 " + IMPORT_TIMEOUT_RETRY
                            + " 秒）仍失败；首次失败：" + firstFailure);
                    o.put("output", truncate(
                            raw == null ? "" : raw.optString("output", ""),
                            2000));
                    return o.toString();
                }
            } else {
                failure = parsed.optString("errorType", "ImportError")
                        + ": " + parsed.optString("message", "");
                if (attempt == 2) {
                    JSONObject o = okJson();
                    o.put("name", mod);
                    o.put("importable", false);
                    o.put("version", parsed.optString("version", ""));
                    o.put("file", parsed.optString("file", ""));
                    o.put("origin", parsed.optString("origin", ""));
                    o.put("loader", parsed.optString("loader", ""));
                    o.put("isPackage", parsed.optBoolean("isPackage", false));
                    o.put("purePython",
                            parsed.optBoolean("purePython", false));
                    o.put("extensionModule",
                            parsed.optBoolean("extensionModule", false));
                    o.put("errorType", parsed.optString("errorType", ""));
                    o.put("message", parsed.optString("message", "")
                            + "（已自动重试 1 次，第二次等待延长至 "
                            + IMPORT_TIMEOUT_RETRY + " 秒，仍导入失败；"
                            + "首次失败：" + firstFailure + "）");
                    o.put("attempts", 2);
                    o.put("retried", true);
                    o.put("hint", "已重试仍导不了：先 pip_probe 看能不能装，"
                            + "或确认模块名（如 Pillow 的导入名是 PIL）");
                    return o.toString();
                }
            }
            firstFailure = failure;
        }
        return errorJson("check_import_failed", "导入检查失败");
    }


    /** Import-name mapping for packages whose module differs. */
    static String importNameFor(String pkg) {
        String base = pkg == null ? "" : pkg.trim();
        int bracket = base.indexOf('[');
        if (bracket >= 0) base = base.substring(0, bracket);
        String norm = PipCore.normalize(base);
        switch (norm) {
            case "pillow": return "PIL";
            case "beautifulsoup4": return "bs4";
            case "pyyaml": return "yaml";
            case "opencv-python":
            case "opencv-python-headless": return "cv2";
            case "scikit-learn": return "sklearn";
            case "python-dateutil": return "dateutil";
            case "typing-extensions": return "typing_extensions";
            case "msgpack-python": return "msgpack";
            default: return base.replace('-', '_').replace('.', '_');
        }
    }

    /** Post-install import verification: actually import the
     *  top-level module in the runner; install success without a
     *  working import is reported as such, never as plain success. */
    static JSONObject verifyImportAfterInstall(Context ctx, String pkg) {
        JSONObject out = new JSONObject();
        String mod = importNameFor(pkg);
        try {
            out.put("module", mod);
            JSONObject check = new JSONObject(checkImport(ctx, mod));
            boolean ok = check.optBoolean("importable", false);
            out.put("importable", ok);
            out.put("verified", ok);
            if (ok) {
                out.put("version", check.optString("version", ""));
                out.put("file", check.optString("file", ""));
            } else {
                out.put("errorType", check.optString("errorType", ""));
                out.put("message", check.optString("message",
                        "装完但导入失败"));
                out.put("hint", "包已写入 site-packages 但 import "
                        + mod + " 失败，可能是依赖缺失或导入名不同");
            }
        } catch (Exception e) {
            try {
                out.put("importable", false);
                out.put("verified", false);
                out.put("message", "导入校验未完成：" + e.getMessage());
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    // ---------- get_runtime_info (CAT_READ) ----------

    private static final String RUNTIME_MARKER = "__YUPY_RUNTIME__";
    private static final String RUNTIME_SCRIPT =
            "import json, os, platform, sys\n"
            + "keys = ['TERM', 'HOME', 'PYTHONPATH', 'OMP_NUM_THREADS', 'PATH', 'LANG', 'TZ']\n"
            + "env = dict((k, os.environ[k]) for k in keys if k in os.environ)\n"
            + "out = {'pythonVersion': sys.version.split()[0],\n"
            + "       'pythonFullVersion': sys.version,\n"
            + "       'implementation': platform.python_implementation(),\n"
            + "       'platform': platform.platform(),\n"
            + "       'machine': platform.machine(),\n"
            + "       'cwd': os.getcwd(),\n"
            + "       'executable': sys.executable or '',\n"
            + "       'sysPath': list(sys.path), 'env': env}\n"
            + "print('" + RUNTIME_MARKER + "' + json.dumps(out, ensure_ascii=False))\n";

    private static String runtimeInfo(Context ctx) throws Exception {
        JSONObject o = okJson();
        JSONObject snap = snapshot(ctx);
        File work = workDir(ctx, snap);

        JSONObject[] rawOut = new JSONObject[1];
        JSONObject parsed = null;
        try {
            parsed = runHelperScript(ctx, RUNTIME_SCRIPT, RUNTIME_MARKER,
                    null, 20, rawOut);
        } catch (Exception ignored) {
        }
        if (parsed != null) {
            o.put("pythonVersion", parsed.optString("pythonVersion", ""));
            o.put("pythonFullVersion", parsed.optString("pythonFullVersion", ""));
            o.put("implementation", parsed.optString("implementation", ""));
            o.put("platform", parsed.optString("platform", ""));
            o.put("machine", parsed.optString("machine", ""));
            o.put("cwd", Io.displayPath(parsed.optString("cwd", work.getAbsolutePath())));
            o.put("executable", parsed.optString("executable", ""));
            JSONArray sysPath = parsed.optJSONArray("sysPath");
            JSONArray sysPathOut = new JSONArray();
            if (sysPath != null) {
                for (int i = 0; i < sysPath.length(); i++) {
                    sysPathOut.put(Io.displayPath(sysPath.optString(i, "")));
                }
            }
            o.put("sysPath", sysPathOut);
            JSONObject env = parsed.optJSONObject("env");
            JSONObject envOut = new JSONObject();
            if (env != null) {
                java.util.Iterator<String> keys = env.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    Object v = env.opt(k);
                    envOut.put(k, v instanceof String
                            ? Io.displayPath((String) v) : v);
                }
            }
            o.put("env", envOut);
        } else {
            // Honest fallback: the bundled interpreter is 3.12, but
            // say plainly that this run did not measure it.
            o.put("pythonVersion", BuildConfig.PY_VERSION);
            o.put("pythonVersionNote", "内置解释器版本，未能实测"
                    + (rawOut[0] != null && !rawOut[0].optBoolean("ok", false)
                            ? "（" + rawOut[0].optString("message", "") + "）" : ""));
            o.put("cwd", work.getAbsolutePath());
            JSONArray sysPath = new JSONArray();
            sysPath.put(RunnerService.sitePackagesPath(ctx));
            sysPath.put(work.getAbsolutePath());
            o.put("sysPath", sysPath);
            o.put("env", new JSONObject());
        }
        o.put("sitePackages", Io.displayPath(RunnerService.sitePackagesPath(ctx)));
        o.put("projectDir", Io.displayPath(snap.optString("projectDir", "")));

        JSONArray abis = new JSONArray();
        if (Build.SUPPORTED_ABIS != null) {
            for (String abi : Build.SUPPORTED_ABIS) abis.put(abi);
        }
        // App/Python native ABI is arm64-v8a even on translated
        // x86 emulators where SUPPORTED_ABIS[0] is x86_64.
        o.put("arch", BuildConfig.APP_ABI);
        o.put("appAbi", BuildConfig.APP_ABI);
        o.put("deviceAbis", abis);
        o.put("abis", abis);
        o.put("device", (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER)
                + " " + (Build.MODEL == null ? "" : Build.MODEL));
        o.put("androidVersion", Build.VERSION.RELEASE == null
                ? "" : Build.VERSION.RELEASE);
        o.put("androidSdk", Build.VERSION.SDK_INT);
        o.put("cpuCores", Runtime.getRuntime().availableProcessors());

        JSONObject memory = new JSONObject();
        try {
            ActivityManager am = (ActivityManager)
                    ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                memory.put("totalBytes", mi.totalMem);
                memory.put("availableBytes", mi.availMem);
                memory.put("lowMemory", mi.lowMemory);
            }
        } catch (Exception ignored) {
        }
        memory.put("jvmMaxBytes", Runtime.getRuntime().maxMemory());
        memory.put("jvmFreeBytes", Runtime.getRuntime().freeMemory());
        o.put("memory", memory);

        JSONObject disk = new JSONObject();
        try {
            StatFs stat = new StatFs(ctx.getFilesDir().getAbsolutePath());
            disk.put("path", ctx.getFilesDir().getAbsolutePath());
            disk.put("totalBytes", stat.getTotalBytes());
            disk.put("availableBytes", stat.getAvailableBytes());
        } catch (Exception ignored) {
        }
        o.put("disk", disk);
        o.put("envDifferences", envDifferences());
        return o.toString();
    }


    /** Desktop-vs-PyNova environment differences table: what does
     *  not work here and what to use instead, so AI/users do not
     *  discover limits by crashing into them. */
    private static JSONArray envDifferences() throws Exception {
        String[][] rows = {
            {"独立 python 进程", "subprocess/os.system 调 python 可用",
             "无独立解释器，终端 python/pip/git 为 127 提示桩",
             "run_python_code/run_python_file、pip_install 工具"},
            {"multiprocessing", "Pool/Process/Queue 可用",
             "线程垫片：Pool/Process/Queue/Value/Manager 可用，非真多进程",
             "直接用 multiprocessing 垫片或 threading"},
            {"GUI", "tkinter/PySide 可用",
             "tkinter 为兼容层（常用控件子集，非桌面 Tk），另有 pynova_gui 原生画布 + matplotlib 存图；无 PySide",
             "tkinter 兼容层/pynova_gui 窗口或 savefig + show_image 回传"},
            {"原生扩展包", "pip 装 pandas 等 wheel",
             "只能装纯 Python wheel，原生包需预置",
             "numpy+csv/openpyxl 等替代，pip_probe 先查"},
            {"终端命令", "完整 shell 工具链",
             "精简 sh，无 wget/git/curl（sqlite3 视设备而定）",
             "requests/urllib、fetch_url 工具、import sqlite3、dulwich Git 工具"},
            {"文件路径", "桌面文件系统",
             "应用私有目录 + 外部存储，临时运行在 cache",
             "项目目录内读写，导出到下载/PyNova"},
            {"stdin/TTY", "真终端交互",
             "非 TTY，input() 走控制台输入",
             "控制台/REPL 内联输入"},
        };
        JSONArray out = new JSONArray();
        for (String[] r : rows) {
            JSONObject row = new JSONObject();
            row.put("item", r[0]);
            row.put("desktop", r[1]);
            row.put("yupy", r[2]);
            row.put("alternative", r[3]);
            out.put(row);
        }
        return out;
    }

    // ---------- persistent REPL session (CAT_TERMINAL) ----------
    // One static session: ServiceConnection + Messenger held across
    // calls so variables/imports survive between repl_send calls.
    // The gate runs once at repl_start; send/close never re-ask.

    private static final Object REPL_LOCK = new Object();
    private static final AtomicInteger REPL_SEQ = new AtomicInteger();
    // Session ctx is the application context (replStart), never an Activity.
    @android.annotation.SuppressLint("StaticFieldLeak")
    private static volatile ReplSession replSession;

    private static final class ReplSession {
        final String id;
        final Context ctx;
        final String workDir;
        final long startedAt = System.currentTimeMillis();
        final Object sendLock = new Object();
        ServiceConnection connection;
        Messenger service;
        Messenger client;
        // Guarded by synchronized(this):
        StringBuilder pending = new StringBuilder();
        StringBuilder sink;
        boolean more;
        int moreEvents;
        boolean dead;
        boolean inputEof;
        long lastOutputAt = System.currentTimeMillis();

        ReplSession(String id, Context ctx, String workDir) {
            this.id = id;
            this.ctx = ctx;
            this.workDir = workDir;
        }
    }

    private static String replStart(Context ctx,
                                    BuiltinTools.ActionConfirmer confirmer)
            throws Exception {
        synchronized (REPL_LOCK) {
            ReplSession existing = replSession;
            if (existing != null && !existing.dead) {
                JSONObject o = okJson();
                o.put("sessionId", existing.id);
                o.put("alreadyActive", true);
                o.put("workDir", existing.workDir);
                o.put("cwd", existing.workDir);
                o.put("note", "已有持久 REPL 会话，直接复用，变量都还在；"
                        + "想重开先 repl_close");
                return o.toString();
            }
            if (existing != null) closeReplLocked(existing);

            JSONObject snap = snapshot(ctx);
            File work = workDir(ctx, snap);
            String denied = gate(ctx, confirmer, "repl_start",
                    AiStore.CAT_TERMINAL, "AI 想启动持久 REPL 会话",
                    "工具：repl_start\n工作目录：" + work.getAbsolutePath()
                            + "\n会话里执行的代码变量会跨次保留，"
                            + "repl_send 不再逐次确认，直到 repl_close。", true);
            if (denied != null) return denied;

            // Static session must not hold an Activity:
            // bind/unbind through the application context
            // (lint StaticFieldLeak; rotation would leak
            // the destroyed activity for the REPL's life).
            final Context appCtx = ctx.getApplicationContext();
            final ReplSession session = new ReplSession(
                    "repl-" + REPL_SEQ.incrementAndGet(), appCtx,
                    work.getAbsolutePath());
            Handler handler = new Handler(Looper.getMainLooper()) {
                @Override
                public void handleMessage(Message msg) {
                    Bundle data = msg.getData();
                    synchronized (session) {
                        if (msg.what == RunnerService.MSG_OUTPUT) {
                            String text = data == null ? ""
                                    : data.getString("text", "");
                            // Prompt chunks are protocol noise, not output.
                            if (!">>> ".equals(text) && !"... ".equals(text)) {
                                if (session.sink != null) {
                                    if (session.sink.length() < 262144) {
                                        session.sink.append(text);
                                    }
                                } else if (session.pending.length() < 65536) {
                                    session.pending.append(text);
                                }
                            }
                            session.lastOutputAt = System.currentTimeMillis();
                        } else if (msg.what == RunnerService.MSG_REPL_MORE) {
                            session.more = data != null
                                    && data.getBoolean("more", false);
                            session.moreEvents++;
                        } else if (msg.what == RunnerService.MSG_INPUT_REQUEST) {
                            // No interactive stdin in a tool REPL: EOF.
                            session.inputEof = true;
                            Message reply = Message.obtain(
                                    null, RunnerService.MSG_INPUT);
                            Bundle b = new Bundle();
                            b.putBoolean("eof", true);
                            reply.setData(b);
                            try {
                                if (session.service != null) {
                                    session.service.send(reply);
                                }
                            } catch (Exception ignored) {}
                        } else if (msg.what == RunnerService.MSG_EXIT) {
                            session.dead = true;
                        }
                        session.notifyAll();
                    }
                }
            };
            session.client = new Messenger(handler);
            final CountDownLatch connected = new CountDownLatch(1);
            session.connection = new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName n, IBinder binder) {
                    session.service = new Messenger(binder);
                    connected.countDown();
                }
                @Override
                public void onServiceDisconnected(ComponentName n) {
                    synchronized (session) {
                        session.dead = true;
                        session.notifyAll();
                    }
                }
            };
            boolean bound = appCtx.bindService(
                    new Intent(appCtx, RunnerService.class),
                    session.connection, Context.BIND_AUTO_CREATE);
            if (!bound) {
                return errorJson("runner_unavailable", "无法启动 Python 运行进程");
            }
            replSession = session;
            try {
                if (!connected.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Python 运行进程连接超时");
                }
                Message start = Message.obtain(null, RunnerService.MSG_REPL_START);
                start.replyTo = session.client;
                Bundle b = new Bundle();
                b.putString("workDir", work.getAbsolutePath());
                b.putString("sitePackages", RunnerService.sitePackagesPath(ctx));
                b.putInt("ompThreads", new Prefs(ctx).ompThreads());
                b.putString("interpreterName", new Prefs(ctx).interpreterName());
                start.setData(b);
                session.service.send(start);
                long deadline = System.currentTimeMillis() + 15000;
                synchronized (session) {
                    while (session.moreEvents < 1 && !session.dead
                            && System.currentTimeMillis() < deadline) {
                        session.wait(200);
                    }
                    if (session.moreEvents < 1) {
                        throw new IllegalStateException(session.dead
                                ? "REPL 进程已退出" : "REPL 启动超时");
                    }
                }
            } catch (Exception e) {
                closeReplLocked(session);
                return errorJson("repl_start_failed",
                        "启动 REPL 失败：" + e.getMessage());
            }
            String banner;
            synchronized (session) {
                banner = session.pending.toString();
                session.pending.setLength(0);
            }
            banner = banner.replaceAll(">>>\\s*$", "").trim();
            JSONObject o = okJson();
            o.put("sessionId", session.id);
            o.put("alreadyActive", false);
            o.put("workDir", session.workDir);
            o.put("cwd", session.workDir);
            o.put("banner", banner);
            o.put("note", "用 repl_send 发代码，变量跨次保留；用完 repl_close。"
                    + "REPL 开着时其他后台运行工具会拒绝（会杀掉会话）");
            return o.toString();
        }
    }

    private static String replSend(String code, int timeoutSeconds)
            throws Exception {
        ReplSession session = replSession;
        if (session == null || session.dead) {
            if (session != null) {
                synchronized (REPL_LOCK) {
                    if (replSession == session) closeReplLocked(session);
                }
            }
            return errorJson("no_repl_session",
                    "没有活着的 REPL 会话，先 repl_start");
        }
        String text = code == null ? "" : code;
        if (text.length() > MAX_CODE_CHARS) {
            return errorJson("too_large", "代码超过 " + MAX_CODE_CHARS + " 字符上限");
        }
        int timeout = clampTimeout(timeoutSeconds);
        synchronized (session.sendLock) {
            long started = System.currentTimeMillis();
            long deadline = started + timeout * 1000L;
            StringBuilder sink = new StringBuilder();
            synchronized (session) {
                if (session.pending.length() > 0) {
                    sink.append(session.pending);
                    session.pending.setLength(0);
                }
                session.sink = sink;
                session.inputEof = false;
            }
            boolean more = false;
            boolean timedOut = false;
            try {
                String[] lines = text.isEmpty()
                        ? new String[]{""} : text.split("\n", -1);
                int count = lines.length;
                // A trailing newline is not an extra blank line.
                if (count > 1 && lines[count - 1].isEmpty()
                        && text.endsWith("\n")) {
                    count--;
                }
                for (int i = 0; i < count; i++) {
                    String line = lines[i].endsWith("\r")
                            ? lines[i].substring(0, lines[i].length() - 1)
                            : lines[i];
                    Boolean result = replSendLine(session, line, deadline);
                    if (result == null) {
                        timedOut = true;
                        break;
                    }
                    more = result;
                }
                // Complete indented block without its closing blank
                // line (def/if/for body): flush it so it executes.
                // A bare "def f():" or bracket continuation keeps
                // more=true for the next repl_send instead.
                String lastNonEmpty = "";
                for (int i = count - 1; i >= 0; i--) {
                    if (!lines[i].trim().isEmpty()) {
                        lastNonEmpty = lines[i];
                        break;
                    }
                }
                boolean indentedBody = lastNonEmpty.startsWith(" ")
                        || lastNonEmpty.startsWith("\t");
                int flushes = 0;
                while (!timedOut && more && indentedBody && flushes < 2) {
                    Boolean result = replSendLine(session, "", deadline);
                    if (result == null) {
                        timedOut = true;
                        break;
                    }
                    more = result;
                    flushes++;
                }
                // Let trailing async prints land: wait for 150ms of
                // output silence, still inside the deadline.
                if (!timedOut && !session.dead) {
                    synchronized (session) {
                        while (System.currentTimeMillis() < deadline
                                && System.currentTimeMillis()
                                        - session.lastOutputAt < 150) {
                            session.wait(50);
                        }
                    }
                }
            } finally {
                synchronized (session) {
                    session.sink = null;
                }
            }
            String output = sink.toString();
            boolean eof;
            synchronized (session) {
                eof = session.inputEof;
            }
            if (session.dead) {
                JSONObject o = new JSONObject();
                o.put("ok", false);
                o.put("error", "repl_died");
                o.put("message", "REPL 进程已退出（可能执行了 exit/os._exit），"
                        + "变量已丢失，需要时重新 repl_start");
                o.put("sessionId", session.id);
                o.put("cwd", session.workDir);
                putRunOutput(o, null, output, MAX_OUTPUT);
                if (eof) {
                    o.put("inputEof", true);
                    o.put("note", "REPL 内 input() 没有 stdin，已按 EOF 处理（抛 EOFError）；"
                            + "需要输入时改用 run_python_code 并传 stdin 参数");
                }
                synchronized (REPL_LOCK) {
                    if (replSession == session) closeReplLocked(session);
                }
                return o.toString();
            }
            if (timedOut) {
                JSONObject o = new JSONObject();
                o.put("ok", false);
                o.put("error", "timeout");
                o.put("message", "REPL 执行超过 " + timeout + " 秒未返回；最后输出行："
                        + (lastOutputLine(output).isEmpty()
                                ? "（无输出）" : lastOutputLine(output))
                        + "。会话可能还在跑，稍后 repl_send 空 code 看结果，"
                        + "或 repl_close 杀掉重开");
                o.put("sessionId", session.id);
                o.put("cwd", session.workDir);
                putRunOutput(o, null, output, MAX_OUTPUT);
                o.put("more", more);
                o.put("timedOut", true);
                if (eof) o.put("inputEof", true);
                return o.toString();
            }
            JSONObject o = okJson();
            o.put("sessionId", session.id);
            o.put("cwd", session.workDir);
            putRunOutput(o, null, output, MAX_OUTPUT);
            o.put("more", more);
            if (eof) {
                o.put("inputEof", true);
                o.put("note", "REPL 内 input() 没有 stdin，已按 EOF 处理（抛 EOFError）；"
                        + "需要输入时改用 run_python_code 并传 stdin 参数");
            } else if (more) {
                o.put("note", "还在等续行（块没写完或括号没闭合），"
                        + "继续 repl_send 剩余行，空 code 可结束块");
            }
            o.put("durationMs", System.currentTimeMillis() - started);
            return o.toString();
        }
    }

    /** Sends one line and waits for its MSG_REPL_MORE. Returns the
     *  more flag, or null on timeout/death. */
    private static Boolean replSendLine(ReplSession session, String line,
                                        long deadline) throws Exception {
        int before;
        synchronized (session) {
            before = session.moreEvents;
        }
        if (session.service == null || session.dead) return null;
        Message msg = Message.obtain(null, RunnerService.MSG_REPL_LINE);
        msg.replyTo = session.client;
        Bundle b = new Bundle();
        b.putString("line", line);
        msg.setData(b);
        session.service.send(msg);
        synchronized (session) {
            while (session.moreEvents <= before && !session.dead
                    && System.currentTimeMillis() < deadline) {
                session.wait(100);
            }
            if (session.moreEvents <= before) return null;
            return session.more;
        }
    }

    private static String replClose() throws Exception {
        synchronized (REPL_LOCK) {
            ReplSession session = replSession;
            if (session == null) {
                JSONObject o = okJson();
                o.put("closed", false);
                o.put("note", "本来就没有 REPL 会话");
                return o.toString();
            }
            long age = System.currentTimeMillis() - session.startedAt;
            String id = session.id;
            closeReplLocked(session);
            JSONObject o = okJson();
            o.put("closed", true);
            o.put("sessionId", id);
            o.put("sessionAgeMs", age);
            return o.toString();
        }
    }

    /** Caller holds REPL_LOCK. MSG_STOP kills the :run process. */
    private static void closeReplLocked(ReplSession session) {
        if (replSession == session) replSession = null;
        synchronized (session) {
            session.dead = true;
            session.notifyAll();
        }
        try {
            if (session.service != null) {
                Message stop = Message.obtain(null, RunnerService.MSG_STOP);
                stop.replyTo = session.client;
                session.service.send(stop);
            }
        } catch (Exception ignored) {}
        try {
            if (session.connection != null) {
                session.ctx.unbindService(session.connection);
            }
        } catch (Exception ignored) {}
    }

    // ---------- long-running process sessions (CAT_TERMINAL) ----------

    private static final ConcurrentHashMap<String, ProcSession> PROCESSES =
            new ConcurrentHashMap<>();
    private static final AtomicInteger PROC_SEQ = new AtomicInteger();

    private static final class ProcSession {
        final String id;
        final String command;
        final String cwd;
        final Process process;
        final long startedAt = System.currentTimeMillis();
        // Guarded by synchronized(this):
        final StringBuilder buffer = new StringBuilder();
        // stderr kept separately as well as merged into buffer, so
        // poll_process can report it explicitly (stub failures are
        // stderr + exit 127, recognisable without parsing output).
        final StringBuilder errBuffer = new StringBuilder();
        long baseOffset;
        long lastPollOffset;
        long errBaseOffset;
        long lastPollErrOffset;

        ProcSession(String id, String command, String cwd, Process process) {
            this.id = id;
            this.command = command;
            this.cwd = cwd;
            this.process = process;
        }

        Integer exitCodeOrNull() {
            try {
                return process.exitValue();
            } catch (IllegalThreadStateException stillRunning) {
                return null;
            }
        }
    }

    private static String startProcess(Context ctx,
                                       BuiltinTools.ActionConfirmer confirmer,
                                       String command, String stdin)
            throws Exception {
        if (command == null || command.trim().isEmpty()) {
            return errorJson("missing_arg", "缺少命令");
        }
        String cmd = command.trim();
        JSONObject snap = snapshot(ctx);
        Prefs prefs = new Prefs(ctx);
        List<String> protectedRoots = new ArrayList<>();
        protectedRoots.add(ctx.getFilesDir().getAbsolutePath());
        protectedRoots.add(prefs.projectsDir().getAbsolutePath());
        String projectDir = snap.optString("projectDir", "");
        if (!projectDir.isEmpty()) protectedRoots.add(projectDir);
        String danger = BuiltinTools.dangerousCommandReason(cmd, protectedRoots);
        if (danger != null) {
            return errorJson("dangerous_command",
                    "危险命令已被拒绝（任何权限等级都不执行）：" + danger);
        }
        File work = workDir(ctx, snap);
        String denied = gate(ctx, confirmer, "start_process",
                AiStore.CAT_TERMINAL, "AI 想启动后台长任务",
                "工具：start_process\n命令：" + cmd
                        + "\n工作目录：" + work.getAbsolutePath()
                        + (stdin == null ? ""
                                : "\n标准输入：" + stdin.length() + " 字符")
                        + "\n后台长跑，用 poll_process 看输出、kill_process 终止。",
                true);
        if (denied != null) return denied;

        String shell = prefs.shellPath();
        if (shell == null || !new File(shell).exists()) shell = "/system/bin/sh";
        ProcessBuilder pb = new ProcessBuilder(shell, "-c", rewriteEchoDashE(cmd));
        pb.directory(work);
        pb.redirectErrorStream(false);
        pb.environment().put("TERM", "xterm-256color");
        pb.environment().put("HOME", ctx.getFilesDir().getAbsolutePath());
        pb.environment().put("PYTHONPATH", RunnerService.sitePackagesPath(ctx));
        File bin = ensureWrapperBin(ctx);
        String oldPath = pb.environment().get("PATH");
        pb.environment().put("PATH", bin.getAbsolutePath() + ":"
                + (oldPath == null || oldPath.isEmpty()
                        ? "/system/bin:/system/xbin" : oldPath));
        if (prefs.ompThreads() > 0) {
            pb.environment().put("OMP_NUM_THREADS",
                    String.valueOf(prefs.ompThreads()));
        }
        Process process = pb.start();
        // Stdin: provided -> feed then close (EOF); absent -> keep
        // open for interactive write_stdin.
        if (stdin != null) {
            Thread feeder = new Thread(() -> {
                try (java.io.OutputStream out = process.getOutputStream()) {
                    if (!stdin.isEmpty()) {
                        out.write(stdin.getBytes(StandardCharsets.UTF_8));
                        out.flush();
                    }
                } catch (Exception ignored) {
                }
            });
            feeder.setDaemon(true);
            feeder.start();
        }
        final ProcSession session = new ProcSession(
                "proc-" + PROC_SEQ.incrementAndGet(), cmd,
                work.getAbsolutePath(), process);
        // Two readers: stdout and stderr separately (no pipe
        // deadlock), both also merged into the combined buffer.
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
                        synchronized (session) {
                            session.buffer.append(buf, 0, n);
                            if (session.buffer.length() > 262144) {
                                int drop = session.buffer.length() - 131072;
                                session.buffer.delete(0, drop);
                                session.baseOffset += drop;
                            }
                            if (isErr) {
                                session.errBuffer.append(buf, 0, n);
                                if (session.errBuffer.length() > 131072) {
                                    int drop = session.errBuffer.length()
                                            - 65536;
                                    session.errBuffer.delete(0, drop);
                                    session.errBaseOffset += drop;
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            });
            reader.setDaemon(true);
            reader.start();
        }
        PROCESSES.put(session.id, session);
        pruneProcesses();
        JSONObject o = okJson();
        o.put("id", session.id);
        o.put("command", cmd);
        o.put("cwd", session.cwd);
        o.put("running", session.exitCodeOrNull() == null);
        o.put("stdinProvided", stdin != null);
        o.put("startedAt", session.startedAt);
        o.put("note", "用 poll_process(id) 看新输出，kill_process(id) 终止");
        String stubNote = ShellStubs.stubNoteFor(cmd);
        if (stubNote != null) o.put("stubNote", stubNote);
        return o.toString();
    }

    private static String writeStdin(String id, String text, boolean close)
            throws Exception {
        ProcSession session = id == null ? null : PROCESSES.get(id.trim());
        if (session == null) {
            return errorJson("no_such_process",
                    "没有这个长任务会话：" + id);
        }
        if (session.exitCodeOrNull() != null) {
            return errorJson("process_exited", "进程已退出，无法再写 stdin");
        }
        try {
            java.io.OutputStream out = session.process.getOutputStream();
            if (text != null && !text.isEmpty()) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            out.flush();
            if (close) out.close();
        } catch (Exception e) {
            return errorJson("stdin_closed",
                    "stdin 已关闭或写入失败：" + e.getMessage()
                            + "（start_process 传了 stdin 时喂完即关闭；"
                            + "交互输入请不要传 stdin）");
        }
        JSONObject o = okJson();
        o.put("id", session.id);
        o.put("written", text == null ? 0 : text.length());
        o.put("closed", close);
        o.put("running", session.exitCodeOrNull() == null);
        return o.toString();
    }

    private static void pruneProcesses() {
        if (PROCESSES.size() <= 20) return;
        List<ProcSession> finished = new ArrayList<>();
        for (ProcSession s : PROCESSES.values()) {
            if (s.exitCodeOrNull() != null) finished.add(s);
        }
        finished.sort(Comparator.comparingLong(s -> s.startedAt));
        for (ProcSession s : finished) {
            if (PROCESSES.size() <= 20) break;
            PROCESSES.remove(s.id);
        }
    }

    private static String pollProcess(String id, int offset) throws Exception {
        ProcSession session = id == null ? null : PROCESSES.get(id.trim());
        if (session == null) {
            return errorJson("no_such_process",
                    "没有这个长任务会话：" + id + "（可能已清理或 App 重启过）");
        }
        JSONObject o = okJson();
        synchronized (session) {
            long want = offset >= 0 ? offset : session.lastPollOffset;
            long start = Math.max(want, session.baseOffset);
            long total = session.baseOffset + session.buffer.length();
            if (start > total) start = total;
            int from = (int) (start - session.baseOffset);
            String available = session.buffer.substring(from);
            String out = available;
            if (available.length() > 20000) {
                // Cut on a whole line; the rest stays for next poll
                // (nextOffset only advances past what we returned).
                int cut = available.lastIndexOf('\n', 20000);
                out = cut > 0 ? available.substring(0, cut + 1)
                        : available.substring(0, 20000);
            }
            long nextOffset = start + out.length();
            session.lastPollOffset = Math.max(session.lastPollOffset, nextOffset);
            int totalLines = splitOutputLines(available).length;
            int returnedLines = splitOutputLines(out).length;
            o.put("output", out);
            o.put("offset", start);
            o.put("nextOffset", nextOffset);
            o.put("totalOutputChars", total);
            o.put("totalLines", totalLines);
            o.put("omittedLines", Math.max(0, totalLines - returnedLines));
            o.put("lastOutputLine", lastOutputLine(out));
            o.put("truncated", out.length() < available.length()
                    || want < session.baseOffset);
            if (want < session.baseOffset) {
                o.put("note", "更早的输出已被滚动丢弃，从 offset=" + start + " 起返回");
            }
            long errStart = Math.max(session.lastPollErrOffset,
                    session.errBaseOffset);
            long errTotal = session.errBaseOffset
                    + session.errBuffer.length();
            if (errStart > errTotal) errStart = errTotal;
            String errAvailable = session.errBuffer.substring(
                    (int) (errStart - session.errBaseOffset));
            String errOut = errAvailable.length() > 20000
                    ? errAvailable.substring(0, 20000) : errAvailable;
            session.lastPollErrOffset = errStart + errOut.length();
            o.put("stderr", errOut);
            o.put("stderrTruncated",
                    errOut.length() < errAvailable.length());
        }
        Integer exit = session.exitCodeOrNull();
        o.put("id", session.id);
        o.put("command", session.command);
        o.put("cwd", session.cwd);
        o.put("running", exit == null);
        o.put("exitCode", exit == null ? JSONObject.NULL : exit);
        o.put("success", exit != null && exit == 0);
        if (exit != null && exit != 0) {
            o.put("message", "命令以非 0 退出码 " + exit
                    + " 结束，stderr 见 stderr 字段");
        }
        o.put("durationMs", System.currentTimeMillis() - session.startedAt);
        return o.toString();
    }

    private static String killProcess(String id) throws Exception {
        ProcSession session = id == null ? null : PROCESSES.get(id.trim());
        if (session == null) {
            return errorJson("no_such_process",
                    "没有这个长任务会话：" + id + "（可能已清理或 App 重启过）");
        }
        Integer exit = session.exitCodeOrNull();
        JSONObject o = okJson();
        o.put("id", session.id);
        o.put("command", session.command);
        if (exit != null) {
            o.put("killed", false);
            o.put("alreadyFinished", true);
            o.put("running", false);
            o.put("exitCode", exit);
            return o.toString();
        }
        session.process.destroy();
        long deadline = System.currentTimeMillis() + 2000;
        while (System.currentTimeMillis() < deadline) {
            exit = session.exitCodeOrNull();
            if (exit != null) break;
            Thread.sleep(100);
        }
        if (exit == null) {
            session.process.destroy();
            Thread.sleep(300);
            exit = session.exitCodeOrNull();
        }
        o.put("killed", true);
        o.put("running", exit == null);
        o.put("exitCode", exit == null ? JSONObject.NULL : exit);
        if (exit == null) {
            o.put("note", "已发终止信号但进程还没退出（子进程可能还在），"
                    + "稍后 poll_process 再看");
        }
        return o.toString();
    }

    // ---------- pip: probe / install log / requirements ----------

    private static String installedVersion(PipCore pip, String name) {
        JSONObject entry = pip.loadMeta().optJSONObject(PipCore.normalize(name));
        return entry == null ? "" : entry.optString("version", "");
    }

    private static boolean releaseHasPureWheel(JSONArray files) {
        if (files == null) return false;
        for (int i = 0; i < files.length(); i++) {
            JSONObject u = files.optJSONObject(i);
            if (u != null && !u.optBoolean("yanked")
                    && "bdist_wheel".equals(u.optString("packagetype"))
                    && u.optString("filename", "").endsWith("-none-any.whl")) {
                return true;
            }
        }
        return false;
    }

    /** CAT_READ: candidate versions, pure wheel, dependency pre-check. */
    private static String pipProbe(Context ctx, String name, String version)
            throws Exception {
        String pkg = name == null ? "" : name.trim();
        if (!validPackageName(pkg)) {
            return errorJson("bad_package", "包名不合法：" + name);
        }
        String want = version == null ? "" : version.trim();
        if (!want.isEmpty() && !validVersion(want)) {
            return errorJson("bad_version", "版本号不合法：" + version);
        }
        PipCore pip = new PipCore(ctx);
        JSONObject o = okJson();
        o.put("package", pkg);
        o.put("source", pip.sourceName());
        o.put("sourceUrl", pip.sourceUrl());
        String installed = installedVersion(pip, pkg);
        o.put("alreadyInstalled", !installed.isEmpty());
        if (!installed.isEmpty()) o.put("installedVersion", installed);
        if (PipCore.BUILTIN.contains(PipCore.normalize(pkg))) {
            o.put("builtin", true);
            o.put("installable", true);
            o.put("installedVersion", PipCore.builtinVersion(pkg));
            o.put("verdict", pkg + " " + PipCore.builtinVersion(pkg)
                    + " 已随 App 预置，可直接 import，不用安装");
            o.put("blockers", new JSONArray());
            return o.toString();
        }
        o.put("builtin", false);
        JSONObject json;
        try {
            json = pip.fetchJson(pkg);
        } catch (Exception e) {
            return errorJson("pip_probe_failed", "查询 " + pkg + " 失败："
                    + PipCore.friendlyError(e));
        }
        JSONObject info = json.optJSONObject("info");
        if (info == null) info = new JSONObject();
        String latest = info.optString("version", "");
        String candidate = want.isEmpty() ? latest : want;
        o.put("latestVersion", latest);
        o.put("candidateVersion", candidate);
        o.put("summary", info.optString("summary", ""));
        o.put("requiresPython", info.optString("requires_python", ""));

        JSONObject releases = json.optJSONObject("releases");
        boolean pureWheel;
        if (candidate.equals(latest)) {
            pureWheel = pip.findPureWheel(json) != null;
        } else {
            pureWheel = releases != null
                    && releaseHasPureWheel(releases.optJSONArray(candidate));
        }
        o.put("pureWheel", pureWheel);
        boolean sdist = false;
        if (!pureWheel) {
            JSONArray urls = json.optJSONArray("urls");
            if (urls != null) {
                for (int i = 0; i < urls.length(); i++) {
                    JSONObject u = urls.optJSONObject(i);
                    if (u != null && !u.optBoolean("yanked")
                            && "sdist".equals(u.optString("packagetype"))) {
                        sdist = true;
                        break;
                    }
                }
            }
        }
        o.put("sdist", sdist);

        JSONArray candidates = new JSONArray();
        if (releases != null) {
            List<String> versions = new ArrayList<>();
            java.util.Iterator<String> keys = releases.keys();
            while (keys.hasNext()) versions.add(keys.next());
            versions.sort((a, b) -> PipCore.compareVersion(b, a));
            for (int i = 0; i < Math.min(12, versions.size()); i++) {
                String v = versions.get(i);
                JSONObject entry = new JSONObject();
                entry.put("version", v);
                entry.put("pureWheel",
                        releaseHasPureWheel(releases.optJSONArray(v)));
                candidates.put(entry);
            }
        }
        o.put("candidateVersions", candidates);

        JSONArray blockers = new JSONArray();
        if (!pureWheel && sdist) {
            o.put("alternative", "只有源码包（sdist）：纯 Python 源码可直接"
                    + "源码安装；若含原生扩展会在安装时明确报错。");
        } else if (!pureWheel) {
            String alt = PipCore.nativeAlternative(pkg);
            blockers.put(pkg + " " + candidate
                    + " 没有纯 Python wheel（原生包需打包预置，装不了）"
                    + (alt.isEmpty() ? "" : "。" + alt));
            o.put("alternative", alt.isEmpty()
                    ? "替代：找纯 Python 实现的同类库，或用标准库/已预置的 "
                            + "numpy、pillow、matplotlib 完成同样功能。"
                    : alt);
        }
        JSONArray deps = new JSONArray();
        JSONArray requiresDist = info.optJSONArray("requires_dist");
        int probed = 0;
        if (requiresDist != null) {
            for (int i = 0; i < requiresDist.length() && probed < 20; i++) {
                String req = requiresDist.optString(i, "").trim();
                if (req.isEmpty()) continue;
                JSONObject dep = new JSONObject();
                dep.put("requirement", req);
                String marker = "";
                int semi = req.indexOf(';');
                if (semi >= 0) marker = req.substring(semi + 1).trim();
                Matcher m = Pattern.compile("^\\s*([A-Za-z0-9_.-]+)")
                        .matcher(req);
                String depName = m.find() ? m.group(1) : "";
                dep.put("name", depName);
                if (marker.contains("extra ==") || marker.contains("extra==")) {
                    dep.put("status", "skipped");
                    dep.put("note", "可选 extra 依赖，默认不装");
                    deps.put(dep);
                    continue;
                }
                if ((marker.contains("sys_platform") || marker.contains("platform_system"))
                        && (marker.contains("win") || marker.contains("Windows")
                                || marker.contains("darwin"))) {
                    dep.put("status", "skipped");
                    dep.put("note", "其他平台的依赖，本机不装");
                    deps.put(dep);
                    continue;
                }
                probed++;
                if (PipCore.BUILTIN.contains(PipCore.normalize(depName))) {
                    dep.put("status", "builtin");
                    dep.put("pureWheel", true);
                    dep.put("installedVersion",
                            PipCore.builtinVersion(depName));
                    dep.put("note", "已预置");
                } else {
                    String depInstalled = installedVersion(pip, depName);
                    if (!depInstalled.isEmpty()) {
                        dep.put("status", "installed");
                        dep.put("installedVersion", depInstalled);
                        dep.put("pureWheel", true);
                    } else {
                        try {
                            JSONObject depJson = pip.fetchJson(depName);
                            boolean depPure = pip.findPureWheel(depJson) != null;
                            dep.put("pureWheel", depPure);
                            dep.put("status", depPure ? "pure" : "native");
                            if (!depPure) {
                                String depAlt =
                                        PipCore.nativeAlternative(depName);
                                blockers.put("依赖 " + depName
                                        + " 没有纯 Python wheel，装包时会跳过，"
                                        + "相关功能可能不可用"
                                        + (depAlt.isEmpty()
                                                ? "" : "。" + depAlt));
                            }
                        } catch (Exception e) {
                            dep.put("status", "unknown");
                            dep.put("pureWheel", JSONObject.NULL);
                            dep.put("note", "查询失败："
                                    + PipCore.friendlyError(e));
                        }
                    }
                }
                deps.put(dep);
            }
        }
        o.put("dependencies", deps);
        if (!candidate.equals(latest)) {
            o.put("dependenciesNote", "依赖按最新版 " + latest
                    + " 的元数据预检，指定版本 " + candidate + " 的依赖可能不同");
        }
        boolean installable = pureWheel || sdist;
        o.put("installable", installable);
        o.put("blockers", blockers);
        o.put("verdict", !pureWheel && sdist
                ? pkg + " " + candidate
                        + " 可尝试源码安装：只有 sdist，纯 Python 源码"
                        + "可装，含原生扩展则安装时报错"
                : !pureWheel
                ? pkg + " " + candidate + " 装不了：没有纯 Python wheel。"
                        + o.optString("alternative", "")
                : blockers.length() == 0
                        ? pkg + " " + candidate + " 可装：有纯 wheel，依赖也都能装"
                        : pkg + " " + candidate + " 本体可装，但有依赖风险，见 blockers");
        return o.toString();
    }

    private static String joinLog(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        synchronized (lines) {
            for (String line : lines) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(line);
            }
        }
        String log = sb.toString();
        if (log.length() > 60000) {
            log = log.substring(0, 30000) + "\n…（日志过长已截断）…\n"
                    + log.substring(log.length() - 30000);
        }
        return log;
    }

    /** CAT_PIP: install with the full progress log in the result. */
    private static String pipInstallLog(Context ctx,
                                        BuiltinTools.ActionConfirmer confirmer,
                                        String name, String version)
            throws Exception {
        String pkg = name == null ? "" : name.trim();
        if (!validPackageName(pkg)) {
            return errorJson("bad_package", "包名不合法：" + name);
        }
        String ver = version == null ? "" : version.trim();
        if (!ver.isEmpty() && !validVersion(ver)) {
            return errorJson("bad_version", "版本号不合法：" + version);
        }
        PipCore pip = new PipCore(ctx);
        String denied = gate(ctx, confirmer, "pip_install_log", AiStore.CAT_PIP,
                "AI 想安装 pip 包",
                "工具：pip_install_log\n安装：" + pkg
                        + (ver.isEmpty() ? "（最新纯 Python 版）" : "==" + ver)
                        + "\n来源：" + pip.sourceName() + "（" + pip.sourceUrl() + "）",
                true);
        if (denied != null) return denied;
        List<String> progress = new ArrayList<>();
        List<String> notes;
        try {
            notes = pip.install(pkg, ver.isEmpty() ? null : ver, progress::add);
        } catch (Exception e) {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", "pip_failed");
            o.put("message", "安装 " + pkg + " 失败：" + PipCore.friendlyError(e));
            String alt = PipCore.nativeAlternative(pkg);
            if (!alt.isEmpty()) o.put("alternative", alt);
            o.put("package", pkg);
            if (!ver.isEmpty()) o.put("version", ver);
            o.put("source", pip.sourceName());
            o.put("log", joinLog(progress));
            return o.toString();
        }
        List<String> logLines = new ArrayList<>(progress);
        logLines.addAll(notes);
        JSONObject o = okJson();
        o.put("installed", true);
        o.put("package", pkg);
        String installed = installedVersion(pip, pkg);
        o.put("version", !installed.isEmpty() ? installed : ver);
        o.put("builtin", PipCore.BUILTIN.contains(PipCore.normalize(pkg)));
        o.put("source", pip.sourceName());
        JSONArray notesArr = new JSONArray();
        for (String note : notes) notesArr.put(note);
        o.put("notes", notesArr);
        o.put("log", joinLog(logLines));
        JSONObject verify = verifyImportAfterInstall(ctx, pkg);
        o.put("importVerify", verify);
        if (!verify.optBoolean("importable", false)) {
            o.put("warning", "安装完成但导入校验未通过，见 importVerify");
        }
        return o.toString();
    }

    /** CAT_PIP, one gate for the whole file. */
    private static String pipInstallRequirements(
            Context ctx, BuiltinTools.ActionConfirmer confirmer, String path)
            throws Exception {
        JSONObject snap = snapshot(ctx);
        File file = (path == null || path.trim().isEmpty())
                ? new File(workDir(ctx, snap), "requirements.txt")
                : resolvePath(ctx, snap, path);
        if (!isAllowedPath(ctx, snap, file)) {
            return errorJson("outside_project", "不允许访问项目外文件 " + path);
        }
        if (!file.isFile()) {
            return errorJson("not_found", "文件不存在：" + file.getAbsolutePath());
        }
        // vc376: shared parser (continuations/comments/--hash)
        List<String> wanted = PipCore.requirementLines(Io.read(file, 1024L * 1024)) /*vc380*/;
        StringBuilder preview = new StringBuilder();
        for (int i = 0; i < Math.min(10, wanted.size()); i++) {
            preview.append("\n").append(wanted.get(i));
        }
        if (wanted.size() > 10) {
            preview.append("\n…共 ").append(wanted.size()).append(" 行");
        }
        PipCore pip = new PipCore(ctx);
        String denied = gate(ctx, confirmer, "pip_install_requirements",
                AiStore.CAT_PIP, "AI 想按 requirements.txt 装包",
                "工具：pip_install_requirements\n文件：" + file.getAbsolutePath()
                        + "\n来源：" + pip.sourceName() + "（" + pip.sourceUrl() + "）"
                        + preview, true);
        if (denied != null) return denied;

        JSONArray results = new JSONArray();
        List<String> fullLog = new ArrayList<>();
        int okCount = 0;
        int failCount = 0;
        int skipCount = 0;
        for (String line : wanted) {
            JSONObject result = new JSONObject();
            result.put("line", line);
            if (line.startsWith("-") || line.contains("://")
                    || line.startsWith("git+")) {
                result.put("ok", false);
                result.put("skipped", true);
                result.put("message", "不支持的行（选项/URL/VCS），已跳过");
                results.put(result);
                skipCount++;
                fullLog.add("跳过：" + line);
                continue;
            }
            // vc376: PipCore's own parser (spaced specs like
            // "flask >= 2, < 3" parse here; the old regex
            // skipped them as unparseable).
            String pkg = PipCore.parseDep(line).name;
            if (pkg.isEmpty() || !validPackageName(pkg)) {
                result.put("ok", false);
                result.put("skipped", true);
                result.put("message", "解析不了这一行，已跳过");
                results.put(result);
                skipCount++;
                fullLog.add("跳过（解析不了）：" + line);
                continue;
            }
            result.put("name", pkg);
            List<String> progress = new ArrayList<>();
            fullLog.add("=== " + line + " ===");
            try {
                // vc376: whole line to PipCore so the environment
                // marker, full version spec (flask<2 must not get
                // the latest 3.x) and extras are honoured -- this
                // path used to install win32-only lines and ignore
                // every constraint except an == pin.
                List<String> notes = pip.install(line, progress::add);
                for (String n : notes) {
                    if (n.contains("不适用于当前环境")) {
                        result.put("skipped", true);
                        result.put("message", n);
                    }
                }
                List<String> logLines = new ArrayList<>(progress);
                logLines.addAll(notes);
                if (result.optBoolean("skipped")) {
                    result.put("ok", false);
                    result.put("log", joinLog(logLines));
                    fullLog.addAll(logLines);
                    skipCount++;
                    results.put(result);
                    continue;
                }
                result.put("ok", true);
                String installed = installedVersion(pip, pkg);
                if (!installed.isEmpty()) result.put("installedVersion", installed);
                result.put("log", joinLog(logLines));
                JSONObject verify = verifyImportAfterInstall(ctx, pkg);
                result.put("importVerify", verify);
                if (!verify.optBoolean("importable", false)) {
                    result.put("warning",
                            "安装完成但导入校验未通过，见 importVerify");
                }
                fullLog.addAll(logLines);
                okCount++;
            } catch (Exception e) {
                result.put("ok", false);
                result.put("message", PipCore.friendlyError(e));
                result.put("log", joinLog(progress));
                fullLog.addAll(progress);
                fullLog.add("失败：" + PipCore.friendlyError(e));
                failCount++;
            }
            results.put(result);
        }
        JSONObject o = okJson();
        o.put("path", file.getAbsolutePath());
        o.put("source", pip.sourceName());
        o.put("results", results);
        o.put("installedCount", okCount);
        o.put("failedCount", failCount);
        o.put("skippedCount", skipCount);
        o.put("log", joinLog(fullLog));
        if (results.length() == 0) o.put("note", "requirements.txt 里没有要装的行");
        return o.toString();
    }

    /** CAT_READ; save=true additionally gates as CAT_PIP. */
    private static String exportRequirements(
            Context ctx, BuiltinTools.ActionConfirmer confirmer, boolean save)
            throws Exception {
        PipCore pip = new PipCore(ctx);
        JSONArray packages = new JSONArray();
        JSONArray builtinExcluded = new JSONArray();
        StringBuilder text = new StringBuilder();
        for (String[] row : pip.listInstalled()) {
            String version = row.length > 1 ? row[1] : "";
            if ("内置".equals(version) || "已禁用".equals(version)
                    || "库包".equals(version) || version.isEmpty()) {
                builtinExcluded.put(row[0]);
                continue;
            }
            JSONObject entry = new JSONObject();
            entry.put("name", row[0]);
            entry.put("version", version);
            packages.put(entry);
            text.append(row[0]).append("==").append(version).append('\n');
        }
        JSONObject o = okJson();
        o.put("requirements", text.toString());
        o.put("count", packages.length());
        o.put("packages", packages);
        o.put("builtinExcluded", builtinExcluded);
        o.put("saved", false);
        if (save) {
            File target = new File(workDir(ctx, snapshot(ctx)), "requirements.txt");
            String denied = gate(ctx, confirmer, "export_requirements",
                    AiStore.CAT_PIP, "AI 想保存 requirements.txt",
                    "工具：export_requirements\n写入：" + target.getAbsolutePath()
                            + "\n内容：" + packages.length() + " 个包（name==version）",
                    true);
            if (denied != null) return denied;
            Io.write(target, text.toString());
            o.put("saved", true);
            o.put("path", target.getAbsolutePath());
        }
        if (packages.length() == 0) {
            o.put("note", "还没有 pip 安装的包（预装包不计入清单）");
        }
        return o.toString();
    }

    // ---------- pip backup / rollback / uninstall-with-backup ----------

    private static boolean isInside(File root, File file) {
        try {
            String rootPath = root.getCanonicalPath();
            String path = file.getCanonicalPath();
            return path.equals(rootPath)
                    || path.startsWith(rootPath + File.separator);
        } catch (Exception e) {
            return false;
        }
    }

    private static long copyFile(File src, File dst) throws Exception {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        long total = 0;
        try (InputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                total += n;
            }
        }
        return total;
    }

    private static File backupsRoot(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "pip_backups");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /** Copies the installed package files to
     *  filesDir/pip_backups/<name>-<version>/ (files/ + meta.json).
     *  No gate here; callers gate (or deliberately don't). */
    private static JSONObject doBackup(Context ctx, PipCore pip, String name)
            throws Exception {
        String key = PipCore.normalize(name);
        JSONObject entry = pip.loadMeta().optJSONObject(key);
        if (entry == null) {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", "not_installed");
            o.put("message", name + " 没有通过 pip 安装，无可备份"
                    + (PipCore.BUILTIN.contains(key) ? "（它是预装包）" : ""));
            return o;
        }
        String version = entry.optString("version", "");
        JSONArray files = entry.optJSONArray("files");
        File siteRoot = new Prefs(ctx).sitePackagesDir();
        File backupDir = new File(backupsRoot(ctx),
                key + "-" + Io.sanitizeName(version, "unknown"));
        // vc373: build beside the old backup and swap at the
        // end; deleting first meant a failed copy destroyed
        // the only backup of that version.
        File staging = new File(backupsRoot(ctx),
                backupDir.getName() + ".tmp-" + System.nanoTime());
        File filesDir = new File(staging, "files");
        filesDir.mkdirs();
        JSONArray copied = new JSONArray();
        JSONArray missing = new JSONArray();
        long totalBytes = 0;
        if (files != null) {
            for (int i = 0; i < files.length(); i++) {
                String rel = files.optString(i, "");
                if (rel.isEmpty()) continue;
                File src = new File(siteRoot, rel);
                File dst = new File(filesDir, rel);
                if (!isInside(siteRoot, src) || !isInside(filesDir, dst)) {
                    missing.put(rel);
                    continue;
                }
                if (!src.isFile()) {
                    missing.put(rel);
                    continue;
                }
                totalBytes += copyFile(src, dst);
                copied.put(rel);
            }
        }
        JSONObject meta = new JSONObject();
        meta.put("name", key);
        meta.put("version", version);
        meta.put("files", copied);
        meta.put("backupTime", System.currentTimeMillis());
        try {
            Io.write(new File(staging, "meta.json"),
                    meta.toString());
            File old = null;
            if (backupDir.exists()) {
                old = new File(backupsRoot(ctx),
                        backupDir.getName() + ".old-"
                                + System.nanoTime());
                if (!backupDir.renameTo(old)) {
                    throw new java.io.IOException(
                            "无法替换旧备份");
                }
            }
            if (!staging.renameTo(backupDir)) {
                if (old != null) old.renameTo(backupDir);
                throw new java.io.IOException("无法完成备份");
            }
            if (old != null) Io.deleteRecursive(old);
        } catch (Exception e) {
            Io.deleteRecursive(staging);
            throw e;
        }
        JSONObject o = okJson();
        o.put("package", key);
        o.put("version", version);
        o.put("backupPath", backupDir.getAbsolutePath());
        o.put("fileCount", copied.length());
        o.put("totalBytes", totalBytes);
        o.put("missingFiles", missing);
        return o;
    }

    private static String backupMetaName(File backupDir) {
        try {
            return new JSONObject(Io.read(
                    new File(backupDir, "meta.json")))
                    .optString("name", "");
        } catch (Exception e) {
            return "";
        }
    }

    /** CAT_PIP but gate-light: readonly refuses, ask does not pop. */
    private static String pipBackup(Context ctx, String name) throws Exception {
        String pkg = name == null ? "" : name.trim();
        if (!validPackageName(pkg)) {
            return errorJson("bad_package", "包名不合法：" + name);
        }
        String denied = gate(ctx, null, "pip_backup", AiStore.CAT_PIP,
                "AI 想备份 pip 包", "工具：pip_backup\n备份：" + pkg, false);
        if (denied != null) return denied;
        JSONObject o = doBackup(ctx, new PipCore(ctx), pkg);
        if (o.optBoolean("ok", false)) {
            o.put("backedUp", true);
            o.put("note", "之后可用 pip_rollback 恢复这个版本");
        }
        return o.toString();
    }

    /** CAT_PIP: restore from the newest (or named) backup. */
    private static String pipRollback(Context ctx,
                                      BuiltinTools.ActionConfirmer confirmer,
                                      String name, String version)
            throws Exception {
        String pkg = name == null ? "" : name.trim();
        if (!validPackageName(pkg)) {
            return errorJson("bad_package", "包名不合法：" + name);
        }
        String key = PipCore.normalize(pkg);
        if (PipCore.BUILTIN.contains(key)) {
            return errorJson("builtin_package", pkg + " 是预装包，不能回滚");
        }
        String want = version == null ? "" : version.trim();
        File backupDir = null;
        if (!want.isEmpty()) {
            File candidate = new File(backupsRoot(ctx),
                    key + "-" + Io.sanitizeName(want, "unknown"));
            if (candidate.isDirectory()
                    && key.equals(backupMetaName(candidate))) {
                backupDir = candidate;
            }
        } else {
            File[] children = backupsRoot(ctx).listFiles();
            if (children != null) {
                for (File child : children) {
                    // vc373: prefix match alone picked another
                    // package's backup (foo -> foo-bar-1.0) and
                    // restored its files under foo's name.
                    if (child.isDirectory()
                            && child.getName().startsWith(key + "-")
                            && key.equals(backupMetaName(child))
                            && (backupDir == null || child.lastModified()
                                    > backupDir.lastModified())) {
                        backupDir = child;
                    }
                }
            }
        }
        if (backupDir == null) {
            return errorJson("no_backup", "没有 " + pkg + " 的备份"
                    + (want.isEmpty() ? "" : "（版本 " + want + "）")
                    + "，先 pip_backup 才能回滚");
        }
        File metaFile = new File(backupDir, "meta.json");
        JSONObject backupMeta;
        try {
            backupMeta = new JSONObject(Io.read(metaFile));
        } catch (Exception e) {
            return errorJson("bad_backup",
                    "备份损坏（读不到 meta.json）：" + backupDir.getAbsolutePath());
        }
        String backupVersion = backupMeta.optString("version", "");
        PipCore pip = new PipCore(ctx);
        String previousVersion = installedVersion(pip, pkg);
        String denied = gate(ctx, confirmer, "pip_rollback", AiStore.CAT_PIP,
                "AI 想回滚 pip 包",
                "工具：pip_rollback\n包：" + pkg
                        + "\n当前版本：" + (previousVersion.isEmpty()
                                ? "未安装" : previousVersion)
                        + "\n回滚到备份版本：" + backupVersion
                        + "\n备份位置：" + backupDir.getAbsolutePath(), true);
        if (denied != null) return denied;

        if (!previousVersion.isEmpty()) pip.uninstall(pkg);
        File siteRoot = new Prefs(ctx).sitePackagesDir();
        File filesDir = new File(backupDir, "files");
        JSONArray files = backupMeta.optJSONArray("files");
        JSONArray restored = new JSONArray();
        JSONArray missing = new JSONArray();
        if (files != null) {
            for (int i = 0; i < files.length(); i++) {
                String rel = files.optString(i, "");
                if (rel.isEmpty()) continue;
                File src = new File(filesDir, rel);
                File dst = new File(siteRoot, rel);
                if (!isInside(filesDir, src) || !isInside(siteRoot, dst)
                        || !src.isFile()) {
                    missing.put(rel);
                    continue;
                }
                copyFile(src, dst);
                restored.put(rel);
            }
        }
        JSONObject meta = pip.loadMeta();
        JSONObject entry = new JSONObject();
        entry.put("version", backupVersion);
        entry.put("files", restored);
        meta.put(key, entry);
        pip.saveMeta(meta);
        JSONObject o = okJson();
        o.put("rolledBack", true);
        o.put("package", key);
        o.put("version", backupVersion);
        o.put("previousVersion", previousVersion);
        o.put("backupPath", backupDir.getAbsolutePath());
        o.put("fileCount", restored.length());
        o.put("missingFiles", missing);
        return o.toString();
    }

    /** CAT_PIP, one gate: backup first, then uninstall. */
    private static String pipUninstallBackup(
            Context ctx, BuiltinTools.ActionConfirmer confirmer, String name)
            throws Exception {
        String pkg = name == null ? "" : name.trim();
        if (!validPackageName(pkg)) {
            return errorJson("bad_package", "包名不合法：" + name);
        }
        if (PipCore.BUILTIN.contains(PipCore.normalize(pkg))) {
            return errorJson("builtin_package", pkg + " 是预装包，不能卸载");
        }
        PipCore pip = new PipCore(ctx);
        String version = installedVersion(pip, pkg);
        if (version.isEmpty()) {
            return errorJson("not_installed", pkg + " 没有通过 pip 安装，无需卸载");
        }
        String denied = gate(ctx, confirmer, "pip_uninstall_backup",
                AiStore.CAT_PIP, "AI 想备份后卸载 pip 包",
                "工具：pip_uninstall_backup\n卸载：" + pkg + " " + version
                        + "\n卸载前自动备份到 pip_backups，可 pip_rollback 恢复。",
                true);
        if (denied != null) return denied;
        JSONObject backup = doBackup(ctx, pip, pkg);
        if (!backup.optBoolean("ok", false)) return backup.toString();
        boolean removed = pip.uninstall(pkg);
        if (!removed) {
            return errorJson("not_installed", pkg + " 没有通过 pip 安装，无需卸载");
        }
        JSONObject o = okJson();
        o.put("uninstalled", true);
        o.put("package", PipCore.normalize(pkg));
        o.put("version", version);
        o.put("backupPath", backup.optString("backupPath", ""));
        o.put("backupFileCount", backup.optInt("fileCount", 0));
        o.put("note", "已备份后卸载，pip_rollback 可恢复 " + version);
        return o.toString();
    }

    // ---------- clipboard ----------

    private interface MainTask {
        void run() throws Exception;
    }

    /** ClipboardManager must be touched on the main thread. */
    private static void runOnMain(MainTask task) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
            return;
        }
        CountDownLatch done = new CountDownLatch(1);
        Exception[] failure = new Exception[1];
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                task.run();
            } catch (Exception e) {
                failure[0] = e;
            } finally {
                done.countDown();
            }
        });
        if (!done.await(3, TimeUnit.SECONDS)) {
            throw new IllegalStateException("主线程无响应，剪贴板操作超时");
        }
        if (failure[0] != null) throw failure[0];
    }

    /** CAT_READ. */
    private static String readClipboard(Context ctx) throws Exception {
        String[] holder = new String[]{""};
        runOnMain(() -> {
            ClipboardManager cm = (ClipboardManager)
                    ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return;
            ClipData clip = cm.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence text = clip.getItemAt(0).coerceToText(ctx);
                holder[0] = text == null ? "" : text.toString();
            }
        });
        JSONObject o = okJson();
        String text = holder[0];
        o.put("hasText", !text.isEmpty());
        o.put("chars", text.length());
        o.put("truncated", text.length() > 50000);
        o.put("text", text.length() > 50000 ? text.substring(0, 50000) : text);
        if (text.isEmpty()) {
            o.put("note", "剪贴板为空，或 App 不在前台时系统限制了读取");
        }
        return o.toString();
    }

    /** CAT_APP. */
    private static String writeClipboard(Context ctx,
                                         BuiltinTools.ActionConfirmer confirmer,
                                         String text) throws Exception {
        String value = text == null ? "" : text;
        String preview = value.length() > 200
                ? value.substring(0, 200) + "…" : value;
        String denied = gate(ctx, confirmer, "write_clipboard", AiStore.CAT_APP,
                "AI 想写入剪贴板",
                "工具：write_clipboard\n内容（" + value.length() + " 字符）：\n"
                        + preview, true);
        if (denied != null) return denied;
        if (value.length() > 400_000) {
            return errorJson("too_large",
                    "内容超过剪贴板上限（40 万字），未写入");
        }
        runOnMain(() -> {
            if (!Ui.copyToClipboard(ctx, "PyNova", value)) {
                throw new IllegalStateException("剪贴板写入失败");
            }
        });
        JSONObject o = okJson();
        o.put("written", true);
        o.put("chars", value.length());
        return o.toString();
    }

    // ---------- images ----------

    private static String mimeOf(String name) {
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".bmp")) return "image/bmp";
        return null;
    }

    private static JSONObject imageJson(File file) throws Exception {
        byte[] bytes;
        try (InputStream in = new FileInputStream(file)) {
            // vc379: bounded even if a caller forgets the cap.
            bytes = Io.readAll(in, MAX_IMAGE_BYTES);
        }
        JSONObject image = new JSONObject();
        image.put("name", file.getName());
        image.put("mime", mimeOf(file.getName()));
        image.put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP));
        image.put("path", file.getAbsolutePath());
        image.put("size", bytes.length);
        return image;
    }

    /** CAT_READ, 4MB cap. */
    private static String showImage(Context ctx, String path) throws Exception {
        if (path == null || path.trim().isEmpty()) {
            return errorJson("missing_arg", "缺少图片路径");
        }
        JSONObject snap = snapshot(ctx);
        File file = resolvePath(ctx, snap, path);
        if (!isAllowedPath(ctx, snap, file)) {
            return errorJson("outside_project", "不允许访问项目外文件 " + path);
        }
        if (!file.isFile()) {
            return errorJson("not_found", "文件不存在：" + path);
        }
        if (mimeOf(file.getName()) == null) {
            return errorJson("not_image",
                    "不是支持的图片格式（png/jpg/gif/webp/bmp）：" + file.getName());
        }
        long size = file.length();
        if (size > MAX_IMAGE_BYTES) {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", "too_large");
            o.put("message", "图片 " + Io.humanSize(size) + " 超过 4MB 上限，"
                    + "先压缩或缩小尺寸再看");
            o.put("path", file.getAbsolutePath());
            o.put("size", size);
            o.put("limitBytes", MAX_IMAGE_BYTES);
            return o.toString();
        }
        JSONObject o = okJson();
        o.put("image", imageJson(file));
        o.put("size", size);
        o.put("path", file.getAbsolutePath());
        return o.toString();
    }

    private static void scanImages(File dir, int depth,
                                   Map<String, long[]> out, int[] budget) {
        if (dir == null || depth < 0 || budget[0] <= 0) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (budget[0]-- <= 0) return;
            if (child.isDirectory()) {
                if (!child.getName().startsWith(".")) {
                    scanImages(child, depth - 1, out, budget);
                }
            } else if (mimeOf(child.getName()) != null) {
                out.put(child.getAbsolutePath(),
                        new long[]{child.lastModified(), child.length()});
            }
        }
    }

    /** CAT_TERMINAL: run code, collect images it created/updated. */
    private static String runPythonImage(Context ctx,
                                         BuiltinTools.ActionConfirmer confirmer,
                                         String code, String stdin,
                                         int timeoutSeconds, JSONObject args)
            throws Exception {
        if (code == null || code.trim().isEmpty()) {
            return errorJson("missing_arg", "缺少要执行的代码");
        }
        if (code.length() > MAX_CODE_CHARS) {
            return errorJson("too_large", "代码超过 " + MAX_CODE_CHARS + " 字符上限");
        }
        String preview = code.trim();
        if (preview.length() > 300) preview = preview.substring(0, 300) + "…";
        BuiltinTools.RunConfig runCfg = BuiltinTools.parseRunConfig(args);
        if (runCfg.error != null) return runCfg.error;
        String denied = gate(ctx, confirmer, "run_python_image",
                AiStore.CAT_TERMINAL, "AI 想运行代码并取生成图片",
                "工具：run_python_image\n后台无界面执行，收集新生成的图片回对话。"
                        + runCfg.confirmSuffix() + "\n\n" + preview, true);
        if (denied != null) return denied;

        JSONObject snap = snapshot(ctx);
        File work = BuiltinTools.resolveRunCwd(ctx, runCfg.cwd,
                workDir(ctx, snap));
        if (work == null) {
            return errorJson("bad_cwd",
                    "cwd 不存在或不在项目内：" + runCfg.cwd);
        }
        Map<String, long[]> before = new HashMap<>();
        scanImages(work, 3, before, new int[]{3000});
        File tmp = new File(tempRunDir(ctx),
                "extra_image_" + System.nanoTime() + ".py");
        Io.write(tmp, code.endsWith("\n") ? code : code + "\n");
        JSONObject raw;
        try {
            raw = runHeadless(ctx, tmp, work, stdin, timeoutSeconds,
                    MAX_OUTPUT * 4, runCfg.argv, runCfg.env);
        } finally {
            tmp.delete();
        }
        if (!raw.optBoolean("ok", false)) return raw.toString();

        Map<String, long[]> after = new LinkedHashMap<>();
        scanImages(work, 3, after, new int[]{3000});
        List<File> changed = new ArrayList<>();
        for (Map.Entry<String, long[]> e : after.entrySet()) {
            long[] old = before.get(e.getKey());
            long[] now = e.getValue();
            if (old == null || now[0] > old[0] || now[1] != old[1]) {
                changed.add(new File(e.getKey()));
            }
        }
        changed.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        JSONArray images = new JSONArray();
        JSONArray skipped = new JSONArray();
        for (File file : changed) {
            if (images.length() >= 3) break;
            if (file.length() > MAX_IMAGE_BYTES) {
                JSONObject entry = new JSONObject();
                entry.put("name", file.getName());
                entry.put("path", file.getAbsolutePath());
                entry.put("size", file.length());
                entry.put("reason", "超过 4MB，未返回 base64");
                skipped.put(entry);
                continue;
            }
            images.put(imageJson(file));
        }
        String output = raw.optString("output", "");
        JSONObject o = okJson();
        putSnapshotFields(o, true);
        o.put("cwd", raw.optString("cwd", work.getAbsolutePath()));
        o.put("argv", runCfg.argvJson());
        o.put("envKeys", runCfg.envKeysJson());
        o.put("exitCode", raw.optInt("exitCode", -1));
        o.put("success", raw.optBoolean("success", false));
        o.put("timedOut", raw.optBoolean("timedOut", false));
        o.put("durationMs", raw.optLong("durationMs", 0));
        putRunOutput(o, raw, output, MAX_OUTPUT);
        o.put("images", images);
        o.put("imageCount", images.length());
        o.put("changedImageCount", changed.size());
        if (skipped.length() > 0) o.put("skippedOversized", skipped);
        String imageNote = "";
        if (changed.isEmpty()) {
            imageNote = "没有检测到新生成/更新的图片；确认代码把图存到了项目目录"
                    + "（cwd=" + work.getAbsolutePath() + "），如 plt.savefig('out.png')";
        } else if (changed.size() > images.length() + skipped.length()) {
            imageNote = "共变化 " + changed.size() + " 张图，只返回最新的 3 张";
        }
        if (!imageNote.isEmpty()) {
            String existing = o.optString("note", "");
            o.put("note", existing.isEmpty()
                    ? imageNote : imageNote + " " + existing);
        }
        return o.toString();
    }

    // ---------- permission / audit (CAT_READ) ----------

    private static String permissionLevel(Context ctx) throws Exception {
        AiStore store = new AiStore(ctx);
        JSONObject o = okJson();
        String global = store.toolPermissionGlobal();
        o.put("global", global);
        o.put("globalLabel", AiStore.permissionLabel(global));
        o.put("summary", store.toolPermissionSummary());
        String[] cats = {AiStore.CAT_FILE, AiStore.CAT_TERMINAL, AiStore.CAT_PIP,
                AiStore.CAT_SETTINGS, AiStore.CAT_APP, AiStore.CAT_READ};
        JSONObject categories = new JSONObject();
        for (String cat : cats) {
            JSONObject entry = new JSONObject();
            entry.put("label", AiStore.categoryLabel(cat));
            if (AiStore.CAT_READ.equals(cat)) {
                entry.put("level", "read");
                entry.put("levelLabel", "只读工具，不设限");
                entry.put("override", "");
            } else {
                String level = store.effectiveToolPermission(cat);
                entry.put("level", level);
                entry.put("levelLabel", AiStore.permissionLabel(level));
                entry.put("override", store.toolPermissionCategory(cat));
            }
            categories.put(cat, entry);
        }
        o.put("categories", categories);
        o.put("note", "readonly=拒绝写/执行/安装，ask=执行前弹确认，full=直接执行；"
                + "分类 override 为空表示跟随全局");
        return o.toString();
    }

    private static String auditLog(Context ctx, int limit) throws Exception {
        int count = Math.max(1, Math.min(100, limit <= 0 ? 20 : limit));
        JSONArray log = new AiStore(ctx).toolLogs();
        JSONArray entries = new JSONArray();
        for (int i = 0; i < Math.min(count, log.length()); i++) {
            JSONObject entry = log.optJSONObject(i);
            if (entry != null) entries.put(entry);
        }
        JSONObject o = okJson();
        o.put("entries", entries);
        o.put("returned", entries.length());
        o.put("total", log.length());
        o.put("snapshotAt", System.currentTimeMillis());
        o.put("note", "新到旧；status: ok/denied/error；total 是本次调用时刻的快照，不含本次 get_audit_log 本身，之后每次工具调用都会让页面条数增加，与稍后页面显示不同不算不一致，复核须同一时刻对比");
        return o.toString();
    }
}
