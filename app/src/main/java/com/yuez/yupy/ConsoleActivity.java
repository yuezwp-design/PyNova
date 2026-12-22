package com.yuez.yupy;

import android.app.Activity;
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
import android.os.RemoteException;
import android.content.ContentValues;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Queue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Console / REPL page, command-line style: the user types directly after
 * the prompt inside the console text and presses Enter to submit, like a
 * real terminal. No separate input box. Lines typed while the program is
 * not waiting for input are queued (type-ahead) and fed to the next
 * input() / REPL prompt in order.
 */
public class ConsoleActivity extends Activity {
    private Prefs prefs;
    private boolean replMode;
    private String path = "";
    private String workDir = "";
    // Run config / debugger extras (all optional):
    //   debug (boolean), breakpoints (String "3,7" or "file.py:12,..."),
    //   argv (ArrayList<String>, or one String split quote-aware),
    //   stdin (String, preset lines fed to input() before typing),
    //   env (String JSON object), cwd (String).
    private boolean debugMode;
    private String breakpoints = "";
    private final ArrayList<String> runArgv = new ArrayList<>();
    private String presetStdin = "";
    private String runEnv = "";
    private String runCwd = "";
    private boolean debugPaused;
    private LinearLayout debugPanel;
    private TextView debugHeader;
    private TextView debugVars;
    private final List<TextView> debugStepButtons = new ArrayList<>();
    private InlineConsoleView console;
    private TextView status;
    private boolean darkTheme;
    private Messenger service;
    private boolean bound;
    private boolean running;
    private boolean finished;
    private boolean wantSession;
    private boolean awaitingInput;
    private String lastInputPrompt = "";
    private boolean replReady;
    private long startAt;
    private int errorLine = -1;
    // One AI conversation per terminal run: a fresh run asks in a
    // new session, repeat asks from the same run reuse it.
    private final String aiRunBase = java.util.UUID.randomUUID().toString();
    private int aiRunSeq = 0;
    private final StringBuilder allOutput = new StringBuilder();
    private Integer lastExit;
    private boolean snapshotScheduled;
    private final Runnable snapshotTask = () -> {
        snapshotScheduled = false;
        writeConsoleSnapshot();
    };
    // Generated-image preview: snapshot of image files before the
    // run, diffed after exit so matplotlib savefig() output shows
    // inline instead of hiding in the project folder.
    private LinearLayout imagePanel;
    private LinearLayout imageList;
    private ScrollView imageScroll;
    private ScrollView debugScroll;
    private List<Object[]> lastImages;
    private boolean lastTwoColumn;
    private int lastImageColumns293;
    private final Map<String, long[]> imageSnapshot = new HashMap<>();
    private final Queue<String> queuedLines = new ArrayDeque<>();
    private final Queue<String> presetLines = new ArrayDeque<>();
    private final List<String> history = new ArrayList<>();
    private int historyIndex = 0;
    private String historyDraft = "";
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final Messenger clientMessenger = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message msg) {
            Bundle b = msg.getData();
            switch (msg.what) {
                case RunnerService.MSG_OUTPUT:
                    append(b.getString("text", ""));
                    break;
                case RunnerService.MSG_INPUT_REQUEST: {
                    String prompt = b.getString("prompt", "");
                    lastInputPrompt = prompt;
                    if (!prompt.isEmpty()) append(prompt);
                    console.flushOutput();
                    String preset = presetLines.poll();
                    String queued = preset != null ? preset : queuedLines.poll();
                    if (queued != null) {
                        awaitingInput = false;
                        // Preset stdin was never typed: echo it after
                        // the prompt like a terminal would. Typed
                        // type-ahead was already echoed when typed.
                        if (preset != null) {
                            append(queued + "\n");
                            console.flushOutput();
                        }
                        sendInputLine(queued);
                    } else {
                        awaitingInput = true;
                        console.focusAndShowKeyboard();
                    }
                    break;
                }
                case RunnerService.MSG_DEBUG_PAUSE:
                    onDebugPause(b.getString("json", ""));
                    break;
                case RunnerService.MSG_REPL_MORE: {
                    console.flushOutput();
                    replReady = true;
                    String queued = queuedLines.poll();
                    if (queued != null) {
                        replReady = false;
                        sendReplLine(queued);
                    } else if (console.isInputEnabled()) {
                        console.focusAndShowKeyboard();
                    }
                    break;
                }
                case RunnerService.MSG_EXIT: {
                    int code = b.getInt("code", 0);
                    lastExit = code;
                    running = false;
                    finished = true;
                    awaitingInput = false;
                    queuedLines.clear();
                    presetLines.clear();
                    setDebugPaused(false);
                    if (debugMode && debugHeader != null) {
                        debugHeader.setText("调试已结束 · 退出码 " + code);
                    }
                    long ms = System.currentTimeMillis() - startAt;
                    append("\n[程序已结束 · 退出码 " + code + " · 耗时 " + formatMs(ms) + "]\n");
                    console.flushOutput();
                    status.setText(code == 0 ? "已结束" : "运行出错");
                    console.setInputEnabled(false);
                    if (code != 0) {
                        errorLine = parseErrorLine(allOutput);
                    }
                    writeConsoleSnapshotNow();
                    showNewImages();
                    unbindQuietly();
                    break;
                }
                default:
                    super.handleMessage(msg);
            }
        }
    });

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = new Messenger(binder);
            bound = true;
            // Android may auto-reconnect after the :run process dies;
            // only start when the user actually asked for a session.
            if (wantSession && !isFinishing() && !isDestroyed()) startSession();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            bound = false;
            service = null;
            if (running) {
                running = false;
                finished = true;
                awaitingInput = false;
                replReady = false;
                queuedLines.clear();
                presetLines.clear();
                setDebugPaused(false);
                long ms = System.currentTimeMillis() - startAt;
                append("\n[程序已结束 · 已停止 · 耗时 " + formatMs(ms) + "]\n");
                writeConsoleSnapshotNow();
                showNewImages();
                console.flushOutput();
                status.setText("已停止");
                console.setInputEnabled(false);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        prefs = new Prefs(this);
        replMode = "repl".equals(getIntent().getStringExtra("mode"));
        path = getIntent().getStringExtra("path");
        if (path == null) path = "";
        workDir = getIntent().getStringExtra("workDir");
        if (workDir == null || workDir.isEmpty()) {
            File parent = new File(path).getParentFile();
            workDir = parent != null ? parent.getAbsolutePath() : prefs.projectsDir().getAbsolutePath();
        }
        debugMode = !replMode && getIntent().getBooleanExtra("debug", false);
        breakpoints = getIntent().getStringExtra("breakpoints");
        if (breakpoints == null) {
            int[] lines = getIntent().getIntArrayExtra("breakpoints");
            StringBuilder sb = new StringBuilder();
            if (lines != null) {
                for (int line : lines) {
                    if (sb.length() > 0) sb.append(',');
                    sb.append(line);
                }
            }
            breakpoints = sb.toString();
        }
        ArrayList<String> argvList = getIntent().getStringArrayListExtra("argv");
        if (argvList == null) argvList = getIntent().getStringArrayListExtra("args");
        if (argvList != null) {
            runArgv.addAll(argvList);
        } else {
            String argvText = getIntent().getStringExtra("argv");
            if (argvText != null) runArgv.addAll(splitArgv(argvText));
        }
        presetStdin = getIntent().getStringExtra("stdin");
        if (presetStdin == null) presetStdin = "";
        runEnv = getIntent().getStringExtra("env");
        if (runEnv == null) runEnv = "";
        runCwd = getIntent().getStringExtra("cwd");
        if (runCwd == null) runCwd = "";
        buildUi();
        bindRunner();
    }

    /** 287 landscape audit: the status pill width was baked at
     *  build time, so rotating kept the portrait cap (status
     *  ellipsised on a wide bar) or the tablet cap in portrait
     *  (pill crowding the title). Recompute on config change. */
    private void applyStatusMaxWidth() {
        if (status == null) return;
        // 296b: at >=1080dp the page caps at 1280dp, so the
        // pill can hold a full status line instead of
        // ellipsising at the 720dp tier's 220dp.
        int statusWDp296b = getResources().getConfiguration()
                .screenWidthDp;
        status.setMaxWidth(Ui.dp(this, Ui.isNarrow(this) ? 72
                : statusWDp296b >= 1080 ? 300
                        : statusWDp296b >= 720 ? 220 : 120));
    }

    @Override
    public void onConfigurationChanged(
            android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyStatusMaxWidth();
        // Panel heights were baked from the old orientation's
        // window height; recompute, and flip the generated
        // images between one and two columns in place.
        if (imageScroll != null
                && imageScroll.getLayoutParams() != null) {
            imageScroll.getLayoutParams().height = imagePanelHeight();
            imageScroll.requestLayout();
        }
        if (debugScroll != null
                && debugScroll.getLayoutParams() != null) {
            debugScroll.getLayoutParams().height = debugVarsHeight();
            debugScroll.requestLayout();
        }
        boolean two = Ui.twoColumn(this);
        int colsImg293 = Ui.columnCount(this);
        if (colsImg293 != lastImageColumns293) {
            lastTwoColumn = two;
            lastImageColumns293 = colsImg293;
            if (lastImages != null && !lastImages.isEmpty()
                    && imagePanel != null
                    && imagePanel.getVisibility() == View.VISIBLE) {
                renderImages(lastImages);
            }
        }
    }

    private int imagePanelHeight() {
        int h = Ui.windowHeightPx(this);
        // Landscape16: image (45%) + debug vars (32%) +
        // headers/buttons/keys/top bar exceeded a compact
        // landscape window, squeezing the console itself
        // to zero height when both panels were open. The
        // two panels now share the height budget.
        if (Ui.isCompactHeight(this)) {
            return Math.min(Ui.dp(this, 240),
                    (int) (h * (debugMode ? 0.30f : 0.45f)));
        }
        return Math.min(Ui.dp(this, 300),
                (int) (h * (debugMode ? 0.25f : 0.35f)));
    }

    private int debugVarsHeight() {
        int h = Ui.windowHeightPx(this);
        boolean imageOpen16 = imagePanel != null
                && imagePanel.getVisibility() == View.VISIBLE;
        float share16 = Ui.isCompactHeight(this)
                ? (imageOpen16 ? 0.20f : 0.32f)
                : (imageOpen16 ? 0.18f : 0.25f);
        return Math.min(Ui.dp(this, 150), (int) (h * share16));
    }

    private void buildUi() {
        lastTwoColumn = Ui.twoColumn(this);
        lastImageColumns293 = Ui.columnCount(this);
        Ui.EditorTheme theme = Ui.EditorTheme.of(prefs.editorDark());
        darkTheme = theme.dark;
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(theme.bg);
        // Tablet/landscape: top bar, console and keys bar
        // stretched the full width while the image/debug
        // panels below already capped at 1040/840dp, so the
        // chrome and panels never lined up (vc292 audit).
        // Cap the whole page at the panel measure; output
        // lines still get 1040/1280dp, phones unchanged.
        Ui.applySidePad(root,
                () -> Ui.capForWidth(this, 1040, 1280));
        Ui.safeBottom(root);

        String title = replMode ? "解释器" : debugMode ? "调试" : "控制台";
        // Snapshot/temp copies are labelled as such in the UI,
        // never presented as the original file.
        String snapLabel = getIntent().getStringExtra("snapshotLabel");
        if ((snapLabel == null || snapLabel.isEmpty()) && !replMode) {
            snapLabel = TempFiles.labelFor(path);
        }
        String sub = replMode ? prefs.interpreterName()
                : (snapLabel == null || snapLabel.isEmpty()
                        ? new File(path).getName()
                        : snapLabel + " · " + new File(path).getName());
        LinearLayout bar = Ui.topBar(this, title, sub, true);
        status = Ui.text(this, "启动中…", 11, Ui.MUTED, true);
        status.setSingleLine(true);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // Landscape16: ellipsised status pill had no way to
        // read the full text in a narrow split pane.
        Ui.bindLongPressFullText(this, status, "完整状态");
        // Landscape22: the 44dp status pill was a dead
        // tap; a truncated status now opens in full on
        // tap as well as long-press.
        status.setOnClickListener(v -> {
            if (Ui.isTruncated(status)) {
                Ui.showInfoDialog(this, "完整状态",
                        status.getText().toString());
            }
        });
        applyStatusMaxWidth();
        status.setBackground(Ui.bg(Ui.BLUE_SOFT, Ui.R_SELECT, this));
        status.setPadding(Ui.dp(this, 12), Ui.dp(this, 5), Ui.dp(this, 12), Ui.dp(this, 5));
        // Landscape20: the long-press full-status target
        // was a 28dp pill; 44dp still fits the 48/56dp bar.
        status.setMinHeight(Ui.dp(this, 44));
        status.setMinWidth(Ui.dp(this, 44));
        status.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams statusP = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        statusP.setMarginEnd(Ui.dp(this, 4));
        bar.addView(status, statusP);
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
                if (!replMode) return false;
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
        root.addView(buildImagePanel(theme), Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        if (debugMode) {
            root.addView(buildDebugPanel(theme), Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        root.addView(ConsoleMenu.keysBar(this, console, darkTheme, menuHost,
                "    "), Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);
        Ui.enter(console, 40);
    }


    // ---------- generated image preview ----------

    private LinearLayout buildImagePanel(Ui.EditorTheme theme) {
        LinearLayout panel = Ui.col(this);
        imagePanel = panel;
        panel.setBackgroundColor(theme.barBg);
        panel.setPadding(Ui.dp(this, 12), Ui.dp(this, 6),
                Ui.dp(this, 12), Ui.dp(this, 6));
        // Tablet/landscape: images + close button stop
        // stretching edge to edge.
        // Match the page cap (296): the panel stayed at
        // 1040dp inside the 1280dp very-wide page cap, so
        // its header/close sat inset from the console above.
        Ui.applySidePad(panel,
                () -> Ui.capForWidth(this, 1040, 1280), 12);
        panel.setVisibility(View.GONE);
        LinearLayout header = Ui.row(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView imgTitleL22 = Ui.text(this,
                "生成的图片 · 长按保存到相册", 12,
                theme.barFg, true);
        // Landscape22: in a narrow split pane this title
        // wrapped to three lines and grew the panel
        // header; two lines + ellipsize, full on tap /
        // long-press, on the 44dp floor.
        imgTitleL22.setMaxLines(2);
        imgTitleL22.setEllipsize(
                android.text.TextUtils.TruncateAt.END);
        imgTitleL22.setMinHeight(Ui.dp(this, 44));
        imgTitleL22.setGravity(Gravity.CENTER_VERTICAL);
        Ui.bindLongPressFullText(this, imgTitleL22,
                "完整标题");
        imgTitleL22.setOnClickListener(v -> {
            if (Ui.isTruncated(imgTitleL22)) {
                Ui.showInfoDialog(this, "完整标题",
                        imgTitleL22.getText().toString());
            }
        });
        header.addView(imgTitleL22,
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView close = Ui.text(this, "关闭", 12, theme.barFg, true);
        close.setPadding(Ui.dp(this, 12), Ui.dp(this, 5),
                Ui.dp(this, 12), Ui.dp(this, 5));
        close.setMinimumHeight(Ui.dp(this, 44));
        close.setMinWidth(Ui.dp(this, 44));
        close.setGravity(Gravity.CENTER);
        close.setBackground(Ui.bg(theme.chipBg, Ui.R_SELECT, this));
        close.setClickable(true);
        Ui.pressable(close);
        close.setOnClickListener(vClose16 -> {
            panel.setVisibility(View.GONE);
            // Landscape16: give the debug vars their full
            // height budget back once images close.
            if (debugScroll != null
                    && debugScroll.getLayoutParams() != null) {
                debugScroll.getLayoutParams().height =
                        debugVarsHeight();
                debugScroll.requestLayout();
            }
        });
        header.addView(close);
        panel.addView(header);
        imageList = Ui.col(this);
        ScrollView scroll = new ScrollView(this);
        imageScroll = scroll;
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(imageList);
        LinearLayout.LayoutParams sp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, imagePanelHeight());
        sp.topMargin = Ui.dp(this, 8);
        panel.addView(scroll, sp);
        return panel;
    }

    private List<File> imageDirs() {
        List<File> dirs = new ArrayList<>();
        for (String candidate : new String[]{runCwd, workDir,
                path == null || path.isEmpty() ? ""
                        : new File(path).getParent()}) {
            if (candidate == null || candidate.isEmpty()) continue;
            File dir = new File(candidate);
            if (dir.isDirectory() && !dirs.contains(dir)) dirs.add(dir);
        }
        return dirs;
    }

    // Suffix test without toLowerCase (304 hot-path batch
    // 7): scanImages calls this per file (2000-file budget
    // per dir, before+after every run) and the lowercase
    // copy was allocated just to compare ASCII extensions.
    // ASCII fold only, like PipCore's dist-info check:
    // regionMatches(ignoreCase) would also fold dotless
    // ı onto the i in .gif, which toLowerCase(US) did not.
    private static boolean endsWithExt304(String name, String ext) {
        int off304 = name.length() - ext.length();
        if (off304 < 0) return false;
        for (int i304 = 0; i304 < ext.length(); i304++) {
            char c304 = name.charAt(off304 + i304);
            if (c304 >= 'A' && c304 <= 'Z') c304 = (char) (c304 + 32);
            if (c304 != ext.charAt(i304)) return false;
        }
        return true;
    }

    private static boolean isImageFile(File f) {
        String name = f.getName();
        return endsWithExt304(name, ".png")
                || endsWithExt304(name, ".jpg")
                || endsWithExt304(name, ".jpeg")
                || endsWithExt304(name, ".gif")
                || endsWithExt304(name, ".webp")
                || endsWithExt304(name, ".bmp");
    }

    private void scanImages(File dir, int depth, int[] budget,
                            Map<String, long[]> out) {
        if (depth < 0 || budget[0] <= 0) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File kid : kids) {
            if (budget[0]-- <= 0) return;
            if (kid.isDirectory()) {
                String name = kid.getName();
                if (name.startsWith(".") || name.equals("__pycache__")) {
                    continue;
                }
                scanImages(kid, depth - 1, budget, out);
            } else if (isImageFile(kid)) {
                out.put(kid.getAbsolutePath(),
                        new long[]{kid.lastModified(), kid.length()});
            }
        }
    }

    private Map<String, long[]> currentImages() {
        Map<String, long[]> out = new HashMap<>();
        String storageRoot = android.os.Environment
                .getExternalStorageDirectory().getAbsolutePath();
        for (File dir : imageDirs()) {
            // Storage root itself: only its top level, never walk
            // the whole phone.
            int depth = dir.getAbsolutePath().equals(storageRoot) ? 0 : 2;
            scanImages(dir, depth, new int[]{2000}, out);
        }
        return out;
    }

    private void snapshotImages() {
        imageSnapshot.clear();
        if (!replMode) imageSnapshot.putAll(currentImages());
    }

    /** After exit: show images created/changed during this run. */
    private void showNewImages() {
        if (replMode || imagePanel == null) return;
        final Map<String, long[]> before = new HashMap<>(imageSnapshot);
        new Thread(() -> {
            Map<String, long[]> after = currentImages();
            List<File> fresh = new ArrayList<>();
            for (Map.Entry<String, long[]> e : after.entrySet()) {
                long[] old = before.get(e.getKey());
                long[] now = e.getValue();
                if (old == null || old[0] != now[0] || old[1] != now[1]) {
                    fresh.add(new File(e.getKey()));
                }
            }
            // Decorate once (306 hot-path batch 9): the
            // comparator stat()ed both files on every
            // comparison, and fresh can hold many images
            // (2000-file scan budget). Capturing each
            // mtime once keeps the same descending order;
            // a file changing mid-sort previously made
            // the comparator inconsistent anyway.
            java.util.Map<File, Long> mtime306 =
                    new java.util.IdentityHashMap<>();
            for (File f306 : fresh) {
                mtime306.put(f306, f306.lastModified());
            }
            fresh.sort((a, b) -> Long.compare(
                    mtime306.get(b), mtime306.get(a)));
            if (fresh.size() > 6) fresh = fresh.subList(0, 6);
            List<Object[]> decoded = new ArrayList<>();
            for (File f : fresh) {
                Bitmap bmp = decodeSampled(f, 1024);
                if (bmp != null) decoded.add(new Object[]{f, bmp});
            }
            if (decoded.isEmpty()) return;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                renderImages(decoded);
            });
        }).start();
    }

    private static Bitmap decodeSampled(File f, int maxWidth) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0) return null;
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= maxWidth) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
        } catch (Exception e) {
            return null;
        }
    }

    private void renderImages(List<Object[]> decoded) {
        lastImages = decoded;
        Ui.EditorTheme theme = Ui.EditorTheme.of(prefs.editorDark());
        imageList.removeAllViews();
        List<View> cells = new ArrayList<>();
        for (Object[] item : decoded) {
            LinearLayout cell = Ui.col(this);
            final File file = (File) item[0];
            Bitmap bmp = (Bitmap) item[1];
            TextView caption = Ui.text(this, file.getName(), 12,
                    theme.barFg, false);
            caption.setSingleLine(true);
            caption.setEllipsize(android.text.TextUtils.TruncateAt.END);
            // Landscape20: a long generated filename
            // ellipsised with no way to read it in full;
            // long-press shows it, on a 44dp target.
            caption.setContentDescription(file.getName());
            caption.setMinHeight(Ui.dp(this, 44));
            caption.setGravity(Gravity.CENTER_VERTICAL);
            Ui.bindLongPressFullText(this, caption,
                    "完整文件名");
            // Landscape22: caption tap was dead while the
            // image below it opened full-screen; same
            // action on the caption (long-press still
            // shows a truncated filename in full).
            caption.setClickable(true);
            caption.setOnClickListener(
                    v -> showImageFull(file));
            LinearLayout.LayoutParams cp = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.topMargin = Ui.dp(this, 8);
            cp.bottomMargin = Ui.dp(this, 4);
            cell.addView(caption, cp);
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(bmp);
            iv.setAdjustViewBounds(true);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setBackground(Ui.bg(theme.chipBg, Ui.R_SELECT, this));
            iv.setContentDescription("生成的图片 " + file.getName()
                    + "，长按保存到相册");
            iv.setClickable(true);
            // Landscape20: a very flat chart scaled to the
            // cell width could be under 44dp tall to tap.
            iv.setMinimumHeight(Ui.dp(this, 44));
            iv.setOnClickListener(v -> showImageFull(file));
            iv.setOnLongClickListener(v -> {
                saveImageToGallery(file);
                return true;
            });
            cell.addView(iv, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            cells.add(cell);
        }
        // Wide screens show generated charts abreast instead
        // of one full-width stack; very wide tablets get
        // three (vc293), the panel cap is 1040/1280dp.
        Ui.addRows(imageList, cells, Ui.columnCount(this));
        imagePanel.setVisibility(View.VISIBLE);
        // Landscape16: heights were only recomputed on
        // rotation, so opening images over the debug panel
        // kept both full-height budgets (see above).
        if (imageScroll != null
                && imageScroll.getLayoutParams() != null) {
            imageScroll.getLayoutParams().height =
                    imagePanelHeight();
            imageScroll.requestLayout();
        }
        if (debugScroll != null
                && debugScroll.getLayoutParams() != null) {
            debugScroll.getLayoutParams().height =
                    debugVarsHeight();
            debugScroll.requestLayout();
        }
        Ui.enter(imagePanel, 0);
    }

    private void showImageFull(File file) {
        Bitmap bmp = decodeSampled(file, 2048);
        if (bmp == null) {
            Ui.notice(this, "图片打不开");
            return;
        }
        ImageView iv = new ImageView(this);
        iv.setImageBitmap(bmp);
        iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        // Tall charts in phone landscape (296): the dialog
        // body scrolled a full-height image instead of
        // fitting it; cap to the window and let FIT_CENTER
        // letterbox. Tablet height gets the larger share.
        iv.setMaxHeight(Math.min(Ui.dp(this, 560),
                (int) (Ui.windowHeightPx(this)
                        * (Ui.isCompactHeight(this)
                                ? 0.55f : 0.68f))));
        iv.setOnLongClickListener(v -> {
            saveImageToGallery(file);
            return true;
        });
        Ui.showDialog(this, file.getName(), "长按保存到相册", iv,
                new String[]{"关闭", "保存到相册"}, null,
                new Ui.DialogButton[]{null,
                        () -> saveImageToGallery(file)});
    }

    private void saveImageToGallery(File file) {
        new Thread(() -> {
            String error = null;
            try {
                String name = file.getName();
                String lower = name.toLowerCase(java.util.Locale.US);
                String mime = lower.endsWith(".png") ? "image/png"
                        : lower.endsWith(".gif") ? "image/gif"
                        : lower.endsWith(".webp") ? "image/webp"
                        : lower.endsWith(".bmp") ? "image/bmp"
                        : "image/jpeg";
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                values.put(MediaStore.Images.Media.MIME_TYPE, mime);
                Uri uri;
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    values.put(MediaStore.Images.Media.RELATIVE_PATH,
                            "Pictures/PyNova");
                    values.put(MediaStore.Images.Media.IS_PENDING, 1);
                    uri = getContentResolver().insert(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            values);
                } else {
                    File dir = new File(android.os.Environment
                            .getExternalStoragePublicDirectory(
                                    android.os.Environment
                                            .DIRECTORY_PICTURES), "PyNova");
                    if (!dir.exists()) dir.mkdirs();
                    File dest = new File(dir, name);
                    values.put(MediaStore.Images.Media.DATA,
                            dest.getAbsolutePath());
                    uri = getContentResolver().insert(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            values);
                }
                if (uri == null) throw new IllegalStateException("相册拒绝写入");
                try (InputStream in = new FileInputStream(file);
                     OutputStream out = getContentResolver()
                             .openOutputStream(uri)) {
                    if (out == null) {
                        throw new IllegalStateException("相册拒绝写入");
                    }
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                }
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.Images.Media.IS_PENDING, 0);
                    getContentResolver().update(uri, done, null, null);
                }
            } catch (Exception e) {
                error = e.getMessage();
            }
            final String result = error;
            ui.post(() -> Ui.notice(this, result == null
                    ? "已保存到相册 Pictures/PyNova"
                    : "保存到相册失败：" + result));
        }).start();
    }

    // ---------- debugger panel ----------

    private LinearLayout buildDebugPanel(Ui.EditorTheme theme) {
        LinearLayout panel = Ui.col(this);
        debugPanel = panel;
        panel.setBackgroundColor(theme.barBg);
        panel.setPadding(Ui.dp(this, 12), Ui.dp(this, 6),
                Ui.dp(this, 12), Ui.dp(this, 6));
        // Match the page/image-panel cap (landscape14): the
        // debug panel stayed at 840/1040dp inside the
        // 1040/1280dp page, so its header sat inset from the
        // console above; the button row keeps its own cap
        // below so five buttons do not stretch to 1280dp.
        Ui.applySidePad(panel,
                () -> Ui.capForWidth(this, 1040, 1280), 12);
        debugHeader = Ui.text(this, breakpoints.isEmpty()
                ? "调试中 · 将在第一行暂停"
                : "调试中 · 断点 " + breakpoints, 12, theme.barFg, true);
        debugHeader.setSingleLine(true);
        debugHeader.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // Landscape16: the content description was set once
        // from the initial text and went stale on every
        // pause/end update; long-press reads current text.
        Ui.bindLongPressFullText(this, debugHeader, "完整调试状态");
        // Landscape22: dead tap on the 44dp header line;
        // truncated debug state opens in full on tap too.
        debugHeader.setOnClickListener(v -> {
            if (Ui.isTruncated(debugHeader)) {
                Ui.showInfoDialog(this, "完整调试状态",
                        debugHeader.getText().toString());
            }
        });
        // Landscape20: that long-press target was one
        // ~18dp line; give it the 44dp floor.
        debugHeader.setMinHeight(Ui.dp(this, 44));
        debugHeader.setGravity(Gravity.CENTER_VERTICAL);
        panel.addView(debugHeader, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout buttons = Ui.row(this);
        buttons.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        String[][] defs = {
                {"继续", "continue"}, {"单步进入", "step"},
                {"单步跳过", "next"}, {"返回", "return"}, {"停止", "stop"},
        };
        for (String[] def : defs) {
            final String command = def[1];
            TextView btn = Ui.text(this, def[0], 12,
                    theme.barFg, true);
            btn.setGravity(Gravity.CENTER);
            btn.setSingleLine(true);
            // Fixed slim padding (landscape14): the narrow
            // tier was baked at build, so rotating into a
            // narrow split kept 12dp sides and ellipsised
            // 单步进入 in a ~53dp cell. Weight centres the
            // label either way.
            int bp = Ui.dp(this, 2);
            btn.setPadding(bp, Ui.dp(this, 5), bp, Ui.dp(this, 5));
            btn.setMinimumHeight(Ui.dp(this, 44));
            btn.setEllipsize(android.text.TextUtils.TruncateAt.END);
            // Landscape18: five equal cells in a narrow
            // split pane ellipsised 单步进入/单步跳过;
            // shrink the label to fit like the keys bar.
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                btn.setAutoSizeTextTypeUniformWithConfiguration(
                        9, 12, 1,
                        android.util.TypedValue.COMPLEX_UNIT_SP);
            }
            btn.setBackground(Ui.bg(theme.chipBg, Ui.R_SELECT, this));
            btn.setClickable(true);
            btn.setContentDescription("调试：" + def[0]);
            btn.setOnClickListener(v -> sendDebugCommand(command));
            LinearLayout.LayoutParams p = Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (buttons.getChildCount() > 0) p.setMarginStart(Ui.dp(this, 4));
            buttons.addView(btn, p);
            if (!"stop".equals(command)) debugStepButtons.add(btn);
        }
        panel.addView(Ui.capped(this, buttons, 640),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));

        debugVars = Ui.text(this, "暂停后这里显示变量", 12, theme.barFg, false);
        debugVars.setTypeface(android.graphics.Typeface.MONOSPACE);
        debugVars.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(this);
        debugScroll = scroll;
        scroll.addView(debugVars, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                debugVarsHeight()));
        setDebugPaused(false);
        return panel;
    }

    private void setDebugPaused(boolean paused) {
        debugPaused = paused;
        for (TextView btn : debugStepButtons) {
            btn.setEnabled(paused);
            btn.setAlpha(paused ? 1f : 0.35f);
        }
    }

    private void sendDebugCommand(String command) {
        if (!running || finished) return;
        if ("stop".equals(command) && !debugPaused) {
            // Running (not paused): only killing the process stops it.
            stopSession(false);
            return;
        }
        if (!debugPaused) return;
        setDebugPaused(false);
        status.setText("运行中…");
        if (debugHeader != null) debugHeader.setText("调试中…");
        Message m = Message.obtain(null, RunnerService.MSG_DEBUG_CMD);
        Bundle b = new Bundle();
        b.putString("command", command);
        m.setData(b);
        m.replyTo = clientMessenger;
        send(m);
    }

    private void onDebugPause(String json) {
        console.flushOutput();
        try {
            JSONObject o = new JSONObject(json);
            String file = o.optString("file", "");
            int line = o.optInt("line", 0);
            String fn = o.optString("function", "");
            String source = o.optString("source", "");
            String reason = o.optString("reason", "");
            String reasonText;
            switch (reason) {
                case "breakpoint": reasonText = "断点"; break;
                case "entry": reasonText = "入口"; break;
                case "return": reasonText = "返回"; break;
                default: reasonText = "单步"; break;
            }
            String where = new File(file).getName() + ":" + line;
            append("[调试暂停 · " + reasonText + "] " + where
                    + ("<module>".equals(fn) ? "" : " · " + fn + "()") + "\n");
            console.flushOutput();
            status.setText("已暂停 · 第 " + line + " 行");
            if (debugHeader != null) {
                debugHeader.setText("⏸ " + where
                        + (source.isEmpty() ? "" : "   " + source));
            }
            if (debugVars != null) {
                StringBuilder sb = new StringBuilder();
                appendVars(sb, "局部变量", o.optJSONArray("locals"));
                appendVars(sb, "全局变量", o.optJSONArray("globals"));
                JSONArray stack = o.optJSONArray("stack");
                if (stack != null && stack.length() > 1) {
                    sb.append("调用栈\n");
                    for (int i = stack.length() - 1; i >= 0; i--) {
                        JSONObject f = stack.optJSONObject(i);
                        if (f == null) continue;
                        sb.append("  ")
                                .append(new File(f.optString("file", "")).getName())
                                .append(':').append(f.optInt("line", 0))
                                .append("  ").append(f.optString("function", ""))
                                .append('\n');
                    }
                }
                debugVars.setText(sb.length() == 0 ? "（无变量）" : sb.toString().trim());
            }
        } catch (Exception e) {
            if (debugHeader != null) debugHeader.setText("已暂停");
            status.setText("已暂停");
        }
        setDebugPaused(true);
    }

    private static void appendVars(StringBuilder sb, String title, JSONArray vars) {
        if (vars == null || vars.length() == 0) return;
        sb.append(title).append('\n');
        for (int i = 0; i < vars.length(); i++) {
            JSONObject v = vars.optJSONObject(i);
            if (v == null) continue;
            sb.append("  ").append(v.optString("name", ""))
                    .append(" = ").append(v.optString("value", ""))
                    .append("  · ").append(v.optString("type", ""))
                    .append('\n');
        }
    }

    /** Quote-aware split for a String argv extra: a "b c" 'd e' -> 3 items. */
    static ArrayList<String> splitArgv(String text) {
        ArrayList<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        boolean has = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                else cur.append(c);
            } else if (c == '"' || c == '\'') {
                quote = c;
                has = true;
            } else if (Character.isWhitespace(c)) {
                if (has || cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    has = false;
                }
            } else {
                cur.append(c);
            }
        }
        if (has || cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private final ConsoleMenu.Host menuHost = new ConsoleMenu.Host() {
        @Override public boolean isRunning() { return running && !finished; }
        @Override public String stopLabel() {
            return replMode ? "重启解释器" : debugMode ? "停止调试" : "停止运行";
        }
        @Override public void onStop() { stopSession(true); }
        @Override public void onControlKey(String key) { handleControlKey(key); }
        @Override public void onFnKey(String key) { handleFnKey(key); }
        @Override public java.util.List<Ui.MenuItem> extraOverflowItems() {
            java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
            if (finished) {
                items.add(new Ui.MenuItem(R.drawable.ic_refresh,
                        replMode ? "重新启动" : debugMode ? "再次调试" : "再次运行", () -> {
                    errorLine = -1;
                    append("\n────────\n");
                    console.flushOutput();
                    bindRunner();
                }));
            }
            if (errorLine > 0) {
                items.add(new Ui.MenuItem(R.drawable.ic_find,
                        "定位到第 " + errorLine + " 行", () -> {
                    Intent data = new Intent();
                    data.putExtra("errorLine", errorLine);
                    setResult(RESULT_OK, data);
                    finish();
                }));
            }
            {
                items.add(new Ui.MenuItem(R.drawable.ic_sparkle, "问 AI", () -> {
                    String out = console.getText().toString();
                    if (out.length() > 4000) out = out.substring(out.length() - 4000);
                    String code = "";
                    try {
                        code = Io.read(new java.io.File(path));
                        if (code.length() > 6000) code = code.substring(0, 6000);
                    } catch (Exception ignored) {
                    }
                    Intent intent = new Intent(ConsoleActivity.this, AiActivity.class);
                    String ask = errorLine > 0
                            ? "Python 程序报错了，请解释原因并给出修复后的完整代码：\n"
                            : "这是我正在运行的 Python 程序和当前输出，请帮我看看：\n";
                    intent.putExtra("prompt", ask
                            + "```python\n" + code + "\n```\n运行输出：\n" + out);
                    intent.putExtra("aiRunKey", aiRunBase + ":" + aiRunSeq);
                    if (path != null && !path.isEmpty()) {
                        intent.putExtra("aiFileKey", AiStore.identityForPath(path));
                        intent.putExtra("aiFileName",
                                new java.io.File(path).getName());
                    }
                    startActivity(intent);
                }));
            }
            if (replMode) {
                items.add(new Ui.MenuItem(R.drawable.ic_chevron_up, "上一条历史", () -> historyStep(-1)));
                items.add(new Ui.MenuItem(R.drawable.ic_chevron_down, "下一条历史", () -> historyStep(1)));
            }
            return items;
        }
    };

    private void handleControlKey(String key) {
        switch (key) {
            case "C":
                append("^C\n");
                console.flushOutput();
                if (running) stopSession(replMode);
                break;
            case "D":
                if (replMode) {
                    append("\n");
                    stopSession(false);
                    finish();
                } else if (awaitingInput) {
                    append("^D\n");
                    console.flushOutput();
                    awaitingInput = false;
                    sendInputEof();
                } else {
                    Ui.notice(this, "程序不在等待输入");
                }
                break;
            case "Z":
                append("^Z\n");
                console.flushOutput();
                if (running) stopSession(replMode);
                break;
            case "L":
                console.clearOutput();
                allOutput.setLength(0);
                // Keep a prompt + cursor after clearing, never blank.
                if (replMode) append(">>> ");
                else if (awaitingInput && !lastInputPrompt.isEmpty()) {
                    append(lastInputPrompt);
                }
                console.flushOutput();
                writeConsoleSnapshotNow();
                break;
            default:
                break;
        }
    }

    private void handleFnKey(String key) {
        switch (key) {
            case "↑":
                if (replMode) historyStep(-1);
                break;
            case "↓":
                if (replMode) historyStep(1);
                break;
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
            case "PgUp":
                console.scrollBy(0, -console.getHeight() / 2);
                break;
            case "PgDn":
                console.scrollBy(0, console.getHeight() / 2);
                break;
            case "Tab":
                console.insertAtInput("    ");
                break;
            case "Esc":
                console.replaceCurrentInput("");
                break;
            default:
                // F1-F12 have no meaning for a plain Python console;
                // say so instead of silently swallowing the key.
                Ui.notice(this, key + " 在控制台里没有对应动作");
                break;
        }
        if (console.isInputEnabled()) console.focusAndShowKeyboard();
    }

    private void sendInputEof() {
        Message m = Message.obtain(null, RunnerService.MSG_INPUT);
        Bundle b = new Bundle();
        b.putBoolean("eof", true);
        m.setData(b);
        m.replyTo = clientMessenger;
        send(m);
    }

    private void bindRunner() {
        aiRunSeq++;
        wantSession = true;
        finished = false;
        lastExit = null;
        awaitingInput = false;
        replReady = false;
        queuedLines.clear();
        presetLines.clear();
        if (!presetStdin.isEmpty()) {
            // Preset stdin lines, re-fed on every (re)run. Once they
            // run out, input() falls back to typing in the console.
            String[] lines = presetStdin.split("\n", -1);
            int count = presetStdin.endsWith("\n") ? lines.length - 1 : lines.length;
            for (int i = 0; i < count; i++) {
                String line = lines[i];
                if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
                presetLines.offer(line);
            }
        }
        setDebugPaused(false);
        if (imagePanel != null) imagePanel.setVisibility(View.GONE);
        status.setText("启动中…");
        console.setInputEnabled(true);
        Intent intent = new Intent(this, RunnerService.class);
        bindService(intent, conn, Context.BIND_AUTO_CREATE);
    }

    private void startSession() {
        // One-shot: if the :run process crashes, Android auto-reconnect
        // must not start the program again.
        wantSession = false;
        running = true;
        startAt = System.currentTimeMillis();
        snapshotImages();
        status.setText(replMode ? "解释器运行中" : "运行中…");
        Message m = Message.obtain(null, replMode ? RunnerService.MSG_REPL_START
                : debugMode ? RunnerService.MSG_DEBUG_RUN : RunnerService.MSG_RUN);
        Bundle b = new Bundle();
        b.putString("path", path);
        b.putString("workDir", workDir);
        b.putString("sitePackages", RunnerService.sitePackagesPath(this));
        b.putStringArrayList("args", new ArrayList<>(runArgv));
        b.putString("env", runEnv);
        b.putString("cwd", runCwd);
        b.putString("breakpoints", breakpoints);
        b.putInt("ompThreads", prefs.ompThreads());
        b.putString("interpreterName", prefs.interpreterName());
        m.setData(b);
        m.replyTo = clientMessenger;
        send(m);
    }

    /** A line the user typed in the console and submitted with Enter. */
    private void handleLine(String line) {
        allOutput.append(line).append("\n");
        // Same hysteresis trim as append() (300 batch 3):
        // typed lines bypassed it, so a long REPL session
        // grew allOutput without bound while output lines
        // were capped; readers only take the tail.
        if (allOutput.length() > 512_000) {
            allOutput.delete(0, allOutput.length() - 256_000);
        }
        scheduleConsoleSnapshot();
        if (awaitingInput) {
            // input() inside REPL or a running file consumes the line first.
            awaitingInput = false;
            sendInputLine(line);
        } else if (replMode) {
            if (!line.trim().isEmpty()
                    && (history.isEmpty() || !history.get(history.size() - 1).equals(line))) {
                history.add(line);
            }
            historyIndex = history.size();
            historyDraft = "";
            if (replReady) {
                replReady = false;
                sendReplLine(line);
            } else {
                queuedLines.offer(line);
            }
        } else if (running) {
            // Type-ahead: fed to the next input() in order.
            queuedLines.offer(line);
        }
    }

    private void sendInputLine(String text) {
        Message m = Message.obtain(null, RunnerService.MSG_INPUT);
        Bundle b = new Bundle();
        b.putString("text", text);
        m.setData(b);
        m.replyTo = clientMessenger;
        send(m);
    }

    private void sendReplLine(String line) {
        Message m = Message.obtain(null, RunnerService.MSG_REPL_LINE);
        Bundle b = new Bundle();
        b.putString("line", line);
        m.setData(b);
        m.replyTo = clientMessenger;
        send(m);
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

    private void stopSession(boolean restartIfRepl) {
        if (!(replMode && restartIfRepl)) wantSession = false;
        if (service != null) {
            Message m = Message.obtain(null, RunnerService.MSG_STOP);
            m.replyTo = clientMessenger;
            send(m);
        }
        if (replMode && restartIfRepl) {
            // Process death triggers onServiceDisconnected; rebind after a beat.
            ui.postDelayed(() -> {
                unbindQuietly();
                append("\n[解释器已重启]\n");
                bindRunner();
            }, 600);
        }
    }

    private void send(Message m) {
        try {
            if (service != null) service.send(m);
            else Ui.notice(this, "解释器未连接");
        } catch (RemoteException e) {
            Ui.notice(this, "发送失败，解释器可能已停止");
        }
    }

    private void append(String s) {
        if (s == null || s.isEmpty()) return;
        allOutput.append(s);
        if (allOutput.length() > 512_000) {
            allOutput.delete(0, allOutput.length() - 256_000);
        }
        console.appendOutput(s);
        scheduleConsoleSnapshot();
    }

    // ---------- AI context snapshot (console fields, merged) ----------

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
            fields.put("consoleOutput",
                    allOutput.substring(Math.max(0, allOutput.length() - 6000)));
            fields.put("consoleExit",
                    lastExit != null ? lastExit : JSONObject.NULL);
            fields.put("consoleFile", path != null ? path : "");
            boolean isSnapshot300 = TempFiles.isTempPath(path);
            fields.put("consoleFileIsSnapshot", isSnapshot300);
            fields.put("consoleFileLabel", isSnapshot300
                    ? TempFiles.labelFor(path) : "原文件");
            fields.put("consoleMode", replMode ? "repl" : debugMode ? "debug" : "run");
            AiContextSnapshotWriter.mergeAsync(this, fields);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        writeConsoleSnapshotNow();
    }

    private void unbindQuietly() {
        if (bound) {
            try { unbindService(conn); } catch (Exception ignored) {}
            bound = false;
            service = null;
        }
    }

    private static String formatMs(long ms) {
        if (ms < 1000) return ms + "ms";
        return String.format(java.util.Locale.US, "%.1fs", ms / 1000.0);
    }

    private static final Pattern ERROR_LINE_PATTERN =
            Pattern.compile("File \"[^\"]+\", line (\\d+)");

    // CharSequence (290 hot-path): the caller used to copy up
    // to 512k of output into a String just for this scan, and
    // the pattern was recompiled per finished run.
    static int parseErrorLine(CharSequence text) {
        Matcher m = ERROR_LINE_PATTERN.matcher(text);
        int line = -1;
        while (m.find()) {
            try { line = Integer.parseInt(m.group(1)); } catch (Exception ignored) {}
        }
        return line;
    }

    @Override
    public void onBackPressed() {
        if (console != null && console.isSelectMode()) {
            console.exitSelectMode();
            return;
        }
        // Direct return, no confirmation: stop silently and leave.
        if (running) stopSession(false);
        unbindQuietly();
        finish();
    }

    @Override
    protected void onDestroy() {
        if (running) stopSession(false);
        unbindQuietly();
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!running) Ui.recreateIfThemeStale(this);
        if (console != null && console.isInputEnabled()) {
            console.post(() -> console.focusAndShowKeyboard());
        }
    }
}
