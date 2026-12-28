package com.yuez.yupy;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;

import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** GitHub latest-release check, shared by startup and the About page. */
final class UpdateCheck {
    private static final String LATEST_API =
            "https://api.github.com/repos/yuezwp-design/PyNova/releases/latest";
    private static final String RELEASES_URL =
            UpdateParse.RELEASES_URL;
    /** Day the startup check was actually issued ("" = never).
     *  Offline or dismissed launches do not consume it, and a
     *  long-lived process re-checks on a later day (vc368). */
    private static String startupCheckedDay = "";

    interface Callback {
        void onResult(String latest, String url, boolean failed);
    }

    private UpdateCheck() {
    }

    static void check(Callback callback) {
        new Thread(() -> {
            String latest = "";
            String url = RELEASES_URL;
            boolean failed = false;
            try {
                HttpURLConnection conn =
                        (HttpURLConnection) new URL(LATEST_API).openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                conn.setRequestProperty("User-Agent", "PyNova");
                try {
                    if (conn.getResponseCode() != 200) {
                        throw new IllegalStateException("GitHub " + conn.getResponseCode());
                    }
                    String body = new String(Io.readAll(conn.getInputStream(), 2L * 1024 * 1024),
                            StandardCharsets.UTF_8);
                    String[] parsed = UpdateParse.parseLatest(body);
                    if (parsed == null) {
                        failed = true;
                    } else {
                        latest = parsed[0];
                        url = parsed[1];
                    }
                } finally {
                    conn.disconnect();
                }
            } catch (Exception e) {
                failed = true;
            }
            callback.onResult(latest, url, failed);
        }).start();
    }

    private static String today() {
        return new java.text.SimpleDateFormat("yyyy-MM-dd",
                java.util.Locale.CHINA).format(new java.util.Date());
    }

    /** True only when an active network offers internet access.
     *  Offline launches must not even attempt the request. */
    private static boolean hasNetwork(Activity activity) {
        android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                activity.getSystemService(Activity.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        android.net.Network network = cm.getActiveNetwork();
        if (network == null) return false;
        android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(network);
        return caps != null && caps.hasCapability(
                android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    /** Once per day per process, shortly after launch; silent
     *  unless newer. No network means no check at all and the
     *  day is not consumed, so a later launch (or the same
     *  long-lived process on a later day) can still check.
     *  The popup is optional: closing it suppresses it for
     *  the rest of today. */
    static void checkOnStartup(Activity activity) {
        String day = today();
        if (day.equals(startupCheckedDay)) return;
        android.content.SharedPreferences sp =
                activity.getSharedPreferences("yupy_update", Activity.MODE_PRIVATE);
        if (day.equals(sp.getString("dismissed_day", ""))) return;
        if (!hasNetwork(activity)) return;
        startupCheckedDay = day;
        check((latest, url, failed) -> {
            if (failed || !PipCore.isNewer(latest, BuildConfig.VERSION_NAME)) return;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (today().equals(sp.getString("dismissed_day", ""))) return;
                android.app.Dialog dialog = Ui.showDialog(activity,
                        "有新版本 " + latest,
                        "当前版本 " + BuildConfig.VERSION_NAME
                                + "，新版本 " + latest + " 已发布。去 GitHub 下载更新？",
                        "去下载", false, () -> open(activity, url));
                if (dialog != null) {
                    Ui.chainOnDismiss(dialog, () -> sp.edit()
                            .putString("dismissed_day", today()).apply());
                }
            });
        });
    }

    static void open(Activity activity, String url) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse(url == null || url.isEmpty() ? RELEASES_URL : url)));
        } catch (Exception e) {
            Ui.notice(activity, "打开失败，下载地址：" + RELEASES_URL);
        }
    }
}
