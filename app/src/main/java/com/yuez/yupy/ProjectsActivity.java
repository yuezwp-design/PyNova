package com.yuez.yupy;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

public class ProjectsActivity extends Activity {
    private static final int REQ_DIRECTORY = 31;

    private Prefs prefs;
    private LinearLayout list;
    private TextView titleView;
    private TextView subtitleView;
    private TextView actionBtn;
    private String currentProject; // internal project name, null = project list
    private Prefs.ExternalProject currentExternal; // non-null = external file list

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        prefs = new Prefs(this);
        buildUi();
        showProjects();
    }

    private void buildUi() {
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        LinearLayout bar = Ui.row(this);
        bar.setBackgroundColor(Ui.CARD);
        bar.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
        android.widget.ImageView back = Ui.iconBtn(this, R.drawable.ic_back, "返回");
        back.setOnClickListener(v -> onBackPressed());
        bar.addView(back);
        LinearLayout titles = Ui.col(this);
        titleView = Ui.text(this, "项目", 17, Ui.TEXT, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titles.addView(titleView);
        subtitleView = Ui.text(this, "多文件项目，入口文件可直接运行", 12, Ui.MUTED, false);
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams sp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.dp(this, 2);
        titles.addView(subtitleView, sp);
                // Full title/subtitle always in content descriptions,
        // however often the text changes (ellipsis + tap = full).
        android.text.TextWatcher descSync = new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int s2, int n2, int a2) {}
            @Override public void onTextChanged(CharSequence c, int s2, int n2, int a2) {}
            @Override public void afterTextChanged(android.text.Editable e) {
                titleView.setContentDescription(titleView.getText());
                subtitleView.setContentDescription(subtitleView.getText());
            }
        };
        titleView.addTextChangedListener(descSync);
        subtitleView.addTextChangedListener(descSync);
        titleView.setContentDescription(titleView.getText());
        subtitleView.setContentDescription(subtitleView.getText());
        titles.setMinimumHeight(Ui.dp(this, 44));
        titles.setGravity(android.view.Gravity.CENTER_VERTICAL);
        titles.setClickable(true);
        titles.setOnClickListener(v -> Ui.showInfoDialog(this, "完整标题",
                titleView.getText() + "\n" + subtitleView.getText()));
        bar.addView(titles, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        actionBtn = Ui.button(this, "新建项目", true);
        actionBtn.setMinHeight(Ui.dp(this, 40));
        actionBtn.setPadding(Ui.dp(this, 12), Ui.dp(this, 6),
                Ui.dp(this, 12), Ui.dp(this, 6));
        actionBtn.setOnClickListener(v -> {
            if (currentExternal != null) {
                returnTree(currentExternal);
            } else if (currentProject == null) {
                createProjectDialog();
            } else {
                createFileDialog();
            }
        });
        bar.addView(actionBtn);
        root.addView(bar, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        list = Ui.col(this);
        list.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 24));
        scroll.addView(list);
        root.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        Ui.safeBottom(root);
        setContentView(root);
    }

    private List<File> sortedDirs(File dir) {
        List<File> out = new ArrayList<>();
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File k : kids) {
                // Hide scratch/mirror storage, it is not a user project.
                if (k.isDirectory() && !k.getName().startsWith(".")
                        && !k.getName().equals("临时运行")) {
                    out.add(k);
                }
            }
        }
        out.sort(Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    private List<File> sortedFiles(File dir) {
        List<File> out = new ArrayList<>();
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File k : kids) if (k.isFile()) out.add(k);
        }
        out.sort((a, b) -> {
            boolean ap = a.getName().endsWith(".py");
            boolean bp = b.getName().endsWith(".py");
            if (ap != bp) return ap ? -1 : 1;
            return a.getName().compareToIgnoreCase(b.getName());
        });
        return out;
    }

    // ---------- Project list (internal + external folders) ----------

    private void showProjects() {
        currentProject = null;
        currentExternal = null;
        titleView.setText("项目");
        subtitleView.setText("多文件项目，入口文件可直接运行");
        actionBtn.setText("新建项目");
        list.removeAllViews();

        list.addView(Ui.listRow(this, R.drawable.ic_plus, "添加项目",
                "从内部存储选一个文件夹，直接加为项目",
                () -> {
                    Intent i = new Intent(this, DirectoryActivity.class);
                    i.putExtra("fromProjects", true);
                    startActivityForResult(i, REQ_DIRECTORY);
                }, null));

        // 临时运行 is UI-reachable (snapshot/temp outputs the
        // user may need to open), just not counted as a project.
        File tempDir = TempFiles.dir(this);
        int tempCount = tempDir.isDirectory()
                ? sortedFiles(tempDir).size() : 0;
        list.addView(Ui.listRow(this, R.drawable.ic_folder, "临时运行",
                tempCount + " 个临时文件 · 运行快照与临时输出，自动清理",
                () -> showFiles("临时运行"), null));

        List<File> projects = sortedDirs(prefs.projectsDir());
        List<Prefs.ExternalProject> external = prefs.externalProjects();
        if (projects.isEmpty() && external.isEmpty()) {
            list.addView(Ui.emptyState(this, R.drawable.ic_layers, "还没有项目",
                    "点右上角新建一个项目，或添加手机里的代码文件夹。"));
            Ui.enterChildren(list, 10);
            return;
        }
        if (!projects.isEmpty()) {
            list.addView(Ui.sectionTitle(this, "应用内项目"));
            for (File project : projects) {
                int fileCount = sortedFiles(project).size();
                String entry = prefs.entryOf(project.getName());
                list.addView(Ui.listRow(this, R.drawable.ic_layers, project.getName(),
                        fileCount + " 个文件 · 入口 " + entry,
                        () -> showFiles(project.getName()),
                        () -> projectMenu(project)));
            }
        }
        if (!external.isEmpty()) {
            list.addView(Ui.sectionTitle(this, "外部文件夹项目"));
            for (Prefs.ExternalProject e : external) {
                list.addView(Ui.listRow(this, R.drawable.ic_folder, e.name,
                        "外部文件夹 · 保存写回原文件",
                        () -> showExternalFiles(e),
                        () -> externalMenu(e)));
            }
        }
        Ui.enterChildren(list, 10);
    }

    // ---------- Internal project files ----------

    /** 临时运行 lives in cache; real projects under projectsDir. */
    private File projectDirFor(String projectName) {
        if (TempFiles.DIR_NAME.equals(projectName)) {
            return TempFiles.dir(this);
        }
        return new File(prefs.projectsDir(), projectName);
    }

    private void showFiles(String projectName) {
        currentProject = projectName;
        currentExternal = null;
        titleView.setText(projectName);
        subtitleView.setText("点文件打开编辑，长按更多操作");
        actionBtn.setText("新建文件");
        list.removeAllViews();
        File dir = projectDirFor(projectName);
        String entry = prefs.entryOf(projectName);
        File entryFile = new File(dir, entry);

        list.addView(runEntryRow(entryFile.isFile() ? entry
                        : entry + "（不存在，请长按文件设为入口）",
                () -> {
                    if (entryFile.isFile()) returnResult("run", entryFile);
                    else Ui.notice(this, "入口文件不存在，先新建或长按文件设为入口");
                }));

        List<File> files = sortedFiles(dir);
        if (files.isEmpty()) {
            list.addView(Ui.emptyState(this, R.drawable.ic_code, "项目里还没有文件",
                    "点右上角新建文件，比如 main.py。"));
        }
        for (File f : files) {
            boolean isEntry = f.getName().equals(entry);
            String sub = Io.humanSize(f.length()) + (isEntry ? " · 入口文件" : "");
            list.addView(Ui.listRow(this,
                    f.getName().endsWith(".py") ? R.drawable.ic_code : R.drawable.ic_file,
                    f.getName(), sub,
                    () -> returnResult("open", f),
                    () -> fileMenu(dir, f)));
        }
        Ui.enterChildren(list, 10);
    }

    // ---------- External folder project files ----------

    private String externalEntryKey(Prefs.ExternalProject e) {
        return "ext:" + Integer.toHexString(e.treeUri.hashCode());
    }

    private void showExternalFiles(Prefs.ExternalProject e) {
        currentProject = null;
        currentExternal = e;
        titleView.setText(e.name);
        subtitleView.setText("外部文件夹 · 点文件打开，长按更多操作");
        actionBtn.setText("打开项目");
        list.removeAllViews();

        Uri treeUri = Uri.parse(e.treeUri);
        if (!DirectoryActivity.hasPersistedAccess(this, treeUri)) {
            list.addView(Ui.emptyState(this, R.drawable.ic_lock, "文件夹授权已失效",
                    "PyNova 对这个文件夹的访问授权已被撤销。请重新选择原来的文件夹授权，"
                            + "文件还在原路径，没有被移动。"));
            list.addView(Ui.listRow(this, R.drawable.ic_folder, "重新授权这个文件夹",
                    "打开目录页重新选择",
                    () -> {
                        Intent i = new Intent(this, DirectoryActivity.class);
                        i.putExtra("fromProjects", true);
                        startActivityForResult(i, REQ_DIRECTORY);
                    }, null));
            Ui.enterChildren(list, 10);
            return;
        }
        List<DirectoryActivity.Doc> docs = DirectoryActivity.listChildren(this, treeUri);
        List<DirectoryActivity.Doc> files = new ArrayList<>();
        for (DirectoryActivity.Doc d : docs) if (!d.isDir) files.add(d);

        String entryName = prefs.entryOf(externalEntryKey(e));
        DirectoryActivity.Doc entry = null;
        for (DirectoryActivity.Doc d : files) {
            if (d.name.equals(entryName)) { entry = d; break; }
        }
        if (entry == null) {
            for (DirectoryActivity.Doc d : files) {
                if (d.name.endsWith(".py")) { entry = d; break; }
            }
        }
        final DirectoryActivity.Doc entryDoc = entry;
        list.addView(runEntryRow(entryDoc != null ? entryDoc.name
                        : "没有可运行的 .py 文件",
                () -> {
                    if (entryDoc != null) returnExternal("run", e, entryDoc);
                    else Ui.notice(this, "这个文件夹里没有 .py 文件");
                }));

        if (files.isEmpty()) {
            list.addView(Ui.emptyState(this, R.drawable.ic_folder, "文件夹里还没有文件",
                    "把 .py 文件放进这个文件夹后，回来就能打开和运行。"));
        }
        for (DirectoryActivity.Doc d : files) {
            boolean isEntry = entryDoc != null && d.name.equals(entryDoc.name);
            String size = d.size >= 0 ? Io.humanSize(d.size) : "外部文件";
            list.addView(Ui.listRow(this,
                    d.name.endsWith(".py") ? R.drawable.ic_code : R.drawable.ic_file,
                    d.name, size + (isEntry ? " · 入口文件" : ""),
                    () -> returnExternal("open", e, d),
                    () -> externalFileMenu(e, d)));
        }
        Ui.enterChildren(list, 10);
    }

    private View runEntryRow(String entryLabel, Runnable run) {
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.flatTint(this, Ui.BLUE_SOFT));
        row.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10));
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageResource(R.drawable.ic_run_file);
        iv.setColorFilter(Ui.BLUE_DARK);
        int pad = Ui.dp(this, 7);
        iv.setPadding(pad, pad, pad, pad);
        row.addView(iv, Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        row.addView(Ui.spacer(this, 8, 1));
        LinearLayout texts = Ui.col(this);
        texts.addView(Ui.text(this, "运行入口文件", 15, Ui.TEXT, true));
        TextView sub = Ui.text(this, entryLabel, 12, Ui.MUTED, false);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams sp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.dp(this, 2);
        texts.addView(sub, sp);
        row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView runBtn = Ui.button(this, "运行", true);
        runBtn.setMinHeight(Ui.dp(this, 40));
        runBtn.setOnClickListener(v -> run.run());
        row.addView(runBtn);
        LinearLayout.LayoutParams p = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.bottomMargin = Ui.dp(this, 4);
        row.setLayoutParams(p);
        return row;
    }

    // ---------- Results ----------

    private void returnResult(String action, File f) {
        Intent data = new Intent();
        data.putExtra("action", action);
        data.putExtra("path", f.getAbsolutePath());
        setResult(RESULT_OK, data);
        finish();
    }

    private void returnExternal(String action, Prefs.ExternalProject e,
                                DirectoryActivity.Doc d) {
        Intent data = new Intent();
        data.putExtra("action", action);
        data.putExtra("uri", d.uri.toString());
        data.putExtra("treeUri", e.treeUri);
        data.putExtra("name", d.name);
        data.putExtra("projectName", e.name);
        setResult(RESULT_OK, data);
        finish();
    }

    private void returnTree(Prefs.ExternalProject e) {
        Intent data = new Intent();
        data.putExtra("action", "openTree");
        data.putExtra("treeUri", e.treeUri);
        data.putExtra("name", e.name);
        setResult(RESULT_OK, data);
        finish();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_DIRECTORY || resultCode != RESULT_OK || data == null) {
            if (requestCode == REQ_DIRECTORY) showProjects();
            return;
        }
        // Folder/file chosen in DirectoryActivity: hand straight to the editor.
        setResult(RESULT_OK, data);
        finish();
    }

    // ---------- Create / rename / delete (custom Ui dialogs & menus) ----------

    private void createProjectDialog() {
        Ui.showInputDialog(this, "新建项目", "项目名", "", "创建", value -> {
            String name = Io.sanitizeName(value, "");
            if (name.isEmpty()) { Ui.notice(this, "项目名不能为空"); return; }
            File dir = new File(prefs.projectsDir(), name);
            if (dir.exists()) { Ui.notice(this, "已有同名项目"); return; }
            try {
                Io.write(new File(dir, "main.py"), "print(\"你好，PyNova！\")\n");
                prefs.setEntryOf(name, "main.py");
                showFiles(name);
            } catch (Exception e) {
                Ui.notice(this, "创建失败：" + e.getMessage());
            }
        });
    }

    private void createFileDialog() {
        Ui.showInputDialog(this, "新建文件", "文件名，如 utils.py", "", "创建", value -> {
            String name = Io.sanitizeName(value, "");
            if (name.isEmpty()) { Ui.notice(this, "文件名不能为空"); return; }
            if (!name.contains(".")) name += ".py";
            File f = new File(projectDirFor(currentProject), name);
            if (f.exists()) { Ui.notice(this, "已有同名文件"); return; }
            try {
                Io.write(f, name.endsWith(".py") ? "# " + name + "\n" : "");
                showFiles(currentProject);
            } catch (Exception e) {
                Ui.notice(this, "创建失败：" + e.getMessage());
            }
        });
    }

    private void projectMenu(File project) {
        Ui.showMenu(this, null, project.getName(), Arrays.asList(
                new Ui.MenuItem(R.drawable.ic_open, "打开",
                        () -> showFiles(project.getName())),
                new Ui.MenuItem(R.drawable.ic_edit, "重命名",
                        () -> renameProject(project)),
                new Ui.MenuItem(R.drawable.ic_trash, "删除项目", true,
                        () -> confirmDeleteProject(project))
        ), false);
    }

    private void renameProject(File project) {
        Ui.showInputDialog(this, "重命名项目", "新项目名", project.getName(), "确定", value -> {
            String name = Io.sanitizeName(value, "");
            if (name.isEmpty()) { Ui.notice(this, "项目名不能为空"); return; }
            File target = new File(prefs.projectsDir(), name);
            if (target.exists()) { Ui.notice(this, "已有同名项目"); return; }
            String entry = prefs.entryOf(project.getName());
            if (project.renameTo(target)) {
                prefs.setEntryOf(name, entry);
                showProjects();
            } else {
                Ui.notice(this, "重命名失败");
            }
        });
    }

    private void confirmDeleteProject(File project) {
        Ui.showDialog(this, "删除项目？",
                "「" + project.getName() + "」里的所有文件都会被删除，不能恢复。",
                null,
                new String[]{"取消", "删除"},
                new boolean[]{false, true},
                new Ui.DialogButton[]{null, () -> {
                    Io.deleteRecursive(project);
                    showProjects();
                }});
    }

    private void fileMenu(File dir, File f) {
        Ui.showMenu(this, null, f.getName(), Arrays.asList(
                new Ui.MenuItem(R.drawable.ic_open, "打开编辑",
                        () -> returnResult("open", f)),
                new Ui.MenuItem(R.drawable.ic_run_file, "运行这个文件",
                        () -> returnResult("run", f)),
                new Ui.MenuItem(R.drawable.ic_check, "设为入口文件", () -> {
                    prefs.setEntryOf(currentProject, f.getName());
                    Ui.notice(this, "已设为入口：" + f.getName());
                    showFiles(currentProject);
                }),
                new Ui.MenuItem(R.drawable.ic_edit, "重命名",
                        () -> renameFile(dir, f)),
                new Ui.MenuItem(R.drawable.ic_trash, "删除文件", true,
                        () -> confirmDeleteFile(f))
        ), false);
    }

    private void renameFile(File dir, File f) {
        Ui.showInputDialog(this, "重命名文件", "新文件名", f.getName(), "确定", value -> {
            String name = Io.sanitizeName(value, "");
            if (name.isEmpty()) { Ui.notice(this, "文件名不能为空"); return; }
            File target = new File(dir, name);
            if (target.exists()) { Ui.notice(this, "已有同名文件"); return; }
            boolean wasEntry = prefs.entryOf(currentProject).equals(f.getName());
            if (f.renameTo(target)) {
                if (wasEntry) prefs.setEntryOf(currentProject, name);
                showFiles(currentProject);
            } else {
                Ui.notice(this, "重命名失败");
            }
        });
    }

    private void confirmDeleteFile(File f) {
        Ui.showDialog(this, "删除文件？",
                "「" + f.getName() + "」会被删除，不能恢复。",
                null,
                new String[]{"取消", "删除"},
                new boolean[]{false, true},
                new Ui.DialogButton[]{null, () -> {
                    f.delete();
                    prefs.removeRecent(f.getAbsolutePath());
                    showFiles(currentProject);
                }});
    }

    private void externalMenu(Prefs.ExternalProject e) {
        Ui.showMenu(this, null, e.name, Arrays.asList(
                new Ui.MenuItem(R.drawable.ic_open, "在编辑器打开项目",
                        "打开文件夹里的 .py 文件",
                        () -> returnTree(e)),
                new Ui.MenuItem(R.drawable.ic_folder, "查看文件",
                        () -> showExternalFiles(e)),
                new Ui.MenuItem(R.drawable.ic_trash, "移除记录", true,
                        () -> confirmRemoveExternal(e))
        ), false);
    }

    private void confirmRemoveExternal(Prefs.ExternalProject e) {
        Ui.showDialog(this, "移除「" + e.name + "」？",
                "只移除 PyNova 里的项目记录，不会删除文件夹和里面的任何文件。",
                null,
                new String[]{"取消", "移除"},
                new boolean[]{false, true},
                new Ui.DialogButton[]{null, () -> {
                    prefs.removeExternalProject(e.treeUri);
                    showProjects();
                }});
    }

    private void externalFileMenu(Prefs.ExternalProject e, DirectoryActivity.Doc d) {
        Ui.showMenu(this, null, d.name, Arrays.asList(
                new Ui.MenuItem(R.drawable.ic_open, "打开编辑",
                        () -> returnExternal("open", e, d)),
                new Ui.MenuItem(R.drawable.ic_run_file, "运行这个文件",
                        () -> returnExternal("run", e, d)),
                new Ui.MenuItem(R.drawable.ic_check, "设为入口文件", () -> {
                    prefs.setEntryOf(externalEntryKey(e), d.name);
                    Ui.notice(this, "已设为入口：" + d.name);
                    showExternalFiles(e);
                })
        ), false);
    }

    @Override
    public void onBackPressed() {
        if (currentProject != null || currentExternal != null) {
            showProjects();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.recreateIfThemeStale(this);
    }
}
