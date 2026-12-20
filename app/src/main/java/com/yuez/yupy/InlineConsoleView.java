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
    private boolean flushScheduled;
    private float lastTouchX;
    private float lastTouchY;
    private boolean selectMode;
    private int dragHandle; // 0 none, 1 start, 2 end
    private static final int MAX_HISTORY_CHARS = 350000;
    // ANSI / terminal state
    private int outputCursor = -1; // -1 means "at inputStart"
    private String ansiPending = "";
    private int ansiFg = -1;
    private int ansiBg = -1;
    private boolean ansiBold;
    private boolean ansiDim;
    private boolean ansiUnderline;
    private boolean lightTheme;

    public InlineConsoleView(Context c) {
        super(c);
        setGravity(android.view.Gravity.TOP | android.view.Gravity.LEFT);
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
        setHighlightColor(lightTheme ? 0x4DA18B4E : 0x59C9B37E);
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
    public void appendOutput(String s) {
        if (s == null || s.isEmpty()) return;
        pendingOutput.append(s);
        if (pendingOutput.length() > MAX_PENDING_CHARS) {
            // Output flood: drop oldest whole lines from the pending
            // queue instead of letting it grow unbounded / flushing
            // megabytes synchronously on the UI thread. The marker
            // is emitted on next flush so loss is never silent.
            int excess = pendingOutput.length() - MAX_PENDING_CHARS;
            int cut = excess;
            while (cut < pendingOutput.length()
                    && pendingOutput.charAt(cut) != '\n') cut++;
            if (cut < pendingOutput.length()) cut++;
            droppedOutputChars += cut;
            pendingOutput.delete(0, cut);
        }
        // Never flush synchronously from the producer: schedule it.
        if (pendingOutput.length() > 65536 && !flushScheduled) {
            flushScheduled = true;
            post(() -> { flushScheduled = false; flushOutput(); });
            return;
        }
        if (!flushScheduled) {
            flushScheduled = true;
            // Flood throttle: bigger bursts flush less often so
            // print-heavy programs cannot starve the UI thread.
            long delay = pendingOutput.length() > 16384 ? 80
                    : pendingOutput.length() > 4096 ? 40 : 16;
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
        if (pendingOutput.length() == 0 && droppedOutputChars == 0) return;
        // Flush at most one chunk per frame; the rest stays queued
        // and reschedules, so a flood cannot monopolise the UI.
        int take = Math.min(pendingOutput.length(), 65536);
        String chunk = pendingOutput.substring(0, take);
        pendingOutput.delete(0, take);
        String marker = droppedOutputChars > 0
                ? "\n[输出过多，已省略 " + droppedOutputChars + " 字符]\n" : "";
        droppedOutputChars = 0;
        String s = marker + ansiPending + chunk;
        ansiPending = "";
        if (pendingOutput.length() > 0 && !flushScheduled) {
            flushScheduled = true;
            postDelayed(() -> { flushScheduled = false; flushOutput(); }, 16);
        }
        boolean cursorInInput = getSelectionStart() >= inputStart && !selectMode;
        internal = true;
        applyTerminalStream(s);
        if (ansiPending.length() > 4096) ansiPending = "";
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
        StringBuilder run = new StringBuilder();
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == 0x1B) {
                flushRun(run);
                if (i + 1 >= s.length()) { ansiPending = s.substring(i); return; }
                char next = s.charAt(i + 1);
                if (next == '[') {
                    int j = i + 2;
                    while (j < s.length() && !(s.charAt(j) >= 0x40 && s.charAt(j) <= 0x7E)) j++;
                    if (j >= s.length()) { ansiPending = s.substring(i); return; }
                    handleCsi(s.substring(i + 2, j), s.charAt(j));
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
                } else {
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
                        android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) getContext()
                            .getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(android.content.ClipData
                                    .newPlainText("PyNova", text));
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
        if (ansiFg != -1) {
            // Paired fg/bg: adapt only when no explicit bg, else the
            // pair was chosen together and adapting fg alone can
            // collapse it into the bg. Dim is computed here, never
            // written back into ansiFg (repeated SGR compounded it).
            int fg = ansiBg != -1 ? ansiFg : adaptColor(ansiFg);
            if (ansiDim) fg = blend(fg, lightTheme ? 0xFFFFFFFF : 0xFF14181F, 0.45f);
            e.setSpan(new ForegroundColorSpan(fg), start, end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (ansiBg != -1) {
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

    private void handleCsi(String params, char cmd) {
        String[] parts = params.isEmpty() ? new String[0] : params.split(";");
        java.util.function.IntFunction<Integer> p = idx -> {
            if (idx >= parts.length || parts[idx].isEmpty()) return 0;
            try { return Integer.parseInt(parts[idx]); } catch (Exception e) { return 0; }
        };
        switch (cmd) {
            case 'm':
                applySgr(parts);
                break;
            case 'K': {
                int mode = p.apply(0);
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
                if (p.apply(0) >= 2) {
                    Editable e = getText();
                    e.delete(0, inputStart);
                    inputStart = 0;
                    outputCursor = -1;
                }
                break;
            }
            case 'A': moveLines(-Math.max(1, p.apply(0))); break;
            case 'B': moveLines(Math.max(1, p.apply(0))); break;
            case 'C': outputCursor = Math.min(inputStart, cursor() + Math.max(1, p.apply(0))); break;
            case 'D': outputCursor = Math.max(0, cursor() - Math.max(1, p.apply(0))); break;
            case 'G': {
                Editable e = getText();
                int at = cursor();
                int lineStart = at;
                while (lineStart > 0 && e.charAt(lineStart - 1) != '\n') lineStart--;
                outputCursor = Math.min(inputStart, lineStart + Math.max(0, p.apply(0) - 1));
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

    private void applySgr(String[] parts) {
        if (parts.length == 0) {
            resetAnsi();
            return;
        }
        for (int i = 0; i < parts.length; i++) {
            int code;
            try { code = parts[i].isEmpty() ? 0 : Integer.parseInt(parts[i]); }
            catch (Exception e) { continue; }
            if (code == 0) resetAnsi();
            else if (code == 1) ansiBold = true;
            else if (code == 2) ansiDim = true;
            else if (code == 4) ansiUnderline = true;
            else if (code == 22) { ansiBold = false; ansiDim = false; }
            else if (code == 24) ansiUnderline = false;
            else if (code >= 30 && code <= 37) ansiFg = PALETTE[code - 30];
            else if (code == 39) ansiFg = -1;
            else if (code >= 40 && code <= 47) ansiBg = PALETTE[code - 40];
            else if (code == 49) ansiBg = -1;
            else if (code >= 90 && code <= 97) ansiFg = PALETTE[code - 90 + 8];
            else if (code >= 100 && code <= 107) ansiBg = PALETTE[code - 100 + 8];
            else if ((code == 38 || code == 48) && i + 1 < parts.length) {
                int mode = parseIntSafe(parts[i + 1]);
                if (mode == 5 && i + 2 < parts.length) {
                    int color = color256(parseIntSafe(parts[i + 2]));
                    if (code == 38) ansiFg = color; else ansiBg = color;
                    i += 2;
                } else if (mode == 2 && i + 4 < parts.length) {
                    int color = 0xFF000000 | (clamp255(parseIntSafe(parts[i + 2])) << 16)
                            | (clamp255(parseIntSafe(parts[i + 3])) << 8)
                            | clamp255(parseIntSafe(parts[i + 4]));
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
    }

    private static int parseIntSafe(String s) {
        try { return Integer.parseInt(s); } catch (Exception e) { return 0; }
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
        java.util.function.IntFunction<Integer> f = v -> v == 0 ? 0 : 55 + v * 40;
        return 0xFF000000 | (f.apply(r) << 16) | (f.apply(g) << 8) | f.apply(b);
    }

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
        int cut = e.length() - 262144; // hysteresis: trim to low water
        while (cut < e.length() && e.charAt(cut) != '\n') cut++;
        if (cut >= inputStart) return;
        e.delete(0, cut + 1);
        inputStart -= cut + 1;
        if (outputCursor >= 0) outputCursor = Math.max(0, outputCursor - cut - 1);
    }

    public String getAllText() {
        while (pendingOutput.length() > 0 || droppedOutputChars > 0) {
            flushOutput();
        }
        return getText().toString();
    }
    public void flushAllOutput() {
        while (pendingOutput.length() > 0 || droppedOutputChars > 0) {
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
        int at = Math.max(inputStart,
                Math.min(getText().length(), getSelectionStart() + delta));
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
        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                getContext().getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            try {
                String text = getText().subSequence(a, b).toString();
                if (text.length() > 100000) {
                    text = text.substring(text.length() - 100000);
                }
                cm.setPrimaryClip(android.content.ClipData
                        .newPlainText("PyNova 输出", text));
            } catch (Exception e) {
                Ui.toast(getContext(), "复制失败，内容过长");
                return;
            }
        }
        // 复制后自动取消选中：退出选择模式、手柄消失，不弹键盘。
        selectMode = false;
        dragHandle = 0;
        try { setSelection(getText().length()); } catch (Exception ignored) {}
        invalidate();
        Ui.toast(getContext(), "已复制选中文字");
    }

    public void copyAll() {
        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                getContext().getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            try {
                String text = getAllText();
                boolean cut = text.length() > 100000;
                if (cut) text = text.substring(text.length() - 100000);
                cm.setPrimaryClip(android.content.ClipData
                        .newPlainText("PyNova 输出", text));
                Ui.toast(getContext(),
                        cut ? "内容过长，已复制最后 10 万字" : "已全部复制");
            } catch (Exception e) {
                Ui.toast(getContext(), "复制失败，内容过长");
            }
        }
    }

    public void clearOutput() {
        pendingOutput.setLength(0);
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
        float r = Ui.dp(getContext(), 9);
        float one = Ui.dp(getContext(), 1);
        float six = Ui.dp(getContext(), 6);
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
                float tol = Ui.dp(getContext(), 40);
                float r = Ui.dp(getContext(), 9);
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
                    ev.getY() - Ui.dp(getContext(), 18));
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
                float slop = Ui.dp(getContext(), 12);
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
                float slop = Ui.dp(getContext(), 12);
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

    public void scrollToBottom() {
        if (selectMode) return;
        post(() -> {
            if (selectMode) return;
            if (getLayout() != null) {
                int max = getLayout().getHeight() - (getHeight() - getPaddingTop() - getPaddingBottom());
                scrollTo(0, Math.max(0, max));
            }
            bringPointIntoView(getText().length());
        });
    }

    private void colorizeCurrent() {
        Editable e = getText();
        if (curColorSpan != null) e.removeSpan(curColorSpan);
        if (curStyleSpan != null) e.removeSpan(curStyleSpan);
        curColorSpan = null;
        curStyleSpan = null;
        int start = Math.min(inputStart, e.length());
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
