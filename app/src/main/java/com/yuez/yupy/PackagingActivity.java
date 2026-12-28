package com.yuez.yupy;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 工程打包中心：创建工程（选模板）→ 工程文件管理 → 可视化布局
 * 编辑（控件库/属性/点击事件绑定 Python 函数）→ 代码 → 打包配置
 * → 打包进度 → 安装/分享。
 */
public class PackagingActivity extends Activity {
    private static final int REQ_ICON = 41;
    private static final int REQ_IMPORT = 42;
    // Pinned template bundle (release build, debuggable=false).
    // Download is verified against both size and sha256 before
    // anything is renamed into place; a truncated/corrupt
    // leftover template is re-downloaded instead of bricking
    // every future pack (audit high-2).
    private static final String TEMPLATE_ZIP_SHA256 =
            "07c8c538fe9ba36113f2f7df886751e833eade209c8e64b30cd81eaef0f9f8b7";
    private static final long TEMPLATE_ZIP_SIZE = 22897772L;
    private static final String TEMPLATE_ARM64_SHA256 =
            "338cea468586cf9725e92ecc76b89cd61377c505947f71a0866d25e5efa473f8";
    private static final String TEMPLATE_ARM32_SHA256 =
            "c872b92ce58a763b20f160951c84922e7e662915106f9dcab0ea142bfca35ee1";

    private LinearLayout root;
    private LinearLayout body;
    private File currentProject;
    private JSONObject projectCfg;
    private String tab = "files";
    private Bitmap pickedIcon;
    private File lastApk;
    private int selectedWidget = -1;
    private Runnable backAction;
    private LinearLayout packResultRow;
    private volatile boolean packing;
    // vc367: dependency scan runs async before packing is set;
    // without this guard a double-tap stacked two scans and
    // two 继续打包 dialogs (the second startPack then no-oped
    // silently, looking like a dead button).
    private boolean depScanning;
    private File lastApkProject;
    // vc367: templateValid sha256s ~22MB and the pack tab
    // calls it on the UI thread per render; cache the verdict
    // keyed by path+length+mtime (download replaces the file,
    // which changes mtime and re-verifies).
    private static String tplCacheKey;
    private static boolean tplCacheOk;

    // ------------------------------------------------------------ base

    @Override
    public void onBackPressed() {
        if (backAction != null) {
            Runnable action = backAction;
            backAction = null;
            action.run();
        } else {
            super.onBackPressed();
        }
    }

    private File projectsRoot() {
        File d = new File(getFilesDir(), "packprojects");
        d.mkdirs();
        return d;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        Ui.safeBottom(root);
        setContentView(root);
        String importPath = getIntent().getStringExtra("path");
        if (importPath != null && new File(importPath).isFile()) {
            importScriptAsProject(new File(importPath));
        } else {
            showProjectList();
        }
    }

    private void setScreen(String title, String sub, Runnable back) {
        root.removeAllViews();
        LinearLayout bar = Ui.topBar(this, title, sub, back != null);
        backAction = back;
        root.addView(bar);
        root.addView(Ui.divider(this));
        ScrollView scroll = new ScrollView(this);
        Ui.vFade(scroll);
        body = Ui.col(this);
        body.setPadding(Ui.dp(this, 16), Ui.dp(this, 4),
                Ui.dp(this, 16), Ui.dp(this, 20));
        Ui.applySidePad(body, () -> Ui.capForWidth(this, 840, 1040), 16);
        scroll.addView(body);
        root.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
    }

    private TextView label(String s) {
        TextView t = Ui.text(this, s, 12, Ui.MUTED, true);
        LinearLayout.LayoutParams p = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, 12);
        p.bottomMargin = Ui.dp(this, 4);
        t.setLayoutParams(p);
        return t;
    }

    /** Compact section heading (Ui.sectionTitle's 24dp top gap
     *  made these pages look empty). */
    private TextView section(String s) {
        TextView t = Ui.sectionTitle(this, s);
        LinearLayout.LayoutParams p =
                (LinearLayout.LayoutParams) t.getLayoutParams();
        p.topMargin = Ui.dp(this, 14);
        p.bottomMargin = Ui.dp(this, 2);
        body.addView(t);
        return t;
    }

    private TextView hint(String s) {
        TextView t = Ui.text(this, s, 12, Ui.MUTED, false);
        LinearLayout.LayoutParams p = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, 6);
        body.addView(t, p);
        return t;
    }

    /** One horizontal row of moderate buttons; never a single
     *  full-width slab. */
    private LinearLayout actionRow() {
        LinearLayout row = Ui.row(this);
        LinearLayout.LayoutParams p = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, 10);
        body.addView(row, p);
        return row;
    }

    private TextView rowButton(LinearLayout row, String text,
            boolean primary, Runnable action) {
        TextView b = Ui.button(this, text, primary);
        LinearLayout.LayoutParams p = Ui.lp(0, Ui.dp(this, 44), 1);
        if (row.getChildCount() > 0) p.leftMargin = Ui.dp(this, 8);
        b.setLayoutParams(p);
        b.setOnClickListener(v -> action.run());
        row.addView(b);
        return b;
    }

    /** Single action (vc357): full row width, 44dp tall.
     *  Wrap-content left the right half empty (删除布局). */
    private void addButton(String text, boolean primary, Runnable action) {
        TextView b = Ui.button(this, text, primary);
        LinearLayout.LayoutParams p = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 44));
        p.topMargin = Ui.dp(this, 10);
        b.setLayoutParams(p);
        b.setOnClickListener(v -> action.run());
        body.addView(b);
    }

    private static String humanSize(long n) {
        if (n < 1024) return n + " B";
        if (n < 1048576) return String.format(java.util.Locale.ROOT,
                "%.1f KB", n / 1024.0);
        return String.format(java.util.Locale.ROOT,
                "%.1f MB", n / 1048576.0);
    }

    private static int templateIcon(String id) {
        switch (id) {
            case "console": return R.drawable.ic_terminal;
            case "tool": return R.drawable.ic_tools;
            case "game": return R.drawable.ic_star;
            case "crawler": return R.drawable.ic_globe;
            case "data": return R.drawable.ic_layers;
            case "api": return R.drawable.ic_server;
            default: return R.drawable.ic_package;
        }
    }

    private static int fileIcon(String rel) {
        if (rel.equals("project.json")) return R.drawable.ic_gear;
        if (rel.equals("layout.json")) return R.drawable.ic_layout;
        if (rel.endsWith(".py")) return R.drawable.ic_code;
        if (rel.endsWith(".json")) return R.drawable.ic_file;
        if (rel.endsWith(".png") || rel.endsWith(".jpg")
                || rel.endsWith(".jpeg") || rel.endsWith(".webp")) {
            return R.drawable.ic_image;
        }
        if (rel.endsWith(".txt") || rel.endsWith(".md")) {
            return R.drawable.ic_text;
        }
        return R.drawable.ic_file;
    }

    // ------------------------------------------------------- templates

    private static final class Template {
        String id, name, desc, mainPy, layoutJson;
        Template(String id, String name, String desc, String mainPy,
                String layoutJson) {
            this.id = id; this.name = name; this.desc = desc;
            this.mainPy = mainPy; this.layoutJson = layoutJson;
        }
    }

    private static List<Template> templates() {
        List<Template> list = new ArrayList<>();
        list.add(new Template("console", "空白终端",
                "纯终端程序，print / input 控制台",
                "print('你好，这是我的第一个 App')\n"
                        + "name = input('你叫什么名字？')\n"
                        + "print('你好，' + name)\n", null));
        list.add(new Template("tool", "工具类（布局）",
                "真界面：输入框 + 按钮 + 结果，带布局示例",
                "import pynova_ui as ui\n\n"
                        + "def on_start():\n"
                        + "    ui.set_text('result', '输入两个数，点计算')\n\n"
                        + "def on_calc():\n"
                        + "    try:\n"
                        + "        a = float(ui.get_text('num_a'))\n"
                        + "        b = float(ui.get_text('num_b'))\n"
                        + "        ui.set_text('result', f'{a} + {b} = {a + b}')\n"
                        + "    except ValueError:\n"
                        + "        ui.toast('请输入数字')\n",
                "{\"widgets\":["
                        + "{\"type\":\"text\",\"id\":\"title\",\"text\":\"加法计算器\",\"size\":20},"
                        + "{\"type\":\"input\",\"id\":\"num_a\",\"hint\":\"第一个数\"},"
                        + "{\"type\":\"input\",\"id\":\"num_b\",\"hint\":\"第二个数\"},"
                        + "{\"type\":\"button\",\"id\":\"calc\",\"text\":\"计算\",\"onClick\":\"on_calc\"},"
                        + "{\"type\":\"text\",\"id\":\"result\",\"text\":\"\",\"size\":16}"
                        + "]}"));
        list.add(new Template("game", "游戏类（布局）",
                "猜数字小游戏，真界面真点击",
                "import random\nimport pynova_ui as ui\n\n"
                        + "answer = random.randint(1, 100)\n"
                        + "tries = 0\n\n"
                        + "def on_start():\n"
                        + "    ui.set_text('tip', '我想了一个 1-100 的数，猜猜看')\n\n"
                        + "def on_guess():\n"
                        + "    global tries, answer\n"
                        + "    try:\n"
                        + "        n = int(ui.get_text('guess'))\n"
                        + "    except ValueError:\n"
                        + "        ui.toast('请输入整数')\n"
                        + "        return\n"
                        + "    tries += 1\n"
                        + "    if n < answer:\n"
                        + "        ui.set_text('tip', f'小了，再大一点（第 {tries} 次）')\n"
                        + "    elif n > answer:\n"
                        + "        ui.set_text('tip', f'大了，再小一点（第 {tries} 次）')\n"
                        + "    else:\n"
                        + "        ui.set_text('tip', f'猜中了！共 {tries} 次，已换新数，再猜一轮')\n"
                        + "        answer = random.randint(1, 100)\n"
                        + "        tries = 0\n",
                "{\"widgets\":["
                        + "{\"type\":\"text\",\"id\":\"title\",\"text\":\"猜数字\",\"size\":20},"
                        + "{\"type\":\"text\",\"id\":\"tip\",\"text\":\"\",\"size\":16},"
                        + "{\"type\":\"input\",\"id\":\"guess\",\"hint\":\"输入你猜的数\"},"
                        + "{\"type\":\"button\",\"id\":\"go\",\"text\":\"猜\",\"onClick\":\"on_guess\"}"
                        + "]}"));
        list.add(new Template("crawler", "爬虫类",
                "抓网页标题和链接（urllib，无需装包）",
                "import re\nimport urllib.request\n\n"
                        + "url = input('输入网址（回车用示例）：') or 'https://example.com'\n"
                        + "req = urllib.request.Request(url, headers={'User-Agent': 'Mozilla/5.0'})\n"
                        + "html = urllib.request.urlopen(req, timeout=15).read().decode('utf-8', 'ignore')\n"
                        + "title = re.search(r'<title>(.*?)</title>', html, re.S)\n"
                        + "print('标题：', title.group(1).strip() if title else '无')\n"
                        + "links = re.findall(r'href=\"(https?://[^\"]+)\"', html)\n"
                        + "print(f'共 {len(links)} 个链接')\n"
                        + "for link in links[:20]:\n"
                        + "    print(link)\n", null));
        list.add(new Template("data", "数据类",
                "CSV 统计示例",
                "import csv, io\n\n"
                        + "data = 'name,score\\n小明,90\\n小红,85\\n小刚,78\\n'\n"
                        + "rows = list(csv.DictReader(io.StringIO(data)))\n"
                        + "scores = [int(r['score']) for r in rows]\n"
                        + "print('人数', len(rows))\n"
                        + "print('平均分', sum(scores) / len(scores))\n"
                        + "print('最高分', max(scores))\n", null));
        list.add(new Template("api", "API 类（布局）",
                "点按钮请求接口并显示结果",
                "import json\nimport urllib.request\nimport pynova_ui as ui\n\n"
                        + "def on_fetch():\n"
                        + "    ui.set_text('result', '请求中…')\n"
                        + "    try:\n"
                        + "        with urllib.request.urlopen('https://api.github.com/repos/python/cpython', timeout=15) as r:\n"
                        + "            data = json.load(r)\n"
                        + "        ui.set_text('result', f\"CPython 星数：{data['stargazers_count']}\")\n"
                        + "    except Exception as e:\n"
                        + "        ui.set_text('result', '请求失败：' + str(e))\n",
                "{\"widgets\":["
                        + "{\"type\":\"text\",\"id\":\"title\",\"text\":\"API 示例\",\"size\":20},"
                        + "{\"type\":\"button\",\"id\":\"fetch\",\"text\":\"获取数据\",\"onClick\":\"on_fetch\"},"
                        + "{\"type\":\"text\",\"id\":\"result\",\"text\":\"\",\"size\":16}"
                        + "]}"));
        return list;
    }

    // ----------------------------------------------------- project list

    private void showProjectList() {
        currentProject = null;
        packResultRow = null;
        // vc355: same back arrow as every other page; the
        // list used to be the one top bar without one.
        setScreen("打包成 App", null, this::finish);
        File[] dirs = projectsRoot().listFiles(File::isDirectory);
        int count = dirs == null ? 0 : dirs.length;
        hint(count + " 个工程 · 6 种模板 · 打包后可直接安装 / 分享");
        LinearLayout row = actionRow();
        rowButton(row, "新建工程", true, this::showTemplates);
        rowButton(row, "导入脚本", false, () -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.setType("*/*");
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(intent, REQ_IMPORT);
        });
        section("我的工程");
        if (count == 0) {
            hint("还没有工程，从下面选一个模板开始：");
            for (Template t : templates()) {
                body.addView(Ui.listRow(this, templateIcon(t.id),
                        t.name, t.desc, () -> createProject(t), null));
            }
            return;
        }
        java.util.Arrays.sort(dirs,
                (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (File dir : dirs) {
            JSONObject cfg = readCfg(dir);
            String name = cfg.optString("appName", dir.getName());
            // Subtitle must not repeat the title: only show the
            // template / package parts that add new information.
            StringBuilder sub = new StringBuilder();
            String tpl = cfg.optString("templateName", "");
            if (!tpl.isEmpty() && !tpl.equals(name)) sub.append(tpl);
            String pkg = cfg.optString("packageName", "");
            if (!pkg.isEmpty() && !pkg.equals(name)) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(pkg);
            }
            body.addView(Ui.listRow(this, R.drawable.ic_package, name,
                    sub.toString(),
                    () -> openProject(dir),
                    () -> confirmDeleteProject(dir, name)));
        }
        hint("长按工程可删除。点工程进入文件 / 布局 / 代码 / 打包。");
        if (count < 4) {
            // Fill the page usefully instead of leaving the
            // lower half empty with few projects (Yue shot).
            section("从模板新建");
            for (Template t : templates()) {
                body.addView(Ui.listRow(this, templateIcon(t.id),
                        t.name, t.desc, () -> createProject(t), null));
            }
        }
    }

    private void confirmDeleteProject(File dir, String name) {
        Ui.showDialog(this, "删除工程",
                "删除「" + name + "」？工程文件会一起删掉。",
                null, new String[]{"取消", "删除"}, null,
                new Ui.DialogButton[]{null, () -> {
                    deleteRecursive(dir);
                    showProjectList();
                }});
    }

    private void showTemplates() {
        setScreen("新建工程", null, this::showProjectList);
        hint("选一个模板，工程会自动建好 main.py，布局类还带 layout.json。");
        section("模板");
        for (Template t : templates()) {
            body.addView(Ui.listRow(this, templateIcon(t.id),
                    t.name, t.desc, () -> createProject(t), null));
        }
        hint("终端类打包后是控制台界面；布局类打包后是真界面，可在「布局」页改控件。");
    }

    private void createProject(Template t) {
        String base = t.name.replaceAll("[^\\u4e00-\\u9fa5A-Za-z0-9]", "");
        File dir = new File(projectsRoot(), base);
        int i = 2;
        while (dir.exists()) dir = new File(projectsRoot(), base + i++);
        dir.mkdirs();
        try {
            Io.write(new File(dir, "main.py"), t.mainPy);
            if (t.layoutJson != null) {
                Io.write(new File(dir, "layout.json"), t.layoutJson);
            }
            JSONObject cfg = new JSONObject();
            cfg.put("appName", base);
            cfg.put("packageName", uniquePackageName());
            cfg.put("versionName", "1.0");
            cfg.put("versionCode", 1);
            cfg.put("template", t.id);
            cfg.put("templateName", t.name);
            Io.write(new File(dir, "project.json"), cfg.toString(2));
        } catch (Exception e) {
            Ui.notice(this, "创建失败：" + e.getMessage());
            return;
        }
        openProject(dir);
    }

    private void importScriptAsProject(File script) {
        String base = script.getName().replaceAll("\\.py$", "");
        File dir = new File(projectsRoot(), base);
        int i = 2;
        while (dir.exists()) dir = new File(projectsRoot(), base + i++);
        dir.mkdirs();
        try {
            copyFile(script, new File(dir, "main.py"));
            JSONObject cfg = new JSONObject();
            cfg.put("appName", base);
            cfg.put("packageName", uniquePackageName());
            cfg.put("versionName", "1.0");
            cfg.put("versionCode", 1);
            cfg.put("templateName", "导入脚本");
            Io.write(new File(dir, "project.json"), cfg.toString(2));
        } catch (Exception e) {
            Ui.notice(this, "导入失败：" + e.getMessage());
            showProjectList();
            return;
        }
        openProject(dir);
    }

    /** Millis % 100000 repeated every 100 s, so two projects
     *  created in the same window shared a package name and
     *  their APKs overwrote each other on install. */
    private static String uniquePackageName() {
        return "com.pynova.app"
                + Long.toString(System.currentTimeMillis(), 36)
                + Integer.toString(
                        (int) (Math.random() * 1296), 36);
    }

    private JSONObject readCfg(File dir) {
        try {
            return new JSONObject(Io.read(new File(dir, "project.json")));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private boolean saveCfg() {
        try {
            Io.write(new File(currentProject, "project.json"),
                    projectCfg.toString(2));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------------------------------------------- project page

    private void openProject(File dir) {
        currentProject = dir;
        projectCfg = readCfg(dir);
        pickedIcon = null;
        File iconFile = new File(dir, "icon.png");
        if (iconFile.isFile()) {
            pickedIcon = BitmapFactory.decodeFile(iconFile.getPath());
        }
        tab = "files";
        showProject();
    }

    private void showProject() {
        String name = projectCfg.optString("appName",
                currentProject.getName());
        // Subtitle only when it adds information beyond the title
        // (appName usually equals the folder name: showing both
        // was the duplicated-subtitle complaint).
        String tplName = projectCfg.optString("templateName", "");
        String sub = !tplName.isEmpty() && !tplName.equals(name)
                ? tplName
                : (!currentProject.getName().equals(name)
                        ? currentProject.getName() : null);
        setScreen(name, sub, this::showProjectList);
        packResultRow = null;
        // vc355: four short tabs share the full width (like
        // Pip's tab row) instead of huddling in the left half
        // of a scroll strip with the right half empty.
        LinearLayout tabs = Ui.row(this);
        String[][] tabDefs = {{"files", "文件"}, {"layout", "布局"},
                {"code", "代码"}, {"pack", "打包"}};
        for (String[] def : tabDefs) {
            TextView chip = Ui.chip(this, def[1], tab.equals(def[0]));
            chip.setOnClickListener(v -> {
                tab = def[0];
                showProject();
            });
            tabs.addView(chip, Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        body.addView(tabs, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(Ui.divider(this));
        switch (tab) {
            case "layout": showLayoutTab(); break;
            case "code": showCodeTab(); break;
            case "pack": showPackTab(); break;
            default: showFilesTab(); break;
        }
    }

    private void showFilesTab() {
        LinearLayout actions = actionRow();
        rowButton(actions, "运行 main.py 预览", true, () -> {
            Intent intent = new Intent(this, ConsoleActivity.class);
            intent.putExtra("path",
                    new File(currentProject, "main.py").getAbsolutePath());
            intent.putExtra("workDir", currentProject.getAbsolutePath());
            startActivity(intent);
        });
        rowButton(actions, "新建文件", false, this::promptNewFile);
        List<File> files = new ArrayList<>();
        collectFiles(currentProject, files);
        section("工程文件 · " + files.size());
        for (File f : files) {
            String rel = currentProject.toURI().relativize(f.toURI())
                    .getPath();
            String role = rel.equals("main.py") ? "入口脚本"
                    : rel.equals("layout.json") ? "界面布局"
                    : rel.equals("project.json") ? "工程配置"
                    : rel.equals("icon.png") ? "应用图标" : "";
            body.addView(Ui.listRow(this, fileIcon(rel), rel,
                    (role.isEmpty() ? "" : role + " · ")
                            + humanSize(f.length()),
                    () -> {
                        if (rel.endsWith(".py") || rel.endsWith(".json")
                                || rel.endsWith(".txt")
                                || rel.endsWith(".md")) {
                            editFile(f, rel);
                        } else {
                            Ui.notice(this, "这个文件不能在这里编辑");
                        }
                    },
                    () -> {
                        if (!rel.equals("main.py")
                                && !rel.equals("project.json")) {
                            Ui.showDialog(this, "删除文件",
                                    "删除 " + rel + "？", null,
                                    new String[]{"取消", "删除"}, null,
                                    new Ui.DialogButton[]{null, () -> {
                                        f.delete();
                                        showProject();
                                    }});
                        }
                    }));
        }
        hint("点文件可编辑；长按可删除（main.py / project.json 除外）。");
    }

    private void promptNewFile() {
        EditText input = Ui.input(this, "文件名，如 helper.py", "");
        Ui.showDialog(this, "新建文件", null, input,
                new String[]{"取消", "创建"}, null,
                new Ui.DialogButton[]{null, () -> {
                    String n = input.getText().toString().trim();
                    if (n.isEmpty() || n.contains("/")
                            || n.contains("..")) {
                        Ui.notice(this, "文件名不对");
                        return;
                    }
                    File target = new File(currentProject, n);
                    if (target.exists()) {
                        Ui.notice(this, "已存在：" + n);
                        return;
                    }
                    try {
                        Io.write(target, "");
                        showProject();
                    } catch (Exception e) {
                        Ui.notice(this, "创建失败");
                    }
                }});
    }

    private void editFile(File f, String rel) {
        setScreen(rel, humanSize(f.length()), this::showProject);
        EditText editor = codeEditor(readQuiet(f));
        body.addView(editor, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                codeEditorHeight()));
        LinearLayout row = actionRow();
        rowButton(row, "保存", true, () -> {
            try {
                Io.write(f, editor.getText().toString());
                Ui.notice(this, "已保存");
                showProject();
            } catch (Exception e) {
                Ui.notice(this, "保存失败：" + e.getMessage());
            }
        });
        rowButton(row, "返回工程", false, this::showProject);
    }

    private EditText codeEditor(String initial) {
        EditText e = new EditText(this);
        e.setText(initial);
        e.setTextSize(13);
        e.setTextColor(Ui.TEXT);
        e.setTypeface(android.graphics.Typeface.MONOSPACE);
        e.setGravity(Gravity.TOP | Gravity.START);
        e.setBackground(Ui.bgStrokeWidth(Ui.TRACK, Ui.panelBorder(),
                10, 1.5f, this));
        e.setPadding(Ui.dp(this, 12), Ui.dp(this, 12),
                Ui.dp(this, 12), Ui.dp(this, 12));
        e.setHorizontallyScrolling(true);
        e.setHorizontalFadingEdgeEnabled(true);
        e.setFadingEdgeLength(Ui.dp(this, 28));
        e.setVerticalFadingEdgeEnabled(true);
        return e;
    }

    /** vc357: fixed 380dp left the lower half of the code /
     *  file-edit tabs empty on tall phones. Scale with the
     *  window, clamped so landscape stays usable. */
    private int codeEditorHeight() {
        int h = (int) (Ui.windowHeightPx(this) * 0.52f);
        return Math.max(Ui.dp(this, 260),
                Math.min(Ui.dp(this, 560), h));
    }

    private void showCodeTab() {
        File main = new File(currentProject, "main.py");
        body.addView(label("main.py · on_start / 点击函数 · pynova_ui 读写控件"));
        EditText editor = codeEditor(readQuiet(main));
        body.addView(editor, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                codeEditorHeight()));
        LinearLayout codeRow = actionRow();
        rowButton(codeRow, "保存代码", true, () -> {
            try {
                Io.write(main, editor.getText().toString());
                Ui.notice(this, "已保存");
            } catch (Exception e) {
                Ui.notice(this, "保存失败：" + e.getMessage());
            }
        });
        rowButton(codeRow, "运行预览", false, () -> {
            try {
                Io.write(main, editor.getText().toString());
            } catch (Exception e) {
                // vc357: was silently ignored, then the OLD
                // code ran and looked like the edit did nothing.
                Ui.notice(this, "保存失败，未运行：" + e.getMessage());
                return;
            }
            Intent intent = new Intent(this, ConsoleActivity.class);
            intent.putExtra("path", main.getAbsolutePath());
            intent.putExtra("workDir", currentProject.getAbsolutePath());
            startActivity(intent);
        });
    }

    // ---------------------------------------------------- layout tab

    private JSONArray loadWidgets() {
        File f = new File(currentProject, "layout.json");
        if (!f.isFile()) return new JSONArray();
        try {
            JSONObject layout = new JSONObject(Io.read(f));
            JSONArray arr = layout.optJSONArray("widgets");
            return arr == null ? new JSONArray() : arr;
        } catch (Exception e) {
            // Corrupt layout.json: back it up once and tell the
            // user, instead of silently treating it as empty and
            // overwriting their work on the next save.
            try {
                // vc365: move, not copy -- copying left the
                // corrupt file in place, so every layout-tab
                // open re-backed it up and re-noticed, piling
                // up .bad files. After the move the next load
                // sees no layout.json and starts clean; the
                // user's bytes survive in the .bad file.
                File bak = new File(currentProject,
                        "layout.json.bad-" + System.currentTimeMillis());
                if (!f.renameTo(bak)) {
                    copyFile(f, bak);
                    f.delete();
                }
                Ui.notice(this, "layout.json 已损坏，已备份为 "
                        + bak.getName());
            } catch (Exception ignored) {}
            return new JSONArray();
        }
    }

    private void saveWidgets(JSONArray widgets) {
        try {
            // vc365: preserve any other top-level keys a
            // template or hand edit put in layout.json;
            // rebuilding from scratch silently dropped them
            // on the first widget add/edit.
            JSONObject layout = new JSONObject();
            File existing = new File(currentProject, "layout.json");
            if (existing.isFile()) {
                try {
                    layout = new JSONObject(Io.read(existing));
                } catch (Exception ignored) {
                    layout = new JSONObject();
                }
            }
            layout.put("widgets", widgets);
            Io.write(new File(currentProject, "layout.json"),
                    layout.toString(2));
        } catch (Exception e) {
            Ui.notice(this, "布局保存失败：" + e.getMessage());
        }
    }

    private void showLayoutTab() {
        JSONArray widgets = loadWidgets();
        body.addView(label("控件库 · 点按添加，拖 ≡ 排序，点控件改属性"));
        HorizontalScrollView hscroll = new HorizontalScrollView(this);
        Ui.hFade(hscroll);
        LinearLayout lib = Ui.row(this);
        String[][] libDefs = {{"text", "文本"}, {"button", "按钮"},
                {"input", "输入框"}, {"checkbox", "勾选框"},
                {"slider", "滑杆"}, {"spacer", "间隔"}};
        for (String[] def : libDefs) {
            TextView chip = Ui.chip(this, "+ " + def[1], false);
            chip.setOnClickListener(v -> {
                try {
                    JSONObject w = new JSONObject();
                    w.put("type", def[0]);
                    // vc357: length+1 collided after deleting a
                    // middle widget (button3 twice), so
                    // pynova_ui get/set_text hit the wrong one.
                    java.util.Set<String> usedIds =
                            new java.util.HashSet<>();
                    for (int k = 0; k < widgets.length(); k++) {
                        JSONObject ew = widgets.optJSONObject(k);
                        if (ew != null) usedIds.add(ew.optString("id"));
                    }
                    int seq = widgets.length() + 1;
                    while (usedIds.contains(def[0] + seq)) seq++;
                    w.put("id", def[0] + seq);
                    w.put("text", def[1]);
                    if (def[0].equals("button")) {
                        w.put("onClick", "on_click");
                    }
                    if (def[0].equals("input")) {
                        w.put("hint", "请输入");
                        w.put("text", "");
                    }
                    widgets.put(w);
                    saveWidgets(widgets);
                    showProject();
                } catch (Exception ignored) {}
            });
            lib.addView(chip);
        }
        hscroll.addView(lib);
        body.addView(hscroll);

        section("布局预览 · " + widgets.length() + " 个控件");
        LinearLayout canvas = Ui.col(this);
        canvas.setBackground(Ui.bgStrokeWidth(Ui.CARD, Ui.panelBorder(),
                12, 1.5f, this));
        canvas.setPadding(Ui.dp(this, 12), Ui.dp(this, 8),
                Ui.dp(this, 12), Ui.dp(this, 12));
        body.addView(canvas);
        if (widgets.length() == 0) {
            canvas.addView(Ui.text(this,
                    "还没有布局控件。加了控件打包后就是真界面；不加则打包为终端程序。",
                    14, Ui.MUTED, false));
        }
        for (int i = 0; i < widgets.length(); i++) {
            JSONObject w = widgets.optJSONObject(i);
            if (w != null) canvas.addView(widgetPreview(w, i, widgets));
        }
        if (widgets.length() > 0) {
            addButton("删除布局（改回终端）", false, () ->
                Ui.showDialog(this, "删除布局",
                        "layout.json 会被删除，打包改回终端程序。"
                                + "控件排布无法恢复。",
                        "删除", true, () -> {
                            if (new File(currentProject,
                                    "layout.json").delete()) {
                                showProject();
                            } else {
                                Ui.notice(this, "删除失败");
                            }
                        }));
        }
    }

    private View widgetPreview(JSONObject w, int index, JSONArray widgets) {
        String type = w.optString("type", "text");
        String text = w.optString("text", "");
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = Ui.dp(this, 6);
        row.setLayoutParams(rp);
        if (index == selectedWidget) {
            row.setBackground(Ui.selectionBg(this));
        }
        TextView drag = Ui.text(this, "≡", 18, Ui.MUTED, true);
        drag.setContentDescription(I18n.t(this, "拖动排序"));
        drag.setGravity(Gravity.CENTER);
        drag.setMinWidth(Ui.dp(this, 36));
        drag.setMinHeight(Ui.dp(this, 44));
        row.addView(drag);
        View preview;
        switch (type) {
            case "button": {
                TextView b = Ui.button(this,
                        text.isEmpty() ? "按钮" : text, true);
                preview = b;
                break;
            }
            case "input": {
                EditText e = Ui.input(this, w.optString("hint", "请输入"),
                        text);
                e.setFocusable(false);
                preview = e;
                break;
            }
            case "checkbox": {
                TextView c = Ui.text(this,
                        "☐ " + (text.isEmpty() ? "勾选框" : text),
                        15, text.isEmpty() ? Ui.MUTED : Ui.TEXT, false);
                c.setMinHeight(Ui.dp(this, 44));
                c.setGravity(Gravity.CENTER_VERTICAL);
                preview = c;
                break;
            }
            case "slider": {
                android.widget.SeekBar seek =
                        new android.widget.SeekBar(this);
                int seekMax = Math.max(1,
                        Math.min(100000, w.optInt("max", 100)));
                seek.setMax(seekMax);
                seek.setProgress(Math.max(0, Math.min(seekMax,
                        w.optInt("value", 0))));
                seek.setEnabled(false);
                seek.setMinimumHeight(Ui.dp(this, 44));
                preview = seek;
                break;
            }
            case "spacer": {
                View v = new View(this);
                v.setMinimumHeight(Ui.dp(this, Math.max(0,
                        Math.min(400, w.optInt("height", 16)))));
                preview = v;
                break;
            }
            default: {
                // Empty text (filled by code at runtime, e.g.
                // a result label) must not preview as a blank
                // row the user cannot identify or tap-edit.
                TextView t = Ui.text(this,
                        text.isEmpty() ? "（空文本）" : text,
                        Math.max(8, Math.min(48,
                                w.optInt("size", 16))),
                        text.isEmpty() ? Ui.MUTED : Ui.TEXT, false);
                t.setMinHeight(Ui.dp(this, 44));
                t.setGravity(Gravity.CENTER_VERTICAL);
                preview = t;
                break;
            }
        }
        preview.setMinimumWidth(0);
        row.addView(preview, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView meta = Ui.text(this, w.optString("id", "")
                + (w.optString("onClick", "").isEmpty() ? ""
                : " → " + w.optString("onClick") + "()"),
                11, Ui.MUTED, false);
        meta.setMaxWidth(Ui.dp(this, 110));
        meta.setMaxLines(2);
        meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams metaLp = Ui.lp(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        metaLp.leftMargin = Ui.dp(this, 8);
        row.addView(meta, metaLp);
        row.setContentDescription(I18n.t(this, "布局控件 " + type
                + (text.isEmpty() ? "" : " " + text) + "，点按编辑"));
        row.setOnClickListener(v -> {
            selectedWidget = index;
            editWidget(w, index, widgets);
        });
        drag.setOnTouchListener(new View.OnTouchListener() {
            private float startY;
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (event.getAction() == MotionEvent.ACTION_DOWN) {
                    startY = event.getRawY();
                    return true;
                }
                if (event.getAction() == MotionEvent.ACTION_UP) {
                    v.performClick();
                    float dy = event.getRawY() - startY;
                    int target = index;
                    if (dy > Ui.dp(PackagingActivity.this, 40)) target++;
                    if (dy < -Ui.dp(PackagingActivity.this, 40)) target--;
                    if (target != index && target >= 0
                            && target < widgets.length()) {
                        try {
                            JSONObject moved = widgets.getJSONObject(index);
                            JSONArray next = new JSONArray();
                            for (int i = 0; i < widgets.length(); i++) {
                                if (i != index) next.put(widgets.get(i));
                            }
                            JSONArray reordered = new JSONArray();
                            for (int i = 0; i <= next.length(); i++) {
                                if (i == target) reordered.put(moved);
                                if (i < next.length()) {
                                    reordered.put(next.get(i));
                                }
                            }
                            saveWidgets(reordered);
                            selectedWidget = target;
                            showProject();
                        } catch (Exception ignored) {}
                    }
                    return true;
                }
                return true;
            }
        });
        return row;
    }

    private static boolean isPythonKeyword(String name) {
        switch (name) {
            case "False": case "None": case "True": case "and":
            case "as": case "assert": case "async": case "await":
            case "break": case "class": case "continue":
            case "def": case "del": case "elif": case "else":
            case "except": case "finally": case "for":
            case "from": case "global": case "if": case "import":
            case "in": case "is": case "lambda": case "nonlocal":
            case "not": case "or": case "pass": case "raise":
            case "return": case "try": case "while": case "with":
            case "yield":
                return true;
            default:
                return false;
        }
    }

    private void editWidget(JSONObject w, int index, JSONArray widgets) {
        LinearLayout form = Ui.col(this);
        EditText idInput = Ui.input(this, "控件 id", w.optString("id", ""));
        EditText textInput = Ui.input(this, "文字", w.optString("text", ""));
        EditText hintInput = Ui.input(this, "输入提示",
                w.optString("hint", ""));
        EditText clickInput = Ui.input(this,
                "点击事件函数名（main.py 里定义）",
                w.optString("onClick", ""));
        form.addView(label("控件 id"));
        form.addView(idInput);
        form.addView(label("文字"));
        form.addView(textInput);
        form.addView(label("输入提示（输入框）"));
        form.addView(hintInput);
        form.addView(label("点击事件 → Python 函数"));
        form.addView(clickInput);
        Ui.showDialog(this, "控件属性", null, form,
                new String[]{"删除", "取消", "保存"}, null,
                new Ui.GatedDialogButton[]{
                        () -> {
                            JSONArray next = new JSONArray();
                            for (int i = 0; i < widgets.length(); i++) {
                                if (i != index) {
                                    next.put(widgets.opt(i));
                                }
                            }
                            saveWidgets(next);
                            selectedWidget = -1;
                            showProject();
                            return true;
                        },
                        null,
                        () -> {
                            String newId = idInput.getText().toString()
                                    .trim();
                            String onClick = clickInput.getText()
                                    .toString().trim();
                            if (newId.isEmpty()) {
                                Ui.notice(this, "控件 id 不能为空");
                                return false;
                            }
                            if (!newId.matches(
                                    "[A-Za-z_][A-Za-z0-9_]*")) {
                                Ui.notice(this,
                                        "控件 id 只能用字母/数字/下划线");
                                return false;
                            }
                            for (int i = 0; i < widgets.length(); i++) {
                                JSONObject other =
                                        widgets.optJSONObject(i);
                                if (i != index && other != null
                                        && newId.equals(
                                                other.optString("id"))) {
                                    Ui.notice(this,
                                            "控件 id 重复：" + newId);
                                    return false;
                                }
                            }
                            // Python identifiers are Unicode: a
                            // Chinese handler name in main.py is
                            // legal and was rejected here; a
                            // keyword (class/def/...) passed the
                            // ASCII regex but can never be a
                            // function. Check both.
                            if (!onClick.isEmpty()
                                    && (!onClick.matches(
                                            "[\\p{L}_][\\p{L}\\p{Mn}"
                                                    + "\\p{Mc}\\p{Nd}"
                                                    + "\\p{Pc}_]*")
                                            || isPythonKeyword(
                                                    onClick))) {
                                Ui.notice(this,
                                        "点击事件要是 main.py 里的函数名");
                                return false;
                            }
                            try {
                                w.put("id", newId);
                                w.put("text", textInput.getText()
                                        .toString());
                                w.put("hint", hintInput.getText()
                                        .toString());
                                w.put("onClick", onClick);
                                saveWidgets(widgets);
                                showProject();
                            } catch (Exception ignored) {}
                            return true;
                        }});
    }

    // ------------------------------------------------------ pack tab

    private void showPackTab() {
        body.addView(label("应用名"));
        EditText nameInput = Ui.input(this, "应用名",
                projectCfg.optString("appName", ""));
        body.addView(nameInput);
        body.addView(label("包名（小写字母、数字、点）"));
        EditText pkgInput = Ui.input(this, "com.example.app",
                projectCfg.optString("packageName", ""));
        body.addView(pkgInput);
        LinearLayout verRow = Ui.row(this);
        LinearLayout verNameCol = Ui.col(this);
        verNameCol.addView(label("版本名"));
        EditText verName = Ui.input(this, "1.0",
                projectCfg.optString("versionName", "1.0"));
        verNameCol.addView(verName);
        verRow.addView(verNameCol, Ui.lp(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        verRow.addView(Ui.spacer(this, 12, 1));
        LinearLayout verCodeCol = Ui.col(this);
        verCodeCol.addView(label("版本号"));
        EditText verCode = Ui.input(this, "1",
                String.valueOf(projectCfg.optInt("versionCode", 1)));
        verCodeCol.addView(verCode);
        verRow.addView(verCodeCol, Ui.lp(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        body.addView(verRow);

        body.addView(label("图标"));
        LinearLayout iconRow = Ui.row(this);
        iconRow.setGravity(Gravity.CENTER_VERTICAL);
        ImageView iconView = new ImageView(this);
        Bitmap shown = pickedIcon != null ? pickedIcon
                : ApkPackager.generateIcon(nameInput.getText().toString());
        iconView.setImageBitmap(shown);
        iconView.setContentDescription(I18n.t(this, "应用图标预览"));
        iconRow.addView(iconView, Ui.lp(Ui.dp(this, 48), Ui.dp(this, 48)));
        iconRow.addView(Ui.spacer(this, 12, 1));
        TextView pickBtn = Ui.button(this, "选择图标", false);
        pickBtn.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.setType("image/*");
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(intent, REQ_ICON);
        });
        iconRow.addView(pickBtn, Ui.lp(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 44)));
        TextView iconHint = Ui.text(this,
                pickedIcon != null ? "已选自定义图标" : "未选则按应用名自动生成",
                12, Ui.MUTED, false);
        LinearLayout.LayoutParams ihp = Ui.lp(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        ihp.leftMargin = Ui.dp(this, 10);
        iconRow.addView(iconHint, ihp);
        body.addView(iconRow);

        boolean arm64 = ApkPackager.isArm64();
        File template = ApkPackager.templateApk(this, arm64);
        body.addView(label("打包模板"));
        boolean tplOk = templateValid(template, arm64);
        TextView templateStatus = Ui.text(this,
                tplOk
                        ? "模板已就绪（" + (arm64 ? "arm64" : "32 位")
                        + "，" + humanSize(template.length()) + "）"
                        : template.isFile()
                        ? "模板需更新，首次打包会自动下载新版（约 22 MB）"
                        : "模板未下载，首次打包需下载约 22 MB，之后离线可用",
                13, Ui.MUTED, false);
        body.addView(templateStatus);
        hint("打包限制：打出的 App 只带 Python "
                + "标准库和 pynova_ui，不带 numpy / requests / "
                + "flask 等 PyNova 预置库，也不带 Pip 后装的库包。"
                + "工程里 import 了这些库时，点打包会先列出来"
                + "提醒，可改标准库写法或把纯 Python 库文件"
                + "放进工程目录。");
        ProgressBar progress = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setVisibility(View.GONE);
        LinearLayout.LayoutParams pp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 8));
        pp.topMargin = Ui.dp(this, 10);
        progress.setLayoutParams(pp);
        body.addView(progress);
        TextView stage = Ui.text(this, "", 13, Ui.MUTED, false);
        body.addView(stage);

        LinearLayout packRow = actionRow();
        rowButton(packRow, "保存配置", false, () -> {
            if (validateAndSaveCfg(nameInput, pkgInput, verName,
                    verCode) != null) {
                Ui.notice(this, "配置已保存");
            }
        });
        TextView packBtn = rowButton(packRow, "打包成 APK", true, () -> {
            if (packing || depScanning) {
                Ui.notice(this, "正在打包，等这次完成");
                return;
            }
            String[] saved = validateAndSaveCfg(nameInput, pkgInput,
                    verName, verCode);
            if (saved == null) return;
            // vc351: the packaged app only carries the stdlib
            // + pynova_ui. Name any imported module that will
            // be missing there before packing, and let the
            // user continue or cancel. Scan off the UI thread:
            // a project with many/large .py files froze the
            // pack click.
            final File scanProject = currentProject;
            depScanning = true;
            stage.setText(I18n.t(this, "正在检测依赖…"));
            new Thread(() -> {
                java.util.List<String> depProblems =
                        PackDeps.scan(scanProject);
                // vc375: ApkPackager skips dotfiles (.env,
                // .hidden.py, .git) but the files tab lists
                // them, so a project relying on one packed
                // "successfully" and broke at runtime with no
                // hint. Name them before packing.
                java.util.List<String> hidden375 =
                        hiddenProjectFiles375(scanProject);
                if (!hidden375.isEmpty()) {
                    depProblems.add("隐藏文件不会打进 App（"
                            + String.join("、", hidden375)
                            + "）。App 运行时读不到它们；需要的话"
                            + "改成不以 . 开头的文件名。");
                }
                runOnUiThread(() -> {
                    depScanning = false;
                    if (isFinishing() || isDestroyed()
                            || !scanProject.equals(currentProject)) {
                        return;
                    }
                    stage.setText("");
                    if (!depProblems.isEmpty()) {
                StringBuilder msg = new StringBuilder();
                msg.append("打包出的 App 只带 Python 标准库和 "
                        + "pynova_ui。打包前发现下面这些问题，"
                        + "不处理的话 App 运行时会报错：\n\n");
                for (String problem : depProblems) {
                    msg.append(problem).append("\n\n");
                }
                msg.append("缺库的改法：换成标准库写法（如 requests "
                        + "换 urllib.request），或把纯 Python 库文件"
                        + "放进工程目录。仍然要打包的话点"
                        + "「继续打包」。");
                        Ui.showDialog(this, "打包前提醒",
                                msg.toString(), "继续打包", false,
                                () -> startPack(saved, packRow, progress,
                                        stage, arm64));
                        return;
                    }
                    startPack(saved, packRow, progress, stage, arm64);
                });
            }, "pack-deps").start();
        });
        if (lastApk != null && lastApk.isFile()
                && currentProject.equals(lastApkProject)) {
            showPackResult(lastApk);
        }
    }

    private void startPack(String[] saved, LinearLayout packRow,
            ProgressBar progress, TextView stage, boolean arm64) {
            // Snapshot every parameter on the UI thread; the
            // background thread must never read live UI fields.
            final String appName = saved[0];
            final String pkg = saved[1];
            final int code = Integer.parseInt(saved[2]);
            final String versionName = saved[3];
            final Bitmap iconSnapshot = pickedIcon;
            final File projectSnapshot = currentProject;
            if (packing) return;
            packing = true;
            packRow.getChildAt(1).setEnabled(false);
            packRow.getChildAt(1).setAlpha(0.5f);
            progress.setVisibility(View.VISIBLE);
            stage.setText(I18n.t(this, "准备中…"));
            new Thread(() -> {
                try {
                    File tpl = ApkPackager.templateApk(this, arm64);
                    if (!templateValid(tpl, arm64)) {
                        downloadTemplate(arm64, (pct, text) ->
                                runOnUiThread(() -> {
                                    progress.setProgress(pct / 2);
                                    stage.setText(text);
                                }));
                    }
                    // vc375: output was packaged/<appName>.apk
                    // for every project -- two projects with the
                    // same app name silently overwrote each
                    // other's APK. One folder per project.
                    File outDir = new File(new File(
                            getExternalFilesDir(null), "packaged"),
                            packProjectDirName375(
                                    projectSnapshot.getName(),
                                    appName));
                    outDir.mkdirs();
                    File out = new File(outDir,
                            safeApkFileName(appName));
                    ApkPackager.Config cfg = new ApkPackager.Config();
                    cfg.appName = appName;
                    cfg.packageName = pkg;
                    cfg.versionName = versionName;
                    cfg.versionCode = code;
                    cfg.icon = iconSnapshot;
                    cfg.projectDir = projectSnapshot;
                    cfg.templateApk = tpl;
                    cfg.outputApk = out;
                    ApkPackager.pack(this, cfg, (pct, text) ->
                            runOnUiThread(() -> {
                                progress.setProgress(50 + pct / 2);
                                stage.setText(text);
                            }));
                    lastApk = out;
                    lastApkProject = projectSnapshot;
                    runOnUiThread(() -> {
                        packing = false;
                        if (isFinishing() || isDestroyed()) return;
                        packRow.getChildAt(1).setEnabled(true);
                        packRow.getChildAt(1).setAlpha(1f);
                        stage.setText(I18n.t(this, "打包完成：" + out.getName()
                                + "（" + humanSize(out.length()) + "）"));
                        if (projectSnapshot.equals(currentProject)) {
                            showPackResult(out);
                        }
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        packing = false;
                        if (isFinishing() || isDestroyed()) return;
                        packRow.getChildAt(1).setEnabled(true);
                        packRow.getChildAt(1).setAlpha(1f);
                        stage.setText(I18n.t(this, "打包失败"));
                        Ui.showInfoDialog(this, "打包失败",
                                String.valueOf(e.getMessage()));
                    });
                }
            }, "apk-pack").start();
    }

    /** Returns {appName, packageName, versionCode} or null after
     *  showing why the config is invalid. */
    private String[] validateAndSaveCfg(EditText nameInput,
            EditText pkgInput, EditText verName, EditText verCode) {
        String appName = nameInput.getText().toString().trim();
        String pkg = pkgInput.getText().toString().trim();
        if (appName.isEmpty()) {
            Ui.notice(this, "先填应用名");
            return null;
        }
        if (!pkg.matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+")) {
            Ui.notice(this, "包名格式不对，如 com.example.app");
            return null;
        }
        String versionName = verName.getText().toString().trim();
        if (versionName.isEmpty()) {
            Ui.notice(this, "先填版本名，如 1.0");
            return null;
        }
        int code;
        try {
            code = Integer.parseInt(verCode.getText().toString().trim());
            // vc374: Android rejects versionCode > 2100000000
            // at install; refuse it here with a clear message
            // instead of packing an uninstallable APK.
            if (code <= 0 || code > 2100000000)
                throw new NumberFormatException();
        } catch (Exception e) {
            Ui.notice(this, "版本号要填 1–2100000000 的整数");
            return null;
        }
        if (appName.length() > 80 || versionName.length() > 40) {
            Ui.notice(this, "应用名最多 80 字，版本名最多 40 字");
            return null;
        }
        try {
            projectCfg.put("appName", appName);
            projectCfg.put("packageName", pkg);
            projectCfg.put("versionName", versionName);
            projectCfg.put("versionCode", code);
            if (!saveCfg()) {
                Ui.notice(this, "配置保存失败，检查存储空间后重试");
                return null;
            }
        } catch (Exception e) {
            Ui.notice(this, "配置保存失败：" + e.getMessage());
            return null;
        }
        return new String[]{appName, pkg, String.valueOf(code),
                versionName};
    }

    private void showPackResult(File apk) {
        // Repeated packs replace the old install/share row instead
        // of stacking another pair of buttons each time.
        if (packResultRow != null && packResultRow.getParent() == body) {
            body.removeView(packResultRow);
        }
        packResultRow = actionRow();
        rowButton(packResultRow, "安装 " + apk.getName(), true,
                () -> installApk(apk));
        rowButton(packResultRow, "分享 APK", false,
                () -> shareApk(apk));
    }

    private Uri apkUri(File apk) {
        return SimpleFileProvider.uriFor(this, apk);
    }

    private void installApk(File apk) {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(apkUri(apk),
                "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(intent);
        } catch (Exception e) {
            Ui.notice(this, "打开安装器失败：" + e.getMessage());
        }
    }

    private void shareApk(File apk) {
        Intent intent = new Intent(Intent.ACTION_SEND);
        // octet-stream: the apk mime type has no share
        // handler on many devices (vc346 emulator: 没有应用
        // 可执行此操作); generic type reaches QQ/微信/文件.
        intent.setType("application/octet-stream");
        intent.putExtra(Intent.EXTRA_STREAM, apkUri(apk));
        intent.putExtra(Intent.EXTRA_TITLE, apk.getName());
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(intent, "分享 APK"));
    }

    /** Output file name is decoupled from the display name:
     *  path separators / traversal / control chars stripped,
     *  length capped, never empty. */
    /** vc375: per-project packaged-output folder name.
     *  Project folder name is the identity; app name alone
     *  collided across projects. Sanitised like the apk
     *  file name, never empty / traversal. */
    static String packProjectDirName375(String projectName,
                                        String appName) {
        String base = projectName == null ? "" : projectName
                .replaceAll("[/\\\\:*?\"<>|\\p{Cntrl}]", "_")
                .replaceAll("^\\.+", "").trim();
        if (base.length() > 40) base = base.substring(0, 40).trim();
        if (base.isEmpty() || base.equals(".") || base.equals("..")) {
            base = safeApkFileName(appName).replace(".apk", "");
        }
        return base;
    }

    static String safeApkFileName(String appName) {
        String base = appName == null ? "" : appName
                .replaceAll("[/\\\\:*?\"<>|\\p{Cntrl}]", "_")
                .replaceAll("^\\.+", "").trim();
        if (base.length() > 40) {
            int cut374 = 40;
            if (Character.isHighSurrogate(base.charAt(cut374 - 1)))
                cut374--;
            base = base.substring(0, cut374).trim();
        }
        if (base.isEmpty() || base.equals(".") || base.equals("..")) {
            base = "app";
        }
        return base + ".apk";
    }

    private static String sha256(File f) throws Exception {
        java.security.MessageDigest md =
                java.security.MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) {
            sb.append(String.format(java.util.Locale.ROOT, "%02x", b));
        }
        return sb.toString();
    }

    private boolean templateValid(File tpl, boolean arm64) {
        try {
            if (!tpl.isFile() || tpl.length() <= 1048576) {
                return false;
            }
            String key = tpl.getAbsolutePath() + "|" + tpl.length()
                    + "|" + tpl.lastModified() + "|" + arm64;
            synchronized (PackagingActivity.class) {
                if (key.equals(tplCacheKey)) return tplCacheOk;
            }
            boolean ok = sha256(tpl).equals(arm64
                    ? TEMPLATE_ARM64_SHA256
                    : TEMPLATE_ARM32_SHA256);
            synchronized (PackagingActivity.class) {
                tplCacheKey = key;
                tplCacheOk = ok;
            }
            return ok;
        } catch (Exception e) {
            return false;
        }
    }

    private void downloadTemplate(boolean arm64,
            ApkPackager.Progress progress) throws Exception {
        String url = PipCore.PACK_BASE_URL
                + "pynova-pack-apk-template.zip";
        progress.onProgress(0, "下载打包模板…");
        File dir = ApkPackager.templateDir(this);
        dir.mkdirs();
        File zipTmp = new File(dir, "template.zip.tmp");
        HttpURLConnection conn = (HttpURLConnection)
                new URL(url).openConnection();
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(60000);
        if (conn.getResponseCode() != 200) {
            throw new IllegalStateException(
                    "模板还没上传到库包仓库（HTTP "
                            + conn.getResponseCode() + "）");
        }
        long done = 0;
        try (InputStream in = conn.getInputStream();
             OutputStream os = new FileOutputStream(zipTmp)) {
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) {
                done += n;
                if (done > TEMPLATE_ZIP_SIZE + 1048576) {
                    throw new IllegalStateException("模板包大小异常");
                }
                os.write(buf, 0, n);
                progress.onProgress(
                        (int) Math.min(90, done * 90 / TEMPLATE_ZIP_SIZE),
                        "下载打包模板…");
            }
        }
        if (zipTmp.length() != TEMPLATE_ZIP_SIZE
                || !sha256(zipTmp).equals(TEMPLATE_ZIP_SHA256)) {
            zipTmp.delete();
            throw new IllegalStateException(
                    "模板包校验失败（大小/sha256 不符），已丢弃，请重试");
        }
        // Extract only the two exact template names, each to a
        // .tmp first, verify, then rename into place. Total
        // extracted bytes are capped.
        long extracted = 0;
        boolean foundArm64 = false, foundArm32 = false;
        try (ZipInputStream zip = new ZipInputStream(
                new FileInputStream(zipTmp))) {
            ZipEntry entry;
            byte[] buf = new byte[32768];
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (!name.equals("template-arm64.apk")
                        && !name.equals("template-arm32.apk")) {
                    continue;
                }
                File tmp = new File(dir, name + ".tmp");
                try (OutputStream os = new FileOutputStream(tmp)) {
                    int n;
                    while ((n = zip.read(buf)) > 0) {
                        extracted += n;
                        if (extracted > 64L * 1048576) {
                            throw new IllegalStateException(
                                    "模板解压大小超限");
                        }
                        os.write(buf, 0, n);
                    }
                }
                String expect = name.contains("arm64")
                        ? TEMPLATE_ARM64_SHA256 : TEMPLATE_ARM32_SHA256;
                if (!sha256(tmp).equals(expect)) {
                    tmp.delete();
                    throw new IllegalStateException(
                            "模板校验失败：" + name);
                }
                File dest = new File(dir, name);
                if (!tmp.renameTo(dest)) {
                    dest.delete();
                    if (!tmp.renameTo(dest)) {
                        throw new IllegalStateException(
                                "模板写入失败：" + name);
                    }
                }
                if (name.contains("arm64")) foundArm64 = true;
                else foundArm32 = true;
            }
        } finally {
            zipTmp.delete();
        }
        if (!foundArm64 || !foundArm32
                || !templateValid(ApkPackager.templateApk(this, arm64),
                        arm64)) {
            throw new IllegalStateException("模板包里没有对应架构的模板");
        }
        progress.onProgress(100, "模板已就绪");
    }

    // --------------------------------------------------------- misc

    @Override
    protected void onActivityResult(int requestCode, int resultCode,
            Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null
                || data.getData() == null) return;
        Uri uri = data.getData();
        if (requestCode == REQ_ICON) {
            try {
                // Sample down first: a huge photo must not OOM
                // just to become a 192px icon.
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                try (InputStream in = getContentResolver()
                        .openInputStream(uri)) {
                    BitmapFactory.decodeStream(in, null, bounds);
                }
                int sample = 1;
                while (bounds.outWidth / sample > 512
                        || bounds.outHeight / sample > 512) {
                    sample *= 2;
                }
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = sample;
                Bitmap bmp;
                try (InputStream in = getContentResolver()
                        .openInputStream(uri)) {
                    bmp = BitmapFactory.decodeStream(in, null, opts);
                }
                if (bmp == null) throw new IllegalStateException("读不到图片");
                pickedIcon = Bitmap.createScaledBitmap(bmp, 192, 192,
                        true);
                try (OutputStream out = new FileOutputStream(
                        new File(currentProject, "icon.png"))) {
                    pickedIcon.compress(Bitmap.CompressFormat.PNG, 100,
                            out);
                }
                showProject();
            } catch (Exception e) {
                Ui.notice(this, "图标读取失败：" + e.getMessage());
            }
        } else if (requestCode == REQ_IMPORT) {
            // Copy off the UI thread with a hard cap: importing
            // a huge file used to ANR and fill the cache.
            new Thread(() -> {
                try {
                    File tmp = new File(getCacheDir(),
                            "import-main.py");
                    long total = 0;
                    try (InputStream in = getContentResolver()
                            .openInputStream(uri);
                         OutputStream out = new FileOutputStream(tmp)) {
                        if (in == null) {
                            throw new IllegalStateException("读不到文件");
                        }
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            total += n;
                            if (total > 5L * 1048576) {
                                throw new IllegalStateException(
                                        "脚本太大（上限 5 MB）");
                            }
                            out.write(buf, 0, n);
                        }
                    }
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            importScriptAsProject(tmp);
                        }
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> Ui.notice(this,
                            "导入失败：" + e.getMessage()));
                }
            }, "pack-import").start();
        }
    }

    private String readQuiet(File f) {
        try {
            return Io.read(f);
        } catch (Exception e) {
            return "";
        }
    }

    /** vc375: dotfiles/dot-dirs in the project (top two
     *  levels, capped) that packaging will skip. */
    private static java.util.List<String> hiddenProjectFiles375(
            File root) {
        java.util.List<String> out = new ArrayList<>();
        collectHidden375(root, root, 0, out);
        return out;
    }

    private static void collectHidden375(File root, File dir,
            int depth, java.util.List<String> out) {
        if (depth > 2 || out.size() >= 8) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (out.size() >= 8) return;
            if (f.getName().startsWith(".")) {
                out.add(root.toURI().relativize(f.toURI()).getPath());
                continue;
            }
            if (f.isDirectory() && !Io.isSymlink(f)) {
                collectHidden375(root, f, depth + 1, out);
            }
        }
    }

    private void collectFiles(File dir, List<File> out) {
        collectFiles(dir, out, 0);
    }

    // Depth/count caps + no symlink dirs: a symlink cycle or a
    // huge tree used to hang/OOM the files tab on open.
    private void collectFiles(File dir, List<File> out, int depth) {
        if (depth > 12 || out.size() >= 2000) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        java.util.Arrays.sort(children,
                (a, b) -> a.getName().compareTo(b.getName()));
        for (File f : children) {
            if (out.size() >= 2000) return;
            if (f.isDirectory()) {
                if (!Io.isSymlink(f)) collectFiles(f, out, depth + 1);
            } else out.add(f);
        }
    }

    private void copyFile(File src, File dest) throws Exception {
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private void deleteRecursive(File f) {
        if (Io.isSymlink(f)) {
            f.delete();
            return;
        }
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        f.delete();
    }
}
