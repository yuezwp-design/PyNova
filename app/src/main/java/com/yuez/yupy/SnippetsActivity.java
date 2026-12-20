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
    private boolean closing;
    private boolean firstRefresh = true;
    private List<String[]> pendingItems;
    private int pendingFrom;
    private int refreshGen;
    private final android.os.Handler searchHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable pendingRefresh;
    // Fewer, wider tabs (Yue: 标签减少): data categories stay
    // as-is, the tab row groups them.
    private static final String[] TABS = {"全部", "我的", "控制",
            "函数", "文件", "模板", "字符", "列表", "网络", "数据",
            "工具", "动作"};
    private String searchScope = "全局";
    private boolean manageMode;
    private boolean previewFull;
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
        android.util.DisplayMetrics dm =
                getResources().getDisplayMetrics();
        int width = Math.min((int) (dm.widthPixels * 0.94f),
                Ui.dp(this, 620));
        int height = (int) (dm.heightPixels * 0.82f);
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
        String savedSearch = uiPrefs.getString("ui_search", "");
        if (!savedSearch.isEmpty()) search.setText(savedSearch);
        refresh();
        int savedY = uiPrefs.getInt("ui_scroll_y", 0);
        if (savedY > 0) listScroll.postDelayed(() -> {
            listScroll.scrollTo(0, savedY);
            maybeBuildMore();
        }, 80);
    }

    private void buildUi() {
        // Window over the editor: dim backdrop, rounded sheet sliding up.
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
            lp.height = Math.max(Ui.dp(this, 320),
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
                if (pendingRefresh != null) {
                    searchHandler.removeCallbacks(pendingRefresh);
                }
                pendingRefresh = () -> refresh();
                searchHandler.postDelayed(pendingRefresh, 120);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        ImageView searchIcon = new ImageView(this);
        searchIcon.setImageResource(R.drawable.ic_search);
        searchIcon.setColorFilter(Ui.MUTED);
        int sp = Ui.dp(this, 6);
        searchIcon.setPadding(sp, sp, sp, sp);
        searchRow.addView(searchIcon, Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        searchRow.addView(search, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView scopeBtn = Ui.text(this, searchScope, 12, Ui.BLUE_DARK, true);
        scopeBtn.setGravity(Gravity.CENTER);
        scopeBtn.setMinHeight(Ui.dp(this, 44));
        scopeBtn.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
        scopeBtn.setContentDescription("搜索范围");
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
        searchRow.addView(Ui.spacer(this, 8, 1));
        countView = Ui.text(this, "", 12, Ui.MUTED, false);
        countView.setContentDescription("清除搜索");
        countView.setMinHeight(Ui.dp(this, 44));
        countView.setGravity(Gravity.CENTER);
        countView.setOnClickListener(v -> search.setText(""));
        searchRow.addView(countView);
        sheet.addView(searchRow);

        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        Ui.hFade(chipScroll);
        chipRow = Ui.row(this);
        chipRow.setPadding(Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 2));
        chipScroll.addView(chipRow);
        sheet.addView(chipScroll);
        buildChips();

        ScrollView scroll = new ScrollView(this);
        scroll.setOnScrollChangeListener(
                (v, x, y, ox, oy) -> maybeBuildMore());
        listScroll = scroll;
        list = Ui.col(this);
        int pad = Ui.dp(this, 16);
        list.setPadding(pad, Ui.dp(this, 2), pad, Ui.dp(this, 20));
        scroll.addView(list);
        sheet.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        Ui.safeBottom(list);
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
            chip.setMinimumHeight(Ui.dp(this, 36));
            chip.setMinimumWidth(Ui.dp(this, 34));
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
        String q = search == null ? "" : search.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
        List<String[]> out = new ArrayList<>();
        List<String[]> all = new ArrayList<>();
        // The user's own snippets first (newest stored at index 0),
        // builtins below.
        all.addAll(custom);
        for (String[] s : Snippets.BUILTIN) {
            String key = s[0] + "\0" + s[1];
            String[] ov = overrides.get(key);
            all.add(ov != null
                    ? new String[]{s[0], ov[0], ov[1], key}
                    : new String[]{s[0], s[1], s[2], key});
        }
        for (String[] s : all) {
            if (!inTab(s[0])) continue;
            if (!q.isEmpty()) {
                boolean titleHit = s[1].toLowerCase(java.util.Locale.ROOT).contains(q);
                boolean codeHit = s[2].toLowerCase(java.util.Locale.ROOT).contains(q);
                boolean catHit = s[0].toLowerCase(java.util.Locale.ROOT).contains(q);
                boolean hit = "标题".equals(searchScope) ? titleHit
                        : "内容".equals(searchScope) ? codeHit
                        : "分类".equals(searchScope) ? catHit
                        : titleHit || codeHit || catHit;
                if (!hit) continue;
            }
            out.add(s);
        }
        if (q.isEmpty()) {
            out.sort((a, b) -> {
                int fa = favoriteKeys.contains(keyOf(a)) ? 0 : 1;
                int fb = favoriteKeys.contains(keyOf(b)) ? 0 : 1;
                if (fa != fb) return fa - fb;
                int ra = recentKeys.indexOf(keyOf(a));
                int rb = recentKeys.indexOf(keyOf(b));
                if (ra < 0) ra = 999;
                if (rb < 0) rb = 999;
                return ra - rb;
            });
        }
        return out;
    }

    private void refresh() {
        refreshGen++;
        pendingItems = null;
        List<String[]> items = visible();
        int total = custom.size() + Snippets.BUILTIN.length;
        if (totalView != null) totalView.setText("共 " + total + " 条");
        countView.setText(items.size() + " 条");
        list.removeAllViews();
        if (items.isEmpty()) {
            list.addView(Ui.emptyState(this, R.drawable.ic_book, "没有找到代码",
                    "换个关键字，或点右上角加号新建自己的代码"));
            return;
        }
        // Windowed: first 36 rows now, the rest as the user
        // scrolls near the bottom (90+ rows used to build all
        // at once on open / every search keystroke).
        int first = Math.min(items.size(), 36);
        for (int i = 0; i < first; i++) {
            list.addView(row(i + 1, items.get(i)));
        }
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
        if (remaining > viewport * 2) return;
        int gen = refreshGen;
        int to = Math.min(pendingItems.size(), pendingFrom + 32);
        for (int i = pendingFrom; i < to; i++) {
            list.addView(row(i + 1, pendingItems.get(i)));
        }
        pendingFrom = to;
        if (pendingFrom >= pendingItems.size()) {
            pendingItems = null;
        } else if (gen == refreshGen) {
            list.post(this::maybeBuildMore);
        }
    }

    private View row(int index, String[] item) {
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.flatTint(this, Ui.CARD));
        row.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        TextView num = Ui.text(this, "No." + index, 11, Ui.FAINT, false);
        num.setGravity(Gravity.CENTER);
        num.setSingleLine(true);
        row.addView(num, Ui.lp(Ui.dp(this, 44), Ui.dp(this, 24)));
        row.addView(Ui.spacer(this, 8, 1));
        LinearLayout texts = Ui.col(this);
        TextView snippetTitle = Ui.text(this, "", 15, Ui.TEXT, true);
        snippetTitle.setText(highlighted(item[1]));
        snippetTitle.setSingleLine(true);
        snippetTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        snippetTitle.setContentDescription(item[1]);
        texts.addView(snippetTitle);
        if (manageMode && item.length <= 3) {
            ImageView box = new ImageView(this);
            box.setImageResource(selectedKeys.contains(customKey(item))
                    ? R.drawable.ic_checkbox : R.drawable.ic_square);
            box.setColorFilter(Ui.BLUE_DARK);
            int bp = Ui.dp(this, 6);
            box.setPadding(bp, bp, bp, bp);
            row.addView(box, Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        }
        String firstLine = previewFull
                ? item[2].replace("$0", "").trim()
                : item[2].split("\n")[0].replace("$0", "");
        TextView preview = Ui.text(this, "", 12, Ui.MUTED, false);
        preview.setText(highlighted(firstLine));
        preview.setSingleLine(!previewFull);
        if (previewFull) preview.setMaxLines(6);
        preview.setEllipsize(android.text.TextUtils.TruncateAt.END);
        preview.setContentDescription(firstLine);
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
            star.setContentDescription(nowFav ? "取消收藏" : "收藏置顶");
        });
        row.addView(star);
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
                if (!selectedKeys.remove(customKey(item))) {
                    selectedKeys.add(customKey(item));
                }
                refresh();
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
                        null, () -> {
                            overrides.remove(key);
                            saveOverrides();
                            refresh();
                        }));
            }
        } else if (customIndex >= 0) {
            items.add(new Ui.MenuItem(R.drawable.ic_edit, "编辑", null,
                    () -> editCustom(customIndex)));
            items.add(new Ui.MenuItem(R.drawable.ic_trash, "删除", true, () -> {
                custom.remove(customIndex);
                saveCustom();
                refresh();
            }));
        }
        Ui.showMenu(this, anchor, null, items, false);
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
        if (manageMode && !selectedKeys.isEmpty()) {
            items.add(new Ui.MenuItem(R.drawable.ic_trash, "删除所选", true,
                    () -> {
                        custom.removeIf(it -> selectedKeys.contains(customKey(it)));
                        selectedKeys.clear();
                        saveCustom();
                        refresh();
                    }));
            items.add(new Ui.MenuItem(R.drawable.ic_share, "分享所选", null,
                    () -> shareCustom(true)));
        }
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
                    int added = 0;
                    try {
                        String text = value.trim();
                        if (text.startsWith("[")) {
                            JSONArray arr = new JSONArray(text);
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject o = arr.optJSONObject(i);
                                if (o == null) continue;
                                String title = o.optString("title").trim();
                                String code = o.optString("code");
                                if (title.isEmpty() || code.trim().isEmpty()) continue;
                                custom.add(0, new String[]{"我的", title,
                                        code.endsWith("\n") ? code : code + "\n"});
                                added++;
                            }
                        } else {
                            for (String part : text.split("(?m)^---\\s*$")) {
                                String code = part.trim();
                                if (code.isEmpty()) continue;
                                String first = code.split("\n")[0].trim();
                                String title = first.length() > 24
                                        ? first.substring(0, 24) : first;
                                custom.add(0, new String[]{"我的", title,
                                        code + "\n"});
                                added++;
                            }
                        }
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
                "标题", title, "下一步", newTitle -> {
                    if (newTitle.trim().isEmpty()) {
                        Ui.notice(this, "标题不能为空");
                        return;
                    }
                    Ui.showInputDialog(this, "代码内容", "粘贴或输入 Python 代码", code,
                            "保存", true, newCode -> {
                                if (newCode.trim().isEmpty()) {
                                    Ui.notice(this, "代码不能为空");
                                    return;
                                }
                                String[] item = {"我的", newTitle.trim(),
                                        newCode.endsWith("\n") ? newCode : newCode + "\n"};
                                if (index >= 0) custom.set(index, item);
                                else custom.add(0, item); // newest snippet on top
                                saveCustom();
                                category = "我的";
                                buildChips();
                                refresh();
                            });
                });
    }

    private void editBuiltin(String key, String title, String code) {
        Ui.showInputDialog(this, "编辑代码", "标题", title, "下一步",
                newTitle -> {
                    if (newTitle.trim().isEmpty()) {
                        Ui.notice(this, "标题不能为空");
                        return;
                    }
                    Ui.showInputDialog(this, "代码内容",
                            "Python 代码，$0 是插入后光标位置", code,
                            "保存", true, newCode -> {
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
        } catch (Exception ignored) {
        }
    }

    private String keyOf(String[] item) {
        return item.length > 3 ? item[3] : "我的\0" + item[1];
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
            if (r != null) for (int i = 0; i < r.length(); i++) recentKeys.add(r.optString(i));
            JSONArray fv = o.optJSONArray("favorites");
            if (fv != null) for (int i = 0; i < fv.length(); i++) favoriteKeys.add(fv.optString(i));
        } catch (Exception ignored) {
        }
    }

    private void saveState() {
        try {
            JSONObject o = new JSONObject();
            o.put("recent", new JSONArray(recentKeys));
            o.put("favorites", new JSONArray(favoriteKeys));
            Io.write(stateFile(), o.toString());
        } catch (Exception ignored) {
        }
    }

    private CharSequence highlighted(String text) {
        String q = search == null ? "" : search.getText().toString().trim();
        if (q.isEmpty()) return text;
        int i = text.toLowerCase(java.util.Locale.ROOT)
                .indexOf(q.toLowerCase(java.util.Locale.ROOT));
        if (i < 0) return text;
        android.text.SpannableString sp = new android.text.SpannableString(text);
        sp.setSpan(new android.text.style.BackgroundColorSpan(0x55A18B4E),
                i, i + q.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sp.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                i, i + q.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return sp;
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
                JSONObject o = arr.getJSONObject(i);
                custom.add(new String[]{"我的", o.optString("title"), o.optString("code")});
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
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.recreateIfThemeStale(this);
    }
}
