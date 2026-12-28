package com.yuez.yupy;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class YuPyApp extends Application {

    // Current-Activity registry for the layout tools (LayoutTools):
    // weak references only, so a finished page is never kept alive
    // by the tracker. STACK is in creation order (bottom first).
    private static final List<WeakReference<Activity>> STACK =
            new ArrayList<>();
    private static WeakReference<Activity> currentRef;

    /** Most recently resumed Activity, or null when none is foreground. */
    public static Activity currentActivity() {
        synchronized (STACK) {
            Activity current = currentRef == null ? null : currentRef.get();
            if (current != null && !current.isDestroyed()) return current;
            // Fall back to the topmost live page on the stack.
            for (int i = STACK.size() - 1; i >= 0; i--) {
                Activity a = STACK.get(i).get();
                if (a != null && !a.isDestroyed() && !a.isFinishing()) {
                    return a;
                }
            }
            return null;
        }
    }

    /** Snapshot of the page stack (weak refs, creation order). */
    public static List<WeakReference<Activity>> activityStack() {
        synchronized (STACK) {
            return new ArrayList<>(STACK);
        }
    }

    // The page the AI most recently jumped to (navigate_page /
    // open_page / editor_reveal). Multi-page AI jumps must exit
    // the previous jumped-to page before opening the next one
    // instead of stacking every visited page; the chat itself
    // and the editor home page are never exited this way.
    private static WeakReference<Activity> aiVisitedRef;

    private static boolean isProtectedAiPage(Activity activity) {
        return activity instanceof AiActivity
                || activity instanceof MainActivity;
    }

    /**
     * Exit the page the AI jumped to last time, before it jumps
     * to {@code targetClass}. Returns the exited page's simple
     * class name, or null when there was nothing to exit (first
     * jump of a chain, same page again, or a protected page).
     * The finish runs on the main thread and completes before
     * this returns, so the caller's startActivity really is
     * "exit previous first, then jump".
     */
    public static String exitPreviousAiPage(Class<?> targetClass) {
        final Activity previous;
        synchronized (STACK) {
            previous = aiVisitedRef == null ? null : aiVisitedRef.get();
            aiVisitedRef = null;
        }
        if (previous == null || previous.isFinishing()
                || previous.isDestroyed()
                || previous.getClass() == targetClass
                || isProtectedAiPage(previous)) {
            return null;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            previous.finish();
        } else {
            CountDownLatch done = new CountDownLatch(1);
            new Handler(Looper.getMainLooper()).post(() -> {
                try {
                    if (!previous.isFinishing()
                            && !previous.isDestroyed()) {
                        previous.finish();
                    }
                } finally {
                    done.countDown();
                }
            });
            try {
                done.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return previous.getClass().getSimpleName();
    }

    /**
     * Record the page an AI jump just landed on as the previous
     * page for the next jump. Protected pages (chat / editor
     * home) clear the record instead of becoming exit targets.
     */
    public static void noteAiVisitedPage(Class<?> targetClass) {
        synchronized (STACK) {
            pruneLocked();
            aiVisitedRef = null;
            if (targetClass == AiActivity.class
                    || targetClass == MainActivity.class) {
                return;
            }
            for (int i = STACK.size() - 1; i >= 0; i--) {
                Activity a = STACK.get(i).get();
                if (a != null && a.getClass() == targetClass
                        && !a.isFinishing() && !a.isDestroyed()) {
                    aiVisitedRef = new WeakReference<>(a);
                    return;
                }
            }
        }
    }

    /** Forget the AI-visited page (turn ended, back in chat). */
    public static void clearAiVisitedPage() {
        synchronized (STACK) {
            aiVisitedRef = null;
        }
    }

    // ---- Back-stack introspection (v1.9) ----
    // STACK is kept in resumed order (trackResumed moves the
    // resumed page to the end), so it mirrors the real task stack
    // closely enough to answer "what is below / above this page".
    // Root cause of the back-exits-app bug: an AI jump to the
    // editor REORDERs MainActivity above AiActivity, and the
    // singleTask/CLEAR_TOP auto-return then destroys everything
    // above the chat — including the home page — leaving the
    // chat as the task root, so Back exits the app. AiActivity
    // uses these queries to swap itself above home instead of
    // clear-topping through it, and to send Back home when the
    // chat really is the root (notification entry, home lost).

    /** Live pages in stack order, bottom first. */
    public static List<Activity> liveStack() {
        synchronized (STACK) {
            pruneLocked();
            List<Activity> out = new ArrayList<>();
            for (WeakReference<Activity> ref : STACK) {
                Activity a = ref.get();
                if (a != null && !a.isDestroyed() && !a.isFinishing()) {
                    out.add(a);
                }
            }
            return out;
        }
    }

    /** True when a live page sits below {@code activity}. */
    public static boolean hasLivePageBelow(Activity activity) {
        if (activity == null) return false;
        List<Activity> stack = liveStack();
        int index = stack.indexOf(activity);
        return index > 0;
    }

    /** True when a live home (editor) page sits below the chat. */
    public static boolean hasLiveHomeBelow(Activity activity) {
        if (activity == null) return false;
        List<Activity> stack = liveStack();
        int index = stack.indexOf(activity);
        if (index <= 0) return false;
        for (int i = 0; i < index; i++) {
            if (stack.get(i) instanceof MainActivity) return true;
        }
        return false;
    }

    /**
     * True when a live page of {@code aboveClass} sits above
     * {@code below} in the stack (the destructive auto-return
     * case when aboveClass is the home page).
     */
    public static boolean isPageAbove(Activity below,
                                      Class<?> aboveClass) {
        if (below == null || aboveClass == null) return false;
        List<Activity> stack = liveStack();
        int index = stack.indexOf(below);
        if (index < 0) return false;
        for (int i = index + 1; i < stack.size(); i++) {
            if (aboveClass.isInstance(stack.get(i))) return true;
        }
        return false;
    }

    /** Topmost live page, or null. */
    public static Activity topLiveActivity() {
        List<Activity> stack = liveStack();
        return stack.isEmpty() ? null : stack.get(stack.size() - 1);
    }

    private static void trackCreated(Activity activity) {
        synchronized (STACK) {
            pruneLocked();
            for (WeakReference<Activity> ref : STACK) {
                if (ref.get() == activity) return;
            }
            STACK.add(new WeakReference<>(activity));
        }
    }

    private static void trackResumed(Activity activity) {
        synchronized (STACK) {
            pruneLocked();
            // Creation order is not stack order after
            // REORDER_TO_FRONT jumps: the resumed page is the top,
            // so move it there or currentActivity()/stackJson lie
            // during multi-page tool navigation.
            Iterator<WeakReference<Activity>> it = STACK.iterator();
            while (it.hasNext()) {
                if (it.next().get() == activity) it.remove();
            }
            STACK.add(new WeakReference<>(activity));
            currentRef = new WeakReference<>(activity);
        }
    }

    private static void trackDestroyed(Activity activity) {
        synchronized (STACK) {
            Iterator<WeakReference<Activity>> it = STACK.iterator();
            while (it.hasNext()) {
                Activity a = it.next().get();
                if (a == null || a == activity) it.remove();
            }
            if (currentRef != null && currentRef.get() == activity) {
                currentRef = null;
            }
            if (aiVisitedRef != null && aiVisitedRef.get() == activity) {
                aiVisitedRef = null;
            }
        }
    }

    private static void pruneLocked() {
        Iterator<WeakReference<Activity>> it = STACK.iterator();
        while (it.hasNext()) {
            Activity a = it.next().get();
            if (a == null || a.isDestroyed()) it.remove();
        }
    }

    public static void applyOrientation(Activity activity) {
        Prefs prefs = new Prefs(activity);
        int orientation;
        if (prefs.landscapeVersion()) {
            orientation = prefs.lockRotation()
                    ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
        } else if (prefs.lockRotation()) {
            orientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        } else {
            orientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
        }
        if (activity.getRequestedOrientation() != orientation) {
            activity.setRequestedOrientation(orientation);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        // WebView data dir is locked per directory: main process
        // (built-in browser) and :run process (pynova_browser)
        // must not share it, or whichever opens second crashes.
        // Must run before any WebView is created in this process.
        if (Build.VERSION.SDK_INT >= 28) {
            String proc = Application.getProcessName();
            if (proc != null && !proc.equals(getPackageName())) {
                String suffix = proc.substring(
                        Math.min(proc.length(), getPackageName().length()))
                        .replaceAll("[^A-Za-z0-9_]", "_");
                if (suffix.isEmpty()) suffix = "_sub";
                try {
                    android.webkit.WebView.setDataDirectorySuffix(suffix);
                } catch (Throwable ignored) {}
            }
        }
        CrashLog.install(this);
        OrtBridge.init(this);
        BrowserBridge.init(this);
        // Python only starts in the :run process, so user code can be
        // hard-stopped by killing that process without touching the editor.
        if (isRunProcess()) {
            preloadPackLibs();
            if (!Python.isStarted()) {
                Python.start(new AndroidPlatform(this));
            }
            return;
        }
        // Periodic temp/snapshot cleanup: bound 临时运行 on every
        // app start, off the UI thread (see TempFiles rules).
        new Thread(() -> {
            try {
                TempFiles.dir(this);
            } catch (Exception ignored) {
            }
            // vc367: process death mid Pip install left staging
            // trees in cache forever; sweep stale ones here.
            PipCore.sweepStaleStaging(this);
        }, "yupy-temp-cleanup").start();
        // Non-Chinese dictionary warm-up after the first frame
        // has had a chance to draw (perf audit P2-11); Chinese
        // UI returns immediately inside preload.
        new Handler(Looper.getMainLooper()).postDelayed(
                () -> I18n.preload(this), 1500);
        // vc362: after an overwrite install the launcher
        // re-inflates widgets from the initial layout
        // ("选择脚本") and no APPWIDGET_UPDATE arrives, so a
        // bound widget looked unbound until reconfigured.
        // Re-render every placed widget on app start;
        // updateAllWidgets existed but was never called.
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            try {
                ScriptWidgetProvider.updateAllWidgets(this);
            } catch (Exception ignored) {
            }
        }, 800);
        registerActivityLifecycleCallbacks(
                new ActivityLifecycleCallbacks() {
                    @Override
                    public void onActivityPreCreated(Activity activity,
                                                     Bundle savedInstanceState) {
                        // Manual dark must reach the starting window
                        // too, or every page switch flashes warm
                        // white before applyTheme runs. Sheet pages
                        // keep their translucent theme.
                        // Orientation before the window is shown:
                        // applying only in onCreated let the new
                        // page flash the opposite orientation first
                        // (portrait jump flashing landscape and back).
                        applyOrientation(activity);
                        boolean dark = new Prefs(activity).shellDark();
                        if (activity instanceof SnippetsActivity) {
                            if (dark) activity.setTheme(
                                    R.style.Theme_YuPy_Sheet_Dark);
                        } else if (dark) {
                            activity.setTheme(R.style.Theme_YuPy_Dark);
                        } else {
                            // Manual light must win over system night
                            // starting window too (no black flash).
                            activity.setTheme(R.style.Theme_YuPy_Light);
                        }
                    }

                    @Override
                    public void onActivityCreated(Activity activity,
                                                  Bundle savedInstanceState) {
                        trackCreated(activity);
                        applyOrientation(activity);
                    }

                    @Override
                    public void onActivityStarted(Activity activity) {
                    }

                    @Override
                    public void onActivityResumed(Activity activity) {
                        trackResumed(activity);
                        applyOrientation(activity);
                        I18n.apply(activity);
                    }

                    @Override
                    public void onActivityPaused(Activity activity) {
                    }

                    @Override
                    public void onActivityStopped(Activity activity) {
                    }

                    @Override
                    public void onActivitySaveInstanceState(
                            Activity activity, Bundle outState) {
                    }

                    @Override
                    public void onActivityDestroyed(Activity activity) {
                        trackDestroyed(activity);
                    }
                });
    }

    /** Preload shared libs from downloaded GitHub packs
     *  (site-packages/chaquopy/lib) so extension modules that need
     *  libffi/libxml2/... find them already loaded. Failures are
     *  ignored here and surface as a normal ImportError in user
     *  code.
     *
     *  GIS packs (fiona/pyogrio/rasterio/gdal) chain four deep in
     *  reverse alphabetical order: libgdal -> libproj -> libtiff/
     *  libcurl -> libjpeg/libpsl, and libcurl/libproj also need
     *  Chaquopy's own libssl_python/libcrypto_python/
     *  libsqlite3_python from the APK native lib dir, which are
     *  not loaded yet at this point (Python has not started).
     *  The old two alphabetical passes therefore never loaded
     *  libgdal at all. Load the Chaquopy libs first, then repeat
     *  passes until a pass loads nothing new (bounded), so any
     *  dependency depth resolves.
     *
     *  Versioned libs (libgfortran.so.3, shipped by the
     *  aubio/jpegio/pycocotools/opencv packs) do not end in
     *  ".so" but libopenblas.so needs libgfortran.so.3 by that
     *  exact SONAME; skipping them left libopenblas unloadable
     *  and "import cv2" died with libopenblas.so not found in
     *  the 117-pack mega check (2026-12-21). Match ".so" and
     *  ".so.<digits>" alike. */
    private void preloadPackLibs() {
        try {
            java.io.File dir = new java.io.File(
                    new Prefs(this).sitePackagesDir(), "chaquopy/lib");
            java.io.File[] libs = dir.listFiles(
                    (d, name) -> name.endsWith(".so")
                            || name.matches(".*\\.so\\.\\d+"));
            if (libs == null || libs.length == 0) return;
            for (String name : new String[] {
                    "crypto_python", "ssl_python",
                    "sqlite3_python"}) {
                try {
                    System.loadLibrary(name);
                } catch (Throwable ignored) {}
            }
            java.util.Arrays.sort(libs);
            java.util.Set<String> loaded = new java.util.HashSet<>();
            for (int pass = 0; pass < 16
                    && loaded.size() < libs.length; pass++) {
                int progress = 0;
                for (java.io.File lib : libs) {
                    if (loaded.contains(lib.getName())) continue;
                    try {
                        System.load(lib.getAbsolutePath());
                        loaded.add(lib.getName());
                        progress++;
                    } catch (Throwable ignored) {}
                }
                if (progress == 0) break;
            }
        } catch (Throwable ignored) {}
    }

    private boolean isRunProcess() {
        String name = null;
        if (Build.VERSION.SDK_INT >= 28) {
            name = Application.getProcessName();
        } else {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                List<ActivityManager.RunningAppProcessInfo> list = am.getRunningAppProcesses();
                if (list != null) {
                    for (ActivityManager.RunningAppProcessInfo info : list) {
                        if (info.pid == android.os.Process.myPid()) { name = info.processName; break; }
                    }
                }
            }
        }
        return name != null && name.endsWith(":run");
    }
}
