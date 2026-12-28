package com.yuez.yupy;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * sh terminal, command-line style: type directly after the $ prompt in
 * the terminal text, Enter executes. While a command is running, typed
 * lines go to its stdin. No separate input box.
 */
public class TerminalActivity extends Activity {
    private static final String MARKER = "__YUPY_DONE_";
    private static final java.util.regex.Pattern MARKER_PATTERN =
            java.util.regex.Pattern.compile(MARKER + "(\\d+)__(.*)__\\n?");
    // Precompiled (290 hot-path): appendChunk used
    // String.replaceAll, recompiling both patterns on every
    // finished command.
    private static final java.util.regex.Pattern MARKER_OK_PATTERN =
            java.util.regex.Pattern.compile(MARKER + "0__.*__\\n?");
    private static final java.util.regex.Pattern MARKER_EXIT_PATTERN =
            java.util.regex.Pattern.compile(MARKER + "(\\d+)__.*__\\n?");
    // Compiled once (300 batch 3): rewriteEchoDashE runs on
    // every shell command and recompiled this each time.
    private static final java.util.regex.Pattern ECHO_DASH_E_P =
            java.util.regex.Pattern.compile(
                    "^echo\\s+-([en]+)(?:\\s+('[^']*'|\"[^\"]*\"|\\S+))?\\s*$");
    private Prefs prefs;
    private InlineConsoleView console;
    private Process process;
    private OutputStream stdin;
    private Thread readerThread;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<String> history = new ArrayList<>();
    // History file dirty flag (300 batch 3): persistHistory
    // rewrote the whole file on the main thread per command
    // and again identically in onPause/onDestroy. Writes
    // now happen only when history actually changed since
    // the last successful persist; loadHistory leaves it
    // clean: its in-memory de-dup/trim reaches the file on
    // the next real change, as the visible history is the
    // same either way.
    private boolean historyDirty300;
    private int historyIndex = 0;
    private String historyDraft = "";
    private volatile boolean alive;
    private boolean busy;
    private String pending = "";
    private boolean darkTheme;
    // Interactive python / file run inside the terminal, via :run process.
    private Messenger pyService;
    private boolean pyBound;
    private boolean pyRunning;
    private boolean pyRepl;
    private boolean pyAwaitingInput;
    private boolean pyReplReady;
    private final Queue<String> pyQueue = new ArrayDeque<>();
    private final ExecutorService pipExec = Ui.safeExec();
    private boolean pipBusy;
    private final StringBuilder termOutput = new StringBuilder();
    private Integer lastExit;
    private String lastConsoleFile = "";
    private boolean snapshotScheduled;
    private final Runnable snapshotTask = () -> {
        snapshotScheduled = false;
        writeConsoleSnapshot();
    };

    private final Messenger pyClient = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message msg) {
            Bundle b = msg.getData();
            switch (msg.what) {
                case RunnerService.MSG_OUTPUT:
                    termAppend(b.getString("text", ""));
                    break;
                case RunnerService.MSG_INPUT_REQUEST: {
                    String prompt = b.getString("prompt", "");
                    if (!prompt.isEmpty()) termAppend(prompt);
                    console.flushOutput();
                    String queued = pyQueue.poll();
                    if (queued != null) {
                        pyAwaitingInput = false;
                        sendPyInput(queued);
                    } else {
                        pyAwaitingInput = true;
                        console.focusAndShowKeyboard();
                    }
                    break;
                }
                case RunnerService.MSG_REPL_MORE: {
                    console.flushOutput();
                    pyReplReady = true;
                    String queued = pyQueue.poll();
                    if (queued != null) {
                        pyReplReady = false;
                        sendPyReplLine(queued);
                    } else {
                        console.focusAndShowKeyboard();
                    }
                    break;
                }
                case RunnerService.MSG_EXIT: {
                    int code = b.getInt("code", 0);
                    lastExit = code;
                    pyRunning = false;
                    pyAwaitingInput = false;
                    pyQueue.clear();
                    termAppend("[程序已结束 · 退出码 " + code + "]\n" + promptText());
                    console.flushOutput();
                    writeConsoleSnapshotNow();
                    unbindPy();
                    break;
                }
                default:
                    super.handleMessage(msg);
            }
        }
    });

    private final ServiceConnection pyConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            pyService = new Messenger(binder);
            pyBound = true;
            if (pendingPyStart != null) {
                Runnable r = pendingPyStart;
                pendingPyStart = null;
                if (!isFinishing() && !isDestroyed()) r.run();
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            pyBound = false;
            pyService = null;
            if (pyRunning) {
                pyRunning = false;
                pyRepl = false;
                pyAwaitingInput = false;
                pyReplReady = false;
                pyQueue.clear();
                termAppend("[已停止]\n" + promptText());
                console.flushOutput();
            }
        }
    };
    private Runnable pendingPyStart;
    private String promptDir;
    private boolean welcomed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        prefs = new Prefs(this);
        loadHistory();
        buildUi();
        startShell();
        console.focusAndShowKeyboard();
    }

    private void buildUi() {
        Ui.EditorTheme theme = Ui.EditorTheme.of(prefs.editorDark());
        darkTheme = theme.dark;
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(theme.bg);
        // Same cap as ConsoleActivity (vc292 landscape
        // audit): top bar, terminal and keys bar stretched
        // the full tablet width while every other capped
        // page centred at 1040/1280dp.
        Ui.applySidePad(root,
                () -> Ui.capForWidth(this, 1040, 1280));
        Ui.safeBottom(root);
        LinearLayout bar = Ui.topBar(this, "终端", null, true);
        android.widget.ImageView dots = Ui.iconBtn(this, R.drawable.ic_dots, "更多");
        dots.setOnClickListener(v -> ConsoleMenu.showOverflow(this, dots, console, darkTheme, menuHost));
        bar.addView(dots);
        root.addView(bar, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));

        console = new InlineConsoleView(this);
        console.initTheme(theme.bg, theme.fg, theme.inputFg, prefs.termFontSize());
        console.setFontFamily(prefs.fontFamily());
        console.setListener(new InlineConsoleView.Listener() {
            @Override
            public void onLine(String line) { handleLine(line); }

            @Override
            public boolean onHistoryKey(int delta) {
                historyStep(delta);
                return true;
            }

            @Override
            public void onControlKey(String key) { handleControlKey(key); }

            @Override
            public void onFnKey(String key) { handleFnKey(key); }
        });
        console.setOnLongClickListener(v -> {
            ConsoleMenu.showLongPress(this, console, darkTheme, menuHost);
            return true;
        });
        root.addView(console, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        root.addView(ConsoleMenu.keysBar(this, console, darkTheme, menuHost,
                "\t"), Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);
        Ui.enter(console, 40);
    }


    private final ConsoleMenu.Host menuHost = new ConsoleMenu.Host() {
        @Override public boolean isRunning() { return busy || pyRunning; }
        @Override public String stopLabel() {
            return pyRunning ? "停止 Python (Ctrl+C)" : "中断命令 (Ctrl+C)";
        }
        @Override public void onStop() { interrupt(); }
        @Override public void onControlKey(String key) { handleControlKey(key); }
        @Override public void onFnKey(String key) { handleFnKey(key); }
        @Override public boolean hasRedactedLog() { return true; }
        @Override public void onCopyRedactedLog() {
            String report = ConsoleMenu.redactedReport(
                    "终端", null, termOutput.toString());
            boolean ok = Ui.copyToClipboard(
                    TerminalActivity.this, "PyNova 脱敏日志", report);
            Ui.notice(TerminalActivity.this,
                    ok ? "已复制脱敏日志" : "复制失败，日志太长");
        }
        @Override public java.util.List<Ui.MenuItem> extraOverflowItems() {
            java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
            java.util.List<Ui.MenuItem> quick = new java.util.ArrayList<>();
            for (String cmd : new String[]{"python", "pip list", "python --version", "ls", "pwd", "clear"}) {
                quick.add(new Ui.MenuItem(R.drawable.ic_terminal, cmd, () -> {
                    if (busy || pyRunning) { Ui.notice(TerminalActivity.this, "命令运行中"); return; }
                    console.typeAndSubmit(cmd);
                }));
            }
            items.add(Ui.MenuItem.sub(R.drawable.ic_terminal, "快捷命令", quick));
            items.add(new Ui.MenuItem(R.drawable.ic_chevron_up, "上一条历史", () -> historyStep(-1)));
            items.add(new Ui.MenuItem(R.drawable.ic_chevron_down, "下一条历史", () -> historyStep(1)));
            items.add(new Ui.MenuItem(R.drawable.ic_refresh, "重启终端", () -> {
                termAppend("\n[重启终端]\n");
                console.flushOutput();
                restartShell();
                console.focusAndShowKeyboard();
            }));
            return items;
        }
    };

    private void interrupt() {
        console.replaceCurrentInput("");
        if (pyRunning) {
            termAppend("^C\n");
            console.flushOutput();
            stopPython();
            return;
        }
        termAppend("^C\n[已中断]\n" + promptText());
        console.flushOutput();
        busy = false;
        pending = "";
        restartShellQuiet();
        console.focusAndShowKeyboard();
    }

    private void handleControlKey(String key) {
        switch (key) {
            case "C":
            case "Z":
                interrupt();
                break;
            case "D":
                if (pyRunning && pyRepl) {
                    stopPython();
                } else if (pyRunning && pyAwaitingInput) {
                    pyAwaitingInput = false;
                    Message m = Message.obtain(null, RunnerService.MSG_INPUT);
                    Bundle b = new Bundle();
                    b.putBoolean("eof", true);
                    m.setData(b);
                    m.replyTo = pyClient;
                    sendPy(m);
                } else if (busy) {
                    writeStdin("\u0004");
                } else {
                    finish();
                }
                break;
            case "L":
                console.clearOutput();
                termOutput.setLength(0);
                termAppend(promptText());
                console.flushOutput();
                break;
            default:
                break;
        }
    }

    private void handleFnKey(String key) {
        switch (key) {
            case "↑": historyStep(-1); break;
            case "↓": historyStep(1); break;
            case "←": {
                int at = Math.max(0, console.getSelectionStart() - 1);
                console.setSelection(at);
                break;
            }
            case "→": {
                int at = Math.min(console.getText().length(), console.getSelectionStart() + 1);
                console.setSelection(at);
                break;
            }
            case "Home":
                console.setSelection(Math.max(0, console.getText().length()
                        - console.getCurrentInput().length()));
                break;
            case "End":
                console.setSelection(console.getText().length());
                break;
            case "PgUp": console.scrollBy(0, -console.getHeight() / 2); break;
            case "PgDn": console.scrollBy(0, console.getHeight() / 2); break;
            case "Tab": console.insertAtInput("\t"); break;
            case "Esc": console.replaceCurrentInput(""); break;
            default:
                if (busy) {
                    // Forward F-keys to the running program as escape codes.
                    int n = 0;
                    try { n = Integer.parseInt(key.substring(1)); } catch (Exception ignored) {}
                    if (n >= 1 && n <= 12) writeStdin("\u001b[" + (10 + n) + "~");
                } else {
                    Ui.notice(this, key + " 在终端空闲时没有对应动作");
                }
                break;
        }
        if (console.isInputEnabled()) console.focusAndShowKeyboard();
    }

    // ---------- python / pip inside the terminal ----------

    private void bindPy(Runnable onReady) {
        if (pyBound && pyService != null) {
            onReady.run();
            return;
        }
        pendingPyStart = onReady;
        bindService(new Intent(this, RunnerService.class), pyConn, Context.BIND_AUTO_CREATE);
    }

    private void unbindPy() {
        if (pyBound) {
            try { unbindService(pyConn); } catch (Exception ignored) {}
            pyBound = false;
            pyService = null;
        }
    }

    private void sendPy(Message m) {
        try {
            if (pyService != null) pyService.send(m);
        } catch (RemoteException ignored) {}
    }

    private void sendPyInput(String text) {
        Message m = Message.obtain(null, RunnerService.MSG_INPUT);
        Bundle b = new Bundle();
        b.putString("text", text);
        m.setData(b);
        m.replyTo = pyClient;
        sendPy(m);
    }

    private void sendPyReplLine(String line) {
        Message m = Message.obtain(null, RunnerService.MSG_REPL_LINE);
        Bundle b = new Bundle();
        b.putString("line", line);
        m.setData(b);
        m.replyTo = pyClient;
        sendPy(m);
    }

    private void startPythonRepl() {
        lastConsoleFile = "";
        lastExit = null;
        pyRunning = true;
        pyRepl = true;
        pyReplReady = false;
        bindPy(() -> {
            Message m = Message.obtain(null, RunnerService.MSG_REPL_START);
            Bundle b = new Bundle();
            b.putString("workDir", shellCwd().getAbsolutePath());
            b.putString("sitePackages", RunnerService.sitePackagesPath(this));
            b.putInt("ompThreads", prefs.ompThreads());
            b.putString("interpreterName", prefs.interpreterName());
            m.setData(b);
            m.replyTo = pyClient;
            sendPy(m);
        });
    }

    private void stopPython() {
        if (pyService != null) {
            Message m = Message.obtain(null, RunnerService.MSG_STOP);
            m.replyTo = pyClient;
            sendPy(m);
        }
        // onServiceDisconnected prints the stopped line and prompt.
    }

    private File resolvePythonFile(String name) {
        File inCwd = new File(shellCwd(), name);
        if (inCwd.isFile()) return inCwd;
        File direct = new File(prefs.projectsDir(), name);
        if (direct.isFile()) return direct;
        File[] projects = prefs.projectsDir().listFiles();
        if (projects != null) {
            for (File proj : projects) {
                if (!proj.isDirectory()) continue;
                File f = new File(proj, name);
                if (f.isFile()) return f;
            }
        }
        File abs = new File(name);
        return abs.isFile() ? abs : null;
    }

    private void runPythonFile(File file, List<String> args) {
        lastConsoleFile = file.getAbsolutePath();
        lastExit = null;
        pyRunning = true;
        pyRepl = false;
        bindPy(() -> {
            Message m = Message.obtain(null, RunnerService.MSG_RUN);
            Bundle b = new Bundle();
            b.putString("path", file.getAbsolutePath());
            // cwd stays the shell's current directory, like a real
            // terminal running `python dir/file.py`.
            b.putString("workDir", shellCwd().getAbsolutePath());
            b.putString("sitePackages", RunnerService.sitePackagesPath(this));
            b.putInt("ompThreads", prefs.ompThreads());
            b.putString("interpreterName", prefs.interpreterName());
            b.putStringArrayList("args", new ArrayList<>(args));
            m.setData(b);
            m.replyTo = pyClient;
            sendPy(m);
        });
    }

    // vc372 batch3: shell-like splitting. An empty quoted
    // argument (python a.py "" x) used to vanish, shifting
    // every later argv; backslash escapes (a\ b, \" inside
    // double quotes) were kept literally and split the arg.
    static List<String> splitArgs(String cmd) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        boolean started = false;
        for (int i = 0; i < cmd.length(); i++) {
            char c = cmd.charAt(i);
            if (quote == '\'') {
                if (c == '\'') quote = 0;
                else cur.append(c);
            } else if (quote == '"') {
                if (c == '"') quote = 0;
                else if (c == '\\' && i + 1 < cmd.length()
                        && "\"$`\\\n".indexOf(cmd.charAt(i + 1)) >= 0) {
                    cur.append(cmd.charAt(++i));
                } else cur.append(c);
            } else if (c == '"' || c == '\'') {
                quote = c;
                started = true;
            } else if (c == '\\' && i + 1 < cmd.length()) {
                cur.append(cmd.charAt(++i));
                started = true;
            } else if (Character.isWhitespace(c)) {
                if (started) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    started = false;
                }
            } else {
                cur.append(c);
                started = true;
            }
        }
        if (started) out.add(cur.toString());
        return out;
    }

    /** "[A-Za-z_][A-Za-z0-9_.]*" without recompiling the
     *  regex per python -m command (302 hot-path batch 5). */
    private static boolean isModuleName302(String s) {
        if (s.isEmpty()) return false;
        char first302 = s.charAt(0);
        if (!((first302 >= 'A' && first302 <= 'Z')
                || (first302 >= 'a' && first302 <= 'z')
                || first302 == '_')) {
            return false;
        }
        for (int i302 = 1; i302 < s.length(); i302++) {
            char c302 = s.charAt(i302);
            if (!((c302 >= 'A' && c302 <= 'Z')
                    || (c302 >= 'a' && c302 <= 'z')
                    || (c302 >= '0' && c302 <= '9')
                    || c302 == '_' || c302 == '.')) {
                return false;
            }
        }
        return true;
    }

    /** Returns true if the command was handled as python/pip. */
    private boolean handlePythonCommand(String cmd) {
        List<String> args = splitArgs(cmd);
        if (args.isEmpty()) return false;
        String head = args.get(0);
        if (head.equals("python") || head.equals("python3")) {
            if (args.size() == 1) {
                startPythonRepl();
                return true;
            }
            String a1 = args.get(1);
            if (a1.equals("--version") || a1.equals("-V") || a1.equals("-v")) {
                lastExit = 0;
                printLine("Python " + BuildConfig.PY_VERSION);
                prompt();
                return true;
            }
            if (a1.equals("-c")) {
                if (args.size() < 3) {
                    failLine("用法：python -c \"代码\"", 2);
                    prompt();
                    return true;
                }
                try {
                    File tmp = new File(tempRunDirCleaned(), "terminal-c.py");
                    Io.write(tmp, args.get(2) + "\n");
                    printLine("[运行快照（临时副本）terminal-c.py]");
                    runPythonFile(tmp, args.subList(3, args.size()));
                } catch (Exception e) {
                    failLine("运行失败：" + e.getMessage(), 1);
                    prompt();
                }
                return true;
            }
            if (a1.equals("-m") && args.size() >= 3 && args.get(2).equals("pip")) {
                handlePip(args.subList(2, args.size()));
                return true;
            }
            if (a1.equals("-m") && args.size() >= 3
                    && isModuleName302(args.get(2))) {
                try {
                    File tmp = new File(tempRunDirCleaned(), "terminal-m.py");
                    Io.write(tmp, "import runpy, sys\n"
                            + "sys.argv = ['" + args.get(2) + "']"
                            + " + sys.argv[1:]\n"
                            + "runpy.run_module('" + args.get(2)
                            + "', run_name='__main__')\n");
                    printLine("[python -m " + args.get(2) + "]");
                    runPythonFile(tmp, args.subList(3, args.size()));
                } catch (Exception e) {
                    failLine("运行失败：" + e.getMessage(), 1);
                    prompt();
                }
                return true;
            }
            if (a1.startsWith("-")) {
                failLine("不支持的 python 参数 " + a1
                        + "；支持：python / python 文件.py / python -c 代码 / python -m 模块", 2);
                prompt();
                return true;
            }
            File file = resolvePythonFile(a1);
            if (file == null) {
                failLine("找不到文件 " + a1 + "（在项目目录里找过）", 1);
                prompt();
                return true;
            }
            runPythonFile(file, args.subList(2, args.size()));
            return true;
        }
        if (head.equals("pip") || head.equals("pip3")) {
            handlePip(args);
            return true;
        }
        return false;
    }

    /**
     * requirements.txt: keep the WHOLE spec line (constraints,
     * extras, markers) for PipCore -- splitting on whitespace used
     * to drop "flask>=2, <3" down to "flask>=2," and markers were
     * lost. Inline comments, backslash continuations, --hash
     * tokens and nested -r (relative to the including file) are
     * handled; other option lines are skipped.
     */
    private void collectRequirements(File req, List<String> names,
            int depth, java.util.Set<String> seen) throws Exception {
        if (depth > 8 || !seen.add(req.getCanonicalPath())) return;
        // vc376: shared parser (continuations/comments/--hash)
        for (String t : PipCore.requirementLines(Io.read(req, 1024L * 1024)) /*vc380*/) {
            if (t.startsWith("-r ") || t.startsWith("--requirement ")) {
                String rel = t.substring(t.indexOf(' ') + 1).trim();
                File nested = new File(req.getParentFile(), rel);
                if (!nested.isFile()) nested = resolvePythonFile(rel);
                if (nested == null || !nested.isFile()) {
                    throw new Exception("找不到嵌套的 " + rel);
                }
                collectRequirements(nested, names, depth + 1, seen);
                continue;
            }
            if (t.startsWith("-")) {
                // vc376: an option line (--index-url etc.) used to
                // abort the whole install; skip it visibly instead
                // (source is chosen in Pip settings).
                printLine("跳过不支持的选项行：" + t);
                continue;
            }
            names.add(t);
        }
    }

    private void handlePip(List<String> args) {
        PipCore core = new PipCore(this);
        String sub = args.size() > 1 ? args.get(1) : "";
        switch (sub) {
            case "--version":
            case "-V":
                lastExit = 0;
                printLine("pip (PyNova 内置 · " + core.sourceName() + ") · Python " + BuildConfig.PY_VERSION);
                prompt();
                break;
            case "list": {
                lastExit = 0;
                printLine("Package        Version");
                printLine("-------------- -------");
                for (String[] row : core.listInstalled()) {
                    String ver = row[1];
                    if ("内置".equals(ver) || "已禁用".equals(ver)) {
                        ver = PipCore.builtinVersion(row[0])
                                + ("已禁用".equals(row[1]) ? "（已禁用）" : "");
                    } else if ("库包".equals(ver)) {
                        ver = core.installedVersion(row[0]);
                        if (ver.isEmpty()) ver = "-";
                    }
                    printLine(String.format(java.util.Locale.US, "%-14s %s", row[0], ver));
                }
                prompt();
                break;
            }
            case "install": {
                if (args.size() < 3) {
                    failLine("用法：pip install 包名", 2);
                    prompt();
                    break;
                }
                if (pipBusy) {
                    printLine("正在装包，等一下");
                    prompt();
                    break;
                }
                pipBusy = true;
                List<String> names = new ArrayList<>();
                boolean upgrade = false;
                boolean sawReq384 = false;
                String reqError = null;
                for (int i = 2; i < args.size(); i++) {
                    String a = args.get(i);
                    if (a.equals("-U") || a.equals("--upgrade")) {
                        upgrade = true;
                    } else if (a.equals("-r") || a.equals("--requirement")) {
                        if (i + 1 >= args.size()) {
                            reqError = "用法：pip install -r requirements.txt";
                            break;
                        }
                        File req = resolvePythonFile(args.get(++i));
                        if (req == null) {
                            reqError = "找不到 " + args.get(i);
                            break;
                        }
                        sawReq384 = true;
                        try {
                            collectRequirements(req, names, 0,
                                    new java.util.HashSet<>());
                        } catch (Exception e) {
                            reqError = "读不了 " + args.get(i)
                                    + "：" + e.getMessage();
                            break;
                        }
                    } else if (a.startsWith("-")) {
                        reqError = "暂不支持 pip 参数 " + a
                                + "（支持 -U/--upgrade、-r/--requirement）";
                        break;
                    } else {
                        names.add(a);
                    }
                }
                if (reqError != null || names.isEmpty()) {
                    pipBusy = false;
                    if (reqError == null && sawReq384) {
                        // vc384: a requirements file with only
                        // option/comment lines is not a usage
                        // error; nothing to install, exit 0.
                        lastExit = 0;
                        printLine("requirements 里没有要安装的包"
                                + "（选项行已跳过）");
                    } else {
                        failLine(reqError != null ? reqError
                                : "用法：pip install 包名 / -r requirements.txt", 2);
                    }
                    prompt();
                    break;
                }
                final boolean doUpgrade = upgrade;
                printLine("使用" + core.sourceName() + "安装 …");
                console.flushOutput();
                pipExec.execute(() -> {
                    for (String name : names) {
                        try {
                            PipCore.Progress prog = msg -> ui.post(() -> {
                                printLine(msg);
                                console.flushOutput();
                            });
                            List<String> notes = doUpgrade
                                    ? core.installUpgrade(name, prog)
                                    : core.install(name, prog);
                            ui.post(() -> {
                                for (String n : notes) printLine(n);
                                console.flushOutput();
                            });
                        } catch (Exception e) {
                            ui.post(() -> {
                                failLine("安装失败：" + PipCore.friendlyError(e), 1);
                                if (core.useMirror()
                                        && !PipCore.friendlyError(e).contains("替代：")) {
                                    printLine("可输入 pip source official 切官方源重试");
                                }
                                console.flushOutput();
                            });
                        }
                    }
                    ui.post(() -> {
                        pipBusy = false;
                        prompt();
                    });
                });
                break;
            }
            case "uninstall": {
                // vc372: -y/--yes accepted, several packages
                // uninstalled in one command (only the first
                // used to go, the rest silently ignored, and
                // "-y" itself was reported as not installed).
                List<String> targets = new ArrayList<>();
                String badOpt = null;
                for (int i = 2; i < args.size(); i++) {
                    String a = args.get(i);
                    if (a.equals("-y") || a.equals("--yes")) continue;
                    if (a.startsWith("-")) { badOpt = a; break; }
                    targets.add(a);
                }
                if (badOpt != null) {
                    failLine("暂不支持 pip 参数 " + badOpt
                            + "（支持 -y/--yes）", 2);
                } else if (targets.isEmpty()) {
                    failLine("用法：pip uninstall [-y] 包名…", 2);
                } else {
                    boolean allOk = true;
                    for (String target : targets) {
                        if (PipCore.BUILTIN.contains(
                                PipCore.normalize(target))) {
                            allOk = false;
                            printLine("错误（stderr）：" + target
                                    + " 是内置包，不能卸载");
                        } else if (core.uninstall(target)) {
                            printLine("已卸载 " + target);
                        } else {
                            allOk = false;
                            printLine("错误（stderr）：没有装过 "
                                    + target);
                        }
                    }
                    lastExit = allOk ? 0 : 1;
                    if (!allOk) printLine("[退出码 1]");
                }
                prompt();
                break;
            }
            case "source":
            case "config": {
                if (args.size() >= 3) {
                    String id = PipCore.resolveSourceId(args.get(2));
                    if (id != null) {
                        core.setSourceId(id);
                        printLine("已切换到" + core.sourceName());
                    } else {
                        failLine("用法：pip source tsinghua|aliyun|douban|ustc|huawei|tencent|official", 2);
                    }
                } else {
                    printLine("当前源：" + core.sourceName()
                            + "（pip source tsinghua|aliyun|douban|ustc|huawei|tencent|official 切换）");
                }
                prompt();
                break;
            }
            default:
                failLine("不支持的 pip 子命令"
                        + (sub.isEmpty() ? "" : " " + sub)
                        + "；支持：pip list / install 包名 / uninstall 包名 / source / --version", 2);
                prompt();
                break;
        }
    }

    private void printLine(String s) {
        termAppend(s + "\n");
    }

    /**
     * Internal-command failure: explicit stderr-style line plus a
     * non-zero exit code the user (and the AI snapshot) can read,
     * same contract as a shell command's [退出码 N].
     */
    private void failLine(String s, int code) {
        lastExit = code;
        printLine("错误（stderr）：" + s);
        printLine("[退出码 " + code + "]");
    }

    private String promptText() {
        // Prompt is just "$" (Yue: 去掉默认项目，只保留 $);
        // cwd is still synced from the shell's real $PWD after
        // every command for pwd/snapshot, just not displayed.
        return "$ ";
    }

    private void prompt() {
        termAppend(promptText());
        console.flushOutput();
        console.focusAndShowKeyboard();
    }

    /** Shell cwd if known and still there, else the initial dir. */
    private File shellCwd() {
        if (promptDir != null) {
            File d = new File(promptDir);
            if (d.isDirectory()) return d;
        }
        return initialWorkDir();
    }

    /** Unified start cwd: snapshot project dir, else 默认项目. */
    private File initialWorkDir() {
        try {
            File snapFile = new File(getFilesDir(), "ai_context.json");
            if (snapFile.isFile()) {
                String projectDir = new JSONObject(Io.read(snapFile))
                        .optString("projectDir", "");
                if (!projectDir.isEmpty()
                        && new File(projectDir).isDirectory()) {
                    return new File(projectDir);
                }
            }
        } catch (Exception ignored) {}
        File def = new File(prefs.projectsDir(), "默认项目");
        if (!def.exists()) def.mkdirs();
        return def.isDirectory() ? def : prefs.projectsDir();
    }

    /** Temp run dir (TempFiles rules: bounded + aged cleanup). */
    private File tempRunDirCleaned() {
        return TempFiles.dir(this);
    }

    /** Stubs for python/pip/git/zip: see ShellStubs (stderr + 127). */
    private File ensureWrapperBin() {
        return ShellStubs.ensureBin(this);
    }

    /** Android sh echo -e is unreliable (may print -e literally or
     *  swallow escapes). Rewrite a lone `echo -e/-n/-en <one arg>`
     *  to printf %b, which interprets escapes the same way without
     *  dropping output. Anything more complex passes through as-is. */
    static String rewriteEchoDashE(String cmd) {
        java.util.regex.Matcher m = ECHO_DASH_E_P.matcher(cmd);
        if (!m.matches()) return cmd;
        String flags = m.group(1);
        String arg = m.group(2);
        boolean newline = !flags.contains("n");
        if (arg == null) return newline ? "printf '\\n'" : "printf ''";
        return "printf '%b" + (newline ? "\\n" : "") + "' " + arg;
    }

    private void startShell() { startShell(false); }

    private void startShell(boolean quiet) {
        try {
            // Resident shell: cd/export really persist in this
            // process. On restart keep the last cwd if it exists.
            File workDir = shellCwd();
            String shell = prefs.shellPath();
            if (!new File(shell).exists()) shell = "/system/bin/sh";
            ProcessBuilder pb = new ProcessBuilder(shell);
            pb.directory(workDir);
            pb.redirectErrorStream(true);
            pb.environment().put("TERM", "xterm-256color");
            pb.environment().put("HOME", getFilesDir().getAbsolutePath());
            pb.environment().put("PYTHONPATH", RunnerService.sitePackagesPath(this));
            File bin = ensureWrapperBin();
            String oldPath = pb.environment().get("PATH");
            pb.environment().put("PATH", bin.getAbsolutePath() + ":"
                    + (oldPath == null || oldPath.isEmpty()
                            ? "/system/bin:/system/xbin" : oldPath));
            if (prefs.ompThreads() > 0) {
                pb.environment().put("OMP_NUM_THREADS", String.valueOf(prefs.ompThreads()));
            }
            process = pb.start();
            stdin = process.getOutputStream();
            alive = true;
            busy = false;
            pending = "";
            promptDir = workDir.getAbsolutePath();
            if (!quiet) {
                if (!welcomed) {
                    welcomed = true;
                    // One welcome line with cwd + Python version;
                    // the prompt itself stays just "$" (Yue).
                    termAppend("PyNova 终端 · Python " + BuildConfig.PY_VERSION + "\n当前目录："
                            + Io.displayPath(workDir.getAbsolutePath())
                            + "\n输入 help 查看可用命令\n");
                }
                termAppend(promptText());
                console.flushOutput();
            }
            final Process p = process;
            readerThread = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    char[] buf = new char[8192];
                    int n;
                    StringBuilder batch = new StringBuilder();
                    while (alive && (n = reader.read(buf)) != -1) {
                        batch.append(buf, 0, n);
                        if (batch.length() > 262144) {
                            int cut = batch.length() - 262144;
                            while (cut < batch.length() && batch.charAt(cut) != '\n') cut++;
                            batch.delete(0, Math.min(cut + 1, batch.length()));
                            batch.insert(0, "\n[输出过多，已省略]\n");
                        }
                        // Coalesce: one UI message per batch, not per read.
                        if (batch.length() >= 16384 || !reader.ready()) {
                            final String chunk = batch.toString();
                            batch.setLength(0);
                            ui.post(() -> appendChunk(chunk));
                        }
                    }
                    if (batch.length() > 0) {
                        final String chunk = batch.toString();
                        ui.post(() -> appendChunk(chunk));
                    }
                } catch (Exception ignored) {}
            });
            readerThread.setDaemon(true);
            readerThread.start();
        } catch (Exception e) {
            termAppend("终端启动失败：" + e.getMessage() + "\n");
        }
    }

    private void restartShell() {
        stopShell();
        startShell();
    }

    private void restartShellQuiet() {
        stopShell();
        startShell(true);
    }

    private void stopShell() {
        alive = false;
        try { if (stdin != null) stdin.close(); } catch (Exception ignored) {}
        if (process != null) process.destroy();
        process = null;
        stdin = null;
    }

    private void handleLine(String line) {
        recordTerm(line + "\n");
        String cmd = line.trim();
        if (pyRunning) {
            if (pyAwaitingInput) {
                pyAwaitingInput = false;
                sendPyInput(line);
            } else if (pyRepl) {
                if (cmd.equals("exit()") || cmd.equals("quit()")) {
                    stopPython();
                    return;
                }
                if (pyReplReady) {
                    pyReplReady = false;
                    sendPyReplLine(line);
                } else {
                    pyQueue.offer(line);
                }
            } else {
                pyQueue.offer(line);
            }
            return;
        }
        if (pipBusy) {
            printLine("正在装包，等一下");
            return;
        }
        if (busy) {
            // Feed the running command's stdin.
            writeStdin(line + "\n");
            return;
        }
        if (cmd.isEmpty()) {
            termAppend(promptText());
            return;
        }
        // vc364: a pasted mega-command (base64 blob, heredoc)
        // used to enter history whole and be rewritten to disk
        // on every later command; >4000 chars stays out.
        if (cmd.length() <= 4000
                && (history.isEmpty()
                        || !history.get(history.size() - 1).equals(cmd))) {
            history.add(cmd);
            while (history.size() > 500) history.remove(0);
            historyDirty300 = true;
            persistHistory();
        }
        historyIndex = history.size();
        historyDraft = "";
        if (cmd.equals("clear")) {
            console.clearAll();
            termOutput.setLength(0);
            termAppend(promptText());
            console.flushOutput();
            return;
        }
        if (cmd.equals("exit")) {
            finish();
            return;
        }
        if (cmd.equals("help")) {
            printLine("python            进入交互解释器");
            printLine("python 文件.py     运行文件");
            printLine("python -c \"代码\"  运行一行代码");
            printLine("pip list          已装包列表");
            printLine("pip install 包名   装纯 Python 包");
            printLine("pip source        查看/切换装包源");
            printLine("clear / exit      清屏 / 退出终端");
            printLine("其他命令交给系统 sh 执行；cat/read 这类读输入的命令用 Ctrl+C 结束");
            printLine("git / zip 未内置（退出码 127，stderr 说明替代）；脚本里调 python/pip 同样会明确报错");
            printLine("压缩替代：python 里 import zipfile；解压可用 unzip");
            prompt();
            return;
        }
        if (stdin == null || process == null) {
            termAppend("[终端未运行，正在重启]\n");
            restartShell();
            return;
        }
        if (handlePythonCommand(cmd)) return;
        busy = true;
        // The command really goes to the resident shell process, so
        // cd/export take effect there and persist. The printf marker
        // (printf, not echo: Android sh echo mangles escapes) reports
        // the exit code and the shell's real $PWD, which syncs
        // promptDir — cd ~ / cd - / cd $VAR / failed cd all land
        // correctly instead of being predicted here.
        writeStdin(rewriteEchoDashE(cmd) + "\nprintf '"
                + MARKER + "%s__%s__\\n' \"$?\" \"$PWD\"\n");
    }

    private void writeStdin(String s) {
        try {
            if (stdin != null) {
                stdin.write(s.getBytes(StandardCharsets.UTF_8));
                stdin.flush();
            }
        } catch (Exception e) {
            termAppend("发送失败：" + e.getMessage() + "\n");
        }
    }

    /** Stream output, holding back a possible split done-marker tail. */
    private void appendChunk(String chunk) {
        // No-copy common case (293 hot-path): pending is
        // empty between commands, so pending += chunk copied
        // the whole chunk (up to 256k in a flood) for nothing.
        pending = pending.isEmpty() ? chunk : pending + chunk;
        int holdFrom = pending.length();
        int markerAt = pending.lastIndexOf(MARKER);
        java.util.regex.Pattern markerPattern = MARKER_PATTERN;
        if (markerAt >= 0
                && !markerPattern.matcher(pending)
                        .region(markerAt, pending.length()).find()) {
            // Marker started but its line has not fully arrived.
            holdFrom = markerAt;
        } else {
            // Suffix that is a prefix of the marker may complete next chunk.
            for (int i = Math.min(MARKER.length() - 1, pending.length()); i > 0; i--) {
                // regionMatches, not endsWith(substring): no
                // throwaway String per candidate length, per chunk.
                if (pending.regionMatches(pending.length() - i,
                        MARKER, 0, i)) {
                    holdFrom = pending.length() - i;
                    break;
                }
            }
        }
        // Whole-buffer flush / whole-buffer hold need no
        // substring copies either (293 hot-path).
        String flush;
        if (holdFrom >= pending.length()) {
            flush = pending;
            pending = "";
        } else if (holdFrom <= 0) {
            flush = "";
        } else {
            flush = pending.substring(0, holdFrom);
            pending = pending.substring(holdFrom);
        }
        // flush is a prefix of pending (295 hot-path): when
        // lastIndexOf already proved pending holds no marker,
        // contains() re-scanned the whole chunk (up to 256k
        // in a flood) for the same answer. The scan now runs
        // only when a marker is actually present, so the
        // two-marker / split-marker cases keep exact
        // contains() semantics.
        boolean commandDone = markerAt >= 0
                && flush.contains(MARKER);
        if (commandDone) {
            busy = false;
            java.util.regex.Matcher exitMatcher = MARKER_PATTERN.matcher(flush);
            if (exitMatcher.find()) {
                try {
                    lastExit = Integer.parseInt(exitMatcher.group(1));
                } catch (NumberFormatException ignored) {
                }
                String cwd = exitMatcher.group(2);
                if (cwd != null && !cwd.isEmpty()) promptDir = cwd;
            }
            // promptText() now reflects the synced cwd.
            String prompt = java.util.regex.Matcher
                    .quoteReplacement(promptText());
            flush = MARKER_OK_PATTERN.matcher(flush)
                    .replaceAll(prompt);
            flush = MARKER_EXIT_PATTERN.matcher(flush)
                    .replaceAll("[退出码 $1]\n" + prompt);
        }
        if (!flush.isEmpty()) {
            termAppend(flush);
            if (!busy) console.flushOutput();
        }
        if (commandDone) writeConsoleSnapshotNow();
    }

    // ---------- AI context snapshot (console fields, merged) ----------

    /** Every terminal output goes through here so the snapshot sees it. */
    private void termAppend(String s) {
        if (s == null || s.isEmpty()) return;
        recordTerm(s);
        console.appendOutput(s);
    }

    private void recordTerm(String s) {
        termOutput.append(s);
        // Hysteresis (293 hot-path): trimming back to 12000
        // on every append shifted ~12k chars per output
        // chunk once full. The only reader takes the last
        // 6000 chars for the snapshot, so letting it grow
        // to 24000 before halving changes nothing visible.
        if (termOutput.length() > 24000) {
            termOutput.delete(0, termOutput.length() - 12000);
        }
        scheduleConsoleSnapshot();
    }

    private void scheduleConsoleSnapshot() {
        if (snapshotScheduled) return;
        snapshotScheduled = true;
        ui.postDelayed(snapshotTask, 800);
    }

    private void writeConsoleSnapshotNow() {
        ui.removeCallbacks(snapshotTask);
        snapshotScheduled = false;
        writeConsoleSnapshot();
    }

    private void writeConsoleSnapshot() {
        try {
            JSONObject fields = new JSONObject();
            // Substring the tail directly (296 hot-path):
            // toString() copied the whole 24k buffer every
            // 800ms snapshot during output, then tail()
            // copied the last 6000 again. Same result.
            fields.put("consoleOutput", termOutput.substring(
                    Math.max(0, termOutput.length() - 6000)));
            fields.put("consoleExit",
                    lastExit != null ? lastExit : JSONObject.NULL);
            fields.put("consoleFile", lastConsoleFile);
            fields.put("consoleFileIsSnapshot",
                    TempFiles.isTempPath(lastConsoleFile));
            fields.put("consoleFileLabel",
                    TempFiles.isTempPath(lastConsoleFile)
                            ? TempFiles.labelFor(lastConsoleFile) : "原文件");
            fields.put("consoleMode", "terminal");
            fields.put("consoleCwd", promptDir != null ? promptDir : "");
            AiContextSnapshotWriter.mergeAsync(this, fields);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        persistHistory();
        writeConsoleSnapshotNow();
    }

    // ---------- history persistence (filesDir/terminal_history.txt) ----------

    private File historyFile() {
        return new File(getFilesDir(), "terminal_history.txt");
    }

    private void loadHistory() {
        try {
            File f = historyFile();
            if (!f.isFile()) return;
            // vc364: cap the load at the last 2MB. The file is
            // append-mostly history; an unbounded read of a
            // bloated file (old builds stored mega-commands)
            // stalled terminal open. Recent entries are at the
            // tail, so keep those and drop the partial first
            // line of the tail window.
            String text;
            long len = f.length();
            if (len <= 2L * 1024 * 1024) {
                text = Io.read(f);
            } else {
                byte[] buf = new byte[2 * 1024 * 1024];
                try (java.io.RandomAccessFile raf =
                        new java.io.RandomAccessFile(f, "r")) {
                    raf.seek(len - buf.length);
                    raf.readFully(buf);
                }
                text = new String(buf,
                        java.nio.charset.StandardCharsets.UTF_8);
                int nl = text.indexOf('\n');
                if (nl >= 0) text = text.substring(nl + 1);
            }
            for (String line : text.split("\n")) {
                String cmd = line.trim();
                if (cmd.isEmpty() || cmd.length() > 4000) continue;
                if (!history.isEmpty()
                        && history.get(history.size() - 1).equals(cmd)) {
                    continue;
                }
                history.add(cmd);
            }
            while (history.size() > 500) history.remove(0);
            historyIndex = history.size();
        } catch (Exception ignored) {
        }
    }

    private void persistHistory() {
        if (!historyDirty300) return;
        try {
            StringBuilder sb = new StringBuilder();
            int from = Math.max(0, history.size() - 500);
            for (int i = from; i < history.size(); i++) {
                String h = history.get(i);
                if (h.length() > 4000) continue;
                // replace() allocated per entry even though
                // stored commands are single-line (300).
                sb.append(h.indexOf('\n') < 0 ? h
                        : h.replace("\n", " ")).append("\n");
            }
            Io.write(historyFile(), sb.toString());
            historyDirty300 = false;
        } catch (Exception ignored) {
            // Stay dirty: onPause/onDestroy retry the write.
        }
    }

    private void historyStep(int delta) {
        if (history.isEmpty()) return;
        if (delta < 0) {
            if (historyIndex == history.size()) historyDraft = console.getCurrentInput();
            if (historyIndex > 0) historyIndex--;
        } else {
            if (historyIndex < history.size()) historyIndex++;
        }
        String text = historyIndex >= history.size() ? historyDraft : history.get(historyIndex);
        console.replaceCurrentInput(text);
        console.focusAndShowKeyboard();
    }

    @Override
    public void onBackPressed() {
        // Back first cancels text selection, then direct return.
        if (console != null && console.isSelectMode()) {
            console.exitSelectMode();
            return;
        }
        finish();
    }

    @Override
    protected void onDestroy() {
        persistHistory();
        if (pyRunning) stopPython();
        unbindPy();
        pipExec.shutdownNow();
        stopShell();
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!pyRunning) Ui.recreateIfThemeStale(this);
        if (console != null) console.post(() -> console.focusAndShowKeyboard());
    }
}
