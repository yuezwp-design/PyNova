package com.yuez.yupy;

import android.content.Context;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Crash capture for the read_crash_log tool (v1.9.0 A5). There was
 * no UncaughtExceptionHandler before: an abnormal exit only left
 * the clean_exit flag MainActivity uses for tab recovery, with no
 * stack anywhere. install() chains the previous handler, writes
 * one redacted log per crash to filesDir/crash_logs/ (newest
 * {@link #KEEP} kept), then lets the original handler kill the
 * process as usual.
 *
 * Wiring: YuPyApp.onCreate is the ideal call site (covers the
 * whole process lifetime); until then BuiltinTools' constructor
 * and ExtraDevTools.handle install it on first AI-tool use, which
 * covers everything after the chat page first opens. install() is
 * idempotent and cheap, so calling it from several places is safe.
 *
 * Redaction: stack traces can carry API keys / tokens / cookies
 * in exception messages (URLs, headers). Values after
 * key/token/secret/password/cookie/authorization markers and
 * long bearer-style blobs are masked before anything hits disk,
 * and readEntries() redacts again on the way out in case an old
 * log predates a pattern.
 */
public final class CrashLog {

    private CrashLog() {}

    static final String DIR_NAME = "crash_logs";
    private static final int KEEP = 5;
    private static final int MAX_STACK_CHARS = 12000;
    private static volatile boolean installed;
    private static volatile Context appContext;

    public static boolean isInstalled() {
        return installed;
    }

    /** Idempotent; safe from any thread, never throws. */
    public static synchronized void install(Context ctx) {
        if (ctx == null) return;
        appContext = ctx.getApplicationContext();
        if (installed) return;
        installed = true;
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                write(appContext, thread, error);
            } catch (Throwable ignored) {
                // Never let crash logging mask the real crash.
            }
            if (previous != null) {
                previous.uncaughtException(thread, error);
            } else {
                android.os.Process.killProcess(android.os.Process.myPid());
                System.exit(10);
            }
        });
    }

    private static void write(Context ctx, Thread thread, Throwable error)
            throws Exception {
        File dir = new File(ctx.getFilesDir(), DIR_NAME);
        if (!dir.exists()) dir.mkdirs();
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS",
                Locale.US).format(new Date());
        File file = new File(dir, "crash-" + stamp + ".log");
        StringBuilder sb = new StringBuilder();
        sb.append("time=").append(new SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()))
                .append("\n");
        sb.append("thread=").append(thread == null ? ""
                : thread.getName()).append("\n");
        sb.append("process=").append(processName()).append("\n");
        sb.append("app=").append(BuildConfig.VERSION_NAME)
                .append(" (").append(BuildConfig.VERSION_CODE)
                .append(", ").append(BuildConfig.EDITION).append(")\n");
        sb.append("device=").append(Build.MANUFACTURER).append(" ")
                .append(Build.MODEL).append(" Android ")
                .append(Build.VERSION.RELEASE).append(" (API ")
                .append(Build.VERSION.SDK_INT).append(")\n");
        StringWriter sw = new StringWriter();
        error.printStackTrace(new PrintWriter(sw));
        String stack = sw.toString();
        if (stack.length() > MAX_STACK_CHARS) {
            stack = stack.substring(0, MAX_STACK_CHARS) + "\n…（已截断）";
        }
        sb.append("exception=").append(error.getClass().getName())
                .append("\n");
        sb.append("message=").append(error.getMessage() == null ? ""
                : error.getMessage()).append("\n");
        sb.append("---\n").append(stack);
        byte[] bytes = redact(sb.toString())
                .getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
        }
        prune(dir);
    }

    private static String processName() {
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                return android.app.Application.getProcessName();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static void prune(File dir) {
        File[] files = dir.listFiles((d, name) ->
                name.startsWith("crash-") && name.endsWith(".log"));
        if (files == null || files.length <= KEEP) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        for (int i = 0; i < files.length - KEEP; i++) {
            files[i].delete();
        }
    }

    // ---------- redaction ----------

    private static final Pattern[] REDACT_PATTERNS = {
            // key=value / "key": "value" / key: value forms
            Pattern.compile("(?i)(api[_-]?key|access[_-]?token|refresh[_-]?token"
                    + "|auth[_-]?token|token|secret|password|passwd|cookie"
                    + "|authorization|bearer)(\\s*[:=]\\s*\"?)([^\\s\"',;}\\]]+)"),
            // sk-... style API keys
            Pattern.compile("\\bsk-[A-Za-z0-9_-]{12,}"),
            // long hex / base64 blobs (session ids, hashes with secrets)
            Pattern.compile("\\b[A-Fa-f0-9]{40,}\\b"),
    };

    static String redact(String text) {
        if (text == null) return "";
        String out = text;
        out = REDACT_PATTERNS[0].matcher(out)
                .replaceAll("$1$2***");
        out = REDACT_PATTERNS[1].matcher(out).replaceAll("sk-***");
        out = REDACT_PATTERNS[2].matcher(out).replaceAll("***");
        return out;
    }

    // ---------- reading (read_crash_log) ----------

    /**
     * Newest-first crash entries as JSON: [{file,time,thread,
     * exception,message,stack}]. Empty array when nothing crashed
     * (or nothing was captured yet). Never throws.
     */
    public static JSONArray readEntries(Context ctx, int limit) {
        JSONArray entries = new JSONArray();
        try {
            File dir = new File(ctx.getApplicationContext()
                    .getFilesDir(), DIR_NAME);
            File[] files = dir.listFiles((d, name) ->
                    name.startsWith("crash-") && name.endsWith(".log"));
            if (files == null || files.length == 0) return entries;
            List<File> sorted = new ArrayList<>(Arrays.asList(files));
            sorted.sort((a, b) -> Long.compare(b.lastModified(),
                    a.lastModified()));
            int show = Math.max(1, Math.min(KEEP, limit <= 0 ? 3 : limit));
            for (int i = 0; i < Math.min(show, sorted.size()); i++) {
                entries.put(parse(sorted.get(i)));
            }
        } catch (Exception ignored) {
        }
        return entries;
    }

    public static int count(Context ctx) {
        try {
            File dir = new File(ctx.getApplicationContext()
                    .getFilesDir(), DIR_NAME);
            File[] files = dir.listFiles((d, name) ->
                    name.startsWith("crash-") && name.endsWith(".log"));
            return files == null ? 0 : files.length;
        } catch (Exception e) {
            return 0;
        }
    }

    private static JSONObject parse(File file) throws Exception {
        String text = redact(Io.read(file, 2L * 1024 * 1024)/*vc380*/);
        JSONObject o = new JSONObject();
        o.put("file", file.getName());
        o.put("time", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                Locale.US).format(new Date(file.lastModified())));
        String stack = text;
        int sep = text.indexOf("\n---\n");
        if (sep >= 0) {
            String head = text.substring(0, sep);
            stack = text.substring(sep + 5);
            for (String line : head.split("\n")) {
                int eq = line.indexOf('=');
                if (eq > 0) {
                    o.put(line.substring(0, eq), line.substring(eq + 1));
                }
            }
        }
        if (stack.length() > 6000) {
            stack = stack.substring(0, 6000) + "\n…（已截断）";
        }
        o.put("stack", stack);
        return o;
    }
}
