package com.yuez.yupy;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Picks the script for a desktop widget. Lists every .py under
 * the projects directory (recursive, flat rows).
 *
 * Two entry modes:
 *  - Configure (EXTRA_APPWIDGET_ID present): launched by the
 *    launcher when a widget is placed or reconfigured. A fresh
 *    pending script from in-app pinning binds automatically
 *    and the page closes with RESULT_OK; otherwise tapping a
 *    script saves widget_<id>_path/name, refreshes the widget
 *    and finishes with RESULT_OK. Backing out of a fresh,
 *    still-unbound widget reports RESULT_CANCELED so the
 *    launcher removes it; an already-bound widget keeps
 *    RESULT_OK so backing out never deletes it.
 *  - Pin (no widget id): launched from inside the app. Tapping
 *    a script stores it as pending and asks the launcher to
 *    pin a new widget via requestPinAppWidget; the configure
 *    launch (or the pin callback) then binds it for real.
 */
public class WidgetConfigActivity extends Activity {

    private int widgetId = AppWidgetManager.INVALID_APPWIDGET_ID;
    private LinearLayout list;
    private TextView countView;
    private android.widget.EditText searchInput;
    private File scannedProjects;
    private List<File> scannedScripts;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        widgetId = getIntent().getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID,
                AppWidgetManager.INVALID_APPWIDGET_ID);

        if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            // Until a script is chosen (or one is already bound)
            // backing out must cancel the placement.
            setResult(RESULT_CANCELED, resultIntent());
            String alreadyBound =
                    ScriptWidgetProvider.boundPath(this, widgetId);
            // Reconfiguring an existing widget must not consume a
            // pending entry meant for a newly pinned widget.
            String pending = alreadyBound.isEmpty()
                    ? ScriptWidgetProvider.pendingPath(this) : "";
            if (!pending.isEmpty()) {
                if (new File(pending).isFile()) {
                    String name = ScriptWidgetProvider.pendingName(this);
                    ScriptWidgetProvider.clearPending(this);
                    ScriptWidgetProvider.bindWidget(
                            this, widgetId, pending, name);
                    setResult(RESULT_OK, resultIntent());
                    finish();
                    return;
                }
                // Pending script was deleted meanwhile; fall
                // through to the picker instead of binding air.
                ScriptWidgetProvider.clearPending(this);
            }
            String bound = ScriptWidgetProvider.boundPath(this, widgetId);
            if (!bound.isEmpty()) {
                long boundAt = ScriptWidgetProvider.boundAt(this, widgetId);
                long age = System.currentTimeMillis() - boundAt;
                if (age >= 0 && age < 15_000L
                        && new File(bound).isFile()) {
                    // The pin callback already bound this widget
                    // and the launcher still opened configure;
                    // do not make the user pick a second time.
                    setResult(RESULT_OK, resultIntent());
                    finish();
                    return;
                }
                // Reconfiguring a live widget: backing out keeps
                // the current binding, never deletes the widget.
                setResult(RESULT_OK, resultIntent());
            }
        }

        buildUi();
        String preset = getIntent().getStringExtra("path");
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID
                && preset != null && new File(preset).isFile()) {
            // From file-manager py actions: bind this exact
            // script without making the user pick it again.
            choose(new File(preset));
            return;
        }
        scanScripts();
    }

    private Intent resultIntent() {
        Intent result = new Intent();
        result.putExtras(ScriptWidgetProvider.resultExtras(widgetId));
        return result;
    }

    private void buildUi() {
        boolean pinMode =
                widgetId == AppWidgetManager.INVALID_APPWIDGET_ID;
        String bound = pinMode ? ""
                : ScriptWidgetProvider.boundPath(this, widgetId);
        String subtitle = pinMode
                ? "选择脚本，添加到桌面后点按即可运行"
                : bound.isEmpty()
                        ? "选择点按小组件时运行的脚本"
                        : "当前：" + new File(bound).getName()
                                + " · 点选可更换脚本";

        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        Ui.applySidePad(root, () -> Ui.capForWidth(this, 1040, 1280));
        Ui.safeBottom(root);
        root.addView(Ui.topBar(this, "桌面小组件", subtitle, true),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        Ui.vFade(scroll);
        LinearLayout content = Ui.col(this);
        content.setPadding(Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 8),
                Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 24));
        countView = Ui.text(this, "正在扫描项目里的脚本…", 12,
                Ui.MUTED, false);
        countView.setMinHeight(Ui.dp(this, 44));
        countView.setGravity(android.view.Gravity.CENTER_VERTICAL);
        content.addView(countView, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        // vc357: dozens of same-name scripts (main.py x N)
        // with no way to filter; search by name or folder.
        searchInput = Ui.input(this, "搜索脚本名或文件夹", "");
        searchInput.addTextChangedListener(
                new android.text.TextWatcher() {
            @Override public void beforeTextChanged(
                    CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(
                    CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(
                    android.text.Editable s) {
                if (scannedScripts != null) {
                    renderScripts(scannedProjects, scannedScripts);
                }
            }
        });
        LinearLayout.LayoutParams searchP = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        searchP.bottomMargin = Ui.dp(this, 8);
        content.addView(searchInput, searchP);
        list = Ui.col(this);
        content.addView(list, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(content);
        root.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                0, 1));
        setContentView(root);
    }

    /** Recursive .py scan off the UI thread; projects can hold
     *  many files and configure must open instantly. */
    private void scanScripts() {
        final File projects = new Prefs(this).projectsDir();
        new Thread(() -> {
            List<File> scripts = new ArrayList<>();
            ArrayDeque<File> stack = new ArrayDeque<>();
            if (projects.isDirectory()) stack.push(projects);
            String rootPath = projects.getAbsolutePath();
            while (!stack.isEmpty() && scripts.size() < 1000) {
                File dir = stack.pop();
                File[] kids = dir.listFiles();
                if (kids == null) continue;
                // Deterministic order before the final sort, so
                // same-name scripts never shuffle between opens.
                java.util.Arrays.sort(kids, (a, b) ->
                        a.getName().compareToIgnoreCase(b.getName()));
                for (File kid : kids) {
                    String name = kid.getName();
                    if (kid.isDirectory()) {
                        if (name.startsWith(".")
                                || name.equals("__pycache__")
                                || Io.isSymlink(kid)) {
                            continue;
                        }
                        String rel = kid.getAbsolutePath()
                                .substring(rootPath.length());
                        int depth = 0;
                        for (int i = 0; i < rel.length(); i++) {
                            if (rel.charAt(i) == File.separatorChar) depth++;
                        }
                        if (depth <= 8) stack.push(kid);
                    } else if (name.length() > 3
                            && name.regionMatches(true,
                                    name.length() - 3, ".py", 0, 3)) {
                        scripts.add(kid);
                        if (scripts.size() >= 1000) break;
                    }
                }
            }
            scripts.sort((a, b) -> relative(rootPath, a)
                    .compareToIgnoreCase(relative(rootPath, b)));
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                renderScripts(projects, scripts);
            });
        }).start();
    }

    private static String relative(String rootPath, File file) {
        // vc365: was replaceFirst with a freshly compiled
        // Pattern on every call -- the sort comparator and
        // per-row render called this thousands of times for a
        // 1000-script project.
        String path = file.getAbsolutePath();
        if (!path.startsWith(rootPath)) return path;
        String rel = path.substring(rootPath.length());
        return rel.startsWith(File.separator)
                ? rel.substring(File.separator.length()) : rel;
    }

    private void renderScripts(File projects, List<File> scripts) {
        scannedProjects = projects;
        scannedScripts = scripts;
        list.removeAllViews();
        String query = searchInput == null ? ""
                : searchInput.getText().toString().trim()
                        .toLowerCase(java.util.Locale.ROOT);
        if (!query.isEmpty()) {
            String rootPath0 = projects.getAbsolutePath();
            List<File> filtered = new ArrayList<>();
            for (File f : scripts) {
                if (relative(rootPath0, f).toLowerCase(
                        java.util.Locale.ROOT).contains(query)) {
                    filtered.add(f);
                }
            }
            if (filtered.isEmpty()) {
                countView.setText(I18n.t(this, "没有匹配「" + query + "」的脚本"));
                list.addView(Ui.emptyState(this, R.drawable.ic_search,
                        "没找到脚本",
                        "换个关键词，或清空搜索看全部 "
                                + scripts.size() + " 个脚本。"),
                        Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT));
                return;
            }
            scripts = filtered;
        }
        if (scripts.isEmpty()) {
            countView.setText(I18n.t(this, "项目里还没有脚本"));
            list.addView(Ui.emptyState(this, R.drawable.ic_code,
                    "还没有脚本",
                    "先在项目里新建一个 .py 文件，再回来添加小组件。"),
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }
        // vc365: the scan caps at 1000; saying 共 1000 个 when
        // more exist sent users hunting for a script the list
        // silently dropped. Search still filters the capped
        // set, so name the cap.
        boolean capped = scannedScripts != null
                && scannedScripts.size() >= 1000;
        countView.setText(I18n.t(this, query.isEmpty()
                ? "共 " + scripts.size() + " 个脚本"
                        + (capped ? "（已达扫描上限，更多脚本未列出）" : "")
                        + " · 点选后绑定到小组件"
                : "匹配 " + scripts.size() + " 个脚本"
                        + (capped ? "（仅在前 1000 个里找）" : "")
                        + " · 点选后绑定到小组件"));
        String rootPath = projects.getAbsolutePath();
        String bound = widgetId == AppWidgetManager.INVALID_APPWIDGET_ID
                ? "" : ScriptWidgetProvider.boundPath(this, widgetId);
        for (File script : scripts) {
            final File chosen = script;
            String rel = relative(rootPath, script);
            File parent = script.getParentFile();
            String where = parent == null
                    || parent.getAbsolutePath().equals(rootPath)
                    ? "项目根目录"
                    : rel.substring(0,
                            Math.max(0, rel.length()
                                    - script.getName().length() - 1));
            if (script.getAbsolutePath().equals(bound)) {
                where = "当前已绑定 · " + where;
            }
            View row = Ui.listRowNoChevron(this, R.drawable.ic_run_file,
                    script.getName(), where,
                    () -> choose(chosen), null);
            list.addView(row, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        Ui.enter(list, 0);
    }

    private boolean choosing;

    private void choose(File script) {
        // vc367: double-tap in pin mode saved pending twice and
        // fired two pin requests (two widgets / stacked dialogs).
        if (choosing) return;
        choosing = true;
        String path = script.getAbsolutePath();
        String name = script.getName();
        if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            ScriptWidgetProvider.bindWidget(this, widgetId, path, name);
            setResult(RESULT_OK, resultIntent());
            finish();
            return;
        }
        // Pin mode: remember the choice, then ask the launcher
        // to place the widget. The configure launch for the new
        // widget (or the pin callback) consumes the pending
        // entry and performs the real binding.
        String session = ScriptWidgetProvider.savePending(this, path, name);
        if (ScriptWidgetProvider.requestPin(this, session)) {
            finish();
            return;
        }
        android.app.Dialog dialog = Ui.showDialog(this,
                "当前桌面不支持一键添加",
                "已记住「" + name + "」。长按桌面空白处添加 PyNova "
                        + "「脚本运行」小组件，10 分钟内添加会自动绑定这个脚本。",
                null, new String[]{"知道了"}, null,
                new Ui.DialogButton[]{this::finish});
        if (dialog != null) {
            // Backing out of the dialog keeps the picker usable.
            Ui.chainOnDismiss(dialog, () -> choosing = false);
        } else {
            choosing = false;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!isFinishing()) Ui.recreateIfThemeStale(this);
    }
}
