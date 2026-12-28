package com.yuez.yupy;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.util.Iterator;

/**
 * Shared writer for filesDir/ai_context.json, the snapshot the built-in
 * AI tools read (current code/project from the editor, recent console
 * output from the console/terminal). Every writer merges only the fields
 * it owns into the existing document, so the editor snapshot and the
 * console snapshot never wipe each other. A file lock on a sidecar lock
 * file makes the read-modify-write safe across processes (the :run
 * process boundary included); the in-process synchronized block avoids
 * OverlappingFileLockException between threads of the same process.
 */
final class AiContextSnapshotWriter {

    /**
     * Snapshot code cap. Was 20000 chars cut mid-line: an 805-line
     * file lost its tail and every tool reading the snapshot saw
     * wrong line numbers / a severed last line. Now the cap only
     * bites on huge files and always cuts at a line boundary,
     * with total/shown line metadata alongside.
     */
    static final int CODE_LIMIT = 1_000_000;

    private AiContextSnapshotWriter() {}

    /** Code for the snapshot: full text, or line-boundary cut. */
    static String snapshotCode(String code) {
        return headAtLineBoundary(code, CODE_LIMIT);
    }

    static void putCodeFields(JSONObject fields, String code)
            throws Exception {
        String shown = snapshotCode(code);
        fields.put("code", shown);
        fields.put("codeTruncated", shown.length() < code.length());
        fields.put("codeTotalChars", code.length());
        fields.put("codeTotalLines", countLines(code));
        fields.put("codeShownLines", countLines(shown));
    }

    static int countLines(String s) {
        if (s == null || s.isEmpty()) return 0;
        int n = 1;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '\n') n++;
        }
        return s.endsWith("\n") ? n - 1 : n;
    }

    /** First {@code max} chars, backed up to a line boundary. */
    static String headAtLineBoundary(String s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        int cut = s.lastIndexOf('\n', max);
        return cut > 0 ? s.substring(0, cut + 1) : s.substring(0, max);
    }

    private static JSONObject pendingFields;
    // Only ever the application context (mergeAsync), never an Activity.
    @android.annotation.SuppressLint("StaticFieldLeak")
    private static Context pendingCtx;
    private static boolean pendingScheduled;
    private static final java.util.concurrent.ExecutorService WRITER =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "yupy-snapshot");
                t.setDaemon(true);
                return t;
            });

    /**
     * Coalescing background merge for the console/terminal output
     * path: merge() reads+parses+rewrites the whole snapshot
     * (code field up to 1M chars) and was running on the UI
     * thread every 800ms while output streamed. Fields from
     * different owners accumulate into one pending document, so
     * coalescing never drops another owner's keys.
     */
    static void mergeAsync(Context ctx, JSONObject fields) {
        if (ctx == null || fields == null) return;
        synchronized (AiContextSnapshotWriter.class) {
            if (pendingFields == null) pendingFields = new JSONObject();
            Iterator<String> keys = fields.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                try {
                    pendingFields.put(key, fields.opt(key));
                } catch (Exception ignored) {
                }
            }
            pendingCtx = ctx.getApplicationContext();
            if (pendingScheduled) return;
            pendingScheduled = true;
        }
        WRITER.execute(() -> {
            JSONObject drain;
            Context drainCtx;
            synchronized (AiContextSnapshotWriter.class) {
                drain = pendingFields;
                drainCtx = pendingCtx;
                pendingFields = null;
                pendingCtx = null;
                pendingScheduled = false;
            }
            if (drain != null && drainCtx != null) {
                merge(drainCtx, drain);
            }
        });
    }

    /** Merge {@code fields} into ai_context.json, preserving other keys. */
    static void merge(Context ctx, JSONObject fields) {
        if (ctx == null || fields == null) return;
        File dir = ctx.getFilesDir();
        File target = new File(dir, "ai_context.json");
        File lockFile = new File(dir, "ai_context.lock");
        synchronized (AiContextSnapshotWriter.class) {
            try (RandomAccessFile raf = new RandomAccessFile(lockFile, "rw");
                 FileLock lock = raf.getChannel().lock()) {
                JSONObject root;
                try {
                    root = target.isFile()
                            ? new JSONObject(Io.read(target))
                            : new JSONObject();
                } catch (Exception e) {
                    root = new JSONObject();
                }
                Iterator<String> keys = fields.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    root.put(key, fields.opt(key));
                }
                root.put("updatedAt", System.currentTimeMillis());
                Io.write(target, root.toString());
            } catch (Exception ignored) {
                // Snapshot is best-effort context for the AI; never let a
                // failed write break editing, running or leaving a page.
            }
        }
    }


    /**
     * After an AI write (propose_edit/write_file/patch/...), sync
     * the snapshot immediately so the NEXT tool call in the same
     * turn (get_current_code / run_lint / run_current_file) sees
     * the new content instead of the stale editor buffer. Also
     * refreshes/recreates the snapshot copy file when the current
     * path is one (legacy 临时运行/新建.py may not exist).
     * editorBuffer=true: edit went into the editor tab (pending
     * replace), so the buffer is dirty until the user saves.
     */
    static void syncAfterWrite(Context ctx, String matchPath,
                               String matchName, String newContent,
                               boolean editorBuffer) {
        if (ctx == null || newContent == null) return;
        try {
            File target = new File(ctx.getFilesDir(), "ai_context.json");
            JSONObject root = target.isFile()
                    ? new JSONObject(Io.read(target)) : new JSONObject();
            String currentPath = root.optString("currentPath", "");
            String currentFile = root.optString("currentFile", "");
            boolean mine = editorBuffer
                    || (matchPath != null && !matchPath.isEmpty()
                            && matchPath.equals(currentPath))
                    || (matchName != null && !matchName.isEmpty()
                            && matchName.equals(currentFile));
            if (!mine) return;
            JSONObject fields = new JSONObject();
            putCodeFields(fields, newContent);
            fields.put("dirty", editorBuffer);
            if (root.optBoolean("currentPathIsSnapshot", false)
                    && !currentPath.isEmpty()) {
                File copy = new File(currentPath);
                File parent = copy.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                Io.write(copy, newContent);
            }
            merge(ctx, fields);
        } catch (Exception ignored) {
        }
    }

    /** First {@code max} chars of {@code s} ("" for null). */
    static String head(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** Last {@code max} chars of {@code s} ("" for null). */
    static String tail(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(s.length() - max);
    }
}
