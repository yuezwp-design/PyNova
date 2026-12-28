package com.yuez.yupy;

import android.content.Context;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.Spannable;
import android.text.TextWatcher;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.UnderlineSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.URLSpan;
import android.view.KeyEvent;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

/**
 * Command-line style console: output history is read-only, the user types
 * directly after the prompt on the current line (real IME, including CJK
 * composition), Enter submits the whole line. Submitted/typed input is
 * echoed in a distinct color. Output arriving while typing is inserted
 * before the current input line, like terminal type-ahead.
 */
public class InlineConsoleView extends EditText {
    public interface Listener {
        void onLine(String line);
        /** Return true if handled (REPL/terminal history). */
        boolean onHistoryKey(int delta);
        /** Ctrl+C / Ctrl+D / Ctrl+Z / Ctrl+L from menu or hardware keyboard. */
        void onControlKey(String key);
        /** F1-F12 / arrows / Home / End / PgUp / PgDn from the Fn menu. */
        void onFnKey(String key);
    }

    private Listener listener;
    private int inputStart = 0;
    private boolean internal;
    private boolean inputEnabled = true;
    private int inputColor = 0xFFC9B37E;
    private ForegroundColorSpan curColorSpan;
    private StyleSpan curStyleSpan;
    private CharSequence beforeSnapshot;
    private int beforeSelStart;
    private int beforeSelEnd;
    private int beforeInputStart;
    private int beforeOutputCursor;
    private boolean newlinePending;
    private boolean revertPending;
    private final StringBuilder pendingOutput = new StringBuilder();
    // Consumed prefix of pendingOutput (289 hot-path): flush
    // and flood-drop used delete(0, n), shifting up to 262k
    // chars on every 64k flush / every append past the cap.
    // A head offset makes both O(1); the buffer compacts
    // only when the dead prefix dominates (amortized).
    private int pendingHead;
    private boolean flushScheduled;
    private float lastTouchX;
    private float lastTouchY;
    private boolean selectMode;
    private int dragHandle; // 0 none, 1 start, 2 end
    // Density-fixed touch/draw constants (287): Ui.dp walked
    // Resources on every selection-handle draw and every
    // handle-drag ACTION_MOVE. Density changes recreate the
    // activity (and this view), so constructor values are exact.
    private final int handleRadiusPx;
    private final int handleOnePx;
    private final int handleSixPx;
    private final int handleTolPx;
    private final int dragLiftPx;
    private final int tapSlopPx;
    // 200k (279, perf audit P2-12): near the old 350k cap
    // every flush inserted into a 350k-char Editable with
    // span maintenance on the UI thread during print floods.
    private static final int MAX_HISTORY_CHARS = 200000;
    // ANSI / terminal state
    private int outputCursor = -1; // -1 means "at inputStart"
    private String ansiPending = "";
    private int ansiFg = -1;
    private int ansiBg = -1;
    private boolean ansiBold;
    private boolean ansiDim;
    private boolean ansiUnderline;
    // vc375: italic / strikethrough / reverse SGR state.
    private boolean ansiItalic375;
    private boolean ansiStrike375;
    private boolean ansiReverse375;
    private int savedCursor375 = -1;
    private boolean lightTheme;

    public InlineConsoleView(Context c) {
        super(c);
        handleRadiusPx = Ui.dp(c, 9);
        handleOnePx = Ui.dp(c, 1);
        handleSixPx = Ui.dp(c, 6);
        handleTolPx = Ui.dp(c, 40);
        dragLiftPx = Ui.dp(c, 18);
        tapSlopPx = Ui.dp(c, 12);
        setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        setLayoutDirection(android.view.View.LAYOUT_DIRECTION_LTR);
        setTextDirection(android.view.View.TEXT_DIRECTION_LTR);
        setTypeface(Typeface.MONOSPACE);
        setSingleLine(false);
        setHorizontallyScrolling(false);
        setVerticalScrollBarEnabled(true);
        setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        setImeOptions(EditorInfo.IME_FLAG_NO_ENTER_ACTION);
        setPadding(Ui.dp(c, 14), Ui.dp(c, 12), Ui.dp(c, 14), Ui.dp(c, 12));
        addTextChangedListener(watcher);
        // Selection toolbar: copy + select all only (cut/paste into
        // history would be reverted by the watcher anyway).
        setCustomSelectionActionModeCallback(new android.view.ActionMode.Callback() {
            @Override
            public boolean onCreateActionMode(android.view.ActionMode mode,
                                              android.view.Menu menu) {
                return true;
            }
            @Override
            public boolean onPrepareActionMode(android.view.ActionMode mode,
                                               android.view.Menu menu) {
                for (int i = menu.size() - 1; i >= 0; i--) {
                    int id = menu.getItem(i).getItemId();
                    if (id != android.R.id.copy && id != android.R.id.selectAll) {
                        menu.removeItem(id);
                    }
                }
                return true;
            }
            @Override
            public boolean onActionItemClicked(android.view.ActionMode mode,
                                               android.view.MenuItem item) {
                return false;
            }
            @Override
            public void onDestroyActionMode(android.view.ActionMode mode) {
                // Toolbar dismissed (copy done / tap away): leave
                // select mode shortly after, unless a new selection
                // was just made.
                postDelayed(() -> {
                    if (selectMode && getSelectionStart() == getSelectionEnd()) {
                        exitSelectMode();
                    }
                }, 120);
            }
        });
        setOnClickListener(v -> {
            if (inputEnabled && getSelectionStart() == getSelectionEnd()) {
                focusAndShowKeyboard();
            }
        });
    }

    public void setFontFamily(String family) {
        setTypeface(Ui.typeface(getContext(), true, false));
        setLineSpacing(0, new Prefs(getContext()).lineHeight());
    }

    public void initTheme(int bg, int fg, int inputFg, float fontSizeSp) {
        lightTheme = luminance(bg) > 0.5;
        setBackgroundColor(bg);
        setTextColor(fg);
        setHighlightColor(lightTheme ? 0x8CA18B4E : 0x8CC9B37E);
        setHintTextColor(fg);
        inputColor = fg; // 输入回显用默认前景色
        setTextSize(fontSizeSp);
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            android.graphics.drawable.GradientDrawable cursor =
                    new android.graphics.drawable.GradientDrawable();
            cursor.setColor(fg);
            cursor.setSize(Math.max(2, Ui.dp(getContext(), 2)), Ui.dp(getContext(), 18));
            setTextCursorDrawable(cursor);
        }
    }

    public void setListener(Listener l) { listener = l; }

    public void setInputEnabled(boolean enabled) {
        inputEnabled = enabled;
        setCursorVisible(enabled);
        if (!enabled) hideKeyboard();
    }

    public boolean isInputEnabled() { return inputEnabled; }

    /**
     * Append program output before the current input line. Bursts are
     * coalesced for one frame so print-heavy programs stay smooth;
     * flushOutput() forces immediate display (before input prompts).
     */
    private static final int MAX_PENDING_CHARS = 262144;
    private long droppedOutputChars;
    private int pendingLength() {
        return pendingOutput.length() - pendingHead;
    }

    private void compactPending() {
        if (pendingHead == 0) return;
        if (pendingHead >= pendingOutput.length()) {
            pendingOutput.setLength(0);
        } else {
            pendingOutput.delete(0, pendingHead);
        }
        pendingHead = 0;
    }

    public void appendOutput(String s) {
        if (s == null || s.isEmpty()) return;
        pendingOutput.append(s);
        if (pendingLength() > MAX_PENDING_CHARS) {
            // Output flood: drop oldest whole lines from the pending
            // queue instead of letting it grow unbounded / flushing
            // megabytes synchronously on the UI thread. The marker
            // is emitted on next flush so loss is never silent.
            int excess = pendingLength() - MAX_PENDING_CHARS;
            int cut = pendingHead + excess;
            while (cut < pendingOutput.length()
                    && pendingOutput.charAt(cut) != '\n') cut++;
            if (cut < pendingOutput.length()) cut++;
            droppedOutputChars += cut - pendingHead;
            pendingHead = cut;
            if (pendingHead > 131072
                    && pendingHead > pendingLength()) {
                compactPending();
            }
        }
        // Never flush synchronously from the producer: schedule it.
        if (pendingLength() > 65536 && !flushScheduled) {
            flushScheduled = true;
            post(() -> { flushScheduled = false; flushOutput(); });
            return;
        }
        if (!flushScheduled) {
            flushScheduled = true;
            // Flood throttle: bigger bursts flush less often so
            // print-heavy programs cannot starve the UI thread.
            long delay = pendingLength() > 16384 ? 80
                    : pendingLength() > 4096 ? 40 : 16;
            postDelayed(() -> {
                flushScheduled = false;
                flushOutput();
            }, delay);
        }
    }

    public void flushOutput() {
        // A queued illegal-edit revert must land before new
        // output, or the revert restores the old snapshot over
        // it (swallowed output + stale inputStart).
        if (revertPending) runRevert();
        if (pendingLength() == 0 && droppedOutputChars == 0) return;
        // Flush at most one chunk per frame; the rest stays queued
        // and reschedules, so a flood cannot monopolise the UI.
        int take = Math.min(pendingLength(), 65536);
        String chunk = pendingOutput.substring(
                pendingHead, pendingHead + take);
        pendingHead += take;
        if (pendingHead >= pendingOutput.length()) {
            pendingOutput.setLength(0);
            pendingHead = 0;
        } else if (pendingHead > 131072
                && pendingHead > pendingLength()) {
            compactPending();
        }
        String marker = droppedOutputChars > 0
                ? "\n[输出过多，已省略 " + droppedOutputChars + " 字符]\n" : "";
        droppedOutputChars = 0;
        // No marker/pending (the print-flood common case):
        // hand the chunk over as-is instead of copying the
        // whole 64k block into a concatenated string (288).
        String s = marker.isEmpty() && ansiPending.isEmpty()
                ? chunk : marker + ansiPending + chunk;
        ansiPending = "";
        if (pendingLength() > 0 && !flushScheduled) {
            flushScheduled = true;
            postDelayed(() -> { flushScheduled = false; flushOutput(); }, 16);
        }
        boolean cursorInInput = getSelectionStart() >= inputStart && !selectMode;
        internal = true;
        applyTerminalStream(s);
        // vc375: 4096 cap dropped a split OSC52 clipboard
        // (up to 140k base64) / DCS payload mid-sequence and
        // printed the rest as garbage. Allow string sequences
        // up to 256k; plain CSI stays tightly capped.
        if (ansiPending.length() > 262144
                || (ansiPending.length() > 4096
                        && !ansiPending.startsWith("\u001B]")
                        && !ansiPending.startsWith("\u001BP")
                        && !ansiPending.startsWith("\u001B_")
                        && !ansiPending.startsWith("\u001BX")
                        && !ansiPending.startsWith("\u001B^"))) {
            ansiPending = "";
        }
        trimHistory();
        internal = false;
        if (cursorInInput) setSelection(getText().length());
        colorizeCurrent();
        if (!selectMode) scrollToBottom();
    }

    /**
     * Terminal stream handling: \r overwrites the current line (tqdm /
     * download progress bars refresh in place), ANSI SGR colors
     * (16 / 256 / truecolor, bold, dim, underline), erase line/screen,
     * cursor moves and backspace. The user's current input line after
     * inputStart is never touched.
     */
    private void applyTerminalStream(String s) {
        int i = 0;
        int len = s.length();
        StringBuilder run = new StringBuilder();
        while (i < len) {
            // Bulk-copy the plain stretch up to the next
            // control char (288 hot-path): a 64k print-flood
            // chunk used to append char-by-char. The scan
            // itself is the same single pass; only the copy
            // becomes one arraycopy per stretch.
            int start = i;
            while (i < len) {
                char ch = s.charAt(i);
                if (ch == 0x1B || ch == '\r' || ch == '\b'
                        || ch == 0x07) break;
                i++;
            }
            if (i > start) run.append(s, start, i);
            if (i >= len) break;
            char c = s.charAt(i);
            if (c == 0x1B) {
                flushRun(run);
                if (i + 1 >= s.length()) { ansiPending = s.substring(i); return; }
                char next = s.charAt(i + 1);
                if (next == '[') {
                    int j = i + 2;
                    while (j < s.length() && !(s.charAt(j) >= 0x40 && s.charAt(j) <= 0x7E)) j++;
                    if (j >= s.length()) { ansiPending = s.substring(i); return; }
                    handleCsi(s, i + 2, j, s.charAt(j));
                    i = j + 1;
                    continue;
                } else if (next == ']') {
                    int end = s.indexOf(0x07, i);
                    int end2 = s.indexOf("\u001B\\", i);
                    int cut = end >= 0 && (end2 < 0 || end < end2) ? end + 1
                            : end2 >= 0 ? end2 + 2 : -1;
                    if (cut < 0) { ansiPending = s.substring(i); return; }
                    handleOsc(s.substring(i + 2, cut));
                    i = cut;
                    continue;
                } else if (next == 'P' || next == '_'
                        || next == 'X' || next == '^') {
                    // vc375: DCS/APC/PM/SOS string sequences
                    // (sixel, kitty graphics, tmux passthrough)
                    // printed their payload as text garbage.
                    // Swallow through ST (ESC \\) or BEL.
                    int end2 = s.indexOf("\u001B\\", i + 2);
                    int endB = s.indexOf(0x07, i + 2);
                    int cut = end2 >= 0 && (endB < 0 || end2 < endB)
                            ? end2 + 2
                            : endB >= 0 ? endB + 1 : -1;
                    if (cut < 0) { ansiPending = s.substring(i); return; }
                    i = cut;
                    continue;
                } else if (next >= 0x20 && next <= 0x2F) {
                    // vc375: intermediate sequences like ESC ( B
                    // (charset, ncurses) left the final byte
                    // printed. Consume intermediates + final.
                    int j = i + 1;
                    while (j < s.length() && s.charAt(j) >= 0x20
                            && s.charAt(j) <= 0x2F) j++;
                    if (j >= s.length()) {
                        ansiPending = s.substring(i);
                        return;
                    }
                    i = j + 1;
                    continue;
                } else {
                    // vc375: single-char ESC functions.
                    if (next == 'M') moveLines(-1);
                    else if (next == 'D') moveLines(1);
                    else if (next == 'E') {
                        moveLines(1);
                        carriageReturn();
                    } else if (next == '7') {
                        savedCursor375 = outputCursor;
                    } else if (next == '8') {
                        outputCursor = savedCursor375;
                    } else if (next == 'c') {
                        resetAnsi();
                        osc8Url = null;
                    }
                    i += 2;
                    continue;
                }
            } else if (c == '\r') {
                flushRun(run);
                if (i + 1 < s.length() && s.charAt(i + 1) == '\n') {
                    writeRun("\n");
                    i += 2;
                } else {
                    carriageReturn();
                    i++;
                }
                continue;
            } else if (c == '\b') {
                flushRun(run);
                backspace();
                i++;
                continue;
            } else if (c == 0x07) {
                i++;
                continue;
            }
            run.append(c);
            i++;
        }
        flushRun(run);
    }

    private String osc8Url;
    private void handleOsc(String osc) {
        try {
            String body = osc.replace("\u0007", "").replace("\u001B\\", "");
            if (body.startsWith("52;")) {
                String[] parts = body.split(";", 3);
                if (parts.length == 3 && !parts[2].equals("?")
                        && parts[2].length() <= 140000) {
                    byte[] raw = android.util.Base64.decode(parts[2],
                            android.util.Base64.DEFAULT);
                    if (raw.length <= 100000) {
                        String text = new String(raw,
                                java.nio.charset.StandardCharsets.UTF_8);
                        if (Ui.copyToClipboard(getContext(),
                                "PyNova", text)) {
                            Ui.notice(getContext(), "已复制到剪贴板");
                        }
                    }
                }
            } else if (body.startsWith("8;")) {
                String[] parts = body.split(";", 3);
                osc8Url = parts.length == 3 && !parts[2].isEmpty()
                        ? parts[2] : null;
            }
        } catch (Throwable ignored) {}
    }
    private void flushRun(StringBuilder run) {
        if (run.length() == 0) return;
        // Append fast path without the toString() copy (293
        // hot-path): a plain print flood is one run of up to
        // 64k chars; copying it to a String and then again
        // into the Editable doubled the memcpy per flush.
        // Editable.insert takes the CharSequence directly.
        // The tab scan replaces writeRun's indexOf check.
        if (outputCursor < 0 && ansiFg == -1 && ansiBg == -1
                && !ansiBold && !ansiUnderline && !ansiItalic375
                && !ansiStrike375 && !ansiReverse375
                && osc8Url == null) {
            boolean hasTab = false;
            for (int i = 0; i < run.length(); i++) {
                if (run.charAt(i) == '\t') { hasTab = true; break; }
            }
            if (!hasTab) {
                Editable e = getText();
                e.insert(inputStart, run);
                inputStart += run.length();
                run.setLength(0);
                return;
            }
        }
        writeRun(run.toString());
        run.setLength(0);
    }

    private int cursor() {
        return outputCursor >= 0 ? Math.min(outputCursor, inputStart) : inputStart;
    }

    private void carriageReturn() {
        Editable e = getText();
        int at = cursor();
        int lineStart = at;
        while (lineStart > 0 && e.charAt(lineStart - 1) != '\n') lineStart--;
        outputCursor = lineStart;
    }

    private void backspace() {
        int at = cursor();
        if (at > 0 && getText().charAt(at - 1) != '\n') outputCursor = at - 1;
    }

    /** Write text at the output cursor, overwriting like a terminal. */
    private void writeRun(String s) {
        Editable e = getText();
        // Append fast path (288 hot-path): cursor parked at
        // inputStart (plain print flood), no tab expansion
        // and no active ANSI/OSC8 spans -- the per-line loop
        // below then inserts every line segment separately,
        // and each Editable insert re-runs span maintenance
        // + layout invalidation (thousands per 64k chunk).
        // One insert of the whole run is byte-identical:
        // traced through the loop, every segment and newline
        // lands verbatim at the old inputStart in order.
        if (outputCursor < 0 && s.indexOf('\t') < 0
                && ansiFg == -1 && ansiBg == -1
                && !ansiBold && !ansiUnderline && !ansiItalic375
                && !ansiStrike375 && !ansiReverse375
                && osc8Url == null) {
            e.insert(inputStart, s);
            inputStart += s.length();
            return;
        }
        int at = cursor();
        int pos = 0;
        while (pos < s.length()) {
            int nl = s.indexOf('\n', pos);
            String segment = nl >= 0 ? s.substring(pos, nl) : s.substring(pos);
            segment = expandTabs(segment, columnOf(at));
            if (!segment.isEmpty()) {
                int lineEnd = at;
                while (lineEnd < inputStart && e.charAt(lineEnd) != '\n') lineEnd++;
                int overwrite = Math.min(segment.length(), lineEnd - at);
                if (overwrite > 0) {
                    clearSpans(at, at + overwrite);
                    e.replace(at, at + overwrite, segment.substring(0, overwrite));
                    applyAnsiSpans(at, at + overwrite);
                    at += overwrite;
                }
                if (segment.length() > overwrite) {
                    String rest = segment.substring(overwrite);
                    e.insert(at, rest);
                    inputStart += rest.length();
                    applyAnsiSpans(at, at + rest.length());
                    at += rest.length();
                }
            }
            if (nl >= 0) {
                // Move to end of this line, then newline.
                while (at < inputStart && e.charAt(at) != '\n') at++;
                if (at < inputStart) {
                    at++;
                } else {
                    e.insert(at, "\n");
                    inputStart++;
                    at++;
                }
                pos = nl + 1;
            } else {
                break;
            }
        }
        outputCursor = at >= inputStart ? -1 : at;
    }

    private int columnOf(int at) {
        Editable e = getText();
        int col = 0;
        int i = at;
        while (i > 0 && e.charAt(i - 1) != '\n') {
            i--;
            col += e.charAt(i) > 0x2E7F ? 2 : 1;
        }
        return col;
    }

    /** Expand \t to the next multiple-of-8 tab stop (CJK counts double). */
    static String expandTabs(String segment, int startCol) {
        if (segment.indexOf('\t') < 0) return segment;
        StringBuilder out = new StringBuilder();
        int col = startCol;
        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            if (c == '\t') {
                int spaces = 8 - (col % 8);
                for (int n = 0; n < spaces; n++) out.append(' ');
                col += spaces;
            } else {
                out.append(c);
                col += c > 0x2E7F ? 2 : 1;
            }
        }
        return out.toString();
    }

    private void clearSpans(int start, int end) {
        Editable e = getText();
        for (Object span : e.getSpans(start, end, Object.class)) {
            if (span instanceof ForegroundColorSpan || span instanceof BackgroundColorSpan
                    || span instanceof StyleSpan || span instanceof UnderlineSpan
                    || span instanceof StrikethroughSpan
                    || span instanceof URLSpan) {
                // Only drop spans fully inside the overwritten range; the
                // current-input echo spans live after inputStart anyway.
                if (e.getSpanStart(span) >= start && e.getSpanEnd(span) <= end) {
                    e.removeSpan(span);
                }
            }
        }
    }

    private void applyAnsiSpans(int start, int end) {
        if (end <= start) return;
        Editable e = getText();
        if (ansiReverse375) {
            // vc375: SGR 7 -- swap fg/bg, defaults included.
            int fg = ansiBg != -1 ? ansiBg
                    : (lightTheme ? 0xFFFFFFFF : 0xFF14181F);
            int bg = ansiFg != -1 ? ansiFg
                    : (lightTheme ? 0xFF1B2430 : 0xFFE8EDF4);
            e.setSpan(new ForegroundColorSpan(fg), start, end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            e.setSpan(new BackgroundColorSpan(bg), start, end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        } else if (ansiFg != -1) {
            // Paired fg/bg: adapt only when no explicit bg, else the
            // pair was chosen together and adapting fg alone can
            // collapse it into the bg. Dim is computed here, never
            // written back into ansiFg (repeated SGR compounded it).
            int fg = ansiBg != -1 ? ansiFg : adaptColor(ansiFg);
            if (ansiDim) fg = blend(fg, lightTheme ? 0xFFFFFFFF : 0xFF14181F, 0.45f);
            e.setSpan(new ForegroundColorSpan(fg), start, end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (ansiBg != -1 && !ansiReverse375) {
            e.setSpan(new BackgroundColorSpan(ansiBg), start, end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (ansiBold) {
            e.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), start, end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (ansiUnderline) {
            e.setSpan(new UnderlineSpan(), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (ansiItalic375) {
            e.setSpan(new StyleSpan(android.graphics.Typeface.ITALIC),
                    start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (ansiStrike375) {
            e.setSpan(new StrikethroughSpan(), start, end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (osc8Url != null && (osc8Url.startsWith("https://")
                || osc8Url.startsWith("http://")
                || osc8Url.startsWith("mailto:"))) {
            e.setSpan(new URLSpan(osc8Url), start, end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            e.setSpan(new UnderlineSpan(), start, end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (ansiFg == -1) {
                e.setSpan(new ForegroundColorSpan(Ui.BLUE), start, end,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
    }

    // Reused CSI param buffer (289 hot-path): progress bars
    // emit a CSI per refresh and handleCsi split(";") +
    // allocated a capturing lambda for every one. Params are
    // parsed in place; empty token = 0, unparseable token =
    // CSI_BAD (SGR skips it, other commands read it as 0,
    // exactly the old split/parseInt behaviour, including
    // split dropping trailing empty tokens).
    private static final int CSI_BAD = Integer.MIN_VALUE;
    private int[] csiParams = new int[8];

    // Params parsed in place in the stream chunk (293
    // hot-path): handleCsi used to substring the parameter
    // bytes out first, one copy per CSI -- progress bars
    // emit one per refresh.
    private int parseCsiParams(String params, int from, int to) {
        int count = 0;
        int kept = 0;
        int start = from;
        int len = to;
        if (len <= from) return 0;
        while (true) {
            int semi = params.indexOf(';', start);
            if (semi >= len) semi = -1;
            int end = semi < 0 ? len : semi;
            if (count == csiParams.length) {
                csiParams = java.util.Arrays.copyOf(
                        csiParams, count * 2);
            }
            csiParams[count++] = parseCsiToken(params, start, end);
            // String.split(";") drops trailing empty tokens
            // (a literal "0" token is kept).
            if (end > start) kept = count;
            if (semi < 0) break;
            start = semi + 1;
        }
        return kept;
    }

    private static int parseCsiToken(String s, int a, int b) {
        if (a >= b) return 0;
        int i = a;
        boolean neg = false;
        if (s.charAt(i) == '+' || s.charAt(i) == '-') {
            neg = s.charAt(i) == '-';
            i++;
            if (i >= b) return CSI_BAD;
        }
        long v = 0;
        for (; i < b; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return CSI_BAD;
            v = v * 10 + (c - '0');
            if (v > 2147483648L) return CSI_BAD;
        }
        long signed = neg ? -v : v;
        if (signed > Integer.MAX_VALUE
                || signed < Integer.MIN_VALUE) return CSI_BAD;
        return (int) signed;
    }

    private int csiParam(int count, int idx) {
        if (idx >= count) return 0;
        int v = csiParams[idx];
        return v == CSI_BAD ? 0 : v;
    }

    /** vc375: private-marker CSI (ESC [ > 4;2 m, ESC [ ? 25 l)
     *  must be ignored whole -- parsing its params applied
     *  the trailing 2 as SGR dim. */
    static boolean isPrivateCsi375(String s, int from, int to) {
        if (from >= to) return false;
        char c = s.charAt(from);
        return c == '<' || c == '=' || c == '>' || c == '?';
    }

    /** vc375: colon-form SGR (ITU T.416) expanded to the
     *  semicolon form applySgr understands:
     *  38:2::r:g:b -> 38,2,r,g,b; 38:5:n -> 38,5,n;
     *  4:3 -> 4; 58:... (underline colour) dropped. */
    static int[] expandSgr375(String params) {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        for (String group : params.split(";", -1)) {
            if (group.isEmpty()) { out.add(0); continue; }
            if (group.indexOf(':') < 0) {
                out.add(parseCsiToken(group, 0, group.length()));
                continue;
            }
            String[] parts = group.split(":", -1);
            int head = parseCsiToken(parts[0], 0, parts[0].length());
            if (head == 58) continue;
            if ((head == 38 || head == 48) && parts.length >= 3) {
                int mode = parseCsiToken(parts[1], 0,
                        parts[1].length());
                out.add(head);
                out.add(mode);
                if (mode == 5) {
                    out.add(parseCsiToken(parts[2], 0,
                            parts[2].length()));
                } else if (mode == 2) {
                    // 38:2::r:g:b has an empty colour-space id;
                    // 38:2:r:g:b does not.
                    int base = parts.length >= 6 ? 3 : 2;
                    for (int k = 0; k < 3; k++) {
                        int idx = base + k;
                        out.add(idx < parts.length
                                ? parseCsiToken(parts[idx], 0,
                                        parts[idx].length())
                                : 0);
                    }
                }
            } else {
                out.add(head);
            }
        }
        int[] r = new int[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }

    private void handleCsi(String params, int from, int to,
            char cmd) {
        if (isPrivateCsi375(params, from, to)) return;
        if (cmd == 'm' && params.indexOf(':', from) >= 0
                && params.indexOf(':', from) < to) {
            int[] codes = expandSgr375(params.substring(from, to));
            if (codes.length > csiParams.length) {
                csiParams = java.util.Arrays.copyOf(csiParams,
                        codes.length);
            }
            System.arraycopy(codes, 0, csiParams, 0, codes.length);
            applySgr(codes.length);
            return;
        }
        int partCount = parseCsiParams(params, from, to);
        switch (cmd) {
            case 'm':
                applySgr(partCount);
                break;
            case 'K': {
                int mode = csiParam(partCount, 0);
                Editable e = getText();
                int at = cursor();
                int lineStart = at;
                while (lineStart > 0 && e.charAt(lineStart - 1) != '\n') lineStart--;
                int lineEnd = at;
                while (lineEnd < inputStart && e.charAt(lineEnd) != '\n') lineEnd++;
                if (mode == 0 && lineEnd > at) {
                    e.delete(at, lineEnd);
                    inputStart -= lineEnd - at;
                } else if (mode == 1 && at > lineStart) {
                    e.delete(lineStart, at);
                    inputStart -= at - lineStart;
                    outputCursor = lineStart;
                } else if (mode == 2 && lineEnd > lineStart) {
                    e.delete(lineStart, lineEnd);
                    inputStart -= lineEnd - lineStart;
                    outputCursor = lineStart;
                }
                break;
            }
            case 'J': {
                if (csiParam(partCount, 0) >= 2) {
                    Editable e = getText();
                    e.delete(0, inputStart);
                    inputStart = 0;
                    outputCursor = -1;
                }
                break;
            }
            case 'A': moveLines(-Math.max(1, csiParam(partCount, 0))); break;
            case 'B': moveLines(Math.max(1, csiParam(partCount, 0))); break;
            // vc366: C/D/G used to clamp only to the whole
            // output, so CSI D/G could park the cursor on a
            // previous line and the next write overwrote
            // history a real terminal would never touch.
            case 'C': {
                Editable e = getText();
                int at = cursor();
                int lineEnd = at;
                while (lineEnd < inputStart && e.charAt(lineEnd) != '\n') lineEnd++;
                outputCursor = Math.min(lineEnd, at + Math.max(1, csiParam(partCount, 0)));
                break;
            }
            case 'D': {
                Editable e = getText();
                int at = cursor();
                int lineStart = at;
                while (lineStart > 0 && e.charAt(lineStart - 1) != '\n') lineStart--;
                outputCursor = Math.max(lineStart, at - Math.max(1, csiParam(partCount, 0)));
                break;
            }
            case 'G': {
                Editable e = getText();
                int at = cursor();
                int lineStart = at;
                while (lineStart > 0 && e.charAt(lineStart - 1) != '\n') lineStart--;
                int lineEnd = at;
                while (lineEnd < inputStart && e.charAt(lineEnd) != '\n') lineEnd++;
                outputCursor = Math.min(lineEnd, lineStart + Math.max(0, csiParam(partCount, 0) - 1));
                break;
            }
            case 'H':
            case 'f':
                outputCursor = 0;
                break;
            default:
                break;
        }
    }

    private void moveLines(int delta) {
        Editable e = getText();
        int at = cursor();
        int lineStart = at;
        while (lineStart > 0 && e.charAt(lineStart - 1) != '\n') lineStart--;
        int col = at - lineStart;
        int target = lineStart;
        if (delta < 0) {
            for (int n = 0; n < -delta && target > 0; n++) {
                target--;
                while (target > 0 && e.charAt(target - 1) != '\n') target--;
            }
        } else {
            for (int n = 0; n < delta; n++) {
                while (target < inputStart && e.charAt(target) != '\n') target++;
                if (target < inputStart) target++;
            }
        }
        int lineEnd = target;
        while (lineEnd < inputStart && e.charAt(lineEnd) != '\n') lineEnd++;
        outputCursor = Math.min(target + col, lineEnd);
    }

    private void applySgr(int partCount) {
        if (partCount == 0) {
            resetAnsi();
            return;
        }
        for (int i = 0; i < partCount; i++) {
            int code = csiParams[i];
            if (code == CSI_BAD) continue;
            if (code == 0) resetAnsi();
            else if (code == 1) ansiBold = true;
            else if (code == 2) ansiDim = true;
            else if (code == 3) ansiItalic375 = true;
            else if (code == 4) ansiUnderline = true;
            else if (code == 7) ansiReverse375 = true;
            else if (code == 9) ansiStrike375 = true;
            else if (code == 22) { ansiBold = false; ansiDim = false; }
            else if (code == 23) ansiItalic375 = false;
            else if (code == 24) ansiUnderline = false;
            else if (code == 27) ansiReverse375 = false;
            else if (code == 29) ansiStrike375 = false;
            else if (code >= 30 && code <= 37) ansiFg = PALETTE[code - 30];
            else if (code == 39) ansiFg = -1;
            else if (code >= 40 && code <= 47) ansiBg = PALETTE[code - 40];
            else if (code == 49) ansiBg = -1;
            else if (code >= 90 && code <= 97) ansiFg = PALETTE[code - 90 + 8];
            else if (code >= 100 && code <= 107) ansiBg = PALETTE[code - 100 + 8];
            else if ((code == 38 || code == 48) && i + 1 < partCount) {
                int mode = csiParam(partCount, i + 1);
                if (mode == 5 && i + 2 < partCount) {
                    int color = color256(csiParam(partCount, i + 2));
                    if (code == 38) ansiFg = color; else ansiBg = color;
                    i += 2;
                } else if (mode == 2 && i + 4 < partCount) {
                    int color = 0xFF000000 | (clamp255(csiParam(partCount, i + 2)) << 16)
                            | (clamp255(csiParam(partCount, i + 3)) << 8)
                            | clamp255(csiParam(partCount, i + 4));
                    if (code == 38) ansiFg = color; else ansiBg = color;
                    i += 4;
                }
            }
        }
    }

    private void resetAnsi() {
        ansiFg = -1;
        ansiBg = -1;
        ansiBold = false;
        ansiDim = false;
        ansiUnderline = false;
        ansiItalic375 = false;
        ansiStrike375 = false;
        ansiReverse375 = false;
    }

    private static int clamp255(int v) { return Math.max(0, Math.min(255, v)); }

    private static final int[] PALETTE = {
            0xFF3A4452, 0xFFE5484D, 0xFF2FBF71, 0xFFF5C542,
            0xFF4C8DFF, 0xFFC792EA, 0xFF3EC6C6, 0xFFE8EDF4,
            0xFF7A8799, 0xFFFF7A72, 0xFF6FE3B4, 0xFFFFE08A,
            0xFFC9B37E, 0xFFE0B0FF, 0xFF7FE7E7, 0xFFFFFFFF
    };

    private static int color256(int n) {
        n = Math.max(0, Math.min(255, n));
        if (n < 16) return PALETTE[n];
        if (n >= 232) {
            int v = 8 + (n - 232) * 10;
            return 0xFF000000 | (v << 16) | (v << 8) | v;
        }
        int c = n - 16;
        int r = c / 36, g = (c % 36) / 6, b = c % 6;
        // No capturing lambda per 256-colour SGR (289).
        return 0xFF000000 | (cube(r) << 16) | (cube(g) << 8) | cube(b);
    }

    private static int cube(int v) { return v == 0 ? 0 : 55 + v * 40; }

    private static double luminance(int color) {
        double r = ((color >> 16) & 0xFF) / 255.0;
        double g = ((color >> 8) & 0xFF) / 255.0;
        double b = (color & 0xFF) / 255.0;
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static int blend(int color, int other, float t) {
        int r = (int) (((color >> 16) & 0xFF) * (1 - t) + ((other >> 16) & 0xFF) * t);
        int g = (int) (((color >> 8) & 0xFF) * (1 - t) + ((other >> 8) & 0xFF) * t);
        int b = (int) ((color & 0xFF) * (1 - t) + (other & 0xFF) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** Keep ANSI colors readable on the opposite theme. */
    private int adaptColor(int color) {
        double lum = luminance(color);
        if (lightTheme && lum > 0.62) return blend(color, 0xFF1B2430, 0.55f);
        if (!lightTheme && lum < 0.08) return blend(color, 0xFFFFFFFF, 0.45f);
        return color;
    }

    /** Keep very long sessions bounded; drop oldest whole lines. */
    private void trimHistory() {
        Editable e = getText();
        if (e.length() <= MAX_HISTORY_CHARS) return;
        int cut = e.length() - 131072; // hysteresis: trim to low water
        while (cut < e.length() && e.charAt(cut) != '\n') cut++;
        if (cut >= inputStart) return;
        e.delete(0, cut + 1);
        inputStart -= cut + 1;
        if (outputCursor >= 0) outputCursor = Math.max(0, outputCursor - cut - 1);
    }

    public String getAllText() {
        while (pendingLength() > 0 || droppedOutputChars > 0) {
            flushOutput();
        }
        return getText().toString();
    }
    public void flushAllOutput() {
        while (pendingLength() > 0 || droppedOutputChars > 0) {
            flushOutput();
        }
    }

    /** Insert text at the cursor inside the current input line (paste/TAB). */
    public void insertAtInput(String s) {
        if (s == null || s.isEmpty()) return;
        if (!inputEnabled) {
            Ui.toast(getContext(), "现在不能输入");
            return;
        }
        exitSelectMode();
        int at = Math.max(inputStart, Math.min(getSelectionStart(), getText().length()));
        int end = Math.max(at, Math.min(getSelectionEnd(), getText().length()));
        getText().replace(at, end, s);
        setSelection(at + s.length());
        if (s.indexOf('\n') >= 0) processNewlines();
        colorizeCurrent();
    }

    /** Bottom keys bar: move cursor inside the current input line. */
    public void moveInputCursor(int delta) {
        exitSelectMode();
        int len374 = getText().length();
        int at = Math.max(inputStart,
                Math.min(len374, getSelectionStart() + delta));
        // vc374: step over a whole surrogate pair.
        if (delta < 0 && at > inputStart && at < len374
                && Character.isLowSurrogate(getText().charAt(at))
                && Character.isHighSurrogate(
                        getText().charAt(at - 1))) {
            at--;
        } else if (delta > 0 && at > inputStart && at < len374
                && Character.isLowSurrogate(getText().charAt(at))
                && Character.isHighSurrogate(
                        getText().charAt(at - 1))) {
            at++;
        }
        setSelection(at);
        focusAndShowKeyboard();
    }

    public void inputCursorHome() {
        exitSelectMode();
        setSelection(Math.min(inputStart, getText().length()));
        focusAndShowKeyboard();
    }

    public void inputCursorEnd() {
        exitSelectMode();
        setSelection(getText().length());
        focusAndShowKeyboard();
    }

    public void pasteFromClipboard() {
        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                getContext().getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null && cm.hasPrimaryClip()
                && cm.getPrimaryClip().getItemCount() > 0) {
            CharSequence t = cm.getPrimaryClip().getItemAt(0).coerceToText(getContext());
            if (t != null && t.length() > 0) {
                insertAtInput(t.toString());
                focusAndShowKeyboard();
                return;
            }
        }
        Ui.toast(getContext(), "剪贴板是空的");
    }

    public void copySelection() {
        int a = Math.max(0, getSelectionStart());
        int b = Math.max(a, Math.min(getSelectionEnd(), getText().length()));
        if (b <= a) return;
        String text = getText().subSequence(a, b).toString();
        // vc374: silent truncation claimed a full copy.
        boolean cut374 = text.length() > 100000;
        if (cut374) {
            text = text.substring(text.length() - 100000);
        }
        if (!Ui.copyToClipboard(getContext(), "PyNova 输出", text)) {
            Ui.toast(getContext(), "复制失败，内容过长");
            return;
        }
        // 复制后自动取消选中：退出选择模式、手柄消失，不弹键盘。
        selectMode = false;
        dragHandle = 0;
        try { setSelection(getText().length()); } catch (Exception ignored) {}
        invalidate();
        Ui.toast(getContext(), cut374
                ? "选中过长，已复制最后 10 万字" : "已复制选中文字");
    }

    public void copyAll() {
        String text = getAllText();
        boolean cut = text.length() > 100000;
        if (cut) text = text.substring(text.length() - 100000);
        if (Ui.copyToClipboard(getContext(), "PyNova 输出", text)) {
            Ui.toast(getContext(),
                    cut ? "内容过长，已复制最后 10 万字" : "已全部复制");
        } else {
            Ui.toast(getContext(), "复制失败，内容过长");
        }
    }

    public void clearOutput() {
        pendingOutput.setLength(0);
        pendingHead = 0;
        // vc374: dropped-count marker / half ANSI sequence /
        // colour + link state survived the clear and leaked
        // into the next output.
        droppedOutputChars = 0;
        ansiPending = "";
        osc8Url = null;
        outputCursor = -1;
        resetAnsi();
        String cur = getCurrentInput();
        internal = true;
        setText("");
        inputStart = 0;
        curColorSpan = null;
        curStyleSpan = null;
        internal = false;
        if (!cur.isEmpty()) {
            internal = true;
            getText().insert(0, cur);
            internal = false;
        }
        setSelection(getText().length());
        colorizeCurrent();
    }

    /** Long-press "选择文字": select the word under the finger, handles
     *  show and stay. EditText is natively selectable; toggling
     *  setTextIsSelectable recreated the Editor and killed the
     *  selection (the "flash and vanish" bug), so it is never touched.
     *  While selectMode is on, output flushes, snapshots and auto-focus
     *  must not scroll, refocus or collapse the selection. */
    public void enterSelectMode() {
        selectWordAt(lastTouchX, lastTouchY);
    }

    /** Select the word at a touch point; custom handles (drawn in
     *  onDraw, dragged in onTouchEvent) let the user expand/shrink
     *  freely — programmatic setSelection alone shows no handles. */
    private void selectWordAt(float x, float y) {
        flushOutput();
        selectMode = true;
        hideKeyboard();
        setFocusable(true);
        setFocusableInTouchMode(true);
        requestFocus();
        int offset = getOffsetForPosition(x, y);
        Editable e = getText();
        int start = Math.max(0, Math.min(offset, e.length()));
        int end = start;
        while (start > 0 && !Character.isWhitespace(e.charAt(start - 1))) start--;
        while (end < e.length() && !Character.isWhitespace(e.charAt(end))) end++;
        if (end <= start) {
            start = 0;
            end = e.length();
        }
        final int selStart = start;
        final int selEnd = end;
        try { setSelection(selStart, selEnd); } catch (Exception ignored) {}
        // Re-assert next frame: menu dismissal / focus changes used to
        // collapse the fresh selection before the handles settled.
        post(() -> {
            if (selectMode && getSelectionStart() == getSelectionEnd()
                    && selEnd > selStart && selEnd <= getText().length()) {
                try { setSelection(selStart, selEnd); } catch (Exception ignored) {}
            }
        });
    }

    public void exitSelectMode() {
        if (!selectMode) return;
        selectMode = false;
        setFocusable(true);
        setFocusableInTouchMode(true);
        setClickable(true);
        setLongClickable(true);
        if (inputEnabled) {
            requestFocus();
            setSelection(getText().length());
            InputMethodManager imm = (InputMethodManager)
                    getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.restartInput(this);
                imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT);
            }
        }
    }

    public boolean isSelectMode() { return selectMode; }

    private float downX;
    private float downY;
    private final float[] handleA = new float[2];
    private final float[] handleB = new float[2];
    private final android.graphics.Paint handlePaint =
            new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

    private float[] handlePos(int offset) {
        return handlePos(offset, handleA);
    }

    private float[] handlePos(int offset, float[] out) {
        android.text.Layout layout = getLayout();
        if (layout == null) return null;
        int safe = Math.max(0, Math.min(offset, getText().length()));
        int line = layout.getLineForOffset(safe);
        out[0] = layout.getPrimaryHorizontal(safe) + getPaddingLeft()
                - getScrollX();
        out[1] = layout.getLineBottom(line) + getPaddingTop() - getScrollY();
        return out;
    }

    @Override
    protected void onDraw(android.graphics.Canvas canvas) {
        super.onDraw(canvas);
        if (!selectMode) return;
        int a = getSelectionStart();
        int b = getSelectionEnd();
        if (a < 0 || b <= a) return;
        handlePaint.setColor(0xFFA18B4E);
        float r = handleRadiusPx;
        float one = handleOnePx;
        float six = handleSixPx;
        float[] pos = handlePos(a, handleA);
        if (pos != null) {
            canvas.drawCircle(pos[0], pos[1] + r * 0.6f, r, handlePaint);
            canvas.drawRect(pos[0] - one, pos[1] - six,
                    pos[0] + one, pos[1] + r * 0.6f, handlePaint);
        }
        pos = handlePos(b, handleB);
        if (pos != null) {
            canvas.drawCircle(pos[0], pos[1] + r * 0.6f, r, handlePaint);
            canvas.drawRect(pos[0] - one, pos[1] - six,
                    pos[0] + one, pos[1] + r * 0.6f, handlePaint);
        }
    }

    @Override public boolean performClick() { return super.performClick(); }

    @Override
    public boolean onTouchEvent(android.view.MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == android.view.MotionEvent.ACTION_DOWN) {
            lastTouchX = ev.getX();
            lastTouchY = ev.getY();
            downX = ev.getX();
            downY = ev.getY();
            if (selectMode && getSelectionEnd() > getSelectionStart()) {
                // Pick the NEAREST handle: with a short selection both
                // handles sit inside one 36dp tolerance box, and
                // checking start first made the right handle grab the
                // start handle every time (right handle "stuck").
                float tol = handleTolPx;
                float r = handleRadiusPx;
                float[] ps = handlePos(getSelectionStart(), handleA);
                float[] pe = handlePos(getSelectionEnd(), handleB);
                double ds = Double.MAX_VALUE;
                double de = Double.MAX_VALUE;
                if (ps != null) {
                    ds = Math.hypot(ev.getX() - ps[0],
                            ev.getY() - (ps[1] + r * 0.6f));
                }
                if (pe != null) {
                    de = Math.hypot(ev.getX() - pe[0],
                            ev.getY() - (pe[1] + r * 0.6f));
                }
                if (Math.min(ds, de) < tol) {
                    dragHandle = ds <= de ? 1 : 2;
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    return true;
                }
            }
            if (inputEnabled && !selectMode) {
                post(() -> { if (!selectMode) focusAndShowKeyboard(); });
            }
        } else if (action == android.view.MotionEvent.ACTION_MOVE
                && dragHandle != 0) {
            int offset = getOffsetForPosition(ev.getX(),
                    ev.getY() - dragLiftPx);
            offset = Math.max(0, Math.min(offset, getText().length()));
            int a = getSelectionStart();
            int b = getSelectionEnd();
            if (dragHandle == 1) a = Math.min(offset, b - 1);
            else b = Math.max(offset, a + 1);
            try { setSelection(a, b); } catch (Exception ignored) {}
            invalidate();
            return true;
        } else if (action == android.view.MotionEvent.ACTION_UP
                || action == android.view.MotionEvent.ACTION_CANCEL) {
            if (dragHandle != 0) {
                dragHandle = 0;
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
                return true;
            }
            if (!selectMode && action == android.view.MotionEvent.ACTION_UP) {
                float slop = tapSlopPx;
                if (Math.abs(ev.getX() - downX) < slop
                        && Math.abs(ev.getY() - downY) < slop) {
                    int offset = getOffsetForPosition(ev.getX(), ev.getY());
                    if (offset >= 0 && offset < inputStart) {
                        URLSpan[] links = getText().getSpans(offset, offset + 1,
                                URLSpan.class);
                        if (links.length > 0) {
                            try {
                                android.content.Intent it =
                                    new android.content.Intent(
                                        android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse(links[0].getURL()));
                                it.addFlags(android.content.Intent
                                        .FLAG_ACTIVITY_NEW_TASK);
                                getContext().startActivity(it);
                                performClick();
                                return true;
                            } catch (Throwable ignored) {}
                        }
                    }
                }
            }
            if (selectMode) {
                float slop = tapSlopPx;
                boolean tap = Math.abs(ev.getX() - downX) < slop
                        && Math.abs(ev.getY() - downY) < slop;
                if (tap) {
                    int offset = getOffsetForPosition(ev.getX(), ev.getY());
                    int start = getSelectionStart();
                    int end = getSelectionEnd();
                    // Tap elsewhere reselects the word there; tap on
                    // the selection keeps it.
                    if (offset < start || offset > end) {
                        selectWordAt(ev.getX(), ev.getY());
                        return true;
                    }
                }
            }
        }
        return super.onTouchEvent(ev);
    }

    public void clearAll() {
        pendingOutput.setLength(0);
        pendingHead = 0;
        ansiPending = "";
        outputCursor = -1;
        resetAnsi();
        internal = true;
        setText("");
        inputStart = 0;
        curColorSpan = null;
        curStyleSpan = null;
        internal = false;
    }

    public String getCurrentInput() {
        Editable e = getText();
        int start = Math.min(inputStart, e.length());
        return e.subSequence(start, e.length()).toString();
    }

    public void replaceCurrentInput(String s) {
        internal = true;
        Editable e = getText();
        e.replace(Math.min(inputStart, e.length()), e.length(), s);
        internal = false;
        setSelection(getText().length());
        colorizeCurrent();
        scrollToBottom();
    }

    /** Echo a command as if typed and submit it (quick-command buttons). */
    public void typeAndSubmit(String cmd) {
        if (!inputEnabled) return;
        replaceCurrentInput(cmd);
        internal = false;
        getText().insert(getText().length(), "\n");
        processNewlines();
    }

    public void focusAndShowKeyboard() {
        if (!inputEnabled || selectMode) return;
        setFocusable(true);
        setFocusableInTouchMode(true);
        requestFocus();
        try { setSelection(getText().length()); } catch (Exception ignored) {}
        scrollToBottom();
        InputMethodManager imm = (InputMethodManager)
                getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.restartInput(this);
            imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT);
            // Keyboard can be dropped after backgrounding; retry once.
            postDelayed(() -> {
                if (inputEnabled && hasFocus()) {
                    InputMethodManager m = (InputMethodManager)
                            getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (m != null) m.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT);
                }
            }, 250);
        }
    }

    public void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager)
                getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(getWindowToken(), 0);
    }

    private boolean scrollBottomQueued;
    private final Runnable scrollBottomTask = () -> {
        scrollBottomQueued = false;
        if (selectMode) return;
        if (getLayout() != null) {
            int max = getLayout().getHeight() - (getHeight() - getPaddingTop() - getPaddingBottom());
            scrollTo(0, Math.max(0, max));
        }
        bringPointIntoView(getText().length());
    };

    public void scrollToBottom() {
        if (selectMode) return;
        // Coalesce (290 hot-path): flushOutput calls this every
        // 16-80ms during output floods and each call queued a
        // runnable whose bringPointIntoView forces a layout
        // pass; one queued scroll to the then-current bottom
        // covers every flush that lands before it runs.
        if (scrollBottomQueued) return;
        scrollBottomQueued = true;
        post(scrollBottomTask);
    }

    private int curColorValue;
    private boolean curColorValid;

    private void colorizeCurrent() {
        Editable e = getText();
        int start = Math.min(inputStart, e.length());
        // Exact-span fast path (292 hot-path): this runs per
        // keystroke and per output flush, and removeSpan +
        // new span + setSpan churned the span table (and
        // invalidated the layout) even when the current-line
        // span already covered exactly [start, length) in
        // the current colour. A style span still forces the
        // full path, as before.
        if (curStyleSpan == null && curColorValid
                && curColorValue == inputColor
                && ((curColorSpan == null && e.length() <= start)
                        || (curColorSpan != null
                                && e.getSpanStart(curColorSpan)
                                        == start
                                && e.getSpanEnd(curColorSpan)
                                        == e.length()))) {
            return;
        }
        if (curColorSpan != null) e.removeSpan(curColorSpan);
        if (curStyleSpan != null) e.removeSpan(curStyleSpan);
        curColorSpan = null;
        curStyleSpan = null;
        curColorValue = inputColor;
        curColorValid = true;
        if (e.length() > start) {
            curColorSpan = new ForegroundColorSpan(inputColor);
            e.setSpan(curColorSpan, start, e.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private void colorizeRange(int start, int end) {
        if (end <= start) return;
        Editable e = getText();
        e.setSpan(new ForegroundColorSpan(inputColor), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private boolean isComposing() {
        return BaseInputConnection.getComposingSpanStart(getText()) != -1;
    }

    private void processNewlines() {
        if (isComposing()) return;
        while (true) {
            Editable e = getText();
            int nl = -1;
            for (int i = Math.min(inputStart, e.length()); i < e.length(); i++) {
                if (e.charAt(i) == '\n') { nl = i; break; }
            }
            if (nl < 0) break;
            String line = e.subSequence(inputStart, nl).toString();
            if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
            // Freeze the submitted line's echo color, drop current-line spans.
            if (curColorSpan != null) e.removeSpan(curColorSpan);
            if (curStyleSpan != null) e.removeSpan(curStyleSpan);
            curColorSpan = null;
            curStyleSpan = null;
            colorizeRange(inputStart, nl);
            inputStart = nl + 1;
            if (listener != null) listener.onLine(line);
        }
        if (inputEnabled && !selectMode) setSelection(getText().length());
        colorizeCurrent();
        scrollToBottom();
    }

    private final TextWatcher watcher = new TextWatcher() {
        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            if (internal) return;
            // Only edits that can touch history need the rollback
            // snapshot; copying up to 350k chars + spans on every
            // keystroke in the input area made typing lag grow
            // with output history.
            beforeSnapshot = (!inputEnabled || start < inputStart)
                    ? new android.text.SpannableString(s) : null;
            beforeSelStart = getSelectionStart();
            beforeSelEnd = getSelectionEnd();
            beforeInputStart = inputStart;
            beforeOutputCursor = outputCursor;
        }

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {
            if (internal) return;
            if (!inputEnabled || start < inputStart) {
                scheduleRevert();
                return;
            }
            if (count > 0 && !isComposing()) {
                for (int i = start; i < start + count && i < s.length(); i++) {
                    if (s.charAt(i) == '\n') {
                        if (!newlinePending) {
                            newlinePending = true;
                            post(() -> {
                                newlinePending = false;
                                processNewlines();
                            });
                        }
                        break;
                    }
                }
            }
        }

        @Override
        public void afterTextChanged(Editable s) {
            if (internal || revertPending) return;
            colorizeCurrent();
            if (!selectMode) scrollToBottom();
        }
    };

    private void scheduleRevert() {
        if (revertPending) return;
        revertPending = true;
        post(this::runRevert);
    }

    private void runRevert() {
        if (!revertPending) return;
        revertPending = false;
        CharSequence snapshot = beforeSnapshot;
        beforeSnapshot = null;
        if (snapshot == null) return;
        internal = true;
        setText(snapshot, BufferType.SPANNABLE);
        int len = getText().length();
        inputStart = Math.min(beforeInputStart, len);
        outputCursor = beforeOutputCursor < 0 ? -1
                : Math.min(beforeOutputCursor, len);
        int a = Math.max(inputStart, Math.min(beforeSelStart, len));
        int b = Math.max(a, Math.min(beforeSelEnd, len));
        try { setSelection(a, b); } catch (Exception ignored) {}
        internal = false;
        colorizeCurrent();
    }

    @Override
    protected void onSelectionChanged(int selStart, int selEnd) {
        super.onSelectionChanged(selStart, selEnd);
        // A bare cursor may not wander into history; a range selection
        // (long-press copy) is allowed.
        if (!internal && inputEnabled && !selectMode && selStart == selEnd && selStart < inputStart
                && getText() != null && inputStart <= getText().length()) {
            post(() -> {
                if (getSelectionStart() == getSelectionEnd()
                        && getSelectionStart() < inputStart) {
                    setSelection(getText().length());
                }
            });
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (event.isCtrlPressed() && listener != null) {
            String key = null;
            if (keyCode == KeyEvent.KEYCODE_C) key = "C";
            else if (keyCode == KeyEvent.KEYCODE_D) key = "D";
            else if (keyCode == KeyEvent.KEYCODE_Z) key = "Z";
            else if (keyCode == KeyEvent.KEYCODE_L) key = "L";
            if (key != null) {
                listener.onControlKey(key);
                return true;
            }
        }
        if (keyCode == KeyEvent.KEYCODE_TAB && inputEnabled) {
            insertAtInput("    ");
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (!inputEnabled || isComposing()) return true;
            int at = Math.max(inputStart, getSelectionStart());
            getText().insert(at, "\n");
            processNewlines();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DEL) {
            if (!inputEnabled) return true;
            if (getSelectionStart() == getSelectionEnd()
                    && getSelectionStart() <= inputStart) return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (listener != null && listener.onHistoryKey(
                    keyCode == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1)) return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}
