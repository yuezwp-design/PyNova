package com.yuez.yupy;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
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
    public static final int MENU_DARK_BG = 0xFF1F201D;
    public static final int MENU_DARK_FG = 0xFFF2F1EC;
    public static final int MENU_DARK_MUTED = 0xFFA8A9A2;
    // Minimal Studio tokens: one radius/spacing/type scale app-wide.
    public static final int PAGE_PAD = 20, R_CARD = 14, R_INFO = 16,
            R_SHEET = 24, R_CTRL = 12, ROW_H = 64, ICON = 22;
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


    private static void setPalette(boolean d) {
        dark = d;
        if (d) {
            // Minimal Studio dark: charcoal, lifted neutral surfaces,
            // soft olive-gold only as a small accent.
            BG = 0xFF171815; CARD = 0xFF1F201D; BORDER = 0xFF2C2D29; TRACK = 0xFF262723;
            TEXT = 0xFFF2F1EC; MUTED = 0xFFA8A9A2; FAINT = 0xFF777872;
            BLUE = 0xFFA18B4E; BLUE_DARK = 0xFFC9B37E; BLUE_SOFT = 0xFF262723;
            YELLOW = 0xFFC9B37E; RED = 0xFFE08A8A; RED_SOFT = 0xFF332222;
            GREEN = 0xFF5FBF8F;
        } else {
            // Minimal Studio light: warm white, ink, graphite,
            // olive-gold accent; soft fills stay neutral, not cream.
            BG = 0xFFF7F7F5; CARD = 0xFFFFFFFF; BORDER = 0xFFE9E9E5; TRACK = 0xFFEFEFEC;
            TEXT = 0xFF191A18; MUTED = 0xFF777872; FAINT = 0xFFA5A69F;
            BLUE = 0xFF191A18; BLUE_DARK = 0xFFA18B4E; BLUE_SOFT = 0xFFEFEFEC;
            YELLOW = 0xFFA18B4E; RED = 0xFFC0453E; RED_SOFT = 0xFFF6E9E8;
            GREEN = 0xFF39966B;
        }
    }

    /**
     * Apply whole-app theme before a page builds its views. Dark mode turns
     * every shell surface dark, including status/navigation bars.
     */
    public static void applyTheme(Activity a) {
        Prefs prefs = new Prefs(a);
        setPalette(prefs.shellDark());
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
            int flags = w.getDecorView().getSystemUiVisibility();
            if (dark) {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            } else {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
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
        return applied == null || !applied.equals(new Prefs(a).themeSignature());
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

    public static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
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
        d.setStroke(Math.max(1, dp(c, 1)), stroke);
        return d;
    }

    /**
     * Flat list surface (v1.9): plain fill, no rounded box, no outline,
     * only a hairline along the bottom edge so consecutive rows read as
     * one flat list. Rows sit inside the page's 16dp side padding, so
     * the hairline aligns with the row content.
     */
    public static Drawable flatBg(Context c) {
        // Transparent fill + bottom hairline: correct on BG and CARD.
        GradientDrawable fill = bg(Color.TRANSPARENT, 0, c);
        GradientDrawable line = bg(BORDER, 0, c);
        android.graphics.drawable.LayerDrawable layers =
                new android.graphics.drawable.LayerDrawable(
                        new Drawable[]{fill, line});
        layers.setLayerInset(1, 0, 0, 0, 0);
        layers.setLayerHeight(1, Math.max(1, dp(c, 1)));
        layers.setLayerGravity(1, Gravity.BOTTOM);
        return layers;
    }

    /** Flat row surface: no card fill at all, just a hairline.
     *  The tint argument is kept for call-site compatibility;
     *  blocks/rows read as plain text separated by lines. */
    public static Drawable flatTint(Context c, int color) {
        // Soft semantic fill (error/quote/code) with rounded
        // corners but no border: colour means something again,
        // without turning the block back into an outlined card.
        if (color == BG || color == CARD) return flatBg(c);
        return bg(color, R_CARD, c);
    }

    /** Active tab/chip: rounded soft-blue selected background,
     *  low and harmonious, never a sharp square or big circle. */
    public static final float R_SELECT = 6;
    /** Selected tab/chip/Pip label: rectangular, slight 6dp radius,
     *  vertically inset so a 44dp touch target never reads as a
     *  circle/pill. Never 999/half-height here. */
    public static Drawable selectionBg(Context c) {
        return new android.graphics.drawable.InsetDrawable(
                bg(BLUE_SOFT, R_SELECT, c), 0, dp(c, 4), 0, dp(c, 4));
    }
    public static Drawable selectionBg(Context c, int color) {
        return new android.graphics.drawable.InsetDrawable(
                bg(color, R_SELECT, c), 0, dp(c, 4), 0, dp(c, 4));
    }
    public static Drawable tabUnderline(Context c) {
        return selectionBg(c);
    }

    /** Compatibility alias for pages not yet migrated to flat rows. */
    public static Drawable cardBg(Context c) {
        // Grouped block card: soft surface + hairline + one radius
        // token, no shadow. List rows keep flatBg hairlines; only
        // genuinely grouped content (search/entries/code) is a card.
        return bgStroke(CARD, BORDER, R_CARD, c);
    }

    public static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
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
        private final int maxHeightPx;

        public BoundedCol(Context c, int maxHeightPx) {
            super(c);
            setOrientation(VERTICAL);
            this.maxHeightPx = maxHeightPx;
        }

        public int maxHeightPx() {
            return maxHeightPx;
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

    /**
     * Record an ellipsized label's full text in its content
     * description. The label itself stays non-clickable (its height
     * alone is under the 44dp touch floor); the >=44dp container
     * around it is the tap target that shows the full text, and
     * ui_audit recognises ellipsis + full-text description +
     * clickable container as intentional, not truncation.
     */
    public static void fullTextOnTap(Activity a, TextView label,
                                     String dialogTitle) {
        if (label.getContentDescription() == null) {
            label.setContentDescription(label.getText());
        }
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
        int color = dark ? 0x33FFFFFF : 0x14191A18;
        GradientDrawable mask = bg(0xFFFFFFFF, radiusDp, c);
        return new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(color), null, mask);
    }

    /** Foreground ripple for views that already carry a solid background. */
    public static void addRipple(View v, float radiusDp) {
        v.setForeground(ripple(v.getContext(), radiusDp));
    }

    /** Subtle press shrink; harmless when system animations are off. */
    public static void pressable(View v) {
        v.setOnTouchListener((view, ev) -> {
            if (!view.isEnabled()
                    && ev.getActionMasked() != MotionEvent.ACTION_UP
                    && ev.getActionMasked() != MotionEvent.ACTION_CANCEL) return false;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.animate().cancel();
                    view.animate().scaleX(0.98f).scaleY(0.98f).setDuration(90)
                            .setInterpolator(easeOut()).start();
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (ev.getX() < 0 || ev.getY() < 0
                            || ev.getX() > view.getWidth()
                            || ev.getY() > view.getHeight()) {
                        view.animate().cancel();
                        view.animate().scaleX(1f).scaleY(1f).setDuration(160)
                                .setInterpolator(easeOut()).start();
                    }
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.animate().cancel();
                    view.animate().scaleX(1f).scaleY(1f).setDuration(160)
                            .setInterpolator(easeOut()).start();
                    break;
                default:
                    break;
            }
            return false;
        });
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
    public static void enter(View v, int delayMs) {
        v.setAlpha(0f);
        v.setTranslationY(dp(v.getContext(), 6));
        v.animate().alpha(1f).translationY(0f).setStartDelay(delayMs)
                .setDuration(220).setInterpolator(easeOut())
                // Never strand content invisible if the animation is
                // cancelled/detached mid-flight.
                .withEndAction(() -> { v.setAlpha(1f); v.setTranslationY(0f); })
                .start();
        // Hard fallback: even if the animator never runs (detached
        // during start delay), content reappears.
        v.postDelayed(() -> {
            if (v.getAlpha() < 1f) { v.setAlpha(1f); v.setTranslationY(0f); }
        }, delayMs + 600);
    }

    public static void enterChildren(ViewGroup parent, int maxAnimated) {
        int n = Math.min(parent.getChildCount(), maxAnimated);
        for (int i = 0; i < n; i++) enter(parent.getChildAt(i), i * 22);
    }

    /** Keep content clear of the gesture/navigation bar. */
    public static void safeBottom(View root) {
        final int baseBottom = root.getPaddingBottom();
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int bottom = 0;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                bottom = insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom;
            } else {
                bottom = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), baseBottom + bottom);
            return insets;
        });
    }

    public static LinearLayout topBar(Activity a, String title, String subtitle, boolean back) {
        LinearLayout bar = row(a);
        bar.setBackgroundColor(BG);
        bar.setPadding(dp(a, 8), dp(a, 2), dp(a, 12), dp(a, 2));
        bar.setMinimumHeight(dp(a, 56));
        if (back) {
            ImageView iv = iconBtn(a, R.drawable.ic_back, "返回");
            iv.setOnClickListener(v -> a.onBackPressed());
            bar.addView(iv);
        } else {
            bar.addView(spacer(a, 8, 1));
        }
        LinearLayout titles = col(a);
        TextView t = text(a, title, 17, TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // Ellipsis is fine only with the full text one tap away.
        t.setContentDescription(title);
        fullTextOnTap(a, t, "完整标题");
        titles.addView(t);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = text(a, subtitle, 12, MUTED, false);
            s.setMaxLines(2);
            s.setEllipsize(android.text.TextUtils.TruncateAt.END);
            s.setContentDescription(subtitle);
            fullTextOnTap(a, s, "完整信息");
            LinearLayout.LayoutParams p = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.topMargin = dp(a, 2);
            titles.addView(s, p);
        }
        // Whole title block is the >=44dp tap target for seeing
        // the full (possibly ellipsized) title/subtitle.
        titles.setMinimumHeight(dp(a, 44));
        titles.setGravity(Gravity.CENTER_VERTICAL);
        titles.setContentDescription(subtitle == null || subtitle.isEmpty()
                ? title : title + "\n" + subtitle);
        titles.setClickable(true);
        titles.setOnClickListener(v -> {
            String full = subtitle == null || subtitle.isEmpty()
                    ? title : title + "\n" + subtitle;
            if (full.length() > 24) {
                showInfoDialog(a, title, full);
            }
        });
        bar.addView(titles, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return bar;
    }

    public static ImageView iconBtn(Context c, int res, String desc) {
        ImageView iv = new ImageView(c);
        iv.setImageResource(res);
        iv.setContentDescription(desc);
        int pad = dp(c, 11);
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
        int onTrack = dark ? 0xFFA18B4E : 0xFF191A18;
        int offTrack = dark ? 0xFF2C2D29 : 0xFFD9D9D4;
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
                switchThumb(c, dark ? 0xFFA8A9A2 : Color.WHITE, dark ? 0xFF45463F : offTrack));
        sw.setThumbDrawable(thumb);
        sw.setSwitchMinWidth(dp(c, 48));
        sw.setMinimumHeight(dp(c, 44));
    }

    private static GradientDrawable switchTrack(Context c, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        if (dark) d.setStroke(Math.max(1, dp(c, 1)), 0xFF45463F);
        d.setCornerRadius(dp(c, 999));
        d.setSize(dp(c, 48), dp(c, 28));
        return d;
    }

    private static GradientDrawable switchThumb(Context c, int fill, int ring) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(fill);
        d.setStroke(Math.max(1, dp(c, 1)), ring);
        d.setSize(dp(c, 22), dp(c, 22));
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
                dark ? YELLOW : TEXT));
        bar.setProgressBackgroundTintList(
                android.content.res.ColorStateList.valueOf(
                        dark ? 0xFF34352F : 0xFFE3E3DE));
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
        b.setBackground(ripple(c, 10));
        b.setClickable(true);
        pressable(b);
        return b;
    }

    public static TextView button(Context c, String s, boolean primary) {
        TextView b = text(c, s, 14, primary ? (dark ? 0xFF191A18 : Color.WHITE) : TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setMinimumHeight(dp(c, 48));
        b.setPadding(dp(c, 16), dp(c, 8), dp(c, 16), dp(c, 8));
        // Primary ink (olive-gold in dark), secondary neutral track.
        b.setBackground(primary ? bg(BLUE, R_CTRL, c) : bg(TRACK, R_CTRL, c));
        addRipple(b, R_CTRL);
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
        b.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        b.setBackground(active ? selectionBg(c) : null);
        int px = Math.max(b.getPaddingLeft(), dp(c, 16));
        int py = Math.max(b.getPaddingTop(), dp(c, 6));
        b.setPadding(px, py, px, py);
    }

    public static TextView chip(Context c, String s, boolean active) {
        // Low flat text chip: active = blue bold on rounded soft
        // background (36dp tall, never a big circle).
        // Small flat capsule: 12sp, tight padding, 8dp radius
        // (not a big pill); 44dp height keeps the touch floor.
        TextView b = text(c, s, 12, active ? TEXT : MUTED, active);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setMinimumHeight(dp(c, 44));
        b.setMinimumWidth(dp(c, 56));
        b.setPadding(dp(c, 16), dp(c, 6), dp(c, 16), dp(c, 6));
        b.setBackground(active ? selectionBg(c) : null);
        addRipple(b, R_SELECT);
        b.setClickable(true);
        pressable(b);
        return b;
    }

    public static TextView sectionTitle(Context c, String s) {
        TextView t = text(c, s, 13, MUTED, true);
        t.setMaxLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setContentDescription(s);
        LinearLayout.LayoutParams p = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(c, 24);
        p.bottomMargin = dp(c, 8);
        t.setLayoutParams(p);
        return t;
    }

    public static EditText input(Context c, String hint, String initial) {
        EditText e = new EditText(c);
        e.setHint(hint);
        if (initial != null) e.setText(initial);
        e.setSingleLine(true);
        e.setTextSize(14);
        e.setTextColor(TEXT);
        e.setHintTextColor(FAINT);
        e.setBackground(bgStroke(CARD, BORDER, R_CTRL, c));
        e.setMinimumHeight(dp(c, 48));
        e.setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8));
        e.setHighlightColor(dark ? 0x59C9B37E : 0x4DA18B4E);
        // Focus ring in olive-gold, animated via background swap;
        // unfocused returns to the hairline border.
        e.setOnFocusChangeListener((v, hasFocus) -> {
            e.setBackground(bgStroke(CARD,
                    hasFocus ? (dark ? YELLOW : BLUE_DARK) : BORDER,
                    R_CTRL, c));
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
        row.setBackground(flatBg(c));
        addRipple(row, 12);
        row.setPadding(0, dp(c, 10), 0, dp(c, 10));
        row.setMinimumHeight(dp(c, ROW_H));
        row.setClickable(true);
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
        t.setContentDescription(title);
        texts.addView(t);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = text(c, subtitle, 13, MUTED, false);
            sub.setMaxLines(2);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            sub.setContentDescription(subtitle);
            LinearLayout.LayoutParams sp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.topMargin = dp(c, 2);
            texts.addView(sub, sp);
        }
        row.addView(texts, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (chevron) {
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

    /** Compatibility alias for pages not yet migrated to flat rows. */
    public static View listCard(Context c, int iconRes, String title, String subtitle,
                                Runnable click, Runnable longClick) {
        return listRow(c, iconRes, title, subtitle, click, longClick);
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

    /** Compatibility alias for pages not yet migrated to flat rows. */
    public static View emptyCard(Context c, int iconRes, String title, String subtitle) {
        return emptyState(c, iconRes, title, subtitle);
    }

    private static final String NOTICE_TAG = "yupy_notice";

    /**
     * In-app transient notice: a small dark pill above the bottom bars,
     * auto-dismissed, tap to dismiss. Replaces the system popup prompt
     * everywhere; the old name stays as an alias for unmigrated pages.
     */
    public static void notice(Context c, String s) {
        Activity a = null;
        Context ctx = c;
        while (ctx instanceof android.content.ContextWrapper) {
            if (ctx instanceof Activity) { a = (Activity) ctx; break; }
            ctx = ((android.content.ContextWrapper) ctx).getBaseContext();
        }
        if (a == null || a.isFinishing() || a.isDestroyed()) return;
        final Activity activity = a;
        activity.runOnUiThread(() -> {
            ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
            View old = decor.findViewWithTag(NOTICE_TAG);
            if (old != null) decor.removeView(old);
            TextView pill = text(activity, s, 13, MENU_DARK_FG, false);
            pill.setTag(NOTICE_TAG);
            pill.setGravity(Gravity.CENTER);
            pill.setMaxLines(4);
            pill.setEllipsize(android.text.TextUtils.TruncateAt.END);
            pill.setContentDescription(s);
            pill.setPadding(dp(activity, 16), dp(activity, 10),
                    dp(activity, 16), dp(activity, 10));
            pill.setBackground(bg(MENU_DARK_BG, R_SELECT, activity));
            pill.setElevation(dp(activity, 8));
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            p.leftMargin = dp(activity, 24);
            p.rightMargin = dp(activity, 24);
            p.bottomMargin = dp(activity, 76);
            pill.setOnClickListener(v -> decor.removeView(pill));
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
            }, 2400);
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
        if (anchor == null || !anchor.isAttachedToWindow()
                || anchor.getWidth() <= 0 || anchor.getHeight() <= 0) {
            showBottomMenu(a, title, items, dark);
            return;
        }
        // Local only: assigning the static Ui.dark here used to flip
        // the global theme flag (without the palette) after any dark
        // console menu, corrupting later pages' theme state.
        final boolean menuDark = dark || Ui.dark;
        int fg = menuDark ? MENU_DARK_FG : TEXT;
        int muted = menuDark ? MENU_DARK_MUTED : MUTED;
        LinearLayout panel = col(a);
        panel.setBackground(bgStroke(menuDark ? MENU_DARK_BG : CARD,
                menuDark ? 0xFF34352F : BORDER, 16, a));
        panel.setElevation(dp(a, 8));
        panel.setPadding(dp(a, 8), dp(a, 8), dp(a, 8), dp(a, 8));
        if (title != null && !title.isEmpty()) {
            TextView t = text(a, title, 13, muted, true);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setPadding(dp(a, 8), dp(a, 6), dp(a, 8), dp(a, 8));
            t.setContentDescription(title);
            panel.addView(t);
        }
        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = col(a);
        scroll.addView(list);
        panel.addView(scroll, lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        int screenW = a.getResources().getDisplayMetrics().widthPixels;
        // Fit content, capped at 220dp: a fixed 248dp panel looked
        // oversized for short console menus. Measure the widest
        // label/sub/title and size the panel to it.
        android.graphics.Paint paint = new android.graphics.Paint();
        float density = a.getResources().getDisplayMetrics().scaledDensity;
        int contentW = dp(a, 132);
        if (title != null && !title.isEmpty()) {
            paint.setTextSize(13 * density);
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            contentW = Math.max(contentW,
                    (int) paint.measureText(title) + dp(a, 32));
        }
        for (MenuItem item : items) {
            // menuRow renders the label at 15sp; measuring at
            // 14sp + too little padding truncated 6-char labels
            // (复制全部代码 -> 复制全部代...). Panel padding 16 +
            // row padding 12 + slack.
            paint.setTextSize(15 * density);
            paint.setTypeface(Typeface.DEFAULT);
            int w = (int) paint.measureText(item.label);
            w += dp(a, 36);
            if (item.iconRes != 0) w += dp(a, 40);
            if (item.submenu != null) w += dp(a, 26);
            contentW = Math.max(contentW, w);
        }
        int width = Math.min(Math.min(dp(a, 320), screenW - dp(a, 24)), contentW);
        PopupWindow popup = new PopupWindow(panel, width,
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setElevation(dp(a, 10));
        popup.setOutsideTouchable(true);

        for (int idx = 0; idx < items.size(); idx++) {
            final MenuItem item = items.get(idx);
            if (idx > 0) list.addView(menuDivider(a, menuDark));
            list.addView(menuRow(a, item, fg, muted, menuDark, () -> {
                if (item.submenu != null) {
                    popup.dismiss();
                    showMenu(a, anchor, item.label, item.submenu, menuDark);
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
        int maxH = (int) (a.getResources().getDisplayMetrics().heightPixels * 0.72f);
        panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int panelH = Math.min(panel.getMeasuredHeight(), maxH);

        panel.setAlpha(0f);
        panel.setScaleX(0.96f);
        panel.setScaleY(0.96f);
        panel.setPivotX(width);
        panel.setPivotY(0);
        {
            // Native dropdown anchoring: right edge aligned with the
            // trigger button, directly below it. Manual screen
            // coordinates drifted (status bar / window offsets) and
            // menus landed mid-screen.
            int xOff = anchor.getWidth() - width;
            int[] loc = new int[2];
            anchor.getLocationOnScreen(loc);
            if (loc[0] + xOff < dp(a, 12)) xOff = dp(a, 12) - loc[0];
            // Bottom anchors (assistant/model chips): flip the menu
            // upward and cap its height to the space on that side,
            // so it is never clipped by the screen bottom.
            int screenH = a.getResources().getDisplayMetrics().heightPixels;
            int spaceBelow = screenH - (loc[1] + anchor.getHeight()) - dp(a, 12);
            int spaceAbove = loc[1] - dp(a, 12);
            if (panelH + dp(a, 4) > spaceBelow && spaceAbove > spaceBelow) {
                int h = Math.min(panelH, Math.max(dp(a, 120), spaceAbove - dp(a, 4)));
                popup.setHeight(h);
                panel.setPivotY(h);
                popup.showAsDropDown(anchor, xOff,
                        -(anchor.getHeight() + h + dp(a, 4)));
            } else {
                if (panelH > spaceBelow) {
                    popup.setHeight(Math.max(dp(a, 120), spaceBelow - dp(a, 4)));
                } else if (panelH < panel.getMeasuredHeight()) {
                    popup.setHeight(panelH);
                }
                popup.showAsDropDown(anchor, xOff, dp(a, 4));
            }
        }
        registerOverlay(panel, "menu", popup::dismiss);
        popup.setOnDismissListener(() -> unregisterOverlay(panel));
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
        int fg = menuDark ? MENU_DARK_FG : TEXT;
        int muted = menuDark ? MENU_DARK_MUTED : MUTED;
        Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = col(a);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(menuDark ? MENU_DARK_BG : CARD);
        float r = dp(a, R_SHEET);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        panel.setBackground(bg);
        panel.setElevation(dp(a, 8));
        panel.setPadding(dp(a, PAGE_PAD), dp(a, 10), dp(a, PAGE_PAD), dp(a, 16));
        safeBottom(panel);
        View handle = new View(a);
        handle.setBackground(bg(menuDark ? 0xFF34352F : BORDER, 999, a));
        LinearLayout.LayoutParams hp = lp(dp(a, 40), dp(a, 4));
        hp.gravity = Gravity.CENTER_HORIZONTAL;
        hp.bottomMargin = dp(a, 12);
        panel.addView(handle, hp);
        if (title != null && !title.isEmpty()) {
            TextView t = text(a, title, 17, fg, true);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setPadding(0, 0, 0, 0);
            t.setContentDescription(title);
            LinearLayout.LayoutParams tp = lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.bottomMargin = dp(a, 8);
            panel.addView(t, tp);
        }
        final int cap = (int) (a.getResources().getDisplayMetrics()
                .heightPixels * 0.74f);
        ScrollView scroll = new ScrollView(a) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                super.onMeasure(widthSpec,
                        MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST));
            }
        };
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = col(a);
        scroll.addView(list);
        panel.addView(scroll, lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        for (int idx = 0; idx < items.size(); idx++) {
            final MenuItem item = items.get(idx);
            if (idx > 0) list.addView(menuDivider(a, menuDark));
            list.addView(menuRow(a, item, fg, muted, menuDark, () -> {
                if (item.submenu != null) {
                    dialog.dismiss();
                    showBottomMenu(a, item.label, item.submenu, menuDark);
                } else if (item.enabled) {
                    dialog.dismiss();
                    try {
                        if (item.action != null) item.action.run();
                    } catch (Exception e) {
                        notice(a, item.label + "打开失败，请重试");
                    }
                }
            }));
        }
        dialog.setContentView(panel);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
            w.setDimAmount(0.32f);
            w.setNavigationBarColor(menuDark ? MENU_DARK_BG : CARD);
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                w.setNavigationBarDividerColor(menuDark ? MENU_DARK_BG : CARD);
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
        p.leftMargin = dp(c, 44);
        v.setLayoutParams(p);
        return v;
    }

    private static View menuRow(Context c, MenuItem item, int fg, int muted,
                                boolean dark, Runnable onClick) {
        LinearLayout row = row(c);
        row.setPadding(dp(c, 6), dp(c, 6), dp(c, 6), dp(c, 6));
        row.setMinimumHeight(dp(c, 48));
        row.setBackground(ripple(c, R_CTRL));
        row.setClickable(item.enabled);
        int labelColor = item.danger ? (dark ? 0xFFE08A8A : RED) : fg;
        if (item.iconRes != 0) {
            // Bare 20dp line icon, no coloured tile behind it.
            ImageView iv = new ImageView(c);
            iv.setImageResource(item.iconRes);
            iv.setColorFilter(item.danger ? (dark ? 0xFFE08A8A : RED) : fg);
            int pad = dp(c, 5);
            iv.setPadding(pad, pad, pad, pad);
            row.addView(iv, lp(dp(c, 32), dp(c, 32)));
            row.addView(spacer(c, 8, 1));
        }
        LinearLayout texts = col(c);
        TextView label = text(c, item.label, 15, labelColor, false);
        label.setMaxLines(2);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        label.setContentDescription(item.label);
        texts.addView(label);
        // No subtitle line in menus (Yue): one compact row per
        // item; the sub stays in the content description only.
        if (item.sub != null && !item.sub.isEmpty()) {
            label.setContentDescription(item.label + "，" + item.sub);
        }
        row.addView(texts, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (item.submenu != null) {
            ImageView chev = new ImageView(c);
            chev.setImageResource(R.drawable.ic_chevron);
            chev.setColorFilter(muted);
            int cp = dp(c, 6);
            chev.setPadding(cp, cp, cp, cp);
            row.addView(chev, lp(dp(c, 26), dp(c, 26)));
        }
        if (!item.enabled) row.setAlpha(0.45f);
        row.setOnClickListener(v -> {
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

    /** Convenience: cancel + one confirm button. */
    public static Dialog showDialog(Activity a, String title, String message,
                                    String confirmLabel, boolean danger, DialogButton onConfirm) {
        return showDialog(a, title, message, null,
                new String[]{"取消", confirmLabel},
                new boolean[]{false, danger},
                new DialogButton[]{null, onConfirm});
    }

    /** Info/error dialog with a single 知道了 button (no 取消). */
    public static Dialog showInfoDialog(Activity a, String title, String message) {
        return showDialog(a, title, message, null,
                new String[]{"知道了"}, null, new DialogButton[]{null});
    }

    /** Rounded dialog; buttons laid out right-aligned, last one primary. */
    public static Dialog showDialog(Activity a, String title, String message, View custom,
                                    String[] labels, boolean[] danger, DialogButton[] actions) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return null;
        Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = col(a);
        // MD3 dialog: 28dp corners, 24dp padding, soft elevation.
        panel.setBackground(bgStroke(CARD, BORDER, 28, a));
        panel.setElevation(dp(a, 6));
        panel.setPadding(dp(a, 24), dp(a, 24), dp(a, 24), dp(a, 20));
        if (title != null && !title.isEmpty()) {
            TextView t = text(a, title, 18, TEXT, true);
            t.setMaxLines(2);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setContentDescription(title);
            panel.addView(t);
        }
        LinearLayout dialogBody = col(a);
        if (message != null && !message.isEmpty()) {
            TextView m = text(a, message, 14, MUTED, false);
            m.setLineSpacing(0, 1.45f);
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
            android.widget.ScrollView bodyScroll =
                    new android.widget.ScrollView(a);
            bodyScroll.setVerticalScrollBarEnabled(true);
            bodyScroll.setVerticalFadingEdgeEnabled(true);
            bodyScroll.setFadingEdgeLength(dp(a, 28));
            bodyScroll.addView(dialogBody);
            int maxBodyH = (int) (a.getResources()
                    .getDisplayMetrics().heightPixels * 0.58f);
            panel.addView(bodyScroll, lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            Runnable capBody = () -> {
                if (bodyScroll.getHeight() > maxBodyH) {
                    bodyScroll.setLayoutParams(lp(
                            ViewGroup.LayoutParams.MATCH_PARENT, maxBodyH));
                }
            };
            bodyScroll.post(capBody);
            bodyScroll.addOnLayoutChangeListener(
                    (v, l, t, r, b, ol, ot, orr, ob) -> capBody.run());
        }
        if (labels != null && labels.length > 0) {
            // Buttons always horizontal: up to 3 per row, equal width,
            // never a vertical stack (Yue: 尽量不要上下).
            LinearLayout grid = col(a);
            LinearLayout.LayoutParams gp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            gp.topMargin = dp(a, 16);
            int longest = 0;
            for (String lb : labels) longest = Math.max(longest, lb.length());
            int perRow = longest > 10 ? 1 : longest > 6 ? Math.min(2, labels.length)
                    : labels.length <= 3 ? labels.length : 3;
            for (int r = 0; r < labels.length; r += perRow) {
                LinearLayout row = row(a);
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
                    boolean primary = i == labels.length - 1;
                    TextView b = text(a, labels[i], 14,
                            isDanger ? (primary ? Color.WHITE : RED)
                                    : (primary ? Color.WHITE : BLUE_DARK),
                            true);
                    b.setGravity(Gravity.CENTER);
                    b.setSingleLine(true);
                    b.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    b.setMinimumHeight(dp(a, 48));
                    b.setPadding(dp(a, 8), dp(a, 10), dp(a, 8), dp(a, 10));
                    // Primary filled, others flat text: clear
                    // hierarchy without card-like button stacks.
                    if (primary && isDanger) {
                        // MD tonal danger: soft red fill + red text,
                        // clear but not a bright red block.
                        b.setBackground(bg(RED_SOFT, 999, a));
                        b.setTextColor(RED);
                        addRipple(b, 999);
                    } else if (primary) {
                        b.setBackground(bg(BLUE, 999, a));
                        b.setTextColor(dark ? 0xFF191A18 : Color.WHITE);
                        addRipple(b, 999);
                    } else {
                        b.setBackground(bg(TRACK, 999, a));
                        b.setTextColor(isDanger ? RED : TEXT);
                        addRipple(b, 999);
                    }
                    b.setClickable(true);
                    pressable(b);
                    b.setOnClickListener(v -> {
                        dialog.dismiss();
                        if (actions != null && index < actions.length
                                && actions[index] != null) {
                            actions[index].onClick();
                        }
                    });
                    if (i > r) row.addView(spacer(a, 8, 1));
                    row.addView(b, lp(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                }
            }
            panel.addView(grid, gp);
        }
        dialog.setContentView(panel);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenW = a.getResources().getDisplayMetrics().widthPixels;
            w.setLayout(Math.min(dp(a, 360), screenW - dp(a, 40)),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setDimAmount(0.32f);
        }
        try {
            dialog.show();
        } catch (Exception e) {
            return null;
        }
        registerOverlay(panel, "dialog", dialog::dismiss);
        dialog.setOnDismissListener(d -> unregisterOverlay(panel));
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

    public static void showInputDialog(Activity a, String title, String hint,
                                       String initial, String confirmLabel,
                                       InputCallback callback) {
        showInputDialog(a, title, hint, initial, confirmLabel, false, callback);
    }

    public static void showInputDialog(Activity a, String title, String hint,
                                       String initial, String confirmLabel,
                                       boolean multiline, InputCallback callback) {
        EditText input = input(a, hint, initial);
        if (multiline) {
            input.setSingleLine(false);
            input.setMinLines(6);
            input.setMaxLines(12);
            input.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
            input.setTypeface(Typeface.MONOSPACE);
            input.setTextSize(14);
        }
        Dialog dialog = showDialog(a, title, null, input,
                new String[]{"取消", confirmLabel}, null,
                new DialogButton[]{null, () -> callback.onInput(input.getText().toString())});
        if (dialog == null) return;
        input.requestFocus();
        input.postDelayed(() -> {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            a.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(input,
                    android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        }, 220);
        dialog.setOnDismissListener(d -> {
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

        EditorTheme(boolean dark) {
            this.dark = dark;
            if (dark) {
                // Mature terminal palette: soft slate, no pure black/white.
                bg = 0xFF171815; fg = 0xFFF2F1EC; gutterBg = 0xFF1F201D; gutterFg = 0xFF777872;
                keyword = 0xFFC9B37E; string = 0xFFB7C49A; comment = 0xFF777872;
                number = 0xFFD9A679; builtin = 0xFF9DB8A6; decorator = 0xFFC7B299;
                barBg = 0xFF1F201D; barFg = 0xFFD8D9D2; selLine = 0xFF262723;
                inputFg = 0xFFC9B37E; chipBg = 0xFF262723;
            } else {
                bg = 0xFFFFFFFF; fg = 0xFF191A18; gutterBg = 0xFFF7F7F5; gutterFg = 0xFFA5A69F;
                keyword = 0xFF8A7440; string = 0xFF5F6F3E; comment = 0xFFA5A69F;
                number = 0xFFA65A2E; builtin = 0xFF4F7263; decorator = 0xFF7A6A53;
                barBg = 0xFFF7F7F5; barFg = 0xFF3A3B37; selLine = 0xFFEFEFEC;
                inputFg = 0xFF8A7440; chipBg = 0xFFFFFFFF;
            }
        }

        public static EditorTheme of(boolean dark) { return new EditorTheme(dark); }
    }
}
