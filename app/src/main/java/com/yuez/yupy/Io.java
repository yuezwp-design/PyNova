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

    public static String read(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            return stripBom(new String(readAll(in),
                    StandardCharsets.UTF_8));
        }
    }

    public static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        return out.toByteArray();
    }

    /** Atomic write: temp file in the same directory, then rename. */
    public static void write(File f, String content) throws IOException {
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(parent, f.getName() + ".tmp-" + System.nanoTime());
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
        if (!tmp.renameTo(f)) {
            try (OutputStream out = new FileOutputStream(f)) {
                out.write(content.getBytes(StandardCharsets.UTF_8));
            } finally {
                tmp.delete();
            }
        }
    }

    public static boolean deleteRecursive(File f) {
        if (f == null || !f.exists()) return true;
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
        if (bytes < 1024 * 1024) return String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0);
    }
}
