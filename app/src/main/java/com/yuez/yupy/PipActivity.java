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
    private static final int TAB_PACKS = 4;
    private static final String[] TAB_LABELS = {"库", "搜索", "安装", "快速", "方案"};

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
            {"flask", "Web 框架 · 已预置，可直接 import"},
            {"markupsafe", "模板转义 · 原生包已预置"},
    };

    // The other 19 of the 27 prebuilt packages (PipCore.BUILTIN,
    // same count as the About page): dependencies of the common
    // eight. Listed in full behind 查看全部 so the inventory is
    // complete; read-only rows (disabling a dependency would
    // break its parent, restore still offered if disabled).
    private static final String[][] BUILTIN_DEP_ROWS = {
            {"urllib3", "requests 的依赖 · HTTP 连接池"},
            {"certifi", "requests 的依赖 · CA 证书"},
            {"charset-normalizer", "requests 的依赖 · 编码检测"},
            {"idna", "requests 的依赖 · 国际化域名"},
            {"jinja2", "flask 的依赖 · 模板引擎"},
            {"werkzeug", "flask 的依赖 · WSGI 工具"},
            {"itsdangerous", "flask 的依赖 · 签名序列化"},
            {"blinker", "flask 的依赖 · 信号"},
            {"click", "flask 的依赖 · 命令行"},
            {"contourpy", "matplotlib 的依赖 · 等高线"},
            {"cycler", "matplotlib 的依赖 · 样式循环"},
            {"fonttools", "matplotlib 的依赖 · 字体"},
            {"kiwisolver", "matplotlib 的依赖 · 布局求解"},
            {"packaging", "matplotlib 的依赖 · 版本解析"},
            {"pyparsing", "matplotlib 的依赖 · 解析"},
            {"python-dateutil", "matplotlib 的依赖 · 日期"},
            {"tzdata", "时区数据"},
            {"six", "兼容工具库"},
            {"pytz", "时区库"},
    };

    private static final String[][] QUICK_PURE = {
            {"beautifulsoup4", "HTML 解析 · import bs4"},
            {"django", "Web 框架（全功能）"},
            {"sympy", "符号计算"},
            {"openpyxl", "读写 Excel"},
            {"httpx", "现代 HTTP 客户端"},
            {"rich", "漂亮的终端输出"},
            {"pytest", "单元测试"},
    };

    private static final String[][] QUICK_UNSUPPORTED = {
            {"scipy", "科学计算"},
            {"scikit-learn", "机器学习"},
            {"opencv-python", "计算机视觉"},
            {"pygame", "游戏开发"},
    };

    private static final Set<String> UNSUPPORTED_KEYS = new HashSet<>(Arrays.asList(
            "scipy", "scikit-learn", "opencv-python", "pygame"));

    private PipCore core;
    private LinearLayout list;
    private TextView status;
    private ProgressBar progress;
    private final List<TextView> tabViews = new ArrayList<>();
    private final List<View> actionViews = new ArrayList<>();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Ui.safeExec();
    private volatile boolean busy;
    private int currentTab = TAB_LIBRARY;
    private final Map<String, String> latestMap = new HashMap<>();
    private boolean checkingUpdates;
    private boolean builtinExpanded;
    private boolean builtinAllExpanded;
    private boolean githubExpanded;
    private String packFilter = "";
    private EditText packFilterInput;
    private List<String[]> installedCache;
    private List<String[]> installedMapFor;
    private Map<String, String> installedMapCache;
    private int refreshGen;
    private final Runnable packFilterTask = () -> {
        if (isFinishing() || isDestroyed()
                || currentTab != TAB_PACKS) return;
        render(false);
        if (packFilterInput != null) {
            packFilterInput.requestFocus();
            packFilterInput.setSelection(
                    packFilterInput.getText().length());
        }
    };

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
    private TextView sourceView;
    private LinearLayout statusRow;

    private static int greenSoft() { return Ui.dark ? 0xFF1E3329 : 0xFFE7F5EE; }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        core = new PipCore(this);
        buildUi();
        // First paint must not wait on disk scans (installed
        // list, pack meta, disabled builtins): show the shell,
        // warm the caches off-thread, then render once.
        list.addView(note("正在读取已安装的库…"));
        exec.execute(() -> {
            List<String[]> rows = core.listInstalled();
            core.disabledBuiltins();
            core.loadPackMeta();
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                installedCache = rows;
                render(false);
            });
        });
    }

    private void buildUi() {
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        LinearLayout pipBar = Ui.topBar(this, "Pip",
                "Python " + BuildConfig.PY_VERSION + " · 当前源：" + core.sourceName(), true);
        // Subtitle slot of the top bar carries the current source.
        LinearLayout pipTitles = (LinearLayout) pipBar.getChildAt(1);
        sourceView = (TextView) pipTitles.getChildAt(1);
        root.addView(pipBar, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));

        LinearLayout segments = Ui.row(this);
        segments.setBackground(null);
        int segPad = Ui.dp(this, 4);
        segments.setPadding(segPad, 0, segPad, 0);
        for (int i = 0; i < TAB_LABELS.length; i++) {
            final int tab = i;
            TextView seg = Ui.text(this, TAB_LABELS[i], 14, Ui.BLUE_DARK, true);
            seg.setGravity(Gravity.CENTER);
            seg.setMaxLines(2);
            seg.setEllipsize(android.text.TextUtils.TruncateAt.END);
            seg.setContentDescription(TAB_LABELS[i]);
            seg.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
            seg.setMinHeight(Ui.dp(this, 44));
            Ui.addRipple(seg, Ui.R_SELECT);
            seg.setClickable(true);
            seg.setOnClickListener(v -> switchTab(tab));
            tabViews.add(seg);
            segments.addView(seg, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        LinearLayout.LayoutParams segLp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.setMargins(Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 6), Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 2));
        root.addView(segments, segLp);
        updateTabs();

        statusRow = Ui.row(this);
        statusRow.setPadding(Ui.dp(this, Ui.PAGE_PAD), 0, Ui.dp(this, Ui.PAGE_PAD), 0);
        progress = new ProgressBar(this);
        progress.setVisibility(View.INVISIBLE);
        progress.setIndeterminateTintList(ColorStateList.valueOf(Ui.BLUE));
        statusRow.addView(progress, Ui.lp(Ui.dp(this, 18), Ui.dp(this, 18)));
        statusRow.addView(Ui.spacer(this, 8, 1));
        status = Ui.text(this, "", 12, Ui.MUTED, false);
        status.setMaxLines(2);
        status.setEllipsize(TextUtils.TruncateAt.END);
        statusRow.addView(status, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        statusRow.setMinimumHeight(Ui.dp(this, 28));
        statusRow.setVisibility(View.GONE);
        statusRow.setClickable(true);
        statusRow.setOnClickListener(v -> {
            CharSequence full = status.getContentDescription();
            if (full != null && full.length() > 0) {
                Ui.showInfoDialog(this, "完整状态", full.toString());
            }
        });
        root.addView(statusRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 28)));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        list = Ui.col(this);
        list.setPadding(Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 2), Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 24));
        scroll.addView(list);
        root.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        Ui.safeBottom(root);
    }

    private void updateTabs() {
        for (int i = 0; i < tabViews.size(); i++) {
            TextView seg = tabViews.get(i);
            boolean active = i == currentTab;
            seg.setBackground(active ? Ui.tabUnderline(this) : null);
            seg.setTextColor(active ? Ui.BLUE : Ui.MUTED);
            seg.setTypeface(active
                    ? android.graphics.Typeface.DEFAULT_BOLD
                    : android.graphics.Typeface.DEFAULT);
        }
    }

    private void switchTab(int tab) {
        if (tab == currentTab) return;
        currentTab = tab;
        if (!busy) setStatus("", Ui.MUTED);
        updateTabs();
        render(true);
        Ui.smoothShow(list);
    }

    private void render(boolean animate) {
        saveInputs();
        list.removeAllViews();
        actionViews.clear();
        logView = null;
        // One stat snapshot per render: row builders ask
        // packProvides/isPackInstalled/isUserInstalled/
        // isBuiltinDisabled per row, and each ask used to
        // re-stat the same meta files. The snapshot ends with
        // the build, so click handlers still see fresh state.
        PipCore.beginStatSnapshot();
        try {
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
                case TAB_PACKS:
                    buildPacks();
                    break;
                default:
                    buildLibrary();
                    break;
            }
        } finally {
            PipCore.endStatSnapshot();
        }
        applyBusy();
        if (animate) Ui.enterChildren(list, 6);
    }

    private void saveInputs() {
        if (searchInput != null) searchText = searchInput.getText().toString();
        if (installNameInput != null) installNameText = installNameInput.getText().toString();
        if (installVersionInput != null) {
            installVersionText = installVersionInput.getText().toString();
        }
    }

    // ---------- shared pieces ----------

    private List<String[]> installedRows() {
        if (installedCache == null) installedCache = core.listInstalled();
        return installedCache;
    }

    private Map<String, String> installedMap() {
        // Keyed by the installed-rows list identity: the cache
        // list is only ever replaced wholesale (never mutated),
        // so a new list automatically invalidates the map.
        // Callers only read the map.
        List<String[]> rows = installedRows();
        if (installedMapCache != null && installedMapFor == rows) {
            return installedMapCache;
        }
        Map<String, String> map = new HashMap<>();
        for (String[] row : rows) {
            if ("内置".equals(row[1])) continue;
            map.put(PipCore.normalize(row[0]), row[1]);
        }
        installedMapFor = rows;
        installedMapCache = map;
        return map;
    }

    private boolean isBuiltin(String name) {
        return PipCore.BUILTIN.contains(PipCore.normalize(name))
                && !core.isBuiltinDisabled(name);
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
            TextView countView = Ui.text(this, String.valueOf(count), 12, Ui.MUTED, true);
        countView.setGravity(Gravity.CENTER);
        countView.setPadding(Ui.dp(this, 7), Ui.dp(this, 2), Ui.dp(this, 7), Ui.dp(this, 2));
        countView.setBackground(Ui.bgStrokeWidth(Ui.panelColor(), Ui.panelBorder(), 6, 1.5f, this));
        row.addView(countView);
        }
        LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, first ? 6 : 14);
        p.bottomMargin = Ui.dp(this, 4);
        row.setLayoutParams(p);
        return row;
    }

    private View note(String text) {
        TextView t = Ui.text(this, text, 12, Ui.MUTED, false);
        t.setLineSpacing(0, 1.35f);
        LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, 6);
        p.bottomMargin = Ui.dp(this, 8);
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
            p.setMarginStart(Ui.dp(this, 46));
            divider.setLayoutParams(p);
            group.addView(divider);
        }
        group.addView(row);
    }

    private FrameLayout tile(int iconRes, int bgColor, int fgColor) {
        FrameLayout tile = new FrameLayout(this);
        tile.setBackground(null);
        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        iv.setColorFilter(fgColor);
        int pad = Ui.dp(this, 6);
        iv.setPadding(pad, pad, pad, pad);
        tile.addView(iv, new FrameLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36)));
        return tile;
    }

    private View pkgRow(String name, String subtitle, String actionLabel, int actionKind,
                        Runnable onAction, Runnable onLongPress) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 5), 0, Ui.dp(this, 5));
        row.setMinimumHeight(Ui.dp(this, 52));
        int tileBg;
        int tileFg;
        int btnBg;
        int btnFg;
        switch (actionKind) {
            case ACT_UNINSTALL:
            case ACT_DONE:
                tileBg = greenSoft();
                tileFg = Ui.GREEN;
                btnBg = greenSoft();
                // Uninstall/delete in clear soft red (Yue: brighten
                // it) — FAINT grey was near-invisible.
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
                // Flat text button (no filled background): white
                // text was invisible on the page background.
                btnFg = Ui.BLUE_DARK;
                break;
        }
        row.addView(tile(R.drawable.ic_package, tileBg, tileFg),
                Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        row.addView(Ui.spacer(this, 10, 1));
        LinearLayout texts = Ui.col(this);
        TextView title = Ui.rawText(this, name, 14, Ui.TEXT, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(title);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = Ui.text(this, subtitle, 12, Ui.MUTED, false);
            sub.setMaxLines(2);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.topMargin = Ui.dp(this, 1);
            texts.addView(sub, sp);
        }
        row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(Ui.spacer(this, 8, 1));
        TextView btn = Ui.text(this, actionLabel, 12, btnFg, true);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setMinWidth(Ui.dp(this, 48));
        btn.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));
        btn.setMinHeight(Ui.dp(this, 44));
        btn.setBackground(Ui.bgStrokeWidth(Ui.panelColor(), Ui.panelBorder(), 8, 1.5f, this));
        Ui.addRipple(btn, 8);
        btn.setClickable(true);
        Ui.pressable(btn);
        if (onAction != null) btn.setOnClickListener(v -> onAction.run());
        actionViews.add(btn);
        row.addView(btn);
        Object rowClick = row.getTag();
        if (rowClick instanceof Runnable) {
            Ui.addRipple(row, 0);
            row.setClickable(true);
            row.setOnClickListener(v -> ((Runnable) rowClick).run());
        }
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
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(this, 44));
        row.addView(Ui.text(this, "装包源", 13, Ui.MUTED, true));
        row.addView(Ui.spacer(this, 10, 1));
        TextView cur = Ui.text(this, core.sourceName() + "  ›", 14, Ui.TEXT, true);
        cur.setSingleLine(true);
        row.addView(cur, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Ui.addRipple(row, Ui.R_SELECT);
        row.setClickable(true);
        Ui.pressable(row);
        row.setContentDescription("切换装包源，当前" + core.sourceName());
        row.setOnClickListener(v -> {
            List<Ui.MenuItem> items = new ArrayList<>();
            for (String[] src : PipCore.SOURCES) {
                boolean active = src[0].equals(core.sourceId());
                items.add(new Ui.MenuItem(
                        active ? R.drawable.ic_check : R.drawable.ic_package,
                        src[1] + (active ? "（当前）" : ""),
                        () -> switchSource(src[0])));
            }
            Ui.showMenu(this, row, "装包源", items, Ui.dark);
        });
        actionViews.add(row);
        LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, topMarginDp);
        p.bottomMargin = Ui.dp(this, 4);
        row.setLayoutParams(p);
        return row;
    }

    private void switchSource(String id) {
        if (busy) {
            Ui.notice(this, "正在处理，完成后可切换装包源");
            return;
        }
        if (core.sourceId().equals(id)) return;
        core.setSourceId(id);
        Ui.notice(this, "已切换到" + core.sourceName());
        if (sourceView != null) {
            sourceView.setText("Python " + BuildConfig.PY_VERSION + " · 当前源：" + core.sourceName());
        }
        render(false);
    }

    private void builtinNotice(String name) {
        Ui.notice(this, name + " 是内置库，可在「库」页禁用/恢复");
    }

    private void confirmDisableBuiltin(String name) {
        Ui.showDialog(this, "禁用内置库 " + name,
                "禁用后 import " + name + " 会失败，"
                        + "随时可在「库」页恢复。依赖它的库也会受影响。",
                null, new String[]{"取消", "禁用"}, null,
                new Ui.DialogButton[]{null, () -> {
                    core.setBuiltinDisabled(name, true);
                    Ui.notice(this, name + " 已禁用，可恢复");
                    refreshAfterChange();
                }});
    }

    private void unsupportedDialog(String name) {
        String alt = PipCore.nativeAlternative(name);
        Ui.showDialog(this, name + " 暂不支持",
                "这是原生包（带编译代码），运行时 pip 装不了，需要在打包 App 时预置。"
                        + "当前版本还没预置它。"
                        + (alt.isEmpty() ? "" : "\n\n" + alt),
                null, new String[]{"知道了"}, null, new Ui.DialogButton[]{null});
    }

    private View collapseHeader(String title, int count, boolean expanded,
                                Runnable toggle) {
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(this, 44));
        row.addView(Ui.text(this, title, 13, Ui.MUTED, true));
        if (count >= 0) {
            row.addView(Ui.spacer(this, 6, 1));
            TextView countView = Ui.text(this, String.valueOf(count), 12, Ui.MUTED, true);
            countView.setGravity(Gravity.CENTER);
            countView.setPadding(Ui.dp(this, 7), Ui.dp(this, 2), Ui.dp(this, 7), Ui.dp(this, 2));
            countView.setBackground(Ui.bgStrokeWidth(Ui.panelColor(), Ui.panelBorder(), 6, 1.5f, this));
            row.addView(countView);
        }
        View flex = new View(this);
        row.addView(flex, Ui.lp(0, 1, 1));
        TextView toggleLabel = Ui.text(this, expanded ? "收起 ‹" : "展开 ›", 13,
                Ui.BLUE_DARK, true);
        toggleLabel.setGravity(Gravity.CENTER);
        toggleLabel.setMinHeight(Ui.dp(this, 36));
        toggleLabel.setPaddingRelative(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));
        toggleLabel.setBackground(Ui.bgStrokeWidth(Ui.panelColor(), Ui.panelBorder(), 8, 1.5f, this));
        row.addView(toggleLabel);
        Ui.addRipple(row, Ui.R_SELECT);
        row.setClickable(true);
        Ui.pressable(row);
        row.setContentDescription(title + (expanded ? "，收起" : "，展开"));
        row.setOnClickListener(v -> toggle.run());
        LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, 14);
        p.bottomMargin = Ui.dp(this, 2);
        row.setLayoutParams(p);
        return row;
    }

    // ---------- tab: 库 ----------

    private void buildLibrary() {
        LinearLayout headRow = Ui.row(this);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        headRow.addView(Ui.text(this, "已安装的库", 15, Ui.TEXT, true),
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView check = Ui.textBtn(this,
                checkingUpdates ? "检测中…" : "检测更新", "检测已安装包更新");
        check.setOnClickListener(v -> checkUpdates());
        actionViews.add(check);
        TextView copyReq = Ui.textBtn(this, "复制清单",
                "复制自己安装的包为 requirements 清单");
        copyReq.setOnClickListener(v -> copyRequirements());
        actionViews.add(copyReq);
        headRow.addView(copyReq);
        headRow.addView(check);
        LinearLayout.LayoutParams ckp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ckp.topMargin = Ui.dp(this, 6);
        list.addView(headRow, ckp);
        Map<String, String> installed = installedMap();
        List<String[]> userRows = new ArrayList<>();
        for (String[] row : installedRows()) {
            if ("内置".equals(row[1]) || "已禁用".equals(row[1])) continue;
            userRows.add(row);
        }
        list.addView(section("自己安装", userRows.size(), true));
        if (userRows.isEmpty()) {
            list.addView(emptyState(R.drawable.ic_package, "还没有自己安装的包",
                    "去「快速」挑一个，或在「搜索」里找。", null, null));
        } else {
            LinearLayout group = group();
            for (String[] row : userRows) {
                String name = row[0];
                String latest = latestMap.get(PipCore.normalize(name));
                boolean packDep = core.packProvides(name)
                        && !core.isUserInstalled(name);
                boolean hasUpdate = core.canPipUpgrade(name)
                        && PipCore.isNewer(latest, row[1]);
                String subtitle = (row[1].isEmpty() ? "已安装到本机"
                        : "库包".equals(row[1]) ? "GitHub 库包已安装"
                        : "版本 " + row[1])
                        + (packDep ? " · 库包依赖，随库包更新"
                                : latest == null ? ""
                                : hasUpdate ? " · 最新 " + latest + " 有更新"
                                : " · 已是最新");
                if (hasUpdate) {
                    addRow(group, pkgRow(name, subtitle, "更新", ACT_INSTALL,
                            () -> install(name, latest),
                            () -> installedMenu(name)));
                } else if (packDep) {
                    addRow(group, pkgRow(name, subtitle, "随库包", ACT_DONE,
                            () -> Ui.notice(this, name
                                    + " 是库包带入的原生依赖，随库包更新，不能单独升级"),
                            null));
                } else {
                    addRow(group, pkgRow(name, subtitle, "卸载", ACT_UNINSTALL,
                            () -> confirmUninstall(name),
                            () -> installedMenu(name)));
                }
            }
            list.addView(group);
        }
        list.addView(collapseHeader("常用内置",
                BUILTIN_ROWS.length,
                builtinExpanded, () -> {
                    builtinExpanded = !builtinExpanded;
                    render(false);
                }));
        if (builtinExpanded) {
        LinearLayout builtin = group();
        for (String[] row : BUILTIN_ROWS) {
            String name = row[0];
            boolean disabled = core.isBuiltinDisabled(name);
            String subtitle = disabled ? "已禁用，点恢复可用"
                    : row[1];
            if (disabled) {
                addRow(builtin, pkgRow(name, subtitle, "恢复", ACT_INSTALL,
                        () -> {
                            core.setBuiltinDisabled(name, false);
                            Ui.notice(this, name + " 已恢复");
                            refreshAfterChange();
                        }, null));
            } else {
                addRow(builtin, pkgRow(name, subtitle, "禁用", ACT_UNINSTALL,
                        () -> confirmDisableBuiltin(name), null));
            }
        }
        list.addView(builtin);
        }
        list.addView(collapseHeader("全部内置（含依赖）",
                BUILTIN_ROWS.length + BUILTIN_DEP_ROWS.length,
                builtinAllExpanded, () -> {
                    builtinAllExpanded = !builtinAllExpanded;
                    render(false);
                }));
        if (builtinAllExpanded) {
            LinearLayout deps = group();
            for (String[] row : BUILTIN_DEP_ROWS) {
                String name = row[0];
                boolean disabled = core.isBuiltinDisabled(name);
                if (disabled) {
                    addRow(deps, pkgRow(name,
                            "已禁用，点恢复可用", "恢复",
                            ACT_INSTALL, () -> {
                                core.setBuiltinDisabled(name, false);
                                Ui.notice(this, name + " 已恢复");
                                refreshAfterChange();
                            }, null));
                } else {
                    addRow(deps, pkgRow(name, row[1], "内置",
                            ACT_BUILTIN, () -> Ui.notice(this, name
                                    + " 是预置依赖，随 App 一起提供，"
                                    + "可直接 import"), null));
                }
            }
            list.addView(deps);
            list.addView(note("共 "
                    + (BUILTIN_ROWS.length + BUILTIN_DEP_ROWS.length)
                    + " 个预置包（常用 " + BUILTIN_ROWS.length
                    + " 个可禁用/恢复，依赖包只读展示）。"));
        }
        list.addView(note("禁用后 import 会失败，可随时恢复，不回收空间。"));
    }

    private void copyRequirements() {
        java.util.TreeMap<String, String> pkgs =
                new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String[] row : installedRows()) {
            if ("内置".equals(row[1]) || "已禁用".equals(row[1])
                    || "库包".equals(row[1]) || row[1].isEmpty()) continue;
            pkgs.putIfAbsent(PipCore.normalize(row[0]),
                    row[0] + "==" + row[1]);
        }
        if (pkgs.isEmpty()) {
            Ui.notice(this, "还没有自己安装的包可复制");
            return;
        }
        String text = String.join("\n", pkgs.values());
        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            Ui.notice(this, "复制失败，剪贴板不可用");
            return;
        }
        cm.setPrimaryClip(android.content.ClipData
                .newPlainText("requirements", text));
        Ui.notice(this, "已复制 " + pkgs.size()
                + " 个包的 requirements 清单");
    }

    /** Check PyPI latest versions for installed + builtin packages. */
    private void checkUpdates() {
        if (checkingUpdates) return;
        checkingUpdates = true;
        refreshAfterChange();
        exec.execute(() -> {
            List<String> names = new ArrayList<>();
            for (String[] row : core.listInstalled()) {
                // Builtin/pack rows never upgrade via PyPI: builtin
                // upgrades ship with the app, packs via GitHub.
                if ("内置".equals(row[1]) || "已禁用".equals(row[1])
                        || "库包".equals(row[1])) continue;
                if (!core.canPipUpgrade(row[0])) continue;
                names.add(row[0]);
            }
            int updates = 0;
            Map<String, String> found = new java.util.concurrent.ConcurrentHashMap<>();
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(4);
            java.util.List<java.util.concurrent.Future<?>> jobs = new ArrayList<>();
            for (String name : names) {
                jobs.add(pool.submit(() -> {
                    try {
                        String latest = core.latestVersion(name);
                        if (!latest.isEmpty()) {
                            found.put(PipCore.normalize(name), latest);
                        }
                    } catch (Exception ignored) {}
                }));
            }
            for (java.util.concurrent.Future<?> j : jobs) {
                try { j.get(); } catch (Exception ignored) {}
            }
            pool.shutdown();
            for (String[] row : core.listInstalled()) {
                if (!core.canPipUpgrade(row[0])) continue;
                if (PipCore.isNewer(found.get(PipCore.normalize(row[0])),
                        row[1])) updates++;
            }
            final int updateCount = updates;
            ui.post(() -> {
                checkingUpdates = false;
                latestMap.putAll(found);
                Ui.notice(this, names.isEmpty() ? "没有自己安装的包，内置库不检测更新"
                        : found.isEmpty() ? "检测失败，检查网络"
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
        field.setBackground(Ui.bgStroke(Ui.BG, Ui.BORDER, 12, this));
        field.setPaddingRelative(Ui.dp(this, 12), 0, Ui.dp(this, 8), 0);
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
        searchInput.setPaddingRelative(Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 10));
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE) {
                doSearch();
                return true;
            }
            return false;
        });
        searchInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                if (searchResults != null
                        && !s.toString().trim().equals(searchedQuery)) {
                    setStatus("搜索词已改，点「搜索」刷新结果", Ui.MUTED);
                }
            }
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
        if (searchError != null) {
            list.addView(emptyState(R.drawable.ic_info, "搜索失败", searchError,
                    "重试", this::doSearch));
            return;
        }
        if (searchResults == null) {
            list.addView(emptyState(R.drawable.ic_search, "搜索 PyPI 库",
                    "输入包名后点搜索。", null, null));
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
                String have = installed.get(PipCore.normalize(name));
                if (core.canPipUpgrade(name)
                        && PipCore.isNewer(version, have)) {
                    addRow(group, pkgRow(name,
                            subtitle + " · 已装 " + have + "，可更新",
                            "更新", ACT_INSTALL,
                            () -> install(name, version), null));
                } else {
                    addRow(group, pkgRow(name,
                            subtitle + (have == null || have.isEmpty()
                                    || "库包".equals(have) ? ""
                                    : " · 已装 " + have),
                            "已装", ACT_DONE,
                            () -> Ui.notice(this, core.packProvides(name)
                                    && !core.isUserInstalled(name)
                                    ? name + " 已随库包安装，随库包更新"
                                    : name + " 已安装到本机"), null));
                }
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
        installNameInput = Ui.input(this,
                "如 flask，或粘贴 requirements 清单", installNameText);
        installNameInput.setSingleLine(false);
        installNameInput.setMaxLines(4);
        installNameInput.setGravity(Gravity.TOP | Gravity.START);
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
        form.addView(sourceRow(10));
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
        list.addView(note("只装纯 Python 包，原生包会明确提示暂不支持。"));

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
            logView.setTypeface(Ui.typeface(this, true, false));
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
        String raw = installNameText.trim();
        String version = installVersionText.trim();
        // Paste-a-requirements: several name[==version] tokens
        // separated by lines/spaces/commas install in one go,
        // closing the loop with the library tab's copy list.
        // Strip whole-line and trailing comments first, so a pasted
        // requirements file with "# note" lines parses cleanly.
        StringBuilder cleaned = new StringBuilder();
        for (String line : raw.split("\n")) {
            int hash = line.indexOf('#');
            if (hash >= 0) line = line.substring(0, hash);
            cleaned.append(line).append('\n');
        }
        // Split pasted requirements without shredding specifiers:
        // flask>=2,<3 and markers (; sys_platform==...) stay whole.
        java.util.List<String> tokenList = new ArrayList<>();
        for (String line : cleaned.toString().split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            if (t.contains(";") || t.matches(".*[<>=!~].*")) {
                tokenList.add(t.replaceAll("\\s+", ""));
            } else {
                for (String tok : t.split("[\\s,]+")) {
                    if (!tok.isEmpty()) tokenList.add(tok);
                }
            }
        }
        String[] tokens = tokenList.toArray(new String[0]);
        java.util.List<String[]> batch = new ArrayList<>();
        java.util.List<String> invalid = new ArrayList<>();
        java.util.Map<String, Integer> seenAt = new java.util.HashMap<>();
        boolean batchMode = tokens.length > 1;
        if (batchMode) {
            if (!version.isEmpty()) {
                Ui.notice(this, "多包清单请把版本写在包名后，如 flask==3.0.3");
                return;
            }
            for (String tok : tokens) {
                if (tok.isEmpty()) continue;
                String n = tok, v = null;
                // Keep the whole spec in n (PipCore parses it);
                // validate name part + spec charset only.
                String namePart = tok.split("[<>=!~;\\[]")[0];
                if (!namePart.matches("[A-Za-z0-9][A-Za-z0-9_.\\-]*")
                        || !tok.matches("[A-Za-z0-9_.\\[\\],<>=!~;.'\"+*\\-]+")) {
                    // One bad line must not kill the whole batch.
                    invalid.add(tok);
                    continue;
                }
                String key = PipCore.normalize(n);
                if (seenAt.containsKey(key)) {
                    batch.set(seenAt.get(key), new String[]{n, v});
                } else {
                    seenAt.put(key, batch.size());
                    batch.add(new String[]{n, v});
                }
            }
            if (batch.size() > 1 || (batch.size() == 1 && !invalid.isEmpty())) {
                hideKeyboard();
                installBatch(batch, invalid);
                return;
            }
            if (batch.isEmpty() && !invalid.isEmpty()) {
                Ui.notice(this, "清单里这一项格式不对：" + invalid.get(0));
                return;
            }
            if (batch.size() == 1) raw = batch.get(0)[0]
                    + (batch.get(0)[1] == null ? "" : "==" + batch.get(0)[1]);
        }
        String name = raw.replaceAll("\\s+", "");
        int eq = name.indexOf("==");
        if (eq > 0 && !name.substring(eq + 2).contains("*")
                && !name.contains(";") && !name.contains(",")) {
            if (version.isEmpty()) version = name.substring(eq + 2).trim();
            name = name.substring(0, eq).trim();
        }
        if (name.isEmpty()) {
            Ui.notice(this, "先输入库名称");
            return;
        }
        String namePart = name.split("[<>=!~;\\[]")[0];
        if (!namePart.matches("[A-Za-z0-9][A-Za-z0-9_.\\-]*")
                || !name.matches("[A-Za-z0-9_.\\[\\],<>=!~;.'\"+*\\-]+")) {
            Ui.notice(this, "库名称格式不对，如 flask 或 flask>=2,<3");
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
        list.addView(sourceRow(4));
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
        list.addView(note("内置库在「库」页管理；scipy、opencv 等原生包暂不支持，"
                + "有库包的在「方案」里下载。"));
    }

    // ---------- tab: 方案（预制库包） ----------

    /** Preset packs: {name, description, packages...}. Builtin
     *  members (flask/markupsafe/numpy...) ship inside the App;
     *  the rest download on demand when the user installs a pack. */
    private static final String[][] PRESET_PACKS = {
            {"Web 开发", "flask 已内置，再补解析与 HTTP 客户端",
                    "flask", "beautifulsoup4", "httpx"},
            {"爬虫", "网页解析与请求",
                    "beautifulsoup4", "httpx", "fake-useragent"},
            {"数据处理", "numpy/matplotlib 已内置，pandas 在上方库包下载",
                    "openpyxl", "sympy"},
            {"文档办公", "读写 Excel、Word、PDF",
                    "openpyxl", "python-docx", "pypdf"},
            {"测试开发", "单元测试与漂亮终端输出",
                    "pytest", "rich"},
    };

    private final Map<String, Long> packSizes = new HashMap<>();
    private final Set<String> packSizeTried = new HashSet<>();

    private List<String[]> customPacks() {
        List<String[]> out = new ArrayList<>();
        try {
            String raw = getSharedPreferences("yupy", Context.MODE_PRIVATE)
                    .getString("pip_packs", "[]");
            org.json.JSONArray arr = new org.json.JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                org.json.JSONArray pkgs = o.optJSONArray("pkgs");
                List<String> row = new ArrayList<>();
                row.add(o.optString("name", "我的方案"));
                row.add("我的方案 · 长按编辑/删除");
                if (pkgs != null) {
                    for (int j = 0; j < pkgs.length(); j++) {
                        row.add(pkgs.optString(j, ""));
                    }
                }
                out.add(row.toArray(new String[0]));
            }
        } catch (Exception ignored) {}
        return out;
    }

    private void saveCustomPacks(List<String[]> packs) {
        try {
            org.json.JSONArray arr = new org.json.JSONArray();
            for (String[] pack : packs) {
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("name", pack[0]);
                org.json.JSONArray pkgs = new org.json.JSONArray();
                for (int i = 2; i < pack.length; i++) pkgs.put(pack[i]);
                o.put("pkgs", pkgs);
                arr.put(o);
            }
            getSharedPreferences("yupy", Context.MODE_PRIVATE).edit()
                    .putString("pip_packs", arr.toString()).apply();
        } catch (Exception ignored) {}
    }

    private static String fmtSize(long bytes) {
        if (bytes < 0) return "大小未知";
        if (bytes == 0) return "已内置 · 不占下载";
        if (bytes < 1024 * 1024) return "约 " + Math.max(1, bytes / 1024) + " KB";
        return String.format(java.util.Locale.US, "约 %.1f MB", bytes / 1048576.0);
    }

    private void fetchPackSizes(List<String[]> packs) {
        List<String[]> missing = new ArrayList<>();
        for (String[] pack : packs) {
            if (!packSizes.containsKey(pack[0]) && packSizeTried.add(pack[0])) {
                missing.add(pack);
            }
        }
        if (missing.isEmpty()) return;
        exec.execute(() -> {
            for (String[] pack : missing) {
                long total = 0;
                boolean unknown = false;
                for (int i = 2; i < pack.length; i++) {
                    try {
                        long size = core.pureWheelSize(pack[i]);
                        if (size < 0) unknown = true;
                        else total += size;
                    } catch (Exception e) {
                        unknown = true;
                    }
                }
                packSizes.put(pack[0], unknown && total == 0 ? -1L : total);
            }
            ui.post(() -> {
                if (!isFinishing() && !isDestroyed() && currentTab == TAB_PACKS) {
                    render(false);
                }
            });
        });
    }

    private void buildPacks() {
        list.addView(note("一组库一键装齐，内置的直接就绪，其余按需下载。"));
        if ("armeabi-v7a".equals(BuildConfig.APP_ABI)) {
            list.addView(note("32 位兼容版（Python 3.11）：GitHub 原生库包是 64 位"
                    + " Python 3.12 版，本版装不了，已隐藏；内置 numpy/pillow/"
                    + "matplotlib 可用，纯 Python 包在「安装」页正常装。"));
        }
        Map<String, String> installed = installedMap();
        int githubInstalled = 0;
        for (String[] pack : PipCore.GITHUB_PACKS) {
            if (core.isPackInstalled(pack[0])) githubInstalled++;
        }
        // Count inside the title text: the badge split the
        // fraction ("已装 0 /" + [49]) and read as broken.
        list.addView(collapseHeader("GitHub 库包 · 已装 " + githubInstalled
                        + " / " + PipCore.GITHUB_PACKS.length,
                -1, githubExpanded, () -> {
                    githubExpanded = !githubExpanded;
                    render(false);
                }));
        if (githubExpanded) {
            LinearLayout field = Ui.row(this);
            field.setGravity(Gravity.CENTER_VERTICAL);
            field.setBackground(Ui.bgStrokeWidth(Ui.panelColor(), Ui.panelBorder(), 10, 1.5f, this));
            field.setPaddingRelative(Ui.dp(this, 12), 0, Ui.dp(this, 8), 0);
            ImageView icon = new ImageView(this);
            icon.setImageResource(R.drawable.ic_search);
            icon.setColorFilter(Ui.FAINT);
            field.addView(icon, Ui.lp(Ui.dp(this, 20), Ui.dp(this, 20)));
            packFilterInput = new EditText(this);
            packFilterInput.setHint("筛选库包，如 pandas");
            packFilterInput.setText(packFilter);
            packFilterInput.setSelection(packFilter.length());
            packFilterInput.setSingleLine(true);
            packFilterInput.setTextSize(15);
            packFilterInput.setTextColor(Ui.TEXT);
            packFilterInput.setHintTextColor(Ui.FAINT);
            packFilterInput.setBackground(null);
            packFilterInput.setPaddingRelative(Ui.dp(this, 8), Ui.dp(this, 10),
                    Ui.dp(this, 4), Ui.dp(this, 10));
            packFilterInput.addTextChangedListener(
                    new android.text.TextWatcher() {
                        @Override public void beforeTextChanged(
                                CharSequence s, int a, int b, int c) {}
                        @Override public void onTextChanged(
                                CharSequence s, int a, int b, int c) {}
                        @Override public void afterTextChanged(
                                android.text.Editable s) {
                            String q = s.toString();
                            if (q.equals(packFilter)) return;
                            packFilter = q;
                            ui.removeCallbacks(packFilterTask);
                            ui.postDelayed(packFilterTask, 250);
                        }
                    });
            field.addView(packFilterInput,
                    Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (!packFilter.isEmpty()) {
                TextView clear = Ui.text(this, "清空", 13, Ui.BLUE_DARK, true);
                clear.setPaddingRelative(Ui.dp(this, 8), Ui.dp(this, 10),
                        Ui.dp(this, 4), Ui.dp(this, 10));
                clear.setClickable(true);
                clear.setOnClickListener(v -> {
                    packFilter = "";
                    render(false);
                });
                field.addView(clear);
            }
            LinearLayout.LayoutParams fp = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            fp.bottomMargin = Ui.dp(this, 8);
            field.setLayoutParams(fp);
            list.addView(field);
        }
        LinearLayout github = group();
        String packQuery = packFilter.trim()
                .toLowerCase(java.util.Locale.ROOT);
        for (String[] pack : PipCore.GITHUB_PACKS) {
            if (!githubExpanded && !core.isPackInstalled(pack[0])) continue;
            if (githubExpanded && !packQuery.isEmpty()
                    && !(pack[0] + " " + pack[1] + " " + pack[5])
                            .toLowerCase(java.util.Locale.ROOT)
                            .contains(packQuery)) continue;
            long parsedSize = 0;
            try { parsedSize = Long.parseLong(pack[3]); } catch (Exception ignored) {}
            final long size = parsedSize;
            String subtitle = pack[5] + " · " + fmtSize(size) + " · GitHub 下载";
            View grow;
            if (core.isPackInstalled(pack[0])) {
                grow = pkgRow(pack[1], subtitle + " · 已安装", "卸载",
                        ACT_UNINSTALL, () -> confirmUninstallGithubPack(pack), null);
            } else {
                grow = pkgRow(pack[1], subtitle,
                        "armeabi-v7a".equals(BuildConfig.APP_ABI) ? "32位不可用" : "下载安装",
                        ACT_INSTALL, () -> installGithubPack(pack), null);
            }
            grow.setClickable(true);
            Ui.addRipple(grow, 0);
            grow.setOnClickListener(v -> Ui.showDialog(this, pack[1],
                    "导入：" + pack[5] + "\n大小：" + fmtSize(size)
                            + "\n状态：" + (core.isPackInstalled(pack[0])
                                    ? "已安装" : "未安装")
                            + "\n来源：GitHub Releases（packs-v1），sha256 校验",
                    "知道了", false, null));
            addRow(github, grow);
        }
        if (github.getChildCount() == 0) {
            list.addView(note(githubExpanded && !packQuery.isEmpty()
                    ? "没有匹配「" + packFilter.trim() + "」的库包。"
                    : "还没装库包，点上方「展开」查看全部 "
                            + PipCore.GITHUB_PACKS.length + " 个。"));
        } else {
            list.addView(github);
        }
        if (githubExpanded) {
            list.addView(note("scipy / opencv / ddddocr 暂无可用原生轮子，做不了库包。"));
        }
        List<String[]> customs = customPacks();
        List<String[]> all = new ArrayList<>(Arrays.asList(PRESET_PACKS));
        all.addAll(customs);
        fetchPackSizes(all);
        list.addView(section("预制方案", PRESET_PACKS.length, false));
        LinearLayout preset = group();
        for (String[] pack : PRESET_PACKS) {
            addRow(preset, packRow(pack, installed, null));
        }
        list.addView(preset);
        list.addView(section("我的方案", customs.size(), false));
        if (customs.isEmpty()) {
            list.addView(emptyState(R.drawable.ic_package, "还没有自己的方案",
                    "把常用的几个库存成一个方案，换设备或重装后一键装齐。",
                    "新建方案", () -> editPack(-1)));
        } else {
            LinearLayout mine = group();
            for (int i = 0; i < customs.size(); i++) {
                final int idx = i;
                addRow(mine, packRow(customs.get(i), installed, () -> packMenu(idx)));
            }
            list.addView(mine);
            TextView add = Ui.button(this, "＋ 新建方案", false);
            add.setOnClickListener(v -> editPack(-1));
            actionViews.add(add);
            LinearLayout.LayoutParams ap = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            ap.topMargin = Ui.dp(this, 12);
            list.addView(add, ap);
        }
    }

    private View packRow(String[] pack, Map<String, String> installed,
                         Runnable onLongPress) {
        int total = pack.length - 2;
        int ready = 0;
        int userInstalled = 0;
        StringBuilder names = new StringBuilder();
        for (int i = 2; i < pack.length; i++) {
            if (names.length() > 0) names.append("、");
            names.append(pack[i]);
            if (isBuiltin(pack[i]) || core.packProvides(pack[i])) ready++;
            else if (installed.containsKey(PipCore.normalize(pack[i]))) {
                ready++;
                userInstalled++;
            }
        }
        Long size = packSizes.get(pack[0]);
        String subtitle = pack[1] + " · " + names + " · 已就绪 " + ready + "/" + total
                + " · " + (size == null ? "大小计算中…" : fmtSize(size));
        View row;
        if (ready >= total && userInstalled == 0) {
            row = pkgRow(pack[0], subtitle, "内置", ACT_BUILTIN,
                    () -> builtinNotice(pack[0]), onLongPress);
        } else if (ready >= total) {
            row = pkgRow(pack[0], subtitle, "卸载", ACT_UNINSTALL,
                    () -> confirmUninstallPack(pack), onLongPress);
        } else {
            row = pkgRow(pack[0], subtitle, ready == 0 ? "安装方案" : "继续安装",
                    ACT_INSTALL, () -> installPack(pack), onLongPress);
        }
        // Tap the row (not the action) to see every library.
        row.setClickable(true);
        Ui.addRipple(row, 0);
        row.setOnClickListener(v -> showPackLibraries(pack, installed));
        return row;
    }

    /** Tap a scheme row: list every library with its state. */
    private void showPackLibraries(String[] pack,
                                   Map<String, String> installed) {
        StringBuilder body = new StringBuilder();
        body.append(pack[1]).append("\n");
        for (int i = 2; i < pack.length; i++) {
            String name = pack[i];
            String state;
            if (isBuiltin(name)) state = "已内置";
            else if (core.packProvides(name)) state = "库包已安装";
            else if (installed.containsKey(PipCore.normalize(name))) {
                state = "已安装 " + installed.get(PipCore.normalize(name));
            } else state = "未安装";
            body.append("\n· ").append(name).append(" — ").append(state);
        }
        Long size = packSizes.get(pack[0]);
        body.append("\n\n下载估算：")
                .append(size == null ? "计算中…" : fmtSize(size));
        Ui.showDialog(this, pack[0] + " · 全部库", body.toString(),
                "知道了", false, null);
    }

    private void installPack(String[] pack) {
        if (busy) {
            Ui.notice(this, "正在处理，稍等一下");
            return;
        }
        setBusy(true, "正在安装方案 " + pack[0] + "…");
        exec.execute(() -> {
            List<String> failures = new ArrayList<>();
            int totalPkgs = pack.length - 2;
            for (int i = 2; i < pack.length; i++) {
                String name = pack[i];
                if (isBuiltin(name) || isUnsupported(name) || core.packProvides(name)) continue;
                final int step = i - 1;
                try {
                    core.install(name, null, msg -> setBusy(true,
                            "方案 " + pack[0] + "（" + step + "/" + totalPkgs
                                    + "）" + msg));
                } catch (Exception e) {
                    failures.add(name + "：" + PipCore.friendlyError(e));
                }
            }
            setBusy(false, failures.isEmpty()
                    ? "方案 " + pack[0] + " 安装完成"
                    : "方案 " + pack[0] + " 部分失败");
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                refreshAfterChange();
                if (!failures.isEmpty()) {
                    Ui.showDialog(this, "方案安装有失败项",
                            TextUtils.join("\n", failures), null,
                            new String[]{"知道了"}, null,
                            new Ui.DialogButton[]{null});
                }
            });
        });
    }

    private void confirmUninstallPack(String[] pack) {
        if (busy) {
            Ui.notice(this, "正在处理，稍等一下");
            return;
        }
        Ui.showDialog(this, "卸载方案 " + pack[0] + "？",
                "将卸载方案里自己安装的库；内置库（flask 等）随 App 预置，不受影响。",
                null, new String[]{"取消", "卸载"}, new boolean[]{false, true},
                new Ui.DialogButton[]{null, () -> {
                    setBusy(true, "正在卸载方案 " + pack[0] + "…");
                    exec.execute(() -> {
                        for (int i = 2; i < pack.length; i++) {
                            if (!isBuiltin(pack[i])) core.uninstall(pack[i]);
                        }
                        setBusy(false, "方案 " + pack[0] + " 已卸载");
                        ui.post(this::refreshAfterChange);
                    });
                }});
    }

    private void packMenu(int idx) {
        List<String[]> customs = customPacks();
        if (idx < 0 || idx >= customs.size()) return;
        Ui.showMenu(this, null, customs.get(idx)[0], Arrays.asList(
                new Ui.MenuItem(R.drawable.ic_edit, "编辑方案", () -> editPack(idx)),
                new Ui.MenuItem(R.drawable.ic_trash, "删除方案", true, () -> {
                    List<String[]> packs = customPacks();
                    if (idx < packs.size()) packs.remove(idx);
                    saveCustomPacks(packs);
                    Ui.notice(this, "方案已删除（已装的库保留）");
                    render(false);
                })),
                Ui.dark);
    }

    private void editPack(int idx) {
        List<String[]> customs = customPacks();
        String[] existing = idx >= 0 && idx < customs.size() ? customs.get(idx) : null;
        LinearLayout form = Ui.col(this);
        EditText nameInput = Ui.input(this, "方案名，如 我的爬虫",
                existing == null ? "" : existing[0]);
        form.addView(nameInput);
        StringBuilder pkgsText = new StringBuilder();
        if (existing != null) {
            for (int i = 2; i < existing.length; i++) {
                if (pkgsText.length() > 0) pkgsText.append(" ");
                pkgsText.append(existing[i]);
            }
        }
        EditText pkgsInput = Ui.input(this, "包名，空格或逗号分隔，如 requests bs4",
                pkgsText.toString());
        LinearLayout.LayoutParams pp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.topMargin = Ui.dp(this, 10);
        form.addView(pkgsInput, pp);
        Ui.showDialog(this, existing == null ? "新建方案" : "编辑方案",
                "保存后在「方案」页一键安装；原生包需 App 预置，方案里放纯 Python 包。",
                form, new String[]{"取消", "保存"}, null,
                new Ui.DialogButton[]{null, () -> {
                    String name = nameInput.getText().toString().trim();
                    List<String> pkgs = new ArrayList<>();
                    for (String part : pkgsInput.getText().toString()
                            .split("[\\s,，;；]+")) {
                        String pkg = part.trim();
                        if (!pkg.isEmpty()) pkgs.add(pkg);
                    }
                    if (name.isEmpty() || pkgs.isEmpty()) {
                        Ui.notice(this, "方案名和包名都要填");
                        return;
                    }
                    List<String> row = new ArrayList<>();
                    row.add(name);
                    row.add("我的方案 · 长按编辑/删除");
                    row.addAll(pkgs);
                    List<String[]> packs = customPacks();
                    if (idx >= 0 && idx < packs.size()) packs.set(idx, row.toArray(new String[0]));
                    else packs.add(row.toArray(new String[0]));
                    saveCustomPacks(packs);
                    packSizes.remove(name);
                    packSizeTried.remove(name);
                    Ui.notice(this, "方案已保存");
                    render(false);
                }});
    }

    private void installGithubPack(String[] pack) {
        if ("armeabi-v7a".equals(BuildConfig.APP_ABI)) {
            Ui.showDialog(this, pack[1],
                    "32 位兼容版装不了 64 位原生库包。内置库和纯 Python 包可正常使用。",
                    "知道了", false, null);
            return;
        }
        if (busy) {
            Ui.notice(this, "正在处理，稍等一下");
            return;
        }
        setBusy(true, "正在下载库包 " + pack[1] + "…");
        exec.execute(() -> {
            try {
                core.installGithubPack(pack, msg -> setBusy(true, msg));
                setBusy(false, "库包 " + pack[1] + " 安装完成，重新运行代码即可 import");
            } catch (Exception e) {
                setBusy(false, "");
                setStatus("库包安装失败：" + PipCore.friendlyError(e), Ui.RED);
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Ui.showDialog(this, "库包安装失败",
                            PipCore.friendlyError(e), null,
                            new String[]{"知道了"}, null,
                            new Ui.DialogButton[]{null});
                });
            }
            ui.post(this::refreshAfterChange);
        });
    }

    private void confirmUninstallGithubPack(String[] pack) {
        if (busy) {
            Ui.notice(this, "正在处理，稍等一下");
            return;
        }
        Ui.showDialog(this, "卸载库包 " + pack[1] + "？",
                "将删除这个库包下载到本机的文件，之后 import 会找不到它。",
                null, new String[]{"取消", "卸载"}, new boolean[]{false, true},
                new Ui.DialogButton[]{null, () -> {
                    setBusy(true, "正在卸载库包 " + pack[1] + "…");
                    exec.execute(() -> {
                        boolean removed = core.uninstallGithubPack(pack[0]);
                        setBusy(false, removed
                                ? "库包 " + pack[1] + " 已卸载"
                                : "库包 " + pack[1] + " 未安装");
                        ui.post(this::refreshAfterChange);
                    });
                }});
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
                if (version != null && !version.isEmpty()) {
                    String now = core.installedVersion(name);
                    if (!version.equals(now)) {
                        appendLog("更新未生效：" + name + " 仍是 "
                                + (now.isEmpty() ? "未安装" : now));
                        setBusy(false, "");
                        setStatus("更新未生效：" + name + " 仍是 "
                                + (now.isEmpty() ? "未安装" : now), Ui.RED);
                        ui.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            refreshAfterChange();
                            Ui.showDialog(this, "更新未生效",
                                    name + " 没有更新到 " + version
                                            + "，当前仍是 "
                                            + (now.isEmpty() ? "未安装" : now)
                                            + "。原生/库包依赖不能单独升级。",
                                    null, new String[]{"知道了"}, null,
                                    new Ui.DialogButton[]{null});
                        });
                        return;
                    }
                    latestMap.put(PipCore.normalize(name), version);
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

    private void installBatch(java.util.List<String[]> batch,
                              java.util.List<String> invalid) {
        if (busy) {
            Ui.notice(this, "正在处理，稍等一下");
            return;
        }
        setBusy(true, "正在安装 " + batch.size() + " 个包…");
        appendLog("开始批量安装 " + batch.size() + " 个包 · " + core.sourceName());
        exec.execute(() -> {
            int ok = 0;
            java.util.List<String> failed = new ArrayList<>();
            for (String bad : invalid) {
                failed.add(bad);
                appendLog(bad + " 格式不对，跳过");
            }
            for (String[] item : batch) {
                String name = item[0], version = item[1];
                if (isBuiltin(name)) {
                    appendLog(name + " 已随 App 预置，跳过");
                    ok++;
                    continue;
                }
                if (isUnsupported(name)) {
                    appendLog(name + " 暂不支持，跳过");
                    failed.add(name);
                    continue;
                }
                try {
                    appendLog("开始安装 " + name
                            + (version == null ? "" : " " + version));
                    java.util.List<String> notes = core.install(name, version, msg -> {
                        setBusy(true, msg);
                        appendLog(msg);
                    });
                    for (String note : notes) appendLog(note);
                    if (version != null && !version.equals(core.installedVersion(name))) {
                        failed.add(name);
                        appendLog(name + " 未装到 " + version);
                    } else {
                        ok++;
                    }
                } catch (Exception e) {
                    failed.add(name);
                    appendLog(name + " 失败：" + PipCore.friendlyError(e));
                }
            }
            setBusy(false, failed.isEmpty()
                    ? "批量安装完成：" + ok + " 个包，重新运行代码即可 import"
                    : "批量安装完成：" + ok + " 成功，" + failed.size()
                            + " 失败（" + TextUtils.join("、", failed) + "）");
            ui.post(this::refreshAfterChange);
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
        // Scan installed packages off-thread (same as onCreate):
        // rendering with a null cache used to scan dist-info on
        // the UI thread after every install/uninstall/update.
        final int gen = ++refreshGen;
        exec.execute(() -> {
            List<String[]> rows = core.listInstalled();
            core.disabledBuiltins();
            core.loadPackMeta();
            ui.post(() -> {
                if (gen != refreshGen || isFinishing()
                        || isDestroyed()) return;
                installedCache = rows;
                if (currentTab == TAB_INSTALL && logView != null) {
                    logView.setText(TextUtils.join("\n", logLines));
                } else {
                    render(false);
                }
            });
        });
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
            statusRow.setVisibility(b || (msg != null && !msg.isEmpty())
                    ? View.VISIBLE : View.GONE);
            applyBusy();
        });
    }

    private void setStatus(String msg, int color) {
        ui.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            status.setTextColor(color);
            status.setText(msg);
            status.setContentDescription(msg);
            statusRow.setVisibility(msg != null && !msg.isEmpty()
                    ? View.VISIBLE : View.GONE);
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
