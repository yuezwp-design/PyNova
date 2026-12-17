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
        items.add(Ui.MenuItem.sub(R.drawable.ic_fn, "发送 Fn 键", fnItems(host)));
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
        items.add(new Ui.MenuItem(R.drawable.ic_select, "选择文字", console::enterSelectMode));
        items.add(Ui.MenuItem.sub(R.drawable.ic_fn, "发送 Fn 键", fnItems(host)));
        Ui.showMenu(a, anchor, null, items, dark);
    }

    /**
     * Bottom keys bar above the keyboard: basic operations as a slim
     * horizontally scrolling flat text-key strip (Tab / Ctrl+C / arrows /
     * Home / End / clear / paste / common symbols).
     */
    public static View keysBar(Activity a, InlineConsoleView console,
                               boolean dark, Host host, String tabText) {
        HorizontalScrollView scroll = new HorizontalScrollView(a);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setBackgroundColor(dark ? 0xFF121822 : 0xFFF0F3F8);
        LinearLayout row = Ui.row(a);
        row.setPadding(Ui.dp(a, 4), Ui.dp(a, 1), Ui.dp(a, 4), Ui.dp(a, 1));
        scroll.addView(row);
        addKey(a, row, dark, "Tab", () -> {
            console.insertAtInput(tabText);
            console.focusAndShowKeyboard();
        });
        addKey(a, row, dark, "Ctrl+C", () -> host.onControlKey("C"));
        addKey(a, row, dark, "Ctrl+D", () -> host.onControlKey("D"));
        addKey(a, row, dark, "↑", () -> host.onFnKey("↑"));
        addKey(a, row, dark, "↓", () -> host.onFnKey("↓"));
        addKey(a, row, dark, "←", () -> console.moveInputCursor(-1));
        addKey(a, row, dark, "→", () -> console.moveInputCursor(1));
        addKey(a, row, dark, "Home", console::inputCursorHome);
        addKey(a, row, dark, "End", console::inputCursorEnd);
        // Through the host (Ctrl+L) so the prompt ($ / >>>) is
        // reprinted after clearing instead of a blank screen.
        addKey(a, row, dark, "清屏", () -> {
            host.onControlKey("L");
            console.focusAndShowKeyboard();
        });
        addKey(a, row, dark, "粘贴", console::pasteFromClipboard);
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
        // Flat low text key, no card chip; hairline divider after it.
        TextView chip = Ui.text(a, label, 13, dark ? 0xFFD6DEE9 : 0xFF2A3646, false);
        chip.setGravity(android.view.Gravity.CENTER);
        chip.setBackground(null);
        chip.setPadding(Ui.dp(a, 8), 0, Ui.dp(a, 8), 0);
        chip.setMinWidth(Ui.dp(a, 36));
        chip.setMinHeight(Ui.dp(a, 30));
        Ui.addRipple(chip, 0);
        chip.setClickable(true);
        chip.setOnClickListener(v -> action.run());
        row.addView(chip, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                Ui.dp(a, 30)));
        View divider = new View(a);
        divider.setBackgroundColor(dark ? 0xFF232E3F : 0xFFE7EBF1);
        LinearLayout.LayoutParams dlp = Ui.lp(Math.max(1, Ui.dp(a, 1)),
                Ui.dp(a, 14));
        dlp.gravity = android.view.Gravity.CENTER_VERTICAL;
        row.addView(divider, dlp);
    }

    private static List<Ui.MenuItem> controlItems(Host host) {
        List<Ui.MenuItem> items = new ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_stop, "Ctrl+C", "中断 / 停止", () -> host.onControlKey("C")));
        items.add(new Ui.MenuItem(R.drawable.ic_keyboard, "Ctrl+D", "结束输入 (EOF)", () -> host.onControlKey("D")));
        items.add(new Ui.MenuItem(R.drawable.ic_pause, "Ctrl+Z", "挂起 / 停止", () -> host.onControlKey("Z")));
        items.add(new Ui.MenuItem(R.drawable.ic_trash, "Ctrl+L", "清屏", () -> host.onControlKey("L")));
        return items;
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
