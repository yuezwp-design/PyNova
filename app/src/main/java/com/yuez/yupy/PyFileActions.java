package com.yuez.yupy;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * .py 专属功能菜单项（文件管理多选「更多」）：
 * - 恰好选中一个内部 .py：五项全部可用，带文件预填到真实功能页。
 * - 选中多个（含多个 .py）：加密分享批量可用（逐个加密）；
 *   打包/小组件/断点/性能一次只处理一个文件，置灰并在标签
 *   写明「单选可用」，不假装能批量。
 * - 外部 SAF .py：先把内容导入内部 projects/导入，再走同样的
 *   五项（单选）或批量加密（多选）；导入失败明确报错，
 *   原外部文件不修改。
 */
final class PyFileActions {
    private PyFileActions() {}

    static boolean isPy(File f) {
        return f != null && f.isFile()
                && f.getName().toLowerCase(Locale.ROOT)
                        .endsWith(".py");
    }

    static boolean isPyName(String name) {
        return name != null
                && name.toLowerCase(Locale.ROOT).endsWith(".py");
    }

    private static final int[] ICONS = {
            R.drawable.ic_lock, R.drawable.ic_package,
            R.drawable.ic_layers, R.drawable.ic_bug,
            R.drawable.ic_tools};
    private static final String[] LABELS = {
            "加密分享", "打包成 App", "添加到桌面小组件",
            "断点调试", "性能分析"};

    private static void launch(Activity activity, int kind,
                               String path) {
        Intent intent;
        switch (kind) {
            case 0:
                intent = new Intent(activity, ToolsActivity.class);
                intent.putExtra("tab", 7);
                break;
            case 1:
                intent = new Intent(activity,
                        PackagingActivity.class);
                break;
            case 2:
                intent = new Intent(activity,
                        WidgetConfigActivity.class);
                break;
            case 3:
                intent = new Intent(activity, ToolsActivity.class);
                intent.putExtra("tab", 0);
                break;
            default:
                intent = new Intent(activity, ToolsActivity.class);
                intent.putExtra("tab", 1);
                break;
        }
        intent.putExtra("path", path);
        activity.startActivity(intent);
    }

    /** Single internal .py: all five actions. */
    static void addItems(Activity activity, List<Ui.MenuItem> items,
                         File file, Runnable beforeLaunch) {
        if (!isPy(file)) return;
        String path = file.getAbsolutePath();
        for (int kind = 0; kind < LABELS.length; kind++) {
            final int k = kind;
            items.add(new Ui.MenuItem(ICONS[k], LABELS[k], () -> {
                if (beforeLaunch != null) beforeLaunch.run();
                launch(activity, k, path);
            }));
        }
    }

    private static void addDisabledSingles(List<Ui.MenuItem> items) {
        for (int kind = 1; kind < LABELS.length; kind++) {
            items.add(Ui.MenuItem.disabled(ICONS[kind],
                    LABELS[kind],
                    "单选一个 .py 可用"));
        }
    }

    /**
     * Multi-selection: batch encrypt-share for the .py files
     * among the selection; single-file actions disabled with
     * the reason in the label. No .py selected -> no py items.
     */
    static void addMultiItems(Activity activity,
                              List<Ui.MenuItem> items,
                              List<File> files,
                              Runnable beforeLaunch) {
        List<String> paths = new ArrayList<>();
        for (File f : files) {
            if (isPy(f)) paths.add(f.getAbsolutePath());
        }
        if (paths.isEmpty()) return;
        items.add(new Ui.MenuItem(R.drawable.ic_lock,
                "加密分享（" + paths.size() + " 个 .py）", () -> {
                    if (beforeLaunch != null) beforeLaunch.run();
                    Intent intent = new Intent(activity,
                            ToolsActivity.class);
                    intent.putExtra("tab", 7);
                    intent.putExtra("paths",
                            paths.toArray(new String[0]));
                    activity.startActivity(intent);
                }));
        addDisabledSingles(items);
    }

    /** External SAF selection: import first, then act. */
    static void addExternalItems(Activity activity,
                                 List<Ui.MenuItem> items,
                                 List<DirectoryActivity.Doc> docs,
                                 Runnable beforeLaunch) {
        List<DirectoryActivity.Doc> pys = new ArrayList<>();
        for (DirectoryActivity.Doc d : docs) {
            if (!d.isDir && isPyName(d.name)) pys.add(d);
        }
        if (pys.isEmpty()) return;
        if (pys.size() == 1 && docs.size() == 1) {
            DirectoryActivity.Doc doc = pys.get(0);
            for (int kind = 0; kind < LABELS.length; kind++) {
                final int k = kind;
                items.add(new Ui.MenuItem(ICONS[k],
                        LABELS[k] + "（导入后）", () -> {
                            if (beforeLaunch != null) {
                                beforeLaunch.run();
                            }
                            importThen(activity,
                                    Collections.singletonList(doc),
                                    imported -> launch(activity, k,
                                            imported.get(0)
                                                    .getAbsolutePath()));
                        }));
            }
            return;
        }
        items.add(new Ui.MenuItem(R.drawable.ic_lock,
                "加密分享（" + pys.size() + " 个 .py，导入后）",
                () -> {
                    if (beforeLaunch != null) beforeLaunch.run();
                    importThen(activity, pys, imported -> {
                        String[] paths =
                                new String[imported.size()];
                        for (int i = 0; i < imported.size(); i++) {
                            paths[i] = imported.get(i)
                                    .getAbsolutePath();
                        }
                        Intent intent = new Intent(activity,
                                ToolsActivity.class);
                        intent.putExtra("tab", 7);
                        intent.putExtra("paths", paths);
                        activity.startActivity(intent);
                    });
                }));
        addDisabledSingles(items);
    }

    private interface Imported {
        void run(List<File> files);
    }

    private static void importThen(Activity activity,
                                   List<DirectoryActivity.Doc> docs,
                                   Imported done) {
        Ui.notice(activity, "正在导入到内部…");
        new Thread(() -> {
            List<File> out = new ArrayList<>();
            String error = null;
            try {
                File dir = new File(
                        new Prefs(activity).projectsDir(), "导入");
                if (!dir.exists() && !dir.mkdirs()) {
                    throw new Exception("建不了导入文件夹");
                }
                for (DirectoryActivity.Doc doc : docs) {
                    out.add(importOne(activity, dir, doc));
                }
            } catch (Exception e) {
                error = e.getMessage() == null
                        ? e.toString() : e.getMessage();
            }
            final String err = error;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing()
                        || activity.isDestroyed()) return;
                if (err != null) {
                    Ui.showInfoDialog(activity, "导入失败",
                            "外部 .py 没能导入内部，功能没有执行。\n"
                                    + err);
                    return;
                }
                Ui.notice(activity, "已导入 projects/导入");
                done.run(out);
            });
        }).start();
    }

    private static File importOne(Activity activity, File dir,
                                  DirectoryActivity.Doc doc)
            throws Exception {
        String name = new File(doc.name).getName()
                .replaceAll("[\\\\/:*?\"<>|]", "_");
        if (!isPyName(name)) name += ".py";
        File out = new File(dir, name);
        int seq = 1;
        while (out.exists()) {
            String base = name.substring(0, name.length() - 3);
            out = new File(dir, base + "-" + (seq++) + ".py");
        }
        Uri uri = doc.uri;
        long total = 0;
        boolean ok = false;
        try (InputStream in = activity.getContentResolver()
                        .openInputStream(uri);
             OutputStream os = new FileOutputStream(out)) {
            if (in == null) {
                throw new Exception("读不到 " + doc.name);
            }
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 20L * 1024 * 1024) {
                    throw new Exception(
                            doc.name + " 太大（上限 20 MB）");
                }
                os.write(buf, 0, n);
            }
            ok = true;
        } finally {
            if (!ok) out.delete();
        }
        return out;
    }
}
