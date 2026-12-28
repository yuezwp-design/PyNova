package com.yuez.yupy;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import com.yuez.yupy.AiStore.Provider;


import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class SettingsActivity extends Activity {
    private Prefs prefs;
    private ScrollView scroll;
    private LinearLayout darkOption;
    private LinearLayout lightOption;
    private LinearLayout followOption;
    private ImageView darkCheck;
    private ImageView lightCheck;
    private ImageView followCheck;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Ui.safeExec();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        prefs = new Prefs(this);
        buildUi();
        lastConfigKey = configKey(getResources().getConfiguration());
        if (savedInstanceState != null) {
            String cat = savedInstanceState.getString("category");
            if (cat != null) showCategory(cat);
            final int sy = savedInstanceState.getInt("scrollY", 0);
            if (scroll != null && sy > 0) {
                scroll.post(() -> scroll.scrollTo(0, sy));
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("category", currentCategory);
        if (scroll != null) outState.putInt("scrollY", scroll.getScrollY());
    }

    private int lastConfigKey = -1;
    private int configKey(android.content.res.Configuration cfg) {
        // vc294: split-screen drags cross the 720dp value-cap
        // tier and the compact-height tier without an
        // orientation/wide flip, leaving baked row padding,
        // subtitle lines and value caps stale until recreate.
        // screenHeightDp does not move for the IME, so the
        // keyboard still never rebuilds the page.
        return cfg.orientation * 16
                + (Ui.isWide(this) ? 8 : 0)
                + (Ui.twoColumn(this) ? 4 : 0)
                + (Ui.isCompactHeight(this) ? 2 : 0)
                + (Ui.columnCount(this) >= 3 ? 1 : 0);
    }

    private LinearLayout settingsList;
    private TextView settingsTitle;
    private TextView settingsSubtitle;
    private String currentCategory;
    // True when an external caller deep-linked straight into a
    // category via the focus extra (274, audit P1-20): back then
    // returns to that caller instead of the settings home the
    // user never saw. Cleared once the home is shown.
    private boolean enteredViaFocus;
    // Which font section to scroll to when the font page opens
    // (277, audit P2-83): the appearance page has separate
    // 界面字体 / 代码字体 rows but both landed at the page top.
    private Boolean fontFocusCode;
    // Import-font target chosen before the picker opens
    // (audit P2-92): "both" / "ui" / "code". The old flow
    // silently overwrote both fonts and demanded Chinese
    // glyphs even for a pure code font.
    private String pendingFontScope = "both";
    private final java.util.Map<String, TextView> navItems = new java.util.HashMap<>();

    private void buildUi() {
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        LinearLayout bar = Ui.row(this);
        // BG, not CARD: status bar is BG, CARD drew a seam under it.
        bar.setBackgroundColor(Ui.BG);
        bar.setPaddingRelative(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 4));
        ImageView back = Ui.iconBtn(this, R.drawable.ic_back, "返回");
        back.setOnClickListener(v -> onBackPressed());
        bar.addView(back);
        LinearLayout titles = Ui.col(this);
        settingsTitle = Ui.text(this, "设置", 17, Ui.TEXT, true);
        settingsTitle.setSingleLine(true);
        settingsTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titles.addView(settingsTitle);
        settingsSubtitle = Ui.text(this, "外观、编辑器、终端与 AI", 12, Ui.MUTED, false);
        settingsSubtitle.setSingleLine(true);
        settingsSubtitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams subP = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        subP.topMargin = Ui.dp(this, 2);
        titles.addView(settingsSubtitle, subP);
        // Compact height (phone landscape): the subtitle used
        // to vanish and the wide top bar was one short title
        // over a blank strip (vc359 landscape audit). Keep it,
        // on the title's line instead of under it, so the bar
        // stays 44dp and the category context stays visible.
        // Re-derived on layout: split-screen drags change
        // height without an orientation flip.
        Runnable titlesLayout360 = () -> {
            boolean compact360 = Ui.isCompactHeight(this);
            int want360 = compact360
                    ? LinearLayout.HORIZONTAL
                    : LinearLayout.VERTICAL;
            if (titles.getOrientation() != want360) {
                titles.setOrientation(want360);
                // Title must wrap in the horizontal tier or it
                // measures full-width and squeezes the subtitle
                // to zero (vc360 first device shot).
                LinearLayout.LayoutParams tp360 =
                        (LinearLayout.LayoutParams)
                                settingsTitle.getLayoutParams();
                if (tp360 == null) {
                    tp360 = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
                }
                tp360.width = compact360
                        ? ViewGroup.LayoutParams.WRAP_CONTENT
                        : ViewGroup.LayoutParams.MATCH_PARENT;
                settingsTitle.setLayoutParams(tp360);
                LinearLayout.LayoutParams sp360 =
                        (LinearLayout.LayoutParams)
                                settingsSubtitle.getLayoutParams();
                if (compact360) {
                    sp360.width = 0;
                    sp360.weight = 1;
                    sp360.topMargin = 0;
                    sp360.setMarginStart(Ui.dp(this, 10));
                } else {
                    sp360.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    sp360.weight = 0;
                    sp360.topMargin = Ui.dp(this, 2);
                    sp360.setMarginStart(0);
                }
                settingsSubtitle.setLayoutParams(sp360);
            }
        };
        titlesLayout360.run();
        bar.addOnLayoutChangeListener(
                (sv293, sl293, st293, sr293, sb293,
                        sol293, sot293, sor293, sob293) ->
                        titlesLayout360.run());
        // Full title/subtitle always in content descriptions,
        // however often the text changes (ellipsis + tap = full).
        android.text.TextWatcher descSync = new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int s2, int n2, int a2) {}
            @Override public void onTextChanged(CharSequence c, int s2, int n2, int a2) {}
            @Override public void afterTextChanged(android.text.Editable e) {
                settingsTitle.setContentDescription(settingsTitle.getText());
                settingsSubtitle.setContentDescription(settingsSubtitle.getText());
            }
        };
        settingsTitle.addTextChangedListener(descSync);
        settingsSubtitle.addTextChangedListener(descSync);
        settingsTitle.setContentDescription(settingsTitle.getText());
        settingsSubtitle.setContentDescription(settingsSubtitle.getText());
        titles.setMinimumHeight(Ui.dp(this, 44));
        titles.setGravity(android.view.Gravity.CENTER_VERTICAL);
        // Same rule as Ui.topBar (audit P2-124): clickable
        // with ripple only while title/subtitle really
        // ellipsize; short titles no longer pop a dialog
        // repeating what is already fully visible. Reads
        // current text, so category switches stay correct.
        Ui.bindTitleFullText(this, titles, "完整标题",
                settingsTitle, settingsSubtitle);
        bar.addView(titles, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(bar, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));

        if (Ui.isWide(this)) {
            LinearLayout nav = Ui.col(this);
            nav.setBackgroundColor(Ui.CARD);
            boolean compact = Ui.isCompactHeight(this);
            int navPad = Ui.dp(this, compact ? 8 : 12);
            nav.setPadding(navPad, navPad, navPad, navPad);
            String[][] cats = {{"appearance", "外观"}, {"editor", "编辑器"},
                    {"terminal", "终端"}, {"analysis", "代码分析"},
                    {"ai", "AI 助手"}, {"about", "关于与法律信息"}};
            for (String[] cat : cats) {
                TextView item = Ui.text(this, cat[1], compact ? 14 : 15, Ui.TEXT, false);
                // Landscape19: compact nav (26% of a 600dp
                // pane) hard-clipped 关于与法律信息.
                item.setSingleLine(true);
                item.setEllipsize(
                        android.text.TextUtils.TruncateAt.END);
                item.setContentDescription(cat[1]);
                item.setPadding(Ui.dp(this, 12), Ui.dp(this, compact ? 8 : 14),
                        Ui.dp(this, 12), Ui.dp(this, compact ? 8 : 14));
                item.setMinHeight(Ui.dp(this, compact ? 44 : 48));
                item.setBackground(Ui.ripple(this, Ui.R_CTRL));
                item.setClickable(true);
                item.setOnClickListener(v -> showCategory(cat[0]));
                navItems.put(cat[0], item);
                nav.addView(item);
            }
            ScrollView navScroll = new ScrollView(this);
            navScroll.setVerticalScrollBarEnabled(false);
            // Sidebar colour must fill the full height: without
            // fillViewport the nav column ended after its items
            // and the bare (white) scroll area showed below it
            // in landscape.
            navScroll.setFillViewport(true);
            navScroll.setBackgroundColor(Ui.CARD);
            navScroll.addView(nav, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout body = Ui.row(this);
            body.addView(navScroll, Ui.lp(Math.min(Ui.dp(this, compact ? 176 : 240),
                    (int) (Ui.windowWidthPx(this)
                            * (compact ? 0.26f : 0.34f))),
                    ViewGroup.LayoutParams.MATCH_PARENT));
            // Split-screen drags within the wide tier do not
            // recreate (configKey only flips on orientation /
            // wide), so the nav width baked above went stale:
            // dragging the pane narrower kept a 240dp nav and
            // starved the settings column, wider kept the
            // cramped compact nav. Re-derive from the body's
            // real width on layout (vc291 landscape audit).
            body.addOnLayoutChangeListener(
                    (bv, bl, bt, br, bb, obl, obt, obr, obb) -> {
                        int bodyW = br - bl;
                        if (bodyW <= 0) return;
                        boolean compactNow =
                                Ui.isCompactHeight(this);
                        int wantW = Math.min(
                                Ui.dp(this, compactNow ? 176 : 240),
                                (int) (bodyW * (compactNow
                                        ? 0.26f : 0.34f)));
                        ViewGroup.LayoutParams navLp =
                                navScroll.getLayoutParams();
                        if (navLp != null && navLp.width != wantW) {
                            navLp.width = wantW;
                            navScroll.setLayoutParams(navLp);
                        }
                    });
            body.addView(Ui.divider(this), Ui.lp(Math.max(1, Ui.dp(this, 1)), ViewGroup.LayoutParams.MATCH_PARENT));
            scroll = new ScrollView(this);
            scroll.setFillViewport(true);
            scroll.setVerticalScrollBarEnabled(false);
            settingsList = Ui.col(this);
            int listPad = Ui.dp(this, compact ? 16 : 24);
            settingsList.setPadding(listPad, Ui.dp(this, compact ? 2 : 8),
                    listPad, Ui.dp(this, compact ? 12 : 24));
            // Right column capped at 720dp and centred: on a
            // wide screen the rows stretched the full pane and
            // switch/value ends sat far from their labels (267).
            // Third tier (296): at >=1280dp the 240dp nav
            // plus an 840dp column left ~200dp empty.
            scroll.addView(Ui.capped(this, settingsList,
                    () -> getResources().getConfiguration()
                            .screenWidthDp >= 1280 ? 960
                            : Ui.capForWidth(this, 720, 840)));
            body.addView(scroll, Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
            root.addView(body, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            setContentView(root);
            Ui.safeBottom(root);
            String focusW = getIntent().getStringExtra("focus");
            showCategory(focusW == null ? "appearance" : focusW);
            return;
        }
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        settingsList = Ui.col(this);
        settingsList.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 24));
        scroll.addView(Ui.capped(this, settingsList,
                    () -> Ui.capForWidth(this, 720, 840)));
        root.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        Ui.safeBottom(root);

        String focus = getIntent().getStringExtra("focus");
        if ("ai".equals(focus)) { enteredViaFocus = true; showCategory("ai"); }
        else if ("terminal".equals(focus)) {
            enteredViaFocus = true; showCategory("terminal");
        } else showHome();
    }

    @Override
    public void onBackPressed() {
        if (currentCategory != null && currentCategory.startsWith("style-")) {
            showCategory("appearance");
            return;
        }
        if (currentCategory != null && !Ui.isWide(this)
                && !enteredViaFocus) {
            showHome();
            return;
        }
        super.onBackPressed();
    }

    private void showHome() {
        currentCategory = null;
        enteredViaFocus = false;
        settingsTitle.setText(I18n.t(this, "设置"));
        settingsSubtitle.setText(I18n.t(this, "外观、编辑器、终端与 AI"));
        settingsList.removeAllViews();
        settingsList.addView(Ui.sectionTitle(this, "界面与编辑"));
        settingsList.addView(Ui.listRow(this, R.drawable.ic_palette, "外观",
                "整体主题、编辑器主题与字体", () -> showCategory("appearance"), null));
        settingsList.addView(Ui.listRow(this, R.drawable.ic_edit, "编辑器",
                "字号、Tab 宽度、行号与补全", () -> showCategory("editor"), null));
        settingsList.addView(Ui.sectionTitle(this, "开发工具"));
        settingsList.addView(Ui.listRow(this, R.drawable.ic_terminal, "终端",
                "终端字号、Shell、Pip 源与权限", () -> showCategory("terminal"), null));
        settingsList.addView(Ui.listRow(this, R.drawable.ic_bulb, "代码分析",
                "打字即检测：波浪线、问题列表与快速修复", () -> showCategory("analysis"), null));
        settingsList.addView(Ui.listRow(this, R.drawable.ic_sparkle, "AI 助手",
                "供应商、模型、助手与 MCP，全部本地配置", () -> showCategory("ai"), null));
        settingsList.addView(Ui.sectionTitle(this, "其他"));
        settingsList.addView(Ui.listRow(this, R.drawable.ic_info, "关于与法律信息",
                "版本更新、关于与隐私政策", () -> showCategory("about"), null));
        scroll.scrollTo(0, 0);
        Ui.enterChildren(settingsList, 8);
    }

    private void showCategory(String key) {
        currentCategory = key;
        for (java.util.Map.Entry<String, TextView> e : navItems.entrySet()) {
            boolean active = e.getKey().equals(key)
                    || ("appearance".equals(e.getKey()) && key.startsWith("style-"));
            e.getValue().setBackground(active ? Ui.selectionBg(this)
                    : Ui.ripple(this, Ui.R_CTRL));
            e.getValue().setTypeface(Ui.typeface(this, false, active));
            e.getValue().setTextColor(active ? Ui.TEXT : Ui.MUTED);
        }
        settingsList.removeAllViews();
        switch (key) {
            case "appearance":
                settingsTitle.setText(I18n.t(this, "外观"));
                settingsSubtitle.setText(I18n.t(this, "整体主题与编辑器主题"));
                buildAppearance(settingsList);
                break;
            case "style-theme":
                settingsTitle.setText(I18n.t(this, "主题"));
                settingsSubtitle.setText(I18n.t(this, "预设 · 自定义 · 风格包，点选即时应用"));
                buildStyleThemePage(settingsList);
                break;
            case "style-shape":
                settingsTitle.setText(I18n.t(this, "图标/卡片/窗口风格"));
                settingsSubtitle.setText(I18n.t(this, "点选即时应用"));
                buildShapePage(settingsList);
                break;
            case "style-font":
                settingsTitle.setText(I18n.t(this, "字体"));
                settingsSubtitle.setText(I18n.t(this, "界面与代码字体"));
                buildFontPage(settingsList);
                break;
            case "style-custom":
                settingsTitle.setText(I18n.t(this, "自定义主题"));
                settingsSubtitle.setText(I18n.t(this, "设计、保存与分享"));
                buildCustomPage(settingsList);
                break;
            case "style-pack":
                settingsTitle.setText(I18n.t(this, "风格包"));
                settingsSubtitle.setText(I18n.t(this, "导出、备份与导入"));
                buildPackPage(settingsList);
                break;
            case "editor":
                settingsTitle.setText(I18n.t(this, "编辑器"));
                settingsSubtitle.setText(I18n.t(this, "字号、缩进与补全"));
                buildEditor(settingsList);
                break;
            case "terminal":
                settingsTitle.setText(I18n.t(this, "终端"));
                settingsSubtitle.setText(I18n.t(this, "终端、Pip 源与权限"));
                buildSystem(settingsList);
                break;
            case "analysis":
                settingsTitle.setText(I18n.t(this, "代码分析"));
                settingsSubtitle.setText(I18n.t(this, "提示级别开关"));
                buildAnalysis(settingsList);
                break;
            case "ai":
                settingsTitle.setText(I18n.t(this, "AI 助手"));
                settingsSubtitle.setText(I18n.t(this, "供应商、模型、助手与 MCP"));
                buildAi(settingsList);
                break;
            default:
                settingsTitle.setText(I18n.t(this, "关于与法律信息"));
                settingsSubtitle.setText(I18n.t(this, "版本、更新与隐私"));
                buildAbout(settingsList);
                break;
        }
        scroll.scrollTo(0, 0);
        Ui.enterChildren(settingsList, 10);
    }

    private void buildAppearance(LinearLayout list) {
        // Grouped, no subtitle stacking: 主题 / 语言 / 字体 / 风格 / 横屏.
        // Each style area opens its own page with real previews.
        list.addView(section("主题", true));
        LinearLayout themeGroup = group();
        themeGroup.addView(chipRow(R.drawable.ic_layout, "整体主题", "",
                new String[]{"跟随系统", "浅色", "深色"},
                "system".equals(prefs.themeMode()) ? 0
                        : "light".equals(prefs.themeMode()) ? 1 : 2,
                idx -> {
                    prefs.setThemeMode(idx == 0 ? "system" : idx == 1 ? "light" : "dark");
                    Ui.recreateForTheme(this);
                }));
        themeGroup.addView(insetDivider());
        // Audit P2-85: one 主题 entry on the appearance page;
        // 预设 / 自定义 / 风格包 split inside it (themeHubNav)
        // instead of three overlapping rows across two sections.
        themeGroup.addView(valueRow(R.drawable.ic_palette, "主题",
                "预设 · 自定义 · 风格包",
                prefs.activeCustomTheme().isEmpty() ? styleName()
                        : prefs.activeCustomTheme(),
                v -> showCategory("style-theme")));
        list.addView(themeGroup);
        list.addView(section("语言", false));
        LinearLayout langGroup = group();
        langGroup.addView(valueRow(R.drawable.ic_globe, "语言与地区", "",
                I18n.languageName(this), v -> showLanguageMenu(v)));
        list.addView(langGroup);
        list.addView(section("字体", false));
        LinearLayout fontGroup = group();
        fontGroup.addView(valueRow(R.drawable.ic_text, "界面字体", "",
                fontLabel(prefs.uiFont()),
                v -> { fontFocusCode = Boolean.FALSE; showCategory("style-font"); }));
        fontGroup.addView(insetDivider());
        fontGroup.addView(valueRow(R.drawable.ic_code, "代码字体", "",
                fontLabel(prefs.codeFont()),
                v -> { fontFocusCode = Boolean.TRUE; showCategory("style-font"); }));
        list.addView(fontGroup);
        list.addView(section("风格", false));
        LinearLayout styleGroup = group();
        styleGroup.addView(valueRow(R.drawable.ic_layout, "图标/卡片/窗口风格", "",
                shapeName(), v -> showCategory("style-shape")));
        list.addView(styleGroup);
        list.addView(section("横屏与宽屏", false));
        LinearLayout landGroup = group();
        // 277, audit P2-98: this switch also gates the wide split
        // layout (Ui.isWide), so "横屏版本" alone misled tablet
        // users about what turning it off does.
        landGroup.addView(switchRow(R.drawable.ic_layout_row, "横屏 / 宽屏布局",
                "开启后横屏显示，宽屏（≥600dp）启用分栏",
                prefs.landscapeVersion(), v -> { prefs.setLandscapeVersion(v); YuPyApp.applyOrientation(this); }));
        landGroup.addView(insetDivider());
        landGroup.addView(switchRow(R.drawable.ic_lock, "禁止自动旋转", "",
                prefs.lockRotation(), v -> { prefs.setLockRotation(v); YuPyApp.applyOrientation(this); }));
        list.addView(landGroup);
        list.addView(section("编辑器主题", false));
        LinearLayout themeRow = Ui.row(this);
        themeRow.setGravity(Gravity.FILL_VERTICAL);
        themeRow.addView(themeOption("follow"), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        themeRow.addView(Ui.spacer(this, 8, 1));
        themeRow.addView(themeOption("light"), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        themeRow.addView(Ui.spacer(this, 8, 1));
        themeRow.addView(themeOption("dark"), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        themeRow.setMinimumHeight(Ui.dp(this, Ui.isCompactHeight(this) ? 104 : 148));
        list.addView(themeRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        refreshThemeOptions();
    }

    // ---------- Style subpages with real previews ----------

    private View presetCard(String title, boolean selected, View preview,
                            Runnable onTap) {
        return presetCard(title, selected, preview, onTap, null);
    }

    /** onMore (nullable) adds a visible ⋮ button in the card
     *  head (audit P1-22): custom-theme actions used to hide
     *  behind an invisible long-press hint / a separate menu
     *  that flattened every theme's actions into one list. */
    private View presetCard(String title, boolean selected, View preview,
                            Runnable onTap,
                            java.util.function.Consumer<View> onMore) {
        LinearLayout card = Ui.col(this);
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 12),
                Ui.dp(this, 14), Ui.dp(this, 12));
        // Audit P2-90: unselected presets were flat hairlines
        // (flat hairline) and nearly invisible; give every preset a
        // clear border, selected gets the accent stroke + check.
        // bgStrokeWidth, not bgStroke: the latter follows the
        // border-width setting and can be 0.
        card.setBackground(selected
                ? Ui.bgStrokeWidth(Ui.CARD, Ui.BLUE_DARK, Ui.R_CARD, 2f, this)
                : Ui.bgStrokeWidth(Ui.CARD, Ui.panelBorder(), Ui.R_CARD, 1.5f, this));
        card.setContentDescription(I18n.t(this, title + (selected ? "，当前" : "")));
        LinearLayout head = Ui.row(this);
        TextView t = Ui.text(this, title, 15, Ui.TEXT, true);
        head.addView(t, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (selected) {
            ImageView check = new ImageView(this);
            check.setImageResource(R.drawable.ic_check);
            check.setColorFilter(Ui.BLUE_DARK);
            int cp = Ui.dp(this, 5);
            check.setPadding(cp, cp, cp, cp);
            head.addView(check, Ui.lp(Ui.dp(this, 26), Ui.dp(this, 26)));
            TextView cur = Ui.text(this, "当前", 12, Ui.BLUE_DARK, true);
            head.addView(cur);
        }
        if (onMore != null) {
            ImageView more = Ui.iconBtn(this, R.drawable.ic_dots,
                    title + " 更多操作");
            more.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
            more.setOnClickListener(onMore::accept);
            head.addView(more);
        }
        card.addView(head);
        LinearLayout.LayoutParams pp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.topMargin = Ui.dp(this, 10);
        card.addView(preview, pp);
        card.setClickable(true);
        Ui.pressable(card);
        card.setOnClickListener(v -> onTap.run());
        LinearLayout.LayoutParams cp2 = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cp2.topMargin = Ui.dp(this, 10);
        card.setLayoutParams(cp2);
        return card;
    }

    private View themeMock(int[] c, boolean darkMock) {
        return themeMock(c, darkMock, 0, 0, 0);
    }

    /** Audit P2-89: token colours come from the theme being
     *  previewed, not one hardcoded violet/orange pair. A
     *  custom theme passes its own keyword/string/number
     *  (0 = unset); presets fall back to the exact hues
     *  Ui.EditorTheme uses, contrast-repaired against the
     *  mock surface the code actually sits on. No inner card:
     *  code sits flat on the mock, split by one hairline. */
    private View themeMock(int[] c, boolean darkMock,
                           int keyword, int string, int number) {
        LinearLayout mock = Ui.col(this);
        mock.setBackground(Ui.bgStrokeWidth(c[0], Ui.panelBorder(), 10, 1.5f, this));
        // 298b: 132dp mock minimum ate over a third of a
        // phone-landscape settings page per preview card;
        // the content itself is ~96dp, so compact height
        // only drops the empty tail.
        mock.setMinimumHeight(Ui.dp(this,
                Ui.isCompactHeight(this) ? 104 : 132));
        mock.setPadding(Ui.dp(this, 10), Ui.dp(this, 8),
                Ui.dp(this, 10), Ui.dp(this, 10));
        int fg = Ui.ensureContrast(c[3], c[0], 4.5);
        TextView bar = Ui.text(this, darkMock ? "深色" : "浅色", 11, fg, true);
        mock.addView(bar);
        View hair = new View(this);
        hair.setBackgroundColor(Ui.blend(c[0], fg, 0.18f));
        LinearLayout.LayoutParams hp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, Ui.dp(this, 1)));
        hp.topMargin = Ui.dp(this, 6);
        hp.bottomMargin = Ui.dp(this, 6);
        mock.addView(hair, hp);
        int kw = Ui.ensureContrast(keyword != 0 ? keyword
                : (darkMock ? 0xFFC4B5FD : 0xFF6D28D9), c[0], 4.5);
        int str = Ui.ensureContrast(string != 0 ? string
                : (darkMock ? 0xFF86EFAC : 0xFF15803D), c[0], 4.5);
        int num = Ui.ensureContrast(number != 0 ? number
                : (darkMock ? 0xFFFDBA74 : 0xFFC2410C), c[0], 4.5);
        android.text.SpannableString codeSpan =
                new android.text.SpannableString("def hello():");
        codeSpan.setSpan(new android.text.style.ForegroundColorSpan(kw),
                0, 3, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        codeSpan.setSpan(new android.text.style.ForegroundColorSpan(fg),
                3, codeSpan.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView code = Ui.text(this, "", 11, fg, true);
        code.setText(codeSpan);
        code.setTypeface(Ui.typeface(this, true, true));
        mock.addView(code);
        android.text.SpannableString code2Span =
                new android.text.SpannableString("    return \"hi\", 42");
        code2Span.setSpan(new android.text.style.ForegroundColorSpan(kw),
                4, 10, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        code2Span.setSpan(new android.text.style.ForegroundColorSpan(str),
                11, 15, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        code2Span.setSpan(new android.text.style.ForegroundColorSpan(num),
                17, 19, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView code2 = Ui.text(this, "", 11, fg, false);
        code2.setText(code2Span);
        code2.setTypeface(Ui.typeface(this, true, false));
        mock.addView(code2);
        LinearLayout btnRow = Ui.row(this);
        TextView btn = Ui.text(this, "运行", 11,
                Ui.contrastText(c[2]), true);
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(Ui.bg(c[2], 6, this));
        btn.setPadding(Ui.dp(this, 12), Ui.dp(this, 4),
                Ui.dp(this, 12), Ui.dp(this, 4));
        btnRow.addView(btn);
        TextView chip = Ui.text(this, "已选中", 11, fg, false);
        chip.setBackground(Ui.bg(c[4], 6, this));
        chip.setPadding(Ui.dp(this, 8), Ui.dp(this, 4),
                Ui.dp(this, 8), Ui.dp(this, 4));
        LinearLayout.LayoutParams chipP = Ui.lp(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        chipP.setMarginStart(Ui.dp(this, 8));
        btnRow.addView(chip, chipP);
        LinearLayout.LayoutParams bp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = Ui.dp(this, 8);
        mock.addView(btnRow, bp);
        return mock;
    }

    /** Audit P2-85: shared hub nav for the three theme pages,
     *  so 预设 / 自定义 / 风格包 switch in place instead of
     *  back-to-appearance round trips. Current row is inert
     *  and labelled 当前. */
    private void themeHubNav(LinearLayout list, String current) {
        LinearLayout nav = group();
        nav.addView(valueRow(R.drawable.ic_palette, "预设主题", "",
                "style-theme".equals(current) ? "当前" : styleName(),
                v -> { if (!"style-theme".equals(current)) showCategory("style-theme"); }));
        nav.addView(insetDivider());
        nav.addView(valueRow(R.drawable.ic_edit, "自定义主题", "",
                "style-custom".equals(current) ? "当前"
                        : prefs.activeCustomTheme().isEmpty() ? "未启用"
                        : prefs.activeCustomTheme(),
                v -> { if (!"style-custom".equals(current)) showCategory("style-custom"); }));
        nav.addView(insetDivider());
        nav.addView(valueRow(R.drawable.ic_share, "风格包", "",
                "style-pack".equals(current) ? "当前" : "管理",
                v -> { if (!"style-pack".equals(current)) showCategory("style-pack"); }));
        list.addView(nav);
    }

    private void buildStyleThemePage(LinearLayout list) {
        themeHubNav(list, "style-theme");
        for (String[] st : Ui.STYLES) {
            boolean selected = st[0].equals(prefs.styleTheme())
                    && prefs.activeCustomTheme().isEmpty();
            LinearLayout preview = Ui.row(this);
            preview.addView(themeMock(Ui.previewColors(st[0], false), false),
                    Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            preview.addView(Ui.spacer(this, 8, 1));
            preview.addView(themeMock(Ui.previewColors(st[0], true), true),
                    Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            list.addView(presetCard(st[1], selected, preview, () -> {
                prefs.setStyleTheme(st[0]);
                prefs.setActiveCustomTheme("");
                Ui.recreateForTheme(this);
            }));
        }
    }

    private View shapeMock(int cardR, int winR, int iconR,
                           int border, boolean vertical) {
        LinearLayout mock = Ui.col(this);
        // Preview the real floating panel (audit P2-88): panel
        // tint + panel border like Ui.panelBg, not page BG; the
        // inner card stroke follows the border setting, and the
        // buttons below mirror the real dialog buttons.
        mock.setBackground(Ui.bgStrokeWidth(Ui.panelColor(),
                Ui.panelBorder(), winR, 1.5f, this));
        // 298b: same compact-height trim as themeMock;
        // shapeMock/info pair side by side, keep equal.
        mock.setMinimumHeight(Ui.dp(this,
                Ui.isCompactHeight(this) ? 104 : 132));
        mock.setPadding(Ui.dp(this, 10), Ui.dp(this, 8),
                Ui.dp(this, 10), Ui.dp(this, 10));
        LinearLayout inner = Ui.col(this);
        GradientDrawable innerBg = Ui.bg(Ui.CARD, cardR, this);
        if (border > 0) innerBg.setStroke(Ui.dp(this, border), Ui.BORDER);
        inner.setBackground(innerBg);
        inner.setPadding(Ui.dp(this, 10), Ui.dp(this, 8),
                Ui.dp(this, 10), Ui.dp(this, 8));
        LinearLayout row = Ui.row(this);
        FrameLayout tile = new FrameLayout(this);
        tile.setBackground(Ui.bg(Ui.TRACK, iconR, this));
        ImageView iv = new ImageView(this);
        iv.setImageResource(R.drawable.ic_palette);
        iv.setColorFilter(Ui.TEXT);
        int pad = Ui.dp(this, 7);
        iv.setPadding(pad, pad, pad, pad);
        tile.addView(iv, new FrameLayout.LayoutParams(
                Ui.dp(this, 34), Ui.dp(this, 34)));
        row.addView(tile, Ui.lp(Ui.dp(this, 34), Ui.dp(this, 34)));
        row.addView(Ui.spacer(this, 10, 1));
        LinearLayout texts = Ui.col(this);
        texts.addView(Ui.text(this, "卡片标题", 13, Ui.TEXT, true));
        texts.addView(Ui.text(this, "print(\"hello\")", 11, Ui.MUTED, false));
        row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        inner.addView(row);
        mock.addView(inner);
        LinearLayout btns = vertical ? Ui.col(this) : Ui.row(this);
        TextView ok = Ui.text(this, "确定", 12,
                Ui.contrastText(Ui.BLUE), true);
        ok.setGravity(Gravity.CENTER);
        ok.setBackground(Ui.bg(Ui.BLUE, 8, this));
        ok.setPadding(Ui.dp(this, 14), Ui.dp(this, 6),
                Ui.dp(this, 14), Ui.dp(this, 6));
        TextView cancel = Ui.text(this, "取消", 12, Ui.MUTED, false);
        cancel.setGravity(Gravity.CENTER);
        cancel.setBackground(null);
        cancel.setPadding(Ui.dp(this, 14), Ui.dp(this, 6),
                Ui.dp(this, 14), Ui.dp(this, 6));
        if (vertical) {
            btns.addView(ok, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams cp3 = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            cp3.topMargin = Ui.dp(this, 6);
            btns.addView(cancel, cp3);
        } else {
            btns.addView(cancel, Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            btns.addView(Ui.spacer(this, 8, 1));
            btns.addView(ok, Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        LinearLayout.LayoutParams bp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = Ui.dp(this, 8);
        mock.addView(btns, bp);
        return mock;
    }

    private void buildShapePage(LinearLayout list) {
        Object[][] presets = {
                {"classic", "经典", 14, 24, 12, 1, "horizontal"},
                {"rounded", "大圆角", 24, 36, 20, 1, "horizontal"},
                {"sharp", "锐利直角", 2, 4, 2, 1, "horizontal"},
                {"soft", "柔和卡片", 20, 28, 16, 0, "horizontal"},
                {"flat", "扁平无影", 12, 20, 10, 0, "horizontal"},
                {"outline", "描边窗口", 16, 24, 12, 3, "vertical"}};
        for (Object[] pr : presets) {
            boolean selected = pr[0].equals(prefs.shapeStyle());
            list.addView(presetCard((String) pr[1], selected,
                    shapeMock((int) pr[2], (int) pr[3], (int) pr[4],
                            (int) pr[5], "vertical".equals(pr[6])),
                    () -> applyShape((String) pr[0], (int) pr[2],
                            (int) pr[3], (int) pr[4], (int) pr[5],
                            (String) pr[6])));
        }
        boolean customSel = "custom".equals(prefs.shapeStyle());
        list.addView(presetCard("自定义设计", customSel,
                shapeMock(prefs.cardRadius(), prefs.windowRadius(),
                        prefs.iconCorner(), prefs.borderWidth(),
                        "vertical".equals(prefs.buttonLayout())),
                () -> designShape()));
    }

    private void buildFontPage(LinearLayout list) {
        // Audit P2-91/92: import pinned to the top (was the
        // last row under 字重与行高), a search field filters
        // both ~14-row sections in place, and an imported
        // font can be deleted here to restore the defaults.
        list.addView(section("导入字体", true));
        LinearLayout importGroup = group();
        boolean hasCustom = !prefs.customFontPath().isEmpty();
        importGroup.addView(valueRow(R.drawable.ic_import, "导入字体文件",
                "导入时选择应用到界面、代码或两者",
                hasCustom ? "已导入" : "未导入",
                v -> chooseFontImportScope(v)));
        if (hasCustom) {
            boolean uiCustom = "custom".equals(prefs.uiFont());
            boolean codeCustom = "custom".equals(prefs.codeFont());
            String using = uiCustom && codeCustom ? "界面和代码"
                    : uiCustom ? "界面" : codeCustom ? "代码" : "";
            importGroup.addView(insetDivider());
            importGroup.addView(valueRow(R.drawable.ic_close, "删除导入字体",
                    using.isEmpty() ? "删除后恢复默认字体"
                            : "正在用于" + using + "，删除后恢复默认",
                    "", v -> confirmDeleteCustomFont()));
        }
        list.addView(importGroup);

        LinearLayout searchRow = Ui.row(this);
        searchRow.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 2));
        EditText search = new EditText(this);
        search.setHint(I18n.t(this, "搜索字体"));
        search.setSingleLine(true);
        search.setTextSize(14);
        search.setTextColor(Ui.TEXT);
        search.setHintTextColor(Ui.MUTED);
        search.setTypeface(Ui.typeface(this, false, false));
        search.setBackground(Ui.bgStrokeWidth(Ui.TRACK, Ui.panelBorder(),
                Math.min(Ui.R_CTRL, 10), 1.5f, this));
        search.setPadding(Ui.dp(this, 12), Ui.dp(this, 10),
                Ui.dp(this, 12), Ui.dp(this, 10));
        search.setMinHeight(Ui.dp(this, 44));
        search.setContentDescription(I18n.t(this, "搜索字体"));
        TextView clear = Ui.text(this, "清除", 13, Ui.BLUE_DARK, true);
        clear.setGravity(Gravity.CENTER);
        clear.setMinHeight(Ui.dp(this, 44));
        // Landscape21: two glyphs + padding landed under
        // the 44dp width floor.
        clear.setMinWidth(Ui.dp(this, 44));
        clear.setPadding(Ui.dp(this, 10), Ui.dp(this, 8),
                Ui.dp(this, 4), Ui.dp(this, 8));
        clear.setClickable(true);
        Ui.addRipple(clear, 0);
        clear.setVisibility(View.GONE);
        clear.setOnClickListener(v -> search.setText(""));
        searchRow.addView(search, Ui.lp(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        searchRow.addView(clear);
        list.addView(searchRow);

        TextView uiSection = section("界面字体", false);
        list.addView(uiSection);
        LinearLayout uiGroup = group();
        list.addView(uiGroup);
        TextView codeSection = section("代码字体", false);
        list.addView(codeSection);
        LinearLayout codeGroup = group();
        list.addView(codeGroup);
        TextView noMatch = Ui.text(this,
                "没有匹配的字体，换个关键词或清除搜索", 13, Ui.MUTED, false);
        noMatch.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        noMatch.setVisibility(View.GONE);
        list.addView(noMatch);
        // Debounced (295 hot-path): each keystroke removed
        // and rebuilt both font groups (56 rows with
        // typefaces/ripples) even though only the settled
        // query is ever read. Focus stays in the field --
        // the groups below rebuild in place, as before --
        // and the clear affordance still flips instantly
        // in the watcher.
        Runnable renderFonts = () -> {
            if (isFinishing() || isDestroyed()) return;
            String q = search.getText().toString().trim()
                    .toLowerCase(java.util.Locale.ROOT);
            clear.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
            int uiShown = fillFontGroup(uiGroup, false, q);
            int codeShown = fillFontGroup(codeGroup, true, q);
            uiSection.setVisibility(uiShown > 0 ? View.VISIBLE : View.GONE);
            codeSection.setVisibility(codeShown > 0 ? View.VISIBLE : View.GONE);
            noMatch.setVisibility(uiShown + codeShown == 0
                    ? View.VISIBLE : View.GONE);
        };
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void afterTextChanged(android.text.Editable e) {
                boolean blank = true;
                for (int i = 0; i < e.length(); i++) {
                    if (e.charAt(i) > ' ') { blank = false; break; }
                }
                clear.setVisibility(blank
                        ? View.GONE : View.VISIBLE);
                search.removeCallbacks(renderFonts);
                search.postDelayed(renderFonts, 120);
            }
        });
        renderFonts.run();

        list.addView(section("字重与行高", false));
        LinearLayout metrics = group();
        metrics.addView(valueRow(R.drawable.ic_text, "字重", "",
                String.valueOf(prefs.fontWeight()),
                v -> showFontMetricsMenu(v, true)));
        metrics.addView(insetDivider());
        metrics.addView(valueRow(R.drawable.ic_text, "行高", "",
                String.valueOf(prefs.lineHeight()),
                v -> showFontMetricsMenu(v, false)));
        list.addView(metrics);
        // 277, audit P2-83: land on the section the user tapped
        // on the appearance page instead of always the top.
        // Consumed once so later rebuilds (rotation) keep place.
        if (fontFocusCode != null && scroll != null) {
            final View target = fontFocusCode ? codeSection : uiSection;
            fontFocusCode = null;
            scroll.post(() -> scroll.scrollTo(0, Math.max(0,
                    target.getTop() - Ui.dp(this, 8))));
        }
    }

    /** Fill one font section, honouring the search query;
     *  returns how many rows are shown. */
    // Pre-lowercased font names (290 hot-path): the search
    // watcher refills both groups per keystroke and used to
    // toLowerCase every name/id plus re-read three prefs
    // (SP map lookups) per row.
    private static String[] fontNameLower, fontIdLower;

    private int fillFontGroup(LinearLayout group, boolean code, String q) {
        group.removeAllViews();
        if (fontNameLower == null) {
            fontNameLower = new String[Ui.FONTS.length];
            fontIdLower = new String[Ui.FONTS.length];
            for (int i = 0; i < Ui.FONTS.length; i++) {
                fontNameLower[i] = Ui.FONTS[i][1]
                        .toLowerCase(java.util.Locale.ROOT);
                fontIdLower[i] = Ui.FONTS[i][0]
                        .toLowerCase(java.util.Locale.ROOT);
            }
        }
        boolean hasCustom = !prefs.customFontPath().isEmpty();
        String selectedFont = code ? prefs.codeFont() : prefs.uiFont();
        int shown = 0;
        for (int i = 0; i < Ui.FONTS.length; i++) {
            String[] f = Ui.FONTS[i];
            if ("custom".equals(f[0]) && !hasCustom) continue;
            if (!q.isEmpty()
                    && !fontNameLower[i].contains(q)
                    && !fontIdLower[i].contains(q)) {
                continue;
            }
            if (shown > 0) group.addView(insetDivider());
            group.addView(fontRow(f, code, selectedFont));
            shown++;
        }
        return shown;
    }

    /** Audit P2-92: pick the import target up front instead
     *  of silently overwriting both fonts. */
    private void chooseFontImportScope(View anchor) {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_text, "界面和代码",
                "需要中文字形", () -> {
            pendingFontScope = "both"; importFont();
        }));
        items.add(new Ui.MenuItem(R.drawable.ic_text, "仅界面字体",
                "需要中文字形，代码字体不变", () -> {
            pendingFontScope = "ui"; importFont();
        }));
        items.add(new Ui.MenuItem(R.drawable.ic_code, "仅代码字体",
                "不要求中文，界面字体不变", () -> {
            pendingFontScope = "code"; importFont();
        }));
        Ui.showMenu(this, anchor, "导入字体应用到", items, false);
    }

    /** Audit P2-91/92: delete the imported font and restore
     *  whichever side was using it to its default. */
    private void confirmDeleteCustomFont() {
        boolean uiCustom = "custom".equals(prefs.uiFont());
        boolean codeCustom = "custom".equals(prefs.codeFont());
        String using = uiCustom && codeCustom ? "界面和代码"
                : uiCustom ? "界面" : codeCustom ? "代码" : "";
        Ui.showDialog(this, "删除导入字体？",
                using.isEmpty() ? "删除后恢复默认字体。"
                        : "它正在用于" + using + "，删除后恢复默认字体。",
                "删除", true, () -> {
            java.io.File dir = new java.io.File(getFilesDir(), "fonts");
            for (String name : new String[]{"custom-font.ttf",
                    "custom-font.bak", "custom-font.tmp"}) {
                java.io.File f = new java.io.File(dir, name);
                if (f.exists()) f.delete();
            }
            String path = prefs.customFontPath();
            if (!path.isEmpty()) {
                java.io.File f = new java.io.File(path);
                if (f.exists()) f.delete();
            }
            prefs.setCustomFontPath("");
            if (uiCustom) prefs.setUiFont("system");
            if (codeCustom) prefs.setCodeFont("monospace");
            Ui.notice(this, "已删除导入字体，恢复默认");
            recreate();
        });
    }

    private View fontRow(String[] f, boolean code,
            String selectedFont) {
        boolean selected = f[0].equals(selectedFont);
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        LinearLayout texts = Ui.col(this);
        TextView name = Ui.text(this, f[1], 14, Ui.TEXT, selected);
        texts.addView(name);
        TextView preview = Ui.text(this,
                code ? "def hello():  # 中文 123" : "Aa 中文 123 预览",
                13, Ui.MUTED, false);
        preview.setTypeface(Ui.typefaceFor(this, f[0], false));
        texts.addView(preview);
        row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (selected) {
            ImageView check = new ImageView(this);
            check.setImageResource(R.drawable.ic_check);
            check.setColorFilter(Ui.BLUE_DARK);
            int cp = Ui.dp(this, 5);
            check.setPadding(cp, cp, cp, cp);
            row.addView(check, Ui.lp(Ui.dp(this, 26), Ui.dp(this, 26)));
        }
        row.setClickable(true);
        Ui.addRipple(row, 0);
        row.setOnClickListener(v -> {
            if (code) prefs.setCodeFont(f[0]); else prefs.setUiFont(f[0]);
            recreate();
        });
        return row;
    }

    private void buildCustomPage(LinearLayout list) {
        themeHubNav(list, "style-custom");
        org.json.JSONArray arr = customArray();
        if (arr.length() == 0) {
            TextView empty = Ui.text(this,
                    "还没有自定义主题，点下面新建一套", 13, Ui.MUTED, false);
            empty.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
            list.addView(empty);
        }
        for (int i = 0; i < arr.length(); i++) {
            org.json.JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String name = o.optString("name");
            boolean selected = name.equals(prefs.activeCustomTheme());
            int[] c = {parseHex(o.optString("bg"), Ui.BG),
                    parseHex(o.optString("card"), Ui.CARD),
                    parseHex(o.optString("accent"), Ui.BLUE_DARK),
                    parseHex(o.optString("text"), Ui.TEXT),
                    Ui.TRACK};
            final org.json.JSONObject themeObj = o;
            list.addView(presetCard(name, selected,
                    themeMock(c, Ui.luminance(c[0]) < 0.18,
                            parseHex(o.optString("keyword"), 0),
                            parseHex(o.optString("string"), 0),
                            parseHex(o.optString("number"), 0)),
                    () -> enableCustomTheme(themeObj, name),
                    anchor -> showCustomThemeActions(
                            anchor, themeObj, name, selected)));
        }
        LinearLayout actions = group();
        LinearLayout.LayoutParams ap = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ap.topMargin = Ui.dp(this, 14);
        actions.setLayoutParams(ap);
        actions.addView(valueRow(R.drawable.ic_edit, "新建 / 设计主题", "",
                "", v -> designTheme(null)));
        actions.addView(insetDivider());
        actions.addView(valueRow(R.drawable.ic_import, "导入 / 管理全部主题", "",
                "", v -> showCustomThemeMenu(v)));
        if (!prefs.activeCustomTheme().isEmpty()) {
            actions.addView(insetDivider());
            actions.addView(valueRow(R.drawable.ic_close, "停用自定义主题", "",
                    "", v -> {
                        prefs.setActiveCustomTheme("");
                        Ui.recreateForTheme(this);
                    }));
        }
        list.addView(actions);
    }

    /** vc358: enabling a custom theme also moves the shell
     *  mode to the theme's polarity, so it takes effect at
     *  once instead of being held back by the polarity guard
     *  in Ui.setPalette (dark custom + 浅色 shell). */
    private void syncThemeModeToCustom(org.json.JSONObject o) {
        int bg = parseHex(o.optString("bg"), Ui.BG);
        prefs.setThemeMode(Ui.luminance(bg) < 0.18
                ? "dark" : "light");
    }
    private void enableCustomTheme(org.json.JSONObject o,
                                   String name) {
        prefs.setActiveCustomTheme(name);
        syncThemeModeToCustom(o);
        Ui.recreateForTheme(this);
    }

    private int parseHex(String hex, int fallback) {
        try {
            return android.graphics.Color.parseColor(hex) | 0xFF000000;
        } catch (Exception e) {
            return fallback;
        }
    }

    private void buildPackPage(LinearLayout list) {
        themeHubNav(list, "style-pack");
        TextView cur = Ui.text(this, "当前：" + styleName() + " · "
                + shapeName() + " · " + fontLabel(prefs.uiFont()),
                13, Ui.MUTED, false);
        cur.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 10));
        list.addView(cur);
        LinearLayout preview = Ui.row(this);
        preview.addView(themeMock(Ui.previewColors(prefs.styleTheme(), false), false),
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        preview.addView(Ui.spacer(this, 8, 1));
        preview.addView(themeMock(Ui.previewColors(prefs.styleTheme(), true), true),
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        list.addView(preview);
        LinearLayout shapeRow = Ui.row(this);
        LinearLayout.LayoutParams srp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        srp.topMargin = Ui.dp(this, 8);
        shapeRow.setLayoutParams(srp);
        shapeRow.addView(shapeMock(prefs.cardRadius(), prefs.windowRadius(),
                        prefs.iconCorner(), prefs.borderWidth(),
                        "vertical".equals(prefs.buttonLayout())),
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        shapeRow.addView(Ui.spacer(this, 8, 1));
        LinearLayout info = Ui.col(this);
        info.setBackground(Ui.panelBg(10, this));
        info.setPadding(Ui.dp(this, 12), Ui.dp(this, 10),
                Ui.dp(this, 12), Ui.dp(this, 10));
        info.setMinimumHeight(Ui.dp(this,
                Ui.isCompactHeight(this) ? 104 : 132));
        info.addView(Ui.text(this, "包含内容", 13, Ui.TEXT, true));
        TextView detail = Ui.text(this,
                "主题 · 形状 · 字体\n字重行高 · 编辑器主题\n横屏与旋转设置",
                12, Ui.MUTED, false);
        LinearLayout.LayoutParams dp2 = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        dp2.topMargin = Ui.dp(this, 6);
        info.addView(detail, dp2);
        shapeRow.addView(info, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        list.addView(shapeRow);
        LinearLayout actions = group();
        LinearLayout.LayoutParams ap = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ap.topMargin = Ui.dp(this, 14);
        actions.setLayoutParams(ap);
        boolean firstAction = true;
        for (Ui.MenuItem item : stylePackActions()) {
            if (!firstAction) actions.addView(insetDivider());
            firstAction = false;
            actions.addView(valueRow(item.iconRes, item.label,
                    item.sub == null ? "" : item.sub, "",
                    v -> item.action.run()));
        }
        list.addView(actions);
    }

    private void buildEditor(LinearLayout list) {
        list.addView(section("编辑", true));
        LinearLayout editorGroup = group();
        editorGroup.addView(seekRow(R.drawable.ic_edit, "字号", "编辑器代码大小",
                12, 22, Math.round(prefs.fontSize()), fmtSize(prefs.fontSize()),
                v -> prefs.setFontSize(v)));
        editorGroup.addView(insetDivider());
        editorGroup.addView(seekRow(R.drawable.ic_code, "Tab 宽度", "缩进空格数",
                2, 8, prefs.tabWidth(), v -> prefs.setTabWidth(v)));
        editorGroup.addView(insetDivider());
        editorGroup.addView(switchRow(R.drawable.ic_context, "显示行号", "编辑器左侧行号",
                prefs.lineNumbers(), prefs::setLineNumbers));
        editorGroup.addView(insetDivider());
        editorGroup.addView(switchRow(R.drawable.ic_code, "缩进竖线", "按层级显示参考线",
                prefs.indentGuides(), prefs::setIndentGuides));
        editorGroup.addView(insetDivider());
        editorGroup.addView(switchRow(R.drawable.ic_bulb, "启用自动补全", "输入时预测候选，点选插入",
                prefs.completion(), prefs::setCompletion));
        editorGroup.addView(insetDivider());
        editorGroup.addView(switchRow(R.drawable.ic_save, "自动保存",
                "有路径自动写回，未命名存草稿",
                prefs.autoSave(), prefs::setAutoSave));
        editorGroup.addView(insetDivider());
        editorGroup.addView(valueRow(R.drawable.ic_keyboard, "底栏快捷键",
                "短按/长按功能、插入文本、拖动排序", "",
                v -> startActivity(new Intent(this, SymbolBarActivity.class))));
        list.addView(editorGroup);
    }

    private void buildAnalysis(LinearLayout list) {
        list.addView(section("提示级别", true));
        LinearLayout analysisGroup = group();
        analysisGroup.addView(switchRow(R.drawable.ic_warning, "显示致命错误", "括号/字符串未闭合，红色波浪线",
                prefs.analysis(Analyzer.FATAL), v -> prefs.setAnalysis(Analyzer.FATAL, v)));
        analysisGroup.addView(insetDivider());
        analysisGroup.addView(switchRow(R.drawable.ic_info, "显示错误", "语法错误、未定义名称、缩进问题",
                prefs.analysis(Analyzer.ERROR), v -> prefs.setAnalysis(Analyzer.ERROR, v)));
        analysisGroup.addView(insetDivider());
        analysisGroup.addView(switchRow(R.drawable.ic_warning, "显示警告", "未用导入、裸 except、== None 等",
                prefs.analysis(Analyzer.WARNING), v -> prefs.setAnalysis(Analyzer.WARNING, v)));
        analysisGroup.addView(insetDivider());
        analysisGroup.addView(switchRow(R.drawable.ic_edit, "显示约定", "行长、命名、行尾空白",
                prefs.analysis(Analyzer.CONVENTION), v -> prefs.setAnalysis(Analyzer.CONVENTION, v)));
        analysisGroup.addView(insetDivider());
        analysisGroup.addView(switchRow(R.drawable.ic_code, "显示重构建议", "函数太长、参数太多",
                prefs.analysis(Analyzer.REFACTOR), v -> prefs.setAnalysis(Analyzer.REFACTOR, v)));
        analysisGroup.addView(insetDivider());
        analysisGroup.addView(switchRow(R.drawable.ic_text, "行太长提示", "默认关闭",
                prefs.lineTooLong(), v -> prefs.setLineTooLong(v)));
        analysisGroup.addView(insetDivider());
        analysisGroup.addView(seekRow(R.drawable.ic_text, "最大行长", "代码分析参数，超过提示",
                60, 160, prefs.maxLineLength(), v -> prefs.setMaxLineLength(v)));
        // Disabled issue messages (from the editor detail dialog):
        // each row restores that category.
        java.util.List<String> disabled =
                new java.util.ArrayList<>(prefs.disabledIssueCodes());
        java.util.Collections.sort(disabled);
        if (disabled.isEmpty()) {
            // Audit P3-138: empty state is plain explanation
            // text, not a valueRow shaped like a tappable row.
            analysisGroup.addView(insetDivider());
            TextView none = Ui.text(this,
                    "已禁用的消息：无。在编辑器点错误/警告详情可禁用某类消息。",
                    12, Ui.MUTED, false);
            none.setPadding(Ui.dp(this, 46), Ui.dp(this, 8),
                    Ui.dp(this, 4), Ui.dp(this, 8));
            none.setLineSpacing(0, 1.35f);
            analysisGroup.addView(none);
        } else {
            for (String key : disabled) {
                analysisGroup.addView(insetDivider());
                LinearLayout row = Ui.row(this);
                row.setPadding(0, Ui.dp(this, Ui.isCompactHeight(this) ? 3 : 8), 0, Ui.dp(this, Ui.isCompactHeight(this) ? 3 : 8));
                row.addView(tile(R.drawable.ic_info),
                        Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
                row.addView(Ui.spacer(this, 10, 1));
                row.addView(rowTexts("已禁用：" + key, "该类消息不再提示"),
                        Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                TextView restore = Ui.text(this, "恢复", 13, Ui.BLUE_DARK, true);
                restore.setBackground(null);
                restore.setPadding(Ui.dp(this, 8), Ui.dp(this, 8),
                        Ui.dp(this, 8), Ui.dp(this, 8));
                restore.setMinHeight(Ui.dp(this, 44));
                restore.setGravity(Gravity.CENTER);
                Ui.addRipple(restore, 0);
                restore.setClickable(true);
                restore.setOnClickListener(v -> {
                    prefs.setIssueDisabled(key, false);
                    Ui.notice(this, "已恢复：" + key);
                    recreate();
                });
                row.addView(restore);
                analysisGroup.addView(row);
            }
        }
        list.addView(analysisGroup);
    }

    /** vc376: a directory "exists" too -- it passed validation
     *  and the terminal then died with a raw exec error. */
    static boolean isUsableShell(java.io.File f) {
        return f != null && f.isFile() && f.canExecute();
    }

    private String pipSourceName() {
        for (String[] src : PipCore.SOURCES) {
            if (src[0].equals(prefs.pipSource())) return src[1];
        }
        return "清华源";
    }

    private void showPipSourceMenu(View anchor) {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        for (String[] src : PipCore.SOURCES) {
            items.add(new Ui.MenuItem(R.drawable.ic_package, src[1],
                    src[0].equals(prefs.pipSource()) ? "当前使用" : src[2],
                    () -> {
                        prefs.setPipSource(src[0]);
                        recreate();
                    }));
        }
        Ui.showMenu(this, anchor, "Pip 装包源", items, false);
    }

    private void buildSystem(LinearLayout list) {
        list.addView(section("终端与装包", true));
        LinearLayout sysGroup = group();
        sysGroup.addView(seekRow(R.drawable.ic_terminal, "终端字号", "终端与控制台输出",
                11, 20, Math.round(prefs.termFontSize()), fmtSize(prefs.termFontSize()),
                v -> prefs.setTermFontSize(v)));
        sysGroup.addView(insetDivider());
        sysGroup.addView(valueRow(R.drawable.ic_package, "Pip 装包源",
                "默认清华 · 终端 pip 同步使用", pipSourceName(),
                v -> showPipSourceMenu(v)));
        sysGroup.addView(insetDivider());
        sysGroup.addView(valueRow(R.drawable.ic_code, "解释器名称", "解释器页显示的名字",
                prefs.interpreterName(), v -> Ui.showInputDialog(this, "解释器名称",
                        "如 PyNova Python " + BuildConfig.PY_VERSION, prefs.interpreterName(), "保存",
                        value -> value.trim().isEmpty()
                                ? "解释器名称不能为空"
                                : value.trim().length() > 40
                                        ? "解释器名称最多 40 字" : null,
                        value -> {
                            if (!value.trim().isEmpty()
                                    && value.trim().length() <= 40) {
                                prefs.setInterpreterName(value.trim());
                                recreate();
                            }
                        })));
        sysGroup.addView(insetDivider());
        sysGroup.addView(seekRow(R.drawable.ic_gear, "OMP_NUM_THREADS", "原生库线程数，0 为自动",
                0, 8, prefs.ompThreads(), v -> prefs.setOmpThreads(v)));
        sysGroup.addView(insetDivider());
        sysGroup.addView(valueRow(R.drawable.ic_terminal, "自定义 Shell 路径", "终端启动的 shell",
                prefs.shellPath(), v -> Ui.showInputDialog(this, "自定义 Shell 路径",
                        "/system/bin/sh", prefs.shellPath(), "保存", value -> {
                            String path = value.trim();
                            if (path.isEmpty()) path = "/system/bin/sh";
                            return isUsableShell(
                                    new java.io.File(path)) ? null
                                    : "这个路径不是可执行的 shell 文件，没有保存";
                        }, value -> {
                            String path = value.trim();
                            if (path.isEmpty()) path = "/system/bin/sh";
                            if (!isUsableShell(new java.io.File(path))) {
                                Ui.notice(this,
                                        "这个路径不是可执行的 shell 文件，没有保存");
                                return;
                            }
                            prefs.setShellPath(path);
                            recreate();
                        })));
        sysGroup.addView(insetDivider());
        sysGroup.addView(valueRow(R.drawable.ic_lock, "附加权限", "文件夹授权与系统权限",
                "管理", v -> {
                    Intent intent = new Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName()));
                    startActivity(intent);
                }));
        list.addView(sysGroup);
    }

    /**
     * AI category is only an entry list now: provider/model/assistant/MCP
     * management lives in AiSettingsActivity (old single Base URL / Key /
     * model rows are gone; AiStore migrates the legacy config).
     */
    private void buildAi(LinearLayout list) {
        list.addView(section("AI", true));
        String summary = "未设置";
        try {
            AiStore store = new AiStore(this);
            Provider provider = store.provider(store.defaultProviderId());
            String model = store.defaultModel();
            if (provider != null && model != null && !model.isEmpty()) {
                summary = provider.name + " / " + model;
            } else if (model != null && !model.isEmpty()) {
                summary = model;
            }
        } catch (Exception e) {
            // Audit P3-137: a read failure used to masquerade as
            // "未设置", misleading users who had configured AI.
            summary = "读取失败，点按重试";
        }
        LinearLayout aiGroup = group();
        // Audit P2-86: "AI 设置" and "当前默认模型" both opened
        // AiSettings; merge into one row carrying the current
        // default model as its value.
        aiGroup.addView(valueRow(R.drawable.ic_sparkle, "AI 设置",
                "供应商、模型、助手与 MCP 服务器 · 右侧为当前默认模型", summary,
                v -> startActivity(new Intent(this, AiSettingsActivity.class))));
        aiGroup.addView(insetDivider());
        aiGroup.addView(valueRow(R.drawable.ic_sparkle, "打开 AI 聊天",
                "流式回答，记录只存本机", "",
                v -> startActivity(new Intent(this, AiActivity.class))));
        list.addView(aiGroup);
        TextView note = Ui.text(this,
                "接口与 Key 全部只存本机，Key 加密存储；旧版填写的 Base URL / Key / 模型会自动迁移为一个供应商。",
                12, Ui.MUTED, false);
        note.setLineSpacing(0, 1.4f);
        LinearLayout.LayoutParams np = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        np.topMargin = Ui.dp(this, 8);
        list.addView(note, np);
    }

    private void buildAbout(LinearLayout list) {
        LinearLayout versionRow = Ui.col(this);
        versionRow.setBackground(Ui.flatBg(this));
        versionRow.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
        LinearLayout head = Ui.row(this);
        head.addView(tile(R.drawable.ic_info), Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        head.addView(Ui.spacer(this, 10, 1));
        LinearLayout texts = Ui.col(this);
        texts.addView(Ui.text(this, "PyNova " + BuildConfig.VERSION_NAME, 15, Ui.TEXT, true));
        TextView sub = Ui.text(this, "Python " + BuildConfig.PY_VERSION + " 解释器 · 编辑器", 12, Ui.MUTED, false);
        LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.dp(this, 4);
        texts.addView(sub, sp);
        head.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        versionRow.addView(head);
        list.addView(versionRow);

        list.addView(section("法律信息", false));
        LinearLayout aboutGroup = group();
        // 277, audit P2-87: version/Python already shown in the
        // header row above; don't repeat them here.
        aboutGroup.addView(valueRow(R.drawable.ic_info, "关于 PyNova", "功能介绍与更新",
                "", v -> startActivity(new Intent(this, AboutActivity.class))));
        aboutGroup.addView(insetDivider());
        aboutGroup.addView(valueRow(R.drawable.ic_lock, "隐私政策", "数据只存本机",
                "", v -> {
                    Intent intent = new Intent(this, AboutActivity.class);
                    intent.putExtra("focus", "privacy");
                    startActivity(intent);
                }));
        list.addView(aboutGroup);
    }

    private TextView section(String s, boolean first) {
        TextView t = Ui.sectionTitle(this, s);
        if (first) {
            LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) t.getLayoutParams();
            p.topMargin = Ui.dp(this, 4);
        }
        return t;
    }

    /** Flat group: rows separated by inset hairlines, no box. */
    private LinearLayout group() {
        LinearLayout group = Ui.col(this);
        group.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 2));
        return group;
    }

    private FrameLayout tile(int iconRes) {
        FrameLayout tile = new FrameLayout(this);
        tile.setBackground(null);
        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        iv.setColorFilter(Ui.TEXT);
        int pad = Ui.dp(this, 8);
        iv.setPadding(pad, pad, pad, pad);
        tile.addView(iv, new FrameLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36)));
        return tile;
    }

    private View insetDivider() {
        View d = Ui.divider(this);
        LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, Ui.dp(this, 1)));
        p.setMarginStart(Ui.dp(this, 46));
        d.setLayoutParams(p);
        return d;
    }

    // ---------- Theme preview options ----------

    private View themeOption(String mode) {
        boolean dark = "dark".equals(mode)
                || ("follow".equals(mode) && prefs.shellDark());
        LinearLayout option = Ui.col(this);
        option.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        Ui.addRipple(option, 12);
        option.setClickable(true);
        Ui.pressable(option);

        LinearLayout preview = Ui.col(this);
        preview.setBackground(dark ? Ui.bg(0xFF171815, 10, this)
                : Ui.bgStroke(0xFFFFFFFF, Ui.BORDER, 10, this));
        preview.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        LinearLayout dots = Ui.row(this);
        int[] dotColors = {Ui.RED, Ui.YELLOW, Ui.GREEN};
        for (int i = 0; i < dotColors.length; i++) {
            View dot = new View(this);
            dot.setBackground(Ui.bg(dotColors[i], 999, this));
            dots.addView(dot, Ui.lp(Ui.dp(this, 7), Ui.dp(this, 7)));
            if (i < dotColors.length - 1) dots.addView(Ui.spacer(this, 5, 1));
        }
        preview.addView(dots);
        preview.addView(codeLine(dark ? 0xFFC9B37E : Ui.BLUE_DARK, 44, 0));
        preview.addView(codeLine(dark ? Ui.YELLOW : 0xFFB26A00, 30, 10));
        preview.addView(codeLine(dark ? 0xFF6FE3B4 : Ui.GREEN, 40, 10));
        option.addView(preview, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout labelRow = Ui.row(this);
        LinearLayout.LayoutParams lrp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lrp.topMargin = Ui.dp(this, 8);
        TextView themeLabel = Ui.text(this,
                "follow".equals(mode) ? "跟随整体" : dark ? "深色" : "浅色",
                14, Ui.TEXT, true);
        themeLabel.setSingleLine(true);
        themeLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        labelRow.addView(themeLabel,
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ImageView checkIcon = new ImageView(this);
        checkIcon.setImageResource(R.drawable.ic_check);
        checkIcon.setColorFilter(Ui.BLUE);
        labelRow.addView(checkIcon, Ui.lp(Ui.dp(this, 18), Ui.dp(this, 18)));
        option.addView(labelRow, lrp);
        TextView sub = Ui.text(this, "follow".equals(mode) ? "默认跟随" : dark ? "适合夜间" : "适合白天",
                12, Ui.MUTED, false);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.dp(this, 4);
        option.addView(sub, sp);

        option.setOnClickListener(v -> {
            prefs.setEditorThemeMode(mode);
            refreshThemeOptions();
        });
        if ("follow".equals(mode)) {
            followOption = option;
            followCheck = checkIcon;
        } else if (dark) {
            darkOption = option;
            darkCheck = checkIcon;
        } else {
            lightOption = option;
            lightCheck = checkIcon;
        }
        return option;
    }

    private View codeLine(int color, int widthDp, int indentDp) {
        View line = new View(this);
        line.setBackground(Ui.bg(color, 999, this));
        LinearLayout.LayoutParams p = Ui.lp(Ui.dp(this, widthDp), Ui.dp(this, 5));
        p.topMargin = Ui.dp(this, 8);
        p.setMarginStart(Ui.dp(this, indentDp));
        line.setLayoutParams(p);
        return line;
    }

    private void refreshThemeOptions() {
        String mode = prefs.editorThemeMode();
        styleThemeOption(followOption, "follow".equals(mode));
        styleThemeOption(lightOption, "light".equals(mode));
        styleThemeOption(darkOption, "dark".equals(mode));
        followCheck.setVisibility("follow".equals(mode) ? View.VISIBLE : View.INVISIBLE);
        lightCheck.setVisibility("light".equals(mode) ? View.VISIBLE : View.INVISIBLE);
        darkCheck.setVisibility("dark".equals(mode) ? View.VISIBLE : View.INVISIBLE);
    }

    private void styleThemeOption(LinearLayout option, boolean selected) {
        GradientDrawable bg = Ui.bgStroke(Ui.CARD, selected ? Ui.BLUE : Ui.BORDER, 12, this);
        if (selected) bg.setStroke(Ui.dp(this, 2), Ui.BLUE);
        option.setBackground(bg);
    }


    private String styleName() {
        for (String[] st : Ui.STYLES) if (st[0].equals(prefs.styleTheme())) return st[1];
        return prefs.styleTheme();
    }
    private String fontLabel(String key) {
        for (String[] f : Ui.FONTS) if (f[0].equals(key)) return f[1];
        return key;
    }
    private void showLanguageMenu(View anchor) {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        for (String[] l : I18n.LANGUAGES) {
            items.add(new Ui.MenuItem(R.drawable.ic_globe, l[1],
                    l[0].equals(prefs.language()) ? "当前" : null, () -> {
                prefs.setLanguage(l[0]);
                recreate();
            }));
        }
        Ui.showMenu(this, anchor, "语言与地区", items, false);
    }
    private void showFontMetricsMenu(View anchor, boolean weight) {
        // Each row adjusts only itself (audit P2-84): the weight
        // row no longer opens a mixed weight+line-height menu.
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        if (weight) {
            for (int w : new int[]{300, 400, 500, 600, 700}) {
                items.add(new Ui.MenuItem(R.drawable.ic_text, "字重 " + w,
                        w == prefs.fontWeight() ? "当前" : null,
                        () -> { prefs.setFontWeight(w); recreate(); }));
            }
        } else {
            for (float h : new float[]{1.15f, 1.35f, 1.55f, 1.8f}) {
                items.add(new Ui.MenuItem(R.drawable.ic_text, "行高 " + h,
                        Math.abs(h - prefs.lineHeight()) < 0.01f ? "当前" : null,
                        () -> { prefs.setLineHeight(h); recreate(); }));
            }
        }
        Ui.showMenu(this, anchor, weight ? "字重" : "行高", items, false);
    }
    private void importFont() {
        // vc373: pendingFontScope was in-memory only; process
        // death in the picker reset it to "both" and a
        // code-only font suddenly applied to the UI too.
        getSharedPreferences("yupy", MODE_PRIVATE).edit()
                .putString("pending_font_scope", pendingFontScope)
                .apply();
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, 4107);
    }
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != 4107 || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final String scope = getSharedPreferences("yupy",
                MODE_PRIVATE).getString("pending_font_scope",
                        pendingFontScope);
        getSharedPreferences("yupy", MODE_PRIVATE).edit()
                .remove("pending_font_scope").apply();
        exec.execute(() -> {
            java.io.File tmp = null;
            try {
                java.io.File dir = new java.io.File(getFilesDir(), "fonts");
                dir.mkdirs();
                tmp = new java.io.File(dir, "custom-font.tmp");
                long total = 0;
                byte[] head = new byte[4];
                int headLen = 0;
                try (java.io.InputStream in = getContentResolver().openInputStream(data.getData());
                     java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp)) {
                    if (in == null) throw new java.io.IOException("no stream");
                    byte[] buf = new byte[8192]; int n;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > 32L * 1024 * 1024) throw new java.io.IOException("font too large");
                        if (headLen < 4) {
                            int take = Math.min(4 - headLen, n);
                            System.arraycopy(buf, 0, head, headLen, take);
                            headLen += take;
                        }
                        fos.write(buf, 0, n);
                    }
                }
                // Validate BEFORE replacing the working font: magic
                // (TTF 00 01 00 00 / OTF OTTO / TTC ttcf / true), size,
                // and a real Typeface+measure probe. A bad pick used
                // to overwrite the good font first, then fail.
                String magic = new String(head, 0, Math.min(4, headLen),
                        java.nio.charset.StandardCharsets.US_ASCII);
                boolean magicOk = headLen == 4 && ((head[0] == 0 && head[1] == 1
                        && head[2] == 0 && head[3] == 0)
                        || "OTTO".equals(magic) || "ttcf".equals(magic)
                        || "true".equals(magic));
                if (!magicOk || total < 1024) throw new java.io.IOException("bad font");
                android.graphics.Typeface tf = android.graphics.Typeface.createFromFile(tmp);
                if (tf == null) throw new java.io.IOException("bad font");
                android.graphics.Paint paint = new android.graphics.Paint();
                paint.setTypeface(tf); paint.setTextSize(32f);
                // Audit P2-92: Chinese glyphs only gate fonts
                // that will render the UI; a code-only font
                // just needs Latin/digits.
                boolean needChinese = !"code".equals(scope);
                // minSdk 24: hasGlyph (API 23) always present.
                if (paint.measureText("PyNova 中文 123") <= 0
                        || (needChinese
                            ? (!paint.hasGlyph("中") || !paint.hasGlyph("文"))
                            : (!paint.hasGlyph("A") || !paint.hasGlyph("0")))) {
                    throw new java.io.IOException(needChinese
                            ? "font lacks Chinese glyphs" : "bad font");
                }
                java.io.File out = new java.io.File(dir, "custom-font.ttf");
                java.io.File bak = new java.io.File(dir, "custom-font.bak");
                if (out.exists()) {
                    if (bak.exists()) bak.delete();
                    out.renameTo(bak);
                }
                if (!tmp.renameTo(out)) {
                    if (bak.exists()) bak.renameTo(out);
                    throw new java.io.IOException("rename failed");
                }
                if (bak.exists()) bak.delete();
                prefs.setCustomFontPath(out.getAbsolutePath());
                if (!"code".equals(scope)) prefs.setUiFont("custom");
                if (!"ui".equals(scope)) prefs.setCodeFont("custom");
                String applied = "code".equals(scope) ? "代码字体"
                        : "ui".equals(scope) ? "界面字体" : "界面和代码字体";
                ui.post(() -> {
                    Ui.notice(this, "字体已导入并用于" + applied);
                    recreate();
                });
            } catch (Exception e) {
                if (tmp != null && tmp.exists()) tmp.delete();
                boolean lacksChinese = e.getMessage() != null
                        && e.getMessage().contains("Chinese");
                ui.post(() -> Ui.notice(this, lacksChinese
                        ? "字体缺少中文字形，未导入；可改选「仅代码字体」"
                        : "字体导入失败，现有字体未改"));
            }
        });
    }
    private org.json.JSONArray customArray() {
        try { return new org.json.JSONArray(prefs.customThemes()); }
        catch (Exception e) { return new org.json.JSONArray(); }
    }
    /** One theme's actions, shared by the card ⋮ button and
     *  the manage-all menu submenu (audit P1-22/P2-93): each
     *  theme is one row; 启用/编辑/分享/删除 live inside it
     *  instead of four flattened rows per theme. */
    private java.util.List<Ui.MenuItem> customThemeActions(
            org.json.JSONObject o, String name, boolean activeTheme) {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_check,
                activeTheme ? "正在使用" : "启用",
                activeTheme ? "当前" : null,
                () -> enableCustomTheme(o, name)));
        items.add(new Ui.MenuItem(R.drawable.ic_edit, "编辑",
                null, () -> designTheme(o)));
        items.add(new Ui.MenuItem(R.drawable.ic_share, "分享",
                "导出 JSON", () -> shareTheme(o)));
        items.add(new Ui.MenuItem(R.drawable.ic_close, "删除", true,
                () -> confirmDeleteCustomTheme(name, activeTheme)));
        return items;
    }
    private void showCustomThemeActions(View anchor,
            org.json.JSONObject o, String name, boolean activeTheme) {
        Ui.showMenu(this, anchor, name,
                customThemeActions(o, name, activeTheme), false);
    }
    private void confirmDeleteCustomTheme(String name,
                                          boolean activeTheme) {
        Ui.showDialog(this, "删除自定义主题？",
                "删除「" + name + "」后不可恢复。"
                        + (activeTheme
                                ? "它正在使用，删除后切回默认主题。"
                                : ""),
                "删除", true, () -> {
            org.json.JSONArray arr = customArray();
            org.json.JSONArray next = new org.json.JSONArray();
            for (int j = 0; j < arr.length(); j++) {
                org.json.JSONObject x = arr.optJSONObject(j);
                if (x != null && !name.equals(x.optString("name"))) {
                    next.put(x);
                }
            }
            prefs.setCustomThemes(next.toString());
            if (name.equals(prefs.activeCustomTheme())) {
                prefs.setActiveCustomTheme("");
            }
            Ui.recreateForTheme(this);
        });
    }
    private void showCustomThemeMenu(View anchor) {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_edit, "新建 / 设计主题", "主色背景文字强调语法色", () -> designTheme(null)));
        org.json.JSONArray arr = customArray();
        for (int i = 0; i < arr.length(); i++) {
            org.json.JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String name = o.optString("name");
            boolean activeTheme = name.equals(prefs.activeCustomTheme());
            items.add(Ui.MenuItem.sub(R.drawable.ic_sparkle,
                    activeTheme ? name + "（当前使用）" : name,
                    customThemeActions(o, name, activeTheme)));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_import, "导入主题 JSON", "粘贴分享的主题", () ->
                Ui.showInputDialog(this, "导入主题", "粘贴主题 JSON", "", "导入", value -> {
                    try {
                        if (value.length() > 65536) return "主题 JSON 太大";
                        org.json.JSONObject o = new org.json.JSONObject(value.trim());
                        return validCustomTheme(o) ? null : "主题 JSON 格式不对";
                    } catch (Exception e) {
                        return "主题 JSON 格式不对";
                    }
                }, value -> {
                    try {
                        if (value.length() > 65536) throw new Exception("too large");
                        org.json.JSONObject raw = new org.json.JSONObject(value.trim());
                        if (!validCustomTheme(raw)) throw new Exception("bad theme");
                        // vc373: store only whitelisted fields;
                        // unknown nested fields used to persist
                        // verbatim and could push a later
                        // style-pack backup past its size cap.
                        org.json.JSONObject o = new org.json.JSONObject();
                        o.put("name", raw.optString("name").trim()
                                .isEmpty() ? "导入主题"
                                : raw.optString("name").trim());
                        for (String k : new String[]{"bg", "card",
                                "text", "accent", "keyword",
                                "string", "number"}) {
                            if (raw.opt(k) instanceof String) {
                                o.put(k, raw.optString(k).trim());
                            }
                        }
                        org.json.JSONArray cur = customArray();
                        org.json.JSONArray next = new org.json.JSONArray();
                        for (int i = 0; i < cur.length(); i++) {
                            org.json.JSONObject x = cur.optJSONObject(i);
                            if (x != null && !o.optString("name").equals(x.optString("name"))) next.put(x);
                        }
                        next.put(o);
                        prefs.setCustomThemes(next.toString());
                        enableCustomTheme(o, o.optString("name"));
                    } catch (Exception e) { Ui.notice(this, "主题 JSON 格式不对"); }
                })));
        if (!prefs.activeCustomTheme().isEmpty()) {
            items.add(new Ui.MenuItem(R.drawable.ic_close, "停用自定义主题", null, () -> {
                prefs.setActiveCustomTheme("");
                Ui.recreateForTheme(this);
            }));
        }
        Ui.showMenu(this, anchor, "自定义主题", items, false);
    }
    private void shareTheme(org.json.JSONObject o) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, o.toString());
        startActivity(Intent.createChooser(send, "分享主题"));
    }
    private void designTheme(org.json.JSONObject existing) {
        // Work on a copy: cancelling must not mutate the stored
        // theme object, and remember the original name so a
        // rename replaces the old entry instead of copying it.
        org.json.JSONObject draft;
        try {
            draft = existing == null ? new org.json.JSONObject()
                    : new org.json.JSONObject(existing.toString());
        } catch (Exception e) { draft = new org.json.JSONObject(); }
        String originalName = existing == null ? ""
                : existing.optString("name");
        designThemeForm(draft, originalName);
    }

    /** Single-page theme form (audit P1-24): the old 8-step
     *  wizard lost all progress on cancel/back, silently
     *  defaulted empty values and only validated colours at
     *  the very end. Now every field is on one scrollable
     *  page with a live colour swatch, validation errors
     *  stay in place with the typed values intact, and a
     *  name collision returns to this same filled form. */
    private void designThemeForm(org.json.JSONObject draft,
                                 String originalName) {
        String[] keys = {"name", "bg", "card", "text", "accent",
                "keyword", "string", "number"};
        String[] labels = {"主题名称", "背景", "卡片", "文字",
                "强调/主色", "语法·关键字", "语法·字符串", "语法·数字"};
        String[] defaults = {"我的主题", "#F7F7F5", "#FFFFFF",
                "#191A18", "#A18B4E", "#8A7440", "#5F6F3E", "#A65A2E"};
        LinearLayout form = Ui.col(this);
        EditText[] inputs = new EditText[keys.length];
        TextView error = Ui.text(this, "", 12, Ui.RED, false);
        error.setVisibility(View.GONE);
        for (int i = 0; i < keys.length; i++) {
            final int idx = i;
            TextView label = Ui.text(this,
                    labels[i] + (i == 0 ? "" : "（#RRGGBB）"),
                    13, Ui.MUTED, true);
            LinearLayout.LayoutParams labelP = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            labelP.topMargin = Ui.dp(this, i == 0 ? 0 : 12);
            form.addView(label, labelP);
            LinearLayout row = Ui.row(this);
            LinearLayout.LayoutParams rowP = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rowP.topMargin = Ui.dp(this, 4);
            String cur = draft.optString(keys[i], defaults[i]);
            if (cur.isEmpty()) cur = defaults[i];
            EditText input = Ui.input(this, defaults[i], cur);
            if (i > 0) {
                input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType
                                .TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            }
            inputs[i] = input;
            row.addView(input, Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (i > 0) {
                View swatch = new View(this);
                swatch.setContentDescription(I18n.t(this, labels[i] + "颜色预览"));
                Runnable paint = () -> {
                    String v = input.getText().toString().trim();
                    int color = isHexColor(v)
                            ? parseHex(v, Ui.TRACK) : Ui.TRACK;
                    swatch.setBackground(Ui.bgStroke(color,
                            Ui.panelBorder(), 8, this));
                };
                paint.run();
                LinearLayout.LayoutParams swP = Ui.lp(
                        Ui.dp(this, 44), Ui.dp(this, 44));
                swP.setMarginStart(Ui.dp(this, 8));
                row.addView(swatch, swP);
                input.addTextChangedListener(
                        new android.text.TextWatcher() {
                    @Override public void beforeTextChanged(
                            CharSequence c, int s, int n, int a) {}
                    @Override public void onTextChanged(
                            CharSequence c, int s, int n, int a) {}
                    @Override public void afterTextChanged(
                            android.text.Editable e) {
                        paint.run();
                        error.setVisibility(View.GONE);
                    }
                });
            } else {
                input.addTextChangedListener(
                        new android.text.TextWatcher() {
                    @Override public void beforeTextChanged(
                            CharSequence c, int s, int n, int a) {}
                    @Override public void onTextChanged(
                            CharSequence c, int s, int n, int a) {}
                    @Override public void afterTextChanged(
                            android.text.Editable e) {
                        error.setVisibility(View.GONE);
                    }
                });
            }
            form.addView(row, rowP);
        }
        LinearLayout.LayoutParams errorP = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        errorP.topMargin = Ui.dp(this, 10);
        form.addView(error, errorP);
        Ui.showDialog(this,
                originalName.isEmpty() ? "设计主题" : "编辑主题",
                "一页填完；颜色格式不对会就地提示，已填内容不会丢。",
                form, new String[]{"取消", "保存主题"}, null,
                new Ui.GatedDialogButton[]{null, () -> {
            // Validate in place: no silent defaults, no lost
            // input (the dialog stays open on any error).
            for (int i = 0; i < keys.length; i++) {
                String v = inputs[i].getText().toString().trim();
                String problem = null;
                if (i == 0) {
                    if (v.isEmpty()) problem = "主题名称不能为空";
                    else if (v.length() > 64) {
                        problem = "主题名称最多 64 字";
                    }
                } else if (!isHexColor(v)) {
                    problem = "「" + labels[i]
                            + "」要填 #RRGGBB 格式的颜色";
                }
                if (problem != null) {
                    error.setText(problem);
                    error.setContentDescription(problem);
                    error.setVisibility(View.VISIBLE);
                    inputs[i].requestFocus();
                    return false;
                }
                try { draft.put(keys[i], v); }
                catch (Exception ignored) {}
            }
            String newName = draft.optString("name");
            // Collision: the new name belongs to a *different*
            // theme. Never silently overwrite it; returning to
            // edit reopens this form with every value kept.
            org.json.JSONArray arr = customArray();
            boolean collision = false;
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject x = arr.optJSONObject(i);
                if (x != null && newName.equals(x.optString("name"))
                        && !newName.equals(originalName)) {
                    collision = true;
                }
            }
            if (collision) {
                ui.post(() -> Ui.showDialog(this, "主题名已存在",
                        "已经有一套叫「" + newName + "」的主题。覆盖会替换掉那一套，"
                                + "返回编辑改个名字则两套都保留。",
                        null,
                        new String[]{"返回编辑", "覆盖"},
                        new boolean[]{false, true},
                        new Ui.DialogButton[]{
                                () -> designThemeForm(draft,
                                        originalName),
                                () -> saveDesignedTheme(draft,
                                        originalName)}));
            } else {
                // Post: let this dialog dismiss before the
                // save recreates the page for the new theme.
                ui.post(() -> saveDesignedTheme(draft, originalName));
            }
            return true;
        }});
    }

    /** Persist a designed theme. Editing removes the entry under
     *  its original name too, so renaming is a rename, not a copy
     *  that leaves the old theme behind (270). */
    private void saveDesignedTheme(org.json.JSONObject draft,
                                   String originalName) {
        try {
            org.json.JSONArray arr = customArray();
            org.json.JSONArray next = new org.json.JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject x = arr.optJSONObject(i);
                if (x == null) continue;
                String n = x.optString("name");
                if (n.equals(draft.optString("name"))) continue;
                if (!originalName.isEmpty() && n.equals(originalName)) continue;
                next.put(x);
            }
            next.put(draft);
            prefs.setCustomThemes(next.toString());
            prefs.setActiveCustomTheme(draft.optString("name"));
            syncThemeModeToCustom(draft);
            Ui.notice(this, "主题已保存并启用");
            Ui.recreateForTheme(this);
        } catch (Exception e) { Ui.notice(this, "主题保存失败"); }
    }

    private String shapeName() {
        for (String[] sh : Ui.SHAPES) if (sh[0].equals(prefs.shapeStyle())) return sh[1];
        return "custom".equals(prefs.shapeStyle()) ? "自定义" : prefs.shapeStyle();
    }
    private void applyShape(String id, int card, int win, int icon, int border, String buttons) {
        prefs.setShapeStyle(id);
        prefs.setShape(card, win, icon, border, buttons);
        Ui.recreateForTheme(this);
    }
    /** Single-page shape form (audit P1-25): the old 4-step
     *  wizard silently reset illegal numbers to defaults,
     *  lost progress on cancel and anchored its last menu to
     *  the whole settings list. Now all four values plus the
     *  button layout sit on one page with a live preview;
     *  out-of-range input is reported in place, never
     *  silently clamped or defaulted. */
    private void designShape() {
        String[] labels = {"卡片圆角", "窗口圆角", "控件圆角", "边框宽度"};
        int[] max = {32, 40, 24, 3};
        int[] defs = {prefs.cardRadius(), prefs.windowRadius(),
                prefs.iconCorner(), prefs.borderWidth()};
        boolean[] vertical = {"vertical".equals(prefs.buttonLayout())};
        LinearLayout form = Ui.col(this);
        LinearLayout previewBox = Ui.col(this);
        form.addView(previewBox, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        EditText[] inputs = new EditText[labels.length];
        TextView error = Ui.text(this, "", 12, Ui.RED, false);
        error.setVisibility(View.GONE);
        Runnable refreshPreview = () -> {
            int[] vals = new int[labels.length];
            for (int i = 0; i < labels.length; i++) {
                try {
                    vals[i] = Integer.parseInt(
                            inputs[i].getText().toString().trim());
                } catch (Exception e) {
                    return; // keep last good preview while typing
                }
                if (vals[i] < 0 || vals[i] > max[i]) return;
            }
            previewBox.removeAllViews();
            previewBox.addView(shapeMock(vals[0], vals[1], vals[2],
                    vals[3], vertical[0]));
        };
        for (int i = 0; i < labels.length; i++) {
            TextView label = Ui.text(this,
                    labels[i] + "（0-" + max[i] + "）",
                    13, Ui.MUTED, true);
            LinearLayout.LayoutParams labelP = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            labelP.topMargin = Ui.dp(this, 12);
            form.addView(label, labelP);
            EditText input = Ui.input(this, String.valueOf(defs[i]),
                    String.valueOf(defs[i]));
            input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            inputs[i] = input;
            LinearLayout.LayoutParams inputP = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            inputP.topMargin = Ui.dp(this, 4);
            form.addView(input, inputP);
            input.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(
                        CharSequence c, int s, int n, int a) {}
                @Override public void onTextChanged(
                        CharSequence c, int s, int n, int a) {}
                @Override public void afterTextChanged(
                        android.text.Editable e) {
                    error.setVisibility(View.GONE);
                    refreshPreview.run();
                }
            });
        }
        TextView layoutLabel = Ui.text(this, "窗口按钮布局",
                13, Ui.MUTED, true);
        LinearLayout.LayoutParams layoutP = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        layoutP.topMargin = Ui.dp(this, 12);
        form.addView(layoutLabel, layoutP);
        LinearLayout chipRow = Ui.row(this);
        LinearLayout.LayoutParams chipRowP = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        chipRowP.topMargin = Ui.dp(this, 4);
        TextView[] chips = new TextView[2];
        String[] chipLabels = {"按钮横排", "按钮纵排"};
        Runnable paintChips = () -> {
            for (int i = 0; i < chips.length; i++) {
                boolean selected = vertical[0] == (i == 1);
                chips[i].setBackground(selected
                        ? Ui.bg(Ui.BLUE, 8, this)
                        : Ui.bg(Ui.TRACK, 8, this));
                chips[i].setTextColor(selected
                        ? Ui.contrastText(Ui.BLUE) : Ui.TEXT);
                chips[i].setContentDescription(I18n.t(this, chipLabels[i]
                        + (selected ? "（当前）" : "")));
            }
        };
        for (int i = 0; i < chips.length; i++) {
            final boolean chipVertical = i == 1;
            TextView chip = Ui.text(this, chipLabels[i], 14,
                    Ui.TEXT, true);
            chip.setGravity(Gravity.CENTER);
            chip.setMinHeight(Ui.dp(this, 44));
            chip.setPadding(Ui.dp(this, 12), Ui.dp(this, 8),
                    Ui.dp(this, 12), Ui.dp(this, 8));
            Ui.addRipple(chip, 8);
            chip.setClickable(true);
            chip.setOnClickListener(v -> {
                vertical[0] = chipVertical;
                paintChips.run();
                refreshPreview.run();
            });
            chips[i] = chip;
            if (i > 0) chipRow.addView(Ui.spacer(this, 8, 1));
            chipRow.addView(chip, Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        paintChips.run();
        form.addView(chipRow, chipRowP);
        LinearLayout.LayoutParams errorP = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        errorP.topMargin = Ui.dp(this, 10);
        form.addView(error, errorP);
        refreshPreview.run();
        Ui.showDialog(this, "自定义形状",
                "改数字即时预览；填错会就地提示，不会悄悄改回默认。",
                form, new String[]{"取消", "应用形状"}, null,
                new Ui.GatedDialogButton[]{null, () -> {
            int[] vals = new int[labels.length];
            for (int i = 0; i < labels.length; i++) {
                String v = inputs[i].getText().toString().trim();
                try {
                    vals[i] = Integer.parseInt(v);
                } catch (Exception e) {
                    vals[i] = -1;
                }
                if (vals[i] < 0 || vals[i] > max[i]) {
                    String problem = "「" + labels[i] + "」要填 0-"
                            + max[i] + " 的整数";
                    error.setText(problem);
                    error.setContentDescription(problem);
                    error.setVisibility(View.VISIBLE);
                    inputs[i].requestFocus();
                    return false;
                }
            }
            // Post: dismiss first, then apply (recreates page).
            ui.post(() -> applyShape("custom", vals[0], vals[1],
                    vals[2], vals[3],
                    vertical[0] ? "vertical" : "horizontal"));
            return true;
        }});
    }
    private String stylePackJson() throws Exception {
        org.json.JSONObject o = new org.json.JSONObject();
        o.put("type", "pynova-style-pack"); o.put("version", 1);
        o.put("language", prefs.language()); o.put("style", prefs.styleTheme());
        o.put("themeMode", prefs.themeMode());
        o.put("customThemes", new org.json.JSONArray(prefs.customThemes()));
        o.put("activeCustomTheme", prefs.activeCustomTheme());
        o.put("shapeStyle", prefs.shapeStyle());
        o.put("cardRadius", prefs.cardRadius()); o.put("windowRadius", prefs.windowRadius());
        o.put("iconCorner", prefs.iconCorner());
        // No shadowLevel in new packs (audit P1-10); import
        // ignores the field in old packs instead of applying it.
        o.put("borderWidth", prefs.borderWidth()); o.put("buttonLayout", prefs.buttonLayout());
        o.put("uiFont", prefs.uiFont()); o.put("codeFont", prefs.codeFont());
        o.put("fontWeight", prefs.fontWeight()); o.put("lineHeight", prefs.lineHeight());
        // Round-trip completeness: these three used to be dropped
        // by export/import (editor theme, landscape version,
        // rotation lock silently reverted on the target device).
        o.put("editorTheme", prefs.editorThemeMode());
        o.put("landscapeVersion", prefs.landscapeVersion());
        o.put("lockRotation", prefs.lockRotation());
        // A custom font file cannot ride in a JSON pack; say so
        // explicitly instead of silently downgrading on import.
        if ("custom".equals(prefs.uiFont()) || "custom".equals(prefs.codeFont())) {
            o.put("customFontIncluded", false);
        }
        return o.toString(2);
    }
    private boolean validColor(String v) {
        if (v == null || v.isEmpty()) return true; // optional = default
        return isHexColor(v.trim());
    }

    /** "#[0-9a-fA-F]{6}" by hand (303 hot-path6): the theme
     *  editor's swatch repaint runs this per keystroke and
     *  String.matches recompiled the pattern each time. */
    private static boolean isHexColor(String v) {
        if (v.length() != 7 || v.charAt(0) != '#') return false;
        for (int i = 1; i < 7; i++) {
            char c = v.charAt(i);
            if (!((c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F'))) return false;
        }
        return true;
    }
    private boolean validCustomTheme(org.json.JSONObject t) {
        if (t == null) return false;
        if (!(t.opt("name") instanceof String)) return false;
        String name = t.optString("name", "").trim();
        if (name.isEmpty() || name.length() > 64) return false;
        for (String k : new String[]{"bg","card","text","accent","keyword","string","number"}) {
            Object v = t.opt(k);
            if (v != null && !(v instanceof String)) return false;
            if (!validColor(t.optString(k, ""))) return false;
        }
        return true;
    }
    private boolean oneOf(String v, String... allowed) {
        for (String a : allowed) if (a.equals(v)) return true;
        return false;
    }
    // Strict JSON type checks: optString/optInt silently coerce
    // wrong types ("14" -> 14, 1.5 -> 1, true -> default), which let
    // malformed packs half-apply. Present field = exact type required.
    private String strictString(org.json.JSONObject o, String k, String def) {
        if (!o.has(k)) return def;
        if (o.isNull(k)) return null; // present-but-null is malformed
        Object v = o.opt(k);
        return v instanceof String ? (String) v : null;
    }
    private Integer strictInt(org.json.JSONObject o, String k, int def) {
        if (!o.has(k)) return def;
        if (o.isNull(k)) return null;
        Object v = o.opt(k);
        if (!(v instanceof Number)) return null;
        double d = ((Number) v).doubleValue();
        if (d != Math.floor(d) || Double.isInfinite(d)
                || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) return null;
        return ((Number) v).intValue();
    }
    private Boolean strictBool(org.json.JSONObject o, String k, boolean def) {
        if (!o.has(k)) return def;
        if (o.isNull(k)) return null;
        Object v = o.opt(k);
        return v instanceof Boolean ? (Boolean) v : null;
    }
    private Double strictDouble(org.json.JSONObject o, String k, double def) {
        if (!o.has(k)) return def;
        if (o.isNull(k)) return null;
        Object v = o.opt(k);
        return v instanceof Number ? ((Number) v).doubleValue() : null;
    }
    private boolean applyStylePack(String text) {
        return applyStylePack(text, false, null);
    }
    /** dryRun validates everything and fills a human summary
     *  without writing prefs, so import/restore can preview the
     *  pack (language, style, fonts, themes, landscape) and let
     *  the user confirm instead of silently replacing settings. */
    private boolean applyStylePack(String text, boolean dryRun,
                                   StringBuilder summary) {
        try {
            if (text == null || text.length() > 262144) return false;
            org.json.JSONObject o = new org.json.JSONObject(text.trim());
            if (!"pynova-style-pack".equals(strictString(o, "type", ""))) return false;
            Integer ver = strictInt(o, "version", 0);
            if (ver == null || ver != 1) return false;
            // Validate EVERYTHING before writing anything: a bad
            // pack must change nothing (previously fields were
            // written sequentially, so a late bad value left a
            // half-applied pack behind).
            String language = strictString(o, "language", prefs.language());
            String style = strictString(o, "style", prefs.styleTheme());
            String themeMode = strictString(o, "themeMode", prefs.themeMode());
            String shape = strictString(o, "shapeStyle", prefs.shapeStyle());
            String buttons = strictString(o, "buttonLayout", prefs.buttonLayout());
            String uiFont = strictString(o, "uiFont", prefs.uiFont());
            String codeFont = strictString(o, "codeFont", prefs.codeFont());
            // Old packs lack these: keep current values (defaults
            // are the live prefs), new packs round-trip them.
            String editorTheme = strictString(o, "editorTheme",
                    prefs.editorThemeMode());
            Boolean landscape = strictBool(o, "landscapeVersion",
                    prefs.landscapeVersion());
            Boolean lockRot = strictBool(o, "lockRotation",
                    prefs.lockRotation());
            if (language == null || style == null || themeMode == null
                    || shape == null || buttons == null
                    || uiFont == null || codeFont == null
                    || editorTheme == null || landscape == null
                    || lockRot == null) return false;
            if (!oneOf(editorTheme, "follow", "light", "dark")) return false;
            // vc341: whitelist derived from I18n.LANGUAGES --
            // the hand-copied list missed zh-TW, so a pack
            // exported under 繁體中文 could never be imported.
            boolean langOk = false;
            for (String[] l : I18n.LANGUAGES) {
                if (l[0].equals(language)) langOk = true;
            }
            if (!langOk) return false;
            boolean styleOk = false;
            for (String[] st : Ui.STYLES) if (st[0].equals(style)) styleOk = true;
            if (!styleOk) return false;
            if (!oneOf(themeMode, "system","light","dark")) return false;
            boolean shapeOk = "custom".equals(shape);
            for (String[] sh : Ui.SHAPES) if (sh[0].equals(shape)) shapeOk = true;
            if (!shapeOk || !oneOf(buttons, "horizontal","vertical")) return false;
            boolean uiFontOk = false, codeFontOk = false;
            for (String[] f : Ui.FONTS) {
                if (f[0].equals(uiFont)) uiFontOk = true;
                if (f[0].equals(codeFont)) codeFontOk = true;
            }
            if (!uiFontOk || !codeFontOk) return false;
            if (prefs.customFontPath().isEmpty()) {
                if ("custom".equals(uiFont)) uiFont = "system";
                if ("custom".equals(codeFont)) codeFont = "monospace";
            }
            Integer card = strictInt(o, "cardRadius", prefs.cardRadius());
            Integer win = strictInt(o, "windowRadius", prefs.windowRadius());
            Integer icon = strictInt(o, "iconCorner", prefs.iconCorner());
            // Old packs may carry shadowLevel: ignored on purpose
            // (audit P1-10), whatever its type or value.
            Integer border = strictInt(o, "borderWidth", prefs.borderWidth());
            Integer weight = strictInt(o, "fontWeight", prefs.fontWeight());
            Double line = strictDouble(o, "lineHeight", prefs.lineHeight());
            if (card == null || win == null || icon == null
                    || border == null || weight == null || line == null) return false;
            if (card < 0 || card > 32 || win < 0 || win > 40 || icon < 0 || icon > 24
                    || border < 0 || border > 3
                    || weight < 100 || weight > 900 || line < 1.0 || line > 2.2
                    || Double.isNaN(line)) return false;
            if (o.has("customThemes") && !o.isNull("customThemes")
                    && !(o.opt("customThemes") instanceof org.json.JSONArray)) return false;
            org.json.JSONArray themes = o.optJSONArray("customThemes");
            String active = strictString(o, "activeCustomTheme",
                    themes == null ? prefs.activeCustomTheme() : "");
            if (active == null) return false;
            // vc365 batch5: theme names are stored trimmed;
            // an active name with stray spaces (exported from
            // a hand-edited pack) never matched and the whole
            // pack was refused on re-import.
            active = active.trim();
            if (themes != null) {
                if (themes.length() > 64) return false;
                java.util.Set<String> names = new java.util.HashSet<>();
                org.json.JSONArray clean = new org.json.JSONArray();
                for (int i = 0; i < themes.length(); i++) {
                    org.json.JSONObject t = themes.optJSONObject(i);
                    if (!validCustomTheme(t)) return false;
                    String nm = t.optString("name").trim();
                    if (!names.add(nm)) return false;
                    // Whitelist rebuild: unknown/nested fields in a
                    // pack must not be persisted into prefs verbatim.
                    org.json.JSONObject c = new org.json.JSONObject();
                    c.put("name", nm);
                    for (String k : new String[]{"bg","card","text","accent","keyword","string","number"}) {
                        // vc365 batch5: validColor trims before
                        // checking, so " #112233 " passed but was
                        // stored untrimmed and never parsed.
                        if (t.opt(k) instanceof String)
                            c.put(k, t.optString(k).trim());
                    }
                    clean.put(c);
                }
                themes = clean;
                if (!active.isEmpty() && !names.contains(active)) return false;
            } else if (!active.isEmpty()
                    && !active.equals(prefs.activeCustomTheme())) return false;
            if (dryRun) {
                if (summary != null) {
                    summary.append("语言：")
                            .append(labelOf(I18n.LANGUAGES, language))
                            .append("\n配色风格：")
                            .append(labelOf(Ui.STYLES, style))
                            .append("\n深浅模式：").append(
                                    "system".equals(themeMode) ? "跟随系统"
                                    : "dark".equals(themeMode) ? "深色" : "浅色")
                            .append("\n形状风格：")
                            .append(labelOf(Ui.SHAPES, shape))
                            .append("\n圆角：卡片 ").append(card)
                            .append(" · 窗口 ").append(win)
                            .append(" · 图标 ").append(icon)
                            .append("\n边框宽度：").append(border)
                            .append("\n按钮布局：")
                            .append("vertical".equals(buttons)
                                    ? "纵排" : "横排")
                            .append("\n字重：").append(weight)
                            .append(" · 行高：")
                            .append(String.format(
                                    java.util.Locale.ROOT,
                                    "%.2f", line))
                            .append("\n编辑器主题：")
                            .append("follow".equals(editorTheme)
                                    ? "跟随" : "light".equals(editorTheme)
                                    ? "浅色" : "深色")
                            .append("\n界面字体：")
                            .append(labelOf(Ui.FONTS, uiFont))
                            .append("\n代码字体：")
                            .append(labelOf(Ui.FONTS, codeFont))
                            .append("\n自定义主题：")
                            .append(themes == null ? "不改变"
                                    : themes.length() + " 套")
                            .append(active.isEmpty() ? ""
                                    : "（启用 " + active + "）")
                            .append("\n横屏 / 宽屏布局：")
                            .append(landscape ? "开" : "关")
                            .append("\n禁止自动旋转：")
                            .append(lockRot ? "开" : "关");
                    if (o.has("customFontIncluded")
                            && !o.optBoolean("customFontIncluded", true)) {
                        // vc373: with a custom font already on
                        // this device it stays in use; only a
                        // device without one falls back.
                        summary.append(prefs.customFontPath()
                                .isEmpty()
                                ? "\n注意：包内不含自定义字体文件，"
                                        + "字体将回退默认"
                                : "\n注意：包内不含自定义字体文件，"
                                        + "将继续使用本机已导入的字体");
                    }
                }
                return true;
            }
            // All valid: one atomic commit, all fields or none.
            return prefs.applyStylePackAtomic(language, style, themeMode,
                    themes == null ? null : themes.toString(), active,
                    shape, card, win, icon, border, buttons,
                    uiFont, codeFont, weight, line.floatValue(),
                    editorTheme, landscape, lockRot);
        } catch (Exception e) { return false; }
    }
    private static String labelOf(String[][] table, String id) {
        for (String[] row : table) if (row[0].equals(id)) return row[1];
        return id;
    }
    private void previewStylePack(String text) {
        StringBuilder summary = new StringBuilder();
        if (!applyStylePack(text, true, summary)) {
            Ui.notice(this, "风格包无效或版本太新，现有设置未改");
            return;
        }
        Ui.showDialog(this, "风格包预览",
                summary + "\n\n应用后将替换当前外观设置。",
                "应用", false, () -> {
                    if (applyStylePack(text)) Ui.recreateForTheme(this);
                    else Ui.notice(this, "风格包无效，现有设置未改");
                });
    }
    private java.util.List<Ui.MenuItem> stylePackActions() {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_share, "分享风格包", "系统分享 JSON", () -> {
            try {
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("text/plain");
                send.putExtra(Intent.EXTRA_TEXT, stylePackJson());
                startActivity(Intent.createChooser(send, "分享风格包"));
            } catch (Exception e) { Ui.notice(this, "导出失败"); }
        }));
        items.add(new Ui.MenuItem(R.drawable.ic_save, "备份到本机", "保存一份可恢复备份", () -> {
            try {
                java.io.File f = new java.io.File(getFilesDir(), "style-pack-backup.json");
                java.io.File tmp = new java.io.File(getFilesDir(), "style-pack-backup.json.tmp");
                try (java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp)) {
                    fos.write(stylePackJson().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    fos.getFD().sync();
                }
                if (!tmp.renameTo(f)) { tmp.delete(); throw new java.io.IOException("rename"); }
                Ui.notice(this, "已备份");
            } catch (Exception e) { Ui.notice(this, "备份失败"); }
        }));
        items.add(new Ui.MenuItem(R.drawable.ic_package, "恢复本机备份", null, () -> {
            try {
                java.io.File f = new java.io.File(getFilesDir(), "style-pack-backup.json");
                if (!f.isFile() || f.length() > 262144) throw new java.io.IOException("bad backup");
                String text;
                try (java.io.FileInputStream fis = new java.io.FileInputStream(f);
                     java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream()) {
                    byte[] buf = new byte[8192]; int n;
                    while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
                    text = new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                }
                previewStylePack(text);
            } catch (Exception e) { Ui.notice(this, "没有可用备份"); }
        }));
        items.add(new Ui.MenuItem(R.drawable.ic_import, "导入风格包", "粘贴 JSON，坏包不改现有设置", () ->
                Ui.showInputDialog(this, "导入风格包", "粘贴风格包 JSON", "", "预览",
                        value -> applyStylePack(value, true, new StringBuilder())
                                ? null : "风格包无效或版本太新，现有设置未改",
                        value -> previewStylePack(value))));
        return items;
    }


    private interface IndexSetter { void set(int idx); }

    private View chipRow(int iconRes, String label, String sub, String[] options,
                         int selected, IndexSetter setter) {
        LinearLayout col = Ui.col(this);
        col.setPadding(0, Ui.dp(this, Ui.isCompactHeight(this) ? 3 : 8), 0, Ui.dp(this, Ui.isCompactHeight(this) ? 3 : 8));
        LinearLayout row = Ui.row(this);
        row.addView(tile(iconRes), Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        row.addView(Ui.spacer(this, 10, 1));
        row.addView(rowTexts(label, sub), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        col.addView(row);
        LinearLayout chips = Ui.row(this);
        LinearLayout.LayoutParams cp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.topMargin = Ui.dp(this, 10);
        cp.setMarginStart(Ui.dp(this, Ui.isNarrow(this) ? 0 : 46));
        cp.setMarginEnd(Ui.dp(this, 4));
        // Landscape19: 46dp indent baked at build; a split
        // drag under 360dp starved the equal-weight chips.
        col.addOnLayoutChangeListener(
                (chipVL19, chipLL19, chipTL19, chipRL19,
                        chipBL19, chipOlL19, chipOtL19,
                        chipOrL19, chipObL19) -> {
                    int chipWantL19 = Ui.dp(this,
                            Ui.isNarrow(this) ? 0 : 46);
                    if (cp.getMarginStart() != chipWantL19) {
                        cp.setMarginStart(chipWantL19);
                        chips.setLayoutParams(cp);
                    }
                });
        TextView[] chipViews = new TextView[options.length];
        for (int i = 0; i < options.length; i++) {
            final int idx = i;
            TextView chip = Ui.chip(this, options[i], i == selected);
            chipViews[i] = chip;
            chip.setOnClickListener(v -> {
                setter.set(idx);
                for (int j = 0; j < chipViews.length; j++) {
                    boolean active = j == idx;
                    // Audit P2-96: match Ui.chip's initial style
                    // (TEXT + UI font/weight + selectionBg); the
                    // old BLUE + DEFAULT_BOLD made a tapped chip
                    // look different from an initially-selected one.
                    chipViews[j].setBackground(active ? Ui.selectionBg(this) : null);
                    chipViews[j].setTextColor(active ? Ui.TEXT : Ui.MUTED);
                    chipViews[j].setTypeface(Ui.typeface(this, false, active));
                }
            });
            if (i > 0) chips.addView(Ui.spacer(this, 8, 1));
            chips.addView(chip, Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        col.addView(chips, cp);
        return col;
    }

    private View valueRow(int iconRes, String label, String sub, String value,
                          View.OnClickListener click) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, Ui.isCompactHeight(this) ? 3 : 8), 0, Ui.dp(this, Ui.isCompactHeight(this) ? 3 : 8));
        row.addView(tile(iconRes), Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        row.addView(Ui.spacer(this, 10, 1));
        row.addView(rowTexts(label, sub), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (value != null && !value.isEmpty()) {
            TextView v = Ui.text(this, value, 13, Ui.MUTED, false);
            v.setMaxLines(2);
            v.setEllipsize(android.text.TextUtils.TruncateAt.END);
            // 277, audit P2-95: the 170dp cap truncated long model
            // names even on tablets with room to spare; widen the
            // cap on wide screens and let a long press show the
            // full value (row tap still opens the setting).
            boolean wide = getResources().getConfiguration().screenWidthDp >= 720;
            // Landscape15: >=1080dp the settings column is
            // 840/960dp wide but the value still capped at
            // the 720dp tier's 320dp and truncated beside
            // hundreds of dp of label space.
            final int valueCapL21 = Ui.dp(this,
                    Ui.columnCount(this) >= 3 ? 400
                            : wide ? 320 : 170);
            v.setMaxWidth(Math.min(valueCapL21,
                    (int) (Ui.windowWidthPx(this) * 0.38f)));
            // Landscape21: the cap was baked from window width
            // at build; a same-tier split drag (700->320dp)
            // kept a 170dp value squeezing the label. Follow
            // the row's real width instead.
            row.addOnLayoutChangeListener(
                    (valueRowL21, valueL21, valueT21, valueR21,
                            valueB21, valueOl21, valueOt21,
                            valueOr21, valueOb21) -> {
                        int rowWL21 = valueR21 - valueL21;
                        if (rowWL21 <= 0) return;
                        int wantL21 = Math.min(valueCapL21,
                                (int) (rowWL21 * 0.38f));
                        if (v.getMaxWidth() != wantL21) {
                            v.setMaxWidth(wantL21);
                        }
                    });
            v.setContentDescription(I18n.t(this, value + "，长按看全文"));
            // Landscape19: the long-press target was only as
            // tall as the (possibly one-line) value text.
            v.setMinHeight(Ui.dp(this, 44));
            v.setGravity(android.view.Gravity.CENTER_VERTICAL
                    | android.view.Gravity.END);
            v.setOnLongClickListener(x -> {
                Ui.showInfoDialog(this, label, value);
                return true;
            });
            // Long-clickable value ate the row tap (310).
            Ui.forwardTapToParent(v);
            row.addView(v);
        }
        if (click != null) {
            ImageView chev = new ImageView(this);
            chev.setImageResource(R.drawable.ic_chevron);
            chev.setColorFilter(Ui.FAINT);
            int cp = Ui.dp(this, 6);
            chev.setPadding(cp, cp, cp, cp);
            row.addView(chev, Ui.lp(Ui.dp(this, 26), Ui.dp(this, 26)));
            Ui.addRipple(row, 0);
            Ui.pressable(row);
        }
        row.setClickable(click != null);
        row.setMinimumHeight(Ui.dp(this, Ui.isCompactHeight(this) ? 44 : 48));
        row.setOnClickListener(click);
        return row;
    }

    // ---------- Rows ----------

    private interface IntSetter { void set(int v); }
    private interface BoolSetter { void set(boolean v); }

    private LinearLayout rowTexts(String label, String sub) {
        LinearLayout texts = Ui.col(this);
        TextView labelView = Ui.text(this, label, 14, Ui.TEXT, false);
        labelView.setMaxLines(2);
        labelView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        labelView.setContentDescription(I18n.t(this, label));
        // vc341 RTL: wrap-width label/sub inside the weighted
        // column left-aligned against the value at the row
        // end (Arabic appearance page: "Theme" overlapped
        // the theme name). Full column width + START gravity
        // mirrors correctly in RTL and is unchanged in LTR.
        labelView.setGravity(android.view.Gravity.START);
        texts.addView(labelView, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        final TextView[] subRefL19 = new TextView[1];
        if (sub != null && !sub.isEmpty()) {
            TextView s = Ui.text(this, sub, 12, Ui.MUTED, false);
            subRefL19[0] = s;
            // 277, audit P2-94: compact (phone landscape) used to
            // drop every subtitle, so rows lost their explanation
            // exactly where the wide layout had room sideways.
            // Keep one line there, two elsewhere.
            s.setMaxLines(Ui.isCompactHeight(this) ? 1 : 2);
            s.setEllipsize(android.text.TextUtils.TruncateAt.END);
            s.setContentDescription(I18n.t(this, sub));
            s.setGravity(android.view.Gravity.START);
            LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.topMargin = Ui.dp(this, 2);
            texts.addView(s, p);
        }
        // Landscape19: label/sub ellipsize in narrow panes
        // (value/switch ends keep their width) with the full
        // text only in descriptions. Long-press the text
        // block reads it in full when really truncated; tap
        // still reaches the row action.
        texts.setLongClickable(true);
        // Centre of the row is this texts block; without
        // forwarding its long-clickable touch ate every
        // centre tap and only the edges opened the row.
        Ui.forwardTapToParent(texts);
        texts.setOnLongClickListener(v -> {
            if (!Ui.isTruncated(labelView)
                    && (subRefL19[0] == null
                            || !Ui.isTruncated(subRefL19[0]))) {
                return false;
            }
            Ui.showInfoDialog(this, label,
                    sub == null || sub.isEmpty() ? label
                            : label + "\n" + sub);
            return true;
        });
        return texts;
    }

    /** Audit P2-97: pinch-set editor size and the 12.5 terminal
     *  default are fractional; show one decimal instead of a
     *  rounded integer that disagrees with the real value. */
    private static String fmtSize(float v) {
        return v == Math.round(v) ? String.valueOf(Math.round(v))
                : String.format(java.util.Locale.ROOT, "%.1f", v);
    }

    private View seekRow(int iconRes, String label, String sub, int min, int max,
                         int initial, IntSetter setter) {
        return seekRow(iconRes, label, sub, min, max, initial,
                String.valueOf(initial), setter);
    }

    private View seekRow(int iconRes, String label, String sub, int min, int max,
                         int initial, String initialText, IntSetter setter) {
        LinearLayout col = Ui.col(this);
        col.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 4));
        LinearLayout row = Ui.row(this);
        row.addView(tile(iconRes), Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        row.addView(Ui.spacer(this, 10, 1));
        row.addView(rowTexts(label, sub), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView value = Ui.text(this, initialText, 13, Ui.BLUE_DARK, true);
        value.setGravity(Gravity.CENTER);
        value.setMinWidth(Ui.dp(this, 40));
        value.setPadding(Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 4));
        value.setBackground(Ui.bg(Ui.BLUE_SOFT, Ui.R_SELECT, this));
        row.addView(value);
        col.addView(row);
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgress(Math.max(0, Math.min(max - min, initial - min)));
        Ui.styleSlider(bar);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            // Persist on release (298 hot-path): the setter
            // writes SharedPreferences, and apply() queues a
            // whole-file XML write plus fires every live
            // Prefs listener (theme-signature invalidation
            // included) -- a 60->160 line-length drag fired
            // ~100 of those. The label still tracks live;
            // non-touch changes (keyboard/accessibility,
            // which never start tracking) apply at once.
            private boolean tracking298;
            private int pending298 = initial;
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int v = min + progress;
                value.setText(String.valueOf(v));
                if (tracking298) pending298 = v;
                else setter.set(v);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {
                tracking298 = true;
                pending298 = min + seekBar.getProgress();
            }
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                tracking298 = false;
                setter.set(pending298);
            }
        });
        LinearLayout.LayoutParams bp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.setMarginStart(Ui.dp(this, Ui.isNarrow(this) ? 0 : 46));
        col.addView(bar, bp);
        // Landscape19: same baked indent as chipRow; a narrow
        // split pane lost 46dp of slider travel.
        col.addOnLayoutChangeListener(
                (seekVL19, seekLL19, seekTL19, seekRL19,
                        seekBL19, seekOlL19, seekOtL19,
                        seekOrL19, seekObL19) -> {
                    int seekWantL19 = Ui.dp(this,
                            Ui.isNarrow(this) ? 0 : 46);
                    if (bp.getMarginStart() != seekWantL19) {
                        bp.setMarginStart(seekWantL19);
                        bar.setLayoutParams(bp);
                    }
                });
        return col;
    }

    private View switchRow(int iconRes, String label, String sub, boolean initial,
                           BoolSetter setter) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, Ui.isCompactHeight(this) ? 3 : 8), 0, Ui.dp(this, Ui.isCompactHeight(this) ? 3 : 8));
        row.addView(tile(iconRes), Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        row.addView(Ui.spacer(this, 10, 1));
        row.addView(rowTexts(label, sub), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Switch sw = new Switch(this);
        Ui.styleSwitch(sw);
        sw.setChecked(initial);
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> setter.set(isChecked));
        row.addView(sw);
        Ui.addRipple(row, 0);
        row.setClickable(true);
        row.setOnClickListener(v -> sw.setChecked(!sw.isChecked()));
        return row;
    }

    @Override
    protected void onDestroy() {
        exec.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Keyboard show/hide and split-screen drags also land
        // here (configChanges includes keyboardHidden): only a
        // real orientation / wide-split flip rebuilds the page,
        // otherwise category and scroll were reset every time
        // the keyboard opened in landscape.
        int key = configKey(newConfig);
        if (key != lastConfigKey) {
            lastConfigKey = key;
            recreate();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Ui.recreateIfThemeStale(this)) return;
        Ui.applyTheme(this); // reassert status/nav bar after subpages
        // Default-model summary may have changed inside AI settings.
        // Rebuild to refresh it, but keep the scroll position
        // (274, audit P1-21: returning used to jump to the top).
        if ("ai".equals(currentCategory)) {
            final int sy = scroll == null ? 0 : scroll.getScrollY();
            showCategory("ai");
            if (scroll != null && sy > 0) {
                scroll.post(() -> scroll.scrollTo(0, sy));
            }
        }
    }
}
