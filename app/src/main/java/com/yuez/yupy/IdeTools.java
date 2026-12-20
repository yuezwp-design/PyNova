package com.yuez.yupy;

import android.app.Activity;
import android.app.Dialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * IDE tools (v1.8.0): black formatting, jedi completion / goto,
 * unittest + doctest runs, dulwich Git, project search/replace,
 * project templates and requirements.txt install/export.
 *
 * Process model: the Chaquopy interpreter only starts in the :run
 * process (see YuPyApp), so the editor process cannot call Python
 * directly. Every Python-backed operation here binds RunnerService
 * and runs a tiny headless helper script (same protocol as
 * ExtraRunTools.runHeadless) that imports the bundled ide.py module
 * and prints one marker line with the JSON result. Arguments travel
 * in a JSON temp file, so large editor buffers never hit Binder or
 * argv limits.
 *
 * All operations are asynchronous: work runs on a single background
 * thread (serialised, so two IDE calls never fight over the runner's
 * single client), and Callback.onResult is delivered on the main
 * thread with a JSON string: {"ok":true,...} or
 * {"ok":false,"error":"...","message":"..."}.
 *
 * Note: the runner serves one client at a time, so callers must not
 * start an IDE operation while a console/REPL run is active (the
 * same constraint BuiltinTools/ExtraRunTools headless runs have).
 */
public final class IdeTools {

    public interface Callback {
        void onResult(String json);
    }

    /**
     * Editor integration points for showIdeMenu. All methods have
     * defaults, so MainActivity only overrides what it supports.
     * cursorLine is 1-based, cursorCol is 0-based (jedi convention).
     */
    public interface Host {
        /** Current editor text; null = read currentFile from disk. */
        default String currentCode() { return null; }
        default int cursorLine() { return 1; }
        default int cursorCol() { return 0; }
        /** Apply black-formatted code to the editor. */
        default void onFormatted(String code) {}
        /** Insert a jedi completion (complete = text still to type). */
        default void onInsertCompletion(String name, String complete) {}
        /** Open path at line (1-based) / col (0-based code points). */
        default void onOpenFile(String path, int line, int col) {}
        /** Same, with the definition name for selection length. */
        default void onOpenFile(String path, int line, int col,
                                String name) {
            onOpenFile(path, line, col);
        }
        /** Files on disk changed (replace/template/rollback/...). */
        default void onProjectChanged() {}
        default void onMessage(String message) {}
    }

    private IdeTools() {}

    private static final String MARKER = "__YUPY_IDE_RESULT__";
    private static final int CAPTURE_CAP = 2 * 1024 * 1024;
    private static final ExecutorService EXEC =
            new java.util.concurrent.ThreadPoolExecutor(1, 1, 0L,
                    java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(32),
                    r -> {
                        Thread t = new Thread(r, "yupy-ide");
                        t.setDaemon(true);
                        return t;
                    },
                    new java.util.concurrent.ThreadPoolExecutor
                            .AbortPolicy());

    private static void submitIde(Runnable task, Callback cb) {
        try {
            EXEC.execute(task);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            deliver(cb, errorJson("busy", "IDE 任务排队已满，请稍后再试"));
        }
    }
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final java.util.concurrent.atomic.AtomicLong
            COMPLETION_GEN = new java.util.concurrent.atomic.AtomicLong();

    /** Packages preinstalled at build time (build.gradle chaquopy pip)
     *  that PipCore.BUILTIN does not know about yet. */
    private static final Set<String> PRESET = new HashSet<>(Arrays.asList(
            "black", "jedi", "dulwich", "pyflakes",
            "click", "mypy-extensions", "packaging", "pathspec",
            "platformdirs", "parso"));

    // ------------------------------------------------------------------
    // Public async operations (Callback on the main thread)
    // ------------------------------------------------------------------

    public static void formatCode(Context ctx, String code, Callback cb) {
        JSONObject args = new JSONObject();
        put(args, "code", code == null ? "" : code);
        runIde(ctx, "format_code", args, null, 60, cb);
    }

    /**
     * Blocking black format for the AI format_code tool (runs on the
     * tool thread, never the main thread). black 24.10.0 is
     * preinstalled at build time (build.gradle chaquopy pip), and
     * ide.py format_code is the same path the editor menu uses.
     * Returns the ide.py JSON: {ok,code,formatted,changed} or
     * {ok:false,error,message,line,col} on a syntax error.
     */
    public static String formatCodeBlocking(Context ctx, String code,
                                            int timeoutSeconds) {
        JSONObject args = new JSONObject();
        put(args, "code", code == null ? "" : code);
        try {
            return runIdeBlocking(ctx.getApplicationContext(),
                    "format_code", args, null,
                    Math.max(10, Math.min(120, timeoutSeconds)));
        } catch (Exception e) {
            return errorJson("format_failed",
                    e.getMessage() == null
                            ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    /** line 1-based, col 0-based. path may be null/empty. */
    public static void completions(Context ctx, String code, int line,
                                   int col, String path, Callback cb) {
        JSONObject args = new JSONObject();
        put(args, "code", code == null ? "" : code);
        put(args, "line", Math.max(1, line));
        put(args, "col", Math.max(0, col));
        put(args, "path", path == null ? "" : path);
        // Latest-only + short timeout: the UI waits ~1.2s, so a
        // queued stale completion must be skipped, not executed
        // for up to 60s blocking format/goto behind it.
        final long gen = COMPLETION_GEN.incrementAndGet();
        final Context app = ctx.getApplicationContext();
        final File work = parentOf(path);
        submitIde(() -> {
            if (gen != COMPLETION_GEN.get()) {
                deliver(cb, errorJson("stale", "补全已过期"));
                return;
            }
            String json;
            try {
                json = runIdeBlocking(app, "completions", args, work, 8);
            } catch (Exception e) {
                json = errorJson("ide_failed",
                        e.getMessage() == null
                                ? e.getClass().getSimpleName()
                                : e.getMessage());
            }
            deliver(cb, json);
        }, cb);
    }

    /** line 1-based, col 0-based. path may be null/empty. */
    public static void gotoDefinition(Context ctx, String code, int line,
                                      int col, String path, Callback cb) {
        JSONObject args = new JSONObject();
        put(args, "code", code == null ? "" : code);
        put(args, "line", Math.max(1, line));
        put(args, "col", Math.max(0, col));
        put(args, "path", path == null ? "" : path);
        runIde(ctx, "goto_definition", args, parentOf(path), 60, cb);
    }

    public static void runTests(Context ctx, File path, File workDir,
                                Callback cb) {
        JSONObject args = new JSONObject();
        put(args, "path", path == null ? "" : path.getAbsolutePath());
        put(args, "work_dir",
                workDir == null ? "" : workDir.getAbsolutePath());
        runIde(ctx, "run_tests", args, workDir, 180, cb);
    }

    public static void gitStatus(Context ctx, File repo, Callback cb) {
        runIde(ctx, "git_status", repoArgs(repo), repo, 60, cb);
    }

    /** Stages everything (add -A) and commits. */
    public static void gitCommit(Context ctx, File repo, String message,
                                 Callback cb) {
        JSONObject args = repoArgs(repo);
        put(args, "message", message == null ? "" : message);
        runIde(ctx, "git_commit", args, repo, 120, cb);
    }

    public static void gitDiff(Context ctx, File repo, Callback cb) {
        runIde(ctx, "git_diff", repoArgs(repo), repo, 60, cb);
    }

    public static void gitLog(Context ctx, File repo, Callback cb) {
        runIde(ctx, "git_log", repoArgs(repo), repo, 60, cb);
    }

    /**
     * DANGER: hard reset to commit (full or abbreviated sha).
     * Uncommitted changes to tracked files are lost; untracked files
     * are kept. The UI layer must double-confirm before calling.
     */
    public static void gitRollback(Context ctx, File repo, String commit,
                                   Callback cb) {
        JSONObject args = repoArgs(repo);
        put(args, "commit", commit == null ? "" : commit);
        runIde(ctx, "git_rollback", args, repo, 120, cb);
    }

    public static void searchReplace(Context ctx, File root, String pattern,
                                     String replacement, boolean regex,
                                     boolean apply, Callback cb) {
        JSONObject args = new JSONObject();
        put(args, "root", root == null ? "" : root.getAbsolutePath());
        put(args, "pattern", pattern == null ? "" : pattern);
        put(args, "replacement", replacement == null ? "" : replacement);
        put(args, "regex", regex);
        put(args, "apply", apply);
        if (apply) {
            java.io.File backup = new java.io.File(
                    new java.io.File(ctx.getFilesDir(), "ai_backups"),
                    "search-replace-" + System.currentTimeMillis());
            put(args, "backup_root", backup.getAbsolutePath());
        }
        runIde(ctx, "search_replace", args, root, 120, cb);
    }

    /** kind: basic / web (flask alias, http.server) / data / cli / unittest. */
    public static void createTemplate(Context ctx, String kind, File dest,
                                      Callback cb) {
        JSONObject args = new JSONObject();
        put(args, "kind", kind == null ? "basic" : kind);
        put(args, "dest", dest == null ? "" : dest.getAbsolutePath());
        runIde(ctx, "project_template", args,
                dest == null ? null : dest.getParentFile(), 60, cb);
    }

    /**
     * Install every line of projectDir/requirements.txt via PipCore
     * (pure-Python wheels only, source from settings). The whole
     * line goes to PipCore: version specifiers (>=,<,~=,!=,==x.*),
     * extras and environment markers are all honoured there.
     * Result: {ok, installed[], failed[{line,error}], notes[]}.
     */
    public static void requirementsInstall(Context ctx, File projectDir,
                                           Callback cb) {
        final Context app = ctx.getApplicationContext();
        submitIde(() -> {
            JSONObject out = new JSONObject();
            JSONArray installed = new JSONArray();
            JSONArray failed = new JSONArray();
            JSONArray notes = new JSONArray();
            try {
                File req = new File(projectDir, "requirements.txt");
                if (!req.isFile()) {
                    deliver(cb, errorJson("not_found",
                            "项目里没有 requirements.txt"));
                    return;
                }
                PipCore pip = new PipCore(app);
                for (String raw : Io.read(req).split("\n")) {
                    String line = raw.trim();
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    int hash = line.indexOf(" #");
                    if (hash > 0) line = line.substring(0, hash).trim();
                    if (line.startsWith("-")) {
                        notes.put("跳过不支持的行：" + line);
                        continue;
                    }
                    // Whole line to PipCore (spec/extras/marker);
                    // only the bare name is needed for the preset
                    // short-circuit, and only when nothing else is
                    // requested (flask>=2 must not skip as preset).
                    String name = line;
                    int cut = line.length();
                    for (char c : new char[]{'<', '>', '~', '!', ';', ' ', '[', '='}) {
                        int at = line.indexOf(c);
                        if (at > 0) cut = Math.min(cut, at);
                    }
                    name = line.substring(0, cut).trim();
                    boolean plain = name.equals(line);
                    if (plain && PRESET.contains(PipCore.normalize(name))) {
                        notes.put(name + " 已随 App 预置，可直接 import");
                        continue;
                    }
                    try {
                        List<String> log = pip.install(line, null,
                                msg -> { /* aggregated below */ });
                        installed.put(line);
                        for (String n : log) notes.put(n);
                    } catch (Exception e) {
                        JSONObject f = new JSONObject();
                        f.put("line", line);
                        f.put("error", PipCore.friendlyError(e));
                        failed.put(f);
                    }
                }
                out.put("ok", failed.length() == 0);
                out.put("installed", installed);
                out.put("failed", failed);
                out.put("notes", notes);
                if (failed.length() > 0) {
                    out.put("error", "install_failed");
                    out.put("message", failed.length() + " 个包安装失败");
                }
                deliver(cb, out.toString());
            } catch (Exception e) {
                deliver(cb, errorJson("requirements_install",
                        PipCore.friendlyError(e)));
            }
        }, cb);
    }

    /**
     * Write installed user packages (name==version) to
     * projectDir/requirements.txt, overwriting it. Builtin packages
     * are listed as comments. Result: {ok, path, count, content}.
     */
    public static void requirementsExport(Context ctx, File projectDir,
                                          Callback cb) {
        final Context app = ctx.getApplicationContext();
        submitIde(() -> {
            try {
                if (projectDir == null) {
                    deliver(cb, errorJson("bad_args", "项目目录为空"));
                    return;
                }
                if (!projectDir.exists()) projectDir.mkdirs();
                StringBuilder sb = new StringBuilder();
                sb.append("# 由 PyNova 导出\n");
                int count = 0;
                List<String> builtin = new ArrayList<>();
                for (String[] row : new PipCore(app).listInstalled()) {
                    String name = row[0];
                    String version = row.length > 1 ? row[1] : "";
                    if (version == null || version.isEmpty()
                            || "内置".equals(version)) {
                        builtin.add(name);
                    } else {
                        sb.append(name).append("==").append(version)
                                .append('\n');
                        count++;
                    }
                }
                if (!builtin.isEmpty()) {
                    sb.append("# 已随 App 预置，无需安装：");
                    for (int i = 0; i < builtin.size(); i++) {
                        if (i > 0) sb.append(", ");
                        sb.append(builtin.get(i));
                    }
                    sb.append('\n');
                }
                File req = new File(projectDir, "requirements.txt");
                Io.write(req, sb.toString());
                JSONObject out = new JSONObject();
                out.put("ok", true);
                out.put("path", req.getAbsolutePath());
                out.put("count", count);
                out.put("content", sb.toString());
                deliver(cb, out.toString());
            } catch (Exception e) {
                deliver(cb, errorJson("requirements_export",
                        String.valueOf(e.getMessage())));
            }
        }, cb);
    }

    // ------------------------------------------------------------------
    // Headless runner plumbing
    // ------------------------------------------------------------------

    private static JSONObject repoArgs(File repo) {
        JSONObject args = new JSONObject();
        put(args, "repo", repo == null ? "" : repo.getAbsolutePath());
        return args;
    }

    private static File parentOf(String path) {
        if (path == null || path.isEmpty()) return null;
        return new File(path).getParentFile();
    }

    private static void put(JSONObject o, String key, Object value) {
        try {
            o.put(key, value);
        } catch (Exception ignored) {
        }
    }

    private static String errorJson(String error, String message) {
        JSONObject o = new JSONObject();
        put(o, "ok", false);
        put(o, "error", error);
        put(o, "message", message == null ? "" : message);
        return o.toString();
    }

    private static void deliver(Callback cb, String json) {
        if (cb == null) return;
        MAIN.post(() -> cb.onResult(json));
    }

    private static void runIde(Context ctx, String function, JSONObject args,
                               File workDir, int timeoutSeconds,
                               Callback cb) {
        final Context app = ctx.getApplicationContext();
        submitIde(() -> {
            String json;
            try {
                json = runIdeBlocking(app, function, args, workDir,
                        timeoutSeconds);
            } catch (Exception e) {
                json = errorJson("ide_failed",
                        e.getMessage() == null
                                ? e.getClass().getSimpleName()
                                : e.getMessage());
            }
            deliver(cb, json);
        }, cb);
    }

    /** Runs on the EXEC thread; blocks until the :run process exits. */
    private static String runIdeBlocking(Context app, String function,
                                         JSONObject args, File workDir,
                                         int timeoutSeconds)
            throws Exception {
        File dir = new File(app.getCacheDir(), "ide");
        if (!dir.exists()) dir.mkdirs();
        String stamp = String.valueOf(System.nanoTime());
        File helper = new File(dir, "ide_helper_" + stamp + ".py");
        File argsFile = new File(dir, "ide_args_" + stamp + ".json");
        File resultFile = new File(dir, "ide_result_" + stamp + ".json");
        // Drop the working directory from sys.path before importing
        // ide, so a user file named ide.py in the project cannot
        // shadow the bundled module. ide.py functions take absolute
        // paths and run_tests re-adds the project dir itself.
        Io.write(helper,
                "import os, sys\n"
                + "_cwd = os.path.abspath(os.getcwd())\n"
                + "sys.path = [p for p in sys.path "
                + "if os.path.abspath(p or _cwd) != _cwd]\n"
                + "import ide\n"
                + "with open(sys.argv[1], encoding='utf-8') as _f:\n"
                + "    _args = _f.read()\n"
                + "_result = ide.dispatch(sys.argv[2], _args)\n"
                + "with open(sys.argv[3], 'w', encoding='utf-8') as _o:\n"
                + "    _o.write(_result)\n"
                + "print('" + MARKER + "file')\n"
                + "sys.stdout.flush()\n");
        Io.write(argsFile, args.toString());
        try {
            String output = runHeadless(app, helper,
                    workDir != null && workDir.isDirectory()
                            ? workDir : dir,
                    Arrays.asList(argsFile.getAbsolutePath(), function,
                            resultFile.getAbsolutePath()),
                    timeoutSeconds);
            // Result file first: capture cap can drop the marker
            // printed last, which used to misreport success as
            // no_result even though the JSON was written.
            if (resultFile.isFile()) {
                String fileJson = Io.read(resultFile).trim();
                if (!fileJson.isEmpty()) {
                    try {
                        new JSONObject(fileJson);
                        return fileJson;
                    } catch (Exception ignored) {
                    }
                }
            }
            int at = output.lastIndexOf(MARKER);
            if (at < 0) {
                String tail = output.length() > 1500
                        ? output.substring(output.length() - 1500) : output;
                return errorJson("no_result",
                        "IDE 功能没有返回结果（可能超时或解释器错误）：\n"
                                + tail.trim());
            }
            String json = resultFile.isFile() ? Io.read(resultFile).trim() : "";
            if (json.isEmpty()) {
                json = output.substring(at + MARKER.length()).trim();
                int nl = json.indexOf('\n');
                if (nl >= 0) json = json.substring(0, nl).trim();
            }
            // Validate; ide.py contract is one JSON object per line.
            new JSONObject(json);
            return json;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            helper.delete();
            //noinspection ResultOfMethodCallIgnored
            argsFile.delete();
            //noinspection ResultOfMethodCallIgnored
            resultFile.delete();
        }
    }

    /**
     * Bind the :run RunnerService, MSG_RUN the helper, collect
     * output, answer input() with EOF, MSG_STOP on timeout.
     * Same protocol as ExtraRunTools.runHeadless.
     */
    private static String runHeadless(Context app, File runFile, File work,
                                      List<String> argv, int timeoutSeconds)
            throws Exception {
        final StringBuilder captured = new StringBuilder();
        final CountDownLatch connected = new CountDownLatch(1);
        final CountDownLatch exited = new CountDownLatch(1);
        final Messenger[] service = new Messenger[1];

        Handler handler = new Handler(Looper.getMainLooper()) {
            @Override
            public void handleMessage(Message msg) {
                Bundle data = msg.getData();
                if (msg.what == RunnerService.MSG_OUTPUT) {
                    String text = data == null ? ""
                            : data.getString("text", "");
                    synchronized (captured) {
                        if (captured.length() < CAPTURE_CAP) {
                            captured.append(text);
                        }
                    }
                } else if (msg.what == RunnerService.MSG_INPUT_REQUEST) {
                    // IDE helpers never read stdin; EOF beats hanging.
                    Message reply = Message.obtain(null,
                            RunnerService.MSG_INPUT);
                    Bundle b = new Bundle();
                    b.putBoolean("eof", true);
                    reply.setData(b);
                    try {
                        if (service[0] != null) service[0].send(reply);
                    } catch (Exception ignored) {
                    }
                } else if (msg.what == RunnerService.MSG_EXIT) {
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
        boolean bound = app.bindService(new Intent(app, RunnerService.class),
                connection, Context.BIND_AUTO_CREATE);
        if (!bound) {
            throw new IllegalStateException("无法启动 Python 运行进程");
        }
        try {
            if (!connected.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Python 运行进程连接超时");
            }
            Message run = Message.obtain(null, RunnerService.MSG_RUN);
            run.replyTo = client;
            Bundle b = new Bundle();
            b.putString("path", runFile.getAbsolutePath());
            b.putString("workDir", work.getAbsolutePath());
            b.putString("sitePackages",
                    RunnerService.sitePackagesPath(app));
            b.putInt("ompThreads", new Prefs(app).ompThreads());
            b.putStringArrayList("args", new ArrayList<>(argv));
            run.setData(b);
            service[0].send(run);
            if (!exited.await(timeoutSeconds, TimeUnit.SECONDS)) {
                try {
                    Message stop = Message.obtain(null,
                            RunnerService.MSG_STOP);
                    stop.replyTo = client;
                    service[0].send(stop);
                } catch (Exception ignored) {
                }
                exited.await(2, TimeUnit.SECONDS);
                synchronized (captured) {
                    captured.append("\n[IDE 操作超时（")
                            .append(timeoutSeconds).append(" 秒）已终止]");
                }
            }
        } finally {
            try {
                app.unbindService(connection);
            } catch (Exception ignored) {
            }
        }
        synchronized (captured) {
            return captured.toString();
        }
    }

    // ------------------------------------------------------------------
    // UI: IDE menu + dialogs (Ui palette = light/dark aware)
    // ------------------------------------------------------------------

    public static void showIdeMenu(Activity a, File projectDir,
                                   File currentFile, Host host) {
        showIdeMenu(a, null, projectDir, currentFile, host);
    }

    public static void showIdeMenu(Activity a, View anchor, File projectDir,
                                   File currentFile, Host host) {
        final Host h = host == null ? new Host() {} : host;
        final File project = projectDir;
        List<Ui.MenuItem> git = Arrays.asList(
                new Ui.MenuItem(R.drawable.ic_check, "Git 状态",
                        "已暂存 / 未暂存 / 未跟踪",
                        () -> showGitStatus(a, project)),
                new Ui.MenuItem(R.drawable.ic_save, "提交全部改动",
                        "add -A 后 commit",
                        () -> promptGitCommit(a, project, h)),
                new Ui.MenuItem(R.drawable.ic_layers, "查看差异",
                        "HEAD 与工作区的 diff",
                        () -> showGitDiff(a, project)),
                new Ui.MenuItem(R.drawable.ic_history, "提交历史",
                        () -> showGitLog(a, project, h, false)),
                // No (icon,label,sub,danger,action) MenuItem ctor;
                // danger styling wins over the subtitle here.
                new Ui.MenuItem(R.drawable.ic_trash,
                        "回滚到某次提交（危险）", true,
                        () -> showGitLog(a, project, h, true)));
        List<Ui.MenuItem> templates = Arrays.asList(
                templateItem(a, project, h, "basic", "基础项目",
                        "main.py + 模块 + 测试"),
                templateItem(a, project, h, "web", "Web 项目",
                        "标准库 http.server，无需 Flask"),
                templateItem(a, project, h, "data", "数据项目",
                        "matplotlib 画图"),
                templateItem(a, project, h, "cli", "命令行工具",
                        "argparse"),
                templateItem(a, project, h, "unittest", "单元测试项目",
                        "unittest + doctest 示例"));
        List<Ui.MenuItem> requirements = Arrays.asList(
                new Ui.MenuItem(R.drawable.ic_download,
                        "安装 requirements.txt", "逐行用 Pip 安装纯 Python 包",
                        () -> confirmRequirementsInstall(a, project)),
                new Ui.MenuItem(R.drawable.ic_save,
                        "导出已装包", "写到项目 requirements.txt",
                        () -> confirmRequirementsExport(a, project, h)));
        // Dedup (Yue): 格式化 in editor bottom bar, 代码补全 while
        // typing, 跳转到定义 in name/selection menu — IDE tools
        // keep only entries that live nowhere else.
        List<Ui.MenuItem> items = Arrays.asList(
                new Ui.MenuItem(R.drawable.ic_play, "运行测试",
                        "unittest + doctest",
                        () -> doRunTests(a, project)),
                Ui.MenuItem.sub(R.drawable.ic_fork, "Git", git),
                new Ui.MenuItem(R.drawable.ic_search, "项目搜索替换",
                        "先预览再应用",
                        () -> promptSearchReplace(a, project, h)),
                Ui.MenuItem.sub(R.drawable.ic_plus, "新建项目模板",
                        templates),
                Ui.MenuItem.sub(R.drawable.ic_package, "requirements.txt",
                        requirements));
        // Bottom sheet window (Yue: IDE 工具菜单换成底部窗口),
        // not an anchored/centered floating menu.
        Ui.showBottomMenu(a, "IDE 工具", items, Ui.dark);
    }

    private static Ui.MenuItem templateItem(Activity a, File project, Host h,
                                            String kind, String label,
                                            String sub) {
        return new Ui.MenuItem(R.drawable.ic_folder, label, sub, () ->
                Ui.showInputDialog(a, label, "新项目文件夹名", "",
                        "创建", name -> {
                            String clean = Io.sanitizeName(
                                    name == null ? "" : name.trim(),
                                    "新项目");
                            File parent = project == null ? null
                                    : project.getParentFile();
                            File dest = parent != null
                                    ? new File(parent, clean)
                                    : new File(project, clean);
                            Ui.toast(a, "正在创建项目…");
                            createTemplate(a, kind, dest, json -> {
                                JSONObject o = parse(json);
                                if (!o.optBoolean("ok")) {
                                    showError(a, "创建失败", o);
                                    return;
                                }
                                h.onProjectChanged();
                                Ui.showDialog(a, "项目已创建",
                                        dest.getAbsolutePath() + "\n\n"
                                                + joinLines(o.optJSONArray(
                                                        "files")),
                                        "打开 main.py", false,
                                        () -> h.onOpenFile(
                                                new File(dest, "main.py")
                                                        .getAbsolutePath(),
                                                1, 0));
                            });
                        }));
    }

    private static String editorCode(File currentFile, Host h) {
        String code = null;
        try {
            code = h.currentCode();
        } catch (Exception ignored) {
        }
        if (code == null && currentFile != null && currentFile.isFile()) {
            try {
                code = Io.read(currentFile);
            } catch (Exception ignored) {
            }
        }
        return code;
    }

    private static void doFormat(Activity a, File currentFile, Host h) {
        String code = editorCode(currentFile, h);
        if (code == null) {
            Ui.toast(a, "没有可格式化的代码");
            return;
        }
        Ui.toast(a, "正在格式化…");
        formatCode(a, code, json -> {
            JSONObject o = parse(json);
            if (!o.optBoolean("ok")) {
                int line = o.optInt("line", 0);
                int col = o.optInt("col", 0);
                Ui.showInfoDialog(a, "格式化失败",
                        o.optString("message", "未知错误")
                                + (line > 0 ? "\n位置：第 " + line
                                        + " 行第 " + col + " 列" : ""));
                return;
            }
            if (!o.optBoolean("changed")) {
                Ui.toast(a, "已经是 black 格式了");
                return;
            }
            h.onFormatted(o.optString("code", code));
            h.onMessage("已格式化");
            Ui.toast(a, "已格式化");
        });
    }

    private static void doCompletions(Activity a, File currentFile, Host h) {
        String code = editorCode(currentFile, h);
        if (code == null) {
            Ui.toast(a, "没有可补全的代码");
            return;
        }
        completions(a, code, h.cursorLine(), h.cursorCol(),
                currentFile == null ? "" : currentFile.getAbsolutePath(),
                json -> {
                    if (a.isFinishing() || a.isDestroyed()) return;
                    JSONObject o = parse(json);
                    if (!o.optBoolean("ok")) {
                        // A newer completion superseded this one:
                        // not a failure, stay silent.
                        if ("stale".equals(o.optString("error"))) return;
                        showError(a, "补全失败", o);
                        return;
                    }
                    JSONArray arr = o.optJSONArray("completions");
                    if (arr == null || arr.length() == 0) {
                        Ui.toast(a, "光标处没有补全建议");
                        return;
                    }
                    List<String[]> rows = new ArrayList<>();
                    for (int i = 0; i < Math.min(arr.length(), 30); i++) {
                        JSONObject c = arr.optJSONObject(i);
                        if (c == null) continue;
                        rows.add(new String[]{
                                c.optString("name"),
                                c.optString("type") + "  "
                                        + c.optString("description"),
                                c.optString("complete")});
                    }
                    showPickList(a, "代码补全", rows, index -> {
                        String[] row = rows.get(index);
                        h.onInsertCompletion(row[0], row[2]);
                    });
                });
    }

    private static void doGoto(Activity a, File currentFile, Host h) {
        String code = editorCode(currentFile, h);
        if (code == null) {
            Ui.toast(a, "没有可跳转的代码");
            return;
        }
        gotoDefinition(a, code, h.cursorLine(), h.cursorCol(),
                currentFile == null ? "" : currentFile.getAbsolutePath(),
                json -> {
                    if (a.isFinishing() || a.isDestroyed()) return;
                    JSONObject o = parse(json);
                    if (!o.optBoolean("ok")) {
                        showError(a, "跳转失败", o);
                        return;
                    }
                    JSONArray arr = o.optJSONArray("definitions");
                    if (arr == null || arr.length() == 0) {
                        Ui.toast(a, "找不到定义");
                        return;
                    }
                    if (arr.length() == 1) {
                        JSONObject d = arr.optJSONObject(0);
                        openDefinition(a, currentFile, h, d);
                        return;
                    }
                    List<String[]> rows = new ArrayList<>();
                    List<JSONObject> defs = new ArrayList<>();
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject d = arr.optJSONObject(i);
                        if (d == null) continue;
                        defs.add(d);
                        rows.add(new String[]{
                                d.optString("name") + "  "
                                        + d.optString("type"),
                                shortPath(d.optString("path")) + ":"
                                        + d.optInt("line")});
                    }
                    showPickList(a, "跳转到定义", rows,
                            index -> openDefinition(a, currentFile, h,
                                    defs.get(index)));
                });
    }

    private static void openDefinition(Activity a, File currentFile, Host h,
                                       JSONObject d) {
        if (d == null) return;
        String path = d.optString("path");
        if (path.isEmpty() && currentFile != null) {
            path = currentFile.getAbsolutePath();
        }
        if (path.isEmpty()) {
            Ui.toast(a, "定义在内置模块里，无法打开文件");
            return;
        }
        h.onOpenFile(path, Math.max(1, d.optInt("line", 1)),
                Math.max(0, d.optInt("col", 0)),
                d.optString("name", ""));
    }

    private static void doRunTests(Activity a, File project) {
        if (project == null) {
            Ui.toast(a, "没有打开的项目");
            return;
        }
        Ui.toast(a, "正在运行测试…");
        runTests(a, project, project, json -> {
            JSONObject o = parse(json);
            if (!o.optBoolean("ok")) {
                showError(a, "测试运行失败", o);
                return;
            }
            String title = o.optInt("total") == 0 ? "没有发现测试"
                    : o.optBoolean("success") ? "测试全部通过"
                    : "测试未全部通过";
            String summary = "通过 " + o.optInt("passed")
                    + " · 失败 " + o.optInt("failed")
                    + " · 错误 " + o.optInt("errors")
                    + " · 跳过 " + o.optInt("skipped")
                    + "（共 " + o.optInt("total") + "）\n\n";
            Ui.showInfoDialog(a, title,
                    summary + truncate(o.optString("output"), 6000));
        });
    }

    // ---- Git UI ----

    private static void showGitStatus(Activity a, File project) {
        if (project == null) {
            Ui.toast(a, "没有打开的项目");
            return;
        }
        gitStatus(a, project, json -> {
            JSONObject o = parse(json);
            if (!o.optBoolean("ok")) {
                showError(a, "Git 状态失败", o);
                return;
            }
            if (o.optBoolean("no_repo")) {
                Ui.showInfoDialog(a, "Git 状态",
                        "还没有 Git 仓库。查看状态不会自动建仓；"
                                + "点「提交全部改动」时才会初始化。");
                return;
            }
            StringBuilder sb = new StringBuilder();
            sb.append("分支：").append(o.optString("branch", "-"));
            String head = o.optString("head");
            if (!head.isEmpty()) {
                sb.append("\nHEAD：").append(head.substring(0,
                        Math.min(8, head.length())));
            }
            if (o.optBoolean("initialized")) {
                sb.append("\n（已自动初始化 Git 仓库）");
            }
            if (o.optBoolean("clean")) {
                sb.append("\n\n工作区干净，没有改动。");
            } else {
                JSONObject staged = o.optJSONObject("staged");
                if (staged != null) {
                    appendList(sb, "已暂存·新增", staged.optJSONArray("add"));
                    appendList(sb, "已暂存·修改",
                            staged.optJSONArray("modify"));
                    appendList(sb, "已暂存·删除",
                            staged.optJSONArray("delete"));
                }
                appendList(sb, "未暂存改动", o.optJSONArray("unstaged"));
                appendList(sb, "未跟踪文件", o.optJSONArray("untracked"));
            }
            Ui.showInfoDialog(a, "Git 状态", sb.toString());
        });
    }

    private static void promptGitCommit(Activity a, File project, Host h) {
        if (project == null) {
            Ui.toast(a, "没有打开的项目");
            return;
        }
        Ui.showInputDialog(a, "提交全部改动", "提交信息，如：完成第一版",
                "", "提交", message -> {
                    if (message == null || message.trim().isEmpty()) {
                        Ui.toast(a, "提交信息不能为空");
                        return;
                    }
                    Ui.toast(a, "正在提交…");
                    gitCommit(a, project, message.trim(), json -> {
                        JSONObject o = parse(json);
                        if (!o.optBoolean("ok")) {
                            showError(a, "提交失败", o);
                            return;
                        }
                        if (!o.optBoolean("committed")) {
                            Ui.toast(a, o.optString("message",
                                    "没有可提交的改动"));
                            return;
                        }
                        String sha = o.optString("commit");
                        Ui.toast(a, "已提交 " + sha.substring(0,
                                Math.min(8, sha.length())));
                        h.onProjectChanged();
                    });
                });
    }

    private static void showGitDiff(Activity a, File project) {
        if (project == null) {
            Ui.toast(a, "没有打开的项目");
            return;
        }
        gitDiff(a, project, json -> {
            JSONObject o = parse(json);
            if (!o.optBoolean("ok")) {
                showError(a, "查看差异失败", o);
                return;
            }
            String diff = o.optString("diff");
            StringBuilder sb = new StringBuilder();
            if (diff.isEmpty()) {
                sb.append("已跟踪文件没有改动。");
            } else {
                sb.append(truncate(diff, 8000));
                if (o.optBoolean("truncated")) sb.append("\n…（已截断）");
            }
            appendList(sb, "未跟踪文件（不在 diff 里）",
                    o.optJSONArray("untracked"));
            Ui.showInfoDialog(a, "Git 差异", sb.toString());
        });
    }

    private static void showGitLog(Activity a, File project, Host h,
                                   boolean rollbackMode) {
        if (project == null) {
            Ui.toast(a, "没有打开的项目");
            return;
        }
        gitLog(a, project, json -> {
            JSONObject o = parse(json);
            if (!o.optBoolean("ok")) {
                showError(a, "读取历史失败", o);
                return;
            }
            JSONArray arr = o.optJSONArray("commits");
            if (arr == null || arr.length() == 0) {
                Ui.showInfoDialog(a, "提交历史",
                        "还没有提交。先在 Git 菜单里「提交全部改动」。");
                return;
            }
            List<String[]> rows = new ArrayList<>();
            List<JSONObject> commits = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject c = arr.optJSONObject(i);
                if (c == null) continue;
                commits.add(c);
                String msg = c.optString("message");
                int nl = msg.indexOf('\n');
                if (nl >= 0) msg = msg.substring(0, nl);
                rows.add(new String[]{msg,
                        c.optString("short") + "  "
                                + c.optString("author")});
            }
            showPickList(a, rollbackMode ? "选择要回滚到的提交" : "提交历史",
                    rows, index -> {
                        JSONObject c = commits.get(index);
                        if (rollbackMode) {
                            confirmRollback(a, project, h, c);
                        } else {
                            Ui.showInfoDialog(a, c.optString("short"),
                                    c.optString("message") + "\n\n"
                                            + c.optString("author")
                                            + "\n" + c.optString("commit"));
                        }
                    });
        });
    }

    /** Rollback is destructive: confirm twice, both times in red. */
    private static void confirmRollback(Activity a, File project, Host h,
                                        JSONObject commit) {
        String sha = commit.optString("commit");
        String shortSha = commit.optString("short");
        String msg = commit.optString("message");
        Ui.showDialog(a, "回滚到 " + shortSha + "？",
                "「" + msg + "」\n\n工作区和暂存区会恢复到这次提交的状态，"
                        + "未提交的改动会丢失（未跟踪的新文件会保留）。"
                        + "此操作无法撤销。",
                "继续", true,
                () -> Ui.showDialog(a, "再次确认回滚",
                        "确定要丢弃当前未提交改动，回滚到 " + shortSha
                                + " 吗？",
                        "确认回滚", true,
                        () -> {
                            Ui.toast(a, "正在回滚…");
                            gitRollback(a, project, sha, json -> {
                                JSONObject o = parse(json);
                                if (!o.optBoolean("ok")) {
                                    showError(a, "回滚失败", o);
                                    return;
                                }
                                Ui.toast(a, "已回滚到 " + shortSha);
                                h.onProjectChanged();
                            });
                        }));
    }

    // ---- Search / replace UI ----

    private static void promptSearchReplace(Activity a, File project,
                                            Host h) {
        if (project == null) {
            Ui.toast(a, "没有打开的项目");
            return;
        }
        LinearLayout col = Ui.col(a);
        EditText pattern = Ui.input(a, "搜索内容", "");
        EditText replacement = Ui.input(a, "替换为（可留空=删除）", "");
        LinearLayout regexRow = Ui.row(a);
        regexRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView regexLabel = Ui.text(a, "正则表达式", 14, Ui.TEXT, false);
        Switch regexSwitch = new Switch(a);
        Ui.styleSwitch(regexSwitch);
        regexRow.addView(regexLabel, Ui.lp(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        regexRow.addView(regexSwitch);
        col.addView(pattern);
        LinearLayout.LayoutParams rp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = Ui.dp(a, 12);
        col.addView(replacement, rp);
        LinearLayout.LayoutParams sp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.dp(a, 12);
        col.addView(regexRow, sp);
        Ui.showDialog(a, "项目搜索替换", null, col,
                new String[]{"取消", "预览"}, null,
                new Ui.DialogButton[]{null, () -> {
                    String p = pattern.getText().toString();
                    String r = replacement.getText().toString();
                    boolean regex = regexSwitch.isChecked();
                    if (p.isEmpty()) {
                        Ui.toast(a, "搜索内容不能为空");
                        return;
                    }
                    Ui.toast(a, "正在搜索…");
                    searchReplace(a, project, p, r, regex, false, json -> {
                        JSONObject o = parse(json);
                        if (!o.optBoolean("ok")) {
                            showError(a, "搜索失败", o);
                            return;
                        }
                        if (o.optInt("totalMatches") == 0) {
                            Ui.showInfoDialog(a, "搜索替换",
                                    "没有找到「" + p + "」。");
                            return;
                        }
                        StringBuilder sb = new StringBuilder();
                        sb.append("共 ").append(o.optInt("totalMatches"))
                                .append(" 处，")
                                .append(o.optInt("totalFiles"))
                                .append(" 个文件：\n");
                        JSONArray files = o.optJSONArray("files");
                        if (files != null) {
                            for (int i = 0; i < files.length(); i++) {
                                JSONObject f = files.optJSONObject(i);
                                if (f == null) continue;
                                sb.append("\n").append(f.optString("path"))
                                        .append("（")
                                        .append(f.optInt("count"))
                                        .append(" 处）");
                                JSONArray preview =
                                        f.optJSONArray("preview");
                                if (preview != null) {
                                    for (int j = 0;
                                         j < preview.length(); j++) {
                                        JSONObject pv =
                                                preview.optJSONObject(j);
                                        if (pv == null) continue;
                                        sb.append("\n  ")
                                                .append(pv.optInt("line"))
                                                .append(": ")
                                                .append(pv.optString("text"))
                                                .append("\n    → ")
                                                .append(pv.optString(
                                                        "replaced"));
                                    }
                                }
                            }
                        }
                        Ui.showDialog(a, "替换预览",
                                truncate(sb.toString(), 8000),
                                "应用替换", false,
                                () -> searchReplace(a, project, p, r,
                                        regex, true, json2 -> {
                                            JSONObject o2 = parse(json2);
                                            if (!o2.optBoolean("ok")) {
                                                showError(a, "替换失败", o2);
                                                return;
                                            }
                                            Ui.toast(a, "已替换 "
                                                    + o2.optInt("totalMatches")
                                                    + " 处");
                                            h.onProjectChanged();
                                        }));
                    });
                }});
    }

    // ---- requirements UI ----

    private static void confirmRequirementsInstall(Activity a,
                                                   File project) {
        if (project == null) {
            Ui.toast(a, "没有打开的项目");
            return;
        }
        Ui.showDialog(a, "安装 requirements.txt",
                "逐行安装项目 requirements.txt 里的纯 Python 包"
                        + "（源用 Pip 设置里的选择）。已预置的包会跳过。",
                "开始安装", false,
                () -> {
                    Ui.toast(a, "正在安装，稍等…");
                    requirementsInstall(a, project, json -> {
                        JSONObject o = parse(json);
                        StringBuilder sb = new StringBuilder();
                        appendList(sb, "已安装", o.optJSONArray("installed"));
                        JSONArray failed = o.optJSONArray("failed");
                        if (failed != null && failed.length() > 0) {
                            sb.append("\n\n安装失败：");
                            for (int i = 0; i < failed.length(); i++) {
                                JSONObject f = failed.optJSONObject(i);
                                if (f == null) continue;
                                sb.append("\n· ").append(f.optString("line"))
                                        .append("：")
                                        .append(f.optString("error"));
                            }
                        }
                        appendList(sb, "说明", o.optJSONArray("notes"));
                        if (sb.length() == 0) {
                            sb.append(o.optString("message",
                                    "requirements.txt 里没有要装的包。"));
                        }
                        Ui.showInfoDialog(a, "安装结果",
                                truncate(sb.toString().trim(), 6000));
                    });
                });
    }

    private static void confirmRequirementsExport(Activity a, File project,
                                                  Host h) {
        if (project == null) {
            Ui.toast(a, "没有打开的项目");
            return;
        }
        File req = new File(project, "requirements.txt");
        String message = req.isFile()
                ? "会覆盖项目现有的 requirements.txt，写入当前已装的包。"
                : "把当前已装的包写入项目 requirements.txt。";
        Ui.showDialog(a, "导出已装包", message, "导出", req.isFile(),
                () -> requirementsExport(a, project, json -> {
                    JSONObject o = parse(json);
                    if (!o.optBoolean("ok")) {
                        showError(a, "导出失败", o);
                        return;
                    }
                    Ui.showInfoDialog(a, "已导出",
                            "已写入 " + o.optInt("count") + " 个包到\n"
                                    + o.optString("path") + "\n\n"
                                    + truncate(o.optString("content"),
                                            3000));
                    h.onProjectChanged();
                }));
    }

    // ---- small UI helpers ----

    private interface PickCallback {
        void onPick(int index);
    }

    /** Clickable two-line rows in a Ui dialog. rows[i] = {title, sub}. */
    private static void showPickList(Activity a, String title,
                                     List<String[]> rows,
                                     PickCallback callback) {
        LinearLayout col = Ui.col(a);
        Dialog[] holder = new Dialog[1];
        for (int i = 0; i < rows.size(); i++) {
            final int index = i;
            LinearLayout rowCol = Ui.col(a);
            rowCol.setPadding(Ui.dp(a, 12), Ui.dp(a, 8),
                    Ui.dp(a, 12), Ui.dp(a, 8));
            rowCol.setBackground(Ui.ripple(a, 12));
            rowCol.setClickable(true);
            rowCol.setMinimumHeight(Ui.dp(a, 56));
            Ui.pressable(rowCol);
            TextView t = Ui.text(a, rows.get(i)[0], 15, Ui.TEXT, false);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setContentDescription(rows.get(i)[0]);
            rowCol.addView(t);
            if (rows.get(i).length > 1 && !rows.get(i)[1].isEmpty()) {
                TextView s = Ui.text(a, rows.get(i)[1], 12, Ui.MUTED,
                        false);
                s.setSingleLine(true);
                s.setEllipsize(android.text.TextUtils.TruncateAt.END);
                s.setContentDescription(rows.get(i)[1]);
                rowCol.addView(s);
            }
            rowCol.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                callback.onPick(index);
            });
            col.addView(rowCol);
            if (i < rows.size() - 1) col.addView(Ui.divider(a));
        }
        holder[0] = Ui.showDialog(a, title, null, col,
                new String[]{"取消"}, null, new Ui.DialogButton[]{null});
    }

    private static JSONObject parse(String json) {
        try {
            return new JSONObject(json == null ? "{}" : json);
        } catch (Exception e) {
            JSONObject o = new JSONObject();
            put(o, "ok", false);
            put(o, "message", json == null ? "" : json);
            return o;
        }
    }

    private static void showError(Activity a, String title, JSONObject o) {
        Ui.showInfoDialog(a, title,
                o.optString("message", "未知错误"));
    }

    private static void appendList(StringBuilder sb, String label,
                                   JSONArray arr) {
        if (arr == null || arr.length() == 0) return;
        sb.append("\n\n").append(label).append("（")
                .append(arr.length()).append("）：");
        for (int i = 0; i < arr.length(); i++) {
            sb.append("\n· ").append(arr.optString(i));
        }
    }

    private static String joinLines(JSONArray arr) {
        if (arr == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(arr.optString(i));
        }
        return sb.toString();
    }

    private static String truncate(String s, int cap) {
        if (s == null) return "";
        return s.length() > cap ? s.substring(0, cap) + "\n…（已截断）" : s;
    }

    private static String shortPath(String path) {
        if (path == null || path.isEmpty()) return "当前文件";
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }
}
