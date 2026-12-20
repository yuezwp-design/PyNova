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
        return cfg.orientation * 2 + (Ui.isWide(this) ? 1 : 0);
    }

    private LinearLayout settingsList;
    private TextView settingsTitle;
    private TextView settingsSubtitle;
    private String currentCategory;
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
        if (!Ui.isCompactHeight(this)) titles.addView(settingsSubtitle, subP);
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
        titles.setMinimumHeight(Ui.dp(this, Ui.isCompactHeight(this) ? 40 : 44));
        titles.setGravity(android.view.Gravity.CENTER_VERTICAL);
        titles.setClickable(true);
        titles.setOnClickListener(v -> Ui.showInfoDialog(this, "完整标题",
                settingsTitle.getText() + "\n" + settingsSubtitle.getText()));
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
                item.setPadding(Ui.dp(this, 12), Ui.dp(this, compact ? 8 : 14),
                        Ui.dp(this, 12), Ui.dp(this, compact ? 8 : 14));
                item.setMinHeight(Ui.dp(this, compact ? 40 : 48));
                item.setBackground(Ui.ripple(this, Ui.R_CTRL));
                item.setClickable(true);
                item.setOnClickListener(v -> showCategory(cat[0]));
                navItems.put(cat[0], item);
                nav.addView(item);
            }
            ScrollView navScroll = new ScrollView(this);
            navScroll.setVerticalScrollBarEnabled(false);
            navScroll.addView(nav);
            LinearLayout body = Ui.row(this);
            body.addView(navScroll, Ui.lp(Math.min(Ui.dp(this, compact ? 176 : 240),
                    (int) (getResources().getDisplayMetrics().widthPixels
                            * (compact ? 0.26f : 0.34f))),
                    ViewGroup.LayoutParams.MATCH_PARENT));
            body.addView(Ui.divider(this), Ui.lp(Math.max(1, Ui.dp(this, 1)), ViewGroup.LayoutParams.MATCH_PARENT));
            scroll = new ScrollView(this);
            scroll.setFillViewport(true);
            scroll.setVerticalScrollBarEnabled(false);
            settingsList = Ui.col(this);
            int listPad = Ui.dp(this, compact ? 16 : 24);
            settingsList.setPadding(listPad, Ui.dp(this, compact ? 2 : 8),
                    listPad, Ui.dp(this, compact ? 12 : 24));
            scroll.addView(settingsList);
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
        scroll.addView(settingsList);
        root.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        Ui.safeBottom(root);

        String focus = getIntent().getStringExtra("focus");
        if ("ai".equals(focus)) showCategory("ai");
        else if ("terminal".equals(focus)) showCategory("terminal");
        else showHome();
    }

    @Override
    public void onBackPressed() {
        if (currentCategory != null && currentCategory.startsWith("style-")) {
            showCategory("appearance");
            return;
        }
        if (currentCategory != null && !Ui.isWide(this)) {
            showHome();
            return;
        }
        super.onBackPressed();
    }

    private void showHome() {
        currentCategory = null;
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
                settingsTitle.setText(I18n.t(this, "主题风格"));
                settingsSubtitle.setText(I18n.t(this, "点选即时应用"));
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
        themeGroup.addView(chipRow(R.drawable.ic_eye, "整体主题", "",
                new String[]{"跟随系统", "浅色", "深色"},
                "system".equals(prefs.themeMode()) ? 0
                        : "light".equals(prefs.themeMode()) ? 1 : 2,
                idx -> {
                    prefs.setThemeMode(idx == 0 ? "system" : idx == 1 ? "light" : "dark");
                    Ui.recreateForTheme(this);
                }));
        themeGroup.addView(insetDivider());
        themeGroup.addView(valueRow(R.drawable.ic_palette, "主题风格", "",
                prefs.activeCustomTheme().isEmpty() ? styleName()
                        : prefs.activeCustomTheme(),
                v -> showCategory("style-theme")));
        themeGroup.addView(insetDivider());
        themeGroup.addView(valueRow(R.drawable.ic_edit, "自定义主题", "",
                prefs.activeCustomTheme().isEmpty() ? "未启用"
                        : prefs.activeCustomTheme(),
                v -> showCategory("style-custom")));
        list.addView(themeGroup);
        list.addView(section("语言", false));
        LinearLayout langGroup = group();
        langGroup.addView(valueRow(R.drawable.ic_globe, "语言与地区", "",
                I18n.languageName(this), v -> showLanguageMenu(v)));
        list.addView(langGroup);
        list.addView(section("字体", false));
        LinearLayout fontGroup = group();
        fontGroup.addView(valueRow(R.drawable.ic_text, "界面字体", "",
                fontLabel(prefs.uiFont()), v -> showCategory("style-font")));
        fontGroup.addView(insetDivider());
        fontGroup.addView(valueRow(R.drawable.ic_code, "代码字体", "",
                fontLabel(prefs.codeFont()), v -> showCategory("style-font")));
        list.addView(fontGroup);
        list.addView(section("风格", false));
        LinearLayout styleGroup = group();
        styleGroup.addView(valueRow(R.drawable.ic_layout, "图标/卡片/窗口风格", "",
                shapeName(), v -> showCategory("style-shape")));
        styleGroup.addView(insetDivider());
        styleGroup.addView(valueRow(R.drawable.ic_share, "风格包", "",
                "管理", v -> showCategory("style-pack")));
        list.addView(styleGroup);
        list.addView(section("横屏", false));
        LinearLayout landGroup = group();
        landGroup.addView(switchRow(R.drawable.ic_layout_row, "横屏版本", "",
                prefs.landscapeVersion(), v -> { prefs.setLandscapeVersion(v); Ui.recreateForTheme(this); }));
        landGroup.addView(insetDivider());
        landGroup.addView(switchRow(R.drawable.ic_lock, "禁止自动旋转", "",
                prefs.lockRotation(), v -> { prefs.setLockRotation(v); Ui.recreateForTheme(this); }));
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
        LinearLayout card = Ui.col(this);
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 12),
                Ui.dp(this, 14), Ui.dp(this, 12));
        card.setBackground(selected
                ? Ui.bgStroke(Ui.CARD, Ui.BLUE_DARK, Ui.R_CARD, this)
                : Ui.cardBg(this));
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
        LinearLayout mock = Ui.col(this);
        mock.setBackground(Ui.bgStrokeWidth(c[0], Ui.panelBorder(), 10, 1.5f, this));
        mock.setMinimumHeight(Ui.dp(this, 132));
        mock.setPadding(Ui.dp(this, 10), Ui.dp(this, 8),
                Ui.dp(this, 10), Ui.dp(this, 10));
        TextView bar = Ui.text(this, darkMock ? "深色" : "浅色", 11, c[3], true);
        mock.addView(bar);
        LinearLayout inner = Ui.col(this);
        inner.setBackground(Ui.bg(c[1], 8, this));
        inner.setPadding(Ui.dp(this, 8), Ui.dp(this, 6),
                Ui.dp(this, 8), Ui.dp(this, 8));
        int kw = darkMock ? 0xFFC4B5FD : 0xFF6D28D9;
        int num = darkMock ? 0xFFFDBA74 : 0xFFC2410C;
        android.text.SpannableString codeSpan =
                new android.text.SpannableString("def hello():");
        codeSpan.setSpan(new android.text.style.ForegroundColorSpan(kw),
                0, 3, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        codeSpan.setSpan(new android.text.style.ForegroundColorSpan(c[3]),
                3, codeSpan.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView code = Ui.text(this, "", 11, c[3], true);
        code.setText(codeSpan);
        code.setTypeface(Ui.typeface(this, true, true));
        inner.addView(code);
        android.text.SpannableString code2Span =
                new android.text.SpannableString("    return 42");
        code2Span.setSpan(new android.text.style.ForegroundColorSpan(kw),
                4, 10, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        code2Span.setSpan(new android.text.style.ForegroundColorSpan(num),
                11, 13, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView code2 = Ui.text(this, "", 11, c[3], false);
        code2.setText(code2Span);
        code2.setTypeface(Ui.typeface(this, true, false));
        inner.addView(code2);
        LinearLayout.LayoutParams ip = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ip.topMargin = Ui.dp(this, 6);
        mock.addView(inner, ip);
        LinearLayout btnRow = Ui.row(this);
        TextView btn = Ui.text(this, "运行", 11,
                Ui.contrastText(c[2]), true);
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(Ui.bg(c[2], 6, this));
        btn.setPadding(Ui.dp(this, 12), Ui.dp(this, 4),
                Ui.dp(this, 12), Ui.dp(this, 4));
        btnRow.addView(btn);
        TextView chip = Ui.text(this, "已选中", 11, c[3], false);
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

    private void buildStyleThemePage(LinearLayout list) {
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

    private View shapeMock(int cardR, int winR, int iconR, int shadow,
                           int border, boolean vertical) {
        LinearLayout mock = Ui.col(this);
        mock.setBackground(Ui.bgStrokeWidth(Ui.BG, Ui.panelBorder(), winR, 1.5f, this));
        mock.setMinimumHeight(Ui.dp(this, 132));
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
                Ui.contrastText(Ui.BLUE_DARK), true);
        ok.setGravity(Gravity.CENTER);
        ok.setBackground(Ui.bg(Ui.BLUE_DARK, Math.min(iconR, 10), this));
        ok.setPadding(Ui.dp(this, 14), Ui.dp(this, 6),
                Ui.dp(this, 14), Ui.dp(this, 6));
        TextView cancel = Ui.text(this, "取消", 12, Ui.TEXT, false);
        cancel.setGravity(Gravity.CENTER);
        cancel.setBackground(Ui.bg(Ui.TRACK, Math.min(iconR, 10), this));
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
                {"classic", "经典", 14, 24, 12, 0, 1, "horizontal"},
                {"rounded", "大圆角", 24, 36, 20, 0, 1, "horizontal"},
                {"sharp", "锐利直角", 2, 4, 2, 0, 1, "horizontal"},
                {"soft", "柔和卡片", 20, 28, 16, 0, 0, "horizontal"},
                {"flat", "扁平无影", 12, 20, 10, 0, 0, "horizontal"},
                {"outline", "描边窗口", 16, 24, 12, 0, 3, "vertical"}};
        for (Object[] pr : presets) {
            boolean selected = pr[0].equals(prefs.shapeStyle());
            list.addView(presetCard((String) pr[1], selected,
                    shapeMock((int) pr[2], (int) pr[3], (int) pr[4],
                            (int) pr[5], (int) pr[6],
                            "vertical".equals(pr[7])),
                    () -> applyShape((String) pr[0], (int) pr[2],
                            (int) pr[3], (int) pr[4], (int) pr[5],
                            (int) pr[6], (String) pr[7])));
        }
        boolean customSel = "custom".equals(prefs.shapeStyle());
        list.addView(presetCard("自定义设计", customSel,
                shapeMock(prefs.cardRadius(), prefs.windowRadius(),
                        prefs.iconCorner(), prefs.shadowLevel(),
                        prefs.borderWidth(),
                        "vertical".equals(prefs.buttonLayout())),
                () -> designShape(0, new int[5])));
    }

    private void buildFontPage(LinearLayout list) {
        list.addView(section("界面字体", true));
        LinearLayout uiGroup = group();
        boolean first = true;
        for (String[] f : Ui.FONTS) {
            if ("custom".equals(f[0]) && prefs.customFontPath().isEmpty()) continue;
            if (!first) uiGroup.addView(insetDivider());
            first = false;
            uiGroup.addView(fontRow(f, false));
        }
        list.addView(uiGroup);
        list.addView(section("代码字体", false));
        LinearLayout codeGroup = group();
        first = true;
        for (String[] f : Ui.FONTS) {
            if ("custom".equals(f[0]) && prefs.customFontPath().isEmpty()) continue;
            if (!first) codeGroup.addView(insetDivider());
            first = false;
            codeGroup.addView(fontRow(f, true));
        }
        list.addView(codeGroup);
        list.addView(section("字重与行高", false));
        LinearLayout metrics = group();
        metrics.addView(valueRow(R.drawable.ic_text, "字重", "",
                String.valueOf(prefs.fontWeight()),
                v -> showFontMetricsMenu(v)));
        metrics.addView(insetDivider());
        metrics.addView(valueRow(R.drawable.ic_text, "行高", "",
                String.valueOf(prefs.lineHeight()),
                v -> showFontMetricsMenu(v)));
        metrics.addView(insetDivider());
        metrics.addView(valueRow(R.drawable.ic_import, "导入字体文件", "",
                prefs.customFontPath().isEmpty() ? "未导入" : "已导入",
                v -> importFont()));
        list.addView(metrics);
    }

    private View fontRow(String[] f, boolean code) {
        boolean selected = f[0].equals(code ? prefs.codeFont() : prefs.uiFont());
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
            list.addView(presetCard(name, selected,
                    themeMock(c, Ui.luminance(c[0]) < 0.18), () -> {
                        prefs.setActiveCustomTheme(name);
                        Ui.recreateForTheme(this);
                    }));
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
        actions.addView(valueRow(R.drawable.ic_import, "导入 / 编辑 / 分享 / 删除", "",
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

    private int parseHex(String hex, int fallback) {
        try {
            return android.graphics.Color.parseColor(hex) | 0xFF000000;
        } catch (Exception e) {
            return fallback;
        }
    }

    private void buildPackPage(LinearLayout list) {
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
                        prefs.iconCorner(), prefs.shadowLevel(),
                        prefs.borderWidth(),
                        "vertical".equals(prefs.buttonLayout())),
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        shapeRow.addView(Ui.spacer(this, 8, 1));
        LinearLayout info = Ui.col(this);
        info.setBackground(Ui.panelBg(10, this));
        info.setPadding(Ui.dp(this, 12), Ui.dp(this, 10),
                Ui.dp(this, 12), Ui.dp(this, 10));
        info.setMinimumHeight(Ui.dp(this, 132));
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
                12, 22, Math.round(prefs.fontSize()), v -> prefs.setFontSize(v)));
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
        analysisGroup.addView(seekRow(R.drawable.ic_text, "最大行长", "代码分析参数，超过提示",
                60, 160, prefs.maxLineLength(), v -> prefs.setMaxLineLength(v)));
        // Disabled issue messages (from the editor detail dialog):
        // each row restores that category.
        java.util.List<String> disabled =
                new java.util.ArrayList<>(prefs.disabledIssueCodes());
        java.util.Collections.sort(disabled);
        if (disabled.isEmpty()) {
            analysisGroup.addView(insetDivider());
            analysisGroup.addView(valueRow(R.drawable.ic_info, "已禁用的消息",
                    "在编辑器点错误/警告详情可禁用某类消息", "无", null));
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
                11, 20, Math.round(prefs.termFontSize()), v -> prefs.setTermFontSize(v)));
        sysGroup.addView(insetDivider());
        sysGroup.addView(valueRow(R.drawable.ic_package, "Pip 装包源",
                "默认清华 · 终端 pip 同步使用", pipSourceName(),
                v -> showPipSourceMenu(v)));
        sysGroup.addView(insetDivider());
        sysGroup.addView(valueRow(R.drawable.ic_code, "解释器名称", "解释器页显示的名字",
                prefs.interpreterName(), v -> Ui.showInputDialog(this, "解释器名称",
                        "如 PyNova Python " + BuildConfig.PY_VERSION, prefs.interpreterName(), "保存", value -> {
                            if (!value.trim().isEmpty()) {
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
                            if (!new java.io.File(path).exists()) {
                                Ui.notice(this, "这个路径不存在，没有保存");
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
        } catch (Exception ignored) {}
        LinearLayout aiGroup = group();
        aiGroup.addView(valueRow(R.drawable.ic_sparkle, "AI 设置",
                "供应商、模型、助手与 MCP 服务器", "",
                v -> startActivity(new Intent(this, AiSettingsActivity.class))));
        aiGroup.addView(insetDivider());
        aiGroup.addView(valueRow(R.drawable.ic_model, "当前默认模型",
                "聊天与代码辅助默认使用", summary,
                v -> startActivity(new Intent(this, AiSettingsActivity.class)
                        .putExtra("focus", "picker"))));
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
        aboutGroup.addView(valueRow(R.drawable.ic_info, "关于 PyNova", "版本 " + BuildConfig.VERSION_NAME + " · Python " + BuildConfig.PY_VERSION,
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

    private String fontName(String key) {
        if ("serif".equals(key)) return "衬线";
        if ("sans".equals(key)) return "无衬线";
        return "等宽";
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
    private void showStyleMenu(View anchor) {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        for (String[] st : Ui.STYLES) {
            items.add(new Ui.MenuItem(R.drawable.ic_palette, st[1],
                    st[0].equals(prefs.styleTheme()) && prefs.activeCustomTheme().isEmpty() ? "当前" : null, () -> {
                prefs.setStyleTheme(st[0]);
                prefs.setActiveCustomTheme("");
                Ui.recreateForTheme(this);
            }));
        }
        Ui.showMenu(this, anchor, "主题风格", items, false);
    }
    private void showUiFontMenu(View anchor, boolean code) {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        for (String[] f : Ui.FONTS) {
            if ("custom".equals(f[0]) && prefs.customFontPath().isEmpty()) continue;
            items.add(new Ui.MenuItem(R.drawable.ic_text, f[1] + "  Aa 中文 123",
                    f[0].equals(code ? prefs.codeFont() : prefs.uiFont()) ? "当前" : null, () -> {
                if (code) prefs.setCodeFont(f[0]); else prefs.setUiFont(f[0]);
                recreate();
            }));
        }
        Ui.showMenu(this, anchor, code ? "代码字体" : "界面字体", items, false);
    }
    private void showFontMetricsMenu(View anchor) {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        for (int w : new int[]{300, 400, 500, 600, 700}) {
            items.add(new Ui.MenuItem(R.drawable.ic_text, "字重 " + w,
                    w == prefs.fontWeight() ? "当前" : null, () -> { prefs.setFontWeight(w); recreate(); }));
        }
        for (float h : new float[]{1.15f, 1.35f, 1.55f, 1.8f}) {
            items.add(new Ui.MenuItem(R.drawable.ic_text, "行高 " + h,
                    Math.abs(h - prefs.lineHeight()) < 0.01f ? "当前" : null,
                    () -> { prefs.setLineHeight(h); recreate(); }));
        }
        Ui.showMenu(this, anchor, "字重与行高", items, false);
    }
    private void importFont() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, 4107);
    }
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != 4107 || resultCode != RESULT_OK || data == null || data.getData() == null) return;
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
                if (paint.measureText("PyNova 中文 123") <= 0
                        || (android.os.Build.VERSION.SDK_INT >= 23
                            && (!paint.hasGlyph("中") || !paint.hasGlyph("文")))) {
                    throw new java.io.IOException("font lacks Chinese glyphs");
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
                prefs.setUiFont("custom");
                prefs.setCodeFont("custom");
                ui.post(() -> { Ui.notice(this, "字体已导入并启用"); recreate(); });
            } catch (Exception e) {
                if (tmp != null && tmp.exists()) tmp.delete();
                ui.post(() -> Ui.notice(this, "字体导入失败，现有字体未改"));
            }
        });
    }
    private org.json.JSONArray customArray() {
        try { return new org.json.JSONArray(prefs.customThemes()); }
        catch (Exception e) { return new org.json.JSONArray(); }
    }
    private void showCustomThemeMenu(View anchor) {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_edit, "新建 / 设计主题", "主色背景文字强调语法色", () -> designTheme(null)));
        org.json.JSONArray arr = customArray();
        for (int i = 0; i < arr.length(); i++) {
            org.json.JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String name = o.optString("name");
            items.add(new Ui.MenuItem(R.drawable.ic_sparkle, name,
                    name.equals(prefs.activeCustomTheme()) ? "当前使用" : "点按启用，长按菜单编辑", () -> {
                prefs.setActiveCustomTheme(name);
                Ui.recreateForTheme(this);
            }));
            items.add(new Ui.MenuItem(R.drawable.ic_edit, "编辑 " + name, null, () -> designTheme(o)));
            items.add(new Ui.MenuItem(R.drawable.ic_share, "分享 " + name, "导出 JSON", () -> shareTheme(o)));
            items.add(new Ui.MenuItem(R.drawable.ic_close, "删除 " + name, null, () -> {
                org.json.JSONArray next = new org.json.JSONArray();
                for (int j = 0; j < arr.length(); j++) {
                    org.json.JSONObject x = arr.optJSONObject(j);
                    if (x != null && !name.equals(x.optString("name"))) next.put(x);
                }
                prefs.setCustomThemes(next.toString());
                if (name.equals(prefs.activeCustomTheme())) prefs.setActiveCustomTheme("");
                Ui.recreateForTheme(this);
            }));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_import, "导入主题 JSON", "粘贴分享的主题", () ->
                Ui.showInputDialog(this, "导入主题", "粘贴主题 JSON", "", "导入", value -> {
                    try {
                        if (value.length() > 65536) throw new Exception("too large");
                        org.json.JSONObject o = new org.json.JSONObject(value.trim());
                        if (!validCustomTheme(o)) throw new Exception("bad theme");
                        if (o.optString("name").isEmpty()) o.put("name", "导入主题");
                        org.json.JSONArray cur = customArray();
                        org.json.JSONArray next = new org.json.JSONArray();
                        for (int i = 0; i < cur.length(); i++) {
                            org.json.JSONObject x = cur.optJSONObject(i);
                            if (x != null && !o.optString("name").equals(x.optString("name"))) next.put(x);
                        }
                        next.put(o);
                        prefs.setCustomThemes(next.toString());
                        prefs.setActiveCustomTheme(o.optString("name"));
                        Ui.recreateForTheme(this);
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
        String[] keys = {"name", "bg", "card", "text", "accent", "keyword", "string", "number"};
        String[] labels = {"主题名称", "背景 #RRGGBB", "卡片 #RRGGBB", "文字 #RRGGBB",
                "强调/主色 #RRGGBB", "语法·关键字", "语法·字符串", "语法·数字"};
        String[] defaults = {"我的主题", "#F7F7F5", "#FFFFFF", "#191A18", "#A18B4E", "#8A7440", "#5F6F3E", "#A65A2E"};
        org.json.JSONObject draft = existing == null ? new org.json.JSONObject() : existing;
        designStep(draft, keys, labels, defaults, 0);
    }
    private void designStep(org.json.JSONObject draft, String[] keys, String[] labels,
                            String[] defaults, int idx) {
        if (idx >= keys.length) {
            if (!validCustomTheme(draft)) { Ui.notice(this, "主题颜色格式不对，未保存"); return; }
            try {
                org.json.JSONArray arr = customArray();
                org.json.JSONArray next = new org.json.JSONArray();
                for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONObject x = arr.optJSONObject(i);
                    if (x != null && !draft.optString("name").equals(x.optString("name"))) next.put(x);
                }
                next.put(draft);
                prefs.setCustomThemes(next.toString());
                prefs.setActiveCustomTheme(draft.optString("name"));
                Ui.notice(this, "主题已保存并启用");
                Ui.recreateForTheme(this);
            } catch (Exception e) { Ui.notice(this, "主题保存失败"); }
            return;
        }
        String cur = draft.optString(keys[idx], defaults[idx]);
        Ui.showInputDialog(this, labels[idx] + "（" + (idx + 1) + "/" + keys.length + "）",
                defaults[idx], cur, idx == keys.length - 1 ? "保存主题" : "下一步", value -> {
            try { draft.put(keys[idx], value.trim().isEmpty() ? defaults[idx] : value.trim()); }
            catch (Exception ignored) {}
            designStep(draft, keys, labels, defaults, idx + 1);
        });
    }


    private String shapeName() {
        for (String[] sh : Ui.SHAPES) if (sh[0].equals(prefs.shapeStyle())) return sh[1];
        return "custom".equals(prefs.shapeStyle()) ? "自定义" : prefs.shapeStyle();
    }
    private void applyShape(String id, int card, int win, int icon, int shadow, int border, String buttons) {
        prefs.setShapeStyle(id);
        prefs.setShape(card, win, icon, 0, border, buttons); // shadows removed app-wide
        Ui.recreateForTheme(this);
    }
    private void showShapeMenu(View anchor) {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_square, "经典", ("classic".equals(prefs.shapeStyle()) ? "当前 · " : "") + "卡片14 窗口24", () -> applyShape("classic", 14, 24, 12, 2, 1, "horizontal")));
        items.add(new Ui.MenuItem(R.drawable.ic_square, "大圆角", ("rounded".equals(prefs.shapeStyle()) ? "当前 · " : "") + "卡片24 窗口36", () -> applyShape("rounded", 24, 36, 20, 3, 1, "horizontal")));
        items.add(new Ui.MenuItem(R.drawable.ic_square, "锐利直角", ("sharp".equals(prefs.shapeStyle()) ? "当前 · " : "") + "卡片2 窗口4", () -> applyShape("sharp", 2, 4, 2, 1, 1, "horizontal")));
        items.add(new Ui.MenuItem(R.drawable.ic_square, "柔和卡片", ("soft".equals(prefs.shapeStyle()) ? "当前 · " : "") + "卡片20", () -> applyShape("soft", 20, 28, 16, 4, 0, "horizontal")));
        items.add(new Ui.MenuItem(R.drawable.ic_square, "扁平无影", ("flat".equals(prefs.shapeStyle()) ? "当前 · " : "") + "无阴影无边框", () -> applyShape("flat", 12, 20, 10, 0, 0, "horizontal")));
        items.add(new Ui.MenuItem(R.drawable.ic_square, "描边窗口", ("outline".equals(prefs.shapeStyle()) ? "当前 · " : "") + "粗边框 纵向按钮", () -> applyShape("outline", 16, 24, 12, 1, 3, "vertical")));
        items.add(new Ui.MenuItem(R.drawable.ic_edit, "自定义设计", ("custom".equals(prefs.shapeStyle()) ? "当前 · " : "") + "圆角/边框/按钮逐步设置", () -> designShape(0, new int[5])));
        Ui.showMenu(this, anchor, "图标/卡片/窗口风格", items, false);
    }
    private void designShape(int idx, int[] vals) {
        String[] labels = {"卡片圆角 0-32", "窗口圆角 0-40", "控件圆角 0-24", "边框宽度 0-3"};
        int[] defs = {prefs.cardRadius(), prefs.windowRadius(), prefs.iconCorner(), prefs.borderWidth()};
        if (idx >= labels.length) {
            java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
            items.add(new Ui.MenuItem(R.drawable.ic_layout_row, "按钮横排", null,
                    () -> applyShape("custom", vals[0], vals[1], vals[2], 0, vals[3], "horizontal")));
            items.add(new Ui.MenuItem(R.drawable.ic_layout_col, "按钮纵排", null,
                    () -> applyShape("custom", vals[0], vals[1], vals[2], 0, vals[3], "vertical")));
            Ui.showMenu(this, settingsList, "窗口按钮布局", items, false);
            return;
        }
        Ui.showInputDialog(this, labels[idx], String.valueOf(defs[idx]),
                String.valueOf(defs[idx]), "下一步", value -> {
            int v;
            try { v = Integer.parseInt(value.trim()); } catch (Exception e) { v = defs[idx]; }
            int[] max = {32, 40, 24, 3};
            vals[idx] = Math.max(0, Math.min(max[idx], v));
            designShape(idx + 1, vals);
        });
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
        o.put("iconCorner", prefs.iconCorner()); o.put("shadowLevel", prefs.shadowLevel());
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
        return v.trim().matches("#[0-9a-fA-F]{6}");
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
            if (!oneOf(language, "system","zh","en","ja","ko","es","fr","de","ru","ar","pt","hi","id","vi","th","tr","it","nl","pl","uk","fa","ur")) return false;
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
            Integer shadow = strictInt(o, "shadowLevel", prefs.shadowLevel());
            Integer border = strictInt(o, "borderWidth", prefs.borderWidth());
            Integer weight = strictInt(o, "fontWeight", prefs.fontWeight());
            Double line = strictDouble(o, "lineHeight", prefs.lineHeight());
            if (card == null || win == null || icon == null || shadow == null
                    || border == null || weight == null || line == null) return false;
            if (card < 0 || card > 32 || win < 0 || win > 40 || icon < 0 || icon > 24
                    || shadow < 0 || shadow > 6 || border < 0 || border > 3
                    || weight < 100 || weight > 900 || line < 1.0 || line > 2.2
                    || Double.isNaN(line)) return false;
            if (o.has("customThemes") && !o.isNull("customThemes")
                    && !(o.opt("customThemes") instanceof org.json.JSONArray)) return false;
            org.json.JSONArray themes = o.optJSONArray("customThemes");
            String active = strictString(o, "activeCustomTheme",
                    themes == null ? prefs.activeCustomTheme() : "");
            if (active == null) return false;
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
                        if (t.opt(k) instanceof String) c.put(k, t.optString(k));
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
                            .append("\n界面字体：")
                            .append(labelOf(Ui.FONTS, uiFont))
                            .append("\n代码字体：")
                            .append(labelOf(Ui.FONTS, codeFont))
                            .append("\n自定义主题：")
                            .append(themes == null ? "不改变"
                                    : themes.length() + " 套")
                            .append(active.isEmpty() ? ""
                                    : "（启用 " + active + "）")
                            .append("\n横屏版本：")
                            .append(landscape ? "开" : "关")
                            .append("\n禁止自动旋转：")
                            .append(lockRot ? "开" : "关");
                    if (o.has("customFontIncluded")
                            && !o.optBoolean("customFontIncluded", true)) {
                        summary.append("\n注意：包内不含自定义字体文件，"
                                + "字体将回退默认");
                    }
                }
                return true;
            }
            // All valid: one atomic commit, all fields or none.
            return prefs.applyStylePackAtomic(language, style, themeMode,
                    themes == null ? null : themes.toString(), active,
                    shape, card, win, icon, shadow, border, buttons,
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
                Ui.showInputDialog(this, "导入风格包", "粘贴风格包 JSON", "", "预览", value ->
                        previewStylePack(value))));
        return items;
    }
    private void showStylePackMenu(View anchor) {
        Ui.showMenu(this, anchor, "风格包", stylePackActions(), false);
    }

    private void showFontMenu(View anchor) {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        String[][] fonts = {{"monospace", "等宽（推荐写代码）"}, {"sans", "无衬线"}, {"serif", "衬线"}};
        for (String[] f : fonts) {
            items.add(new Ui.MenuItem(R.drawable.ic_edit, f[1],
                    f[0].equals(prefs.fontFamily()) ? "当前" : null, () -> {
                prefs.setFontFamily(f[0]);
                recreate();
            }));
        }
        Ui.showMenu(this, anchor, "编辑器字体", items, false);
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
        cp.setMarginStart(Ui.dp(this, 46));
        cp.setMarginEnd(Ui.dp(this, 4));
        TextView[] chipViews = new TextView[options.length];
        for (int i = 0; i < options.length; i++) {
            final int idx = i;
            TextView chip = Ui.chip(this, options[i], i == selected);
            chipViews[i] = chip;
            chip.setOnClickListener(v -> {
                setter.set(idx);
                for (int j = 0; j < chipViews.length; j++) {
                    boolean active = j == idx;
                    chipViews[j].setBackground(active ? Ui.tabUnderline(this) : null);
                    chipViews[j].setTextColor(active ? Ui.BLUE : Ui.MUTED);
                    chipViews[j].setTypeface(active
                            ? android.graphics.Typeface.DEFAULT_BOLD
                            : android.graphics.Typeface.DEFAULT);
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
            v.setMaxWidth(Math.min(Ui.dp(this, 170),
                    (int) (getResources().getDisplayMetrics().widthPixels * 0.38f)));
            v.setContentDescription(value);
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
        row.setMinimumHeight(Ui.dp(this, Ui.isCompactHeight(this) ? 42 : 48));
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
        labelView.setContentDescription(label);
        texts.addView(labelView);
        if (sub != null && !sub.isEmpty() && !Ui.isCompactHeight(this)) {
            TextView s = Ui.text(this, sub, 12, Ui.MUTED, false);
            s.setMaxLines(2);
            s.setEllipsize(android.text.TextUtils.TruncateAt.END);
            s.setContentDescription(sub);
            LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.topMargin = Ui.dp(this, 2);
            texts.addView(s, p);
        }
        return texts;
    }

    private View seekRow(int iconRes, String label, String sub, int min, int max,
                         int initial, IntSetter setter) {
        LinearLayout col = Ui.col(this);
        col.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 4));
        LinearLayout row = Ui.row(this);
        row.addView(tile(iconRes), Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        row.addView(Ui.spacer(this, 10, 1));
        row.addView(rowTexts(label, sub), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView value = Ui.text(this, String.valueOf(initial), 13, Ui.BLUE_DARK, true);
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
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int v = min + progress;
                value.setText(String.valueOf(v));
                setter.set(v);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        LinearLayout.LayoutParams bp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.setMarginStart(Ui.dp(this, 46));
        col.addView(bar, bp);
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
        if ("ai".equals(currentCategory)) showCategory("ai");
    }
}
