package com.yuez.yupy;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public final class Io {
    private Io() {}

    /** One display prefix for app-private paths: Python reports
     *  the canonical /data/data/<pkg>/... while Java reports
     *  /data/user/0/<pkg>/... for the same directory. Normalize
     *  every user/tool-visible path to the /data/user/0 form. */
    public static String displayPath(String path) {
        if (path == null) return null;
        if (path.startsWith("/data/data/")) {
            return "/data/user/0/" + path.substring("/data/data/".length());
        }
        return path;
    }

    /** Strip a leading UTF-8 BOM wherever text enters the app. */
    public static String stripBom(String text) {
        if (text == null) return null;
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    /** Default whole-file text read cap (vc390): every caller
     *  parses the result as text/JSON in memory, so an unbounded
     *  read of a hostile or corrupted multi-hundred-MB file
     *  (outline/import analysis, Pip RECORD, packaging config)
     *  OOM-killed the app instead of failing cleanly. Callers
     *  needing a tighter bound pass maxBytes explicitly; the
     *  64MB default stays above every legitimate config,
     *  metadata and source file the app reads whole. */
    public static final long MAX_READ_BYTES = 64L * 1024 * 1024;

    public static String read(File f) throws IOException {
        return read(f, MAX_READ_BYTES);
    }

    public static String read(File f, long maxBytes) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            return stripBom(new String(readAll(in, maxBytes),
                    StandardCharsets.UTF_8));
        }
    }

    public static byte[] readAll(InputStream in) throws IOException {
        return readAll(in, Long.MAX_VALUE);
    }

    /** Bounded read for network responses: a hostile or broken
     *  endpoint must not OOM the app with an endless body. */
    public static byte[] readAll(InputStream in, long maxBytes)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        long total = 0;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new IOException("响应过大（上限 "
                        + (maxBytes / 1024 / 1024) + "MB）");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** Read at most maxBytes, silently truncating (search pages). */
    public static byte[] readUpTo(InputStream in, long maxBytes)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        int n;
        while (total < maxBytes
                && (n = in.read(buf, 0,
                        (int) Math.min(buf.length, maxBytes - total))) != -1) {
            out.write(buf, 0, n);
            total += n;
        }
        return out.toByteArray();
    }

    public static void write(File f, String content) throws IOException {
        write(f, content, StandardCharsets.UTF_8);
    }

    /** Atomic write: temp file in the same directory, then rename. */
    public static void write(File f, String content,
                             java.nio.charset.Charset charset)
            throws IOException {
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(parent, f.getName() + ".tmp-" + System.nanoTime());
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(content.getBytes(charset));
            out.flush();
        }
        if (!tmp.renameTo(f)) {
            try (OutputStream out = new FileOutputStream(f)) {
                out.write(content.getBytes(charset));
            } finally {
                tmp.delete();
            }
        }
    }

    /** Canonical check for app-private stores AI/editor intents must
     *  never expose. Symlink aliases resolve before comparison;
     *  files/projects stays allowed. */
    public static boolean isAppPrivateData(android.content.Context ctx, File f) {
        if (ctx == null || f == null) return false;
        try {
            String path = f.getCanonicalPath();
            File files = ctx.getFilesDir().getCanonicalFile();
            File app = files.getParentFile();
            String[] denied = {
                new File(app, "shared_prefs").getPath(),
                new File(app, "databases").getPath(),
                new File(files, "ai_conversations").getPath(),
                new File(files, "ai_backups").getPath(),
                new File(files, "drafts").getPath(),
                new File(files, "ai_context.json").getPath(),
                new File(files, "ai_undo.json").getPath(),
                new File(files, "pending_replace.json").getPath(),
                new File(files, "editor_reveal.json").getPath(),
                new File(files, "terminal_history.txt").getPath(),
            };
            for (String d : denied) {
                if (path.equals(d) || path.startsWith(d + File.separator)) return true;
            }
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    public static boolean isSymlink(File f) {
        try {
            android.system.StructStat st = android.system.Os.lstat(f.getAbsolutePath());
            return android.system.OsConstants.S_ISLNK(st.st_mode);
        } catch (Exception e) { return false; }
    }

    public static boolean deleteRecursive(File f) {
        if (f == null) return true;
        if (isSymlink(f)) return f.delete();
        if (!f.exists()) return true;
        boolean ok = true;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids == null) return false;
            for (File k : kids) {
                if (!deleteRecursive(k)) ok = false;
            }
        }
        return f.delete() && ok;
    }

    public static String sanitizeName(String name, String fallback) {
        if (name == null) return fallback;
        String s = name.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
        if (s.isEmpty() || s.equals(".") || s.equals("..")) return fallback;
        return s;
    }

    public static String humanSize(long bytes) {
        if (bytes < 0) return "—";
        if (bytes < 1024) return bytes + " B";
        // Manual one-decimal (290 hot-path): called per file
        // row; String.format parses the pattern and builds a
        // Formatter every call. Math.round is half-up for
        // these positive values, matching %.1f.
        if (bytes < 1024 * 1024) {
            long t = Math.round(bytes * 10.0 / 1024.0);
            return (t / 10) + "." + (t % 10) + " KB";
        }
        if (bytes < 1024L * 1024 * 1024) {
            long t = Math.round(bytes * 10.0 / (1024.0 * 1024.0));
            return (t / 10) + "." + (t % 10) + " MB";
        }
        // GB/TB: large files used to read "2048.0 MB".
        if (bytes < 1024L * 1024 * 1024 * 1024) {
            long t = Math.round(
                    bytes * 10.0 / (1024.0 * 1024.0 * 1024.0));
            return (t / 10) + "." + (t % 10) + " GB";
        }
        long t = Math.round(
                bytes * 10.0 / (1024.0 * 1024.0 * 1024.0 * 1024.0));
        return (t / 10) + "." + (t % 10) + " TB";
    }
}
