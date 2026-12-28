package com.yuez.yupy;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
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
import android.widget.Switch;
import android.widget.TextView;

import com.yuez.yupy.AiStore.Assistant;
import com.yuez.yupy.AiStore.McpServer;
import com.yuez.yupy.AiStore.Provider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * AI settings: default model, providers, assistants and MCP servers.
 * Everything is local (AiStore); API keys are stored encrypted by the
 * store and never shown back in plain text unless the user taps 显示
 * while typing a new one. Internal navigation is a small page stack:
 * detail pages return to their list, lists return home, home exits.
 * The current page survives recreation via savedInstanceState.
 */
public class AiSettingsActivity extends Activity {

    private AiStore store;
    private ScrollView scroll;
    private LinearLayout list;
    private TextView titleView;
    private TextView subtitleView;
    private TextView topAction;
    private android.widget.ImageView topAdd;
    private final ExecutorService exec = Ui.safeExec();
    private boolean busy;
    private boolean lastTwoColumn;
    private int lastAiSetColumns294;

    // Current page: home / picker / provider / assistants / assistant /
    // mcp / mcpEdit. pageId is the edited object's id ("" = creating).
    private String page = "home";
    private String pageId = "";

    // Provider form state
    private Provider editingProvider;
    private boolean providerIsNew;
    private boolean providerHasKey;
    private boolean pendingClearKey;
    private String formProtocol = "OpenAI Chat";
    private boolean formEnabled = true;
    private List<String> workingModels = new ArrayList<>();
    // Model lists can hold hundreds/thousands of entries from a
    // gateway; render them a page at a time so opening/searching
    // the list never builds thousands of views at once.
    private static final int MODEL_PAGE_SIZE = 30;
    private int modelRowsShown = MODEL_PAGE_SIZE;
    private int modelRowsRendered;
    private TextView modelCountView;
    private int pickerRowsShown = MODEL_PAGE_SIZE;
    private EditText fName;
    private EditText fBaseUrl;
    private EditText fApiKey;
    private EditText fProxy;
    private EditText fChatPath;
    private TextView protocolValue;
    private TextView clearKeyBtn;
    private LinearLayout modelListView;
    private TextView deleteProviderBtn;

    // Assistant form state
    private Assistant editingAssistant;
    private boolean assistantIsNew;
    private EditText aName;
    private EditText aPrompt;

    // MCP form state
    private McpServer editingMcp;
    private boolean mcpIsNew;
    private boolean mcpFormEnabled = true;
    private EditText mName;
    private EditText mUrl;
    private EditText mAuth;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        store = new AiStore(this);
        buildShell();
        if (savedInstanceState != null) {
            page = savedInstanceState.getString("page", "home");
            pageId = savedInstanceState.getString("pageId", "");
        } else if ("permissions".equals(getIntent().getStringExtra("focus"))) {
            page = "permissions";
        } else if ("mcp".equals(getIntent().getStringExtra("focus"))) {
            page = "mcp";
        } else if ("picker".equals(getIntent().getStringExtra("focus"))) {
            page = "picker";
        } else if ("extensions".equals(getIntent().getStringExtra("focus"))) {
            page = "extensions";
        } else if ("assistants".equals(getIntent().getStringExtra("focus"))) {
            page = "assistants";
        }
        show(page, pageId);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("page", page);
        outState.putString("pageId", pageId);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Ui.recreateIfThemeStale(this)) return;
        Ui.applyTheme(this); // reassert status/nav bar after subpages
        // List pages refresh (default/current may have changed in chat);
        // form pages keep the user's half-typed input untouched.
        if ("home".equals(page) || "providers".equals(page) || "picker".equals(page)
                || "assistants".equals(page) || "mcp".equals(page)
                || "extensions".equals(page)
                || "builtinTools".equals(page)
                || "permissions".equals(page) || "toollog".equals(page)) {
            show(page, pageId);
        }
    }

    @Override
    public void onConfigurationChanged(
            android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Rotation/split-screen flips the two-column lists;
        // form pages keep half-typed input, so only list
        // pages re-render (scroll restored after rebuild).
        boolean two = Ui.twoColumn(this);
        int colsAiSet294 = Ui.columnCount(this);
        // Tier flip: 720->1080dp kept two ~500dp columns inside
        // the 1040dp cap (vc294); permissions joins the list
        // pages (no input state, chips re-derive from store).
        if (colsAiSet294 == lastAiSetColumns294) return;
        lastTwoColumn = two;
        lastAiSetColumns294 = colsAiSet294;
        if ("home".equals(page) || "providers".equals(page)
                || "picker".equals(page)
                || "assistants".equals(page) || "mcp".equals(page)
                || "extensions".equals(page)
                || "builtinTools".equals(page)
                || "permissions".equals(page)
                || "toollog".equals(page)) {
            int y = scroll == null ? 0 : scroll.getScrollY();
            show(page, pageId);
            if (scroll != null) scroll.post(() -> scroll.scrollTo(0, y));
        }
    }

    /** Wide screens pair list rows instead of one stretched
     *  row (tablet/landscape audit); three columns at
     *  >=1080dp inside the 1040dp cap (vc294, vc293 left
     *  this page pairing into two ~500dp cells). */
    private void addListRows(List<View> rows) {
        Ui.addRows(list, rows, Ui.columnCount(this));
    }

    private void addRowsWithDividers(LinearLayout host,
            List<View> rows) {
        if (Ui.columnCount(this) > 1) {
            Ui.addRows(host, rows, Ui.columnCount(this));
            return;
        }
        for (int i = 0; i < rows.size(); i++) {
            if (i > 0) host.addView(Ui.divider(this));
            host.addView(rows.get(i));
        }
    }

    @Override
    protected void onDestroy() {
        exec.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        switch (page) {
            case "providers":
            case "assistants":
            case "extensions":
            case "mcp":
            case "prefs":
            case "permissions":
            case "toollog":
                show("home", "");
                break;
            case "provider":
            case "picker":
                show("providers", "");
                break;
            case "assistant":
                show("assistants", "");
                break;
            case "mcpEdit":
            case "builtinTools":
                show("mcp", "");
                break;
            default:
                super.onBackPressed();
        }
    }

    private void buildShell() {
        FrameLayout frame = new FrameLayout(this);
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        Ui.applySidePad(root,
                () -> Ui.capForWidth(this, 840, 1040));
        lastTwoColumn = Ui.twoColumn(this);
        lastAiSetColumns294 = Ui.columnCount(this);
        LinearLayout bar = Ui.row(this);
        // BG, not CARD: status bar is BG, CARD drew a seam under it.
        bar.setBackgroundColor(Ui.BG);
        bar.setPaddingRelative(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 4));
        ImageView back = Ui.iconBtn(this, R.drawable.ic_back, "返回");
        back.setOnClickListener(v -> onBackPressed());
        bar.addView(back);
        LinearLayout titles = Ui.col(this);
        titleView = Ui.text(this, "AI 设置", 17, Ui.TEXT, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titles.addView(titleView);
        subtitleView = Ui.text(this, "供应商、模型、助手与 MCP", 12, Ui.MUTED, false);
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams subP = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        subP.topMargin = Ui.dp(this, 2);
        titles.addView(subtitleView, subP);
        titles.setMinimumHeight(Ui.dp(this, 44));
        titles.setGravity(Gravity.CENTER_VERTICAL);
        // Landscape19: same full-text rule as Ui.topBar --
        // tap target only while title/subtitle ellipsize,
        // not an always-on dialog repeating visible text.
        // Reads current text, so page switches stay correct.
        Ui.bindTitleFullText(this, titles, "完整标题",
                titleView, subtitleView);
        bar.addView(titles, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        topAction = Ui.textBtn(this, "", "添加");
        topAction.setTextColor(Ui.BLUE_DARK);
        bar.addView(topAction);
        topAdd = Ui.iconBtn(this, R.drawable.ic_plus, "添加");
        topAdd.setVisibility(View.GONE);
        bar.addView(topAdd);
        root.addView(bar, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        // Compact-height trim (vc290 landscape audit): this
        // custom bar never got topBar's 56->48dp landscape trim.
        // Titles keep their 44dp floor; only bar padding goes.
        bar.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, orr, ob) -> {
                    int padV = Ui.dp(this,
                            Ui.isCompactHeight(this) ? 0 : 4);
                    if (bar.getPaddingTop() != padV) {
                        bar.setPaddingRelative(Ui.dp(this, 4), padV,
                                Ui.dp(this, 12), padV);
                    }
                });
        root.addView(Ui.divider(this));
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        list = Ui.col(this);
        list.setPadding(Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 8), Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 28));
        scroll.addView(list);
        root.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        frame.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(frame);
        Ui.safeBottom(root);
    }

    private void show(String newPage, String id) {
        page = newPage;
        pageId = id == null ? "" : id;
        list.removeAllViews();
        topAction.setVisibility(View.GONE);
        topAction.setOnClickListener(null);
        topAdd.setVisibility(View.GONE);
        topAdd.setOnClickListener(null);
        switch (page) {
            case "providers":
                titleView.setText(I18n.t(this, "供应商"));
                subtitleView.setText(I18n.t(this, "OpenAI 兼容接口，配置只存本机"));
                buildProviders();
                break;
            case "picker":
                titleView.setText(I18n.t(this, "默认模型"));
                subtitleView.setText(I18n.t(this, "聊天与代码辅助默认使用"));
                buildPicker();
                break;
            case "provider":
                if (editingProvider == null || !safe(id).equals(safe(editingProvider.id))) providerTab = 0;
                buildProviderDetail();
                break;
            case "assistants":
                titleView.setText(I18n.t(this, "助手"));
                subtitleView.setText(I18n.t(this, "点选设为当前助手"));
                buildAssistants();
                break;
            case "assistant":
                buildAssistantEdit();
                break;
            case "mcp":
                titleView.setText(I18n.t(this, "MCP 服务器"));
                subtitleView.setText(I18n.t(this, "内置工具与外部服务器"));
                buildMcpList();
                break;
            case "mcpEdit":
                buildMcpEdit();
                break;
            case "builtinTools":
                titleView.setText(I18n.t(this, "内置工具"));
                subtitleView.setText(I18n.t(this, "开关控制是否提供给模型"));
                buildBuiltinTools();
                break;
            case "extensions":
                titleView.setText(I18n.t(this, "扩展管理"));
                subtitleView.setText(I18n.t(this,
                        "快捷消息、模式注入、世界书与 Skills"));
                buildExtensions();
                break;
            case "prefs":
                titleView.setText(I18n.t(this, "偏好设置"));
                subtitleView.setText(I18n.t(this, "外观、联网、上下文与通知"));
                buildPrefs();
                break;
            case "permissions":
                titleView.setText(I18n.t(this, "工具权限"));
                subtitleView.setText(I18n.t(this, "AI 内置工具能做到哪一步，由你决定"));
                buildPermissions();
                break;
            case "toollog":
                titleView.setText(I18n.t(this, "工具调用记录"));
                subtitleView.setText(I18n.t(this, "只存本机，最近 100 条"));
                if (store.toolLogs().length() > 0) {
                    setTopAction("清空", () -> confirm("清空记录",
                            "删除全部工具调用记录？", "清空", true, () -> {
                                store.clearToolLogs();
                                show("toollog", "");
                            }));
                }
                buildToolLog();
                break;
            default:
                page = "home";
                titleView.setText(I18n.t(this, "AI 设置"));
                subtitleView.setText(I18n.t(this, "供应商、模型、助手与 MCP"));
                buildHome();
                break;
        }
        titleView.setContentDescription(titleView.getText());
        subtitleView.setContentDescription(subtitleView.getText());
        scroll.scrollTo(0, 0);
        Ui.enterChildren(list, 10);
    }

    private void setTopAdd(String desc, Runnable action) {
        topAdd.setContentDescription(desc);
        topAdd.setVisibility(View.VISIBLE);
        topAdd.setOnClickListener(v -> action.run());
    }

    private void setTopAction(String label, Runnable action) {
        topAction.setText(label);
        topAction.setContentDescription(label);
        topAction.setVisibility(View.VISIBLE);
        topAction.setOnClickListener(v -> action.run());
    }

    // ---------- Home ----------

    private void buildHome() {
        List<Provider> providers = store.providers();
        Provider defProvider = store.provider(store.defaultProviderId());
        String defModel = safe(store.defaultModel());
        int enabledProviders = 0;
        for (Provider pr : providers) if (pr.enabled) enabledProviders++;
        Assistant profileAssistant = store.assistant(store.currentAssistantId());
        LinearLayout profile = Ui.row(this);
        profile.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 12));
        String profileName = profileAssistant != null
                ? safe(profileAssistant.name) : "AI 助手";
        profile.addView(avatarTile(profileName),
                Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        LinearLayout profileTexts = Ui.col(this);
        TextView profileNameViewL19 = Ui.text(this, profileName,
                16, Ui.TEXT, true);
        // Landscape21: assistant/model names single-line
        // ellipsized with no full-text path in narrow panes.
        profileNameViewL19.setMaxLines(2);
        profileNameViewL19.setEllipsize(
                android.text.TextUtils.TruncateAt.END);
        profileNameViewL19.setContentDescription(profileName);
        profileTexts.addView(profileNameViewL19);
        TextView profileSub = Ui.text(this,
                defModel.isEmpty() ? "未设置默认模型"
                        : (defProvider != null ? safe(defProvider.name) + " / " : "")
                        + defModel,
                12, Ui.MUTED, false);
        profileSub.setMaxLines(2);
        profileSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        profileSub.setContentDescription(profileSub.getText());
        profileTexts.addView(profileSub);
        Ui.forwardTapToParent(profileTexts);
        profileTexts.setOnLongClickListener(v -> {
            if (!Ui.isTruncated(profileNameViewL19)
                    && !Ui.isTruncated(profileSub)) return false;
            Ui.showInfoDialog(this, "完整信息",
                    profileNameViewL19.getText() + "\n"
                            + profileSub.getText());
            return true;
        });
        LinearLayout.LayoutParams profileTextP = Ui.lp(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        profileTextP.setMargins(0, 0, 0, 0);
        profileTextP.setMarginStart(Ui.dp(this, 12));
        profileTextP.setMarginEnd(Ui.dp(this, 8));
        profile.addView(profileTexts, profileTextP);
        profile.setClickable(true);
        Ui.addRipple(profile, 8);
        profile.setOnClickListener(v -> show("assistants", ""));
        list.addView(profile);
        list.addView(sectionHeader("模型与助手", null, null));
        List<View> modelRows = new ArrayList<>();
        modelRows.add(entryRow(R.drawable.ic_model, "供应商",
                providers.isEmpty() ? "还没有供应商，点这里添加"
                        : providers.size() + " 个 · " + enabledProviders + " 个已启用"
                        + (defModel.isEmpty() ? " · 未设默认模型"
                        : " · 默认 " + (defProvider != null
                        ? safe(defProvider.name) + " / " : "") + defModel),
                () -> show("providers", "")));

        Assistant current = store.assistant(store.currentAssistantId());
        modelRows.add(entryRow(R.drawable.ic_sparkle, "助手",
                current != null ? "当前：" + safe(current.name)
                        : "未选择助手",
                () -> show("assistants", "")));

        addListRows(modelRows);
        list.addView(sectionHeader("工具", null, null));
        List<View> toolRows = new ArrayList<>();
        toolRows.add(entryRow(R.drawable.ic_lock, "工具权限",
                "当前：" + store.toolPermissionSummary(),
                () -> show("permissions", "")));

        List<McpServer> servers = store.mcpServers();
        int enabled = 0;
        for (McpServer srv : servers) if (srv.enabled) enabled++;
        toolRows.add(entryRow(R.drawable.ic_server, "MCP 服务器",
                servers.isEmpty() ? "内置工具已就绪，可添加外部服务器"
                        : servers.size() + " 个服务器 · " + enabled + " 个已启用",
                () -> show("mcp", "")));

        int extCount = store.extensions(AiStore.EXT_QUICK).size()
                + store.extensions(AiStore.EXT_INJECT).size()
                + store.extensions(AiStore.EXT_WORLD).size()
                + store.extensions(AiStore.EXT_SKILLS).size();
        toolRows.add(entryRow(R.drawable.ic_tools, "扩展管理",
                extCount == 0 ? "快捷消息、模式注入、世界书、Skills"
                        : extCount + " 条扩展",
                () -> show("extensions", "")));

        int logCount = store.toolLogs().length();
        toolRows.add(entryRow(R.drawable.ic_history, "工具调用记录",
                logCount == 0 ? "暂无记录" : logCount + " 条记录",
                () -> show("toollog", "")));

        addListRows(toolRows);
        list.addView(sectionHeader("通用", null, null));
        list.addView(entryRow(R.drawable.ic_gear, "偏好设置",
                "颜色模式、联网搜索、上下文压缩、通知",
                () -> show("prefs", "")));
        list.addView(spacerH(24));
    }

    // ---------- Extensions (focus=extensions lands here, 270) ----------

    private static final String[] EXT_KINDS = {
            AiStore.EXT_QUICK, AiStore.EXT_INJECT,
            AiStore.EXT_WORLD, AiStore.EXT_SKILLS};
    private static final String[] EXT_LABELS = {
            "快捷消息", "模式注入", "世界书", "Skills"};
    private static final int[] EXT_ICONS = {
            R.drawable.ic_comment, R.drawable.ic_sparkle,
            R.drawable.ic_book, R.drawable.ic_layers};

    private void buildExtensions() {
        for (int tab = 0; tab < EXT_KINDS.length; tab++) {
            final int t = tab;
            List<AiStore.ExtensionItem> items =
                    store.extensions(EXT_KINDS[tab]);
            list.addView(sectionHeader(EXT_LABELS[tab] + " · "
                    + items.size() + " 条", "+ 新增",
                    () -> editExtensionSetting(t, null)));
            if (items.isEmpty()) {
                TextView empty = Ui.text(this,
                        "暂无" + EXT_LABELS[tab], 13, Ui.MUTED, false);
                empty.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
                list.addView(empty);
            }
            LinearLayout group = group();
            List<View> extRows = new ArrayList<>();
            for (int i = 0; i < items.size(); i++) {
                extRows.add(extensionSettingRow(t, items.get(i)));
            }
            addRowsWithDividers(group, extRows);
            list.addView(group);
        }
        list.addView(spacerH(24));
    }

    private View extensionSettingRow(int tab,
                                     AiStore.ExtensionItem item) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        LinearLayout texts = Ui.col(this);
        TextView name = Ui.text(this,
                item.name == null || item.name.isEmpty()
                        ? EXT_LABELS[tab] : item.name,
                14, Ui.TEXT, false);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setContentDescription(name.getText());
        texts.addView(name);
        String preview = item.content == null ? ""
                : item.content.trim().replace('\n', ' ');
        if (preview.length() > 60) preview = preview.substring(0, 60) + "…";
        if (tab == 2 && item.keywords != null
                && !item.keywords.trim().isEmpty()) {
            preview = "关键词：" + item.keywords.trim() + " · " + preview;
        }
        TextView sub = Ui.text(this, preview, 12, Ui.MUTED, false);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sub.setContentDescription(preview);
        row.setContentDescription(name.getText()
                + (preview.isEmpty() ? "" : "，" + preview));
        LinearLayout.LayoutParams sp = matchWrap();
        sp.topMargin = Ui.dp(this, 2);
        texts.addView(sub, sp);
        row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (tab != 0) {
            Switch toggle = styledSwitch(item.enabled, checked -> {
                item.enabled = checked;
                store.saveExtension(EXT_KINDS[tab], item);
            });
            toggle.setContentDescription(I18n.t(this, item.name + "开关"));
            row.addView(toggle);
        }
        Ui.addRipple(row, 0);
        row.setClickable(true);
        row.setOnClickListener(v -> editExtensionSetting(tab, item));
        row.setOnLongClickListener(v -> {
            confirm("删除" + EXT_LABELS[tab],
                    "删除「" + item.name + "」？", "删除", true, () -> {
                        store.deleteExtension(EXT_KINDS[tab], item.id);
                        show("extensions", "");
                    });
            return true;
        });
        return row;
    }

    private void editExtensionSetting(int tab,
                                      AiStore.ExtensionItem existing) {
        boolean isNew = existing == null;
        AiStore.ExtensionItem item = isNew
                ? new AiStore.ExtensionItem() : existing;
        LinearLayout form = Ui.col(this);
        EditText nameInput = Ui.input(this, "名称（可空，自动取首行）",
                isNew ? "" : safe(item.name));
        form.addView(nameInput);
        EditText contentInput = Ui.input(this,
                tab == 0 ? "要发送的消息内容"
                        : tab == 1 ? "注入的提示词，如：始终用表格回答"
                        : tab == 2 ? "条目内容，如：主角叫小明，住在…"
                        : "技能说明，如：写代码时先给思路再给代码",
                isNew ? "" : safe(item.content));
        contentInput.setSingleLine(false);
        contentInput.setMinLines(4);
        contentInput.setMaxLines(10);
        contentInput.setGravity(Gravity.TOP | Gravity.START);
        LinearLayout.LayoutParams cp = matchWrap();
        cp.topMargin = Ui.dp(this, 12);
        form.addView(contentInput, cp);
        EditText keywordInput = null;
        if (tab == 2) {
            keywordInput = Ui.input(this, "触发关键词（逗号分隔，可空）",
                    isNew ? "" : safe(item.keywords));
            LinearLayout.LayoutParams kp = matchWrap();
            kp.topMargin = Ui.dp(this, 12);
            form.addView(keywordInput, kp);
        }
        final EditText keywords = keywordInput;
        Ui.showDialog(this,
                (isNew ? "新增" : "编辑") + EXT_LABELS[tab], null, form,
                new String[]{"取消", "保存"}, null,
                new Ui.DialogButton[]{null, () -> {
                    String content = contentInput.getText().toString().trim();
                    if (content.isEmpty()) {
                        Ui.toast(this, "内容不能为空");
                        return;
                    }
                    item.name = nameInput.getText().toString().trim();
                    item.content = content;
                    if (keywords != null) {
                        item.keywords = keywords.getText().toString().trim();
                    }
                    store.saveExtension(EXT_KINDS[tab], item);
                    show("extensions", "");
                    Ui.toast(this, "已保存" + EXT_LABELS[tab]);
                }});
    }

    private void buildPrefs() {
        Prefs prefs = new Prefs(this);
        list.addView(sectionHeader("颜色模式", null, null));
        LinearLayout colorGroup = group();
        String[] modeLabels = {"浅色", "深色", "跟随系统"};
        String[] modeValues = {"light", "dark", "system"};
        int modeIndex = "dark".equals(prefs.themeMode()) ? 1
                : "system".equals(prefs.themeMode()) ? 2 : 0;
        colorGroup.addView(permissionRow("整体外观", "深色为整体深色，全 App 同步",
                modeLabels, modeIndex, idx -> {
                    prefs.setThemeMode(modeValues[idx]);
                    recreate();
                }));
        list.addView(colorGroup);

        list.addView(sectionHeader("偏好", null, null));
        LinearLayout prefGroup = group();
        prefGroup.addView(switchRow("联网搜索", "发送前用 "
                        + WebSearch.providerLabel(store.webSearchProvider())
                        + " 查资料进上下文",
                store.webSearchOn(), checked -> store.setWebSearchOn(checked)));
        prefGroup.addView(Ui.divider(this));
        prefGroup.addView(switchRow("回传历史思考过程",
                "对默认供应商生效（推理模型多轮需要）",
                defaultProviderPassReasoning(), checked -> {
                    Provider def = store.provider(store.defaultProviderId());
                    if (def != null) {
                        def.passReasoning = checked;
                        store.saveProvider(def, null);
                    } else {
                        Ui.notice(this, "先设置默认供应商");
                        refreshKeepingScroll();
                    }
                }));
        list.addView(prefGroup);

        list.addView(sectionHeader("主题", null, null));
        LinearLayout themeGroup = group();
        String[] editorLabels = {"跟随整体", "浅色", "深色"};
        String[] editorValues = {"follow", "light", "dark"};
        int editorIndex = "light".equals(prefs.editorThemeMode()) ? 1
                : "dark".equals(prefs.editorThemeMode()) ? 2 : 0;
        themeGroup.addView(permissionRow("编辑器主题", "代码区与控制台配色",
                editorLabels, editorIndex, idx -> {
                    prefs.setEditorThemeMode(editorValues[idx]);
                    Ui.notice(this, "编辑器主题：" + editorLabels[idx]);
                }));
        list.addView(themeGroup);

        list.addView(sectionHeader("通知", null, null));
        LinearLayout notifyGroup = group();
        notifyGroup.addView(switchRow("回复完成通知",
                "AI 生成完发系统通知", store.notifyOnDone(),
                checked -> {
                    store.setNotifyOnDone(checked);
                    if (checked && android.os.Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission(
                                    "android.permission.POST_NOTIFICATIONS")
                                    != android.content.pm.PackageManager
                                            .PERMISSION_GRANTED) {
                        requestPermissions(new String[]{
                                "android.permission.POST_NOTIFICATIONS"}, 44);
                    }
                }));
        list.addView(notifyGroup);

        list.addView(sectionHeader("常规", null, null));
        LinearLayout generalGroup = group();
        generalGroup.addView(contextStepperRow());
        list.addView(generalGroup);

        list.addView(sectionHeader("界面偏好", null, null));
        LinearLayout uiGroup = group();
        uiGroup.addView(switchRow("显示 Token 行",
                "聊天底部上下文与用量", store.showTokenRow(),
                checked -> store.setShowTokenRow(checked)));
        list.addView(uiGroup);

        list.addView(sectionHeader("网络", null, null));
        LinearLayout netGroup = group();
        netGroup.addView(permissionRow("搜索提供商", "本地搜索，无需 Key",
                WebSearch.PROVIDER_LABELS,
                java.util.Arrays.asList(WebSearch.PROVIDERS)
                        .indexOf(store.webSearchProvider()),
                idx -> {
                    // Audit P2-71: picking a provider enables
                    // web search; refresh so the switch shows it.
                    store.setWebSearchProvider(WebSearch.PROVIDERS[idx]);
                    store.setWebSearchOn(true);
                    refreshKeepingScroll();
                }));
        list.addView(netGroup);


        TextView note = Ui.text(this,
                "全部配置只存本机，API Key 加密存储。AI 内置工具可读代码、改文件、跑终端、装包和改设置，"
                        + "能做到哪一步由工具权限决定；危险命令任何权限下都拒绝。",
                12, Ui.MUTED, false);
        note.setLineSpacing(0, 1.45f);
        LinearLayout.LayoutParams np = matchWrap();
        np.topMargin = Ui.dp(this, 16);
        np.setMarginStart(Ui.dp(this, 4));
        np.setMarginEnd(Ui.dp(this, 4));
        list.addView(note, np);
        TextView openChat = flatButton( "打开 AI 聊天", false);
        openChat.setOnClickListener(v ->
                startActivity(new Intent(this, AiActivity.class)));
        LinearLayout.LayoutParams cp = matchWrap();
        cp.topMargin = Ui.dp(this, 12);
        list.addView(openChat, cp);
        list.addView(spacerH(24));
    }

    private boolean defaultProviderPassReasoning() {
        Provider def = store.provider(store.defaultProviderId());
        return def != null && def.passReasoning;
    }

    private void buildProviders() {
        setTopAdd("添加供应商", () -> show("provider", ""));
        Provider defProvider = store.provider(store.defaultProviderId());
        String defModel = safe(store.defaultModel());
        String defTitle = defModel.isEmpty() ? "未设置默认模型"
                : (defProvider != null ? safe(defProvider.name) + " / " : "") + defModel;
        list.addView(entryRow(R.drawable.ic_model, "默认模型：" + defTitle,
                defModel.isEmpty() ? "先添加供应商并获取模型，再点这里选择"
                        : "点选切换默认供应商与模型",
                () -> show("picker", "")));
        List<Provider> providers = store.providers();
        if (providers.isEmpty()) {
            list.addView(Ui.emptyState(this, R.drawable.ic_sparkle, "还没有供应商",
                    "点右上角加号，填好 Base URL 和 Key 就能用。"));
            list.addView(spacerH(10));
        } else {
            List<View> providerRows = new ArrayList<>();
            for (int i = 0; i < providers.size(); i++) {
                providerRows.add(providerRow(providers.get(i)));
            }
            addRowsWithDividers(list, providerRows);
        }
        list.addView(spacerH(24));
    }

    // ---------- Tool permissions ----------

    private interface IntSetter { void set(int v); }

    private static final String[] PERM_LEVELS =
            {AiStore.PERM_READONLY, AiStore.PERM_ASK, AiStore.PERM_FULL};
    private static final String[] PERM_LABELS = {"只读", "询问用户", "完全权限"};
    private static final String[] PERM_CAT_LABELS = {"跟随全局", "只读", "询问", "完全"};

    private void buildPermissions() {
        TextView intro = Ui.text(this,
                "只读：AI 只能读项目内代码、控制台和设置；写文件、跑命令、装包、改设置，"
                        + "以及敏感读取（项目外文件、剪贴板、历史会话、访问网址）都会被拒绝。\n"
                        + "询问用户（默认）：每次写/执行/敏感读取前弹确认卡，你同意才做；改文件看 diff 确认。\n"
                        + "完全权限：直接执行不询问。危险命令（删系统目录、mkfs、写块设备、关机重启等）"
                        + "任何等级都拒绝。打开页面等 App 动作、敏感读取也可按类别细调。",
                13, Ui.MUTED, false);
        intro.setLineSpacing(0, 1.45f);
        LinearLayout.LayoutParams introP = matchWrap();
        introP.topMargin = Ui.dp(this, 4);
        introP.bottomMargin = Ui.dp(this, 8);
        list.addView(intro, introP);

        list.addView(sectionHeader("全局等级", null, null));
        LinearLayout globalGroup = group();
        String global = store.toolPermissionGlobal();
        globalGroup.addView(permissionRow("全部内置工具",
                "类别没有单独设置时按这个等级",
                PERM_LABELS, indexOfLevel(global), idx -> {
                    store.setToolPermissionGlobal(PERM_LEVELS[idx]);
                    refreshKeepingScroll();
                }));
        list.addView(globalGroup);

        list.addView(sectionHeader("按类别细调", null, null));
        LinearLayout catGroup = group();
        String[][] catInfo = {
                {AiStore.CAT_FILE, "文件", "改/新建/删除项目文件、代码库增删"},
                {AiStore.CAT_TERMINAL, "终端", "执行 sh 命令、运行当前文件"},
                {AiStore.CAT_PIP, "Pip", "安装、卸载 Python 包"},
                {AiStore.CAT_SETTINGS, "设置", "修改主题、字号、Pip 源等设置"},
                {AiStore.CAT_SENSITIVE, "敏感读取",
                        "项目外文件、剪贴板、历史会话、访问网址"},
                {AiStore.CAT_APP, "App 动作",
                        "打开页面、写剪贴板、外部 MCP 工具"},
        };
        for (int i = 0; i < catInfo.length; i++) {
            String category = catInfo[i][0];
            String override = store.toolPermissionCategory(category);
            int selected = override.isEmpty() ? 0 : indexOfLevel(override) + 1;
            String effective = AiStore.permissionLabel(
                    store.effectiveToolPermission(category));
            if (i > 0) catGroup.addView(Ui.divider(this));
            catGroup.addView(permissionRow(catInfo[i][1],
                    catInfo[i][2] + " · 当前生效：" + effective,
                    PERM_CAT_LABELS, selected, idx -> {
                        store.setToolPermissionCategory(category,
                                idx == 0 ? "" : PERM_LEVELS[idx - 1]);
                        refreshKeepingScroll();
                    }));
        }
        list.addView(catGroup);

        TextView note = Ui.text(this,
                "完全权限下改文件不再弹 diff，但仍会备份，菜单里可撤销上次修改。"
                        + "每次工具调用都记在「工具调用记录」里，可随时查看和清空。",
                12, Ui.MUTED, false);
        note.setLineSpacing(0, 1.45f);
        LinearLayout.LayoutParams noteP = matchWrap();
        noteP.topMargin = Ui.dp(this, 4);
        list.addView(note, noteP);
        list.addView(spacerH(24));
    }

    private static int indexOfLevel(String level) {
        for (int i = 0; i < PERM_LEVELS.length; i++) {
            if (PERM_LEVELS[i].equals(level)) return i;
        }
        return 1;
    }

    /** Rebuild the current page without losing the scroll position. */
    private void refreshKeepingScroll() {
        int y = scroll.getScrollY();
        show(page, pageId);
        scroll.post(() -> scroll.scrollTo(0, y));
    }

    private View permissionRow(String title, String sub, String[] labels,
                               int selected, IntSetter setter) {
        LinearLayout col = Ui.col(this);
        col.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        TextView titleView = Ui.text(this, title, 14, Ui.TEXT, true);
        // Landscape21: wrap instead of single-line ellipsize
        // (narrow pane / large font cut the category name).
        col.addView(titleView);
        TextView subView = Ui.text(this, sub, 12, Ui.MUTED, false);
        subView.setLineSpacing(0, 1.35f);
        LinearLayout.LayoutParams subP = matchWrap();
        subP.topMargin = Ui.dp(this, 2);
        col.addView(subView, subP);
        LinearLayout chips = Ui.row(this);
        final int sel = selected >= 0 && selected < labels.length ? selected : 0;
        TextView[] chipViews = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            TextView chip = Ui.chip(this, labels[i], i == sel);
            chipViews[i] = chip;
            chip.setPadding(Ui.dp(this, 12), Ui.dp(this, 6),
                    Ui.dp(this, 12), Ui.dp(this, 6));
            chip.setOnClickListener(v -> {
                for (int j = 0; j < chipViews.length; j++) {
                    boolean active = j == index;
                    chipViews[j].setBackground(active ? Ui.tabUnderline(this) : null);
                    chipViews[j].setTextColor(active ? Ui.BLUE : Ui.MUTED);
                    chipViews[j].setTypeface(active
                            ? android.graphics.Typeface.DEFAULT_BOLD
                            : android.graphics.Typeface.DEFAULT);
                }
                setter.set(index);
            });
            LinearLayout.LayoutParams chipP = Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) chipP.setMarginStart(Ui.dp(this, 4));
            chips.addView(chip, chipP);
        }
        LinearLayout.LayoutParams chipsP = matchWrap();
        chipsP.topMargin = Ui.dp(this, 10);
        col.addView(chips, chipsP);
        return col;
    }

    // ---------- Tool call log ----------

    private void buildToolLog() {
        JSONArray logs = store.toolLogs();
        if (logs.length() == 0) {
            list.addView(Ui.emptyState(this, R.drawable.ic_history, "暂无记录",
                    "AI 调用内置工具后，这里会记录时间、工具、参数和结果。"));
            list.addView(spacerH(24));
            return;
        }
        SimpleDateFormat format = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA);
        List<View> logRows = new ArrayList<>();
        for (int i = 0; i < logs.length(); i++) {
            JSONObject entry = logs.optJSONObject(i);
            if (entry == null) continue;
            LinearLayout box = Ui.col(this);
            box.setBackground(null);
            box.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
            // Landscape19: args ellipsized at three lines with
            // no way to read the rest; the row now opens the
            // full record (filled in below once text exists).
            Ui.addRipple(box, 0);
            box.setClickable(true);
            LinearLayout head = Ui.row(this);
            TextView tool = Ui.text(this, safe(entry.optString("tool", "")),
                    14, Ui.TEXT, true);
            tool.setTypeface(Typeface.MONOSPACE);
            tool.setSingleLine(true);
            tool.setEllipsize(android.text.TextUtils.TruncateAt.END);
            head.addView(tool, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            String status = entry.optString("status", "");
            String statusLabel = "ok".equals(status) ? "成功"
                    : "denied".equals(status) ? "已拒绝" : "失败";
            int statusBg = "ok".equals(status) ? Ui.BLUE_SOFT
                    : "denied".equals(status) ? Ui.BORDER : Ui.RED_SOFT;
            int statusFg = "ok".equals(status) ? Ui.BLUE_DARK
                    : "denied".equals(status) ? Ui.MUTED : Ui.RED;
            head.addView(tagView(statusLabel, statusBg, statusFg));
            box.addView(head);
            String permission = entry.optString("permission", "");
            String meta = format.format(new Date(entry.optLong("time", 0)))
                    + " · 权限：" + ("read".equals(permission) ? "只读工具"
                            : AiStore.permissionLabel(permission));
            TextView metaView = Ui.text(this, meta, 12, Ui.MUTED, false);
            LinearLayout.LayoutParams metaP = matchWrap();
            metaP.topMargin = Ui.dp(this, 4);
            box.addView(metaView, metaP);
            String args = entry.optString("args", "");
            if (!args.isEmpty() && !"{}".equals(args)) {
                TextView argsView = Ui.text(this, args, 12, Ui.MUTED, false);
                argsView.setTypeface(Typeface.MONOSPACE);
                argsView.setMaxLines(3);
                argsView.setEllipsize(android.text.TextUtils.TruncateAt.END);
                argsView.setLineSpacing(0, 1.35f);
                LinearLayout.LayoutParams argsP = matchWrap();
                argsP.topMargin = Ui.dp(this, 4);
                box.addView(argsView, argsP);
            }
            final String logToolL19 = safe(entry.optString("tool", ""));
            final String logMetaL19 = meta;
            final String logArgsL19 = args;
            box.setContentDescription(logToolL19 + "，" + logMetaL19
                    + (logArgsL19.isEmpty() ? ""
                            : "，" + logArgsL19));
            box.setOnClickListener(v -> Ui.showInfoDialog(this,
                    logToolL19.isEmpty() ? "工具调用" : logToolL19,
                    logMetaL19 + (logArgsL19.isEmpty() ? ""
                            : "\n\n" + logArgsL19)));
            logRows.add(box);
        }
        addListRows(logRows);
        list.addView(spacerH(24));
    }

    // ---------- Default model picker ----------

    private void buildPicker() {
        setTopAdd("添加供应商", () -> show("provider", ""));
        List<Provider> providers = store.providers();
        if (providers.isEmpty()) {
            list.addView(Ui.emptyState(this, R.drawable.ic_sparkle, "还没有供应商",
                    "先添加供应商，填好 Key 并获取模型。"));
            return;
        }
        TextView hint = Ui.text(this, "点一个模型设为默认；选停用供应商的模型会自动启用它。",
                12, Ui.MUTED, false);
        hint.setLineSpacing(0, 1.4f);
        list.addView(hint, matchWrap());
        String defProviderId = safe(store.defaultProviderId());
        String defModel = safe(store.defaultModel());
        int rendered = 0;
        int totalModels = 0;
        for (Provider p : providers) {
            if (p.models != null) totalModels += p.models.size();
        }
        for (Provider p : providers) {
            if (rendered >= pickerRowsShown) break;
            String sub = protocolLabel(p.protocol)
                    + (p.enabled ? "" : " · 已停用")
                    + (apiKeyOf(p).isEmpty() ? " · 未填 Key" : "");
            list.addView(sectionHeader(safe(p.name), null, null));
            TextView subView = Ui.text(this, sub, 12, Ui.MUTED, false);
            LinearLayout.LayoutParams sp = matchWrap();
            sp.bottomMargin = Ui.dp(this, 8);
            sp.setMarginStart(Ui.dp(this, 4));
            list.addView(subView, sp);
            List<String> models = p.models == null ? new ArrayList<>() : p.models;
            if (models.isEmpty()) {
                // One compact line, not a full entry row per empty
                // provider (repeated 暂无模型 ate the screen).
                TextView empty = Ui.text(this, "暂无模型 · 点此进详情获取",
                        12.5f, Ui.MUTED, false);
                empty.setPadding(Ui.dp(this, 4), Ui.dp(this, 2),
                        Ui.dp(this, 4), Ui.dp(this, 10));
                // Landscape19: clickable line measured ~30dp.
                empty.setMinHeight(Ui.dp(this, 44));
                empty.setGravity(Gravity.CENTER_VERTICAL);
                empty.setClickable(true);
                Ui.addRipple(empty, 8);
                empty.setOnClickListener(v -> show("provider", safe(p.id)));
                list.addView(empty, matchWrap());
                continue;
            }
            List<View> modelRows = new ArrayList<>();
            for (String model : models) {
                if (rendered >= pickerRowsShown) break;
                rendered++;
                boolean isDefault = safe(p.id).equals(defProviderId)
                        && model.equals(defModel);
                modelRows.add(modelRow(model, isDefault, () -> {
                    if (!p.enabled) {
                        p.enabled = true;
                        store.saveProvider(p, null);
                    }
                    store.setDefault(p.id, model);
                    Ui.notice(this, "默认模型：" + safe(p.name) + " / " + model);
                    show("picker", "");
                }, null));
            }
            addListRows(modelRows);
        }
        addPickerMoreButton(rendered, totalModels);
    }

    private void addPickerMoreButton(int rendered, int totalModels) {
        if (rendered >= totalModels) return;
        TextView more = flatButton(
                "显示更多模型（已显示 " + rendered + " / " + totalModels + "）",
                false);
        more.setOnClickListener(v -> {
            pickerRowsShown += MODEL_PAGE_SIZE;
            show("picker", "");
        });
        LinearLayout.LayoutParams mp = matchWrap();
        mp.topMargin = Ui.dp(this, 4);
        mp.bottomMargin = Ui.dp(this, 12);
        list.addView(more, mp);
    }

    private View modelRow(String model, boolean isDefault, Runnable click,
                          Runnable delete) {
        LinearLayout box = Ui.row(this);
        box.setBackground(null);
        Ui.addRipple(box, 0);
        box.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        // Landscape19: a plain model row measured ~34dp
        // (8+18+8), under the touch floor.
        box.setMinimumHeight(Ui.dp(this, 48));
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setClickable(true);
        TextView name = Ui.text(this, model, 14, Ui.TEXT, isDefault);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setContentDescription(model);
        box.setContentDescription(model);
        box.setOnLongClickListener(v -> {
            if (!Ui.isTruncated(name)) return false;
            Ui.showInfoDialog(this, "模型", model);
            return true;
        });
        box.addView(name, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (isDefault) {
            box.addView(tagView("默认", Ui.BLUE_SOFT, Ui.BLUE_DARK));
            box.addView(Ui.spacer(this, 6, 1));
        }
        if (delete != null) {
            ImageView trash = Ui.iconBtn(this, R.drawable.ic_trash, "删除模型");
            trash.setColorFilter(Ui.RED);
            trash.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
            trash.setOnClickListener(v -> delete.run());
            box.addView(trash);
        } else if (isDefault) {
            ImageView check = new ImageView(this);
            check.setImageResource(R.drawable.ic_check);
            check.setColorFilter(Ui.BLUE);
            int pad = Ui.dp(this, 7);
            check.setPadding(pad, pad, pad, pad);
            box.addView(check, Ui.lp(Ui.dp(this, 28), Ui.dp(this, 28)));
        }
        if (click != null) box.setOnClickListener(v -> click.run());
        Ui.pressable(box);
        box.setLayoutParams(matchWrap());
        return box;
    }

    // ---------- Shared building blocks ----------

    private LinearLayout.LayoutParams matchWrap() {
        return Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private View spacerH(int dp) {
        return Ui.spacer(this, 1, dp);
    }

    private View sectionHeader(String title, String actionLabel, Runnable action) {
        LinearLayout row = Ui.row(this);
        LinearLayout.LayoutParams p = matchWrap();
        p.topMargin = Ui.dp(this, 20);
        p.bottomMargin = Ui.dp(this, 6);
        row.setLayoutParams(p);
        TextView t = Ui.text(this, title, 13, Ui.MUTED, true);
        // Landscape21: section titles (incl. user-named
        // providers) ellipsized single-line; wrap like
        // Ui.sectionTitle instead.
        t.setContentDescription(title);
        row.addView(t, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (actionLabel != null && action != null) {
            TextView btn = Ui.textBtn(this, actionLabel, actionLabel);
            btn.setTextColor(Ui.BLUE_DARK);
            btn.setOnClickListener(v -> action.run());
            row.addView(btn);
        }
        return row;
    }

    /** Flat group: rows/fields on the page, hairlines between, no box. */
    private LinearLayout group() {
        LinearLayout group = Ui.col(this);
        group.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 2));
        LinearLayout.LayoutParams p = matchWrap();
        p.bottomMargin = Ui.dp(this, 4);
        group.setLayoutParams(p);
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

    private TextView avatarTile(String name) {
        return Ui.initialAvatar(this, safe(name), 15);
    }

    /** Tag strip is a HorizontalScrollView that swallows taps;
     *  forward a near-stationary tap to the row action. */
    private void forwardTap(HorizontalScrollView scroll,
                            View.OnClickListener action) {
        float[] down = new float[2];
        // Real click listener too, so accessibility activation
        // (performClick) reaches the row action, not just touch.
        scroll.setOnClickListener(action);
        scroll.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                down[0] = e.getX(); down[1] = e.getY();
            } else if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP
                    && Math.abs(e.getX() - down[0]) < Ui.dp(this, 10)
                    && Math.abs(e.getY() - down[1]) < Ui.dp(this, 10)) {
                v.performClick();
                return true;
            }
            return false;
        });
    }

    private TextView tagView(String label, int bg, int fg) {
        TextView tag = Ui.text(this, label, 11, fg, true);
        tag.setGravity(Gravity.CENTER);
        tag.setSingleLine(true);
        tag.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // 298b: supplier/model tags truncated at 190dp on
        // tablets whose rows had hundreds of dp spare.
        tag.setMaxWidth(Ui.dp(this,
                Ui.columnCount(this) >= 3 ? 320
                        : Ui.twoColumn(this) ? 260 : 190));
        tag.setPadding(Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
        tag.setContentDescription(label);
        tag.setBackground(Ui.bg(bg, Ui.R_SELECT, this));
        return tag;
    }

    /** Flat text button (no filled card): primary = blue bold. */
    private TextView flatButton(String label, boolean primary) {
        TextView b = Ui.text(this, label, 14,
                primary ? Ui.BLUE_DARK : Ui.TEXT, primary);
        b.setGravity(android.view.Gravity.CENTER);
        b.setMinHeight(Ui.dp(this, 44));
        b.setPadding(Ui.dp(this, 12), Ui.dp(this, 8),
                Ui.dp(this, 12), Ui.dp(this, 8));
        b.setClickable(true);
        b.setBackground(primary
                ? Ui.bgStrokeWidth(Ui.TRACK, Ui.BLUE_DARK, 8, 1.5f, this)
                : Ui.bgStrokeWidth(Ui.panelColor(), Ui.panelBorder(), 8, 1.5f, this));
        Ui.addRipple(b, 8);
        return b;
    }

    /** 压缩对话历史：附加说明 + 保留最近消息数步进器。 */
    private View contextStepperRow() {
        LinearLayout col = Ui.col(this);
        col.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        col.addView(Ui.text(this, "压缩对话历史", 14, Ui.TEXT, true));
        TextView sub = Ui.text(this,
                "附加说明：只影响发送给模型的上下文，完整记录仍在本机；"
                        + "不限条数时仍按当前模型的上下文长度封顶"
                        + "（未配置的模型默认 1M），切换模型自动跟随。",
                12, Ui.MUTED, false);
        sub.setLineSpacing(0, 1.35f);
        LinearLayout.LayoutParams subP = matchWrap();
        subP.topMargin = Ui.dp(this, 2);
        col.addView(sub, subP);
        final int[] steps = {2, 5, 10, 20, 30, 50, 80, 100, 0};
        final int[] idx = {steps.length - 1};
        int current = store.contextKeepRecent();
        for (int i = 0; i < steps.length; i++) {
            if (steps[i] == current) idx[0] = i;
        }
        LinearLayout row = Ui.row(this);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rp = matchWrap();
        rp.topMargin = Ui.dp(this, 8);
        row.setLayoutParams(rp);
        row.addView(Ui.text(this, "保留最近消息数", 14, Ui.TEXT, false),
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView minus = Ui.text(this, "−", 20, Ui.BLUE_DARK, true);
        minus.setGravity(android.view.Gravity.CENTER);
        minus.setMinWidth(Ui.dp(this, 44));
        minus.setMinHeight(Ui.dp(this, 44));
        minus.setClickable(true);
        Ui.addRipple(minus, 8);
        TextView value = Ui.text(this, "", 14, Ui.TEXT, true);
        value.setGravity(android.view.Gravity.CENTER);
        value.setMinWidth(Ui.dp(this, 64));
        TextView plus = Ui.text(this, "＋", 18, Ui.BLUE_DARK, true);
        plus.setGravity(android.view.Gravity.CENTER);
        plus.setMinWidth(Ui.dp(this, 44));
        plus.setMinHeight(Ui.dp(this, 44));
        plus.setClickable(true);
        Ui.addRipple(plus, 8);
        Runnable update = () -> {
            int v = steps[idx[0]];
            value.setText(I18n.t(this, v == 0 ? "不限" : v + " 条"));
            minus.setTextColor(idx[0] == 0 ? Ui.FAINT : Ui.BLUE_DARK);
            plus.setTextColor(idx[0] == steps.length - 1
                    ? Ui.FAINT : Ui.BLUE_DARK);
        };
        minus.setOnClickListener(v -> {
            if (idx[0] > 0) idx[0]--;
            store.setContextKeepRecent(steps[idx[0]]);
            update.run();
        });
        plus.setOnClickListener(v -> {
            if (idx[0] < steps.length - 1) idx[0]++;
            store.setContextKeepRecent(steps[idx[0]]);
            update.run();
        });
        update.run();
        row.addView(minus);
        row.addView(value);
        row.addView(plus);
        col.addView(row);
        return col;
    }

    private View entryRow(int iconRes, String title, String subtitle, Runnable click) {
        return Ui.listRow(this, iconRes, title, subtitle, click, null);
    }

    private interface BoolSetter { void set(boolean v); }

    private Switch styledSwitch(boolean initial, BoolSetter setter) {
        Switch sw = new Switch(this);
        Ui.styleSwitch(sw);
        sw.setChecked(initial);
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> setter.set(isChecked));
        return sw;
    }

    private View switchRow(String label, String sub, boolean initial, BoolSetter setter) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        LinearLayout texts = Ui.col(this);
        TextView labelView = Ui.text(this, label, 14, Ui.TEXT, false);
        // Landscape21: label single-line + sub two-line both
        // ellipsized with no full-text path; long-press the
        // text block (row tap still toggles).
        labelView.setMaxLines(2);
        labelView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        labelView.setContentDescription(label);
        texts.addView(labelView);
        final TextView[] subRefL21 = new TextView[1];
        if (sub != null && !sub.isEmpty()) {
            TextView s = Ui.text(this, sub, 12, Ui.MUTED, false);
            subRefL21[0] = s;
            s.setMaxLines(2);
            s.setEllipsize(android.text.TextUtils.TruncateAt.END);
            s.setContentDescription(sub);
            LinearLayout.LayoutParams sp = matchWrap();
            sp.topMargin = Ui.dp(this, 2);
            texts.addView(s, sp);
        }
        Ui.forwardTapToParent(texts);
        texts.setOnLongClickListener(v -> {
            boolean cutL21 = Ui.isTruncated(labelView)
                    || (subRefL21[0] != null
                            && Ui.isTruncated(subRefL21[0]));
            if (!cutL21) return false;
            Ui.showInfoDialog(this, label,
                    sub == null ? label : label + "\n" + sub);
            return true;
        });
        row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Switch sw = styledSwitch(initial, setter);
        row.addView(sw);
        Ui.addRipple(row, 0);
        row.setClickable(true);
        row.setOnClickListener(v -> sw.setChecked(!sw.isChecked()));
        return row;
    }

    private EditText addField(LinearLayout parent, String label, String hint,
                              String value, int inputType) {
        TextView labelView = Ui.text(this, label, 12, Ui.MUTED, true);
        LinearLayout.LayoutParams lp = matchWrap();
        lp.topMargin = Ui.dp(this, 12);
        lp.bottomMargin = Ui.dp(this, 6);
        parent.addView(labelView, lp);
        EditText input = Ui.input(this, hint, value == null ? "" : value);
        if (inputType != 0) input.setInputType(inputType);
        parent.addView(input, matchWrap());
        return input;
    }

    private TextView dangerButton(String label) {
        TextView b = flatButton( label, false);
        b.setBackground(Ui.bg(Ui.TRACK, Ui.R_SELECT, this));
        b.setTextColor(Ui.RED);
        return b;
    }

    private void confirm(String title, String message, String confirmLabel,
                         boolean danger, Runnable action) {
        Ui.showDialog(this, title, message, confirmLabel, danger, action::run);
    }

    /** s.toString().trim().length() > 0 without copying s. */
    private static boolean hasNonSpace(CharSequence s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > ' ') return true;
        }
        return false;
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    /**
     * Cleartext-with-secret warning. Returns true when the caller
     * must stop (dialog shown); confirming acks the host and runs
     * {@code retry}. LAN/localhost http never warns.
     */
    private boolean cleartextBlocked(String url, boolean hasSecret,
                                     Runnable retry) {
        if (!hasSecret || !AiStore.isCleartextNonLocal(url)
                || store.cleartextAcked(url)) return false;
        confirm("明文连接警告",
                "该地址是 http 明文连接，API Key / 鉴权头与对话内容"
                        + "将未加密传输，可能被窃听或篡改。\n\n"
                        + url + "\n\n仍要继续吗？",
                "仍要继续", false, () -> {
                    store.ackCleartext(url);
                    retry.run();
                });
        return true;
    }

    // Compiled once (303 hot-path6): summary runs per
    // assistant row on every list rebuild.
    private static final java.util.regex.Pattern WS_RUN_H6 =
            java.util.regex.Pattern.compile("\\s+");

    private static String summary(String s, int max) {
        String t = WS_RUN_H6.matcher(safe(s))
                .replaceAll(" ").trim();
        if (t.isEmpty()) return "（无系统提示词）";
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    private String apiKeyOf(Provider p) {
        try {
            return safe(store.apiKey(p));
        } catch (Exception e) {
            return "";
        }
    }

    private static String protocolLabel(String protocol) {
        String p = safe(protocol).toLowerCase(java.util.Locale.US);
        if (p.contains("anthropic") || p.contains("claude")) return "Anthropic Messages";
        if (p.contains("gemini") || p.contains("google")) return "Gemini";
        return "OpenAI Chat";
    }

    private static String protocolDefaultPath(String protocol) {
        String p = safe(protocol).toLowerCase(java.util.Locale.US);
        if (p.contains("anthropic") || p.contains("claude")) return "/messages";
        // OpenAI Chat and Gemini (OpenAI-compatible endpoint) both
        // speak /chat/completions in AiClient.
        return "/chat/completions";
    }

    private static String hostOf(String url) {
        String u = safe(url).trim();
        int scheme = u.indexOf("://");
        if (scheme >= 0) u = u.substring(scheme + 3);
        int slash = u.indexOf('/');
        if (slash >= 0) u = u.substring(0, slash);
        return u;
    }

    // ---------- Providers ----------

    private View providerRow(Provider p) {
        LinearLayout box = Ui.row(this);
        box.setGravity(Gravity.TOP);
        box.setBackground(null);
        Ui.addRipple(box, 0);
        box.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        box.setClickable(true);
        box.addView(avatarTile(p.name), Ui.lp(Ui.dp(this, 32), Ui.dp(this, 32)));
        box.addView(Ui.spacer(this, 10, 1));
        LinearLayout texts = Ui.col(this);
        TextView name = Ui.text(this, safe(p.name), 15, Ui.TEXT, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setContentDescription(safe(p.name));
        texts.addView(name);
        int modelCount = p.models == null ? 0 : p.models.size();
        String host = hostOf(p.baseUrl);
        StringBuilder meta = new StringBuilder();
        if (safe(p.id).equals(safe(store.defaultProviderId()))
                && !safe(store.defaultModel()).isEmpty()) meta.append("默认 · ");
        if (apiKeyOf(p).isEmpty()) meta.append("未填 Key · ");
        meta.append(protocolLabel(p.protocol));
        meta.append(" · ").append(modelCount).append(" 个模型");
        if (!host.isEmpty()) meta.append(" · ").append(host);
        TextView sub = Ui.text(this, meta.toString(), 12, Ui.MUTED, false);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sub.setContentDescription(meta.toString());
        box.setContentDescription(safe(p.name) + "，" + meta);
        LinearLayout.LayoutParams sp = matchWrap();
        sp.topMargin = Ui.dp(this, 3);
        texts.addView(sub, sp);
        box.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Switch sw = styledSwitch(p.enabled, checked -> {
            p.enabled = checked;
            store.saveProvider(p, null);
            Ui.notice(this, safe(p.name) + (checked ? " 已启用" : " 已停用"));
        });
        box.addView(sw);
        View.OnClickListener openProvider = v -> show("provider", safe(p.id));
        box.setOnClickListener(openProvider);
        // The tag HorizontalScrollView consumes taps; forward them
        // so the whole row opens the provider like RikkaHub.
        texts.setOnClickListener(openProvider);
        // Landscape19: texts covers most of the row and its
        // click listener swallowed the long-press menu.
        texts.setOnLongClickListener(v -> box.performLongClick());
        box.setOnLongClickListener(v -> {
            List<Ui.MenuItem> items = new ArrayList<>();
            items.add(new Ui.MenuItem(R.drawable.ic_edit, "打开详情",
                    () -> show("provider", safe(p.id))));
            items.add(new Ui.MenuItem(R.drawable.ic_trash, "删除供应商", true,
                    () -> confirmDeleteProvider(p, () -> show("providers", ""))));
            Ui.showMenu(this, v, safe(p.name), items, false);
            return true;
        });
        Ui.pressable(box);
        LinearLayout.LayoutParams lp = matchWrap();
        box.setLayoutParams(lp);
        return box;
    }

    private void confirmDeleteProvider(Provider p, Runnable after) {
        boolean isDefault = safe(p.id).equals(safe(store.defaultProviderId()));
        confirm("删除供应商",
                "删除「" + safe(p.name) + "」和它保存的 Key 与模型？"
                        + (isDefault ? "它当前是默认供应商，删除后需要重新选择默认模型。" : ""),
                "删除", true, () -> {
                    store.deleteProvider(p.id);
                    Ui.notice(this, "已删除供应商");
                    after.run();
                });
    }

    // ---------- Provider detail: 配置 / 模型 / 高级设置 tabs ----------

    private int providerTab = 0;
    private LinearLayout[] providerPages;
    private TextView[] providerTabViews;
    private boolean formResponseApi;
    private boolean formPassReasoning;
    private EditText fHeaders;
    private EditText fBody;
    private TextView balanceView;
    private TextView modelFetchStatus;
    private boolean fetchingModels;
    private java.util.Map<String, AiStore.ModelConfig> workingConfigs =
            new java.util.LinkedHashMap<>();

    private AiStore.ModelConfig workingConfig(String model) {
        AiStore.ModelConfig c = workingConfigs.get(model);
        return c != null ? c : AiStore.inferModelConfig(model);
    }

    // Inferred-config memo (306 hot-path8): modelDetailRow
    // re-inferred capabilities for its tag row on every
    // render (lowercase + ~30 contains scans + a fresh
    // ModelConfig with two lists), although it had just
    // resolved workingConfig above and the tag row reads
    // the inferred values specifically. inferModelConfig
    // is a pure function of the model id and the tag row
    // only reads it, so memoising by id is exact. Bounded:
    // a provider switch to a huge fetched list clears it
    // rather than growing without limit.
    private final java.util.Map<String, AiStore.ModelConfig>
            inferCacheH8 = new java.util.HashMap<>();

    private AiStore.ModelConfig inferredConfigH8(String model) {
        AiStore.ModelConfig c = inferCacheH8.get(model);
        if (c == null) {
            if (inferCacheH8.size() >= 512) inferCacheH8.clear();
            c = AiStore.inferModelConfig(model);
            inferCacheH8.put(model, c);
        }
        return c;
    }

    private void buildProviderDetail() {
        Provider found = pageId.isEmpty() ? null : store.provider(pageId);
        providerIsNew = found == null;
        editingProvider = providerIsNew ? new Provider() : found;
        if (providerIsNew) {
            editingProvider.name = "";
            editingProvider.baseUrl = "";
            editingProvider.protocol = "OpenAI Chat";
            editingProvider.chatPath = protocolDefaultPath("OpenAI Chat");
            editingProvider.proxy = "";
            editingProvider.enabled = true;
            editingProvider.models = new ArrayList<>();
        }
        formProtocol = safe(editingProvider.protocol).isEmpty()
                ? "OpenAI Chat" : editingProvider.protocol;
        formEnabled = editingProvider.enabled;
        formResponseApi = editingProvider.responseApi;
        formPassReasoning = editingProvider.passReasoning;
        workingModels = editingProvider.models == null
                ? new ArrayList<>() : new ArrayList<>(editingProvider.models);
        modelRowsShown = MODEL_PAGE_SIZE;
        workingConfigs = new java.util.LinkedHashMap<>();
        if (editingProvider.modelConfigs != null) {
            for (java.util.Map.Entry<String, AiStore.ModelConfig> e
                    : editingProvider.modelConfigs.entrySet()) {
                workingConfigs.put(e.getKey(), e.getValue().copy());
            }
        }
        providerHasKey = !providerIsNew && !apiKeyOf(editingProvider).isEmpty();
        pendingClearKey = false;

        titleView.setText(I18n.t(this, providerIsNew ? "添加供应商" : safe(editingProvider.name)));
        subtitleView.setText(I18n.t(this, protocolLabel(formProtocol) + " · 配置只存本机"));
        setTopAction("保存", () -> {
            if (saveProviderForm()) { Ui.notice(this, "已保存"); autoFetchModels(); }
        });

        LinearLayout avatarRow = Ui.row(this);
        avatarRow.setGravity(Gravity.CENTER);
        TextView avatarPreview = avatarTile(providerIsNew
                ? "新供应商" : safe(editingProvider.name));
        avatarPreview.setTextSize(20);
        avatarRow.addView(avatarPreview,
                Ui.lp(Ui.dp(this, 56), Ui.dp(this, 56)));
        LinearLayout.LayoutParams avatarP = matchWrap();
        avatarP.bottomMargin = Ui.dp(this, 12);
        list.addView(avatarRow, avatarP);

        // Tab pills: 配置 / 模型 / 高级设置
        LinearLayout tabBar = Ui.row(this);
        tabBar.setBackground(null);
        tabBar.setPadding(Ui.dp(this, 4), Ui.dp(this, 4),
                Ui.dp(this, 4), Ui.dp(this, 4));
        String[] tabNames = {"配置", "模型", "高级设置"};
        providerTabViews = new TextView[3];
        for (int i = 0; i < 3; i++) {
            final int index = i;
            TextView tab = Ui.text(this, tabNames[i], 14, Ui.MUTED, true);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
            tab.setMinHeight(Ui.dp(this, 44));
            tab.setGravity(Gravity.CENTER);
            tab.setClickable(true);
            tab.setOnClickListener(v -> switchProviderTab(index, true));
            providerTabViews[i] = tab;
            tabBar.addView(tab, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        LinearLayout.LayoutParams tabP = matchWrap();
        tabP.bottomMargin = Ui.dp(this, 8);
        list.addView(tabBar, tabP);

        FrameLayout pager = new FrameLayout(this);
        providerPages = new LinearLayout[3];
        providerPages[0] = buildProviderConfigTab();
        providerPages[1] = buildProviderModelsTab();
        providerPages[2] = buildProviderAdvancedTab();
        for (LinearLayout pageView : providerPages) {
            pager.addView(pageView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        list.addView(pager, matchWrap());
        attachTabSwipe(pager);
        switchProviderTab(providerTab, false);
    }

    private void switchProviderTab(int index, boolean animate) {
        int previous = providerTab;
        providerTab = index;
        for (int i = 0; i < 3; i++) {
            boolean active = i == index;
            providerTabViews[i].setTextColor(active ? Ui.TEXT : Ui.MUTED);
            providerTabViews[i].setBackground(active
                    ? Ui.tabUnderline(this) : null);
            if (i != index) providerPages[i].setVisibility(View.GONE);
        }
        LinearLayout pageView = providerPages[index];
        pageView.setVisibility(View.VISIBLE);
        if (animate && previous != index) {
            float from = (index > previous ? 1 : -1) * Ui.dp(this, 36);
            pageView.setTranslationX(from);
            pageView.setAlpha(0f);
            pageView.animate().translationX(0f).alpha(1f)
                    .setDuration(220)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator())
                    .withEndAction(() -> {
                        pageView.setAlpha(1f);
                        pageView.setTranslationX(0f);
                    })
                    .start();
            pageView.postDelayed(() -> {
                if (pageView.getAlpha() < 1f) {
                    pageView.setAlpha(1f);
                    pageView.setTranslationX(0f);
                }
            }, 800);
        } else {
            pageView.setTranslationX(0f);
            pageView.setAlpha(1f);
        }
        if (animate && scroll != null) scroll.scrollTo(0, 0);
        if (index == 1) {
            renderModelRows();
            if (animate) autoFetchModels();
        }
    }

    /** Horizontal fling switches tabs; vertical scroll stays untouched. */
    private void attachTabSwipe(View pager) {
        final float[] down = new float[2];
        pager.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    down[0] = event.getX();
                    down[1] = event.getY();
                    break;
                case android.view.MotionEvent.ACTION_UP:
                    float dx = event.getX() - down[0];
                    float dy = event.getY() - down[1];
                    if (Math.abs(dx) > Ui.dp(this, 72)
                            && Math.abs(dx) > Math.abs(dy) * 1.6f) {
                        int next = providerTab + (dx < 0 ? 1 : -1);
                        if (next >= 0 && next < 3) switchProviderTab(next, true);
                    }
                    break;
                default:
                    break;
            }
            return false;
        });
    }

    private LinearLayout buildProviderConfigTab() {
        LinearLayout pageView = Ui.col(this);
        LinearLayout box = group();
        box.addView(switchRow("启用这个供应商", "停用后不会出现在模型选择里",
                formEnabled, checked -> formEnabled = checked));
        fName = addField(box, "名称", "如 OpenAI / DeepSeek / 自建网关",
                safe(editingProvider.name), 0);

        TextView keyLabel = Ui.text(this, "API Key（加密存本机）", 13, Ui.MUTED, true);
        LinearLayout.LayoutParams klp = matchWrap();
        klp.topMargin = Ui.dp(this, 12);
        klp.bottomMargin = Ui.dp(this, 8);
        box.addView(keyLabel, klp);
        LinearLayout keyRow = Ui.row(this);
        fApiKey = Ui.input(this, "粘贴你的 API Key",
                providerIsNew ? "" : apiKeyOf(editingProvider));
        fApiKey.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        fApiKey.setTypeface(Typeface.DEFAULT);
        keyRow.addView(fApiKey, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ImageView eyeBtn = Ui.iconBtn(this, R.drawable.ic_eye, "显示 Key");
        eyeBtn.setOnClickListener(v -> {
            boolean showing = (fApiKey.getInputType()
                    & InputType.TYPE_MASK_VARIATION)
                    == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD;
            int sel = fApiKey.getSelectionStart();
            fApiKey.setInputType(InputType.TYPE_CLASS_TEXT | (showing
                    ? InputType.TYPE_TEXT_VARIATION_PASSWORD
                    : InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD));
            fApiKey.setTypeface(Typeface.DEFAULT);
            if (sel >= 0) fApiKey.setSelection(Math.min(sel, fApiKey.getText().length()));
            eyeBtn.setImageResource(showing ? R.drawable.ic_eye : R.drawable.ic_eye_off);
            eyeBtn.setContentDescription(I18n.t(this, showing ? "显示 Key" : "隐藏 Key"));
        });
        keyRow.addView(eyeBtn);
        ImageView copyKeyBtn = Ui.iconBtn(this, R.drawable.ic_copy, "复制 Key");
        copyKeyBtn.setOnClickListener(v -> {
            String key = fApiKey.getText().toString().trim();
            if (key.isEmpty()) {
                Ui.notice(this, "还没有 Key");
                return;
            }
            Ui.notice(this, Ui.copyToClipboard(
                    this, "API Key", key, true)
                    ? "已复制 Key" : "复制失败，剪贴板不可用");
        });
        keyRow.addView(copyKeyBtn);
        box.addView(keyRow, matchWrap());
        clearKeyBtn = Ui.textBtn(this, "删除已存 Key", "删除已存 Key");
        clearKeyBtn.setTextColor(Ui.RED);
        clearKeyBtn.setGravity(Gravity.START);
        clearKeyBtn.setOnClickListener(v -> {
            if (pendingClearKey) {
                pendingClearKey = false;
                fApiKey.setText(apiKeyOf(editingProvider));
                refreshKeyRow();
                return;
            }
            Ui.showDialog(this, "删除已存 Key？",
                    "保存后这个供应商的 Key 会被清除，接口将无法调用，直到重新填写。",
                    "删除", true, () -> {
                        pendingClearKey = true;
                        fApiKey.setText("");
                        refreshKeyRow();
                    });
        });
        box.addView(clearKeyBtn, matchWrap());
        fApiKey.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence cs, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence cs, int a, int b, int c) {}
            @Override public void afterTextChanged(android.text.Editable ed) {
                // Scan in place (296 hot-path): toString().trim()
                // copied the whole key on every keystroke just
                // to test non-emptiness. trim() strips <= ' '.
                if (pendingClearKey && hasNonSpace(ed)) {
                    pendingClearKey = false;
                    refreshKeyRow();
                }
            }
        });
        refreshKeyRow();

        fBaseUrl = addField(box, "API Base Url", "如 https://api.openai.com/v1",
                safe(editingProvider.baseUrl),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        fChatPath = addField(box, "API 路径", protocolDefaultPath(formProtocol),
                safe(editingProvider.chatPath),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.addView(Ui.divider(this));
        box.addView(switchRow("Response API",
                "用 OpenAI Responses 接口（/responses）代替 Chat Completions",
                formResponseApi, checked -> formResponseApi = checked));
        box.addView(Ui.divider(this));
        box.addView(switchRow("回传历史思考过程",
                "把历史 reasoning_content 一并发送（推理模型多轮时需要）",
                formPassReasoning, checked -> formPassReasoning = checked));
        pageView.addView(box);

        LinearLayout balanceGroup = group();
        TextView balanceBtn = flatButton("获取账户余额", false);
        balanceBtn.setContentDescription(I18n.t(this, "向接口查询余额，部分供应商不支持"));
        balanceBtn.setOnClickListener(v -> fetchBalance());
        balanceGroup.addView(balanceBtn, matchWrap());
        balanceView = Ui.text(this, "", 13, Ui.MUTED, false);
        balanceView.setLineSpacing(0, 1.4f);
        balanceView.setVisibility(View.GONE);
        LinearLayout.LayoutParams bp = matchWrap();
        bp.bottomMargin = Ui.dp(this, 8);
        balanceGroup.addView(balanceView, bp);
        pageView.addView(balanceGroup);

        TextView save = flatButton( "保存供应商", true);
        save.setOnClickListener(v -> {
            if (saveProviderForm()) { Ui.notice(this, "已保存"); autoFetchModels(); }
        });
        pageView.addView(save, matchWrap());
        TextView test = flatButton( "测试连接", false);
        test.setOnClickListener(v -> testProvider());
        LinearLayout.LayoutParams tp = matchWrap();
        tp.topMargin = Ui.dp(this, 12);
        pageView.addView(test, tp);
        return pageView;
    }

    private void fetchBalance() {
        balanceView.setVisibility(View.VISIBLE);
        if (busy) { balanceView.setText(I18n.t(this, "正在处理其他请求，稍后再试")); return; }
        if (!saveProviderForm()) { balanceView.setText(I18n.t(this, "先补全供应商配置再获取余额")); return; }
        busy = true;
        balanceView.setText(I18n.t(this, "正在获取余额…"));
        final Provider provider = editingProvider;
        exec.execute(() -> {
            try {
                String summary = new AiClient(store, provider,
                        modelForClient()).fetchBalance();
                runOnUiThread(() -> {
                    busy = false;
                    if (isFinishing() || isDestroyed()) return;
                    balanceView.setText(summary);
                });
            } catch (Exception e) {
                String reason = AiClient.friendlyError(e);
                runOnUiThread(() -> {
                    busy = false;
                    if (isFinishing() || isDestroyed()) return;
                    balanceView.setText(reason);
                });
            }
        });
    }

    /** Auto-fetch usable models: after saving a provider and when
     *  the user opens the 模型 tab. Display only — the fetched list
     *  is what the user may select from in 添加新模型; already-added
     *  models (and their edited settings) are never overwritten,
     *  removed or reordered by a refresh. */
    private void autoFetchModels() {
        if (fetchingModels || editingProvider == null) return;
        if (fName == null || fBaseUrl == null) return;
        if (fName.getText().toString().trim().isEmpty()
                || fBaseUrl.getText().toString().trim().isEmpty()) {
            setModelFetchStatus("先填好名称和 Base URL，再拉取模型", true);
            return;
        }
        if (!saveProviderForm()) return;
        fetchingModels = true;
        setModelFetchStatus("正在自动拉取可用模型…", false);
        final Provider provider = editingProvider;
        exec.execute(() -> {
            try {
                List<String> fetched = new AiClient(store, provider,
                        modelForClient()).fetchModels();
                runOnUiThread(() -> {
                    fetchingModels = false;
                    if (isFinishing() || isDestroyed()) return;
                    java.text.SimpleDateFormat fmt =
                            new java.text.SimpleDateFormat("HH:mm:ss",
                                    Locale.getDefault());
                    setModelFetchStatus("接口有 " + fetched.size()
                            + " 个可用模型，点「添加新模型」勾选添加；已添加 "
                            + workingModels.size()
                            + " 个不会被刷新覆盖 "
                            + fmt.format(new java.util.Date()), false);
                });
            } catch (Exception e) {
                String reason = AiClient.friendlyError(e);
                runOnUiThread(() -> {
                    fetchingModels = false;
                    if (isFinishing() || isDestroyed()) return;
                    setModelFetchStatus("自动拉取失败：" + reason
                            + "（已保留原模型列表）", true);
                });
            }
        });
    }

    private void setModelFetchStatus(String text, boolean error) {
        if (modelFetchStatus == null) return;
        // No explanatory/status text above the model list (Yue).
        modelFetchStatus.setVisibility(View.GONE);
    }

    private LinearLayout buildProviderModelsTab() {
        LinearLayout pageView = Ui.col(this);
        modelFetchStatus = Ui.text(this, "", 12, Ui.MUTED, false);
        modelFetchStatus.setVisibility(View.GONE);
        LinearLayout.LayoutParams msp = matchWrap();
        msp.bottomMargin = Ui.dp(this, 12);
        msp.setMarginStart(Ui.dp(this, 4));
        pageView.addView(modelFetchStatus, msp);
        modelListView = Ui.col(this);
        pageView.addView(modelListView, matchWrap());
        renderModelRows();
        TextView add = flatButton( "＋ 添加新模型", true);
        add.setOnClickListener(v -> showAddModelsSheet());
        LinearLayout.LayoutParams ap = matchWrap();
        ap.topMargin = Ui.dp(this, 4);
        pageView.addView(add, ap);
        return pageView;
    }

    private LinearLayout buildProviderAdvancedTab() {
        LinearLayout pageView = Ui.col(this);
        LinearLayout box = group();
        TextView protoLabel = Ui.text(this, "接口类型", 12, Ui.MUTED, true);
        LinearLayout.LayoutParams plp = matchWrap();
        plp.topMargin = Ui.dp(this, 12);
        plp.bottomMargin = Ui.dp(this, 6);
        box.addView(protoLabel, plp);
        LinearLayout protoRow = Ui.row(this);
        protoRow.setBackground(Ui.bg(Ui.TRACK, 10, this));
        Ui.addRipple(protoRow, 10);
        protoRow.setPaddingRelative(Ui.dp(this, 12), Ui.dp(this, 10),
                Ui.dp(this, 6), Ui.dp(this, 10));
        protoRow.setClickable(true);
        protocolValue = Ui.text(this, protocolLabel(formProtocol), 14, Ui.TEXT, false);
        protocolValue.setSingleLine(true);
        protocolValue.setEllipsize(android.text.TextUtils.TruncateAt.END);
        protoRow.addView(protocolValue, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ImageView chev = new ImageView(this);
        chev.setImageResource(R.drawable.ic_chevron);
        chev.setColorFilter(Ui.FAINT);
        int cp = Ui.dp(this, 6);
        chev.setPadding(cp, cp, cp, cp);
        protoRow.addView(chev, Ui.lp(Ui.dp(this, 26), Ui.dp(this, 26)));
        protoRow.setOnClickListener(v -> showProtocolMenu(v));
        box.addView(protoRow, matchWrap());

        fProxy = addField(box, "HTTP 代理（可空）", "host:port，如 127.0.0.1:7890",
                safe(editingProvider.proxy),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        fHeaders = addField(box, "自定义 Headers",
                "每行一条，如 X-Custom: value", safe(editingProvider.customHeaders), 0);
        fHeaders.setSingleLine(false);
        fHeaders.setMinLines(2);
        fHeaders.setMaxLines(6);
        fHeaders.setGravity(Gravity.TOP | Gravity.START);
        fBody = addField(box, "自定义 Body（JSON）",
                "如 {\"temperature\":0.7}", safe(editingProvider.customBody), 0);
        fBody.setSingleLine(false);
        fBody.setMinLines(2);
        fBody.setMaxLines(6);
        fBody.setGravity(Gravity.TOP | Gravity.START);
        pageView.addView(box);

        TextView save = flatButton( "保存供应商", true);
        save.setOnClickListener(v -> {
            if (saveProviderForm()) { Ui.notice(this, "已保存"); autoFetchModels(); }
        });
        pageView.addView(save, matchWrap());
        deleteProviderBtn = dangerButton("删除供应商");
        deleteProviderBtn.setOnClickListener(v ->
                confirmDeleteProvider(editingProvider, () -> show("providers", "")));
        LinearLayout.LayoutParams dp = matchWrap();
        dp.topMargin = Ui.dp(this, 12);
        pageView.addView(deleteProviderBtn, dp);
        deleteProviderBtn.setVisibility(providerIsNew ? View.GONE : View.VISIBLE);
        return pageView;
    }

    private void refreshKeyRow() {
        if (fApiKey == null || clearKeyBtn == null) return;
        if (pendingClearKey) {
            fApiKey.setHint(I18n.t(this, "保存后删除已存 Key"));
            clearKeyBtn.setText(I18n.t(this, "撤销删除"));
            clearKeyBtn.setVisibility(View.VISIBLE);
        } else if (providerHasKey) {
            fApiKey.setHint(I18n.t(this, "粘贴你的 API Key"));
            clearKeyBtn.setText(I18n.t(this, "删除已存 Key"));
            clearKeyBtn.setVisibility(View.VISIBLE);
        } else {
            fApiKey.setHint(I18n.t(this, "粘贴你的 API Key"));
            clearKeyBtn.setVisibility(View.GONE);
        }
    }

    private void showProtocolMenu(View anchor) {
        String[][] options = {
                {"OpenAI Chat", "OpenAI Chat", "兼容绝大多数中转与官方接口"},
                {"Anthropic Messages", "Anthropic Messages", "Claude 官方接口格式"},
                {"Gemini", "Gemini", "Google Gemini 的 OpenAI 兼容接口"},
        };
        List<Ui.MenuItem> items = new ArrayList<>();
        for (String[] opt : options) {
            items.add(new Ui.MenuItem(R.drawable.ic_layers, opt[1],
                    opt[0].equals(protocolLabel(formProtocol))
                            ? "当前 · " + opt[2] : opt[2], () -> {
                        String oldDefault = protocolDefaultPath(formProtocol);
                        formProtocol = opt[0];
                        protocolValue.setText(protocolLabel(formProtocol));
                        String path = fChatPath.getText().toString().trim();
                        if (path.isEmpty() || path.equals(oldDefault)) {
                            fChatPath.setText(protocolDefaultPath(formProtocol));
                        }
                        fChatPath.setHint(protocolDefaultPath(formProtocol));
                        subtitleView.setText(I18n.t(this, protocolLabel(formProtocol) + " · 配置只存本机"));
                    }));
        }
        Ui.showMenu(this, anchor, "接口类型", items, false);
    }

    // ---------- Model rows ----------

    /** Unusable stored length (0/missing) means the 1M default,
     *  never a literal 0 window. */
    private static int normalizedContextLength(int tokens) {
        return tokens > 0 ? tokens : 1000000;
    }

    private static String contextLabel(int tokens) {
        int t = normalizedContextLength(tokens);
        if (t >= 1000000) {
            return t % 1000000 == 0 ? (t / 1000000) + "M"
                    : String.format(Locale.US, "%.1fM", t / 1000000.0);
        }
        if (t >= 1000) return (t / 1000) + "K";
        return String.valueOf(t);
    }

    private void addCapabilityTags(LinearLayout row, AiStore.ModelConfig cfg) {
        boolean first = true;
        String[][] caps = {
                {cfg.capChat ? "聊天" : "", ""},
                {cfg.supportsVision() ? "图片" : "", ""},
                {cfg.capTools ? "工具" : "", ""},
                {cfg.capReasoning ? "推理" : "", ""},
        };
        for (String[] cap : caps) {
            if (cap[0].isEmpty()) continue;
            if (!first) row.addView(Ui.spacer(this, 5, 1));
            first = false;
            row.addView(tagView(cap[0], Ui.BLUE_SOFT, Ui.BLUE_DARK));
        }
        if (!first) row.addView(Ui.spacer(this, 5, 1));
        row.addView(tagView(contextLabel(cfg.contextLength), Ui.TRACK, Ui.MUTED));
    }

    private FrameLayout modelTile(String model) {
        FrameLayout tile = new FrameLayout(this);
        tile.setBackground(null);
        String letter = model == null || model.isEmpty() ? "M"
                : model.substring(0, 1).toUpperCase(Locale.US);
        TextView tv = Ui.text(this, letter, 15, Ui.BLUE_DARK, true);
        tv.setGravity(Gravity.CENTER);
        tile.addView(tv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        return tile;
    }

    /** Search + capability-filter match for one fetched
     *  model, using the dialog's lower/inferred caches. */
    private static boolean matchesModel(
            String model, String query,
            java.util.Map<String, String> modelLower,
            java.util.Map<String, AiStore.ModelConfig> modelCfg,
            int activeFilter) {
        if (!query.isEmpty() && !modelLower
                .computeIfAbsent(model, m -> m.toLowerCase(Locale.US))
                .contains(query)) {
            return false;
        }
        // No capability filter (the common search case): the
        // inferred config would be computed and discarded for
        // every model on every keystroke (291 hot-path).
        if (activeFilter == 0) return true;
        AiStore.ModelConfig c = modelCfg.computeIfAbsent(
                model, AiStore::inferModelConfig);
        if (activeFilter == 1 && !c.capChat) return false;
        if (activeFilter == 2 && !c.supportsVision()) return false;
        if (activeFilter == 3 && !c.capTools) return false;
        return activeFilter != 4 || c.capReasoning;
    }

    private void renderModelRows() {
        if (modelListView == null) return;
        modelListView.removeAllViews();
        if (workingModels.isEmpty()) {
            modelListView.addView(Ui.emptyState(this, R.drawable.ic_sparkle,
                    "暂无模型", "点下方「添加新模型」从接口拉取或手动添加。"));
            return;
        }
        String defProviderId = safe(store.defaultProviderId());
        String defModel = safe(store.defaultModel());
        int total = workingModels.size();
        int shown = Math.min(modelRowsShown, total);
        modelCountView = null;
        if (total > MODEL_PAGE_SIZE) {
            modelCountView = Ui.text(this,
                    "共 " + total + " 个模型，已显示 " + shown + " 个",
                    12, Ui.MUTED, false);
            LinearLayout.LayoutParams cp = matchWrap();
            cp.bottomMargin = Ui.dp(this, 8);
            cp.setMarginStart(Ui.dp(this, 4));
            modelListView.addView(modelCountView, cp);
        }
        for (int i = 0; i < shown; i++) {
            String model = workingModels.get(i);
            boolean isDefault = !providerIsNew
                    && safe(editingProvider.id).equals(defProviderId)
                    && model.equals(defModel);
            modelListView.addView(modelDetailRow(model, isDefault));
        }
        modelRowsRendered = shown;
        if (shown < total) addModelMoreButton(total);
    }

    /** Append-only "显示更多": existing rows keep their views
     *  (and scroll position); only the next page is built. */
    private void addModelMoreButton(int total) {
        int shown = modelRowsRendered;
        TextView more = flatButton(
                "显示更多（剩余 " + (total - shown) + " 个）", false);
        more.setOnClickListener(v -> {
            modelListView.removeView(more);
            modelRowsShown += MODEL_PAGE_SIZE;
            String defProviderId = safe(store.defaultProviderId());
            String defModel = safe(store.defaultModel());
            int to = Math.min(modelRowsShown, workingModels.size());
            for (int i = modelRowsRendered; i < to; i++) {
                String model = workingModels.get(i);
                boolean isDefault = !providerIsNew
                        && safe(editingProvider.id).equals(defProviderId)
                        && model.equals(defModel);
                modelListView.addView(modelDetailRow(model, isDefault));
            }
            modelRowsRendered = to;
            if (modelCountView != null) {
                modelCountView.setText(I18n.t(this, "共 " + workingModels.size()
                        + " 个模型，已显示 " + to + " 个"));
            }
            if (to < workingModels.size()) {
                addModelMoreButton(workingModels.size());
            }
        });
        LinearLayout.LayoutParams mp = matchWrap();
        mp.bottomMargin = Ui.dp(this, 12);
        modelListView.addView(more, mp);
    }

    private View modelDetailRow(String model, boolean isDefault) {
        AiStore.ModelConfig cfg = workingConfig(model);
        LinearLayout box = Ui.row(this);
        box.setBackground(null);
        Ui.addRipple(box, 0);
        box.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        box.setClickable(true);
        box.addView(modelTile(model), Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        box.addView(Ui.spacer(this, 10, 1));
        LinearLayout texts = Ui.col(this);
        LinearLayout nameRow = Ui.row(this);
        String display = cfg.displayName == null || cfg.displayName.isEmpty()
                ? model : cfg.displayName;
        TextView name = Ui.text(this, display, 15, Ui.TEXT, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nameRow.addView(name, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (isDefault) {
            nameRow.addView(Ui.spacer(this, 6, 1));
            nameRow.addView(tagView("默认", Ui.BLUE_SOFT, Ui.BLUE_DARK));
        }
        texts.addView(nameRow);
        if (!display.equals(model)) {
            TextView idView = Ui.text(this, model, 12, Ui.MUTED, false);
            idView.setSingleLine(true);
            idView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams ip = matchWrap();
            ip.topMargin = Ui.dp(this, 4);
            texts.addView(idView, ip);
        }
        LinearLayout tagRow = Ui.row(this);
        LinearLayout.LayoutParams tagP = matchWrap();
        tagP.topMargin = Ui.dp(this, 6);
        addCapabilityTags(tagRow, inferredConfigH8(model));
        texts.addView(tagRow, tagP);
        box.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ImageView dots = Ui.iconBtn(this, R.drawable.ic_dots, "模型操作");
        dots.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        dots.setOnClickListener(v -> showModelMenu(v, model, isDefault));
        box.addView(dots);
        box.setOnClickListener(v -> showEditModelSheet(model));
        box.setOnLongClickListener(v -> {
            setDefaultModel(model);
            return true;
        });
        Ui.pressable(box);
        LinearLayout.LayoutParams lp = matchWrap();
        box.setLayoutParams(lp);
        return box;
    }

    private void showModelMenu(View anchor, String model, boolean isDefault) {
        List<Ui.MenuItem> items = new ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_edit, "编辑模型",
                () -> showEditModelSheet(model)));
        if (!isDefault) {
            items.add(new Ui.MenuItem(R.drawable.ic_check, "设为默认",
                    () -> setDefaultModel(model)));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_trash, "删除模型", true, () ->
            confirm("删除模型？",
                    "从这个供应商移除「" + model + "」"
                            + (isDefault
                                    ? "（当前默认，保存后自动切换到第一个模型）"
                                    : "")
                            + "？保存后生效。",
                    "删除", true, () -> {
                        workingModels.remove(model);
                        workingConfigs.remove(model);
                        renderModelRows();
                    })));
        Ui.showMenu(this, anchor, model, items, false);
    }

    // ---------- Add models sheet (multi-select + filter) ----------

    private android.app.Dialog bottomSheet(View content) {
        android.app.Dialog dialog = new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout panel = Ui.col(this);
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(Ui.CARD);
        float sheetR = Ui.dp(this, 24);
        sheetBg.setCornerRadii(new float[]{sheetR, sheetR, sheetR, sheetR,
                0, 0, 0, 0});
        panel.setBackground(sheetBg);
        // Landscape15: top padding 10->2dp because the
        // handle below is now the shared 16dp draggable
        // wrap (was a decorative 4dp bar that looked
        // draggable but did nothing, unlike every other
        // sheet). Header total: 2+16+2=20dp, less than
        // the old 10+4+12=26dp; compact 0+16+0=16dp,
        // same as the old compact trim.
        panel.setPadding(Ui.dp(this, 20), Ui.dp(this, 2),
                Ui.dp(this, 20), Ui.dp(this, 20));
        // Bottom double-line fix: sheet extends into the nav-bar
        // inset with the same colour, no contrasting strip/line.
        Ui.safeBottomOnly(panel);
        View handle = Ui.sheetHandle(this, panel,
                dialog::dismiss, Ui.BORDER, 16);
        LinearLayout.LayoutParams hp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 16));
        hp.bottomMargin = Ui.dp(this, 2);
        panel.addView(handle, hp);
        ScrollView sheetScroll = new ScrollView(this);
        sheetScroll.setVerticalScrollBarEnabled(false);
        sheetScroll.addView(content);
        panel.addView(sheetScroll, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        // Cap re-derived per layout (vc294): rotating with the
        // sheet open kept the old orientation's 82% cap, so a
        // portrait-opened sheet overflowed phone landscape and
        // a landscape one stayed short in portrait. WRAP again
        // when the content fits the new cap.
        Runnable capSheet294 = () -> {
            int capSheetH294 = (int) (Ui.windowHeightPx(this)
                    * 0.82f);
            ViewGroup.LayoutParams lpSheet294 =
                    sheetScroll.getLayoutParams();
            if (lpSheet294 == null) return;
            // Content height, not viewport height: once capped
            // the viewport equals the cap and a viewport test
            // would flip back to WRAP and oscillate.
            int contentH294 = sheetScroll.getChildCount() > 0
                    ? sheetScroll.getChildAt(0).getHeight() : 0;
            int wantSheet294 = contentH294 > capSheetH294
                    ? capSheetH294
                    : ViewGroup.LayoutParams.WRAP_CONTENT;
            if (lpSheet294.height != wantSheet294
                    && sheetScroll.getHeight() > 0) {
                sheetScroll.setLayoutParams(Ui.lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        wantSheet294));
            }
        };
        sheetScroll.post(capSheet294);
        panel.addOnLayoutChangeListener(
                (pv294, pl294, pt294, pr294, pb294,
                        pol294, pot294, por294, pob294) -> {
                    capSheet294.run();
                    if (!dialog.isShowing()) return;
                    android.view.Window win294 =
                            dialog.getWindow();
                    if (win294 == null) return;
                    // 880dp at >=1080dp like Ui/Ai sheets
                    // (297): this sheet alone stayed 720dp.
                    int wantW294 = Math.min(
                            Ui.windowWidthPx(this),
                            Ui.dp(this, Ui.columnCount(this) >= 3
                                    ? 880 : Ui.twoColumn(this)
                                    ? 720 : 560));
                    // Compact-height trim re-derived (297):
                    // handle gap + top padding baked at open
                    // ate short landscape height after
                    // rotating with the sheet up.
                    boolean sheetCompact297 =
                            Ui.isCompactHeight(this);
                    int sheetTop297 = Ui.dp(this,
                            sheetCompact297 ? 0 : 2);
                    if (panel.getPaddingTop() != sheetTop297) {
                        panel.setPadding(panel.getPaddingLeft(),
                                sheetTop297,
                                panel.getPaddingRight(),
                                panel.getPaddingBottom());
                    }
                    ViewGroup.LayoutParams handleLp297 =
                            handle.getLayoutParams();
                    if (handleLp297 instanceof
                            LinearLayout.LayoutParams) {
                        LinearLayout.LayoutParams handleLlp297 =
                                (LinearLayout.LayoutParams)
                                        handleLp297;
                        int handleGap297 = Ui.dp(this,
                                sheetCompact297 ? 0 : 2);
                        if (handleLlp297.bottomMargin
                                != handleGap297) {
                            handleLlp297.bottomMargin =
                                    handleGap297;
                            handle.setLayoutParams(
                                    handleLlp297);
                        }
                    }
                    if (win294.getAttributes().width != wantW294) {
                        win294.setLayout(wantW294,
                                ViewGroup.LayoutParams
                                        .WRAP_CONTENT);
                    }
                });
        dialog.setContentView(panel);
        android.view.Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(0));
            window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            // Tablet cap matches Ui's sheet (720dp, 880dp
            // very wide); window width for split-screen.
            window.setLayout(Math.min(Ui.windowWidthPx(this),
                            Ui.dp(this, Ui.columnCount(this) >= 3
                                    ? 880 : Ui.twoColumn(this)
                                    ? 720 : 560)),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setWindowAnimations(android.R.style.Animation_InputMethod);
            window.setNavigationBarColor(Ui.CARD);
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                window.setNavigationBarDividerColor(Ui.CARD);
            }
        }
        dialog.show();
        return dialog;
    }

    private void showAddModelsSheet() {
        LinearLayout content = Ui.col(this);
        content.addView(Ui.text(this, "添加新模型", 16, Ui.TEXT, true));
        TextView sub = Ui.text(this,
                "下面是接口当前可用的模型，勾选后点添加；已添加的模型不会被刷新覆盖，也可手动输入。",
                12, Ui.MUTED, false);
        LinearLayout.LayoutParams sp = matchWrap();
        sp.topMargin = Ui.dp(this, 4);
        sp.bottomMargin = Ui.dp(this, 12);
        content.addView(sub, sp);

        LinearLayout searchRow = Ui.row(this);
        EditText search = Ui.input(this, "筛选模型名…", "");
        searchRow.addView(search, Ui.lp(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        searchRow.addView(Ui.spacer(this, 8, 1));
        TextView refreshBtn = flatButton( "刷新", false);
        refreshBtn.setContentDescription(I18n.t(this, "重新拉取最新模型列表"));
        searchRow.addView(refreshBtn);
        content.addView(searchRow, matchWrap());
        final TextView fetchStatus = Ui.text(this, "", 12, Ui.MUTED, false);
        LinearLayout.LayoutParams fsp = matchWrap();
        fsp.topMargin = Ui.dp(this, 8);
        content.addView(fetchStatus, fsp);
        LinearLayout filterRow = Ui.row(this);
        String[] filters = {"全部", "聊天", "视觉", "工具", "推理"};
        final int[] activeFilter = {0};
        TextView[] filterViews = new TextView[filters.length];
        LinearLayout.LayoutParams frp = matchWrap();
        frp.topMargin = Ui.dp(this, 12);
        frp.bottomMargin = Ui.dp(this, 8);
        content.addView(Ui.capped(this, filterRow, 640), frp);
        LinearLayout selectRow = Ui.row(this);
        LinearLayout.LayoutParams srp = matchWrap();
        srp.bottomMargin = Ui.dp(this, 4);
        content.addView(selectRow, srp);

        LinearLayout rows = Ui.col(this);
        ScrollView rowsScroll = new ScrollView(this);
        rowsScroll.setVerticalScrollBarEnabled(false);
        rowsScroll.addView(rows);
        rowsScroll.setLayoutParams(Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.min(Ui.dp(this, 300),
                        (int) (Ui.windowHeightPx(this) * 0.38f))));
        content.addView(rowsScroll);

        final List<String> available = new ArrayList<>();
        final java.util.Set<String> selected = new java.util.HashSet<>();
        // Per-model lowercased id + inferred capability,
        // cached for this dialog: renderRows scans the whole
        // fetched list (can be 1000+ models) on every
        // debounced search keystroke / filter tap, and used
        // to re-lowercase and re-infer every model each time
        // even for rows past the shown page. inferModelConfig
        // is a pure function of the model id.
        final java.util.Map<String, String> modelLower =
                new java.util.HashMap<>();
        final java.util.Map<String, AiStore.ModelConfig> modelCfg =
                new java.util.HashMap<>();
        final TextView[] confirmRef = new TextView[1];
        final int[] rowsShown = {MODEL_PAGE_SIZE};
        Runnable renderRows = () -> {
            rows.removeAllViews();
            String query = search.getText().toString().trim()
                    .toLowerCase(Locale.US);
            java.util.Set<String> workingSet =
                    new java.util.HashSet<>(workingModels);
            int matched = 0;
            int shown = 0;
            java.util.List<View> modelRows297 =
                    new java.util.ArrayList<>();
            for (String model : available) {
                if (!query.isEmpty() && !modelLower
                        .computeIfAbsent(model,
                                m -> m.toLowerCase(Locale.US))
                        .contains(query)) continue;
                if (activeFilter[0] != 0) {
                    // Skipped entirely with no capability filter
                    // (291 hot-path, same as matchesModel).
                    AiStore.ModelConfig cfg = modelCfg
                            .computeIfAbsent(model,
                                    AiStore::inferModelConfig);
                    if (activeFilter[0] == 1 && !cfg.capChat) continue;
                    if (activeFilter[0] == 2
                            && !cfg.supportsVision()) continue;
                    if (activeFilter[0] == 3 && !cfg.capTools) continue;
                    if (activeFilter[0] == 4
                            && !cfg.capReasoning) continue;
                }
                matched++;
                if (shown >= rowsShown[0]) continue;
                shown++;
                boolean already = workingSet.contains(model);
                boolean checked = already || selected.contains(model);
                LinearLayout row = Ui.row(this);
                row.setPadding(Ui.dp(this, 4), Ui.dp(this, 8),
                        Ui.dp(this, 4), Ui.dp(this, 8));
                row.setMinimumHeight(Ui.dp(this, 46));
                Ui.addRipple(row, 8);
                row.setClickable(!already);
                ImageView box = new ImageView(this);
                box.setImageResource(checked
                        ? R.drawable.ic_checkbox : R.drawable.ic_square);
                box.setColorFilter(checked ? Ui.BLUE : Ui.FAINT);
                int boxPad = Ui.dp(this, 5);
                box.setPadding(boxPad, boxPad, boxPad, boxPad);
                row.addView(box, Ui.lp(Ui.dp(this, 32), Ui.dp(this, 32)));
                LinearLayout texts = Ui.col(this);
                TextView name = Ui.text(this, model, 14,
                        already ? Ui.MUTED : Ui.TEXT, false);
                name.setSingleLine(true);
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                // Landscape21: paired/tripled cells ellipsized
                // the model being ticked, full name nowhere;
                // long-press the row (tap still ticks).
                name.setContentDescription(model);
                row.setOnLongClickListener(v -> {
                    if (!Ui.isTruncated(name)) return false;
                    Ui.showInfoDialog(this, "完整模型名", model);
                    return true;
                });
                texts.addView(name);
                LinearLayout tagRow = Ui.row(this);
                LinearLayout.LayoutParams tagP = matchWrap();
                tagP.topMargin = Ui.dp(this, 4);
                // Reuse the dialog's inferred-config cache
                // (306 hot-path8): this row re-inferred on
                // every search keystroke even when the
                // capability filter had just computed it.
                addCapabilityTags(tagRow, modelCfg
                        .computeIfAbsent(model,
                                AiStore::inferModelConfig));
                if (already) {
                    tagRow.addView(Ui.spacer(this, 5, 1));
                    tagRow.addView(tagView("已添加", Ui.TRACK, Ui.MUTED));
                }
                texts.addView(tagRow, tagP);
                row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                if (!already) {
                    final ImageView boxRef = box;
                    row.setOnClickListener(v -> {
                        boolean nowChecked;
                        if (selected.contains(model)) {
                            selected.remove(model);
                            nowChecked = false;
                        } else {
                            selected.add(model);
                            nowChecked = true;
                        }
                        boxRef.setImageResource(nowChecked
                                ? R.drawable.ic_checkbox
                                : R.drawable.ic_square);
                        boxRef.setColorFilter(nowChecked ? Ui.BLUE : Ui.FAINT);
                        if (confirmRef[0] != null) {
                            confirmRef[0].setText(I18n.t(this, selected.isEmpty()
                                    ? "完成"
                                    : "添加 " + selected.size() + " 个模型"));
                        }
                    });
                }
                modelRows297.add(row);
            }
            // Model rows pair/triple in the 720/880dp sheet
            // (297): one stretched column scrolled in
            // landscape with the checkbox far from the name.
            if (!modelRows297.isEmpty()) {
                Ui.addRows(rows, modelRows297,
                        Ui.columnCount(this));
            }
            if (shown == 0) {
                TextView empty = Ui.text(this,
                        available.isEmpty() ? "暂无可用模型，看上方状态或手动输入"
                                : "没有符合筛选的模型",
                        13, Ui.MUTED, false);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(0, Ui.dp(this, 24), 0, Ui.dp(this, 24));
                rows.addView(empty, matchWrap());
            } else if (matched > shown) {
                TextView more = flatButton(
                        "显示更多（已显示 " + shown + " / " + matched + "）",
                        false);
                more.setOnClickListener(v -> {
                    rowsShown[0] += MODEL_PAGE_SIZE;
                    renderRowsHolder[0].run();
                });
                LinearLayout.LayoutParams mp = matchWrap();
                mp.topMargin = Ui.dp(this, 8);
                rows.addView(more, mp);
            }
        };
        renderRowsHolder[0] = renderRows;
        // 全选 / 取消全选 over the current filter+search
        // result; matching itself is matchesModel() below,
        // called with the query computed once per tap.
        Runnable syncConfirm = () -> {
            if (confirmRef[0] != null) {
                confirmRef[0].setText(I18n.t(this, selected.isEmpty()
                        ? "完成" : "添加 " + selected.size() + " 个模型"));
            }
        };
        ImageView selectAllIcon = new ImageView(this);
        selectAllIcon.setImageResource(R.drawable.ic_select_all);
        selectAllIcon.setColorFilter(Ui.TEXT);
        // Landscape19: the icon beside 全选 was a dead zone
        // (28dp, no listener; the row itself is not
        // clickable). 44dp target, same 20dp glyph, forwards
        // to the 全选 action once it exists below.
        int saiPad = Ui.dp(this, 12);
        selectAllIcon.setPadding(saiPad, saiPad, saiPad, saiPad);
        selectAllIcon.setContentDescription(I18n.t(this, "全选"));
        selectRow.addView(selectAllIcon, Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        TextView selectAll = Ui.text(this, "全选", 13, Ui.BLUE_DARK, true);
        selectAll.setMinimumHeight(Ui.dp(this, 44));
        // Landscape21: width under the 44dp floor.
        selectAll.setMinimumWidth(Ui.dp(this, 44));
        selectAll.setGravity(Gravity.CENTER);
        selectAll.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
        Ui.addRipple(selectAll, Ui.R_SELECT);
        selectAll.setClickable(true);
        selectAll.setOnClickListener(v -> {
            // Query + working set once, not per model: the
            // old predicate re-read/trimmed/lowercased the
            // search box and linear-scanned workingModels
            // for every fetched model.
            String q = search.getText().toString().trim()
                    .toLowerCase(Locale.US);
            java.util.Set<String> workingSet =
                    new java.util.HashSet<>(workingModels);
            for (String model : available) {
                if (!workingSet.contains(model) && matchesModel(
                        model, q, modelLower, modelCfg,
                        activeFilter[0])) {
                    selected.add(model);
                }
            }
            syncConfirm.run();
            renderRows.run();
        });
        selectAllIcon.setClickable(true);
        Ui.addRipple(selectAllIcon, Ui.R_SELECT);
        selectAllIcon.setOnClickListener(
                v -> selectAll.performClick());
        selectRow.addView(selectAll);
        TextView selectNone = Ui.text(this, "取消全选", 13, Ui.MUTED, false);
        selectNone.setMinimumHeight(Ui.dp(this, 44));
        selectNone.setGravity(Gravity.CENTER);
        selectNone.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
        Ui.addRipple(selectNone, Ui.R_SELECT);
        selectNone.setClickable(true);
        selectNone.setOnClickListener(v -> {
            selected.clear();
            syncConfirm.run();
            renderRows.run();
        });
        selectRow.addView(selectNone);
        TextView addedNote = Ui.text(this, "已添加的保持不变", 12, Ui.FAINT, false);
        addedNote.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams anp = Ui.lp(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        anp.setMarginStart(Ui.dp(this, 8));
        selectRow.addView(addedNote, anp);
        for (int i = 0; i < filters.length; i++) {
            final int index = i;
            TextView chip = Ui.chip(this, filters[i], i == 0);
            chip.setOnClickListener(v -> {
                activeFilter[0] = index;
                for (int j = 0; j < filterViews.length; j++) {
                    boolean active = j == index;
                    filterViews[j].setTextColor(active ? Ui.TEXT : Ui.MUTED);
                    filterViews[j].setTypeface(active
                            ? android.graphics.Typeface.DEFAULT_BOLD
                            : android.graphics.Typeface.DEFAULT);
                    filterViews[j].setBackground(active
                            ? Ui.selectionBg(this) : null);
                }
                rowsShown[0] = MODEL_PAGE_SIZE;
                renderRows.run();
            });
            filterViews[i] = chip;
            LinearLayout.LayoutParams chipP = Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) chipP.setMarginStart(Ui.dp(this, 4));
            filterRow.addView(chip, chipP);
        }
        final android.os.Handler searchHandler =
                new android.os.Handler(android.os.Looper.getMainLooper());
        // Reused debounce task (293 hot-path): a fresh lambda
        // + holder write per keystroke in the model search.
        final Runnable pendingSearch = () -> {
            // Sheet debounce outliving the page (back within
            // 200ms) rebuilt a thousand-model list on a
            // destroyed activity.
            if (isFinishing() || isDestroyed()) return;
            rowsShown[0] = MODEL_PAGE_SIZE;
            renderRows.run();
        };
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void afterTextChanged(android.text.Editable e) {
                // Debounce: typing in a thousand-model list must not
                // re-render on every keystroke.
                searchHandler.removeCallbacks(pendingSearch);
                searchHandler.postDelayed(pendingSearch, 200);
            }
        });
        renderRows.run();
        // Rotation with the sheet open (297): model columns
        // and the list height were baked at open, so a
        // portrait-opened sheet kept one column + a 300dp
        // list pushing manual input/buttons below the fold
        // in landscape. Re-render only on a column flip.
        final int[] modelColsState297 = {Ui.columnCount(this)};
        content.addOnLayoutChangeListener(
                (modelV297, modelL297, modelT297, modelR297,
                        modelB297, modelOl297, modelOt297,
                        modelOr297, modelOb297) -> {
                    int modelColsWant297 =
                            Ui.columnCount(this);
                    if (modelColsWant297
                            != modelColsState297[0]) {
                        modelColsState297[0] =
                                modelColsWant297;
                        content.post(renderRows);
                    }
                    int rowsWantH297 = Math.min(
                            Ui.dp(this, 300),
                            (int) (Ui.windowHeightPx(this)
                                    * 0.38f));
                    ViewGroup.LayoutParams rowsLp297 =
                            rowsScroll.getLayoutParams();
                    if (rowsLp297 != null
                            && Math.abs(rowsLp297.height
                                    - rowsWantH297)
                                    > Ui.dp(this, 2)) {
                        rowsScroll.setLayoutParams(Ui.lp(
                                ViewGroup.LayoutParams
                                        .MATCH_PARENT,
                                rowsWantH297));
                    }
                });

        LinearLayout manualRow = Ui.row(this);
        LinearLayout.LayoutParams mrp = matchWrap();
        mrp.topMargin = Ui.dp(this, 12);
        EditText manual = Ui.input(this, "手动输入模型名", "");
        manualRow.addView(manual, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        manualRow.addView(Ui.spacer(this, 8, 1));
        TextView manualAdd = flatButton( "加入", false);
        manualAdd.setOnClickListener(v -> {
            String model = manual.getText().toString().trim();
            if (model.isEmpty()) return;
            if (!available.contains(model)) available.add(0, model);
            if (!workingModels.contains(model)) selected.add(model);
            manual.setText("");
            if (confirmRef[0] != null) {
                confirmRef[0].setText(I18n.t(this, selected.isEmpty() ? "完成"
                        : "添加 " + selected.size() + " 个模型"));
            }
            rowsShown[0] = MODEL_PAGE_SIZE;
            renderRows.run();
        });
        manualRow.addView(manualAdd);
        content.addView(manualRow, mrp);

        LinearLayout btnRow = Ui.row(this);
        LinearLayout.LayoutParams brp = matchWrap();
        brp.topMargin = Ui.dp(this, 16);
        final android.app.Dialog[] dialogRef = new android.app.Dialog[1];
        TextView cancel = flatButton( "取消", false);
        cancel.setOnClickListener(v -> {
            if (dialogRef[0] != null) dialogRef[0].dismiss();
        });
        btnRow.addView(cancel, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        btnRow.addView(Ui.spacer(this, 10, 1));
        TextView confirm = flatButton( "完成", true);
        confirmRef[0] = confirm;
        confirm.setOnClickListener(v -> {
            if (!selected.isEmpty()) {
                java.util.Set<String> workingSet =
                        new java.util.HashSet<>(workingModels);
                int added = 0;
                for (String model : selected) {
                    if (workingSet.add(model)) {
                        workingModels.add(model);
                        added++;
                    }
                }
                renderModelRows();
                setModelFetchStatus("已添加 " + workingModels.size()
                        + " 个模型，不会被刷新覆盖", false);
                if (saveProviderForm()) {
                    Ui.notice(this, "已添加 " + added + " 个模型");
                } else {
                    Ui.notice(this, "已添加 " + added + " 个模型，点保存生效");
                }
            }
            if (dialogRef[0] != null) dialogRef[0].dismiss();
        });
        btnRow.addView(confirm, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        content.addView(Ui.capped(this, btnRow, 560), brp);
        dialogRef[0] = bottomSheet(content);

        // Fetch models fresh every time (no cache): saves the form
        // first so the current Base URL / Key are queried. The
        // fetched list only fills the selectable display; added
        // models and ticked selections survive every refresh.
        final Runnable[] fetchRef = new Runnable[1];
        fetchRef[0] = () -> {
            if (!saveProviderForm()) {
                fetchStatus.setText(I18n.t(this, "先把供应商配置填好再拉取"));
                return;
            }
            final Provider provider = editingProvider;
            fetchStatus.setText(I18n.t(this, "正在拉取并核实可用模型…"));
            refreshBtn.setEnabled(false);
            refreshBtn.setAlpha(0.5f);
            exec.execute(() -> {
                try {
                    List<String> fetched = new AiClient(store, provider,
                            modelForClient()).fetchModels();
                    runOnUiThread(() -> {
                        refreshBtn.setEnabled(true);
                        refreshBtn.setAlpha(1f);
                        if (isFinishing() || isDestroyed()) return;
                        available.clear();
                        // HashSet dedup (290 hot-path): gateways
                        // can list thousands of models and
                        // List.contains made this O(n^2) on the
                        // UI thread. Order is unchanged.
                        java.util.HashSet<String> seenModels =
                                new java.util.HashSet<>();
                        for (String m : fetched) {
                            if (seenModels.add(m)) available.add(m);
                        }
                        // Already-added models stay visible (ticked)
                        // even if the gateway no longer returns them.
                        for (String m : workingModels) {
                            if (seenModels.add(m)) available.add(m);
                        }
                        rowsShown[0] = MODEL_PAGE_SIZE;
                        java.text.SimpleDateFormat fmt =
                                new java.text.SimpleDateFormat("HH:mm:ss",
                                        Locale.getDefault());
                        fetchStatus.setTextColor(Ui.MUTED);
                        fetchStatus.setText(I18n.t(this, "接口可用 " + fetched.size()
                                + " 个，勾选添加；已添加 "
                                + workingModels.size() + " 个 "
                                + fmt.format(new java.util.Date())));
                        renderRows.run();
                    });
                } catch (Exception e) {
                    String reason = AiClient.friendlyError(e);
                    runOnUiThread(() -> {
                        refreshBtn.setEnabled(true);
                        refreshBtn.setAlpha(1f);
                        if (isFinishing() || isDestroyed()) return;
                        fetchStatus.setText(I18n.t(this, "拉取失败：" + reason
                                + "（已添加模型不受影响，可点刷新重试）"));
                        fetchStatus.setTextColor(Ui.RED);
                        Ui.notice(this, "拉取模型失败：" + reason);
                        renderRows.run();
                    });
                }
            });
        };
        refreshBtn.setOnClickListener(v -> {
            fetchStatus.setTextColor(Ui.MUTED);
            fetchRef[0].run();
        });
        fetchRef[0].run();
    }

    private final Runnable[] renderRowsHolder = new Runnable[1];

    // ---------- Edit model sheet: 基本设置 / 高级设置 / 内置工具 ----------

    private void showEditModelSheet(String model) {
        AiStore.ModelConfig cfg = workingConfig(model).copy();
        LinearLayout content = Ui.col(this);
        content.addView(Ui.text(this, "编辑模型", 16, Ui.TEXT, true));
        TextView sub = Ui.text(this, model, 12, Ui.MUTED, false);
        LinearLayout.LayoutParams sp = matchWrap();
        sp.topMargin = Ui.dp(this, 4);
        sp.bottomMargin = Ui.dp(this, 12);
        content.addView(sub, sp);

        LinearLayout tabBar = Ui.row(this);
        tabBar.setBackground(null);
        tabBar.setPadding(Ui.dp(this, 4), Ui.dp(this, 4),
                Ui.dp(this, 4), Ui.dp(this, 4));
        String[] tabNames = {"基本设置", "高级设置", "内置工具"};
        TextView[] tabViews = new TextView[3];
        LinearLayout[] pages = new LinearLayout[3];
        for (int i = 0; i < 3; i++) {
            final int index = i;
            TextView tab = Ui.text(this, tabNames[i], 13, Ui.MUTED, true);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
            tab.setMinHeight(Ui.dp(this, 44));
            tab.setClickable(true);
            tab.setOnClickListener(v -> {
                for (int j = 0; j < 3; j++) {
                    boolean active = j == index;
                    tabViews[j].setTextColor(active ? Ui.TEXT : Ui.MUTED);
                    tabViews[j].setBackground(active ? Ui.tabUnderline(this) : null);
                    if (active) Ui.smoothShow(pages[j]); else pages[j].setVisibility(View.GONE);
                }
            });
            tabViews[i] = tab;
            tabBar.addView(tab, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        content.addView(Ui.capped(this, tabBar, 560), matchWrap());

        // Basic
        LinearLayout basic = Ui.col(this);
        EditText displayName = addField(basic, "名称（显示名）", model,
                safe(cfg.displayName), 0);
        basic.addView(fieldLabel("类型"));
        LinearLayout typeRow = Ui.row(this);
        String[] types = {"chat", "embedding", "image"};
        String[] typeLabels = {"聊天", "嵌入", "图片"};
        TextView[] typeViews = new TextView[types.length];
        final String[] typeSel = {cfg.type == null ? "chat" : cfg.type};
        for (int i = 0; i < types.length; i++) {
            final int index = i;
            TextView chip = Ui.chip(this, typeLabels[i], types[i].equals(typeSel[0]));
            chip.setOnClickListener(v -> {
                typeSel[0] = types[index];
                restyleChips(typeViews, index);
            });
            typeViews[i] = chip;
            LinearLayout.LayoutParams chipP = Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) chipP.setMarginStart(Ui.dp(this, 4));
            typeRow.addView(chip, chipP);
        }
        basic.addView(Ui.capped(this, typeRow, 560), matchWrap());
        basic.addView(fieldLabel("输入模态"));
        LinearLayout inRow = Ui.row(this);
        java.util.Set<String> inSel = new java.util.HashSet<>(cfg.inputModalities);
        addModalityChips(inRow, inSel);
        basic.addView(Ui.capped(this, inRow, 560), matchWrap());
        basic.addView(fieldLabel("输出模态"));
        LinearLayout outRow = Ui.row(this);
        java.util.Set<String> outSel = new java.util.HashSet<>(cfg.outputModalities);
        addModalityChips(outRow, outSel);
        basic.addView(Ui.capped(this, outRow, 560), matchWrap());
        basic.addView(fieldLabel("能力"));
        final boolean[] caps = {cfg.capChat, cfg.supportsVision(), cfg.capTools,
                cfg.capReasoning};
        String[] capLabels = {"聊天", "视觉（图片理解）", "工具调用", "推理"};
        for (int i = 0; i < capLabels.length; i++) {
            final int index = i;
            basic.addView(switchRow(capLabels[i], null, caps[i],
                    checked -> caps[index] = checked));
            if (i < capLabels.length - 1) basic.addView(Ui.divider(this));
        }
        basic.addView(fieldLabel("上下文长度"));
        LinearLayout ctxRow = Ui.row(this);
        int[] ctxValues = {128000, 200000, 1000000, 0};
        String[] ctxLabels = {"128K", "200K", "1M", "自定义"};
        TextView[] ctxViews = new TextView[4];
        int storedContext = normalizedContextLength(cfg.contextLength);
        final int[] ctxSel = {storedContext};
        int ctxIndex = storedContext == 128000 ? 0
                : storedContext == 200000 ? 1
                : storedContext == 1000000 ? 2 : 3;
        EditText ctxCustom = Ui.input(this, "如 256000",
                String.valueOf(storedContext));
        ctxCustom.setInputType(InputType.TYPE_CLASS_NUMBER);
        ctxCustom.setVisibility(ctxIndex == 3 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < 4; i++) {
            final int index = i;
            TextView chip = Ui.chip(this, ctxLabels[i], i == ctxIndex);
            chip.setOnClickListener(v -> {
                restyleChips(ctxViews, index);
                ctxCustom.setVisibility(index == 3 ? View.VISIBLE : View.GONE);
                if (index < 3) ctxSel[0] = ctxValues[index];
            });
            ctxViews[i] = chip;
            LinearLayout.LayoutParams chipP = Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) chipP.setMarginStart(Ui.dp(this, 4));
            ctxRow.addView(chip, chipP);
        }
        basic.addView(Ui.capped(this, ctxRow, 560), matchWrap());
        LinearLayout.LayoutParams ccp = matchWrap();
        ccp.topMargin = Ui.dp(this, 8);
        basic.addView(ctxCustom, ccp);
        pages[0] = basic;

        // Advanced
        LinearLayout advanced = Ui.col(this);
        EditText override = addField(advanced, "提供商重写（Base URL，可空）",
                "只对这个模型生效", safe(cfg.baseUrlOverride),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText mHeaders = addField(advanced, "自定义 Headers",
                "每行一条，如 X-Custom: value", safe(cfg.customHeaders), 0);
        mHeaders.setSingleLine(false);
        mHeaders.setMinLines(2);
        mHeaders.setMaxLines(5);
        mHeaders.setGravity(Gravity.TOP | Gravity.START);
        EditText mBody = addField(advanced, "自定义 Body（JSON）",
                "如 {\"temperature\":0.7}", safe(cfg.customBody), 0);
        mBody.setSingleLine(false);
        mBody.setMinLines(2);
        mBody.setMaxLines(5);
        mBody.setGravity(Gravity.TOP | Gravity.START);
        pages[1] = advanced;

        // Built-in tools
        LinearLayout toolsPage = Ui.col(this);
        final boolean[] builtinOn = {cfg.builtinTools};
        toolsPage.addView(switchRow("允许内置工具",
                "关闭后用这个模型聊天不提供 PyNova 内置工具",
                cfg.builtinTools, checked -> builtinOn[0] = checked));
        toolsPage.addView(Ui.divider(this));
        int enabledTools = 0;
        for (String[] tool : BuiltinTools.CATALOG) {
            if (store.builtinToolEnabled(tool[0])) enabledTools++;
        }
        TextView toolsNote = Ui.text(this,
                "共 " + BuiltinTools.CATALOG.length + " 个内置工具，已开启 "
                        + enabledTools + " 个（在 MCP 服务器页逐个开关）。",
                13, Ui.MUTED, false);
        toolsNote.setLineSpacing(0, 1.4f);
        LinearLayout.LayoutParams tnp = matchWrap();
        tnp.topMargin = Ui.dp(this, 12);
        toolsPage.addView(toolsNote, tnp);
        pages[2] = toolsPage;

        ScrollView pagesScroll = new ScrollView(this);
        pagesScroll.setVerticalScrollBarEnabled(false);
        FrameLayout pagesFrame = new FrameLayout(this);
        for (int i = 0; i < 3; i++) {
            pages[i].setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            pagesFrame.addView(pages[i], new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        tabViews[0].setTextColor(Ui.TEXT);
        tabViews[0].setBackground(Ui.tabUnderline(this));
        pagesScroll.addView(pagesFrame);
        // Page height follows the window (296 landscape
        // audit): fixed 380dp/46% nested-scrolled in phone
        // landscape and left tablet dialogs half empty.
        LinearLayout.LayoutParams psp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.isCompactHeight(this)
                        ? Math.min(Ui.dp(this, 200),
                                (int) (Ui.windowHeightPx(this)
                                        * 0.5f))
                        : Math.min(Ui.dp(this, 520),
                                (int) (Ui.windowHeightPx(this)
                                        * 0.58f)));
        psp.topMargin = Ui.dp(this, 8);
        content.addView(pagesScroll, psp);

        LinearLayout btnRow = Ui.row(this);
        LinearLayout.LayoutParams brp = matchWrap();
        brp.topMargin = Ui.dp(this, 16);
        final android.app.Dialog[] dialogRef = new android.app.Dialog[1];
        TextView cancel = flatButton( "取消", false);
        cancel.setOnClickListener(v -> {
            if (dialogRef[0] != null) dialogRef[0].dismiss();
        });
        btnRow.addView(cancel, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        btnRow.addView(Ui.spacer(this, 10, 1));
        TextView saveBtn = flatButton( "保存", true);
        saveBtn.setOnClickListener(v -> {
            String body = mBody.getText().toString().trim();
            if (!body.isEmpty() && !validJsonObject(body)) {
                Ui.notice(this, "自定义 Body 不是合法 JSON 对象");
                return;
            }
            cfg.displayName = displayName.getText().toString().trim();
            cfg.type = typeSel[0];
            cfg.inputModalities = new ArrayList<>(inSel);
            if (cfg.inputModalities.isEmpty()) cfg.inputModalities.add("text");
            cfg.outputModalities = new ArrayList<>(outSel);
            if (cfg.outputModalities.isEmpty()) cfg.outputModalities.add("text");
            cfg.capChat = caps[0];
            cfg.capVision = caps[1] || inSel.contains("image");
            if (cfg.capVision && !cfg.inputModalities.contains("image")) {
                cfg.inputModalities.add("image");
            }
            cfg.normalizeModalities();
            cfg.capTools = caps[2];
            cfg.capReasoning = caps[3];
            if (ctxCustom.getVisibility() == View.VISIBLE) {
                try {
                    int v2 = Integer.parseInt(ctxCustom.getText().toString().trim());
                    if (v2 > 0) ctxSel[0] = v2;
                } catch (Exception ignored) {
                }
            }
            cfg.contextLength = normalizedContextLength(ctxSel[0]);
            cfg.baseUrlOverride = override.getText().toString().trim();
            cfg.customHeaders = mHeaders.getText().toString().trim();
            cfg.customBody = body;
            cfg.builtinTools = builtinOn[0];
            workingConfigs.put(model, cfg);
            renderModelRows();
            // Persist now, not only on the top 保存: leaving the
            // page must not revert modality/caps/context edits.
            if (saveProviderForm()) {
                Ui.notice(this, "模型设置已保存");
            } else {
                Ui.notice(this, "模型设置已更新，点保存生效");
            }
            if (dialogRef[0] != null) dialogRef[0].dismiss();
        });
        btnRow.addView(saveBtn, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        content.addView(Ui.capped(this, btnRow, 560), brp);
        dialogRef[0] = bottomSheet(content);
    }

    private TextView fieldLabel(String label) {
        TextView tv = Ui.text(this, label, 12, Ui.MUTED, true);
        LinearLayout.LayoutParams lp = matchWrap();
        lp.topMargin = Ui.dp(this, 12);
        lp.bottomMargin = Ui.dp(this, 6);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void restyleChips(TextView[] views, int activeIndex) {
        for (int i = 0; i < views.length; i++) {
            boolean active = i == activeIndex;
            views[i].setTextColor(active ? Ui.TEXT : Ui.MUTED);
            views[i].setTypeface(active
                    ? android.graphics.Typeface.DEFAULT_BOLD
                    : android.graphics.Typeface.DEFAULT);
            views[i].setBackground(active
                    ? Ui.selectionBg(this) : null);
        }
    }

    private void addModalityChips(LinearLayout row, java.util.Set<String> selected) {
        String[][] modalities = {{"text", "文本"}, {"image", "图片"}};
        for (int i = 0; i < modalities.length; i++) {
            String key = modalities[i][0];
            TextView chip = Ui.chip(this, modalities[i][1], selected.contains(key));
            chip.setOnClickListener(v -> {
                boolean now = !selected.contains(key);
                if (now) selected.add(key);
                else selected.remove(key);
                chip.setTextColor(now ? Ui.TEXT : Ui.MUTED);
                chip.setTypeface(now
                        ? android.graphics.Typeface.DEFAULT_BOLD
                        : android.graphics.Typeface.DEFAULT);
                chip.setBackground(now
                        ? Ui.selectionBg(this) : null);
            });
            LinearLayout.LayoutParams chipP = Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) chipP.setMarginStart(Ui.dp(this, 4));
            row.addView(chip, chipP);
        }
    }

    private static boolean validJsonObject(String raw) {
        try {
            new JSONObject(raw);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Validate + persist the provider form. Returns false with a toast. */
    private boolean saveProviderForm() {
        String name = fName.getText().toString().trim();
        String baseUrl = fBaseUrl.getText().toString().trim();
        String proxy = fProxy.getText().toString().trim();
        String chatPath = fChatPath.getText().toString().trim();
        String customBody = fBody.getText().toString().trim();
        if (name.isEmpty()) {
            Ui.notice(this, "先填供应商名称");
            switchProviderTab(0, true);
            fName.requestFocus();
            return false;
        }
        if (baseUrl.isEmpty()) {
            Ui.notice(this, "先填 Base URL");
            switchProviderTab(0, true);
            fBaseUrl.requestFocus();
            return false;
        }
        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
            Ui.notice(this, "Base URL 要以 http:// 或 https:// 开头");
            switchProviderTab(0, true);
            fBaseUrl.requestFocus();
            return false;
        }
        if (!proxy.isEmpty() && !validProxy(proxy)) {
            Ui.notice(this, "代理格式不对，应为 host:port，如 127.0.0.1:7890");
            switchProviderTab(2, true);
            fProxy.requestFocus();
            return false;
        }
        if (!customBody.isEmpty() && !validJsonObject(customBody)) {
            Ui.notice(this, "自定义 Body 不是合法 JSON 对象");
            switchProviderTab(2, true);
            fBody.requestFocus();
            return false;
        }
        // Model baseUrlOverride: scheme required, and the provider
        // key is sent to the override host, so cleartext warns too.
        for (AiStore.ModelConfig mc : workingConfigs.values()) {
            String ov = safe(mc.baseUrlOverride).trim();
            if (ov.isEmpty()) continue;
            if (!ov.startsWith("http://") && !ov.startsWith("https://")) {
                Ui.notice(this, "模型 Base URL 覆盖要以 http:// 或 https:// 开头");
                return false;
            }
            if (cleartextBlocked(ov, true, () -> {
                if (saveProviderForm()) Ui.notice(this, "已保存");
            })) return false;
        }
        boolean hasSecret = !fApiKey.getText().toString().trim().isEmpty()
                || providerHasKey
                || !fHeaders.getText().toString().trim().isEmpty();
        if (cleartextBlocked(baseUrl, hasSecret, () -> {
            if (saveProviderForm()) Ui.notice(this, "已保存");
        })) return false;
        if (chatPath.isEmpty()) chatPath = protocolDefaultPath(formProtocol);
        editingProvider.name = name;
        editingProvider.baseUrl = baseUrl;
        editingProvider.proxy = proxy;
        editingProvider.protocol = formProtocol;
        editingProvider.chatPath = chatPath;
        editingProvider.enabled = formEnabled;
        editingProvider.responseApi = formResponseApi;
        editingProvider.passReasoning = formPassReasoning;
        editingProvider.customHeaders = fHeaders.getText().toString().trim();
        editingProvider.customBody = customBody;
        editingProvider.models = new ArrayList<>(workingModels);
        editingProvider.modelConfigs = new java.util.LinkedHashMap<>();
        java.util.Set<String> workingSet =
                new java.util.HashSet<>(workingModels);
        for (java.util.Map.Entry<String, AiStore.ModelConfig> e
                : workingConfigs.entrySet()) {
            if (workingSet.contains(e.getKey())) {
                AiStore.ModelConfig copy = e.getValue().copy();
                copy.contextLength =
                        normalizedContextLength(copy.contextLength);
                editingProvider.modelConfigs.put(e.getKey(), copy);
            }
        }
        String keyInput = fApiKey.getText().toString().trim();
        String keyArg = pendingClearKey ? "" : (keyInput.isEmpty() ? null : keyInput);
        boolean keySaved = store.saveProvider(editingProvider, keyArg);
        if (!keySaved) Ui.notice(this, "供应商已保存，但 API Key 加密保存失败，请重新填写");
        if (safe(editingProvider.id).isEmpty()) {
            for (Provider p : store.providers()) {
                if (name.equals(safe(p.name)) && baseUrl.equals(safe(p.baseUrl))) {
                    editingProvider = p;
                }
            }
        }
        providerIsNew = safe(editingProvider.id).isEmpty();
        pageId = safe(editingProvider.id);
        providerHasKey = !apiKeyOf(editingProvider).isEmpty();
        pendingClearKey = false;
        fApiKey.setText(apiKeyOf(editingProvider));
        refreshKeyRow();
        if (deleteProviderBtn != null && !providerIsNew) {
            deleteProviderBtn.setVisibility(View.VISIBLE);
        }
        titleView.setText(safe(editingProvider.name));
        // A default model that is no longer in this provider's list
        // (deleted by hand) must not linger and 404 on send: switch
        // to the first remaining model and say so.
        if (!providerIsNew
                && safe(editingProvider.id).equals(
                        safe(store.defaultProviderId()))) {
            String def = safe(store.defaultModel()).trim();
            if (!def.isEmpty() && !workingModels.contains(def)) {
                String first = workingModels.isEmpty()
                        ? "" : workingModels.get(0);
                store.setDefault(editingProvider.id, first);
                if (!first.isEmpty()) {
                    Ui.notice(this, "原默认模型已不在列表，已自动切换到 "
                            + first);
                }
            }
        }
        return true;
    }

    private static boolean validProxy(String proxy) {
        String p = proxy.trim();
        int scheme = p.indexOf("://");
        if (scheme >= 0) p = p.substring(scheme + 3);
        int colon = p.lastIndexOf(':');
        if (colon <= 0 || colon == p.length() - 1) return false;
        try {
            int port = Integer.parseInt(p.substring(colon + 1).trim());
            return port > 0 && port <= 65535;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private String modelForClient() {
        if (!providerIsNew
                && safe(editingProvider.id).equals(safe(store.defaultProviderId()))
                && !safe(store.defaultModel()).isEmpty()) {
            return store.defaultModel();
        }
        return workingModels.isEmpty() ? "" : workingModels.get(0);
    }

    private void testProvider() {
        if (busy) return;
        if (!saveProviderForm()) return;
        busy = true;
        Ui.notice(this, "正在测试连接…");
        final Provider provider = editingProvider;
        final String model = modelForClient();
        exec.execute(() -> {
            try {
                List<String> models = new AiClient(store, provider, model).fetchModels();
                runOnUiThread(() -> {
                    busy = false;
                    if (isFinishing() || isDestroyed()) return;
                    StringBuilder msg = new StringBuilder("接口可用，有 ")
                            .append(models.size())
                            .append(" 个可用模型，在模型页点「添加新模型」勾选添加；已添加的模型不会被刷新覆盖。");
                    if (safe(store.defaultModel()).isEmpty()) {
                        msg.append("还没选默认模型，在模型页长按任意模型设为默认。");
                    }
                    Ui.showInfoDialog(this, "连接成功", msg.toString());
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    busy = false;
                    if (isFinishing() || isDestroyed()) return;
                    Ui.showInfoDialog(this, "连接失败",
                            AiClient.friendlyError(e));
                });
            }
        });
    }

    private void setDefaultModel(String model) {
        formEnabled = true;
        if (!saveProviderForm()) return;
        store.setDefault(editingProvider.id, model);
        Ui.notice(this, "默认模型：" + safe(editingProvider.name) + " / " + model);
        renderModelRows();
    }


    // ---------- Assistants ----------

    private void buildAssistants() {
        setTopAdd("新建助手", () -> show("assistant", ""));
        List<Assistant> assistants = store.assistants();
        String currentId = safe(store.currentAssistantId());
        if (assistants.isEmpty()) {
            list.addView(Ui.emptyState(this, R.drawable.ic_sparkle, "还没有助手",
                    "新建一个助手，写好系统提示词就能用。"));
            list.addView(spacerH(10));
        } else {
            List<View> assistantRows = new ArrayList<>();
            for (Assistant a : assistants) {
                assistantRows.add(assistantRow(a,
                        safe(a.id).equals(currentId)));
            }
            addListRows(assistantRows);
        }
        TextView note = Ui.text(this, "点行设为当前助手，点右侧图标编辑名称与系统提示词。",
                12, Ui.MUTED, false);
        LinearLayout.LayoutParams np = matchWrap();
        np.topMargin = Ui.dp(this, 12);
        np.setMarginStart(Ui.dp(this, 4));
        list.addView(note, np);
    }

    private View assistantRow(Assistant a, boolean isCurrent) {
        LinearLayout box = Ui.row(this);
        box.setGravity(Gravity.TOP);
        box.setBackground(null);
        Ui.addRipple(box, 0);
        box.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        box.setClickable(true);
        box.addView(avatarTile(a.name), Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        box.addView(Ui.spacer(this, 10, 1));
        LinearLayout texts = Ui.col(this);
        LinearLayout nameRow = Ui.row(this);
        TextView name = Ui.text(this, safe(a.name), 15, Ui.TEXT, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setContentDescription(safe(a.name));
        nameRow.addView(name, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (a.builtin) nameRow.addView(tagView("内置", Ui.TRACK, Ui.MUTED));
        texts.addView(nameRow);
        TextView sub = Ui.text(this, summary(a.systemPrompt, 56), 13, Ui.MUTED, false);
        sub.setMaxLines(2);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sub.setContentDescription(sub.getText());
        box.setContentDescription(safe(a.name) + "，" + sub.getText());
        sub.setLineSpacing(0, 1.35f);
        LinearLayout.LayoutParams sp = matchWrap();
        sp.topMargin = Ui.dp(this, 4);
        texts.addView(sub, sp);
        box.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (isCurrent) {
            ImageView check = new ImageView(this);
            check.setImageResource(R.drawable.ic_check);
            check.setColorFilter(Ui.BLUE);
            int pad = Ui.dp(this, 7);
            check.setPadding(pad, pad, pad, pad);
            box.addView(check, Ui.lp(Ui.dp(this, 34), Ui.dp(this, 34)));
        }
        ImageView edit = Ui.iconBtn(this, R.drawable.ic_edit, "编辑助手");
        edit.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        edit.setOnClickListener(v -> show("assistant", safe(a.id)));
        box.addView(edit);
        box.setOnClickListener(v -> {
            store.setCurrentAssistantId(a.id);
            Ui.notice(this, "当前助手：" + safe(a.name));
            show("assistants", "");
        });
        box.setOnLongClickListener(v -> {
            List<Ui.MenuItem> items = new ArrayList<>();
            items.add(new Ui.MenuItem(R.drawable.ic_check, "设为当前助手", () -> {
                store.setCurrentAssistantId(a.id);
                show("assistants", "");
            }));
            items.add(new Ui.MenuItem(R.drawable.ic_edit, "编辑",
                    () -> show("assistant", safe(a.id))));
            items.add(new Ui.MenuItem(R.drawable.ic_trash, "删除助手", true,
                    () -> confirmDeleteAssistant(a, () -> show("assistants", ""))));
            Ui.showMenu(this, v, safe(a.name), items, false);
            return true;
        });
        Ui.pressable(box);
        LinearLayout.LayoutParams lp = matchWrap();
        box.setLayoutParams(lp);
        return box;
    }

    private void confirmDeleteAssistant(Assistant a, Runnable after) {
        boolean isCurrent = safe(a.id).equals(safe(store.currentAssistantId()));
        confirm("删除助手",
                (a.builtin ? "这是内置助手，删除后不会自动恢复。" : "")
                        + "删除「" + safe(a.name) + "」？"
                        + (isCurrent ? "它当前正在使用，删除后需要重新选择助手。" : ""),
                "删除", true, () -> {
                    store.deleteAssistant(a.id);
                    Ui.notice(this, "已删除助手");
                    after.run();
                });
    }

    private void buildAssistantEdit() {
        Assistant found = pageId.isEmpty() ? null : store.assistant(pageId);
        assistantIsNew = found == null;
        editingAssistant = assistantIsNew ? new Assistant() : found;
        if (assistantIsNew) {
            editingAssistant.name = "";
            editingAssistant.systemPrompt = "";
            editingAssistant.builtin = false;
        }
        titleView.setText(I18n.t(this, assistantIsNew ? "新建助手" : safe(editingAssistant.name)));
        subtitleView.setText(I18n.t(this, editingAssistant.builtin
                ? "内置助手 · 提示词可改，名称不可改" : "名称与系统提示词"));

        LinearLayout avatarRow = Ui.row(this);
        avatarRow.setGravity(Gravity.CENTER);
        TextView avatarPreview = avatarTile(
                assistantIsNew ? "新助手" : safe(editingAssistant.name));
        avatarPreview.setTextSize(20);
        avatarRow.addView(avatarPreview,
                Ui.lp(Ui.dp(this, 56), Ui.dp(this, 56)));
        LinearLayout.LayoutParams avatarP = matchWrap();
        avatarP.bottomMargin = Ui.dp(this, 16);
        list.addView(avatarRow, avatarP);

        LinearLayout box = group();
        aName = addField(box, "名称", "如 Python 老师 / 代码审查",
                safe(editingAssistant.name), 0);
        aName.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                // First non-space char in place (296 hot-path):
                // toString().trim() copied the name and setText
                // re-laid-out the avatar on every keystroke,
                // even when the initial never changed. ASCII
                // upper-casing matches toUpperCase(US) exactly;
                // anything else keeps the old substring path
                // (surrogates / expanding case mappings).
                int i = 0;
                while (i < s.length() && s.charAt(i) <= ' ') i++;
                String initial;
                if (i >= s.length()) {
                    initial = "新";
                } else if (s.charAt(i) < 128) {
                    initial = String.valueOf(
                            Character.toUpperCase(s.charAt(i)));
                } else {
                    initial = s.subSequence(i, i + 1).toString()
                            .toUpperCase(java.util.Locale.US);
                }
                if (!initial.contentEquals(avatarPreview.getText())) {
                    avatarPreview.setText(initial);
                }
            }
        });
        if (editingAssistant.builtin) {
            aName.setEnabled(false);
            aName.setTextColor(Ui.MUTED);
        }
        TextView promptLabel = Ui.text(this, "系统提示词", 12, Ui.MUTED, true);
        LinearLayout.LayoutParams plp = matchWrap();
        plp.topMargin = Ui.dp(this, 12);
        plp.bottomMargin = Ui.dp(this, 6);
        box.addView(promptLabel, plp);
        aPrompt = Ui.input(this, "你是一个耐心的 Python 老师，回答简洁，先给结论再给代码…",
                safe(editingAssistant.systemPrompt));
        aPrompt.setSingleLine(false);
        aPrompt.setMinLines(8);
        aPrompt.setMaxLines(16);
        aPrompt.setGravity(Gravity.TOP | Gravity.START);
        aPrompt.setLineSpacing(0, 1.4f);
        aPrompt.setSelection(aPrompt.getText().length());
        box.addView(aPrompt, matchWrap());
        list.addView(box);

        TextView save = flatButton( "保存助手", true);
        save.setOnClickListener(v -> {
            if (saveAssistantForm()) {
                Ui.notice(this, "已保存");
                show("assistants", "");
            }
        });
        list.addView(save, matchWrap());

        if (!assistantIsNew) {
            boolean isCurrent = safe(editingAssistant.id)
                    .equals(safe(store.currentAssistantId()));
            if (!isCurrent) {
                TextView setCurrent = flatButton( "设为当前助手", false);
                setCurrent.setOnClickListener(v -> {
                    if (!saveAssistantForm()) return;
                    store.setCurrentAssistantId(editingAssistant.id);
                    Ui.notice(this, "当前助手：" + safe(editingAssistant.name));
                    show("assistants", "");
                });
                LinearLayout.LayoutParams scp = matchWrap();
                scp.topMargin = Ui.dp(this, 12);
                list.addView(setCurrent, scp);
            }
            TextView delete = dangerButton("删除助手");
            delete.setOnClickListener(v ->
                    confirmDeleteAssistant(editingAssistant, () -> show("assistants", "")));
            LinearLayout.LayoutParams dp = matchWrap();
            dp.topMargin = Ui.dp(this, 12);
            list.addView(delete, dp);
        }
    }

    private boolean saveAssistantForm() {
        String name = aName.getText().toString().trim();
        String prompt = aPrompt.getText().toString().trim();
        if (name.isEmpty()) {
            Ui.notice(this, "先填助手名称");
            aName.requestFocus();
            return false;
        }
        if (prompt.isEmpty()) {
            Ui.notice(this, "先写系统提示词");
            aPrompt.requestFocus();
            return false;
        }
        editingAssistant.name = name;
        editingAssistant.systemPrompt = prompt;
        store.saveAssistant(editingAssistant);
        if (safe(editingAssistant.id).isEmpty()) {
            for (Assistant a : store.assistants()) {
                if (name.equals(safe(a.name)) && prompt.equals(safe(a.systemPrompt))) {
                    editingAssistant = a;
                }
            }
        }
        assistantIsNew = safe(editingAssistant.id).isEmpty();
        pageId = safe(editingAssistant.id);
        return true;
    }

    // ---------- MCP servers ----------

    private int mcpTab = 0;

    private void buildMcpList() {
        // Top capsule tabs: 全部 / 内置工具 / 外部服务器
        LinearLayout tabBar = Ui.row(this);
        tabBar.setBackground(null);
        tabBar.setPadding(Ui.dp(this, 4), Ui.dp(this, 4),
                Ui.dp(this, 4), Ui.dp(this, 4));
        String[] tabNames = {"全部", "内置工具", "外部服务器"};
        TextView[] tabViews = new TextView[3];
        for (int i = 0; i < 3; i++) {
            final int index = i;
            TextView tab = Ui.text(this, tabNames[i], 14, Ui.MUTED, true);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
            tab.setMinHeight(Ui.dp(this, 44));
            tab.setGravity(Gravity.CENTER);
            tab.setClickable(true);
            boolean active = i == mcpTab;
            tab.setTextColor(active ? Ui.TEXT : Ui.MUTED);
            tab.setBackground(active ? Ui.tabUnderline(this) : null);
            tab.setOnClickListener(v -> {
                mcpTab = index;
                show("mcp", "");
            });
            tabViews[i] = tab;
            tabBar.addView(tab, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        LinearLayout.LayoutParams tabP = matchWrap();
        tabP.bottomMargin = Ui.dp(this, 8);
        list.addView(tabBar, tabP);

        if (mcpTab != 2) list.addView(builtinToolsSummaryRow());
        if (mcpTab != 1) {
            List<McpServer> servers = store.mcpServers();
            if (servers.isEmpty()) {
                list.addView(Ui.emptyState(this, R.drawable.ic_terminal,
                        "还没有外部服务器",
                        "添加一个 HTTP MCP 服务器，助手就能调用它提供的工具。"));
                list.addView(spacerH(10));
            } else {
                List<View> mcpRows = new ArrayList<>();
                for (McpServer s : servers) mcpRows.add(mcpRow(s));
                addListRows(mcpRows);
            }
        }
        TextView add = flatButton( "＋ 添加 MCP 服务器", true);
        add.setOnClickListener(v -> show("mcpEdit", ""));
        LinearLayout.LayoutParams ap = matchWrap();
        ap.topMargin = Ui.dp(this, 4);
        list.addView(add, ap);
        list.addView(spacerH(24));
    }

    /** Collapsed entry row: icon, name, capability tags, dots menu. */
    private View builtinToolsSummaryRow() {
        int total = BuiltinTools.CATALOG.length;
        int enabled = 0;
        for (String[] tool : BuiltinTools.CATALOG) {
            if (store.builtinToolEnabled(tool[0])) enabled++;
        }
        LinearLayout box = Ui.row(this);
        box.setBackground(null);
        Ui.addRipple(box, 0);
        box.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        box.setClickable(true);
        box.addView(tile(R.drawable.ic_code), Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        box.addView(Ui.spacer(this, 10, 1));
        LinearLayout texts = Ui.col(this);
        texts.addView(Ui.text(this, "内置工具", 15, Ui.TEXT, true));
        LinearLayout tagRow = Ui.row(this);
        LinearLayout.LayoutParams tagP = matchWrap();
        tagP.topMargin = Ui.dp(this, 6);
        tagRow.addView(tagView(total + " 个工具", Ui.TRACK, Ui.MUTED));
        tagRow.addView(Ui.spacer(this, 5, 1));
        tagRow.addView(tagView("已开启 " + enabled, Ui.TRACK, Ui.MUTED));
        tagRow.addView(Ui.spacer(this, 5, 1));
        tagRow.addView(tagView("文件·终端·Pip", Ui.TRACK, Ui.MUTED));
        HorizontalScrollView tagScroll = new HorizontalScrollView(this);
        Ui.hFade(tagScroll);
        tagScroll.addView(tagRow);
        texts.addView(tagScroll, tagP);
        box.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ImageView dots = Ui.iconBtn(this, R.drawable.ic_dots, "内置工具操作");
        dots.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        dots.setOnClickListener(v -> {
            List<Ui.MenuItem> items = new ArrayList<>();
            items.add(new Ui.MenuItem(R.drawable.ic_layers, "查看与开关",
                    () -> show("builtinTools", "")));
            items.add(new Ui.MenuItem(R.drawable.ic_lock, "工具权限",
                    () -> show("permissions", "")));
            items.add(new Ui.MenuItem(R.drawable.ic_history, "调用记录",
                    () -> show("toollog", "")));
            Ui.showMenu(this, v, "内置工具", items, false);
        });
        box.addView(dots);
        View.OnClickListener openBuiltin = v -> show("builtinTools", "");
        box.setOnClickListener(openBuiltin);
        texts.setOnClickListener(openBuiltin);
        forwardTap(tagScroll, openBuiltin);
        Ui.pressable(box);
        LinearLayout.LayoutParams lp = matchWrap();
        box.setLayoutParams(lp);
        return box;
    }

    private void buildBuiltinTools() {
        list.addView(builtinToolsGroup());
    }

    private View builtinToolsGroup() {
        LinearLayout box = Ui.col(this);
        box.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        LinearLayout.LayoutParams lp = matchWrap();
        lp.bottomMargin = Ui.dp(this, 8);
        box.setLayoutParams(lp);
        LinearLayout head = Ui.row(this);
        head.addView(tile(R.drawable.ic_code), Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        head.addView(Ui.spacer(this, 10, 1));
        LinearLayout texts = Ui.col(this);
        texts.addView(Ui.text(this, "内置工具", 15, Ui.TEXT, true));
        TextView sub = Ui.text(this, "开关控制是否提供给模型，关闭的工具不会被调用",
                12, Ui.MUTED, false);
        sub.setLineSpacing(0, 1.35f);
        LinearLayout.LayoutParams sp = matchWrap();
        sp.topMargin = Ui.dp(this, 2);
        texts.addView(sub, sp);
        head.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        box.addView(head);
        List<View> toolRows = new ArrayList<>();
        for (int i = 0; i < BuiltinTools.CATALOG.length; i++) {
            String[] tool = BuiltinTools.CATALOG[i];
            LinearLayout row = Ui.row(this);
            if (Ui.twoColumn(this)) {
                row.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
            }
            LinearLayout.LayoutParams rp = matchWrap();
            rp.topMargin = Ui.dp(this, 10);
            LinearLayout block = Ui.col(this);
            TextView name = Ui.text(this, tool[1] + " · " + tool[0],
                    13, Ui.TEXT, true);
            // Landscape21: name ellipsized in narrow cells
            // and the whole text block was a dead zone --
            // only the Switch toggled.
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setContentDescription(tool[1] + " · " + tool[0]);
            block.addView(name);
            TextView desc = Ui.text(this, tool[2], 13, Ui.MUTED, false);
            desc.setLineSpacing(0, 1.35f);
            LinearLayout.LayoutParams dsp = matchWrap();
            dsp.topMargin = Ui.dp(this, 4);
            block.addView(desc, dsp);
            row.addView(block, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.addView(Ui.spacer(this, 10, 1));
            Switch sw = styledSwitch(store.builtinToolEnabled(tool[0]),
                    checked -> store.setBuiltinToolEnabled(tool[0], checked));
            row.addView(sw);
            Ui.addRipple(row, 0);
            row.setClickable(true);
            row.setOnClickListener(v -> sw.setChecked(!sw.isChecked()));
            row.setLayoutParams(rp);
            toolRows.add(row);
        }
        addRowsWithDividers(box, toolRows);
        return box;
    }

    private View mcpRow(McpServer s) {
        LinearLayout box = Ui.row(this);
        box.setBackground(null);
        Ui.addRipple(box, 0);
        box.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        box.setClickable(true);
        box.addView(tile(R.drawable.ic_terminal), Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        box.addView(Ui.spacer(this, 10, 1));
        LinearLayout texts = Ui.col(this);
        TextView name = Ui.text(this, safe(s.name), 15, Ui.TEXT, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setContentDescription(safe(s.name));
        texts.addView(name);
        LinearLayout tagRow = Ui.row(this);
        LinearLayout.LayoutParams tagP = matchWrap();
        tagP.topMargin = Ui.dp(this, 6);
        tagRow.addView(tagView("HTTP MCP", Ui.TRACK, Ui.MUTED));
        if (s.toolCount >= 0) {
            tagRow.addView(Ui.spacer(this, 5, 1));
            tagRow.addView(tagView(s.toolCount + " 个工具", Ui.TRACK, Ui.MUTED));
        }
        if (s.lastStatus != null && !s.lastStatus.isEmpty()) {
            tagRow.addView(Ui.spacer(this, 5, 1));
            boolean okStatus = s.lastStatus.contains("成功");
            tagRow.addView(tagView(s.lastStatus,
                    okStatus ? Ui.TRACK : Ui.RED_SOFT,
                    okStatus ? Ui.MUTED : Ui.RED));
        }
        HorizontalScrollView tagScroll = new HorizontalScrollView(this);
        Ui.hFade(tagScroll);
        tagScroll.addView(tagRow);
        texts.addView(tagScroll, tagP);
        TextView sub = Ui.text(this, safe(s.url), 12, Ui.MUTED, false);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sub.setContentDescription(safe(s.url));
        box.setContentDescription(safe(s.name)
                + (safe(s.url).isEmpty() ? "" : "，" + safe(s.url)));
        LinearLayout.LayoutParams sp = matchWrap();
        sp.topMargin = Ui.dp(this, 4);
        texts.addView(sub, sp);
        box.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Switch sw = styledSwitch(s.enabled, checked -> {
            s.enabled = checked;
            store.saveMcpServer(s);
            Ui.notice(this, safe(s.name) + (checked ? " 已启用" : " 已停用"));
        });
        box.addView(sw);
        ImageView dots = Ui.iconBtn(this, R.drawable.ic_dots, "服务器操作");
        dots.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        dots.setOnClickListener(v -> showMcpMenu(v, s));
        box.addView(dots);
        View.OnClickListener openMcp = v -> show("mcpEdit", safe(s.id));
        box.setOnClickListener(openMcp);
        texts.setOnClickListener(openMcp);
        // Landscape19: same swallowed long-press as provider.
        texts.setOnLongClickListener(v -> box.performLongClick());
        forwardTap(tagScroll, openMcp);
        box.setOnLongClickListener(v -> {
            showMcpMenu(v, s);
            return true;
        });
        Ui.pressable(box);
        LinearLayout.LayoutParams lp = matchWrap();
        box.setLayoutParams(lp);
        return box;
    }

    private void showMcpMenu(View anchor, McpServer s) {
        List<Ui.MenuItem> items = new ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_edit, "编辑",
                () -> show("mcpEdit", safe(s.id))));
        items.add(new Ui.MenuItem(R.drawable.ic_check, "测试连接",
                () -> testMcp(s)));
        items.add(new Ui.MenuItem(R.drawable.ic_layers, "查看工具列表",
                () -> showMcpTools(s)));
        items.add(new Ui.MenuItem(R.drawable.ic_trash, "删除服务器", true,
                () -> confirmDeleteMcp(s, () -> show("mcp", ""))));
        Ui.showMenu(this, anchor, safe(s.name), items, false);
    }

    private void confirmDeleteMcp(McpServer s, Runnable after) {
        confirm("删除 MCP 服务器", "删除「" + safe(s.name) + "」？助手将不能再调用它的工具。",
                "删除", true, () -> {
                    store.deleteMcpServer(s.id);
                    Ui.notice(this, "已删除服务器");
                    after.run();
                });
    }

    private void buildMcpEdit() {
        McpServer found = null;
        if (!pageId.isEmpty()) {
            for (McpServer s : store.mcpServers()) {
                if (pageId.equals(safe(s.id))) found = s;
            }
        }
        mcpIsNew = found == null;
        editingMcp = mcpIsNew ? new McpServer() : found;
        if (mcpIsNew) {
            editingMcp.name = "";
            editingMcp.url = "";
            editingMcp.authHeader = "";
            editingMcp.enabled = true;
        }
        mcpFormEnabled = editingMcp.enabled;
        titleView.setText(I18n.t(this, mcpIsNew ? "添加 MCP 服务器" : safe(editingMcp.name)));
        subtitleView.setText(I18n.t(this, "HTTP MCP · 配置只存本机"));

        LinearLayout box = group();
        box.addView(switchRow("启用这个服务器", "停用后助手不会调用它的工具",
                mcpFormEnabled, checked -> mcpFormEnabled = checked));
        mName = addField(box, "名称", "如 文件工具 / 搜索服务", safe(editingMcp.name), 0);
        mUrl = addField(box, "HTTP URL", "如 https://example.com/mcp",
                safe(editingMcp.url),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        TextView authLabel = Ui.text(this, "鉴权头（可选）", 12, Ui.MUTED, true);
        LinearLayout.LayoutParams alp = matchWrap();
        alp.topMargin = Ui.dp(this, 12);
        alp.bottomMargin = Ui.dp(this, 6);
        box.addView(authLabel, alp);
        LinearLayout authRow = Ui.row(this);
        mAuth = Ui.input(this, "如 Authorization: Bearer …", safe(editingMcp.authHeader));
        mAuth.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        authRow.addView(mAuth, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView showAuth = Ui.textBtn(this, "显示", "显示或隐藏鉴权头");
        showAuth.setTextColor(Ui.BLUE_DARK);
        showAuth.setOnClickListener(v -> {
            boolean showing = (mAuth.getInputType() & InputType.TYPE_MASK_VARIATION)
                    == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD;
            int sel = mAuth.getSelectionStart();
            mAuth.setInputType(InputType.TYPE_CLASS_TEXT | (showing
                    ? InputType.TYPE_TEXT_VARIATION_PASSWORD
                    : InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD));
            mAuth.setTypeface(Typeface.DEFAULT);
            if (sel >= 0) mAuth.setSelection(Math.min(sel, mAuth.getText().length()));
            showAuth.setText(I18n.t(this, showing ? "显示" : "隐藏"));
        });
        authRow.addView(showAuth);
        box.addView(authRow, matchWrap());
        list.addView(box);

        TextView save = flatButton( "保存服务器", true);
        save.setOnClickListener(v -> saveMcpWithConnectionCheck());
        list.addView(save, matchWrap());

        list.addView(sectionHeader("操作", null, null));
        TextView test = flatButton( "测试连接", false);
        test.setOnClickListener(v -> {
            McpServer probe = mcpFromForm();
            if (probe != null) testMcp(probe);
        });
        list.addView(test, matchWrap());
        TextView tools = flatButton( "查看工具列表", false);
        tools.setOnClickListener(v -> {
            McpServer probe = mcpFromForm();
            if (probe != null) showMcpTools(probe);
        });
        LinearLayout.LayoutParams tp = matchWrap();
        tp.topMargin = Ui.dp(this, 12);
        list.addView(tools, tp);
        if (!mcpIsNew) {
            TextView delete = dangerButton("删除服务器");
            delete.setOnClickListener(v ->
                    confirmDeleteMcp(editingMcp, () -> show("mcp", "")));
            LinearLayout.LayoutParams dp = matchWrap();
            dp.topMargin = Ui.dp(this, 12);
            list.addView(delete, dp);
        }
    }

    /** Validate the MCP form into a detached server object, or null. */
    private McpServer mcpFromForm() {
        String name = mName.getText().toString().trim();
        String url = mUrl.getText().toString().trim();
        if (name.isEmpty()) {
            Ui.notice(this, "先填服务器名称");
            mName.requestFocus();
            return null;
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            Ui.notice(this, "URL 要以 http:// 或 https:// 开头");
            mUrl.requestFocus();
            return null;
        }
        McpServer s = new McpServer();
        s.id = editingMcp.id;
        s.name = name;
        s.url = url;
        s.authHeader = mAuth.getText().toString().trim();
        s.enabled = mcpFormEnabled;
        return s;
    }


    /**
     * Adding/editing an external MCP server first proves the connection:
     * success saves with the tool count shown; failure names the reason
     * and only saves if the user explicitly chooses to keep it anyway.
     */
    private void saveMcpWithConnectionCheck() {
        if (busy) return;
        McpServer probe = mcpFromForm();
        if (probe == null) return;
        // Warn before the probe connection sends the auth header.
        if (cleartextBlocked(probe.url,
                !safe(probe.authHeader).trim().isEmpty(),
                this::saveMcpWithConnectionCheck)) return;
        busy = true;
        Ui.notice(this, "正在连接 " + safe(probe.name) + " 验证…");
        exec.execute(() -> {
            try {
                List<String[]> tools = mcpTools(probe);
                runOnUiThread(() -> {
                    busy = false;
                    if (isFinishing() || isDestroyed()) return;
                    persistMcp(probe, tools.size(), "连接成功");
                    Ui.notice(this, "连接成功 · " + tools.size() + " 个工具，已保存");
                    show("mcp", "");
                });
            } catch (Exception e) {
                String reason = AiClient.friendlyError(e);
                runOnUiThread(() -> {
                    busy = false;
                    if (isFinishing() || isDestroyed()) return;
                    confirm("连接失败",
                            reason + "\n\n仍要保存吗？保存后助手调用时"
                                    + "会再次尝试连接。",
                            "仍要保存", false, () -> {
                                persistMcp(probe, -1, "连接失败");
                                Ui.notice(this, "已保存（未连接成功）");
                                show("mcp", "");
                            });
                });
            }
        });
    }

    private void persistMcp(McpServer probe, int toolCount, String status) {
        editingMcp.name = probe.name;
        editingMcp.url = probe.url;
        editingMcp.authHeader = probe.authHeader;
        editingMcp.enabled = probe.enabled;
        editingMcp.toolCount = toolCount;
        editingMcp.lastStatus = status;
        store.saveMcpServer(editingMcp);
        if (safe(editingMcp.id).isEmpty()) {
            for (McpServer saved : store.mcpServers()) {
                if (probe.name.equals(safe(saved.name))
                        && probe.url.equals(safe(saved.url))) {
                    editingMcp = saved;
                }
            }
        }
        mcpIsNew = safe(editingMcp.id).isEmpty();
        pageId = safe(editingMcp.id);
    }

    /** Record a connection verdict on an already-saved server. */
    private void recordMcpStatus(McpServer server, int toolCount, String status) {
        if (server == null || safe(server.id).isEmpty()) return;
        for (McpServer saved : store.mcpServers()) {
            if (safe(server.id).equals(safe(saved.id))) {
                saved.toolCount = toolCount;
                saved.lastStatus = status;
                store.saveMcpServer(saved);
                return;
            }
        }
    }

    private void testMcp(McpServer server) {
        if (busy) return;
        busy = true;
        Ui.notice(this, "正在连接 " + safe(server.name) + "…");
        exec.execute(() -> {
            try {
                List<String[]> tools = mcpTools(server);
                StringBuilder summary = new StringBuilder("连接成功，共 ")
                        .append(tools.size()).append(" 个工具");
                if (!tools.isEmpty()) {
                    summary.append("：");
                    int showCount = Math.min(tools.size(), 8);
                    for (int i = 0; i < showCount; i++) {
                        if (i > 0) summary.append("、");
                        summary.append(tools.get(i)[0]);
                    }
                    if (tools.size() > showCount) summary.append(" 等");
                }
                runOnUiThread(() -> {
                    busy = false;
                    if (isFinishing() || isDestroyed()) return;
                    recordMcpStatus(server, tools.size(), "连接成功");
                    Ui.showInfoDialog(this, "连接成功", summary.toString());
                });
            } catch (Exception e) {
                String reason = AiClient.friendlyError(e);
                runOnUiThread(() -> {
                    busy = false;
                    if (isFinishing() || isDestroyed()) return;
                    recordMcpStatus(server, -1, "连接失败");
                    Ui.showInfoDialog(this, "连接失败", reason);
                });
            }
        });
    }

    private void showMcpTools(McpServer server) {
        if (busy) return;
        busy = true;
        Ui.notice(this, "正在拉取工具列表…");
        exec.execute(() -> {
            try {
                List<String[]> tools = mcpTools(server);
                runOnUiThread(() -> {
                    busy = false;
                    if (isFinishing() || isDestroyed()) return;
                    recordMcpStatus(server, tools.size(), "连接成功");
                    showToolsDialog(server, tools);
                });
            } catch (Exception e) {
                String reason = AiClient.friendlyError(e);
                runOnUiThread(() -> {
                    busy = false;
                    if (isFinishing() || isDestroyed()) return;
                    recordMcpStatus(server, -1, "连接失败");
                    Ui.showInfoDialog(this, "拉取工具失败", reason);
                });
            }
        });
    }

    private void showToolsDialog(McpServer server, List<String[]> tools) {
        if (tools.isEmpty()) {
            Ui.showInfoDialog(this, safe(server.name),
                    "服务器没有返回任何工具。");
            return;
        }
        LinearLayout content = Ui.col(this);
        // Wide dialog (720-880dp): tool entries pair/triple
        // instead of one long column (296 landscape audit).
        java.util.List<View> toolCells296 =
                new java.util.ArrayList<>();
        for (int i = 0; i < tools.size(); i++) {
            String[] tool = tools.get(i);
            LinearLayout cell296 = Ui.col(this);
            TextView name = Ui.text(this, tool[0], 14, Ui.TEXT, true);
            name.setTypeface(Typeface.MONOSPACE);
            cell296.addView(name, matchWrap());
            if (tool[1] != null && !tool[1].isEmpty()) {
                TextView desc = Ui.text(this, tool[1], 13, Ui.MUTED, false);
                desc.setLineSpacing(0, 1.4f);
                LinearLayout.LayoutParams dp = matchWrap();
                dp.topMargin = Ui.dp(this, 4);
                cell296.addView(desc, dp);
            }
            // Bottom padding, not top margin: addRows
            // replaces the cell lp in multi-column mode,
            // which would eat the row gap (296).
            cell296.setPadding(0, 0, 0, Ui.dp(this, 12));
            cell296.setLayoutParams(matchWrap());
            toolCells296.add(cell296);
        }
        Ui.addRowsResponsive(content, toolCells296, 4, false);
        ScrollView scrollView = new ScrollView(this);
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.addView(content);
        int height = tools.size() > 5
                ? (Ui.isCompactHeight(this)
                        ? Math.min(Ui.dp(this, 220),
                                (int) (Ui.windowHeightPx(this)
                                        * 0.55f))
                        : Math.min(Ui.dp(this, 520),
                                (int) (Ui.windowHeightPx(this)
                                        * 0.58f)))
                : ViewGroup.LayoutParams.WRAP_CONTENT;
        scrollView.setLayoutParams(Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, height));
        // Height re-derived on rotation (297): the compact/
        // tall cap baked at open overflowed landscape or
        // stayed short in portrait.
        if (tools.size() > 5) {
            scrollView.addOnLayoutChangeListener(
                    (toolV297, toolL297, toolT297, toolR297,
                            toolB297, toolOl297, toolOt297,
                            toolOr297, toolOb297) -> {
                        int toolWantH297 = Ui.isCompactHeight(
                                this)
                                ? Math.min(Ui.dp(this, 220),
                                        (int) (Ui.windowHeightPx(
                                                this) * 0.55f))
                                : Math.min(Ui.dp(this, 520),
                                        (int) (Ui.windowHeightPx(
                                                this) * 0.58f));
                        ViewGroup.LayoutParams toolLp297 =
                                scrollView.getLayoutParams();
                        if (toolLp297 != null
                                && Math.abs(toolLp297.height
                                        - toolWantH297)
                                        > Ui.dp(this, 2)) {
                            scrollView.setLayoutParams(Ui.lp(
                                    ViewGroup.LayoutParams
                                            .MATCH_PARENT,
                                    toolWantH297));
                        }
                    });
        }
        Ui.showDialog(this, safe(server.name) + " · " + tools.size() + " 个工具",
                null, scrollView, new String[]{"知道了"}, null,
                new Ui.DialogButton[]{null});
    }

    // ---------- McpClient ----------


    /** Tool list as {name, description} pairs (prefix stripped). */
    private List<String[]> mcpTools(McpServer server) throws Exception {
        JSONArray tools = new McpClient(server).listTools();
        List<String[]> out = new ArrayList<>();
        for (int i = 0; i < tools.length(); i++) {
            JSONObject entry = tools.optJSONObject(i);
            JSONObject fn = entry == null ? null : entry.optJSONObject("function");
            if (fn == null) continue;
            String prefixed = fn.optString("name", "");
            String[] split = McpClient.splitToolName(prefixed);
            String name = split != null ? split[1] : prefixed;
            String desc = fn.optString("description", "");
            // McpClient prefixes descriptions with "[server name] ".
            if (desc.startsWith("[")) {
                int close = desc.indexOf("] ");
                if (close > 0) desc = desc.substring(close + 2);
            }
            if (desc.equals(name)) desc = "";
            out.add(new String[]{name.isEmpty() ? "工具" : name, desc});
        }
        return out;
    }
}
