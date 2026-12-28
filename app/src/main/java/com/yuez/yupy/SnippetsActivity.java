package com.yuez.yupy;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.graphics.drawable.GradientDrawable;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Code library as a bottom-sheet window over the editor (not a page):
 * search + flat category tabs + flat text rows. Tap a row and it
 * inserts at the cursor immediately (result extra "code"); long-press
 * previews / edits custom ones. No cards, pills or preview boxes.
 */
public class SnippetsActivity extends Activity {

    private LinearLayout list;
    private LinearLayout chipRow;
    private TextView countView;
    private TextView totalView;
    private ScrollView listScroll;
    private EditText search;
    private String category = "全部";
    private View backdropView;
    private View sheetView;
    private boolean lastTwoColumn;
    private int lastSnippetColumns294;
    private boolean closing;
    private boolean firstRefresh = true;
    private List<String[]> pendingItems;
    private int pendingFrom;
    private int refreshGen;
    // Highlight query captured once per refresh (294
    // hot-path): highlighted() runs twice per row and the
    // old body re-read the search EditText, copied it with
    // toString().trim() and lowercased the needle for
    // every row -- and could disagree with the filter
    // visible() had just applied while a debounced
    // refresh was still pending. Rows now highlight with
    // exactly the query that filtered them.
    private String hlQuery = "";
    private String hlNeedle = "";
    private final android.os.Handler searchHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable pendingRefresh = this::refresh;
    // Fewer, wider tabs (Yue: 标签减少): data categories stay
    // as-is, the tab row groups them.
    private static final String[] TABS = {"全部", "我的", "控制",
            "函数", "文件", "模板", "字符", "列表", "网络", "数据",
            "工具", "动作"};
    private String searchScope = "全局";
    // Lowercase search index for the builtins, built once:
    // visible() used to toLowerCase title+code+category of all
    // 300 snippets on every search keystroke.
    private static String[][] builtinLower;
    // Cached builtin row arrays {cat,title,code,key}: visible()
    // rebuilt all 300 (plus a key concat each) on every refresh
    // and search keystroke. Rows never mutate item arrays;
    // overridden builtins still get a fresh array below.
    private static String[][] builtinItems;
    // Custom-snippet search index (302 hot-path batch 5):
    // builtins had a lowercase index, but every custom
    // snippet re-lowercased title/code/category on every
    // debounced search keystroke, and row() re-concatenated
    // title+whole-code for keyOf() on every row build.
    // Custom item arrays are never mutated in place (edit /
    // import / load all install a fresh array), so identity
    // is a sound key; weak keys let deleted/edited items
    // drop out. Lowercase fields fill lazily per scope, so
    // a title-only search never lowercases the code.
    // UI thread only, like visible()/row().
    private final java.util.Map<String[], String[]>
            customLower302 = new java.util.WeakHashMap<>();
    private final java.util.Map<String[], String>
            customKey302 = new java.util.WeakHashMap<>();

    private String[] lower302(String[] item) {
        String[] cached302 = customLower302.get(item);
        if (cached302 == null) {
            cached302 = new String[3];
            customLower302.put(item, cached302);
        }
        return cached302;
    }
    private boolean manageMode;
    private boolean lastNarrowL20;
    private boolean previewFull;
    // 269 manage action bar: selected count + share/delete/
    // exit stay visible at the sheet bottom in manage mode
    // instead of hiding inside the top menu.
    private LinearLayout manageBar;
    private TextView manageCount;
    private TextView manageShare;
    private TextView manageDelete;
    private final java.util.Set<String> selectedKeys =
            new java.util.HashSet<>();

    // Selection identity is title+code: two custom snippets may
    // share a title and must not select/delete together.
    private static String customKey(String[] item) {
        return item[1] + "\0" + item[2];
    }

    private boolean inTab(String cat) {
        return "全部".equals(category) || category.equals(cat);
    }
    private final List<String[]> custom = new ArrayList<>();
    private final List<String> recentKeys = new ArrayList<>();
    private final java.util.Set<String> favoriteKeys = new java.util.HashSet<>();
    // Built-in edits: key = category + "\0" + original title,
    // value = {editedTitle, editedCode}. Reset removes the entry.
    private final java.util.Map<String, String[]> overrides =
            new java.util.HashMap<>();

    private FrameLayout.LayoutParams sheetLayoutParams() {
        // Tablet/landscape has room for a wider sheet (code
        // previews truncated at 620dp); short-height phone
        // landscape needs the extra height or header+search+
        // chips leave only a couple of rows visible. Window
        // size, not display size (vc291 landscape audit):
        // in split-screen the sheet was sized for the whole
        // display and clipped by its own pane.
        int screenDp = getResources().getConfiguration()
                .screenWidthDp;
        // >=1080dp widens to 1040dp for the three-column tier
        // (vc294): at the old 880dp cap a snippet cell was
        // ~277dp and the category chip starved the title.
        int widthCap = screenDp >= 1080 ? 1040
                : screenDp >= 900 ? 880
                : screenDp >= 720 ? 760 : 620;
        int width = Math.min((int) (Ui.windowWidthPx(this) * 0.94f),
                Ui.dp(this, widthCap));
        int height = (int) (Ui.windowHeightPx(this)
                * (Ui.isCompactHeight(this) ? 0.94f : 0.82f));
        return new FrameLayout.LayoutParams(width, height);
    }

    @Override
    public void onConfigurationChanged(
            android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Rotation/split-screen: the sheet size was baked at build
        // time; recompute so the header stays reachable landscape.
        if (sheetView != null) {
            FrameLayout.LayoutParams lp = sheetLayoutParams();
            lp.gravity = Gravity.CENTER;
            sheetView.setLayoutParams(lp);
        }
        // Column count flips with the sheet width; rebuild
        // rows in place, keeping the scroll position.
        boolean two = Ui.twoColumn(this);
        int colsSnippet294 = Ui.columnCount(this);
        // Landscape20: dragging across the narrow tier
        // within one column count kept the category chip
        // baked at build, starving titles in the narrow
        // pane (or hiding it after widening back).
        boolean narrowL20 = Ui.isNarrow(this);
        boolean narrowFlipL20 = narrowL20 != lastNarrowL20;
        lastNarrowL20 = narrowL20;
        if ((colsSnippet294 != lastSnippetColumns294
                || narrowFlipL20)
                && list != null) {
            lastTwoColumn = two;
            lastSnippetColumns294 = colsSnippet294;
            int y = listScroll == null ? 0 : listScroll.getScrollY();
            refresh();
            if (listScroll != null) {
                listScroll.post(() -> {
                    listScroll.scrollTo(0, y);
                    maybeBuildMore();
                });
            }
        }
    }

    @Override
    protected void onDestroy() {
        searchHandler.removeCallbacks(pendingRefresh);
        super.onDestroy();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        loadCustom();
        loadOverrides();
        loadState();
        android.content.SharedPreferences uiPrefs =
                getSharedPreferences("snippets", MODE_PRIVATE);
        previewFull = uiPrefs.getBoolean("preview_full", false);
        category = uiPrefs.getString("ui_category", "全部");
        searchScope = uiPrefs.getString("ui_scope", "全局");
        buildUi();
        lastNarrowL20 = Ui.isNarrow(this);
        lastTwoColumn = Ui.twoColumn(this);
        lastSnippetColumns294 = Ui.columnCount(this);
        // Fresh open starts clean (audit P2-118): category and
        // scope are kept, but an old search term + mid-list
        // scroll made reopening land in stale results. Only a
        // process-death restore (savedInstanceState) brings the
        // search/scroll back.
        if (savedInstanceState != null) {
            String savedSearch = uiPrefs.getString("ui_search", "");
            if (!savedSearch.isEmpty()) search.setText(savedSearch);
            refresh();
            int savedY = uiPrefs.getInt("ui_scroll_y", 0);
            if (savedY > 0) listScroll.postDelayed(() -> {
                listScroll.scrollTo(0, savedY);
                maybeBuildMore();
            }, 80);
        } else {
            refresh();
        }
    }

    private void buildUi() {
        // Window over the editor: dim backdrop + centred
        // floating panel (audit P3-134: not a bottom sheet,
        // no slide-up, no drag handle).
        getWindow().setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        FrameLayout backdrop = new FrameLayout(this);
        backdropView = backdrop;
        backdrop.setBackgroundColor(0x66000000);
        backdrop.setOnClickListener(v -> finish());

        LinearLayout sheet = Ui.col(this);
        sheet.setBackground(Ui.panelBg(14, this));
        sheet.setClickable(true);
        FrameLayout.LayoutParams sheetLp = sheetLayoutParams();
        sheetLp.gravity = Gravity.CENTER;
        backdrop.addView(sheet, sheetLp);
        backdrop.setOnApplyWindowInsetsListener((v, insets) -> {
            int ime = 0;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                ime = insets.getInsets(
                        android.view.WindowInsets.Type.ime()).bottom;
            } else {
                ime = insets.getSystemWindowInsetBottom();
            }
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) sheet.getLayoutParams();
            int baseH = sheetLayoutParams().height;
            lp.height = Math.max(Math.min(Ui.dp(this, 320), baseH),
                    Math.min(baseH,
                            v.getHeight() - ime - Ui.dp(this, 24)));
            lp.bottomMargin = ime > 0 ? ime / 2 : 0;
            sheet.setLayoutParams(lp);
            return insets;
        });
        sheetView = sheet;

        LinearLayout header = Ui.row(this);
        header.setPaddingRelative(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 8), 0);
        LinearLayout titles = Ui.col(this);
        LinearLayout titleRow = Ui.row(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(Ui.text(this, "代码库", 17, Ui.TEXT, true));
        totalView = Ui.text(this, "", 12, Ui.MUTED, false);
        LinearLayout.LayoutParams totalLp = Ui.lp(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        totalLp.setMarginStart(Ui.dp(this, 8));
        titleRow.addView(totalView, totalLp);
        titles.addView(titleRow);
        header.addView(titles, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ImageView add = Ui.iconBtn(this, R.drawable.ic_plus, "新建我的代码");
        add.setOnClickListener(v -> editCustom(-1));
        header.addView(add);
        ImageView menuBtn = Ui.iconBtn(this, R.drawable.ic_dots, "代码库菜单");
        menuBtn.setOnClickListener(v -> showLibraryMenu(v));
        header.addView(menuBtn);
        ImageView close = Ui.iconBtn(this, R.drawable.ic_close, "关闭");
        close.setOnClickListener(v -> finish());
        header.addView(close);
        sheet.addView(header);

        LinearLayout searchRow = Ui.row(this);
        searchRow.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), 0);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        search = Ui.input(this, "搜索标题或代码", "");
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                searchHandler.removeCallbacks(pendingRefresh);
                searchHandler.postDelayed(pendingRefresh, 120);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        ImageView searchIcon = new ImageView(this);
        searchIcon.setImageResource(R.drawable.ic_search);
        searchIcon.setColorFilter(Ui.MUTED);
        int sp = Ui.dp(this, 6);
        searchIcon.setPadding(sp, sp, sp, sp);
        // Landscape16: the magnifier was a dead tap zone
        // beside the input; tapping it now focuses search.
        searchIcon.setClickable(true);
        Ui.addRipple(searchIcon, 999);
        searchIcon.setContentDescription(I18n.t(this, "搜索"));
        searchIcon.setOnClickListener(vIcon16 -> {
            search.requestFocus();
            android.view.inputmethod.InputMethodManager imm16 =
                    (android.view.inputmethod.InputMethodManager)
                            getSystemService(
                                    android.content.Context
                                            .INPUT_METHOD_SERVICE);
            if (imm16 != null) {
                imm16.showSoftInput(search,
                        android.view.inputmethod
                                .InputMethodManager.SHOW_IMPLICIT);
            }
        });
        // Landscape18: clickable magnifier was a 36dp
        // target; 44dp floor, hidden in narrow panes by
        // the layout listener below so the input keeps
        // its width there (the input itself still taps).
        searchRow.addView(searchIcon, Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        searchRow.addView(search, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView scopeBtn = Ui.text(this, searchScope, 12, Ui.BLUE_DARK, true);
        scopeBtn.setGravity(Gravity.CENTER);
        scopeBtn.setMinHeight(Ui.dp(this, 44));
        scopeBtn.setMinWidth(Ui.dp(this, 44));
        scopeBtn.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
        scopeBtn.setContentDescription(I18n.t(this, "搜索范围"));
        scopeBtn.setClickable(true);
        Ui.addRipple(scopeBtn, 6);
        scopeBtn.setOnClickListener(v -> {
            java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
            for (String sc : new String[]{"全局", "标题", "内容", "分类"}) {
                items.add(new Ui.MenuItem(R.drawable.ic_search, sc,
                        sc.equals(searchScope) ? "当前" : null, () -> {
                    searchScope = sc;
                    scopeBtn.setText(sc);
                    refresh();
                }));
            }
            Ui.showMenu(this, v, "搜索范围", items, false);
        });
        searchRow.addView(scopeBtn);
        // Explicit clear button, only while searching (audit
        // P2-111: the count text used to secretly be the clear
        // button with no affordance; count is display-only now).
        ImageView clearSearch = Ui.iconBtn(this, R.drawable.ic_close,
                "清除搜索");
        clearSearch.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        clearSearch.setVisibility(search.getText().length() == 0
                ? View.GONE : View.VISIBLE);
        clearSearch.setOnClickListener(v -> search.setText(""));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                clearSearch.setVisibility(s.length() == 0
                        ? View.GONE : View.VISIBLE);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        searchRow.addView(clearSearch);
        countView = Ui.text(this, "", 12, Ui.MUTED, false);
        countView.setMinHeight(Ui.dp(this, 44));
        countView.setGravity(Gravity.CENTER);
        // Landscape20: at 360-400dp the count wrapped
        // tall and squeezed the search input; one line,
        // ellipsised, long-press for the full count.
        countView.setSingleLine(true);
        countView.setEllipsize(
                android.text.TextUtils.TruncateAt.END);
        Ui.bindLongPressFullText(this, countView,
                "完整条数");
        // Landscape22: dead tap on the 44dp count;
        // truncated count opens in full on tap too.
        countView.setOnClickListener(v -> {
            if (Ui.isTruncated(countView)) {
                Ui.showInfoDialog(this, "完整条数",
                        countView.getText().toString());
            }
        });
        searchRow.addView(countView);
        sheet.addView(searchRow);

        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        Ui.hFade(chipScroll);
        // Wide sheet: centre the tab row instead of leaving
        // the right third empty (landscape14); narrower
        // panes still scroll from the start.
        chipScroll.setFillViewport(true);
        chipRow = Ui.row(this);
        chipRow.setGravity(Gravity.CENTER);
        chipRow.setPadding(Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 2));
        chipScroll.addView(chipRow);
        sheet.addView(chipScroll);
        buildChips();

        ScrollView scroll = new ScrollView(this);
        // vc355: bottom/top fade so a half-cut last row reads
        // as "more below", not as a clipped card edge.
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(Ui.dp(this, 28));
        scroll.setOnScrollChangeListener(
                (v, x, y, ox, oy) -> maybeBuildMore());
        listScroll = scroll;
        list = Ui.col(this);
        int pad = Ui.dp(this, 16);
        list.setPadding(pad, Ui.dp(this, 2), pad, Ui.dp(this, 20));
        scroll.addView(list);
        sheet.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        sheet.addView(buildManageBar());
        // Compact-height / narrow trims re-derived on layout
        // (landscape14): header+search+chips chrome was baked
        // tall, leaving a phone-landscape sheet barely two
        // rows; and in a narrow split pane the fixed icon+
        // scope+clear+count squeezed the search input to
        // ~60dp. The count is the expendable piece there
        // (the list itself shows the result size).
        sheet.addOnLayoutChangeListener(
                (snipV14, snipL14, snipT14, snipR14, snipB14,
                        snipOl14, snipOt14, snipOr14,
                        snipOb14) -> {
                    boolean snipCompact14 =
                            Ui.isCompactHeight(this);
                    int snipHeadTop14 = Ui.dp(this,
                            snipCompact14 ? 6 : 12);
                    if (header.getPaddingTop()
                            != snipHeadTop14) {
                        header.setPaddingRelative(
                                Ui.dp(this, 16), snipHeadTop14,
                                Ui.dp(this, 8), 0);
                    }
                    int snipChipTop14 = Ui.dp(this,
                            snipCompact14 ? 4 : 10);
                    if (chipRow.getPaddingTop()
                            != snipChipTop14) {
                        chipRow.setPadding(Ui.dp(this, 8),
                                snipChipTop14, Ui.dp(this, 8),
                                Ui.dp(this, 2));
                    }
                    int snipCountVis14 = Ui.isNarrow(this)
                            ? View.GONE : View.VISIBLE;
                    if (searchIcon.getVisibility()
                            != snipCountVis14) {
                        searchIcon.setVisibility(snipCountVis14);
                    }
                    if (countView.getVisibility()
                            != snipCountVis14) {
                        countView.setVisibility(snipCountVis14);
                    }
                });
        Ui.safeBottomOnly(list);
        setContentView(backdrop);
        // Smooth popup: sheet slides up with decelerate easing,
        // backdrop fades in (was a hard cut).
        backdrop.setAlpha(0f);
        backdrop.animate().alpha(1f).setDuration(200).start();
        sheet.post(() -> {
            sheet.setTranslationY(sheet.getHeight() * 0.35f);
            sheet.setAlpha(0.6f);
            sheet.animate().translationY(0f).alpha(1f)
                    .setDuration(280)
                    .setInterpolator(new android.view.animation
                            .DecelerateInterpolator(1.6f))
                    .start();
        });
    }

    @Override
    public void finish() {
        getSharedPreferences("snippets", MODE_PRIVATE).edit()
                .putString("ui_category", category)
                .putString("ui_scope", searchScope)
                .putString("ui_search",
                        search == null ? "" : search.getText().toString())
                .putInt("ui_scroll_y",
                        listScroll == null ? 0 : listScroll.getScrollY())
                .apply();
        if (closing || sheetView == null) {
            super.finish();
            return;
        }
        closing = true;
        if (backdropView != null) {
            backdropView.animate().alpha(0f).setDuration(180).start();
        }
        sheetView.animate()
                .translationY(sheetView.getHeight() * 0.4f)
                .alpha(0.4f).setDuration(200)
                .setInterpolator(new android.view.animation
                        .AccelerateInterpolator(1.4f))
                .withEndAction(super::finish)
                .start();
    }

    private void buildChips() {
        chipRow.removeAllViews();
        java.util.List<String> shown = new java.util.ArrayList<>(
                java.util.Arrays.asList(TABS));
        for (String cat : shown) {
            // Square slight-round category tabs (reference layout),
            // PyNova flat palette; selected stays soft, never black.
            boolean active = cat.equals(category);
            TextView chip = Ui.text(this, cat, 12,
                    active ? Ui.TEXT : Ui.MUTED, active);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setMinimumHeight(Ui.dp(this, 44));
            chip.setMinimumWidth(Ui.dp(this, 44));
            chip.setPadding(Ui.dp(this, 4), Ui.dp(this, 4),
                    Ui.dp(this, 4), Ui.dp(this, 4));
            chip.setBackground(active
                    ? Ui.bgStrokeWidth(Ui.TRACK, Ui.panelBorder(), 6, 1f, this)
                    : null);
            Ui.addRipple(chip, 6);
            chip.setClickable(true);
            Ui.pressable(chip);
            chip.setOnClickListener(v -> {
                category = cat;
                buildChips();
                refresh();
            });
            if (chipRow.getChildCount() > 0) chipRow.addView(Ui.spacer(this, 3, 1));
            chipRow.addView(chip);
        }
    }

    private List<String[]> visible() {
        // refresh() just captured hlNeedle as exactly this
        // trimmed/lowercased query; re-reading the EditText
        // copied it again per refresh (302). visible() is
        // only called from refresh().
        String q = hlNeedle;
        if (builtinLower == null) {
            builtinLower = new String[Snippets.BUILTIN.length][];
            builtinItems = new String[Snippets.BUILTIN.length][];
            for (int i = 0; i < Snippets.BUILTIN.length; i++) {
                String[] b = Snippets.BUILTIN[i];
                builtinLower[i] = new String[]{
                        b[0].toLowerCase(java.util.Locale.ROOT),
                        b[1].toLowerCase(java.util.Locale.ROOT),
                        b[2].toLowerCase(java.util.Locale.ROOT)};
                builtinItems[i] = new String[]{b[0], b[1], b[2],
                        b[0] + "\0" + b[1]};
            }
        }
        List<String[]> out = new ArrayList<>();
        // The user's own snippets first (newest stored at index 0),
        // builtins below.
        for (String[] item : custom) {
            if (!inTab(item[0])) continue;
            if (!q.isEmpty()
                    && !matchesQuery(item, lower302(item), q)) {
                continue;
            }
            out.add(item);
        }
        for (int i = 0; i < Snippets.BUILTIN.length; i++) {
            String[] b = Snippets.BUILTIN[i];
            if (!inTab(b[0])) continue;
            String key = builtinItems[i][3];
            String[] ov = overrides.get(key);
            String[] item = ov != null
                    ? new String[]{b[0], ov[0], ov[1], key}
                    : builtinItems[i];
            if (!q.isEmpty()
                    && !matchesQuery(item, ov != null ? null : builtinLower[i], q)) {
                continue;
            }
            out.add(item);
        }
        if (q.isEmpty()) {
            // Rank map once: the comparator used to indexOf()
            // both keys on every comparison.
            java.util.Map<String, Integer> recentRank =
                    new java.util.HashMap<>();
            for (int i = 0; i < recentKeys.size(); i++) {
                recentRank.putIfAbsent(recentKeys.get(i), i);
            }
            // Decorate once: keyOf(custom) concatenates title +
            // whole code, and the comparator used to rebuild +
            // rehash that string four times per comparison.
            java.util.IdentityHashMap<String[], int[]> rank =
                    new java.util.IdentityHashMap<>();
            for (String[] item : out) {
                String k = keyOf(item);
                rank.put(item, new int[]{
                        favoriteKeys.contains(k) ? 0 : 1,
                        recentRank.getOrDefault(k, 999)});
            }
            out.sort((a, b) -> {
                int[] ra = rank.get(a);
                int[] rb = rank.get(b);
                if (ra[0] != rb[0]) return ra[0] - rb[0];
                return ra[1] - rb[1];
            });
        }
        return out;
    }

    /** lower = {cat,title,code} lowercase cache (builtin:
     *  fully precomputed; custom: lazily filled, see
     *  customLower302), or null to lowercase on the fly
     *  (overridden builtins, whose item array is rebuilt
     *  per visible() call so identity caching cannot hit). */
    private boolean matchesQuery(String[] item, String[] lower,
                                 String q) {
        // Scope-first short-circuit (291 hot-path): fields
        // are only lowercased as needed, and now only once
        // per custom item across keystrokes (302).
        if ("标题".equals(searchScope)) {
            return lowerField302(item, lower, 1).contains(q);
        }
        if ("内容".equals(searchScope)) {
            return lowerField302(item, lower, 2).contains(q);
        }
        if ("分类".equals(searchScope)) {
            return lowerField302(item, lower, 0).contains(q);
        }
        return lowerField302(item, lower, 1).contains(q)
                || lowerField302(item, lower, 2).contains(q)
                || lowerField302(item, lower, 0).contains(q);
    }

    private static String lowerField302(String[] item,
                                        String[] lower, int idx) {
        if (lower == null) {
            return item[idx].toLowerCase(java.util.Locale.ROOT);
        }
        String field302 = lower[idx];
        if (field302 == null) {
            field302 = item[idx].toLowerCase(java.util.Locale.ROOT);
            lower[idx] = field302;
        }
        return field302;
    }

    private View buildManageBar() {
        manageBar = Ui.row(this);
        manageBar.setGravity(Gravity.CENTER_VERTICAL);
        manageBar.setPaddingRelative(Ui.dp(this, 16), Ui.dp(this, 4),
                Ui.dp(this, 8), Ui.dp(this, 8));
        manageBar.setVisibility(View.GONE);
        manageCount = Ui.text(this, "已选 0 条", 13, Ui.TEXT, true);
        // Landscape16: in a narrow split pane / large font
        // the three 56dp buttons squeezed the count into a
        // wrapped two-line label and grew the bar height.
        manageCount.setSingleLine(true);
        manageCount.setEllipsize(
                android.text.TextUtils.TruncateAt.END);
        // Landscape20: ellipsised count had no full-text
        // path and a ~18dp long-press target.
        manageCount.setMinHeight(Ui.dp(this, 44));
        manageCount.setGravity(Gravity.CENTER_VERTICAL);
        Ui.bindLongPressFullText(this, manageCount,
                "完整已选数");
        // Landscape22: same dead tap as the search count.
        manageCount.setOnClickListener(v -> {
            if (Ui.isTruncated(manageCount)) {
                Ui.showInfoDialog(this, "完整已选数",
                        manageCount.getText().toString());
            }
        });
        manageBar.addView(manageCount,
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        manageShare = manageBarButton("分享", Ui.BLUE_DARK,
                () -> shareCustom(true));
        manageBar.addView(manageShare);
        manageDelete = manageBarButton("删除", Ui.RED,
                this::deleteSelected);
        manageBar.addView(manageDelete);
        manageBar.addView(manageBarButton("退出", Ui.MUTED,
                this::exitManageMode));
        return manageBar;
    }

    private TextView manageBarButton(String label, int color,
                                     Runnable action) {
        TextView b = Ui.text(this, label, 13, color, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(Ui.dp(this, 44));
        // Landscape18: 3x56dp buttons starved the count
        // label in a narrow split pane; 48dp still clears
        // the 44dp floor for a two-character label.
        b.setMinWidth(Ui.dp(this, 48));
        b.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        b.setClickable(true);
        Ui.addRipple(b, 6);
        Ui.pressable(b);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private void updateManageBar() {
        if (manageBar == null) return;
        manageBar.setVisibility(manageMode ? View.VISIBLE : View.GONE);
        if (!manageMode) return;
        int n = selectedKeys.size();
        manageCount.setText(I18n.t(this, "已选 " + n + " 条"));
        boolean any = n > 0;
        for (TextView b : new TextView[]{manageShare, manageDelete}) {
            b.setEnabled(any);
            b.setAlpha(any ? 1f : 0.35f);
        }
    }

    private void exitManageMode() {
        manageMode = false;
        selectedKeys.clear();
        refresh();
    }

    private void deleteSelected() {
        if (selectedKeys.isEmpty()) return;
        Ui.showDialog(this, "删除所选代码？",
                "共 " + selectedKeys.size() + " 条，删除后不可恢复。",
                "删除", true, () -> {
                    custom.removeIf(it ->
                            selectedKeys.contains(customKey(it)));
                    selectedKeys.clear();
                    saveCustom();
                    refresh();
                });
    }

    private void refresh() {
        updateManageBar();
        refreshGen++;
        hlQuery = search == null ? ""
                : search.getText().toString().trim();
        hlNeedle = hlQuery.toLowerCase(java.util.Locale.ROOT);
        pendingItems = null;
        List<String[]> items = visible();
        int total = custom.size() + Snippets.BUILTIN.length;
        // One count, not two (274, audit P2-119): filtered shows
        // "N / 共 M 条", unfiltered just the total; the title-side
        // total is hidden to stop saying the same number twice.
        if (totalView != null) totalView.setVisibility(View.GONE);
        countView.setText(I18n.t(this, items.size() == total
                ? "共 " + total + " 条"
                : items.size() + " / 共 " + total + " 条"));
        list.removeAllViews();
        if (items.isEmpty()) {
            list.addView(Ui.emptyState(this, R.drawable.ic_book, "没有找到代码",
                    "换个关键字，或点右上角加号新建自己的代码"));
            return;
        }
        // Windowed: first 24 rows now (~2 screens), the rest as
        // the user scrolls near the bottom. Building 36 rows +
        // measuring the whole ScrollView list per search
        // keystroke measured p50 18ms / p90 48ms.
        int first = Math.min(items.size(), 24);
        addSnippetRows(items, 0, first);
        if (first < items.size()) {
            pendingItems = items;
            pendingFrom = first;
            list.post(this::maybeBuildMore);
        }
        if (firstRefresh) {
            firstRefresh = false;
            Ui.enterChildren(list, 12);
        }
    }

    private void maybeBuildMore() {
        if (pendingItems == null || listScroll == null
                || list == null) return;
        int viewport = listScroll.getHeight();
        if (viewport <= 0) return;
        int remaining = list.getHeight()
                - (listScroll.getScrollY() + viewport);
        if (remaining > viewport) return;
        int gen = refreshGen;
        // Batch stays a whole number of rows in every tier
        // (vc294): 16 aligned to pairs but left a filler gap
        // mid-list in the three-column tier.
        int batch294 = Ui.columnCount(this) >= 3 ? 24 : 16;
        int to = Math.min(pendingItems.size(),
                pendingFrom + batch294);
        addSnippetRows(pendingItems, pendingFrom, to);
        pendingFrom = to;
        if (pendingFrom >= pendingItems.size()) {
            pendingItems = null;
        } else if (gen == refreshGen) {
            list.post(this::maybeBuildMore);
        }
    }

    /** Snippet columns inside the wide tablet sheet (three
     *  at >=1080dp in the widened 1040dp sheet, vc294);
     *  windowed batches stay aligned to whole rows. */
    private void addSnippetRows(List<String[]> items,
            int from, int to) {
        List<View> rows = new ArrayList<>();
        for (int i = from; i < to; i++) {
            rows.add(row(i + 1, items.get(i)));
        }
        Ui.addRows(list, rows, Ui.columnCount(this));
    }

    private View row(int index, String[] item) {
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.flatHairline(this));
        row.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        // No "No.N" badge (274, audit P2-113): it was not a stable
        // number (changed with filter/sort) and squeezed the title.
        row.setPaddingRelative(Ui.dp(this, 4), Ui.dp(this, 4),
                0, Ui.dp(this, 4));
        LinearLayout texts = Ui.col(this);
        TextView snippetTitle = Ui.text(this, "", 15, Ui.TEXT, true);
        snippetTitle.setText(highlighted(item[1]));
        // Audit P2-114: long titles were single-line truncated.
        snippetTitle.setMaxLines(2);
        snippetTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        snippetTitle.setContentDescription(item[1]);
        texts.addView(snippetTitle);
        final ImageView[] boxRef = new ImageView[1];
        if (manageMode && item.length <= 3) {
            ImageView box = new ImageView(this);
            boxRef[0] = box;
            box.setImageResource(selectedKeys.contains(customKey(item))
                    ? R.drawable.ic_checkbox : R.drawable.ic_square);
            box.setColorFilter(Ui.BLUE_DARK);
            int bp = Ui.dp(this, 6);
            box.setPadding(bp, bp, bp, bp);
            row.addView(box, Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        }
        String firstLine;
        if (previewFull) {
            firstLine = item[2].replace("$0", "").trim();
        } else {
            int nl = item[2].indexOf('\n');
            firstLine = (nl >= 0 ? item[2].substring(0, nl)
                    : item[2]).replace("$0", "");
        }
        TextView preview = Ui.text(this, "", 12, Ui.MUTED, false);
        preview.setText(highlighted(firstLine));
        preview.setSingleLine(!previewFull);
        if (previewFull) preview.setMaxLines(6);
        preview.setEllipsize(android.text.TextUtils.TruncateAt.END);
        preview.setContentDescription(I18n.t(this, previewFull && !manageMode
                ? "点按看全文：" + firstLine : firstLine));
        if (previewFull && !manageMode) {
            // Audit P2-115: full preview still ellipsizes at 6
            // lines and the only way to the full text was the
            // hidden long-press menu; tapping the preview opens
            // it (row tap still inserts immediately).
            preview.setClickable(true);
            Ui.addRipple(preview, 0);
            preview.setOnClickListener(v -> Ui.showDialog(this, item[1],
                    item[2].replace("$0", ""), "插入", false, () -> {
                        markRecent(item);
                        Intent data = new Intent();
                        data.putExtra("code", item[2]);
                        setResult(RESULT_OK, data);
                        finish();
                    }));
        }
        preview.setTypeface(Ui.typeface(this, true, false));
        LinearLayout.LayoutParams pp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.topMargin = Ui.dp(this, 2);
        texts.addView(preview, pp);
        row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView cat = Ui.text(this, item[0], 11, Ui.MUTED, false);
        cat.setSingleLine(true);
        cat.setGravity(Gravity.CENTER);
        cat.setPadding(Ui.dp(this, 7), Ui.dp(this, 3),
                Ui.dp(this, 7), Ui.dp(this, 3));
        cat.setBackground(Ui.bgStroke(Ui.TRACK, Ui.panelBorder(), 5, this));
        LinearLayout.LayoutParams catLp = Ui.lp(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        catLp.setMarginStart(Ui.dp(this, 8));
        // Landscape20: in a narrow split pane the chip
        // plus the 44dp star left the title ~90dp; the
        // category tabs above already name the filter,
        // and the row description below carries it.
        if (Ui.isNarrow(this)) {
            cat.setVisibility(View.GONE);
        }
        row.addView(cat, catLp);
        boolean fav = favoriteKeys.contains(keyOf(item));
        ImageView star = Ui.iconBtn(this,
                fav ? R.drawable.ic_star_filled : R.drawable.ic_star,
                fav ? "取消收藏" : "收藏置顶");
        star.setOnClickListener(v -> {
            // In place: full refresh rebuilt every row and lost
            // scroll just to flip one star. Sorting by favorite
            // applies on next open/search.
            boolean nowFav = !favoriteKeys.contains(keyOf(item));
            if (nowFav) favoriteKeys.add(keyOf(item));
            else favoriteKeys.remove(keyOf(item));
            saveState();
            star.setImageResource(nowFav
                    ? R.drawable.ic_star_filled : R.drawable.ic_star);
            star.setContentDescription(I18n.t(this, nowFav ? "取消收藏" : "收藏置顶"));
            // Sorting applies on next open/search; say so instead
            // of looking like nothing happened (274, audit P2-120).
            // Landscape18: no Toast anywhere; same in-app
            // notice every other page uses.
            Ui.notice(this, nowFav ? "已收藏，下次打开置顶" : "已取消收藏");
        });
        if (manageMode) star.setVisibility(View.GONE);
        row.addView(star);
        // Landscape22: in manage mode the checkbox state
        // was visual only; the row description now
        // carries 已选/未选 and updates on toggle below.
        row.setContentDescription(I18n.t(this, item[0] + "，" + item[1]
                + (manageMode && item.length <= 3
                        ? (selectedKeys.contains(
                                customKey(item))
                                ? "，已选" : "，未选")
                        : "")));
        Ui.addRipple(row, 0);
        row.setClickable(true);
        row.setMinimumHeight(Ui.dp(this, 48));
        Ui.pressable(row);
        // One tap inserts at the cursor right away, no preview step.
        row.setOnClickListener(v -> {
            if (manageMode && item.length > 3) {
                Ui.notice(this, "内置代码不能多选，管理只针对我的代码");
                return;
            }
            if (manageMode && item.length <= 3) {
                // In place (269): flip this row's checkbox and
                // the bar count only; a full refresh rebuilt
                // the list and lost scroll on every tap.
                boolean nowSelected;
                if (selectedKeys.remove(customKey(item))) {
                    nowSelected = false;
                } else {
                    selectedKeys.add(customKey(item));
                    nowSelected = true;
                }
                if (boxRef[0] != null) {
                    boxRef[0].setImageResource(nowSelected
                            ? R.drawable.ic_checkbox
                            : R.drawable.ic_square);
                }
                v.setContentDescription(I18n.t(this, item[0] + "，"
                        + item[1]
                        + (nowSelected ? "，已选" : "，未选")));
                updateManageBar();
                return;
            }
            markRecent(item);
            Intent data = new Intent();
            data.putExtra("code", item[2]);
            setResult(RESULT_OK, data);
            finish();
        });
        row.setOnLongClickListener(v -> {
            showItemMenu(v, item);
            return true;
        });
        return row;
    }

    private void showItemMenu(View anchor, String[] item) {
        List<Ui.MenuItem> items = new ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_code, "预览", item[1], () ->
                Ui.showDialog(this, item[1], item[2].replace("$0", ""), "插入", false, () -> {
                    Intent data = new Intent();
                    data.putExtra("code", item[2]);
                    setResult(RESULT_OK, data);
                    finish();
                })));
        int customIndex = custom.indexOf(item);
        if (item.length > 3) {
            String key = item[3];
            items.add(new Ui.MenuItem(R.drawable.ic_edit, "编辑", null,
                    () -> editBuiltin(key, item[1], item[2])));
            if (overrides.containsKey(key)) {
                items.add(new Ui.MenuItem(R.drawable.ic_refresh, "恢复默认",
                        null, () -> Ui.showDialog(this, "恢复默认？",
                                "你对这条内置代码的修改将被丢弃，"
                                        + "不可恢复。",
                                "恢复默认", true, () -> {
                                    overrides.remove(key);
                                    saveOverrides();
                                    refresh();
                                })));
            }
        } else if (customIndex >= 0) {
            items.add(new Ui.MenuItem(R.drawable.ic_edit, "编辑", null,
                    () -> editCustom(customIndex)));
            items.add(new Ui.MenuItem(R.drawable.ic_trash, "删除", true, () ->
                Ui.showDialog(this, "删除这条代码？", "删除后不可恢复。", "删除", true, () -> {
                    if (customIndex < custom.size()) custom.remove(customIndex);
                    saveCustom();
                    refresh();
                })));
        }
        Ui.showMenu(this, anchor, null, items, false);
    }

    @Override
    public void onBackPressed() {
        if (manageMode) {
            exitManageMode();
            return;
        }
        super.onBackPressed();
    }

    private void showLibraryMenu(View anchor) {
        List<Ui.MenuItem> items = new ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_layers,
                manageMode ? "退出管理" : "管理我的（多选）",
                manageMode ? "已选 " + selectedKeys.size() + " 项" : null,
                () -> {
                    manageMode = !manageMode;
                    selectedKeys.clear();
                    if (manageMode) {
                        category = "我的";
                        buildChips();
                    }
                    refresh();
                }));
        // Delete/share of the selection live on the visible
        // manage bar (269), not duplicated in this menu.
        items.add(new Ui.MenuItem(R.drawable.ic_import, "批量导入",
                "粘贴 JSON 数组或 --- 分隔的代码", this::batchImport));
        if (!custom.isEmpty()) items.add(new Ui.MenuItem(R.drawable.ic_share, "导出 / 分享我的",
                "JSON 格式", () -> shareCustom(false)));
        items.add(new Ui.MenuItem(R.drawable.ic_eye,
                previewFull ? "预览模式：完整代码" : "预览模式：单行",
                "点按切换", () -> {
                    previewFull = !previewFull;
                    getSharedPreferences("snippets", MODE_PRIVATE).edit()
                            .putBoolean("preview_full", previewFull).apply();
                    refresh();
                }));
        if (!custom.isEmpty()) items.add(new Ui.MenuItem(R.drawable.ic_trash, "清空我的代码", true,
                () -> Ui.showDialog(this, "清空我的代码",
                        "只删除你新建的 " + custom.size()
                                + " 条，内置代码不受影响。",
                        "清空", true, () -> {
                            custom.clear();
                            selectedKeys.clear();
                            saveCustom();
                            refresh();
                        })));
        Ui.showMenu(this, anchor, "代码库", items, false);
    }

    private void shareCustom(boolean onlySelected) {
        try {
            JSONArray arr = new JSONArray();
            for (String[] it : custom) {
                if (onlySelected && !selectedKeys.contains(customKey(it))) continue;
                JSONObject o = new JSONObject();
                o.put("title", it[1]);
                o.put("code", it[2]);
                arr.put(o);
            }
            if (arr.length() == 0) {
                Ui.notice(this, "还没有我的代码");
                return;
            }
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_TEXT, arr.toString());
            startActivity(Intent.createChooser(send, "导出我的代码"));
        } catch (Exception e) {
            Ui.notice(this, "导出失败");
        }
    }

    private void batchImport() {
        Ui.showInputDialog(this, "批量导入",
                "粘贴 JSON 数组 [{title,code}]，或用 --- 分隔多段代码",
                "", "导入", true, value -> {
                    // Dry-run the same parse so a bad paste keeps
                    // the dialog (and the pasted text) open.
                    try {
                        String text = value.trim();
                        int found = 0;
                        if (text.startsWith("[")) {
                            JSONArray arr = new JSONArray(text);
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject o = arr.optJSONObject(i);
                                if (o != null && !o.optString("title").trim().isEmpty()
                                        && !o.optString("code").trim().isEmpty()) found++;
                            }
                        } else {
                            for (String part : text.split("(?m)^---\\s*$")) {
                                if (!part.trim().isEmpty()) found++;
                            }
                        }
                        return found == 0 ? "没有可导入的代码" : null;
                    } catch (Exception e) {
                        return "导入格式不对，未添加";
                    }
                }, value -> {
                    int added = 0;
                    try {
                        String text = value.trim();
                        // vc373: collect then insert as one block;
                        // add(0) per item reversed the paste, so
                        // export->import flipped the library order.
                        java.util.List<String[]> imported =
                                new ArrayList<>();
                        if (text.startsWith("[")) {
                            JSONArray arr = new JSONArray(text);
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject o = arr.optJSONObject(i);
                                if (o == null) continue;
                                String title = o.optString("title").trim();
                                String code = o.optString("code");
                                if (title.isEmpty() || code.trim().isEmpty()) continue;
                                imported.add(new String[]{"我的", title,
                                        code.endsWith("\n") ? code : code + "\n"});
                            }
                        } else {
                            for (String part : text.split("(?m)^---\\s*$")) {
                                String code = part.trim();
                                if (code.isEmpty()) continue;
                                String first = code.split("\n")[0].trim();
                                String title = first.length() > 24
                                        ? first.substring(0, 24) : first;
                                if (title.length() == 24
                                        && Character.isHighSurrogate(
                                                title.charAt(23))) {
                                    title = title.substring(0, 23);
                                }
                                imported.add(new String[]{"我的", title,
                                        code + "\n"});
                            }
                        }
                        custom.addAll(0, imported);
                        added = imported.size();
                    } catch (Exception e) {
                        Ui.notice(this, "导入格式不对，未添加");
                        return;
                    }
                    if (added == 0) {
                        Ui.notice(this, "没有可导入的代码");
                        return;
                    }
                    saveCustom();
                    category = "我的";
                    buildChips();
                    refresh();
                    Ui.notice(this, "已导入 " + added + " 条");
                });
    }

    private void editCustom(int index) {
        String title = index >= 0 ? custom.get(index)[1] : "";
        String code = index >= 0 ? custom.get(index)[2] : "";
        Ui.showInputDialog(this, index >= 0 ? "编辑代码" : "新建我的代码",
                "标题", title, "下一步",
                newTitle -> newTitle.trim().isEmpty() ? "标题不能为空" : null,
                newTitle -> {
                    if (newTitle.trim().isEmpty()) {
                        Ui.notice(this, "标题不能为空");
                        return;
                    }
                    Ui.showInputDialog(this, "代码内容", "粘贴或输入 Python 代码", code,
                            "保存", true,
                            newCode -> newCode.trim().isEmpty() ? "代码不能为空" : null,
                            newCode -> {
                                if (newCode.trim().isEmpty()) {
                                    Ui.notice(this, "代码不能为空");
                                    return;
                                }
                                String[] item = {"我的", newTitle.trim(),
                                        newCode.endsWith("\n") ? newCode : newCode + "\n"};
                                if (index >= 0) {
                                    // Favorite/recent identity is
                                    // title+code: carry it across
                                    // the edit instead of losing it.
                                    String oldKey = keyOf(custom.get(index));
                                    custom.set(index, item);
                                    String newKey = keyOf(item);
                                    if (!oldKey.equals(newKey)) {
                                        if (favoriteKeys.remove(oldKey)) {
                                            favoriteKeys.add(newKey);
                                        }
                                        int ri = recentKeys.indexOf(oldKey);
                                        if (ri >= 0) {
                                            recentKeys.set(ri, newKey);
                                        }
                                        saveState();
                                    }
                                } else custom.add(0, item); // newest on top
                                saveCustom();
                                category = "我的";
                                buildChips();
                                refresh();
                            });
                });
    }

    private void editBuiltin(String key, String title, String code) {
        Ui.showInputDialog(this, "编辑代码", "标题", title, "下一步",
                newTitle -> newTitle.trim().isEmpty() ? "标题不能为空" : null,
                newTitle -> {
                    if (newTitle.trim().isEmpty()) {
                        Ui.notice(this, "标题不能为空");
                        return;
                    }
                    Ui.showInputDialog(this, "代码内容",
                            "Python 代码，$0 是插入后光标位置", code,
                            "保存", true,
                            newCode -> newCode.trim().isEmpty() ? "代码不能为空" : null,
                            newCode -> {
                                if (newCode.trim().isEmpty()) {
                                    Ui.notice(this, "代码不能为空");
                                    return;
                                }
                                overrides.put(key, new String[]{
                                        newTitle.trim(),
                                        newCode.endsWith("\n")
                                                ? newCode : newCode + "\n"});
                                saveOverrides();
                                refresh();
                            });
                });
    }

    private File overridesFile() {
        return new File(getFilesDir(), "snippets_overrides.json");
    }

    private void loadOverrides() {
        try {
            File f = overridesFile();
            if (!f.exists()) return;
            JSONObject root = new JSONObject(Io.read(f));
            java.util.Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                JSONObject o = root.optJSONObject(key);
                if (o != null) {
                    overrides.put(key, new String[]{
                            o.optString("title"), o.optString("code")});
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void saveOverrides() {
        try {
            JSONObject root = new JSONObject();
            for (java.util.Map.Entry<String, String[]> e
                    : overrides.entrySet()) {
                JSONObject o = new JSONObject();
                o.put("title", e.getValue()[0]);
                o.put("code", e.getValue()[1]);
                root.put(e.getKey(), o);
            }
            Io.write(overridesFile(), root.toString());
        } catch (Exception e) {
            // Audit P3-135 remainder: overrides save was the
            // last silent one (custom/state already notice).
            Ui.notice(this, "内置代码修改保存失败，请重试");
        }
    }

    private String keyOf(String[] item) {
        // Audit P1-30: custom identity is title+code (same as
        // selection), so same-title snippets no longer share
        // favorite/recent state. Builtins keep category+title.
        if (item.length > 3) return item[3];
        // Cached per custom item (302): row() and the
        // visible() sort rebuilt + rehashed this whole-code
        // string on every refresh.
        String key302 = customKey302.get(item);
        if (key302 == null) {
            key302 = "我的\0" + item[1] + "\0" + item[2];
            customKey302.put(item, key302);
        }
        return key302;
    }

    /** Old state stored custom keys as 我的\0标题 only. Expand
     *  each to every custom snippet with that title (that is
     *  what the old key meant) so favorites are not lost. */
    private String migrateStateKey(String key,
            java.util.Set<String> into) {
        if (key == null || !key.startsWith("我的\0")
                || key.indexOf('\0', 3) >= 0) {
            return key;
        }
        String title = key.substring(3);
        boolean matched = false;
        for (String[] item : custom) {
            if (title.equals(item[1])) {
                into.add(keyOf(item));
                matched = true;
            }
        }
        return matched ? null : key;
    }

    private void markRecent(String[] item) {
        String k = keyOf(item);
        recentKeys.remove(k);
        recentKeys.add(0, k);
        while (recentKeys.size() > 12) recentKeys.remove(recentKeys.size() - 1);
        saveState();
    }

    private File stateFile() {
        return new File(getFilesDir(), "snippets_state.json");
    }

    private void loadState() {
        try {
            File f = stateFile();
            if (!f.exists()) return;
            JSONObject o = new JSONObject(Io.read(f));
            JSONArray r = o.optJSONArray("recent");
            if (r != null) for (int i = 0; i < r.length(); i++) {
                java.util.LinkedHashSet<String> expanded =
                        new java.util.LinkedHashSet<>();
                String kept = migrateStateKey(r.optString(i), expanded);
                if (kept != null) recentKeys.add(kept);
                for (String k : expanded) {
                    if (!recentKeys.contains(k)) recentKeys.add(k);
                }
            }
            JSONArray fv = o.optJSONArray("favorites");
            if (fv != null) for (int i = 0; i < fv.length(); i++) {
                String kept = migrateStateKey(
                        fv.optString(i), favoriteKeys);
                if (kept != null) favoriteKeys.add(kept);
            }
        } catch (Exception ignored) {
        }
    }

    private void saveState() {
        try {
            JSONObject o = new JSONObject();
            o.put("recent", new JSONArray(recentKeys));
            o.put("favorites", new JSONArray(favoriteKeys));
            Io.write(stateFile(), o.toString());
        } catch (Exception e) {
            // Audit P3-135: save failures were silent.
            Ui.notice(this, "收藏/最近保存失败，下次打开可能恢复旧状态");
        }
    }

    private CharSequence highlighted(String text) {
        String q = hlQuery;
        if (q.isEmpty() || q.length() > text.length()) return text;
        // vc373: indexOf on toLowerCase() text breaks when
        // lowercasing changes length (İ -> i̇): offsets pointed
        // past the original and setSpan crashed the page.
        // Scan the original with regionMatches instead.
        android.text.SpannableString sp = null;
        int from = 0;
        while (from + q.length() <= text.length()) {
            int i = -1;
            for (int at = from; at + q.length() <= text.length();
                    at++) {
                if (text.regionMatches(true, at, q, 0,
                        q.length())) {
                    i = at;
                    break;
                }
            }
            if (i < 0) break;
            if (sp == null) {
                sp = new android.text.SpannableString(text);
            }
            // Highlight every match, not just the first (P3-136).
            sp.setSpan(new android.text.style.BackgroundColorSpan(0x55A18B4E),
                    i, i + q.length(),
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sp.setSpan(new android.text.style.StyleSpan(
                    android.graphics.Typeface.BOLD),
                    i, i + q.length(),
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            from = i + Math.max(1, q.length());
        }
        return sp == null ? text : sp;
    }

    private File customFile() {
        return new File(getFilesDir(), "snippets.json");
    }

    private void loadCustom() {
        try {
            File f = customFile();
            if (!f.exists()) return;
            JSONArray arr = new JSONArray(Io.read(f));
            for (int i = 0; i < arr.length(); i++) {
                // vc373: getJSONObject threw on one bad element
                // and every entry after it vanished (then the
                // next save made the loss permanent).
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String title = o.optString("title");
                String code = o.optString("code");
                if (title.isEmpty() && code.isEmpty()) continue;
                custom.add(new String[]{"我的", title, code});
            }
        } catch (Exception ignored) {
        }
    }

    private void saveCustom() {
        try {
            JSONArray arr = new JSONArray();
            for (String[] s : custom) {
                JSONObject o = new JSONObject();
                o.put("title", s[1]);
                o.put("code", s[2]);
                arr.put(o);
            }
            Io.write(customFile(), arr.toString());
        } catch (Exception e) {
            Ui.notice(this, "我的代码保存失败，请勿退出后重试保存");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.recreateIfThemeStale(this);
    }
}
