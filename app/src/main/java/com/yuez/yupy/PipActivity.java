package com.yuez.yupy;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Pip page, four tabs like the reference: 库 / 搜索库 / 安装 / 快速安装.
 * Pure-Python wheels install for real from the selected source; builtin
 * packages are marked 内置 and native packages that are not prebuilt are
 * marked 暂不支持 instead of pretending they can install.
 */
public class PipActivity extends Activity {
    private static final int TAB_LIBRARY = 0;
    private static final int TAB_SEARCH = 1;
    private static final int TAB_INSTALL = 2;
    private static final int TAB_QUICK = 3;
    private static final String[] TAB_LABELS = {"库", "搜索库", "安装", "快速安装"};

    private static final int ACT_INSTALL = 0;
    private static final int ACT_UNINSTALL = 1;
    private static final int ACT_DONE = 2;
    private static final int ACT_BUILTIN = 3;
    private static final int ACT_UNSUPPORTED = 4;

    private static final String[][] BUILTIN_ROWS = {
            {"requests", "HTTP 请求库"},
            {"tqdm", "进度条"},
            {"colorama", "终端彩色输出"},
            {"numpy", "数值计算 · 原生包已预置"},
            {"pillow", "图像处理 · 原生包已预置"},
            {"matplotlib", "数据绘图 · 原生包已预置"},
    };

    private static final String[][] QUICK_PURE = {
            {"beautifulsoup4", "HTML 解析 · import bs4"},
            {"flask", "Web 框架"},
            {"django", "Web 框架（全功能）"},
            {"sympy", "符号计算"},
            {"openpyxl", "读写 Excel"},
            {"httpx", "现代 HTTP 客户端"},
            {"rich", "漂亮的终端输出"},
            {"pytest", "单元测试"},
    };

    private static final String[][] QUICK_UNSUPPORTED = {
            {"pandas", "数据分析"},
            {"scipy", "科学计算"},
            {"scikit-learn", "机器学习"},
            {"opencv-python", "计算机视觉"},
            {"lxml", "XML / HTML 解析"},
            {"pygame", "游戏开发"},
    };

    private static final Set<String> UNSUPPORTED_KEYS = new HashSet<>(Arrays.asList(
            "pandas", "scipy", "scikit-learn", "opencv-python", "lxml", "pygame"));

    private PipCore core;
    private LinearLayout list;
    private TextView status;
    private ProgressBar progress;
    private final List<TextView> tabViews = new ArrayList<>();
    private final List<View> actionViews = new ArrayList<>();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private volatile boolean busy;
    private int currentTab = TAB_LIBRARY;
    private final Map<String, String> latestMap = new HashMap<>();
    private boolean checkingUpdates;

    private EditText searchInput;
    private EditText installNameInput;
    private EditText installVersionInput;
    private String searchText = "";
    private String installNameText = "";
    private String installVersionText = "";
    private String searchedQuery = "";
    private List<String[]> searchResults;
    private String searchError;
    private final List<String> logLines = new ArrayList<>();
    private TextView logView;

    private static int greenSoft() { return Ui.dark ? 0xFF1E3329 : 0xFFE7F5EE; }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        core = new PipCore(this);
        buildUi();
        render(true);
    }

    private void buildUi() {
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        root.addView(Ui.topBar(this, "Pip", "纯 Python 包安装与管理", true),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));

        LinearLayout segments = Ui.row(this);
        segments.setBackground(Ui.bg(Ui.TRACK, 10, this));
        int segPad = Ui.dp(this, 4);
        segments.setPadding(segPad, segPad, segPad, segPad);
        for (int i = 0; i < TAB_LABELS.length; i++) {
            final int tab = i;
            TextView seg = Ui.text(this, TAB_LABELS[i], 13, Ui.BLUE_DARK, true);
            seg.setGravity(Gravity.CENTER);
            seg.setSingleLine(true);
            seg.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
            seg.setMinHeight(Ui.dp(this, 40));
            Ui.addRipple(seg, 8);
            seg.setClickable(true);
            seg.setOnClickListener(v -> switchTab(tab));
            tabViews.add(seg);
            segments.addView(seg, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        LinearLayout.LayoutParams segLp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.setMargins(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), 0);
        root.addView(segments, segLp);
        updateTabs();

        LinearLayout statusRow = Ui.row(this);
        statusRow.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        progress = new ProgressBar(this);
        progress.setVisibility(View.INVISIBLE);
        progress.setIndeterminateTintList(ColorStateList.valueOf(Ui.BLUE));
        statusRow.addView(progress, Ui.lp(Ui.dp(this, 18), Ui.dp(this, 18)));
        statusRow.addView(Ui.spacer(this, 8, 1));
        status = Ui.text(this, "当前源：" + core.sourceName(), 12, Ui.MUTED, false);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        statusRow.addView(status, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        statusRow.setMinimumHeight(Ui.dp(this, 40));
        statusRow.setClickable(true);
        statusRow.setOnClickListener(v -> {
            CharSequence full = status.getContentDescription();
            if (full != null && full.length() > 0) {
                Ui.showInfoDialog(this, "完整状态", full.toString());
            }
        });
        root.addView(statusRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 40)));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        list = Ui.col(this);
        list.setPadding(Ui.dp(this, 16), Ui.dp(this, 2), Ui.dp(this, 16), Ui.dp(this, 24));
        scroll.addView(list);
        root.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        Ui.safeBottom(root);
    }

    private void updateTabs() {
        for (int i = 0; i < tabViews.size(); i++) {
            TextView seg = tabViews.get(i);
            boolean active = i == currentTab;
            seg.setBackground(active ? Ui.bg(Ui.BLUE, 8, this) : null);
            seg.setTextColor(active ? 0xFFFFFFFF : Ui.BLUE_DARK);
        }
    }

    private void switchTab(int tab) {
        if (tab == currentTab) return;
        currentTab = tab;
        updateTabs();
        render(true);
    }

    private void render(boolean animate) {
        saveInputs();
        list.removeAllViews();
        actionViews.clear();
        logView = null;
        switch (currentTab) {
            case TAB_SEARCH:
                buildSearch();
                break;
            case TAB_INSTALL:
                buildInstall();
                break;
            case TAB_QUICK:
                buildQuick();
                break;
            default:
                buildLibrary();
                break;
        }
        applyBusy();
        if (animate) Ui.enterChildren(list, 12);
    }

    private void saveInputs() {
        if (searchInput != null) searchText = searchInput.getText().toString();
        if (installNameInput != null) installNameText = installNameInput.getText().toString();
        if (installVersionInput != null) {
            installVersionText = installVersionInput.getText().toString();
        }
    }

    // ---------- shared pieces ----------

    private Map<String, String> installedMap() {
        Map<String, String> map = new HashMap<>();
        for (String[] row : core.listInstalled()) {
            if ("内置".equals(row[1])) continue;
            map.put(PipCore.normalize(row[0]), row[1]);
        }
        return map;
    }

    private boolean isBuiltin(String name) {
        return PipCore.BUILTIN.contains(PipCore.normalize(name));
    }

    private boolean isUnsupported(String name) {
        return UNSUPPORTED_KEYS.contains(PipCore.normalize(name));
    }

    private View section(String title, int count, boolean first) {
        LinearLayout row = Ui.row(this);
        TextView sectionTitle = Ui.text(this, title, 13, Ui.MUTED, true);
        sectionTitle.setSingleLine(true);
        sectionTitle.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(sectionTitle);
        if (count >= 0) {
            row.addView(Ui.spacer(this, 6, 1));
            row.addView(Ui.text(this, String.valueOf(count), 13, Ui.FAINT, false));
        }
        LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, first ? 8 : 20);
        p.bottomMargin = Ui.dp(this, 6);
        row.setLayoutParams(p);
        return row;
    }

    private View note(String text) {
        TextView t = Ui.text(this, text, 12, Ui.MUTED, false);
        t.setLineSpacing(0, 1.35f);
        LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.bottomMargin = Ui.dp(this, 4);
        t.setLayoutParams(p);
        return t;
    }

    /** Flat group: rows with inset hairlines, no box. */
    private LinearLayout group() {
        return Ui.col(this);
    }

    private void addRow(LinearLayout group, View row) {
        if (group.getChildCount() > 0) {
            View divider = new View(this);
            divider.setBackgroundColor(Ui.BORDER);
            LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    Math.max(1, Ui.dp(this, 1)));
            p.leftMargin = Ui.dp(this, 46);
            divider.setLayoutParams(p);
            group.addView(divider);
        }
        group.addView(row);
    }

    private FrameLayout tile(int iconRes, int bgColor, int fgColor) {
        FrameLayout tile = new FrameLayout(this);
        tile.setBackground(Ui.bg(bgColor, 10, this));
        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        iv.setColorFilter(fgColor);
        int pad = Ui.dp(this, 8);
        iv.setPadding(pad, pad, pad, pad);
        tile.addView(iv, new FrameLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36)));
        return tile;
    }

    private View pkgRow(String name, String subtitle, String actionLabel, int actionKind,
                        Runnable onAction, Runnable onLongPress) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        row.setMinimumHeight(Ui.dp(this, 48));
        int tileBg;
        int tileFg;
        int btnBg;
        int btnFg;
        switch (actionKind) {
            case ACT_UNINSTALL:
            case ACT_DONE:
                tileBg = greenSoft();
                tileFg = Ui.GREEN;
                btnBg = actionKind == ACT_UNINSTALL ? Ui.RED_SOFT : greenSoft();
                btnFg = actionKind == ACT_UNINSTALL ? Ui.RED : Ui.GREEN;
                break;
            case ACT_UNSUPPORTED:
                tileBg = Ui.BORDER;
                tileFg = Ui.MUTED;
                btnBg = Ui.BORDER;
                btnFg = Ui.MUTED;
                break;
            case ACT_BUILTIN:
                tileBg = Ui.BLUE_SOFT;
                tileFg = Ui.BLUE_DARK;
                btnBg = Ui.BLUE_SOFT;
                btnFg = Ui.BLUE_DARK;
                break;
            default:
                tileBg = Ui.BLUE_SOFT;
                tileFg = Ui.BLUE_DARK;
                btnBg = Ui.BLUE;
                btnFg = 0xFFFFFFFF;
                break;
        }
        row.addView(tile(R.drawable.ic_package, tileBg, tileFg),
                Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        row.addView(Ui.spacer(this, 10, 1));
        LinearLayout texts = Ui.col(this);
        TextView title = Ui.text(this, name, 14, Ui.TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(title);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = Ui.text(this, subtitle, 12, Ui.MUTED, false);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.topMargin = Ui.dp(this, 2);
            texts.addView(sub, sp);
        }
        row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(Ui.spacer(this, 8, 1));
        TextView btn = Ui.text(this, actionLabel, 12, btnFg, true);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setMinWidth(Ui.dp(this, 60));
        btn.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));
        btn.setMinHeight(Ui.dp(this, 38));
        btn.setBackground(Ui.bg(btnBg, 999, this));
        Ui.addRipple(btn, 999);
        btn.setClickable(true);
        Ui.pressable(btn);
        if (onAction != null) btn.setOnClickListener(v -> onAction.run());
        actionViews.add(btn);
        row.addView(btn);
        if (onLongPress != null) {
            Ui.addRipple(row, 0);
            row.setLongClickable(true);
            row.setOnLongClickListener(v -> {
                onLongPress.run();
                return true;
            });
        }
        return row;
    }

    private View emptyState(int iconRes, String title, String subtitle,
                            String actionLabel, Runnable action) {
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.flatBg(this));
        row.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
        row.addView(tile(iconRes, Ui.BLUE_SOFT, Ui.BLUE_DARK),
                Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        row.addView(Ui.spacer(this, 10, 1));
        LinearLayout texts = Ui.col(this);
        texts.addView(Ui.text(this, title, 14, Ui.TEXT, true));
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = Ui.text(this, subtitle, 12, Ui.MUTED, false);
            sub.setLineSpacing(0, 1.35f);
            LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.topMargin = Ui.dp(this, 4);
            texts.addView(sub, sp);
        }
        row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (actionLabel != null && action != null) {
            row.addView(Ui.spacer(this, 8, 1));
            TextView btn = Ui.button(this, actionLabel, false);
            btn.setTextSize(13);
            btn.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
            btn.setOnClickListener(v -> action.run());
            actionViews.add(btn);
            row.addView(btn);
        }
        return row;
    }

    private View sourceRow(int topMarginDp) {
        LinearLayout col = Ui.col(this);
        col.addView(Ui.text(this, "装包源（默认清华）", 12, Ui.MUTED, true));
        android.widget.HorizontalScrollView scroll =
                new android.widget.HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 2));
        for (String[] src : PipCore.SOURCES) {
            TextView chip = Ui.chip(this, src[1],
                    src[0].equals(core.sourceId()));
            chip.setOnClickListener(v -> switchSource(src[0]));
            actionViews.add(chip);
            if (row.getChildCount() > 0) row.addView(Ui.spacer(this, 8, 1));
            row.addView(chip);
        }
        scroll.addView(row);
        col.addView(scroll);
        LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, topMarginDp);
        p.bottomMargin = Ui.dp(this, 8);
        col.setLayoutParams(p);
        return col;
    }

    private void switchSource(String id) {
        if (busy) {
            Ui.notice(this, "正在处理，完成后可切换装包源");
            return;
        }
        if (core.sourceId().equals(id)) return;
        core.setSourceId(id);
        Ui.notice(this, "已切换到" + core.sourceName());
        setStatus("当前源：" + core.sourceName(), Ui.MUTED);
        render(false);
    }

    private void builtinNotice(String name) {
        Ui.notice(this, name + " 是内置库，随 App 预置，不能卸载");
    }

    private void unsupportedDialog(String name) {
        String alt = PipCore.nativeAlternative(name);
        Ui.showDialog(this, name + " 暂不支持",
                "这是原生包（带编译代码），运行时 pip 装不了，需要在打包 App 时预置。"
                        + "当前版本还没预置它。"
                        + (alt.isEmpty() ? "" : "\n\n" + alt),
                null, new String[]{"知道了"}, null, new Ui.DialogButton[]{null});
    }

    // ---------- tab: 库 ----------

    private void buildLibrary() {
        TextView check = Ui.button(this,
                checkingUpdates ? "检测中…" : "检测更新", false);
        check.setOnClickListener(v -> checkUpdates());
        LinearLayout.LayoutParams ckp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ckp.bottomMargin = Ui.dp(this, 12);
        list.addView(check, ckp);
        Map<String, String> installed = installedMap();
        List<String[]> userRows = new ArrayList<>();
        for (String[] row : core.listInstalled()) {
            if ("内置".equals(row[1])) continue;
            userRows.add(row);
        }
        list.addView(section("已安装", userRows.size(), true));
        if (userRows.isEmpty()) {
            list.addView(emptyState(R.drawable.ic_package, "还没有自己安装的包",
                    "到「快速安装」挑一个，或在「搜索库」里找。", null, null));
        } else {
            LinearLayout group = group();
            for (String[] row : userRows) {
                String name = row[0];
                String latest = latestMap.get(PipCore.normalize(name));
                boolean hasUpdate = PipCore.isNewer(latest, row[1]);
                String subtitle = (row[1].isEmpty() ? "已安装到本机"
                        : "版本 " + row[1])
                        + (latest == null ? ""
                                : hasUpdate ? " · 最新 " + latest + " 有更新"
                                : " · 已是最新");
                if (hasUpdate) {
                    addRow(group, pkgRow(name, subtitle, "更新", ACT_INSTALL,
                            () -> install(name, latest),
                            () -> installedMenu(name)));
                } else {
                    addRow(group, pkgRow(name, subtitle, "卸载", ACT_UNINSTALL,
                            () -> confirmUninstall(name),
                            () -> installedMenu(name)));
                }
            }
            list.addView(group);
        }
        list.addView(section("内置库", BUILTIN_ROWS.length, false));
        LinearLayout builtin = group();
        for (String[] row : BUILTIN_ROWS) {
            String name = row[0];
            String latest = latestMap.get(PipCore.normalize(name));
            String subtitle = row[1] + (latest == null ? ""
                    : " · 最新 " + latest + "（随 App 更新）");
            addRow(builtin, pkgRow(name, subtitle, "内置", ACT_BUILTIN,
                    () -> builtinNotice(name), null));
        }
        list.addView(builtin);
        list.addView(note("内置库随 App 预置、不能卸载；numpy、pillow、matplotlib 是原生包，"
                + "只能预置，运行时 pip 装不了。"));
    }

    /** Check PyPI latest versions for installed + builtin packages. */
    private void checkUpdates() {
        if (checkingUpdates) return;
        checkingUpdates = true;
        refreshAfterChange();
        exec.execute(() -> {
            List<String> names = new ArrayList<>();
            for (String[] row : core.listInstalled()) names.add(row[0]);
            int updates = 0;
            Map<String, String> found = new HashMap<>();
            for (String name : names) {
                try {
                    String latest = core.latestVersion(name);
                    if (!latest.isEmpty()) {
                        found.put(PipCore.normalize(name), latest);
                    }
                } catch (Exception ignored) {}
            }
            for (String[] row : core.listInstalled()) {
                if (PipCore.isNewer(found.get(PipCore.normalize(row[0])),
                        row[1])) updates++;
            }
            final int updateCount = updates;
            ui.post(() -> {
                checkingUpdates = false;
                latestMap.putAll(found);
                Ui.notice(this, found.isEmpty() ? "检测失败，检查网络"
                        : updateCount > 0 ? "有 " + updateCount + " 个包可更新"
                        : "检测完成");
                if (!isFinishing() && !isDestroyed()) refreshAfterChange();
            });
        });
    }

    private void installedMenu(String name) {
        Ui.showMenu(this, null, name, Arrays.asList(
                new Ui.MenuItem(R.drawable.ic_copy, "复制包名", () -> {
                    ClipboardManager cm = (ClipboardManager)
                            getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("package", name));
                        Ui.notice(this, "已复制 " + name);
                    }
                }),
                new Ui.MenuItem(R.drawable.ic_trash, "卸载", true,
                        () -> confirmUninstall(name))),
                Ui.dark);
    }

    // ---------- tab: 搜索库 ----------

    private void buildSearch() {
        list.addView(sourceRow(4));
        LinearLayout searchRow = Ui.row(this);
        LinearLayout field = Ui.row(this);
        field.setBackground(Ui.bg(Ui.TRACK, 10, this));
        field.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 8), 0);
        ImageView searchIcon = new ImageView(this);
        searchIcon.setImageResource(R.drawable.ic_search);
        searchIcon.setColorFilter(Ui.FAINT);
        field.addView(searchIcon, Ui.lp(Ui.dp(this, 20), Ui.dp(this, 20)));
        searchInput = new EditText(this);
        searchInput.setHint("输入包名，如 flask");
        searchInput.setText(searchText);
        if (!searchText.isEmpty()) searchInput.setSelection(searchText.length());
        searchInput.setSingleLine(true);
        searchInput.setTextSize(15);
        searchInput.setTextColor(Ui.TEXT);
        searchInput.setHintTextColor(Ui.FAINT);
        searchInput.setBackground(null);
        searchInput.setPadding(Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 10));
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE) {
                doSearch();
                return true;
            }
            return false;
        });
        field.addView(searchInput, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        searchRow.addView(field, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        searchRow.addView(Ui.spacer(this, 8, 1));
        TextView searchBtn = Ui.button(this, "搜索", true);
        searchBtn.setOnClickListener(v -> doSearch());
        actionViews.add(searchBtn);
        searchRow.addView(searchBtn);
        LinearLayout.LayoutParams rp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.bottomMargin = Ui.dp(this, 8);
        searchRow.setLayoutParams(rp);
        list.addView(searchRow);
        list.addView(note("按包名搜索 PyPI，简介来自 PyPI；下载安装走当前源（"
                + core.sourceName() + "）。"));

        if (searchError != null) {
            list.addView(emptyState(R.drawable.ic_info, "搜索失败", searchError,
                    "重试", this::doSearch));
            return;
        }
        if (searchResults == null) {
            list.addView(emptyState(R.drawable.ic_search, "搜索 PyPI 库",
                    "输入包名，如 flask、beautifulsoup4。", null, null));
            return;
        }
        if (searchResults.isEmpty()) {
            list.addView(emptyState(R.drawable.ic_search, "没找到「" + searchedQuery + "」",
                    "检查拼写；知道完整包名也可以到「安装」页直接装。", null, null));
            return;
        }
        Map<String, String> installed = installedMap();
        list.addView(section("搜索结果", searchResults.size(), false));
        LinearLayout group = group();
        for (String[] row : searchResults) {
            String name = row[0];
            String version = row[1];
            String summary = row[2].isEmpty() ? "暂无简介" : row[2];
            String subtitle = (version.isEmpty() ? "" : "版本 " + version + " · ") + summary;
            boolean noPure = "0".equals(row[3]);
            if (noPure) subtitle += " · 无纯 Python 包";
            if (isBuiltin(name)) {
                addRow(group, pkgRow(name, subtitle, "内置", ACT_BUILTIN,
                        () -> builtinNotice(name), null));
            } else if (installed.containsKey(PipCore.normalize(name))) {
                addRow(group, pkgRow(name, subtitle, "已装", ACT_DONE,
                        () -> Ui.notice(this, name + " 已安装到本机"), null));
            } else if (noPure || isUnsupported(name)) {
                addRow(group, pkgRow(name, subtitle, "暂不支持", ACT_UNSUPPORTED,
                        () -> unsupportedDialog(name), null));
            } else {
                addRow(group, pkgRow(name, subtitle, "安装", ACT_INSTALL,
                        () -> install(name, null), null));
            }
        }
        list.addView(group);
    }

    private void doSearch() {
        saveInputs();
        String q = searchText.trim();
        if (q.isEmpty()) {
            Ui.notice(this, "先输入包名");
            return;
        }
        if (busy) return;
        hideKeyboard();
        searchedQuery = q;
        setBusy(true, "正在搜索 " + q + "…");
        exec.execute(() -> {
            try {
                List<String[]> rows = core.search(q, 20);
                searchResults = rows;
                searchError = null;
                setBusy(false, rows.isEmpty() ? "没找到「" + q + "」"
                        : "找到 " + rows.size() + " 个结果");
            } catch (Exception e) {
                String msg = PipCore.friendlyError(e);
                searchResults = null;
                searchError = msg + "。检查网络后重试，或切换装包源。";
                setBusy(false, "");
                setStatus("搜索失败：" + msg, Ui.RED);
            }
            ui.post(() -> {
                if (!isFinishing() && !isDestroyed() && currentTab == TAB_SEARCH) {
                    render(false);
                }
            });
        });
    }

    // ---------- tab: 安装 ----------

    private void buildInstall() {
        LinearLayout form = Ui.col(this);
        form.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 4));
        form.addView(Ui.text(this, "库名称", 12, Ui.MUTED, true));
        installNameInput = Ui.input(this, "如 flask", installNameText);
        installNameInput.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        LinearLayout.LayoutParams np = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        np.topMargin = Ui.dp(this, 8);
        form.addView(installNameInput, np);
        TextView versionLabel = Ui.text(this, "版本（可选）", 12, Ui.MUTED, true);
        LinearLayout.LayoutParams vlp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = Ui.dp(this, 12);
        form.addView(versionLabel, vlp);
        installVersionInput = Ui.input(this, "留空装最新版，如 3.0.3", installVersionText);
        installVersionInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        installVersionInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submitInstall();
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams vp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        vp.topMargin = Ui.dp(this, 8);
        form.addView(installVersionInput, vp);
        form.addView(sourceRow(14));
        TextView url = Ui.text(this, core.sourceUrl(), 12, Ui.FAINT, false);
        url.setSingleLine(true);
        url.setEllipsize(TextUtils.TruncateAt.END);
        form.addView(url);
        TextView installBtn = Ui.button(this, "安装", true);
        installBtn.setOnClickListener(v -> submitInstall());
        actionViews.add(installBtn);
        LinearLayout.LayoutParams bp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = Ui.dp(this, 12);
        form.addView(installBtn, bp);
        LinearLayout.LayoutParams fp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        fp.topMargin = Ui.dp(this, 4);
        fp.bottomMargin = Ui.dp(this, 12);
        form.setLayoutParams(fp);
        list.addView(form);
        list.addView(note("只支持纯 Python 包；原生包没有可用 wheel 时会明确提示暂不支持，"
                + "不会假装装上。"));

        if (!logLines.isEmpty()) {
            LinearLayout logBox = Ui.col(this);
            logBox.setBackground(Ui.flatBg(this));
            logBox.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
            LinearLayout header = Ui.row(this);
            header.addView(Ui.text(this, "安装日志", 13, Ui.TEXT, true));
            View flex = new View(this);
            header.addView(flex, Ui.lp(0, 1, 1));
            TextView clear = Ui.textBtn(this, "清空", "清空安装日志");
            clear.setOnClickListener(v -> {
                logLines.clear();
                render(false);
            });
            header.addView(clear);
            logBox.addView(header);
            logView = Ui.text(this, TextUtils.join("\n", logLines), 12, Ui.MUTED, false);
            logView.setTypeface(Typeface.MONOSPACE);
            logView.setLineSpacing(0, 1.35f);
            logView.setTextIsSelectable(true);
            LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Ui.dp(this, 8);
            logBox.addView(logView, lp);
            LinearLayout.LayoutParams cp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.topMargin = Ui.dp(this, 8);
            cp.bottomMargin = Ui.dp(this, 4);
            logBox.setLayoutParams(cp);
            list.addView(logBox);
        }
    }

    private void submitInstall() {
        saveInputs();
        String name = installNameText.trim();
        String version = installVersionText.trim();
        int eq = name.indexOf("==");
        if (eq > 0) {
            if (version.isEmpty()) version = name.substring(eq + 2).trim();
            name = name.substring(0, eq).trim();
        }
        if (name.isEmpty()) {
            Ui.notice(this, "先输入库名称");
            return;
        }
        if (!name.matches("[A-Za-z0-9][A-Za-z0-9_.\\-]*(\\[[A-Za-z0-9_,.\\-]+\\])?")) {
            Ui.notice(this, "库名称格式不对，只填包名，如 flask");
            return;
        }
        if (!version.isEmpty() && !version.matches("[A-Za-z0-9][A-Za-z0-9.!+*\\-]*")) {
            Ui.notice(this, "版本号格式不对，如 3.0.3");
            return;
        }
        hideKeyboard();
        install(name, version.isEmpty() ? null : version);
    }

    // ---------- tab: 快速安装 ----------

    private void buildQuick() {
        list.addView(note("安装走当前源：" + core.sourceName()
                + "。已装和内置的库会直接标出来。"));
        Map<String, String> installed = installedMap();
        list.addView(section("常用库 · 纯 Python", QUICK_PURE.length, true));
        LinearLayout pure = group();
        for (String[] row : QUICK_PURE) {
            String name = row[0];
            if (installed.containsKey(PipCore.normalize(name))) {
                String ver = installed.get(PipCore.normalize(name));
                String subtitle = row[1] + (ver == null || ver.isEmpty() ? "" : " · 版本 " + ver);
                addRow(pure, pkgRow(name, subtitle, "已装", ACT_DONE,
                        () -> Ui.notice(this, name + " 已安装到本机"), null));
            } else {
                addRow(pure, pkgRow(name, row[1], "安装", ACT_INSTALL,
                        () -> install(name, null), null));
            }
        }
        list.addView(pure);
        list.addView(section("已预置 · 内置", BUILTIN_ROWS.length, false));
        LinearLayout builtin = group();
        for (String[] row : BUILTIN_ROWS) {
            String name = row[0];
            addRow(builtin, pkgRow(name, row[1], "内置", ACT_BUILTIN,
                    () -> builtinNotice(name), null));
        }
        list.addView(builtin);
        list.addView(section("暂不支持 · 原生包", QUICK_UNSUPPORTED.length, false));
        LinearLayout unsupported = group();
        for (String[] row : QUICK_UNSUPPORTED) {
            String name = row[0];
            addRow(unsupported, pkgRow(name, row[1] + " · 需预置，下一版考虑",
                    "暂不支持", ACT_UNSUPPORTED, () -> unsupportedDialog(name), null));
        }
        list.addView(unsupported);
    }

    // ---------- install / uninstall ----------

    private void install(String name, String version) {
        if (busy) {
            Ui.notice(this, "正在处理，稍等一下");
            return;
        }
        if (isBuiltin(name)) {
            Ui.showDialog(this, name + " 是内置库",
                    "已随 App 预置，可直接 import，不需要安装，也不能改版本。",
                    null, new String[]{"知道了"}, null, new Ui.DialogButton[]{null});
            return;
        }
        if (isUnsupported(name)) {
            unsupportedDialog(name);
            return;
        }
        setBusy(true, "正在安装 " + name + "…");
        appendLog("开始安装 " + name + (version == null ? "" : " " + version)
                + " · " + core.sourceName());
        exec.execute(() -> {
            try {
                List<String> notes = core.install(name, version, msg -> {
                    setBusy(true, msg);
                    appendLog(msg);
                });
                List<String> warnings = new ArrayList<>();
                String already = null;
                for (String note : notes) {
                    appendLog(note);
                    if (note.contains("已跳过") || note.contains("安装失败")) warnings.add(note);
                    if (note.contains("已随 App 预置") || note.endsWith(" 已安装")) already = note;
                }
                setBusy(false, already != null ? already
                        : name + " 安装完成，重新运行代码即可 import");
                ui.post(this::refreshAfterChange);
                if (!warnings.isEmpty()) {
                    ui.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        Ui.showDialog(this, "安装完成，有提示",
                                TextUtils.join("\n", warnings), null,
                                new String[]{"知道了"}, null, new Ui.DialogButton[]{null});
                    });
                }
            } catch (Exception e) {
                String msg = PipCore.friendlyError(e);
                appendLog("失败：" + msg);
                setBusy(false, "");
                setStatus("安装失败：" + msg, Ui.RED);
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    boolean nativePkg = msg.contains("暂不支持") || msg.contains("没有纯 Python");
                    String body = nativePkg
                            ? msg + (msg.contains("替代：") ? ""
                                    : "\n\n这类原生包只能在打包 App 时预置，当前版本还没有预置它。")
                            : msg;
                    if (core.useMirror() && !nativePkg) {
                        Ui.showDialog(this, "安装失败", body, null,
                                new String[]{"关闭", "切官方源重试"}, null,
                                new Ui.DialogButton[]{null, () -> {
                                    core.setUseMirror(false);
                                    Ui.notice(this, "已切换到官方源，正在重试");
                                    render(false);
                                    install(name, version);
                                }});
                    } else {
                        Ui.showDialog(this, "安装失败", body, null,
                                new String[]{"知道了"}, null, new Ui.DialogButton[]{null});
                    }
                });
            }
        });
    }

    private void confirmUninstall(String name) {
        if (busy) {
            Ui.notice(this, "正在处理，稍等一下");
            return;
        }
        Ui.showDialog(this, "卸载 " + name + "？",
                "将删除它安装到本机的文件和 dist-info，之后 import 会找不到它。",
                null, new String[]{"取消", "卸载"}, new boolean[]{false, true},
                new Ui.DialogButton[]{null, () -> uninstall(name)});
    }

    private void uninstall(String name) {
        if (busy) return;
        setBusy(true, "正在卸载 " + name + "…");
        exec.execute(() -> {
            boolean removed = core.uninstall(name);
            appendLog(removed ? "已卸载 " + name : name + " 未安装");
            setBusy(false, removed ? "已卸载 " + name : name + " 未安装");
            ui.post(this::refreshAfterChange);
        });
    }

    private void refreshAfterChange() {
        if (isFinishing() || isDestroyed()) return;
        if (currentTab == TAB_INSTALL) {
            if (logView != null) {
                logView.setText(TextUtils.join("\n", logLines));
            } else {
                render(false);
            }
        } else {
            render(false);
        }
    }

    // ---------- status / log / busy ----------

    private void setBusy(boolean b, String msg) {
        busy = b;
        ui.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            progress.setVisibility(b ? View.VISIBLE : View.INVISIBLE);
            boolean done = !b && msg != null && !msg.isEmpty();
            status.setTextColor(done ? Ui.GREEN : Ui.MUTED);
            status.setText(msg == null ? "" : msg);
            status.setContentDescription(msg == null ? "" : msg);
            applyBusy();
        });
    }

    private void setStatus(String msg, int color) {
        ui.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            status.setTextColor(color);
            status.setText(msg);
            status.setContentDescription(msg);
        });
    }

    private void applyBusy() {
        for (View v : actionViews) {
            v.setEnabled(!busy);
            v.setAlpha(busy ? 0.55f : 1f);
        }
    }

    private void appendLog(String line) {
        ui.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            int last = logLines.size() - 1;
            if (line.startsWith("下载 ") && last >= 0
                    && logLines.get(last).startsWith("下载 ")) {
                logLines.set(last, line);
            } else {
                logLines.add(line);
                while (logLines.size() > 200) logLines.remove(0);
            }
            if (logView != null) {
                logView.setText(TextUtils.join("\n", logLines));
            } else if (currentTab == TAB_INSTALL) {
                render(false);
            }
        });
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        if (focus == null) return;
        InputMethodManager imm = (InputMethodManager)
                getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
    }

    @Override
    protected void onDestroy() {
        exec.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.recreateIfThemeStale(this);
    }
}
