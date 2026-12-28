package com.yuez.yupy;

import android.app.Activity;
import android.app.Dialog;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 工具箱: one page, eight tools behind a horizontal tab strip.
 * 断点调试 / 性能分析 / API 测试 / 数据库查看器 / 正则测试器 /
 * JSON 工具 / 图片工具 / 脚本加密分享.
 * Pages are built lazily on first visit and kept alive (visibility
 * toggle) so typed input survives tab switches. Flat rows and
 * hairlines only, no cards, no shadows; every tappable control is
 * at least 44dp tall (Ui.button / Ui.chip / Ui.input guarantee it).
 */
public class ToolsActivity extends Activity {

    private static final String[] TABS = {
            "断点调试", "性能分析", "API 测试", "数据库",
            "正则", "JSON", "图片", "加密分享"};
    private static final int REQ_IMAGE = 7101;
    private static final int REQ_ENC_FILE = 7102;

    private Prefs prefs;
    private FrameLayout pageHost;
    private HorizontalScrollView tabScroll;
    private final List<TextView> tabChips = new ArrayList<>();
    private final View[] pages = new View[TABS.length];
    private int currentTab = 0;

    // ---- shared per-tool state (kept across tab switches) ----
    private File debugFile;
    private File profileFile;
    private String profileSort = "cumulative";
    private String apiMethod = "GET";
    private File dbFile;
    private SQLiteDatabase db;
    private boolean regexI, regexM, regexS;
    private Uri imageUri;
    private String imageName = "";
    private String imageFormat = "JPG";
    private File encFile;
    private final List<File> encFiles = new ArrayList<>();
    private final List<Uri> lastEncUris = new ArrayList<>();
    private Uri lastEncUri;
    private String presetPath = "";
    private final Object dbLock = new Object();
    private volatile int dbQueryGen;
    private String lastEncName = "";

    private interface FilePick {
        void onPick(File f);
    }

    private interface BytesDone {
        void onDone(Uri uri, String error);
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        prefs = new Prefs(this);

        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        Ui.applySidePad(root, () -> Ui.capForWidth(this, 760, 960));
        root.addView(Ui.topBar(this, "工具箱",
                "调试 · 分析 · 测试 · 数据 · 图片 · 加密", true),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));

        // Horizontal tab strip.
        tabScroll = new HorizontalScrollView(this);
        // vc355: edge fade so the half-cut JSON tab reads as
        // "scroll for more", same as every other chip strip.
        Ui.hFade(tabScroll);
        LinearLayout tabRow = Ui.row(this);
        tabRow.setPadding(Ui.dp(this, 12), Ui.dp(this, 6),
                Ui.dp(this, 12), Ui.dp(this, 6));
        for (int i = 0; i < TABS.length; i++) {
            final int idx = i;
            TextView chip = Ui.chip(this, TABS[i], i == 0);
            chip.setOnClickListener(v -> showTab(idx));
            LinearLayout.LayoutParams p = Ui.lp(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) p.leftMargin = Ui.dp(this, 4);
            tabRow.addView(chip, p);
            tabChips.add(chip);
        }
        tabScroll.addView(tabRow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(tabScroll, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));

        pageHost = new FrameLayout(this);
        root.addView(pageHost, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
        Ui.safeBottom(root);
        applyIntent(getIntent());
    }

    /** Entry from file-manager py actions: tab + preset .py file
     *  prefilled into 断点/性能/加密分享. */
    private void applyIntent(Intent intent) {
        int tab = intent == null ? 0
                : intent.getIntExtra("tab", 0);
        presetPath = intent == null ? ""
                : intent.getStringExtra("path") == null ? ""
                : intent.getStringExtra("path");
        encFiles.clear();
        String[] presetPaths = intent == null ? null
                : intent.getStringArrayExtra("paths");
        if (presetPaths != null) {
            for (String pp : presetPaths) {
                File pf = new File(pp);
                if (pf.isFile()) encFiles.add(pf);
            }
            if (!encFiles.isEmpty()) {
                encFile = encFiles.get(0);
                presetPath = encFile.getAbsolutePath();
            }
        }
        if (tab < 0 || tab >= TABS.length) tab = 0;
        if (pages[tab] != null && !presetPath.isEmpty()) {
            // Page already built (singleTop re-entry): rebuild it
            // so the preset label/file take effect.
            pageHost.removeView(pages[tab]);
            pages[tab] = null;
        }
        currentTab = -1;
        showTab(tab);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyIntent(intent);
    }

    private void applyPreset(TextView label, FilePick pick) {
        if (presetPath == null || presetPath.isEmpty()) return;
        File f = new File(presetPath);
        if (f.isFile()) {
            label.setText(relPath(f));
            label.setTextColor(Ui.TEXT);
            pick.onPick(f);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.recreateIfThemeStale(this);
    }

    @Override
    protected void onDestroy() {
        closeDb();
        super.onDestroy();
    }

    private void showTab(int idx) {
        currentTab = idx;
        for (int i = 0; i < tabChips.size(); i++) {
            Ui.styleChip(this, tabChips.get(i), i == idx);
        }
        if (pages[idx] == null) {
            pages[idx] = buildPage(idx);
            pageHost.addView(pages[idx], new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        }
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] != null) {
                pages[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            }
        }
        // Keep the active tab on screen.
        final TextView chip = tabChips.get(idx);
        tabScroll.post(() -> {
            int left = chip.getLeft() - Ui.dp(this, 16);
            int right = chip.getRight() + Ui.dp(this, 16);
            int cur = tabScroll.getScrollX();
            int w = tabScroll.getWidth();
            if (left < cur) tabScroll.smoothScrollTo(left, 0);
            else if (right > cur + w) {
                tabScroll.smoothScrollTo(right - w, 0);
            }
        });
    }

    private View buildPage(int idx) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        Ui.vFade(scroll);
        LinearLayout col = Ui.col(this);
        col.setPadding(Ui.dp(this, 16), Ui.dp(this, 4),
                Ui.dp(this, 16), Ui.dp(this, 24));
        scroll.addView(Ui.centered(this, col,
                () -> Ui.capForWidth(this, 760, 960)));
        switch (idx) {
            case 0: buildDebug(col); break;
            case 1: buildProfile(col); break;
            case 2: buildApi(col); break;
            case 3: buildDb(col); break;
            case 4: buildRegex(col); break;
            case 5: buildJson(col); break;
            case 6: buildImage(col); break;
            default: buildCrypto(col); break;
        }
        return scroll;
    }

    // ---------- small building blocks ----------

    private TextView section(LinearLayout col, String s) {
        TextView t = Ui.sectionTitle(this, s);
        LinearLayout.LayoutParams p =
                (LinearLayout.LayoutParams) t.getLayoutParams();
        p.topMargin = Ui.dp(this, 14);
        p.bottomMargin = Ui.dp(this, 2);
        col.addView(t);
        return t;
    }

    private TextView hint(LinearLayout col, String s) {
        TextView t = Ui.text(this, s, 12, Ui.MUTED, false);
        LinearLayout.LayoutParams p = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, 6);
        col.addView(t, p);
        return t;
    }

    private EditText singleInput(LinearLayout col, String hintText,
                                 String initial) {
        EditText e = Ui.input(this, hintText, initial);
        LinearLayout.LayoutParams p = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, 8);
        col.addView(e, p);
        return e;
    }

    private EditText multiInput(LinearLayout col, String hintText,
                                int minLines) {
        EditText e = Ui.input(this, hintText, "");
        e.setSingleLine(false);
        e.setMinLines(minLines);
        e.setMaxLines(14);
        e.setGravity(Gravity.TOP | Gravity.START);
        e.setTypeface(Typeface.MONOSPACE);
        e.setTextSize(13);
        LinearLayout.LayoutParams p = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, 8);
        col.addView(e, p);
        return e;
    }

    /** Monospace selectable result area, flat track background. */
    private TextView output(LinearLayout col, String placeholder) {
        TextView t = Ui.rawText(this, placeholder, 12, Ui.TEXT, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        t.setPadding(Ui.dp(this, 12), Ui.dp(this, 10),
                Ui.dp(this, 12), Ui.dp(this, 10));
        t.setBackground(Ui.bgStrokeWidth(Ui.TRACK, Ui.panelBorder(),
                Math.min(Ui.R_CTRL, 10), 1f, this));
        t.setMinHeight(Ui.dp(this, 72));
        LinearLayout.LayoutParams p = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, 10);
        col.addView(t, p);
        return t;
    }

    /** One row of equal-weight buttons. */
    private LinearLayout btnRow(LinearLayout col) {
        LinearLayout row = Ui.row(this);
        LinearLayout.LayoutParams p = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, 8);
        col.addView(row, p);
        return row;
    }

    private TextView addBtn(LinearLayout row, String label,
                            boolean primary, ThrowingRunnable action) {
        TextView b = Ui.button(this, label, primary);
        b.setOnClickListener(v -> {
            try {
                action.run();
            } catch (Exception e) {
                Ui.notice(this, "操作失败：" + errText(e));
            }
        });
        LinearLayout.LayoutParams p = Ui.lp(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        if (row.getChildCount() > 0) p.leftMargin = Ui.dp(this, 8);
        row.addView(b, p);
        return b;
    }

    /** Single action in its row (vc357): full row width like
     *  every other button row. The old wrap-content compact
     *  button left the right half of the row empty on all five
     *  tools that use it (选择文件/开始分析/重新扫描/选择图片/
     *  选择加密文件), reading as a half-finished form. */
    private TextView addBtnCompact(LinearLayout row, String label,
            boolean primary, ThrowingRunnable action) {
        TextView b = addBtn(row, label, primary, action);
        LinearLayout.LayoutParams p = Ui.lp(0, Ui.dp(this, 44), 1);
        if (row.getChildCount() > 1) p.leftMargin = Ui.dp(this, 8);
        b.setLayoutParams(p);
        return b;
    }

    /** Segmented-control container (vc357): unselected chips
     *  are bare muted text, so 排序/方法/正则标志/图片格式 rows
     *  read as labels, not tappable choices. A hairline track
     *  behind the row makes the whole strip one control. */
    private void segmented(LinearLayout row) {
        row.setBackground(Ui.bgStrokeWidth(Ui.TRACK,
                Ui.BORDER, 8, 1f, this));
        int pad = Ui.dp(this, 4);
        row.setPadding(pad, pad, pad, pad);
    }

    private void copyText(String label, String text) {
        if (text == null || text.isEmpty()) {
            Ui.notice(this, "还没有可复制的内容");
            return;
        }
        Ui.notice(this, Ui.copyToClipboard(this, label, text)
                ? "已复制" : "复制失败，内容可能太长");
    }

    private static String errText(Throwable e) {
        String m = e == null ? null : e.getMessage();
        if (e instanceof java.net.SocketTimeoutException
                || (m != null && m.trim().equalsIgnoreCase("timeout"))) {
            return "请求超时（连接上限 15 秒、读取上限 30 秒，"
                    + "服务器无响应）";
        }
        if (m == null || m.trim().isEmpty()) {
            m = e == null ? "未知错误" : e.getClass().getSimpleName();
        }
        return m;
    }

    private void bg(ThrowingRunnable work) {
        new Thread(() -> {
            try {
                work.run();
            } catch (Throwable t) {
                runOnUiThread(() ->
                        Ui.notice(this, "操作失败：" + errText(t)));
            }
        }).start();
    }

    // ---------- project file picking ----------

    private String relPath(File f) {
        String root = prefs.projectsDir().getAbsolutePath();
        String path = f.getAbsolutePath();
        if (path.startsWith(root + File.separator)) {
            return path.substring(root.length() + 1);
        }
        return f.getName();
    }

    private void scanFiles(File dir, String[] exts, int depth,
                           List<File> out) {
        if (dir == null || depth > 6 || out.size() >= 500) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (out.size() >= 500) return;
            if (k.isDirectory()) {
                if (!k.getName().startsWith(".")) {
                    scanFiles(k, exts, depth + 1, out);
                }
            } else {
                String n = k.getName().toLowerCase(Locale.ROOT);
                for (String ext : exts) {
                    if (n.endsWith(ext)) {
                        out.add(k);
                        break;
                    }
                }
            }
        }
    }

    private List<File> projectFiles(String... exts) {
        List<File> out = new ArrayList<>();
        scanFiles(prefs.projectsDir(), exts, 0, out);
        Collections.sort(out, (a, b) ->
                relPath(a).compareToIgnoreCase(relPath(b)));
        return out;
    }

    /** Flat list dialog over projects/ files with the given suffixes. */
    private void pickProjectFile(String title, String emptyHint,
                                 FilePick pick, String... exts) {
        bg(() -> {
            List<File> files = projectFiles(exts);
            runOnUiThread(() -> {
                if (files.isEmpty()) {
                    Ui.showInfoDialog(this, title, emptyHint);
                    return;
                }
                LinearLayout list = Ui.col(this);
                Dialog[] holder = new Dialog[1];
                for (File f : files) {
                    String rel = relPath(f);
                    String dirPart = rel.equals(f.getName()) ? ""
                            : rel.substring(0,
                                    rel.length() - f.getName().length() - 1)
                                    + " · ";
                    View row = Ui.listRowNoChevron(this, 0,
                            f.getName(),
                            dirPart + Io.humanSize(f.length()),
                            () -> {
                                if (holder[0] != null) holder[0].dismiss();
                                pick.onPick(f);
                            }, null);
                    list.addView(row);
                }
                ScrollView sv = new ScrollView(this);
                sv.addView(list);
                holder[0] = Ui.showDialog(this, title, null, sv,
                        new String[]{"取消"}, null,
                        new Ui.DialogButton[]{null});
            });
        });
    }

    /** File label + 选择 button pair used by several tools. */
    private TextView fileChooser(LinearLayout col, String title,
                                 String emptyHint, FilePick pick,
                                 String... exts) {
        TextView label = Ui.rawText(this, I18n.t(this, "未选择文件"), 13, Ui.MUTED, false);
        label.setPadding(0, Ui.dp(this, 8), 0, 0);
        col.addView(label, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout row = btnRow(col);
        addBtnCompact(row, "选择文件", false, () ->
                pickProjectFile(title, emptyHint, f -> {
                    label.setText(relPath(f));
                    label.setTextColor(Ui.TEXT);
                    pick.onPick(f);
                }, exts));
        return label;
    }

    private void launchConsole(File script, File workDir,
                               boolean debug, String breakpoints) {
        Intent intent = new Intent(this, ConsoleActivity.class);
        intent.putExtra("mode", "run");
        intent.putExtra("path", script.getAbsolutePath());
        File wd = workDir != null ? workDir : script.getParentFile();
        if (wd != null) {
            intent.putExtra("workDir", wd.getAbsolutePath());
            intent.putExtra("cwd", wd.getAbsolutePath());
            try {
                JSONObject env = new JSONObject();
                env.put("PYTHONPATH", wd.getAbsolutePath());
                intent.putExtra("env", env.toString());
            } catch (Exception ignored) {
            }
        }
        intent.putExtra("debug", debug);
        intent.putExtra("breakpoints",
                breakpoints == null ? "" : breakpoints);
        startActivity(intent);
    }

    private File toolsCacheDir() {
        File d = new File(getCacheDir(), "tools");
        if (!d.exists()) d.mkdirs();
        pruneToolsCache(d);
        return d;
    }

    /** vc366: profile_/ocr_ wrappers and ocr_input_ images
     *  were written per run and never deleted, so cache/tools
     *  grew without bound (OCR inputs up to 10MB each).
     *  Keep the newest 6 of each kind and at most 32MB
     *  total; files younger than 10 minutes may still be
     *  running in the console and are never pruned. */
    static void pruneToolsCache(File d) {
        try {
            File[] kids = d.listFiles();
            if (kids == null) return;
            java.util.List<File> mine = new java.util.ArrayList<>();
            for (File k : kids) {
                String n = k.getName();
                if (k.isFile() && (n.startsWith("profile_")
                        || n.startsWith("ocr_")
                        || n.startsWith("ocr_input_"))) {
                    mine.add(k);
                }
            }
            mine.sort((a, b) -> Long.compare(
                    b.lastModified(), a.lastModified()));
            long now = System.currentTimeMillis();
            long keptBytes = 0;
            int keptProfile = 0, keptOcr = 0, keptInput = 0;
            for (File f : mine) {
                String n = f.getName();
                int kind = n.startsWith("ocr_input_") ? 2
                        : n.startsWith("ocr_") ? 1 : 0;
                int keptKind = kind == 2 ? keptInput
                        : kind == 1 ? keptOcr : keptProfile;
                boolean fresh = now - f.lastModified() < 600_000L;
                if (!fresh && (keptKind >= 6
                        || keptBytes + f.length() > 32L * 1024 * 1024)) {
                    f.delete();
                } else {
                    keptBytes += f.length();
                    if (kind == 2) keptInput++;
                    else if (kind == 1) keptOcr++;
                    else keptProfile++;
                }
            }
        } catch (Throwable ignored) {
            // Best-effort; never block a tool run on cleanup.
        }
    }

    /** Python single-quoted string literal for a path. */
    private static String pyStr(String s) {
        return "'" + s.replace("\\", "\\\\").replace("'", "\\'")
                .replace("\n", "\\n") + "'";
    }

    // ---------- 1. 断点调试 ----------

    private void buildDebug(LinearLayout col) {
        section(col, "断点调试");
        hint(col, "选 projects 下的 .py 脚本，填断点行号（逗号分隔，"
                + "如 3,7,12），启动后在控制台暂停查看变量、单步执行。");
        applyPreset(fileChooser(col, "选择要调试的脚本",
                "projects 下还没有 .py 文件，先在编辑器里建一个项目。",
                f -> debugFile = f, ".py"), f -> debugFile = f);
        EditText bps = singleInput(col, "断点行号，如 3,7,12", "");
        bps.setInputType(InputType.TYPE_CLASS_TEXT);
        LinearLayout row = btnRow(col);
        addBtn(row, "开始调试", true, () -> {
            if (debugFile == null || !debugFile.isFile()) {
                Ui.notice(this, "先选择要调试的脚本");
                return;
            }
            String raw = bps.getText().toString().trim();
            List<String> lines = new ArrayList<>();
            if (!raw.isEmpty()) {
                for (String part : raw.split("[,，\\s]+")) {
                    if (part.isEmpty()) continue;
                    int n;
                    try {
                        n = Integer.parseInt(part);
                    } catch (NumberFormatException e) {
                        Ui.notice(this, "断点行号不对：「" + part
                                + "」不是数字");
                        return;
                    }
                    if (n <= 0) {
                        Ui.notice(this, "断点行号要大于 0：" + n);
                        return;
                    }
                    if (!lines.contains(String.valueOf(n))) {
                        lines.add(String.valueOf(n));
                    }
                }
            }
            if (!lines.isEmpty()) {
                try {
                    int total = 0;
                    try (java.io.BufferedReader br =
                            new java.io.BufferedReader(
                                    new java.io.FileReader(debugFile))) {
                        while (br.readLine() != null) total++;
                    }
                    for (String n : lines) {
                        if (Integer.parseInt(n) > total) {
                            Ui.notice(this, "断点第 " + n
                                    + " 行不存在，文件共 " + total + " 行");
                            return;
                        }
                    }
                } catch (Exception ignored) {}
            }
            StringBuilder joined = new StringBuilder();
            for (String n : lines) {
                if (joined.length() > 0) joined.append(',');
                joined.append(n);
            }
            launchConsole(debugFile, debugFile.getParentFile(), true,
                    joined.toString());
        });
        addBtn(row, "清空断点", false, () -> bps.setText(""));
        hint(col, "不填断点也能启动：程序会在入口附近暂停，可单步往下走。");
    }

    // ---------- 2. 性能分析 ----------

    private void buildProfile(LinearLayout col) {
        section(col, "性能分析（cProfile）");
        hint(col, "选脚本后生成分析包装脚本，用 cProfile 跑目标脚本，"
                + "在控制台打印耗时排行。脚本的 input/print 照常工作；"
                + "只统计主线程，子线程耗时不在排行里。");
        applyPreset(fileChooser(col, "选择要分析的脚本",
                "projects 下还没有 .py 文件，先在编辑器里建一个项目。",
                f -> profileFile = f, ".py"), f -> profileFile = f);

        TextView sortLabel = Ui.text(this, "排序方式", 13, Ui.MUTED, true);
        LinearLayout.LayoutParams slp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(this, 14);
        col.addView(sortLabel, slp);
        LinearLayout sortRow = Ui.row(this);
        segmented(sortRow);
        String[][] sorts = {{"cumulative", "累计耗时"},
                {"tottime", "自身耗时"}, {"calls", "调用次数"}};
        List<TextView> sortChips = new ArrayList<>();
        for (String[] s : sorts) {
            TextView chip = Ui.chip(this, s[1],
                    s[0].equals(profileSort));
            chip.setOnClickListener(v -> {
                profileSort = s[0];
                for (int i = 0; i < sortChips.size(); i++) {
                    Ui.styleChip(this, sortChips.get(i),
                            sorts[i][0].equals(profileSort));
                }
            });
            LinearLayout.LayoutParams p = Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (sortRow.getChildCount() > 0) p.leftMargin = Ui.dp(this, 8);
            sortRow.addView(chip, p);
            sortChips.add(chip);
        }
        LinearLayout.LayoutParams srp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        srp.topMargin = Ui.dp(this, 6);
        col.addView(sortRow, srp);

        hint(col, "显示前多少行");
        EditText topN = singleInput(col, "显示前多少行（默认 30）", "30");
        topN.setInputType(InputType.TYPE_CLASS_NUMBER);

        LinearLayout row = btnRow(col);
        addBtnCompact(row, "开始分析", true, () -> {
            if (profileFile == null || !profileFile.isFile()) {
                Ui.notice(this, "先选择要分析的脚本");
                return;
            }
            int n = 30;
            try {
                n = Integer.parseInt(topN.getText().toString().trim());
            } catch (Exception ignored) {
            }
            if (n <= 0) n = 30;
            if (n > 500) n = 500;
            File target = profileFile;
            File dir = target.getParentFile();
            String code = "# PyNova 性能分析包装（自动生成）\n"
                    + "import cProfile, io, os, pstats, runpy, sys\n"
                    + "_target = " + pyStr(target.getAbsolutePath()) + "\n"
                    + "_dir = " + pyStr(dir == null ? ""
                            : dir.getAbsolutePath()) + "\n"
                    + "if _dir and _dir not in sys.path:\n"
                    + "    sys.path.insert(0, _dir)\n"
                    + "sys.argv = [_target]\n"
                    + "print('性能分析:', _target)\n"
                    + "print('-' * 60)\n"
                    + "_pr = cProfile.Profile()\n"
                    + "_pr.enable()\n"
                    + "try:\n"
                    + "    runpy.run_path(_target, run_name='__main__')\n"
                    + "except SystemExit as _e:\n"
                    + "    print('[脚本以 SystemExit 结束:', _e.code, ']')\n"
                    + "except BaseException:\n"
                    + "    import traceback; traceback.print_exc()\n"
                    + "    print('[脚本报错，仍输出性能统计]')\n"
                    + "finally:\n"
                    + "    _pr.disable()\n"
                    + "print('-' * 60)\n"
                    + "_s = io.StringIO()\n"
                    + "pstats.Stats(_pr, stream=_s)"
                    + ".sort_stats(" + pyStr(profileSort) + ")"
                    + ".print_stats(" + n + ")\n"
                    + "print(_s.getvalue())\n";
            File wrapper = new File(toolsCacheDir(),
                    "profile_" + System.currentTimeMillis() + ".py");
            Io.write(wrapper, code);
            launchConsole(wrapper, dir, false, "");
        });
    }

    // ---------- 3. API 测试 ----------

    private void buildApi(LinearLayout col) {
        section(col, "API 测试");
        LinearLayout methodRow = Ui.row(this);
        segmented(methodRow);
        String[] methods = {"GET", "POST", "PUT", "DELETE", "PATCH"};
        List<TextView> methodChips = new ArrayList<>();
        for (String m : methods) {
            TextView chip = Ui.chip(this, m, m.equals(apiMethod));
            // Five equal chips: DELETE wrapped to "DELET/E" at
            // 12sp. One line + tight padding lets autosize fit it.
            chip.setMaxLines(1);
            chip.setPadding(Ui.dp(this, 2), Ui.dp(this, 6),
                    Ui.dp(this, 2), Ui.dp(this, 6));
            chip.setOnClickListener(v -> {
                apiMethod = m;
                for (int i = 0; i < methodChips.size(); i++) {
                    Ui.styleChip(this, methodChips.get(i),
                            methods[i].equals(apiMethod));
                }
            });
            LinearLayout.LayoutParams p = Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (methodRow.getChildCount() > 0) {
                p.leftMargin = Ui.dp(this, 8);
            }
            methodRow.addView(chip, p);
            methodChips.add(chip);
        }
        LinearLayout.LayoutParams mrp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        mrp.topMargin = Ui.dp(this, 8);
        col.addView(methodRow, mrp);

        EditText url = singleInput(col, "URL，如 https://example.com/api", "");
        url.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        hint(col, "Headers（每行一个，格式 名称: 值）");
        EditText headers = multiInput(col,
                "Content-Type: application/json\nAuthorization: Bearer xxx", 3);
        hint(col, "Body（GET 一般留空，其余方法都会发送）");
        EditText body = multiInput(col, "{\"key\": \"value\"}", 4);

        TextView out = output(col, "响应会显示在这里");
        LinearLayout row = btnRow(col);
        TextView[] sendBtn = new TextView[1];
        sendBtn[0] = addBtn(row, "发送请求", true, () -> {
            String u = url.getText().toString().trim();
            if (u.isEmpty()) {
                out.setText(I18n.t(this, "✗ 先填 URL"));
                Ui.notice(this, "先填 URL");
                return;
            }
            String lower374 = u.toLowerCase(Locale.ROOT);
            if (!lower374.startsWith("http://")
                    && !lower374.startsWith("https://")) {
                u = "https://" + u;
                url.setText(u);
            }
            try {
                java.net.URI uri = new java.net.URI(u);
                // vc374: URI.getHost() is null for IDN hosts
                // (中文.com); punycode the authority instead
                // of refusing a valid URL.
                if (uri.getHost() == null && uri.getAuthority() != null) {
                    String auth374 = uri.getAuthority();
                    String host374 = auth374;
                    int at374 = host374.lastIndexOf('@');
                    if (at374 >= 0) host374 = host374.substring(at374 + 1);
                    int colon374 = host374.lastIndexOf(':');
                    String port374 = "";
                    if (colon374 > 0) {
                        port374 = host374.substring(colon374);
                        host374 = host374.substring(0, colon374);
                    }
                    String ascii374 = java.net.IDN.toASCII(host374);
                    u = uri.getScheme() + "://"
                            + (at374 >= 0
                                    ? auth374.substring(0, at374 + 1)
                                    : "")
                            + ascii374 + port374
                            + (uri.getRawPath() == null ? ""
                                    : uri.getRawPath())
                            + (uri.getRawQuery() == null ? ""
                                    : "?" + uri.getRawQuery());
                    url.setText(u);
                    uri = new java.net.URI(u);
                }
                if (uri.getHost() == null || uri.getHost().isEmpty()) {
                    out.setText(I18n.t(this, "✗ URL 不对：缺少主机名"));
                    Ui.notice(this, "URL 不对：缺少主机名");
                    return;
                }
            } catch (Exception e) {
                out.setText(I18n.t(this, "✗ URL 不对：" + errText(e)));
                Ui.notice(this, "URL 不对：" + errText(e));
                return;
            }
            final String finalUrl = u;
            final String method = apiMethod;
            final String headerText = headers.getText().toString();
            final String bodyText = body.getText().toString();
            sendBtn[0].setEnabled(false);
            sendBtn[0].setText(I18n.t(this, "发送中…"));
            out.setText(I18n.t(this, "请求中…"));
            bg(() -> {
                String result;
                try {
                    result = doHttp(method, finalUrl, headerText, bodyText);
                } catch (Exception e) {
                    result = "请求失败：" + errText(e)
                            + "\n\n检查网络和 URL；http 明文地址可能被"
                            + "系统网络安全策略拦截，优先用 https。";
                }
                final String r = result;
                runOnUiThread(() -> {
                    out.setText(r);
                    sendBtn[0].setEnabled(true);
                    sendBtn[0].setText(I18n.t(this, "发送请求"));
                });
            });
        });
        addBtn(row, "复制响应", false, () ->
                copyText("API 响应", out.getText().toString()));
    }

    /** vc375: cross-host / downgrade hops never carry the
     *  request body (see doHttp). */
    static boolean stripRedirectBody375(boolean crossHost,
                                        String method) {
        return crossHost;
    }

    private String doHttp(String method, String urlText,
                          String headerText, String bodyText)
            throws Exception {
        // Manual redirects: cross-host hops must not carry the
        // user's Authorization/Cookie headers, total time is
        // capped, and the hop chain is shown in the result.
        long deadline = System.currentTimeMillis() + 45_000;
        long t0 = System.nanoTime();
        String currentUrl = urlText;
        String currentMethod = method;
        List<String> notes = new ArrayList<>();
        Map<String, String> userHeaders = new java.util.LinkedHashMap<>();
        boolean hasContentType = false;
        for (String line : headerText.split("\n")) {
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String k = line.substring(0, colon).trim();
            String v = line.substring(colon + 1).trim();
            if (k.isEmpty()) continue;
            if (k.equalsIgnoreCase("Content-Type")) hasContentType = true;
            userHeaders.put(k, v);
        }
        for (int hop = 0; hop <= 5; hop++) {
            if (System.currentTimeMillis() > deadline) {
                throw new Exception("请求总时长超过 45 秒，已停止");
            }
            HttpURLConnection conn = (HttpURLConnection)
                    new URL(currentUrl).openConnection();
            conn.setRequestMethod(currentMethod);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(false);
            String host = new URL(currentUrl).getHost();
            // vc365 batch5: an https->http downgrade on the
            // same host used to keep sending Authorization /
            // Cookie in cleartext. Treat it like a cross-host
            // hop for header purposes.
            boolean downgrade = "https".equalsIgnoreCase(
                    new URL(urlText).getProtocol())
                    && "http".equalsIgnoreCase(
                            new URL(currentUrl).getProtocol());
            boolean crossHost = downgrade || !host.equalsIgnoreCase(
                    new URL(urlText).getHost());
            for (Map.Entry<String, String> e : userHeaders.entrySet()) {
                // Cross-host hop: no user custom header at all
                // travels to the new host (Authorization/Cookie
                // included) -- they were meant for the first host.
                if (crossHost) continue;
                conn.setRequestProperty(e.getKey(), e.getValue());
            }
            if (crossHost && !userHeaders.isEmpty()) {
                notes.add(downgrade
                        ? "重定向降级为 http，已不带全部自定义头"
                                + "（含 Authorization/Cookie）"
                        : "重定向到不同主机 " + host
                                + "，已不带全部自定义头"
                                + "（含 Authorization/Cookie）");
            }
            // vc375: headers were stripped cross-host but a
            // 307/308 (or 301/302 PUT) body -- often carrying
            // tokens -- still travelled to the new host, and
            // in cleartext on an https->http downgrade.
            boolean stripBody375 = stripRedirectBody375(
                    crossHost, currentMethod);
            if (stripBody375 && !bodyText.isEmpty() && hop > 0
                    && !notes.contains("重定向后已不带请求体")) {
                notes.add("重定向后已不带请求体");
            }
            boolean sendBody = !bodyText.isEmpty() && !stripBody375
                    && !"GET".equals(currentMethod)
                    && !"HEAD".equals(currentMethod);
            if (sendBody) {
                byte[] data = bodyText.getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                if (!hasContentType) {
                    conn.setRequestProperty("Content-Type",
                            "application/json; charset=utf-8");
                }
                conn.setFixedLengthStreamingMode(data.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(data);
                }
            }
            int code = conn.getResponseCode();
            // Only real redirect codes are followed: 304/305/306
            // with a Location header are not redirects, and
            // following them re-issued the request wrongly.
            boolean redirectCode = code == 301 || code == 302
                    || code == 303 || code == 307 || code == 308;
            if (redirectCode
                    && conn.getHeaderField("Location") != null) {
                String loc = new URL(new URL(currentUrl),
                        conn.getHeaderField("Location")).toString();
                String locScheme = new URL(loc).getProtocol();
                if (!"http".equals(locScheme)
                        && !"https".equals(locScheme)) {
                    conn.disconnect();
                    throw new Exception("重定向到了非 http(s) 地址（"
                            + locScheme + "），已停止");
                }
                // vc397: redirect targets can carry tokens
                // in query/userinfo; the result is copyable,
                // so display the redacted form.
                notes.add("重定向 " + code + " → "
                        + LogRedact.redact(loc));
                conn.disconnect();
                if (hop == 5) {
                    throw new Exception("重定向次数过多（超过 5 次）");
                }
                if (code == 303 || ((code == 301 || code == 302)
                        && "POST".equals(currentMethod))) {
                    currentMethod = "GET";
                }
                currentUrl = loc;
                continue;
            }
            return readHttp(conn, currentMethod, currentUrl, t0, notes);
        }
        throw new Exception("重定向次数过多");
    }

    private String readHttp(HttpURLConnection conn, String method,
                            String urlText, long t0, List<String> notes)
            throws Exception {
        int code = conn.getResponseCode();
        long ms = (System.nanoTime() - t0) / 1_000_000;
        StringBuilder sb = new StringBuilder();
        sb.append(method).append(' ')
                .append(LogRedact.redact(urlText)).append('\n');
        sb.append("状态码 ").append(code);
        String msg = conn.getResponseMessage();
        if (msg != null && !msg.isEmpty()) sb.append(' ').append(msg);
        sb.append(" · 耗时 ").append(ms).append(" ms\n");
        for (String note : notes) sb.append(note).append('\n');
        sb.append("\n— 响应头 —\n");
        Map<String, List<String>> heads = conn.getHeaderFields();
        // vc397: cap header lines (a hostile server can send
        // unbounded headers) and mask Set-Cookie values in
        // the copyable result.
        int headLines = 0;
        for (Map.Entry<String, List<String>> e : heads.entrySet()) {
            if (e.getKey() == null) continue;
            for (String v : e.getValue()) {
                if (headLines >= 100) break;
                headLines++;
                String shown = "set-cookie".equalsIgnoreCase(
                        e.getKey()) ? "***" : v;
                sb.append(e.getKey()).append(": ")
                        .append(shown).append('\n');
            }
            if (headLines >= 100) break;
        }
        if (headLines >= 100) {
            sb.append("…（响应头过多，只显示前 100 行）\n");
        }
        InputStream in = code >= 400 ? conn.getErrorStream()
                : conn.getInputStream();
        String text = "";
        boolean truncated = false;
        if (in != null) {
            byte[] data = readCapped(in, 512 * 1024 + 1);
            in.close();
            if (data.length > 512 * 1024) {
                truncated = true;
                byte[] cut = new byte[512 * 1024];
                System.arraycopy(data, 0, cut, 0, cut.length);
                data = cut;
            }
            text = new String(data, charsetOf(conn.getContentType()));
        }
        sb.append("\n— 响应体（").append(text.length()).append(" 字符")
                .append(truncated ? "，已截断，只显示前 512 KB" : "")
                .append("）—\n");
        sb.append(prettyJsonOrRaw(text));
        if (truncated) sb.append("\n…（响应体过长已截断）");
        conn.disconnect();
        return sb.toString();
    }

    private static java.nio.charset.Charset charsetOf(String contentType) {
        if (contentType != null) {
            for (String part : contentType.split(";")) {
                String t = part.trim();
                if (t.toLowerCase(Locale.ROOT).startsWith("charset=")) {
                    try {
                        return java.nio.charset.Charset.forName(
                                t.substring(8).replace("\"", ""));
                    } catch (Exception ignored) {}
                }
            }
        }
        return StandardCharsets.UTF_8;
    }

    private static byte[] readCapped(InputStream in, int cap)
            throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            int room = cap - bos.size();
            if (room <= 0) break;
            bos.write(buf, 0, Math.min(n, room));
        }
        return bos.toByteArray();
    }

    private static String prettyJsonOrRaw(String text) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) return "（空）";
        // Pretty-printing a near-cap body expands it further
        // and the result TextView then lays out ~1M chars on
        // the UI thread; large bodies show raw (vc352 batch8).
        if (t.length() > 131_072) return text;
        try {
            Object v = new JSONTokener(t).nextValue();
            if (v instanceof JSONObject) {
                return ((JSONObject) v).toString(2);
            }
            if (v instanceof JSONArray) {
                return ((JSONArray) v).toString(2);
            }
        } catch (Exception ignored) {
        }
        return text;
    }

    // ---------- 4. 数据库查看器 ----------

    private void buildDb(LinearLayout col) {
        section(col, "数据库查看器（只读）");
        hint(col, "扫描 projects 下的 .db / .sqlite 文件，只读打开，"
                + "不会改动原库。");
        TextView dbLabel = Ui.rawText(this, I18n.t(this, "未选择数据库"), 13,
                Ui.MUTED, false);
        dbLabel.setPadding(0, Ui.dp(this, 8), 0, 0);
        col.addView(dbLabel, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout refreshRow = btnRow(col);
        LinearLayout dbList = Ui.col(this);
        col.addView(dbList, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView tableTitle = Ui.text(this, "表", 13, Ui.MUTED, true);
        LinearLayout.LayoutParams ttp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ttp.topMargin = Ui.dp(this, 14);
        tableTitle.setVisibility(View.GONE);
        col.addView(tableTitle, ttp);
        LinearLayout tableList = Ui.col(this);
        col.addView(tableList, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // Wide result table: horizontal scroll, no wrapping.
        HorizontalScrollView hscroll = new HorizontalScrollView(this);
        hscroll.setHorizontalScrollBarEnabled(true);
        TextView out = Ui.rawText(this, I18n.t(this, "选表或执行查询后，结果显示在这里"),
                12, Ui.TEXT, false);
        out.setTypeface(Typeface.MONOSPACE);
        out.setTextIsSelectable(true);
        out.setHorizontallyScrolling(true);
        out.setPadding(Ui.dp(this, 12), Ui.dp(this, 10),
                Ui.dp(this, 12), Ui.dp(this, 10));
        hscroll.setBackground(Ui.bgStrokeWidth(Ui.TRACK,
                Ui.panelBorder(), Math.min(Ui.R_CTRL, 10), 1f, this));
        hscroll.setMinimumHeight(Ui.dp(this, 120));
        hscroll.addView(out, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams hp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin = Ui.dp(this, 10);
        col.addView(hscroll, hp);

        hint(col, "SQL 查询（只允许 SELECT / WITH / PRAGMA / EXPLAIN）");
        EditText sql = multiInput(col,
                "SELECT * FROM 表名 LIMIT 20", 2);
        LinearLayout row = btnRow(col);
        addBtn(row, "执行查询", true, () -> {
            if (db == null) {
                out.setText(I18n.t(this, "✗ 先选择数据库"));
                Ui.notice(this, "先选择数据库");
                return;
            }
            String q = sql.getText().toString().trim();
            if (q.isEmpty()) {
                out.setText(I18n.t(this, "✗ 先写 SQL"));
                Ui.notice(this, "先写 SQL");
                return;
            }
            // Skip leading comments and '(' so
            // "/*x*/ SELECT ..." and "(SELECT ...)" are not
            // falsely refused; WITH writes still hit the
            // read-only connection and fail there.
            String head = q;
            boolean stripped = true;
            while (stripped) {
                stripped = false;
                head = head.trim();
                if (head.startsWith("(")) {
                    head = head.substring(1);
                    stripped = true;
                } else if (head.startsWith("--")) {
                    int nl = head.indexOf('\n');
                    head = nl < 0 ? "" : head.substring(nl + 1);
                    stripped = true;
                } else if (head.startsWith("/*")) {
                    int end = head.indexOf("*/");
                    head = end < 0 ? "" : head.substring(end + 2);
                    stripped = true;
                }
            }
            String first = head.split("[^A-Za-z]+", 2)[0]
                    .toUpperCase(Locale.ROOT);
            if (!first.equals("SELECT") && !first.equals("WITH")
                    && !first.equals("PRAGMA")
                    && !first.equals("EXPLAIN")) {
                out.setText(I18n.t(this, "✗ 只读查看器不执行写语句：只允许 "
                        + "SELECT / WITH / PRAGMA / EXPLAIN"));
                Ui.notice(this, "只读查看器只允许 SELECT / WITH / "
                        + "PRAGMA / EXPLAIN");
                return;
            }
            runQuery(q, 200, out);
        });
        addBtn(row, "复制结果", false, () ->
                copyText("查询结果", out.getText().toString()));

        Runnable refreshDbs = () -> bg(() -> {
            List<File> files = projectFiles(".db", ".sqlite", ".sqlite3");
            runOnUiThread(() -> {
                dbList.removeAllViews();
                if (files.isEmpty()) {
                    dbList.addView(Ui.text(this,
                            "projects 下没有 .db / .sqlite 文件",
                            13, Ui.MUTED, false));
                    return;
                }
                for (File f : files) {
                    String rel = relPath(f);
                    String dirPart = rel.equals(f.getName()) ? ""
                            : rel.substring(0,
                                    rel.length() - f.getName().length() - 1)
                                    + " · ";
                    dbList.addView(Ui.listRowNoChevron(this, 0,
                            f.getName(),
                            dirPart + Io.humanSize(f.length()),
                            () -> openDb(f, dbLabel, tableTitle,
                                    tableList, out),
                            null));
                }
            });
        });
        addBtnCompact(refreshRow, "重新扫描数据库", false,
                () -> refreshDbs.run());
        refreshDbs.run();
    }

    private void openDb(File f, TextView dbLabel, TextView tableTitle,
                        LinearLayout tableList, TextView out) {
        final int gen = ++dbQueryGen;
        bg(() -> {
          List<String[]> tables = new ArrayList<>();
          synchronized (dbLock) {
            // Not closeDb(): it bumps dbQueryGen, which would
            // make this open's own gen stale and discard the
            // success UI update (vc346 device-found bug).
            closeDbLocked();
            SQLiteDatabase opened = null;
            try {
                opened = SQLiteDatabase.openDatabase(
                        f.getAbsolutePath(), null,
                        SQLiteDatabase.OPEN_READONLY);
                try (Cursor c = opened.rawQuery(
                        "SELECT type, name FROM sqlite_master "
                                + "WHERE name NOT LIKE 'sqlite_%' "
                                + "AND type IN ('table','view') "
                                + "ORDER BY type, name", null)) {
                    while (c.moveToNext()) {
                        tables.add(new String[]{c.getString(0),
                                c.getString(1)});
                    }
                }
            } catch (Exception e) {
                // vc374: a failed table scan leaked the opened
                // database handle.
                try {
                    if (opened != null) opened.close();
                } catch (Exception ignored374) { }
                db = null;
                dbFile = null;
                runOnUiThread(() -> {
                    // Failure clears stale UI instead of leaving
                    // the previous database's tables on screen.
                    dbLabel.setText(I18n.t(this, "未选择数据库"));
                    tableTitle.setVisibility(View.GONE);
                    tableList.removeAllViews();
                    out.setText(I18n.t(this, "打开失败：" + errText(e)));
                    Ui.showInfoDialog(this, "打开数据库失败",
                            f.getName() + "\n" + errText(e)
                                    + "\n\n确认它是 SQLite 数据库文件。");
                });
                return;
            }
            db = opened;
            dbFile = f;
          }
            runOnUiThread(() -> {
                if (gen != dbQueryGen) return;
                dbLabel.setText(relPath(f));
                dbLabel.setTextColor(Ui.TEXT);
                tableTitle.setVisibility(View.VISIBLE);
                tableTitle.setText(I18n.t(this, "表（" + tables.size() + "）· 点表看前 100 行"));
                tableList.removeAllViews();
                if (tables.isEmpty()) {
                    tableList.addView(Ui.text(this, "这个库里没有表",
                            13, Ui.MUTED, false));
                }
                for (String[] t : tables) {
                    final String name = t[1];
                    tableList.addView(Ui.listRowNoChevron(this, 0, name,
                            "view".equals(t[0]) ? "视图" : "表",
                            () -> runQuery("SELECT * FROM \""
                                    + name.replace("\"", "\"\"")
                                    + "\" LIMIT 100", 100, out),
                            null));
                }
                out.setText(I18n.t(this, "已只读打开 " + f.getName()
                        + "，点上方表名看数据，或在下面写 SQL。"));
            });
        });
    }

    private void runQuery(String sql, int maxRows, TextView out) {
        // Singleton + cancellable: a newer query (or opening
        // another database) supersedes this one; its result is
        // discarded instead of overwriting the newer output.
        final int gen = ++dbQueryGen;
        out.setText(I18n.t(this, "查询中…"));
        bg(() -> {
            String result;
            synchronized (dbLock) {
                SQLiteDatabase cur = db;
                if (cur == null) {
                    result = "数据库未打开";
                } else {
                    // Hard 15s cap: a runaway SELECT (recursive
                    // CTE / huge cross join) must not pin the
                    // db lock and 查询中… forever (vc352 batch8).
                    android.os.CancellationSignal signal =
                            new android.os.CancellationSignal();
                    android.os.Handler timer = new android.os.Handler(
                            android.os.Looper.getMainLooper());
                    timer.postDelayed(signal::cancel, 15_000);
                    try (Cursor c = cur.rawQuery(sql, null, signal)) {
                        result = renderCursor(c, maxRows);
                    } catch (android.os.OperationCanceledException e) {
                        result = "查询超时（15 秒）已停止：加 LIMIT、"
                                + "WHERE 条件或索引后再查。";
                    } catch (Exception e) {
                        result = "查询失败：" + errText(e);
                    } finally {
                        timer.removeCallbacksAndMessages(null);
                    }
                }
            }
            final String r = result;
            runOnUiThread(() -> {
                if (gen == dbQueryGen) out.setText(r);
            });
        });
    }

    /** Aligned plain-text table; cells truncated, NULL shown. */
    private static String renderCursor(Cursor c, int maxRows) {
        int cols = Math.min(c.getColumnCount(), 50);
        boolean colsTruncated = c.getColumnCount() > cols;
        List<String[]> rows = new ArrayList<>();
        boolean truncated = false;
        while (c.moveToNext()) {
            if (rows.size() >= maxRows) {
                truncated = true;
                break;
            }
            String[] row = new String[cols];
            for (int i = 0; i < cols; i++) {
                String v;
                try {
                    // Cell pre-check: blobs and huge text are
                    // never fully materialised just to truncate.
                    if (c.isNull(i)) v = "NULL";
                    else if (c.getType(i) == Cursor.FIELD_TYPE_BLOB) {
                        v = "<blob>";
                    } else {
                        v = c.getString(i);
                        if (v != null && v.length() > 500) {
                            v = v.substring(0, 500) + "…";
                        }
                    }
                } catch (Exception e) {
                    v = "<blob>";
                }
                if (v == null) v = "NULL";
                v = v.replace("\n", "\\n").replace("\r", "");
                if (v.length() > 40) v = v.substring(0, 40) + "…";
                row[i] = v;
            }
            rows.add(row);
        }
        int[] width = new int[cols];
        for (int i = 0; i < cols; i++) {
            // vc374: a mega alias padded the whole table.
            width[i] = Math.min(60,
                    displayWidth(c.getColumnName(i)));
        }
        for (String[] row : rows) {
            for (int i = 0; i < cols; i++) {
                width[i] = Math.max(width[i], displayWidth(row[i]));
            }
        }
        StringBuilder sb = new StringBuilder();
        String[] names = c.getColumnNames().clone();
        for (int i = 0; i < names.length; i++) {
            String nm374 = names[i] == null ? "" : names[i]
                    .replace("\n", "\\n").replace("\r", "");
            names[i] = nm374.length() > 60
                    ? nm374.substring(0, 60) + "…" : nm374;
        }
        if (names.length > cols) {
            String[] cut = new String[cols];
            System.arraycopy(names, 0, cut, 0, cols);
            names = cut;
        }
        appendRow(sb, names, width);
        for (int i = 0; i < cols; i++) {
            if (i > 0) sb.append("-+-");
            for (int j = 0; j < width[i]; j++) sb.append('-');
        }
        sb.append('\n');
        for (String[] row : rows) appendRow(sb, row, width);
        sb.append("共 ").append(rows.size()).append(" 行");
        if (truncated) sb.append("（已截断，只显示前 ")
                .append(maxRows).append(" 行）");
        if (colsTruncated) sb.append("（列过多，只显示前 50 列）");
        return sb.toString();
    }

    private static void appendRow(StringBuilder sb, String[] cells,
                                  int[] width) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) sb.append(" | ");
            sb.append(cells[i]);
            int pad = width[i] - displayWidth(cells[i]);
            for (int j = 0; j < pad; j++) sb.append(' ');
        }
        sb.append('\n');
    }

    /** Rough terminal width: CJK chars count double. */
    private static int displayWidth(String s) {
        int w = 0;
        for (int i = 0; i < s.length(); i++) {
            w += s.charAt(i) > 0x2E7F ? 2 : 1;
        }
        return w;
    }

    private void closeDb() {
        dbQueryGen++;
        closeDbLocked();
    }

    private void closeDbLocked() {
        if (db != null) {
            try {
                db.close();
            } catch (Exception ignored) {
            }
            db = null;
        }
    }

    // ---------- 5. 正则测试器 ----------

    private void buildRegex(LinearLayout col) {
        section(col, "正则测试器");
        hint(col, "Java 正则语法（与 Python 大体一致，命名分组写法不同）。");
        EditText pattern = singleInput(col,
                "正则表达式，如 (\\d{4})-(\\d{2})-(\\d{2})", "");
        pattern.setTypeface(Typeface.MONOSPACE);

        LinearLayout flagRow = Ui.row(this);
        segmented(flagRow);
        String[][] flags = {{"i", "i 忽略大小写"},
                {"m", "m 多行模式"}, {"s", "s . 匹配换行"}};
        List<TextView> flagChips = new ArrayList<>();
        for (String[] fl : flags) {
            TextView chip = Ui.chip(this, fl[1], false);
            chip.setOnClickListener(v -> {
                switch (fl[0]) {
                    case "i": regexI = !regexI; break;
                    case "m": regexM = !regexM; break;
                    default: regexS = !regexS; break;
                }
                Ui.styleChip(this, chip, "i".equals(fl[0]) ? regexI
                        : "m".equals(fl[0]) ? regexM : regexS);
            });
            LinearLayout.LayoutParams p = Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (flagRow.getChildCount() > 0) p.leftMargin = Ui.dp(this, 8);
            flagRow.addView(chip, p);
            flagChips.add(chip);
        }
        LinearLayout.LayoutParams frp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        frp.topMargin = Ui.dp(this, 8);
        col.addView(flagRow, frp);

        hint(col, "测试文本");
        EditText text = multiInput(col, "在这里粘贴要匹配的文本", 5);
        hint(col, "替换为（可用 $1 $2 引用分组）");
        EditText replacement = singleInput(col, "替换内容", "");

        TextView out = output(col, "匹配结果会显示在这里");
        LinearLayout row = btnRow(col);
        addBtn(row, "匹配", true, () -> {
            String patText = pattern.getText().toString();
            String inputText = text.getText().toString();
            if (patText.length() > 2000) {
                out.setText(I18n.t(this, "正则太长（上限 2000 字符）"));
                return;
            }
            if (inputText.length() > 200_000) {
                out.setText(I18n.t(this, "测试文本太长（上限 20 万字符）"));
                return;
            }
            if (inputText.length() >= 20
                    && riskyRegex(patText)) {
                out.setText(I18n.t(this, "这个正则有灾难性回溯风险（量词套量词、"
                        + "量词套分支或相邻重叠量词，如 (a+)+$、"
                        + "(a|aa)+$、.*.*$），"
                        + "在当前文本长度下可能算很久，已拒绝执行。"
                        + "改成 a+$ 这类写法，或缩短测试文本到 "
                        + "20 字符以内再试。"));
                return;
            }
            out.setText(I18n.t(this, "匹配中…"));
            boolean[] matchDone = {false};
            scheduleRegexTimeout(out, matchDone);
            bg(() -> {
            Pattern p = compileRegexText(patText, out);
            if (p == null) { matchDone[0] = true; return; }
            Matcher m = p.matcher(
                    new DeadlineText(inputText, 5000));
            StringBuilder sb = new StringBuilder();
            int count = 0;
            try {
            while (m.find()) {
                count++;
                if (count > 500) {
                    sb.append("…匹配太多，只显示前 500 个\n");
                    break;
                }
                sb.append('#').append(count)
                        .append("  [").append(m.start()).append(", ")
                        .append(m.end()).append(")  ")
                        .append(quoteShort(m.group())).append('\n');
                for (int g = 1; g <= m.groupCount(); g++) {
                    String gv = m.group(g);
                    sb.append("    $").append(g).append(" = ")
                            .append(gv == null ? "（未参与）"
                                    : quoteShort(gv))
                            .append('\n');
                }
            }
            final String result = count == 0 ? "没有匹配"
                    : "共 " + Math.min(count, 500) + " 个匹配\n" + sb;
            matchDone[0] = true;
            runOnUiThread(() -> out.setText(result));
            } catch (RegexTimeout e) {
                matchDone[0] = true;
                runOnUiThread(() -> out.setText(I18n.t(this, 
                        "匹配超时（5 秒）：这个正则在当前文本上"
                        + "回溯太慢，已停止。改小文本、避免 "
                        + "(a+)+ 这类嵌套量词，或加锚点收窄范围。")));
            }
            });
        });
        addBtn(row, "替换", false, () -> {
            String patText = pattern.getText().toString();
            String inputText = text.getText().toString();
            String replText = replacement.getText().toString();
            if (patText.length() > 2000
                    || inputText.length() > 200_000) {
                out.setText(I18n.t(this, "正则或文本太长（正则上限 2000，文本上限 20 万字符）"));
                return;
            }
            if (inputText.length() >= 20
                    && riskyRegex(patText)) {
                out.setText(I18n.t(this, "这个正则有灾难性回溯风险（量词套量词"
                        + "或量词套分支），已拒绝执行。改成 a+$ "
                        + "这类写法，或缩短测试文本再试。"));
                return;
            }
            out.setText(I18n.t(this, "替换中…"));
            boolean[] replDone = {false};
            scheduleRegexTimeout(out, replDone);
            bg(() -> {
                Pattern p = compileRegexText(patText, out);
                if (p == null) { replDone[0] = true; return; }
                try {
                    // vc365 batch5: replaceAll built the whole
                    // result before the truncation below, so a
                    // long replacement (or many $1 refs) times
                    // 200k matches could OOM before any cap.
                    String r = regexReplaceCapped(p, inputText,
                            replText, 200_000);
                    if (r == null) {
                        runOnUiThread(() -> out.setText(I18n.t(this, 
                                "替换结果太大（上限 20 万字符），"
                                        + "已停止生成。缩短替换内容、"
                                        + "减少 $ 分组引用或改小文本。")));
                        return;
                    }
                    final String shown = r;
                    runOnUiThread(() -> out.setText(shown));
                } catch (RegexTimeout e) {
                    runOnUiThread(() -> out.setText(I18n.t(this, 
                            "替换超时（5 秒）：这个正则在当前文本上"
                            + "回溯太慢，已停止。改小文本或避免"
                            + "嵌套量词。")));
                } catch (Exception e) {
                    runOnUiThread(() -> out.setText(I18n.t(this, "替换失败："
                            + errText(e)
                            + "\n（分组引用写 $1，字面 $ 写 \\$）")));
                } finally {
                    replDone[0] = true;
                }
            });
        });
        addBtn(row, "复制结果", false, () ->
                copyText("正则结果", out.getText().toString()));
    }

    /** Catastrophic-backtracking shapes, refused up front on
     *  longer inputs: quantified groups with a quantifier or
     *  alternation inside ((a+)+, (a|aa)+) and adjacent
     *  overlapping unbounded quantifiers (.*.*, \d+\d+).
     *  Shared with the editor find bar and AI project search
     *  via RegexGuard (vc364). */
    private static boolean riskyRegex(String pat) {
        return RegexGuard.risky(pat);
    }

    /** Backup prompt for slow patterns the shape check does
     *  not catch: after 6s the user is told it is taking too
     *  long instead of staring at 匹配中… forever. A late
     *  real result still overwrites this message. */
    private void scheduleRegexTimeout(TextView out,
            boolean[] done) {
        new android.os.Handler(android.os.Looper.getMainLooper())
                .postDelayed(() -> {
                    if (!done[0]) {
                        out.setText(I18n.t(this, "匹配超过 6 秒还没算完，这个正则"
                                + "在当前文本上回溯太慢。界面没有卡死，"
                                + "可以改小文本、简化正则后重试；"
                                + "后台这次计算可能还会继续一会。"));
                    }
                }, 6000);
    }

    /** Bounded Matcher.replaceAll: returns null when the
     *  result would exceed cap, without ever materialising
     *  more than roughly cap + input. The expansion of each
     *  match is estimated from the actual referenced group
     *  lengths before appendReplacement, so a replacement
     *  like $1$1$1... cannot blow past the cap inside one
     *  append. */
    static String regexReplaceCapped(Pattern p, String input,
            String repl, int cap) {
        if (repl.length() > cap) return null;
        java.util.List<Integer> refs = new java.util.ArrayList<>();
        for (int i = 0; i + 1 < repl.length(); i++) {
            char c = repl.charAt(i);
            if (c == '\\') { i++; continue; }
            if (c == '$' && Character.isDigit(repl.charAt(i + 1))) {
                int g = repl.charAt(i + 1) - '0';
                int j = i + 2;
                while (j < repl.length()
                        && Character.isDigit(repl.charAt(j))
                        && g * 10 + (repl.charAt(j) - '0')
                                <= p.matcher("").groupCount()) {
                    g = g * 10 + (repl.charAt(j) - '0');
                    j++;
                }
                refs.add(g);
                i = j - 1;
            }
        }
        Matcher m = p.matcher(new DeadlineText(input, 5000));
        // StringBuffer, not StringBuilder: the StringBuilder
        // appendReplacement/appendTail overloads are API 34+
        // and minSdk is 24 (lint caught this, vc365 batch5).
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            long expansion = repl.length();
            for (int g : refs) {
                if (g <= m.groupCount() && m.group(g) != null) {
                    expansion += m.group(g).length();
                    if (expansion > cap) return null;
                }
            }
            if (sb.length() + expansion > cap + input.length()) {
                return null;
            }
            m.appendReplacement(sb, repl);
            if (sb.length() > cap) return null;
        }
        m.appendTail(sb);
        return sb.length() > cap ? null : sb.toString();
    }

    /** Deadline wrapper kept as a second line of defence for
     *  engines that do read through the CharSequence. */
    private static final class RegexTimeout
            extends RuntimeException {}

    private static final class DeadlineText implements CharSequence {
        private final String s;
        private final long deadlineMs;
        private int checks;
        DeadlineText(String s, long budgetMs) {
            this.s = s;
            this.deadlineMs = System.currentTimeMillis() + budgetMs;
        }
        private void check() {
            if ((++checks & 0x3FF) == 0
                    && System.currentTimeMillis() > deadlineMs) {
                throw new RegexTimeout();
            }
        }
        @Override public int length() { check(); return s.length(); }
        @Override public char charAt(int i) {
            check(); return s.charAt(i);
        }
        @Override public CharSequence subSequence(int a, int b) {
            check(); return s.subSequence(a, b);
        }
        @Override public String toString() { return s; }
    }

    private Pattern compileRegexText(String pat, TextView out) {
        if (pat.isEmpty()) {
            runOnUiThread(() -> {
                out.setText(I18n.t(this, "先填正则表达式"));
                Ui.notice(this, "先填正则表达式");
            });
            return null;
        }
        int flags = 0;
        if (regexI) flags |= Pattern.CASE_INSENSITIVE
                | Pattern.UNICODE_CASE;
        if (regexM) flags |= Pattern.MULTILINE;
        if (regexS) flags |= Pattern.DOTALL;
        try {
            return Pattern.compile(pat, flags);
        } catch (Exception e) {
            runOnUiThread(() ->
                    out.setText(I18n.t(this, "正则写错了：" + errText(e))));
            return null;
        }
    }

    private static String quoteShort(String s) {
        String v = s.replace("\n", "\\n").replace("\r", "\\r")
                .replace("\t", "\\t");
        if (v.length() > 120) v = v.substring(0, 120) + "…";
        return "\"" + v + "\"";
    }

    // ---------- 6. JSON 工具 ----------

    private void buildJson(LinearLayout col) {
        section(col, "JSON 工具");
        hint(col, "粘贴 JSON，格式化 / 压缩 / 校验，或转成 XML、"
                + "CSV、Python 字典。");
        EditText input = multiInput(col, "{\"name\": \"PyNova\", \"n\": 1}", 6);
        TextView out = output(col, "结果会显示在这里");

        LinearLayout row1 = btnRow(col);
        addBtn(row1, "格式化", true, () ->
                jsonAction(input, out, v -> jsonPretty(v)));
        addBtn(row1, "压缩", false, () ->
                jsonAction(input, out, v -> jsonCompact(v)));
        addBtn(row1, "校验", false, () -> jsonAction(input, out,
                v -> "✓ JSON 合法\n类型：" + jsonTypeName(v)
                        + jsonSizeInfo(v)));
        LinearLayout row2 = btnRow(col);
        addBtn(row2, "转 XML", false, () -> jsonAction(input, out, v -> {
            StringBuilder sb = new StringBuilder(
                    "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
            jsonToXml("root", v, 0, sb);
            return sb.toString();
        }));
        addBtn(row2, "转 CSV", false, () ->
                jsonAction(input, out, v -> jsonToCsv(v)));
        addBtn(row2, "转 Python", false, () ->
                jsonAction(input, out, v -> jsonToPython(v, 0)));
        LinearLayout row3 = btnRow(col);
        addBtn(row3, "复制结果", false, () ->
                copyText("JSON 结果", out.getText().toString()));
        addBtn(row3, "填回输入", false, () -> {
            String t = out.getText().toString();
            if (!t.isEmpty()) input.setText(t);
        });
        addBtn(row3, "清空", false, () -> {
            input.setText("");
            out.setText(I18n.t(this, "结果会显示在这里"));
        });
    }

    /** Number kept as source text so 1.0 / 1e10 / big integers
     *  survive format/convert round-trips unchanged. */
    private static final class RawNum {
        final String raw;
        RawNum(String raw) { this.raw = raw; }
        @Override public String toString() { return raw; }
    }

    private interface JsonWork { String run(Object v) throws Exception; }

    /** Conversion output cap: pretty/XML/Python/CSV can expand
     *  a 1M-char input by orders of magnitude (deep nesting
     *  pads every line; CSV is rows x distinct columns). */
    private static final int JSON_OUT_CAP = 2_000_000;

    private static final class JsonTooBig extends RuntimeException {}

    private static void jsonCapCheck(int length) {
        if (length > JSON_OUT_CAP) throw new JsonTooBig();
    }

    private void jsonAction(EditText input, TextView out, JsonWork work) {
        String t = input.getText().toString().trim();
        if (t.isEmpty()) {
            out.setText(I18n.t(this, "✗ 先粘贴 JSON"));
            Ui.notice(this, "先粘贴 JSON");
            return;
        }
        if (t.length() > 1_000_000) {
            out.setText(I18n.t(this, "✗ JSON 太长（上限 100 万字符）"));
            return;
        }
        out.setText(I18n.t(this, "处理中…"));
        bg(() -> {
            String result;
            try {
                Object v = new JsonParser(t).parse();
                result = work.run(v);
            } catch (JsonTooBig e) {
                result = "✗ 转换结果太大（上限 200 万字符），"
                        + "已停止生成，避免卡死。缩小输入或改用压缩。";
            } catch (Exception e) {
                result = "✗ JSON 不合法：" + errText(e);
            }
            final String shown = result;
            runOnUiThread(() -> out.setText(shown));
        });
    }

    private static final class JsonParser {
        private final String s;
        private int pos;
        JsonParser(String s) { this.s = s; }
        Object parse() throws Exception {
            Object v = value(0);
            ws();
            if (pos != s.length()) {
                throw new Exception("结尾有多余内容（位置 " + pos + "）");
            }
            return v;
        }
        private void ws() {
            while (pos < s.length() && " \t\n\r".indexOf(s.charAt(pos)) >= 0) pos++;
        }
        private Object value(int depth) throws Exception {
            if (depth > 100) throw new Exception("嵌套太深（上限 100 层）");
            ws();
            if (pos >= s.length()) throw new Exception("意外结束");
            char c = s.charAt(pos);
            if (c == '{') {
                pos++;
                Map<String, Object> map = new java.util.LinkedHashMap<>();
                ws();
                if (pos < s.length() && s.charAt(pos) == '}') {
                    pos++;
                    return map;
                }
                while (true) {
                    ws();
                    String key = string();
                    ws();
                    expect(':');
                    map.put(key, value(depth + 1));
                    ws();
                    if (pos < s.length() && s.charAt(pos) == ',') {
                        pos++;
                        continue;
                    }
                    expect('}');
                    return map;
                }
            }
            if (c == '[') {
                pos++;
                List<Object> list = new ArrayList<>();
                ws();
                if (pos < s.length() && s.charAt(pos) == ']') {
                    pos++;
                    return list;
                }
                while (true) {
                    list.add(value(depth + 1));
                    ws();
                    if (pos < s.length() && s.charAt(pos) == ',') {
                        pos++;
                        continue;
                    }
                    expect(']');
                    return list;
                }
            }
            if (c == '"') return string();
            if (s.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; }
            if (s.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; }
            if (s.startsWith("null", pos)) { pos += 4; return null; }
            // Strict JSON number grammar: Double.parseDouble
            // also accepts +1 / 01 / 1. / -.5, which are not
            // legal JSON and must not pass 校验.
            int start = pos;
            if (pos < s.length() && s.charAt(pos) == '-') pos++;
            if (pos < s.length() && s.charAt(pos) == '0') {
                pos++;
            } else {
                int digits = 0;
                while (pos < s.length()
                        && Character.isDigit(s.charAt(pos))) {
                    pos++;
                    digits++;
                }
                if (digits == 0) {
                    throw new Exception(
                            "无法识别的内容（位置 " + start + "）");
                }
            }
            if (pos < s.length() && s.charAt(pos) == '.') {
                pos++;
                int digits = 0;
                while (pos < s.length()
                        && Character.isDigit(s.charAt(pos))) {
                    pos++;
                    digits++;
                }
                if (digits == 0) {
                    throw new Exception("数字写错了（位置 "
                            + start + "）：小数点后要有数字");
                }
            }
            if (pos < s.length()
                    && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                pos++;
                if (pos < s.length()
                        && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
                    pos++;
                }
                int digits = 0;
                while (pos < s.length()
                        && Character.isDigit(s.charAt(pos))) {
                    pos++;
                    digits++;
                }
                if (digits == 0) {
                    throw new Exception("数字写错了（位置 "
                            + start + "）：指数部分要有数字");
                }
            }
            return new RawNum(s.substring(start, pos));
        }
        private void expect(char c) throws Exception {
            ws();
            if (pos >= s.length() || s.charAt(pos) != c) {
                throw new Exception("应为 '" + c + "'（位置 " + pos + "）");
            }
            pos++;
        }
        private String string() throws Exception {
            ws();
            if (pos >= s.length() || s.charAt(pos) != '"') {
                throw new Exception("应为字符串（位置 " + pos + "）");
            }
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= s.length()) break;
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 > s.length()) {
                                throw new Exception("unicode 转义不完整");
                            }
                            sb.append((char) Integer.parseInt(
                                    s.substring(pos, pos + 4), 16));
                            pos += 4;
                            break;
                        default:
                            throw new Exception("非法转义 \\" + e);
                    }
                } else if (c < 0x20) {
                    // Bare control characters (incl. raw newline)
                    // inside a string are not legal JSON.
                    throw new Exception(
                            "字符串里有未转义的控制字符（位置 "
                                    + (pos - 1) + "）");
                } else {
                    sb.append(c);
                }
            }
            throw new Exception("字符串没有结束引号");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object v) {
        return (Map<String, Object>) v;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object v) {
        return (List<Object>) v;
    }

    private static String jsonPretty(Object v) {
        return jsonWrite(v, 0, true);
    }

    private static String jsonCompact(Object v) {
        return jsonWrite(v, 0, false);
    }

    private static String jsonWrite(Object v, int depth, boolean pretty) {
        if (v == null) return "null";
        if (v instanceof String) return JSONObject.quote((String) v);
        if (v instanceof RawNum || v instanceof Boolean) {
            return String.valueOf(v);
        }
        String pad = repeat("  ", depth);
        String padIn = repeat("  ", depth + 1);
        if (v instanceof Map) {
            Map<String, Object> map = asMap(v);
            if (map.isEmpty()) return "{}";
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<String, Object> e : map.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                if (pretty) sb.append('\n').append(padIn);
                sb.append(JSONObject.quote(e.getKey()))
                        .append(pretty ? ": " : ":")
                        .append(jsonWrite(e.getValue(), depth + 1, pretty));
                // vc365 batch5: cap was only checked after the
                // whole container was built; many just-under-cap
                // children could expand far past it first.
                jsonCapCheck(sb.length());
            }
            if (pretty) sb.append('\n').append(pad);
            jsonCapCheck(sb.length());
            return sb.append('}').toString();
        }
        if (v instanceof List) {
            List<Object> list = asList(v);
            if (list.isEmpty()) return "[]";
            StringBuilder sb = new StringBuilder("[");
            boolean first = true;
            for (Object e : list) {
                if (!first) sb.append(',');
                first = false;
                if (pretty) sb.append('\n').append(padIn);
                sb.append(jsonWrite(e, depth + 1, pretty));
                jsonCapCheck(sb.length());
            }
            if (pretty) sb.append('\n').append(pad);
            jsonCapCheck(sb.length());
            return sb.append(']').toString();
        }
        return String.valueOf(v);
    }

    private static String jsonTypeName(Object v) {
        if (v instanceof Map) return "对象 {}";
        if (v instanceof List) return "数组 []";
        if (v instanceof String) return "字符串";
        if (v instanceof RawNum) return "数字";
        if (v instanceof Boolean) return "布尔";
        return "null";
    }

    private static String jsonSizeInfo(Object v) {
        if (v instanceof Map) return "\n字段数：" + asMap(v).size();
        if (v instanceof List) return "\n元素数：" + asList(v).size();
        return "";
    }

    private static String xmlEscape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': sb.append("&amp;"); break;
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                case '"': sb.append("&quot;"); break;
                case '\'': sb.append("&apos;"); break;
                default:
                    if (c >= 0x20 || c == '\n' || c == '\t' || c == '\r') {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    private static String xmlTag(String key) {
        String t = key.replaceAll("[^A-Za-z0-9_\\-.]", "_");
        if (t.isEmpty() || Character.isDigit(t.charAt(0))
                || t.charAt(0) == '-' || t.charAt(0) == '.') {
            t = "_" + t;
        }
        return t;
    }

    private static void jsonToXml(String tag, Object v, int depth,
                                  StringBuilder sb) {
        jsonCapCheck(sb.length());
        String pad = repeat("  ", depth);
        String name = xmlTag(tag);
        if (v instanceof Map) {
            Map<String, Object> map = asMap(v);
            if (map.isEmpty()) {
                sb.append(pad).append('<').append(name).append("/>\n");
                return;
            }
            sb.append(pad).append('<').append(name).append(">\n");
            // Sanitised tag collisions (a-b vs a_b) get suffixes
            // instead of silently merging into one element name.
            java.util.Set<String> used = new java.util.HashSet<>();
            for (Map.Entry<String, Object> e : map.entrySet()) {
                String child = xmlTag(e.getKey());
                String unique = child;
                int seq = 2;
                while (!used.add(unique)) {
                    unique = child + "_" + seq++;
                }
                jsonToXml(unique, e.getValue(), depth + 1, sb);
            }
            sb.append(pad).append("</").append(name).append(">\n");
        } else if (v instanceof List) {
            List<Object> list = asList(v);
            if (list.isEmpty()) {
                sb.append(pad).append('<').append(name).append("/>\n");
                return;
            }
            for (Object e : list) jsonToXml(name, e, depth, sb);
        } else if (v == null) {
            sb.append(pad).append('<').append(name).append("/>\n");
        } else {
            sb.append(pad).append('<').append(name).append('>')
                    .append(xmlEscape(String.valueOf(v)))
                    .append("</").append(name).append(">\n");
        }
    }

    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(s);
        return sb.toString();
    }

    private static String csvCell(Object v) {
        if (v == null) return "";
        String s = (v instanceof Map || v instanceof List)
                ? jsonCompact(v) : String.valueOf(v);
        // vc365 batch5: spreadsheet formula injection -- a
        // cell starting with = + - @ (or tab/CR then one) runs
        // as a formula when the CSV is opened in Excel/Sheets.
        String t = s.replaceFirst("^[\\t\\r ]+", "");
        if (!t.isEmpty() && "=+-@".indexOf(t.charAt(0)) >= 0
                && !(v instanceof RawNum)) {
            s = "'" + s;
        }
        if (s.contains(",") || s.contains("\"") || s.contains("\n")
                || s.contains("\r")) {
            s = "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    private static String jsonToCsv(Object v) {
        if (v instanceof Map) {
            Map<String, Object> map = asMap(v);
            if (map.isEmpty()) return "（空对象，没有可转的行）";
            StringBuilder head = new StringBuilder();
            StringBuilder line = new StringBuilder();
            for (Map.Entry<String, Object> e : map.entrySet()) {
                if (head.length() > 0) {
                    head.append(',');
                    line.append(',');
                }
                head.append(csvCell(e.getKey()));
                line.append(csvCell(e.getValue()));
                jsonCapCheck(head.length() + line.length());
            }
            return head + "\n" + line;
        }
        if (!(v instanceof List)) return "value\n" + csvCell(v);
        List<Object> list = asList(v);
        if (list.isEmpty()) return "（空数组，没有可转的行）";
        boolean allObjects = true;
        boolean allArrays = true;
        for (Object e : list) {
            if (!(e instanceof Map)) allObjects = false;
            if (!(e instanceof List)) allArrays = false;
        }
        StringBuilder sb = new StringBuilder();
        if (allObjects) {
            List<String> cols = new ArrayList<>();
            java.util.Set<String> seenCols = new java.util.HashSet<>();
            for (Object e : list) {
                for (String k : asMap(e).keySet()) {
                    if (seenCols.add(k)) cols.add(k);
                }
            }
            if ((long) list.size() * cols.size() > 1_000_000L) {
                throw new JsonTooBig();
            }
            for (int i = 0; i < cols.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(csvCell(cols.get(i)));
            }
            sb.append('\n');
            for (int i = 0; i < list.size(); i++) {
                Map<String, Object> map = asMap(list.get(i));
                for (int j = 0; j < cols.size(); j++) {
                    if (j > 0) sb.append(',');
                    sb.append(csvCell(map.get(cols.get(j))));
                }
                jsonCapCheck(sb.length());
                if (i < list.size() - 1) sb.append('\n');
            }
            return sb.toString();
        }
        if (allArrays) {
            for (int i = 0; i < list.size(); i++) {
                List<Object> row = asList(list.get(i));
                for (int j = 0; j < row.size(); j++) {
                    if (j > 0) sb.append(',');
                    sb.append(csvCell(row.get(j)));
                }
                jsonCapCheck(sb.length());
                if (i < list.size() - 1) sb.append('\n');
            }
            return sb.toString();
        }
        sb.append("value\n");
        for (int i = 0; i < list.size(); i++) {
            sb.append(csvCell(list.get(i)));
            jsonCapCheck(sb.length());
            if (i < list.size() - 1) sb.append('\n');
        }
        return sb.toString();
    }

    private static String jsonToPython(Object v, int depth) {
        String pad = repeat("    ", depth);
        String padIn = repeat("    ", depth + 1);
        if (v instanceof Map) {
            Map<String, Object> map = asMap(v);
            if (map.isEmpty()) return "{}";
            StringBuilder sb = new StringBuilder("{\n");
            for (Map.Entry<String, Object> e : map.entrySet()) {
                sb.append(padIn).append(pyRepr(e.getKey())).append(": ")
                        .append(jsonToPython(e.getValue(), depth + 1))
                        .append(",\n");
                jsonCapCheck(sb.length());
            }
            jsonCapCheck(sb.length());
            return sb.append(pad).append('}').toString();
        }
        if (v instanceof List) {
            List<Object> list = asList(v);
            if (list.isEmpty()) return "[]";
            boolean simple = true;
            for (Object e : list) {
                if (e instanceof Map || e instanceof List) {
                    simple = false;
                    break;
                }
            }
            if (simple) {
                StringBuilder sb = new StringBuilder("[");
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(jsonToPython(list.get(i), depth));
                    jsonCapCheck(sb.length());
                }
                return sb.append(']').toString();
            }
            StringBuilder sb = new StringBuilder("[\n");
            for (Object e : list) {
                sb.append(padIn)
                        .append(jsonToPython(e, depth + 1))
                        .append(",\n");
                jsonCapCheck(sb.length());
            }
            jsonCapCheck(sb.length());
            return sb.append(pad).append(']').toString();
        }
        if (v == null) return "None";
        if (v instanceof Boolean) return (Boolean) v ? "True" : "False";
        if (v instanceof String) return pyRepr((String) v);
        return String.valueOf(v);
    }

    private static String pyRepr(String s) {
        StringBuilder sb = new StringBuilder("'");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '\'': sb.append("\\'"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    boolean loneSurrogate =
                            (Character.isHighSurrogate(c)
                                    && (i + 1 >= s.length()
                                    || !Character.isLowSurrogate(
                                            s.charAt(i + 1))))
                            || (Character.isLowSurrogate(c)
                                    && (i == 0
                                    || !Character.isHighSurrogate(
                                            s.charAt(i - 1))));
                    if (c < 0x20 || c == 0x7f || loneSurrogate
                            || c == '\u2028' || c == '\u2029') {
                        // Lone surrogates (from \ud800 in JSON)
                        // and line separators copied raw made
                        // the Python literal unparseable.
                        if (c <= 0xff) {
                            sb.append(String.format(Locale.ROOT,
                                    "\\x%02x", (int) c));
                        } else {
                            sb.append(String.format(Locale.ROOT,
                                    "\\u%04x", (int) c));
                        }
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.append('\'').toString();
    }

    // ---------- 7. 图片工具 ----------

    private TextView imageInfo;
    private ImageView imagePreview;

    private void buildImage(LinearLayout col) {
        section(col, "图片工具");
        hint(col, "选图后可压缩、缩放、转格式，保存到 下载/PyNova；"
                + "验证码识别走内置 ddddocr（需先在 Pip 页装模型包）。");
        LinearLayout pickRow = btnRow(col);
        addBtnCompact(pickRow, "选择图片", true, () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("image/*");
            startActivityForResult(i, REQ_IMAGE);
        });
        imageInfo = Ui.rawText(this, I18n.t(this, "未选择图片"), 13, Ui.MUTED, false);
        imageInfo.setPadding(0, Ui.dp(this, 8), 0, 0);
        col.addView(imageInfo, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        imagePreview = new ImageView(this);
        imagePreview.setAdjustViewBounds(true);
        imagePreview.setContentDescription(I18n.t(this, "所选图片预览"));
        imagePreview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        imagePreview.setVisibility(View.GONE);
        LinearLayout.LayoutParams pp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 220));
        pp.topMargin = Ui.dp(this, 8);
        col.addView(imagePreview, pp);

        hint(col, "输出格式");
        LinearLayout fmtRow = Ui.row(this);
        segmented(fmtRow);
        String[] fmts = {"PNG", "JPG", "WEBP"};
        List<TextView> fmtChips = new ArrayList<>();
        for (String f : fmts) {
            TextView chip = Ui.chip(this, f, f.equals(imageFormat));
            chip.setOnClickListener(v -> {
                imageFormat = f;
                for (int i = 0; i < fmtChips.size(); i++) {
                    Ui.styleChip(this, fmtChips.get(i),
                            fmts[i].equals(imageFormat));
                }
            });
            LinearLayout.LayoutParams p = Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (fmtRow.getChildCount() > 0) p.leftMargin = Ui.dp(this, 8);
            fmtRow.addView(chip, p);
            fmtChips.add(chip);
        }
        LinearLayout.LayoutParams frp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        frp.topMargin = Ui.dp(this, 6);
        col.addView(fmtRow, frp);

        EditText quality = singleInput(col,
                "压缩质量 1-100（PNG 无损，忽略此项）", "80");
        quality.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText width = singleInput(col,
                "缩放宽度 px（留空或 0 = 原宽）", "");
        width.setInputType(InputType.TYPE_CLASS_NUMBER);

        LinearLayout row = btnRow(col);
        addBtn(row, "处理并保存", true, () -> {
            if (imageUri == null) {
                Ui.notice(this, "先选择图片");
                return;
            }
            int q = parseIntOr(quality.getText().toString(), 80);
            q = Math.max(1, Math.min(100, q));
            int w = parseIntOr(width.getText().toString(), 0);
            if (w != 0) w = Math.max(16, Math.min(4096, w));
            processImage(q, w);
        });
        addBtn(row, "验证码 OCR", false, this::runOcr);
        hint(col, "OCR 结果在控制台打印；识别不准时先把图片裁到只剩验证码再试。");
    }

    private static int parseIntOr(String s, int fallback) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private void processImage(int quality, int targetWidth) {
        final Uri uri = imageUri;
        final String fmt = imageFormat;
        // vc374: capture the name with the uri; picking a
        // second image mid-process renamed the output.
        final String name374 = imageName;
        Ui.notice(this, "处理中…");
        bg(() -> {
            Bitmap bmp = decodeCapped(uri, 4096);
            if (bmp == null) throw new Exception("图片解码失败");
            int wantWidth = targetWidth;
            if (wantWidth > 0 && bmp.getWidth() != wantWidth) {
                int h = Math.max(1, (int) Math.round(
                        (double) bmp.getHeight() * wantWidth
                                / bmp.getWidth()));
                // Narrow-but-tall images: widening to 4096 made
                // height unbounded (853k px) and OOMed. Cap both
                // sides and total pixels, keeping aspect ratio.
                if (h > 4096
                        || (long) wantWidth * h > 25_000_000L) {
                    double scale = Math.min(4096.0 / h,
                            Math.sqrt(25_000_000.0
                                    / ((double) wantWidth * h)));
                    wantWidth = Math.max(1,
                            (int) Math.round(wantWidth * scale));
                    h = Math.max(1, (int) Math.round(h * scale));
                }
                Bitmap scaled = Bitmap.createScaledBitmap(
                        bmp, wantWidth, h, true);
                if (scaled != bmp) bmp.recycle();
                bmp = scaled;
            }
            if ("JPG".equals(fmt) && bmp.hasAlpha()) {
                Bitmap flat = Bitmap.createBitmap(bmp.getWidth(),
                        bmp.getHeight(), Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(flat);
                canvas.drawColor(Color.WHITE);
                canvas.drawBitmap(bmp, 0, 0, null);
                bmp.recycle();
                bmp = flat;
            }
            Bitmap.CompressFormat cf;
            String ext;
            String mime;
            switch (fmt) {
                case "PNG":
                    cf = Bitmap.CompressFormat.PNG;
                    ext = "png"; mime = "image/png";
                    break;
                case "WEBP":
                    cf = Build.VERSION.SDK_INT >= 30
                            ? Bitmap.CompressFormat.WEBP_LOSSY
                            : Bitmap.CompressFormat.WEBP;
                    ext = "webp"; mime = "image/webp";
                    break;
                default:
                    cf = Bitmap.CompressFormat.JPEG;
                    ext = "jpg"; mime = "image/jpeg";
                    break;
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            boolean ok = bmp.compress(cf, quality, bos);
            int outW = bmp.getWidth();
            int outH = bmp.getHeight();
            bmp.recycle();
            if (!ok) throw new Exception("图片编码失败");
            byte[] data = bos.toByteArray();
            String base = stripExt(name374);
            if (base.isEmpty()) base = "image";
            String name = base + "_pynova." + ext;
            saveToDownloads(name, mime, data, (saved, error) ->
                    runOnUiThread(() -> {
                        if (saved != null) {
                            Ui.showInfoDialog(this, "已保存",
                                    "下载/PyNova/" + name + "\n"
                                            + outW + "×" + outH + " · "
                                            + Io.humanSize(data.length));
                        } else {
                            Ui.notice(this, "保存失败：" + error);
                        }
                    }));
        });
    }

    /** Decode with power-of-two sampling so huge photos don't OOM. */
    private Bitmap decodeCapped(Uri uri, int maxSide) throws Exception {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, bounds);
        }
        // True cap: decoded side <= maxSide and pixels <= 25M.
        // The old condition tested the *next* sample, so a
        // 12000x12000 photo decoded at sample 2 = 6000x6000
        // (~144 MB bitmap, over the 4096 cap) (vc352 batch8).
        int sample = 1;
        while (bounds.outWidth / sample > maxSide
                || bounds.outHeight / sample > maxSide
                || (long) (bounds.outWidth / sample)
                        * (bounds.outHeight / sample)
                        > 25_000_000L) {
            sample *= 2;
            // vc374: the old 128 cap stopped sampling while
            // still over the pixel budget (crafted huge
            // header -> giant decode). Keep doubling; a
            // genuinely undecodable header fails below.
            if (sample > 65536) break;
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        Bitmap bmp;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            bmp = BitmapFactory.decodeStream(in, null, opts);
        }
        if (bmp == null) return null;
        // Honour EXIF orientation so portrait photos do not come
        // out sideways after compress/convert.
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            android.media.ExifInterface exif =
                    new android.media.ExifInterface(in);
            int orientation = exif.getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION,
                    android.media.ExifInterface.ORIENTATION_NORMAL);
            android.graphics.Matrix matrix = new android.graphics.Matrix();
            switch (orientation) {
                case android.media.ExifInterface.ORIENTATION_ROTATE_90:
                    matrix.postRotate(90); break;
                case android.media.ExifInterface.ORIENTATION_ROTATE_180:
                    matrix.postRotate(180); break;
                case android.media.ExifInterface.ORIENTATION_ROTATE_270:
                    matrix.postRotate(270); break;
                case android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                    matrix.postScale(-1, 1); break;
                case android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL:
                    matrix.postScale(1, -1); break;
                case android.media.ExifInterface.ORIENTATION_TRANSPOSE:
                    matrix.setRotate(90); matrix.postScale(-1, 1); break;
                case android.media.ExifInterface.ORIENTATION_TRANSVERSE:
                    matrix.setRotate(270); matrix.postScale(-1, 1); break;
                default:
                    return bmp;
            }
            Bitmap rotated = Bitmap.createBitmap(bmp, 0, 0,
                    bmp.getWidth(), bmp.getHeight(), matrix, true);
            if (rotated != bmp) bmp.recycle();
            return rotated;
        } catch (Exception e) {
            return bmp;
        }
    }

    private static String stripExt(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        return base.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    private boolean ddddocrModelInstalled() {
        File[] dirs = {
                new File(getFilesDir(), "site-packages/ddddocr-models"),
                new File(getFilesDir(), "ddddocr-models")};
        for (File d : dirs) {
            File[] kids = d.listFiles();
            if (kids == null) continue;
            for (File k : kids) {
                if (k.isFile() && k.length() > 0
                        && k.getName().toLowerCase(Locale.ROOT)
                                .endsWith(".onnx")) {
                    return true;
                }
            }
        }
        return false;
    }

    private void runOcr() {
        if (imageUri == null) {
            Ui.notice(this, "先选择验证码图片");
            return;
        }
        if (!ddddocrModelInstalled()) {
            Ui.showInfoDialog(this, "未安装 ddddocr 模型包",
                    "验证码 OCR 需要模型文件，当前还没装。\n\n"
                            + "去 Pip 页下载「ddddocr 模型包」（约 38MB），"
                            + "装好后回来再点验证码 OCR 即可。");
            return;
        }
        final Uri uri = imageUri;
        bg(() -> {
            String ext = "png";
            String mime = getContentResolver().getType(uri);
            if (mime != null && mime.contains("jpeg")) ext = "jpg";
            else if (mime != null && mime.contains("webp")) ext = "webp";
            File img = new File(toolsCacheDir(), "ocr_input_"
                    + System.currentTimeMillis() + "."
                    + ext);
            try (InputStream in = getContentResolver()
                    .openInputStream(uri);
                 OutputStream os = new FileOutputStream(img)) {
                // vc366: a >10MB / unreadable image used to
                // leave the partial ocr_input_ copy behind.
                try {
                if (in == null) throw new Exception("读不到所选图片");
                byte[] buf = new byte[8192];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 10 * 1024 * 1024) {
                        throw new Exception("图片太大（上限 10 MB）");
                    }
                    os.write(buf, 0, n);
                }
                } catch (Exception e) {
                    img.delete();
                    throw e;
                }
            }
            String code = "# PyNova 验证码 OCR（自动生成）\n"
                    + "import os, sys\n"
                    + "_img = " + pyStr(img.getAbsolutePath()) + "\n"
                    + "try:\n"
                    + "    import ddddocr\n"
                    + "except Exception as _e:\n"
                    + "    print('ddddocr 不可用:', _e)\n"
                    + "    print('请到 Pip 页确认 ddddocr 模型包已下载')\n"
                    + "    sys.exit(1)\n"
                    + "try:\n"
                    + "    _ocr = ddddocr.DdddOcr(show_ad=False)\n"
                    + "    with open(_img, 'rb') as _f:\n"
                    + "        _data = _f.read()\n"
                    + "    _res = _ocr.classification(_data)\n"
                    + "    print('识别结果:', _res)\n"
                    + "except Exception as _e:\n"
                    + "    print('识别失败:', _e)\n"
                    + "    print('若提示模型缺失，请到 Pip 页下载"
                    + "「ddddocr 模型包」后重试')\n";
            File wrapper = new File(toolsCacheDir(),
                    "ocr_" + System.currentTimeMillis() + ".py");
            Io.write(wrapper, code);
            runOnUiThread(() -> launchConsole(wrapper,
                    toolsCacheDir(), false, ""));
        });
    }

    // ---------- 8. 脚本加密分享 ----------

    private static final byte[] ENC_MAGIC =
            "PYNOVAENC1".getBytes(StandardCharsets.US_ASCII);
    private static final int PBKDF2_ITERATIONS = 600_000;

    private void buildCrypto(LinearLayout col) {
        section(col, "脚本加密分享");
        hint(col, "选 .py + 密码，用 PBKDF2 派生密钥、AES-GCM 加密成 "
                + ".pynovaenc，存到 下载/PyNova 并可直接分享。"
                + "对方在本页解密导入即可还原。密码忘了无法找回。");
        applyPreset(fileChooser(col, "选择要加密的脚本",
                "projects 下还没有 .py 文件，先在编辑器里建一个项目。",
                f -> { encFile = f; encFiles.clear(); }, ".py"),
                f -> encFile = f);
        if (encFiles.size() > 1) {
            StringBuilder names = new StringBuilder();
            for (File f : encFiles) {
                if (names.length() > 0) names.append("、");
                names.append(f.getName());
            }
            hint(col, "批量加密：已选 " + encFiles.size()
                    + " 个 .py（" + names
                    + "），点「加密并保存」逐个加密成 .pynovaenc。");
        }
        EditText encPwd = singleInput(col, "加密密码", "");
        encPwd.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout row1 = btnRow(col);
        addBtn(row1, "加密并保存", true, () -> {
            List<File> targets = encFiles.size() > 1
                    ? new ArrayList<>(encFiles)
                    : encFile != null && encFile.isFile()
                            ? java.util.Collections
                                    .singletonList(encFile)
                            : java.util.Collections.emptyList();
            if (targets.isEmpty()) {
                Ui.notice(this, "先选择要加密的脚本");
                return;
            }
            String pwd = encPwd.getText().toString();
            if (pwd.length() < 6) {
                Ui.notice(this, "加密密码至少 6 位");
                return;
            }
            encryptScripts(targets, pwd);
        });
        addBtn(row1, "分享加密文件", false, () -> {
            if (lastEncUris.size() > 1) {
                shareUris(lastEncUris);
                return;
            }
            if (lastEncUri == null) {
                Ui.notice(this, "还没有加密文件，先加密保存一次");
                return;
            }
            shareUri(lastEncUri, lastEncName);
        });

        section(col, "解密导入");
        hint(col, "选别人发来的 .pynovaenc 文件，填密码，还原成 .py "
                + "存到 projects/导入。");
        EditText decPwd = singleInput(col, "解密密码", "");
        decPwd.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout row2 = btnRow(col);
        addBtnCompact(row2, "选择加密文件并解密", true, () -> {
            if (decPwd.getText().toString().isEmpty()) {
                Ui.notice(this, "先填解密密码");
                return;
            }
            pendingDecPassword = decPwd.getText().toString();
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_ENC_FILE);
        });
    }

    private String pendingDecPassword = "";

    /** Batch: encrypt each script in turn, save each to
     *  Download/PyNova, then one summary dialog + share-all. */
    private void encryptScripts(List<File> scripts, String password) {
        if (scripts.size() == 1) {
            encryptScript(scripts.get(0), password);
            return;
        }
        Ui.notice(this, "批量加密 " + scripts.size() + " 个…");
        bg(() -> {
            List<Uri> uris = new ArrayList<>();
            List<String> doneNames = new ArrayList<>();
            List<String> failed = new ArrayList<>();
            java.util.Set<String> usedNames =
                    new java.util.HashSet<>();
            for (File script : scripts) {
                try {
                    byte[] plain = readFileCapped(script,
                            20 * 1024 * 1024);
                    byte[] packed = packEncrypted(script.getName(),
                            plain, password);
                    // vc373: same-named scripts from different
                    // folders saved under one display name and
                    // the summary listed it twice; uniquify so
                    // each saved file is identifiable.
                    String name = DirectoryActivity
                            .uniqueEntryName(usedNames,
                                    stripExt(script.getName())
                                            + ".pynovaenc");
                    Uri[] holder = new Uri[1];
                    String[] err = new String[1];
                    java.util.concurrent.CountDownLatch latch =
                            new java.util.concurrent.CountDownLatch(1);
                    saveToDownloads(name,
                            "application/octet-stream", packed,
                            (uri, error) -> {
                                holder[0] = uri;
                                err[0] = error;
                                latch.countDown();
                            });
                    boolean finished = latch.await(60,
                            java.util.concurrent.TimeUnit.SECONDS);
                    if (!finished && err[0] == null) {
                        err[0] = "保存超时（文件可能仍在写入"
                                + " 下载/PyNova）";
                    }
                    if (holder[0] != null) {
                        uris.add(holder[0]);
                        doneNames.add(name);
                    } else {
                        failed.add(script.getName() + "（"
                                + err[0] + "）");
                    }
                } catch (Exception e) {
                    failed.add(script.getName() + "（"
                            + errText(e) + "）");
                }
            }
            runOnUiThread(() -> {
                lastEncUris.clear();
                lastEncUris.addAll(uris);
                if (!uris.isEmpty()) {
                    lastEncUri = uris.get(uris.size() - 1);
                    lastEncName = doneNames.get(
                            doneNames.size() - 1);
                }
                StringBuilder msg = new StringBuilder();
                msg.append("已加密 ").append(doneNames.size())
                        .append(" 个，保存到 下载/PyNova：\n");
                for (String n : doneNames) {
                    msg.append("· ").append(n).append('\n');
                }
                if (!failed.isEmpty()) {
                    msg.append("失败 ").append(failed.size())
                            .append(" 个：\n");
                    for (String n : failed) {
                        msg.append("· ").append(n).append('\n');
                    }
                }
                msg.append("把文件和密码分别发给对方，对方在工具箱"
                        + "「加密分享」里逐个解密导入。");
                if (uris.isEmpty()) {
                    Ui.showInfoDialog(this, "批量加密失败",
                            msg.toString());
                } else {
                    Ui.showDialog(this, "批量加密完成",
                            msg.toString(), "分享全部", false,
                            () -> shareUris(
                                    new ArrayList<>(uris)));
                }
            });
        });
    }

    private void shareUris(List<Uri> uris) {
        Intent send = new Intent(Intent.ACTION_SEND_MULTIPLE);
        send.setType("application/octet-stream");
        send.putParcelableArrayListExtra(Intent.EXTRA_STREAM,
                new ArrayList<>(uris));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(send,
                    "分享加密脚本"));
        } catch (Exception e) {
            Ui.notice(this,
                    "没有可用的分享应用，文件已在 下载/PyNova");
        }
    }

    private void encryptScript(File script, String password) {
        Ui.notice(this, "加密中…");
        bg(() -> {
            byte[] plain = readFileCapped(script, 20 * 1024 * 1024);
            byte[] packed = packEncrypted(script.getName(), plain,
                    password);
            String name = stripExt(script.getName()) + ".pynovaenc";
            saveToDownloads(name, "application/octet-stream", packed,
                    (uri, error) -> runOnUiThread(() -> {
                        if (uri != null) {
                            lastEncUri = uri;
                            lastEncName = name;
                            lastEncUris.clear();
                            lastEncUris.add(uri);
                            Ui.showDialog(this, "加密完成",
                                    "已保存到 下载/PyNova/" + name
                                            + "\n把文件和密码分别发给对方，"
                                            + "对方在工具箱「加密分享」里解密导入。",
                                    "分享", false,
                                    () -> shareUri(uri, name));
                        } else {
                            Ui.notice(this, "保存失败：" + error);
                        }
                    }));
        });
    }


    /** Clean a decrypted header name into a safe .py file
     *  name inside projects/导入: basename only, no control
     *  or path characters, no leading/trailing dots or
     *  spaces, stem capped so the full name fits 255 bytes. */
    static String sanitizeImportName(String raw) {
        String name = raw == null ? ""
                : new File(raw.replace('\\', '/')).getName();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7F || "\\/:*?\"<>|".indexOf(c) >= 0) {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        name = sb.toString().trim();
        if (name.equalsIgnoreCase(".py")) name = "";
        while (name.startsWith(".")) name = name.substring(1).trim();
        while (name.endsWith(".") || name.endsWith(" ")) {
            name = name.substring(0, name.length() - 1);
        }
        if (name.toLowerCase(Locale.ROOT).endsWith(".py")) {
            name = name.substring(0, name.length() - 3);
            while (name.endsWith(".") || name.endsWith(" ")) {
                name = name.substring(0, name.length() - 1);
            }
        }
        if (name.isEmpty()) name = "imported";
        // Cap by UTF-8 bytes: 200 stem bytes + ".py" and a
        // possible " (n)" suffix stay under the 255 limit.
        while (name.getBytes(StandardCharsets.UTF_8).length > 200) {
            // vc373: cutting one char could split a surrogate
            // pair and leave a lone half in the file name.
            int cut = name.length() - 1;
            if (cut > 0 && Character.isLowSurrogate(
                    name.charAt(cut))
                    && Character.isHighSurrogate(
                            name.charAt(cut - 1))) {
                cut--;
            }
            name = name.substring(0, cut);
        }
        return name + ".py";
    }

    private void decryptImport(Uri uri, String password) {
        Ui.notice(this, "解密中…");
        bg(() -> {
            byte[] packed;
            try (InputStream in = getContentResolver()
                    .openInputStream(uri)) {
                if (in == null) throw new Exception("读不到所选文件");
                packed = readCapped(in, 20 * 1024 * 1024 + 1);
                if (packed.length > 20 * 1024 * 1024) {
                    throw new Exception("加密文件太大（上限 20 MB）");
                }
            }
            String[] nameOut = new String[1];
            byte[] plain;
            try {
                plain = unpackEncrypted(packed, password, nameOut);
            } catch (javax.crypto.AEADBadTagException e) {
                runOnUiThread(() -> Ui.showInfoDialog(this, "解密失败",
                        "密码不对，或者文件已损坏。确认密码后重试。"));
                return;
            }
            // vc366: legacy (no-AAD) files can carry a
            // tampered header name; the old clean kept
            // control chars, leading dots (hidden ".py"),
            // trailing dots/spaces and >255-byte names that
            // then failed the write with a generic error.
            String name = sanitizeImportName(nameOut[0]);
            File dir = new File(prefs.projectsDir(), "导入");
            if (!dir.exists()) dir.mkdirs();
            File outFile = new File(dir, name);
            int seq = 1;
            while (outFile.exists()) {
                outFile = new File(dir, stripExt(name)
                        + " (" + seq++ + ").py");
            }
            try (OutputStream os = new FileOutputStream(outFile)) {
                os.write(plain);
            }
            final String shown = relPath(outFile);
            runOnUiThread(() -> Ui.showInfoDialog(this, "解密导入完成",
                    "已还原到 projects/" + shown
                            + "，回编辑器打开即可运行。"));
        });
    }

    /**
     * Format: magic(10) | kdfId(1) | iterations(4 BE) | salt(16) |
     * iv(12) | nameLen(2 BE) | name UTF-8 | AES-GCM ciphertext.
     * kdfId 1 = PBKDF2WithHmacSHA256 (API 26+), 2 = SHA1 fallback
     * for API 24/25; the id travels with the file so either side
     * can decrypt what the other encrypted.
     */
    private static byte[] packEncrypted(String name, byte[] plain,
                                        String password)
            throws Exception {
        SecureRandom rnd = new SecureRandom();
        byte[] salt = new byte[16];
        byte[] iv = new byte[12];
        rnd.nextBytes(salt);
        rnd.nextBytes(iv);
        boolean sha256 = Build.VERSION.SDK_INT >= 26;
        byte[] key = deriveKey(password, salt, PBKDF2_ITERATIONS,
                sha256);
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        head.write(ENC_MAGIC);
        head.write(sha256 ? 1 : 2);
        writeIntBE(head, PBKDF2_ITERATIONS);
        head.write(salt);
        head.write(iv);
        head.write((nameBytes.length >> 8) & 0xFF);
        head.write(nameBytes.length & 0xFF);
        head.write(nameBytes);
        byte[] header = head.toByteArray();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, iv));
        // Header is authenticated as AAD: tampering with kdfId /
        // iterations / salt / iv / name fails decryption.
        cipher.updateAAD(header);
        byte[] cipherText = cipher.doFinal(plain);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bos.write(header);
        bos.write(cipherText);
        return bos.toByteArray();
    }

    private static byte[] unpackEncrypted(byte[] packed,
                                          String password,
                                          String[] nameOut)
            throws Exception {
        int min = ENC_MAGIC.length + 1 + 4 + 16 + 12 + 2;
        if (packed.length < min) {
            throw new Exception("不是 PyNova 加密文件（文件太小）");
        }
        for (int i = 0; i < ENC_MAGIC.length; i++) {
            if (packed[i] != ENC_MAGIC[i]) {
                throw new Exception("不是 PyNova 加密文件（.pynovaenc）");
            }
        }
        int pos = ENC_MAGIC.length;
        int kdfId = packed[pos++] & 0xFF;
        if (kdfId != 1 && kdfId != 2) {
            throw new Exception("不支持的加密格式（kdfId " + kdfId + "）");
        }
        int iterations = readIntBE(packed, pos);
        pos += 4;
        if (iterations < 10_000 || iterations > 2_000_000) {
            throw new Exception("加密文件头损坏");
        }
        byte[] salt = slice(packed, pos, 16);
        pos += 16;
        byte[] iv = slice(packed, pos, 12);
        pos += 12;
        int nameLen = ((packed[pos] & 0xFF) << 8)
                | (packed[pos + 1] & 0xFF);
        pos += 2;
        if (pos + nameLen > packed.length) {
            throw new Exception("加密文件头损坏");
        }
        nameOut[0] = new String(packed, pos, nameLen,
                StandardCharsets.UTF_8);
        pos += nameLen;
        boolean sha256 = kdfId == 1;
        if (sha256 && Build.VERSION.SDK_INT < 26) {
            throw new Exception("此文件在新系统上加密，"
                    + "当前系统版本太旧无法解密");
        }
        byte[] key = deriveKey(password, salt, iterations, sha256);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, iv));
        cipher.updateAAD(packed, 0, pos);
        try {
            return cipher.doFinal(packed, pos, packed.length - pos);
        } catch (javax.crypto.AEADBadTagException e) {
            // Files encrypted before header-AAD was added have no
            // AAD; retry once without it for compatibility. A
            // wrong password still fails both attempts.
            Cipher legacy = Cipher.getInstance("AES/GCM/NoPadding");
            legacy.init(Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, iv));
            return legacy.doFinal(packed, pos, packed.length - pos);
        }
    }

    private static byte[] deriveKey(String password, byte[] salt,
                                    int iterations, boolean sha256)
            throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt,
                iterations, 256);
        try {
            SecretKeyFactory f = SecretKeyFactory.getInstance(sha256
                    ? "PBKDF2WithHmacSHA256" : "PBKDF2WithHmacSHA1");
            return f.generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
    }

    private static void writeIntBE(ByteArrayOutputStream bos, int v) {
        bos.write((v >> 24) & 0xFF);
        bos.write((v >> 16) & 0xFF);
        bos.write((v >> 8) & 0xFF);
        bos.write(v & 0xFF);
    }

    private static int readIntBE(byte[] b, int pos) {
        return ((b[pos] & 0xFF) << 24) | ((b[pos + 1] & 0xFF) << 16)
                | ((b[pos + 2] & 0xFF) << 8) | (b[pos + 3] & 0xFF);
    }

    private static byte[] slice(byte[] b, int pos, int len) {
        byte[] out = new byte[len];
        System.arraycopy(b, pos, out, 0, len);
        return out;
    }

    private static byte[] readFileCapped(File f, int cap)
            throws Exception {
        if (f.length() > cap) {
            throw new Exception("文件太大（超过 "
                    + Io.humanSize(cap) + "）");
        }
        try (InputStream in = new java.io.FileInputStream(f)) {
            return readCapped(in, cap);
        }
    }

    private void shareUri(Uri uri, String name) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("application/octet-stream");
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.putExtra(Intent.EXTRA_SUBJECT, name);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(send, "分享加密脚本"));
        } catch (Exception e) {
            Ui.notice(this, "没有可用的分享应用，文件已在 下载/PyNova");
        }
    }

    // ---------- saving to Download/PyNova ----------

    /**
     * MediaStore Downloads on API 29+ (returns a shareable Uri);
     * older systems write the public Download/PyNova folder and
     * register it in MediaStore.Files so sharing still gets a
     * content Uri (no FileProvider in this app).
     */
    private void saveToDownloads(String name, String mime, byte[] data,
                                 BytesDone done) {
        bg(() -> {
            try {
                Uri uri = null;
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    values.put(MediaStore.Downloads.MIME_TYPE, mime);
                    values.put(MediaStore.Downloads.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS + "/PyNova");
                    values.put(MediaStore.Downloads.IS_PENDING, 1);
                    uri = getContentResolver().insert(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                            values);
                    if (uri != null) {
                        try (OutputStream os = getContentResolver()
                                .openOutputStream(uri)) {
                            if (os == null) {
                                throw new Exception("打不开保存位置");
                            }
                            os.write(data);
                        } catch (Exception writeError) {
                            // Do not leave a pending orphan row.
                            try {
                                getContentResolver().delete(uri, null,
                                        null);
                            } catch (Exception ignored) {}
                            throw writeError;
                        }
                        ContentValues doneValues = new ContentValues();
                        doneValues.put(MediaStore.Downloads.IS_PENDING, 0);
                        getContentResolver().update(uri, doneValues,
                                null, null);
                    }
                }
                if (uri == null) {
                    File dir = new File(Environment
                            .getExternalStoragePublicDirectory(
                                    Environment.DIRECTORY_DOWNLOADS),
                            "PyNova");
                    if (!dir.exists() && !dir.mkdirs()) {
                        throw new Exception("建不了 下载/PyNova 文件夹");
                    }
                    File outFile = new File(dir, name);
                    try (OutputStream os =
                                 new FileOutputStream(outFile)) {
                        os.write(data);
                    }
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.MediaColumns.DATA,
                            outFile.getAbsolutePath());
                    values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                    values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                    try {
                        uri = getContentResolver().insert(
                                MediaStore.Files.getContentUri("external"),
                                values);
                    } catch (Exception ignored) {
                    }
                    if (uri == null) uri = Uri.fromFile(outFile);
                }
                final Uri saved = uri;
                done.onDone(saved, null);
            } catch (Exception e) {
                done.onDone(null, errText(e));
            }
        });
    }

    // ---------- SAF results ----------

    @Override
    protected void onActivityResult(int requestCode, int resultCode,
                                    Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null
                || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        if (requestCode == REQ_IMAGE) {
            imageUri = uri;
            imageName = queryDisplayName(uri);
            bg(() -> {
                String info;
                Bitmap thumb = null;
                try {
                    BitmapFactory.Options bounds =
                            new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    try (InputStream in = getContentResolver()
                            .openInputStream(uri)) {
                        BitmapFactory.decodeStream(in, null, bounds);
                    }
                    long size = querySize(uri);
                    info = imageName + " · " + bounds.outWidth + "×"
                            + bounds.outHeight
                            + (size > 0 ? " · " + Io.humanSize(size) : "");
                    thumb = decodeCapped(uri, 720);
                } catch (Exception e) {
                    info = imageName + "（读取失败：" + errText(e) + "）";
                }
                final String shown = info;
                final Bitmap bmp = thumb;
                runOnUiThread(() -> {
                    if (imageInfo != null) {
                        imageInfo.setText(shown);
                        imageInfo.setTextColor(Ui.TEXT);
                    }
                    if (imagePreview != null && bmp != null) {
                        imagePreview.setImageBitmap(bmp);
                        imagePreview.setVisibility(View.VISIBLE);
                    }
                });
            });
        } else if (requestCode == REQ_ENC_FILE) {
            decryptImport(uri, pendingDecPassword);
            pendingDecPassword = "";
        }
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.isEmpty()) return n;
            }
        } catch (Exception ignored) {
        }
        String seg = uri.getLastPathSegment();
        return seg == null ? "image" : new File(seg).getName();
    }

    private long querySize(Uri uri) {
        try (Cursor c = getContentResolver().query(uri,
                new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) {
                return c.getLong(0);
            }
        } catch (Exception ignored) {
        }
        return -1;
    }
}
