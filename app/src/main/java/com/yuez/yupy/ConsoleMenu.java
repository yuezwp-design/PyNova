package com.yuez.yupy;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared long-press / overflow menu for console, REPL and terminal.
 * Mirrors the reference layout Yue sent (edit / select / copy all /
 * paste / control keys / Fn keys) in Yu styling, dark-aware.
 */
public final class ConsoleMenu {
    public interface Host {
        boolean isRunning();
        String stopLabel();
        void onStop();
        void onControlKey(String key);
        void onFnKey(String key);
        /** Extra host items inserted at the top of the overflow menu. */
        List<Ui.MenuItem> extraOverflowItems();
        /** vc391: copy a redacted error log (keys/paths masked). */
        default boolean hasRedactedLog() { return false; }
        default void onCopyRedactedLog() {}
    }

    /** Shared vc391 report: version/env header + redacted tail. */
    public static String redactedReport(String sourceLabel,
                                        Integer exitCode,
                                        String output) {
        java.util.List<String> header = new ArrayList<>();
        header.add("版本: PyNova " + BuildConfig.VERSION_NAME
                + " (vc" + BuildConfig.VERSION_CODE + " · "
                + BuildConfig.EDITION + ")");
        header.add("环境: Python " + BuildConfig.PY_VERSION
                + " · " + BuildConfig.APP_ABI
                + " · Android " + android.os.Build.VERSION.RELEASE
                + " (SDK " + android.os.Build.VERSION.SDK_INT + ")");
        if (sourceLabel != null && !sourceLabel.isEmpty()) {
            header.add("文件: " + sourceLabel);
        }
        if (exitCode != null) header.add("退出码: " + exitCode);
        return LogRedact.buildReport(
                header.toArray(new String[0]), output, 12000);
    }

    private ConsoleMenu() {}

    public static void showLongPress(Activity a, InlineConsoleView console,
                                     boolean dark, Host host) {
        List<Ui.MenuItem> items = new ArrayList<>();
        if (host.isRunning()) {
            items.add(new Ui.MenuItem(R.drawable.ic_stop, host.stopLabel(), true, host::onStop));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_edit, "编辑文字", () -> {
            console.exitSelectMode();
            console.focusAndShowKeyboard();
        }));
        items.add(new Ui.MenuItem(R.drawable.ic_select, "选择文字", console::enterSelectMode));
        if (console.getSelectionEnd() > console.getSelectionStart()) {
            items.add(new Ui.MenuItem(R.drawable.ic_copy, "复制选中", console::copySelection));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_copy, "全部复制", console::copyAll));
        if (host.hasRedactedLog()) {
            items.add(new Ui.MenuItem(R.drawable.ic_copy,
                    "复制脱敏日志", host::onCopyRedactedLog));
        }
        items.add(Ui.MenuItem.sub(R.drawable.ic_fn, "发送 Fn 键", fnItems(host)));
        // Landscape22: anchoring to the console itself
        // (landscape18) broke Ui.showMenu's flip maths --
        // the anchor is nearly the whole window, so
        // spaceBelow/spaceAbove came out ~16/44dp and the
        // menu was capped at 120dp and pushed above the
        // window top, showing two items at a time in
        // landscape. No live small trigger exists for a
        // long-press, so use the bottom menu it was
        // designed for.
        Ui.showMenu(a, null, null, items, dark);
    }

    public static void showOverflow(Activity a, View anchor, InlineConsoleView console,
                                    boolean dark, Host host) {
        List<Ui.MenuItem> items = new ArrayList<>();
        List<Ui.MenuItem> extra = host.extraOverflowItems();
        if (extra != null) items.addAll(extra);
        if (host.isRunning()) {
            items.add(new Ui.MenuItem(R.drawable.ic_stop, host.stopLabel(), true, host::onStop));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_copy, "全部复制", console::copyAll));
        if (host.hasRedactedLog()) {
            items.add(new Ui.MenuItem(R.drawable.ic_copy,
                    "复制脱敏日志", host::onCopyRedactedLog));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_select, "选择文字", console::enterSelectMode));
        items.add(Ui.MenuItem.sub(R.drawable.ic_fn, "发送 Fn 键", fnItems(host)));
        // Landscape22: a null/detached anchor falls back
        // to the bottom menu, not to the console -- the
        // console-sized anchor breaks the menu flip maths
        // (see showLongPress).
        View anchorL22 = anchor != null
                && anchor.isAttachedToWindow()
                && anchor.getWidth() > 0 ? anchor : null;
        Ui.showMenu(a, anchorL22, null, items, dark);
    }

    /**
     * Bottom keys bar above the keyboard: basic operations as a slim
     * horizontally scrolling flat text-key strip (Tab / Ctrl+C / arrows /
     * Home / End / clear / paste / common symbols).
     */
    public static View keysBar(Activity a, InlineConsoleView console,
                               boolean dark, Host host, String tabText) {
        HorizontalScrollView scroll = new HorizontalScrollView(a);
        Ui.hFade(scroll);
        scroll.setBackgroundColor(dark ? 0xFF101114 : 0xFFF3F0E9);
        LinearLayout row = Ui.row(a);
        row.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), 0);
        scroll.addView(row);
        // Every primary key gets a >=44dp touch target (11 keys,
        // smallest weight 1.1 of 13.2 total, plus 11 hairline
        // dividers inside the strip: (544-11)*1.1/13.2 = 44.4dp;
        // the old 532dp floor left the small keys at ~43.4dp,
        // landscape20); on narrow
        // phones the strip scrolls horizontally instead of
        // squeezing keys to ~31dp.
        LinearLayout primary = Ui.row(a);
        int screenW = Ui.windowWidthPx(a);
        // Tablet cap (vc290 landscape audit): the primary strip
        // stretched the full 1280dp, keys ~110dp wide and every
        // symbol key pushed off-screen. Cap at 760dp so symbols
        // start on-screen; phone widths are below the cap.
        row.addView(primary, Ui.lp(Math.min(Ui.dp(a, 760),
                        Math.max(screenW - Ui.dp(a, 4),
                                Ui.dp(a, 544))),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        // 287 landscape audit: configChanges is handled in place,
        // so the primary strip kept its portrait width after
        // rotating to landscape (keys squeezed into half the bar,
        // symbols pushed off) and its landscape width in portrait
        // (needless horizontal scroll). Track the strip's real
        // laid-out width instead; also covers split-screen drags.
        scroll.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, orr, ob) -> {
                    int avail = r - l;
                    if (avail <= 0) return;
                    int w = Math.min(Ui.dp(a, 760),
                            Math.max(avail - Ui.dp(a, 4),
                                    Ui.dp(a, 544)));
                    ViewGroup.LayoutParams p = primary.getLayoutParams();
                    if (p != null && p.width != w) {
                        p.width = w;
                        primary.setLayoutParams(p);
                    }
                });
        addKey(a, primary, dark, "Tab", 1.1f, () -> {
            console.insertAtInput(tabText);
            console.focusAndShowKeyboard();
        });
        addKey(a, primary, dark, "Ctrl+C", 1.5f, () -> host.onControlKey("C"));
        addKey(a, primary, dark, "Ctrl+D", 1.5f, () -> host.onControlKey("D"));
        addKey(a, primary, dark, "↑", 1.1f, () -> host.onFnKey("↑"));
        addKey(a, primary, dark, "↓", 1.1f, () -> host.onFnKey("↓"));
        addKey(a, primary, dark, "←", 1.1f, () -> console.moveInputCursor(-1));
        addKey(a, primary, dark, "→", 1.1f, () -> console.moveInputCursor(1));
        addKey(a, primary, dark, "Home", 1.3f, console::inputCursorHome);
        addKey(a, primary, dark, "End", 1.1f, console::inputCursorEnd);
        // Through the host (Ctrl+L) so the prompt ($ / >>>) is
        // reprinted after clearing instead of a blank screen.
        addKey(a, primary, dark, "清屏", 1.1f, () -> {
            host.onControlKey("L");
            console.focusAndShowKeyboard();
        });
        addKey(a, primary, dark, "粘贴", 1.1f, console::pasteFromClipboard);
        for (String sym : new String[]{"(", ")", "[", "]", "{", "}", ":", ";",
                "'", "\"", "=", "_", ".", ",", "+", "-", "*", "/", "#", "<", ">"}) {
            addKey(a, row, dark, sym, () -> {
                console.insertAtInput(sym);
                console.focusAndShowKeyboard();
            });
        }
        return scroll;
    }

    private static void addKey(Activity a, LinearLayout row, boolean dark,
                               String label, Runnable action) {
        addKey(a, row, dark, label, 1f, action);
    }

    private static void addKey(Activity a, LinearLayout row, boolean dark,
                               String label, float weight,
                               Runnable action) {
        // Flat low text key, no card chip; hairline divider after it.
        TextView chip = Ui.text(a, label, 12, dark ? 0xFFD8D5CC : 0xFF2E3036, false);
        chip.setGravity(android.view.Gravity.CENTER);
        chip.setBackground(null);
        chip.setPadding(0, 0, 0, 0);
        chip.setSingleLine(true);
        chip.setEllipsize(null);
        // Font shrinks to fit its slot width (Ctrl+C/Home never clip
        // on narrow screens / large system font).
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            chip.setAutoSizeTextTypeUniformWithConfiguration(9, 12, 1,
                    android.util.TypedValue.COMPLEX_UNIT_SP);
        }
        chip.setMinHeight(Ui.dp(a, 44));
        Ui.addRipple(chip, 0);
        chip.setClickable(true);
        chip.setOnClickListener(v -> action.run());
        boolean inPrimary = row.getLayoutParams() != null
                && row.getLayoutParams().width > 0;
        if (!inPrimary) chip.setMinWidth(Ui.dp(a, 44));
        row.addView(chip, inPrimary
                ? Ui.lp(0, Ui.dp(a, 44), weight)
                : Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(a, 44)));
        View divider = new View(a);
        divider.setBackgroundColor(dark ? 0xFF2A2C31 : 0xFFE8E3D9);
        LinearLayout.LayoutParams dlp = Ui.lp(Math.max(1, Ui.dp(a, 1)),
                Ui.dp(a, 14));
        dlp.gravity = android.view.Gravity.CENTER_VERTICAL;
        row.addView(divider, dlp);
    }

    private static List<Ui.MenuItem> fnItems(Host host) {
        List<Ui.MenuItem> items = new ArrayList<>();
        String[] keys = {"F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12",
                "↑", "↓", "←", "→", "Home", "End", "PgUp", "PgDn", "Esc", "Tab"};
        for (String k : keys) {
            items.add(new Ui.MenuItem(R.drawable.ic_keyboard, k, () -> host.onFnKey(k)));
        }
        return items;
    }
}
