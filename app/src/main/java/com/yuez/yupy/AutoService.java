package com.yuez.yupy;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.os.Build;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Accessibility bridge for pynova_auto (pyautogui-style subset).
 *  Inert until the user enables "PyNova 自动操作" in system
 *  Accessibility settings; every entry point returns false/null
 *  while disabled so Python can raise a clear error. */
public class AutoService extends AccessibilityService {
    private static volatile AutoService instance;

    public static boolean isEnabled() { return instance != null; }

    @Override public void onServiceConnected() { instance = this; }
    @Override public void onInterrupt() { }
    @Override public boolean onUnbind(android.content.Intent intent) {
        instance = null;
        return super.onUnbind(intent);
    }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) { }

    private boolean gesture(float x1, float y1, float x2, float y2,
                            long ms) {
        Path path = new Path();
        path.moveTo(x1, y1);
        if (x2 != x1 || y2 != y1) path.lineTo(x2, y2);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(
                        path, 0, Math.max(1, ms)))
                .build();
        final boolean[] done = {false};
        final CountDownLatch latch = new CountDownLatch(1);
        boolean queued = dispatchGesture(g,
                new GestureResultCallback() {
                    @Override public void onCompleted(
                            GestureDescription d) {
                        done[0] = true; latch.countDown();
                    }
                    @Override public void onCancelled(
                            GestureDescription d) {
                        latch.countDown();
                    }
                }, null);
        if (!queued) return false;
        try { latch.await(5, TimeUnit.SECONDS); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return done[0];
    }

    public static boolean click(float x, float y, long ms) {
        AutoService s = instance;
        return s != null && s.gesture(x, y, x, y, ms);
    }

    public static boolean swipe(float x1, float y1, float x2,
                                float y2, long ms) {
        AutoService s = instance;
        return s != null && s.gesture(x1, y1, x2, y2, ms);
    }

    /** action: back/home/recents/notifications/quicksettings */
    public static boolean global(String action) {
        AutoService s = instance;
        if (s == null) return false;
        int code;
        switch (action) {
            case "back": code = GLOBAL_ACTION_BACK; break;
            case "home": code = GLOBAL_ACTION_HOME; break;
            case "recents": code = GLOBAL_ACTION_RECENTS; break;
            case "notifications":
                code = GLOBAL_ACTION_NOTIFICATIONS; break;
            case "quicksettings":
                code = GLOBAL_ACTION_QUICK_SETTINGS; break;
            default: return false;
        }
        return s.performGlobalAction(code);
    }

    private AccessibilityNodeInfo focused() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return null;
        AccessibilityNodeInfo f = root.findFocus(
                AccessibilityNodeInfo.FOCUS_INPUT);
        return f != null ? f : root;
    }

    /** Set text on the focused editable node (append=false). */
    public static boolean setText(String text, boolean append) {
        AutoService s = instance;
        if (s == null) return false;
        AccessibilityNodeInfo node = s.focused();
        if (node == null) return false;
        String value = text;
        if (append && node.getText() != null) {
            value = node.getText().toString() + text;
        }
        android.os.Bundle args = new android.os.Bundle();
        args.putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                value);
        return node.performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT, args);
    }

    /** copy/paste/cut/selectall on the focused node. */
    public static boolean editAction(String action) {
        AutoService s = instance;
        if (s == null) return false;
        AccessibilityNodeInfo node = s.focused();
        if (node == null) return false;
        int code;
        switch (action) {
            case "copy": code = AccessibilityNodeInfo.ACTION_COPY; break;
            case "paste": code = AccessibilityNodeInfo.ACTION_PASTE; break;
            case "cut": code = AccessibilityNodeInfo.ACTION_CUT; break;
            case "selectall":
                code = AccessibilityNodeInfo.ACTION_SELECT; break;
            default: return false;
        }
        return node.performAction(code);
    }

    /** PNG bytes of the screen, or null (disabled / API < 30). */
    public static byte[] screenshotPng() {
        AutoService s = instance;
        if (s == null || Build.VERSION.SDK_INT < 30) return null;
        final byte[][] out = {null};
        final CountDownLatch latch = new CountDownLatch(1);
        s.takeScreenshot(Display.DEFAULT_DISPLAY,
                s.getMainExecutor(),
                new TakeScreenshotCallback() {
                    @Override public void onSuccess(
                            ScreenshotResult result) {
                        try {
                            Bitmap bmp = Bitmap.wrapHardwareBuffer(
                                    result.getHardwareBuffer(),
                                    result.getColorSpace());
                            if (bmp != null) {
                                Bitmap soft = bmp.copy(
                                        Bitmap.Config.ARGB_8888, false);
                                ByteArrayOutputStream bos =
                                        new ByteArrayOutputStream();
                                soft.compress(Bitmap.CompressFormat.PNG,
                                        100, bos);
                                out[0] = bos.toByteArray();
                            }
                        } catch (Exception ignored) {
                        } finally {
                            latch.countDown();
                        }
                    }
                    @Override public void onFailure(int errorCode) {
                        latch.countDown();
                    }
                });
        try { latch.await(10, TimeUnit.SECONDS); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return out[0];
    }
}
