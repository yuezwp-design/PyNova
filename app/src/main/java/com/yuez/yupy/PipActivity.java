package com.yuez.yupy;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import java.io.File;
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
import android.widget.HorizontalScrollView;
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
 * Pip page, four tabs (audit P2-99): 库 / 搜索 / 安装（含常用
 * 快速区）/ 组合（一组库一键装齐 + GitHub 库包）.
 * Pure-Python wheels install for real from the selected source; builtin
 * packages are marked 内置 and native packages that are not prebuilt are
 * marked 暂不支持 instead of pretending they can install.
 */
public class PipActivity extends Activity {
    private static final int TAB_LIBRARY = 0;
    private static final int TAB_SEARCH = 1;
    private static final int TAB_INSTALL = 2;
    private static final int TAB_PACKS = 3;
    private static final String[] TAB_LABELS = {"库", "搜索", "安装", "组合"};
    private static final String[] TAB_DESCS = {"库：已安装与内置",
            "搜索：找 PyPI 包", "安装：输包名或清单，含常用快速区",
            "组合安装：一组库一键装齐，含 GitHub 库包"};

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
            {"ddddocr", "验证码识别 · 代码已内置，模型包需下载"},
    };

    // The other 27 of the 36 prebuilt packages (PipCore.BUILTIN,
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
            {"black", "代码格式化"},
            {"pyflakes", "代码检查"},
            {"jedi", "代码补全引擎"},
            {"dulwich", "Git 纯 Python 实现"},
            {"platformdirs", "black 的依赖 · 平台目录"},
            {"pathspec", "black 的依赖 · 路径匹配"},
            {"parso", "jedi 的依赖 · 解析器"},
            {"mypy-extensions", "black 的依赖 · 类型扩展"},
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

    // Compiled once (302 hot-path batch 5): submitInstall
    // validated every pasted token with String.matches /
    // replaceAll, recompiling these per token per submit.
    private static final java.util.regex.Pattern WS_RUN_P302 =
            java.util.regex.Pattern.compile("\\s+");
    private static final java.util.regex.Pattern SPEC_P302 =
            java.util.regex.Pattern.compile(".*[<>=!~].*");
    private static final java.util.regex.Pattern NAME_PART_P302 =
            java.util.regex.Pattern.compile(
                    "[A-Za-z0-9][A-Za-z0-9_.\\-]*");
    private static final java.util.regex.Pattern TOKEN_P302 =
            java.util.regex.Pattern.compile(
                    "[A-Za-z0-9_.\\[\\],<>=!~;.'\"+*\\-]+");
    private static final java.util.regex.Pattern VERSION_P302 =
            java.util.regex.Pattern.compile(
                    "[A-Za-z0-9][A-Za-z0-9.!+*\\-]*");
    private static final java.util.regex.Pattern NAME_CUT_P302 =
            java.util.regex.Pattern.compile("[<>=!~;\\[]");
    private static final java.util.regex.Pattern TOKEN_SPLIT_P302 =
            java.util.regex.Pattern.compile("[\\s,]+");

    private PipCore core;
    private LinearLayout list;
    private LinearLayout installBar;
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
    private boolean altExpanded = true;
    private boolean builtinAllExpanded;
    private boolean githubExpanded;
    // P2-107: 组合页分段，0=GitHub 库包 1=组合方案，只展开一段。
    private int packSegment;
    // P2-104: 多包清单时版本框互斥禁用（applyBusy 也读它）。
    private boolean installMulti;
    private TextView installHint;
    private TextView installVersionLabel;
    private String packFilter = "";
    private String packCategory = "全部";
    private EditText packFilterInput;
    private LinearLayout packResultsBox;
    private final List<TextView> packChipViews = new ArrayList<>();
    // First page of pack rows. 60 rows rebuilt + whole-list
    // ScrollView measure per search keystroke measured up to
    // 85ms/frame; 30 (~4 screens) halves that, 显示更多 adds 30.
    private static final int PACK_PAGE = 30;
    private int packShownLimit = PACK_PAGE;
    // 自己安装 rows page the same way (30/page): with 100+
    // installed packages the library tab built every row (and
    // its per-row stat lookups) on each render.
    private int installedShownLimit = PACK_PAGE;
    private List<String[]> installedCache;
    private List<String[]> installedMapFor;
    private Map<String, String> installedMapCache;
    private int refreshGen;
    private final Runnable packFilterTask = () -> {
        if (isFinishing() || isDestroyed()
                || currentTab != TAB_PACKS || packSegment != 0) return;
        // Only the results box rebuilds: recreating the whole
        // page (search field included) on every keystroke was
        // the visible lag + IME flicker with 327 packs.
        updatePackResults();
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
    // Log paint coalescing (295 hot-path): appendLog
    // re-joined all 200 lines and setText the whole log
    // (full re-layout) for every line, and download
    // progress replaces its line many times a second.
    // Paints now cap at one per 80ms with a guaranteed
    // trailing paint; the first line after a quiet spell
    // still paints immediately, and logLines (the copy /
    // rebuild source) updates synchronously as before.
    private boolean logPaintPending;
    private long lastLogPaintAt;
    private final Runnable logPaintTask = () -> {
        logPaintPending = false;
        if (isFinishing() || isDestroyed()
                || logLines.isEmpty()) return;
        lastLogPaintAt = System.currentTimeMillis();
        if (logView != null) {
            logView.setText(TextUtils.join("\n", logLines));
        } else if (currentTab == TAB_INSTALL) {
            render(false);
        }
    };
    private TextView sourceView;
    private LinearLayout statusRow;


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
        Ui.applySidePad(root,
                () -> Ui.capForWidth(this, 840, 1040));
        lastTwoColumn = Ui.twoColumn(this);
        lastPipColumns293 = Ui.columnCount(this);
        LinearLayout pipBar = Ui.topBar(this, "Pip",
                "Python " + BuildConfig.PY_VERSION + " · " + core.sourceName(), true);
        // Subtitle slot of the top bar carries the current source.
        LinearLayout pipTitles = (LinearLayout) pipBar.getChildAt(1);
        sourceView = (TextView) pipTitles.getChildAt(1);
        root.addView(pipBar, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));

        LinearLayout segments = Ui.row(this);
        segments.setBackground(null);
        segments.setPadding(0, 0, 0, 0);
        for (int i = 0; i < TAB_LABELS.length; i++) {
            final int tab = i;
            TextView seg = Ui.text(this, TAB_LABELS[i], 14, Ui.BLUE_DARK, true);
            seg.setGravity(Gravity.CENTER);
            seg.setMaxLines(2);
            seg.setEllipsize(android.text.TextUtils.TruncateAt.END);
            seg.setContentDescription(TAB_DESCS[i]);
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
        // Tablet: four tabs stretched across the 840/1040dp cap
        // (~210-260dp each). Centre them at 560dp like a tab bar;
        // phones are narrower than the cap, unchanged.
        root.addView(Ui.capped(this, segments, 560), segLp);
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
        // Landscape18: clickable status row was 36dp tall
        // on a one-line status, under the 44dp touch floor.
        statusRow.setMinimumHeight(Ui.dp(this, 44));
        statusRow.setPadding(Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 4),
                Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 4));
        statusRow.setVisibility(View.GONE);
        Ui.addRipple(statusRow, 8);
        statusRow.setContentDescription(I18n.t(this, "状态，点按看全文"));
        statusRow.setClickable(true);
        statusRow.setOnClickListener(v -> {
            CharSequence full = status.getContentDescription();
            if (full != null && full.length() > 0) {
                Ui.showInfoDialog(this, "完整状态", full.toString());
            }
        });
        // Height wraps content: the old fixed 28dp clipped the
        // second status line (audit P2-110).
        root.addView(statusRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(this);
        pipScrollL22 = scroll;
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        list = Ui.col(this);
        list.setPadding(Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 2), Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 24));
        scroll.addView(list);
        root.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        // Install tab's primary button lives in this bar pinned
        // to the bottom of the page, outside the scroll area
        // (266, landscape audit P1-2): in phone landscape the
        // form filled the whole height and 安装 was pushed
        // below the fold, only its top edge showing. Other
        // tabs keep the bar hidden.
        installBar = Ui.col(this);
        installBar.setBackgroundColor(Ui.BG);
        installBar.setPadding(Ui.dp(this, Ui.PAGE_PAD), 0,
                Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 8));
        installBar.setVisibility(View.GONE);
        root.addView(installBar, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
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
        // P2-109: busy 时只许去安装页看日志，其余切换拦截，
        // 避免任务在看不见的页里跑、状态对不上。
        if (busy && tab != TAB_INSTALL) {
            Ui.notice(this, "正在处理，完成后再切换；可到「安装」页看日志");
            return;
        }
        currentTab = tab;
        if (!busy) setStatus("", Ui.MUTED);
        updateTabs();
        // render(true) already staggers the first rows in;
        // smoothShow(list) on top faded the whole list a second
        // time and kept every row animating at once.
        render(true);
    }

    private void render(boolean animate) {
        saveInputs();
        list.removeAllViews();
        if (installBar != null) {
            installBar.removeAllViews();
            installBar.setVisibility(View.GONE);
        }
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

    /** s.trim().equals(target) without copying s (293). */
    private static boolean trimmedEquals(CharSequence s,
            String target) {
        if (target == null) return false;
        int from = 0;
        int to = s.length();
        while (from < to && s.charAt(from) <= ' ') from++;
        while (to > from && s.charAt(to - 1) <= ' ') to--;
        if (to - from != target.length()) return false;
        for (int i = 0; i < target.length(); i++) {
            if (s.charAt(from + i) != target.charAt(i)) return false;
        }
        return true;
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
        // Landscape20: long section titles (GitHub 库包 ·
        // 已装 n / 327) ellipsised in a narrow pane with
        // no full-text path; wrap to two lines instead.
        sectionTitle.setMaxLines(2);
        sectionTitle.setEllipsize(TextUtils.TruncateAt.END);
        sectionTitle.setContentDescription(I18n.t(this, title));
        row.addView(sectionTitle, Ui.lp(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (count >= 0) {
            row.addView(Ui.spacer(this, 6, 1));
            TextView countView = Ui.text(this, String.valueOf(count), 12, Ui.MUTED, true);
        countView.setGravity(Gravity.CENTER);
        countView.setPadding(Ui.dp(this, 2), Ui.dp(this, 2), Ui.dp(this, 2), Ui.dp(this, 2));
        countView.setBackground(null);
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
        // 287 landscape audit: package rows were one stretched
        // column inside the 840dp cap on tablet/landscape, so
        // half the width was empty and the list scrolled twice
        // as far as Examples/Learn. Rows pair at >=720dp and
        // triple at >=1080dp inside the 1040dp cap (vc293);
        // the pending row rides in the group tag as
        // {rowLayout, filledCount} with fillers so a short
        // last row keeps its column width.
        int colsPip293 = Ui.columnCount(this);
        if (colsPip293 > 1) {
            Object tag = group.getTag();
            if (tag instanceof Object[]) {
                Object[] pending293 = (Object[]) tag;
                LinearLayout pair = (LinearLayout) pending293[0];
                int filled293 = (Integer) pending293[1];
                int slot293 = filled293 * 2;
                pair.removeViewAt(slot293);
                pair.addView(row, slot293, Ui.lp(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                filled293++;
                if (filled293 >= colsPip293) {
                    group.setTag(null);
                } else {
                    pending293[1] = filled293;
                }
                return;
            }
            if (group.getChildCount() > 0) group.addView(rowDivider());
            LinearLayout pair = Ui.row(this);
            // Cell height WRAP_CONTENT (310, same collapse
            // as Ui.addRows): MATCH_PARENT weighted cells
            // measured at the 1dp spacer height and every
            // installed row became a 3px stripe.
            pair.setGravity(Gravity.TOP);
            pair.addView(row, Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            for (int slot293 = 1; slot293 < colsPip293;
                    slot293++) {
                pair.addView(Ui.spacer(this, 16, 1));
                pair.addView(Ui.spacer(this, 1, 1), Ui.lp(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            }
            group.addView(pair);
            group.setTag(new Object[]{pair, 1});
            return;
        }
        if (group.getChildCount() > 0) group.addView(rowDivider());
        group.addView(row);
    }

    private View rowDivider() {
        View divider = new View(this);
        divider.setBackgroundColor(Ui.BORDER);
        LinearLayout.LayoutParams p = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, Ui.dp(this, 1)));
        p.setMarginStart(0);
        divider.setLayoutParams(p);
        return divider;
    }

    private boolean lastTwoColumn;
    private int lastPipColumns293;
    // Landscape22: column-tier rebuilds (split drag across
    // 720/1080dp) re-rendered the list and lost the scroll
    // position; keep the ScrollView to restore it.
    private ScrollView pipScrollL22;

    @Override
    public void onConfigurationChanged(
            android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Rotation/split-screen flips column count in place
        // (configChanges handled, no recreate). While a task is
        // busy the install log must not be rebuilt under it;
        // the next render picks the new column count up.
        boolean two = Ui.twoColumn(this);
        int colsPipCfg293 = Ui.columnCount(this);
        if (colsPipCfg293 != lastPipColumns293) {
            lastTwoColumn = two;
            lastPipColumns293 = colsPipCfg293;
            // installedCache null = first load still running;
            // its render already uses the new column count.
            if (!busy && list != null && installedCache != null) {
                int pipYL22 = pipScrollL22 == null ? 0
                        : pipScrollL22.getScrollY();
                render(false);
                if (pipScrollL22 != null && pipYL22 > 0) {
                    pipScrollL22.post(() ->
                            pipScrollL22.scrollTo(0, pipYL22));
                }
            }
        }
    }

    /** 整个 Pip 页统一纯文本扁平行（见 flatTextRow）。 */
    private View pkgRow(String name, String subtitle, String actionLabel,
                        int actionKind, Runnable onAction,
                        java.util.function.Consumer<View> onLongPress) {
        return flatTextRow(name, subtitle, actionLabel, actionKind,
                onAction, onLongPress);
    }

    /** Pip 页纯文本扁平行：无图标块、无按钮底色描边、无卡无影，
     *  只有标题/副标题/右侧文字动作，行间发丝线分隔。 */
    private View flatTextRow(String name, String subtitle, String actionLabel,
                             int actionKind, Runnable onAction,
                             java.util.function.Consumer<View> onLongPress) {
        LinearLayout row = Ui.row(this);
        row.setBackground(null);
        row.setElevation(0);
        row.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
        row.setMinimumHeight(Ui.dp(this, 52));
        LinearLayout texts = Ui.col(this);
        TextView title = Ui.rawText(this, I18n.t(this, name), 14, Ui.TEXT, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(title);
        final TextView[] subRefL20 = new TextView[1];
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = Ui.text(this, subtitle, 12, Ui.MUTED, false);
            subRefL20[0] = sub;
            sub.setMaxLines(2);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams sp = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.topMargin = Ui.dp(this, 2);
            texts.addView(sub, sp);
        }
        row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(Ui.spacer(this, 8, 1));
        int fg = actionKind == ACT_UNINSTALL ? Ui.RED
                : actionKind == ACT_DONE ? Ui.GREEN
                : actionKind == ACT_UNSUPPORTED ? Ui.MUTED
                : Ui.BLUE_DARK;
        // Audit P1-27: pure status labels （已装/内置/随库包） are
        // not actions: no ripple, not clickable, not bold, and
        // not in actionViews (busy state must not grey a status).
        // The explanation already lives in the subtitle.
        // 暂不支持 keeps its click: it opens the alternatives dialog.
        boolean statusOnly = actionKind == ACT_DONE
                || actionKind == ACT_BUILTIN;
        TextView btn = Ui.text(this, actionLabel, 13, fg, !statusOnly);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setBackground(null);
        btn.setElevation(0);
        btn.setMinHeight(Ui.dp(this, 44));
        btn.setMinWidth(Ui.dp(this, 44));
        btn.setPadding(Ui.dp(this, 6), Ui.dp(this, 6),
                Ui.dp(this, 2), Ui.dp(this, 6));
        if (statusOnly) {
            btn.setClickable(false);
            btn.setContentDescription(I18n.t(this, "状态：") + I18n.t(this, actionLabel));
        } else {
            Ui.addRipple(btn, 0);
            btn.setClickable(true);
            Ui.pressable(btn);
            if (onAction != null) {
                btn.setOnClickListener(v -> onAction.run());
            }
            actionViews.add(btn);
        }
        row.addView(btn);
        // Landscape22: only the small right-hand label was
        // tappable; the title/subtitle body (most of the row,
        // and nearly all of it in a narrow split pane) was a
        // dead zone -- with a ripple when a long-press menu
        // existed, so it looked tappable and did nothing.
        // Status-only rows (已装/内置/随库包) also had their
        // explanation lambda unreachable. Row tap now runs
        // the same action as the label; pack/GitHub rows
        // override this with their detail dialog afterwards.
        // Busy guard: the label is disabled via actionViews
        // while busy, the row is not, so re-check here
        // (status explanations may still show).
        Ui.addRipple(row, 0);
        row.setClickable(true);
        row.setContentDescription(I18n.t(this, name)
                + (subtitle == null || subtitle.isEmpty()
                        ? "" : I18n.sep(this) + I18n.t(this, subtitle))
                + I18n.sep(this) + I18n.t(this, actionLabel));
        row.setOnClickListener(v -> {
            if (onAction == null) return;
            if (!statusOnly && busyBlock()) return;
            onAction.run();
        });
        if (onLongPress != null) {
            row.setLongClickable(true);
            row.setOnLongClickListener(v -> {
                // Landscape18: hand the row to the menu so it
                // anchors to the long-pressed row instead of
                // opening unanchored (installed/pack menus).
                if (!busyBlock()) onLongPress.accept(v);
                return true;
            });
        } else {
            // Landscape20: title/subtitle ellipsise at two
            // lines (search summaries especially);
            // long-press a really-truncated row to read it
            // all, like Ui.listRow (tap runs the action,
            // landscape22; callers may still override it).
            row.setLongClickable(true);
            row.setOnLongClickListener(v -> {
                TextView subL20 = subRefL20[0];
                if (!Ui.isTruncated(title)
                        && (subL20 == null
                                || !Ui.isTruncated(subL20))) {
                    return false;
                }
                Ui.showInfoDialog(this, name,
                        subtitle == null || subtitle.isEmpty()
                                ? name
                                : name + "\n" + subtitle);
                return true;
            });
        }
        return row;
    }

    /** 扁平列表发丝线：全宽 1px，无缩进（纯文本行没有图标列）。 */
    private void addFlatRow(LinearLayout group, View row) {
        // Same pairing/divider as pkg rows (287 landscape audit):
        // GitHub pack rows and scheme rows were the last
        // single-column lists on wide screens.
        addRow(group, row);
    }

    private View emptyState(int iconRes, String title, String subtitle,
                            String actionLabel, Runnable action) {
        // vc357: centred column like Ui.emptyState; the old
        // left-aligned row hugged the left edge with the rest
        // of the page blank (Pip 搜索空状态).
        LinearLayout row = Ui.col(this);
        row.setGravity(Gravity.CENTER_HORIZONTAL);
        row.setBackground(null);
        row.setElevation(0);
        row.setPadding(Ui.dp(this, 16), Ui.dp(this, 28),
                Ui.dp(this, 16), Ui.dp(this, 28));
        // iconRes used to be silently ignored (audit P3-131).
        if (iconRes != 0) {
            ImageView icon = new ImageView(this);
            icon.setImageResource(iconRes);
            icon.setColorFilter(Ui.MUTED);
            icon.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            int ip = Ui.dp(this, 6);
            icon.setPadding(ip, ip, ip, ip);
            row.addView(icon, Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        }
        LinearLayout texts = Ui.col(this);
        texts.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView titleView = Ui.text(this, title, 15, Ui.TEXT, true);
        titleView.setGravity(Gravity.CENTER);
        texts.addView(titleView, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = Ui.text(this, subtitle, 12, Ui.MUTED, false);
            sub.setGravity(Gravity.CENTER);
            sub.setLineSpacing(0, 1.35f);
            LinearLayout.LayoutParams sp = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.topMargin = Ui.dp(this, 4);
            texts.addView(sub, sp);
        }
        LinearLayout.LayoutParams textsP = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        textsP.topMargin = Ui.dp(this, 10);
        row.addView(texts, textsP);
        if (actionLabel != null && action != null) {
            TextView btn = flatButton(actionLabel);
            btn.setOnClickListener(v -> action.run());
            actionViews.add(btn);
            row.addView(btn);
        }
        return row;
    }

    /** 纯文字动作（无底色描边），Pip 页所有按钮统一用它。 */
    private TextView flatButton(String label) {
        TextView b = Ui.text(this, label, 14, Ui.BLUE_DARK, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(null);
        b.setElevation(0);
        b.setMinHeight(Ui.dp(this, 44));
        // Landscape22: short labels (搜索) measured under
        // the 44dp width floor at small font scales.
        b.setMinWidth(Ui.dp(this, 44));
        b.setPadding(Ui.dp(this, 10), Ui.dp(this, 8),
                Ui.dp(this, 10), Ui.dp(this, 8));
        Ui.addRipple(b, 0);
        b.setClickable(true);
        Ui.pressable(b);
        return b;
    }

    private View sourceRow(int topMarginDp) {
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(this, 44));
        row.addView(Ui.text(this, "装包源", 13, Ui.MUTED, true));
        row.addView(Ui.spacer(this, 10, 1));
        TextView cur = Ui.text(this, core.sourceName() + "  ›", 14, Ui.TEXT, true);
        cur.setSingleLine(true);
        // Landscape16: value+chevron clustered at the left
        // of a full-width row, leaving the right half an
        // empty tap area on tablet; align it to the row end
        // like a settings value, ellipsising long names.
        cur.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        cur.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(cur, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Ui.addRipple(row, Ui.R_SELECT);
        row.setClickable(true);
        Ui.pressable(row);
        row.setContentDescription(I18n.t(this, "切换装包源，当前" + core.sourceName()));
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
            sourceView.setText("Python " + BuildConfig.PY_VERSION + " · " + core.sourceName());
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
            countView.setPadding(Ui.dp(this, 2), Ui.dp(this, 2), Ui.dp(this, 2), Ui.dp(this, 2));
            countView.setBackground(null);
            row.addView(countView);
        }
        View flex = new View(this);
        row.addView(flex, Ui.lp(0, 1, 1));
        TextView toggleLabel = Ui.text(this, expanded ? "收起 ‹" : "展开 ›", 13,
                Ui.BLUE_DARK, true);
        toggleLabel.setGravity(Gravity.CENTER);
        toggleLabel.setMinHeight(Ui.dp(this, 36));
        toggleLabel.setPaddingRelative(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));
        toggleLabel.setBackground(null);
        row.addView(toggleLabel);
        Ui.addRipple(row, Ui.R_SELECT);
        row.setClickable(true);
        Ui.pressable(row);
        row.setContentDescription(I18n.t(this, title) + I18n.sep(this)
                + I18n.t(this, expanded ? "收起" : "展开"));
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
        LinearLayout.LayoutParams ckp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ckp.topMargin = Ui.dp(this, 6);
        list.addView(headRow, ckp);
        // P2-102: 复制清单/检测更新不再挤标题行，独占页首操作行。
        // vc355: real outlined buttons sharing the row; the
        // old bare text actions huddled at the left with no
        // affordance and half the row empty.
        LinearLayout libActions = Ui.row(this);
        libActions.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lap = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lap.topMargin = Ui.dp(this, 8);
        lap.bottomMargin = Ui.dp(this, 4);
        TextView copyReq = Ui.button(this, "复制清单", false);
        copyReq.setContentDescription(I18n.t(this, 
                "复制自己安装的包为 requirements 清单"));
        copyReq.setOnClickListener(v -> copyRequirements());
        actionViews.add(copyReq);
        libActions.addView(copyReq, Ui.lp(0, Ui.dp(this, 44), 1));
        TextView check = Ui.button(this,
                checkingUpdates ? "检测中…" : "检测更新", false);
        check.setContentDescription(I18n.t(this, "检测已安装包更新"));
        check.setOnClickListener(v -> checkUpdates());
        actionViews.add(check);
        LinearLayout.LayoutParams ckBtnP = Ui.lp(0, Ui.dp(this, 44), 1);
        ckBtnP.leftMargin = Ui.dp(this, 8);
        libActions.addView(check, ckBtnP);
        list.addView(libActions, lap);
        Map<String, String> installed = installedMap();
        List<String[]> userRows = new ArrayList<>();
        for (String[] row : installedRows()) {
            if ("内置".equals(row[1]) || "已禁用".equals(row[1])) continue;
            userRows.add(row);
        }
        list.addView(section("自己安装", userRows.size(), true));
        if (userRows.isEmpty()) {
            list.addView(emptyState(R.drawable.ic_package, "还没有自己安装的包",
                    "去「安装」页常用区挑一个，或在「搜索」里找。", null, null));
        } else {
            LinearLayout group = group();
            int shownRows = Math.min(userRows.size(),
                    installedShownLimit);
            for (int ri = 0; ri < shownRows; ri++) {
                String[] row = userRows.get(ri);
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
                            vMenu18 -> installedMenu(vMenu18, name)));
                } else if (packDep) {
                    addRow(group, pkgRow(name, subtitle, "随库包", ACT_DONE,
                            () -> Ui.notice(this, name
                                    + " 是库包带入的原生依赖，随库包更新，不能单独升级"),
                            null));
                } else {
                    addRow(group, pkgRow(name, subtitle, "卸载", ACT_UNINSTALL,
                            () -> confirmUninstall(name),
                            vMenu18 -> installedMenu(vMenu18, name)));
                }
            }
            list.addView(group);
            if (userRows.size() > shownRows) {
                TextView more = flatButton("显示更多（已显示 "
                        + shownRows + " / " + userRows.size() + "）");
                more.setContentDescription(I18n.t(this, "显示更多已安装的库"));
                more.setOnClickListener(v -> {
                    installedShownLimit += PACK_PAGE;
                    render(false);
                });
                // Cap like the packs 显示更多 (landscape14):
                // the ripple spanned the whole tablet cap.
                list.addView(Ui.capped(this, more, 560));
            }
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
                    : row[1] + " · 版本 " + PipCore.builtinVersion(name);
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
        list.addView(collapseHeader("平替/内置桥接",
                AltLibDocs.ENTRIES.length,
                altExpanded, () -> {
                    altExpanded = !altExpanded;
                    render(false);
                }));
        if (altExpanded) {
            LinearLayout alt = group();
            for (AltLibDocs.Entry entry : AltLibDocs.ENTRIES) {
                addRow(alt, pkgRow(entry.name,
                        entry.tag + " · " + entry.subtitle,
                        "介绍", ACT_INSTALL,
                        () -> showAltLibDetail(entry), null));
            }
            list.addView(alt);
            list.addView(note("平替/桥接库随 App 内置，不用下载"
                    + "（ddddocr 模型包除外）；与下方 GitHub 库包"
                    + "不是同一类条目。点「介绍」看用途/API/示例/限制。"));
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
                    addRow(deps, pkgRow(name,
                            row[1] + " · 版本 " + PipCore.builtinVersion(name),
                            "内置",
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

    private void showAltLibDetail(AltLibDocs.Entry entry) {
        String full = entry.name + "（" + entry.tag + "）\n\n"
                + entry.detail
                + "\n\n—— 示例代码 ——\n" + entry.example;
        TextView text = Ui.rawText(this, full, 13, Ui.TEXT, false);
        text.setTextIsSelectable(true);
        text.setLineSpacing(0, 1.35f);
        android.widget.ScrollView scroll =
                new android.widget.ScrollView(this);
        scroll.addView(text);
        scroll.setLayoutParams(Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.min(Ui.dp(this, 520),
                        (int) (Ui.windowHeightPx(this) * 0.65f))));
        Ui.showDialog(this, entry.name, null, scroll,
                new String[]{"关闭", "复制介绍", "示例填入编辑器"}, null,
                new Ui.DialogButton[]{null,
                        () -> Ui.notice(this, Ui.copyToClipboard(
                                this, entry.name + " 介绍", full)
                                ? "已复制介绍" : "复制失败，内容太长"),
                        () -> fillExampleToEditor(entry)});
    }

    private void fillExampleToEditor(AltLibDocs.Entry entry) {
        try {
            File dir = new File(new Prefs(this).projectsDir(),
                    "平替示例");
            dir.mkdirs();
            String content = "# " + entry.name + " 示例（"
                    + entry.tag + "）\n" + entry.example;
            File file = new File(dir, entry.name + "_示例.py");
            // vc373: re-tapping 介绍->示例填入 silently
            // overwrote the user's edits to the example file.
            if (file.isFile() && !content.equals(
                    Io.read(file))) {
                file = DirectoryActivity.uniqueChild(dir,
                        entry.name + "_示例.py");
            }
            if (!file.isFile()) Io.write(file, content);
            Intent intent = new Intent(this, MainActivity.class);
            intent.putExtra("path", file.getAbsolutePath());
            startActivity(intent);
        } catch (Exception e) {
            Ui.notice(this, "填入失败：" + e.getMessage());
        }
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
        Ui.notice(this, Ui.copyToClipboard(
                this, "requirements", text)
                ? "已复制 " + pkgs.size()
                        + " 个包的 requirements 清单"
                : "复制失败，剪贴板不可用");
    }

    /** Check PyPI latest versions for installed + builtin packages. */
    private void checkUpdates() {
        if (checkingUpdates || busyBlock()) return;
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

    private void installedMenu(View anchor18, String name) {
        Ui.showMenu(this, anchor18, name, Arrays.asList(
                new Ui.MenuItem(R.drawable.ic_copy, "复制包名", () ->
                        Ui.notice(this, Ui.copyToClipboard(
                                this, "package", name)
                                ? "已复制 " + name
                                : "复制失败，剪贴板不可用")),
                new Ui.MenuItem(R.drawable.ic_trash, "卸载", true,
                        () -> confirmUninstall(name))),
                Ui.dark);
    }

    // ---------- tab: 搜索库 ----------

    private void buildSearch() {
        // P2-100: 装包源只在安装页（+设置）保留，搜索页不重复。
        LinearLayout searchRow = Ui.row(this);
        LinearLayout field = Ui.row(this);
        field.setBackground(Ui.bgStroke(Ui.CARD, Ui.BORDER, 10, this));
        field.setElevation(0);
        field.setPaddingRelative(Ui.dp(this, 12), 0, Ui.dp(this, 8), 0);
        field.setMinimumHeight(Ui.dp(this, 48));
        ImageView searchIcon = new ImageView(this);
        searchIcon.setImageResource(R.drawable.ic_search);
        searchIcon.setColorFilter(Ui.FAINT);
        searchIcon.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        field.addView(searchIcon, Ui.lp(Ui.dp(this, 20), Ui.dp(this, 20)));
        searchInput = new EditText(this);
        searchInput.setHint(I18n.t(this, "输入包名，如 flask"));
        searchInput.setContentDescription(I18n.t(this, "搜索要安装的包"));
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
                // Trimmed-region compare (293 hot-path):
                // toString().trim() copied the query on
                // every keystroke just to compare it.
                if (searchResults != null
                        && !trimmedEquals(s, searchedQuery)) {
                    setStatus("搜索词已改，点「搜索」刷新结果", Ui.MUTED);
                }
            }
        });
        field.addView(searchInput, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        // Landscape16: tapping the magnifier/padding of the
        // field was a dead zone; focus the input instead.
        field.setOnClickListener(vField16 -> {
            searchInput.requestFocus();
            InputMethodManager immSearch16 =
                    (InputMethodManager) getSystemService(
                            Context.INPUT_METHOD_SERVICE);
            if (immSearch16 != null) {
                immSearch16.showSoftInput(searchInput,
                        InputMethodManager.SHOW_IMPLICIT);
            }
        });
        // Explicit clear (audit P2-103): only while text present.
        ImageView clearSearch = Ui.iconBtn(this, R.drawable.ic_close,
                "清除搜索词");
        clearSearch.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        clearSearch.setVisibility(searchText.isEmpty()
                ? View.GONE : View.VISIBLE);
        clearSearch.setOnClickListener(v -> {
            searchInput.setText("");
            searchText = "";
        });
        searchInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                clearSearch.setVisibility(s.length() == 0
                        ? View.GONE : View.VISIBLE);
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });
        field.addView(clearSearch);
        searchRow.addView(field, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        searchRow.addView(Ui.spacer(this, 8, 1));
        TextView searchBtn = flatButton("搜索");
        searchBtn.setOnClickListener(v -> doSearch());
        actionViews.add(searchBtn);
        searchRow.addView(searchBtn);
        LinearLayout.LayoutParams rp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.bottomMargin = Ui.dp(this, 8);
        // Cap the search row (landscape14): the field
        // stretched the full 840/1040dp page cap and the
        // 搜索 button sat a screen away from the hint.
        list.addView(Ui.capped(this, searchRow, 720), rp);
        list.addView(Ui.divider(this));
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
                searchError = msg + "。检查网络后重试，或到「安装」页切换装包源。";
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
        // Wide panes put name and version side by side (296
        // landscape audit): stacked full-width fields left
        // the version box 840-1040dp wide for "3.0.3" and
        // pushed the source row below the fold in landscape.
        // Orientation flips on layout, inputs keep their text.
        LinearLayout formRow296 = Ui.row(this);
        formRow296.setOrientation(LinearLayout.VERTICAL);
        formRow296.setGravity(Gravity.TOP);
        LinearLayout nameBox296 = Ui.col(this);
        LinearLayout versionBox296 = Ui.col(this);
        nameBox296.addView(Ui.text(this, "库名称", 12, Ui.MUTED, true));
        installNameInput = Ui.input(this,
                "如 flask，或粘贴 requirements 清单", installNameText);
        installNameInput.setBackground(Ui.bgStroke(Ui.CARD, Ui.BORDER, 10, this));
        installNameInput.setElevation(0);
        installNameInput.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        installNameInput.setSingleLine(false);
        installNameInput.setMaxLines(4);
        installNameInput.setGravity(Gravity.TOP | Gravity.START);
        installNameInput.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        LinearLayout.LayoutParams np = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        np.topMargin = Ui.dp(this, 8);
        nameBox296.addView(installNameInput, np);
        installVersionLabel = Ui.text(this, "版本（可选）", 12, Ui.MUTED, true);
        TextView versionLabel = installVersionLabel;
        LinearLayout.LayoutParams vlp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = Ui.dp(this, 12);
        versionBox296.addView(versionLabel, vlp);
        installVersionInput = Ui.input(this, "留空装最新版，如 3.0.3", installVersionText);
        installVersionInput.setBackground(Ui.bgStroke(Ui.CARD, Ui.BORDER, 10, this));
        installVersionInput.setElevation(0);
        installVersionInput.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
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
        versionBox296.addView(installVersionInput, vp);
        formRow296.addView(nameBox296, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        formRow296.addView(versionBox296, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        formRow296.addOnLayoutChangeListener(
                (formV296, formL296, formT296, formR296,
                        formB296, formOl296, formOt296,
                        formOr296, formOb296) -> {
                    boolean formWide296 = formR296 - formL296
                            >= Ui.dp(this, 720);
                    int formOrient296 = formWide296
                            ? LinearLayout.HORIZONTAL
                            : LinearLayout.VERTICAL;
                    if (formRow296.getOrientation()
                            == formOrient296) {
                        return;
                    }
                    formRow296.setOrientation(formOrient296);
                    LinearLayout.LayoutParams nameLp296 = Ui.lp(
                            formWide296 ? 0
                                    : ViewGroup.LayoutParams
                                            .MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            formWide296 ? 1 : 0);
                    LinearLayout.LayoutParams versionLp296 =
                            Ui.lp(formWide296
                                            ? Ui.dp(this, 260)
                                            : ViewGroup.LayoutParams
                                                    .MATCH_PARENT,
                                    ViewGroup.LayoutParams
                                            .WRAP_CONTENT);
                    if (formWide296) {
                        versionLp296.setMarginStart(
                                Ui.dp(this, 16));
                    }
                    nameBox296.setLayoutParams(nameLp296);
                    versionBox296.setLayoutParams(versionLp296);
                    // Side-by-side labels share one baseline:
                    // the stacked-mode top margin would drop
                    // the version label below the name label.
                    LinearLayout.LayoutParams labelLp296 =
                            (LinearLayout.LayoutParams)
                                    versionLabel.getLayoutParams();
                    labelLp296.topMargin =
                            Ui.dp(this, formWide296 ? 0 : 12);
                    versionLabel.setLayoutParams(labelLp296);
                });
        form.addView(formRow296);
        // P2-104: 互斥就地说明，不再等点安装才弹 notice。
        installHint = Ui.text(this, "", 12, Ui.RED, false);
        installHint.setLineSpacing(0, 1.35f);
        installHint.setVisibility(View.GONE);
        LinearLayout.LayoutParams hp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin = Ui.dp(this, 8);
        form.addView(installHint, hp);
        android.text.TextWatcher mutualWatcher = new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence cs, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence cs, int a, int b, int c) {}
            @Override public void afterTextChanged(android.text.Editable e) {
                updateInstallMutual();
            }
        };
        installNameInput.addTextChangedListener(mutualWatcher);
        installVersionInput.addTextChangedListener(mutualWatcher);
        form.addView(sourceRow(10));
        // P2-104: 主按钮实心整行（Ui.button primary），不再是纯文字行。
        TextView installBtn = Ui.button(this, "安装", true);
        installBtn.setMinHeight(Ui.dp(this, 48));
        installBtn.setContentDescription(I18n.t(this, "安装输入的库"));
        installBtn.setOnClickListener(v -> submitInstall());
        actionViews.add(installBtn);
        // Pinned to the page bottom (see installBar in buildUi)
        // so landscape height can never push it off screen;
        // the form above scrolls under it.
        installBar.addView(Ui.divider(this));
        LinearLayout.LayoutParams bp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = Ui.dp(this, 4);
        // Tablet: 安装 stretched the full 1040dp cap in the
        // pinned bar; centre at 560dp like the tab bar
        // (vc294). Phones are below the cap, unchanged.
        installBar.addView(Ui.capped(this, installBtn, 560), bp);
        installBar.setVisibility(View.VISIBLE);
        LinearLayout.LayoutParams fp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        fp.topMargin = Ui.dp(this, 4);
        fp.bottomMargin = Ui.dp(this, 12);
        form.setLayoutParams(fp);
        list.addView(form);
        list.addView(note("只装纯 Python 包，原生包会明确提示暂不支持。"));
        updateInstallMutual();
        // P2-99: 快速安装合并为安装页常用区，不再单独占标签。
        buildQuickSection();

        if (!logLines.isEmpty()) {
            LinearLayout logBox = Ui.col(this);
            logBox.setBackground(null);
            logBox.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
            LinearLayout header = Ui.row(this);
            header.addView(Ui.text(this, "安装日志", 13, Ui.TEXT, true));
            View flex = new View(this);
            header.addView(flex, Ui.lp(0, 1, 1));
            TextView copyLog = Ui.textBtn(this, "复制脱敏日志", "复制脱敏日志");
            copyLog.setOnClickListener(v -> copyPipRedactedLog("安装日志", ""));
            header.addView(copyLog);
            TextView clear = Ui.textBtn(this, "清空", "清空安装日志");
            clear.setOnClickListener(v -> {
                if (busyBlock()) return;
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
            if (t.contains(";")
                        || SPEC_P302.matcher(t).matches()) {
                tokenList.add(WS_RUN_P302.matcher(t).replaceAll(""));
            } else {
                for (String tok : TOKEN_SPLIT_P302.split(t)) {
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
                String namePart = NAME_CUT_P302.split(tok)[0];
                if (!NAME_PART_P302.matcher(namePart).matches()
                        || !TOKEN_P302.matcher(tok).matches()) {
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
        String name = WS_RUN_P302.matcher(raw).replaceAll("");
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
        String namePart = NAME_CUT_P302.split(name)[0];
        if (!NAME_PART_P302.matcher(namePart).matches()
                || !TOKEN_P302.matcher(name).matches()) {
            Ui.notice(this, "库名称格式不对，如 flask 或 flask>=2,<3");
            return;
        }
        if (!version.isEmpty()
                && !VERSION_P302.matcher(version).matches()) {
            Ui.notice(this, "版本号格式不对，如 3.0.3");
            return;
        }
        hideKeyboard();
        install(name, version.isEmpty() ? null : version);
    }

    /** P2-104: 名称/版本/多包清单互斥就地呈现。多包（>1 个
     *  token）时版本框禁用并说明版本写包名后；单包名已带
     *  ==版本且版本框也填了时提示以版本框为准。 */
    private void updateInstallMutual() {
        if (installNameInput == null || installVersionInput == null
                || installHint == null) return;
        // Per keystroke (302 hot-path batch 5): the old body
        // copied both fields with toString().trim(), then
        // recompiled ".*[<>=!~].*" and "[\\s,]+" per pasted
        // line. This scans the Editable in place and stops
        // once multi is proven (only tokens > 1 is read).
        // Equivalence, fuzz-checked against the old body:
        // trim strips chars <= ' '; a spec char counts only
        // with no line terminator on the line ("." cannot
        // cross one); split("[\\s,]+").length is the
        // non-delimiter runs plus one for a leading ','
        // (other delimiters are trimmed away), 0 if none.
        CharSequence name302 = installNameInput.getText();
        int from302 = 0;
        int to302 = name302.length();
        while (from302 < to302 && name302.charAt(from302) <= ' ') {
            from302++;
        }
        while (to302 > from302 && name302.charAt(to302 - 1) <= ' ') {
            to302--;
        }
        int tokens302 = 0;
        int ls302 = from302;
        while (ls302 <= to302 && tokens302 <= 1) {
            int le302 = ls302;
            while (le302 < to302 && name302.charAt(le302) != '\n') {
                le302++;
            }
            int end302 = le302;
            for (int i302 = ls302; i302 < le302; i302++) {
                if (name302.charAt(i302) == '#') {
                    end302 = i302;
                    break;
                }
            }
            int ts302 = ls302;
            int te302 = end302;
            while (ts302 < te302 && name302.charAt(ts302) <= ' ') {
                ts302++;
            }
            while (te302 > ts302
                    && name302.charAt(te302 - 1) <= ' ') {
                te302--;
            }
            if (ts302 < te302) {
                boolean semi302 = false;
                boolean spec302 = false;
                boolean term302 = false;
                int runs302 = 0;
                boolean inRun302 = false;
                for (int i302 = ts302; i302 < te302; i302++) {
                    char c302 = name302.charAt(i302);
                    if (c302 == ';') semi302 = true;
                    if (c302 == '<' || c302 == '>' || c302 == '='
                            || c302 == '!' || c302 == '~') {
                        spec302 = true;
                    }
                    if (c302 == '\r' || c302 == '\u0085'
                            || c302 == '\u2028'
                            || c302 == '\u2029') {
                        term302 = true;
                    }
                    boolean delim302 = c302 == ',' || c302 == ' '
                            || c302 == '\t' || c302 == '\u000B'
                            || c302 == '\f' || c302 == '\r';
                    if (!delim302 && !inRun302) {
                        runs302++;
                        inRun302 = true;
                    } else if (delim302) {
                        inRun302 = false;
                    }
                }
                if (semi302 || (spec302 && !term302)) {
                    tokens302++;
                } else if (runs302 > 0) {
                    tokens302 += runs302
                            + (name302.charAt(ts302) == ',' ? 1 : 0);
                }
            }
            if (le302 >= to302) break;
            ls302 = le302 + 1;
        }
        installMulti = tokens302 > 1;
        boolean ok = !busy && !installMulti;
        // Guarded setters: re-applying enabled/alpha/text
        // every keystroke invalidated layout for no change.
        if (installVersionInput.isEnabled() != ok) {
            installVersionInput.setEnabled(ok);
        }
        float alpha302 = ok ? 1f : 0.45f;
        if (installVersionInput.getAlpha() != alpha302) {
            installVersionInput.setAlpha(alpha302);
        }
        if (installVersionLabel != null) {
            String label302 = installMulti
                    ? "版本（多包清单时不可用）" : "版本（可选）";
            if (!label302.equals(
                    installVersionLabel.getText().toString())) {
                installVersionLabel.setText(label302);
            }
        }
        String hint = "";
        if (installMulti) {
            hint = "多包清单：版本请写在包名后，如 flask==3.0.3，版本框已禁用。";
        } else {
            boolean hasEq302 = false;
            for (int i302 = from302; i302 + 1 < to302; i302++) {
                if (name302.charAt(i302) == '='
                        && name302.charAt(i302 + 1) == '=') {
                    hasEq302 = true;
                    break;
                }
            }
            if (hasEq302) {
                CharSequence ver302 = installVersionInput.getText();
                int vs302 = 0;
                int ve302 = ver302.length();
                while (vs302 < ve302
                        && ver302.charAt(vs302) <= ' ') {
                    vs302++;
                }
                while (ve302 > vs302
                        && ver302.charAt(ve302 - 1) <= ' ') {
                    ve302--;
                }
                if (ve302 > vs302) {
                    hint = "包名已带版本且版本框也填了，将以版本框的 "
                            + ver302.subSequence(vs302, ve302)
                            + " 为准。";
                }
            }
        }
        if (!hint.equals(installHint.getText().toString())) {
            installHint.setText(hint);
        }
        int vis302 = hint.isEmpty() ? View.GONE : View.VISIBLE;
        if (installHint.getVisibility() != vis302) {
            installHint.setVisibility(vis302);
        }
    }

    // ---------- 安装页常用区（原快速标签，P2-99 合并） ----------

    private void buildQuickSection() {
        Map<String, String> installed = installedMap();
        list.addView(section("常用库 · 点安装即装", QUICK_PURE.length, false));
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
        // Audit P2-106: QUICK_UNSUPPORTED was dead data; the note
        // mentioned scipy/opencv but never listed what cannot be
        // quick-installed or where to get it.
        list.addView(section("原生包 · 去「组合」下载库包",
                QUICK_UNSUPPORTED.length, false));
        LinearLayout nativeGroup = group();
        for (String[] row : QUICK_UNSUPPORTED) {
            String name = row[0];
            boolean have = installed.containsKey(PipCore.normalize(name))
                    || core.packProvides(name);
            addRow(nativeGroup, pkgRow(name,
                    row[1] + (have ? " · 已就绪" : " · 本页不可装，组合页有库包"),
                    have ? "已装" : "去组合",
                    have ? ACT_DONE : ACT_INSTALL,
                    have ? () -> Ui.notice(this, name + " 已就绪")
                            : () -> switchTab(TAB_PACKS), null));
        }
        list.addView(nativeGroup);
        list.addView(note("内置库在「库」页管理；scipy、opencv 等原生包在「组合」里下载库包。"));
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
                if (!isFinishing() && !isDestroyed() && currentTab == TAB_PACKS
                        && packSegment == 1) {
                    render(false);
                }
            });
        });
    }


    // ---------- 库包搜索与分类（327 个不能靠翻） ----------
    // GITHUB_PACKS 没有分类字段，按名称+描述（去掉括号里的
    // 依赖说明，避免 lxml 搜出一堆"需先装 lxml"）关键词归类；
    // 顺序即优先级，最后开发工具兜底，保证每个包都有归属。
    private static final String[] PACK_CATEGORIES = {
            "全部", "已安装", "数据科学", "AI/机器学习", "Web/网络",
            "数据库", "文档办公", "图像音视频", "加密安全", "地理地图",
            "云/API", "格式压缩", "开发工具"};
    private static final String[][] PACK_CATEGORY_RULES = {
            {"地理地图", "地理 gis 地图 投影 栅格 矢量 gdal shapely fiona rasterio pyogrio pyproj geopandas pyclipper 多边形"},
            {"图像音视频", "图像 视觉 音频 音视频 jpeg mp3 相机 coco opencv pyzbar 条码 imageio mutagen soundfile miniaudio soxr aubio lameenc pyav"},
            {"文档办公", "excel word ppt pdf 文档 表格 二维码 markdown 日历 docx pptx openpyxl xlsx xlrd reportlab fpdf qrcode tabulate prettytable docxtpl"},
            {"加密安全", "加密 密码哈希 签名 jwt oauth 认证 令牌 一次性密码 cryptography bcrypt argon2 pynacl pysodium ecdsa rsa pyotp authlib passlib opaque tgcrypto"},
            {"数据库", "数据库 sql mongo redis sqlite postgres mysql oracle elasticsearch neo4j duckdb surreal supabase alembic peewee tortoise apsw pymongo psycopg2 pymysql oracledb sqlalchemy sqlmodel motor aiomysql fakeredis mongomock"},
            {"AI/机器学习", "机器学习 神经 推理 大模型 nlp 自然语言 分词 模型权重 语音识别 向量检索 梯度提升 onnx tflite ncnn llama openai anthropic groq huggingface spacy nltk jieba tiktoken safetensors faiss xgboost sherpa thinc tokenizers scikit sklearn imbalanced optuna 超参 textblob vader sacremoses deep-translator 翻译"},
            {"数据科学", "数据分析 dataframe 科学计算 统计 图表 绘图 符号计算 小波 天文 生物 热物性 原子 股票 内部收益率 线性代数 约束求解 等高线 图计算 图算法 并行计算 列式 pandas polars scipy sympy networkx igraph plotly bokeh altair pygal pyecharts seaborn dash pyarrow pandera yfinance tushare baostock astropy ephem pyerfa coolprop biopython ase dask joblib"},
            {"云/API", "aws azure google-auth google-api firebase stripe twilio notion sendgrid resend qiniu 七牛 minio 对象存储 docker kubernetes boto3 ccxt 交易所 支付 短信 论文 学术 airtable arxiv semanticscholar habanero pyalex pusher plivo 邮件"},
            {"格式压缩", "json yaml toml msgpack protobuf 序列化 压缩 cbor orjson ujson jiter jq xmltodict zstandard brotli lz4 py7zr base58 编码 dill thrift"},
            {"Web/网络", "web http websocket asgi wsgi 爬虫 html xml rss mqtt ssh rpc grpc 局域网 dns 网卡 网络 socket telegram aiohttp tornado twisted flask django fastapi starlette uvicorn gunicorn hypercorn waitress bottle falcon cherrypy pyramid scrapy httpx curl primp pycurl websockets pyzmq zeroconf scapy paramiko fabric feedparser selectolax beautifulsoup lxml"},
    };

    /** 描述去掉括号注释（依赖/兼容说明），搜索与分类都用它。 */
    private static String packDescClean(String desc) {
        return desc.replaceAll("（[^）]*）", "").trim();
    }

    // Precomputed once: category + normalized haystack per
    // pack. Old code re-ran regex strip/toLower/split/contains
    // for all 327 packs on every keystroke and count pass.
    private static String[] packIndexHay;
    private static String[] packIndexCat;
    private static String[] packIndexName;
    private static Map<String, Integer> packCatCounts;
    // Pack id set + parsed size / size text (306 hot-path
    // batch 9): installedPackIds() asked isPackInstalled()
    // for all 327 packs on every debounced search keystroke
    // (synchronized loadPackMeta + File alloc each), and the
    // row builder re-parsed pack[3] + re-ran fmtSize (a
    // String.format) for every shown row. All three are
    // pure functions of the static pack table.
    private static java.util.Set<String> packIdSet306;
    private static long[] packIndexSize306;
    private static String[] packIndexSizeText306;

    private static synchronized void ensurePackIndex() {
        if (packIndexHay != null) return;
        int n = PipCore.GITHUB_PACKS.length;
        packIndexHay = new String[n];
        packIndexCat = new String[n];
        packIndexName = new String[n];
        packCatCounts = new HashMap<>();
        packIdSet306 = new HashSet<>();
        packIndexSize306 = new long[n];
        packIndexSizeText306 = new String[n];
        String[][] rules = new String[PACK_CATEGORY_RULES.length][];
        for (int i = 0; i < rules.length; i++) {
            rules[i] = PACK_CATEGORY_RULES[i][1].split(" ");
        }
        for (int i = 0; i < n; i++) {
            String[] pack = PipCore.GITHUB_PACKS[i];
            String clean = packDescClean(pack[1]);
            String hayRaw = (pack[0] + " " + clean)
                    .toLowerCase(java.util.Locale.ROOT);
            String cat = "开发工具";
            outer:
            for (int r = 0; r < rules.length; r++) {
                for (String kw : rules[r]) {
                    if (hayRaw.contains(kw)) {
                        cat = PACK_CATEGORY_RULES[r][0];
                        break outer;
                    }
                }
            }
            packIndexCat[i] = cat;
            packCatCounts.merge(cat, 1, Integer::sum);
            packIndexName[i] = pack[0].toLowerCase(java.util.Locale.ROOT);
            packIndexHay[i] = (pack[0] + " " + clean + " " + pack[5])
                    .toLowerCase(java.util.Locale.ROOT)
                    .replace('-', ' ').replace('_', ' ').replace('.', ' ');
            packIdSet306.add(pack[0]);
            long parsedSize306 = 0;
            try {
                parsedSize306 = Long.parseLong(pack[3]);
            } catch (Exception ignored) {}
            packIndexSize306[i] = parsedSize306;
            packIndexSizeText306[i] = fmtSize(parsedSize306);
        }
    }

    /** 名称/描述/import 任一命中；多词空格分隔须全中，
     *  - _ . 等价（scikit learn 能搜到 scikit-learn）。 */
    private static String[] queryTokens(String query) {
        return query.toLowerCase(java.util.Locale.ROOT)
                .replace('-', ' ').replace('_', ' ').replace('.', ' ')
                .trim().split("\s+");
    }

    private static boolean packMatchesQuery(int index, String[] tokens) {
        String hay = packIndexHay[index];
        for (String token : tokens) {
            if (!token.isEmpty() && !hay.contains(token)) return false;
        }
        return true;
    }

    /** 排序权重：名称开头 > 名称包含 > 仅描述命中。 */
    private static int packQueryRank(int index, String qLower) {
        String name = packIndexName[index];
        if (name.startsWith(qLower)) return 0;
        if (name.contains(qLower)) return 1;
        return 2;
    }


    private java.util.Set<String> installedPackIds() {
        // One meta load + its keys (306): the old body ran
        // isPackInstalled() -- synchronized loadPackMeta()
        // plus a fresh File/getAbsolutePath -- for all 327
        // packs per debounced search keystroke. Filtering
        // the meta keys by the pack id set yields exactly
        // {pack id : meta.has(id)} (ids are unique), so the
        // size and every contains() answer are unchanged
        // even if meta holds a stale non-pack key.
        ensurePackIndex();
        java.util.Set<String> ids = new java.util.HashSet<>();
        java.util.Iterator<String> keys306 =
                core.loadPackMeta().keys();
        while (keys306.hasNext()) {
            String id306 = keys306.next();
            if (packIdSet306.contains(id306)) ids.add(id306);
        }
        return ids;
    }

    private void refreshPackChips() {
        for (int i = 0; i < packChipViews.size()
                && i < PACK_CATEGORIES.length; i++) {
            boolean active = PACK_CATEGORIES[i].equals(packCategory);
            TextView chip = packChipViews.get(i);
            chip.setBackground(active ? Ui.selectionBg(this) : null);
            chip.setTextColor(active ? Ui.TEXT : Ui.MUTED);
            chip.setTypeface(active
                    ? android.graphics.Typeface.DEFAULT_BOLD
                    : android.graphics.Typeface.DEFAULT);
        }
    }

    /** Rebuild only pack results (search/category/pagination).
     *  Rows capped per page: inflating 327 rows into a
     *  ScrollView was the main jank; search narrows first. */
    private void updatePackResults() {
        if (packResultsBox == null) return;
        ensurePackIndex();
        PipCore.beginStatSnapshot();
        try {
            packResultsBox.removeAllViews();
            java.util.Set<String> installedIds = installedPackIds();
            int githubInstalled = installedIds.size();
            boolean filtering = !packFilter.trim().isEmpty()
                    || !"全部".equals(packCategory);
            String packQuery = packFilter.trim();
            String[] tokens = packQuery.isEmpty()
                    ? new String[0] : queryTokens(packQuery);
            List<Integer> shown = new ArrayList<>();
            for (int i = 0; i < PipCore.GITHUB_PACKS.length; i++) {
                String[] pack = PipCore.GITHUB_PACKS[i];
                boolean inst = installedIds.contains(pack[0]);
                if (!filtering && !githubExpanded && !inst) continue;
                if ("已安装".equals(packCategory) && !inst) continue;
                if (!"全部".equals(packCategory)
                        && !"已安装".equals(packCategory)
                        && !packCategory.equals(packIndexCat[i])) continue;
                if (tokens.length > 0 && !packMatchesQuery(i, tokens)) continue;
                shown.add(i);
            }
            if (!packQuery.isEmpty()) {
                String q = packQuery.toLowerCase(java.util.Locale.ROOT);
                // Rank once per pack: the comparator re-ran
                // startsWith/contains on both names per
                // comparison (327 packs, per search keystroke).
                java.util.Map<Integer, Integer> rank =
                        new java.util.HashMap<>();
                for (int idx : shown) {
                    rank.put(idx, packQueryRank(idx, q));
                }
                shown.sort((a, b) -> Integer.compare(
                        rank.get(a), rank.get(b)));
            }
            if (filtering) {
                LinearLayout resultRow = Ui.row(this);
                resultRow.setGravity(Gravity.CENTER_VERTICAL);
                StringBuilder rb = new StringBuilder("找到 ")
                        .append(shown.size()).append(" 个");
                if (!"全部".equals(packCategory)) {
                    rb.append(" · ").append(packCategory);
                }
                resultRow.addView(Ui.text(this, rb.toString(), 12, Ui.MUTED, false),
                        Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                TextView clearAll = Ui.text(this, "清空筛选", 13, Ui.BLUE_DARK, true);
                clearAll.setContentDescription(I18n.t(this, "清空筛选"));
                // Landscape16: ~32dp tall and 4dp from the
                // row end; meet the 44dp touch floor.
                clearAll.setGravity(Gravity.CENTER);
                clearAll.setMinHeight(Ui.dp(this, 44));
                clearAll.setMinWidth(Ui.dp(this, 44));
                clearAll.setPaddingRelative(Ui.dp(this, 8), Ui.dp(this, 8),
                        Ui.dp(this, 4), Ui.dp(this, 8));
                clearAll.setClickable(true);
                clearAll.setOnClickListener(v -> {
                    packCategory = "全部";
                    packShownLimit = PACK_PAGE;
                    refreshPackChips();
                    if (packFilterInput != null) packFilterInput.setText("");
                    packFilter = "";
                    updatePackResults();
                });
                resultRow.addView(clearAll);
                packResultsBox.addView(resultRow);
            }
            packResultsBox.addView(collapseHeader(
                    "GitHub 库包 · 已装 " + githubInstalled
                            + " / " + PipCore.GITHUB_PACKS.length,
                    -1, githubExpanded || filtering, () -> {
                        githubExpanded = !githubExpanded;
                        packShownLimit = PACK_PAGE;
                        updatePackResults();
                    }));
            LinearLayout github = group();
            int limit = Math.min(packShownLimit, shown.size());
            boolean scipyInstalled = installedIds.contains("scipy");
            for (int k = 0; k < limit; k++) {
                int packIdx306 = shown.get(k);
                String[] pack = PipCore.GITHUB_PACKS[packIdx306];
                boolean inst = installedIds.contains(pack[0]);
                final long size = packIndexSize306[packIdx306];
                String subtitle = "regex".equals(pack[0])
                        ? packIndexSizeText306[packIdx306]
                                + " · GitHub 下载"
                        : pack[5] + " · "
                                + packIndexSizeText306[packIdx306]
                                + " · GitHub 下载";
                if (!inst && PipCore.requiresScipyStack(pack[0])
                        && !scipyInstalled) {
                    subtitle += " · 先装 scipy 栈";
                } else if (!inst) {
                    java.util.List<String> missingDeps = core
                            .missingPackDependencies(pack[0],
                                    installedIds);
                    if (!missingDeps.isEmpty()) {
                        subtitle += " · 先装 "
                                + String.join("/", missingDeps) + " 包";
                    }
                }
                View grow = inst
                        ? flatTextRow(pack[1], subtitle + " · 已安装", "卸载",
                                ACT_UNINSTALL,
                                () -> confirmUninstallGithubPack(pack), null)
                        : flatTextRow(pack[1], subtitle,
                                "armeabi-v7a".equals(BuildConfig.APP_ABI)
                                        ? "32位不可用" : "下载安装",
                                "armeabi-v7a".equals(BuildConfig.APP_ABI)
                                        ? ACT_UNSUPPORTED : ACT_INSTALL,
                                () -> installGithubPack(pack), null);
                grow.setClickable(true);
                Ui.addRipple(grow, 0);
                grow.setOnClickListener(v -> {
                    if (busyBlock()) return;
                    boolean nowInst = core.isPackInstalled(pack[0]);
                    String info = "导入：" + pack[5] + "\n大小："
                            + fmtSize(size)
                            + "\n状态：" + (nowInst ? "已安装" : "未安装")
                            + "\n来源：GitHub Releases（packs-v1），sha256 校验";
                    if (nowInst) {
                        Ui.showDialog(this, pack[1], info, null,
                                new String[]{"取消", "卸载", "重新安装"},
                                new boolean[]{false, true, false},
                                new Ui.DialogButton[]{null,
                                        () -> confirmUninstallGithubPack(pack),
                                        () -> installGithubPack(pack)});
                    } else if ("armeabi-v7a".equals(BuildConfig.APP_ABI)) {
                        Ui.showDialog(this, pack[1], info
                                        + "\n32 位兼容版不可装此 64 位库包",
                                "知道了", false, null);
                    } else {
                        // Audit P2-108: detail dialog used to be a
                        // dead end ("知道了" only); install directly.
                        Ui.showDialog(this, pack[1], info, null,
                                new String[]{"取消", "下载安装"},
                                new boolean[]{false, false},
                                new Ui.DialogButton[]{null,
                                        () -> installGithubPack(pack)});
                    }
                });
                addFlatRow(github, grow);
            }
            if (github.getChildCount() == 0) {
                packResultsBox.addView(note(filtering
                        ? "没有匹配的库包，换个关键词或点「清空筛选」。"
                        : "还没装库包，点上方「展开」查看全部 "
                                + PipCore.GITHUB_PACKS.length + " 个，或直接在上方搜索。"));
            } else {
                packResultsBox.addView(github);
            }
            if (shown.size() > limit) {
                TextView more = flatButton("显示更多（已显示 " + limit
                        + " / " + shown.size() + "）");
                more.setContentDescription(I18n.t(this, "显示更多库包"));
                more.setOnClickListener(v -> {
                    packShownLimit += PACK_PAGE;
                    updatePackResults();
                });
                packResultsBox.addView(
                        Ui.capped(this, more, 560));
            }
            if (githubExpanded || filtering) {
                packResultsBox.addView(note(
                        "ddddocr 代码已内置，模型包在上方库包下载后可用；scipy / opencv 同样走上方库包。"));
            }
            applyBusy();
        } finally {
            PipCore.endStatSnapshot();
        }
    }

    private void buildPacks() {
        list.addView(note("一组库一键装齐，内置的直接就绪，其余按需下载。"));
        if ("armeabi-v7a".equals(BuildConfig.APP_ABI)) {
            list.addView(note("32 位兼容版（Python 3.11）：下面 GitHub 原生库包是 64 位"
                    + " Python 3.12 版，本版不可装（点行可看说明）；内置 numpy/pillow/"
                    + "matplotlib 可用，纯 Python 包在「安装」页正常装。"));
        }
        Map<String, String> installed = installedMap();
        ensurePackIndex();
        int githubInstalled = installedPackIds().size();
        // P2-107: GitHub 库包与组合方案分段，只展开一段，
        // 不再搜索+分类+库包+预制+我的全挤一页。
        LinearLayout segRow = Ui.row(this);
        String[] segLabels = {"GitHub 库包", "组合方案"};
        for (int i = 0; i < segLabels.length; i++) {
            final int seg = i;
            TextView segView = Ui.chip(this, segLabels[i],
                    packSegment == i);
            segView.setContentDescription(I18n.t(this, segLabels[i])
                    + (packSegment == i
                            ? I18n.sep(this) + I18n.t(this, "当前") : ""));
            segView.setOnClickListener(v -> {
                if (packSegment == seg) return;
                if (busyBlock()) return;
                packSegment = seg;
                render(false);
            });
            segRow.addView(segView, Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        LinearLayout.LayoutParams segP = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        segP.bottomMargin = Ui.dp(this, 6);
        // Tablet: the two segment chips each stretched to
        // half the 1040dp cap; centre at 560dp like the tab
        // bar above (296 landscape audit).
        list.addView(Ui.capped(this, segRow, 560), segP);
        if (packSegment == 0) {
        // 搜索框常驻组合页顶部（以前藏在「展开」后面，327 个
        // 根本翻不到）：输入即过滤名称/描述，分类 chips 再筛一层。
        LinearLayout field = Ui.row(this);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setBackground(Ui.bgStroke(Ui.CARD, Ui.BORDER, 10, this));
        field.setElevation(0);
        field.setMinimumHeight(Ui.dp(this, 48));
        field.setPaddingRelative(Ui.dp(this, 12), 0, Ui.dp(this, 8), 0);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_search);
        icon.setColorFilter(Ui.FAINT);
        icon.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        field.addView(icon, Ui.lp(Ui.dp(this, 20), Ui.dp(this, 20)));
        packFilterInput = new EditText(this);
        packFilterInput.setHint(I18n.t(this, "搜索 "
                + PipCore.GITHUB_PACKS.length + " 个库包，如 pandas、加密"));
        packFilterInput.setContentDescription(I18n.t(this, "搜索库包"));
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
                        packShownLimit = PACK_PAGE;
                        ui.postDelayed(packFilterTask, 120);
                    }
                });
        field.addView(packFilterInput,
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        // Landscape16: same dead magnifier/padding zone as
        // the search tab field.
        field.setOnClickListener(vPackField16 -> {
            packFilterInput.requestFocus();
            InputMethodManager immPack16 =
                    (InputMethodManager) getSystemService(
                            Context.INPUT_METHOD_SERVICE);
            if (immPack16 != null) {
                immPack16.showSoftInput(packFilterInput,
                        InputMethodManager.SHOW_IMPLICIT);
            }
        });
        TextView clear = Ui.text(this, "清空", 13, Ui.BLUE_DARK, true);
        clear.setContentDescription(I18n.t(this, "清空搜索"));
        // Landscape16: clear was ~38dp tall, under the 44dp
        // touch floor the search tab's icon clear meets.
        clear.setGravity(Gravity.CENTER);
        clear.setMinHeight(Ui.dp(this, 44));
        clear.setMinWidth(Ui.dp(this, 44));
        clear.setPaddingRelative(Ui.dp(this, 8), Ui.dp(this, 10),
                Ui.dp(this, 4), Ui.dp(this, 10));
        clear.setClickable(true);
        clear.setVisibility(packFilter.isEmpty() ? View.GONE : View.VISIBLE);
        clear.setOnClickListener(v -> packFilterInput.setText(""));
        packFilterInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,int a,int b,int c) {}
            @Override public void onTextChanged(CharSequence s,int a,int b,int c) {
                clear.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });
        field.addView(clear);
        LinearLayout.LayoutParams fp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        fp.topMargin = Ui.dp(this, 4);
        fp.bottomMargin = Ui.dp(this, 4);
        // Same 720dp search cap as the search tab
        // (landscape14).
        list.addView(Ui.capped(this, field, 720), fp);
        // 分类 chips：横向滑动，每类带数量；点选即筛，再点全部还原。
        Map<String, Integer> catCounts = packCatCounts;
        HorizontalScrollView catScroll = new HorizontalScrollView(this);
        catScroll.setHorizontalScrollBarEnabled(false);
        Ui.hFade(catScroll);
        // Centre chips when they fit the wide cap
        // (landscape14); narrow panes still scroll.
        catScroll.setFillViewport(true);
        LinearLayout catRow = Ui.row(this);
        catRow.setGravity(Gravity.CENTER);
        packChipViews.clear();
        for (String cat : PACK_CATEGORIES) {
            int n = "全部".equals(cat) ? PipCore.GITHUB_PACKS.length
                    : "已安装".equals(cat) ? githubInstalled
                    : catCounts.getOrDefault(cat, 0);
            TextView chip = Ui.chip(this, cat + " " + n,
                    cat.equals(packCategory));
            chip.setContentDescription(I18n.t(this, "分类 " + cat + " " + n + " 个"));
            chip.setOnClickListener(v -> {
                // Re-tapping the active category returns to
                // 全部 (310): the comment above always
                // promised 再点全部还原, but the handler
                // ignored the tap, so the only way out was
                // hunting the 全部 chip at the row start.
                packCategory = cat.equals(packCategory)
                        && !"全部".equals(cat) ? "全部" : cat;
                packShownLimit = PACK_PAGE;
                refreshPackChips();
                updatePackResults();
            });
            packChipViews.add(chip);
            catRow.addView(chip);
        }
        catScroll.addView(catRow);
        LinearLayout.LayoutParams cp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.bottomMargin = Ui.dp(this, 2);
        catScroll.setLayoutParams(cp);
        list.addView(catScroll);
        packResultsBox = Ui.col(this);
        list.addView(packResultsBox);
        updatePackResults();
        } else {
        packResultsBox = null;
        List<String[]> customs = customPacks();
        List<String[]> all = new ArrayList<>(Arrays.asList(PRESET_PACKS));
        all.addAll(customs);
        fetchPackSizes(all);
        list.addView(section("预制方案", PRESET_PACKS.length, false));
        LinearLayout preset = group();
        for (String[] pack : PRESET_PACKS) {
            addFlatRow(preset, packRow(pack, installed, null));
        }
        list.addView(preset);
        list.addView(section("我的方案", customs.size(), false));
        if (customs.isEmpty()) {
            list.addView(note("还没有自己的方案。把常用的几个库存成一个方案，"
                    + "换设备或重装后一键装齐。"));
            TextView addMine = Ui.text(this, "＋ 新建方案", 14, Ui.BLUE_DARK, true);
            addMine.setBackground(null);
            addMine.setMinHeight(Ui.dp(this, 44));
            addMine.setGravity(Gravity.CENTER);
            addMine.setClickable(true);
            Ui.addRipple(addMine, 0);
            addMine.setOnClickListener(v -> editPack(-1));
            actionViews.add(addMine);
            // Match the non-empty branch's centred 560dp
            // 新建方案 button (landscape14): this one spanned
            // the full tablet cap, left-aligned.
            list.addView(Ui.capped(this, addMine, 560));
        } else {
            LinearLayout mine = group();
            for (int i = 0; i < customs.size(); i++) {
                final int idx = i;
                addFlatRow(mine, packRow(customs.get(i), installed,
                        vPack18 -> packMenu(vPack18, idx)));
            }
            list.addView(mine);
            TextView add = flatButton("＋ 新建方案");
            add.setOnClickListener(v -> editPack(-1));
            actionViews.add(add);
            LinearLayout.LayoutParams ap = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            ap.topMargin = Ui.dp(this, 12);
            list.addView(Ui.capped(this, add, 560), ap);
        }
        }
    }

    private View packRow(String[] pack, Map<String, String> installed,
                         java.util.function.Consumer<View> onLongPress) {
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
            row = flatTextRow(pack[0], subtitle, "内置", ACT_BUILTIN,
                    () -> builtinNotice(pack[0]), onLongPress);
        } else if (ready >= total) {
            row = flatTextRow(pack[0], subtitle, "卸载", ACT_UNINSTALL,
                    () -> confirmUninstallPack(pack), onLongPress);
        } else {
            row = flatTextRow(pack[0], subtitle, ready == 0 ? "安装方案" : "继续安装",
                    ACT_INSTALL, () -> installPack(pack), onLongPress);
        }
        // Tap the row (not the action) to see every library.
        row.setClickable(true);
        Ui.addRipple(row, 0);
        row.setOnClickListener(v -> {
            if (!busyBlock()) showPackLibraries(pack, installed);
        });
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
        // Audit P2-108: same dead-end dialog as GitHub packs;
        // offer the row's action here too.
        int total = pack.length - 2;
        int ready = 0;
        int userInstalled = 0;
        for (int i = 2; i < pack.length; i++) {
            if (isBuiltin(pack[i]) || core.packProvides(pack[i])) ready++;
            else if (installed.containsKey(PipCore.normalize(pack[i]))) {
                ready++;
                userInstalled++;
            }
        }
        if (ready >= total && userInstalled == 0) {
            Ui.showDialog(this, pack[0] + " · 全部库", body.toString(),
                    "知道了", false, null);
        } else if (ready >= total) {
            Ui.showDialog(this, pack[0] + " · 全部库", body.toString(), null,
                    new String[]{"取消", "卸载"},
                    new boolean[]{false, true},
                    new Ui.DialogButton[]{null,
                            () -> confirmUninstallPack(pack)});
        } else {
            Ui.showDialog(this, pack[0] + " · 全部库", body.toString(), null,
                    new String[]{"取消", ready == 0 ? "安装方案" : "继续安装"},
                    new boolean[]{false, false},
                    new Ui.DialogButton[]{null, () -> installPack(pack)});
        }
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
                            new String[]{"关闭", "复制脱敏日志"}, null,
                            new Ui.DialogButton[]{null, () ->
                                    copyPipRedactedLog("方案 " + pack[0],
                                            TextUtils.join("\n", failures))});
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
                    if (busy) {
                        Ui.notice(this, "正在处理，稍等一下");
                        return;
                    }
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

    private void packMenu(View anchor18, int idx) {
        List<String[]> customs = customPacks();
        if (idx < 0 || idx >= customs.size()) return;
        Ui.showMenu(this, anchor18, customs.get(idx)[0], Arrays.asList(
                new Ui.MenuItem(R.drawable.ic_edit, "编辑方案", () -> editPack(idx)),
                new Ui.MenuItem(R.drawable.ic_trash, "删除方案", true, () ->
                    Ui.showDialog(this, "删除这个方案？", "只删方案配置，已装的库保留。", "删除", true, () -> {
                    List<String[]> packs = customPacks();
                    if (idx < packs.size()) packs.remove(idx);
                    saveCustomPacks(packs);
                    Ui.notice(this, "方案已删除（已装的库保留）");
                    render(false);
                }))),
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
        // Landscape16: a long package list was one
        // horizontally-scrolling line in the dialog, so
        // most of it was invisible while editing. Wrap to
        // three lines; parsing already splits on whitespace.
        pkgsInput.setSingleLine(false);
        pkgsInput.setMaxLines(3);
        pkgsInput.setGravity(Gravity.TOP | Gravity.START);
        LinearLayout.LayoutParams pp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.topMargin = Ui.dp(this, 10);
        form.addView(pkgsInput, pp);
        Ui.showDialog(this, existing == null ? "新建方案" : "编辑方案",
                "保存后在「组合」页一键安装；原生包需 App 预置，方案里放纯 Python 包。",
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
        // Dependency / mutual-exclusion gates around the
        // scipy stack (needs-stack packs without the stack,
        // numpy-1 packs on top of it): explain up front
        // instead of downloading into a broken combination.
        String blockReason = core.packInstallBlockReason(pack);
        if (!blockReason.isEmpty()) {
            Ui.showDialog(this, "装不了这个库包", blockReason,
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
                            new String[]{"关闭", "复制脱敏日志"}, null,
                            new Ui.DialogButton[]{null, () ->
                                    copyPipRedactedLog(pack[1],
                                            PipCore.friendlyError(e))});
                });
            }
            ui.post(this::refreshAfterChange);
        });
    }

    private void confirmUninstallGithubPack(String[] pack) {
        // Dependency gate: the scipy stack cannot go while
        // packs that need it are still installed.
        String blockReason = core.packUninstallBlockReason(pack[0]);
        if (!blockReason.isEmpty()) {
            Ui.showDialog(this, "卸载不了这个库包", blockReason,
                    "知道了", false, null);
            return;
        }
        if (busy) {
            Ui.notice(this, "正在处理，稍等一下");
            return;
        }
        Ui.showDialog(this, "卸载库包 " + pack[1] + "？",
                "将删除这个库包下载到本机的文件，之后 import 会找不到它。",
                null, new String[]{"取消", "卸载"}, new boolean[]{false, true},
                new Ui.DialogButton[]{null, () -> {
                    if (busy) {
                        Ui.notice(this, "正在处理，稍等一下");
                        return;
                    }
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
                                new String[]{"关闭", "复制脱敏日志", "切官方源重试"}, null,
                                new Ui.DialogButton[]{null,
                                        () -> copyPipRedactedLog(name, msg),
                                        () -> {
                                    core.setUseMirror(false);
                                    Ui.notice(this, "已切换到官方源，正在重试");
                                    render(false);
                                    install(name, version);
                                }});
                    } else {
                        Ui.showDialog(this, "安装失败", body, null,
                                new String[]{"关闭", "复制脱敏日志"}, null,
                                new Ui.DialogButton[]{null,
                                        () -> copyPipRedactedLog(name, msg)});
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
        // P2-109: 标签与安装输入一并统一禁用（安装标签留着看日志）。
        for (int i = 0; i < tabViews.size(); i++) {
            boolean ok = !busy || i == TAB_INSTALL || i == currentTab;
            tabViews.get(i).setEnabled(ok);
            tabViews.get(i).setAlpha(ok ? 1f : 0.45f);
        }
        if (installNameInput != null) {
            installNameInput.setEnabled(!busy);
            installNameInput.setAlpha(busy ? 0.55f : 1f);
        }
        if (installVersionInput != null) {
            boolean ok = !busy && !installMulti;
            installVersionInput.setEnabled(ok);
            installVersionInput.setAlpha(ok ? 1f : 0.45f);
        }
    }

    private boolean busyBlock() {
        if (!busy) return false;
        Ui.notice(this, "正在处理，完成后再操作；可到「安装」页看日志");
        return true;
    }

    /** vc392: copy install log with keys/paths masked. */
    private void copyPipRedactedLog(String name, String msg) {
        StringBuilder sb = new StringBuilder();
        for (String line : logLines) sb.append(line).append('\n');
        if (msg != null && !msg.isEmpty()) {
            sb.append("失败：").append(msg).append('\n');
        }
        String report = ConsoleMenu.redactedReport(
                "Pip 安装 " + name, null, sb.toString());
        boolean ok = Ui.copyToClipboard(this, "PyNova 脱敏日志", report);
        Ui.notice(this, ok ? "已复制脱敏日志" : "复制失败，日志太长");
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
            long now = System.currentTimeMillis();
            if (now - lastLogPaintAt >= 80) {
                ui.removeCallbacks(logPaintTask);
                logPaintTask.run();
            } else if (!logPaintPending) {
                logPaintPending = true;
                ui.postDelayed(logPaintTask,
                        80 - (now - lastLogPaintAt));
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

    /** Back (system key and top-bar arrow both land here,
     *  268 audit P0-5/P1-29): busy first — leaving mid
     *  install/uninstall shutdownNow()s the executor and can
     *  interrupt the job, so confirm; then a non-库 tab goes
     *  back to 库 instead of exiting the page outright. */
    @Override
    public void onBackPressed() {
        if (busy) {
            Ui.showDialog(this, "正在处理中",
                    "正在安装或卸载，退出可能中断当前操作，"
                            + "已装好的库不受影响。确定退出？",
                    "仍要退出", true, () -> super.onBackPressed());
            return;
        }
        if (currentTab != TAB_LIBRARY) {
            switchTab(TAB_LIBRARY);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (!isChangingConfigurations()) exec.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!busy) Ui.recreateIfThemeStale(this);
    }
}
