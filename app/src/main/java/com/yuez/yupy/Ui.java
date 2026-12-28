package com.yuez.yupy;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * PyNova design system: Yu light shell, one spacing/radius/type scale,
 * custom rounded menus and dialogs (no system white-box popups),
 * press + enter animations everywhere.
 */
public final class Ui {
    // Palette is swapped as a whole by applyTheme(); every page reads these
    // fields while building its views, so dark mode covers the full shell.
    public static boolean dark;
    public static int BG, CARD, BORDER, TEXT, MUTED, FAINT, TRACK;
    public static int BLUE, BLUE_DARK, BLUE_SOFT, YELLOW, RED, RED_SOFT, GREEN;
    public static final int MENU_DARK_BG = 0xFF262723;
    public static final int MENU_DARK_FG = 0xFFF2F1EC;
    public static final int MENU_DARK_MUTED = 0xFFA8A9A2;
    // vc355: a dark menu over a dark shell must use the live
    // palette (custom/ocean/forest... themes), not the fixed
    // studio olive above -- that read as a brown box floating
    // over a blue-black page. The fixed colours remain only
    // for a dark-editor menu over a light shell.
    static int menuBg(boolean menuDark) {
        return !menuDark ? panelColor() : dark ? CARD : MENU_DARK_BG;
    }
    static int menuFg(boolean menuDark) {
        return !menuDark ? TEXT : dark ? TEXT : MENU_DARK_FG;
    }
    static int menuMuted(boolean menuDark) {
        return !menuDark ? MUTED : dark ? MUTED : MENU_DARK_MUTED;
    }
    static int menuBorder(boolean menuDark) {
        return !menuDark ? panelBorder()
                : dark ? BORDER : 0xFF55564E;
    }
    // Minimal Studio tokens: one radius/spacing/type scale app-wide.
    public static final int PAGE_PAD = 20, ROW_H = 64, ICON = 22;
    public static int R_CARD = 14, R_INFO = 16, R_SHEET = 24, R_CTRL = 12;
    public static int BORDER_WIDTH = 1;
    public static String BUTTON_LAYOUT = "horizontal";
    public static final String[][] SHAPES = {
            {"classic", "经典"}, {"rounded", "大圆角"}, {"sharp", "锐利直角"},
            {"soft", "柔和卡片"}, {"flat", "扁平无影"}, {"outline", "描边窗口"}};
    private static final java.util.Map<Activity, String> appliedSignatures =
            new java.util.WeakHashMap<>();

    static { setPalette(false); }

    private Ui() {}

    // Overlay registry so AI MCP observe/tap can see dialogs and
    // menus (separate windows, invisible from the activity decor).
    private static final java.util.List<Object[]> overlays =
            new java.util.ArrayList<>();

    public static void registerOverlay(View root, String kind,
                                       Runnable dismiss) {
        if (root == null) return;
        synchronized (overlays) {
            overlays.add(new Object[]{
                    new java.lang.ref.WeakReference<>(root), kind, dismiss});
        }
    }

    private static final java.util.Map<android.app.Dialog, View>
            dialogPanels = new java.util.WeakHashMap<>();

    /** Register a dialog panel as an overlay and wire its
     *  unregistration into dismiss, in a way chainOnDismiss
     *  preserves (audit P2-44: AI sheets were never registered,
     *  and a caller's plain setOnDismissListener would have
     *  clobbered the unregistration). */
    public static void registerDialogOverlay(android.app.Dialog dialog,
                                             View panel, String kind) {
        if (dialog == null || panel == null) return;
        registerOverlay(panel, kind, dialog::dismiss);
        dialogPanels.put(dialog, panel);
        dialog.setOnDismissListener(d -> {
            dialogPanels.remove(dialog);
            unregisterOverlay(panel);
        });
    }

    /** Add a dismiss callback without clobbering overlay
     *  unregistration (plain setOnDismissListener leaked the
     *  registry entry and its view tree). */
    public static void chainOnDismiss(android.app.Dialog dialog,
                                      Runnable extra) {
        if (dialog == null) return;
        dialog.setOnDismissListener(d -> {
            View panel = dialogPanels.remove(dialog);
            if (panel != null) unregisterOverlay(panel);
            if (extra != null) extra.run();
        });
    }

    public static void unregisterOverlay(View root) {
        synchronized (overlays) {
            overlays.removeIf(o -> ((java.lang.ref.WeakReference<?>) o[0])
                    .get() == root
                    || ((java.lang.ref.WeakReference<?>) o[0]).get() == null);
        }
    }

    public static View topOverlayRoot() {
        synchronized (overlays) {
            for (int i = overlays.size() - 1; i >= 0; i--) {
                View v = (View) ((java.lang.ref.WeakReference<?>) overlays
                        .get(i)[0]).get();
                if (v != null && v.isAttachedToWindow()
                        && v.getVisibility() == View.VISIBLE) return v;
            }
        }
        return null;
    }

    public static String topOverlayKind() {
        View root = topOverlayRoot();
        if (root == null) return null;
        synchronized (overlays) {
            for (int i = overlays.size() - 1; i >= 0; i--) {
                if (((java.lang.ref.WeakReference<?>) overlays.get(i)[0])
                        .get() == root) return (String) overlays.get(i)[1];
            }
        }
        return "overlay";
    }

    public static boolean dismissTopOverlay() {
        View root = topOverlayRoot();
        if (root == null) return false;
        synchronized (overlays) {
            for (int i = overlays.size() - 1; i >= 0; i--) {
                if (((java.lang.ref.WeakReference<?>) overlays.get(i)[0])
                        .get() == root) {
                    Runnable r = (Runnable) overlays.get(i)[2];
                    if (r != null) r.run();
                    return true;
                }
            }
        }
        return false;
    }


    public static String style = "studio";
    public static int customKeyword, customString, customNumber;
    public static final String[][] STYLES = {
            {"system", "根据系统"}, {"studio", "简约工作室"}, {"ocean", "海洋蓝"}, {"forest", "森林绿"},
            {"sunset", "落日橙"}, {"violet", "紫罗兰"}, {"rose", "玫瑰粉"},
            {"mono", "黑白极简"}, {"mint", "薄荷青"}};
    private static int systemAccent = 0;
    private static int accent(boolean d, String st) {
        if ("system".equals(st) && systemAccent != 0) return systemAccent;
        switch (st) {
            case "ocean": return d ? 0xFF6CB8E8 : 0xFF1565A6;
            case "forest": return d ? 0xFF7BC47F : 0xFF2E7D32;
            case "sunset": return d ? 0xFFFFAB7A : 0xFFD3542E;
            case "violet": return d ? 0xFFB39DDB : 0xFF6A4C9C;
            case "rose": return d ? 0xFFF2A7BB : 0xFFC2185B;
            case "mono": return d ? 0xFFF2F2F2 : 0xFF111111;
            case "mint": return d ? 0xFF7ED3C6 : 0xFF0E7C6B;
            default: return d ? 0xFFC9B37E : 0xFFA18B4E;
        }
    }
    private static void setPalette(boolean d) { setPalette(d, style, null); }
    private static void setPalette(boolean d, String st, org.json.JSONObject custom) {
        dark = d; style = st == null ? "studio" : st;
        int acc = accent(d, style);
        if (d) {
            BG = 0xFF1E1F1C; CARD = 0xFF262723; BORDER = 0xFF3D3E37; TRACK = 0xFF2E2F2A;
            TEXT = 0xFFF2F1EC; MUTED = 0xFFA8A9A2; FAINT = 0xFF8A8B84;
            BLUE = acc; BLUE_DARK = acc; BLUE_SOFT = TRACK;
            YELLOW = acc; RED = 0xFFE08A8A; RED_SOFT = 0xFF332222; GREEN = 0xFF5FBF8F;
            if ("ocean".equals(style)) { BG=0xFF0E1720; CARD=0xFF16222E; TRACK=0xFF1C2C3A; BORDER=0xFF2A3D4F; }
            if ("forest".equals(style)) { BG=0xFF101A12; CARD=0xFF18241A; TRACK=0xFF1F2E21; BORDER=0xFF2E4231; }
            if ("sunset".equals(style)) { BG=0xFF1E1410; CARD=0xFF2A1D16; TRACK=0xFF36261C; BORDER=0xFF4A3427; }
            if ("violet".equals(style)) { BG=0xFF171221; CARD=0xFF211A30; TRACK=0xFF2A213D; BORDER=0xFF3B2F54; }
            if ("rose".equals(style)) { BG=0xFF1E1216; CARD=0xFF2A1A20; TRACK=0xFF36222A; BORDER=0xFF4A2F3A; }
            if ("mono".equals(style)) { BG=0xFF111111; CARD=0xFF1B1B1B; TRACK=0xFF262626; BORDER=0xFF333333; }
            if ("mint".equals(style)) { BG=0xFF0F1B19; CARD=0xFF172622; TRACK=0xFF1E302C; BORDER=0xFF2B423D; }
        } else {
            BG = 0xFFF7F7F5; CARD = 0xFFFFFFFF; BORDER = 0xFFE0E0DA; TRACK = 0xFFEFEFEC;
            TEXT = 0xFF191A18; MUTED = 0xFF6E6F6A; FAINT = 0xFF6B6C66;
            BLUE = "studio".equals(style) ? 0xFF191A18 : acc; BLUE_DARK = acc; BLUE_SOFT = TRACK;
            YELLOW = acc; RED = 0xFFC0453E; RED_SOFT = 0xFFF6E9E8; GREEN = 0xFF2E7D52;
            if ("ocean".equals(style)) { BG=0xFFF2F7FB; TRACK=0xFFE3EEF6; BORDER=0xFFCFE0EE; }
            if ("forest".equals(style)) { BG=0xFFF3F8F3; TRACK=0xFFE4F0E4; BORDER=0xFFCFE3CF; }
            if ("sunset".equals(style)) { BG=0xFFFFF6F0; TRACK=0xFFFBE8DA; BORDER=0xFFF3D5BE; }
            if ("violet".equals(style)) { BG=0xFFF6F3FB; TRACK=0xFFEBE4F6; BORDER=0xFFDCD0EF; }
            if ("rose".equals(style)) { BG=0xFFFFF4F7; TRACK=0xFFFBE4EC; BORDER=0xFFF4CFDC; }
            if ("mono".equals(style)) { BG=0xFFFAFAFA; TRACK=0xFFEEEEEE; BORDER=0xFFDDDDDD; }
            if ("mint".equals(style)) { BG=0xFFF0FAF7; TRACK=0xFFDFF3EC; BORDER=0xFFC7E7DB; }
        }
        BLUE_SOFT = TRACK;
        // vc358: a custom theme whose polarity disagrees with the
        // requested shell mode must not override it. Picking 浅色
        // with a dark custom theme active used to leave the shell
        // dark while the editor went light (the switch looked
        // broken). The custom theme stays selected and applies
        // again as soon as the shell mode matches its polarity;
        // enabling a custom theme syncs theme_mode to it
        // (SettingsActivity.enableCustomTheme).
        if (custom != null && (luminance(opaque(parseColor(
                custom.optString("bg"), BG))) < 0.18) != d) {
            custom = null;
        }
        if (custom != null) {
            // Custom themes are user/imported data: force opaque and
            // repair unreadable combinations instead of trusting hex
            // values (white-on-white imports used to blank the app,
            // and a dark custom bg under a light shell inverted the
            // editor bars). Derived tokens stay distinct so tracks,
            // borders and muted text never collapse into the card.
            BG = opaque(parseColor(custom.optString("bg"), BG));
            CARD = opaque(parseColor(custom.optString("card"), CARD));
            TEXT = ensureContrastBoth(opaque(parseColor(
                    custom.optString("text"), TEXT)), BG, CARD, 4.5);
            int a = ensureContrastBoth(opaque(parseColor(
                    custom.optString("accent"), acc)), BG, CARD, 3.0);
            BLUE = a; BLUE_DARK = a; YELLOW = a;
            TRACK = blend(CARD, TEXT, luminance(CARD) < 0.5 ? 0.14f : 0.08f);
            BLUE_SOFT = blend(CARD, a, 0.16f);
            BORDER = blend(CARD, TEXT, 0.28f);
            MUTED = ensureContrastBoth(blend(TEXT, BG, 0.32f), BG, CARD, 3.5);
            FAINT = ensureContrastBoth(blend(TEXT, BG, 0.48f), BG, CARD, 3.0);
            RED = ensureContrastBoth(RED, BG, CARD, 3.0);
            GREEN = ensureContrastBoth(GREEN, BG, CARD, 3.0);
            RED_SOFT = blend(CARD, RED, 0.14f);
            int editorBg = luminance(BG) < 0.18 ? BG : CARD;
            customKeyword = ensureContrast(opaque(parseColor(
                    custom.optString("keyword"), a)), editorBg, 3.0);
            customString = ensureContrast(opaque(parseColor(
                    custom.optString("string"), a)), editorBg, 3.0);
            customNumber = ensureContrast(opaque(parseColor(
                    custom.optString("number"), a)), editorBg, 3.0);
            dark = luminance(BG) < 0.18;
        } else { customKeyword = customString = customNumber = 0; }
    }

    public static int opaque(int color) { return color | 0xFF000000; }
    public static double luminance(int color) {
        double r = channel(Color.red(color));
        double g = channel(Color.green(color));
        double b = channel(Color.blue(color));
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }
    private static double channel(int v) {
        double c = v / 255.0;
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }
    public static double contrast(int a, int b) {
        double x = luminance(a) + 0.05, y = luminance(b) + 0.05;
        return Math.max(x, y) / Math.min(x, y);
    }
    /** Black or white, whichever reads better on this fill. */
    public static int contrastText(int bg) {
        return contrast(0xFF000000, bg) >= contrast(0xFFFFFFFF, bg)
                ? 0xFF191A18 : 0xFFFFFFFF;
    }
    public static int blend(int color, int other, float t) {
        t = Math.max(0f, Math.min(1f, t));
        int r = Math.round(Color.red(color) * (1 - t) + Color.red(other) * t);
        int g = Math.round(Color.green(color) * (1 - t) + Color.green(other) * t);
        int b = Math.round(Color.blue(color) * (1 - t) + Color.blue(other) * t);
        return Color.rgb(r, g, b);
    }
    /** Move fg toward black/white (whichever contrasts bg) until readable. */
    public static int ensureContrast(int fg, int bg, double min) {
        fg = opaque(fg); bg = opaque(bg);
        if (contrast(fg, bg) >= min) return fg;
        int target = contrast(0xFF000000, bg) >= contrast(0xFFFFFFFF, bg)
                ? 0xFF000000 : 0xFFFFFFFF;
        for (float t = 0.1f; t <= 1.001f; t += 0.1f) {
            int c = blend(fg, target, Math.min(1f, t));
            if (contrast(c, bg) >= min) return c;
        }
        return target;
    }
    /** Search black/white/grey ramp for a color readable on both
     *  surfaces; alternating single-surface repair oscillates when
     *  BG and CARD have opposite polarity. Falls back to the best
     *  worst-case contrast found. */
    public static int ensureContrastBoth(int fg, int bg, int card, double min) {
        fg = opaque(fg);
        if (contrast(fg, bg) >= min && contrast(fg, card) >= min) return fg;
        int best = fg; double bestScore = Math.min(contrast(fg, bg), contrast(fg, card));
        for (int target : new int[]{0xFF000000, 0xFFFFFFFF}) {
            for (float t = 0.05f; t <= 1.001f; t += 0.05f) {
                int c = blend(fg, target, Math.min(1f, t));
                double score = Math.min(contrast(c, bg), contrast(c, card));
                if (score > bestScore) { bestScore = score; best = c; }
                if (score >= min) return c;
            }
        }
        return best;
    }
    public static int parseColor(String hex, int fallback) {
        try {
            if (hex == null || hex.isEmpty()) return fallback;
            String h = hex.trim(); if (!h.startsWith("#")) h = "#" + h;
            return Color.parseColor(h);
        } catch (Exception e) { return fallback; }
    }
    public static org.json.JSONObject activeCustom(Prefs prefs) {
        try {
            String name = prefs.activeCustomTheme();
            if (name == null || name.isEmpty()) return null;
            org.json.JSONArray arr = new org.json.JSONArray(prefs.customThemes());
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o != null && name.equals(o.optString("name"))) return o;
            }
        } catch (Exception ignored) {}
        return null;
    }

    /**
     * Apply whole-app theme before a page builds its views. Dark mode turns
     * every shell surface dark, including status/navigation bars.
     */
    public static void applyTheme(Activity a) {
        // Refresh the dp() density cache (288 hot-path):
        // applyTheme runs in every activity's onCreate before
        // its views build, and a density change recreates the
        // activity (density is not in configChanges), so the
        // cached value can never outlive its display.
        cachedDensity = a.getResources()
                .getDisplayMetrics().density;
        Prefs prefs = new Prefs(a);
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            try { systemAccent = a.getColor(prefs.shellDark()
                    ? android.R.color.system_accent1_200
                    : android.R.color.system_accent1_600); }
            catch (Exception ignored) { systemAccent = 0; }
        }
        R_CARD = prefs.cardRadius(); R_INFO = Math.min(32, R_CARD + 2);
        R_SHEET = prefs.windowRadius(); R_CTRL = prefs.iconCorner();
        BORDER_WIDTH = prefs.borderWidth();
        BUTTON_LAYOUT = prefs.buttonLayout();
        setPalette(prefs.shellDark(), prefs.styleTheme(), activeCustom(prefs));
        appliedSignatures.put(a, prefs.themeSignature());
        Window w = a.getWindow();
        if (w != null) {
            w.setStatusBarColor(BG);
            // Nav bar same as page BG + no divider: CARD nav bar
            // against BG page drew a second line at the bottom of
            // every page (last row hairline + nav boundary).
            w.setNavigationBarColor(BG);
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                w.setNavigationBarDividerColor(android.graphics.Color.TRANSPARENT);
            }
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                w.setNavigationBarContrastEnforced(false);
            }
            // Inlined flag bit; ignored on API < 26.
            @android.annotation.SuppressLint("InlinedApi")
            int lightNav = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            int flags = w.getDecorView().getSystemUiVisibility();
            if (dark) {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                flags &= ~lightNav;
            } else {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                flags |= lightNav;
            }
            w.getDecorView().setSystemUiVisibility(flags);
            // Status bar auto-adapts: icon brightness follows the
            // actual bar colour luminance, not just the theme flag.
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                double lum = (0.299 * android.graphics.Color.red(BG)
                        + 0.587 * android.graphics.Color.green(BG)
                        + 0.114 * android.graphics.Color.blue(BG)) / 255.0;
                android.view.WindowInsetsController ic =
                        w.getInsetsController();
                if (ic != null) {
                    int mask = android.view.WindowInsetsController
                            .APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController
                            .APPEARANCE_LIGHT_NAVIGATION_BARS;
                    ic.setSystemBarsAppearance(lum > 0.6 ? mask : 0, mask);
                }
                w.setStatusBarContrastEnforced(false);
            }
            w.setBackgroundDrawable(new ColorDrawable(BG));
        }
    }

    /** True when theme changed while this page sat in the back stack. */
    public static boolean themeStale(Activity a) {
        // Per-activity record: a global signature would be overwritten
        // by the settings page itself, hiding the change from pages
        // underneath it in the back stack.
        String applied = appliedSignatures.get(a);
        return applied == null || !applied.equals(Prefs.themeSignatureOf(a));
    }

    /** Call from onResume: rebuild the page in the new theme if needed. */
    public static boolean recreateIfThemeStale(Activity a) {
        if (!themeStale(a)) return false;
        recreateForTheme(a);
        return true;
    }

    /** Recreate without a light/dark flash: paint the window in the
     *  new palette first and suppress the window transition, whose
     *  exit fade otherwise shows the old theme background. */
    public static void recreateForTheme(Activity a) {
        applyTheme(a);
        Window w = a.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(BG));
            if (w.getDecorView() != null) {
                w.getDecorView().setBackgroundColor(BG);
            }
        }
        a.recreate();
        a.overridePendingTransition(0, 0);
    }

    /** Edge fade on horizontal strips (symbol/chip/key bars) so a
     *  half-cut last item reads as "scroll for more", not clipped. */
    public static void hFade(HorizontalScrollView hs) {
        hs.setHorizontalScrollBarEnabled(false);
        hs.setHorizontalFadingEdgeEnabled(true);
        hs.setFadingEdgeLength(dp(hs.getContext(), 28));
        hs.setClipToPadding(false);
    }

    /** Vertical counterpart of hFade (vc357): pages whose last
     *  row/button sat half-cut at the bottom with no scroll hint
     *  (packaging tab buttons, toolbox forms) read as clipped.
     *  Fading edge + persistent thin scrollbar, same as menus. */
    public static void vFade(android.widget.ScrollView sv) {
        sv.setVerticalScrollBarEnabled(true);
        sv.setScrollbarFadingEnabled(false);
        sv.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        sv.setScrollBarSize(dp(sv.getContext(), 4));
        sv.setVerticalFadingEdgeEnabled(true);
        sv.setFadingEdgeLength(dp(sv.getContext(), 28));
        sv.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
    }

    /** Long-menu scroll affordance (266, landscape audit P1-1):
     *  a capped menu used to cut the last row half-off with no
     *  hint that more rows sat below, so users read the cut row
     *  as the end of the menu. Keep a persistent thin scrollbar
     *  (only drawn while content overflows) plus a bottom/top
     *  fading edge, so "there is more, scroll" is visible at
     *  rest, not only mid-fling. */
    private static void menuScrollHint(ScrollView scroll) {
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setScrollbarFadingEnabled(false);
        scroll.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        scroll.setScrollBarSize(dp(scroll.getContext(), 4));
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(dp(scroll.getContext(), 28));
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
    }

    private static float cachedDensity;
    /** Split layout gate: the landscape-version switch must actually
     *  control the split (phone landscape ~800dp wide previously got
     *  no split with the switch ON, tablet portrait got one with it
     *  OFF). Switch on + >=600dp wide = split; real tablets
     *  (smallest width >=600dp) split at >=720dp regardless. */
    public static boolean isWide(Context c) {
        android.content.res.Configuration cfg =
                c.getResources().getConfiguration();
        if (cfg.screenWidthDp < 600) return false;
        if (Prefs.landscapeOf(c)) return true;
        return cfg.smallestScreenWidthDp >= 600 && cfg.screenWidthDp >= 720;
    }
    /** Narrow breakpoint: top bars drop decoration below this. */
    public static boolean isNarrow(Context c) {
        return c.getResources().getConfiguration().screenWidthDp < 360;
    }
    /** Narrow screen OR large system font: text rows that fit at
     *  360dp/1.0x squeeze to zero width at fontScale 1.3. */
    public static boolean isTightText(Context c) {
        android.content.res.Configuration cfg =
                c.getResources().getConfiguration();
        return cfg.screenWidthDp < 360 || cfg.fontScale >= 1.25f
                || (cfg.screenWidthDp < 400
                        && !"zh".equals(I18n.resolved(c)));
    }
    public static boolean isLandscape(Context c) {
        return c.getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
    }
    /** Short-height (phone landscape) compact tier. */
    public static boolean isCompactHeight(Context c) {
        return c.getResources().getConfiguration().screenHeightDp < 500;
    }
    /** Window width in px (vc291 landscape audit): in
     *  split-screen / foldable multi-window the display
     *  metrics still report the whole display, so every
     *  widthPixels-based cap (dialogs, sheets, drawers,
     *  menus) sized itself for the full screen and
     *  overflowed the app's own pane. Configuration
     *  screenWidthDp is the window's width; fall back to
     *  the display only if it is undefined. */
    public static int windowWidthPx(Context c) {
        int wDp = c.getResources().getConfiguration().screenWidthDp;
        return wDp > 0 ? dp(c, wDp)
                : c.getResources().getDisplayMetrics().widthPixels;
    }
    /** Window height in px; see windowWidthPx. */
    public static int windowHeightPx(Context c) {
        int hDp = c.getResources().getConfiguration().screenHeightDp;
        return hDp > 0 ? dp(c, hDp)
                : c.getResources().getDisplayMetrics().heightPixels;
    }
    /** Palette preview without mutating global tokens:
     *  {bg, card, accent, text, track} for a style id. */
    public static int[] previewColors(String st, boolean d) {
        int acc = accent(d, st);
        int bg, card, text, track;
        if (d) {
            bg = 0xFF1E1F1C; card = 0xFF262723; text = 0xFFF2F1EC; track = 0xFF2E2F2A;
            switch (st) {
                case "ocean": bg=0xFF0E1720; card=0xFF16222E; track=0xFF1C2C3A; break;
                case "forest": bg=0xFF101A12; card=0xFF18241A; track=0xFF1F2E21; break;
                case "sunset": bg=0xFF1E1410; card=0xFF2A1D16; track=0xFF36261C; break;
                case "violet": bg=0xFF171221; card=0xFF211A30; track=0xFF2A213D; break;
                case "rose": bg=0xFF1E1216; card=0xFF2A1A20; track=0xFF36222A; break;
                case "mono": bg=0xFF111111; card=0xFF1B1B1B; track=0xFF262626; break;
                case "mint": bg=0xFF0F1B19; card=0xFF172622; track=0xFF1E302C; break;
                default: break;
            }
        } else {
            bg = 0xFFF7F7F5; card = 0xFFFFFFFF; text = 0xFF191A18; track = 0xFFEFEFEC;
            switch (st) {
                case "ocean": bg=0xFFF2F7FB; track=0xFFE3EEF6; break;
                case "forest": bg=0xFFF3F8F3; track=0xFFE4F0E4; break;
                case "sunset": bg=0xFFFFF6F0; track=0xFFFBE8DA; break;
                case "violet": bg=0xFFF6F3FB; track=0xFFEBE4F6; break;
                case "rose": bg=0xFFFFF4F7; track=0xFFFBE4EC; break;
                case "mono": bg=0xFFFAFAFA; track=0xFFEEEEEE; break;
                case "mint": bg=0xFFF0FAF7; track=0xFFDFF3EC; break;
                default: break;
            }
        }
        return new int[]{bg, card, acc, text, track};
    }
    public static java.util.concurrent.ExecutorService safeExec() {
        java.util.concurrent.ThreadPoolExecutor e =
            new java.util.concurrent.ThreadPoolExecutor(1, 1, 0L,
                java.util.concurrent.TimeUnit.MILLISECONDS,
                // vc377: bounded queue; DiscardPolicy on an
                // unbounded queue never fired, so a flooded
                // settings/pip executor queued without limit.
                new java.util.concurrent.ArrayBlockingQueue<>(64),
                r -> { Thread t = new Thread(r); t.setDaemon(true); return t; });
        e.setRejectedExecutionHandler(
            new java.util.concurrent.ThreadPoolExecutor
                    .DiscardOldestPolicy());
        return e;
    }
    public static int dp(Context c, float v) {
        // True cache (288 hot-path): the old body walked
        // getResources().getDisplayMetrics() on every one of
        // ~1900 call sites (hundreds per page/list rebuild)
        // and only then compared against the cache, so the
        // cache saved nothing. Density is refreshed by
        // applyTheme() on every activity creation; the first
        // call before any applyTheme populates it here.
        float d = cachedDensity;
        if (d == 0f) {
            d = c.getResources().getDisplayMetrics().density;
            cachedDensity = d;
        }
        return Math.round(v * d);
    }

    /** Material emphasized-decelerate curve: fast start, soft landing,
     *  shared by page/sheet/menu entrances so motion feels unified. */
    private static final android.view.animation.Interpolator EASE_OUT =
            new PathInterpolator(0.05f, 0.7f, 0.1f, 1f);
    public static android.view.animation.Interpolator easeOut() {
        return EASE_OUT;
    }

    public static GradientDrawable bg(int color, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    public static GradientDrawable bgStroke(int color, int stroke, float radiusDp, Context c) {
        GradientDrawable d = bg(color, radiusDp, c);
        d.setStroke(Math.max(0, dp(c, Math.max(0, BORDER_WIDTH))), stroke);
        return d;
    }

    public static GradientDrawable bgStrokeWidth(int color, int stroke,
            float radiusDp, float widthDp, Context c) {
        GradientDrawable d = bg(color, radiusDp, c);
        d.setStroke(Math.max(1, dp(c, widthDp)), stroke);
        return d;
    }

    /** Floating layer surface (menu/dialog/sheet): tinted away from
     *  the page/editor white plus a clearly visible border, since
     *  shadows are removed app-wide (Yue: 菜单编辑器悬浮球都是白色
     *  分不清层级). */
    public static int panelColor() {
        return blend(CARD, TEXT, dark ? 0.10f : 0.055f);
    }
    public static int panelBorder() {
        return blend(BORDER, TEXT, dark ? 0.45f : 0.38f);
    }
    public static GradientDrawable panelBg(float radiusDp, Context c) {
        return bgStrokeWidth(panelColor(), panelBorder(), radiusDp, 1f, c);
    }

    /**
     * Flat list surface (v1.9): plain fill, no rounded box, no outline,
     * only a hairline along the bottom edge so consecutive rows read as
     * one flat list. Rows sit inside the page's 16dp side padding, so
     * the hairline aligns with the row content.
     */
    /** Bottom-hairline-only background (294 hot-path): the
     *  old flatBg built two GradientDrawables plus a
     *  LayerDrawable (with its LayerState and child array)
     *  for every list row on every page/list rebuild, to
     *  draw one 1dp line over a transparent fill. This is
     *  the same pixels -- transparent fill, BORDER line of
     *  the same height pinned to the bottom edge, colour
     *  captured at creation exactly as before -- in one
     *  drawable. Nobody casts or mutates the result (all
     *  call sites only setBackground it). */
    private static final class HairlineDrawable extends Drawable {
        private final Paint paint = new Paint();
        private final int baseAlpha;
        private final int lineH;
        private int alpha = 255;

        HairlineDrawable(int color, int lineH) {
            paint.setColor(color);
            baseAlpha = Color.alpha(color);
            this.lineH = lineH;
        }

        @Override public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            paint.setAlpha(alpha * baseAlpha / 255);
            canvas.drawRect(b.left, b.bottom - lineH,
                    b.right, b.bottom, paint);
        }

        @Override public void setAlpha(int a) {
            if (alpha != a) { alpha = a; invalidateSelf(); }
        }

        @Override public void setColorFilter(ColorFilter cf) {
            paint.setColorFilter(cf);
            invalidateSelf();
        }

        @Override public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    public static Drawable flatBg(Context c) {
        // Transparent fill + bottom hairline: correct on BG and CARD.
        return new HairlineDrawable(BORDER, Math.max(1, dp(c, 1)));
    }

    /** Flat row surface (audit P2-122): transparent fill plus a
     *  bottom hairline, no rounded box. This is the default for
     *  list rows and grouped blocks; use softTint only when the
     *  colour itself carries meaning. The old flatTint() hid
     *  both shapes behind one name (hairline for BG/CARD,
     *  rounded fill otherwise), so callers could not tell which
     *  layer they were getting. */
    public static Drawable flatHairline(Context c) {
        return flatBg(c);
    }

    /** Soft semantic fill (audit P2-122): rounded tinted block
     *  with no border, for error/quote/selected states where
     *  colour means something. Never for plain list rows --
     *  those are flatHairline. A transparent colour stays
     *  transparent (unselected row), it does not silently
     *  become a hairline. */
    public static Drawable softTint(Context c, int color) {
        return bg(color, R_CARD, c);
    }

    /** Active tab/chip: rounded soft-blue selected background,
     *  low and harmonious, never a sharp square or big circle. */
    public static final float R_SELECT = 6;
    /** Selected tab/chip/Pip label: rectangular, slight 6dp radius,
     *  vertically inset so a 44dp touch target never reads as a
     *  circle/pill. Never 999/half-height here. */
    public static Drawable selectionBg(Context c) {
        return selectionBg(c, BLUE_SOFT);
    }
    /** Vertically-inset rounded selection fill (294
     *  hot-path): same pixels as the old LayerDrawable +
     *  GradientDrawable pair (6dp top/bottom inset, R_SELECT
     *  radius, colour captured at creation), one drawable
     *  instead of three objects per chip/tab refresh. Still
     *  not an InsetDrawable: that reports padding and
     *  setBackground then overwrote the view's own padding
     *  (tablet settings nav selected item text stuck to the
     *  left edge). This reports no padding, like the layer
     *  version did. */
    private static final class SelectionDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final int baseAlpha;
        private final int inset;
        private final float radius;
        private int alpha = 255;

        SelectionDrawable(int color, int inset, float radius) {
            paint.setColor(color);
            baseAlpha = Color.alpha(color);
            this.inset = inset;
            this.radius = radius;
        }

        @Override public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            rect.set(b.left, b.top + inset,
                    b.right, b.bottom - inset);
            if (rect.width() <= 0 || rect.height() <= 0) return;
            paint.setAlpha(alpha * baseAlpha / 255);
            float r = Math.min(radius, Math.min(
                    rect.width(), rect.height()) / 2f);
            canvas.drawRoundRect(rect, r, r, paint);
        }

        @Override public void setAlpha(int a) {
            if (alpha != a) { alpha = a; invalidateSelf(); }
        }

        @Override public void setColorFilter(ColorFilter cf) {
            paint.setColorFilter(cf);
            invalidateSelf();
        }

        @Override public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    public static Drawable selectionBg(Context c, int color) {
        return new SelectionDrawable(color, dp(c, 6),
                dp(c, R_SELECT));
    }
    public static Drawable tabUnderline(Context c) {
        return selectionBg(c);
    }

    // Audit P2-121: cardBg()/listCard()/emptyCard() are gone.
    // They had degenerated to flat hairlines while callers kept
    // card padding, rounded ripple and inter-row gaps, so the
    // tappable boundary was unreadable. Rows now say flatBg /
    // flatHairline / listRow / emptyState directly.

    /**
     * Clip a floating view to its rounded outline. Shadows are
     * removed app-wide (Yue order), so this only pins the outline
     * to the same corner radius as the background and clips to
     * it; no elevation, no shadow colours, and callers no longer
     * leave a transparent margin around the view (audit
     * P1-10/P2-37/P2-38: the old shadowPad ring was a dead zone
     * where taps did not count as tapping outside).
     */
    // Outline providers are stateless given the radius px,
    // and addRipple/clipRounded run per row/control on every
    // page rebuild (294 hot-path): share one provider per
    // radius instead of an anonymous instance per view.
    // UI-thread only, like every caller.
    private static final java.util.Map<Float,
            android.view.ViewOutlineProvider> OUTLINE_PROVIDERS =
            new java.util.HashMap<>();

    private static android.view.ViewOutlineProvider
            outlineProvider(final float rPx) {
        android.view.ViewOutlineProvider p =
                OUTLINE_PROVIDERS.get(rPx);
        if (p == null) {
            if (OUTLINE_PROVIDERS.size() >= 32) {
                OUTLINE_PROVIDERS.clear();
            }
            p = new android.view.ViewOutlineProvider() {
                @Override
                public void getOutline(View view,
                                       android.graphics.Outline outline) {
                    float rad = Math.min(rPx, Math.min(
                            view.getWidth(),
                            view.getHeight()) / 2f);
                    outline.setRoundRect(0, 0, view.getWidth(),
                            view.getHeight(), rad);
                }
            };
            OUTLINE_PROVIDERS.put(rPx, p);
        }
        return p;
    }

    public static void clipRounded(View v, float radiusDp) {
        v.setOutlineProvider(outlineProvider(
                dp(v.getContext(), radiusDp)));
        v.setClipToOutline(true);
        v.setElevation(0); // no shadows app-wide
    }

    /**
     * Bottom-sheet drag handle that actually drags (audit
     * P2-43/P2-44): the old 40x4 bar was decoration. The wrap is
     * a full-width touch strip (heightDp, sized so each sheet's
     * header height is unchanged); dragging down moves the
     * panel with the finger, releasing past 80dp dismisses,
     * otherwise the panel springs back. A plain tap also
     * dismisses, so the handle is a real control for
     * accessibility too. Shared by Ui bottom menus and the AI
     * sheets so both behave the same.
     */
    public static View sheetHandle(Activity a, View panel,
                                   Runnable dismiss, int barColor,
                                   int heightDp) {
        FrameLayout wrap = new FrameLayout(a);
        wrap.setMinimumHeight(dp(a, heightDp));
        View bar = new View(a);
        bar.setBackground(bg(barColor, 999, a));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(
                dp(a, 40), dp(a, 4), Gravity.CENTER);
        wrap.addView(bar, bp);
        wrap.setContentDescription(I18n.t(a, "下滑或点按关闭"));
        wrap.setClickable(true);
        wrap.setOnClickListener(v -> dismiss.run());
        final float[] downY = {0f};
        final boolean[] dragged = {false};
        // Hoisted (290 hot-path): dp() ran on every ACTION_MOVE.
        final int dragSlop = dp(a, 8);
        final int dismissSlop = dp(a, 80);
        wrap.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY[0] = ev.getRawY();
                    dragged[0] = false;
                    panel.animate().cancel();
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dy = Math.max(0f, ev.getRawY() - downY[0]);
                    if (dy > dragSlop) dragged[0] = true;
                    panel.setTranslationY(dy);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    float dy = Math.max(0f, ev.getRawY() - downY[0]);
                    if (dy > dismissSlop) {
                        dismiss.run();
                    } else if (!dragged[0]) {
                        v.performClick();
                    } else {
                        panel.animate().translationY(0f)
                                .setDuration(180)
                                .setInterpolator(easeOut())
                                .withEndAction(() ->
                                        panel.setTranslationY(0f))
                                .start();
                    }
                    return true;
                }
                default:
                    return false;
            }
        });
        return wrap;
    }

    private static final java.util.Map<String, Typeface> fontCache = new java.util.HashMap<>();
    public static final String[][] FONTS = {
            {"system", "系统默认"}, {"monospace", "系统等宽"}, {"sans", "系统无衬线"},
            {"serif", "系统衬线"}, {"dejavu-mono", "DejaVu Mono"},
            {"liberation-mono", "Liberation Mono"}, {"noto-mono", "Noto Sans Mono"},
            {"dejavu-sans", "DejaVu Sans"}, {"liberation-serif", "Liberation Serif"},
            {"dejavu-serif-cond", "DejaVu Serif Condensed"},
            {"noto-sans-sc", "思源黑体 SC"}, {"noto-serif-sc", "思源宋体 SC"},
            {"noto-mono-sc", "思源等宽 SC"}, {"custom", "导入的字体"}};
    // Burst cache: building a page creates hundreds of text
    // views, each used to construct several Prefs (SP lock+map).
    private static volatile long prefsCacheAt;
    private static volatile String cacheCodeFont, cacheUiFont, cacheCustomPath;
    private static volatile int cacheFontWeight;
    private static volatile float cacheLineHeight = 1.35f;
    // Custom-font file stamp, refreshed inside the same
    // 500ms burst window as the font keys/path themselves
    // (294 hot-path): typeface() used to stat the file
    // (length + lastModified, two syscalls) on EVERY
    // Ui.text() when a custom font was active -- hundreds
    // of stats per page rebuild. The keys were already up
    // to 500ms stale by design, so the stamp sharing that
    // window changes no freshness class; a re-imported
    // font still lands on the next refresh.
    private static volatile long cacheCustomLen, cacheCustomMod;
    private static void refreshPrefsCache(Context c) {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - prefsCacheAt < 500 && cacheUiFont != null) return;
        Prefs prefs = new Prefs(c);
        cacheCodeFont = prefs.codeFont();
        cacheUiFont = prefs.uiFont();
        cacheCustomPath = prefs.customFontPath();
        cacheFontWeight = prefs.fontWeight();
        cacheLineHeight = prefs.lineHeight();
        if (("custom".equals(cacheCodeFont)
                || "custom".equals(cacheUiFont))
                && cacheCustomPath != null
                && !cacheCustomPath.isEmpty()) {
            java.io.File f = new java.io.File(cacheCustomPath);
            cacheCustomLen = f.length();
            cacheCustomMod = f.lastModified();
        } else {
            cacheCustomLen = 0;
            cacheCustomMod = 0;
        }
        prefsCacheAt = now;
    }
    public static float cachedLineHeight(Context c) {
        refreshPrefsCache(c);
        return cacheLineHeight;
    }

    // 4-slot typeface memo (code x bold) (294 hot-path):
    // typeface() runs per Ui.text() -- hundreds per page --
    // and the old body concatenated a cache-key string and
    // hashed it into fontCache on every call. The memo is
    // validated field-wise against the burst-cached prefs,
    // so a font/weight/custom-file change misses and the
    // fontCache path below rebuilds exactly as before.
    private static final Typeface[] memoTypeface = new Typeface[4];
    private static final String[] memoFontKey = new String[4];
    private static final int[] memoFontWeight = new int[4];
    private static final long[] memoCustomLen = new long[4];
    private static final long[] memoCustomMod = new long[4];

    public static Typeface typeface(Context c, boolean code, boolean bold) {
        refreshPrefsCache(c);
        return typefaceCached(c, code, bold);
    }

    /** typeface() with refreshPrefsCache already done by the
     *  caller (text/rawText refresh once for typeface +
     *  line height instead of twice per TextView). */
    private static Typeface typefaceCached(Context c,
            boolean code, boolean bold) {
        String key = code ? cacheCodeFont : cacheUiFont;
        int weight = cacheFontWeight;
        boolean custom = "custom".equals(key);
        int slot = (code ? 2 : 0) + (bold ? 1 : 0);
        Typeface memo = memoTypeface[slot];
        if (memo != null && weight == memoFontWeight[slot]
                && key != null && key.equals(memoFontKey[slot])
                && (!custom || (cacheCustomLen == memoCustomLen[slot]
                        && cacheCustomMod == memoCustomMod[slot]))) {
            return memo;
        }
        String ck = key + "|" + weight + "|" + bold + (custom ? "|" + cacheCustomLen + "|" + cacheCustomMod : "");
        Typeface hit = fontCache.get(ck);
        if (hit != null) {
            memoTypeface[slot] = hit;
            memoFontKey[slot] = key;
            memoFontWeight[slot] = weight;
            memoCustomLen[slot] = cacheCustomLen;
            memoCustomMod[slot] = cacheCustomMod;
            return hit;
        }
        Typeface base;
        try {
            if ("custom".equals(key) && !cacheCustomPath.isEmpty()) {
                base = Typeface.createFromFile(cacheCustomPath);
            } else if (key.contains("-")) {
                try { base = Typeface.createFromAsset(c.getAssets(), "fonts/" + key + ".ttf"); }
                catch (Exception e2) { base = Typeface.createFromAsset(c.getAssets(), "fonts/" + key + ".otf"); }
            } else if ("serif".equals(key)) base = Typeface.SERIF;
            else if ("sans".equals(key)) base = Typeface.SANS_SERIF;
            else if ("monospace".equals(key)) base = Typeface.MONOSPACE;
            else base = Typeface.DEFAULT;
        } catch (Exception e) { base = code ? Typeface.MONOSPACE : Typeface.DEFAULT; }
        Typeface out;
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            out = Typeface.create(base, bold ? Math.max(weight, 700) : weight, false);
        } else {
            out = Typeface.create(base, bold || weight >= 600 ? Typeface.BOLD : Typeface.NORMAL);
        }
        if (fontCache.size() >= 16) fontCache.clear();
        fontCache.put(ck, out);
        memoTypeface[slot] = out;
        memoFontKey[slot] = key;
        memoFontWeight[slot] = weight;
        memoCustomLen[slot] = cacheCustomLen;
        memoCustomMod[slot] = cacheCustomMod;
        return out;
    }
    /** Typeface for an arbitrary font key (font-page previews). */
    public static Typeface typefaceFor(Context c, String key, boolean bold) {
        // Custom preview must follow the file on disk (audit
        // P2-92 delete/re-import): a key of just "custom" kept
        // serving the deleted font's typeface from cache.
        String ck = "for|" + key + "|" + bold;
        if ("custom".equals(key)) {
            java.io.File f = new java.io.File(new Prefs(c).customFontPath());
            ck += "|" + f.length() + "|" + f.lastModified();
        }
        Typeface hit = fontCache.get(ck);
        if (hit != null) return hit;
        try {
            Typeface base;
            if ("custom".equals(key)) {
                String path = new Prefs(c).customFontPath();
                base = path.isEmpty() ? Typeface.DEFAULT
                        : Typeface.createFromFile(path);
            } else if (key.contains("-")) {
                try { base = Typeface.createFromAsset(c.getAssets(), "fonts/" + key + ".ttf"); }
                catch (Exception e2) { base = Typeface.createFromAsset(c.getAssets(), "fonts/" + key + ".otf"); }
            } else if ("serif".equals(key)) base = Typeface.SERIF;
            else if ("sans".equals(key)) base = Typeface.SANS_SERIF;
            else if ("monospace".equals(key)) base = Typeface.MONOSPACE;
            else base = Typeface.DEFAULT;
            Typeface out = Typeface.create(base,
                    bold ? Typeface.BOLD : Typeface.NORMAL);
            if (fontCache.size() >= 24) fontCache.clear();
            fontCache.put(ck, out);
            return out;
        } catch (Exception e) {
            return bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT;
        }
    }
    /** vc359: TEXT_ALIGNMENT_VIEW_START (vc358, for RTL list
     *  alignment) silently overrides the horizontal half of
     *  setGravity, so every fixed-width centred label --
     *  initial avatars, learn chapter numbers, dialog and
     *  Pip buttons, segmented tabs -- hugged the left edge.
     *  Keep the RTL start alignment by default, but let an
     *  explicit centre/end gravity win by mirroring it into
     *  textAlignment whenever gravity is set. */
    static final class AlignTextView extends TextView {
        AlignTextView(Context c) { super(c); }
        @Override public void setGravity(int gravity) {
            super.setGravity(gravity);
            int h = gravity & Gravity.HORIZONTAL_GRAVITY_MASK;
            if (h == Gravity.CENTER_HORIZONTAL) {
                setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
            } else if (h == Gravity.RIGHT
                    || (gravity & Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)
                            == Gravity.END) {
                setTextAlignment(View.TEXT_ALIGNMENT_VIEW_END);
            } else if (h != 0
                    || (gravity
                            & Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)
                            != 0) {
                setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            }
            // Vertical-only gravity leaves alignment untouched.
        }
    }

    public static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new AlignTextView(c);
        refreshPrefsCache(c);
        t.setTypeface(typefaceCached(c, false, bold));
        t.setLineSpacing(0, cacheLineHeight);
        t.setText(I18n.t(c, s));
        // vc358: align to the layout start, not the paragraph
        // direction. In RTL locales, English-fallback rows used
        // to hug the left while Arabic rows hugged the right in
        // the same list. Callers that centre set gravity after.
        t.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** User content (code, file/package names, AI text): never
     *  translated, and tagged so the whole-tree I18n scan on
     *  resume leaves it alone too. */
    public static TextView rawText(Context c, String s, float sp,
                                   int color, boolean bold) {
        TextView t = new AlignTextView(c);
        refreshPrefsCache(c);
        t.setTypeface(typefaceCached(c, false, bold));
        t.setLineSpacing(0, cacheLineHeight);
        t.setText(s == null ? "" : s);
        t.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setTag(I18n.TAG_NO_I18N, Boolean.TRUE);
        return t;
    }

    /** RikkaHub-style initial avatar: neutral circle, first letter. */
    public static TextView initialAvatar(Context c, String name, float sp) {
        String n = name == null ? "" : name.trim();
        String initial = n.isEmpty() ? "?"
                : n.substring(0, 1).toUpperCase(java.util.Locale.US);
        TextView t = text(c, initial, sp, TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(bg(TRACK, 999, c));
        t.setContentDescription(n);
        return t;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    /** Wrap scroll content in a centered column capped at maxDp
     *  (tablet rows stretched edge-to-edge read as empty). Phone
     *  widths are below the cap, so this is a no-op there. */
    /** Side padding (px) centring content at maxDp on wide
     *  screens; 0 on phones. Apply to a page root so lists and
     *  tab rows stop stretching edge to edge in landscape. */
    public static int sidePad(Context c, int maxDp) {
        int w = c.getResources().getConfiguration().screenWidthDp;
        return w <= maxDp ? 0 : dp(c, (w - maxDp) / 2);
    }

    /** Responsive version of sidePad for a page root (286
     *  landscape audit): every activity handles configChanges
     *  in place, so a side padding baked in onCreate went
     *  stale on rotation -- landscape->portrait kept ~220dp
     *  of padding each side and squeezed a tablet page to a
     *  phone-width column, portrait->landscape kept 0 and
     *  stretched edge to edge. Recompute from the root's
     *  actual laid-out width (also covers split-screen
     *  drags); top/bottom padding (safeBottom) is preserved. */
    /** Content cap that grows on very wide tablets (>=1080dp):
     *  a fixed 840dp column left a third of a 1280dp landscape
     *  screen empty while two-column rows stayed cramped. */
    public static int capForWidth(Context c, int normalDp,
            int wideDp) {
        return c.getResources().getConfiguration().screenWidthDp
                >= 1080 ? wideDp : normalDp;
    }

    public static void applySidePad(View root, int maxDp) {
        applySidePad(root, () -> maxDp, 0);
    }

    public static void applySidePad(View root,
            java.util.function.IntSupplier maxDp) {
        applySidePad(root, maxDp, 0);
    }

    /** baseDp keeps a page's own edge padding on phones, where
     *  the centring pad alone would be 0. */
    // Side system insets per page root (landscape side
    // navigation bar / display cutout), fed by safeBottom();
    // applySidePad centring must add them instead of
    // overwriting them on the next layout pass.
    private static final java.util.Map<View, int[]>
            SAFE_SIDE_INSETS = new java.util.WeakHashMap<>();
    // Weak holder (307 hot-path10): the map value used to
    // be the updater Runnable itself, which captures the
    // root view (the WeakHashMap key) and usually the
    // activity via the cap supplier -- a value strongly
    // referencing its key is never expunged, so every page
    // root that ever called applySidePad leaked for the
    // process lifetime. The updater stays alive through
    // the root's own layout listener while the root lives;
    // this holder only weakly points at it.
    private static final class SidePadRefH10 {
        final java.lang.ref.WeakReference<Runnable> applyRefH10;

        SidePadRefH10(Runnable apply) {
            applyRefH10 = new java.lang.ref.WeakReference<>(apply);
        }
    }

    private static final java.util.Map<View, SidePadRefH10>
            SIDE_PAD_UPDATERS = new java.util.WeakHashMap<>();

    public static void applySidePad(View root,
            java.util.function.IntSupplier maxDp, int baseDp) {
        Context c = root.getContext();
        int base = dp(c, baseDp);
        Runnable apply = () -> {
            int avail = root.getWidth();
            int[] ins = SAFE_SIDE_INSETS.get(root);
            int il = ins == null ? 0 : ins[0];
            int ir = ins == null ? 0 : ins[1];
            int centre = avail > 0
                    ? Math.max(0, (avail - il - ir
                            - dp(c, maxDp.getAsInt())) / 2)
                    : sidePad(c, maxDp.getAsInt());
            int left = il + base + centre;
            int right = ir + base + centre;
            if (root.getPaddingLeft() != left
                    || root.getPaddingRight() != right) {
                root.setPadding(left, root.getPaddingTop(),
                        right, root.getPaddingBottom());
            }
        };
        SIDE_PAD_UPDATERS.put(root, new SidePadRefH10(apply));
        apply.run();
        root.addOnLayoutChangeListener(
                (v, l, tt, r, b, ol, ot, orr, ob) -> apply.run());
    }

    /** Like centered(), but the cap is measured against the
     *  actual pane width, not the whole screen: the settings
     *  right column is narrower than the screen, so centered()
     *  overflowed it. Content is centred and capped at maxDp;
     *  narrower panes are a no-op. (267) */
    public static android.widget.FrameLayout capped(Context c,
            View content, int maxDp) {
        return capped(c, content, () -> maxDp);
    }

    public static android.widget.FrameLayout capped(Context c,
            View content,
            java.util.function.IntSupplier maxDp) {
        android.widget.FrameLayout wrap = new android.widget.FrameLayout(c);
        android.widget.FrameLayout.LayoutParams lp =
                new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        wrap.addView(content, lp);
        wrap.addOnLayoutChangeListener((v, l, tt, r, b, ol, ot, orr, ob) -> {
            int avail = r - l;
            if (avail <= 0) return;
            int w = Math.min(avail, dp(c, maxDp.getAsInt()));
            ViewGroup.LayoutParams p = content.getLayoutParams();
            if (p != null && p.width != w) {
                p.width = w;
                content.setLayoutParams(p);
            }
        });
        return wrap;
    }

    /** Wide screens (>=720dp) get two list columns instead of
     *  one stretched row; callers pass the already-built rows. */
    public static boolean twoColumn(Context c) {
        return c.getResources().getConfiguration().screenWidthDp >= 720;
    }

    /** List columns for wide-capped pages (vc293 landscape
     *  audit): at >=1080dp the caps already widen to
     *  960-1280dp, but rows still paired into two ~470-630dp
     *  cells, so a very wide tablet scrolled as far as a
     *  720dp one with half-empty rows. Three columns there;
     *  callers whose pane is narrower than the window
     *  (sheets, settings column) keep twoColumn(). */
    public static int columnCount(Context c) {
        int wDp293 = c.getResources().getConfiguration()
                .screenWidthDp;
        return wDp293 >= 1080 ? 3 : wDp293 >= 720 ? 2 : 1;
    }

    public static void addRows(LinearLayout list,
            java.util.List<View> rows, boolean twoColumn) {
        addRows(list, rows, twoColumn ? 2 : 1);
    }

    public static void addRows(LinearLayout list,
            java.util.List<View> rows, int columns293) {
        Context c = list.getContext();
        int cols293 = Math.max(1, columns293);
        if (cols293 == 1) {
            for (View row : rows) list.addView(row);
            return;
        }
        for (int i = 0; i < rows.size(); i += cols293) {
            LinearLayout pair = row(c);
            // Cell height WRAP_CONTENT, never MATCH_PARENT
            // (310, device-verified): a weighted cell with
            // MATCH_PARENT height inside this wrap-height
            // pair measured at the 1dp gap spacer's height,
            // so every landscape pair collapsed to a 3px
            // stripe with its text clipped (Pip installed
            // 72, code library 311). Wrap height lets the
            // tallest cell set the pair height.
            for (int col293 = 0; col293 < cols293; col293++) {
                if (col293 > 0) pair.addView(spacer(c, 16, 1));
                if (i + col293 < rows.size()) {
                    pair.addView(rows.get(i + col293),
                            lp(0, ViewGroup.LayoutParams
                                    .WRAP_CONTENT, 1));
                } else {
                    pair.addView(spacer(c, 1, 1),
                            lp(0, ViewGroup.LayoutParams
                                    .WRAP_CONTENT, 1));
                }
            }
            list.addView(pair);
        }
    }

    /** Pick/tool rows that re-pair on rotation (297 landscape
     *  audit): dialog/sheet width already re-derived, but the
     *  rows inside (commit picker, GUI choices, symbol actions,
     *  MCP tools) kept the column count baked at open -- paired
     *  cells squeezed into a portrait pane, or one stretched
     *  column scrolling in landscape with the right half empty.
     *  Short lists stay one column below minForMulti297 so they
     *  never read as a broken grid. */
    public static void addRowsResponsive(LinearLayout list297,
            java.util.List<View> rows297, int minForMulti297,
            boolean dividers297) {
        Context ctx297 = list297.getContext();
        final int[] colsState297 = {-1};
        Runnable layoutRows297 = () -> {
            // Landscape19: columns follow the list's own pane
            // width, not the window's -- a sheet/dialog inside
            // a narrow split pane paired/tripled cells for the
            // full window and squeezed each under ~200dp.
            // 560/800dp keep the established sheet tiers
            // (720dp sheet -> ~680dp content pairs, 880dp
            // dialog -> ~840dp content triples).
            int paneW297 = list297.getWidth();
            int cols297 = rows297.size() >= minForMulti297
                    ? (paneW297 > 0
                            ? (paneW297 >= dp(ctx297, 800) ? 3
                                    : paneW297 >= dp(ctx297, 560)
                                            ? 2 : 1)
                            : columnCount(ctx297)) : 1;
            colsState297[0] = cols297;
            for (View detach297 : rows297) {
                if (detach297.getParent() instanceof ViewGroup) {
                    ((ViewGroup) detach297.getParent())
                            .removeView(detach297);
                }
            }
            list297.removeAllViews();
            if (cols297 > 1) {
                addRows(list297, rows297, cols297);
                return;
            }
            for (int idx297 = 0; idx297 < rows297.size();
                    idx297++) {
                if (dividers297 && idx297 > 0) {
                    list297.addView(divider(ctx297));
                }
                View single297 = rows297.get(idx297);
                // addRows gave paired rows a 0-width weight lp;
                // restore full width or the row collapses here.
                single297.setLayoutParams(lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                list297.addView(single297);
            }
        };
        layoutRows297.run();
        list297.addOnLayoutChangeListener(
                (respV297, respL297, respT297, respR297,
                        respB297, respOl297, respOt297,
                        respOr297, respOb297) -> {
                    int paneWantW297 = respR297 - respL297;
                    int wantCols297 = rows297.size()
                            >= minForMulti297
                            ? (paneWantW297 > 0
                                    ? (paneWantW297
                                                     >= dp(ctx297, 800)
                                            ? 3
                                            : paneWantW297
                                                            >= dp(ctx297,
                                                                    560)
                                                    ? 2 : 1)
                                    : columnCount(ctx297)) : 1;
                    if (wantCols297 != colsState297[0]) {
                        // Reparent after this layout pass.
                        list297.post(layoutRows297);
                    }
                });
    }

    public static android.widget.FrameLayout centered(Context c,
            View content, int maxDp) {
        return centered(c, content, () -> maxDp);
    }

    public static android.widget.FrameLayout centered(Context c,
            View content,
            java.util.function.IntSupplier maxDp) {
        // Responsive (286 landscape audit): the width used to
        // be baked from screenWidthDp at build time, but
        // configChanges is handled in place, so rotating
        // portrait->landscape kept a phone-width column and
        // landscape->portrait kept a 760dp column clipped by
        // the narrower screen. The wrap now spans its parent
        // (in a LinearLayout it used to wrap the baked width
        // and sit at the start edge, not centred) and the
        // content is re-capped against the real pane width
        // on every layout, like capped().
        android.widget.FrameLayout wrap = capped(c, content, maxDp);
        wrap.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    /**
     * Root/content containers that can never be panned by a descendant.
     * EditText focus/selection asks every ancestor to reveal the cursor
     * rectangle; with nested scroll containers that request used to
     * shift the whole content column (blank screen, selection bar
     * stranded mid-screen). Blocking the request at the content root
     * and pinning scroll/translation to zero in onLayout makes that
     * state structurally impossible, whatever operation triggered it.
     */
    public static final class GuardedFrameLayout extends FrameLayout {
        public GuardedFrameLayout(Context c) { super(c); }

        @Override
        public boolean requestChildRectangleOnScreen(View child,
                android.graphics.Rect rectangle, boolean immediate) {
            return false;
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            if (getScrollX() != 0 || getScrollY() != 0) scrollTo(0, 0);
            if (getTranslationX() != 0f) setTranslationX(0f);
            if (getTranslationY() != 0f) setTranslationY(0f);
        }
    }

    public static final class GuardedLinearLayout extends LinearLayout {
        public GuardedLinearLayout(Context c) {
            super(c);
            setOrientation(VERTICAL);
        }

        @Override
        public boolean requestChildRectangleOnScreen(View child,
                android.graphics.Rect rectangle, boolean immediate) {
            return false;
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            if (getScrollX() != 0 || getScrollY() != 0) scrollTo(0, 0);
            if (getTranslationX() != 0f) setTranslationX(0f);
            if (getTranslationY() != 0f) setTranslationY(0f);
            if (getAlpha() != 1f) setAlpha(1f);
        }
    }

    /**
     * Vertical column whose measured height can never exceed a hard cap,
     * whatever height spec the parent hands it (AT_MOST or EXACTLY) and
     * whatever a child asks for. The AI chat bottom bar relies on this:
     * relying on WRAP_CONTENT measurement alone let the input card stretch
     * over the whole screen on device (message area squeezed to zero),
     * and capping only the EditText's own maxHeight did not stop it.
     * Children are measured against the capped spec, so content that
     * fits the cap lays out normally and the weighted sibling above
     * always keeps the remaining space.
     */
    public static final class BoundedCol extends LinearLayout {
        private int maxHeightPx;

        public BoundedCol(Context c, int maxHeightPx) {
            super(c);
            setOrientation(VERTICAL);
            this.maxHeightPx = maxHeightPx;
        }

        public int maxHeightPx() {
            return maxHeightPx;
        }

        public void setMaxHeightPx(int px) {
            if (px > 0 && px != maxHeightPx) {
                maxHeightPx = px;
                requestLayout();
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int specSize = MeasureSpec.getSize(heightMeasureSpec);
            int capped = MeasureSpec.makeMeasureSpec(
                    specSize > 0 ? Math.min(specSize, maxHeightPx) : maxHeightPx,
                    MeasureSpec.AT_MOST);
            super.onMeasure(widthMeasureSpec, capped);
            if (getMeasuredHeight() > maxHeightPx) {
                setMeasuredDimension(getMeasuredWidth(), maxHeightPx);
            }
        }
    }

    public static BoundedCol boundedCol(Context c, int maxHeightDp) {
        return new BoundedCol(c, dp(c, maxHeightDp));
    }

    /** Clamp a desired height into [minPx, maxPx]; pure, unit-testable. */
    public static int clampHeightPx(int desiredPx, int minPx, int maxPx) {
        return Math.max(minPx, Math.min(maxPx, desiredPx));
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    /** Snap a spacing value to the 4dp grid (4/8/12/16...). */
    public static int grid(int vDp) {
        if (vDp <= 1) return vDp;
        return Math.max(4, Math.round(vDp / 4f) * 4);
    }

    public static View spacer(Context c, int wDp, int hDp) {
        View v = new View(c);
        // Spacing always lands on the 4dp grid; the 1dp cross-axis
        // size of a row/column spacer is not spacing and stays.
        v.setLayoutParams(lp(dp(c, grid(wDp)), dp(c, grid(hDp))));
        return v;
    }

    /** True only when the laid-out label really ellipsizes.
     *  Length heuristics lied both ways (audit P2-124): a short
     *  title on a narrow screen truncates, a long one on a
     *  tablet does not. */
    public static boolean isTruncated(TextView label) {
        android.text.Layout layout = label.getLayout();
        if (layout == null) return false;
        for (int i = 0; i < layout.getLineCount(); i++) {
            if (layout.getEllipsisCount(i) > 0) return true;
        }
        return false;
    }

    static Activity activityOf(Context c) {
        Context ctx = c;
        while (ctx instanceof android.content.ContextWrapper) {
            if (ctx instanceof Activity) return (Activity) ctx;
            ctx = ((android.content.ContextWrapper) ctx).getBaseContext();
        }
        return null;
    }

    /**
     * One full-text rule for every title block (audit P2-124):
     * the >=44dp container is clickable, with ripple, only
     * while a label inside it is actually ellipsized; tapping
     * then shows the full current text. Short titles that fit
     * are inert everywhere -- topBar and Settings used to
     * disagree (length>24 heuristic vs always-popup), and the
     * old fullTextOnTap() bound no click at all. State follows
     * layout, so rotation / font-size / text changes re-decide.
     */
    public static void bindTitleFullText(Activity a, View target,
                                         String dialogTitle,
                                         TextView... labels) {
        boolean[] lastTruncated = {false};
        String[] lastFull298 = {null};
        Runnable refresh = () -> {
            boolean truncated = false;
            StringBuilder full = new StringBuilder();
            for (TextView label : labels) {
                if (label == null) continue;
                CharSequence text = label.getText();
                if (text != null && text.length() > 0) {
                    if (full.length() > 0) full.append('\n');
                    full.append(text);
                }
                if (isTruncated(label)) truncated = true;
            }
            // Layout listener fires on every bounds change
            // of either label (298 hot-path): only touch
            // the description when the text really changed,
            // setContentDescription re-notifies a11y and
            // invalidates even for an identical string.
            String fullText298 = full.toString();
            if (!fullText298.equals(lastFull298[0])) {
                lastFull298[0] = fullText298;
                target.setContentDescription(fullText298);
            }
            if (truncated != lastTruncated[0]) {
                lastTruncated[0] = truncated;
                target.setClickable(truncated);
                target.setForeground(truncated ? ripple(a, 8) : null);
            }
        };
        target.setOnClickListener(v -> {
            StringBuilder full = new StringBuilder();
            boolean truncated = false;
            for (TextView label : labels) {
                if (label == null) continue;
                CharSequence text = label.getText();
                if (text != null && text.length() > 0) {
                    if (full.length() > 0) full.append('\n');
                    full.append(text);
                }
                if (isTruncated(label)) truncated = true;
            }
            if (truncated) {
                showInfoDialog(a, dialogTitle, full.toString());
            }
        });
        for (TextView label : labels) {
            if (label == null) continue;
            label.addOnLayoutChangeListener(
                    (v, l, tt, r, b, ol, ot, orr, ob) -> refresh.run());
        }
        target.post(refresh);
    }

    /** Long-press full text for a truncated control whose tap
     *  already does something else (audit P2-125/P2-126:
     *  list rows, buttons, chips). Only fires when the label
     *  really ellipsizes; otherwise the long-press falls
     *  through unconsumed. Callers that set their own
     *  long-click afterwards replace this, as before. */
    /** Forward a tap on a long-clickable child to the nearest
     *  clickable ancestor (310): a long-clickable label/texts
     *  block consumes ACTION_DOWN, so the row/menu item under
     *  it never received the tap -- settings rows and the
     *  language menu only responded at their edges (icon /
     *  chevron), centre taps did nothing. Callers with their
     *  own tap action set it after binding and replace this. */
    public static void forwardTapToParent(View v) {
        v.setOnClickListener(tapped -> {
            android.view.ViewParent parent = tapped.getParent();
            while (parent instanceof View) {
                View ancestor = (View) parent;
                if (ancestor.isClickable()
                        && ancestor.performClick()) {
                    return;
                }
                parent = ancestor.getParent();
            }
        });
    }

    static void bindLongPressFullText(Context c, TextView label,
                                      String dialogTitle) {
        label.setLongClickable(true);
        forwardTapToParent(label);
        label.setOnLongClickListener(v -> {
            if (!isTruncated(label)) return false;
            Activity a = activityOf(c);
            if (a == null || a.isFinishing() || a.isDestroyed()) {
                return false;
            }
            CharSequence text = label.getText();
            showInfoDialog(a, dialogTitle,
                    text == null ? "" : text.toString());
            return true;
        });
    }

    public static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(BORDER);
        v.setLayoutParams(lp(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 1))));
        return v;
    }

    /**
     * Bounded, faint ripple clipped to the view's own rounded bounds.
     * (The borderless system ripple bloomed into a huge grey blob over
     * neighbouring drawer rows.)
     */
    public static android.graphics.drawable.Drawable ripple(Context c) {
        return ripple(c, 12);
    }

    public static android.graphics.drawable.Drawable ripple(Context c, float radiusDp) {
        return ripple(c, radiusDp, dark);
    }

    // Immutable colour lists shared by every ripple (306
    // hot-path8): valueOf() allocated one per row/control
    // on every page/list rebuild for two possible colours.
    private static final android.content.res.ColorStateList
            RIPPLE_DARK_H8 = android.content.res.ColorStateList
                    .valueOf(0x40FFFFFF);
    private static final android.content.res.ColorStateList
            RIPPLE_LIGHT_H8 = android.content.res.ColorStateList
                    .valueOf(0x1F191A18);

    public static android.graphics.drawable.Drawable ripple(Context c, float radiusDp,
                                                              boolean darkSurface) {
        GradientDrawable mask = bg(0xFFFFFFFF, radiusDp, c);
        return new android.graphics.drawable.RippleDrawable(
                darkSurface ? RIPPLE_DARK_H8 : RIPPLE_LIGHT_H8,
                null, mask);
    }

    /** Foreground ripple for views that already carry a solid background. */
    public static void addRipple(View v, float radiusDp) {
        v.setForeground(ripple(v.getContext(), radiusDp));
        // Clip ripple (and content) to the control's own rounded
        // shape: mask alone still bloomed past chip/tag corners.
        v.setOutlineProvider(outlineProvider(
                dp(v.getContext(), radiusDp)));
        v.setClipToOutline(true);
    }

    /** Subtle press shrink; harmless when system animations are off. */
    // One listener object per pressable view (306 hot-path8):
    // the capturing lambda plus its boolean[1] holder were
    // two allocations for every row/control on every rebuild.
    private static final class PressableListenerH8
            implements View.OnTouchListener {
        private boolean shrunk;

        @Override
        public boolean onTouch(View view, MotionEvent ev) {
            if (!view.isEnabled()
                    && ev.getActionMasked() != MotionEvent.ACTION_UP
                    && ev.getActionMasked() != MotionEvent.ACTION_CANCEL) return false;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    shrunk = true;
                    view.animate().cancel();
                    view.animate().scaleX(0.98f).scaleY(0.98f).setDuration(90)
                            .setInterpolator(easeOut()).start();
                    break;
                case MotionEvent.ACTION_MOVE:
                    // Once only (290 hot-path): every MOVE
                    // outside the bounds used to cancel and
                    // restart the restore animator, so dragging
                    // off a button churned animators per event
                    // and the scale never settled.
                    if (shrunk && (ev.getX() < 0 || ev.getY() < 0
                            || ev.getX() > view.getWidth()
                            || ev.getY() > view.getHeight())) {
                        shrunk = false;
                        view.animate().cancel();
                        view.animate().scaleX(1f).scaleY(1f).setDuration(160)
                                .setInterpolator(easeOut()).start();
                    }
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (shrunk) {
                        shrunk = false;
                        view.animate().cancel();
                        view.animate().scaleX(1f).scaleY(1f).setDuration(160)
                                .setInterpolator(easeOut()).start();
                    }
                    break;
                default:
                    break;
            }
            return false;
        }
    }

    public static void pressable(View v) {
        v.setOnTouchListener(new PressableListenerH8());
    }

    /** Smooth tab/page handoff: short fade+rise, ends fully visible. */
    public static void smoothShow(View v) {
        v.setVisibility(View.VISIBLE);
        v.animate().cancel();
        v.setAlpha(0f); v.setTranslationY(dp(v.getContext(), 4));
        v.animate().alpha(1f).translationY(0f).setDuration(180)
                .setInterpolator(easeOut())
                .withEndAction(() -> { v.setAlpha(1f); v.setTranslationY(0f); }).start();
    }
    /** Fade + rise entrance for a view (list rows, cards, bars). */
    private static Boolean lowPerfCache;
    /** 32-bit process (armeabi-v7a build on old devices, or the
     *  32-bit APK on a 64-bit phone): trim entrance animations so
     *  lists/pages stay smooth; arm64 keeps full motion. */
    public static boolean lowPerf() {
        if (lowPerfCache == null) {
            lowPerfCache = !android.os.Process.is64Bit();
        }
        return lowPerfCache;
    }

    public static void enter(View v, int delayMs) {
        enterInternal(v, delayMs, true);
    }

    private static void enterInternal(View v, int delayMs,
            boolean ownFallback) {
        if (lowPerf()) {
            v.setAlpha(1f);
            v.setTranslationY(0f);
            return;
        }
        v.setAlpha(0f);
        v.setTranslationY(dp(v.getContext(), 6));
        // +16ms (279, perf audit P2-10): entrance animations
        // used to start on the same frame as the whole-page
        // rebuild that created the rows, the most expensive
        // frame; one frame later the rebuild has landed.
        v.animate().alpha(1f).translationY(0f)
                .setStartDelay(delayMs + 16)
                .setDuration(220).setInterpolator(easeOut())
                // Never strand content invisible if the animation is
                // cancelled/detached mid-flight.
                .withEndAction(() -> { v.setAlpha(1f); v.setTranslationY(0f); })
                .start();
        if (ownFallback) {
            // Hard fallback: even if the animator never runs
            // (detached during start delay), content reappears.
            v.postDelayed(() -> {
                if (v.getAlpha() < 1f) {
                    v.setAlpha(1f); v.setTranslationY(0f);
                }
            }, delayMs + 616);
        }
    }

    public static void enterChildren(ViewGroup parent, int maxAnimated) {
        int n = Math.min(parent.getChildCount(),
                lowPerf() ? Math.min(maxAnimated, 4) : maxAnimated);
        for (int i = 0; i < n; i++) {
            enterInternal(parent.getChildAt(i), i * 22, false);
        }
        if (n > 0 && !lowPerf()) {
            // One batch fallback (294 hot-path): enter() posted
            // a delayed message + runnable per child (up to 14
            // per page/list rebuild) for a safety net that
            // almost never fires. Same guarantee -- nothing
            // stays invisible -- checked once after the last
            // child's own deadline.
            final int count = n;
            parent.postDelayed(() -> {
                int m = Math.min(count, parent.getChildCount());
                for (int i = 0; i < m; i++) {
                    View child = parent.getChildAt(i);
                    if (child.getAlpha() < 1f) {
                        child.setAlpha(1f);
                        child.setTranslationY(0f);
                    }
                }
            }, (count - 1) * 22L + 616);
        }
    }

    /** {left, right, bottom} system insets that can eat page
     *  content: the navigation bar (a side edge in landscape
     *  three-button mode) and the display cutout. */
    public static int[] safeInsetsOf(
            android.view.WindowInsets insets) {
        int l = 0, r = 0, b = 0;
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets nav = insets.getInsets(
                    android.view.WindowInsets.Type
                            .navigationBars());
            android.graphics.Insets cut = insets.getInsets(
                    android.view.WindowInsets.Type
                            .displayCutout());
            l = Math.max(nav.left, cut.left);
            r = Math.max(nav.right, cut.right);
            b = Math.max(nav.bottom, cut.bottom);
        } else {
            l = insets.getSystemWindowInsetLeft();
            r = insets.getSystemWindowInsetRight();
            b = insets.getSystemWindowInsetBottom();
        }
        return new int[]{l, r, b};
    }

    /** Keep a full-width page root clear of the gesture /
     *  navigation bar and, in landscape, of the side
     *  navigation bar and display cutout (289 landscape
     *  audit: only the bottom inset was applied, so page
     *  content slid under the side bar / cutout). Roots
     *  centred by applySidePad keep their centring: the
     *  insets feed its updater instead of fighting it. */
    public static void safeBottom(View root) {
        safeBottom(root, true);
    }

    /** Bottom inset only, for centred width-capped sheets
     *  and dialog panels: a side navigation inset would pad
     *  one side of a centred sheet and skew it. */
    public static void safeBottomOnly(View panel) {
        safeBottom(panel, false);
    }

    private static void safeBottom(View root, boolean sides) {
        final int baseLeft = root.getPaddingLeft();
        final int baseRight = root.getPaddingRight();
        final int baseBottom = root.getPaddingBottom();
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int[] ins = safeInsetsOf(insets);
            if (!sides) {
                v.setPadding(v.getPaddingLeft(),
                        v.getPaddingTop(), v.getPaddingRight(),
                        baseBottom + ins[2]);
                return insets;
            }
            SAFE_SIDE_INSETS.put(v, new int[]{ins[0], ins[1]});
            SidePadRefH10 refH10 = SIDE_PAD_UPDATERS.get(v);
            Runnable updater = refH10 == null ? null
                    : refH10.applyRefH10.get();
            if (updater != null) {
                updater.run();
                if (v.getPaddingBottom() != baseBottom + ins[2]) {
                    v.setPadding(v.getPaddingLeft(),
                            v.getPaddingTop(), v.getPaddingRight(),
                            baseBottom + ins[2]);
                }
            } else {
                v.setPadding(baseLeft + ins[0], v.getPaddingTop(),
                        baseRight + ins[1], baseBottom + ins[2]);
            }
            return insets;
        });
    }

    public static LinearLayout topBar(Activity a, String title, String subtitle, boolean back) {
        LinearLayout bar = row(a);
        bar.setBackgroundColor(BG);
        bar.setPadding(dp(a, 8), dp(a, 2), dp(a, 16), dp(a, 2));
        bar.setMinimumHeight(dp(a, 56));
        if (back) {
            ImageView iv = iconBtn(a, R.drawable.ic_back, "返回");
            iv.setOnClickListener(v -> a.onBackPressed());
            bar.addView(iv);
        } else {
            bar.addView(spacer(a, 8, 1));
        }
        LinearLayout titles = col(a);
        TextView[] subtitleView = new TextView[1];
        TextView t = text(a, title, 17, TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // Ellipsis is fine only with the full text one tap away.
        t.setContentDescription(I18n.t(a, title));
        titles.addView(t);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = text(a, subtitle, 12, MUTED, false);
            subtitleView[0] = s;
            s.setSingleLine(true);
            s.setEllipsize(android.text.TextUtils.TruncateAt.END);
            s.setContentDescription(I18n.t(a, subtitle));
            LinearLayout.LayoutParams p = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.topMargin = dp(a, 2);
            titles.addView(s, p);
        }
        // Whole title block is the >=44dp tap target, but only
        // while title/subtitle really ellipsize (P2-124, same
        // rule as Settings via bindTitleFullText).
        titles.setMinimumHeight(dp(a, 44));
        titles.setGravity(Gravity.CENTER_VERTICAL);
        bindTitleFullText(a, titles, "完整标题", t, subtitleView[0]);
        bar.addView(titles, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        // 287 landscape audit: isCompactHeight existed but nothing
        // used it -- phone landscape (~360dp tall) paid the full
        // 56dp bar on every page. Compact tier trims it to 48dp
        // (title+subtitle still fit; the subtitle carries the
        // file name / Pip source, so it is never hidden).
        // Re-evaluated on layout because configChanges is handled
        // in place; only touches the bar when the tier flips.
        bar.addOnLayoutChangeListener(
                (v, l, tt, r, b, ol, ot, orr, ob) -> {
                    int minH = dp(a, isCompactHeight(a) ? 48 : 56);
                    if (bar.getMinimumHeight() != minH)
                        bar.setMinimumHeight(minH);
                });
        return bar;
    }

    public static ImageView iconBtn(Context c, int res, String desc) {
        ImageView iv = new ImageView(c);
        iv.setImageResource(res);
        iv.setContentDescription(I18n.t(c, desc));
        int pad = dp(c, (44 - ICON) / 2f);
        iv.setPadding(pad, pad, pad, pad);
        iv.setLayoutParams(lp(dp(c, 44), dp(c, 44)));
        iv.setColorFilter(TEXT);
        iv.setBackground(ripple(c, 999));
        pressable(iv);
        return iv;
    }

    /** Switch with unmistakable on/off colours in both themes:
     *  on = deep blue opaque track + white thumb, off = grey track +
     *  pale thumb. Custom drawables: the stock track drawable is
     *  translucent, so a tint alone washed the on-state out to pale
     *  blue on white cards. */
    public static void styleSwitch(android.widget.Switch sw) {
        sw.setShowText(false);
        Context c = sw.getContext();
        int onTrack = BLUE_DARK;
        int offTrack = blend(TRACK, TEXT, dark ? 0.22f : 0.20f);
        android.graphics.drawable.StateListDrawable track =
                new android.graphics.drawable.StateListDrawable();
        track.addState(new int[]{android.R.attr.state_checked},
                switchTrack(c, onTrack));
        track.addState(new int[]{}, switchTrack(c, offTrack));
        sw.setTrackDrawable(track);
        android.graphics.drawable.StateListDrawable thumb =
                new android.graphics.drawable.StateListDrawable();
        thumb.addState(new int[]{android.R.attr.state_checked},
                switchThumb(c, Color.WHITE, onTrack));
        thumb.addState(new int[]{},
                switchThumb(c, dark ? 0xFFA8A9A2 : Color.WHITE,
                        blend(offTrack, TEXT, 0.45f)));
        sw.setThumbDrawable(thumb);
        sw.setSwitchMinWidth(dp(c, 40));
        sw.setMinimumHeight(dp(c, 44));
    }

    private static GradientDrawable switchTrack(Context c, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setStroke(Math.max(1, dp(c, 1.5f)), panelBorder());
        d.setCornerRadius(dp(c, 999));
        d.setSize(dp(c, 40), dp(c, 22));
        return d;
    }

    private static GradientDrawable switchThumb(Context c, int fill, int ring) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(fill);
        d.setStroke(Math.max(1, dp(c, 1)), ring);
        d.setSize(dp(c, 18), dp(c, 18));
        return d;
    }

    /** SeekBar thumb: white disc, blue ring, never clipped by padding
     *  the caller adds (thumb radius). */
    public static android.graphics.drawable.Drawable sliderThumb(Context c) {
        android.graphics.drawable.GradientDrawable d =
                new android.graphics.drawable.GradientDrawable();
        d.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        d.setColor(Color.WHITE);
        d.setStroke(dp(c, 2), dark ? YELLOW : BLUE_DARK);
        d.setSize(dp(c, 20), dp(c, 20));
        return d;
    }

    /** One slider look app-wide: ink/gold progress, neutral track,
     *  white thumb with accent ring — never the stock blue. */
    public static void styleSlider(android.widget.SeekBar bar) {
        Context c = bar.getContext();
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(
                BLUE_DARK));
        bar.setProgressBackgroundTintList(
                android.content.res.ColorStateList.valueOf(TRACK));
        bar.setThumb(sliderThumb(c));
        bar.setSplitTrack(false);
        bar.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
        bar.setMinimumHeight(dp(c, 44));
    }

    /** Small text action in a top bar, e.g. TAB. */
    public static TextView textBtn(Context c, String label, String desc) {
        TextView b = text(c, label, 13, TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setContentDescription(desc);
        b.setPadding(dp(c, 10), dp(c, 6), dp(c, 10), dp(c, 6));
        b.setMinimumWidth(dp(c, 56));
        b.setMinimumHeight(dp(c, 44));
        b.setBackground(null);
        LinearLayout.LayoutParams bp = lp(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.leftMargin = dp(c, 8);
        b.setLayoutParams(bp);
        addRipple(b, 8);
        b.setClickable(true);
        pressable(b);
        return b;
    }

    public static TextView button(Context c, String s, boolean primary) {
        TextView b = text(c, s, 14, primary ? (contrast(0xFF000000, BLUE) >= contrast(0xFFFFFFFF, BLUE) ? 0xFF000000 : Color.WHITE) : TEXT, true);
        b.setGravity(Gravity.CENTER);
        // vc329: single line + autosize 14->11sp, never a
        // two-line uneven button; long-press full label.
        b.setMaxLines(1);
        b.setSingleLine(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            b.setAutoSizeTextTypeUniformWithConfiguration(
                    11, 14, 1, TypedValue.COMPLEX_UNIT_SP);
        }
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setContentDescription(s);
        bindLongPressFullText(c, b, "完整按钮文字");
        b.setMinimumHeight(dp(c, 44));
        b.setPadding(dp(c, 12), dp(c, 8), dp(c, 12), dp(c, 8));
        // Primary ink (olive-gold in dark), secondary neutral track.
        int btnR = Math.min(R_CTRL, 8);
        b.setBackground(primary ? bgStrokeWidth(BLUE, panelBorder(), btnR, 1.5f, c)
                : bgStrokeWidth(Color.TRANSPARENT, BORDER, btnR, 1f, c));
        addRipple(b, btnR);
        b.setClickable(true);
        pressable(b);
        return b;
    }

    /** One soft selected style for every chip/filter/search-provider:
     *  neutral soft fill + ink bold text when active, transparent +
     *  muted text otherwise. Never an ink/black block with white text,
     *  so tapping a chip does not flash a harsh colour change. */
    public static void styleChip(Context c, TextView b, boolean active) {
        b.setTextColor(active ? TEXT : MUTED);
        b.setTypeface(typeface(c, false, active));
        b.setBackground(active ? selectionBg(c) : null);
        // Padding belongs to the creator: bumping it to 16dp here
        // made compact segmented chips truncate after first tap.
        if (b.getContentDescription() == null
                && b.getText() != null) {
            b.setContentDescription(b.getText());
        }
    }

    public static TextView chip(Context c, String s, boolean active) {
        // Low flat text chip: active = blue bold on rounded soft
        // background (36dp tall, never a big circle).
        // Small flat capsule: 12sp, tight padding, 8dp radius
        // (not a big pill); 44dp height keeps the touch floor.
        TextView b = text(c, s, 12, active ? TEXT : MUTED, active);
        b.setGravity(Gravity.CENTER);
        // Segmented rows give each chip equal weight: long English /
        // large-font labels used to ellipsize to unreadable. Allow
        // two lines (wrap-content rows stay one line), full text in
        // content description.
        b.setMaxLines(2);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setContentDescription(s);
        // Audit P2-126: in equal-weight segmented rows a long
        // label shrinks 12sp -> 10sp before it ellipsizes;
        // wrap-content chips keep 12sp. Still cut after that:
        // long-press shows the full label.
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            b.setAutoSizeTextTypeUniformWithConfiguration(
                    10, 12, 1, TypedValue.COMPLEX_UNIT_SP);
        }
        bindLongPressFullText(c, b, "完整标签");
        b.setMinimumHeight(dp(c, 44));
        b.setMinimumWidth(dp(c, 56));
        b.setPadding(dp(c, 8), dp(c, 6), dp(c, 8), dp(c, 6));
        b.setBackground(active ? selectionBg(c) : null);
        addRipple(b, R_SELECT);
        b.setClickable(true);
        pressable(b);
        return b;
    }

    public static TextView sectionTitle(Context c, String s) {
        TextView t = text(c, s, 13, MUTED, true);
        // Audit P2-126: a section heading is short and owns its
        // full row width; let it wrap instead of ellipsizing
        // at two lines with no way to read the rest.
        t.setContentDescription(I18n.t(c, s));
        LinearLayout.LayoutParams p = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(c, 24);
        p.bottomMargin = dp(c, 8);
        t.setLayoutParams(p);
        return t;
    }

    public static EditText input(Context c, String hint, String initial) {
        EditText e = new EditText(c);
        e.setHint(I18n.t(c, hint));
        if (initial != null) e.setText(initial);
        e.setSingleLine(true);
        e.setTextSize(14);
        e.setTextColor(TEXT);
        e.setHintTextColor(FAINT);
        e.setBackground(bgStrokeWidth(TRACK, panelBorder(), Math.min(R_CTRL, 10), 1.5f, c));
        e.setMinimumHeight(dp(c, 44));
        e.setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8));
        e.setHighlightColor(dark ? 0x8CC9B37E : 0x8CA18B4E);
        // Focus ring in olive-gold, animated via background swap;
        // unfocused returns to the hairline border.
        e.setOnFocusChangeListener((v, hasFocus) -> {
            e.setBackground(bgStrokeWidth(TRACK,
                    hasFocus ? (dark ? YELLOW : BLUE_DARK) : panelBorder(),
                    Math.min(R_CTRL, 10), 1.5f, c));
            if (hasFocus) {
                e.setAlpha(0.92f);
                e.animate().alpha(1f).setDuration(140)
                        .setInterpolator(easeOut()).start();
            }
        });
        if (initial != null) e.setSelection(e.getText().length());
        return e;
    }

    /**
     * One flat list row: small icon tile + title/subtitle + chevron,
     * separated from the next row by the hairline in flatBg. No card
     * box, no inter-row gap; long labels ellipsize inside the row.
     */
    public static View listRow(Context c, int iconRes, String title, String subtitle,
                               Runnable click, Runnable longClick) {
        return listRow(c, iconRes, title, subtitle, click, longClick, true);
    }

    public static View listRowNoChevron(Context c, int iconRes, String title,
                                        String subtitle, Runnable click,
                                        Runnable longClick) {
        return listRow(c, iconRes, title, subtitle, click, longClick, false);
    }

    private static View listRow(Context c, int iconRes, String title, String subtitle,
                                Runnable click, Runnable longClick, boolean chevron) {
        LinearLayout row = row(c);
        row.setBackground(flatHairline(c));
        // Flat row, square ripple clipped to the row itself:
        // a 12dp rounded ripple pretended this was a card
        // (audit P2-121).
        if (click != null || longClick != null) addRipple(row, 0);
        row.setPadding(0, dp(c, 10), 0, dp(c, 10));
        row.setMinimumHeight(dp(c, ROW_H));
        row.setClickable(click != null);
        if (iconRes != 0) {
            FrameLayout tile = new FrameLayout(c);
            // Bare icon, no tile card behind it.
            ImageView iv = new ImageView(c);
            iv.setImageResource(iconRes);
            iv.setColorFilter(TEXT);
            int pad = dp(c, 7);
            iv.setPadding(pad, pad, pad, pad);
            tile.addView(iv, new FrameLayout.LayoutParams(dp(c, 36), dp(c, 36)));
            row.addView(tile, lp(dp(c, 36), dp(c, 36)));
            row.addView(spacer(c, 10, 1));
        }
        LinearLayout texts = col(c);
        TextView t = text(c, title, 15, TEXT, true);
        t.setMaxLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setContentDescription(I18n.t(c, title));
        texts.addView(t);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = text(c, subtitle, 13, MUTED, false);
            sub.setMaxLines(2);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            sub.setContentDescription(I18n.t(c, subtitle));
            LinearLayout.LayoutParams sp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.topMargin = dp(c, 2);
            texts.addView(sub, sp);
        }
        row.addView(texts, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        // Audit P2-125: title/subtitle ellipsize at two lines
        // and the full text used to live only in content
        // descriptions. Row content description carries both
        // in full, and when the caller gave no long-click of
        // its own, long-pressing a really-truncated row shows
        // the full title + subtitle. Tap still goes to the
        // destination unchanged.
        row.setContentDescription(subtitle == null || subtitle.isEmpty()
                ? I18n.t(c, title)
                : I18n.t(c, title) + I18n.sep(c) + I18n.t(c, subtitle));
        if (longClick == null) {
            final TextView titleView = t;
            final TextView subView = texts.getChildCount() > 1
                    ? (TextView) texts.getChildAt(1) : null;
            row.setLongClickable(true);
            row.setOnLongClickListener(v -> {
                if (!isTruncated(titleView)
                        && (subView == null || !isTruncated(subView))) {
                    return false;
                }
                Activity a = activityOf(c);
                if (a == null || a.isFinishing() || a.isDestroyed()) {
                    return false;
                }
                showInfoDialog(a, title,
                        subtitle == null || subtitle.isEmpty()
                                ? title : title + "\n" + subtitle);
                return true;
            });
        }
        if (chevron && click != null) {
            ImageView chev = new ImageView(c);
            chev.setImageResource(R.drawable.ic_chevron);
            chev.setColorFilter(FAINT);
            int cp = dp(c, 5);
            chev.setPadding(cp, cp, cp, cp);
            row.addView(chev, lp(dp(c, 26), dp(c, 26)));
        }
        if (click != null) row.setOnClickListener(v -> {
            try { click.run(); }
            catch (Exception e) { notice(c, title + "打开失败，请重试"); }
        });
        if (longClick != null) row.setOnLongClickListener(v -> {
            try { longClick.run(); }
            catch (Exception e) { notice(c, title + "打开失败，请重试"); }
            return true;
        });
        row.setLayoutParams(lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        pressable(row);
        return row;
    }

    /** Flat empty state: small icon + text on the page, no box. */
    public static View emptyState(Context c, int iconRes, String title, String subtitle) {
        LinearLayout box = col(c);
        box.setPadding(dp(c, 16), dp(c, 24), dp(c, 16), dp(c, 24));
        box.setGravity(Gravity.CENTER);
        if (iconRes != 0) {
            ImageView iv = new ImageView(c);
            iv.setImageResource(iconRes);
            iv.setColorFilter(FAINT);
            box.addView(iv, lp(dp(c, 32), dp(c, 32)));
        }
        TextView t = text(c, title, 15, TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setLineSpacing(0, 1.3f);
        LinearLayout.LayoutParams tp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = dp(c, 10);
        box.addView(t, tp);
        TextView sub = text(c, subtitle, 12, MUTED, false);
        sub.setGravity(Gravity.CENTER);
        sub.setLineSpacing(0, 1.4f);
        LinearLayout.LayoutParams sp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = dp(c, 6);
        box.addView(sub, sp);
        return box;
    }

    private static final String NOTICE_TAG = "yupy_notice";

    /**
     * In-app transient notice: a small dark pill above the bottom bars,
     * auto-dismissed, tap to dismiss. Replaces the system popup prompt
     * everywhere; the old name stays as an alias for unmigrated pages.
     */
    /**
     * Clipboard write that cannot crash the caller: copying a
     * whole large file / AI export can exceed the Binder
     * transaction limit (~1MB shared) and setPrimaryClip then
     * throws TransactionTooLargeException. Cap at 400k chars
     * and report failure instead of dying or silently
     * truncating.
     */
    public static boolean copyToClipboard(Context c, String label,
                                          String text) {
        return copyToClipboard(c, label, text, false);
    }

    /** sensitive=true marks the clip IS_SENSITIVE (API 33+):
     *  the system clipboard preview hides the content and
     *  OEM clipboards may auto-expire it -- for API keys. */
    public static boolean copyToClipboard(Context c, String label,
                                          String text,
                                          boolean sensitive) {
        if (c == null || text == null) return false;
        if (text.length() > 400_000) return false;
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) c.getSystemService(
                            Context.CLIPBOARD_SERVICE);
            if (cm == null) return false;
            android.content.ClipData clip = android.content.ClipData
                    .newPlainText(label, text);
            if (sensitive
                    && android.os.Build.VERSION.SDK_INT >= 33) {
                android.os.PersistableBundle extras =
                        new android.os.PersistableBundle();
                extras.putBoolean(
                        "android.content.extra.IS_SENSITIVE", true);
                clip.getDescription().setExtras(extras);
            }
            cm.setPrimaryClip(clip);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void notice(Context c, String s) {
        Activity a = activityOf(c);
        if (a == null || a.isFinishing() || a.isDestroyed()) return;
        final Activity activity = a;
        activity.runOnUiThread(() -> {
            ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
            View old = decor.findViewWithTag(NOTICE_TAG);
            if (old != null) decor.removeView(old);
            // Long notices (errors with paths/reasons) used to be
            // ellipsized at 4 lines and gone in 2.4s with no way
            // to read the rest (audit P2-50). Long text now
            // stays proportionally longer and tapping it opens
            // the full text; short notices keep tap-to-dismiss.
            final String full = s == null ? "" : s;
            // >3 lines test by counting (303 hot-path6):
            // split copied every line of a long error notice
            // just to count them; stop at the third newline.
            boolean longNotice = full.length() > 90;
            if (!longNotice) {
                int nlH6 = 0;
                for (int iH6 = 0; iH6 < full.length(); iH6++) {
                    if (full.charAt(iH6) == '\n'
                            && ++nlH6 > 2) {
                        longNotice = true;
                        break;
                    }
                }
            }
            TextView pill = text(activity,
                    longNotice ? full + "\n（点按看全文）" : full,
                    13, menuFg(true), false);
            pill.setTag(NOTICE_TAG);
            pill.setGravity(Gravity.CENTER);
            pill.setMaxLines(4);
            pill.setEllipsize(android.text.TextUtils.TruncateAt.END);
            pill.setContentDescription(I18n.t(a, longNotice
                    ? "点按看全文：" + full : full));
            pill.setPadding(dp(activity, 16), dp(activity, 10),
                    dp(activity, 16), dp(activity, 10));
            // Landscape19: tap-to-dismiss / tap-for-full-text
            // pill measured ~36dp tall, under the 44dp floor.
            pill.setMinHeight(dp(activity, 44));
            // Tablet/landscape: a long notice stretched nearly
            // the full 1280dp width as one unreadable line.
            // 298b: the flat 560dp cap then wrapped a long
            // error to the 4-line ellipsis on a wide tablet
            // with room to spare; widen by tier like sheets.
            pill.setMaxWidth(dp(activity,
                    columnCount(activity) >= 3 ? 760
                            : twoColumn(activity) ? 640 : 560));
            // vc355: follow the live palette in dark themes
            // (was the fixed studio olive over any theme).
            pill.setBackground(bgStrokeWidth(menuBg(true),
                    menuBorder(true), R_SELECT, 1f, activity));
            clipRounded(pill, R_SELECT);
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            p.setMarginStart(dp(activity, 24));
            p.setMarginEnd(dp(activity, 24));
            // 298b: 76dp of bottom margin is a fifth of a
            // phone-landscape window; sit closer there.
            p.bottomMargin = dp(activity,
                    isCompactHeight(activity) ? 56 : 76);
            final boolean longNoticeF304 = longNotice;
            pill.setOnClickListener(v -> {
                decor.removeView(pill);
                if (longNoticeF304) showInfoDialog(activity, "提示", full);
            });
            decor.addView(pill, p);
            pill.setAlpha(0f);
            pill.setTranslationY(dp(activity, 8));
            pill.animate().alpha(1f).translationY(0f).setDuration(180)
                    .setInterpolator(easeOut())
                    .withEndAction(() -> { pill.setAlpha(1f); pill.setTranslationY(0f); })
                    .start();
            pill.postDelayed(() -> { pill.setAlpha(1f); pill.setTranslationY(0f); }, 700);
            pill.postDelayed(() -> {
                if (pill.getParent() == decor) {
                    pill.animate().alpha(0f).setDuration(200)
                            .withEndAction(() -> decor.removeView(pill)).start();
                }
            }, longNotice
                    ? Math.min(8000, 2400 + full.length() * 30)
                    : 2400);
        });
    }

    /** Alias kept for unmigrated callers; shows the in-app notice. */
    public static void toast(Context c, String s) {
        notice(c, s);
    }

    // ---------- Custom menu (replaces every system white-box popup) ----------

    public static final class MenuItem {
        public final int iconRes;
        public final String label;
        public final String sub;
        public final boolean danger;
        public final boolean enabled;
        public final Runnable action;
        public final List<MenuItem> submenu;

        public MenuItem(int iconRes, String label, Runnable action) {
            this(iconRes, label, null, false, true, action, null);
        }

        public MenuItem(int iconRes, String label, String sub, Runnable action) {
            this(iconRes, label, sub, false, true, action, null);
        }

        public MenuItem(int iconRes, String label, boolean danger, Runnable action) {
            this(iconRes, label, null, danger, true, action, null);
        }

        public static MenuItem sub(int iconRes, String label, List<MenuItem> submenu) {
            return new MenuItem(iconRes, label, null, false, true, null, submenu);
        }

        public static MenuItem disabled(int iconRes, String label, String sub) {
            return new MenuItem(iconRes, label, sub, false, false, null, null);
        }

        private MenuItem(int iconRes, String label, String sub, boolean danger,
                         boolean enabled, Runnable action, List<MenuItem> submenu) {
            this.iconRes = iconRes;
            this.label = label;
            this.sub = sub;
            this.danger = danger;
            this.enabled = enabled;
            this.action = action;
            this.submenu = submenu;
        }
    }

    /**
     * Rounded icon menu. Valid anchor: dropdown under the anchor, aligned
     * to its end (flips up near the bottom). No/invalid anchor (drawer
     * entry, long-press, anchor already gone): bottom sheet window,
     * never a centered floating card.
     * dark follows the editor theme for console long-press menus.
     */
    public static void showMenu(Activity a, View anchor, String title,
                                List<MenuItem> items, boolean dark) {
        if (a == null || a.isFinishing() || a.isDestroyed()
                || items == null || items.isEmpty()) return;
        if (anchor == null || !anchor.isAttachedToWindow()
                || anchor.getWidth() <= 0 || anchor.getHeight() <= 0) {
            showBottomMenu(a, title, items, dark);
            return;
        }
        // Local only: assigning the static Ui.dark here used to flip
        // the global theme flag (without the palette) after any dark
        // console menu, corrupting later pages' theme state.
        final boolean menuDark = dark || Ui.dark;
        int fg = menuFg(menuDark);
        int muted = menuMuted(menuDark);
        LinearLayout panel = col(a);
        panel.setBackground(bgStrokeWidth(menuBg(menuDark),
                menuBorder(menuDark), 12, 1.5f, a));
        clipRounded(panel, 12);
        panel.setPadding(dp(a, 6), dp(a, 6), dp(a, 6), dp(a, 6));
        if (title != null && !title.isEmpty()) {
            TextView t = text(a, title, 13, muted, true);
            t.setMaxLines(2);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setPadding(dp(a, 8), dp(a, 6), dp(a, 8), dp(a, 8));
            t.setContentDescription(title);
            // Landscape21: anchored-menu title ellipsized at
            // two lines with no full-text path, and its
            // one-line height was under the 44dp floor.
            t.setMinHeight(dp(a, 44));
            t.setGravity(Gravity.CENTER_VERTICAL);
            bindLongPressFullText(a, t, "完整标题");
            panel.addView(t);
        }
        ScrollView scroll = new ScrollView(a);
        menuScrollHint(scroll);
        LinearLayout list = col(a);
        scroll.addView(list);
        panel.addView(scroll, lp(ViewGroup.LayoutParams.MATCH_PARENT,
                0, 1));

        // Window bounds, not display bounds (vc291 landscape
        // audit): in split-screen the anchor sits inside a
        // pane offset from the display edge, and clamping to
        // the display let the menu spill over the other app.
        int[] winLoc = new int[2];
        a.getWindow().getDecorView().getLocationOnScreen(winLoc);
        int winLeft = winLoc[0];
        int decorW = a.getWindow().getDecorView().getWidth();
        int decorH = a.getWindow().getDecorView().getHeight();
        int winRight = winLeft + (decorW > 0 ? decorW
                : windowWidthPx(a));
        int winTop = winLoc[1];
        int winBottom = winTop + (decorH > 0 ? decorH
                : windowHeightPx(a));
        int screenW = windowWidthPx(a);
        // Fit content, capped at 220dp: a fixed 248dp panel looked
        // oversized for short console menus. Measure the widest
        // label/sub/title and size the panel to it.
        android.graphics.Paint paint = new android.graphics.Paint();
        float density = a.getResources().getDisplayMetrics().scaledDensity;
        int contentW = dp(a, anchor.getWidth() > dp(a, 200) ? 208 : 132);
        if (title != null && !title.isEmpty()) {
            paint.setTextSize(13 * density);
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            // Measure the translated title (310): text()
            // renders I18n.t(title), but the panel was
            // sized from the Chinese source, so a longer
            // English/traditional title ellipsized in a
            // panel that had room to grow.
            contentW = Math.max(contentW,
                    (int) paint.measureText(I18n.t(a, title))
                            + dp(a, 32));
        }
        for (MenuItem item : items) {
            // menuRow renders the label at 15sp; measuring at
            // 14sp + too little padding truncated 6-char labels
            // (复制全部代码 -> 复制全部代...). Panel padding 16 +
            // row padding 12 + slack.
            paint.setTextSize(15 * density);
            paint.setTypeface(typeface(a, false, false));
            int w = (int) paint.measureText(
                    I18n.t(a, menuDisplayLabel(item)));
            w += dp(a, 36);
            if (item.iconRes != 0) w += dp(a, 40);
            if (item.submenu != null) w += dp(a, 26);
            if (item.sub != null && (item.sub.contains("当前") || item.sub.contains("Current"))) w += dp(a, 28);
            contentW = Math.max(contentW, w);
        }
        // Wide screens have room for the merged key-fact
        // labels; the 320dp cap truncated them to two lines
        // on tablets for no reason (286 landscape audit).
        int menuCap = a.getResources().getConfiguration()
                .screenWidthDp >= 720 ? 400 : 320;
        int width = Math.min(Math.min(dp(a, menuCap),
                screenW - dp(a, 24)), contentW);
        // No transparent shadow margin (audit P2-37): the popup
        // bounds are the panel bounds, so tapping just outside
        // the panel really is an outside tap that dismisses.
        // shadowPad stays as a zero constant so the anchoring
        // arithmetic below keeps its shape.
        final int shadowPad = 0;
        FrameLayout menuWrap = new FrameLayout(a);
        menuWrap.addView(panel, new FrameLayout.LayoutParams(width,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        PopupWindow popup = new PopupWindow(menuWrap, width,
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setElevation(0);
        popup.setOutsideTouchable(true);

        for (int idx = 0; idx < items.size(); idx++) {
            final MenuItem item = items.get(idx);
            if (idx > 0) list.addView(menuDivider(a, menuDark));
            list.addView(menuRow(a, item, fg, muted, menuDark, () -> {
                if (item.submenu != null) {
                    popup.dismiss();
                    List<MenuItem> subItems = new java.util.ArrayList<>();
                    subItems.add(new MenuItem(R.drawable.ic_back,
                            "返回上一级", () ->
                            showMenu(a, anchor, title, items, menuDark)));
                    subItems.addAll(item.submenu);
                    showMenu(a, anchor, item.label, subItems, menuDark);
                } else if (item.enabled) {
                    popup.dismiss();
                    // A failing menu entry must surface, not crash
                    // the whole page back to the home screen.
                    try {
                        if (item.action != null) item.action.run();
                    } catch (Exception e) {
                        notice(a, item.label + "打开失败，请重试");
                    }
                }
            }));
        }
        int maxH = (int) (windowHeightPx(a) * 0.72f);
        panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int panelH = Math.min(panel.getMeasuredHeight(), maxH)
                + shadowPad * 2;

        panel.setAlpha(0f);
        panel.setScaleX(0.96f);
        panel.setScaleY(0.96f);
        panel.setPivotX(I18n.rtl(a) ? 0 : width);
        panel.setPivotY(0);
        {
            // Native dropdown anchoring: right edge aligned with the
            // trigger button, directly below it. Manual screen
            // coordinates drifted (status bar / window offsets) and
            // menus landed mid-screen.
            // Wide (row) anchors align exactly like button
            // anchors: panel end edge flush with the anchor end
            // edge (audit P2-39). The old extra 12dp inset made
            // row-triggered menus float inside the row instead
            // of贴着 the tapped row; the 8dp screen-edge clamps
            // below still apply.
            boolean rowAnchor = anchor.getWidth() > dp(a, 200);
            int xOff = I18n.rtl(a) ? -shadowPad
                    : anchor.getWidth() - width - shadowPad;
            int[] loc = new int[2];
            anchor.getLocationOnScreen(loc);
            // Anchor near the screen edge (editor more-menu):
            // panel hugs the edge with a uniform 8dp margin
            // instead of floating 20dp+ inside it.
            if (!rowAnchor && !I18n.rtl(a) && loc[0] + anchor.getWidth()
                    > winRight - dp(a, 64)) {
                xOff = winRight - dp(a, 8) - loc[0] - width - shadowPad;
            }
            if (I18n.rtl(a) && loc[0] < winLeft + dp(a, 64)) {
                xOff = winLeft + dp(a, 8) - shadowPad - loc[0];
            }
            if (loc[0] + xOff + shadowPad < winLeft + dp(a, 8)) {
                xOff = winLeft + dp(a, 8) - shadowPad - loc[0];
            }
            if (loc[0] + xOff + shadowPad + width > winRight - dp(a, 8)) {
                xOff = winRight - dp(a, 8) - loc[0] - width - shadowPad;
            }
            // Bottom anchors (assistant/model chips): flip the menu
            // upward and cap its height to the space on that side,
            // so it is never clipped by the screen bottom.
            int spaceBelow = winBottom - (loc[1] + anchor.getHeight()) - dp(a, 28);
            int spaceAbove = loc[1] - winTop - dp(a, 12);
            // Long menus open below the anchor, capped and
            // scrollable, instead of flipping up over the rows
            // above (language menu flipped over the theme section
            // with ~195dp free below). Only flip when below cannot
            // show the title plus about two rows (bottom chips),
            // and never let the panel top cover the status/top
            // bar area.
            if (panelH + dp(a, 4) > spaceBelow && spaceBelow < dp(a, 132)
                    && spaceAbove > spaceBelow) {
                // vc355: the old 104dp reserve cut the last
                // row of bottom-anchored menus (browser 更多:
                // 分享 half-clipped) even though the panel fit
                // above the anchor. Flip only happens for
                // near-bottom anchors and panelH is capped at
                // 72% of the window, so a 16dp top margin can
                // never reach the status bar.
                int h = Math.min(panelH, Math.max(dp(a, 120),
                        loc[1] - winTop - dp(a, 16)));
                popup.setHeight(h);
                panel.setLayoutParams(new FrameLayout.LayoutParams(width,
                        Math.max(dp(a, 96), h - shadowPad * 2)));
                panel.setPivotY(h);
                try {
                    popup.showAsDropDown(anchor, xOff,
                            -(anchor.getHeight() + h + dp(a, 4)));
                } catch (Exception e) {
                    showBottomMenu(a, title, items, menuDark);
                    return;
                }
            } else {
                if (panelH > spaceBelow) {
                    int h = Math.max(dp(a, 120), spaceBelow - dp(a, 4));
                    popup.setHeight(h);
                    panel.setLayoutParams(new FrameLayout.LayoutParams(width,
                            Math.max(dp(a, 96), h - shadowPad * 2)));
                } else if (panelH < panel.getMeasuredHeight()) {
                    popup.setHeight(panelH);
                    panel.setLayoutParams(new FrameLayout.LayoutParams(width,
                            Math.max(dp(a, 96), panelH - shadowPad * 2)));
                }
                try {
                    popup.showAsDropDown(anchor, xOff, dp(a, 4));
                } catch (Exception e) {
                    showBottomMenu(a, title, items, menuDark);
                    return;
                }
            }
        }
        registerOverlay(panel, "menu", popup::dismiss);
        // Rotation / split-screen drag (296 landscape audit):
        // configChanges is handled in place, so the popup kept
        // its old-orientation coordinates, width cap and height
        // cap and stranded mid-screen away from its anchor.
        // Landscape17: the tier test (orientation + columns)
        // missed same-tier split drags -- narrowing a pane
        // 600->400dp kept a menu sized/anchored for 600dp,
        // and a top-start anchor never relaid out, so its
        // listener never even fired. Watch the decor and
        // compare the window's own dp size; configuration
        // size does not move for the IME, so keyboard and
        // list relayouts still keep the menu.
        final int menuWinWL17 = a.getResources()
                .getConfiguration().screenWidthDp;
        final int menuWinHL17 = a.getResources()
                .getConfiguration().screenHeightDp;
        View menuDecorL17 = a.getWindow() == null ? anchor
                : a.getWindow().getDecorView();
        View.OnLayoutChangeListener menuTierWatch296 =
                (tierV296, tierL296, tierT296, tierR296,
                        tierB296, tierOl296, tierOt296,
                        tierOr296, tierOb296) -> {
                    android.content.res.Configuration cfgL17 =
                            a.getResources().getConfiguration();
                    if ((cfgL17.screenWidthDp != menuWinWL17
                            || cfgL17.screenHeightDp
                                    != menuWinHL17)
                            && popup.isShowing()) {
                        popup.dismiss();
                    }
                };
        menuDecorL17.addOnLayoutChangeListener(
                menuTierWatch296);
        popup.setOnDismissListener(() -> {
            menuDecorL17.removeOnLayoutChangeListener(
                    menuTierWatch296);
            unregisterOverlay(panel);
        });
        panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(170)
                .setInterpolator(easeOut())
                .withEndAction(() -> { panel.setAlpha(1f); panel.setScaleX(1f); panel.setScaleY(1f); })
                .start();
        panel.postDelayed(() -> { if (panel.getAlpha() < 1f) { panel.setAlpha(1f); panel.setScaleX(1f); panel.setScaleY(1f); } }, 700);
        enterChildren(list, 10);
    }

    /**
     * Bottom sheet menu window: full width, rounded top, drag handle,
     * slide-up, capped scrollable height. Used for the IDE tools menu
     * and every menu without a live trigger anchor; submenus open as
     * another bottom sheet.
     */
    public static void showBottomMenu(Activity a, String title,
                                      List<MenuItem> items, boolean dark) {
        if (a == null || a.isFinishing() || a.isDestroyed()
                || items == null || items.isEmpty()) return;
        final boolean menuDark = dark || Ui.dark;
        int fg = menuFg(menuDark);
        int muted = menuMuted(menuDark);
        Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = col(a);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(menuBg(menuDark));
        bg.setStroke(Math.max(1, dp(a, 1.5f)), menuBorder(menuDark));
        float r = dp(a, Math.min(R_SHEET, 16));
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        panel.setBackground(bg);
        // Top-rounded outline (rect extends past the bottom edge so
        // bottom corners stay square against the screen edge).
        panel.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view,
                                   android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(),
                        view.getHeight() + (int) r, r);
            }
        });
        panel.setClipToOutline(true);
        panel.setElevation(0); // no shadows app-wide
        panel.setPadding(dp(a, PAGE_PAD), 0, dp(a, PAGE_PAD), dp(a, 16));
        safeBottomOnly(panel);
        // Draggable handle (audit P2-43): drag down past 80dp or
        // tap to dismiss. 24+2dp keeps the old header height
        // (10 top pad + 4 bar + 12 margin).
        // Landscape15: this menu never got the compact trim
        // the AI sheet has (297) -- phone landscape paid the
        // full 24dp handle + 8dp title gap on a ~360dp-tall
        // window. Compact: 16dp handle, no gap, 6dp title
        // gap; re-derived in the layout listener below.
        boolean menuCompactL15 = isCompactHeight(a);
        LinearLayout.LayoutParams hp = lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(a, menuCompactL15 ? 16 : 24));
        hp.bottomMargin = dp(a, menuCompactL15 ? 0 : 2);
        View menuHandleL15 = sheetHandle(a, panel,
                dialog::dismiss,
                menuDark ? menuBorder(menuDark) : BORDER,
                menuCompactL15 ? 16 : 24);
        panel.addView(menuHandleL15, hp);
        final TextView[] menuTitleL15 = {null};
        if (title != null && !title.isEmpty()) {
            TextView t = text(a, title, 17, fg, true);
            menuTitleL15[0] = t;
            // Landscape21: bottom-menu title was single-line
            // ellipsized (~24dp tall) with the full text
            // nowhere; two lines + long-press full text.
            t.setMaxLines(2);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setPadding(0, 0, 0, 0);
            t.setContentDescription(title);
            t.setMinHeight(dp(a, 44));
            t.setGravity(Gravity.CENTER_VERTICAL);
            bindLongPressFullText(a, t, "完整标题");
            LinearLayout.LayoutParams tp = lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.bottomMargin = dp(a, menuCompactL15 ? 6 : 8);
            panel.addView(t, tp);
        }
        // Cap recomputed per measure (vc290 landscape audit):
        // configChanges is handled in place, so a cap baked
        // from portrait height overflowed the landscape sheet
        // (and vice versa left it needlessly short).
        ScrollView scroll = new ScrollView(a) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                // Landscape15: match the AI sheet's ratio --
                // 0.74 in phone landscape capped the menu at
                // ~266dp of a 360dp window and scrolled rows
                // the sheet beside it would have shown.
                int cap = (int) (windowHeightPx(a)
                        * (isLandscape(a) ? 0.82f : 0.74f));
                super.onMeasure(widthSpec,
                        MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST));
            }
        };
        menuScrollHint(scroll);
        LinearLayout list = col(a);
        scroll.addView(list);
        panel.addView(scroll, lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        // Wide screens pair menu rows into two columns (vc290
        // landscape audit): long tool menus in one 560dp column
        // scrolled for screens on a short landscape display
        // while the sheet sat in the middle of a 1280dp width.
        // Short menus stay one column (pairing 3 items reads
        // as a broken grid); dividers only in one-column mode.
        // vc294: very wide tablets triple long menus in a
        // 960dp sheet instead of pairing in 720dp with the
        // rest of the width empty; short menus keep the
        // vc290 thresholds so they never read as a grid.
        java.util.function.IntSupplier menuColsFor296 = () ->
                columnCount(a) >= 3 && items.size() >= 9 ? 3
                : twoColumn(a) && items.size() >= 6 ? 2 : 1;
        final int[] menuColsState296 = {menuColsFor296.getAsInt()};
        java.util.List<View> menuRows = new java.util.ArrayList<>();
        for (int idx = 0; idx < items.size(); idx++) {
            final MenuItem item = items.get(idx);
            View rowView = menuRow(a, item, fg, muted, menuDark, () -> {
                if (item.submenu != null) {
                    dialog.dismiss();
                    List<MenuItem> subItems = new java.util.ArrayList<>();
                    subItems.add(new MenuItem(R.drawable.ic_back,
                            "返回上一级", () ->
                            showBottomMenu(a, title, items, menuDark)));
                    subItems.addAll(item.submenu);
                    showBottomMenu(a, item.label, subItems, menuDark);
                } else if (item.enabled) {
                    dialog.dismiss();
                    try {
                        if (item.action != null) item.action.run();
                    } catch (Exception e) {
                        notice(a, item.label + "打开失败，请重试");
                    }
                }
            });
            menuRows.add(rowView);
        }
        // Column count re-derives on rotation / split-screen
        // (296 landscape audit): the sheet width already
        // re-derived, but rows paired for the old orientation
        // stayed paired in a narrow pane (or single-column
        // stretched across a wide one) until reopened.
        Runnable layoutMenuRows296 = () -> {
            for (View rowDetach296 : menuRows) {
                if (rowDetach296.getParent()
                        instanceof ViewGroup) {
                    ((ViewGroup) rowDetach296.getParent())
                            .removeView(rowDetach296);
                }
            }
            list.removeAllViews();
            int colsNow296 = menuColsState296[0];
            if (colsNow296 > 1) {
                addRows(list, menuRows, colsNow296);
            } else {
                for (int rowIdx296 = 0;
                        rowIdx296 < menuRows.size();
                        rowIdx296++) {
                    if (rowIdx296 > 0) {
                        list.addView(menuDivider(a, menuDark));
                    }
                    // addRows gave paired rows a 0-width
                    // weight lp; restore full width or the
                    // row collapses in one-column mode.
                    View singleRow296 = menuRows.get(rowIdx296);
                    singleRow296.setLayoutParams(lp(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
                    list.addView(singleRow296);
                }
            }
        };
        layoutMenuRows296.run();
        dialog.setContentView(panel);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            // Sheet width capped on tablet/landscape (phone
            // narrower than the cap is unchanged full width);
            // two-column menus get the wider cap, and the width
            // re-derives on layout so rotating with the sheet
            // open does not keep the old orientation's width.
            java.util.function.IntSupplier sheetWidth = () -> Math.min(
                    windowWidthPx(a),
                    dp(a, menuColsState296[0] >= 3 ? 960
                            : twoColumn(a) ? 720 : 560));
            w.setLayout(sheetWidth.getAsInt(),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            panel.addOnLayoutChangeListener(
                    (sheetV296, sheetL296, sheetT296, sheetR296,
                            sheetB296, sheetOl296, sheetOt296,
                            sheetOr296, sheetOb296) -> {
                        if (!dialog.isShowing()) return;
                        int colsWant296 =
                                menuColsFor296.getAsInt();
                        if (colsWant296 != menuColsState296[0]) {
                            menuColsState296[0] = colsWant296;
                            // Reparent after this layout pass,
                            // not inside it.
                            panel.post(layoutMenuRows296);
                        }
                        // Compact header trim re-derived
                        // (landscape15, mirror of Ai sheet).
                        boolean menuCompactNowL15 =
                                isCompactHeight(a);
                        ViewGroup.LayoutParams menuHandleLpL15 =
                                menuHandleL15.getLayoutParams();
                        if (menuHandleLpL15 instanceof
                                LinearLayout.LayoutParams) {
                            LinearLayout.LayoutParams menuHlpL15 =
                                    (LinearLayout.LayoutParams)
                                            menuHandleLpL15;
                            int menuHandleHL15 = dp(a,
                                    menuCompactNowL15 ? 16 : 24);
                            int menuHandleGapL15 = dp(a,
                                    menuCompactNowL15 ? 0 : 2);
                            if (menuHlpL15.height
                                            != menuHandleHL15
                                    || menuHlpL15.bottomMargin
                                            != menuHandleGapL15) {
                                menuHlpL15.height =
                                        menuHandleHL15;
                                menuHandleL15.setMinimumHeight(
                                        menuHandleHL15);
                                menuHlpL15.bottomMargin =
                                        menuHandleGapL15;
                                menuHandleL15.setLayoutParams(
                                        menuHlpL15);
                            }
                        }
                        if (menuTitleL15[0] != null) {
                            ViewGroup.LayoutParams menuTitleLpL15 =
                                    menuTitleL15[0]
                                            .getLayoutParams();
                            if (menuTitleLpL15 instanceof
                                    LinearLayout.LayoutParams) {
                                LinearLayout.LayoutParams
                                        menuTlpL15 =
                                        (LinearLayout.LayoutParams)
                                                menuTitleLpL15;
                                int menuTitleGapL15 = dp(a,
                                        menuCompactNowL15
                                                ? 6 : 8);
                                if (menuTlpL15.bottomMargin
                                        != menuTitleGapL15) {
                                    menuTlpL15.bottomMargin =
                                            menuTitleGapL15;
                                    menuTitleL15[0]
                                            .setLayoutParams(
                                                    menuTlpL15);
                                }
                            }
                        }
                        Window win = dialog.getWindow();
                        if (win == null) return;
                        int want = sheetWidth.getAsInt();
                        if (win.getAttributes().width != want) {
                            win.setLayout(want,
                                    ViewGroup.LayoutParams.WRAP_CONTENT);
                        }
                    });
            w.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            w.setDimAmount(0.32f);
            w.setElevation(0);
            w.setNavigationBarColor(menuBg(menuDark));
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                w.setNavigationBarDividerColor(menuBg(menuDark));
            }
        }
        try {
            dialog.show();
        } catch (Exception e) {
            return;
        }
        registerOverlay(panel, "bottom_menu", dialog::dismiss);
        dialog.setOnDismissListener(d -> unregisterOverlay(panel));
        panel.post(() -> {
            if (!dialog.isShowing() || a.isFinishing() || a.isDestroyed()) return;
            panel.setTranslationY(panel.getHeight());
            panel.animate().translationY(0f).setDuration(260)
                    .setInterpolator(easeOut())
                    .withEndAction(() -> panel.setTranslationY(0f)).start();
            panel.postDelayed(() -> panel.setTranslationY(0f), 900);
        });
        enterChildren(list, 10);
    }

    private static View menuDivider(Context c, boolean dark) {
        View v = new View(c);
        v.setBackgroundColor(dark ? 0xFF34352F : BORDER);
        LinearLayout.LayoutParams p = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, dp(c, 1)));
        p.setMarginStart(dp(c, 44));
        v.setLayoutParams(p);
        return v;
    }

    /** Label actually shown for a menu row (268, audit P1-9).
     *  Menus carry no subtitle line (Yue rule), so the sub
     *  used to be invisible except to accessibility — yet
     *  callers put decision-critical facts in it. Key facts
     *  are merged into the label instead: the reason a row
     *  is disabled, what follows a 当前 marker (shape
     *  dimensions, protocol path), danger/risk wording and
     *  selection counts. A bare 当前/当前使用 stays a check
     *  icon; ordinary explanation subs stay description-only
     *  so menus stay one compact line per item. */
    static String menuDisplayLabel(MenuItem item) {
        String label = item.label == null ? "" : item.label;
        String sub = item.sub == null ? "" : item.sub.trim();
        if (sub.isEmpty() || label.contains(sub)) return label;
        String key = null;
        if (sub.startsWith("当前 · ")) {
            key = sub.substring("当前 · ".length()).trim();
        } else if (sub.startsWith("Current · ")) {
            key = sub.substring("Current · ".length()).trim();
        } else if (!item.enabled || item.danger
                || sub.contains("已选") || sub.contains("丢弃")
                || sub.contains("不可恢复") || sub.contains("覆盖")
                || sub.contains("长按")) {
            key = sub;
        }
        if (key == null || key.isEmpty() || label.contains(key)) {
            return label;
        }
        return label + "（" + key + "）";
    }

    private static View menuRow(Context c, MenuItem item, int fg, int muted,
                                boolean dark, Runnable onClick) {
        LinearLayout row = row(c);
        row.setPadding(dp(c, 6), dp(c, 4), dp(c, 6), dp(c, 4));
        // 44dp touch floor (audit P2-48); disabled rows get no
        // ripple and no listener, so they cannot feel pressable
        // (P2-49: setOnClickListener used to re-enable clickable).
        row.setMinimumHeight(dp(c, 44));
        if (item.enabled) {
            row.setBackground(ripple(c, Math.min(R_CTRL, 10), dark));
        }
        row.setClickable(item.enabled);
        int labelColor = item.danger ? (dark ? 0xFFE08A8A : RED)
                : (!item.enabled ? muted : fg);
        if (item.iconRes != 0) {
            // Bare 20dp line icon, no coloured tile behind it.
            ImageView iv = new ImageView(c);
            iv.setImageResource(item.iconRes);
            iv.setColorFilter(labelColor);
            int pad = dp(c, 5);
            iv.setPadding(pad, pad, pad, pad);
            row.addView(iv, lp(dp(c, 30), dp(c, 30)));
            row.addView(spacer(c, 8, 1));
        }
        LinearLayout texts = col(c);
        TextView label = text(c, menuDisplayLabel(item), 15,
                labelColor, false);
        label.setMaxLines(2);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // Landscape21: the long-press-full-text target was
        // only the (often one-line) label height inside the
        // 44dp row; 36dp + row padding reaches the floor.
        label.setMinHeight(dp(c, 36));
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setContentDescription(item.label);
        texts.addView(label);
        // No subtitle line in menus (Yue): one compact row per
        // item; key sub facts ride in the label (above), the
        // full sub stays in the content description.
        if (item.sub != null && !item.sub.isEmpty()) {
            label.setContentDescription(item.label + I18n.sep(c) + item.sub);
        }
        // Landscape19: paired bottom-menu cells ellipsize the
        // label at two lines; long-press reads it in full
        // (tap still runs the item).
        bindLongPressFullText(c, label, "完整菜单项");
        row.addView(texts, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (item.sub != null && (item.sub.contains("当前")
                || item.sub.contains("Current"))) {
            ImageView check = new ImageView(c);
            check.setImageResource(R.drawable.ic_check);
            check.setColorFilter(fg);
            int cp2 = dp(c, 6);
            check.setPadding(cp2, cp2, cp2, cp2);
            row.addView(check, lp(dp(c, 28), dp(c, 28)));
        }
        if (item.submenu != null) {
            ImageView chev = new ImageView(c);
            chev.setImageResource(R.drawable.ic_chevron);
            chev.setColorFilter(muted);
            int cp = dp(c, 6);
            chev.setPadding(cp, cp, cp, cp);
            row.addView(chev, lp(dp(c, 26), dp(c, 26)));
        }
        if (!item.enabled) row.setAlpha(0.38f);
        if (item.enabled) row.setOnClickListener(v -> {
            try {
                if (onClick != null) onClick.run();
            } catch (Exception e) {
                notice(c, item.label + "打开失败，请重试");
            }
        });
        return row;
    }

    // ---------- Custom dialogs ----------

    public interface DialogButton {
        void onClick();
    }

    /** Button whose handler decides whether the dialog closes:
     *  return false to keep it open (input validation, 267). */
    public interface GatedDialogButton {
        boolean onClick();
    }

    /** Convenience: cancel + one confirm button. */
    public static Dialog showDialog(Activity a, String title, String message,
                                    String confirmLabel, boolean danger, DialogButton onConfirm) {
        return showDialog(a, title, message, null,
                new String[]{"取消", confirmLabel},
                new boolean[]{false, danger},
                new DialogButton[]{null, onConfirm});
    }

    /** Dialog width cap: plain confirmations stay 360dp;
     *  custom-content dialogs (diffs, tool lists, function
     *  window) widen on tablet/landscape. The comment below
     *  already claimed this, but both width formulas were
     *  a flat 560dp (289 landscape audit). */
    private static int dialogCapDp(Activity a, boolean custom) {
        if (!custom) return 360;
        // Very wide tablets (296 landscape audit): custom
        // dialogs (function window, diffs, tool lists) stayed
        // capped at 720dp while sheets/pages widened to
        // 960-1040dp, so multi-column dialog content paired
        // into cramped cells with a third of the screen empty.
        int wDp296 = a.getResources().getConfiguration()
                .screenWidthDp;
        return wDp296 >= 1080 ? 880 : wDp296 >= 720 ? 720 : 560;
    }

    /** Info/error dialog with a single 知道了 button (no 取消). */
    public static Dialog showInfoDialog(Activity a, String title, String message) {
        return showDialog(a, title, message, null,
                new String[]{"知道了"}, null, new DialogButton[]{null});
    }

    /** Rounded dialog; buttons laid out right-aligned, last one primary. */
    public static Dialog showDialog(Activity a, String title, String message, View custom,
                                    String[] labels, boolean[] danger, DialogButton[] actions) {
        GatedDialogButton[] gated = null;
        if (actions != null) {
            gated = new GatedDialogButton[actions.length];
            for (int i = 0; i < actions.length; i++) {
                final DialogButton act = actions[i];
                gated[i] = act == null ? null : () -> { act.onClick(); return true; };
            }
        }
        // Legacy order preserved: dismiss first, then run the
        // action (nested dialogs / recreate rely on it).
        return showDialogCore(a, title, message, custom, labels, danger,
                gated, true);
    }

    /** Same dialog, but a button handler returning false keeps
     *  the dialog open (handler runs before any dismiss). */
    public static Dialog showDialog(Activity a, String title, String message, View custom,
                                    String[] labels, boolean[] danger,
                                    GatedDialogButton[] actions) {
        return showDialogCore(a, title, message, custom, labels, danger,
                actions, false);
    }

    private static Dialog showDialogCore(Activity a, String title, String message,
                                    View custom, String[] labels, boolean[] danger,
                                    GatedDialogButton[] actions,
                                    boolean dismissBeforeAction) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return null;
        Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = col(a);
        // Flat panel dialog: min(R_SHEET,10)dp corners, no shadow
        // (audit P3-133: the old comment claimed MD3 28dp/elevation).
        panel.setBackground(panelBg(Math.min(R_SHEET, 10), a));
        // Flat dialog, no elevation shadow: the shadow kept
        // showing as a grey strip under the panel on real
        // devices (Yue screenshot, still visible in 107).
        panel.setElevation(0);
        // Landscape15: compact-height dialogs paid the full
        // 18+16dp panel padding on a ~360dp-tall window;
        // trim to 12+12 there (body budget below mirrors
        // the 10dp saved). Re-derived on layout further
        // down so rotating with the dialog open flips it.
        boolean dialogCompactL15 = isCompactHeight(a);
        panel.setPadding(dp(a, 20),
                dp(a, dialogCompactL15 ? 12 : 18), dp(a, 20),
                dp(a, dialogCompactL15 ? 12 : 16));
        if (title != null && !title.isEmpty()) {
            LinearLayout titleRow = row(a);
            boolean dangerTitle = danger != null
                    && java.util.stream.IntStream.range(0, danger.length)
                            .anyMatch(i -> danger[i]);
            // vc357: a generic info icon on every dialog
            // (edit-functions, pickers, forms) was pure noise
            // and read as a shadowed badge; only danger /
            // success titles carry an icon now.
            boolean successTitle = title.contains("成功")
                    || title.contains("完成");
            if (dangerTitle || successTitle) {
                ImageView statusIcon = new ImageView(a);
                statusIcon.setImageResource(dangerTitle
                        ? R.drawable.ic_warning : R.drawable.ic_check);
                statusIcon.setColorFilter(dangerTitle ? RED : GREEN);
                int ip = dp(a, 4);
                statusIcon.setPadding(ip, ip, ip, ip);
                titleRow.addView(statusIcon, lp(dp(a, 28), dp(a, 28)));
                titleRow.addView(spacer(a, 8, 1));
            }
            TextView t = text(a, title, 17, TEXT, true);
            t.setMaxLines(2);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setContentDescription(title);
            // Landscape21: long-press target under 44dp for
            // a one-line title.
            t.setMinHeight(dp(a, 44));
            t.setGravity(Gravity.CENTER_VERTICAL);
            bindLongPressFullText(a, t, "完整标题");
            titleRow.addView(t, lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            panel.addView(titleRow);
        }
        LinearLayout dialogBody = col(a);
        if (message != null && !message.isEmpty()) {
            TextView m = text(a, message, 14, MUTED, false);
            // vc329 (Yue screenshot): 1.45 read loose/sparse;
            // compact 1.28 like other body text.
            m.setLineSpacing(0, 1.28f);
            LinearLayout.LayoutParams mp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            mp.topMargin = dp(a, 8);
            dialogBody.addView(m, mp);
        }
        if (custom != null) {
            int customH = custom.getLayoutParams() != null
                    ? custom.getLayoutParams().height
                    : ViewGroup.LayoutParams.WRAP_CONTENT;
            LinearLayout.LayoutParams cp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    customH);
            cp.topMargin = dp(a, 16);
            dialogBody.addView(custom, cp);
        }
        if (dialogBody.getChildCount() > 0) {
            // vc341 (batch6 designer dialog): the old cap ran
            // from post()/layout callbacks AFTER first layout,
            // so on a 360x640dp window the tall form measured
            // full-height, the panel filled the screen and the
            // 取消/保存主题 buttons were squeezed off the
            // bottom with no way to reach them. Cap at measure
            // time instead: deterministic on the first frame,
            // and rotation re-measures with the new height.
            // Title + buttons + padding live outside the body,
            // hence the screenH-210dp (140 compact) budget.
            android.widget.ScrollView bodyScroll =
                    new android.widget.ScrollView(a) {
                @Override protected void onMeasure(
                        int widthSpec, int heightSpec) {
                    int screenH = windowHeightPx(a);
                    int maxBodyH = Math.max(dp(a, 96), Math.min(
                            (int) (screenH * (isCompactHeight(a)
                                    ? 0.72f : 0.58f)),
                            screenH - dp(a, isCompactHeight(a)
                                    ? 140 : 210)));
                    int mode = MeasureSpec.getMode(heightSpec);
                    int size = MeasureSpec.getSize(heightSpec);
                    if (mode == MeasureSpec.UNSPECIFIED
                            || size > maxBodyH) {
                        heightSpec = MeasureSpec.makeMeasureSpec(
                                maxBodyH, MeasureSpec.AT_MOST);
                    }
                    super.onMeasure(widthSpec, heightSpec);
                }
            };
            bodyScroll.setVerticalScrollBarEnabled(true);
            bodyScroll.setVerticalFadingEdgeEnabled(true);
            bodyScroll.setFadingEdgeLength(dp(a, 28));
            bodyScroll.addView(dialogBody);
            panel.addView(bodyScroll, lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        if (labels != null && labels.length > 0) {
            // Buttons always horizontal: up to 3 per row, equal width,
            // never a vertical stack (Yue: 尽量不要上下).
            LinearLayout grid = col(a);
            LinearLayout.LayoutParams gp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            gp.topMargin = dp(a, 16);
            // Audit P2-47: a long label used to force the whole
            // dialog vertical (longest > 10 -> 1 per row),
            // overriding the user's horizontal button layout.
            // Now the row count comes from the dialog's real
            // inner width (same width formula as the window
            // below, minus 20dp panel padding each side): as
            // many across (max 3) as keep >=76dp per button,
            // and labels wrap to two lines instead of stacking.
            // Only the user's own vertical setting, or a screen
            // too narrow for two 76dp buttons, goes vertical.
            // Per-row count re-derives on rotation / split
            // drag (296 landscape audit): the dialog width
            // already re-derived, but buttons kept the old
            // orientation's row count -- stacked in landscape
            // with room to spare, or squeezed under the 76dp
            // floor in portrait.
            java.util.function.IntSupplier perRowFor296 = () -> {
                int dialogW296 = Math.min(dp(a,
                                dialogCapDp(a, custom != null)),
                        windowWidthPx(a) - dp(a, 16));
                int innerW296 = Math.max(dp(a, 120),
                        dialogW296 - dp(a, 40));
                int per296 = 1;
                if (!"vertical".equals(BUTTON_LAYOUT)) {
                    for (int k296 = Math.min(3, labels.length);
                            k296 >= 1; k296--) {
                        if ((innerW296 - (k296 - 1) * dp(a, 12))
                                / k296 >= dp(a, 76)) {
                            per296 = k296;
                            break;
                        }
                    }
                }
                return per296;
            };
            final int[] perRowState296 = {perRowFor296.getAsInt()};
            // Wide custom dialogs (297 landscape audit): two
            // buttons each stretched to ~420dp inside the
            // 880dp cap. Cap each at 180dp and let the row's
            // END gravity keep them at the trailing edge;
            // phone-width dialogs keep equal-weight buttons.
            java.util.function.IntSupplier btnTierFor297 = () -> {
                int tierW297 = Math.min(dp(a,
                                dialogCapDp(a, custom != null)),
                        windowWidthPx(a) - dp(a, 16));
                // The user's vertical button layout keeps
                // full-width rows; only horizontal caps.
                return !"vertical".equals(BUTTON_LAYOUT)
                        && tierW297 - dp(a, 40) > dp(a, 560)
                        ? 1 : 0;
            };
            final int[] btnTierState297 = {
                    btnTierFor297.getAsInt()};
            Runnable[] buildButtons296 = new Runnable[1];
            buildButtons296[0] = () -> {
            grid.removeAllViews();
            int perRow = perRowState296[0];
            int btnInnerW297 = Math.min(dp(a,
                            dialogCapDp(a, custom != null)),
                    windowWidthPx(a) - dp(a, 16)) - dp(a, 40);
            int btnCapW297 = btnTierState297[0] > 0
                    && labels.length > 1
                    ? Math.min(dp(a, 180),
                            Math.max(dp(a, 76),
                                    (btnInnerW297 - (perRow - 1)
                                            * dp(a, 12)) / perRow))
                    : 0;
            for (int r = 0; r < labels.length; r += perRow) {
                LinearLayout row = row(a);
                row.setGravity(Gravity.END);
                if (r > 0) {
                    LinearLayout.LayoutParams rp2 = lp(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
                    rp2.topMargin = dp(a, 8);
                    grid.addView(row, rp2);
                } else {
                    grid.addView(row);
                }
                int end = Math.min(labels.length, r + perRow);
                for (int i = r; i < end; i++) {
                    final int index = i;
                    boolean isDanger = danger != null && i < danger.length
                            && danger[i];
                    // vc357: a lone 关闭/取消/知道了 is a dismiss,
                    // not the primary action -- it used to render
                    // as a filled blue slab (edit-functions dialog).
                    boolean loneDismiss = labels.length == 1
                            && (labels[i].equals("关闭")
                                    || labels[i].equals("取消")
                                    || labels[i].equals("知道了")
                                    || labels[i].equals("好"));
                    boolean primary = i == labels.length - 1
                            && !loneDismiss;
                    TextView b = text(a, labels[i], 14,
                            isDanger ? (primary ? Color.WHITE : RED)
                                    : (primary ? Color.WHITE : BLUE_DARK),
                            true);
                    b.setGravity(Gravity.CENTER);
                    // vc329 (Yue screenshot): buttons never wrap
                    // to two lines (uneven heights); single line,
                    // autosize 14->11sp to fit, fixed 44dp height
                    // below so the row is level. Full label in
                    // content description + long-press.
                    b.setMaxLines(1);
                    b.setSingleLine(true);
                    if (android.os.Build.VERSION.SDK_INT >= 26) {
                        b.setAutoSizeTextTypeUniformWithConfiguration(
                                11, 14, 1,
                                TypedValue.COMPLEX_UNIT_SP);
                    }
                    b.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    b.setContentDescription(labels[i]);
                    // Still cut at two lines: long-press reads
                    // the full label (audit P2-126).
                    bindLongPressFullText(a, b, "完整按钮文字");
                    b.setMinimumHeight(dp(a, 44));
                    int bPad = dp(a, isNarrow(a) ? 2 : 4);
                    b.setPadding(bPad, dp(a, 8), bPad, dp(a, 8));
                    // Primary filled, others flat text: clear
                    // hierarchy without card-like button stacks.
                    if (primary && isDanger) {
                        // MD tonal danger: soft red fill + red text,
                        // clear but not a bright red block.
                        b.setBackground(bg(RED_SOFT, 8, a));
                        b.setTextColor(RED);
                        addRipple(b, 8);
                    } else if (primary) {
                        b.setBackground(bg(BLUE, 8, a));
                        b.setTextColor(contrastText(BLUE));
                        addRipple(b, 8);
                    } else if (loneDismiss) {
                        b.setBackground(bgStrokeWidth(TRACK,
                                panelBorder(), 8, 1f, a));
                        b.setTextColor(TEXT);
                        addRipple(b, 8);
                    } else {
                        b.setBackground(null);
                        b.setTextColor(isDanger ? RED : MUTED);
                        addRipple(b, 8);
                    }
                    b.setClickable(true);
                    pressable(b);
                    b.setOnClickListener(v -> {
                        if (dismissBeforeAction) {
                            dialog.dismiss();
                            if (actions != null && index < actions.length
                                    && actions[index] != null) {
                                actions[index].onClick();
                            }
                        } else if (actions == null || index >= actions.length
                                || actions[index] == null
                                || actions[index].onClick()) {
                            dialog.dismiss();
                        }
                        // Gated handler returned false: dialog and
                        // its input stay exactly as typed (267).
                    });
                    if (i > r) row.addView(spacer(a, 12, 1));
                    b.setMinWidth(dp(a, loneDismiss ? 96 : 64));
                    // Equal-width buttons in multi-button dialogs
                    // (the width math above assumes it); a lone
                    // button keeps its wrap-content size.
                    if (btnCapW297 > 0) {
                        row.addView(b, lp(btnCapW297, dp(a, 44)));
                    } else if (labels.length > 1) {
                        row.addView(b, lp(0, dp(a, 44), 1));
                    } else {
                        row.addView(b, lp(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                dp(a, 44)));
                    }
                }
            }
            };
            buildButtons296[0].run();
            panel.addOnLayoutChangeListener(
                    (btnV296, btnL296, btnT296, btnR296, btnB296,
                            btnOl296, btnOt296, btnOr296,
                            btnOb296) -> {
                        int perWant296 = perRowFor296.getAsInt();
                        int btnTierWant297 =
                                btnTierFor297.getAsInt();
                        if (perWant296 != perRowState296[0]
                                || btnTierWant297
                                        != btnTierState297[0]) {
                            perRowState296[0] = perWant296;
                            btnTierState297[0] = btnTierWant297;
                            panel.post(buildButtons296[0]);
                        }
                    });
            panel.addView(grid, gp);
        }
        // No transparent shadow margin (audit P2-37): the window
        // is exactly the panel, so the ring around it is a real
        // outside tap. Panel width caps at 360dp plain /
        // 560-720dp custom; on narrow screens it gains the old
        // 36dp of dead margin as usable width, 8dp from each edge.
        dialog.setContentView(panel);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            // Custom-content dialogs (function window, diffs,
            // tool lists) get a wider cap on tablet/landscape;
            // plain confirmations stay 360dp.
            java.util.function.IntSupplier dialogWidth = () -> Math.min(
                    dp(a, dialogCapDp(a, custom != null)),
                    windowWidthPx(a) - dp(a, 16));
            w.setLayout(dialogWidth.getAsInt(),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            // Rotating with the dialog open kept the old
            // orientation's width (custom dialogs stayed 560dp
            // on a landscape tablet, or overflowed portrait).
            panel.addOnLayoutChangeListener(
                    (dlgV15, dlgL15, dlgT15, dlgR15, dlgB15,
                            dlgOl15, dlgOt15, dlgOr15,
                            dlgOb15) -> {
                        if (!dialog.isShowing()) return;
                        boolean dlgCompact15 =
                                isCompactHeight(a);
                        int dlgPadTop15 = dp(a,
                                dlgCompact15 ? 12 : 18);
                        int dlgPadBottom15 = dp(a,
                                dlgCompact15 ? 12 : 16);
                        if (panel.getPaddingTop() != dlgPadTop15
                                || panel.getPaddingBottom()
                                        != dlgPadBottom15) {
                            panel.setPadding(
                                    panel.getPaddingLeft(),
                                    dlgPadTop15,
                                    panel.getPaddingRight(),
                                    dlgPadBottom15);
                        }
                        Window win = dialog.getWindow();
                        if (win == null) return;
                        int want = dialogWidth.getAsInt();
                        if (win.getAttributes().width != want) {
                            win.setLayout(want,
                                    ViewGroup.LayoutParams.WRAP_CONTENT);
                        }
                    });
            w.setDimAmount(0.32f);
            w.setElevation(0);
        }
        try {
            dialog.show();
        } catch (Exception e) {
            return null;
        }
        registerOverlay(panel, "dialog", dialog::dismiss);
        dialogPanels.put(dialog, panel);
        dialog.setOnDismissListener(d -> {
            dialogPanels.remove(dialog);
            unregisterOverlay(panel);
        });
        panel.setAlpha(0f);
        panel.setScaleX(0.95f);
        panel.setScaleY(0.95f);
        panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(190)
                .setInterpolator(easeOut())
                .withEndAction(() -> { panel.setAlpha(1f); panel.setScaleX(1f); panel.setScaleY(1f); })
                .start();
        panel.postDelayed(() -> { if (panel.getAlpha() < 1f) { panel.setAlpha(1f); panel.setScaleX(1f); panel.setScaleY(1f); } }, 700);
        return dialog;
    }

    public interface InputCallback {
        void onInput(String value);
    }

    /** Pre-confirm check for showInputDialog: return an error
     *  message to keep the dialog open with the typed text
     *  intact (shown under the input), or null to accept.
     *  Must be side-effect free; the callback re-checks. */
    public interface InputValidator {
        String validate(String value);
    }

    public static void showInputDialog(Activity a, String title, String hint,
                                       String initial, String confirmLabel,
                                       InputCallback callback) {
        showInputDialog(a, title, hint, initial, confirmLabel, false,
                null, callback);
    }

    public static void showInputDialog(Activity a, String title, String hint,
                                       String initial, String confirmLabel,
                                       boolean multiline, InputCallback callback) {
        showInputDialog(a, title, hint, initial, confirmLabel, multiline,
                null, callback);
    }

    public static void showInputDialog(Activity a, String title, String hint,
                                       String initial, String confirmLabel,
                                       InputValidator validator,
                                       InputCallback callback) {
        showInputDialog(a, title, hint, initial, confirmLabel, false,
                validator, callback);
    }

    public static void showInputDialog(Activity a, String title, String hint,
                                       String initial, String confirmLabel,
                                       boolean multiline,
                                       InputValidator validator,
                                       InputCallback callback) {
        EditText input = input(a, hint, initial);
        if (multiline) {
            input.setSingleLine(false);
            // Phone landscape (296): 6-12 lines plus the IME
            // pushed the dialog buttons into nested scroll;
            // the field scrolls internally either way.
            // Re-derived on layout (297): rotating with the
            // dialog open kept the old orientation's lines.
            Runnable inputLines297 = () -> {
                boolean compactLines297 = isCompactHeight(a);
                int minLines297 = compactLines297 ? 3 : 6;
                int maxLines297 = compactLines297 ? 6 : 12;
                if (input.getMinLines() != minLines297) {
                    input.setMinLines(minLines297);
                }
                if (input.getMaxLines() != maxLines297) {
                    input.setMaxLines(maxLines297);
                }
            };
            inputLines297.run();
            input.addOnLayoutChangeListener(
                    (lineV297, lineL297, lineT297, lineR297,
                            lineB297, lineOl297, lineOt297,
                            lineOr297, lineOb297) ->
                            inputLines297.run());
            input.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
            input.setTypeface(Typeface.MONOSPACE);
            input.setTextSize(14);
        }
        // Error line under the input: validation failure used to
        // dismiss first and toast behind the dialog, losing the
        // typed text (audit265 P0-1). Now the dialog stays open,
        // text untouched, error visible where the user is looking.
        LinearLayout wrap = col(a);
        wrap.addView(input, lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView error = text(a, "", 12, RED, false);
        error.setVisibility(View.GONE);
        LinearLayout.LayoutParams ep = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ep.topMargin = dp(a, 6);
        wrap.addView(error, ep);
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int s2, int n2, int a2) {}
            @Override public void onTextChanged(CharSequence c, int s2, int n2, int a2) {}
            @Override public void afterTextChanged(android.text.Editable e) {
                if (error.getVisibility() == View.VISIBLE) {
                    error.setVisibility(View.GONE);
                }
            }
        });
        Dialog dialog = showDialog(a, title, null, wrap,
                new String[]{"取消", confirmLabel}, null,
                new GatedDialogButton[]{null, () -> {
                    String value = input.getText().toString();
                    if (validator != null) {
                        String problem;
                        try {
                            problem = validator.validate(value);
                        } catch (Exception e) {
                            problem = "输入不合要求，请检查后重试";
                        }
                        if (problem != null && !problem.isEmpty()) {
                            error.setText(I18n.t(a, problem));
                            error.setContentDescription(problem);
                            error.setVisibility(View.VISIBLE);
                            input.requestFocus();
                            return false;
                        }
                    }
                    callback.onInput(value);
                    return true;
                }});
        if (dialog == null) return;
        input.requestFocus();
        input.postDelayed(() -> {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            a.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(input,
                    android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        }, 220);
        chainOnDismiss(dialog, () -> {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            a.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        });
    }

    /** Editor/console theme palettes. */
    public static final class EditorTheme {
        public final boolean dark;
        public final int bg, fg, gutterBg, gutterFg, keyword, string, comment, number,
                builtin, decorator, barBg, barFg, selLine, inputFg, chipBg;

        EditorTheme(boolean requestedDark) {
            // Effective darkness follows the actual palette, not the
            // requested flag: a dark custom theme under a light shell
            // (or vice versa) must not pair a dark editor with light
            // hardcoded bars/gutter (the "inverted editor" audit hit).
            int shellBg = requestedDark ? BG : CARD;
            boolean shellMatches = (luminance(shellBg) < 0.18) == requestedDark;
            int baseBg = shellMatches ? shellBg
                    : (requestedDark ? 0xFF171815 : 0xFFFFFFFF);
            boolean darkBg = luminance(baseBg) < 0.18;
            this.dark = darkBg;
            bg = baseBg;
            fg = ensureContrast(TEXT, bg, 4.5);
            gutterBg = shellMatches ? (requestedDark ? CARD : BG) : blend(baseBg, requestedDark ? 0xFFFFFFFF : 0xFF000000, 0.06f);
            gutterFg = ensureContrast(MUTED, gutterBg, 3.0);
            // Distinct hues per token class (Yue: 代码颜色太分不清):
            // keyword violet, string green, number orange,
            // builtin blue, decorator pink, comment neutral grey.
            keyword = ensureContrast(customKeyword != 0 ? customKeyword
                    : (darkBg ? 0xFFC4B5FD : 0xFF6D28D9), bg, 4.5);
            string = ensureContrast(customString != 0 ? customString
                    : (darkBg ? 0xFF86EFAC : 0xFF15803D), bg, 4.5);
            comment = ensureContrast(darkBg ? 0xFF9CA3AF : 0xFF6B7280, bg, 3.5);
            number = ensureContrast(customNumber != 0 ? customNumber
                    : (darkBg ? 0xFFFDBA74 : 0xFFC2410C), bg, 4.5);
            builtin = ensureContrast(darkBg ? 0xFF7DD3FC : 0xFF0369A1, bg, 4.5);
            decorator = ensureContrast(darkBg ? 0xFFF9A8D4 : 0xFFBE185D, bg, 4.5);
            barBg = blend(bg, fg, darkBg ? 0.08f : 0.04f);
            barFg = ensureContrast(fg, barBg, 4.5);
            selLine = blend(bg, fg, darkBg ? 0.10f : 0.06f);
            inputFg = ensureContrast(YELLOW, bg, 3.0);
            chipBg = blend(bg, fg, darkBg ? 0.12f : 0.05f);
        }

        // Cached pair (289 hot-path): of() runs on every
        // highlight pass (edit pause + scroll settle) and the
        // constructor ran 11 ensureContrast/luminance chains
        // (Math.pow per channel) for colours that only change
        // with the palette. Keyed on every palette field the
        // constructor reads, so a theme/custom-colour change
        // rebuilds on the next call; fields are final and the
        // instance is never mutated by callers.
        private static EditorTheme cachedDarkTheme;
        private static EditorTheme cachedLightTheme;
        private static long cachedDarkKey;
        private static long cachedLightKey;

        private static long paletteKey() {
            long k = BG;
            k = k * 31 + CARD;
            k = k * 31 + TEXT;
            k = k * 31 + MUTED;
            k = k * 31 + YELLOW;
            k = k * 31 + customKeyword;
            k = k * 31 + customString;
            k = k * 31 + customNumber;
            return k;
        }

        public static EditorTheme of(boolean dark) {
            long key = paletteKey();
            if (dark) {
                if (cachedDarkTheme == null || cachedDarkKey != key) {
                    cachedDarkTheme = new EditorTheme(true);
                    cachedDarkKey = key;
                }
                return cachedDarkTheme;
            }
            if (cachedLightTheme == null || cachedLightKey != key) {
                cachedLightTheme = new EditorTheme(false);
                cachedLightKey = key;
            }
            return cachedLightTheme;
        }
    }
}
