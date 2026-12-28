package com.yuez.yupy;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.widget.RemoteViews;

import java.io.File;

/**
 * Desktop widget bound to one .py script: shows the script name
 * plus a run pill, and a tap opens ConsoleActivity with the
 * script path so it runs immediately (ConsoleActivity starts
 * the session in onCreate). Unbound widgets (or a bound file
 * that has been deleted) open WidgetConfigActivity instead.
 *
 * Bindings live in the "script_widgets" SharedPreferences:
 *   widget_<id>_path / widget_<id>_name / widget_<id>_bound_at
 * In-app pinning (WidgetConfigActivity without a widget id)
 * stores pending_path / pending_name / pending_at first; the
 * configure activity launched for the freshly pinned widget
 * consumes the pending entry and binds automatically. Some
 * launchers never launch the configure activity after a pin,
 * so requestPin() also passes a callback broadcast back to
 * this provider, which binds the pending script to the new
 * widget id directly. Pending entries expire after 10 minutes
 * so a cancelled pin cannot hijack a widget added much later.
 */
public class ScriptWidgetProvider extends AppWidgetProvider {

    public static final String PREFS = "script_widgets";
    static final String KEY_PENDING_PATH = "pending_path";
    static final String KEY_PENDING_NAME = "pending_name";
    static final String KEY_PENDING_AT = "pending_at";
    static final String KEY_PENDING_SESSION = "pending_session";
    private static final long PENDING_TTL_MS = 10 * 60 * 1000L;
    private static final String ACTION_PINNED =
            "com.yuez.yupy.action.WIDGET_PINNED";

    static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String keyPath(int widgetId) {
        return "widget_" + widgetId + "_path";
    }

    static String keyName(int widgetId) {
        return "widget_" + widgetId + "_name";
    }

    static String keyBoundAt(int widgetId) {
        return "widget_" + widgetId + "_bound_at";
    }

    public static String boundPath(Context ctx, int widgetId) {
        return prefs(ctx).getString(keyPath(widgetId), "");
    }

    public static String boundName(Context ctx, int widgetId) {
        return prefs(ctx).getString(keyName(widgetId), "");
    }

    static long boundAt(Context ctx, int widgetId) {
        return prefs(ctx).getLong(keyBoundAt(widgetId), 0L);
    }

    /** Save the binding for one widget and refresh its views. */
    public static void bindWidget(Context ctx, int widgetId,
                                  String path, String name) {
        prefs(ctx).edit()
                .putString(keyPath(widgetId), path == null ? "" : path)
                .putString(keyName(widgetId),
                        name == null || name.isEmpty()
                                ? new File(path == null ? "" : path).getName()
                                : name)
                .putLong(keyBoundAt(widgetId), System.currentTimeMillis())
                .commit();
        updateWidget(ctx, widgetId);
    }

    /** Remember the script chosen in pin mode until the widget
     *  actually lands on the desktop and gets configured. */
    /** Returns the pending session token; only the pin callback
     *  carrying this token (or a fresh manual add of an unbound
     *  widget) may consume the entry. */
    public static String savePending(Context ctx, String path, String name) {
        // Unguessable token: this provider is exported, and a
        // nanoTime session could be brute-forced by another app
        // sending a fake pin callback to consume the pending
        // script onto an arbitrary widget id.
        byte[] token = new byte[16];
        new java.security.SecureRandom().nextBytes(token);
        StringBuilder sb = new StringBuilder();
        for (byte b : token) sb.append(String.format(
                java.util.Locale.ROOT, "%02x", b));
        String session = sb.toString();
        prefs(ctx).edit()
                .putString(KEY_PENDING_PATH, path == null ? "" : path)
                .putString(KEY_PENDING_NAME, name == null ? "" : name)
                .putLong(KEY_PENDING_AT, System.currentTimeMillis())
                .putString(KEY_PENDING_SESSION, session)
                .commit();
        return session;
    }

    public static String pendingSession(Context ctx) {
        return prefs(ctx).getString(KEY_PENDING_SESSION, "");
    }

    /** Fresh pending script path, or "" when none / expired. */
    public static String pendingPath(Context ctx) {
        SharedPreferences sp = prefs(ctx);
        String path = sp.getString(KEY_PENDING_PATH, "");
        if (path.isEmpty()) return "";
        long at = sp.getLong(KEY_PENDING_AT, 0L);
        long age = System.currentTimeMillis() - at;
        if (age < 0 || age > PENDING_TTL_MS) {
            clearPending(ctx);
            return "";
        }
        return path;
    }

    public static String pendingName(Context ctx) {
        return prefs(ctx).getString(KEY_PENDING_NAME, "");
    }

    public static void clearPending(Context ctx) {
        prefs(ctx).edit()
                .remove(KEY_PENDING_PATH)
                .remove(KEY_PENDING_NAME)
                .remove(KEY_PENDING_AT)
                .remove(KEY_PENDING_SESSION)
                .commit();
    }

    /**
     * Ask the launcher to pin a new script widget (API 26+).
     * Returns false when the platform/launcher cannot pin, so
     * the caller can tell the user to add it by hand; the
     * pending script stays saved for that manual add.
     */
    public static boolean requestPin(Context ctx, String session) {
        if (Build.VERSION.SDK_INT < 26) return false;
        try {
            AppWidgetManager manager = AppWidgetManager.getInstance(ctx);
            if (manager == null
                    || !manager.isRequestPinAppWidgetSupported()) {
                return false;
            }
            ComponentName provider =
                    new ComponentName(ctx, ScriptWidgetProvider.class);
            // The callback must be mutable: the system fills in
            // EXTRA_APPWIDGET_ID for the newly pinned widget.
            Intent callback = new Intent(ctx, ScriptWidgetProvider.class)
                    .setAction(ACTION_PINNED)
                    .putExtra("pending_session",
                            session == null ? "" : session)
                    .setData(Uri.parse("pynova-widget://pinned/"
                            + System.currentTimeMillis()));
            PendingIntent callbackIntent = PendingIntent.getBroadcast(
                    ctx, (int) System.currentTimeMillis(), callback,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_MUTABLE);
            return manager.requestPinAppWidget(
                    provider, null, callbackIntent);
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent != null && ACTION_PINNED.equals(intent.getAction())) {
            int widgetId = intent.getIntExtra(
                    AppWidgetManager.EXTRA_APPWIDGET_ID,
                    AppWidgetManager.INVALID_APPWIDGET_ID);
            if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                String session = intent.getStringExtra("pending_session");
                boolean sessionOk = session != null && !session.isEmpty()
                        && session.equals(pendingSession(ctx));
                String pending = sessionOk ? pendingPath(ctx) : "";
                if (!pending.isEmpty() && new File(pending).isFile()) {
                    String name = pendingName(ctx);
                    clearPending(ctx);
                    bindWidget(ctx, widgetId, pending, name);
                } else {
                    updateWidget(ctx, widgetId);
                }
            }
            return;
        }
        super.onReceive(ctx, intent);
    }

    @Override
    public void onUpdate(Context ctx, AppWidgetManager manager,
                         int[] appWidgetIds) {
        for (int widgetId : appWidgetIds) {
            updateWidget(ctx, manager, widgetId);
        }
    }

    @Override
    public void onDeleted(Context ctx, int[] appWidgetIds) {
        SharedPreferences.Editor editor = prefs(ctx).edit();
        for (int widgetId : appWidgetIds) {
            editor.remove(keyPath(widgetId))
                    .remove(keyName(widgetId))
                    .remove(keyBoundAt(widgetId));
        }
        editor.commit();
    }

    public static void updateWidget(Context ctx, int widgetId) {
        AppWidgetManager manager = AppWidgetManager.getInstance(ctx);
        if (manager != null) updateWidget(ctx, manager, widgetId);
    }

    public static void updateWidget(Context ctx,
                                    AppWidgetManager manager,
                                    int widgetId) {
        if (ctx == null || manager == null
                || widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            return;
        }
        String path = boundPath(ctx, widgetId);
        String name = boundName(ctx, widgetId);
        boolean bound = !path.isEmpty();
        boolean exists = bound && new File(path).isFile();
        if (name.isEmpty()) {
            name = bound ? new File(path).getName() : "选择脚本";
        }
        String sub = !bound ? "点按选择要运行的脚本"
                : exists ? "点按运行"
                : "文件已不存在 · 点按重新选择";

        RemoteViews views = new RemoteViews(
                ctx.getPackageName(), R.layout.widget_script);
        views.setTextViewText(R.id.widget_name, name);
        views.setTextViewText(R.id.widget_sub, sub);
        views.setTextViewText(R.id.widget_run, exists ? "运行" : "选择");
        views.setContentDescription(R.id.widget_root,
                I18n.t(ctx, exists ? "运行脚本 " + name : "选择小组件脚本"));

        Intent tap;
        if (exists) {
            tap = new Intent(ctx, ConsoleActivity.class)
                    .setData(Uri.parse("pynova-widget://run/" + widgetId))
                    .putExtra("path", path)
                    .putExtra("fromWidget", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            File parent = new File(path).getParentFile();
            if (parent != null) {
                tap.putExtra("workDir", parent.getAbsolutePath());
            }
        } else {
            tap = new Intent(ctx, WidgetConfigActivity.class)
                    .setData(Uri.parse(
                            "pynova-widget://configure/" + widgetId))
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,
                            widgetId)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        }
        // Extras are not part of PendingIntent identity, so the
        // per-widget data URI keeps every widget's tap (and its
        // script path) separate.
        PendingIntent pendingIntent = PendingIntent.getActivity(
                ctx, widgetId, tap,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.widget_root, pendingIntent);
        views.setOnClickPendingIntent(R.id.widget_run, pendingIntent);
        views.setOnClickPendingIntent(R.id.widget_icon, pendingIntent);
        manager.updateAppWidget(widgetId, views);
    }

    /** Re-render every placed script widget (e.g. after a
     *  script is renamed or deleted inside the app). */
    public static void updateAllWidgets(Context ctx) {
        AppWidgetManager manager = AppWidgetManager.getInstance(ctx);
        if (manager == null) return;
        int[] ids = manager.getAppWidgetIds(
                new ComponentName(ctx, ScriptWidgetProvider.class));
        for (int widgetId : ids) updateWidget(ctx, manager, widgetId);
    }

    static Bundle resultExtras(int widgetId) {
        Bundle extras = new Bundle();
        extras.putInt(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId);
        return extras;
    }
}
