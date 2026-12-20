package com.yuez.yupy;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Single owner of the 临时运行 (temp run / snapshot) directory,
 * which lives in the app cache (getCacheDir()/临时运行), never
 * inside the projects root: scratch copies are not user projects
 * and the system may reclaim them. Legacy projects/临时运行
 * contents are migrated into cache once, then removed.
 *
 * Every scratch copy the app makes — editor snapshots (快照-*),
 * run-selection / AI code blocks, terminal -c, headless tool runs —
 * lives here, never in a real project. The directory is bounded:
 * cleanup runs on app start (YuPyApp, background thread) and before
 * every new temp write, so it cannot grow without limit even if the
 * user never opens a page that writes temp files again.
 *
 * Rules (newest first):
 * - .py snapshots: older than 12h are deleted, at most 12 kept,
 *   at most 8MB total.
 * - Other files (run outputs such as saved figures): at most 50
 *   kept and at most 64MB total, oldest deleted first. No age
 *   limit: an output the user may still want is not silently
 *   aged out, it is only bounded.
 * - Sub-directories are cleaned the same way; empty ones older
 *   than 24h (e.g. __pycache__) are removed.
 */
final class TempFiles {
    static final String DIR_NAME = "临时运行";
    static final int MAX_PY_FILES = 12;
    static final long MAX_PY_BYTES = 8L * 1024 * 1024;
    static final long PY_MAX_AGE_MS = 12L * 60 * 60 * 1000;
    static final int MAX_OTHER_FILES = 50;
    static final long MAX_OTHER_BYTES = 64L * 1024 * 1024;

    private TempFiles() {}

    private static long lastCleanupAt;

    /** Temp dir in cache, cleaned before return (throttled: a full
     *  recursive scan + sort on every temp write is wasted work;
     *  bounds still hold because cleanup runs at app start and at
     *  most once a minute after that). */
    static synchronized File dir(Context ctx) {
        File dir = new File(ctx.getCacheDir(), DIR_NAME);
        if (!dir.exists()) dir.mkdirs();
        migrateLegacy(ctx, dir);
        long now = System.currentTimeMillis();
        if (now - lastCleanupAt >= 60_000L) {
            lastCleanupAt = now;
            cleanup(dir);
        }
        return dir;
    }

    /** Temp dir without cleanup/migration side effects, for listing:
     *  merely looking at 临时运行 must never delete from it. */
    static File peekDir(Context ctx) {
        return new File(ctx.getCacheDir(), DIR_NAME);
    }

    /**
     * Recursive listing of the temp-run area for
     * list_project_files(area=temp): newest first, bounded.
     * Rows are {name, relativePath, absolutePath, size, modified}.
     */
    static java.util.List<Object[]> listTemp(Context ctx, int max) {
        java.util.List<Object[]> rows = new ArrayList<>();
        File dir = peekDir(ctx);
        if (dir.isDirectory()) collectRows(dir, dir, rows, 0);
        rows.sort((a, b) -> Long.compare((Long) b[4], (Long) a[4]));
        if (rows.size() > max) {
            return new ArrayList<>(rows.subList(0, max));
        }
        return rows;
    }

    private static void collectRows(File root, File dir,
                                    java.util.List<Object[]> rows,
                                    int depth) {
        if (depth > 4) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        String rootPath = root.getAbsolutePath();
        for (File kid : kids) {
            // Never follow a symlink out of the temp area: listing
            // (and cleanup below) must stay inside cache/临时运行.
            if (Io.isSymlink(kid)) continue;
            if (kid.isDirectory()) {
                collectRows(root, kid, rows, depth + 1);
            } else if (kid.isFile()) {
                String abs = kid.getAbsolutePath();
                String rel = abs.startsWith(rootPath + "/")
                        ? abs.substring(rootPath.length() + 1)
                        : kid.getName();
                rows.add(new Object[]{kid.getName(), rel, abs,
                        kid.length(), kid.lastModified()});
            }
        }
    }

    private static boolean legacyMigrated;

    /** One-time move of legacy projects/临时运行 into cache. */
    private static void migrateLegacy(Context ctx, File dir) {
        if (legacyMigrated) return;
        // Mark attempted for this process even on failure (no scan
        // on every temp write), but only delete the legacy tree
        // when the copy fully succeeded below.
        legacyMigrated = true;
        try {
            File legacy = new File(new Prefs(ctx).projectsDir(), DIR_NAME);
            if (!legacy.isDirectory()
                    || legacy.getCanonicalPath().equals(
                            dir.getCanonicalPath())) return;
            if (copyTree(legacy, dir)) deleteTree(legacy);
        } catch (Exception ignored) {
        }
    }

    private static boolean copyTree(File from, File to) {
        boolean ok = true;
        File[] kids = from.listFiles();
        if (kids == null) return true;
        if (!to.exists()) to.mkdirs();
        for (File kid : kids) {
            if (Io.isSymlink(kid)) continue; // link itself stays legacy-side
            File dest = new File(to, kid.getName());
            if (kid.isDirectory()) {
                ok &= copyTree(kid, dest);
            } else if (dest.exists() && dest.length() != kid.length()) {
                // Same name, different content: keeping both is
                // impossible here, so fail the migration and keep
                // the legacy tree instead of deleting the original.
                ok = false;
            } else if (!dest.exists()) {
                try (java.io.InputStream in =
                             new java.io.FileInputStream(kid);
                     java.io.OutputStream out =
                             new java.io.FileOutputStream(dest)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    dest.setLastModified(kid.lastModified());
                } catch (Exception e) {
                    ok = false;
                }
            }
        }
        return ok;
    }

    private static void deleteTree(File f) {
        if (Io.isSymlink(f)) { f.delete(); return; }
        File[] kids = f.listFiles();
        if (kids != null) for (File kid : kids) deleteTree(kid);
        f.delete();
    }

    /** True when a path is one of our temp/snapshot copies. */
    static boolean isTempPath(String path) {
        if (path == null || path.isEmpty()) return false;
        File f = new File(path);
        File parent = f.getParentFile();
        if (parent != null && DIR_NAME.equals(parent.getName())) return true;
        String name = f.getName();
        return name.startsWith("快照-")
                || name.startsWith("ai_run_")
                || name.startsWith("extra_")
                || name.equals("selection.py")
                || name.equals("terminal-c.py")
                || name.equals("ai_code.py");
    }

    /** Human label shown in UI / tool results for a temp copy. */
    static String labelFor(String path) {
        if (!isTempPath(path)) return "";
        String name = new File(path).getName();
        if (name.startsWith("快照-")) return "运行快照（临时副本）";
        return "临时副本（运行快照）";
    }

    static synchronized void cleanup(File dir) {
        try {
            if (dir == null || !dir.isDirectory()) return;
            List<File> py = new ArrayList<>();
            List<File> other = new ArrayList<>();
            collect(dir, py, other, 0);
            long cutoff = System.currentTimeMillis() - PY_MAX_AGE_MS;
            prune(py, MAX_PY_FILES, MAX_PY_BYTES, cutoff);
            prune(other, MAX_OTHER_FILES, MAX_OTHER_BYTES, 0L);
            removeEmptyDirs(dir, cutoff, true);
        } catch (Throwable ignored) {
            // Cleanup is best-effort; never block a run on it.
        }
    }

    private static void collect(File dir, List<File> py,
                                List<File> other, int depth) {
        // Deep trees (extracted datasets) must still be bounded;
        // 16 levels covers real nesting without stack risk.
        if (depth > 16) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File kid : kids) {
            if (Io.isSymlink(kid)) {
                // Prune may delete the link itself, never its target.
                other.add(kid);
            } else if (kid.isDirectory()) {
                collect(kid, py, other, depth + 1);
            } else if (kid.isFile()) {
                if (kid.getName().toLowerCase(Locale.US).endsWith(".py")) {
                    py.add(kid);
                } else {
                    other.add(kid);
                }
            }
        }
    }

    /** Keep newest maxFiles / maxBytes; delete the rest (and aged). */
    private static void prune(List<File> files, int maxFiles,
                              long maxBytes, long cutoff) {
        files.sort((a, b) -> Long.compare(
                b.lastModified(), a.lastModified()));
        long keptBytes = 0;
        for (int i = 0; i < files.size(); i++) {
            File f = files.get(i);
            boolean aged = cutoff > 0 && f.lastModified() < cutoff;
            // The newest file is never size-pruned: a single run
            // output over the byte budget (e.g. a big saved figure)
            // used to vanish at the next cleanup. Bounds resume
            // from the second-newest file on.
            // Grace period: a file written in the last 10
            // minutes may still be running / referenced.
            boolean fresh = f.lastModified()
                    > System.currentTimeMillis() - 600_000L;
            boolean sizePrune = i > 0 && !fresh
                    && (i >= maxFiles || keptBytes + f.length() > maxBytes);
            if (aged || sizePrune) {
                f.delete();
            } else {
                keptBytes += f.length();
            }
        }
    }

    private static void removeEmptyDirs(File dir, long cutoff,
                                        boolean isRoot) {
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File kid : kids) {
                if (kid.isDirectory() && !Io.isSymlink(kid)) {
                    removeEmptyDirs(kid, cutoff, false);
                }
            }
        }
        if (!isRoot && dir.lastModified() < cutoff) {
            String[] left = dir.list();
            if (left == null || left.length == 0) dir.delete();
        }
    }
}
