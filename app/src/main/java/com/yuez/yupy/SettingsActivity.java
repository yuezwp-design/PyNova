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
    private final ExecutorService exec = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        prefs = new Prefs(this);
        buildUi();
        if (savedInstanceState != null) {
            String cat = savedInstanceState.getString("category");
            if (cat != null) showCategory(cat);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("category", currentCategory);
    }

    private LinearLayout settingsList;
    private TextView settingsTitle;
    private TextView settingsSubtitle;
    private String currentCategory;

    private void buildUi() {
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        LinearLayout bar = Ui.row(this);
        // BG, not CARD: status bar is BG, CARD drew a seam under it.
        bar.setBackgroundColor(Ui.BG);
        bar.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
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
        titles.setClickable(true);
        titles.setOnClickListener(v -> Ui.showInfoDialog(this, "完整标题",
                settingsTitle.getText() + "\n" + settingsSubtitle.getText()));
        bar.addView(titles, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(bar, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));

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
        if (currentCategory != null) {
            showHome();
            return;
        }
        super.onBackPressed();
    }

    private void showHome() {
        currentCategory = null;
        settingsTitle.setText("设置");
        settingsSubtitle.setText("外观、编辑器、终端与 AI");
        settingsList.removeAllViews();
        settingsList.addView(Ui.listRow(this, R.drawable.ic_gear, "外观",
                "整体主题、编辑器主题与字体", () -> showCategory("appearance"), null));
        settingsList.addView(Ui.listRow(this, R.drawable.ic_edit, "编辑器",
                "字号、Tab 宽度、行号与补全", () -> showCategory("editor"), null));
        settingsList.addView(Ui.listRow(this, R.drawable.ic_terminal, "终端",
                "终端字号、Shell、Pip 源与权限", () -> showCategory("terminal"), null));
        settingsList.addView(Ui.listRow(this, R.drawable.ic_bulb, "代码分析",
                "打字即检测：波浪线、问题列表与快速修复", () -> showCategory("analysis"), null));
        settingsList.addView(Ui.listRow(this, R.drawable.ic_sparkle, "AI 助手",
                "供应商、模型、助手与 MCP，全部本地配置", () -> showCategory("ai"), null));
        settingsList.addView(Ui.listRow(this, R.drawable.ic_info, "关于与法律信息",
                "版本更新、关于与隐私政策", () -> showCategory("about"), null));
        scroll.scrollTo(0, 0);
        Ui.enterChildren(settingsList, 8);
    }

    private void showCategory(String key) {
        currentCategory = key;
        settingsList.removeAllViews();
        switch (key) {
            case "appearance":
                settingsTitle.setText("外观");
                settingsSubtitle.setText("整体主题与编辑器主题");
                buildAppearance(settingsList);
                break;
            case "editor":
                settingsTitle.setText("编辑器");
                settingsSubtitle.setText("字号、缩进与补全");
                buildEditor(settingsList);
                break;
            case "terminal":
                settingsTitle.setText("终端");
                settingsSubtitle.setText("终端、Pip 源与权限");
                buildSystem(settingsList);
                break;
            case "analysis":
                settingsTitle.setText("代码分析");
                settingsSubtitle.setText("提示级别开关");
                buildAnalysis(settingsList);
                break;
            case "ai":
                settingsTitle.setText("AI 助手");
                settingsSubtitle.setText("供应商、模型、助手与 MCP");
                buildAi(settingsList);
                break;
            default:
                settingsTitle.setText("关于与法律信息");
                settingsSubtitle.setText("版本、更新与隐私");
                buildAbout(settingsList);
                break;
        }
        scroll.scrollTo(0, 0);
        Ui.enterChildren(settingsList, 10);
    }

    private void buildAppearance(LinearLayout list) {
        LinearLayout modeGroup = group();
        modeGroup.addView(chipRow(R.drawable.ic_gear, "整体主题",
                "深色是全 App 整体深色，编辑器默认跟随",
                new String[]{"跟随系统", "浅色", "深色"},
                "system".equals(prefs.themeMode()) ? 0
                        : "light".equals(prefs.themeMode()) ? 1 : 2,
                idx -> {
                    prefs.setThemeMode(idx == 0 ? "system" : idx == 1 ? "light" : "dark");
                    Ui.applyTheme(this);
                    recreate();
                }));
        modeGroup.addView(insetDivider());
        modeGroup.addView(valueRow(R.drawable.ic_edit, "编辑器字体", "代码字体",
                fontName(prefs.fontFamily()), v -> showFontMenu(v)));
        list.addView(modeGroup);
        list.addView(section("编辑器主题", false));
        LinearLayout themeRow = Ui.row(this);
        themeRow.setGravity(Gravity.FILL_VERTICAL);
        themeRow.addView(themeOption("follow"), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        themeRow.addView(Ui.spacer(this, 8, 1));
        themeRow.addView(themeOption("light"), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        themeRow.addView(Ui.spacer(this, 8, 1));
        themeRow.addView(themeOption("dark"), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        // Explicit height: MATCH_PARENT-height children inside a
        // wrap-content row collapse to 0 in a ScrollView (v1.9.1
        // editor-theme options vanished under their title).
        themeRow.setMinimumHeight(Ui.dp(this, 148));
        list.addView(themeRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        refreshThemeOptions();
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
        editorGroup.addView(switchRow(R.drawable.ic_layers, "显示行号", "编辑器左侧行号",
                prefs.lineNumbers(), prefs::setLineNumbers));
        editorGroup.addView(insetDivider());
        editorGroup.addView(switchRow(R.drawable.ic_bulb, "启用自动补全", "输入时预测候选，点选插入",
                prefs.completion(), prefs::setCompletion));
        editorGroup.addView(insetDivider());
        editorGroup.addView(switchRow(R.drawable.ic_save, "自动保存",
                "有路径的文件编辑后自动写回原文件；未命名文件存草稿",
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
        analysisGroup.addView(switchRow(R.drawable.ic_close, "显示致命错误", "括号/字符串未闭合，红色波浪线",
                prefs.analysis(Analyzer.FATAL), v -> prefs.setAnalysis(Analyzer.FATAL, v)));
        analysisGroup.addView(insetDivider());
        analysisGroup.addView(switchRow(R.drawable.ic_info, "显示错误", "语法错误、未定义名称、缩进问题",
                prefs.analysis(Analyzer.ERROR), v -> prefs.setAnalysis(Analyzer.ERROR, v)));
        analysisGroup.addView(insetDivider());
        analysisGroup.addView(switchRow(R.drawable.ic_bulb, "显示警告", "未用导入、裸 except、== None 等",
                prefs.analysis(Analyzer.WARNING), v -> prefs.setAnalysis(Analyzer.WARNING, v)));
        analysisGroup.addView(insetDivider());
        analysisGroup.addView(switchRow(R.drawable.ic_edit, "显示约定", "行长、命名、行尾空白",
                prefs.analysis(Analyzer.CONVENTION), v -> prefs.setAnalysis(Analyzer.CONVENTION, v)));
        analysisGroup.addView(insetDivider());
        analysisGroup.addView(switchRow(R.drawable.ic_code, "显示重构建议", "函数太长、参数太多",
                prefs.analysis(Analyzer.REFACTOR), v -> prefs.setAnalysis(Analyzer.REFACTOR, v)));
        analysisGroup.addView(insetDivider());
        analysisGroup.addView(seekRow(R.drawable.ic_layers, "最大行长", "代码分析参数，超过提示",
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
                row.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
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
                        "如 PyNova Python 3.12", prefs.interpreterName(), "保存", value -> {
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
        aiGroup.addView(valueRow(R.drawable.ic_bulb, "当前默认模型",
                "聊天与代码辅助默认使用", summary,
                v -> startActivity(new Intent(this, AiSettingsActivity.class))));
        aiGroup.addView(insetDivider());
        aiGroup.addView(valueRow(R.drawable.ic_code, "打开 AI 聊天",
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
        TextView sub = Ui.text(this, "Python 3.12 解释器 · 编辑器", 12, Ui.MUTED, false);
        LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.dp(this, 4);
        texts.addView(sub, sp);
        head.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        versionRow.addView(head);
        list.addView(versionRow);

        list.addView(section("关于与法律信息", false));
        LinearLayout aboutGroup = group();
        aboutGroup.addView(valueRow(R.drawable.ic_info, "关于 PyNova", "版本 " + BuildConfig.VERSION_NAME + " · Python 3.12",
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
        p.leftMargin = Ui.dp(this, 46);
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
        preview.setBackground(dark ? Ui.bg(0xFF14181F, 10, this)
                : Ui.flatBg(this));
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
        p.leftMargin = Ui.dp(this, indentDp);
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
        col.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        LinearLayout row = Ui.row(this);
        row.addView(tile(iconRes), Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        row.addView(Ui.spacer(this, 10, 1));
        row.addView(rowTexts(label, sub), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        col.addView(row);
        LinearLayout chips = Ui.row(this);
        LinearLayout.LayoutParams cp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.topMargin = Ui.dp(this, 10);
        cp.leftMargin = Ui.dp(this, 46);
        cp.rightMargin = Ui.dp(this, 4);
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
        row.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        row.addView(tile(iconRes), Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        row.addView(Ui.spacer(this, 10, 1));
        row.addView(rowTexts(label, sub), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (value != null && !value.isEmpty()) {
            TextView v = Ui.text(this, value, 13, Ui.MUTED, false);
            v.setSingleLine(true);
            v.setEllipsize(android.text.TextUtils.TruncateAt.END);
            v.setMaxWidth(Ui.dp(this, 130));
            v.setContentDescription(value);
            row.addView(v);
        }
        ImageView chev = new ImageView(this);
        chev.setImageResource(R.drawable.ic_chevron);
        chev.setColorFilter(Ui.FAINT);
        int cp = Ui.dp(this, 6);
        chev.setPadding(cp, cp, cp, cp);
        row.addView(chev, Ui.lp(Ui.dp(this, 26), Ui.dp(this, 26)));
        row.setClickable(true);
        row.setMinimumHeight(Ui.dp(this, 48));
        Ui.addRipple(row, 0);
        row.setOnClickListener(click);
        Ui.pressable(row);
        return row;
    }

    // ---------- Rows ----------

    private interface IntSetter { void set(int v); }
    private interface BoolSetter { void set(boolean v); }

    private LinearLayout rowTexts(String label, String sub) {
        LinearLayout texts = Ui.col(this);
        TextView labelView = Ui.text(this, label, 14, Ui.TEXT, false);
        labelView.setSingleLine(true);
        labelView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        labelView.setContentDescription(label);
        texts.addView(labelView);
        if (sub != null && !sub.isEmpty()) {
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
        bar.setProgressTintList(ColorStateList.valueOf(Ui.BLUE));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(
                Ui.dark ? 0xFF3A4656 : 0xFFD5DCE6));
        bar.setThumb(Ui.sliderThumb(this));
        bar.setSplitTrack(false);
        // Side padding = thumb radius so the disc is whole at both ends.
        bar.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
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
        bp.leftMargin = Ui.dp(this, 46);
        col.addView(bar, bp);
        return col;
    }

    private View switchRow(int iconRes, String label, String sub, boolean initial,
                           BoolSetter setter) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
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
    protected void onResume() {
        super.onResume();
        if (Ui.recreateIfThemeStale(this)) return;
        Ui.applyTheme(this); // reassert status/nav bar after subpages
        // Default-model summary may have changed inside AI settings.
        if ("ai".equals(currentCategory)) showCategory("ai");
    }
}
