package com.yuez.yupy;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.Layout;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.CharacterStyle;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.InputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private static final int REQ_OPEN = 11;
    private static final int REQ_PROJECTS = 13;
    private static final int REQ_CONSOLE = 14;
    private static final int REQ_EXAMPLES = 15;
    private static final int REQ_DIRECTORY = 16;
    private static final int REQ_SNIPPETS = 17;
    private static final int REQ_LEARN = 18;
    private static final int REQ_IMPORT_ANALYSIS = 19;

    // ---- Editor large-file limits (one set for every entry) ----
    // Previously each entry invented its own rule: the file
    // manager and SAF refused >2MiB (SAF only after buffering the
    // whole file), while openFile/project/restore/reimport had
    // no cap at all, so the same 100MB file was refused in one
    // place and OOM/froze the editor from another. Now:
    //  * EDITOR_MAX_BYTES caps every disk/SAF read that enters
    //    the editor, enforced while streaming; oversize files
    //    are refused whole, never truncated into the editor
    //    (a truncated buffer saved back would destroy data).
    //  * EDITOR_MAX_CHARS caps growth inside the editor
    //    (typing/paste/snippet/AI insert): the insert is
    //    refused whole with a notice, never partially applied.
    //  * Past the degrade tiers, expensive work turns off
    //    instead of janking: realtime analysis above
    //    EDITOR_ANALYSIS_MAX_CHARS, UI-thread whole-text scans
    //    (occurrences, function-window name analysis) above
    //    EDITOR_UI_SCAN_MAX_CHARS (matches Analyzer's own
    //    findOccurrences cap), jedi completion above
    //    EDITOR_JEDI_MAX_CHARS. Highlighting is windowed at any
    //    size (Highlight.applyAround/applyWindow).
    //  * Saving is never refused or truncated for size: content
    //    already in the editor is always written whole (with a
    //    warning when it passes the reopen cap). Draft/snapshot
    //    recovery likewise uses a higher cap
    //    (EDITOR_DRAFT_MAX_BYTES) so unsaved user edits are not
    //    dropped by the open cap.
    private static final long EDITOR_MAX_BYTES = 2L * 1024 * 1024;
    private static final int EDITOR_MAX_CHARS = 2 * 1024 * 1024;
    private static final int EDITOR_ANALYSIS_MAX_CHARS = 1_500_000;
    private static final int EDITOR_UI_SCAN_MAX_CHARS = 400_000;
    private static final int EDITOR_JEDI_MAX_CHARS = 200_000;
    private static final long EDITOR_DRAFT_MAX_BYTES = 8L * 1024 * 1024;
    private long lastEditorCapNoticeAt;

    /** Read text with a hard byte cap enforced while streaming. */
    private static String readCappedText(InputStream in, long maxBytes)
            throws Exception {
        java.io.ByteArrayOutputStream out =
                new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new IllegalStateException(
                        "文件太大，无法在编辑器打开（上限 "
                                + (maxBytes / 1024 / 1024) + "MB）");
            }
            out.write(buf, 0, n);
        }
        return decodeEditorBytes(out.toByteArray());
    }

    /** Encoding-aware decode: BOM, then coding cookie, then
     *  strict UTF-8, then GB18030. A GBK script from Windows used
     *  to open as replacement chars and saving destroyed it;
     *  now it opens correctly and (cookie case) saves back GBK. */
    static String decodeEditorBytes(byte[] bytes) {
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            return new String(bytes, 3, bytes.length - 3,
                    StandardCharsets.UTF_8);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF
                && (bytes[1] & 0xFF) == 0xFE) {
            return Io.stripBom(new String(bytes,
                    StandardCharsets.UTF_16LE));
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE
                && (bytes[1] & 0xFF) == 0xFF) {
            return Io.stripBom(new String(bytes,
                    StandardCharsets.UTF_16BE));
        }
        String cookie = codingCookie(bytes);
        if (cookie != null) {
            try {
                return new String(bytes,
                        java.nio.charset.Charset.forName(cookie));
            } catch (Exception ignored) { }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(
                            java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(
                            java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (Exception notUtf8) {
            try {
                return new String(bytes,
                        java.nio.charset.Charset.forName("GB18030"));
            } catch (Exception e) {
                return Io.stripBom(new String(bytes,
                        StandardCharsets.UTF_8));
            }
        }
    }

    // Compiled once (303 hot-path6): codingCookie runs on
    // every file/draft read and saveCharset on every save,
    // and both recompiled this pattern (plus a split of the
    // 512-char head) per call. Region matching over the
    // first two lines is exactly the old split-then-match:
    // a match cannot cross the line end either way.
    private static final java.util.regex.Pattern CODING_COOKIE =
            java.util.regex.Pattern.compile(
                    "coding[:=]\\s*([-\\w.]+)");
    private static final java.nio.charset.Charset GB18030 =
            gb18030OrNull();

    private static java.nio.charset.Charset gb18030OrNull() {
        try {
            return java.nio.charset.Charset.forName("GB18030");
        } catch (Exception e) {
            return null;
        }
    }

    /** Lowercased coding-cookie value from the first two
     *  lines of head[0, limit), or null. */
    private static String codingCookieEnc(CharSequence head,
                                          int limit) {
        int from = 0;
        for (int line = 0; line < 2; line++) {
            int to = from;
            while (to < limit && head.charAt(to) != '\n') to++;
            java.util.regex.Matcher m =
                    CODING_COOKIE.matcher(head);
            m.region(from, to);
            if (m.find()) {
                return m.group(1)
                        .toLowerCase(java.util.Locale.US);
            }
            if (to >= limit) break;
            from = to + 1;
        }
        return null;
    }

    private static String codingCookie(byte[] bytes) {
        int limit = Math.min(bytes.length, 512);
        String head = new String(bytes, 0, limit,
                StandardCharsets.ISO_8859_1);
        String enc = codingCookieEnc(head, limit);
        if (enc == null) return null;
        if (enc.startsWith("gb") || enc.equals("cp936")) {
            return "GB18030";
        }
        if (enc.contains("utf")) return "UTF-8";
        return enc;
    }

    /** Save encoding follows a gbk coding cookie in the content
     *  (runner decodes by cookie, so UTF-8 bytes would break);
     *  everything else saves UTF-8 (GBK-no-cookie converts). */
    static java.nio.charset.Charset saveCharset(String content) {
        String enc = codingCookieEnc(content,
                Math.min(content.length(), 512));
        if (enc != null && GB18030 != null
                && (enc.startsWith("gb")
                        || enc.equals("cp936"))) {
            return GB18030;
        }
        return StandardCharsets.UTF_8;
    }

    private static String readEditorText(File f) throws Exception {
        if (f.length() > EDITOR_MAX_BYTES) {
            throw new IllegalStateException(
                    "文件太大，无法在编辑器打开（上限 "
                            + (EDITOR_MAX_BYTES / 1024 / 1024) + "MB）");
        }
        try (InputStream in = new java.io.FileInputStream(f)) {
            return readCappedText(in, EDITOR_MAX_BYTES);
        }
    }

    private static String readEditorText(InputStream in)
            throws Exception {
        return readCappedText(in, EDITOR_MAX_BYTES);
    }

    // vc376: file-type classification shared by every open path.
    // Internal files were gated by a short extension list (yaml/
    // xml/sh/java/... refused as "not text") while SAF files had
    // no gate at all: a PNG under 2MB opened as garbled text and
    // saving it would destroy the image. Media now previews,
    // binary is refused, text extensions are the full common set.
    static String mediaKind(String name) {
        if (name == null) return "";
        String n = name.toLowerCase(java.util.Locale.ROOT);
        if (n.endsWith(".png") || n.endsWith(".jpg")
                || n.endsWith(".jpeg") || n.endsWith(".gif")
                || n.endsWith(".webp") || n.endsWith(".bmp")) {
            return "image";
        }
        if (n.endsWith(".mp4") || n.endsWith(".mkv")
                || n.endsWith(".mov") || n.endsWith(".webm")
                || n.endsWith(".avi") || n.endsWith(".3gp")) {
            return "video";
        }
        return "";
    }

    static boolean isTextFileName(String name) {
        if (name == null || name.isEmpty()) return false;
        String n = name.toLowerCase(java.util.Locale.ROOT);
        if (!mediaKind(n).isEmpty()) return false;
        String base = n.substring(n.lastIndexOf('/') + 1);
        if (base.startsWith(".") && base.indexOf('.', 1) < 0) {
            return true; // .gitignore/.env/.editorconfig...
        }
        int dot = base.lastIndexOf('.');
        if (dot < 0) return true; // Makefile/LICENSE/README...
        String ext = base.substring(dot + 1);
        switch (ext) {
            case "py": case "pyw": case "pyi": case "txt":
            case "md": case "markdown": case "json": case "jsonl":
            case "toml": case "cfg": case "ini": case "conf":
            case "csv": case "tsv": case "html": case "htm":
            case "css": case "js": case "mjs": case "ts":
            case "xml": case "yaml": case "yml": case "sh":
            case "bash": case "zsh": case "bat": case "ps1":
            case "java": case "kt": case "kts": case "c":
            case "h": case "cpp": case "cc": case "hpp":
            case "rs": case "go": case "php": case "rb":
            case "lua": case "sql": case "properties":
            case "gradle": case "dart": case "swift":
            case "vue": case "jsx": case "tsx": case "scss":
            case "less": case "env": case "gitignore":
            case "dockerignore": case "log": case "text":
            case "rst": case "tex": case "svg": case "plist":
                return true;
            default:
                return false;
        }
    }

    /** NUL sniff (UTF-16 BOM text exempt: it is full of NULs). */
    static boolean looksBinary(byte[] bytes, int len) {
        if (bytes == null) return false;
        int n = Math.min(len, bytes.length);
        if (n >= 2 && ((bytes[0] & 0xFF) == 0xFF
                        && (bytes[1] & 0xFF) == 0xFE
                        || (bytes[0] & 0xFF) == 0xFE
                        && (bytes[1] & 0xFF) == 0xFF)) {
            return false;
        }
        int scan = Math.min(n, 8192);
        for (int i = 0; i < scan; i++) {
            if (bytes[i] == 0) return true;
        }
        return false;
    }

    /** Draft recovery: higher cap, see limit notes above. */
    private static String readDraftText(File f) throws Exception {
        if (f.length() > EDITOR_DRAFT_MAX_BYTES) {
            throw new IllegalStateException("草稿太大，未恢复");
        }
        try (InputStream in = new java.io.FileInputStream(f)) {
            return readCappedText(in, EDITOR_DRAFT_MAX_BYTES);
        }
    }

    private static boolean isEditorTooLarge(Exception e) {
        String m = e == null ? null : e.getMessage();
        return m != null && m.startsWith("文件太大");
    }

    /** True (with a throttled notice) when a programmatic insert
     *  would grow the editor past EDITOR_MAX_CHARS. Callers must
     *  refuse the whole insert; partial application would be
     *  silent truncation. Shrinking edits always pass. */
    private boolean editorInsertTooLarge(int resultLength) {
        if (resultLength <= EDITOR_MAX_CHARS
                || (editor != null
                        && resultLength < editor.getText().length())) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastEditorCapNoticeAt > 3000) {
            lastEditorCapNoticeAt = now;
            Ui.notice(this, "内容超过编辑器上限（"
                    + (EDITOR_MAX_CHARS / 1024 / 1024)
                    + "MB），已整段拒绝，未截断");
        }
        return true;
    }

    private Prefs prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView titleView;
    private TextView subtitleView;
    private EditText editor;
    private GutterView gutter;
    private android.widget.FrameLayout gutterWrap;
    private View gutterDivider;
    private LinearLayout editorArea;
    private Ui.GuardedFrameLayout rootView;
    private Ui.GuardedLinearLayout contentView;
    private FrameLayout topSlot;
    private HorizontalScrollView symbolScroll;
    private LinearLayout symbolBar;
    private HorizontalScrollView completionScroll;
    private LinearLayout completionBar;
    private LinearLayout findBar;
    private EditText findInput;
    private TextView findCount;
    private String findPatKey;
    private java.util.regex.Pattern findPat;
    // Last findMatches result, keyed by needle + options +
    // editGen (bumps on every text change, any source).
    // findNext/replace/count used to each rescan the whole
    // file (up to 2M chars) and re-copy it via toString().
    private String findCacheKey;
    private long findCacheGen = -1;
    private java.util.List<int[]> findCache;
    // vc364: last findMatches refused a catastrophic-
    // backtracking regex; the count label says so instead of
    // the misleading generic 正则错误.
    private boolean findRisky;
    private final Runnable findCountTask = this::doUpdateFindCount;
    private EditText replaceInput;
    private TextView findCaseChip, findWordChip, findRegexChip;
    private HorizontalScrollView tabScroll;
    private LinearLayout analysisBar;
    private LinearLayout topBarView;
    private LinearLayout selectionBar;
    private TextView selectionCount;
    private long lastTapAt;
    // Horizontal editor pan state (EditText drag only moves the
    // cursor, so long lines could not be scrolled sideways).
    private android.widget.OverScroller editorScroller;
    private android.view.VelocityTracker editorVelocity;
    private float editorDownX;
    private float editorDownY;
    private float editorLastX;
    private float editorLastY;
    private long editorDownAt;
    private boolean editorDragScrolling;
    private boolean editorPinchSuppress;
    private int editorDownSelStart;
    private int editorDownSelEnd;
    // Touch/scroll hot-path caches (287): ViewConfiguration.get
    // is a synchronized map lookup and maxEditorScrollX/Y walk
    // the layout; both ran on every ACTION_MOVE of a drag.
    // Slop/fling limits only change with density, which
    // recreates the activity, so caching per instance is exact.
    // Drag scroll bounds are captured when the drag takes over
    // (text/layout cannot change mid-drag; scrollTo still
    // hard-clamps every frame as the safety net).
    private int editorTouchSlop = -1;
    private int editorMinFling;
    private int editorMaxFling;
    private int editorDragMaxX;
    private int editorDragMaxY;
    private int editorScrollTailPx = -1;
    private long editorLastScrollAt;
    private boolean editorSettlePending;
    // True from the first scroll frame until scrolling settles.
    // While true: cursor blink is off (its invalidate rect is in
    // unscrolled coordinates on some ROMs and ghosts over the
    // lines being scrolled past), selection callbacks are
    // coalesced, and occurrence/highlight/wave work is deferred.
    private boolean editorScrolling;
    private boolean editorFabsDimmed;
    private boolean selectionUiPending;
    private String lastAnalysisSig = "";
    // Analysis-bar / cursor-pos caches (287): renderAnalysisBar
    // runs per selection change (per keystroke) and used to
    // recount every issue, rescan for the cursor-line issue and
    // compile two regexes (replaceFirst) before its signature
    // check could bail out. currentIssues is always replaced,
    // never mutated, so identity + cursor line is an exact key.
    private List<Analyzer.Issue> analysisBarFor;
    private int analysisBarCursorLine = -1;
    private int analysisBarErrors;
    private int analysisBarWarnings;
    private int analysisBarOthers;
    private String analysisBarLabel = "";
    private int cursorPosLine = -1;
    private int cursorPosCol = -1;
    private int cursorPosTotal = -1;
    private static final java.util.regex.Pattern UNUSED_IMPORT_MSG =
            java.util.regex.Pattern.compile("^导入了 (.+) 但没有使用$");
    private static final java.util.regex.Pattern UNDEFINED_MSG =
            java.util.regex.Pattern.compile("^未定义的名字[:：]?\\s*");
    private final Runnable editorSettleInvalidate = this::editorSettled;

    private void editorSettled() {
        editorSettlePending = false;
        if (editor == null) return;
        if (System.currentTimeMillis() - editorLastScrollAt < 300) {
            editorSettlePending = true;
            ui.postDelayed(editorSettleInvalidate, 320);
            return;
        }
        editorScrolling = false;
        dimEditorFabs(false);
        clampEditorScroll();
        updateCursorVisibility();
        if (selectionUiPending) {
            selectionUiPending = false;
            updateSelectionBar();
            renderAnalysisBar();
            scheduleOccurrences();
        }
        editor.invalidate(); // repaint issue waves after the fling
        scheduleVisibleHighlight();
        // Second full repaint a frame later: a tile dropped during
        // the fling (blank lines) must not survive settling.
        editor.postInvalidateOnAnimation();
    }

    /**
     * Run/function FABs float over the code (no avoidance blank
     * strip, per Yue) and can cover line tails at the bottom
     * right. While the editor is scrolling they fade to 32% so
     * the code under them stays readable; they restore when
     * scrolling settles. Taps still work while dimmed.
     */
    private void dimEditorFabs(boolean dim) {
        if (editorFabsDimmed == dim) return;
        editorFabsDimmed = dim;
        float alpha = dim ? 0.32f : 1f;
        if (runFab != null) {
            runFab.animate().alpha(alpha).setDuration(160).start();
        }
        if (fabToolsBtn != null) {
            fabToolsBtn.animate().alpha(alpha).setDuration(160).start();
        }
    }

    /**
     * Cursor only blinks when it is actually on screen and the
     * editor is not scrolling. A blinking cursor left behind
     * off-screen (tap line 69, scroll to line 106) keeps
     * invalidating its old rect every blink; on Xiaomi/Android 15
     * that rect is not translated by the scroll offset, so lines
     * ghost/double-draw while scrolling (Yue video, v1.9.5).
     */
    private void updateCursorVisibility() {
        updateCursorVisibility(editor != null && editor.hasFocus());
    }

    private void updateCursorVisibility(boolean focused) {
        if (editor == null) return;
        boolean show = focused && !editorScrolling;
        if (show) {
            Layout layout = editor.getLayout();
            int sel = editor.getSelectionStart();
            if (layout != null && sel >= 0
                    && sel <= editor.getText().length()) {
                int line = layout.getLineForOffset(sel);
                int top = layout.getLineTop(line);
                int bottom = layout.getLineBottom(line);
                int viewTop = editor.getScrollY()
                        - editor.getPaddingTop();
                int viewBottom = viewTop + editor.getHeight();
                show = bottom >= viewTop && top <= viewBottom;
            }
        }
        if (editor.isCursorVisible() != show) {
            editor.setCursorVisible(show);
        }
    }
    private float lastTapX;
    private float lastTapY;
    private TextView analysisText;
    private TextView analysisErrors;
    private TextView analysisWarnings;
    private TextView analysisAiBtn;
    private TextView cursorPos;
    private TextView analysisFormatBtn;
    private View analysisDiv0;
    private View analysisDiv1;
    private View analysisDiv2;
    private View analysisDiv3;
    private ImageView selUndoBtn;
    private ImageView selRedoBtn;
    private ImageView analysisIcon;
    private ImageView runFab;
    private ImageView fabToolsBtn;
    private boolean editorPaddingPending;
    private List<Analyzer.Issue> currentIssues = new ArrayList<>();
    // Issue spans currently installed by applyIssues, tracked
    // so clearing them is O(issues) instead of three
    // getSpans(0, length) scans over every highlight span in
    // the buffer (batch8: 5000-line file, tens of thousands of
    // spans, scanned on the UI thread after every analysis).
    // Identity-keyed to the buffer they were installed in; a
    // different buffer falls back to the full scan once.
    private final java.util.List<Object> appliedIssueSpans =
            new ArrayList<>();
    private Editable appliedIssueBuffer;

    private void clearIssueSpans(Editable text) {
        if (text == null) return;
        if (appliedIssueBuffer == text) {
            for (Object span : appliedIssueSpans) {
                text.removeSpan(span);
            }
        } else {
            for (IssueSpan span : text.getSpans(0, text.length(),
                    IssueSpan.class)) text.removeSpan(span);
            for (IssueLineSpan span : text.getSpans(0, text.length(),
                    IssueLineSpan.class)) text.removeSpan(span);
            for (IssueTextSpan span : text.getSpans(0, text.length(),
                    IssueTextSpan.class)) text.removeSpan(span);
        }
        appliedIssueSpans.clear();
        appliedIssueBuffer = text;
    }
    // Reusable debounce tasks (288 hot-path): schedule* runs
    // per keystroke and each used to allocate a fresh lambda /
    // method-ref Runnable only to removeCallbacks the previous
    // one. Bodies capture nothing per-schedule (completion
    // reads its generation from the field below), so one
    // instance per chain is exact.
    private final Runnable analysisTask = this::runAnalysis;
    private int analysisGen;
    private String analysisSource = "";
    private boolean analysisRan;
    // Fingerprint of the last completed analysis (source
    // identity + ext + analysis prefs): returning from AI /
    // settings with nothing changed used to rerun the whole
    // check 950ms after every onResume (perf audit P1-7).
    private String lastAnalysisDoneKey;
    private PopupWindow issuesPopup;
    private String lastGutterMarkSig = "";
    // updateGutter runs on every keystroke (afterEdit); the
    // per-line worst-level marks only change when applyIssues
    // installs a new issue list, so cache them by list identity
    // instead of rebuilding a HashMap + TreeMap + signature
    // string per character in a file with hundreds of issues.
    private List<Analyzer.Issue> gutterMarksFor;
    private java.util.Map<Integer, String> gutterMarksCache;
    private String gutterMarksSigBase = "";
    private final ExecutorService analysisExec =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "yupy-analysis");
                t.setDaemon(true);
                return t;
            });
    // Shared editor snapshot (269): analysis, jedi, occurrence
    // scan, draft and tab capture used to each copy the whole
    // buffer with getText().toString() on the UI thread after
    // every typing pause. One immutable String per edit
    // generation is now shared by all of them. editGen bumps
    // in the TextWatcher for every text change, including
    // programmatic setText/replace under applyingEdit, so a
    // cached snapshot can never outlive the text it came from;
    // the Editable identity check covers tab switches that
    // swap the whole buffer without a watcher-visible diff.
    private long editGen;
    private String snapshotCache;
    private long snapshotGen = -1;
    private int snapshotTextId;
    private final ExecutorService occurrenceExec =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "yupy-occurrence");
                t.setDaemon(true);
                return t;
            });
    private int occurrenceGen;

    /** Whole-buffer snapshot shared by the debounced editor
     *  chains; copied at most once per edit generation.
     *  Menu/action paths (function window, AI menu, undo,
     *  transform, run, format, goto) read through here too
     *  (303 hot-path6): each used to copy the whole buffer
     *  (up to the 2M cap) on the UI thread per tap even when
     *  the typing-pause chains had just copied it. */
    private String sharedSnapshot() {
        Editable text = editor.getText();
        int id = System.identityHashCode(text);
        if (snapshotCache != null && snapshotGen == editGen
                && snapshotTextId == id
                && snapshotCache.length() == text.length()) {
            return snapshotCache;
        }
        snapshotCache = text.toString();
        snapshotGen = editGen;
        snapshotTextId = id;
        return snapshotCache;
    }

    /** Marker span for one issue; wavy underline is drawn in onDraw so
     *  selection highlight and syntax colours stay untouched. The span
     *  tracks edits (shifts with the text) until the next analysis. */
    private static final class IssueSpan extends CharacterStyle {
        final String level;

        IssueSpan(String level) {
            this.level = level;
        }

        @Override
        public void updateDrawState(android.text.TextPaint ds) {
            // Intentionally empty: drawing happens in drawIssueWaves().
        }
    }

    /** Red bold text for severe issues (undefined names 爆红). */
    private static final class IssueTextSpan
            extends android.text.style.ForegroundColorSpan {
        IssueTextSpan(int color) { super(color); }
    }

    private static final class IssueLineSpan extends BackgroundColorSpan {
        IssueLineSpan(int color) {
            super(color);
        }
    }

    /** Same-variable occurrence highlight (tap a variable). */
    private static final class OccurrenceSpan
            extends BackgroundColorSpan {
        OccurrenceSpan(int color) {
            super(color);
        }
    }

    /**
     * Line-number gutter that draws only the visible numbers.
     * The old gutter was a TextView holding every line number of
     * the file; scrolling a long file redrew that huge layout on
     * every frame. This view mirrors the editor scroll offset and
     * paints ~one screen of numbers, aligned to the editor layout
     * baselines so numbers stay glued to their code lines.
     */
    private final class GutterView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int lines = 1;
        // Sorted parallel arrays (286 hot-path): onDraw runs per
        // scroll frame; HashMap.get/TreeSet.contains boxed every
        // visible line number and hashed it, String.valueOf
        // allocated per line. Binary search + a reused char
        // buffer allocate nothing per frame.
        private int[] markLines = new int[0];
        private String[] markLevels = new String[0];
        // Last marks map installed (301 hot-path4): Enter
        // changes the line count, so updateGutter re-enters
        // setData with the identical cached marks map, which
        // used to re-sort every issue line and rebuild both
        // arrays per Enter. The map is built once per issue
        // list and never mutated, so identity is exact.
        private java.util.Map<Integer, String> lastMarksRefH4;
        private int[] breakpointLines = new int[0];
        private final char[] numberBuf = new char[10];
        private final Paint bpPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int scrollOffset;
        private int textColor = 0xFF8494A9;
        // Density-fixed draw constants (287): Ui.dp walked
        // getResources().getDisplayMetrics() three times per
        // scroll frame. Density changes recreate the activity
        // (and this view), so constructor values stay exact.
        private final int padPx;
        private final float bpRadiusPx;
        private final int minWidthPx;
        private final int extraWidthPx;
        // Digit width cache (293 hot-path): onMeasure runs on
        // layout passes while typing/resizing and re-measured
        // "0" plus String.valueOf(lines) every time. Width
        // only changes with text size/typeface, both setters
        // below invalidate it.
        private float digitCharW = -1f;
        private float gutterTextSizeSp = -1f;
        private String appliedLevel;
        private boolean appliedDark;
        private int appliedTextColor;
        private boolean paintStateValid;

        GutterView(android.content.Context context) {
            super(context);
            paint.setTypeface(Typeface.MONOSPACE);
            paint.setTextAlign(Paint.Align.RIGHT);
            padPx = Ui.dp(context, 8);
            bpRadiusPx = Ui.dp(context, 4.5f);
            minWidthPx = Ui.dp(context, 44);
            extraWidthPx = Ui.dp(context, 27);
        }

        private static int digitCount(int n) {
            int d = 1;
            while (n >= 10) { n /= 10; d++; }
            return d;
        }

        void setData(int lineCount, java.util.Map<Integer, String> lineMarks) {
            boolean digitsChanged = digitCount(Math.max(1, lineCount))
                    != digitCount(Math.max(1, lines));
            lines = Math.max(1, lineCount);
            if (lineMarks == lastMarksRefH4) {
                // Same marks: arrays already hold them; only
                // the line count (digits/redraw) can differ.
            } else if (lineMarks == null || lineMarks.isEmpty()) {
                lastMarksRefH4 = lineMarks;
                if (markLines.length != 0) {
                    markLines = new int[0];
                    markLevels = new String[0];
                }
            } else {
                lastMarksRefH4 = lineMarks;
                java.util.List<Integer> keys =
                        new java.util.ArrayList<>(lineMarks.keySet());
                Collections.sort(keys);
                markLines = new int[keys.size()];
                markLevels = new String[keys.size()];
                for (int i = 0; i < keys.size(); i++) {
                    markLines[i] = keys.get(i);
                    markLevels[i] = lineMarks.get(keys.get(i));
                }
            }
            if (digitsChanged) requestLayout();
            invalidate();
        }

        void setBreakpoints(Set<Integer> bps) {
            if (bps == null || bps.isEmpty()) {
                if (breakpointLines.length == 0) return;
                breakpointLines = new int[0];
            } else {
                breakpointLines = new int[bps.size()];
                int i = 0;
                for (Integer b : bps) breakpointLines[i++] = b;
                Arrays.sort(breakpointLines);
            }
            invalidate();
        }

        void setScrollOffset(int y) {
            if (scrollOffset != y) {
                scrollOffset = y;
                invalidate();
            }
        }

        void setGutterTextSize(float sp) {
            // Theme re-apply calls this with the same size;
            // requestLayout+invalidate then re-measured and
            // redrew the gutter for nothing (293 hot-path).
            if (sp == gutterTextSizeSp) return;
            gutterTextSizeSp = sp;
            digitCharW = -1f;
            paint.setTextSize(android.util.TypedValue.applyDimension(
                    android.util.TypedValue.COMPLEX_UNIT_SP, sp,
                    getResources().getDisplayMetrics()));
            requestLayout();
            invalidate();
        }

        void setGutterTextColor(int color) {
            if (color == textColor) return;
            textColor = color;
            invalidate();
        }

        void setGutterTypeface(Typeface face) {
            if (paint.getTypeface() == face) return;
            digitCharW = -1f;
            paint.setTypeface(face);
            requestLayout();
            invalidate();
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int digits = Math.max(2, digitCount(lines));
            if (digitCharW < 0) digitCharW = paint.measureText("0");
            int width = Math.max(minWidthPx,
                    (int) Math.ceil(digitCharW * digits)
                            + extraWidthPx);
            setMeasuredDimension(width,
                    MeasureSpec.getSize(heightSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (editor == null || editor.getLayout() == null) return;
            Layout layout = editor.getLayout();
            int first = Math.max(0,
                    layout.getLineForVertical(scrollOffset) - 1);
            int last = Math.min(layout.getLineCount() - 1,
                    layout.getLineForVertical(scrollOffset + getHeight()) + 1);
            float x = getWidth() - padPx;
            boolean dark = prefs != null && prefs.editorDark();
            int bpColor = dark ? 0xFFFF6B6E : 0xFFE5484D;
            if (bpPaint.getColor() != bpColor) {
                bpPaint.setColor(bpColor);
            }
            float bpDy = paint.getTextSize() * 0.34f;
            int padTop = editor.getPaddingTop();
            // Visible numbers ascend and both arrays are sorted,
            // so one lower-bound search + pointer walk replaces
            // two binary searches per visible line (287).
            // vc358: an extremely long line is split by the
            // platform Layout into several layout lines, so
            // layout line != logical line (a 200k-char line
            // showed gutter 1,2,3... and "10 行" for a 3-line
            // file). When the counts disagree, number only
            // the segment that starts a logical line and
            // leave continuation segments blank.
            boolean wrapped = layout.getLineCount() != lines;
            CharSequence gtext = wrapped ? editor.getText() : null;
            int logical = 1;
            if (wrapped && gtext != null) {
                int scanTo = Math.min(layout.getLineStart(first),
                        gtext.length());
                for (int i = 0; i < scanTo; i++)
                    if (gtext.charAt(i) == '\n') logical++;
            }
            int firstNumber = wrapped ? logical : first + 1;
            int bpIdx = Arrays.binarySearch(breakpointLines,
                    firstNumber);
            if (bpIdx < 0) bpIdx = -bpIdx - 1;
            int markIdx = Arrays.binarySearch(markLines,
                    firstNumber);
            if (markIdx < 0) markIdx = -markIdx - 1;
            for (int line = first; line <= last; line++) {
                int number;
                boolean showNumber = true;
                if (wrapped && gtext != null) {
                    int start = layout.getLineStart(line);
                    boolean lineStart = start == 0
                            || (start <= gtext.length()
                                && gtext.charAt(start - 1) == '\n');
                    if (lineStart && line > first) logical++;
                    number = logical;
                    showNumber = lineStart;
                } else {
                    number = line + 1;
                }
                if (number > lines) break;
                float y = padTop
                        + layout.getLineBaseline(line) - scrollOffset;
                while (bpIdx < breakpointLines.length
                        && breakpointLines[bpIdx] < number) bpIdx++;
                if (showNumber && bpIdx < breakpointLines.length
                        && breakpointLines[bpIdx] == number) {
                    canvas.drawCircle(padPx, y - bpDy,
                            bpRadiusPx, bpPaint);
                }
                while (markIdx < markLines.length
                        && markLines[markIdx] < number) markIdx++;
                String level = showNumber
                        && markIdx < markLines.length
                        && markLines[markIdx] == number
                        ? markLevels[markIdx] : null;
                if (!paintStateValid || level != appliedLevel
                        || dark != appliedDark
                        || (level == null
                            && textColor != appliedTextColor)) {
                    paintStateValid = true;
                    appliedLevel = level;
                    appliedDark = dark;
                    appliedTextColor = textColor;
                    if (level != null) {
                        paint.setColor(issueColor(level, dark));
                        paint.setFakeBoldText(true);
                    } else {
                        paint.setColor(textColor);
                        paint.setFakeBoldText(false);
                    }
                }
                if (showNumber) {
                    int n = number, pos = numberBuf.length;
                    do { numberBuf[--pos] =
                            (char) ('0' + n % 10); n /= 10; }
                    while (n > 0);
                    canvas.drawText(numberBuf, pos,
                            numberBuf.length - pos, x, y, paint);
                }
            }
            // Reset for onMeasure's measureText; the tracked
            // paint state no longer matches after this.
            paint.setFakeBoldText(false);
            paintStateValid = false;
        }
    }
    private LinearLayout tabBar;
    private ImageView undoBtn;
    private ImageView redoBtn;
    private FrameLayout drawerScrim;
    private LinearLayout drawerPanel;
    private boolean wideRail;
    private boolean drawerOpen;
    // Selection/focus saved when the drawer opens (274, audit
    // P1-17): opening the drawer used to collapse the selection
    // and drop focus for good; closing now restores both.
    private int drawerSavedSelStart = -1;
    private int drawerSavedSelEnd = -1;
    private boolean drawerSavedFocus;
    private LinearLayout drawerMenu;
    private ScrollView drawerScroll;
    private int drawerWidth;
    // 269 lazy drawer: narrow screens only get the shell
    // (scrim + empty panel) at startup; the menu content is
    // built on first open. Wide rail is visible immediately,
    // so it still builds eagerly in buildUi.
    private boolean drawerContentBuilt;
    private int cachedLineCount = -1;
    private int lastGutterLines = -1;

    private boolean pendingSaveAs;
    private String filePath;      // absolute path inside app storage, or null
    private Uri fileUri;          // SAF uri, or null
    private String treeUri;       // external folder project this tab belongs to
    private String projectName;   // external folder project display name
    private String displayName = "新建.py";
    private String savedContent = "";
    private Boolean dirtyCache;
    private boolean applyingEdit;
    private boolean loadingFile;
    private int lastInsertStart = -1;
    // Insert summary instead of the inserted String (293
    // hot-path): onTextChanged copied every keystroke's text
    // (subSequence().toString()) although the only readers
    // need its length, whether it contains a newline (undo
    // grouping) and, for a single char, that char (auto-pair).
    private int lastInsertLen;
    private boolean lastInsertNewline;
    private char lastInsertChar;
    private UndoHistory history = new UndoHistory();

    /** One open editor tab; content/cursor/undo survive tab switches. */
    private static final class Tab {
        // Stable identity for unsaved tabs so each gets its own AI
        // conversation even when several share the 新建.py name.
        String aiId = java.util.UUID.randomUUID().toString();
        String filePath;
        Uri fileUri;
        String treeUri;
        String projectName;
        String displayName = "新建.py";
        String content = "";
        String savedContent = "";
        int selStart;
        int selEnd;
        int scrollY;
        // Clean file tab restored without reading its body;
        // materialized on first activation.
        boolean lazy;
        boolean loadFailed;
        // Content reference + draft key last written by
        // flushDraftsNow, so a repeat onPause with no edit in
        // between skips rewriting the same draft bytes.
        String flushedDraftRef;
        String flushedDraftKey;
        long flushedDraftLength = -1;
        UndoHistory history = new UndoHistory();
        private String dirtyContentRef;
        private String dirtySavedRef;
        private boolean dirtyUnsavedRef;
        private boolean dirtyValue;
        boolean dirty() {
            if (lazy) return false;
            // Cache by string identity: renderTabs runs per
            // keystroke and non-active tabs do not change while
            // typing, so full-text equals per tab per key was
            // O(tabs x file size).
            boolean unsaved = filePath == null && fileUri == null;
            if (content == dirtyContentRef
                    && savedContent == dirtySavedRef
                    && unsaved == dirtyUnsavedRef) return dirtyValue;
            boolean value;
            if (filePath == null && fileUri == null
                    && hasNonWhitespace(content)) {
                value = true;
            } else {
                value = content.length() != savedContent.length()
                        || !content.equals(savedContent);
            }
            dirtyContentRef = content;
            dirtySavedRef = savedContent;
            dirtyUnsavedRef = unsaved;
            dirtyValue = value;
            return value;
        }
        private static boolean hasNonWhitespace(String s) {
            for (int i = 0; i < s.length(); i++) {
                if (!Character.isWhitespace(s.charAt(i))) return true;
            }
            return false;
        }
    }
    private final List<Tab> tabs = new ArrayList<>();
    private int activeTab = -1;
    private String lastTabSignature = "";
    private String cachedProjectPath;
    private String cachedProjectName;
    private final Runnable highlightTask = this::runHighlight;
    private final Runnable visibleHighlightTask =
            this::runVisibleHighlight;
    private final Paint wavePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int[] guideIndents = new int[64];
    private int[] guidePrev = new int[64];
    private float guideCharW;
    private float guideCharWSize = -1f;
    private Typeface guideCharWFace;
    private final Path wavePath = new Path();
    // Guide segments batched by colour (297 hot-path):
    // drawIndentGuides issued one drawLine per level per
    // visible line (~100 canvas calls per scroll frame);
    // idle/active segments are disjoint, so two drawPath
    // calls paint the identical picture.
    private final Path guideIdlePath = new Path();
    private final Path guideActivePath = new Path();
    // Reused clip rect + density-fixed wave/guide metrics
    // (287): getClipBounds() allocated a Rect and Ui.dp walked
    // Resources six times on every editor draw. Metrics are
    // computed lazily once; density changes recreate the
    // activity. waveRanks avoids a String switch per span per
    // rank pass (5x) in drawIssueWaves.
    private final Rect waveClip = new Rect();
    private float guideStrokePx = -1f;
    private float waveAmpPx;
    private float waveStepPx;
    private float waveLenPx;
    private float waveWarnPx;
    private float waveNormPx;
    private int[] waveRanks = new int[0];
    private Runnable draftTask;
    private int completionGenAtSchedule;
    private final Runnable completionTask =
            () -> showCompletion(completionGenAtSchedule);
    private int completionGen;
    private Runnable completionFallback;
    // IDE wiring (v1.8.0): breakpoints for the active file, jedi
    // completion generation guard, run/debug + crash-recovery state.
    private final Set<Integer> breakpoints = new TreeSet<>();
    private int jediGen;
    private Runnable jediTask;
    private String lastJediKey = "";
    private boolean formatBusy;
    private boolean pendingDebug;
    private boolean abnormalExit;
    private boolean ideResumed;

    private static final String WELCOME =
            "# 欢迎使用 PyNova\n"
            + "# 点右下角运行按钮试试，input() 也能用\n\n"
            + "name = input(\"你叫什么名字？\")\n"
            + "print(f\"你好，{name}！\")\n\n"
            + "for i in range(1, 6):\n"
            + "    print(i, i * i)\n";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        lastConfigKey = getResources().getConfiguration().orientation * 2
                + (Ui.isWide(this) ? 1 : 0);
        Ui.applyTheme(this);
        prefs = new Prefs(this);
        // Crash/kill detection: clean_exit is cleared here and set in
        // onDestroy; still cleared at next launch = abnormal exit.
        android.content.SharedPreferences ideSp =
                getSharedPreferences("yupy_ide", MODE_PRIVATE);
        abnormalExit = !ideSp.getBoolean("clean_exit", true);
        ideSp.edit().putBoolean("clean_exit", false).commit();
        buildUi();
        // Startup update check: background, popup only if a newer
        // GitHub release exists; failures stay silent.
        ui.postDelayed(() -> UpdateCheck.checkOnStartup(this), 1800);
        ensureDefaultProject();
        boolean restored = restoreTabs();
        if (handleRevealIntent(getIntent())) return;
        String start = getIntent().getStringExtra("path");
        if (handleIncomingIntent(getIntent())) {
            // Opened from another app / document provider (.py association)
        } else if (start != null && !start.isEmpty() && new File(start).isFile()
                && !Io.isAppPrivateData(this, new File(start))) {
            openFile(new File(start), true);
        } else if (!restored) {
            String last = prefs.lastFile();
            if (last != null && new File(last).isFile()) {
                openFile(new File(last), true);
            } else {
                File main = new File(new File(prefs.projectsDir(), "默认项目"), "main.py");
                if (main.isFile()) openFile(main, true);
                else newUntitled(WELCOME, "新建.py");
            }
        }
        if (abnormalExit) {
            ui.postDelayed(this::autoRestoreRecovery, 450);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (handleRevealIntent(intent)) return;
        handleIncomingIntent(intent);
    }

    /** editor_reveal tool: open file, jump cursor to line, highlight range. */
    private boolean handleRevealIntent(Intent intent) {
        if (intent == null) return false;
        String path = intent.getStringExtra("reveal_path");
        if (path == null || path.isEmpty()) return false;
        int line = Math.max(1, intent.getIntExtra("reveal_line", 1));
        int endLine = intent.getIntExtra("reveal_end_line", line);
        File f = new File(path);
        if (Io.isAppPrivateData(this, f)) return true;
        if (f.isFile()) openFile(f, true);
        editor.postDelayed(() -> {
            // Scan the Editable in place: copying the whole
            // buffer (up to 2M chars) just to find two line
            // offsets was a main-thread stall on big files.
            CharSequence text = editor.getText();
            int offset = 0;
            int cur = 1;
            while (cur < line && offset < text.length()) {
                if (text.charAt(offset) == '\n') cur++;
                offset++;
            }
            int end = offset;
            int curEnd = line;
            while (curEnd <= endLine && end < text.length()) {
                if (text.charAt(end) == '\n') curEnd++;
                end++;
            }
            editor.requestFocus();
            editor.setSelection(offset, Math.max(offset, end));
            stabilizeEditorLayout(offset);
            flashRange(offset, Math.max(offset, end));
        }, 350);
        return true;
    }

    /**
     * .py opened from another app or a document provider (MT管理器,
     * 两仪, Termux, system Files...): open it in the editor with its
     * folder as the project, saving back to the original place.
     * Returns true when an external file was handled.
     */
    private boolean handleIncomingIntent(Intent intent) {
        if (intent == null) return false;
        String action = intent.getAction();
        Uri uri = null;
        if (Intent.ACTION_VIEW.equals(action) || Intent.ACTION_EDIT.equals(action)) {
            uri = intent.getData();
        } else if (Intent.ACTION_SEND.equals(action)) {
            Object stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream instanceof Uri) uri = (Uri) stream;
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            // vc375: sharing several .py files at once opened
            // nothing (no manifest filter, no handler).
            java.util.ArrayList<Uri> streams = intent
                    .getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (streams == null || streams.isEmpty()) return false;
            int opened375 = 0;
            for (Uri u : streams) {
                if (u == null || opened375 >= 16) continue;
                if ((intent.getFlags()
                        & Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                        != 0) {
                    takePersistable(u);
                }
                openPickedFileAsProject(u, queryDisplayName(u));
                opened375++;
            }
            return opened375 > 0;
        }
        if (uri == null) {
            // vc375: sharing plain code text (no stream) used
            // to fall through and open the default project,
            // losing the shared snippet. Open it as a tab.
            if (Intent.ACTION_SEND.equals(action)) {
                String text = intent.getStringExtra(
                        Intent.EXTRA_TEXT);
                if (text != null && !text.trim().isEmpty()) {
                    String subject = intent.getStringExtra(
                            Intent.EXTRA_SUBJECT);
                    String name375 = subject != null
                            && subject.endsWith(".py")
                            ? subject : "分享代码.py";
                    if (text.length() > 512_000) {
                        text = text.substring(0, 512_000);
                        Ui.notice(this, "分享内容太长，只打开了前 512K 字符");
                    }
                    newUntitled(text, name375);
                    return true;
                }
            }
            return false;
        }
        if ("file".equals(uri.getScheme())) {
            File f = new File(uri.getPath() == null ? "" : uri.getPath());
            if (Io.isAppPrivateData(this, f)) {
                Ui.notice(this, "打开失败：不能打开 App 私有数据");
                return true;
            }
            if (f.isFile()) {
                openSingleProjectFile(f, f.getParentFile());
                return true;
            }
            Ui.notice(this, "打开失败：文件不存在");
            return true;
        }
        // Persist the grant when the provider offered it, so saving
        // back and reopening keep working; temporary grants still
        // open now and the reauth dialog covers later expiry.
        if ((intent.getFlags() & Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0) {
            takePersistable(uri);
        }
        openPickedFileAsProject(uri, queryDisplayName(uri));
        return true;
    }

    private int lastConfigKey = -1;
    // 298b: width tier last applied to tab/symbol caps;
    // split-screen drags cross 720/1080dp without an
    // orientation or wide-split flip, so the recreate
    // below never fires and the caps stayed stale.
    private int lastTier298b = -1;
    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Split-screen drags / keyboard changes fire this constantly;
        // full recreate loses undo/scroll/find state. Only rebuild
        // when orientation or wide-split category actually flips.
        int key = newConfig.orientation * 2 + (Ui.isWide(this) ? 1 : 0);
        if (lastConfigKey != -1 && key == lastConfigKey) {
            if (editor != null) editor.requestLayout();
            int tier298b = Ui.columnCount(this);
            if (tier298b != lastTier298b) {
                lastTier298b = tier298b;
                renderTabs();
                if (symbolBar != null) buildSymbolBar();
            }
            return;
        }
        lastConfigKey = key;
        Ui.recreateForTheme(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        ideResumed = true;
        if (Ui.recreateIfThemeStale(this)) return;
        applyTheme();
        // AI may have edited the file / queued an insertion while we
        // were in the chat page; pick both up before refreshing title.
        consumePendingReplace();
        reloadIfExternallyChanged();
        consumePendingInsert();
        consumePendingReplaceSelection();
        consumePendingGoto();
        if (symbolBar != null) buildSymbolBar();
        scheduleAnalysis();
        updateTitle();
        leavingToAi = false;
        boolean panelOpen = drawerOpen || (filePanel != null
                && filePanel.getVisibility() == View.VISIBLE);
        if (!panelOpen) {
            if (runFab != null) runFab.setVisibility(View.VISIBLE);
            if (fabToolsBtn != null) fabToolsBtn.setVisibility(View.VISIBLE);
        }
        writeAiContextAsync();
        updateFabMargin();
        // Returning from any page / theme switch / IME change:
        // layout invariant re-asserted before the user sees it.
        guardLayoutSoon();
    }

    // ---------- UI construction ----------

    /** vc358: the fixed 56/48dp top slot clipped the subtitle
     *  at large system font scales (1.3x: 18sp title + 12sp
     *  subtitle no longer fit, bottom half cut by the
     *  divider). Grow the slot with fontScale; the selection
     *  bar shares the slot so both stay the same height. */
    private int topSlotHeightPx() {
        float fs = getResources().getConfiguration().fontScale;
        int base = Ui.isCompactHeight(this) ? 48 : 56;
        return Ui.dp(this, Math.round(base * Math.max(1f, fs)));
    }

    private void buildUi() {
        // Guarded containers: no descendant (editor focus/selection,
        // find input, popups, IME resize) can pan the content column.
        Ui.GuardedFrameLayout root = new Ui.GuardedFrameLayout(this);
        rootView = root;
        root.setBackgroundColor(Ui.BG);

        Ui.GuardedLinearLayout content = new Ui.GuardedLinearLayout(this);
        contentView = content;
        root.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top bar: hamburger + filename + folder + bulb + dots
        LinearLayout bar = Ui.row(this);
        topBarView = bar;
        bar.setBackgroundColor(Ui.BG); // same as status bar
        bar.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
        ImageView menu = Ui.iconBtn(this, R.drawable.ic_menu, "菜单");
        if (Ui.isWide(this)) menu.setVisibility(View.GONE);
        menu.setOnClickListener(v -> setDrawer(true));
        bar.addView(menu);
        LinearLayout titles = Ui.col(this);
        titleView = Ui.text(this, "新建.py", 18, Ui.TEXT, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        // vc355/356: five 44dp icons leave ~128dp for the
        // name at 360dp wide; a plain 工具箱说明.py truncated
        // to 工具箱说....py. Platform autosize did not shrink
        // it (ellipsize set), so fitTitleText() shrinks
        // 18->13sp manually before ellipsizing.
        titles.addView(titleView);
        subtitleView = Ui.text(this, "PyNova", 12, Ui.MUTED, false);
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(android.text.TextUtils.TruncateAt.END);

        LinearLayout.LayoutParams subP = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subP.topMargin = Ui.dp(this, 4);
        titles.addView(subtitleView, subP);
        titles.setMinimumHeight(Ui.dp(this, 44));
        titles.setGravity(Gravity.CENTER_VERTICAL);
        // Landscape19: same full-text rule as Ui.topBar /
        // Settings -- the title block is a tap target only
        // while the file name/path really ellipsize, instead
        // of always popping a dialog repeating visible text.
        Ui.bindTitleFullText(this, titles, "当前文件",
                titleView, subtitleView);
        bar.addView(titles, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        undoBtn = Ui.iconBtn(this, R.drawable.ic_undo, "撤销");
        undoBtn.setOnClickListener(v -> doUndo());
        bar.addView(undoBtn);
        redoBtn = Ui.iconBtn(this, R.drawable.ic_redo, "重做");
        redoBtn.setOnClickListener(v -> doRedo());
        bar.addView(redoBtn);
        ImageView bulb = Ui.iconBtn(this, R.drawable.ic_book, "代码库");
        bulb.setOnClickListener(v -> showSnippets(v));
        // Narrow: filename was squeezed to nothing (320dp shot);
        // code library moves into the overflow menu instead.
        if (Ui.isNarrow(this)) bulb.setVisibility(View.GONE);
        bar.addView(bulb);
        ImageView dots = Ui.iconBtn(this, R.drawable.ic_dots, "更多");
        dots.setOnClickListener(v -> showOverflow(v));
        bar.addView(dots);
        // Six top-bar icons at the 44dp touch floor; the filename
        // flexes and ellipsizes, full name one tap on the title.
        for (int i = 0; i < bar.getChildCount(); i++) {
            View child = bar.getChildAt(i);
            if (child instanceof ImageView) {
                child.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
            }
        }
        // Split-screen drags within one orientation/wide tier
        // do not recreate (vc290), so the bulb's narrow-screen
        // hiding baked above went stale: dragging the pane
        // under 360dp squeezed the filename to nothing with
        // the bulb still showing, and the wide-rail pane
        // (window minus rail) can be narrow while the window
        // is not. Follow the bar's real width (vc291).
        bar.addOnLayoutChangeListener(
                (bv2, bl2, bt2, br2, bb2, obl2, obt2, obr2, obb2) -> {
                    int paneDp = (int) ((br2 - bl2) / getResources()
                            .getDisplayMetrics().density);
                    int bulbVis = paneDp < 360
                            ? View.GONE : View.VISIBLE;
                    if (bulb.getVisibility() != bulbVis)
                        bulb.setVisibility(bulbVis);
                });
        // Fixed-height top slot: normal bar and selection bar overlay
        // the same 54dp slot at the very top. Swapping them never
        // changes column height, so nothing below can jump or strand
        // the selection bar mid-screen.
        topSlot = new FrameLayout(this);
        topSlot.setBackgroundColor(Ui.BG);
        content.addView(topSlot, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                topSlotHeightPx()));
        topSlot.addView(bar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        buildSelectionBar(topSlot);
        // Compact-height (phone landscape) top slot trims to
        // 48dp like Ui.topBar (287): this bar was the last
        // fixed 56dp chrome eating scarce editor height.
        // Bar/selection vertical padding shrinks with it so
        // the 44dp title/icon floor still fits exactly;
        // re-evaluated on layout for in-place rotation.
        topSlot.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, orr, ob) -> {
                    boolean compact = Ui.isCompactHeight(this);
                    int h = topSlotHeightPx();
                    ViewGroup.LayoutParams p =
                            topSlot.getLayoutParams();
                    if (p != null && p.height != h) {
                        p.height = h;
                        topSlot.setLayoutParams(p);
                    }
                    int vPad = Ui.dp(this, compact ? 2 : 4);
                    if (bar.getPaddingTop() != vPad) {
                        bar.setPadding(bar.getPaddingLeft(), vPad,
                                bar.getPaddingRight(), vPad);
                    }
                    if (selectionBar != null
                            && selectionBar.getPaddingTop() != vPad) {
                        selectionBar.setPadding(
                                selectionBar.getPaddingLeft(), vPad,
                                selectionBar.getPaddingRight(), vPad);
                    }
                });
        content.addView(divider());

        tabScroll = new HorizontalScrollView(this);
        // vc358: file tabs are LTR content (like the editor).
        // Mirrored under RTL, the + button was squeezed off
        // the left edge and scroll-to-tab maths pointed the
        // wrong way.
        tabScroll.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        Ui.hFade(tabScroll);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabScroll.setBackgroundColor(Ui.BG);
        tabBar = Ui.row(this);
        tabBar.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        tabBar.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
        tabScroll.addView(tabBar);
        // Expand button beside the tabs: file-management drawer.
        LinearLayout tabRow = Ui.row(this);
        tabRow.setBackgroundColor(Ui.BG);
        // P2-52: same name as the drawer's 文件管理 entry, so the
        // tab-row icon and the drawer item read as one destination.
        ImageView expandFiles = Ui.iconBtn(this, R.drawable.ic_panel_left,
                "文件管理");
        expandFiles.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        expandFiles.setOnClickListener(v -> setSidePanel("file"));
        tabRow.addView(expandFiles);
        tabRow.addView(tabScroll, Ui.lp(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        content.addView(tabRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(divider());

        buildFindBar(content);

        // Editor area: ONE scroll container only. The old structure
        // nested ScrollView + HorizontalScrollView around an EditText
        // that also scrolls internally; focus/selection reveal
        // requests fought across the three, panning the content
        // column and scrolling the code out of view (whole-screen
        // blank after comment/find/jump/selection ops). Now the
        // EditText itself scrolls both axes and the gutter mirrors
        // its scrollY. Nothing else in the column can move.
        editorArea = Ui.row(this);
        // Gutter+editor always LTR: RTL UI must not mirror line numbers.
        editorArea.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        editorArea.setGravity(Gravity.FILL_VERTICAL);
        gutter = new GutterView(this);
        gutter.setClickable(true);
        gutter.setContentDescription(I18n.t(this, "行号：点按切换断点，长按查看问题"));
        Ui.addRipple(gutter, 0);
        final long[] gutterDownAt = {0};
        final float[] gutterDownY = {0};
        gutter.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                gutterDownAt[0] = ev.getEventTime();
                gutterDownY[0] = ev.getY();
                return true;
            }
            if (ev.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                boolean longPress = ev.getEventTime() - gutterDownAt[0] >= 500;
                boolean moved = Math.abs(ev.getY() - gutterDownY[0])
                        > Ui.dp(this, 24);
                if (longPress && !moved) showIssues();
                else if (!moved) toggleBreakpointAt(ev.getY());
                return true;
            }
            return ev.getActionMasked()
                    == android.view.MotionEvent.ACTION_MOVE;
        });
        // Gutter background must cover the full editor height even
        // when the file has only a few lines: the TextView itself
        // wraps its text height inside a horizontal LinearLayout, so
        // its grey background used to stop at the last line, leaving
        // a visible step against the code area. A full-height wrap
        // carries the gutter colour + divider edge instead.
        gutterWrap = new android.widget.FrameLayout(this);
        gutterWrap.addView(gutter, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        gutterDivider = new View(this);
        android.widget.FrameLayout.LayoutParams divP =
                new android.widget.FrameLayout.LayoutParams(
                        Math.max(1, Ui.dp(this, 1)),
                        ViewGroup.LayoutParams.MATCH_PARENT);
        divP.gravity = Gravity.END;
        gutterWrap.addView(gutterDivider, divP);
        editorArea.addView(gutterWrap, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        editor = new EditText(this) {
            private final android.view.ScaleGestureDetector pinch =
                    new android.view.ScaleGestureDetector(MainActivity.this,
                    new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        // Live size held locally (298 hot-path):
                        // every onScale used to write
                        // SharedPreferences (apply() queues a
                        // whole-file XML write + fires every
                        // live Prefs listener, which also
                        // invalidates the theme-signature
                        // cache) and re-read lineHeight, on
                        // top of the full-buffer relayout
                        // setTextSize already forces. Quantise
                        // to 0.1sp steps so sub-step finger
                        // jitter does not relayout at all, and
                        // persist once when the gesture ends.
                        private float pinchSize298 = -1f;
                        @Override public boolean onScaleBegin(
                                android.view.ScaleGestureDetector d) {
                            pinchSize298 = prefs.fontSize();
                            return true;
                        }
                        @Override public boolean onScale(
                                android.view.ScaleGestureDetector d) {
                            if (pinchSize298 < 0) {
                                pinchSize298 = prefs.fontSize();
                            }
                            float next = Math.max(10f, Math.min(28f,
                                    pinchSize298
                                            * d.getScaleFactor()));
                            next = Math.round(next * 10f) / 10f;
                            if (next != pinchSize298) {
                                pinchSize298 = next;
                                setTextSize(next);
                                if (gutter != null) {
                                    gutter.setGutterTextSize(next);
                                }
                            }
                            return true;
                        }
                        @Override public void onScaleEnd(
                                android.view.ScaleGestureDetector d) {
                            if (pinchSize298 > 0) {
                                prefs.setFontSize(pinchSize298);
                            }
                            pinchSize298 = -1f;
                        }
                    });
            @Override
            protected void onSelectionChanged(int selStart, int selEnd) {
                super.onSelectionChanged(selStart, selEnd);
                if (editorScrolling) {
                    // Cursor/selection moving under a scrolling
                    // finger must not re-layout the analysis bar,
                    // selection bar and occurrence spans per frame.
                    selectionUiPending = true;
                    return;
                }
                updateSelectionBar();
                renderAnalysisBar();
                scheduleOccurrences();
                updateCursorVisibility();
            }

            @Override
            protected void onFocusChanged(boolean focused, int direction,
                    android.graphics.Rect previouslyFocusedRect) {
                super.onFocusChanged(focused, direction,
                        previouslyFocusedRect);
                updateCursorVisibility(focused);
            }

            @Override
            public boolean onTextContextMenuItem(int id) {
                if (id == android.R.id.paste
                        || id == android.R.id.pasteAsPlainText
                        || id == android.R.id.cut) {
                    pushUndoSnapshot();
                }
                return super.onTextContextMenuItem(id);
            }

            @Override
            public boolean requestRectangleOnScreen(android.graphics.Rect rect,
                    boolean immediate) {
                // The editor scrolls internally; ancestors must never
                // pan to reveal the cursor.
                return false;
            }

            @Override
            public void scrollTo(int x, int y) {
                // Hard clamp at the single choke point: stock
                // EditText scrolling, fling, keyboard-resize and
                // programmatic scrollBy (ui_scroll) all land here.
                // Previously only drag/fling were clamped, so a
                // scrollBy past the end (or scrollY left over from
                // the keyboard-shrunk height) left a ~200dp blank
                // tail under the last line (measured on device).
                Layout layout = getLayout();
                int maxY = 0;
                int maxX = 0;
                if (layout != null && getHeight() > 0) {
                    maxY = Math.max(0, layout.getHeight()
                            + getPaddingTop() + getPaddingBottom()
                            - getHeight());
                    if (editorScrollTailPx < 0) {
                        editorScrollTailPx =
                                Ui.dp(MainActivity.this, 8);
                    }
                    maxX = Math.max(0, layout.getWidth()
                            + getPaddingLeft() + getPaddingRight()
                            + editorScrollTailPx - getWidth());
                }
                super.scrollTo(Math.max(0, Math.min(x, maxX)),
                        Math.max(0, Math.min(y, maxY)));
            }

            @Override
            protected int computeVerticalScrollRange() {
                Layout layout = getLayout();
                return layout == null ? getHeight()
                        : layout.getHeight() + getPaddingTop()
                                + getPaddingBottom();
            }

            @Override
            protected int computeVerticalScrollExtent() {
                return getHeight();
            }

            @Override
            protected int computeVerticalScrollOffset() {
                return getScrollY();
            }

            @Override
            public boolean bringPointIntoView(int offset) {
                boolean moved = super.bringPointIntoView(offset);
                clampEditorScroll();
                return moved;
            }

            @Override
            protected void onScrollChanged(int l, int t, int oldl, int oldt) {
                super.onScrollChanged(l, t, oldl, oldt);
                editorLastScrollAt = System.currentTimeMillis();
                if (!editorScrolling) {
                    editorScrolling = true;
                    if (isCursorVisible()) setCursorVisible(false);
                }
                dimEditorFabs(true);
                if (gutter != null && t != oldt) gutter.setScrollOffset(t);
                // Highlight/analysis work waits until scrolling
                // settles; during the fling only the text moves.
                // One settle callback at a time, no per-frame churn.
                if (!editorSettlePending) {
                    editorSettlePending = true;
                    ui.postDelayed(editorSettleInvalidate, 320);
                }
            }

            @Override
            protected void onDraw(Canvas canvas) {
                // Indent guides sit under the text/selection.
                drawIndentGuides(canvas);
                super.onDraw(canvas);
                drawIssueWaves(canvas);
            }

            @Override
            public void computeScroll() {
                super.computeScroll();
                if (editorScroller != null
                        && editorScroller.computeScrollOffset()) {
                    scrollTo(editorScroller.getCurrX(),
                            editorScroller.getCurrY());
                    postInvalidateOnAnimation();
                }
            }

            /**
             * Sideways pan for long lines: a quick horizontal drag
             * (dominant axis, before long-press selection starts)
             * takes over from cursor placement and scrolls with
             * inertia. Taps, vertical scroll and long-press select
             * keep the stock EditText behaviour.
             */
            @Override
            public boolean onTouchEvent(android.view.MotionEvent ev) {
                pinch.onTouchEvent(ev);
                int action = ev.getActionMasked();
                // Two-finger pinch: cancel the stock EditText
                // touch (cursor/selection from the first finger)
                // and swallow the rest of the gesture, including
                // the one-finger tail after pinch ends, which
                // used to jump-scroll from the stale down point.
                if (action == android.view.MotionEvent.ACTION_POINTER_DOWN
                        && ev.getPointerCount() >= 2) {
                    editorPinchSuppress = true;
                    editorDragScrolling = false;
                    android.view.MotionEvent cancel =
                            android.view.MotionEvent.obtain(ev);
                    cancel.setAction(
                            android.view.MotionEvent.ACTION_CANCEL);
                    super.onTouchEvent(cancel);
                    cancel.recycle();
                    if (editorVelocity != null) {
                        editorVelocity.recycle();
                        editorVelocity = null;
                    }
                    return true;
                }
                if (editorPinchSuppress) {
                    if (action == android.view.MotionEvent.ACTION_UP
                            || action
                                == android.view.MotionEvent.ACTION_CANCEL) {
                        editorPinchSuppress = false;
                    }
                    return true;
                }
                if (pinch.isInProgress()) return true;
                if (editorScroller == null) {
                    editorScroller = new android.widget.OverScroller(
                            MainActivity.this);
                }
                if (action == android.view.MotionEvent.ACTION_DOWN) {
                    editorScroller.abortAnimation();
                    editorDownX = editorLastX = ev.getX();
                    editorDownY = editorLastY = ev.getY();
                    editorDownSelStart = getSelectionStart();
                    editorDownSelEnd = getSelectionEnd();
                    editorDownAt = ev.getEventTime();
                    editorDragScrolling = false;
                    if (editorVelocity != null) editorVelocity.recycle();
                    editorVelocity = android.view.VelocityTracker.obtain();
                    editorVelocity.addMovement(ev);
                    return super.onTouchEvent(ev);
                }
                if (editorVelocity != null) editorVelocity.addMovement(ev);
                if (action == android.view.MotionEvent.ACTION_MOVE) {
                    float dxTotal = ev.getX() - editorDownX;
                    float dyTotal = ev.getY() - editorDownY;
                    if (!editorDragScrolling) {
                        if (editorTouchSlop < 0) {
                            android.view.ViewConfiguration vc =
                                    android.view.ViewConfiguration
                                            .get(MainActivity.this);
                            editorTouchSlop = vc.getScaledTouchSlop();
                            editorMinFling =
                                    vc.getScaledMinimumFlingVelocity();
                            editorMaxFling =
                                    vc.getScaledMaximumFlingVelocity();
                        }
                        int slop = editorTouchSlop;
                        boolean quick = ev.getEventTime() - editorDownAt < 500;
                        // Swipe wins over cursor drag in BOTH axes:
                        // stock EditText drags the cursor with the
                        // finger and scrolls to chase it, firing
                        // selection/layout work every frame (Yue:
                        // 滑动不丝滑，因为光标会随之移动). A quick
                        // drag past touch slop scrolls the text
                        // only; the cursor stays where it was.
                        // Tap still places the cursor, long-press
                        // (quick == false) still starts selection.
                        // Bounds only once the drag actually
                        // qualifies (287): the old order walked
                        // the layout on every pre-slop MOVE.
                        boolean canScroll = false;
                        if (quick && Math.max(Math.abs(dxTotal),
                                Math.abs(dyTotal)) > slop) {
                            editorDragMaxX = maxEditorScrollX();
                            editorDragMaxY = maxEditorScrollY();
                            canScroll = editorDragMaxX > 0
                                    || editorDragMaxY > 0;
                        }
                        if (canScroll) {
                            editorDragScrolling = true;
                            editorScrolling = true;
                            if (isCursorVisible()) setCursorVisible(false);
                            int len = getText() == null ? 0 : getText().length();
                            int a = Math.max(0, Math.min(editorDownSelStart, len));
                            int b = Math.max(a, Math.min(editorDownSelEnd, len));
                            setSelection(a, b);
                            if (getParent() != null) {
                                getParent().requestDisallowInterceptTouchEvent(true);
                            }
                            android.view.MotionEvent cancel =
                                    android.view.MotionEvent.obtain(ev);
                            cancel.setAction(
                                    android.view.MotionEvent.ACTION_CANCEL);
                            super.onTouchEvent(cancel);
                            cancel.recycle();
                            editorLastX = ev.getX();
                            editorLastY = ev.getY();
                            return true;
                        }
                        return super.onTouchEvent(ev);
                    }
                    int targetX = getScrollX()
                            - Math.round(ev.getX() - editorLastX);
                    int targetY = getScrollY()
                            - Math.round(ev.getY() - editorLastY);
                    editorLastX = ev.getX();
                    editorLastY = ev.getY();
                    scrollTo(Math.max(0, Math.min(targetX,
                                    editorDragMaxX)),
                            Math.max(0, Math.min(targetY,
                                    editorDragMaxY)));
                    return true;
                }
                if (action == android.view.MotionEvent.ACTION_UP
                        || action == android.view.MotionEvent.ACTION_CANCEL) {
                    boolean wasScrolling = editorDragScrolling;
                    editorDragScrolling = false;
                    if (wasScrolling
                            && action == android.view.MotionEvent.ACTION_UP
                            && editorVelocity != null) {
                        // Slop/fling limits were cached when the
                        // drag qualified; bounds likewise (287).
                        editorVelocity.computeCurrentVelocity(1000,
                                editorMaxFling);
                        int vx = Math.round(editorVelocity.getXVelocity());
                        int vy = Math.round(editorVelocity.getYVelocity());
                        if (Math.abs(vx) > editorMinFling
                                || Math.abs(vy) > editorMinFling) {
                            editorScroller.fling(getScrollX(), getScrollY(),
                                    -vx, -vy, 0, editorDragMaxX,
                                    0, editorDragMaxY);
                            postInvalidateOnAnimation();
                        }
                    }
                    if (editorVelocity != null) {
                        editorVelocity.recycle();
                        editorVelocity = null;
                    }
                    if (wasScrolling) {
                        // Ensure settle runs even if the drag hit
                        // the scroll edge and never moved (no
                        // onScrollChanged): cursor must come back.
                        editorLastScrollAt = System.currentTimeMillis();
                        if (!editorSettlePending) {
                            editorSettlePending = true;
                            ui.postDelayed(editorSettleInvalidate, 320);
                        }
                        return true;
                    }
                    return super.onTouchEvent(ev);
                }
                return super.onTouchEvent(ev);
            }
        };
        editor.setTypeface(Typeface.MONOSPACE);
        editor.setGravity(Gravity.TOP | Gravity.START);
        // Code area always LTR even under RTL UI languages.
        editor.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        editor.setTextDirection(View.TEXT_DIRECTION_LTR);
        editor.setBackground(null);
        // FABs float directly over the editor (root FrameLayout
        // overlay). No avoidance padding on right/bottom: uniform
        // 12dp text inset only, so no blank strip on either edge.
        editor.setPadding(Ui.dp(this, 12), Ui.dp(this, 12),
                Ui.dp(this, 12), Ui.dp(this, 12));
        editor.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> {
            if (r - l != orr - ol) scheduleEditorBottomPadding();
            if (b - t != ob - ot) {
                // Keyboard open/close resizes the editor; without
                // re-clamping, scrollY stays at the keyboard-era
                // maximum and a ~270dp blank tail appears under
                // the last line (measured on device, Yue).
                clampEditorScroll();
                editor.post(this::clampEditorScroll);
                scheduleEditorBottomPadding();
            }
        });
        editor.setLineSpacing(0, 1.3f);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        editor.setHorizontallyScrolling(true);
        // Code lines: simple line breaking + no hyphenation.
        // The default balanced strategy re-measures far more
        // text on every keystroke in a multi-thousand-line
        // buffer (measured ~17ms/frame typing at 3000 lines).
        @android.annotation.SuppressLint("InlinedApi")
        int breakSimple = android.graphics.text.LineBreaker
                .BREAK_STRATEGY_SIMPLE;
        editor.setBreakStrategy(breakSimple);
        editor.setHyphenationFrequency(
                Layout.HYPHENATION_FREQUENCY_NONE);
        editor.setHighlightColor(prefs.editorDark() ? 0x8CC9B37E : 0x8CA18B4E);
        // vc338: the custom top selection bar already carries
        // cut/copy/paste/AI/more; the stock floating toolbar
        // duplicated it and covered the lines above the
        // selection (measured on device). Clearing the menu
        // keeps selection + handles with no popup items;
        // returning false here cancelled selection outright
        // on the emulator (measured), so do not do that.
        android.view.ActionMode.Callback noFloatingBar =
                new android.view.ActionMode.Callback() {
                    @Override public boolean onCreateActionMode(
                            android.view.ActionMode m,
                            android.view.Menu menu) {
                        menu.clear();
                        return true;
                    }
                    @Override public boolean onPrepareActionMode(
                            android.view.ActionMode m,
                            android.view.Menu menu) {
                        menu.clear();
                        return true;
                    }
                    @Override public boolean onActionItemClicked(
                            android.view.ActionMode m,
                            android.view.MenuItem item) { return false; }
                    @Override public void onDestroyActionMode(
                            android.view.ActionMode m) {}
                };
        editor.setCustomSelectionActionModeCallback(noFloatingBar);
        editor.setCustomInsertionActionModeCallback(noFloatingBar);
        editor.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                hideCompletion();
            }
            if (ev.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                long now = System.currentTimeMillis();
                float dx = ev.getX() - lastTapX;
                float dy = ev.getY() - lastTapY;
                int slop = android.view.ViewConfiguration.get(this)
                        .getScaledTouchSlop();
                boolean panned = Math.abs(ev.getX() - editorDownX) > slop
                        || Math.abs(ev.getY() - editorDownY) > slop;
                if (!panned && now - lastTapAt < 320
                        && dx * dx + dy * dy < 2500) {
                    selectWordAtCursor();
                }
                lastTapAt = now;
                lastTapX = ev.getX();
                lastTapY = ev.getY();
            }
            return false;
        });
        editor.setVerticalScrollBarEnabled(true);
        editor.setHorizontalScrollBarEnabled(true);
        editor.setOverScrollMode(View.OVER_SCROLL_NEVER);
        editor.setScrollbarFadingEnabled(true);
        editor.setScrollBarFadeDuration(300);
        editor.setNestedScrollingEnabled(false);
        editor.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        editor.setVerticalFadingEdgeEnabled(false);
        editor.setHorizontalFadingEdgeEnabled(false);
        editorArea.addView(editor, Ui.lp(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1));
        content.addView(editorArea, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // Real-time analysis strip (tap to list issues and jump)
        analysisBar = Ui.row(this);
        analysisBar.setPaddingRelative(Ui.dp(this, 8), 0, Ui.dp(this, 4), 0);
        // Wide pane: issue text and the AI button sat at
        // opposite ends of a ~1000dp strip; centre the bar
        // at the same measure as the find bar (vc291).
        Ui.applySidePad(analysisBar,
                () -> Ui.capForWidth(this, 760, 880), 8);
        analysisBar.setMinimumHeight(Ui.dp(this, 44));
        analysisBar.setGravity(Gravity.CENTER_VERTICAL);
        analysisBar.setVisibility(View.GONE);
        Ui.addRipple(analysisBar, 0);
        analysisBar.setClickable(true);
        // Format sits left of the error check in the bottom bar.
        analysisFormatBtn = Ui.text(this, "格式化", 12, Ui.BLUE_DARK, true);
        analysisFormatBtn.setBackground(null);
        analysisFormatBtn.setPadding(Ui.dp(this, 6), Ui.dp(this, 2),
                Ui.dp(this, 6), Ui.dp(this, 2));
        analysisFormatBtn.setMinHeight(Ui.dp(this, 44));
        analysisFormatBtn.setGravity(Gravity.CENTER);
        Ui.addRipple(analysisFormatBtn, 0);
        analysisFormatBtn.setClickable(true);
        analysisFormatBtn.setContentDescription(I18n.t(this, "格式化"));
        analysisFormatBtn.setOnClickListener(v -> formatCurrent());
        analysisBar.addView(analysisFormatBtn);
        analysisDiv0 = barDivider();
        analysisBar.addView(analysisDiv0);
        analysisIcon = new ImageView(this);
        analysisIcon.setImageResource(R.drawable.ic_info);
        int aip = Ui.dp(this, 2);
        analysisIcon.setPadding(aip, aip, aip, aip);
        analysisBar.addView(analysisIcon, Ui.lp(Ui.dp(this, 18), Ui.dp(this, 18)));
        analysisErrors = Ui.text(this, "", 12, Ui.RED, false);
        analysisErrors.setPadding(Ui.dp(this, 6), Ui.dp(this, 2), Ui.dp(this, 6), Ui.dp(this, 2));
        analysisErrors.setMinHeight(Ui.dp(this, 44));
        analysisErrors.setMinWidth(Ui.dp(this, 44));
        analysisErrors.setGravity(Gravity.CENTER);
        Ui.addRipple(analysisErrors, 0);
        analysisErrors.setClickable(true);
        analysisErrors.setOnClickListener(v -> showIssueDetailOfLevel(true));
        analysisBar.addView(analysisErrors);
        analysisDiv1 = barDivider();
        analysisBar.addView(analysisDiv1);
        analysisWarnings = Ui.text(this, "", 12, Ui.YELLOW, true);
        analysisWarnings.setPadding(Ui.dp(this, 6), Ui.dp(this, 2), Ui.dp(this, 6), Ui.dp(this, 2));
        analysisWarnings.setMinHeight(Ui.dp(this, 44));
        analysisWarnings.setMinWidth(Ui.dp(this, 44));
        analysisWarnings.setGravity(Gravity.CENTER);
        Ui.addRipple(analysisWarnings, 0);
        analysisWarnings.setClickable(true);
        analysisWarnings.setOnClickListener(v -> showIssueDetailOfLevel(false));
        analysisBar.addView(analysisWarnings);
        analysisDiv2 = barDivider();
        analysisBar.addView(analysisDiv2);
        analysisText = Ui.text(this, "", 12, Ui.MUTED, false);
        analysisText.setSingleLine(true);
        analysisText.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
        analysisText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        analysisText.setMinHeight(Ui.dp(this, 44));
        analysisText.setGravity(Gravity.CENTER_VERTICAL);
        // P2-56: message is display-only; the whole bar is the
        // one "all issues" target, counts keep level detail.
        // (Was: bar + message + counts + cursor all adjacent
        // click zones doing near-identical things.)
        analysisText.setClickable(false);
        analysisBar.addView(analysisText, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        cursorPos = Ui.text(this, "", 11, Ui.FAINT, false);
        cursorPos.setSingleLine(true);
        cursorPos.setPaddingRelative(Ui.dp(this, 6), 0, Ui.dp(this, 8), 0);
        cursorPos.setMinHeight(Ui.dp(this, 44));
        cursorPos.setGravity(Gravity.CENTER);
        cursorPos.setContentDescription(I18n.t(this, "光标位置，点按跳转到行"));
        cursorPos.setClickable(true);
        Ui.addRipple(cursorPos, 0);
        cursorPos.setOnClickListener(v -> runFunctionAction("gotoLine"));
        analysisBar.addView(cursorPos);
        analysisDiv3 = barDivider();
        analysisBar.addView(analysisDiv3);
        analysisAiBtn = Ui.text(this, "AI 分析", 12, Ui.BLUE_DARK, true);
        analysisAiBtn.setBackground(null);
        analysisAiBtn.setPadding(Ui.dp(this, 8), Ui.dp(this, 2),
                Ui.dp(this, 8), Ui.dp(this, 2));
        analysisAiBtn.setMinHeight(Ui.dp(this, 44));
        analysisAiBtn.setGravity(Gravity.CENTER);
        Ui.addRipple(analysisAiBtn, 0);
        analysisAiBtn.setClickable(true);
        analysisAiBtn.setVisibility(View.GONE);
        analysisAiBtn.setOnClickListener(v -> aiAnalyzeIssues());
        LinearLayout.LayoutParams aiP = Ui.lp(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        aiP.setMarginStart(0);
        analysisBar.addView(analysisAiBtn, aiP);
        analysisBar.setOnClickListener(v -> showIssues());
        content.addView(analysisBar, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // Completion: flat text row, vertical dividers, no capsules.
        completionScroll = new HorizontalScrollView(this);
        // vc358: code completions stay LTR under RTL UI.
        completionScroll.setLayoutDirection(
                View.LAYOUT_DIRECTION_LTR);
        Ui.hFade(completionScroll);
        completionScroll.setHorizontalScrollBarEnabled(false);
        completionBar = Ui.row(this);
        completionBar.setLayoutDirection(
                View.LAYOUT_DIRECTION_LTR);
        completionBar.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
        // Centre when the strip fits the pane (tablet /
        // landscape), scroll as before when it does not:
        // fillViewport stretches the row to the pane and
        // gravity centres the keys inside it (vc291).
        completionScroll.setFillViewport(true);
        completionBar.setGravity(Gravity.CENTER);
        completionScroll.addView(completionBar);
        completionScroll.setVisibility(View.GONE);
        content.addView(completionScroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Symbol bar
        symbolScroll = new HorizontalScrollView(this);
        // vc358: code symbols stay LTR under RTL UI (Tab was
        // mirrored to the right edge, '(' half cut on the left).
        symbolScroll.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        Ui.hFade(symbolScroll);
        symbolScroll.setHorizontalScrollBarEnabled(false);
        symbolBar = Ui.row(this);
        symbolBar.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        // Flat symbol bar: 1 + 44 (key touch floor) + 1 = 46dp.
        symbolBar.setPadding(Ui.dp(this, 4), Ui.dp(this, 1), Ui.dp(this, 4), Ui.dp(this, 1));
        // Same centring as the completion strip (vc291):
        // keys hugged the left edge of a wide pane with the
        // right half empty.
        symbolScroll.setFillViewport(true);
        symbolBar.setGravity(Gravity.CENTER);
        symbolScroll.addView(symbolBar);
        content.addView(symbolScroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        buildSymbolBar();

        // Run FAB above symbol bar
        ImageView fab = new ImageView(this);
        runFab = fab;
        fab.setImageResource(R.drawable.ic_play);
        fab.setColorFilter(Ui.dark ? 0xFF191A18
                : android.graphics.Color.WHITE);
        fab.setScaleType(ImageView.ScaleType.CENTER);
        fab.setBackground(Ui.bg(Ui.BLUE, 999, this));
        Ui.clipRounded(fab, 999);
        fab.setContentDescription(
                I18n.t(this, "运行，长按调试运行"));
        Ui.pressable(fab);
        fab.setOnClickListener(v -> runCurrent());
        fab.setOnLongClickListener(v -> {
            Ui.notice(this, breakpoints.isEmpty()
                    ? "调试运行（将在第一行暂停）"
                    : "调试运行 · 断点 " + breakpointsText());
            runCurrent(true);
            return true;
        });
        // Landscape15: compact height (phone landscape,
        // ~178dp of editor) the 52dp FAB + companion
        // covered a third of the visible code rows at the
        // bottom right. 44dp (touch floor) there, 52dp
        // elsewhere; companion margin follows the size.
        boolean fabCompactL15 = Ui.isCompactHeight(this);
        int fabSizeL15 = fabCompactL15 ? 44 : 52;
        FrameLayout.LayoutParams fabP = new FrameLayout.LayoutParams(
                Ui.dp(this, fabSizeL15), Ui.dp(this, fabSizeL15));
        fabP.gravity = Gravity.BOTTOM | Gravity.END;
        fabP.setMarginEnd(Ui.dp(this, 16));
        // Clear of the symbol bar (and completion bar when it shows).
        fabP.bottomMargin = Ui.dp(this, 76);
        root.addView(fab, fabP);
        Ui.enter(fab, 120);
        // Companion button beside the run FAB: two-column function window.
        ImageView fabTools = new ImageView(this);
        fabToolsBtn = fabTools;
        fabTools.setImageResource(R.drawable.ic_tools);
        fabTools.setColorFilter(Ui.TEXT);
        fabTools.setScaleType(ImageView.ScaleType.CENTER);
        int ftp = Ui.dp(this, 11);
        fabTools.setPadding(ftp, ftp, ftp, ftp);
        fabTools.setBackground(Ui.bgStrokeWidth(Ui.panelColor(),
                Ui.panelBorder(), 999, 1.5f, this));
        Ui.clipRounded(fabTools, 999);
        fabTools.setContentDescription(I18n.t(this, "编辑功能"));
        Ui.pressable(fabTools);
        fabTools.setOnClickListener(v -> showFunctionWindow());
        FrameLayout.LayoutParams ftp2 = new FrameLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 44));
        ftp2.gravity = Gravity.BOTTOM | Gravity.END;
        ftp2.setMarginEnd(Ui.dp(this, fabCompactL15 ? 68 : 76));
        ftp2.bottomMargin = Ui.dp(this, 80);
        root.addView(fabTools, ftp2);
        // Split-height drags flip the compact tier without
        // recreating; re-derive FAB size on its own layout,
        // state-guarded so the resize cannot loop.
        final boolean[] fabCompactStateL15 = {fabCompactL15};
        fab.addOnLayoutChangeListener(
                (fabV15, fabL15, fabT15, fabR15, fabB15,
                        fabOl15, fabOt15, fabOr15,
                        fabOb15) -> {
                    boolean fabCompactNowL15 =
                            Ui.isCompactHeight(this);
                    if (fabCompactNowL15
                            == fabCompactStateL15[0]) {
                        return;
                    }
                    fabCompactStateL15[0] = fabCompactNowL15;
                    int fabSizeNowL15 = Ui.dp(this,
                            fabCompactNowL15 ? 44 : 52);
                    FrameLayout.LayoutParams fabLpNowL15 =
                            (FrameLayout.LayoutParams)
                                    fab.getLayoutParams();
                    if (fabLpNowL15 != null) {
                        fabLpNowL15.width = fabSizeNowL15;
                        fabLpNowL15.height = fabSizeNowL15;
                        fab.setLayoutParams(fabLpNowL15);
                    }
                    FrameLayout.LayoutParams toolsLpNowL15 =
                            (FrameLayout.LayoutParams)
                                    fabTools.getLayoutParams();
                    if (toolsLpNowL15 != null) {
                        toolsLpNowL15.setMarginEnd(Ui.dp(this,
                                fabCompactNowL15 ? 68 : 76));
                        fabTools.setLayoutParams(toolsLpNowL15);
                    }
                });

        buildDrawer(root);
        buildSidePanels(root);
        if (Ui.isWide(this)) {
            // Tablet/landscape: permanent navigation rail + editor
            // split. Margin must equal the actual rail width, and
            // rail items must not hide it (setDrawer(false) used to
            // leave a 300dp blank column where the rail had been).
            wideRail = true;
            FrameLayout.LayoutParams cp = (FrameLayout.LayoutParams) content.getLayoutParams();
            if (I18n.rtl(this)) cp.rightMargin = drawerWidth;
            else cp.leftMargin = drawerWidth;
            content.setLayoutParams(cp);
            ensureDrawerContent();
            drawerPanel.setVisibility(View.VISIBLE);
            drawerPanel.setTranslationX(0f);
            drawerOpen = true;
            if (drawerScrim != null) drawerScrim.setVisibility(View.GONE);
        }
        // Split-screen / fold drags within one orientation
        // and wide tier do not recreate (vc290), so the
        // drawer, rail margin and file-panel widths baked
        // from the opening window size went stale (rail
        // eating half a narrowed pane, file panel wider
        // than the window). Re-derive from the root's real
        // width on layout (vc291 landscape audit).
        root.addOnLayoutChangeListener(
                (rv2, rl2, rt2, rr2, rb2, orl2, ort2, orr2, orb2) -> {
                    if (rr2 - rl2 > 0) applyPanelWidths(rr2 - rl2);
                });
        Ui.safeBottom(root);
        setContentView(root);
        setupEditorWatcher();
        applyTheme();
    }

    /** Vertical hairline for the flat bottom bars. */
    private View barDivider() {
        View v = new View(this);
        v.setBackgroundColor(prefs != null && prefs.editorDark()
                ? 0xFF2A3648 : 0xFFDDE3EC);
        LinearLayout.LayoutParams p = Ui.lp(
                Math.max(1, Ui.dp(this, 1)), Ui.dp(this, 16));
        p.gravity = Gravity.CENTER_VERTICAL;
        v.setLayoutParams(p);
        return v;
    }

    /** Keep the run FAB clear of the stacked bottom bars
     *  (analysis + completion + symbol), whatever is showing. */
    private boolean fabMarginPending;

    private void updateFabMargin() {
        if (runFab == null || fabMarginPending) return;
        // Coalesced (288 hot-path): hideCompletion and the
        // bar show/hide paths call this in bursts and each
        // queued its own posted lambda. The pending pass
        // reads bar visibility/heights when it runs, so it
        // already sees the latest state; a change after it
        // runs calls updateFabMargin again as before.
        fabMarginPending = true;
        runFab.post(() -> {
            fabMarginPending = false;
            if (runFab == null) return;
            int h = Ui.dp(this, 12);
            if (symbolScroll != null) {
                h += symbolScroll.getHeight() > 0
                        ? symbolScroll.getHeight() : Ui.dp(this, 46);
            }
            if (analysisBar != null
                    && analysisBar.getVisibility() == View.VISIBLE) {
                h += analysisBar.getHeight() > 0
                        ? analysisBar.getHeight() : Ui.dp(this, 44);
            }
            if (completionScroll != null
                    && completionScroll.getVisibility() == View.VISIBLE) {
                h += completionScroll.getHeight() > 0
                        ? completionScroll.getHeight() : Ui.dp(this, 32);
            }
            FrameLayout.LayoutParams p = (FrameLayout.LayoutParams)
                    runFab.getLayoutParams();
            if (p != null && p.bottomMargin != h) {
                p.bottomMargin = h;
                runFab.setLayoutParams(p);
            }
            if (fabToolsBtn != null) {
                FrameLayout.LayoutParams tp = (FrameLayout.LayoutParams)
                        fabToolsBtn.getLayoutParams();
                if (tp != null && tp.bottomMargin != h + Ui.dp(this, 4)) {
                    tp.bottomMargin = h + Ui.dp(this, 4);
                    fabToolsBtn.setLayoutParams(tp);
                }
            }
        });
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(Ui.BORDER);
        v.setLayoutParams(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 1))));
        return v;
    }

    /**
     * Selection toolbar: replaces the normal top bar while code is
     * selected. Selection state lives per tab (selStart/selEnd), so
     * switching tabs hides it and switching back restores it.
     */
    private void buildSelectionBar(FrameLayout slot) {
        // Same surface, padding and icon size as the normal top bar:
        // selection mode swaps the bar in place, no coloured strip.
        selectionBar = Ui.row(this);
        selectionBar.setBackgroundColor(Ui.BG);
        selectionBar.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        selectionBar.setVisibility(View.GONE);
        ImageView back = Ui.iconBtn(this, R.drawable.ic_back, "取消选择");
        back.setOnClickListener(v -> {
            int at = editor.getSelectionEnd();
            editor.setSelection(at);
        });
        selectionBar.addView(back);
        // Count keeps its natural one-line width (never squeezed into
        // a vertical stack); the spacer absorbs leftover space and
        // icon widths shrink on narrow screens instead.
        selectionCount = Ui.text(this, "0 字", 13, Ui.MUTED, false);
        selectionCount.setSingleLine(true);
        selectionCount.setEllipsize(android.text.TextUtils.TruncateAt.END);
        selectionCount.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
        selectionBar.addView(selectionCount,
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        selectionBar.addView(selBtn(R.drawable.ic_cut, "剪切", () -> {
            shortcutCopy(true);
        }));
        selectionBar.addView(selBtn(R.drawable.ic_copy, "复制", () -> {
            shortcutCopy(false);
        }));
        selectionBar.addView(selBtn(R.drawable.ic_paste, "粘贴", this::pasteIntoEditor));
        selUndoBtn = selBtn(R.drawable.ic_undo, "撤销", this::doUndo);
        selectionBar.addView(selUndoBtn);
        selRedoBtn = selBtn(R.drawable.ic_redo, "重做", this::doRedo);
        selectionBar.addView(selRedoBtn);
        selectionBar.addView(selBtn(R.drawable.ic_sparkle, "AI 解释", () ->
                askAi("解释这段 Python 代码：\n```python\n" + selectedText() + "\n```")));
        // 277, audit P2-40: anchor the menu (and its 名称菜单
        // submenu) to the 更多 button itself, not the whole bar,
        // so it opens under the finger on wide/landscape screens.
        selectionBar.addView(selBtnView(R.drawable.ic_dots, "更多", anchor -> {
            Ui.showMenu(this, anchor, "选中代码", Arrays.asList(
                    new Ui.MenuItem(R.drawable.ic_undo, "撤销",
                            this::doUndo),
                    new Ui.MenuItem(R.drawable.ic_redo, "重做",
                            this::doRedo),
                    new Ui.MenuItem(R.drawable.ic_comment, "注释 / 取消注释",
                            this::toggleComment),
                    new Ui.MenuItem(R.drawable.ic_select_all, "全选",
                            () -> editor.setSelection(0, editor.getText().length())),
                    new Ui.MenuItem(R.drawable.ic_share, "分享", this::shareSelection),
                    new Ui.MenuItem(R.drawable.ic_play, "运行选中", this::runSelection),
                    new Ui.MenuItem(R.drawable.ic_goto, "跳转到定义",
                            this::gotoDefinition),
                    new Ui.MenuItem(R.drawable.ic_code, "名称菜单",
                            () -> showNameMenu(anchor))
            ), false);
        }));
        // 8 icons at the 44dp touch floor on one line; the count
        // flexes/ellipsizes between back and the action icons.
        // Window/pane width, not display width, and re-derived
        // on layout: split drags do not recreate, so a bar
        // built wide kept 44dp icons (8 x 44 = 352dp) in a
        // 320dp pane and squeezed the count to zero (vc291).
        applySelectionIconSize(getResources().getConfiguration()
                .screenWidthDp);
        selectionBar.addOnLayoutChangeListener(
                (sv2, sl2, st2, sr2, sb2, osl2, ost2, osr2, osb2) -> {
                    int barDp = (int) ((sr2 - sl2) / getResources()
                            .getDisplayMetrics().density);
                    if (barDp > 0) applySelectionIconSize(barDp);
                });
        slot.addView(selectionBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private ImageView selBtn(int icon, String desc, Runnable action) {
        return selBtnView(icon, desc, v -> action.run());
    }

    private ImageView selBtnView(int icon, String desc,
                                 View.OnClickListener action) {
        ImageView iv = Ui.iconBtn(this, icon, desc);
        iv.setOnClickListener(action);
        return iv;
    }

    private void updateSelectionBar() {
        if (selectionBar == null || editor == null) return;
        int start = editor.getSelectionStart();
        int end = editor.getSelectionEnd();
        boolean selecting = start >= 0 && end > start;
        boolean visibilityChanged = false;
        if (selecting) {
            String countLabel = (end - start) + " 字";
            if (!countLabel.equals(selectionCount.getText().toString())) {
                selectionCount.setText(countLabel);
                selectionCount.setContentDescription(I18n.t(this, 
                        "已选中 " + (end - start) + " 字"));
            }
            if (selectionBar.getVisibility() != View.VISIBLE) {
                selectionBar.animate().cancel();
                selectionBar.setAlpha(1f);
                selectionBar.setTranslationY(0f);
                selectionBar.setVisibility(View.VISIBLE);
                topBarView.setVisibility(View.GONE);
                visibilityChanged = true;
            }
        } else if (selectionBar.getVisibility() == View.VISIBLE) {
            selectionBar.setVisibility(View.GONE);
            topBarView.setVisibility(View.VISIBLE);
            visibilityChanged = true;
        }
        if (visibilityChanged) guardLayout();
    }

    private String selectedText() {
        int start = Math.max(0, editor.getSelectionStart());
        int end = Math.max(start, editor.getSelectionEnd());
        return editor.getText().subSequence(start, end).toString();
    }

    private void shortcutCopy(boolean cut) {
        String text = selectedText();
        if (text.isEmpty()) return;
        if (!Ui.copyToClipboard(this, "PyNova 代码", text)) {
            Ui.notice(this, "选中内容太长，复制失败（超过剪贴板上限）");
            return;
        }
        if (cut) {
            int start = editor.getSelectionStart();
            pushUndoSnapshot();
            applyingEdit = true;
            try {
                editor.getText().delete(start, editor.getSelectionEnd());
                editor.setSelection(start);
            } finally {
                applyingEdit = false;
            }
            afterEdit();
            stabilizeEditorLayout(start);
        } else {
            // 复制后自动取消选中，光标落到选区末尾。
            editor.setSelection(editor.getSelectionEnd());
            updateSelectionBar();
        }
        Ui.notice(this, cut ? "已剪切" : "已复制");
    }

    private void pasteIntoEditor() {
        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                getSystemService(android.content.Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip() || cm.getPrimaryClip().getItemCount() == 0) {
            Ui.notice(this, "剪贴板是空的");
            return;
        }
        CharSequence t = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
        if (t == null || t.length() == 0) return;
        int start = Math.max(0, editor.getSelectionStart());
        int end = Math.max(start, editor.getSelectionEnd());
        if (editor.getText().subSequence(start, end).toString()
                .equals(t.toString())) return;
        if (editorInsertTooLarge(editor.getText().length()
                - (end - start) + t.length())) return;
        pushUndoSnapshot();
        applyingEdit = true;
        try {
            editor.getText().replace(start, end, t);
            editor.setSelection(start + t.length());
        } finally {
            applyingEdit = false;
        }
        afterEdit();
        stabilizeEditorLayout(start);
    }

    private void shareSelection() {
        String text = selectedText();
        if (text.isEmpty()) return;
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TEXT, text);
        startActivity(Intent.createChooser(intent, "分享选中代码"));
    }

    /** Temp run dir (TempFiles rules: bounded + aged cleanup). */
    private File tempRunDirCleaned() {
        return TempFiles.dir(this);
    }

    private void runSelection() {
        writeAiContext();
        String text = selectedText();
        if (text.trim().isEmpty()) return;
        try {
            File dir = tempRunDirCleaned();
            File runFile = new File(dir, "selection.py");
            Io.write(runFile, text.endsWith("\n") ? text : text + "\n");
            File root = projectRootDir();
            Intent intent = new Intent(this, ConsoleActivity.class);
            intent.putExtra("mode", "run");
            intent.putExtra("path", runFile.getAbsolutePath());
            intent.putExtra("snapshotLabel", "运行快照（临时副本）· 选中代码");
            intent.putExtra("workDir",
                    (root != null ? root : dir).getAbsolutePath());
            intent.putExtra("cwd", (root != null ? root : dir).getAbsolutePath());
            intent.putExtra("env", envJson("", root != null ? root : dir, runFile));
            startActivityForResult(intent, REQ_CONSOLE);
        } catch (Exception e) {
            Ui.notice(this, "运行准备失败：" + e.getMessage());
        }
    }

    private void selectWordAtCursor() {
        CharSequence text = editor.getText();
        int cursor = Math.max(0, Math.min(editor.getSelectionStart(), text.length()));
        int start = cursor;
        while (start > 0) {
            char c = text.charAt(start - 1);
            if (Character.isLetterOrDigit(c) || c == '_') start--;
            else break;
        }
        int end = cursor;
        while (end < text.length()) {
            char c = text.charAt(end);
            if (Character.isLetterOrDigit(c) || c == '_') end++;
            else break;
        }
        if (end > start) {
            final int selStart = start;
            final int selEnd = end;
            editor.post(() -> editor.setSelection(selStart, selEnd));
        }
    }

    private void buildFindBar(LinearLayout content) {
        findBar = Ui.col(this);
        findBar.setBackgroundColor(Ui.BG);
        findBar.setPaddingRelative(Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
        // Wide pane: find/replace inputs stretched ~1000dp
        // with the action buttons a screen away from the
        // text. Centre at a readable measure, responsive
        // to rotation / split drags (vc291 landscape audit).
        Ui.applySidePad(findBar,
                () -> Ui.capForWidth(this, 760, 880), 12);
        findBar.setVisibility(View.GONE);
        LinearLayout row1 = Ui.row(this);
        ImageView findIcon = new ImageView(this);
        findIcon.setImageResource(R.drawable.ic_find);
        findIcon.setColorFilter(Ui.MUTED);
        int ip = Ui.dp(this, 8);
        findIcon.setPadding(ip, ip, ip, ip);
        if (Ui.isNarrow(this)) findIcon.setVisibility(View.GONE);
        row1.addView(findIcon, Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        findInput = smallInput("查找");
        row1.addView(findInput, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        findCount = Ui.text(this, "0/0", 13, Ui.MUTED, true);
        findCount.setGravity(Gravity.CENTER);
        findCount.setPaddingRelative(Ui.dp(this, 8), 0, Ui.dp(this, 4), 0);
        findCount.setMinWidth(Ui.dp(this, 44));
        row1.addView(findCount);
        findInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void afterTextChanged(android.text.Editable e) {
                updateFindCount();
            }
        });
        ImageView prev = Ui.iconBtn(this, R.drawable.ic_chevron, "上一个");
        prev.setRotation(180f);
        prev.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        prev.setOnClickListener(v -> findNext(false));
        row1.addView(prev);
        ImageView next = Ui.iconBtn(this, R.drawable.ic_chevron, "下一个");
        next.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        next.setOnClickListener(v -> findNext(true));
        row1.addView(next);
        ImageView close = Ui.iconBtn(this, R.drawable.ic_close, "关闭查找");
        close.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        close.setOnClickListener(v -> {
            findBar.setVisibility(View.GONE);
            if (editor != null) editor.requestFocus();
        });
        row1.addView(close);
        findBar.addView(row1);
        LinearLayout row2 = Ui.row(this);
        findCaseChip = findOptionChip("Aa", "区分大小写",
                prefs.findCase(), v -> prefs.setFindCase(v));
        row2.addView(findCaseChip);
        findWordChip = findOptionChip("全词", "全词匹配",
                prefs.findWord(), v -> prefs.setFindWord(v));
        row2.addView(findWordChip);
        findRegexChip = findOptionChip(".*", "正则表达式",
                prefs.findRegex(), v -> prefs.setFindRegex(v));
        row2.addView(findRegexChip);
        // Landscape19: the narrow/wide structure was baked at
        // build -- dragging a split pane under 360dp kept
        // chips + replace input + both buttons on one row
        // (input squeezed to a sliver), and widening kept the
        // three-row form eating editor height. The replace
        // controls now reparent between row2 and their own
        // row on a pane-width tier flip; the same views move,
        // so typed text, selection and focus survive.
        final LinearLayout replaceRowL19 = Ui.row(this);
        replaceInput = smallInput("替换为");
        final View repSpacer1L19 = Ui.spacer(this, 6, 1);
        TextView rep = flatTextBtn("替换", false);
        rep.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        rep.setOnClickListener(v -> replaceOne());
        final View repSpacer2L19 = Ui.spacer(this, 6, 1);
        TextView repAll = flatTextBtn("全部替换", true);
        repAll.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        repAll.setOnClickListener(v -> replaceAll());
        final View repSpacer3L19 = Ui.spacer(this, 4, 1);
        final View repLeadSpacerL19 = Ui.spacer(this, 4, 1);
        final View[] repPartsL19 = {replaceInput, repSpacer1L19,
                rep, repSpacer2L19, repAll, repSpacer3L19};
        // batch4: at exactly 360dp isNarrow() is false, so
        // chips+input+two buttons shared one row and the
        // replace input squeezed to 8dp (invisible, hint
        // clipped). The one-row form needs ~480dp; below
        // that the replace controls get their own row.
        final java.util.function.BooleanSupplier findNarrowB4 =
                () -> getResources().getConfiguration()
                        .screenWidthDp < 480;
        final boolean[] findNarrowL19 = {!findNarrowB4.getAsBoolean()};
        final Runnable layoutFindL19 = () -> {
            boolean narrowL19 = findNarrowB4.getAsBoolean();
            if (narrowL19 == findNarrowL19[0]) return;
            findNarrowL19[0] = narrowL19;
            findIcon.setVisibility(narrowL19
                    ? View.GONE : View.VISIBLE);
            if (repLeadSpacerL19.getParent() instanceof ViewGroup) {
                ((ViewGroup) repLeadSpacerL19.getParent())
                        .removeView(repLeadSpacerL19);
            }
            for (View partL19 : repPartsL19) {
                if (partL19.getParent() instanceof ViewGroup) {
                    ((ViewGroup) partL19.getParent())
                            .removeView(partL19);
                }
            }
            if (replaceRowL19.getParent() instanceof ViewGroup) {
                ((ViewGroup) replaceRowL19.getParent())
                        .removeView(replaceRowL19);
            }
            if (row2.getParent() instanceof ViewGroup) {
                ((ViewGroup) row2.getParent()).removeView(row2);
            }
            LinearLayout.LayoutParams r2L19 = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            r2L19.topMargin = Ui.dp(this, 2);
            r2L19.setMarginStart(narrowL19 ? 0 : Ui.dp(this, 40));
            findBar.addView(row2, r2L19);
            LinearLayout hostL19 = narrowL19 ? replaceRowL19 : row2;
            if (narrowL19) {
                LinearLayout.LayoutParams r3L19 = Ui.lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                r3L19.topMargin = Ui.dp(this, 2);
                findBar.addView(replaceRowL19, r3L19);
            } else {
                row2.addView(repLeadSpacerL19);
            }
            hostL19.addView(replaceInput, Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            hostL19.addView(repSpacer1L19);
            hostL19.addView(rep);
            hostL19.addView(repSpacer2L19);
            hostL19.addView(repAll);
            hostL19.addView(repSpacer3L19);
        };
        layoutFindL19.run();
        findBar.addOnLayoutChangeListener(
                (findVL19, findLL19, findTL19, findRL19,
                        findBL19, findOlL19, findOtL19,
                        findOrL19, findObL19) -> {
                    if (findNarrowB4.getAsBoolean()
                            != findNarrowL19[0]) {
                        findBar.post(layoutFindL19);
                    }
                });
        content.addView(findBar, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private TextView flatTextBtn(String label, boolean primary) {
        TextView b = Ui.text(this, label, 14,
                primary ? Ui.BLUE_DARK : Ui.TEXT, primary);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(Ui.dp(this, 44));
        b.setClickable(true);
        Ui.addRipple(b, 8);
        return b;
    }

    private EditText smallInput(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextSize(14);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.FAINT);
        e.setBackground(null);
        e.setMinimumHeight(Ui.dp(this, 44));
        e.setPadding(Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8));
        return e;
    }

    private String symbolBarSig = "";
    // Last applyTheme inputs: onResume reapplies on every
    // return, and setTextSize/setTypeface/setLineSpacing
    // each force a full editor relayout even when nothing
    // changed (perf audit P1-7 resume burst).
    private String lastApplyThemeSig;

    private void buildSymbolBar() {
        // onResume calls this every return; unchanged shortcut
        // keys + theme keep the existing views (no rebuild
        // jank). Signature from the stored raw JSON (303
        // hot-path6): shortcutKeys() parsed the JSON -- or
        // built 33 default key objects -- plus a toString()
        // reserialize on every resume just to compare. The
        // raw string changes exactly when the keys do; an
        // unparseable raw still falls back to defaults in
        // shortcutKeys() below, as before.
        // 298b: key cap widens on tablet (below), so the
        // rebuild signature must carry the width tier --
        // rotating kept the phone cap baked in the views.
        String sig = prefs.shortcutKeysRaw() + "|" + Ui.TEXT
                + "|" + Ui.BORDER + "|" + Ui.columnCount(this);
        if (sig.equals(symbolBarSig) && symbolBar.getChildCount() > 0) {
            return;
        }
        symbolBarSig = sig;
        org.json.JSONArray keys = prefs.shortcutKeys();
        symbolBar.removeAllViews();
        for (int i = 0; i < keys.length(); i++) {
            org.json.JSONObject k = keys.optJSONObject(i);
            if (k == null) continue;
            String title = k.optString("title", "");
            if (title.isEmpty()) continue;
            TextView b = Ui.text(this, title, 13, Ui.TEXT, false);
            b.setGravity(Gravity.CENTER);
            b.setSingleLine(true);
            // P2-55: custom long titles ellipsize at 96dp instead
            // of hard-clipping; full title in description and on
            // long-press when the key has no long-press action.
            b.setEllipsize(android.text.TextUtils.TruncateAt.END);
            b.setMaxWidth(Ui.dp(this,
                    Ui.columnCount(this) >= 3 ? 144
                            : Ui.twoColumn(this) ? 120 : 96));
            b.setContentDescription(title);
            b.setMinWidth(Ui.dp(this, title.length() > 2 ? 52 : 44));
            b.setMinHeight(Ui.dp(this, 44));
            b.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
            b.setBackground(null);
            Ui.addRipple(b, 0);
            b.setClickable(true);
            Ui.pressable(b);
            b.setOnClickListener(v -> runShortcut(
                    k.optString("st", "insert"), k.optString("sv", title)));
            b.setOnLongClickListener(v -> {
                String lt = k.optString("lt", "none");
                if ("none".equals(lt)) {
                    if (title.length() > 6) {
                        Ui.notice(this, title);
                        return true;
                    }
                    return false;
                }
                runShortcut(lt, k.optString("lv", ""));
                return true;
            });
            symbolBar.addView(b, Ui.lp(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 44)));
            View divider = new View(this);
            divider.setBackgroundColor(Ui.BORDER);
            LinearLayout.LayoutParams dlp = Ui.lp(Math.max(1, Ui.dp(this, 1)),
                    Ui.dp(this, 14));
            dlp.gravity = Gravity.CENTER_VERTICAL;
            symbolBar.addView(divider, dlp);
        }
    }

    private void runShortcut(String type, String value) {
        if (!"copy".equals(value)) finishComposing();
        if ("insert".equals(type)) { insertTemplate(value); return; }
        if (!"action".equals(type)) return;
        switch (value == null ? "" : value) {
            case "tab": insertTemplate("$T"); break;
            case "copyLine": lineOp(0); break;
            case "cutLine": lineOp(1); break;
            case "dupLine": lineOp(2); break;
            case "delLine": lineOp(3); break;
            case "paste": pasteClipboard(); break;
            case "copy": shortcutCopySel(false); break;
            case "cut": shortcutCopySel(true); break;
            case "indent": shiftIndent(true); break;
            case "outdent": shiftIndent(false); break;
            case "comment": toggleComment(); break;
            case "format": formatCurrent(); break;
            case "home": moveCursorLine(true); break;
            case "end": moveCursorLine(false); break;
            case "left": moveCursor(-1); break;
            case "right": moveCursor(1); break;
            case "up": moveCursorLineDelta(-1); break;
            case "down": moveCursorLineDelta(1); break;
            case "bracket": jumpBracket(); break;
            case "selectAll": editor.selectAll(); break;
            case "undo": doUndo(); break;
            case "redo": doRedo(); break;
            case "save": saveCurrent(true); break;
            case "run": runCurrent(); break;
            default: break;
        }
        editor.requestFocus();
    }

    /** Insert template: $$ cursor, $S..$E selection span, $T tab.
     *  $S also expands to the selected text when no $E follows. */
    private void insertTemplate(String tpl) {
        finishComposing();
        if (tpl == null || tpl.isEmpty()) return;
        int start = Math.max(0, editor.getSelectionStart());
        int end = Math.max(start, editor.getSelectionEnd());
        // Symbol-bar bracket/quote chain (whole): stored shortcut
        // templates may be a bare "(" / "'" / ")" from older
        // defaults, bypassing the typing auto-pair watcher.
        // Opening/quote wraps the selection (or pairs empty) with
        // the cursor/selection kept inside; closing steps over an
        // existing auto-paired closer instead of doubling it and
        // burying the cursor between "))".
        if (tpl.length() == 1) {
            char c = tpl.charAt(0);
            String pair = c == '(' ? "()" : c == '[' ? "[]"
                    : c == '{' ? "{}" : c == '\'' ? "''"
                    : c == '"' ? "\"\"" : null;
            if (pair != null) {
                tpl = pair.charAt(0) + "$S$$" + pair.charAt(1) + "$E";
            } else if (c == ')' || c == ']' || c == '}') {
                if (start == end && end < editor.getText().length()
                        && editor.getText().charAt(end) == c) {
                    editor.setSelection(end + 1);
                    editor.requestFocus();
                    editorScrolling = false;
                    editor.post(() -> {
                        editor.setCursorVisible(true);
                        editor.invalidate();
                    });
                    return;
                }
            }
        }
        String selected = editor.getText().subSequence(start, end).toString();
        StringBuilder tab = new StringBuilder();
        for (int i = 0; i < prefs.tabWidth(); i++) tab.append(' ');
        boolean hasSpan = tpl.contains("$S") && tpl.contains("$E")
                && tpl.indexOf("$S") < tpl.indexOf("$E");
        StringBuilder out = new StringBuilder();
        int cursor = -1, selStart = -1, selEnd = -1;
        for (int i = 0; i < tpl.length();) {
            if (tpl.startsWith("$$", i)) { cursor = out.length(); i += 2; }
            else if (tpl.startsWith("$T", i)) { out.append(tab); i += 2; }
            else if (tpl.startsWith("$S", i)) {
                if (hasSpan) { selStart = out.length(); out.append(selected); }
                else out.append(selected);
                i += 2;
            } else if (tpl.startsWith("$E", i)) {
                if (hasSpan) selEnd = out.length();
                i += 2;
            } else { out.append(tpl.charAt(i)); i++; }
        }
        pushUndoSnapshot();
        applyingEdit = true;
        try {
            editor.getText().replace(start, end, out.toString());
            if (selStart >= 0 && selEnd > selStart
                    && !selected.isEmpty()) {
                editor.setSelection(start + selStart, start + selEnd);
            } else {
                editor.setSelection(start + (cursor >= 0
                        ? cursor : out.length()));
            }
        } finally { applyingEdit = false; }
        editor.requestFocus();
        // Symbol tap can leave editorScrolling/cursor-hidden from
        // a just-finished scroll; selection must stay visible.
        editorScrolling = false;
        final int keepStart = editor.getSelectionStart();
        final int keepEnd = editor.getSelectionEnd();
        editor.post(() -> {
            if (editor.getSelectionStart() != keepStart
                    || editor.getSelectionEnd() != keepEnd) {
                editor.setSelection(keepStart, keepEnd);
            }
            if (editor.hasFocus()) editor.setCursorVisible(true);
            editor.invalidate();
        });
        afterEdit(true);
    }

    private int[] lineRange(int pos) {
        CharSequence t = editor.getText();
        int s = Math.min(pos, t.length());
        while (s > 0 && t.charAt(s - 1) != '\n') s--;
        int e = Math.min(pos, t.length());
        while (e < t.length() && t.charAt(e) != '\n') e++;
        return new int[]{s, e};
    }

    /** 0 copy, 1 cut, 2 duplicate, 3 delete. A multi-line
     *  selection acts on every touched line as one undo step;
     *  a caret (or single-line selection) keeps line behaviour. */
    private void lineOp(int op) {
        int pos = Math.max(0, editor.getSelectionStart());
        int selEnd = Math.max(pos, editor.getSelectionEnd());
        int[] r = lineRange(pos);
        int[] rEnd = lineRange(selEnd > pos && selEnd > 0
                && editor.getText().charAt(selEnd - 1) == '\n'
                ? selEnd - 1 : selEnd);
        int blockStart = r[0];
        int blockEnd = rEnd[1];
        String line = editor.getText()
                .subSequence(blockStart, blockEnd).toString();
        if ((op == 0 || op == 1) && !setClipboard(line)) {
            // Copy failed (clipboard cap): a cut must not
            // delete text that never reached the clipboard.
            return;
        }
        if (op == 0) {
            Ui.notice(this, blockEnd > r[1] ? "已复制选中行" : "已复制行");
            return;
        }
        if (op == 2 && editorInsertTooLarge(
                editor.getText().length() + line.length() + 1)) return;
        pushUndoSnapshot();
        applyingEdit = true;
        try {
            if (op == 2) {
                editor.getText().insert(blockEnd, "\n" + line);
                editor.setSelection(Math.min(editor.getText().length(),
                        pos + line.length() + 1),
                        Math.min(editor.getText().length(),
                                selEnd + line.length() + 1));
            } else {
                int delEnd = blockEnd < editor.getText().length()
                        ? blockEnd + 1 : blockEnd;
                int delStart = blockStart;
                if (delEnd == blockEnd && delStart > 0) delStart--;
                editor.getText().delete(delStart, delEnd);
                editor.setSelection(Math.min(delStart,
                        editor.getText().length()));
            }
        } finally { applyingEdit = false; }
        afterEdit(true);
    }

    private boolean setClipboard(String text) {
        boolean ok = Ui.copyToClipboard(this, "code", text);
        if (!ok) {
            Ui.notice(this, "内容太长，复制失败（超过剪贴板上限）");
        }
        return ok;
    }

    private void pasteClipboard() {
        android.content.ClipboardManager cm =
                (android.content.ClipboardManager)
                        getSystemService(CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) return;
        CharSequence cs = cm.getPrimaryClip().getItemAt(0)
                .coerceToText(this);
        if (cs == null) return;
        int s0 = Math.max(0, editor.getSelectionStart());
        int e0 = Math.max(s0, editor.getSelectionEnd());
        if (editorInsertTooLarge(editor.getText().length()
                - (e0 - s0) + cs.length())) return;
        pushUndoSnapshot();
        applyingEdit = true;
        try {
            editor.getText().replace(s0, e0, cs.toString());
            editor.setSelection(s0 + cs.length());
        } finally { applyingEdit = false; }
        afterEdit(true);
    }

    private void shortcutCopySel(boolean cut) {
        int s = Math.max(0, editor.getSelectionStart());
        int e = Math.max(s, editor.getSelectionEnd());
        if (e <= s) { lineOp(cut ? 1 : 0); return; }
        if (!setClipboard(editor.getText()
                .subSequence(s, e).toString())) return;
        if (cut) {
            pushUndoSnapshot();
            applyingEdit = true;
            try {
                editor.getText().delete(s, e);
                editor.setSelection(s);
            } finally { applyingEdit = false; }
            afterEdit(true);
        }
    }

    private void shiftIndent(boolean in) {
        int s = Math.max(0, editor.getSelectionStart());
        int e = Math.max(s, editor.getSelectionEnd());
        CharSequence t = editor.getText();
        int firstLine = lineRange(s)[0];
        int lastPos = e > s && e > 0 && t.charAt(e - 1) == '\n' ? e - 1 : e;
        int lastLine = lineRange(lastPos)[0];
        StringBuilder tabB = new StringBuilder();
        for (int i = 0; i < prefs.tabWidth(); i++) tabB.append(' ');
        String tab = tabB.toString();
        // Collect every touched line start first; editing from the
        // last line backwards keeps earlier offsets valid. One undo
        // step for the whole block (multi-line indent used to move
        // only the first line and break the block).
        java.util.ArrayList<Integer> starts = new java.util.ArrayList<>();
        for (int p = firstLine; p <= lastLine; ) {
            starts.add(p);
            int nl = p;
            while (nl < t.length() && t.charAt(nl) != '\n') nl++;
            if (nl >= t.length()) break;
            p = nl + 1;
        }
        if (in && editorInsertTooLarge(t.length()
                + starts.size() * tab.length())) return;
        pushUndoSnapshot();
        applyingEdit = true;
        int firstDelta = 0;
        int totalDelta = 0;
        try {
            for (int i = starts.size() - 1; i >= 0; i--) {
                int ls = starts.get(i);
                if (in) {
                    // Blank lines stay blank (no trailing spaces).
                    int le = ls;
                    while (le < editor.getText().length()
                            && editor.getText().charAt(le) != '\n') le++;
                    if (editor.getText().subSequence(ls, le)
                            .toString().trim().isEmpty()
                            && starts.size() > 1) continue;
                    editor.getText().insert(ls, tab);
                    totalDelta += tab.length();
                    if (i == 0) firstDelta = tab.length();
                } else {
                    CharSequence cur = editor.getText();
                    int remove = 0;
                    while (remove < tab.length() && ls + remove < cur.length()
                            && cur.charAt(ls + remove) == ' ') remove++;
                    if (remove == 0 && ls < cur.length()
                            && cur.charAt(ls) == '\t') remove = 1;
                    if (remove > 0) {
                        editor.getText().delete(ls, ls + remove);
                        totalDelta -= remove;
                        if (i == 0) firstDelta = -remove;
                    }
                }
            }
            int ns = Math.max(firstLine, s + firstDelta);
            int ne = Math.max(ns, e + totalDelta);
            editor.setSelection(Math.min(ns, editor.getText().length()),
                    Math.min(ne, editor.getText().length()));
        } finally { applyingEdit = false; }
        afterEdit(true);
    }

    private void moveCursorLine(boolean home) {
        int pos = Math.max(0, editor.getSelectionStart());
        int[] r = lineRange(pos);
        editor.setSelection(home ? r[0] : r[1]);
    }

    private void moveCursor(int delta) {
        int pos = Math.max(0, editor.getSelectionStart());
        editor.setSelection(Math.max(0, Math.min(
                editor.getText().length(), pos + delta)));
    }

    private void moveCursorLineDelta(int delta) {
        int pos = Math.max(0, editor.getSelectionStart());
        int[] r = lineRange(pos);
        int col = pos - r[0];
        int target = delta < 0 ? r[0] - 1 : r[1] + 1;
        if (target < 0 || target > editor.getText().length()) return;
        int[] tr = lineRange(target);
        editor.setSelection(Math.min(tr[0] + col, tr[1]));
    }

    private void jumpBracket() {
        CharSequence t = editor.getText();
        int pos = Math.max(0, editor.getSelectionStart());
        String opens = "([{", closes = ")]}";
        int at = -1;
        if (pos < t.length() && (opens.indexOf(t.charAt(pos)) >= 0
                || closes.indexOf(t.charAt(pos)) >= 0)) at = pos;
        else if (pos > 0 && (opens.indexOf(t.charAt(pos - 1)) >= 0
                || closes.indexOf(t.charAt(pos - 1)) >= 0)) at = pos - 1;
        if (at < 0) { Ui.notice(this, "光标处没有括号"); return; }
        char c = t.charAt(at);
        boolean forward = opens.indexOf(c) >= 0;
        char pair = forward ? closes.charAt(opens.indexOf(c))
                : opens.charAt(closes.indexOf(c));
        int depth = 0;
        for (int i = at; i >= 0 && i < t.length();
                i += forward ? 1 : -1) {
            char ch = t.charAt(i);
            if (ch == c) depth++;
            else if (ch == pair && --depth == 0) {
                editor.setSelection(i);
                editor.requestFocus();
                editorScrolling = false;
                editor.post(() -> {
                    editor.setCursorVisible(true);
                    editor.invalidate();
                });
                return;
            }
        }
        Ui.notice(this, "没有配对括号");
    }

    // ---------- Drawer ----------

    private void buildDrawer(FrameLayout root) {
        drawerScrim = new FrameLayout(this);
        drawerScrim.setBackgroundColor(0x66000000);
        drawerScrim.setVisibility(View.GONE);
        drawerScrim.setOnClickListener(v -> setDrawer(false));
        root.addView(drawerScrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        drawerPanel = Ui.col(this);
        drawerPanel.setBackgroundColor(Ui.panelColor());
        drawerPanel.setVisibility(View.GONE);
        // Wide split: editor first. Rail capped at 252dp / 28% of
        // the width (was 320dp / 38%, which starved the editor in
        // phone landscape); file names ellipsize inside it.
        // 298b: very wide tablets (>=1080dp) get a 284dp
        // rail; 252dp truncated file names beside a
        // 1000dp editor. applyPanelWidths mirrors this.
        drawerWidth = Math.min(Ui.dp(this, Ui.isWide(this)
                        ? (Ui.columnCount(this) >= 3 ? 284 : 252)
                        : 320),
                (int) (Ui.windowWidthPx(this)
                        * (Ui.isWide(this) ? 0.28f : 0.82f)));
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
                drawerWidth, ViewGroup.LayoutParams.MATCH_PARENT);
        p.gravity = Gravity.START;
        root.addView(drawerPanel, p);
    }

    /** Build the drawer menu content once, on first open
     *  (or immediately for the wide permanent rail). */
    private void ensureDrawerContent() {
        if (drawerContentBuilt || drawerPanel == null) return;
        drawerContentBuilt = true;
        ScrollView scroll = new ScrollView(this);
        drawerScroll = scroll;
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout menu = Ui.col(this);
        drawerMenu = menu;
        menu.setPadding(Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16));
        scroll.addView(menu);
        drawerPanel.addView(scroll, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout brandRow = Ui.row(this);
        FrameLayout logo = new FrameLayout(this);
        ImageView logoIcon = new ImageView(this);
        // Formal double-snake launcher icon, same as the desktop.
        logoIcon.setImageResource(R.mipmap.ic_launcher);
        logo.addView(logoIcon, new FrameLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)));
        brandRow.addView(logo, Ui.lp(Ui.dp(this, 48), Ui.dp(this, 48)));
        brandRow.addView(Ui.spacer(this, 12, 1));
        LinearLayout brandTexts = Ui.col(this);
        brandTexts.addView(Ui.text(this, "PyNova", 24, Ui.TEXT, true));
        // vc359: the wide rail is capped at 28% of the window
        // (~180dp on a landscape phone), so the full brand
        // line and IDE label ellipsised to "Python 解释器…"
        // / "IDE 工具（…". Short forms there; the portrait
        // drawer (320dp) keeps the full text.
        TextView brandSub = Ui.text(this, wideRail
                ? "Python 编辑器" : "Python 解释器 · 编辑器",
                13, Ui.MUTED, false);
        brandSub.setSingleLine(true);
        brandSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams bs = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bs.topMargin = Ui.dp(this, 4);
        brandTexts.addView(brandSub, bs);
        brandRow.addView(brandTexts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        menu.addView(brandRow);


        menu.addView(drawerSection("运行"));
        menu.addView(drawerItem(R.drawable.ic_code, "解释器",
                () -> { setDrawer(false); openRepl(); }));
        menu.addView(drawerItem(R.drawable.ic_terminal, "终端",
                () -> { setDrawer(false); startActivity(new Intent(this, TerminalActivity.class)); }));

        menu.addView(drawerSection("工具"));
        menu.addView(drawerItem(R.drawable.ic_outline,
                wideRail ? "IDE 工具" : "IDE 工具（项目）", () -> {
            setDrawer(false);
            showIdeTools(null);
        }));
        menu.addView(drawerItem(R.drawable.ic_download, "Pip 装包",
                () -> { setDrawer(false); startActivity(new Intent(this, PipActivity.class)); }));
        menu.addView(drawerItem(R.drawable.ic_package, "打包成 App",
                () -> { setDrawer(false); startActivity(new Intent(this, PackagingActivity.class)); }));
        menu.addView(drawerItem(R.drawable.ic_tools, "工具箱",
                () -> { setDrawer(false); startActivity(new Intent(this, ToolsActivity.class)); }));
        menu.addView(drawerItem(R.drawable.ic_layout, "桌面小组件",
                () -> { setDrawer(false); startActivity(new Intent(this, WidgetConfigActivity.class)); }));
        menu.addView(drawerItem(R.drawable.ic_globe, "浏览器",
                () -> { setDrawer(false); startActivity(new Intent(this, FingerprintActivity.class)); }));
        menu.addView(drawerItem(R.drawable.ic_sparkle, "AI 助手", () -> {
            setDrawer(false);
            openMainAiChat();
        }));
        menu.addView(drawerItem(R.drawable.ic_layers, "示例",
                () -> {
                    setDrawer(false);
                    startActivityForResult(new Intent(this, ExamplesActivity.class), REQ_EXAMPLES);
                }));

        menu.addView(drawerItem(R.drawable.ic_book, "学习",
                () -> {
                    setDrawer(false);
                    startActivityForResult(new Intent(this, LearnActivity.class), REQ_LEARN);
                }));
        menu.addView(drawerItem(R.drawable.ic_gear, "设置",
                () -> { setDrawer(false); startActivity(new Intent(this, SettingsActivity.class)); }));
    }

    private TextView drawerSection(String s) {
        TextView t = Ui.text(this, s, 13, Ui.MUTED, true);
        LinearLayout.LayoutParams p = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, 14);
        p.bottomMargin = Ui.dp(this, 4);
        p.setMarginStart(Ui.dp(this, 4));
        t.setLayoutParams(p);
        return t;
    }

    private View drawerItem(int iconRes, String label, Runnable action) {
        LinearLayout row = Ui.row(this);
        row.setPaddingRelative(Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6));
        row.setMinimumHeight(Ui.dp(this, 44));
        row.setBackground(Ui.ripple(this, 12));
        row.setClickable(true);
        FrameLayout tile = new FrameLayout(this);
        tile.setBackground(null);
        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        iv.setColorFilter(Ui.TEXT);
        int pad = Ui.dp(this, 6);
        iv.setPadding(pad, pad, pad, pad);
        tile.addView(iv, new FrameLayout.LayoutParams(Ui.dp(this, 34), Ui.dp(this, 34)));
        row.addView(tile, Ui.lp(Ui.dp(this, 34), Ui.dp(this, 34)));
        row.addView(Ui.spacer(this, 12, 1));
        TextView drawerLabel = Ui.text(this, label, 16, Ui.TEXT, false);
        drawerLabel.setSingleLine(true);
        drawerLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(drawerLabel,
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        // vc355: no trailing chevron -- every drawer row is a
        // leaf destination, the › promised a submenu that
        // does not exist.
        Ui.pressable(row);
        row.setOnClickListener(v -> action.run());
        return row;
    }

    private void openDirectory() {
        // The directory page is the full-screen file manager now,
        // sharing the drawer's directory state.
        openFullscreenFm(false);
    }

    /** SAF grant lost: say so and offer re-authorizing, never save elsewhere. */
    private void showReauthDialog() {
        Ui.showDialog(this, "文件夹授权已失效",
                "PyNova 对这个文件/文件夹的访问授权已被撤销或失效，"
                        + "所以没有保存成功，也不会把内容存到别处。\n\n"
                        + "请重新选择原来的文件夹授权，之后保存会继续直接写回原路径。",
                null,
                new String[]{"取消", "重新选文件", "重新授权文件夹"},
                null,
                new Ui.DialogButton[]{null, this::openSaf, this::openDirectory});
    }

    private void setDrawer(boolean open) {
        if (wideRail) {
            // Permanent rail: never hide, never scrim, FAB stays.
            ensureDrawerContent();
            drawerOpen = true;
            if (drawerPanel != null) {
                drawerPanel.animate().cancel();
                drawerPanel.setTranslationX(0f);
                drawerPanel.setVisibility(View.VISIBLE);
            }
            if (drawerScrim != null) drawerScrim.setVisibility(View.GONE);
            if (runFab != null) runFab.setVisibility(View.VISIBLE);
            if (fabToolsBtn != null) fabToolsBtn.setVisibility(View.VISIBLE);
            return;
        }
        drawerOpen = open;
        if (open) {
            ensureDrawerContent();
            // vc355: reopening landed wherever the last visit
            // scrolled to (header gone, 设置 under the thumb
            // where AI 助手 sits at rest) -- always start at
            // the top like a fresh menu.
            if (drawerScroll != null) drawerScroll.scrollTo(0, 0);
            // The two left panels are mutually exclusive.
            if (filePanel != null
                    && filePanel.getVisibility() == View.VISIBLE) {
                setSidePanel(null);
            }
            // Selection handles/cursor must not leak over the drawer:
            // collapse any editor selection and drop focus first,
            // but remember both so closing restores them (274).
            if (editor != null) {
                drawerSavedSelStart = editor.getSelectionStart();
                drawerSavedSelEnd = editor.getSelectionEnd();
                drawerSavedFocus = editor.hasFocus();
                int at = Math.max(0, Math.min(editor.getSelectionEnd(),
                        editor.getText().length()));
                editor.setSelection(at);
                editor.clearFocus();
            }
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null && getCurrentFocus() != null) {
                imm.hideSoftInputFromWindow(getCurrentFocus().getWindowToken(), 0);
            }
            if (runFab != null) runFab.setVisibility(View.GONE);
            if (fabToolsBtn != null) fabToolsBtn.setVisibility(View.GONE);
            drawerScrim.setVisibility(View.VISIBLE);
            drawerPanel.setVisibility(View.VISIBLE);
            drawerScrim.setAlpha(0f);
            drawerPanel.setTranslationX(I18n.rtl(this) ? drawerWidth : -drawerWidth);
            drawerScrim.animate().alpha(1f).setDuration(220)
                    .setInterpolator(Ui.easeOut())
                    .start();
            if (drawerMenu != null) Ui.enterChildren(drawerMenu, 14);
            drawerPanel.animate().translationX(0f).setDuration(240)
                    .setInterpolator(Ui.easeOut())
                    .start();
        } else {
            if (runFab != null) runFab.setVisibility(View.VISIBLE);
            if (fabToolsBtn != null) fabToolsBtn.setVisibility(View.VISIBLE);
            // Restore the selection/focus saved on open, clamped to
            // the current text (the tab may have changed under us).
            if (editor != null && drawerSavedSelStart >= 0) {
                int len = editor.getText().length();
                int a = Math.max(0, Math.min(drawerSavedSelStart, len));
                int b = Math.max(a, Math.min(drawerSavedSelEnd, len));
                editor.setSelection(a, b);
                if (drawerSavedFocus) editor.requestFocus();
            }
            drawerSavedSelStart = -1;
            drawerSavedSelEnd = -1;
            drawerSavedFocus = false;
            drawerScrim.animate().alpha(0f).setDuration(200)
                    .setInterpolator(Ui.easeOut())
                    .withEndAction(() -> {
                        if (!drawerOpen) drawerScrim.setVisibility(View.GONE);
                    }).start();
            drawerPanel.animate().translationX(I18n.rtl(this) ? drawerWidth : -drawerWidth).setDuration(220)
                    .setInterpolator(Ui.easeOut())
                    .withEndAction(() -> {
                        if (!drawerOpen) drawerPanel.setVisibility(View.GONE);
                    }).start();
        }
    }

    private static int countLines(CharSequence s) {
        int n = 1;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == '\n') n++;
        return n;
    }

    /** Cached line count, kept current by the text watcher delta. */
    private int lineCount() {
        if (cachedLineCount < 0 && editor != null) {
            cachedLineCount = countLines(editor.getText());
        }
        return Math.max(1, cachedLineCount);
    }

    // ---------- Theme / title ----------

    private void applyTheme() {
        if (editor == null) return;
        // Skip when every input is unchanged (the common
        // onResume return): the body reallocates the cursor
        // drawable, re-sets text size/typeface/line spacing
        // (full relayout), recolors the symbol bar and
        // reschedules highlight + gutter + analysis bar.
        // A custom font file replaced at the same path is
        // caught by length+mtime, mirroring Ui.typeface.
        String customFont = prefs.customFontPath();
        String themeSig = prefs.editorDark() + "|" + prefs.fontSize()
                + "|" + prefs.lineHeight() + "|" + prefs.lineNumbers()
                + "|" + prefs.codeFont() + "|" + prefs.fontWeight()
                + "|" + customFont;
        if (!customFont.isEmpty()) {
            java.io.File cf = new java.io.File(customFont);
            themeSig += "|" + cf.length() + "|" + cf.lastModified();
        }
        if (themeSig.equals(lastApplyThemeSig)) return;
        lastApplyThemeSig = themeSig;
        Ui.EditorTheme theme = Ui.EditorTheme.of(prefs.editorDark());
        editorArea.setBackgroundColor(theme.bg);
        editor.setBackgroundColor(theme.bg);
        // Whole column below the tab bar carries the editor colour:
        // no grey strip where the code area ends.
        if (contentView != null) contentView.setBackgroundColor(theme.bg);
        editor.setTextColor(theme.fg);
        editor.setHighlightColor(theme.dark ? 0x8CC9B37E : 0x8CA18B4E);
        // Explicit 2dp cursor: stock cursor went invisible between
        // auto-paired brackets on some ROMs (thin, accent-tinted).
        android.graphics.drawable.GradientDrawable cursorDrawable =
                new android.graphics.drawable.GradientDrawable();
        cursorDrawable.setColor(theme.dark ? 0xFFC9B37E : 0xFF191A18);
        cursorDrawable.setSize(Ui.dp(this, 2), Ui.dp(this, 20));
        if (android.os.Build.VERSION.SDK_INT >= 29) editor.setTextCursorDrawable(cursorDrawable);
        editor.setHintTextColor(theme.comment);
        editor.setTextSize(prefs.fontSize());
        scheduleEditorBottomPadding();
        gutter.setGutterTextSize(prefs.fontSize());
        Typeface face = Ui.typeface(this, true, false);
        editor.setLineSpacing(0, prefs.lineHeight());
        editor.setTypeface(face);
        gutter.setGutterTypeface(face);
        if (analysisBar != null) {
            analysisBar.setBackgroundColor(theme.barBg);
            analysisText.setTextColor(theme.barFg);
        }
        gutter.setGutterTextColor(theme.gutterFg);
        if (gutterWrap != null) {
            gutterWrap.setBackgroundColor(theme.gutterBg);
            gutterWrap.setVisibility(prefs.lineNumbers() ? View.VISIBLE : View.GONE);
        }
        if (gutterDivider != null) {
            gutterDivider.setBackgroundColor(theme.dark ? 0xFF232C3A : 0xFFE1E8F2);
        }
        gutter.setVisibility(prefs.lineNumbers() ? View.VISIBLE : View.GONE);
        symbolScroll.setBackgroundColor(theme.barBg);
        completionScroll.setBackgroundColor(theme.barBg);
        for (int i = 0; i < symbolBar.getChildCount(); i++) {
            View child = symbolBar.getChildAt(i);
            if (child instanceof TextView) {
                ((TextView) child).setTextColor(theme.barFg);
                child.setBackground(null);
            }
        }
        if (completionScroll.getVisibility() == View.VISIBLE) scheduleCompletion();
        scheduleHighlight();
        // Palette changed: repaint the visible window too, not
        // just the cursor window, or most of the screen keeps
        // the old light/dark colours until the next scroll.
        scheduleVisibleHighlight();
        lastGutterMarkSig = "";
        updateGutter();
        renderAnalysisBar();
        if (editor != null) editor.invalidate();
    }

    private String fitTitleKey = "";

    /** Shrink title/subtitle to fit their real width before
     *  ellipsizing (vc356; platform autosize ignored the
     *  ellipsize case on device). Cached by text+width so
     *  per-keystroke updateTitle stays cheap. */
    private void fitTitleText() {
        if (titleView == null || subtitleView == null) return;
        int w = titleView.getWidth();
        if (w <= 0) {
            titleView.post(this::fitTitleText);
            return;
        }
        String key = w + "\0" + titleView.getText()
                + "\0" + subtitleView.getText();
        if (key.equals(fitTitleKey)) return;
        fitTitleKey = key;
        fitOne(titleView, 18f, 13f, w);
        fitOne(subtitleView, 12f, 10f, w);
    }

    private void fitOne(TextView tv, float maxSp, float minSp,
                        int availPx) {
        CharSequence text = tv.getText();
        if (text == null || text.length() == 0) return;
        android.graphics.Paint paint =
                new android.graphics.Paint(tv.getPaint());
        float density = getResources().getDisplayMetrics()
                .scaledDensity;
        float size = maxSp;
        while (size > minSp) {
            paint.setTextSize(size * density);
            if (paint.measureText(text.toString()) <= availPx)
                break;
            size -= 0.5f;
        }
        if (Math.abs(tv.getTextSize() / density - size) > 0.01f)
            tv.setTextSize(size);
    }

    private void updateTitle() {
        if (titleView == null) return;
        String title = displayName + (isDirtyFast() ? "  *" : "");
        if (!title.contentEquals(titleView.getText())) {
            titleView.setText(title);
        }
        // vc358: translate the fixed segments; project/file
        // names stay as-is. The raw Chinese subtitle used to
        // show untranslated in every non-Chinese locale.
        String sub;
        if (treeUri != null) {
            sub = (projectName != null ? projectName
                    : I18n.t(this, "外部项目"))
                    + " / " + displayName;
        } else if (filePath != null) {
            File f = new File(filePath);
            sub = I18n.t(this, projectNameFor(f))
                    + " / " + f.getName();
        } else if (fileUri != null) {
            sub = I18n.t(this, "外部文件");
        } else {
            sub = I18n.t(this, "未保存的新文件");
        }
        if (filePath == null && fileUri == null) {
            sub = sub + " · " + I18n.t(this, "临时副本");
        }
        if (!sub.contentEquals(subtitleView.getText())) {
            subtitleView.setText(sub);
        }
        fitTitleText();
        // updateTitle runs per frame while typing (297
        // hot-path): setContentDescription unconditionally
        // fired an accessibility invalidation each time even
        // when nothing changed.
        CharSequence titleDesc =
                titleView.getContentDescription();
        if (titleDesc == null
                || !displayName.contentEquals(titleDesc)) {
            titleView.setContentDescription(displayName);
        }
        CharSequence subDesc =
                subtitleView.getContentDescription();
        if (subDesc == null || !sub.contentEquals(subDesc)) {
            subtitleView.setContentDescription(sub);
        }
    }

    /** Project name for the subtitle: first path segment under
     *  the projects root (nested files still show their project,
     *  not the immediate parent folder); cache temp copies are
     *  labelled 临时运行. */
    private String projectNameFor(File f) {
        // updateTitle runs per keystroke; canonical path is a
        // filesystem call, cache by absolute path.
        String abs = f.getAbsolutePath();
        if (abs.equals(cachedProjectPath) && cachedProjectName != null) {
            return cachedProjectName;
        }
        String result = projectNameForUncached(f);
        cachedProjectPath = abs;
        cachedProjectName = result;
        return result;
    }

    private String projectNameForUncached(File f) {
        try {
            String path = f.getCanonicalPath();
            String root = prefs.projectsDir().getCanonicalPath();
            if (path.startsWith(root + File.separator)) {
                String rel = path.substring(root.length() + 1);
                int slash = rel.indexOf(File.separator);
                return slash > 0 ? rel.substring(0, slash) : "默认项目";
            }
            if (path.contains(File.separator + TempFiles.DIR_NAME
                    + File.separator)) return TempFiles.DIR_NAME;
        } catch (Exception ignored) {
        }
        File parent = f.getParentFile();
        return parent != null ? parent.getName() : "外部文件";
    }

    /**
     * Five-state convergence (P0): editor / savedContent / disk /
     * draft / tabs snapshot must resolve to ONE content, and an
     * empty state must never silently overwrite non-empty disk.
     * Priority: non-empty dirty snapshot/draft (user edits) >
     * disk > empty. Returns the converged editor content; the
     * caller sets savedContent = disk.
     */
    static String convergeContent(String disk, String snapshot,
                                  String draft) {
        String base = disk == null ? "" : disk;
        if (snapshot != null && !snapshot.equals(base)
                && !(snapshot.isEmpty() && !base.isEmpty())) {
            return snapshot;
        }
        if (draft != null && !draft.equals(base)
                && !(draft.isEmpty() && !base.isEmpty())) {
            return draft;
        }
        return base;
    }

    /** Title/tab marker path: never scans the whole file per
     *  keystroke. Provisional true on same-length edits; the
     *  debounced draft pass and every save/close exact check
     *  (isDirty) settle it. */
    private boolean isDirtyFast() {
        if (editor == null) return false;
        if (dirtyCache != null) return dirtyCache;
        if (filePath == null && fileUri == null) {
            return editor.getText().length() > 0;
        }
        if (editor.getText().length() != savedContent.length()) {
            dirtyCache = true;
            return true;
        }
        // Same length, unknown: keep the last known state; the
        // debounced draft pass settles it within 800ms. Default
        // clean so a freshly opened file shows no false *.
        return false;
    }

    private boolean isDirty() {
        if (editor == null) return false;
        if (filePath == null && fileUri == null) {
            // trim().length()>0 without copying the buffer:
            // String.trim() drops chars <= ' ' at both ends.
            CharSequence t = editor.getText();
            for (int i = 0; i < t.length(); i++) {
                if (t.charAt(i) > ' ') return true;
            }
            return false;
        }
        CharSequence text = editor.getText();
        if (text.length() != savedContent.length()) {
            dirtyCache = true;
            return true;
        }
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) != savedContent.charAt(i)) {
                dirtyCache = true;
                return true;
            }
        }
        dirtyCache = false;
        return false;
    }

    private int issueColor(String level) {
        return issueColor(level, prefs != null && prefs.editorDark());
    }

    private int issueColor(String level, boolean dark) {
        switch (level) {
            case Analyzer.FATAL:
            case Analyzer.ERROR:
                return dark ? 0xFFFF7A7E : 0xFFE5484D;
            case Analyzer.WARNING:
                // Yellow wave for warnings (red for errors), bright
                // enough to read as yellow on the light editor too.
                return dark ? 0xFFC9B37E : 0xFFA18B4E;
            default:
                return dark ? 0xFF8A9BB0 : 0xFF8494A9;
        }
    }

    private void updateGutter() {
        if (gutter == null || editor == null) return;
        int lines = lineCount();
        // Fast path (287): same line count, same issue-list
        // object and a live signature means nothing the gutter
        // shows can have changed -- every breakpoint mutation
        // (toggle/load) and theme/content reset clears
        // lastGutterMarkSig first. The old check only fired
        // with zero issues and still built "#" + breakpoints
        // (TreeSet.toString) on every keystroke.
        if (lines == lastGutterLines
                && gutterMarksFor == currentIssues
                && !lastGutterMarkSig.isEmpty()) {
            return;
        }
        // Worst level per line, for the line-number marks
        // (cached by issue-list identity, see field comment).
        if (gutterMarksFor != currentIssues || gutterMarksCache == null) {
            java.util.Map<Integer, String> marks = new java.util.HashMap<>();
            for (Analyzer.Issue issue : currentIssues) {
                String cur = marks.get(issue.line);
                if (cur == null || levelRank(issue.level) < levelRank(cur)) {
                    marks.put(issue.line, issue.level);
                }
            }
            StringBuilder base = new StringBuilder();
            for (java.util.Map.Entry<Integer, String> e
                    : new java.util.TreeMap<>(marks).entrySet()) {
                base.append(e.getKey()).append(':')
                        .append(e.getValue()).append(';');
            }
            gutterMarksFor = currentIssues;
            gutterMarksCache = marks;
            gutterMarksSigBase = base.toString();
        }
        java.util.Map<Integer, String> marks = gutterMarksCache;
        // Sig only built when it can still bail out (301
        // hot-path4): with a changed line count (every Enter)
        // setData runs regardless, yet the sig concat copied
        // the whole marks base + breakpoint set first. The
        // NUL placeholder is non-empty (fast path above) and
        // can never equal a real sig (no NUL in level names
        // or a TreeSet toString), so a later same-lines call
        // recomputes and compares exactly as before, at worst
        // losing one dedup.
        if (lines == lastGutterLines) {
            String sigH4 = gutterMarksSigBase + '#' + breakpoints;
            if (sigH4.equals(lastGutterMarkSig)) return;
            lastGutterMarkSig = sigH4;
        } else {
            lastGutterMarkSig = "\0";
        }
        lastGutterLines = lines;
        gutter.setData(lines, marks);
        // setBreakpoints only iterates into its own sorted
        // array; the TreeSet copy was pure allocation.
        gutter.setBreakpoints(breakpoints);
    }

    private static int levelRank(String level) {
        switch (level) {
            case Analyzer.FATAL: return 0;
            case Analyzer.ERROR: return 1;
            case Analyzer.WARNING: return 2;
            case Analyzer.CONVENTION: return 3;
            default: return 4;
        }
    }

    // ---------- Editor behaviour ----------

    private void setupEditorWatcher() {
        // Growth cap for typing/IME/system paste: an insert that
        // would pass EDITOR_MAX_CHARS is refused whole (returning
        // ""), never truncated to fit. Programmatic edits set
        // applyingEdit/loadingFile and do their own cap check
        // (editorInsertTooLarge) so they can report precisely;
        // setText loads are not filtered. Shrinking edits always
        // pass, so an over-cap restored draft can still be cut
        // down. Without this, one huge paste froze the editor
        // in layout/span work with no way back.
        editor.setFilters(new android.text.InputFilter[]{
                (source, start, end, dest, dstart, dend) -> {
                    if (applyingEdit || loadingFile) return null;
                    int result = dest.length() - (dend - dstart)
                            + (end - start);
                    if (result <= EDITOR_MAX_CHARS
                            || result < dest.length()) {
                        return null;
                    }
                    long now = System.currentTimeMillis();
                    if (now - lastEditorCapNoticeAt > 3000) {
                        lastEditorCapNoticeAt = now;
                        ui.post(() -> Ui.notice(this,
                                "内容超过编辑器上限（"
                                        + (EDITOR_MAX_CHARS / 1024 / 1024)
                                        + "MB），已整段拒绝，未截断"));
                    }
                    return "";
                }});
        editor.addTextChangedListener(new TextWatcher() {
            private String deletedText = "";
            private int editStart;
            private int insertedLen;
            private int beforeSel;
            private int beforeSelEnd;
            private boolean composingBefore;

            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                // Incremental line count: only scan the segment being replaced.
                if (cachedLineCount >= 0) {
                    for (int i = start; i < start + count && i < s.length(); i++) {
                        if (s.charAt(i) == '\n') cachedLineCount--;
                    }
                }
                if (applyingEdit) return;
                // Pure inserts (the typing common case) delete
                // nothing: subSequence().toString() still copied.
                deletedText = count == 0 ? ""
                        : s.subSequence(start,
                                Math.min(s.length(),
                                        start + count)).toString();
                editStart = start;
                insertedLen = 0;
                composingBefore = android.view.inputmethod
                        .BaseInputConnection.getComposingSpanStart(
                                editor.getText()) != -1;
                beforeSel = editor.getSelectionStart();
                beforeSelEnd = editor.getSelectionEnd();
                lastInsertStart = start;
                lastInsertLen = 0;
                lastInsertNewline = false;
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                editGen++; // invalidate sharedSnapshot, any source
                if (cachedLineCount >= 0) {
                    for (int i = start; i < start + count && i < s.length(); i++) {
                        if (s.charAt(i) == '\n') cachedLineCount++;
                    }
                }
                if (applyingEdit) return;
                insertedLen = count;
                if (count > 0 && start + count <= s.length()) {
                    lastInsertLen = count;
                    lastInsertChar = s.charAt(start);
                    lastInsertNewline = false;
                    for (int i = start; i < start + count; i++) {
                        if (s.charAt(i) == '\n') {
                            lastInsertNewline = true;
                            break;
                        }
                    }
                    lastInsertStart = start;
                }
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (loadingFile || applyingEdit) return;
                if (editorComposing()) {
                    // Mid-composition pinyin is not an edit yet: no
                    // undo snapshot (undo would resurrect pinyin),
                    // no auto-pair; commit re-enters here.
                    afterEdit(true, true);
                    return;
                }
                long now = System.currentTimeMillis();
                if (history.beginTypingEdit(now, lastInsertLen,
                        lastInsertNewline, deletedText)) {
                    // Rebuild the pre-edit text by reversing this one edit
                    // instead of copying the whole file on every keystroke.
                    String cur = s.toString();
                    int from = Math.max(0, Math.min(editStart, cur.length()));
                    int to = Math.max(from, Math.min(editStart + insertedLen, cur.length()));
                    // Commit step: deletedText is the raw pinyin,
                    // which must not enter the undo snapshot.
                    String beforeText = composingBefore
                            ? cur.substring(0, from) + cur.substring(to)
                            : cur.substring(0, from) + deletedText
                                    + cur.substring(to);
                    history.commitTypingSnapshot(beforeText, beforeSel, beforeSelEnd);
                }
                handleAutoInsert();
                afterEdit(true, false);
            }
        });
    }

    /** True while an IME composition (拼音/手写候选) is in flight.
     *  Mutating spans/selection or auto-pairing mid-composition makes
     *  IMEs drop or duplicate the composed text, so highlight,
     *  completion, analysis and auto-insert all defer until commit. */
    private boolean editorComposing() {
        return editor != null && editor.getText() != null
                && android.view.inputmethod.BaseInputConnection
                        .getComposingSpanStart(editor.getText()) != -1;
    }

    /** End any IME composition before a programmatic edit so the
     *  composed text is committed as-is, never merged into it. */
    private void finishComposing() {
        if (!editorComposing()) return;
        // Keep the composing span: if the IME still sends a commit,
        // it must replace the composition region, not insert the raw
        // pinyin at the new cursor. restartInput ends composition.
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager)
                        getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.restartInput(editor);
    }

    /** Scan one line up to {@code upto}: returns 1 inside a
     *  string, 2 inside a comment, 0 in code. Auto-pair used to
     *  insert closers inside string literals, changing their
     *  content ("a|" + '(' became "a()|"). */
    private static int lineContext(CharSequence line, int from,
            int upto) {
        char quote = 0;
        for (int i = from; i < upto && i < line.length(); i++) {
            char ch = line.charAt(i);
            if (quote != 0) {
                if (ch == '\\') { i++; continue; }
                if (ch == quote) quote = 0;
            } else if (ch == '\'' || ch == '"') {
                quote = ch;
            } else if (ch == '#') {
                return 2;
            }
        }
        return quote != 0 ? 1 : 0;
    }

    /** Region equals/startsWith on the editor buffer, no copy. */
    private static boolean regionEquals(CharSequence text,
            int from, int to, String word) {
        if (to - from != word.length()) return false;
        for (int i = 0; i < word.length(); i++) {
            if (text.charAt(from + i) != word.charAt(i)) return false;
        }
        return true;
    }

    private static boolean regionStartsWith(CharSequence text,
            int from, int to, String prefix) {
        if (to - from < prefix.length()) return false;
        for (int i = 0; i < prefix.length(); i++) {
            if (text.charAt(from + i) != prefix.charAt(i)) return false;
        }
        return true;
    }

    private void handleAutoInsert() {
        // Caller (afterTextChanged) already proved the editor
        // is not composing; re-scanning the span table for the
        // composing span here doubled that work per keystroke
        // (293 hot-path).
        if (lastInsertLen != 1) return;
        char c = lastInsertChar;
        int pos = lastInsertStart + 1;
        Editable text = editor.getText();
        if (pos > text.length()) return;
        // Ordinary typing (306 hot-path8): only brackets,
        // quotes and Enter can pair/step-over/indent, yet
        // every letter/digit/CJK keystroke scanned back to
        // the line start and re-scanned the line prefix for
        // string/comment context before falling through all
        // branches. The scroll/cursor tail below still ran
        // for those keys, so it is preserved exactly via
        // restoreCursorAfterAutoInsertH8().
        if (c != '(' && c != '[' && c != '{'
                && c != ')' && c != ']' && c != '}'
                && c != '\'' && c != '"' && c != '\n') {
            restoreCursorAfterAutoInsertH8();
            return;
        }
        int lineStart0 = lastInsertStart;
        while (lineStart0 > 0 && text.charAt(lineStart0 - 1) != '\n') lineStart0--;
        // Scan the buffer in place (292): subSequence on the
        // Editable copied the whole line prefix per bracket /
        // quote / newline keystroke.
        int ctx = lineContext(text, lineStart0, lastInsertStart);
        // Inside a string/comment, brackets and quotes are literal
        // content: never pair, never step over.
        if (ctx != 0 && c != '\n') return;
        if (ctx == 1 && c == '\n') return; // unterminated string line
        applyingEdit = true;
        try {
            if ((c == ')' || c == ']' || c == '}' || c == '\'' || c == '"')
                    && pos < text.length() && text.charAt(pos) == c) {
                text.delete(lastInsertStart, pos);
                editor.setSelection(pos);
            } else if (c == '(' || c == '[' || c == '{') {
                char close = c == '(' ? ')' : c == '[' ? ']' : '}';
                if (pos >= text.length() || text.charAt(pos) != close) {
                    text.insert(pos, String.valueOf(close));
                    editor.setSelection(pos);
                }
            } else if (c == '\'' || c == '"') {
                boolean prevAlnum = lastInsertStart > 0
                        && Character.isLetterOrDigit(text.charAt(lastInsertStart - 1));
                if (!prevAlnum && (pos >= text.length() || text.charAt(pos) != c)) {
                    text.insert(pos, String.valueOf(c));
                    editor.setSelection(pos);
                }
            } else if (c == '\n') {
                // In-place scan of [lineStart0, lastInsertStart)
                // (293 hot-path): the old body copied the whole
                // previous line, then substringed indent, code,
                // comment-stripped code and trimmed code -- five
                // copies on every Enter. Only the indent that
                // is actually inserted is materialised, once.
                // Preserve the exact leading whitespace (tabs
                // too); counting only spaces dropped tab indent.
                int wsEnd = lineStart0;
                boolean indentHasTab = false;
                while (wsEnd < lastInsertStart
                        && (text.charAt(wsEnd) == ' '
                                || text.charAt(wsEnd) == '\t')) {
                    if (text.charAt(wsEnd) == '\t') {
                        indentHasTab = true;
                    }
                    wsEnd++;
                }
                // Strip a trailing comment before the colon
                // test so "if x:  # note" still indents.
                int codeEnd = lastInsertStart;
                char q = 0;
                for (int i = wsEnd; i < lastInsertStart; i++) {
                    char ch = text.charAt(i);
                    if (q != 0) {
                        if (ch == '\\') i++;
                        else if (ch == q) q = 0;
                    } else if (ch == '\'' || ch == '"') q = ch;
                    else if (ch == '#') { codeEnd = i; break; }
                }
                // trim() bounds (chars <= ' ') without copying.
                int trimFrom = wsEnd;
                int trimTo = codeEnd;
                while (trimFrom < trimTo
                        && text.charAt(trimFrom) <= ' ') trimFrom++;
                while (trimTo > trimFrom
                        && text.charAt(trimTo - 1) <= ' ') trimTo--;
                int indentLen = wsEnd - lineStart0;
                String indentStr;
                if (trimTo > trimFrom
                        && text.charAt(trimTo - 1) == ':') {
                    if (indentHasTab) {
                        indentStr = text.subSequence(
                                lineStart0, wsEnd).toString() + "\t";
                    } else {
                        int extra = prefs.tabWidth();
                        char[] buf = new char[indentLen + extra];
                        for (int i = 0; i < indentLen; i++) {
                            buf[i] = text.charAt(lineStart0 + i);
                        }
                        java.util.Arrays.fill(buf, indentLen,
                                buf.length, ' ');
                        indentStr = new String(buf);
                    }
                } else if (regionEquals(text, trimFrom, trimTo, "pass")
                        || regionEquals(text, trimFrom, trimTo, "break")
                        || regionEquals(text, trimFrom, trimTo, "continue")
                        || regionEquals(text, trimFrom, trimTo, "return")
                        || regionStartsWith(text, trimFrom, trimTo, "return ")
                        || regionEquals(text, trimFrom, trimTo, "raise")
                        || regionStartsWith(text, trimFrom, trimTo, "raise ")) {
                    // Word-boundary: return_value = 1 must not dedent.
                    int keep = indentLen;
                    if (keep > 0
                            && text.charAt(wsEnd - 1) == '\t') {
                        keep--;
                    } else {
                        keep -= Math.min(prefs.tabWidth(), keep);
                    }
                    indentStr = text.subSequence(
                            lineStart0, lineStart0 + keep).toString();
                } else {
                    indentStr = text.subSequence(
                            lineStart0, wsEnd).toString();
                }
                if (!indentStr.isEmpty()) {
                    text.insert(pos, indentStr);
                    editor.setSelection(pos + indentStr.length());
                }
            }
        } finally {
            applyingEdit = false;
        }
        restoreCursorAfterAutoInsertH8();
    }

    private void restoreCursorAfterAutoInsertH8() {
        boolean wasScrolling = editorScrolling;
        editorScrolling = false;
        // 297 hot-path: every bracket/quote/Enter keystroke
        // queued a post() whose full editor.invalidate()
        // forced a second whole-editor redraw next frame,
        // although the text edit itself already damaged the
        // changed region. Only the scroll-restore case (cursor
        // hidden mid-fling) still needs the deferred repaint.
        if (wasScrolling || !editor.isCursorVisible()) {
            editor.post(() -> {
                if (editor.hasFocus()) editor.setCursorVisible(true);
                editor.invalidate();
            });
        }
    }

    /** Programmatic edits (format/undo/snippet/paste/replace/AI)
     *  clear stale completion; only user typing may show it. */
    private void afterEdit() {
        afterEdit(false, false);
    }

    /** Non-watcher callers (symbol bar, completion accept):
     *  composing state is not known, so scan for it here --
     *  once, and only on the user-typing path. */
    private void afterEdit(boolean userTyping) {
        afterEdit(userTyping, userTyping && editorComposing());
    }

    private void afterEdit(boolean userTyping, boolean composing) {
        if (editor != null
                && editor.getText().length() != savedContent.length()) {
            dirtyCache = true;
        }
        scheduleEditorBottomPadding();
        updateGutter();
        scheduleChromeRefresh();
        scheduleHighlight();
        scheduleDraft();
        if (userTyping) scheduleCompletion(composing);
        else hideCompletion();
        scheduleAnalysis();
        if (findBar != null && findBar.getVisibility() == View.VISIBLE) updateFindCount();
        guardLayoutSoon();
    }

    private boolean chromeRefreshPending;
    // Reused frame callbacks (293 hot-path): each schedule*
    // below allocated a fresh capturing lambda per keystroke
    // burst / frame although the body never changes.
    private final Runnable chromeRefreshTask = () -> {
        chromeRefreshPending = false;
        if (isFinishing() || isDestroyed()) return;
        updateTitle();
        renderTabs();
        updateUndoButtons();
    };

    /** Title / tab bar / undo buttons refresh at most once
     *  per frame (perf audit P2-8): afterEdit runs per
     *  keystroke and in bursts (IME batch commits, paste,
     *  replace-all), and renderTabs rebuilds its signature
     *  over every tab each time. The gutter stays immediate
     *  (line numbers must track the text); a dirty dot or
     *  undo enable landing one frame later is invisible.
     *  Direct callers elsewhere still refresh synchronously,
     *  and this pending pass simply re-runs the same three
     *  idempotent refreshes, so ordering cannot go stale. */
    private void scheduleChromeRefresh() {
        if (chromeRefreshPending) return;
        if (editor == null) {
            updateTitle();
            renderTabs();
            updateUndoButtons();
            return;
        }
        chromeRefreshPending = true;
        editor.postOnAnimation(chromeRefreshTask);
    }

    // ---------- Real-time analysis (PyCharm-style) ----------

    /** Ext + analysis prefs fingerprint; the source itself
     *  is matched by snapshot identity, never re-copied. */
    private java.util.Set<String> analysisDisabledRef;
    private String analysisDisabledKey = "";
    // Built analysis key cache (292 hot-path): scheduleAnalysis
    // compares keys on every keystroke once analysis has run;
    // rebuilding it concatenated the ext (substring +
    // toLowerCase) and six pref reads per character. The key
    // depends only on displayName, the disabled set identity
    // and Prefs.analysisFingerprint(), so those three are the
    // exact invalidation test.
    private String cachedAnalysisKey;
    private String cachedAnalysisName;
    private long cachedAnalysisFingerprint;
    private java.util.Set<String> cachedAnalysisDisabledRef;

    private String analysisKey() {
        // Identity-cached disabled list (289 hot-path):
        // analysisKey runs per keystroke once analysis has
        // run, and copying + sorting the disabled set each
        // time was pure churn. Prefs now returns the same
        // unmodifiable set object until it changes, so
        // identity is an exact change test.
        java.util.Set<String> disabledSet =
                prefs.disabledIssueCodes();
        if (disabledSet != analysisDisabledRef) {
            java.util.List<String> disabled =
                    new java.util.ArrayList<>(disabledSet);
            java.util.Collections.sort(disabled);
            analysisDisabledKey = disabled.toString();
            analysisDisabledRef = disabledSet;
        }
        long fingerprint = prefs.analysisFingerprint();
        if (cachedAnalysisKey != null
                && fingerprint == cachedAnalysisFingerprint
                && disabledSet == cachedAnalysisDisabledRef
                && java.util.Objects.equals(displayName,
                        cachedAnalysisName)) {
            return cachedAnalysisKey;
        }
        cachedAnalysisKey = currentExt() + "|"
                + prefs.maxLineLength()
                + "|" + prefs.analysis(Analyzer.FATAL)
                + prefs.analysis(Analyzer.ERROR)
                + prefs.analysis(Analyzer.WARNING)
                + prefs.analysis(Analyzer.CONVENTION)
                + prefs.analysis(Analyzer.REFACTOR)
                + "|" + analysisDisabledKey;
        cachedAnalysisName = displayName;
        cachedAnalysisFingerprint = fingerprint;
        cachedAnalysisDisabledRef = disabledSet;
        return cachedAnalysisKey;
    }

    private void scheduleAnalysis() {
        if (editor == null || analysisBar == null) return;
        // Nothing changed since the last completed run
        // (same snapshot object for the current editGen,
        // same ext/prefs): the issues on screen are already
        // the result, so do not invalidate + rerun. Any
        // edit bumps editGen, any tab switch swaps the
        // buffer, any analysis setting change alters the
        // key -- all fall through to a real run.
        if (analysisRan && lastAnalysisDoneKey != null
                && snapshotCache != null
                && snapshotCache == analysisSource
                && snapshotGen == editGen
                && lastAnalysisDoneKey.equals(analysisKey())) {
            return;
        }
        analysisGen++;
        ui.removeCallbacks(analysisTask);
        // 950 (perf audit P1-7): highlight lands at 560ms,
        // draft at 1400ms; 750 stacked analysis right behind
        // highlight on a typing pause.
        ui.postDelayed(analysisTask, 950);
    }

    // Ext cache (301 hot-path4): renderAnalysisBar runs per
    // selection change and currentExt substring+lowercased
    // the file name every time. Keyed by the displayName
    // value itself, so a rename/tab switch misses exactly.
    private String cachedExtNameH4;
    private String cachedExtH4;

    private String currentExt() {
        if (cachedExtH4 != null
                && java.util.Objects.equals(displayName,
                        cachedExtNameH4)) {
            return cachedExtH4;
        }
        String name = displayName == null ? "" : displayName;
        int dot = name.lastIndexOf('.');
        cachedExtNameH4 = displayName;
        cachedExtH4 = dot >= 0 ? name.substring(dot + 1)
                .toLowerCase(java.util.Locale.ROOT) : "";
        return cachedExtH4;
    }

    private void runAnalysis() {
        if (editor == null || analysisBar == null) return;
        if (editorComposing()) {
            ui.removeCallbacks(analysisTask);
            ui.postDelayed(analysisTask, 300);
            return;
        }
        String ext = currentExt();
        boolean isPy = ext.isEmpty() || ext.equals("py")
                || ext.equals("pyw");
        boolean isJson = ext.equals("json");
        if (!isPy && !isJson) {
            // json/txt/md/... never run the Python checker.
            currentIssues = new ArrayList<>();
            analysisRan = false;
            if (analysisBar != null) analysisBar.setVisibility(View.GONE);
            clearIssueSpans(editor.getText());
            updateGutter();
            return;
        }
        if (System.currentTimeMillis() - editorLastScrollAt < 300) {
            ui.postDelayed(analysisTask, 320);
            return;
        }
        final int gen = analysisGen;
        if (editor.getText().length() > EDITOR_ANALYSIS_MAX_CHARS) {
            // Huge file (tens/hundreds of thousands of lines):
            // realtime analysis off, highlight stays windowed.
            // Clear stale issue spans too: leaving old waves on
            // text that is no longer checked misleads.
            currentIssues = new ArrayList<>();
            analysisRan = true;
            clearIssueSpans(editor.getText());
            if (analysisText != null) {
                analysisText.setText(I18n.t(this, "大文件降级：已停实时检查，高亮按可见区增量"));
            }
            if (analysisBar != null) {
                analysisBar.setVisibility(View.VISIBLE);
            }
            return;
        }
        final String source = sharedSnapshot();
        final String doneKey = analysisKey();
        final int maxLen = prefs.maxLineLength();
        final java.util.Set<String> disabled = prefs.disabledIssueCodes();
        final boolean[] levels = {
                prefs.analysis(Analyzer.FATAL), prefs.analysis(Analyzer.ERROR),
                prefs.analysis(Analyzer.WARNING),
                prefs.analysis(Analyzer.CONVENTION),
                prefs.analysis(Analyzer.REFACTOR)};
        if (isFinishing() || isDestroyed() || analysisExec.isShutdown()) return;
        try {
        analysisExec.execute(() -> {
          try {
            if (gen != analysisGen) return; // superseded while queued
            List<Analyzer.Issue> all = isJson
                    ? JsonCheck.analyze(source)
                    : Analyzer.analyze(source, maxLen);
            List<Analyzer.Issue> filtered = new ArrayList<>();
            for (Analyzer.Issue issue : all) {
                if (filtered.size() >= 400) break;
                if (levels[levelRank(issue.level)]
                        && (prefs.lineTooLong()
                            || !"line-too-long".equals(issue.code))
                        && !disabled.contains(issueKey(issue))) {
                    filtered.add(issue);
                }
            }
            ui.post(() -> {
                // Generation check: a stale result never overwrites a
                // newer edit, tab switch or settings change.
                if (isFinishing() || isDestroyed() || gen != analysisGen) return;
                // Length + generation, not a whole-text copy and
                // compare on the UI thread: every edit path bumps
                // analysisGen via scheduleAnalysis.
                if (editor.getText().length() != source.length()) return;
                applyIssues(filtered, source, doneKey);
            });
          } catch (Throwable ignored) {
            // Background analysis failure must never crash the app.
          }
        });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Activity recreated (rotation/tablet) after scheduling.
        }
    }

    private void applyIssues(List<Analyzer.Issue> issues, String source,
                             String doneKey) {
        currentIssues = issues;
        analysisSource = source;
        analysisRan = true;
        lastAnalysisDoneKey = doneKey;
        Editable text = editor.getText();
        int selStart = editor.getSelectionStart();
        int selEnd = editor.getSelectionEnd();
        clearIssueSpans(text);
        // One scan for line starts (301 hot-path4): this ran
        // on the UI thread after every analysis and walked
        // the whole source twice (count, then fill). The
        // array grows by doubling; lineTotalH4, not
        // starts.length, bounds the issue loop below.
        int[] starts = new int[64];
        int lineTotalH4 = 1;
        for (int i = 0; i < source.length(); i++) {
            if (source.charAt(i) != '\n') continue;
            if (lineTotalH4 == starts.length) {
                starts = java.util.Arrays.copyOf(starts,
                        starts.length * 2);
            }
            starts[lineTotalH4++] = i + 1;
        }
        boolean dark = prefs.editorDark();
        java.util.Set<Integer> tinted = new java.util.HashSet<>();
        java.util.Set<Integer> severeLines = new java.util.HashSet<>();
        for (Analyzer.Issue issue : issues) {
            if (issue.severe()) severeLines.add(issue.line);
        }
        for (Analyzer.Issue issue : issues) {
            int line0 = issue.line - 1;
            if (line0 < 0 || line0 >= lineTotalH4) continue;
            int lineStart = starts[line0];
            int lineEnd = line0 + 1 < lineTotalH4
                    ? starts[line0 + 1] - 1 : source.length();
            int from = Math.min(lineEnd, lineStart + Math.max(0, issue.col - 1));
            int to = Math.min(lineEnd, lineStart + Math.max(0, issue.endCol - 1));
            if (to <= from) to = Math.min(text.length(), from + 1);
            if (from < to && from < text.length()) {
                IssueSpan wave = new IssueSpan(issue.level);
                text.setSpan(wave, from,
                        Math.min(to, text.length()),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                appliedIssueSpans.add(wave);
                if (issue.severe()) {
                    // PyCharm-style 爆红: the name itself turns red,
                    // not only the wavy underline under it.
                    IssueTextSpan red = new IssueTextSpan(
                            issueColor(issue.level));
                    text.setSpan(red,
                            from, Math.min(to, text.length()),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    appliedIssueSpans.add(red);
                }
            }
            if (issue.severe() || Analyzer.WARNING.equals(issue.level)) {
                if (tinted.add(issue.line) && lineStart < lineEnd) {
                    int tint = severeLines.contains(issue.line)
                            ? (dark ? 0x1AFF7A7E : 0x14E5484D)
                            : (dark ? 0x14FFC94D : 0x12D97706);
                    IssueLineSpan lineSpan = new IssueLineSpan(tint);
                    text.setSpan(lineSpan, lineStart, lineEnd,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    appliedIssueSpans.add(lineSpan);
                }
            }
        }
        int len = text.length();
        if (selStart >= 0 && selEnd >= selStart && selEnd <= len) {
            editor.setSelection(selStart, selEnd);
        }
        updateGutter();
        renderAnalysisBar();
        editor.invalidate();
    }

    /** Red / amber wavy underlines, drawn over the text like PyCharm. */
    /** Indent guide vertical lines (缩进竖线): one faint line per
     *  indent level on visible lines only, continuous through blank
     *  lines, cursor's own level highlighted in gold. Cheap enough
     *  to draw during scroll (no allocation, ~one screen of lines). */
    private void drawIndentGuides(Canvas canvas) {
        if (editor == null || prefs == null || !prefs.indentGuides()) return;
        Layout layout = editor.getLayout();
        Editable text = editor.getText();
        if (layout == null || text == null || text.length() == 0) return;
        int tab = Math.max(1, prefs.tabWidth());
        // measureText every frame for a value that only changes
        // with font size/typeface (286 hot-path).
        android.text.TextPaint ep = editor.getPaint();
        if (guideCharW <= 0 || guideCharWSize != ep.getTextSize()
                || guideCharWFace != ep.getTypeface()) {
            guideCharW = ep.measureText(" ");
            guideCharWSize = ep.getTextSize();
            guideCharWFace = ep.getTypeface();
        }
        float charW = guideCharW;
        if (charW <= 0) return;
        int scrollY = editor.getScrollY();
        int first = Math.max(0, layout.getLineForVertical(scrollY) - 1);
        int last = Math.min(layout.getLineCount() - 1,
                layout.getLineForVertical(scrollY + editor.getHeight()) + 1);
        // Indent columns per visible line; blank lines inherit the
        // smaller of neighbours so guides do not break at gaps.
        if (guideIndents.length < last - first + 1)
            guideIndents = new int[last - first + 1];
        int[] indents = guideIndents;
        for (int line = first; line <= last; line++)
            indents[line - first] = lineIndentCols(layout, text, line, tab);
        int indentCount = last - first + 1;
        // Linear blank fill (was O(visible^2) neighbour scans on
        // blank-heavy screens, per frame): one forward pass for
        // prev, one backward pass resolving min(prev,next).
        // Same result: blank inherits smaller neighbour.
        if (guidePrev.length < indentCount)
            guidePrev = new int[indentCount];
        int prevSeen = -1;
        for (int i = 0; i < indentCount; i++) {
            guidePrev[i] = prevSeen;
            if (indents[i] >= 0) prevSeen = indents[i];
        }
        int nextSeen = -1;
        int aboveFirst = -2; // lazy: only if a leading blank needs it
        for (int i = indentCount - 1; i >= 0; i--) {
            if (indents[i] >= 0) { nextSeen = indents[i]; continue; }
            int prev = guidePrev[i];
            if (prev < 0) {
                if (aboveFirst == -2) aboveFirst = lineIndentCols(
                        layout, text, Math.max(0, first - 1), tab);
                prev = aboveFirst;
            }
            indents[i] = prev < 0 ? Math.max(0, nextSeen)
                    : nextSeen < 0 ? prev : Math.min(prev, nextSeen);
        }
        int cursorLine = layout.getLineForOffset(
                Math.max(0, Math.min(editor.getSelectionStart(), text.length())));
        // Cursor line is usually on screen, where its indent
        // was just computed above (293 hot-path): reuse it
        // instead of rescanning the line every frame. Blank
        // lines were filled with the neighbour indent, which
        // is also what the active-guide test wants there --
        // the old rescan returned -1 and killed the active
        // guide whenever the cursor sat on a blank line.
        int cursorIndent = cursorLine >= first && cursorLine <= last
                ? indents[cursorLine - first]
                : lineIndentCols(layout, text, cursorLine, tab);
        int activeLevel = cursorIndent > 0 ? cursorIndent / tab - 1 : -1;
        boolean dark = prefs.editorDark();
        Paint paint = guidePaint;
        // Style/stroke are fixed for this paint's whole life
        // (293 hot-path): set them once with the stroke
        // width instead of on every scroll frame.
        if (guideStrokePx < 0) {
            guideStrokePx = Math.max(1f, Ui.dp(this, 1));
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(guideStrokePx);
        }
        int padTop = editor.getPaddingTop();
        int padLeft = editor.getPaddingLeft();
        int activeColor = dark ? 0x66C9B37E : 0x59A18B4E;
        int idleColor = dark ? 0xFF2C2D29 : 0xFFE6E3D8;
        float levelStep = tab * charW;
        // Batch by colour (297 hot-path, see guideIdlePath):
        // same segments, same stroke; idle and active never
        // overlap (distinct x, or disjoint line bands), so
        // paint order between the two paths cannot show.
        Path idlePath = guideIdlePath;
        Path activePath = guideActivePath;
        idlePath.reset();
        activePath.reset();
        boolean hasIdle = false;
        boolean hasActive = false;
        for (int line = first; line <= last; line++) {
            int levels = indents[line - first] / tab;
            if (levels <= 0) continue;
            float top = padTop + layout.getLineTop(line);
            float bottom = padTop + layout.getLineBottom(line);
            boolean nearCursor = Math.abs(line - cursorLine) <= 60;
            for (int level = 0; level < levels; level++) {
                float x = padLeft + level * levelStep + charW * 0.5f;
                boolean active = level == activeLevel && nearCursor
                        && indents[line - first] > level * tab;
                Path target = active ? activePath : idlePath;
                target.moveTo(x, top);
                target.lineTo(x, bottom);
                if (active) hasActive = true;
                else hasIdle = true;
            }
        }
        if (hasIdle) {
            paint.setColor(idleColor);
            canvas.drawPath(idlePath, paint);
        }
        if (hasActive) {
            paint.setColor(activeColor);
            canvas.drawPath(activePath, paint);
        }
    }

    /** Indent width in columns, or -1 for a blank line. */
    private int lineIndentCols(Layout layout, Editable text, int line, int tab) {
        if (line < 0 || line >= layout.getLineCount()) return -1;
        int start = layout.getLineStart(line);
        int end = layout.getLineEnd(line);
        int cols = 0;
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if (c == ' ') cols++;
            else if (c == '\t') cols += tab - (cols % tab);
            else if (c == '\n' || c == '\r') return -1;
            else return cols;
        }
        return -1;
    }

    private void drawIssueWaves(Canvas canvas) {
        if (editor == null) return;
        // Pause wave drawing mid-fling (repainted on settle):
        // per-frame path building was visible as ghosting/jank.
        if (editorScrolling) return;
        Layout layout = editor.getLayout();
        Editable text = editor.getText();
        if (layout == null || text == null || text.length() == 0) return;
        // Only the visible window: querying every issue span in the
        // file on every scroll frame was a main jank source.
        int scrollY = editor.getScrollY();
        int firstVisible = Math.max(0, layout.getLineForVertical(scrollY) - 1);
        int lastVisible = Math.min(layout.getLineCount() - 1,
                layout.getLineForVertical(scrollY + editor.getHeight()) + 1);
        int rangeFrom = layout.getLineStart(firstVisible);
        int rangeTo = layout.getLineEnd(lastVisible);
        IssueSpan[] spans = text.getSpans(rangeFrom, rangeTo, IssueSpan.class);
        if (spans.length == 0) return;
        // Same spot, red wins: draw lowest severity first, errors
        // last so the red wave paints over the yellow one. Five
        // rank passes over the visible spans replace a per-frame
        // Arrays.sort (286 hot-path); group order and within-group
        // order match the old stable sort exactly.
        canvas.getClipBounds(waveClip);
        Rect clip = waveClip;
        Paint paint = wavePaint;
        if (waveStepPx <= 0) {
            waveAmpPx = Ui.dp(this, 1.5f);
            waveStepPx = Math.max(2f, Ui.dp(this, 2));
            waveLenPx = Math.max(4f, Ui.dp(this, 6));
            waveWarnPx = Math.max(1f, Ui.dp(this, 1.6f));
            waveNormPx = Math.max(1f, Ui.dp(this, 1.3f));
            paint.setStyle(Paint.Style.STROKE);
        }
        float amp = waveAmpPx;
        float step = waveStepPx;
        float descent = editor.getPaint().descent();
        boolean dark = prefs != null && prefs.editorDark();
        float warnW = waveWarnPx;
        float normW = waveNormPx;
        double dAngle = step / waveLenPx * Math.PI * 2;
        int padTop = editor.getPaddingTop();
        int padLeft = editor.getPaddingLeft();
        int textLen = text.length();
        if (waveRanks.length < spans.length) {
            waveRanks = new int[spans.length];
        }
        for (int i = 0; i < spans.length; i++) {
            waveRanks[i] = levelRank(spans[i].level);
        }
        // Spans arrive grouped by rank pass, so colour/width
        // repeat for long runs (297 hot-path): accumulate
        // every same-colour/width run into one path of
        // subpaths and draw it once, instead of one
        // drawPath per span segment. Segment order inside a
        // run and run order (rank passes) are unchanged, so
        // overpainting (red over yellow) is identical.
        Path batch = wavePath;
        batch.reset();
        boolean batchEmpty = true;
        int batchColor = 0;
        float batchWidth = -1f;
        for (int passRank = 4; passRank >= 0; passRank--)
            for (int si = 0; si < spans.length; si++) {
            if (waveRanks[si] != passRank) continue;
            IssueSpan span = spans[si];
            int from = Math.max(0, text.getSpanStart(span));
            int to = Math.min(textLen, text.getSpanEnd(span));
            if (to <= from) continue;
            int waveColor = issueColor(span.level, dark);
            float waveWidth = Analyzer.WARNING.equals(span.level)
                    ? warnW : normW;
            if (!batchEmpty && (waveColor != batchColor
                    || waveWidth != batchWidth)) {
                paint.setColor(batchColor);
                paint.setStrokeWidth(batchWidth);
                canvas.drawPath(batch, paint);
                batch.reset();
                batchEmpty = true;
            }
            batchColor = waveColor;
            batchWidth = waveWidth;
            int firstLine = layout.getLineForOffset(from);
            int lastLine = layout.getLineForOffset(Math.max(from, to - 1));
            for (int line = firstLine; line <= lastLine; line++) {
                int segFrom = Math.max(from, layout.getLineStart(line));
                int segTo = Math.min(to, layout.getLineEnd(line));
                while (segTo > segFrom && text.charAt(segTo - 1) == '\n') segTo--;
                if (segTo <= segFrom) continue;
                float y = padTop + layout.getLineBaseline(line)
                        + descent * 0.55f + amp;
                if (y < clip.top - amp * 2 || y > clip.bottom + amp * 2) continue;
                float x1 = padLeft
                        + layout.getPrimaryHorizontal(segFrom);
                float x2 = padLeft
                        + layout.getPrimaryHorizontal(segTo);
                if (x2 - x1 < step) x2 = x1 + step * 2;
                // Incremental angle: same sine, no per-step
                // divide/multiply chain (286 hot-path).
                double angle = 0;
                for (float x = x1; x <= x2; x += step) {
                    float yy = y + (float) Math.sin(angle) * amp;
                    if (x == x1) batch.moveTo(x, yy);
                    else batch.lineTo(x, yy);
                    angle += dAngle;
                }
                batchEmpty = false;
            }
        }
        if (!batchEmpty) {
            paint.setColor(batchColor);
            paint.setStrokeWidth(batchWidth);
            canvas.drawPath(batch, paint);
        }
    }

    private Analyzer.Issue cursorLineIssue() {
        if (editor == null || currentIssues.isEmpty()) return null;
        int cursor = Math.max(0, Math.min(editor.getSelectionStart(),
                editor.getText().length()));
        Layout layout = editor.getLayout();
        int line = logicalLineForOffset(cursor);
        Analyzer.Issue best = null;
        for (Analyzer.Issue issue : currentIssues) {
            if (issue.line == line && (best == null
                    || levelRank(issue.level) < levelRank(best.level))) {
                best = issue;
            }
        }
        return best;
    }

    /** vc358: 1-based logical line for an offset. Layout
     *  lines only equal logical lines when no line is long
     *  enough for the platform to split it; in that rare
     *  case count newlines instead (normal files keep the
     *  O(1) layout path). */
    private int logicalLineForOffset(int off) {
        if (editor == null) return 1;
        android.text.Layout lay = editor.getLayout();
        CharSequence text = editor.getText();
        int clamped = Math.max(0, Math.min(off, text.length()));
        if (lay != null && lay.getLineCount() == lineCount()) {
            return lay.getLineForOffset(clamped) + 1;
        }
        int line = 1;
        for (int i = 0; i < clamped; i++)
            if (text.charAt(i) == '\n') line++;
        return line;
    }

    /** Cursor Ln/Col + total lines at the status bar right end;
     *  tap jumps to line. */
    private void updateCursorPos() {
        if (cursorPos == null || editor == null) return;
        try {
            int off = Math.max(0, Math.min(
                    editor.getSelectionStart(),
                    editor.getText().length()));
            android.text.Layout lay = editor.getLayout();
            int total = lineCount();
            int line, col;
            if (lay != null && lay.getLineCount() == total) {
                line = lay.getLineForOffset(off);
                col = off - lay.getLineStart(line);
            } else {
                // Split long line: logical line/col by scan.
                CharSequence text = editor.getText();
                line = 0;
                int lineStart = 0;
                for (int i = 0; i < off; i++) {
                    if (text.charAt(i) == '\n') {
                        line++;
                        lineStart = i + 1;
                    }
                }
                col = off - lineStart;
            }
            if (line == cursorPosLine && col == cursorPosCol
                    && total == cursorPosTotal) return;
            cursorPosLine = line;
            cursorPosCol = col;
            cursorPosTotal = total;
            cursorPos.setText((line + 1) + ":" + (col + 1)
                    + " / " + total + " "
                    + I18n.t(this, "行"));
        } catch (Exception ignored) {}
    }

    private void renderAnalysisBar() {
        if (analysisBar == null || analysisText == null || prefs == null) return;
        if (!analysisRan) {
            analysisBar.setVisibility(View.GONE);
            lastAnalysisSig = "";
            return;
        }
        boolean dark = prefs.editorDark();
        boolean tight = Ui.isTightText(this);
        int cursorLine = 1;
        if (editor != null && editor.getLayout() != null) {
            int cursor = Math.max(0, Math.min(
                    editor.getSelectionStart(),
                    editor.getText().length()));
            cursorLine = logicalLineForOffset(cursor);
        }
        int errors;
        int warnings;
        int others;
        String label;
        if (analysisBarFor == currentIssues
                && analysisBarCursorLine == cursorLine) {
            errors = analysisBarErrors;
            warnings = analysisBarWarnings;
            others = analysisBarOthers;
            label = analysisBarLabel;
        } else {
            errors = 0;
            warnings = 0;
            others = 0;
            for (Analyzer.Issue issue : currentIssues) {
                if (issue.severe()) errors++;
                else if (Analyzer.WARNING.equals(issue.level)) warnings++;
                else others++;
            }
            if (currentIssues.isEmpty()) {
                label = "无问题 · 代码检查通过";
            } else {
                StringBuilder sb = new StringBuilder();
                if (others > 0) sb.append("其他 ").append(others).append(" · ");
                Analyzer.Issue focus = cursorLineIssue();
                if (focus == null) focus = currentIssues.get(0);
                String shortMsg = UNDEFINED_MSG.matcher(
                        UNUSED_IMPORT_MSG.matcher(focus.message)
                                .replaceFirst("$1 未使用"))
                        .replaceFirst("未定义 ");
                sb.append("第 ").append(focus.line).append(" 行：")
                        .append(shortMsg);
                label = sb.toString();
            }
            analysisBarFor = currentIssues;
            analysisBarCursorLine = cursorLine;
            analysisBarErrors = errors;
            analysisBarWarnings = warnings;
            analysisBarOthers = others;
            analysisBarLabel = label;
        }
        String ext = currentExt();
        boolean pyFile = ext.isEmpty() || ext.equals("py")
                || ext.equals("pyw");
        // Signature first, view mutations after: this runs on
        // every selection change (every keystroke), and the old
        // order setText/setImageResource/setVisibility on ~10
        // views before discovering nothing had changed, forcing
        // a re-layout of the status bar per character.
        updateCursorPos();
        String sig = errors + "/" + warnings + "/" + others + "/"
                + dark + "/" + tight + "/" + ext + "/" + label
                + "/" + I18n.resolved(this);
        if (sig.equals(lastAnalysisSig)
                && analysisBar.getVisibility() == View.VISIBLE) {
            return; // nothing visible changed; skip re-layout
        }
        lastAnalysisSig = sig;
        if (currentIssues.isEmpty()) {
            analysisIcon.setImageResource(R.drawable.ic_check);
            analysisIcon.setColorFilter(dark ? 0xFF3ECF8E : 0xFF1F9D66);
            analysisErrors.setVisibility(View.GONE);
            analysisWarnings.setVisibility(View.GONE);
            if (analysisDiv1 != null) analysisDiv1.setVisibility(View.GONE);
            if (analysisDiv2 != null) analysisDiv2.setVisibility(View.GONE);
            if (analysisDiv3 != null) analysisDiv3.setVisibility(View.GONE);
            if (analysisAiBtn != null) analysisAiBtn.setVisibility(View.GONE);
        } else {
            analysisIcon.setImageResource(R.drawable.ic_info);
            analysisIcon.setColorFilter(issueColor(errors > 0
                    ? Analyzer.ERROR : Analyzer.WARNING));
            // Both counts always show together (警告 0 included):
            // an undefined-name-only file must still display its
            // warning count, not hide the segment entirely.
            analysisErrors.setText(I18n.t(this, tight
                    ? "错" : "错误") + " " + errors);
            analysisErrors.setTextColor(errors > 0
                    ? issueColor(Analyzer.ERROR)
                    : (dark ? 0xFF718096 : 0xFF9AA6B5));
            analysisErrors.setVisibility(View.VISIBLE);
            analysisWarnings.setText(I18n.t(this, tight
                    ? "警" : "警告") + " " + warnings);
            analysisWarnings.setTextColor(warnings > 0
                    ? issueColor(Analyzer.WARNING)
                    : (dark ? 0xFF718096 : 0xFF9AA6B5));
            analysisWarnings.setVisibility(View.VISIBLE);
            analysisErrors.setContentDescription(errors > 0
                    ? I18n.t(this, "错误") + " " + errors
                    : I18n.t(this, "没有错误"));
            analysisWarnings.setContentDescription(warnings > 0
                    ? I18n.t(this, "警告") + " " + warnings
                    : I18n.t(this, "没有警告"));
            if (analysisAiBtn != null) {
                analysisAiBtn.setVisibility(errors > 0 ? View.VISIBLE : View.GONE);
            }
            if (analysisDiv1 != null) {
                analysisDiv1.setVisibility(View.VISIBLE);
            }
            if (analysisDiv2 != null) {
                analysisDiv2.setVisibility(View.VISIBLE);
            }
            if (analysisDiv3 != null) {
                analysisDiv3.setVisibility(errors > 0
                        ? View.VISIBLE : View.GONE);
            }
        }
        if (analysisFormatBtn != null) {
            // 320dp: format + counts + message + cursor + AI
            // overflowed and squeezed the message to 0 width.
            // Narrow keeps counts/message/AI; format stays in
            // the editor menu, cursor pos in goto-line.
            analysisFormatBtn.setVisibility(pyFile && !tight
                    ? View.VISIBLE : View.GONE);
            if (cursorPos != null) {
                cursorPos.setVisibility(tight
                        ? View.GONE : View.VISIBLE);
            }
        }
        if (analysisDiv0 != null) {
            // Landscape19: tight hides the format button but
            // its divider stayed as a stray hairline.
            analysisDiv0.setVisibility(pyFile && !tight
                    ? View.VISIBLE : View.GONE);
        }
        String shownLabel = I18n.t(this, label);
        if (!shownLabel.equals(analysisText.getText().toString())) {
            analysisText.setText(shownLabel);
        }
        analysisText.setContentDescription(shownLabel
                + (currentIssues.isEmpty() ? ""
                        : "，" + I18n.t(this, "点按查看全部问题")));
        if (analysisBar.getVisibility() != View.VISIBLE) {
            analysisBar.setVisibility(View.VISIBLE);
        }
        updateFabMargin();
    }

    /** Disable key for an issue category (code, else level+message). */
    static String issueKey(Analyzer.Issue issue) {
        return issue.code != null && !issue.code.isEmpty()
                ? issue.code : issue.level + ":" + issue.message;
    }

    /** Tap 错误/警告 in the status bar: detail of the first issue of
     *  that level at/after the cursor (wrapping), per reference. */
    private void showIssueDetailOfLevel(boolean severe) {
        Analyzer.Issue first = null;
        Analyzer.Issue next = null;
        int cursorLine = 1;
        CharSequence text = editor.getText();
        int cursor = Math.max(0, Math.min(editor.getSelectionStart(), text.length()));
        for (int i = 0; i < cursor; i++) if (text.charAt(i) == '\n') cursorLine++;
        for (Analyzer.Issue issue : currentIssues) {
            boolean match = severe ? issue.severe()
                    : Analyzer.WARNING.equals(issue.level);
            if (!match) continue;
            if (first == null) first = issue;
            if (issue.line > cursorLine) { next = issue; break; }
        }
        Analyzer.Issue target = next != null ? next : first;
        if (target != null) showIssueDetail(target);
        else {
            // 0 of this level: say so instead of opening the
            // full issue list, which read as a mis-tap. The
            // message area / bar still opens all issues.
            Ui.notice(this, severe ? "没有错误" : "没有警告");
        }
    }

    /** Send current errors    /** Send current errors (line + message) and code context to AI. */
    private void aiAnalyzeIssues() {
        if (currentIssues.isEmpty()) {
            Ui.notice(this, "无问题，代码检查通过");
            return;
        }
        if (issuesPopup != null) issuesPopup.dismiss();
        StringBuilder sb = new StringBuilder();
        sb.append("我的 Python 代码有语法/代码问题，请分析原因并直接用 "
                + "propose_edit 修改文件修复，不要口头问我。\n问题列表：\n");
        int shown = 0;
        for (Analyzer.Issue issue : currentIssues) {
            if (shown++ >= 20) break;
            sb.append("- 第 ").append(issue.line).append(" 行:")
                    .append(issue.col).append(" [")
                    .append(levelName(issue.level)).append("] ")
                    .append(issue.message);
            if (!issue.suggestion.isEmpty()) {
                sb.append("（").append(issue.suggestion).append("）");
            }
            sb.append("\n");
        }
        // Only the first 12k chars are sent; don't copy a
        // whole 2M-char buffer to truncate it afterwards.
        String code = "";
        if (editor != null) {
            CharSequence t = editor.getText();
            code = t.subSequence(0, Math.min(12000, t.length())).toString();
            if (t.length() > 12000) code += "\n# …（已截断）";
        }
        sb.append("\n当前代码：\n```python\n").append(code).append("\n```");
        askAi(sb.toString());
    }

    /** Problems panel: compact bottom sheet, tap a row to jump. */
    private void showIssues() {
        if (!analysisRan) {
            scheduleAnalysis();
            Ui.notice(this, "正在检测…");
            return;
        }
        if (currentIssues.isEmpty()) {
            Ui.notice(this, "无问题，代码检查通过");
            return;
        }
        if (issuesPopup != null) issuesPopup.dismiss();
        int errors = 0;
        int warnings = 0;
        for (Analyzer.Issue issue : currentIssues) {
            if (issue.severe()) errors++;
            else if (Analyzer.WARNING.equals(issue.level)) warnings++;
        }
        LinearLayout panel = Ui.col(this);
        // Floating panel layer (audit P2-45): panel tint + panel
        // border like menus/dialogs, not CARD+BORDER hairline
        // that vanished against the editor in light mode.
        panel.setBackground(Ui.panelBg(16, this));
        Ui.clipRounded(panel, 16);
        panel.setPadding(Ui.dp(this, 8), Ui.dp(this, 8),
                Ui.dp(this, 8), Ui.dp(this, 8));
        LinearLayout header = Ui.row(this);
        header.setPaddingRelative(Ui.dp(this, 8), Ui.dp(this, 4),
                Ui.dp(this, 4), Ui.dp(this, 4));
        TextView title = Ui.text(this, "问题", 15, Ui.TEXT, true);
        header.addView(title, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView counts = Ui.text(this,
                "  错误 " + errors + " · 警告 " + warnings
                        + " · 共 " + currentIssues.size() + " 个",
                12, Ui.MUTED, false);
        // Landscape15: weight-1 counts wrapped to two lines
        // in a narrow split pane and pushed the header (and
        // popup) taller; ellipsize on one line instead.
        counts.setSingleLine(true);
        counts.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(counts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (errors > 0) {
            TextView aiBtn = Ui.text(this, "AI 分析", 12, Ui.BLUE_DARK, true);
            aiBtn.setBackground(null);
            aiBtn.setPadding(Ui.dp(this, 8), Ui.dp(this, 8),
                    Ui.dp(this, 8), Ui.dp(this, 8));
            aiBtn.setMinHeight(Ui.dp(this, 44));
            aiBtn.setGravity(Gravity.CENTER);
            Ui.addRipple(aiBtn, 0);
            aiBtn.setClickable(true);
            aiBtn.setOnClickListener(v -> aiAnalyzeIssues());
            header.addView(aiBtn);
        }
        ImageView close = Ui.iconBtn(this, R.drawable.ic_close, "关闭");
        close.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        header.addView(close);
        panel.addView(header);
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = Ui.col(this);
        scroll.addView(list);
        // Audit P2-57: past 100 issues used to be a dead-end note;
        // append the next page in place instead.
        final int[] shownBox = {Math.min(currentIssues.size(), 100)};
        for (int i = 0; i < shownBox[0]; i++) {
            list.addView(issueRow(currentIssues.get(i)));
        }
        if (currentIssues.size() > shownBox[0]) {
            TextView more = Ui.text(this, "", 13, Ui.BLUE_DARK, true);
            more.setPadding(Ui.dp(this, 12), Ui.dp(this, 8),
                    Ui.dp(this, 12), Ui.dp(this, 8));
            more.setMinHeight(Ui.dp(this, 44));
            more.setGravity(Gravity.CENTER_VERTICAL);
            Ui.addRipple(more, 0);
            more.setClickable(true);
            Runnable labelMore = () -> more.setText(I18n.t(this, "显示更多（已显示 "
                    + shownBox[0] + " / " + currentIssues.size() + "）"));
            labelMore.run();
            more.setOnClickListener(v -> {
                int from = shownBox[0];
                int to = Math.min(currentIssues.size(), from + 100);
                int at = list.indexOfChild(more);
                for (int i = from; i < to; i++) {
                    list.addView(issueRow(currentIssues.get(i)), at++);
                }
                shownBox[0] = to;
                if (to >= currentIssues.size()) list.removeView(more);
                else labelMore.run();
            });
            list.addView(more);
        }
        panel.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        int screenW = Ui.windowWidthPx(this);
        int screenH = Ui.windowHeightPx(this);
        // No transparent shadow margin (audit P2-37/P2-45): the
        // popup bounds are the panel bounds (outside tap really
        // dismisses), and the panel is registered as an overlay
        // like menus/dialogs so MCP observe can see it.
        // 296b landscape audit: very wide tablets match the
        // dialog tier (880dp at >=1080dp) instead of the
        // flat 720dp cap every other panel already left.
        int issuesW = Math.min(screenW - Ui.dp(this, 16),
                Ui.dp(this, Ui.columnCount(this) >= 3 ? 880 : 720));
        panel.setLayoutParams(new ViewGroup.LayoutParams(
                issuesW, ViewGroup.LayoutParams.WRAP_CONTENT));
        issuesPopup = new PopupWindow(panel, issuesW,
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        issuesPopup.setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(
                        android.graphics.Color.TRANSPARENT));
        issuesPopup.setElevation(0);
        issuesPopup.setOutsideTouchable(true);
        close.setOnClickListener(v -> issuesPopup.dismiss());
        Ui.registerOverlay(panel, "issues", issuesPopup::dismiss);
        // Rotation / split-screen drag (296b, same guard as
        // Ui menus): width, height cap and bottom anchor
        // were baked at open, so a tier change stranded the
        // popup at the old orientation's size/place.
        // Landscape17: same-tier split drags slipped past
        // the orientation+columns test -- a 600->400dp pane
        // kept a 584dp-wide popup with the close/AI actions
        // off-pane, and halving the pane height kept the
        // old 55% cap covering the whole pane. Compare the
        // window dp size itself; it does not move for the
        // IME, so keyboard/list relayouts still keep it.
        final int issuesWinWL17 = getResources()
                .getConfiguration().screenWidthDp;
        final int issuesWinHL17 = getResources()
                .getConfiguration().screenHeightDp;
        View decor296b = getWindow().getDecorView();
        View.OnLayoutChangeListener issuesTierWatch296b =
                (issV296b, issL296b, issT296b, issR296b,
                        issB296b, issOl296b, issOt296b,
                        issOr296b, issOb296b) -> {
                    android.content.res.Configuration cfgL17 =
                            getResources().getConfiguration();
                    if ((cfgL17.screenWidthDp != issuesWinWL17
                            || cfgL17.screenHeightDp
                                    != issuesWinHL17)
                            && issuesPopup != null
                            && issuesPopup.isShowing()) {
                        issuesPopup.dismiss();
                    }
                };
        decor296b.addOnLayoutChangeListener(issuesTierWatch296b);
        issuesPopup.setOnDismissListener(() -> {
            decor296b.removeOnLayoutChangeListener(
                    issuesTierWatch296b);
            Ui.unregisterOverlay(panel);
        });
        panel.measure(View.MeasureSpec.makeMeasureSpec(
                        issuesW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0,
                        View.MeasureSpec.UNSPECIFIED));
        // Phone landscape is ~360dp tall: 55% left ~198dp
        // (header + two issues). Compact height gets the
        // sheet-like 78% other bottom panels use (296b).
        int maxH = (int) (screenH
                * (Ui.isCompactHeight(this) ? 0.78f : 0.55f));
        if (panel.getMeasuredHeight() > maxH) {
            issuesPopup.setHeight(maxH);
        }
        View root = getWindow().getDecorView();
        issuesPopup.showAtLocation(root, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL,
                0, Ui.dp(this, 8));
        panel.setAlpha(0f);
        panel.setTranslationY(Ui.dp(this, 16));
        panel.animate().alpha(1f).translationY(0f).setDuration(180)
                .setInterpolator(Ui.easeOut())
                .withEndAction(() -> { panel.setAlpha(1f); panel.setTranslationY(0f); })
                .start();
        panel.postDelayed(() -> { panel.setAlpha(1f); panel.setTranslationY(0f); }, 700);
    }

    private View issueRow(Analyzer.Issue issue) {
        LinearLayout row = Ui.row(this);
        row.setPaddingRelative(Ui.dp(this, 12), Ui.dp(this, 8),
                Ui.dp(this, 8), Ui.dp(this, 8));
        row.setGravity(Gravity.TOP);
        Ui.addRipple(row, 10);
        row.setClickable(true);
        View dot = new View(this);
        int dotColor = issue.severe() ? Ui.RED
                : Analyzer.WARNING.equals(issue.level)
                        ? (Ui.dark ? Ui.YELLOW : 0xFFD97706) : Ui.FAINT;
        dot.setBackground(Ui.bg(dotColor, 999, this));
        LinearLayout.LayoutParams dotP = Ui.lp(Ui.dp(this, 8), Ui.dp(this, 8));
        dotP.topMargin = Ui.dp(this, 4);
        row.addView(dot, dotP);
        row.addView(Ui.spacer(this, 10, 1));
        LinearLayout texts = Ui.col(this);
        TextView head = Ui.text(this,
                "第 " + issue.line + " 行:" + issue.col + " · "
                        + levelName(issue.level),
                12, Ui.MUTED, true);
        texts.addView(head);
        TextView msg = Ui.text(this, issue.message, 14, Ui.TEXT, false);
        msg.setMaxLines(2);
        msg.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(msg);
        if (!issue.suggestion.isEmpty()) {
            TextView sug = Ui.text(this, issue.suggestion, 12, Ui.MUTED, false);
            sug.setMaxLines(2);
            sug.setEllipsize(android.text.TextUtils.TruncateAt.END);
            texts.addView(sug);
        }
        row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (issue.hasFix()) {
            TextView fix = Ui.text(this, issue.fixLabel, 12, Ui.BLUE_DARK, true);
            // Landscape15: a long fix label wrapped freely
            // and squeezed the issue text to a sliver in a
            // narrow pane; cap it like other row actions.
            fix.setMaxLines(2);
            fix.setEllipsize(android.text.TextUtils.TruncateAt.END);
            fix.setMaxWidth(Ui.dp(this,
                    Ui.twoColumn(this) ? 160 : 112));
            fix.setContentDescription(issue.fixLabel);
            fix.setBackground(null);
            fix.setPadding(Ui.dp(this, 8), Ui.dp(this, 8),
                    Ui.dp(this, 8), Ui.dp(this, 8));
            Ui.addRipple(fix, 0);
            fix.setMinHeight(Ui.dp(this, 44));
            fix.setGravity(Gravity.CENTER);
            fix.setClickable(true);
            fix.setOnClickListener(v -> {
                if (issuesPopup != null) issuesPopup.dismiss();
                applyFix(issue);
            });
            LinearLayout.LayoutParams fixP = Ui.lp(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            fixP.setMarginStart(Ui.dp(this, 8));
            row.addView(fix, fixP);
        }
        row.setOnClickListener(v -> {
            if (issuesPopup != null) issuesPopup.dismiss();
            showIssueDetail(issue);
        });
        // Audit P2-58: long press used to duplicate tap; copy the
        // issue text instead (tap still opens the detail).
        row.setContentDescription(I18n.t(this, "第 " + issue.line + " 行 " + issue.message
                + "，点按看详情，长按复制"));
        row.setOnLongClickListener(v -> {
            Ui.notice(this, Ui.copyToClipboard(this, "PyNova 问题",
                    "第 " + issue.line + " 行:" + issue.col + " · "
                            + levelName(issue.level) + "\n"
                            + issue.message
                            + (issue.suggestion.isEmpty() ? ""
                                    : "\n" + issue.suggestion))
                    ? "已复制这条问题" : "复制失败，剪贴板不可用");
            return true;
        });
        return row;
    }

    /** Issue detail via the shared Ui dialog (audit P2-46):
     *  panel layer, overlay registration, scrollable body and
     *  the user's button-layout setting all come from Ui
     *  instead of a hand-built Dialog that truncated the
     *  message at 6 lines and ignored those rules. */
    private void showIssueDetail(Analyzer.Issue issue) {
        String title = issue.severe() ? "错误"
                : Analyzer.WARNING.equals(issue.level) ? "警告"
                : levelName(issue.level);
        LinearLayout body = Ui.col(this);
        TextView where = Ui.text(this,
                "第 " + issue.line + " 行:" + issue.col
                        + (issue.code != null && !issue.code.isEmpty()
                                ? " · " + issue.code : ""),
                12, Ui.MUTED, false);
        body.addView(where);
        String codeLine = "";
        if (analysisSource != null && !analysisSource.isEmpty()
                && issue.line >= 1) {
            // Scan to the line in place (303 hot-path6): the
            // old split copied every line of the analysed
            // file to read one of them.
            int fromH6 = 0;
            for (int lnH6 = 1; lnH6 < issue.line; lnH6++) {
                int nlH6 = analysisSource.indexOf('\n', fromH6);
                if (nlH6 < 0) { fromH6 = -1; break; }
                fromH6 = nlH6 + 1;
            }
            if (fromH6 >= 0) {
                int toH6 = analysisSource.indexOf('\n', fromH6);
                if (toH6 < 0) toH6 = analysisSource.length();
                codeLine = analysisSource
                        .substring(fromH6, toH6).trim();
            }
        }
        if (!codeLine.isEmpty()) {
            TextView code = Ui.rawText(this, codeLine, 13, Ui.TEXT, false);
            // Wrap instead of one truncated line: the Ui dialog
            // body scrolls, so the full line stays readable.
            code.setContentDescription(codeLine);
            code.setTypeface(Typeface.MONOSPACE);
            code.setBackground(Ui.bg(Ui.BG, 8, this));
            code.setPadding(Ui.dp(this, 10), Ui.dp(this, 8),
                    Ui.dp(this, 10), Ui.dp(this, 8));
            LinearLayout.LayoutParams codeP = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            codeP.topMargin = Ui.dp(this, 12);
            body.addView(code, codeP);
        }
        TextView msg = Ui.text(this, issue.message, 14, Ui.TEXT, false);
        msg.setLineSpacing(0, 1.28f);
        LinearLayout.LayoutParams msgP = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        msgP.topMargin = Ui.dp(this, 12);
        body.addView(msg, msgP);
        if (!issue.suggestion.isEmpty()) {
            TextView sug = Ui.text(this, issue.suggestion, 13,
                    Ui.MUTED, false);
            sug.setLineSpacing(0, 1.28f);
            LinearLayout.LayoutParams sugP = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sugP.topMargin = Ui.dp(this, 6);
            body.addView(sug, sugP);
        }
        // Primary (last) is 跳转到该行, as before; 禁用 stays
        // danger-toned. Ui lays these out horizontally (or
        // vertically when the user chose that shape setting).
        java.util.List<String> labels = new java.util.ArrayList<>();
        java.util.List<Boolean> danger = new java.util.ArrayList<>();
        java.util.List<Ui.DialogButton> actions =
                new java.util.ArrayList<>();
        labels.add("禁用此消息");
        danger.add(true);
        actions.add(() -> {
            prefs.setIssueDisabled(issueKey(issue), true);
            if (issuesPopup != null) issuesPopup.dismiss();
            Ui.notice(this, "已禁用此消息，可在设置-代码分析中恢复");
            scheduleAnalysis();
        });
        if (issue.hasFix()) {
            labels.add(issue.fixLabel);
            danger.add(false);
            actions.add(() -> applyFix(issue));
        }
        labels.add("AI 分析");
        danger.add(false);
        actions.add(this::aiAnalyzeIssues);
        labels.add("关闭");
        danger.add(false);
        actions.add(null);
        labels.add("跳转到该行");
        danger.add(false);
        actions.add(() -> gotoIssue(issue));
        boolean[] dangerArr = new boolean[danger.size()];
        for (int i = 0; i < danger.size(); i++) {
            dangerArr[i] = danger.get(i);
        }
        Ui.showDialog(this, title, null, body,
                labels.toArray(new String[0]), dangerArr,
                actions.toArray(new Ui.DialogButton[0]));
    }
    private void applyFix(Analyzer.Issue issue) {
        if (!issue.hasFix()) return;
        // Same check as current.equals(analysisSource) but
        // without copying the whole buffer first.
        CharSequence current = editor.getText();
        boolean unchanged = analysisSource != null
                && current.length() == analysisSource.length();
        if (unchanged) {
            for (int i = 0; i < current.length(); i++) {
                if (current.charAt(i) != analysisSource.charAt(i)) {
                    unchanged = false;
                    break;
                }
            }
        }
        if (!unchanged) {
            Ui.notice(this, "代码已变化，正在重新检测");
            scheduleAnalysis();
            return;
        }
        if (current.subSequence(issue.fixFrom, issue.fixTo)
                .toString().equals(issue.fixText)) return;
        pushUndoSnapshot();
        applyingEdit = true;
        try {
            editor.getText().replace(issue.fixFrom, issue.fixTo, issue.fixText);
            int at = Math.min(editor.getText().length(),
                    issue.fixFrom + issue.fixText.length());
            editor.setSelection(at);
        } finally {
            applyingEdit = false;
        }
        afterEdit();
        Ui.notice(this, "已修复：" + issue.fixLabel);
    }

    private void gotoIssue(Analyzer.Issue issue) {
        gotoLineCol(issue.line, issue.col,
                Math.max(issue.col + 1, issue.endCol));
    }

    /** Largest legal editor scrollY for the current text/height. */
    private int maxEditorScrollY() {
        if (editor == null || editor.getLayout() == null) return 0;
        int content = editor.getLayout().getHeight()
                + editor.getPaddingTop() + editor.getPaddingBottom();
        return Math.max(0, content - editor.getHeight());
    }

    /** Largest legal editor scrollX (widest line + a little tail). */
    private int maxEditorScrollX() {
        if (editor == null || editor.getLayout() == null) return 0;
        int content = editor.getLayout().getWidth()
                + editor.getPaddingLeft() + editor.getPaddingRight()
                + Ui.dp(this, 8);
        return Math.max(0, content - editor.getWidth());
    }

    /** Editor scroll can never run past the text (blank code area). */
    private void clampEditorScroll() {
        if (editor == null) return;
        int y = Math.max(0, Math.min(editor.getScrollY(), maxEditorScrollY()));
        int x = Math.max(0, Math.min(editor.getScrollX(), maxEditorScrollX()));
        if (x != editor.getScrollX() || y != editor.getScrollY()) {
            editor.scrollTo(x, y);
        }
        if (gutter != null) gutter.setScrollOffset(y);
    }

    /**
     * Layout invariant, checked after every operation class
     * (selection/comment/find/jump/theme/drawer/return-from-page):
     * root and content unpanned, top slot pinned at y=0, editor
     * scroll inside the text. Any violation is reset immediately
     * instead of leaving a blank screen for the user to report.
     */
    private void guardLayout() {
        // Diff-only resets (288 hot-path): guardLayoutSoon
        // runs this on every keystroke; the unconditional
        // setTranslation/setAlpha calls each re-ran View
        // invalidation bookkeeping even when already at the
        // invariant values. selectionBar's animate().cancel()
        // below stays unconditional -- a running fade must
        // still be stopped even at alpha 1.
        if (rootView != null) {
            if (rootView.getScrollX() != 0 || rootView.getScrollY() != 0) {
                rootView.scrollTo(0, 0);
            }
            if (rootView.getTranslationX() != 0f) {
                rootView.setTranslationX(0f);
            }
            if (rootView.getTranslationY() != 0f) {
                rootView.setTranslationY(0f);
            }
        }
        if (contentView != null) {
            if (contentView.getScrollX() != 0 || contentView.getScrollY() != 0) {
                contentView.scrollTo(0, 0);
            }
            if (contentView.getTranslationX() != 0f) {
                contentView.setTranslationX(0f);
            }
            if (contentView.getTranslationY() != 0f) {
                contentView.setTranslationY(0f);
            }
            if (contentView.getAlpha() != 1f) contentView.setAlpha(1f);
        }
        if (topSlot != null) {
            if (topSlot.getTranslationX() != 0f) {
                topSlot.setTranslationX(0f);
            }
            if (topSlot.getTranslationY() != 0f) {
                topSlot.setTranslationY(0f);
            }
            if (topSlot.getAlpha() != 1f) topSlot.setAlpha(1f);
        }
        if (selectionBar != null) {
            selectionBar.animate().cancel();
            if (selectionBar.getAlpha() != 1f) {
                selectionBar.setAlpha(1f);
            }
            if (selectionBar.getTranslationY() != 0f) {
                selectionBar.setTranslationY(0f);
            }
        }
        clampEditorScroll();
    }

    private boolean guardLayoutPostPending;
    private final Runnable guardLayoutTask = () -> {
        guardLayoutPostPending = false;
        guardLayout();
    };

    /** Post-operation guard: run once now and once after
     *  layout. The posted pass is coalesced: afterEdit calls
     *  this on every keystroke, and queueing one posted guard
     *  per key only re-ran the same resets frame after frame.
     *  The immediate pass still runs on every call, so jump /
     *  selection callers keep their synchronous reset. */
    private void guardLayoutSoon() {
        guardLayout();
        if (contentView != null && !guardLayoutPostPending) {
            guardLayoutPostPending = true;
            contentView.post(guardLayoutTask);
        }
    }

    /** After jump/comment/selection ops: sync bars, clamp scroll,
     *  then scroll the target line into the single editor viewport. */
    private void stabilizeEditorLayout(int offset) {
        updateSelectionBar();
        guardLayoutSoon();
        scrollToOffset(offset);
        // Programmatic jump is finished synchronously; do not leave
        // the cursor hidden until the scroll-settle callback.
        editorScrolling = false;
        selectionUiPending = false;
        editor.post(this::updateCursorVisibility);
    }

    private void flashRange(int from, int to) {
        if (to <= from) return;
        android.text.style.BackgroundColorSpan span =
                new android.text.style.BackgroundColorSpan(0x66FFC107);
        editor.getText().setSpan(span, from, to,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ui.postDelayed(() -> {
            try { editor.getText().removeSpan(span); } catch (Exception ignored) {}
        }, 900);
    }

    private void gotoLineCol(int lineNumber, int col, int endCol) {
        CharSequence text = editor.getText();
        int line = 1;
        int offset = 0;
        while (line < lineNumber && offset < text.length()) {
            if (text.charAt(offset) == '\n') line++;
            offset++;
        }
        int lineEnd = offset;
        while (lineEnd < text.length() && text.charAt(lineEnd) != '\n') {
            lineEnd++;
        }
        int from = Math.min(lineEnd, offset + Math.max(0, col - 1));
        int to = Math.min(lineEnd, offset + Math.max(0, endCol - 1));
        editor.requestFocus();
        editor.setSelection(from, Math.max(from, to));
        stabilizeEditorLayout(from);
        flashRange(from, Math.max(from, to));
    }

    private static String levelName(String level) {
        switch (level) {
            case Analyzer.FATAL: return "致命错误";
            case Analyzer.ERROR: return "错误";
            case Analyzer.WARNING: return "警告";
            case Analyzer.CONVENTION: return "约定";
            default: return "重构建议";
        }
    }

    // ---------- Name menu: 获取名称 / 跳转到赋值 / 跳转到定义 ----------

    /** "[\\p{L}_][\\p{L}\\p{Nd}_]*" without recompiling the
     *  regex on every menu open (303 hot-path6). Code-point
     *  loop so supplementary-plane letters match exactly as
     *  the regex did. */
    private static boolean isIdentName(String s) {
        if (s.isEmpty()) return false;
        int cp = s.codePointAt(0);
        if (cp != '_' && !Character.isLetter(cp)) return false;
        for (int i = Character.charCount(cp); i < s.length();) {
            cp = s.codePointAt(i);
            if (cp != '_' && !Character.isLetter(cp)
                    && Character.getType(cp)
                            != Character.DECIMAL_DIGIT_NUMBER) {
                return false;
            }
            i += Character.charCount(cp);
        }
        return true;
    }

    /** Name at the cursor (or current selection), or null. */
    private String wordAtCursor() {
        CharSequence text = editor.getText();
        int selStart = Math.max(0, Math.min(editor.getSelectionStart(),
                text.length()));
        int selEnd = Math.max(selStart, Math.min(editor.getSelectionEnd(),
                text.length()));
        if (selEnd > selStart) {
            String sel = text.subSequence(selStart, selEnd)
                    .toString().trim();
            if (isIdentName(sel)) return sel;
        }
        int start = selStart;
        while (start > 0) {
            char c = text.charAt(start - 1);
            if (Character.isLetterOrDigit(c) || c == '_') start--;
            else break;
        }
        int end = selStart;
        while (end < text.length()) {
            char c = text.charAt(end);
            if (Character.isLetterOrDigit(c) || c == '_') end++;
            else break;
        }
        if (end <= start) return null;
        String name = text.subSequence(start, end).toString();
        return isIdentName(name) ? name : null;
    }

    private void showNameMenu(View anchor) {
        String name = wordAtCursor();
        if (name == null) {
            Ui.notice(this, "先把光标放到一个名字上");
            return;
        }
        String text = sharedSnapshot();
        Analyzer.Pos def = Analyzer.findDefinitionPos(text, name);
        Analyzer.Pos assign = Analyzer.findAssignmentPos(text, name);
        List<Ui.MenuItem> items = new ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_copy, "复制名称",
                name + " · " + Analyzer.nameKind(text, name),
                () -> copyName(name)));
        if (assign != null) {
            items.add(new Ui.MenuItem(R.drawable.ic_goto, "跳转到赋值",
                    "第 " + assign.line + " 行",
                    () -> gotoLineCol(assign.line, assign.col,
                            assign.col + name.length())));
        } else {
            items.add(Ui.MenuItem.disabled(R.drawable.ic_goto, "跳转到赋值",
                    "没找到赋值"));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_goto, "跳转到定义",
                def != null ? "第 " + def.line + " 行 · jedi 跨文件"
                        : "jedi 跨文件查找",
                this::gotoDefinition));
        Analyzer.Issue here = cursorLineIssue();
        if (here != null) {
            items.add(new Ui.MenuItem(
                    here.severe() ? R.drawable.ic_close : R.drawable.ic_info,
                    "查看此行问题", here.message,
                    () -> showIssueDetail(here)));
        }
        Ui.showMenu(this, anchor, name, items, prefs.editorDark());
    }

    private void copyName(String name) {
        Ui.copyToClipboard(this, "PyNova 名称", name);
        Ui.notice(this, "名称：" + name + "（"
                + Analyzer.nameKind(sharedSnapshot(), name)
                + "，已复制）");
    }

    private void gotoDefinitionLocal() {
        String name = wordAtCursor();
        if (name == null) {
            Ui.notice(this, "先把光标放到一个名字上");
            return;
        }
        Analyzer.Pos def = Analyzer.findDefinitionPos(
                sharedSnapshot(), name);
        if (def != null) {
            gotoLineCol(def.line, def.col, def.col + name.length());
            Ui.notice(this, name + " 定义在第 " + def.line + " 行");
        } else {
            Ui.notice(this, "没找到 " + name + " 的定义（可能是内置或导入的）");
        }
    }

    private void gotoAssignment() {
        String name = wordAtCursor();
        if (name == null) {
            Ui.notice(this, "先把光标放到一个名字上");
            return;
        }
        Analyzer.Pos assign = Analyzer.findAssignmentPos(
                sharedSnapshot(), name);
        if (assign != null) {
            gotoLineCol(assign.line, assign.col, assign.col + name.length());
            Ui.notice(this, name + " 在第 " + assign.line + " 行赋值");
        } else {
            Ui.notice(this, "没找到 " + name + " 的赋值");
        }
    }

    private final Runnable occurrenceTask = this::applyOccurrences;
    private String occurrenceName = "";

    /** Tap/click a variable: every same-name reference lights up.
     *  Debounced so typing/selection drags never scan per frame;
     *  identifier-boundary match, keywords excluded. */
    private void scheduleOccurrences() {
        if (editor == null) return;
        ui.removeCallbacks(occurrenceTask);
        ui.postDelayed(occurrenceTask, 420); // staggered after typing pause
    }

    private void applyOccurrences() {
        if (editor == null || editor.getText() == null) return;
        if (editorComposing()) {
            ui.removeCallbacks(occurrenceTask);
            ui.postDelayed(occurrenceTask, 300);
            return;
        }
        if (editorScrolling) {
            // Scope scan + span churn mid-fling = jank.
            ui.removeCallbacks(occurrenceTask);
            ui.postDelayed(occurrenceTask, 220);
            return;
        }
        Editable text = editor.getText();
        if (text.length() > EDITOR_UI_SCAN_MAX_CHARS) {
            // Large-file degrade: no whole-text scan per tap.
            occurrenceName = "";
            for (OccurrenceSpan span
                    : text.getSpans(0, text.length(),
                            OccurrenceSpan.class)) {
                text.removeSpan(span);
            }
            return;
        }
        // PyCharm-style: only a click on a variable identifier
        // triggers, and only references resolving to the same
        // binding light up (Analyzer.findOccurrences). Clicks on
        // strings, keywords, attributes, kwargs or whitespace
        // return empty and clear any previous highlight.
        // 269: the whole-text scope scan runs on a background
        // thread over the shared snapshot; only span install
        // stays on the UI thread. Generation + editGen +
        // selection guards drop results computed for older
        // text or a cursor that has since moved.
        if (editor.getSelectionStart() != editor.getSelectionEnd()) {
            occurrenceGen++;
            occurrenceName = "";
            for (OccurrenceSpan span
                    : text.getSpans(0, text.length(),
                            OccurrenceSpan.class)) {
                text.removeSpan(span);
            }
            return;
        }
        final int sel = editor.getSelectionStart();
        final String source = sharedSnapshot();
        final long genAtStart = editGen;
        final int textId = System.identityHashCode(text);
        final int gen = ++occurrenceGen;
        if (isFinishing() || isDestroyed()
                || occurrenceExec.isShutdown()) return;
        try {
            occurrenceExec.execute(() -> {
                java.util.List<Analyzer.Occurrence> occ;
                try {
                    occ = Analyzer.findOccurrences(source, sel);
                } catch (Throwable ignored) {
                    return;
                }
                ui.post(() -> {
                    if (gen != occurrenceGen || genAtStart != editGen
                            || isFinishing() || isDestroyed()
                            || editor == null || editor.getText() == null
                            || System.identityHashCode(editor.getText())
                                    != textId
                            || editor.getSelectionStart() != sel
                            || editor.getSelectionEnd() != sel) {
                        return;
                    }
                    Editable now = editor.getText();
                    String key = "";
                    if (!occ.isEmpty()) {
                        StringBuilder kb = new StringBuilder();
                        // Key must not collide across files/theme:
                        // same positions in another tab or after
                        // dark switch previously suppressed
                        // re-highlighting.
                        kb.append(textId).append(':')
                                .append(now.length()).append(':')
                                .append(prefs != null
                                        && prefs.editorDark())
                                .append(':');
                        for (Analyzer.Occurrence o : occ) {
                            kb.append(o.start)
                                    .append(o.definition ? 'd' : 'u')
                                    .append(',');
                        }
                        key = kb.toString();
                    }
                    if (key.equals(occurrenceName)
                            && !key.isEmpty()) return;
                    occurrenceName = key;
                    for (OccurrenceSpan span : now.getSpans(0,
                            now.length(), OccurrenceSpan.class)) {
                        now.removeSpan(span);
                    }
                    boolean dark = prefs != null
                            && prefs.editorDark();
                    // Uses: soft amber/blue. Definitions (write
                    // access): stronger orange/green, like
                    // PyCharm's write highlight.
                    int useColor = dark ? 0x664C9AFF : 0x59FFC94D;
                    int defColor = dark ? 0x8058C472 : 0x73FF9F43;
                    for (Analyzer.Occurrence o : occ) {
                        if (o.end > now.length()) continue;
                        now.setSpan(new OccurrenceSpan(
                                o.definition ? defColor : useColor),
                                o.start, o.end,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    editor.invalidate();
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
        }
    }

    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private void scheduleHighlight() {
        ui.removeCallbacks(highlightTask);
        ui.postDelayed(highlightTask, 560); // staggered: completion first
    }

    private void runHighlight() {
        if (editor == null) return;
        if (editorComposing()) {
            ui.postDelayed(highlightTask, 300);
            return;
        }
        if (editorScrolling) {
            ui.postDelayed(highlightTask, 320);
            return;
        }
        int selStart = editor.getSelectionStart();
        int selEnd = editor.getSelectionEnd();
        Highlight.applyAround(editor.getText(),
                Ui.EditorTheme.of(prefs.editorDark()), editor.getSelectionStart());
        editor.invalidate();
        int len = editor.getText().length();
        if (selStart >= 0 && selEnd >= selStart && selEnd <= len) {
            editor.setSelection(selStart, selEnd);
        }
    }

    /** Large files highlight incrementally: when scrolling settles,
     *  colour the newly visible window (edit-time highlighting only
     *  covers the cursor window). Debounced so flings stay smooth. */
    private void scheduleVisibleHighlight() {
        if (editor == null || editor.getText().length() <= 12000) return;
        ui.removeCallbacks(visibleHighlightTask);
        ui.postDelayed(visibleHighlightTask, 60);
    }

    private void runVisibleHighlight() {
            if (editor == null || editor.getLayout() == null) return;
            if (editorComposing()) {
                ui.postDelayed(visibleHighlightTask, 300);
                return;
            }
            Layout layout = editor.getLayout();
            int scrollY = editor.getScrollY();
            int first = Math.max(0, layout.getLineForVertical(scrollY) - 2);
            int last = Math.min(layout.getLineCount() - 1,
                    layout.getLineForVertical(scrollY + editor.getHeight()) + 2);
            int selStart = editor.getSelectionStart();
            int selEnd = editor.getSelectionEnd();
            int winFrom = layout.getLineStart(first);
            int winTo = layout.getLineEnd(last);
            if (winTo - winFrom > 24000) {
                // Single huge line (minified/data): colour a
                // bounded window around the cursor instead of
                // regex-scanning the whole line on the UI thread.
                int center = selStart >= winFrom && selStart <= winTo
                        ? selStart : winFrom;
                winFrom = Math.max(winFrom, center - 12000);
                winTo = Math.min(winTo, winFrom + 24000);
            }
            Highlight.applyWindow(editor.getText(),
                    Ui.EditorTheme.of(prefs.editorDark()),
                    winFrom, winTo);
            editor.invalidate();
            int len = editor.getText().length();
            if (selStart >= 0 && selEnd >= selStart && selEnd <= len) {
                editor.setSelection(selStart, selEnd);
            }
    }

    private final java.util.Map<String, Runnable> draftTasks = new java.util.HashMap<>();

    // Draft / tabs.json writes run on one background thread: the
    // debounced draft pass used to serialize + write the draft
    // (and the whole tabs snapshot, content included) on the UI
    // thread 800ms after every typing pause. Ordering is kept by
    // a per-path generation: every enqueue and every synchronous
    // flush bumps the path's generation, and a queued write whose
    // generation is no longer current is skipped, so a stale
    // async write can never land after a newer flush/save state.
    // The actual file write holds DRAFT_WRITE_LOCK so it cannot
    // interleave with flushDraftsNow's synchronous writes (the
    // onPause safety net, unchanged). Static so activity
    // recreation keeps one FIFO queue.
    private static final java.util.concurrent.ExecutorService DRAFT_IO =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "yupy-draft-io");
                t.setDaemon(true);
                return t;
            });
    private static final Object DRAFT_WRITE_LOCK = new Object();
    private static final java.util.Map<String, Long> draftWriteGen =
            new java.util.HashMap<>();
    private static long draftWriteSeq;

    private static long bumpDraftGen(String path) {
        synchronized (DRAFT_WRITE_LOCK) {
            long gen = ++draftWriteSeq;
            draftWriteGen.put(path, gen);
            return gen;
        }
    }

    /** Queue a draft-file write (content null = delete). The
     *  optional callback runs on the UI thread only when the
     *  write actually landed (not superseded, no IO error). */
    private void enqueueDraftWrite(File target, String content,
                                   Runnable onWrittenUi) {
        final String path = target.getAbsolutePath();
        final long gen = bumpDraftGen(path);
        DRAFT_IO.execute(() -> {
            boolean wrote = false;
            synchronized (DRAFT_WRITE_LOCK) {
                Long current = draftWriteGen.get(path);
                if (current != null && current == gen) {
                    try {
                        if (content == null) target.delete();
                        else {
                            Io.write(target, content);
                            wrote = true;
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            if (wrote && onWrittenUi != null) ui.post(onWrittenUi);
        });
    }

    /** Synchronous draft write/delete for flushDraftsNow: bumps
     *  the generation first so any queued async write for the
     *  same path is skipped, then writes under the same lock. */
    private static void syncDraftWrite(File target, String content)
            throws Exception {
        bumpDraftGen(target.getAbsolutePath());
        synchronized (DRAFT_WRITE_LOCK) {
            if (content == null) target.delete();
            else Io.write(target, content);
        }
    }

    /** Queue an autosave write to the user's real file (perf
     *  audit P0-3 step 3): the debounced draft pass used to
     *  write the whole file synchronously on the UI thread
     *  1100ms after every typing pause. Same per-path
     *  generation guard as drafts, keyed by the real path:
     *  a manual save or the onPause flush (syncRealWrite)
     *  bumps the generation, so a queued autosave of older
     *  content can never land after newer content; a newer
     *  autosave likewise supersedes an older queued one.
     *  Exactly one callback runs on the UI thread, and only
     *  when this write was not superseded: onWrittenUi when
     *  it landed, onFailedUi on IO error. */
    private void enqueueAutosaveWrite(File target, String content,
                                      Runnable onWrittenUi,
                                      Runnable onFailedUi) {
        final String path = target.getAbsolutePath();
        final long gen = bumpDraftGen(path);
        DRAFT_IO.execute(() -> {
            boolean current;
            boolean wrote = false;
            synchronized (DRAFT_WRITE_LOCK) {
                Long cur = draftWriteGen.get(path);
                current = cur != null && cur == gen;
                if (current) {
                    try {
                        Io.write(target, content);
                        wrote = true;
                    } catch (Exception ignored) {
                    }
                }
            }
            if (!current) return;
            Runnable cb = wrote ? onWrittenUi : onFailedUi;
            if (cb != null) ui.post(cb);
        });
    }

    /** Synchronous real-file write (manual save, onPause
     *  flush): bumps the path generation first so any queued
     *  autosave for the same file is skipped, then writes
     *  under the same lock an in-flight autosave holds. */
    private static void syncRealWrite(File target, String content,
                                      java.nio.charset.Charset charset)
            throws Exception {
        bumpDraftGen(target.getAbsolutePath());
        synchronized (DRAFT_WRITE_LOCK) {
            Io.write(target, content, charset);
        }
    }

    // Pending draft task identity (292 hot-path): scheduleDraft
    // runs per keystroke and allocated a fresh lambda + holder
    // array + HashMap remove/put each character, even though
    // everything the task captures (tab, path, saved content)
    // is unchanged while typing in one tab. Reuse the pending
    // task and only re-delay it; any captured-value change
    // falls through to a fresh task below.
    private Runnable pendingDraftTask;
    private String pendingDraftPath;
    private Tab pendingDraftTab;
    private String pendingDraftEditedPath;
    private boolean pendingDraftHasFile;
    private String pendingDraftSaved;

    private void scheduleDraft() {
        // Bind to the tab being edited now; switching tabs before
        // the delay must not write this content into another draft.
        // Snapshot is taken when the debounce fires, not per
        // keystroke (a 100KB file used to be copied + compared
        // on every character).
        final File target = draftFile();
        final String targetPath = target.getAbsolutePath();
        // vc375: pre-vc375 legacy draft must die with the new
        // one, else it resurrects after a save.
        final File legacyTarget375 = legacyDraftFile();
        final Tab editedTab = activeTab >= 0 && activeTab < tabs.size()
                ? tabs.get(activeTab) : null;
        final String editedPath = filePath;
        final boolean editedHasFile = filePath != null || fileUri != null;
        final String editedSaved = savedContent;
        if (pendingDraftTask != null
                && draftTasks.get(targetPath) == pendingDraftTask
                && targetPath.equals(pendingDraftPath)
                && editedTab == pendingDraftTab
                && editedHasFile == pendingDraftHasFile
                && java.util.Objects.equals(editedPath,
                        pendingDraftEditedPath)
                && java.util.Objects.equals(editedSaved,
                        pendingDraftSaved)) {
            ui.removeCallbacks(pendingDraftTask);
            ui.postDelayed(pendingDraftTask, editor != null
                    && editor.getText().length() > 512_000
                    ? 2500 : 1400);
            return;
        }
        Runnable previous = draftTasks.remove(targetPath);
        if (previous != null) ui.removeCallbacks(previous);
        final Runnable[] draftSelf = new Runnable[1];
        Runnable task = () -> {
            if (editorComposing()) {
                // Never persist uncommitted pinyin to draft/file.
                ui.postDelayed(draftSelf[0], 300);
                return;
            }
            draftTasks.remove(targetPath);
            if (pendingDraftTask == draftSelf[0]) {
                pendingDraftTask = null;
            }
            final String snapshot;
            if (editedTab != null && activeTab >= 0
                    && activeTab < tabs.size()
                    && tabs.get(activeTab) == editedTab) {
                snapshot = sharedSnapshot();
            } else if (editedTab != null && tabs.contains(editedTab)) {
                snapshot = editedTab.content;
            } else {
                return;
            }
            final boolean clean = snapshot.equals(editedSaved)
                    && (editedHasFile || snapshot.trim().isEmpty());
            if (editedTab != null && activeTab >= 0
                    && activeTab < tabs.size()
                    && tabs.get(activeTab) == editedTab) {
                dirtyCache = !clean;
                updateTitle();
                lastTabSignature = "";
                renderTabs();
            }
            try {
                if (clean) {
                    enqueueDraftWrite(target, null, null);
                    enqueueDraftWrite(legacyTarget375, null, null);
                } else if (prefs.autoSave() && editedPath != null) {
                    // Autosave writes the real file on the
                    // background queue (enqueueAutosaveWrite):
                    // the per-path generation makes a queued
                    // write yield to any manual save / flush /
                    // newer autosave, so it cannot land stale
                    // content over newer. Dirty state only
                    // clears when the write actually lands;
                    // until then the tab honestly stays dirty.
                    enqueueAutosaveWrite(new File(editedPath),
                            snapshot, () -> {
                        // Landed: disk now holds snapshot.
                        // Adopt it as savedContent unless a
                        // newer clean state was saved after
                        // this write landed but before this
                        // callback ran (manual save: saved
                        // content equals current content and
                        // differs from snapshot) — rewinding
                        // that would resurrect a dirty flag
                        // for content already on disk. A
                        // previous autosave landing meanwhile
                        // leaves the tab dirty against its
                        // saved content, so it still adopts.
                        boolean active = editedTab != null
                                && activeTab >= 0
                                && activeTab < tabs.size()
                                && tabs.get(activeTab) == editedTab;
                        if (editedTab != null
                                && !snapshot.equals(
                                        editedTab.savedContent)) {
                            boolean cleanNewer = active
                                    ? savedContent.length()
                                            == editor.getText()
                                                    .length()
                                            && sharedSnapshot()
                                                    .equals(
                                                            savedContent)
                                            && !snapshot.equals(
                                                    savedContent)
                                    : editedTab.content.equals(
                                            editedTab.savedContent);
                            if (cleanNewer) return;
                        }
                        enqueueDraftWrite(target, null, null);
                        enqueueDraftWrite(legacyTarget375, null, null);
                        if (editedTab != null) {
                            editedTab.savedContent = snapshot;
                        }
                        if (active
                                && editedPath.equals(filePath)) {
                            savedContent = snapshot;
                            // Typed more since the snapshot:
                            // still dirty, next draft pass
                            // autosaves the newer text.
                            dirtyCache = editor.getText().length()
                                    != snapshot.length()
                                    || !sharedSnapshot()
                                            .equals(snapshot);
                            updateTitle();
                        }
                        lastTabSignature = "";
                        renderTabs();
                    }, () -> {
                        // Real-file write failed: keep the
                        // content as a draft instead of
                        // silently dropping the only copy
                        // (the old synchronous path at least
                        // left tabs.json; a draft is stronger).
                        // Skip when the tab is clean now (a
                        // manual save landed meanwhile): a
                        // resurrected stale draft would win
                        // over disk on restore.
                        boolean activeNow = editedTab != null
                                && activeTab >= 0
                                && activeTab < tabs.size()
                                && tabs.get(activeTab) == editedTab;
                        boolean cleanNow = editedTab != null
                                && (activeNow
                                        ? savedContent.length()
                                                == editor.getText()
                                                        .length()
                                                && sharedSnapshot()
                                                        .equals(
                                                                savedContent)
                                        : editedTab.content.equals(
                                                editedTab
                                                        .savedContent));
                        if (editedTab != null && !cleanNow
                                && tabs.contains(editedTab)) {
                            enqueueDraftWrite(target, snapshot,
                                    () -> enqueueDraftWrite(
                                            legacyTarget375,
                                            null, null));
                        }
                    });
                } else {
                    enqueueDraftWrite(target, snapshot, () -> {
                        enqueueDraftWrite(legacyTarget375, null, null);
                        // The write landed after the user may have
                        // saved (draft deleted) or closed the tab:
                        // a resurrected stale draft would win over
                        // disk on restore, so drop it again when
                        // the tab is gone or clean now. Still dirty
                        // means a newer draft pass is pending or
                        // queued and will overwrite this one.
                        if (editedTab == null
                                || !tabs.contains(editedTab)) {
                            enqueueDraftWrite(target, null, null);
                            enqueueDraftWrite(legacyTarget375, null,
                                    null);
                            return;
                        }
                        boolean active = activeTab >= 0
                                && activeTab < tabs.size()
                                && tabs.get(activeTab) == editedTab;
                        String saved = active ? savedContent
                                : editedTab.savedContent;
                        int currentLen = active
                                ? editor.getText().length()
                                : editedTab.content.length();
                        if (currentLen != saved.length()) return;
                        String current = active
                                ? sharedSnapshot()
                                : editedTab.content;
                        boolean hasFile = editedTab.filePath != null
                                || editedTab.fileUri != null;
                        if (current.equals(saved)
                                && (hasFile
                                        || current.trim().isEmpty())) {
                            enqueueDraftWrite(target, null, null);
                            enqueueDraftWrite(legacyTarget375, null,
                                    null);
                        }
                    });
                }
            } catch (Exception ignored) {}
            persistTabs();
        };
        draftSelf[0] = task;
        pendingDraftTask = task;
        pendingDraftPath = targetPath;
        pendingDraftTab = editedTab;
        pendingDraftEditedPath = editedPath;
        pendingDraftHasFile = editedHasFile;
        pendingDraftSaved = editedSaved;
        draftTasks.put(targetPath, task);
        // 1400 (279, perf audit P1-7): analysis lands at
        // 950ms; keep draft snapshot+persist clear of it so
        // a typing pause does not stack both. onPause flush
        // still covers kills.
        ui.postDelayed(task, editor != null
                && editor.getText().length() > 512_000 ? 2500 : 1400);
    }

    // draftFile() cache (288 hot-path): scheduleDraft runs
    // per keystroke and draftFileFor rebuilt the key string,
    // hashed it, allocated Files and stat'ed draftsDir
    // (exists()) every character. Keyed by tab identity +
    // every field the draft name derives from, so a rename
    // / save-as / uri change misses and recomputes.
    private Tab draftCacheTab;
    private String draftCachePath;
    private Uri draftCacheUri;
    private String draftCacheAiId;
    private String draftCacheName;
    private File draftCacheFile;

    private File draftFile() {
        if (activeTab >= 0 && activeTab < tabs.size()) {
            Tab t = tabs.get(activeTab);
            if (draftCacheFile != null && draftCacheTab == t
                    && java.util.Objects.equals(draftCachePath, t.filePath)
                    && java.util.Objects.equals(draftCacheUri, t.fileUri)
                    && java.util.Objects.equals(draftCacheAiId, t.aiId)
                    && java.util.Objects.equals(draftCacheName,
                            t.displayName)) {
                return draftCacheFile;
            }
            File f = draftFileFor(t);
            draftCacheTab = t;
            draftCachePath = t.filePath;
            draftCacheUri = t.fileUri;
            draftCacheAiId = t.aiId;
            draftCacheName = t.displayName;
            draftCacheFile = f;
            return f;
        }
        String key = filePath != null ? filePath : (fileUri != null ? fileUri.toString() : "untitled");
        return new File(prefs.draftsDir(), draftName375(key));
    }

    /** Drop shown chips and invalidate every pending completion
     *  (debounced local task and in-flight jedi result alike), so a
     *  suggestion computed for older text/cursor can never resurface
     *  after format, undo, tab switch, snippet insert and friends. */
    private void hideCompletion() {
        completionGen++;
        jediGen++;
        lastJediKey = "";
        ui.removeCallbacks(completionTask);
        if (jediTask != null) ui.removeCallbacks(jediTask);
        if (completionFallback != null) ui.removeCallbacks(completionFallback);
        // Diff-only (288): hideCompletion runs on every
        // programmatic edit; setVisibility/removeAllViews on
        // an already-hidden empty bar still invalidated.
        if (completionScroll != null
                && completionScroll.getVisibility() != View.GONE) {
            completionScroll.setVisibility(View.GONE);
        }
        if (completionBar != null
                && completionBar.getChildCount() > 0) {
            completionBar.removeAllViews();
        }
        updateFabMargin();
    }

    /** Current completion prefix at the cursor, or null when no
     *  completion applies (empty word not after a dot, or a number).
     *  Checked synchronously on every edit so fast deletion clears
     *  the bar in the same frame instead of after the debounce. */
    private String currentCompletionPrefix() {
        if (editor == null || editor.getText() == null) return null;
        CharSequence full = editor.getText();
        int cursor = Math.max(0, Math.min(editor.getSelectionStart(),
                full.length()));
        int start = cursor;
        while (start > 0) {
            char c = full.charAt(start - 1);
            if (Character.isLetterOrDigit(c) || c == '_') start--;
            else break;
        }
        String prefix = full.subSequence(start, cursor).toString();
        boolean afterDot = start > 0 && full.charAt(start - 1) == '.';
        if ((!afterDot && prefix.isEmpty())
                || (prefix.length() > 0
                        && Character.isDigit(prefix.charAt(0)))) {
            return null;
        }
        return prefix;
    }

    /** Boolean form of currentCompletionPrefix() for the
     *  per-keystroke null check (293 hot-path): the String
     *  form copied the prefix out of the buffer on every
     *  character although scheduleCompletion discards it.
     *  Same word scan and same reject rules. */
    private boolean hasCompletionPrefix() {
        if (editor == null || editor.getText() == null) return false;
        CharSequence full = editor.getText();
        int cursor = Math.max(0, Math.min(editor.getSelectionStart(),
                full.length()));
        int start = cursor;
        while (start > 0) {
            char c = full.charAt(start - 1);
            if (Character.isLetterOrDigit(c) || c == '_') start--;
            else break;
        }
        boolean afterDot = start > 0 && full.charAt(start - 1) == '.';
        if (!afterDot && start == cursor) return false;
        return start == cursor
                || !Character.isDigit(full.charAt(start));
    }

    /** True while the editor still holds exactly the word a pending
     *  completion was computed for (same cursor, same prefix). */
    private boolean completionStillCurrent(String prefix, int wordEnd) {
        return editor != null && editor.getText() != null
                && editor.getSelectionStart() == wordEnd
                && prefix.equals(currentCompletionPrefix());
    }

    private void scheduleCompletion() {
        scheduleCompletion(editorComposing());
    }

    private void scheduleCompletion(boolean composing) {
        // Composing state comes from the watcher, which just
        // scanned for it; editorComposing() here was a third
        // span-table scan on the same keystroke (293).
        if (composing) { hideCompletion(); return; }
        if (!prefs.completion()) {
            hideCompletion();
            return;
        }
        // Realtime follow: word deleted (or cursor left it) clears
        // shown chips and invalidates in-flight jedi/fallback now,
        // not 150ms later — fast backspacing used to leave the old
        // "print" chips up, and the 1.2s fallback resurrected them.
        if (!hasCompletionPrefix()) {
            hideCompletion();
            return;
        }
        ui.removeCallbacks(completionTask);
        completionGenAtSchedule = completionGen;
        ui.postDelayed(completionTask, 150);
    }

    /**
     * Completion bar, rendered exactly once per typing pause: local
     * candidates and jedi results are merged first, then shown as one
     * flat text row (no capsules, no black-then-white flash, no late
     * second render adding more items). If jedi does not answer
     * within the wait window, the local set renders once and the late
     * jedi result is dropped. After a dot the prefix is empty and
     * jedi is the only source (member completion).
     */
    private void showCompletion(int gen) {
        if (gen != completionGen) return;
        if (editorComposing()) {
            // Pinyin letters are not a code prefix; hide stale chips,
            // commit's afterEdit reschedules completion.
            hideCompletion();
            return;
        }
        CharSequence full = editor.getText();
        int cursor = Math.max(0, Math.min(editor.getSelectionStart(), full.length()));
        int start = cursor;
        while (start > 0) {
            char c = full.charAt(start - 1);
            if (Character.isLetterOrDigit(c) || c == '_') start--;
            else break;
        }
        String prefix = full.subSequence(start, cursor).toString();
        boolean afterDot = start > 0 && full.charAt(start - 1) == '.';
        if ((!afterDot && prefix.isEmpty())
                || (prefix.length() > 0 && Character.isDigit(prefix.charAt(0)))) {
            completionScroll.setVisibility(View.GONE);
            updateFabMargin();
            return;
        }
        int winFrom = Math.max(0, cursor - 12000);
        int winTo = Math.min(full.length(), cursor + 12000);
        List<String> local;
        // No completion inside string literals / comments
        // (f-string fields are code and still complete), and
        // no local candidates after a dot: member completion
        // is jedi's job, local keywords only pollute it
        // (os.pa used to offer pass).
        if (afterDot || (full.length() <= 120000
                && Analyzer.isLiteralAt(sharedSnapshot(), cursor))) {
            local = new ArrayList<>();
            if (!afterDot) {
                completionScroll.setVisibility(View.GONE);
                updateFabMargin();
                return;
            }
        } else if (prefix.isEmpty()) {
            local = new ArrayList<>();
        } else if (snapshotCache != null && snapshotGen == editGen
                && snapshotCache.length() == full.length()) {
            // 290 hot-path: a snapshot for this edit already
            // exists (analysis/highlight/jedi share it), so
            // scan its window region in place instead of
            // copying 40k chars per typing pause. Without a
            // valid snapshot keep the bounded window copy --
            // materialising the whole buffer here would cost
            // more than the window on large files.
            local = Highlight.complete(prefix, snapshotCache,
                    winFrom, winTo);
        } else {
            local = Highlight.complete(prefix,
                    full.subSequence(winFrom, winTo).toString());
        }
        final int wordStart = start;
        final int wordEnd = cursor;
        final boolean[] rendered = {false};
        boolean jediStarted = scheduleJediCompletion(gen, prefix,
                wordStart, wordEnd, local, rendered);
        if (!jediStarted) {
            rendered[0] = true;
            renderCompletionChips(local, Collections.emptyList(),
                    wordStart, wordEnd);
            return;
        }
        if (completionFallback != null) ui.removeCallbacks(completionFallback);
        final String fbPrefix = prefix;
        completionFallback = () -> {
            if (gen != completionGen || rendered[0]
                    || editorComposing()
                    || !completionStillCurrent(fbPrefix, wordEnd)) return;
            rendered[0] = true;
            renderCompletionChips(local, Collections.emptyList(),
                    wordStart, wordEnd);
        };
        ui.postDelayed(completionFallback, 1200);
    }

    /** @return true if a jedi run was started (caller waits for the
     *  merged one-shot render, with its own timeout fallback). */
    private boolean scheduleJediCompletion(int completionGenAtStart,
                                        String prefix, int wordStart,
                                        int wordEnd, List<String> local,
                                        boolean[] rendered) {
        if (!ideResumed || editor == null) return false;
        if (editor.getText().length() > EDITOR_JEDI_MAX_CHARS) {
            return false;
        }
        final String code = sharedSnapshot();
        final int cursor = wordEnd;
        // Window hash, not whole-file: code.hashCode() scanned
        // the entire buffer on every keystroke.
        int winFrom = Math.max(0, cursor - 200);
        int winTo = Math.min(code.length(), cursor + 200);
        final String key = code.length() + ":"
                + code.substring(winFrom, winTo).hashCode()
                + ":" + cursor + ":" + prefix;
        if (key.equals(lastJediKey)) return false;
        final int gen = ++jediGen;
        if (jediTask != null) ui.removeCallbacks(jediTask);
        jediTask = () -> {
            if (gen != jediGen || completionGenAtStart != completionGen
                    || rendered[0] || !ideResumed || isFinishing()
                    || !completionStillCurrent(prefix, wordEnd)) return;
            lastJediKey = key;
            int[] lc = lineColOf(cursor);
            IdeTools.completions(this, code, lc[0], lc[1],
                    filePath != null ? filePath : "", json -> {
                        if (gen != jediGen
                                || completionGenAtStart != completionGen
                                || rendered[0]
                                || isFinishing() || isDestroyed()) return;
                        // Cursor/word moved on: stale result must not
                        // render against the wrong range.
                        if (editor.getSelectionStart() != wordEnd) return;
                        String now = editor.getText()
                                .subSequence(wordStart, wordEnd).toString();
                        if (!now.equals(prefix)) return;
                        List<String> jedi = new ArrayList<>();
                        try {
                            JSONObject o = new JSONObject(json);
                            JSONArray arr = o.optBoolean("ok")
                                    ? o.optJSONArray("completions") : null;
                            if (arr != null) {
                                for (int i = 0; i < arr.length()
                                        && jedi.size() < 14; i++) {
                                    JSONObject c = arr.optJSONObject(i);
                                    if (c == null) continue;
                                    String name = c.optString("name", "");
                                    if (!name.isEmpty() && !name.equals(prefix)
                                            && !jedi.contains(name)) {
                                        jedi.add(name);
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                            // Local set still renders, once.
                        }
                        rendered[0] = true;
                        if (completionFallback != null) {
                            ui.removeCallbacks(completionFallback);
                        }
                        renderCompletionChips(local, jedi,
                                wordStart, wordEnd);
                    });
        };
        ui.postDelayed(jediTask, 60);
        return true;
    }

    /** Flat text row: same colour for every candidate, vertical
     *  hairline separators, 32dp tall, no capsule backgrounds. */
    private void renderCompletionChips(List<String> local,
                                       List<String> jedi,
                                       int wordStart, int wordEnd) {
        List<String> merged = new ArrayList<>();
        for (String name : jedi) {
            if (!merged.contains(name)) merged.add(name);
        }
        for (String name : local) {
            if (!merged.contains(name) && merged.size() < 18) merged.add(name);
        }
        if (merged.isEmpty()) {
            completionScroll.setVisibility(View.GONE);
            updateFabMargin();
            return;
        }
        Ui.EditorTheme theme = Ui.EditorTheme.of(prefs.editorDark());
        completionBar.removeAllViews();
        // Width tier once (301 hot-path4): columnCount/
        // twoColumn re-read the configuration for every chip
        // (up to 18) on every typing pause.
        int chipMaxWidthH4 = Ui.dp(this,
                Ui.columnCount(this) >= 3 ? 300
                        : Ui.twoColumn(this) ? 240 : 180);
        for (int i = 0; i < merged.size(); i++) {
            String cand = merged.get(i);
            if (i > 0) completionBar.addView(barDivider());
            TextView chip = Ui.text(this, cand, 13, theme.barFg, false);
            chip.setSingleLine(true);
            chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
            // 298b: long identifiers ellipsized at 180dp in
            // landscape/tablet where the completion strip
            // spans 800dp+; widen by tier (hoisted above).
            chip.setMaxWidth(chipMaxWidthH4);
            chip.setTypeface(Typeface.MONOSPACE);
            chip.setPadding(Ui.dp(this, 10), Ui.dp(this, 2),
                    Ui.dp(this, 10), Ui.dp(this, 2));
            chip.setMinHeight(Ui.dp(this, 44));
            chip.setGravity(Gravity.CENTER);
            chip.setContentDescription(cand);
            chip.setBackground(null);
            Ui.addRipple(chip, 0);
            chip.setClickable(true);
            Ui.pressable(chip);
            chip.setOnClickListener(v -> {
                finishComposing();
                if (wordEnd > editor.getText().length()) return;
                // Stale chips: cursor moved past the word the
                // chips were computed for (typing continued
                // inside the debounce window) -- replacing the
                // old range would leave the extra suffix behind
                // (prin + t, tap print -> printt).
                if (editor.getSelectionStart() != wordEnd) {
                    hideCompletion();
                    return;
                }
                String curWord = editor.getText()
                        .subSequence(wordStart, wordEnd).toString();
                // Case-insensitive tier (Pri -> print) must be
                // insertable too.
                if (!curWord.isEmpty()
                        && !cand.regionMatches(true, 0, curWord, 0,
                                curWord.length())) {
                    hideCompletion();
                    return;
                }
                // vc374: cursor mid-word (pri|nt, tap print)
                // used to replace only the prefix, leaving the
                // suffix behind as printnt. Replace the whole
                // word when the suffix continues this candidate
                // (or is a tail of it); an unrelated suffix
                // (pri|xyz) is the user's text and stays.
                int replaceEnd374 = wordEnd;
                CharSequence buf374 = editor.getText();
                int suffixEnd374 = wordEnd;
                while (suffixEnd374 < buf374.length()) {
                    char c374 = buf374.charAt(suffixEnd374);
                    if (Character.isLetterOrDigit(c374)
                            || c374 == '_') suffixEnd374++;
                    else break;
                }
                if (suffixEnd374 > wordEnd) {
                    String suffix374 = buf374.subSequence(
                            wordEnd, suffixEnd374).toString();
                    String whole374 = buf374.subSequence(
                            wordStart, suffixEnd374).toString();
                    if (cand.regionMatches(true, 0, whole374, 0,
                                    whole374.length())
                            || cand.toLowerCase(java.util.Locale.ROOT)
                                    .endsWith(suffix374.toLowerCase(
                                            java.util.Locale.ROOT))) {
                        replaceEnd374 = suffixEnd374;
                    }
                }
                if (!cand.equals(editor.getText()
                        .subSequence(wordStart, replaceEnd374)
                        .toString())) {
                    pushUndoSnapshot();
                }
                applyingEdit = true;
                try {
                    editor.getText().replace(wordStart,
                            replaceEnd374, cand);
                    editor.setSelection(wordStart + cand.length());
                } finally {
                    applyingEdit = false;
                }
                editor.requestFocus();
                afterEdit();
            });
            completionBar.addView(chip);
        }
        completionScroll.setVisibility(View.VISIBLE);
        completionScroll.scrollTo(0, 0);
        updateFabMargin();
    }

    /** 1-based line, 0-based col for an editor offset (jedi convention).
     *  Jedi/Python columns count code points, Java offsets count
     *  UTF-16 units: an emoji before the cursor must count once,
     *  not twice, or jedi looks at the token after the cursor. */
    private int[] lineColOf(int offset) {
        CharSequence text = editor.getText();
        int at = Math.max(0, Math.min(offset, text.length()));
        int line = 1;
        int lineStart = 0;
        for (int i = 0; i < at; i++) {
            if (text.charAt(i) == '\n') {
                line++;
                lineStart = i + 1;
            }
        }
        return new int[]{line,
                Character.codePointCount(text, lineStart, at)};
    }

    /** Jump to a jedi target: line 1-based, col 0-based code points.
     *  Converts to a UTF-16 offset inside the target line so the
     *  selection lands on the name even after emoji on that line. */
    private void gotoLineCpCol(int lineNumber, int cpCol, String name) {
        // In-place scan (303 hot-path6): copying the whole
        // buffer to find one line offset.
        CharSequence text = editor.getText();
        int line = 1;
        int offset = 0;
        while (line < lineNumber && offset < text.length()) {
            if (text.charAt(offset) == '\n') line++;
            offset++;
        }
        int lineEnd = offset;
        while (lineEnd < text.length()
                && text.charAt(lineEnd) != '\n') lineEnd++;
        if (lineEnd >= text.length()) lineEnd = -1;
        if (lineEnd < 0) lineEnd = text.length();
        int maxCp = Character.codePointCount(text, offset, lineEnd);
        int cp = Math.max(0, Math.min(cpCol, maxCp));
        int from = Character.offsetByCodePoints(text, offset, cp);
        int nameLen = name != null && !name.isEmpty() ? name.length() : 1;
        int to = Math.min(lineEnd, from + nameLen);
        editor.requestFocus();
        editor.setSelection(from, Math.max(from, to));
        stabilizeEditorLayout(from);
        flashRange(from, Math.max(from, to));
    }

    private void updateUndoButtons() {
        boolean canUndo = history.canUndo();
        boolean canRedo = history.canRedo();
        if (undoBtn != null) {
            undoBtn.setEnabled(canUndo);
            undoBtn.setAlpha(canUndo ? 1f : 0.35f);
        }
        if (redoBtn != null) {
            redoBtn.setEnabled(canRedo);
            redoBtn.setAlpha(canRedo ? 1f : 0.35f);
        }
        if (selUndoBtn != null) {
            selUndoBtn.setEnabled(canUndo);
            selUndoBtn.setAlpha(canUndo ? 1f : 0.35f);
        }
        if (selRedoBtn != null) {
            selRedoBtn.setEnabled(canRedo);
            selRedoBtn.setAlpha(canRedo ? 1f : 0.35f);
        }
    }

    private void doUndo() {
        String[] snap = history.undo(sharedSnapshot(),
                editor.getSelectionStart(), editor.getSelectionEnd());
        if (snap == null) { Ui.notice(this, "没有可撤销的修改"); return; }
        restoreSnapshot(snap);
    }

    private void doRedo() {
        String[] snap = history.redo(sharedSnapshot(),
                editor.getSelectionStart(), editor.getSelectionEnd());
        if (snap == null) { Ui.notice(this, "没有可重做的修改"); return; }
        restoreSnapshot(snap);
    }

    private void restoreSnapshot(String[] snap) {
        finishComposing();
        applyingEdit = true;
        loadingFile = true;
        try {
            editor.setText(snap[0]);
            int len = editor.getText().length();
            int selStart = 0;
            int selEnd = 0;
            try { selStart = Integer.parseInt(snap[1]); } catch (Exception ignored) {}
            try { selEnd = Integer.parseInt(snap[2]); } catch (Exception ignored) {}
            selStart = Math.max(0, Math.min(selStart, len));
            selEnd = Math.max(selStart, Math.min(selEnd, len));
            editor.setSelection(selStart, selEnd);
        } finally {
            applyingEdit = false;
            loadingFile = false;
        }
        afterEdit();
    }

    // ---------- Tabs ----------

    private void captureActiveTab() {
        if (activeTab < 0 || activeTab >= tabs.size() || editor == null) return;
        Tab t = tabs.get(activeTab);
        if (t.lazy) return;
        t.filePath = filePath;
        t.fileUri = fileUri;
        t.treeUri = treeUri;
        t.projectName = projectName;
        t.displayName = displayName;
        t.content = sharedSnapshot();
        t.savedContent = savedContent;
        t.selStart = editor.getSelectionStart();
        t.selEnd = editor.getSelectionEnd();
        t.scrollY = editor != null ? editor.getScrollY() : 0;
        t.history = history;
    }

    private boolean materializeTab(Tab t) {
        if (t == null || !t.lazy) return true;
        try {
            if (t.filePath != null) {
                String disk = readEditorText(new File(t.filePath));
                t.savedContent = disk;
                t.content = disk;
                File draft = existingDraftFileFor(t);
                if (draft.isFile()) {
                    try {
                        t.content = convergeContent(disk, null,
                                readDraftText(draft));
                    } catch (Exception ignored) {}
                }
            } else if (t.fileUri != null) {
                try (InputStream in = getContentResolver()
                        .openInputStream(t.fileUri)) {
                    if (in == null) throw new IllegalStateException("无法读取");
                    String fresh = readEditorText(in);
                    String snap = t.content;
                    t.savedContent = fresh;
                    t.content = convergeContent(fresh,
                            snap.equals(fresh) ? null : snap, null);
                    File draft = existingDraftFileFor(t);
                    if (draft.isFile()) {
                        try {
                            t.content = convergeContent(fresh,
                                    t.content.equals(fresh) ? null : t.content,
                                    readDraftText(draft));
                        } catch (Exception ignored) {}
                    }
                }
            }
            t.lazy = false;
            t.loadFailed = false;
            return true;
        } catch (Exception e) {
            t.loadFailed = true;
            Ui.notice(this, "打开失败：" + e.getMessage());
            return false;
        }
    }

    private boolean activateTab(int index) {
        if (index < 0 || index >= tabs.size()) return false;
        finishComposing();
        hideCompletion();
        Tab t = tabs.get(index);
        if (index != activeTab && !materializeTab(t)) return false;
        captureActiveTab();
        activeTab = index;
        filePath = t.filePath;
        fileUri = t.fileUri;
        treeUri = t.treeUri;
        projectName = t.projectName;
        displayName = t.displayName;
        savedContent = t.savedContent;
        dirtyCache = t.dirty();
        history = t.history;
        loadBreakpoints();
        setEditorContent(t.content);
        int len = editor.getText().length();
        int a = Math.max(0, Math.min(t.selStart, len));
        int b = Math.max(a, Math.min(t.selEnd, len));
        editor.setSelection(a, b);
        final int scrollY = t.scrollY;
        editor.post(() -> {
            editor.scrollTo(editor.getScrollX(),
                    Math.max(0, Math.min(scrollY, maxEditorScrollY())));
            guardLayout();
        });
        if (filePath != null) {
            // One SP edit, skipped when unchanged (299).
            prefs.noteFileOpened(filePath);
        }
        updateTitle();
        updateUndoButtons();
        lastTabSignature = "";
        renderTabs();
        persistTabs();
        followFmToCurrentTab();
        return true;
    }

    /** Switching editor tabs moves the file manager with it: same
     *  folder, current file highlighted and scrolled into view.
     *  Multi-select state/selection is preserved, not cleared. */
    private void followFmToCurrentTab() {
        if (filePath != null) {
            File parent = new File(filePath).getParentFile();
            if (parent != null && parent.isDirectory()) {
                fmExternal = false;
                treeRootOverride = parent;
                fmInitialized = true;
            }
            fmHighlight = filePath;
        } else if (fileUri != null) {
            fmHighlight = fileUri.toString();
            if (treeUri != null && !treeUri.isEmpty()
                    && !treeUri.equals(fmExtTreeUri)) {
                fmExternal = true;
                fmExtTreeUri = treeUri;
                fmExtTrailIds.clear();
                fmExtTrailNames.clear();
                fmExtTrailIds.add(android.provider.DocumentsContract
                        .getTreeDocumentId(Uri.parse(treeUri)));
                fmExtTrailNames.add(projectName == null ? "" : projectName);
                fmInitialized = true;
            }
        } else {
            return;
        }
        fmScrollToHighlight = true;
        if (filePanel != null
                && filePanel.getVisibility() == View.VISIBLE) {
            refreshFileTree();
        }
        if (fmInitialized) syncFmState();
    }

    private static String canonicalPath(String path) {
        if (path == null) return null;
        try {
            return new File(path).getCanonicalPath();
        } catch (Exception e) {
            return new File(path).getAbsolutePath();
        }
    }

    private int findTabByPath(String path) {
        String target = canonicalPath(path);
        for (int i = 0; i < tabs.size(); i++) {
            String tabPath = tabs.get(i).filePath;
            // Equality first (298 hot-path): tab paths are
            // stored canonical, so the common hit needs no
            // getCanonicalPath() filesystem walk per tab.
            if (target != null && (target.equals(tabPath)
                    || target.equals(canonicalPath(tabPath)))) return i;
        }
        return -1;
    }

    /** Same-named tabs get a parent-folder hint so they can be told apart. */
    private String tabLabel(Tab t) {
        int same = 0;
        for (Tab other : tabs) if (other.displayName.equals(t.displayName)) same++;
        return tabLabel(t, same);
    }

    /** Label with a precomputed same-name count: renderTabs
     *  runs on every keystroke (afterEdit) and used to rescan
     *  all tabs per tab, three times per tab (signature,
     *  label, content description) — O(tabs^2) string compares
     *  per key. It now counts names once and reuses labels. */
    private String tabLabel(Tab t, int same) {
        if (same <= 1) return t.displayName;
        String hint = t.projectName;
        if ((hint == null || hint.isEmpty()) && t.filePath != null) {
            File parent = new File(t.filePath).getParentFile();
            if (parent != null) hint = parent.getName();
        }
        if (hint == null || hint.isEmpty()) hint = t.fileUri != null ? "外部文件" : "未命名";
        return t.displayName + " · " + hint;
    }

    private int findTabByUri(Uri uri) {
        for (int i = 0; i < tabs.size(); i++) {
            if (uri != null && uri.equals(tabs.get(i).fileUri)) return i;
        }
        return -1;
    }

    private void addTab(Tab t) {
        captureActiveTab();
        tabs.add(t);
        activateTab(tabs.size() - 1);
    }

    private void renderTabs() {
        if (tabBar == null) return;
        // Same-name counts + labels computed once per call
        // (see tabLabel(Tab, int)); the build loop below
        // reuses these instead of recomputing per view.
        Map<String, Integer> nameCounts = new HashMap<>();
        for (Tab t : tabs) {
            Integer n = nameCounts.get(t.displayName);
            nameCounts.put(t.displayName, n == null ? 1 : n + 1);
        }
        List<String> labels = new ArrayList<>(tabs.size());
        for (Tab t : tabs) {
            Integer n = nameCounts.get(t.displayName);
            labels.add(tabLabel(t, n == null ? 1 : n));
        }
        StringBuilder sig = new StringBuilder();
        sig.append(activeTab);
        // 298b: label cap below is tiered; without the tier
        // in the signature, rotation hit the unchanged-sig
        // return and kept the old orientation's cap.
        sig.append('#').append(Ui.columnCount(this));
        for (int i = 0; i < tabs.size(); i++) {
            Tab t = tabs.get(i);
            boolean dirty = i == activeTab ? isDirtyFast() : t.dirty();
            sig.append('|').append(labels.get(i)).append(dirty ? "*" : "");
        }
        if (sig.toString().equals(lastTabSignature)) return;
        lastTabSignature = sig.toString();
        tabBar.removeAllViews();
        for (int i = 0; i < tabs.size(); i++) {
            final int index = i;
            Tab t = tabs.get(i);
            boolean active = i == activeTab;
            boolean dirty = active ? isDirtyFast() : t.dirty();
            LinearLayout tab = Ui.col(this);
            tab.setPaddingRelative(Ui.dp(this, 12), 0, Ui.dp(this, 4), 0);
            tab.setMinimumHeight(Ui.dp(this, 44));
            tab.setBackground(Ui.ripple(this));
            tab.setClickable(true);
            LinearLayout row = Ui.row(this);
            TextView label = Ui.text(this,
                    labels.get(i) + (dirty ? " *" : ""),
                    13, active ? Ui.BLUE : Ui.MUTED, active);
            label.setSingleLine(true);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            label.setMaxWidth(Ui.dp(this,
                    Ui.columnCount(this) >= 3 ? 280
                            : Ui.twoColumn(this) ? 240 : 190));
            label.setContentDescription(labels.get(i));
            row.addView(label);
            ImageView close = new ImageView(this);
            close.setImageResource(R.drawable.ic_close);
            close.setColorFilter(active ? Ui.BLUE : Ui.FAINT);
            int cp = Ui.dp(this, 14);
            close.setPadding(cp, cp, cp, cp);
            close.setBackground(Ui.ripple(this));
            close.setClickable(true);
            Ui.pressable(close);
            close.setContentDescription(I18n.t(this, "关闭标签") + " " + t.displayName);
            close.setOnClickListener(v -> closeTab(index));
            row.addView(close, Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
            tab.addView(row);
            View underline = new View(this);
            underline.setBackground(Ui.bg(
                    active ? Ui.BLUE : android.graphics.Color.TRANSPARENT, 10, this));
            LinearLayout.LayoutParams up = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 3));
            up.topMargin = Ui.dp(this, 0);
            tab.addView(underline, up);
            tab.setOnClickListener(v -> activateTab(index));
            tab.setOnLongClickListener(v -> { showTabMenu(index, v); return true; });
            tabBar.addView(tab);
            if (active) {
                tabScroll.post(() -> tabScroll.smoothScrollTo(
                        Math.max(0, tab.getLeft() - Ui.dp(this, 24)), 0));
            }
        }
        ImageView add = Ui.iconBtn(this, R.drawable.ic_plus, "新建标签");
        add.setColorFilter(Ui.MUTED);
        add.setLayoutParams(Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        add.setOnClickListener(v -> newUntitled("", "新建.py"));
        LinearLayout.LayoutParams ap = Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44));
        ap.setMarginStart(Ui.dp(this, 4));
        tabBar.addView(add, ap);
    }

    /** Refresh active tab content for dirty markers without moving state. */
    private void captureActiveTabQuiet() {
        if (activeTab < 0 || activeTab >= tabs.size() || editor == null) return;
        Tab t = tabs.get(activeTab);
        if (t.lazy) return;
        t.content = sharedSnapshot();
        t.savedContent = savedContent;
        t.displayName = displayName;
        t.filePath = filePath;
        t.fileUri = fileUri;
        t.treeUri = treeUri;
        t.projectName = projectName;
    }

    /** Tab long-press: reimport / close / clone / rename / copy / delete. */
    private void showTabMenu(int index, View anchor) {
        if (index < 0 || index >= tabs.size()) return;
        captureActiveTab();
        Tab t = tabs.get(index);
        String path = t.filePath != null ? t.filePath
                : t.fileUri != null ? t.fileUri.toString() : "";
        java.util.List<Ui.MenuItem> items = new ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_refresh, "重新导入（丢弃未保存修改）",
                path.isEmpty() ? "未保存文件无可重新导入" : "从磁盘重新读取，丢弃未保存修改",
                () -> {
                    if (t.dirty()) Ui.showDialog(this, "重新导入？",
                            "未保存修改会被丢弃。", "重新导入", true, () -> reimportTab(index));
                    else reimportTab(index);
                }));
        items.add(new Ui.MenuItem(R.drawable.ic_close, "关闭",
                () -> closeTab(index)));
        items.add(new Ui.MenuItem(R.drawable.ic_close, "关闭其他标签", () -> {
            for (int i = tabs.size() - 1; i >= 0; i--) {
                if (i != index && !tabs.get(i).dirty()) removeTab(i, false);
            }
            Ui.notice(this, "已关闭其他未修改标签");
        }));
        items.add(new Ui.MenuItem(R.drawable.ic_copy, "克隆标签", () -> {
            materializeTab(t);
            Tab clone = new Tab();
            clone.displayName = t.displayName;
            clone.content = t.content;
            clone.savedContent = "";
            addTab(clone);
            Ui.notice(this, "已克隆为未保存副本");
        }));
        items.add(new Ui.MenuItem(R.drawable.ic_edit,
                t.filePath != null ? "重命名文件" : "改标签名（不改源文件）", () -> {
            if (t.filePath != null) {
                promptRenameInternal(new File(t.filePath));
            } else {
                Ui.showInputDialog(this, "改标签名（不改源文件）",
                        "新标签名（只改显示，不改源文件）",
                        t.displayName, "改名", value -> {
                            String name = Io.sanitizeName(
                                    value == null ? "" : value.trim(),
                                    t.displayName);
                            t.displayName = name;
                            if (index == activeTab) displayName = name;
                            lastTabSignature = "";
                            renderTabs();
                            updateTitle();
                            persistTabs();
                        });
            }
        }));
        items.add(new Ui.MenuItem(R.drawable.ic_copy, "复制名称",
                () -> copyToolText(t.displayName)));
        if (!path.isEmpty()) {
            items.add(new Ui.MenuItem(R.drawable.ic_copy, "复制路径",
                    path, () -> copyToolText(path)));
        }
        if (t.filePath != null) {
            items.add(new Ui.MenuItem(R.drawable.ic_trash, "删除文件", true,
                    () -> confirmDeleteInternal(new File(t.filePath))));
        }
        Ui.showMenu(this, anchor, t.displayName, items, false);
    }

    private void reimportTab(int index) {
        if (index < 0 || index >= tabs.size()) return;
        Tab t = tabs.get(index);
        try {
            String fresh;
            if (t.filePath != null) {
                fresh = readEditorText(new File(t.filePath));
            } else if (t.fileUri != null) {
                try (java.io.InputStream in = getContentResolver()
                        .openInputStream(t.fileUri)) {
                    if (in == null) {
                        throw new IllegalStateException("无法读取");
                    }
                    fresh = readEditorText(in);
                }
            } else {
                Ui.notice(this, "未保存文件没有可重新导入的内容");
                return;
            }
            t.lazy = false;
            t.content = fresh;
            t.savedContent = fresh;
            deleteDraftFiles375(t);
            if (index == activeTab) {
                savedContent = fresh;
                applyingEdit = true;
                try {
                    editor.setText(fresh);
                } finally {
                    applyingEdit = false;
                }
                scheduleAnalysis();
            }
            lastTabSignature = "";
            renderTabs();
            persistTabs();
            Ui.notice(this, "已重新导入 " + t.displayName);
        } catch (Exception e) {
            Ui.notice(this, "重新导入失败：" + e.getMessage());
        }
    }

    private void closeTab(int index) {
        if (index < 0 || index >= tabs.size()) return;
        captureActiveTab();
        Tab t = tabs.get(index);
        if (!t.dirty()) {
            removeTab(index, false);
            return;
        }
        Ui.showDialog(this, "关闭 " + t.displayName + "？",
                "这个标签有未保存的修改。",
                null,
                new String[]{"取消", "不保存关闭", "保存"},
                new boolean[]{false, true, false},
                new Ui.DialogButton[]{null,
                        () -> removeTab(index, true),
                        () -> {
                            activateTab(index);
                            if (saveCurrent(false)) removeTab(index, false);
                            else saveWithNameDialog();
                        }});
    }

    private void removeTab(int index, boolean discardDraft) {
        Tab t = tabs.get(index);
        if (discardDraft) {
            deleteDraftFiles375(t);
        }
        boolean wasActive = index == activeTab;
        tabs.remove(index);
        if (tabs.isEmpty()) {
            activeTab = -1;
            lastTabSignature = "";
            newUntitled("", "新建.py");
            return;
        }
        if (wasActive) {
            activeTab = -1;
            activateTab(Math.min(index, tabs.size() - 1));
        } else {
            if (index < activeTab) activeTab--;
            lastTabSignature = "";
            renderTabs();
            persistTabs();
        }
    }

    /** vc375: draft file name from SHA-256 of the key.
     *  The old name was the 32-bit String.hashCode hex:
     *  /x/Aa.py and /x/BB.py hash identically, so one file's
     *  unsaved draft restored into the other. 128 bits of
     *  SHA-256 makes that practically impossible. */
    static String draftName375(String key) {
        try {
            byte[] d = java.security.MessageDigest
                    .getInstance("SHA-256").digest(
                            key.getBytes(
                                    java.nio.charset.StandardCharsets
                                            .UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16; i++) {
                sb.append(String.format(java.util.Locale.ROOT,
                        "%02x", d[i]));
            }
            return sb.toString() + ".draft";
        } catch (Exception e) {
            return Integer.toHexString(key.hashCode()) + ".draft";
        }
    }

    private static String draftKey375(Tab t) {
        // Untitled tabs key by their stable aiId: sharing one
        // "untitled" draft let tabs overwrite each other.
        return t.filePath != null ? t.filePath
                : (t.fileUri != null ? t.fileUri.toString()
                        : "untitled:" + t.aiId + ":" + t.displayName);
    }

    private File draftFileFor(Tab t) {
        return new File(prefs.draftsDir(),
                draftName375(draftKey375(t)));
    }

    /** Pre-vc375 hashCode-named draft, read as fallback so
     *  an unsaved draft from the old version still recovers;
     *  deleted whenever the new draft is written/deleted so
     *  it cannot resurrect stale content. */
    private File legacyDraftFileFor(Tab t) {
        return new File(prefs.draftsDir(), Integer.toHexString(
                draftKey375(t).hashCode()) + ".draft");
    }

    private File existingDraftFileFor(Tab t) {
        File f = draftFileFor(t);
        if (f.isFile()) return f;
        File legacy = legacyDraftFileFor(t);
        return legacy.isFile() ? legacy : f;
    }

    private void deleteDraftFiles375(Tab t) {
        try { draftFileFor(t).delete(); } catch (Exception ignored) {}
        try { legacyDraftFileFor(t).delete(); }
        catch (Exception ignored) {}
    }

    private File legacyDraftFile() {
        if (activeTab >= 0 && activeTab < tabs.size()) {
            return legacyDraftFileFor(tabs.get(activeTab));
        }
        String key = filePath != null ? filePath
                : (fileUri != null ? fileUri.toString() : "untitled");
        return new File(prefs.draftsDir(),
                Integer.toHexString(key.hashCode()) + ".draft");
    }

    private void deleteActiveDraft375() {
        try { draftFile().delete(); } catch (Exception ignored) {}
        try { legacyDraftFile().delete(); }
        catch (Exception ignored) {}
    }

    private File tabsStateFile() {
        return new File(prefs.draftsDir(), "tabs.json");
    }

    /** Immutable per-tab snapshot rows for persistTabs: strings
     *  are shared, never copied, so capturing on the UI thread is
     *  O(tabs) and the JSON serialization can run in background. */
    private List<String[]> captureTabsSnapshot() {
        captureActiveTabQuiet();
        List<String[]> rows = new ArrayList<>(tabs.size());
        for (Tab t : tabs) {
            boolean keepContent = (t.filePath == null || t.dirty())
                    && t.content.length() <= 512_000
                    && t.savedContent.length() <= 512_000;
            // Keep a content snapshot so unsaved edits survive
            // a restart even if the draft write has not fired.
            // Over-cap content stays only in the draft file,
            // so tabs.json cannot grow without bound.
            rows.add(new String[]{
                    t.filePath,
                    t.fileUri != null ? t.fileUri.toString() : null,
                    t.treeUri, t.projectName, t.displayName, t.aiId,
                    Integer.toString(t.selStart),
                    Integer.toString(t.selEnd),
                    keepContent ? t.content : null,
                    keepContent ? t.savedContent : null});
        }
        return rows;
    }

    private static String buildTabsJson(List<String[]> rows, int active)
            throws Exception {
        JSONArray arr = new JSONArray();
        for (String[] r : rows) {
            JSONObject o = new JSONObject();
            if (r[0] != null) o.put("path", r[0]);
            if (r[1] != null) o.put("uri", r[1]);
            if (r[2] != null) o.put("treeUri", r[2]);
            if (r[3] != null) o.put("projectName", r[3]);
            o.put("name", r[4]);
            if (r[5] != null) o.put("aiId", r[5]);
            o.put("sel", Integer.parseInt(r[6]));
            o.put("selEnd", Integer.parseInt(r[7]));
            if (r[8] != null) {
                o.put("content", r[8]);
                o.put("saved", r[9]);
            }
            arr.put(o);
        }
        JSONObject root = new JSONObject();
        root.put("active", active);
        root.put("tabs", arr);
        return root.toString();
    }

    private void persistTabs() {
        // An async snapshot may land different bytes in
        // tabs.json, so it invalidates the sync-skip cache.
        lastTabsSyncRows = null;
        try {
            // Capture on the UI thread, serialize + write in
            // background: tabs.json can hold 512k of content per
            // tab and this ran synchronously on every tab switch
            // and every debounced draft pass. Generation guard
            // (see DRAFT_IO) keeps a queued snapshot from landing
            // after flushDraftsNow's synchronous one.
            final List<String[]> rows = captureTabsSnapshot();
            final int active = activeTab;
            final File target = tabsStateFile();
            final String path = target.getAbsolutePath();
            final long gen = bumpDraftGen(path);
            DRAFT_IO.execute(() -> {
                try {
                    String json = buildTabsJson(rows, active);
                    synchronized (DRAFT_WRITE_LOCK) {
                        Long current = draftWriteGen.get(path);
                        if (current != null && current == gen) {
                            Io.write(target, json);
                        }
                    }
                } catch (Exception ignored) {
                }
            });
        } catch (Exception ignored) {}
    }

    private List<String[]> lastTabsSyncRows;
    private int lastTabsSyncActive = -1;

    /** Synchronous persistTabs for flushDraftsNow (onPause).
     *  A repeat pause with unchanged tabs used to rebuild
     *  the whole tabs.json (up to 512k of content per tab)
     *  and rewrite it on the UI thread; snapshot rows share
     *  immutable string references, so identity on the
     *  content cells plus value equality on the small cells
     *  proves the file already holds exactly this state.
     *  The generation is still bumped so a queued async
     *  persistTabs cannot land after this flush. */
    private void persistTabsSync() {
        try {
            if (BuildConfig.DEV_TOOLS) android.util.Log.d("YUPY_TABS",
                    "persistSync tabs=" + tabs.size() + " active=" + activeTab);
            List<String[]> rows = captureTabsSnapshot();
            File target = tabsStateFile();
            if (lastTabsSyncRows != null
                    && lastTabsSyncActive == activeTab
                    && lastTabsSyncRows.size() == rows.size()
                    && target.isFile()) {
                boolean same = true;
                for (int i = 0; i < rows.size() && same; i++) {
                    String[] a = lastTabsSyncRows.get(i);
                    String[] b = rows.get(i);
                    for (int j = 0; j < b.length; j++) {
                        if (a[j] == b[j]) continue;
                        // Content cells: identity only, an
                        // equals scan would cost what we save.
                        if (j >= 8 || a[j] == null || b[j] == null
                                || !a[j].equals(b[j])) {
                            same = false;
                            break;
                        }
                    }
                }
                if (same) {
                    bumpDraftGen(target.getAbsolutePath());
                    return;
                }
            }
            syncDraftWrite(target, buildTabsJson(rows, activeTab));
            lastTabsSyncRows = rows;
            lastTabsSyncActive = activeTab;
        } catch (Exception ignored) {}
    }

    /** One tab from tabs.json; null = skip this tab only. */
    private Tab restoreOneTab(JSONObject o, int[] skippedLarge)
            throws Exception {
            Tab t = new Tab();
            String aiId = o.optString("aiId", "");
            if (!aiId.isEmpty()) t.aiId = aiId;
            t.displayName = o.optString("name", "新建.py");
            t.selStart = o.optInt("sel", 0);
            t.selEnd = o.optInt("selEnd", t.selStart);
            String path = o.optString("path", "");
            String uri = o.optString("uri", "");
            if (!path.isEmpty()) {
                File f = new File(path);
                if (!f.isFile()) return null;
                t.filePath = f.getAbsolutePath();
                t.displayName = f.getName();
                String snapshot = o.optString("content", null);
                String savedSnap = o.optString("saved", null);
                boolean cleanSnap = snapshot == null
                        || snapshot.equals(savedSnap)
                        || (snapshot.isEmpty()
                                && savedSnap != null
                                && !savedSnap.isEmpty());
                if (cleanSnap && f.length() <= EDITOR_MAX_BYTES
                        && !existingDraftFileFor(t).isFile()) {
                    // Lazy restore: startup used to read every
                    // tab body + draft; clean tabs load on
                    // first activation instead.
                    t.lazy = true;
                    t.content = "";
                    t.savedContent = "";
                    return t;
                }
                if (cleanSnap && f.length() > EDITOR_MAX_BYTES
                        && !existingDraftFileFor(t).isFile()) {
                    skippedLarge[0]++;
                    return null;
                }
                // Draft is read lazily: convergeContent lets a
                // dirty snapshot win outright, and the oversize
                // branch only needs the draft when the snapshot
                // is empty — reading up to 8MB of draft per tab
                // on the startup path was wasted IO otherwise.
                String draftContent = null;
                boolean draftRead = false;
                try {
                    t.savedContent = readEditorText(f);
                    boolean snapshotWins = snapshot != null
                            && !snapshot.equals(t.savedContent)
                            && !(snapshot.isEmpty()
                                    && !t.savedContent.isEmpty());
                    if (!snapshotWins) {
                        draftRead = true;
                        File draft = existingDraftFileFor(t);
                        if (draft.isFile()) {
                            try {
                                draftContent = readDraftText(draft);
                            } catch (Exception ignored) {
                                // Draft file kept; snapshot/disk
                                // still apply.
                            }
                        }
                    }
                    t.content = convergeContent(t.savedContent,
                            snapshot, draftContent);
                } catch (Exception e) {
                    if (!isEditorTooLarge(e)) throw e;
                    if (!draftRead
                            && (snapshot == null
                                    || snapshot.isEmpty())) {
                        File draft = existingDraftFileFor(t);
                        if (draft.isFile()) {
                            try {
                                draftContent = readDraftText(draft);
                            } catch (Exception ignored) {
                                // Draft file kept untouched.
                            }
                        }
                    }
                    // Disk file grew past the editor cap. Keep
                    // the tab only when unsaved user content
                    // exists (snapshot/draft); never load or
                    // truncate the oversize disk content.
                    String kept = snapshot != null
                            && !snapshot.isEmpty()
                            ? snapshot : draftContent;
                    if (kept == null || kept.isEmpty()) {
                        skippedLarge[0]++;
                        return null;
                    }
                    t.savedContent = o.optString("saved", "");
                    t.content = kept;
                }
            } else if (!uri.isEmpty()) {
                t.fileUri = Uri.parse(uri);
                String tree = o.optString("treeUri", "");
                if (!tree.isEmpty()) t.treeUri = tree;
                String proj = o.optString("projectName", "");
                if (!proj.isEmpty()) t.projectName = proj;
                t.savedContent = o.optString("saved", "");
                t.content = o.optString("content", "");
                if (t.content.equals(t.savedContent)
                        && !existingDraftFileFor(t).isFile()) {
                    t.lazy = true;
                    return t;
                }
                try (InputStream in = getContentResolver().openInputStream(t.fileUri)) {
                    if (in != null) {
                        // Oversize external content throws and
                        // is caught below: snapshot content is
                        // kept, nothing is truncated in.
                        String fresh = readEditorText(in);
                        if (t.content.equals(t.savedContent)
                                || (t.content.isEmpty()
                                        && !fresh.isEmpty())) {
                            t.content = fresh;
                            t.savedContent = fresh;
                        }
                    }
                } catch (Exception ignored) {}
                // URI tabs converge the editor draft too:
                // without this, flush on pause deleted the
                // draft of a clean-looking restored tab and
                // the newest edits were lost.
                File uriDraft = existingDraftFileFor(t);
                if (uriDraft.isFile()) {
                    try {
                        String dc = readDraftText(uriDraft);
                        if (!dc.isEmpty()
                                && !dc.equals(t.content)) {
                            t.content = dc;
                        }
                    } catch (Exception ignored) {
                        // Draft file kept untouched.
                    }
                }
            } else {
                t.content = o.optString("content", "");
                t.savedContent = o.optString("saved", t.content);
                File draft = existingDraftFileFor(t);
                if (draft.isFile()) {
                    try {
                        String draftContent = readDraftText(draft);
                        if (!draftContent.isEmpty()
                                && !draftContent.equals(t.content)) {
                            t.content = draftContent;
                        }
                    } catch (Exception ignored) {
                        // Draft file kept untouched.
                    }
                }
            }
            return t;
    }

    private boolean restoreTabs() {
        try {
            File state = tabsStateFile();
            if (!state.isFile()) return false;
            JSONObject root;
            try (InputStream in = new java.io.FileInputStream(state)) {
                root = new JSONObject(readCappedText(in,
                        64L * 1024 * 1024));
            }
            JSONArray arr = root.optJSONArray("tabs");
            if (BuildConfig.DEV_TOOLS) android.util.Log.d("YUPY_TABS",
                    "restore arr=" + (arr == null ? -1 : arr.length())
                    + " active=" + root.optInt("active", -1));
            if (arr == null || arr.length() == 0) return false;
            List<Tab> restored = new ArrayList<>();
            List<Integer> restoredOrig = new ArrayList<>();
            int[] skippedLargeBox = {0};
            // Cap startup at 32 tabs, but keep the ACTIVE tab
            // and the most recently opened ones: taking the
            // first 32 silently dropped the tab the user was
            // just editing once they had more than 32 open.
            java.util.Set<Integer> keep = new java.util.HashSet<>();
            if (arr.length() <= 32) {
                for (int i = 0; i < arr.length(); i++) keep.add(i);
            } else {
                int act = root.optInt("active", 0);
                if (act >= 0 && act < arr.length()) keep.add(act);
                for (int i = arr.length() - 1;
                        i >= 0 && keep.size() < 32; i--) {
                    keep.add(i);
                }
            }
            for (int i = 0; i < arr.length(); i++) {
                if (!keep.contains(i)) continue;
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                // One corrupt/oversize tab must not abort
                // recovery of every other tab.
                if (o.optString("content", "").length() > 2_100_000
                        || o.optString("saved", "").length() > 2_100_000) continue;
                Tab t;
                try {
                    t = restoreOneTab(o, skippedLargeBox);
                } catch (Exception e) {
                    continue;
                }
                if (BuildConfig.DEV_TOOLS) android.util.Log.d("YUPY_TABS",
                        "restoreOne i=" + i + " name=" + o.optString("name", "")
                        + " path=" + o.optString("path", "")
                        + " -> " + (t == null ? "null" : t.displayName));
                if (t == null) continue;
                restored.add(t);
                restoredOrig.add(i);
            }
            int skippedLarge = skippedLargeBox[0];
            if (restored.isEmpty()) {
                if (skippedLarge > 0) {
                    Ui.notice(this, skippedLarge
                            + " 个文件超过编辑器上限（"
                            + (EDITOR_MAX_BYTES / 1024 / 1024)
                            + "MB），未恢复打开");
                }
                return false;
            }
            // Dedupe restored tabs: same canonical path / same uri merges
            // into one tab (dirty snapshot wins), active index remapped.
            List<Tab> deduped = new ArrayList<>();
            int[] remap = new int[restored.size()];
            // Canonical paths resolved once per tab, not once per
            // pair: getCanonicalPath hits the filesystem and the
            // dedupe loop is O(n^2) on the startup path.
            String[] canonical = new String[restored.size()];
            for (int i = 0; i < restored.size(); i++) {
                canonical[i] = canonicalPath(restored.get(i).filePath);
            }
            List<String> dedupedCanonical = new ArrayList<>();
            for (int i = 0; i < restored.size(); i++) {
                Tab t = restored.get(i);
                int found = -1;
                for (int j = 0; j < deduped.size(); j++) {
                    Tab d = deduped.get(j);
                    boolean samePath = t.filePath != null && d.filePath != null
                            && canonical[i] != null
                            && canonical[i].equals(dedupedCanonical.get(j));
                    boolean sameUri = t.fileUri != null && t.fileUri.equals(d.fileUri);
                    if (samePath || sameUri) { found = j; break; }
                }
                if (found >= 0) {
                    if (t.dirty() && !deduped.get(found).dirty()) {
                        deduped.set(found, t);
                        dedupedCanonical.set(found, canonical[i]);
                    }
                    remap[i] = found;
                } else {
                    remap[i] = deduped.size();
                    deduped.add(t);
                    dedupedCanonical.add(canonical[i]);
                }
            }
            tabs.clear();
            tabs.addAll(deduped);
            int active = root.optInt("active", 0);
            // active indexes the saved array; skipped tabs
            // (missing/oversize) shift restored positions, so
            // map through the original index first.
            int activePos = -1;
            for (int i = 0; i < restoredOrig.size(); i++) {
                if (restoredOrig.get(i) == active) { activePos = i; break; }
                if (restoredOrig.get(i) > active && activePos < 0) {
                    activePos = i;
                }
            }
            if (activePos < 0) activePos = restoredOrig.size() - 1;
            active = activePos;
            activeTab = -1;
            if (!activateTab(remap[active])) {
                boolean any = false;
                for (int i = 0; i < tabs.size() && !any; i++) {
                    any = activateTab(i);
                }
                if (!any) return false;
            }
            if (skippedLarge > 0) {
                Ui.notice(this, skippedLarge
                        + " 个文件超过编辑器上限（"
                        + (EDITOR_MAX_BYTES / 1024 / 1024)
                        + "MB），未恢复打开");
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ---------- Files ----------

    private void ensureDefaultProject() {
        File dir = new File(prefs.projectsDir(), "默认项目");
        File main = new File(dir, "main.py");
        if (!main.exists()) {
            try {
                Io.write(main, WELCOME);
                Io.write(new File(dir, "helper.py"),
                        "def greet(name):\n    return f\"你好，{name}！\"\n");
            } catch (Exception ignored) {}
        }
    }

    private void newUntitled(String content, String name) {
        // Reopening an example/learn snippet that is already open
        // untouched just switches to it instead of stacking an
        // identical tab (examples showed up as duplicate same-name
        // tabs, indistinguishable from an edited draft).
        if (!name.equals("新建.py")) {
            for (int i = 0; i < tabs.size(); i++) {
                Tab t = tabs.get(i);
                if (t.filePath == null && t.fileUri == null
                        && t.displayName.equals(name)
                        && t.content.equals(content)
                        && t.savedContent.equals(content)) {
                    activateTab(i);
                    return;
                }
            }
        }
        String unique = name;
        {
            int n = 1;
            boolean clash = true;
            while (clash) {
                clash = false;
                for (Tab t : tabs) {
                    if (t.filePath == null && t.fileUri == null
                            && t.displayName.equals(unique)) { clash = true; break; }
                }
                if (clash) {
                    n++;
                    unique = name.equals("新建.py")
                            ? "新建" + n + ".py"
                            : (name.endsWith(".py")
                                    ? name.substring(0, name.length() - 3)
                                            + " (" + n + ").py"
                                    : name + " (" + n + ")");
                }
            }
        }
        Tab t = new Tab();
        t.displayName = unique;
        t.content = content;
        t.savedContent = content;
        addTab(t);
    }

    private void setEditorContent(String content) {
        cachedLineCount = -1;
        lastGutterLines = -1;
        lastGutterMarkSig = "";
        currentIssues = new ArrayList<>();
        analysisSource = "";
        analysisRan = false;
        if (issuesPopup != null) issuesPopup.dismiss();
        hideCompletion();
        if (analysisBar != null) analysisBar.setVisibility(View.GONE);
        loadingFile = true;
        try {
            editor.setText(content);
            editor.setSelection(0);
        } finally {
            loadingFile = false;
        }
        updateGutter();
        scheduleEditorBottomPadding();
        scheduleHighlight();
        scheduleAnalysis();
    }

    private void openFile(File f, boolean checkDraft) {
        // vc376: media previews instead of garbled editor text;
        // binary (whatever its name) is refused before it can be
        // saved back corrupted.
        if (!mediaKind(f.getName()).isEmpty()) {
            showMediaPreview(f, null, f.getName());
            return;
        }
        if (f.isFile() && f.length() > 0) {
            byte[] head = new byte[8192];
            int hn = 0;
            try (InputStream hin = new java.io.FileInputStream(f)) {
                hn = hin.read(head);
            } catch (Exception ignored) { }
            if (hn > 0 && looksBinary(head, hn)) {
                Ui.notice(this, "这是二进制文件，编辑器打不开："
                        + f.getName());
                return;
            }
        }
        int existing = findTabByPath(f.getAbsolutePath());
        if (existing >= 0) {
            activateTab(existing);
            return;
        }
        if (f.length() > EDITOR_MAX_BYTES) {
            Ui.notice(this, "文件太大，无法在编辑器打开："
                    + f.getName() + "（上限 "
                    + (EDITOR_MAX_BYTES / 1024 / 1024) + "MB）");
            return;
        }
        if (f.length() > 512 * 1024) {
            Ui.notice(this, "正在打开大文件…");
            new Thread(() -> {
                try {
                    String content = readEditorText(f);
                    Tab t = new Tab();
                    t.filePath = canonicalPath(f.getAbsolutePath());
                    t.displayName = f.getName();
                    t.savedContent = content;
                    t.content = content;
                    boolean[] draftRestored = {false};
                    boolean[] draftFailed = {false};
                    if (checkDraft) {
                        File draft = existingDraftFileFor(t);
                        if (draft.isFile()) {
                            try {
                                String draftContent =
                                        readDraftText(draft);
                                t.content = convergeContent(
                                        content, null, draftContent);
                                draftRestored[0] =
                                        !t.content.equals(content);
                            } catch (Exception e) {
                                // Keep the draft file untouched;
                                // only this recovery attempt fails.
                                draftFailed[0] = true;
                            }
                        }
                    }
                    ui.post(() -> {
                        int dup = findTabByPath(f.getAbsolutePath());
                        if (dup >= 0) {
                            activateTab(dup);
                            return;
                        }
                        addTab(t);
                        if (draftRestored[0]) {
                            Ui.notice(this, "已恢复未保存草稿");
                        } else if (draftFailed[0]) {
                            Ui.notice(this,
                                    "草稿太大或已损坏，未恢复（草稿文件未删除）");
                        }
                    });
                } catch (Exception e) {
                    ui.post(() -> Ui.notice(this,
                            "打开失败：" + e.getMessage()));
                }
            }, "yupy-open-large").start();
            return;
        }
        try {
            String content = readEditorText(f);
            Tab t = new Tab();
            t.filePath = canonicalPath(f.getAbsolutePath());
            t.displayName = f.getName();
            t.savedContent = content;
            t.content = content;
            if (checkDraft) {
                File draft = existingDraftFileFor(t);
                if (draft.isFile()) {
                    try {
                        String draftContent = readDraftText(draft);
                        t.content = convergeContent(content, null,
                                draftContent);
                        if (!t.content.equals(content)) {
                            Ui.notice(this, "已恢复未保存草稿");
                        }
                    } catch (Exception e) {
                        Ui.notice(this,
                                "草稿太大或已损坏，未恢复（草稿文件未删除）");
                    }
                }
            }
            addTab(t);
        } catch (Exception e) {
            Ui.notice(this, "打开失败：" + e.getMessage());
        }
    }

    private boolean emptyOverwriteConfirmed;

    private boolean saveCurrent(boolean toast) {
        if (activeTab >= 0 && activeTab < tabs.size()
                && tabs.get(activeTab).loadFailed) {
            Ui.notice(this, "文件读取失败，未保存以免覆盖原文件");
            return false;
        }
        // Shared snapshot: manual save used to copy the whole
        // buffer again even when the debounced chains had just
        // copied it for the same edit generation.
        String content = sharedSnapshot();
        // 防空覆盖: empty editor over non-empty saved/disk content
        // needs explicit confirmation, never a silent wipe (a
        // restored empty snapshot + autosave/run used to do this).
        if (content.isEmpty() && !savedContent.isEmpty()
                && !emptyOverwriteConfirmed
                && (filePath != null || fileUri != null)) {
            Ui.showDialog(this, "文件将被清空",
                    "编辑器现在是空的，保存会把「" + displayName
                            + "」在磁盘上的内容全部清空。确定吗？",
                    null, new String[]{"取消", "清空保存"},
                    new boolean[]{false, true},
                    new Ui.DialogButton[]{null, () -> {
                        emptyOverwriteConfirmed = true;
                        saveCurrent(true);
                        emptyOverwriteConfirmed = false;
                    }});
            return false;
        }
        try {
            if (filePath != null) {
                // syncRealWrite bumps the path generation so a
                // queued autosave of older content is skipped
                // instead of landing after this manual save.
                syncRealWrite(new File(filePath), content,
                        saveCharset(content));
            } else if (fileUri != null) {
                try (OutputStream out = getContentResolver().openOutputStream(fileUri, "wt")) {
                    if (out == null) throw new IllegalStateException("无法写入该文件");
                    out.write(content.getBytes(saveCharset(content)));
                }
            } else {
                // Untitled file: 保存 must not be a dead button.
                if (toast) saveWithNameDialog();
                return false;
            }
            savedContent = content;
            deleteActiveDraft375();
            persistBreakpoints();
            if (filePath != null) prefs.pushRecent(filePath);
            updateTitle();
            renderTabs();
            persistTabs();
            if (toast) {
                // UTF-8 is at most 3 bytes per char, so a short
                // file cannot exceed the byte cap: only encode
                // (the whole file, on the UI thread) when the
                // length alone cannot rule it out (291 hot-path).
                boolean overCap = content.length() > EDITOR_MAX_CHARS
                        || (content.length() > EDITOR_MAX_BYTES / 3
                                && content.getBytes(
                                        StandardCharsets.UTF_8).length
                                        > EDITOR_MAX_BYTES);
                Ui.notice(this, overCap
                        ? "已保存（超过 "
                                + (EDITOR_MAX_BYTES / 1024 / 1024)
                                + "MB，下次无法在编辑器打开）"
                        : "已保存");
            }
            return true;
        } catch (SecurityException e) {
            showReauthDialog();
            return false;
        } catch (Exception e) {
            if (fileUri != null
                    && !DirectoryActivity.hasPersistedAccess(this, fileUri)) {
                showReauthDialog();
            } else {
                Ui.notice(this, "保存失败：" + e.getMessage());
            }
            return false;
        }
    }

    /**
     * Saving a new/untitled file: system picker chooses the folder and
     * the file name (editable there). The internal-name dialog is only
     * a fallback when no system picker exists.
     */
    private void saveWithNameDialog() {
        // No path yet: open the file drawer to choose the folder,
        // then 另存到此文件夹 in its footer (Yue).
        pendingSaveAs = true;
        showBookmarks = false;
        setSidePanel("file");
        Ui.notice(this, "选择文件夹后点底部「另存到此文件夹」");
    }

    private void saveAsToDrawerDir() {
        Ui.showInputDialog(this, "另存为", "文件名，如 main.py",
                displayName, "保存", value -> {
                    String name = Io.sanitizeName(value, "main.py");
                    if (!name.contains(".")) name += ".py";
                    final String saveName = name;
                    final String oldAiIdentity = aiFileKey();
                    // Browsing internal storage without all-files
                    // access lists fine but writing there dies with
                    // EPERM (vc368 emulator proof). Guide to grant
                    // before mutating tab identity, keep pendingSaveAs
                    // so the footer button retries after granting.
                    if (!fmExternal && android.os.Build.VERSION.SDK_INT >= 30
                            && !Environment.isExternalStorageManager()) {
                        String dirPath = treeRootDir().getAbsolutePath();
                        File extFiles = getExternalFilesDir(null);
                        boolean appPrivate = dirPath.startsWith(
                                        getFilesDir().getAbsolutePath())
                                || dirPath.startsWith(
                                        getCacheDir().getAbsolutePath())
                                || (extFiles != null && dirPath.startsWith(
                                        extFiles.getAbsolutePath()));
                        if (!appPrivate) {
                            Ui.showDialog(this, "需要所有文件访问",
                                    "另存到内部存储文件夹需要「所有文件访问」权限，授权一次即可；不授权也可以另存到应用项目目录。",
                                    null, new String[]{"取消", "去授权"}, null,
                                    new Ui.DialogButton[]{
                                            () -> { },
                                            () -> {
                                                try {
                                                    startActivity(new Intent(
                                                            "android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION",
                                                            android.net.Uri.parse(
                                                                    "package:" + getPackageName())));
                                                    Ui.notice(this, "授权后回来再点「另存到此文件夹」");
                                                } catch (Exception e) {
                                                    Ui.notice(this, "打不开授权页，可在系统设置里给 PyNova 开所有文件访问");
                                                }
                                            }});
                            return;
                        }
                    }
                    final String oldFilePath = filePath;
                    final Uri oldFileUri = fileUri;
                    final String oldTreeUri = treeUri;
                    final String oldProjectName = projectName;
                    final String oldDisplayName = displayName;
                    Runnable doSaveAs = () -> {
                    try {
                        if (fmExternal) {
                            Uri parentUri = android.provider.DocumentsContract
                                    .buildDocumentUriUsingTree(
                                            Uri.parse(fmExtTreeUri), fmCurrentDocId());
                            Uri created = android.provider.DocumentsContract
                                    .createDocument(getContentResolver(), parentUri,
                                            DirectoryActivity.mimeForName(saveName), saveName);
                            if (created == null) throw new IllegalStateException("创建失败");
                            fileUri = created;
                            filePath = null;
                            treeUri = fmExtTreeUri;
                            projectName = fmExtProject;
                        } else {
                            File target = new File(treeRootDir(), saveName);
                            filePath = target.getAbsolutePath();
                            fileUri = null;
                            treeUri = null;
                            projectName = null;
                        }
                        displayName = saveName;
                        pendingSaveAs = false;
                        if (saveCurrent(true)) {
                            migrateAiFileIdentity(oldAiIdentity);
                            if (filePath != null) prefs.setLastFile(filePath);
                            setSidePanel(null);
                        } else {
                            // Failed save must not rebind the tab to a
                            // file that was never written.
                            filePath = oldFilePath;
                            fileUri = oldFileUri;
                            treeUri = oldTreeUri;
                            projectName = oldProjectName;
                            displayName = oldDisplayName;
                            pendingSaveAs = true;
                        }
                    } catch (Exception e) {
                        filePath = oldFilePath;
                        fileUri = oldFileUri;
                        treeUri = oldTreeUri;
                        projectName = oldProjectName;
                        displayName = oldDisplayName;
                        pendingSaveAs = true;
                        Ui.notice(this, "保存失败：" + e.getMessage());
                    }
                    };
                    boolean sameName;
                    if (fmExternal) {
                        sameName = false;
                        for (DirectoryActivity.Doc d : DirectoryActivity
                                .listChildrenOf(this, Uri.parse(fmExtTreeUri), fmCurrentDocId())) {
                            if (d.name.equals(name)) { sameName = true; break; }
                        }
                    } else {
                        sameName = new File(treeRootDir(), name).exists();
                    }
                    if (sameName) {
                        Ui.showDialog(this, "同名文件已存在",
                                "此文件夹已有「" + name + "」，覆盖它吗？",
                                "覆盖", true, doSaveAs::run);
                    } else {
                        doSaveAs.run();
                    }
                });
    }


    /** File menu (folder icon): the single home for file actions. */
    /** Overflow (three dots): edit actions only, nothing that
     *  already has a home elsewhere (file menu / run button / tab X). */
    /**
     * Two-column function window from the button beside the run FAB.
     * Exactly the eight circled actions; each is judged usable or
     * not from the current cursor/text, and unusable ones render
     * grey with the reason as subtitle and do not respond to taps.
     */
    private void showFunctionWindow() {
        try {
            showFunctionWindowInner();
        } catch (Throwable t) {
            // The function FAB must never crash the editor, whatever
            // the analyzer makes of the current text.
            Ui.notice(this, "功能窗口打开失败，请重试");
        }
    }

    private void showFunctionWindowInner() {
        String text = editor == null || editor.getText() == null
                ? "" : sharedSnapshot();
        String ext = currentExt();
        boolean py = ext.isEmpty() || ext.equals("py") || ext.equals("pyw");
        // Name analysis masks/scans the whole text on the UI
        // thread; past the scan cap it degrades off (the other
        // actions stay available).
        boolean scanOk = text.length() <= EDITOR_UI_SCAN_MAX_CHARS;
        String name = py && scanOk ? wordAtCursor() : null;
        boolean inLiteral = name != null && nameInStringOrComment(text);
        String kind = name != null ? Analyzer.nameKind(text, name) : "";
        boolean keyword = "关键字".equals(kind);
        boolean nameOk = name != null && !keyword && !inLiteral;
        Analyzer.Pos assign = nameOk
                ? Analyzer.findAssignmentPos(text, name) : null;
        Analyzer.Pos def = nameOk
                ? Analyzer.findDefinitionPos(text, name) : null;
        boolean defOk = nameOk && (def != null
                || kind.startsWith("内置") || kind.startsWith("导入"));
        String nameReason = !py ? "非 Python 文件"
                : name == null ? "光标不在名字上"
                : keyword ? "关键字" : "在字符串或注释里";
        // Comment toggle needs a non-blank line in the selection
        // (or the cursor line when nothing is selected).
        int selStart = Math.max(0, Math.min(editor.getSelectionStart(),
                text.length()));
        int selEnd = Math.max(selStart, Math.min(editor.getSelectionEnd(),
                text.length()));
        int blockStart = text.lastIndexOf('\n', Math.max(0, selStart - 1)) + 1;
        int blockEnd = text.indexOf('\n', selEnd);
        if (blockEnd < 0) blockEnd = text.length();
        // Block line count + non-blank test in place (303
        // hot-path6): substring+split copied the selection
        // and every line in it on each function-window open.
        int blockLineCount = 1;
        boolean commentOk = false;
        for (int biH6 = blockStart; biH6 < blockEnd; biH6++) {
            char bcH6 = text.charAt(biH6);
            if (bcH6 == '\n') blockLineCount++;
            else if (bcH6 > ' ') commentOk = true;
        }
        commentOk = py && commentOk;
        int lines = lineCount();
        long countsH6 = countCommentBlankLines(text, py);
        int commentCount = (int) (countsH6 >> 32);
        int blankCount = (int) countsH6;

        int[] icons = {
                R.drawable.ic_copy, R.drawable.ic_goto, R.drawable.ic_goto,
                R.drawable.ic_comment, R.drawable.ic_find, R.drawable.ic_context,
                R.drawable.ic_uncomment, R.drawable.ic_blank_lines};
        String[] labels = {
                "复制名称", "跳转到赋值", "跳转到定义", "注释/取消",
                "查找替换", "跳转到行", "去除注释", "去除空行"};
        String[] actions = {
                "name", "assign", "definition", "comment",
                "find", "gotoLine", "stripComments", "stripBlank"};
        boolean[] enabled = {
                nameOk,
                nameOk && assign != null,
                defOk,
                commentOk,
                !text.isEmpty(),
                lines > 1,
                commentCount > 0,
                blankCount > 0};
        String[] subs = {
                !scanOk && py ? "大文件降级，已停名称分析"
                        : nameOk ? name + " · " + kind : nameReason,
                !scanOk && py ? "大文件降级"
                        : !nameOk ? (name == null && py ? "光标不在变量上" : nameReason)
                        : assign != null ? "第 " + assign.line + " 行赋值"
                        : "没找到赋值",
                !scanOk && py ? "大文件降级"
                        : !nameOk ? nameReason
                        : def != null ? "第 " + def.line + " 行"
                        : defOk ? "跨文件查找" : "未定义，找不到定义",
                !py ? "非 Python 文件"
                        : !commentOk ? "当前行是空行"
                        : blockLineCount > 1
                                ? "选中 " + blockLineCount + " 行" : "当前行",
                text.isEmpty() ? "文件是空的" : "在全文中查找",
                lines > 1 ? "共 " + lines + " 行" : "只有 1 行",
                !py ? "非 Python 文件"
                        : commentCount > 0 ? commentCount + " 处注释" : "没有注释",
                blankCount > 0 ? blankCount + " 个空行" : "没有空行"};

        LinearLayout grid = Ui.col(this);
        grid.setPadding(0, Ui.dp(this, 4), 0, 0);
        final Dialog[] ref = new Dialog[1];
        // Very wide tablets (296): the dialog widens to
        // 880dp there, so eight actions fit two rows of
        // four instead of four rows of ~420dp cells.
        // Cells are built once and re-paired on rotation
        // (297): the column count was baked at open while
        // the dialog width re-derived around it.
        java.util.List<View> funcCells297 =
                new java.util.ArrayList<>();
        for (int j = 0; j < labels.length; j++) {
                final String action = actions[j];
                boolean on = enabled[j];
                LinearLayout cell = Ui.row(this);
                cell.setGravity(Gravity.CENTER_VERTICAL);
                cell.setPaddingRelative(Ui.dp(this, 10), Ui.dp(this, 8),
                        Ui.dp(this, 6), Ui.dp(this, 8));
                cell.setMinimumHeight(Ui.dp(this, 60));
                // Not setEnabled(false) (landscape19): that
                // also killed the long-press that explains a
                // disabled cell; FAINT colours + no ripple /
                // no click already carry the disabled state.
                cell.setClickable(on);
                if (on) {
                    Ui.addRipple(cell, 12);
                    cell.setOnClickListener(v -> {
                        if (ref[0] != null) ref[0].dismiss();
                        runFunctionAction(action);
                    });
                }
                FrameLayout tile = new FrameLayout(this);
                tile.setBackground(null);
                ImageView iv = new ImageView(this);
                iv.setImageResource(icons[j]);
                iv.setColorFilter(on ? Ui.BLUE_DARK : Ui.FAINT);
                int pad = Ui.dp(this, 7);
                iv.setPadding(pad, pad, pad, pad);
                tile.addView(iv, new FrameLayout.LayoutParams(
                        Ui.dp(this, 36), Ui.dp(this, 36)));
                cell.addView(tile, Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
                LinearLayout texts = Ui.col(this);
                texts.setPaddingRelative(Ui.dp(this, 10), 0, 0, 0);
                TextView label = Ui.text(this, labels[j], 14,
                        on ? Ui.TEXT : Ui.FAINT, false);
                label.setSingleLine(true);
                label.setEllipsize(android.text.TextUtils.TruncateAt.END);
                texts.addView(label);
                TextView sub = Ui.text(this, subs[j], 11,
                        on ? Ui.MUTED : Ui.FAINT, false);
                sub.setSingleLine(false);
                sub.setMaxLines(2);
                sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams subP = Ui.lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                subP.topMargin = Ui.dp(this, 3);
                texts.addView(sub, subP);
                cell.addView(texts, Ui.lp(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                // Landscape19: narrow paired cells ellipsize
                // label/sub with no way to read them in full
                // (and disabled cells explain themselves only
                // in the sub). Full text in the description;
                // long-press shows it when really truncated.
                final String funcLabelL19 = labels[j];
                final String funcSubL19 = subs[j];
                cell.setContentDescription(funcSubL19 == null
                        || funcSubL19.isEmpty() ? funcLabelL19
                        : funcLabelL19 + "，" + funcSubL19);
                cell.setLongClickable(true);
                cell.setOnLongClickListener(v -> {
                    if (!Ui.isTruncated(label)
                            && !Ui.isTruncated(sub)) {
                        return false;
                    }
                    Ui.showInfoDialog(this, funcLabelL19,
                            funcSubL19 == null
                                    || funcSubL19.isEmpty()
                                    ? funcLabelL19
                                    : funcLabelL19 + "\n"
                                            + funcSubL19);
                    return true;
                });
                funcCells297.add(cell);
        }
        java.util.function.IntSupplier funcColsFor297 = () -> {
            int funcGridW297 = grid.getWidth();
            if (funcGridW297 >= Ui.dp(this, 800)) return 4;
            // 280dp, not 340dp: a 360dp phone's dialog
            // inner width is ~304dp and must keep 2 cols.
            if (funcGridW297 > 0
                    && funcGridW297 < Ui.dp(this, 280)) {
                return 1;
            }
            return Ui.isNarrow(this) ? 1
                    : Ui.columnCount(this) >= 3 ? 4 : 2;
        };
        final int[] funcColsState297 = {-1};
        Runnable funcLayout297 = () -> {
            int funcCols297 = funcColsFor297.getAsInt();
            funcColsState297[0] = funcCols297;
            for (View funcDetach297 : funcCells297) {
                if (funcDetach297.getParent()
                        instanceof ViewGroup) {
                    ((ViewGroup) funcDetach297.getParent())
                            .removeView(funcDetach297);
                }
            }
            grid.removeAllViews();
            for (int funcI297 = 0;
                    funcI297 < funcCells297.size();
                    funcI297 += funcCols297) {
                LinearLayout funcRow297 = Ui.row(this);
                int funcEnd297 = Math.min(
                        funcI297 + funcCols297,
                        funcCells297.size());
                for (int funcJ297 = funcI297;
                        funcJ297 < funcEnd297; funcJ297++) {
                    funcRow297.addView(
                            funcCells297.get(funcJ297),
                            Ui.lp(0, ViewGroup.LayoutParams
                                    .WRAP_CONTENT, 1));
                    if (funcCols297 > 1
                            && funcJ297 < funcEnd297 - 1) {
                        View funcDiv297 = new View(this);
                        funcDiv297.setBackgroundColor(
                                Ui.BORDER);
                        LinearLayout.LayoutParams funcDivP297 =
                                Ui.lp(Math.max(1,
                                                Ui.dp(this, 1)),
                                        Ui.dp(this, 36));
                        funcDivP297.gravity =
                                Gravity.CENTER_VERTICAL;
                        funcRow297.addView(funcDiv297,
                                funcDivP297);
                    }
                }
                if (funcI297 > 0) {
                    grid.addView(Ui.divider(this));
                }
                grid.addView(funcRow297);
            }
        };
        funcLayout297.run();
        grid.addOnLayoutChangeListener(
                (funcV297, funcL297, funcT297, funcR297,
                        funcB297, funcOl297, funcOt297,
                        funcOr297, funcOb297) -> {
                    if (funcColsFor297.getAsInt()
                            != funcColsState297[0]) {
                        grid.post(funcLayout297);
                    }
                });
        ref[0] = Ui.showDialog(this, "编辑功能", null, grid,
                new String[]{"关闭"}, null, new Ui.DialogButton[]{null});
    }

    /** True when the name at the cursor sits inside a string or
     *  comment (masked out by Analyzer), so name actions grey out.
     *  F-string replacement fields stay real code and pass. */
    private boolean nameInStringOrComment(String text) {
        int selStart = Math.max(0, Math.min(editor.getSelectionStart(),
                text.length()));
        int selEnd = Math.max(selStart, Math.min(editor.getSelectionEnd(),
                text.length()));
        int start = selStart;
        int end = selEnd;
        if (end <= start) {
            while (start > 0) {
                char c = text.charAt(start - 1);
                if (Character.isLetterOrDigit(c) || c == '_') start--;
                else break;
            }
            end = selStart;
            while (end < text.length()) {
                char c = text.charAt(end);
                if (Character.isLetterOrDigit(c) || c == '_') end++;
                else break;
            }
        }
        if (end <= start || end > text.length()) return false;
        String masked = Analyzer.stripCommentAndStrings(text);
        if (masked.length() != text.length()) return false;
        return !masked.substring(start, end)
                .equals(text.substring(start, end));
    }

    /** Comment-line and blank-line counts in one in-place
     *  pass (303 hot-path6): the function window used to
     *  split the whole file twice and trim-copy every line
     *  twice per open. Packed {comment<<32 | blank}; the
     *  comment half is only counted when asked (Python).
     *  Semantics are the old pair exactly: comment lines use
     *  the same triple-quote tracking as transformCode, and
     *  the phantom element after a trailing newline is not
     *  a blank line. trim() strips chars <= ' ', so a line
     *  is blank iff every char is <= ' '. */
    private long countCommentBlankLines(String text,
                                        boolean countComments) {
        int comments = 0;
        int blanks = 0;
        boolean inTriple = false;
        String tripleQuote = "";
        int len = text.length();
        int from = 0;
        while (true) {
            int to = text.indexOf('\n', from);
            boolean last = to < 0;
            if (last) to = len;
            boolean blank = true;
            for (int k = from; k < to; k++) {
                if (text.charAt(k) > ' ') { blank = false; break; }
            }
            // Phantom line after a trailing newline (from ==
            // len on the last segment) does not count; an
            // empty file's single segment does not either
            // (old countBlankLines returned 0 for "").
            if (blank && !(last && from == len)) blanks++;
            if (countComments) {
                if (!inTriple
                        && commentHashIndex(text, from, to) >= 0) {
                    comments++;
                }
                int dq = regionIndexOf(text, "\"\"\"", from, to);
                int sq = regionIndexOf(text, "\u0027\u0027\u0027", from, to);
                if (!inTriple && (dq >= 0 || sq >= 0)) {
                    String q = dq >= 0 ? "\"\"\"" : "\u0027\u0027\u0027";
                    int first = dq >= 0 ? dq : sq;
                    if (regionIndexOf(text, q, first + 3, to) < 0) {
                        inTriple = true;
                        tripleQuote = q;
                    }
                } else if (inTriple
                        && regionIndexOf(text, tripleQuote,
                                from, to) >= 0) {
                    inTriple = false;
                }
            }
            if (last) break;
            from = to + 1;
        }
        return ((long) comments << 32) | (blanks & 0xffffffffL);
    }

    private static int regionIndexOf(String text, String needle,
                                     int from, int to) {
        int at = text.indexOf(needle, from);
        return at >= 0 && at + needle.length() <= to ? at : -1;
    }

    /**
     * No FAB-avoidance padding: the run/function FABs float over
     * the editor. Keep the uniform 12dp inset on right/bottom so
     * neither edge shows a blank strip (Yue, repeatedly).
     */
    private final Runnable editorPaddingTask = () -> {
        editorPaddingPending = false;
        updateEditorBottomPadding();
    };

    private void scheduleEditorBottomPadding() {
        if (editor == null || editorPaddingPending) return;
        editorPaddingPending = true;
        editor.post(editorPaddingTask);
    }

    private void updateEditorBottomPadding() {
        if (editor == null) return;
        int inset = Ui.dp(this, 12);
        if (editor.getPaddingRight() != inset
                || editor.getPaddingBottom() != inset) {
            editor.setPadding(editor.getPaddingLeft(), editor.getPaddingTop(),
                    inset, inset);
            clampEditorScroll();
            editor.post(this::clampEditorScroll);
        }
    }

    private void runFunctionAction(String action) {
        switch (action) {
            case "name": {
                String name = wordAtCursor();
                if (name == null) Ui.notice(this, "先把光标放到一个名字上");
                else copyName(name);
                break;
            }
            case "assign": gotoAssignment(); break;
            case "definition": gotoDefinition(); break;
            case "comment": toggleComment(); break;
            case "find":
                findBar.setVisibility(View.VISIBLE);
                updateFindCount();
                findInput.requestFocus();
                break;
            case "gotoLine":
                Ui.showInputDialog(this, "跳转到行", "输入行号", "", "跳转",
                        value -> {
                            try {
                                return Integer.parseInt(value.trim()) >= 1
                                        ? null : "行号不对";
                            } catch (Exception e) {
                                return "行号不对";
                            }
                        }, value -> {
                            try {
                                gotoLine(Integer.parseInt(value.trim()));
                            } catch (Exception e) {
                                Ui.notice(this, "行号不对");
                            }
                        });
                break;
            default: transformCode(action); break;
        }
    }


    /** Code outline as a mind map page; tap a node to jump back. */
    private void showClassImportAnalysis(View anchor) {
        try {
            File f = new File(getFilesDir(), "outline-code.txt");
            Io.write(f, sharedSnapshot());
            Intent intent = new Intent(this, OutlineActivity.class);
            intent.putExtra("codePath", f.getAbsolutePath());
            intent.putExtra("name", displayName);
            startActivityForResult(intent, REQ_IMPORT_ANALYSIS);
        } catch (Exception e) {
            Ui.notice(this, "打开失败：" + e.getMessage());
        }
    }

    private void openImportAnalysis() {
        try {
            File f = new File(getFilesDir(), "import-analysis.txt");
            Io.write(f, sharedSnapshot());
            Intent intent = new Intent(this, ImportAnalysisActivity.class);
            intent.putExtra("codePath", f.getAbsolutePath());
            intent.putExtra("name", displayName);
            String dir = filePath != null
                    ? new File(filePath).getParent() : "";
            intent.putExtra("projectDir", dir == null ? "" : dir);
            startActivityForResult(intent, REQ_IMPORT_ANALYSIS);
        } catch (Exception e) {
            Ui.notice(this, "打开失败：" + e.getMessage());
        }
    }

    /** GUI-layout preview: current .html, else layout.html /
     *  index.html beside the current file (written by Python). */
    private void openHtmlPreview() {
        File target = null;
        if (filePath != null) {
            File cur = new File(filePath);
            String lower = cur.getName().toLowerCase(
                    java.util.Locale.ROOT);
            if (lower.endsWith(".html") || lower.endsWith(".htm")) {
                target = cur;
            } else if (cur.getParentFile() != null) {
                for (String n : new String[]{"layout.html",
                        "index.html", "preview.html"}) {
                    File f = new File(cur.getParentFile(), n);
                    if (f.isFile()) { target = f; break; }
                }
            }
        }
        if (target == null) {
            // Unsaved/temp file: fall back to the default project
            // and any project dir that has a generated layout.
            File projects = new File(getFilesDir(), "projects");
            File[] dirs = projects.listFiles();
            if (dirs != null) {
                java.util.Arrays.sort(dirs, (a, b) ->
                        Long.compare(b.lastModified(), a.lastModified()));
                for (File d : dirs) {
                    if (!d.isDirectory()) continue;
                    for (String n : new String[]{"layout.html",
                            "index.html", "preview.html"}) {
                        File f = new File(d, n);
                        if (f.isFile()) { target = f; break; }
                    }
                    if (target != null) break;
                }
            }
        }
        if (target == null) {
            Ui.notice(this, "同目录还没有 layout.html："
                    + "让代码生成 HTML 后再预览，"
                    + "或用 matplotlib 存图看布局");
            return;
        }
        Intent intent = new Intent(this, HtmlPreviewActivity.class);
        intent.putExtra("path", target.getAbsolutePath());
        startActivity(intent);
    }

    private void showOverflow(View anchor) {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        // Landscape21: the bulb hides by top-bar (pane) width,
        // but this fallback keyed on whole-window width -- in
        // a wide window with the rail open the pane can be
        // under 360dp, the bulb gone, and 代码库 unreachable.
        boolean bulbHiddenL21 = Ui.isNarrow(this)
                || (topBarView != null && topBarView.getWidth() > 0
                        && topBarView.getWidth() < Ui.dp(this, 360));
        if (bulbHiddenL21) {
            items.add(new Ui.MenuItem(R.drawable.ic_code, "代码库",
                    () -> showSnippets(anchor)));
        }
        // Tight text (narrow / large font) hides the analysis
        // bar's 格式化 button; the overflow menu is its visible
        // replacement there. Non-tight keeps the bar button
        // only, so the function is never duplicated.
        String ext = currentExt();
        if (Ui.isTightText(this) && (ext.isEmpty()
                || ext.equals("py") || ext.equals("pyw"))) {
            items.add(new Ui.MenuItem(R.drawable.ic_edit, "格式化",
                    this::formatCurrent));
        }
        // P2-63: grouped - top level is 保存/运行/查看/导入分析/
        // AI 辅助 instead of 8 mixed rows; menu subs are not
        // rendered (Yue: one compact row), so the key fact rides
        // in the label itself.
        items.add(new Ui.MenuItem(R.drawable.ic_save, "保存",
                filePath == null && fileUri == null ? "保存为新文件" : "保存当前文件",
                () -> {
                    if (filePath == null && fileUri == null) saveWithNameDialog();
                    else saveCurrent(true);
                }));
        items.add(Ui.MenuItem.sub(R.drawable.ic_play, "运行",
                Arrays.asList(
                        new Ui.MenuItem(R.drawable.ic_bug,
                                breakpoints.isEmpty()
                                        ? "调试运行（点行号设断点）"
                                        : "调试运行（断点 "
                                                + breakpointsText() + "）",
                                () -> runCurrent(true)),
                        new Ui.MenuItem(R.drawable.ic_gear,
                                "运行配置（参数·输入·环境）",
                                this::showRunConfig))));
        items.add(Ui.MenuItem.sub(R.drawable.ic_eye, "查看",
                Arrays.asList(
                        new Ui.MenuItem(R.drawable.ic_outline, "代码大纲",
                                "思维导图 · 导入/变量/类/函数/入口，点节点跳转",
                                () -> showClassImportAnalysis(anchor)),
                        new Ui.MenuItem(R.drawable.ic_eye, "布局预览",
                                "预览同目录 layout.html（Python 生成）",
                                this::openHtmlPreview),
                        new Ui.MenuItem(R.drawable.ic_copy, "复制代码",
                                "整文件复制到剪贴板",
                                () -> {
                                    if (setClipboard(sharedSnapshot())) {
                                        Ui.notice(this, "已复制全部代码");
                                    }
                                }))));
        items.add(new Ui.MenuItem(R.drawable.ic_package, "导入分析",
                "代码需要的库，勾选复制 import",
                this::openImportAnalysis));
        // Real submenu (audit P2-42): Ui keeps the overflow
        // menu's anchor/position for the child menu.
        items.add(Ui.MenuItem.sub(R.drawable.ic_sparkle, "AI 辅助",
                aiMenuItems()));
        Ui.showMenu(this, anchor, displayName, items, false);
    }

    /** Record one undo step before a programmatic edit. Every path
     *  that changes editor text outside typing must call this first:
     *  snippet insert, AI apply, paste, cut, symbol bar, completion,
     *  find/replace, comment toggle, quick fix, external reload. */
    private void pushUndoSnapshot() {
        history.pushProgrammatic(sharedSnapshot(),
                editor.getSelectionStart(), editor.getSelectionEnd());
        updateUndoButtons();
    }

    /** Code cleanup tools (editor menu + small-tools drawer). */
    private void transformCode(String kind) {
        String text = sharedSnapshot();
        String[] lines = text.split("\n", -1);
        java.util.List<String> out = new ArrayList<>();
        int changed = 0;
        boolean inTriple = false;
        String tripleQuote = "";
        for (String line : lines) {
            String result = line;
            if ("stripComments".equals(kind)) {
                result = stripCommentFromLine(line, inTriple, tripleQuote);
                // Track triple-quoted strings so # inside survives.
                String trimmed = line.trim();
                if (!inTriple && (trimmed.contains("\"\"\"")
                        || trimmed.contains("'''"))) {
                    String q = trimmed.contains("\"\"\"") ? "\"\"\"" : "'''";
                    int first = trimmed.indexOf(q);
                    int second = trimmed.indexOf(q, first + 3);
                    if (second < 0) {
                        inTriple = true;
                        tripleQuote = q;
                    }
                } else if (inTriple && line.contains(tripleQuote)) {
                    inTriple = false;
                }
                if (result.trim().isEmpty() && !line.trim().isEmpty()) {
                    changed++;
                    continue;
                }
            } else if ("stripBlank".equals(kind)) {
                if (line.trim().isEmpty()) {
                    changed++;
                    continue;
                }
            }
            if (!result.equals(line)) changed++;
            out.add(result);
        }
        String joined = String.join("\n", out);
        if (joined.equals(text)) {
            Ui.notice(this, "没有可处理的内容");
            return;
        }
        pushUndoSnapshot();
        int cursor = Math.min(editor.getSelectionStart(), joined.length());
        applyingEdit = true;
        try {
            editor.setText(joined);
            editor.setSelection(Math.max(0, cursor));
        } finally {
            applyingEdit = false;
        }
        afterEdit();
        Ui.notice(this, "已处理 " + changed + " 处，可撤销");
    }

    /** Index of # starting a comment (outside strings), or -1. */
    private int commentHashIndex(String line) {
        return commentHashIndex(line, 0, line.length());
    }

    private int commentHashIndex(String line, int from, int to) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = from; i < to; i++) {
            char c = line.charAt(i);
            if (c == '\\') { i++; continue; }
            if (c == '\'' && !inDouble) inSingle = !inSingle;
            else if (c == '"' && !inSingle) inDouble = !inDouble;
            else if (c == '#' && !inSingle && !inDouble) return i;
        }
        return -1;
    }

    private String stripCommentFromLine(String line, boolean inTriple,
                                        String tripleQuote) {
        if (inTriple) return line;
        int hash = commentHashIndex(line);
        if (hash < 0) return line;
        // Trailing \s strip in place (303 hot-path6):
        // replaceAll recompiled per commented line of a
        // whole-file 去除注释. \s is [ \t\n\x0B\f\r]; the
        // segment before the hash holds no newline.
        int endH6 = hash;
        while (endH6 > 0) {
            char cH6 = line.charAt(endH6 - 1);
            if (cH6 == ' ' || cH6 == '\t' || cH6 == '\u000B'
                    || cH6 == '\f' || cH6 == '\r') {
                endH6--;
            } else break;
        }
        return line.substring(0, endH6);
    }

    private void toggleComment() {
        String text = sharedSnapshot();
        int start = Math.max(0, editor.getSelectionStart());
        int end = Math.max(start, editor.getSelectionEnd());
        int lineStart = text.lastIndexOf('\n', Math.max(0, start - 1)) + 1;
        int lineEnd = text.indexOf('\n', end);
        if (lineEnd < 0) lineEnd = text.length();
        String block = text.substring(lineStart, lineEnd);
        String[] lines = block.split("\n", -1);
        boolean allCommented = true;
        for (String line : lines) {
            if (!line.trim().isEmpty() && !line.trim().startsWith("#")) {
                allCommented = false;
                break;
            }
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (i > 0) out.append('\n');
            if (line.trim().isEmpty()) {
                out.append(line);
            } else if (allCommented) {
                int hash = line.indexOf('#');
                String stripped = line.substring(0, hash) + line.substring(hash + 1);
                if (stripped.length() > hash && stripped.charAt(hash) == ' ') {
                    stripped = stripped.substring(0, hash) + stripped.substring(hash + 1);
                }
                out.append(stripped);
            } else {
                int indent = 0;
                while (indent < line.length() && line.charAt(indent) == ' ') indent++;
                out.append(line.substring(0, indent)).append("# ")
                        .append(line.substring(indent));
            }
        }
        if (out.toString().equals(block)) return;
        pushUndoSnapshot();
        applyingEdit = true;
        try {
            editor.getText().replace(lineStart, lineEnd, out.toString());
            editor.setSelection(lineStart, lineStart + out.length());
        } finally {
            applyingEdit = false;
        }
        afterEdit();
        stabilizeEditorLayout(lineStart);
    }


    private void openSaf() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        // No MIME filter: MT管理器/两仪/Termux etc. label .py with
        // varying types, and a filter would hide their documents.
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_OPEN);
        } catch (Exception e) {
            Ui.notice(this, "没有可用的文件选择器");
        }
    }


    /** After picking a .py file: open it right away with its folder
     *  as the project. Reuses a covering grant, else a readable real
     *  path, else the single file with the folder name inferred.
     *  Never a second folder picker. */
    private void openPickedFileAsProject(Uri uri, String name) {
        Uri covering = DirectoryActivity.coveringTreeGrant(this, uri);
        if (covering != null) {
            // Clicked one file: open only that file, not the folder.
            String proj = DirectoryActivity.treeDisplayName(this, covering);
            prefs.addExternalProject(proj, covering.toString());
            openUriTab(uri, name, covering.toString(), proj, true);
            return;
        }
        java.io.File real = DirectoryActivity.realPathFor(uri);
        if (real != null) {
            openSingleProjectFile(real, real.getParentFile());
            return;
        }
        openUriTab(uri, name, null,
                DirectoryActivity.inferredProjectName(uri), true);
    }

    private void takePersistable(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignored) {}
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String n = c.getString(idx);
                    if (n != null && !n.isEmpty()) return n;
                }
            }
        } catch (Exception ignored) {}
        return "外部文件.py";
    }

    // ---------- External folder projects ----------

    /** Open one SAF document as a tab (deduped by uri). Returns tab index or -1. */
    private int openUriTab(Uri uri, String name, String tree, String proj,
                           boolean activate) {
        // vc376: SAF media/binary had no gate (internal files
        // did); a PNG opened as text and saving destroyed it.
        String displayName376 = name != null ? name
                : queryDisplayName(uri);
        if (!mediaKind(displayName376).isEmpty()) {
            showMediaPreview(null, uri, displayName376);
            return -1;
        }
        int existing = findTabByUri(uri);
        if (existing >= 0) {
            Tab t = tabs.get(existing);
            if (tree != null) { t.treeUri = tree; t.projectName = proj; }
            if (activate) activateTab(existing);
            return existing;
        }
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IllegalStateException("无法读取");
            String content;
            try {
                java.io.ByteArrayOutputStream bos376 =
                        new java.io.ByteArrayOutputStream();
                byte[] buf376 = new byte[8192];
                long total376 = 0;
                int n376;
                while ((n376 = in.read(buf376)) != -1) {
                    total376 += n376;
                    if (total376 > EDITOR_MAX_BYTES) {
                        throw new IllegalStateException(
                                "文件太大，无法在编辑器打开（上限 "
                                        + (EDITOR_MAX_BYTES / 1024 / 1024)
                                        + "MB）");
                    }
                    bos376.write(buf376, 0, n376);
                }
                byte[] raw376 = bos376.toByteArray();
                if (looksBinary(raw376, raw376.length)) {
                    Ui.notice(this, "这是二进制文件，编辑器打不开："
                            + displayName376);
                    return -1;
                }
                content = decodeEditorBytes(raw376);
            } catch (Exception e) {
                if (isEditorTooLarge(e)) {
                    Ui.notice(this, "文件太大，无法在编辑器打开："
                            + name + "（上限 "
                            + (EDITOR_MAX_BYTES / 1024 / 1024) + "MB）");
                    return -1;
                }
                throw e;
            }
            Tab t = new Tab();
            t.fileUri = uri;
            t.treeUri = tree;
            t.projectName = proj;
            t.displayName = name != null ? name : queryDisplayName(uri);
            t.content = content;
            t.savedContent = content;
            if (activate) {
                addTab(t);
                return tabs.size() - 1;
            }
            tabs.add(t);
            return tabs.size() - 1;
        } catch (SecurityException e) {
            showReauthDialog();
            return -1;
        } catch (Exception e) {
            Ui.notice(this, "打开失败：" + e.getMessage());
            return -1;
        }
    }

    private void openExternalProject(String tree, String name) {
        openExternalProject(tree, name, null);
    }

    /** Open a folder project: its .py files become tabs; the picked
     *  entry file (when given) is the active tab. */
    private void openExternalProject(String tree, String name, String entryUri) {
        Uri treeUriParsed = Uri.parse(tree);
        String projName = name != null ? name
                : DirectoryActivity.treeDisplayName(this, treeUriParsed);
        prefs.addExternalProject(projName, tree);
        if (!DirectoryActivity.hasPersistedAccess(this, treeUriParsed)) {
            showReauthDialog();
            return;
        }
        List<DirectoryActivity.Doc> docs =
                DirectoryActivity.listChildren(this, treeUriParsed);
        List<DirectoryActivity.Doc> py = new ArrayList<>();
        for (DirectoryActivity.Doc d : docs) {
            if (!d.isDir && d.name.endsWith(".py")) py.add(d);
        }
        if (py.isEmpty()) {
            Ui.notice(this, "「" + projName + "」里没有 .py 文件，已加为项目");
            return;
        }
        py.sort((a, b) -> {
            boolean am = a.name.equals("main.py");
            boolean bm = b.name.equals("main.py");
            if (am != bm) return am ? -1 : 1;
            return a.name.compareToIgnoreCase(b.name);
        });
        // The picked file always gets a tab, even past the cap.
        if (entryUri != null) {
            boolean present = false;
            for (DirectoryActivity.Doc d : py) {
                if (d.uri.toString().equals(entryUri)) { present = true; break; }
            }
            if (!present) {
                Uri entryParsed = Uri.parse(entryUri);
                DirectoryActivity.Doc entry = new DirectoryActivity.Doc(
                        queryDisplayName(entryParsed), entryParsed, "", false, 0);
                py.add(0, entry);
            }
        }
        if (py.size() > 10) {
            List<DirectoryActivity.Doc> capped = new ArrayList<>();
            for (DirectoryActivity.Doc d : py) {
                if (entryUri != null && d.uri.toString().equals(entryUri)) {
                    capped.add(0, d);
                } else if (capped.size() < 10) {
                    capped.add(d);
                }
            }
            py = capped;
        }
        captureActiveTab();
        int entryIndex = -1;
        int opened = 0;
        for (DirectoryActivity.Doc d : py) {
            int idx = openUriTab(d.uri, d.name, tree, projName, false);
            if (idx >= 0) {
                opened++;
                if (entryUri != null && d.uri.toString().equals(entryUri)) {
                    entryIndex = idx;
                } else if (entryIndex < 0 && entryUri == null) {
                    entryIndex = idx;
                }
            }
        }
        if (entryIndex < 0 && opened > 0) {
            entryIndex = findTabByUri(py.get(0).uri);
        }
        if (entryIndex >= 0) {
            activeTab = -1;
            activateTab(entryIndex);
            Ui.notice(this, "已打开项目「" + projName + "」· " + opened + " 个文件");
        }
    }

    /** Clicked one file: open only it (folder stays its project for
     *  imports/run cwd), never every sibling .py as tabs. */
    private void openSingleProjectFile(File entry, File dir) {
        if (entry == null) return;
        openFile(entry, true);
        int idx = findTabByPath(entry.getAbsolutePath());
        if (idx >= 0 && dir != null) {
            tabs.get(idx).projectName = dir.getName();
            if (idx == activeTab) projectName = dir.getName();
        }
    }


    private File mirrorDirFor(String tree) {
        // vc375: hashCode-named mirror dirs collided across
        // SAF trees -- syncMirror deleted and re-mirrored the
        // other project's folder, runs imported wrong files.
        return new File(new File(prefs.projectsDir(), ".external"),
                draftName375(tree).replace(".draft", ""));
    }

    /**
     * Mirror the external folder into app storage so the interpreter gets a
     * real directory (same-folder imports work). Saving still writes the
     * original uri; only running uses the mirror.
     */
    private File syncMirror(String tree) throws Exception {
        Uri treeUriParsed = Uri.parse(tree);
        File dir = mirrorDirFor(tree);
        Io.deleteRecursive(dir);
        dir.mkdirs();
        long[] budget = {20L * 1024 * 1024};
        int[] count = {0};
        syncMirrorDir(treeUriParsed,
                android.provider.DocumentsContract.getTreeDocumentId(treeUriParsed),
                dir, 0, budget, count);
        return dir;
    }

    private void syncMirrorDir(Uri tree, String parentDocId, File destDir,
                               int depth, long[] budget, int[] count) {
        if (depth > 4 || count[0] >= 200 || budget[0] <= 0) return;
        for (DirectoryActivity.Doc d
                : DirectoryActivity.listChildrenOf(this, tree, parentDocId)) {
            if (count[0] >= 200 || budget[0] <= 0) return;
            String safe = Io.sanitizeName(d.name, "file");
            if (d.isDir) {
                if (safe.equals("__pycache__") || safe.startsWith(".")) continue;
                File sub = new File(destDir, safe);
                sub.mkdirs();
                syncMirrorDir(tree, d.documentId, sub, depth + 1, budget, count);
            } else {
                if (d.size > EDITOR_MAX_BYTES) continue;
                File dest = new File(destDir, safe);
                boolean complete = false;
                long written = 0;
                try (InputStream in = getContentResolver().openInputStream(d.uri);
                     OutputStream out = new FileOutputStream(dest)) {
                    if (in == null) {
                        complete = false;
                    } else {
                    byte[] buf = new byte[8192];
                    int n;
                    complete = true;
                    while ((n = in.read(buf)) != -1) {
                        written += n;
                        if (written > EDITOR_MAX_BYTES
                                || written > budget[0]) {
                            // Never leave a truncated mirror file
                            // for the interpreter to run.
                            complete = false;
                            break;
                        }
                        out.write(buf, 0, n);
                    }
                    }
                } catch (Exception ignored) {
                    complete = false;
                }
                if (complete) {
                    budget[0] -= written;
                    count[0]++;
                } else {
                    dest.delete();
                }
            }
        }
    }

    // ---------- Run / share / snippets ----------

    private boolean untitledFallbackOnce;

    private boolean hasAllFilesAccess() {
        return android.os.Build.VERSION.SDK_INT >= 30
                && Environment.isExternalStorageManager();
    }

    private void showStorageGuide() {
        Ui.showDialog(this, "产物保存位置",
                "新建文件没有项目路径，运行产物（保存的图片、文件等）默认放到内部存储根目录 /storage/emulated/0/，方便查找。这需要「所有文件访问」权限，授权一次即可。",
                null, new String[]{"用应用目录", "去授权"}, null,
                new Ui.DialogButton[]{
                        () -> {
                            prefs.setStorageGuideShown();
                            untitledFallbackOnce = true;
                            runCurrent(pendingDebug);
                        },
                        () -> {
                            prefs.setStorageGuideShown();
                            try {
                                Intent i = new Intent(
                                        "android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION",
                                        android.net.Uri.parse("package:" + getPackageName()));
                                startActivity(i);
                                Ui.notice(this, "授权后回来再点运行，产物就会落到内部存储根目录");
                            } catch (Exception e) {
                                try {
                                    startActivity(new Intent(
                                            "android.settings.MANAGE_ALL_FILES_ACCESS_PERMISSION"));
                                } catch (Exception ignored) {
                                    Ui.notice(this, "打不开授权页，可在系统设置里给 PyNova 开所有文件访问");
                                }
                            }
                        }});
    }

    private void runCurrent() {
        runCurrent(false);
    }

    /**
     * Run or debug the active file. Project root is the workDir and
     * default cwd, and PYTHONPATH carries project root + script dir,
     * so `import helper` / `import pkg.mod` from the same project
     * resolve (runner.py inserts workDir/cwd at sys.path front).
     * Run config (argv/stdin/env/cwd) and breakpoints travel as
     * ConsoleActivity extras.
     */
    private void runCurrent(boolean debug) {
        pendingDebug = debug;
        // Runner serves one client: no pending jedi headless run may
        // race the console session being started.
        jediGen++;
        if (jediTask != null) ui.removeCallbacks(jediTask);
        writeAiContext();
        flushDraftsNow();
        if (treeUri != null && fileUri != null) {
            // External project file: save back to the original uri, then
            // mirror the folder and run inside the mirror directory
            // (mirror root = project root).
            if (isDirty() && !saveCurrent(false)) return;
            final String tree = treeUri;
            final String entryName = Io.sanitizeName(displayName, "main.py");
            final String content = sharedSnapshot();
            final String bps = debug ? breakpointsExtra(null) : "";
            final JSONObject cfg = loadRunConfig();
            Ui.notice(this, "正在准备外部项目…");
            new Thread(() -> {
                try {
                    File dir = syncMirror(tree);
                    File runFile = new File(dir, entryName);
                    Io.write(runFile, content);
                    ui.post(() -> launchConsole(runFile, dir, dir,
                            debug, bps, cfg));
                } catch (Exception e) {
                    ui.post(() -> Ui.notice(this, "运行准备失败：" + e.getMessage()));
                }
            }).start();
            return;
        }
        File runFile;
        File projectRoot;
        if (filePath != null) {
            if (isDirty() && !saveCurrent(false)) {
                Ui.notice(this, "保存失败，已取消运行");
                return;
            }
            runFile = new File(filePath);
            projectRoot = projectRootDir();
            if (projectRoot == null) {
                File parent = runFile.getParentFile();
                projectRoot = parent != null ? parent : prefs.projectsDir();
            }
        } else {
            if (fileUri != null && isDirty() && !saveCurrent(false)) return;
            // Untitled (no project path): outputs go to the internal
            // storage root /storage/emulated/0/ so saved images and
            // files are easy to find. That needs all-files access;
            // guide once, fall back to the app directory if declined.
            boolean untitled = fileUri == null;
            if (untitled && !hasAllFilesAccess()
                    && !prefs.storageGuideShown() && !untitledFallbackOnce) {
                showStorageGuide();
                return;
            }
            File dir = tempRunDirCleaned();
            runFile = new File(dir, Io.sanitizeName(displayName, "main.py"));
            try {
                Io.write(runFile, sharedSnapshot());
            } catch (Exception e) {
                Ui.notice(this, "运行准备失败：" + e.getMessage());
                return;
            }
            if (untitled && hasAllFilesAccess()) {
                projectRoot = Environment.getExternalStorageDirectory();
            } else {
                projectRoot = dir;
                if (untitled && !untitledFallbackOnce) {
                    Ui.notice(this, "未授权所有文件访问，产物保存在应用目录");
                }
            }
            untitledFallbackOnce = false;
        }
        launchConsole(runFile, projectRoot, projectRoot, debug,
                debug ? breakpointsExtra(projectRoot) : "", loadRunConfig());
    }

    /**
     * Console intent with run-config + debugger extras. workDir is
     * the project root; cwd defaults to the project root unless the
     * run config overrides it (relative = under project root).
     */
    private void launchConsole(File runFile, File workDir, File projectRoot,
                               boolean debug, String bps, JSONObject cfg) {
        Intent intent = new Intent(this, ConsoleActivity.class);
        intent.putExtra("mode", "run");
        if (runFile != null) {
            intent.putExtra("path", runFile.getAbsolutePath());
            String snapLabel = TempFiles.labelFor(runFile.getAbsolutePath());
            if (!snapLabel.isEmpty()) {
                intent.putExtra("snapshotLabel", snapLabel);
            }
        }
        intent.putExtra("workDir", workDir.getAbsolutePath());
        intent.putExtra("debug", debug);
        intent.putExtra("breakpoints", bps == null ? "" : bps);
        if (cfg != null) {
            intent.putStringArrayListExtra("argv",
                    ConsoleActivity.splitArgv(cfg.optString("argv", "")));
            intent.putExtra("stdin", cfg.optString("stdin", ""));
            intent.putExtra("env", envJson(cfg.optString("env", ""),
                    projectRoot, runFile));
            String cwd = cfg.optString("cwd", "").trim();
            File cwdFile = cwd.isEmpty() ? projectRoot
                    : new File(cwd).isAbsolute() ? new File(cwd)
                    : new File(projectRoot, cwd);
            intent.putExtra("cwd", cwdFile.getAbsolutePath());
        }
        startActivityForResult(intent, REQ_CONSOLE);
    }

    private void launchConsole(String mode, File runFile, File workDir) {
        Intent intent = new Intent(this, ConsoleActivity.class);
        intent.putExtra("mode", mode);
        if (runFile != null) {
            intent.putExtra("path", runFile.getAbsolutePath());
            String snapLabel = TempFiles.labelFor(runFile.getAbsolutePath());
            if (!snapLabel.isEmpty()) {
                intent.putExtra("snapshotLabel", snapLabel);
            }
        }
        intent.putExtra("workDir", workDir.getAbsolutePath());
        if ("repl".equals(mode)) {
            intent.putExtra("cwd", workDir.getAbsolutePath());
            intent.putExtra("env", envJson("", workDir, runFile));
        }
        startActivityForResult(intent, REQ_CONSOLE);
    }

    /** KEY=VAL lines -> JSON object; PYTHONPATH gets project root +
     *  script dir prepended so same-project imports resolve. */
    private String envJson(String envText, File projectRoot, File runFile) {
        JSONObject env = new JSONObject();
        try {
            if (envText != null) {
                for (String raw : envText.split("\n")) {
                    String line = raw.trim();
                    int eq = line.indexOf('=');
                    if (eq <= 0 || line.startsWith("#")) continue;
                    env.put(line.substring(0, eq).trim(),
                            line.substring(eq + 1));
                }
            }
            StringBuilder path = new StringBuilder();
            if (projectRoot != null) path.append(projectRoot.getAbsolutePath());
            File scriptDir = runFile != null ? runFile.getParentFile() : null;
            if (scriptDir != null && (projectRoot == null
                    || !scriptDir.getAbsolutePath()
                            .equals(projectRoot.getAbsolutePath()))) {
                if (path.length() > 0) path.append(':');
                path.append(scriptDir.getAbsolutePath());
            }
            String userPath = env.optString("PYTHONPATH", "");
            if (!userPath.isEmpty()) {
                if (path.length() > 0) path.append(':');
                path.append(userPath);
            }
            if (path.length() > 0) env.put("PYTHONPATH", path.toString());
        } catch (Exception ignored) {
        }
        return env.toString();
    }

    private void openRepl() {
        writeAiContext();
        if (treeUri != null) {
            final String tree = treeUri;
            new Thread(() -> {
                try {
                    File dir = syncMirror(tree);
                    ui.post(() -> launchConsole("repl", null, dir));
                } catch (Exception e) {
                    ui.post(() -> launchConsole("repl", null, prefs.projectsDir()));
                }
            }).start();
            return;
        }
        String workDir = hasAllFilesAccess()
                ? Environment.getExternalStorageDirectory().getAbsolutePath()
                : prefs.projectsDir().getAbsolutePath();
        File root = projectRootDir();
        if (root != null) workDir = root.getAbsolutePath();
        Intent intent = new Intent(this, ConsoleActivity.class);
        intent.putExtra("mode", "repl");
        intent.putExtra("workDir", workDir);
        intent.putExtra("cwd", workDir);
        intent.putExtra("env", envJson("", new File(workDir), null));
        startActivity(intent);
    }

    /**
     * Identity of the current .py file for its specific AI-session
     * key: device+inode for a real file (same-named files differ,
     * rename keeps it), else SAF uri, else the unsaved tab's own
     * aiId. Never the file name.
     */
    private String aiFileKey() {
        if (filePath != null) return AiStore.identityForPath(filePath);
        if (fileUri != null) return "uri:" + fileUri;
        if (activeTab >= 0 && activeTab < tabs.size()) {
            Tab t = tabs.get(activeTab);
            if (t.aiId == null || t.aiId.isEmpty()) {
                t.aiId = java.util.UUID.randomUUID().toString();
            }
            return "unsaved:" + t.aiId;
        }
        if (fallbackAiId == null) {
            fallbackAiId = java.util.UUID.randomUUID().toString();
        }
        return "unsaved:" + fallbackAiId;
    }

    private String fallbackAiId;

    /** After save-as / first save the file identity changes; carry
     *  its specific key (and AI conversation) to the new identity. */
    private void migrateAiFileIdentity(String oldIdentity) {
        try {
            new AiStore(this).migrateFileIdentity(oldIdentity, aiFileKey());
        } catch (Exception ignored) {
        }
    }

    private void putAiFileExtras(Intent intent) {
        intent.putExtra("aiFileKey", aiFileKey());
        intent.putExtra("aiFileName", displayName);
    }

    private boolean leavingToAi;

    /** Hide FABs and close the drawer instantly so nothing floats
     *  over the AI page transition; snapshot writes in background. */
    private void prepareLeaveToAi() {
        leavingToAi = true;
        if (runFab != null) { runFab.animate().cancel(); runFab.setVisibility(View.GONE); }
        if (fabToolsBtn != null) { fabToolsBtn.animate().cancel(); fabToolsBtn.setVisibility(View.GONE); }
        if (!wideRail) {
            drawerOpen = false;
            if (drawerPanel != null) { drawerPanel.animate().cancel(); drawerPanel.setVisibility(View.GONE); }
        }
        if (drawerScrim != null) { drawerScrim.animate().cancel(); drawerScrim.setVisibility(View.GONE); }
        setSidePanel(null);
        if (runFab != null) runFab.setVisibility(View.GONE);
        if (fabToolsBtn != null) fabToolsBtn.setVisibility(View.GONE);
    }

    private void askAi(String prompt) {
        prepareLeaveToAi();
        writeAiContextAsync();
        Intent intent = new Intent(this, AiActivity.class);
        intent.putExtra("prompt", prompt);
        putAiFileExtras(intent);
        startActivity(intent);
    }

    /** Drawer AI entry always lands in the one main conversation,
     *  regardless of which file is open. */
    private void openMainAiChat() {
        prepareLeaveToAi();
        writeAiContextAsync();
        Intent intent = new Intent(this, AiActivity.class);
        intent.putExtra("aiMain", true);
        startActivity(intent);
    }

    // ---------- AI context snapshot / pending insert / external reload ----------

    private int lastExternalWarnHash;
    private String lastDiskSig;

    /**
     * Snapshot for the built-in AI tools (filesDir/ai_context.json):
     * current file + code + selection + open tabs + project file list.
     * Merged into the shared document so console fields survive.
     * Called on pause, before opening AI chat and before running.
     */
    private void writeAiContext() {
        if (editor == null || prefs == null) return;
        captureActiveTab();
        writeAiContextInternal(sharedSnapshot(),
                editor.getSelectionStart(), selectedText());
    }

    // Single-flight coalescing for writeAiContextAsync: rapid
    // onResume / AI-entry calls used to each spawn a thread
    // doing a project walk + snapshot write in parallel
    // (perf audit P1-7). Only the newest queued snapshot runs.
    private final Object aiCtxLock = new Object();
    private boolean aiCtxRunning;
    private Runnable aiCtxPending;

    /** Capture on UI thread, do the file/JSON work off it: opening
     *  AI chat must not jank on snapshot IO + project walk. */
    private void writeAiContextAsync() {
        if (editor == null || prefs == null) return;
        captureActiveTab();
        // captureActiveTab already took the shared snapshot;
        // copying the whole buffer again here ran on every
        // onResume / AI entry (perf audit P0-2 remainder).
        final String code = sharedSnapshot();
        final int sel = editor.getSelectionStart();
        final String selection = selectedText();
        Runnable job = () -> writeAiContextInternal(code, sel, selection);
        synchronized (aiCtxLock) {
            if (aiCtxRunning) {
                aiCtxPending = job;
                return;
            }
            aiCtxRunning = true;
        }
        new Thread(() -> {
            Runnable cur = job;
            while (cur != null) {
                try {
                    cur.run();
                } catch (Throwable ignored) {
                    // Never leave aiCtxRunning stuck true.
                }
                synchronized (aiCtxLock) {
                    cur = aiCtxPending;
                    aiCtxPending = null;
                    if (cur == null) aiCtxRunning = false;
                }
            }
        }, "ai-context").start();
    }

    private void writeAiContextInternal(String code, int selStart,
                                        String selection) {
        try {
            int cursor = Math.max(0, Math.min(selStart, code.length()));
            int cursorLine = 1;
            for (int i = 0; i < cursor; i++) {
                if (code.charAt(i) == '\n') cursorLine++;
            }
            File projectRoot = projectRootDir();
            JSONObject root = new JSONObject();
            root.put("currentFile", displayName);
            boolean unsaved = filePath == null && fileUri == null;
            root.put("unsaved", unsaved);
            root.put("dirty", isDirty());
            // Guarantee currentPath/currentUri are both non-empty
            // whenever a file is open, so tools can always read /
            // write by path or uri:
            // - saved internal file: uri is its file:// form;
            // - SAF-only file: path is a snapshot copy of the
            //   current code (currentPathIsSnapshot), uri original;
            // - unsaved tab: the code is written to a temp snapshot
            //   file, path/uri both point at it, unsaved=true.
            // The snapshot copy is refreshed on every context write
            // and cleaned with the other temp run files.
            String snapPath = filePath != null ? filePath : "";
            String snapUri = fileUri != null ? fileUri.toString() : "";
            boolean pathIsSnapshot = false;
            if (snapPath.isEmpty()) {
                String key = aiFileKey();
                String tag = Integer.toHexString(key.hashCode());
                File copy = new File(tempRunDirCleaned(),
                        "快照-" + tag + "-"
                                + Io.sanitizeName(displayName, "main.py"));
                Io.write(copy, code);
                snapPath = copy.getAbsolutePath();
                pathIsSnapshot = true;
                if (snapUri.isEmpty()) {
                    snapUri = Uri.fromFile(copy).toString();
                }
            } else if (snapUri.isEmpty()) {
                snapUri = Uri.fromFile(new File(snapPath)).toString();
            }
            root.put("currentPath", snapPath);
            root.put("currentUri", snapUri);
            root.put("currentPathIsSnapshot", pathIsSnapshot);
            root.put("currentPathLabel", pathIsSnapshot
                    ? "运行快照（临时副本）" : "原文件");
            // No project open (and not an external SAF project):
            // tools run in 默认项目, so say so in the snapshot.
            if (projectRoot == null && treeUri == null) {
                File def = new File(prefs.projectsDir(), "默认项目");
                if (!def.exists()) def.mkdirs();
                if (def.isDirectory()) projectRoot = def;
            }
            root.put("projectName", treeUri != null
                    ? (projectName != null ? projectName : "")
                    : (projectRoot != null ? projectRoot.getName() : ""));
            root.put("projectDir", projectRoot != null
                    ? projectRoot.getAbsolutePath() : "");
            root.put("treeUri", treeUri != null ? treeUri : "");
            AiContextSnapshotWriter.putCodeFields(root, code);
            root.put("selection",
                    AiContextSnapshotWriter.head(selection, 20000));
            root.put("cursorLine", cursorLine);
            root.put("cursorOffset", cursor);
            JSONArray openFiles = new JSONArray();
            for (int i = 0; i < tabs.size(); i++) {
                Tab t = tabs.get(i);
                if (i == activeTab) {
                    openFiles.put(fileEntry(t.displayName, snapPath, snapUri));
                } else {
                    openFiles.put(fileEntry(t.displayName,
                            t.filePath != null ? t.filePath : "",
                            t.fileUri != null ? t.fileUri.toString()
                                    : (t.filePath != null
                                            ? Uri.fromFile(new File(t.filePath))
                                                    .toString()
                                            : "")));
                }
            }
            root.put("openFiles", openFiles);
            JSONArray projectFiles = new JSONArray();
            if (treeUri != null) {
                Uri tree = Uri.parse(treeUri);
                collectExternalFiles(tree,
                        android.provider.DocumentsContract.getTreeDocumentId(tree),
                        "", 0, projectFiles, new int[]{60});
            } else if (projectRoot != null) {
                collectInternalFiles(projectRoot, 0, projectFiles);
            }
            root.put("projectFiles", projectFiles);
            AiContextSnapshotWriter.merge(this, root);
        } catch (Exception ignored) {
        }
    }

    private JSONObject fileEntry(String name, String path, String uri) {
        JSONObject entry = new JSONObject();
        try {
            entry.put("name", name != null ? name : "");
            entry.put("path", path != null ? path : "");
            entry.put("uri", uri != null ? uri : "");
        } catch (Exception ignored) {
        }
        return entry;
    }

    /** Internal project root: first folder under projectsDir, else parent. */
    private File projectRootDir() {
        if (filePath == null) return null;
        File parent = new File(filePath).getParentFile();
        if (parent == null) return null;
        String projectsPath = prefs.projectsDir().getAbsolutePath();
        String parentPath = parent.getAbsolutePath();
        if (parentPath.startsWith(projectsPath + File.separator)) {
            String rest = parentPath.substring(projectsPath.length() + 1);
            int slash = rest.indexOf(File.separator);
            String first = slash >= 0 ? rest.substring(0, slash) : rest;
            if (!first.isEmpty()) return new File(prefs.projectsDir(), first);
        }
        return parent;
    }

    private void collectInternalFiles(File dir, int depth, JSONArray out) {
        if (depth > 4 || out.length() >= 200) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        // Stat once per child (307 hot-path10): the sort
        // comparator called isDirectory() (a stat syscall)
        // up to four times per comparison on every AI
        // context snapshot, and the loop stat'ed each child
        // again. Index sort with the original index as
        // tie-break reproduces the stable sort order.
        int kidCountH10 = kids.length;
        boolean[] kidDirH10 = new boolean[kidCountH10];
        String[] kidNameH10 = new String[kidCountH10];
        Integer[] kidOrderH10 = new Integer[kidCountH10];
        for (int i = 0; i < kidCountH10; i++) {
            kidDirH10[i] = kids[i].isDirectory();
            kidNameH10[i] = kids[i].getName();
            kidOrderH10[i] = i;
        }
        Arrays.sort(kidOrderH10, (a, b) -> {
            if (kidDirH10[a] != kidDirH10[b]) {
                return kidDirH10[a] ? -1 : 1;
            }
            int cmpH10 = kidNameH10[a]
                    .compareToIgnoreCase(kidNameH10[b]);
            return cmpH10 != 0 ? cmpH10 : Integer.compare(a, b);
        });
        for (int idxH10 : kidOrderH10) {
            if (out.length() >= 200) return;
            File kid = kids[idxH10];
            String name = kidNameH10[idxH10];
            if (kidDirH10[idxH10]) {
                JSONObject dirEntry = fileEntry(name + "/", kid.getAbsolutePath(), "");
                try { dirEntry.put("isDir", true); } catch (Exception ignored) {}
                out.put(dirEntry);
                // __pycache__/.git are listed as directories but not
                // descended into (generated/VCS internals).
                if (name.equals(".git") || name.equals("__pycache__")) continue;
                collectInternalFiles(kid, depth + 1, out);
            } else {
                out.put(fileEntry(name, kid.getAbsolutePath(), ""));
            }
        }
    }

    private void collectExternalFiles(Uri tree, String parentDocId, String prefix,
                                      int depth, JSONArray out, int[] dirsLeft) {
        if (depth > 4 || out.length() >= 200 || dirsLeft[0] <= 0) return;
        dirsLeft[0]--;
        for (DirectoryActivity.Doc d
                : DirectoryActivity.listChildrenOf(this, tree, parentDocId)) {
            if (out.length() >= 200) return;
            if (d.isDir) {
                JSONObject dirEntry = fileEntry(d.name + "/",
                        prefix + d.name + "/", d.uri.toString());
                try { dirEntry.put("isDir", true); } catch (Exception ignored) {}
                out.put(dirEntry);
                if (d.name.equals(".git") || d.name.equals("__pycache__")) continue;
                collectExternalFiles(tree, d.documentId, prefix + d.name + "/",
                        depth + 1, out, dirsLeft);
            } else {
                out.put(fileEntry(d.name, prefix + d.name, d.uri.toString()));
            }
        }
    }

    /** SAF metadata signature (size + last-modified), or null
     *  when the provider does not expose both. Lets the
     *  external-change check skip the whole-file read on
     *  every onResume, same as the mtime+length check the
     *  plain-file branch already does (perf audit P0-3).
     *  Null always falls back to reading, never to skipping. */
    private String safDiskSig(Uri uri) {
        try (Cursor c = getContentResolver().query(uri,
                new String[]{OpenableColumns.SIZE,
                        android.provider.DocumentsContract.Document
                                .COLUMN_LAST_MODIFIED},
                null, null, null)) {
            if (c == null || !c.moveToFirst()) return null;
            int sizeCol = c.getColumnIndex(OpenableColumns.SIZE);
            int modCol = c.getColumnIndex(
                    android.provider.DocumentsContract.Document
                            .COLUMN_LAST_MODIFIED);
            if (sizeCol < 0 || modCol < 0
                    || c.isNull(sizeCol) || c.isNull(modCol)) {
                return null;
            }
            long size = c.getLong(sizeCol);
            long modified = c.getLong(modCol);
            if (size < 0 || modified <= 0) return null;
            if (size > EDITOR_MAX_BYTES) return "oversize";
            return uri + "|" + modified + "|" + size;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * If the current file changed on disk (AI write_file) and the editor
     * is clean, reload it. A dirty editor is never overwritten; the user
     * is warned once per distinct on-disk version instead.
     */
    private void reloadIfExternallyChanged() {
        if (editor == null) return;
        String disk = null;
        try {
            if (filePath != null) {
                File f = new File(filePath);
                if (!f.isFile() || f.length() > EDITOR_MAX_BYTES) return;
                String sig = filePath + "|" + f.lastModified() + "|" + f.length();
                if (sig.equals(lastDiskSig)) return;
                disk = readEditorText(f);
                lastDiskSig = sig;
            } else if (fileUri != null) {
                // Metadata first: unchanged size+mtime means the
                // whole-file SAF read (ContentResolver IPC +
                // up to 2MB) can be skipped on this resume.
                String sig = safDiskSig(fileUri);
                if ("oversize".equals(sig)) return;
                if (sig != null && sig.equals(lastDiskSig)) return;
                try (InputStream in = getContentResolver().openInputStream(fileUri)) {
                    if (in == null) return;
                    // Capped while streaming: an oversize external
                    // write must not be buffered whole first.
                    // readEditorText throws past the cap, caught
                    // below as "no reload" (editor untouched).
                    disk = readEditorText(in);
                }
                // Only remember the signature after a successful
                // read, so a failed read retries next resume.
                if (sig != null) lastDiskSig = sig;
            } else {
                return;
            }
        } catch (Exception e) {
            return;
        }
        if (disk == null || disk.equals(savedContent)) return;
        if (disk.isEmpty() && !savedContent.isEmpty() && !isDirty()) {
            // External empty write must not wipe the editor either.
            Ui.notice(this, "文件在磁盘上被清空，未覆盖编辑器内容");
            return;
        }
        if (isDirty()) {
            int hash = disk.hashCode()
                    ^ (filePath != null ? filePath.hashCode()
                            : String.valueOf(fileUri).hashCode());
            if (hash != lastExternalWarnHash) {
                lastExternalWarnHash = hash;
                Ui.notice(this, "文件已被 AI 修改，但你有未保存修改，未覆盖");
            }
            return;
        }
        int selStart = Math.max(0, Math.min(editor.getSelectionStart(), disk.length()));
        int selEnd = Math.max(selStart, Math.min(editor.getSelectionEnd(), disk.length()));
        pushUndoSnapshot();
        applyingEdit = true;
        loadingFile = true;
        try {
            editor.setText(disk);
        } finally {
            applyingEdit = false;
            loadingFile = false;
        }
        savedContent = disk;
        lastExternalWarnHash = 0;
        editor.setSelection(selStart, selEnd);
        deleteActiveDraft375();
        captureActiveTab();
        persistTabs();
        hideCompletion();
        updateTitle();
        renderTabs();
        updateGutter();
        scheduleHighlight();
        scheduleAnalysis();
        writeAiContext();
        Ui.notice(this, "文件已被 AI 修改，已重新加载");
    }

    /** Wrap inserted code onto its own lines: newline before/after
     *  when the surrounding text is not already at a line boundary,
     *  so inserted code never splices into / truncates existing code. */
    private String wrapInsert(String code, int start, int end) {
        // Only the two boundary chars are read (303
        // hot-path6); the old body copied the whole buffer.
        CharSequence text = editor.getText();
        String body = code.replace("\r\n", "\n");
        while (body.endsWith("\n")) body = body.substring(0, body.length() - 1);
        StringBuilder out = new StringBuilder();
        if (start > 0 && text.charAt(start - 1) != '\n') out.append('\n');
        out.append(body);
        if (end < text.length() && text.charAt(end) != '\n') out.append('\n');
        else if (end < text.length()) out.append('\n');
        return out.toString();
    }

    private void finishInsert(int start, int insertLength) {
        int cursor = start + insertLength;
        // Cursor at the end of the inserted code (before a trailing
        // wrap newline), horizontal scroll back to zero so nothing
        // looks truncated or shifted.
        CharSequence text = editor.getText();
        if (cursor > start && cursor <= text.length()
                && text.charAt(cursor - 1) == '\n') cursor--;
        editor.setSelection(Math.max(0, Math.min(cursor, text.length())));
        editor.requestFocus();
        afterEdit();
        stabilizeEditorLayout(start);
        editor.post(() -> editor.scrollTo(0, editor.getScrollY()));
    }

    /** AI edited the current (possibly unsaved / dirty) editor tab:
     *  apply the whole new content directly so the editor syncs
     *  immediately without reopening the file. */
    private void consumePendingReplace() {
        if (editor == null) return;
        File pending = new File(getFilesDir(), "pending_replace.json");
        if (!pending.isFile()) return;
        String raw;
        try (InputStream in = new java.io.FileInputStream(pending)) {
            // JSON escaping inflates content; cap well above the
            // editor char cap but still bounded.
            raw = readCappedText(in, 16L * 1024 * 1024);
        } catch (Exception e) {
            pending.delete();
            Ui.notice(this, "AI 修改内容太大，未应用到编辑器（未截断）");
            return;
        }
        pending.delete();
        try {
            JSONObject o = new JSONObject(raw);
            String name = o.optString("name", "");
            String newContent = o.optString("newContent", "");
            if (newContent.length() > EDITOR_MAX_CHARS) {
                Ui.notice(this, "AI 修改后的内容超过编辑器上限（"
                        + (EDITOR_MAX_CHARS / 1024 / 1024)
                        + "MB），未应用到编辑器（未截断）");
                return;
            }
            boolean mine = name.isEmpty() || name.equals(displayName)
                    || (filePath == null && fileUri == null);
            if (!mine) {
                // Another open tab: update its stored content.
                for (Tab t : tabs) {
                    if (name.equals(t.displayName)) {
                        materializeTab(t);
                        t.content = newContent;
                        persistTabs();
                        renderTabs();
                        Ui.notice(this, "AI 已修改 " + name);
                        return;
                    }
                }
                Ui.notice(this, "AI 修改的 " + name + " 不在打开的标签里，未应用");
                return;
            }
            if (newContent.equals(sharedSnapshot())) return;
            int sel = Math.max(0, Math.min(editor.getSelectionStart(),
                    newContent.length()));
            pushUndoSnapshot();
            applyingEdit = true;
            loadingFile = true;
            try {
                editor.setText(newContent);
            } finally {
                applyingEdit = false;
                loadingFile = false;
            }
            editor.setSelection(sel);
            editor.requestFocus();
            hideCompletion();
            captureActiveTab();
            persistTabs();
            updateTitle();
            renderTabs();
            updateGutter();
            scheduleHighlight();
            scheduleAnalysis();
            writeAiContext();
            editor.post(() -> editor.scrollTo(0, editor.getScrollY()));
            Ui.notice(this, "AI 已修改当前文件，编辑器已同步");
        } catch (Exception e) {
            Ui.notice(this, "AI 修改应用失败：" + e.getMessage());
        }
    }

    /** Insert AI-queued code (filesDir/pending_insert.txt) at the cursor. */
    private void consumePendingInsert() {
        if (editor == null) return;
        File pending = new File(getFilesDir(), "pending_insert.txt");
        if (!pending.isFile()) return;
        String text;
        try (InputStream in = new java.io.FileInputStream(pending)) {
            text = readCappedText(in, EDITOR_DRAFT_MAX_BYTES);
        } catch (Exception e) {
            pending.delete();
            Ui.notice(this, "AI 插入内容太大，已整段拒绝，未截断");
            return;
        }
        // Delete before inserting so a recreation cannot insert twice.
        pending.delete();
        if (text.isEmpty()) return;
        int start = Math.max(0, editor.getSelectionStart());
        int end = Math.max(start, editor.getSelectionEnd());
        String insert = wrapInsert(text, start, end);
        if (editorInsertTooLarge(editor.getText().length()
                - (end - start) + insert.length())) return;
        pushUndoSnapshot();
        applyingEdit = true;
        try {
            editor.getText().replace(start, end, insert);
        } finally {
            applyingEdit = false;
        }
        finishInsert(start, insert.length());
        flashRange(start, Math.min(editor.getText().length(),
                start + insert.length()));
        Ui.notice(this, "已插入 AI 生成的代码");
    }

    /** replace_selection tool: replace selection, no-op if none. */
    private void consumePendingReplaceSelection() {
        if (editor == null) return;
        File pending = new File(getFilesDir(),
                "pending_replace_selection.txt");
        if (!pending.isFile()) return;
        String text;
        try (InputStream in = new java.io.FileInputStream(pending)) {
            text = readCappedText(in, EDITOR_DRAFT_MAX_BYTES);
        } catch (Exception e) {
            pending.delete();
            Ui.notice(this, "AI 替换内容太大，已整段拒绝，未截断");
            return;
        }
        pending.delete();
        int start = Math.max(0, editor.getSelectionStart());
        int end = Math.max(start, editor.getSelectionEnd());
        if (end <= start) {
            Ui.notice(this, "没有选区，未替换");
            return;
        }
        if (editorInsertTooLarge(editor.getText().length()
                - (end - start) + text.length())) return;
        pushUndoSnapshot();
        applyingEdit = true;
        try {
            editor.getText().replace(start, end, text);
        } finally {
            applyingEdit = false;
        }
        finishInsert(start, text.length());
        Ui.notice(this, "已替换选区");
    }

    /** AI line reference: jump to the line and flash it. */
    private void consumePendingGoto() {
        if (editor == null) return;
        File pending = new File(getFilesDir(), "pending_goto.txt");
        if (!pending.isFile()) return;
        String text;
        try (InputStream in = new java.io.FileInputStream(pending)) {
            text = readCappedText(in, 1024).trim();
        } catch (Exception e) {
            pending.delete();
            return;
        }
        pending.delete();
        try {
            int line = Integer.parseInt(text);
            if (line > 0) {
                gotoLine(line);
                Ui.notice(this, "已跳转到第 " + line + " 行");
            }
        } catch (Exception ignored) {}
    }

    private java.util.List<Ui.MenuItem> aiMenuItems() {
        String selected = selectedText();
        String code = sharedSnapshot();
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_bulb, "解释代码",
                selected.isEmpty() ? "解释整个文件" : "解释选中部分", () -> askAi(
                        "解释这段 Python 代码：\n```python\n"
                                + (selected.isEmpty() ? code : selected) + "\n```")));
        items.add(new Ui.MenuItem(R.drawable.ic_edit, "修改代码",
                "输入需求，AI 直接改当前文件", () -> Ui.showInputDialog(this, "修改代码",
                        "如：把循环改成列表推导式，并加上输入校验", "", "发送",
                        value -> value == null || value.trim().isEmpty()
                                ? "需求不能为空" : null, value -> {
                            if (value == null || value.trim().isEmpty()) return;
                            askAi("请按我的需求直接修改当前文件 " + displayName
                                    + "，用 propose_edit 写入，不要只把代码贴在回复里。"
                                    + "\n我的需求：" + value.trim()
                                    + "\n当前代码：\n```python\n" + code + "\n```");
                        })));
        items.add(new Ui.MenuItem(R.drawable.ic_sparkle, "生成代码",
                "描述需求，打开 AI 生成（不自动复制回来）", () -> Ui.showInputDialog(this, "生成代码",
                        "如：写一个爬取网页标题的脚本", "", "生成",
                        value -> value == null || value.trim().isEmpty()
                                ? "需求不能为空" : null,
                        value -> askAi("用 Python " + BuildConfig.PY_VERSION + " 写代码：" + value
                                + "\n只给完整可运行代码和简短说明。"))));
        return items;
    }


    private void showSnippets(View anchor) {
        startActivityForResult(new Intent(this, SnippetsActivity.class), REQ_SNIPPETS);
    }

    /** Insert library code at the cursor, indenting to the current line. */
    private void insertSnippet(String code) {
        if (code == null || code.isEmpty()) return;
        finishComposing();
        int start = Math.max(0, editor.getSelectionStart());
        int end = Math.max(start, editor.getSelectionEnd());
        // Indent scan in place (303 hot-path6).
        CharSequence text = editor.getText();
        // Exactly lastIndexOf('\n', max(0, start - 1)) + 1,
        // including its start==0-on-a-leading-newline quirk.
        int lineStart = start;
        if (start == 0) {
            lineStart = text.length() > 0
                    && text.charAt(0) == '\n' ? 1 : 0;
        } else {
            while (lineStart > 0
                    && text.charAt(lineStart - 1) != '\n') {
                lineStart--;
            }
        }
        StringBuilder indent = new StringBuilder();
        for (int i = lineStart; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ' ' || c == '\t') indent.append(c);
            else break;
        }
        String[] lines = code.split("\n", -1);
        StringBuilder out = new StringBuilder();
        int cursorMark = -1; // "$0" in a snippet = where the cursor lands
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                out.append('\n');
                if (!lines[i].isEmpty()) out.append(indent);
            }
            int mark = lines[i].indexOf("$0");
            if (mark >= 0) {
                cursorMark = out.length() + mark;
                lines[i] = lines[i].substring(0, mark) + lines[i].substring(mark + 2);
            }
            out.append(lines[i]);
        }
        String insert = wrapInsert(out.toString(), start, end);
        if (cursorMark >= 0 && insert.startsWith("\n")) cursorMark++;
        if (insert.equals(editor.getText().subSequence(start, end).toString())) return;
        if (editorInsertTooLarge(editor.getText().length()
                - (end - start) + insert.length())) return;
        pushUndoSnapshot();
        applyingEdit = true;
        try {
            editor.getText().replace(start, end, insert);
        } finally {
            applyingEdit = false;
        }
        finishInsert(start, insert.length());
        if (cursorMark >= 0) {
            int at = Math.max(0, Math.min(start + cursorMark,
                    editor.getText().length()));
            editor.setSelection(at);
            editor.requestFocus();
        }
    }

    // ---------- Find / replace ----------

    private TextView findOptionChip(String label, String desc,
            boolean on, java.util.function.Consumer<Boolean> save) {
        TextView chip = Ui.text(this, label, 13,
                on ? Ui.BLUE_DARK : Ui.MUTED, on);
        chip.setGravity(Gravity.CENTER);
        chip.setMinWidth(Ui.dp(this, 44));
        chip.setMinHeight(Ui.dp(this, 44));
        chip.setPadding(Ui.dp(this, 6), Ui.dp(this, 8),
                Ui.dp(this, 6), Ui.dp(this, 8));
        chip.setContentDescription(desc);
        chip.setClickable(true);
        Ui.addRipple(chip, 8);
        final boolean[] state = {on};
        chip.setOnClickListener(v -> {
            state[0] = !state[0];
            save.accept(state[0]);
            chip.setTextColor(state[0] ? Ui.BLUE_DARK : Ui.MUTED);
            updateFindCount();
        });
        return chip;
    }

    private java.util.regex.Pattern findPattern(String needle) {
        String key = needle + "\0" + prefs.findCase();
        if (!key.equals(findPatKey)) {
            findPatKey = key;
            try {
                // vc372: ^/$ anchor at line starts/ends like
                // every editor find; without MULTILINE they
                // only matched the file start/end.
                findPat = java.util.regex.Pattern.compile(needle,
                        java.util.regex.Pattern.MULTILINE
                                | (prefs.findCase() ? 0
                                : java.util.regex.Pattern.CASE_INSENSITIVE
                                        | java.util.regex.Pattern.UNICODE_CASE));
            } catch (Exception e) {
                findPat = null;
            }
        }
        return findPat;
    }

    /** CharSequence that aborts catastrophic regex backtracking. */
    private static final class DeadlineText implements CharSequence {
        private final String text;
        private final long deadline;
        DeadlineText(String text, long ms) {
            this.text = text;
            this.deadline = System.nanoTime() + ms * 1000000L;
        }
        public int length() { return text.length(); }
        public char charAt(int i) {
            if ((i & 1023) == 0 && System.nanoTime() > deadline) {
                throw new IllegalStateException("regex_timeout");
            }
            return text.charAt(i);
        }
        public CharSequence subSequence(int a, int b) {
            return new DeadlineText(text.substring(a, b),
                    Math.max(1, (deadline - System.nanoTime()) / 1000000L));
        }
        public String toString() { return text; }
    }

    /** All find matches as [start,end] pairs honouring Aa/全词/.*.
     *  Returns null on invalid regex (caller shows 正则错误). */
    private java.util.List<int[]> findMatches(String needle) {
        java.util.List<int[]> out = new java.util.ArrayList<>();
        if (needle.isEmpty()) return out;
        boolean cs = prefs.findCase();
        boolean word = prefs.findWord();
        boolean regex = prefs.findRegex();
        String cacheKey = needle + "\0" + cs + word + regex;
        if (cacheKey.equals(findCacheKey)
                && findCacheGen == editGen && findCache != null) {
            return findCache;
        }
        // Shared snapshot: no fresh whole-file copy when the
        // analysis/draft chains already captured this editGen.
        // Callers only read the returned list, never mutate it.
        String text = sharedSnapshot();
        findRisky = false;
        if (regex) {
            // vc364: the deadline CharSequence cannot interrupt
            // Android's ICU engine (it copies the input), and
            // find runs on the UI thread -- a (a+)+$ / .*.*$
            // pattern on a large file froze the editor. Refuse
            // the same shapes the regex tool refuses.
            if (text.length() >= 20 && RegexGuard.risky(needle)) {
                findRisky = true;
                return null;
            }
            java.util.regex.Pattern pat = findPattern(needle);
            if (pat == null) return null;
            java.util.regex.Matcher m = pat.matcher(new DeadlineText(text, 800));
            try {
            while (m.find()) {
                if (m.end() == m.start()) {
                    if (m.start() >= text.length()) break;
                    continue;
                }
                if (!word || isWordBoundary(text, m.start(), m.end())) {
                    out.add(new int[]{m.start(), m.end()});
                }
                if (out.size() > 100000) break;
            }
            } catch (IllegalStateException timeout) {
                return null;
            }
            findCacheKey = cacheKey;
            findCacheGen = editGen;
            findCache = out;
            return out;
        }
        int idx = 0;
        // Case-insensitive candidate prefilter (294
        // hot-path): regionMatches(true, ...) ran at every
        // offset of the whole file on every debounced find
        // keystroke -- a method call plus case folding per
        // position. Only offsets whose first char can match
        // the needle's first char under the same
        // toUpperCase/toLowerCase rules regionMatches uses
        // reach the full test; the scan itself is a plain
        // charAt loop. Same matches, same order.
        char needleHead = needle.charAt(0);
        char needleHeadUp = Character.toUpperCase(needleHead);
        char needleHeadLo = Character.toLowerCase(needleHead);
        while (idx + needle.length() <= text.length()) {
            int found = cs ? text.indexOf(needle, idx) : -1;
            if (!cs) {
                int limit = text.length() - needle.length();
                for (int i = idx; i <= limit; i++) {
                    char ch = text.charAt(i);
                    if (ch != needleHead
                            && Character.toUpperCase(ch)
                                    != needleHeadUp
                            && Character.toLowerCase(ch)
                                    != needleHeadLo) {
                        continue;
                    }
                    if (text.regionMatches(true, i, needle, 0,
                            needle.length())) { found = i; break; }
                }
            }
            if (found < 0) break;
            int end = found + needle.length();
            if (!word || isWordBoundary(text, found, end)) {
                out.add(new int[]{found, end});
            }
            idx = Math.max(end, found + 1);
            if (out.size() > 100000) break;
        }
        findCacheKey = cacheKey;
        findCacheGen = editGen;
        findCache = out;
        return out;
    }

    private static boolean isWordBoundary(String text, int s, int e) {
        boolean before = s == 0 || !isIdentChar(text.charAt(s - 1));
        boolean after = e >= text.length() || !isIdentChar(text.charAt(e));
        return before && after;
    }

    /** Replacement text for one match; regex mode expands $1..,
     *  literal mode keeps $ untouched. */
    private String replacementFor(String needle, String text,
                                  int s, int e, String repl) {
        if (!prefs.findRegex()) return repl;
        try {
            java.util.regex.Pattern pat = findPattern(needle);
            if (pat == null) return repl;
            java.util.regex.Matcher m = pat.matcher(new DeadlineText(text, 800));
            m.region(s, e);
            // Lookahead/lookbehind/\b/^/$ in the pattern must
            // see the text around the match, or replacement
            // silently fell back to the raw $1 text.
            m.useTransparentBounds(true);
            m.useAnchoringBounds(false);
            if (!m.matches()) return repl;
            // Manual $n expansion: appendReplacement would also
            // copy the text before the region into the result.
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < repl.length(); i++) {
                char c = repl.charAt(i);
                if (c == '$' && i + 1 < repl.length()
                        && Character.isDigit(repl.charAt(i + 1))) {
                    int g = repl.charAt(i + 1) - '0';
                    i++;
                    while (i + 1 < repl.length()
                            && Character.isDigit(repl.charAt(i + 1))
                            && g * 10 + (repl.charAt(i + 1) - '0')
                                    <= m.groupCount()) {
                        g = g * 10 + (repl.charAt(i + 1) - '0');
                        i++;
                    }
                    if (g <= m.groupCount() && m.group(g) != null) {
                        sb.append(m.group(g));
                    }
                } else if (c == '$' && i + 1 < repl.length()
                        && repl.charAt(i + 1) == '$') {
                    sb.append('$');
                    i++;
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        } catch (Exception ex) {
            return repl;
        }
    }

    /** 查找计数：当前第几个/匹配总数，无匹配 0/0。 */
    private void updateFindCount() {
        if (findCount == null) return;
        findCount.removeCallbacks(findCountTask);
        findCount.postDelayed(findCountTask, 150);
    }

    private void doUpdateFindCount() {
        if (findCount == null || findInput == null || editor == null) return;
        String needle = findInput.getText().toString();
        if (needle.isEmpty()) {
            findCount.setText("0/0");
            findCount.setTextColor(Ui.MUTED);
            return;
        }
        java.util.List<int[]> matches = findMatches(needle);
        if (matches == null) {
            findCount.setText(I18n.t(this, findRisky ? "正则回溯风险" : "正则错误"));
            findCount.setTextColor(Ui.RED);
            return;
        }
        int current = 0;
        int selStart = editor.getSelectionStart();
        int selEnd = editor.getSelectionEnd();
        for (int i = 0; i < matches.size(); i++) {
            if (matches.get(i)[0] == selStart
                    && matches.get(i)[1] == selEnd) current = i + 1;
        }
        findCount.setText(current + "/" + matches.size());
        findCount.setTextColor(Ui.MUTED);
    }

    private void findNext(boolean forward) {
        String needle = findInput.getText().toString();
        if (needle.isEmpty()) {
            updateFindCount();
            return;
        }
        java.util.List<int[]> matches = findMatches(needle);
        if (matches == null || matches.isEmpty()) {
            updateFindCount();
            if (matches != null) Ui.notice(this, "没有找到");
            return;
        }
        int[] pick = null;
        if (forward) {
            int cursor = editor.getSelectionEnd();
            for (int[] m : matches) if (m[0] >= cursor) { pick = m; break; }
            if (pick == null) pick = matches.get(0);
        } else {
            int cursor = editor.getSelectionStart();
            for (int i = matches.size() - 1; i >= 0; i--) {
                if (matches.get(i)[0] < cursor) { pick = matches.get(i); break; }
            }
            if (pick == null) pick = matches.get(matches.size() - 1);
        }
        editor.requestFocus();
        editor.setSelection(pick[0], pick[1]);
        updateFindCount();
        scrollToOffset(pick[0]);
    }

    private void replaceOne() {
        String needle = findInput.getText().toString();
        if (needle.isEmpty()) return;
        int start = editor.getSelectionStart();
        int end = editor.getSelectionEnd();
        java.util.List<int[]> matches = findMatches(needle);
        boolean onMatch = false;
        if (matches != null) {
            for (int[] m : matches) {
                if (m[0] == start && m[1] == end) { onMatch = true; break; }
            }
        }
        if (onMatch) {
            String repl = replacementFor(needle,
                    sharedSnapshot(), start, end,
                    replaceInput.getText().toString());
            if (!editorInsertTooLarge(editor.getText().length()
                    - (end - start) + repl.length())) {
                pushUndoSnapshot();
                applyingEdit = true;
                try {
                    editor.getText().replace(start, end, repl);
                    editor.setSelection(start + repl.length());
                } finally {
                    applyingEdit = false;
                }
                afterEdit();
            }
        }
        findNext(true);
    }

    private void replaceAll() {
        String needle = findInput.getText().toString();
        if (needle.isEmpty()) return;
        java.util.List<int[]> matches = findMatches(needle);
        if (matches == null) { updateFindCount(); return; }
        if (matches.isEmpty()) {
            Ui.notice(this, "没有找到");
            return;
        }
        String text = sharedSnapshot();
        String replRaw = replaceInput.getText().toString();
        // vc366: build bounded. The whole result used to be
        // assembled before editorInsertTooLarge ran, so
        // 100k matches x a long pasted replacement allocated
        // gigabytes (OOM) for a replace that was going to be
        // refused anyway. Abort as soon as the result must
        // exceed the editor cap (a shrink is always allowed,
        // mirroring editorInsertTooLarge).
        long cap = Math.max(EDITOR_MAX_CHARS, text.length());
        StringBuilder out = new StringBuilder(
                Math.min(text.length(), EDITOR_MAX_CHARS));
        int last = 0;
        for (int[] m : matches) {
            String repl = replacementFor(needle, text, m[0], m[1], replRaw);
            long projected = (long) out.length()
                    + (m[0] - last) + repl.length()
                    + (text.length() - m[1]);
            if (projected > cap) {
                editorInsertTooLarge(EDITOR_MAX_CHARS + 1);
                return;
            }
            out.append(text, last, m[0]);
            out.append(repl);
            last = m[1];
        }
        out.append(text, last, text.length());
        String replaced = out.toString();
        if (replaced.equals(text)) return;
        if (editorInsertTooLarge(replaced.length())) return;
        // Keep the cursor on its line instead of jumping to top.
        int cursor = Math.max(0, editor.getSelectionStart());
        int cursorLine = 0;
        for (int i = 0; i < Math.min(cursor, text.length()); i++) {
            if (text.charAt(i) == '\n') cursorLine++;
        }
        pushUndoSnapshot();
        applyingEdit = true;
        loadingFile = true;
        try {
            editor.setText(replaced);
        } finally {
            applyingEdit = false;
            loadingFile = false;
        }
        int offset = 0;
        int line = 0;
        while (line < cursorLine && offset < replaced.length()) {
            if (replaced.charAt(offset) == '\n') line++;
            offset++;
        }
        editor.setSelection(Math.min(offset, replaced.length()));
        afterEdit();
        updateFindCount();
        scrollToOffset(offset);
        Ui.notice(this, matches.size() > 100000
                ? "已替换前 " + matches.size() + " 处（还有更多未替换）"
                : "已替换 " + matches.size() + " 处");
    }

    private void scrollToOffset(int offset) {
        editor.post(() -> {
            if (editor.getLayout() == null) return;
            int line = editor.getLayout().getLineForOffset(
                    Math.max(0, Math.min(offset, editor.getText().length())));
            int y = editor.getLayout().getLineTop(line)
                    + editor.getPaddingTop();
            int target = Math.max(0,
                    Math.min(maxEditorScrollY(), y - Ui.dp(this, 80)));
            editor.scrollTo(editor.getScrollX(), target);
            guardLayout();
        });
    }

    private void gotoLine(int lineNumber) {
        CharSequence text = editor.getText();
        int line = 1;
        int offset = 0;
        while (line < lineNumber && offset < text.length()) {
            if (text.charAt(offset) == '\n') line++;
            offset++;
        }
        int lineEnd = offset;
        while (lineEnd < text.length()
                && text.charAt(lineEnd) != '\n') lineEnd++;
        if (lineEnd >= text.length()) lineEnd = -1;
        if (lineEnd < 0) lineEnd = text.length();
        editor.requestFocus();
        editor.setSelection(offset, lineEnd);
        stabilizeEditorLayout(offset);
        flashRange(offset, lineEnd);
    }

    // ---------- Activity results / back ----------

    /**
     * Shared open protocol from the full-screen file manager
     * (DirectoryActivity; ProjectsActivity only forwards to it):
     * fm_* extras carry the shared directory state, openProjectPath /
     * openProjectFile open one file, openTree enters a folder in the
     * file manager (its children are the project, no tab dump).
     */
    private void applyFmResult(Intent data) {
        if (data == null || !data.hasExtra("fm_mode")) return;
        String mode = data.getStringExtra("fm_mode");
        String scrollKey = data.getStringExtra("fm_scroll_key");
        if (scrollKey != null && !scrollKey.isEmpty()) {
            fmScrollByDir.put(scrollKey,
                    data.getIntExtra("fm_scroll_y", 0));
        }
        if ("external".equals(mode)) {
            String tree = data.getStringExtra("fm_tree");
            if (tree != null && !tree.isEmpty()
                    && DirectoryActivity.hasPersistedAccess(
                            this, Uri.parse(tree))) {
                fmExternal = true;
                fmExtTreeUri = tree;
                fmExtProject = data.getStringExtra("fm_project");
                if (fmExtProject == null || fmExtProject.isEmpty()) {
                    fmExtProject = DirectoryActivity.treeDisplayName(
                            this, Uri.parse(tree));
                }
                fmExtTrailIds.clear();
                fmExtTrailIds.addAll(DirectoryActivity.splitTrail(
                        data.getStringExtra("fm_trail_ids")));
                fmExtTrailNames.clear();
                fmExtTrailNames.addAll(DirectoryActivity.splitTrail(
                        data.getStringExtra("fm_trail_names")));
                if (fmExtTrailIds.isEmpty()) {
                    fmExtTrailIds.add(android.provider.DocumentsContract
                            .getTreeDocumentId(Uri.parse(tree)));
                    fmExtTrailNames.add(fmExtProject);
                }
                while (fmExtTrailNames.size() < fmExtTrailIds.size()) {
                    fmExtTrailNames.add(fmExtProject);
                }
            }
        } else {
            String path = data.getStringExtra("fm_path");
            if (path != null && !path.isEmpty()) {
                File f = new File(path);
                if (f.isFile()) f = f.getParentFile();
                if (f != null && f.isDirectory()) {
                    fmExternal = false;
                    treeRootOverride = f;
                }
            }
        }
        String hl = data.getStringExtra("fm_highlight");
        fmHighlight = hl != null ? hl : "";
        java.util.ArrayList<String> sel =
                data.getStringArrayListExtra("fm_selected");
        if (sel != null) {
            fmSelected.clear();
            fmSelected.addAll(sel);
            fmSelectMode = data.getBooleanExtra("fm_select_mode", false)
                    && !fmSelected.isEmpty();
            if (!fmSelectMode) fmSelected.clear();
        }
        fmInitialized = true;
        syncFmState();
    }

    private void handleOpenResult(Intent data) {
        applyFmResult(data);
        String action = data.getStringExtra("action");
        if (action == null) {
            if (data.getBooleanExtra("fm_reopen_drawer", false)) {
                setSidePanel("file");
            }
            return;
        }
        if (action.equals("openTree")) {
            String tree = data.getStringExtra("treeUri");
            if (tree != null) {
                // Opening a folder enters it in the file manager;
                // its child files are the project.
                ensureFmState();
                fmExternal = true;
                fmExtTreeUri = tree;
                fmExtProject = data.getStringExtra("name");
                if (fmExtProject == null || fmExtProject.isEmpty()) {
                    fmExtProject = DirectoryActivity.treeDisplayName(
                            this, Uri.parse(tree));
                }
                fmExtTrailIds.clear();
                fmExtTrailNames.clear();
                fmExtTrailIds.add(android.provider.DocumentsContract
                        .getTreeDocumentId(Uri.parse(tree)));
                fmExtTrailNames.add(fmExtProject);
                fmHighlight = "";
                showBookmarks = false;
                clearFmSelection();
                fmInitialized = true;
                prefs.addExternalProject(fmExtProject, tree);
                syncFmState();
                setSidePanel("file");
            }
            return;
        }
        if (action.equals("openProjectFile")) {
            String tree = data.getStringExtra("treeUri");
            String uri = data.getStringExtra("uri");
            if (tree != null && uri != null) {
                prefs.addExternalProject(
                        data.getStringExtra("projectName"), tree);
                if (!data.hasExtra("fm_mode")) {
                    fmExternal = true;
                    fmExtTreeUri = tree;
                    fmExtProject = data.getStringExtra("projectName");
                    fmExtTrailIds.clear();
                    fmExtTrailNames.clear();
                    fmExtTrailIds.add(android.provider.DocumentsContract
                            .getTreeDocumentId(Uri.parse(tree)));
                    fmExtTrailNames.add(fmExtProject);
                    fmHighlight = uri;
                    fmInitialized = true;
                    syncFmState();
                }
                openUriTab(Uri.parse(uri), data.getStringExtra("name"),
                        tree, data.getStringExtra("projectName"), true);
            }
            return;
        }
        if (action.equals("openProjectPath")) {
            String path = data.getStringExtra("path");
            String dir = data.getStringExtra("projectDir");
            if (path != null) {
                if (!data.hasExtra("fm_mode")) {
                    File parent = dir != null && !dir.isEmpty()
                            ? new File(dir) : new File(path).getParentFile();
                    if (parent != null && parent.isDirectory()) {
                        fmExternal = false;
                        treeRootOverride = parent;
                        fmHighlight = path;
                        fmInitialized = true;
                        syncFmState();
                    }
                }
                openSingleProjectFile(new File(path),
                        dir != null && !dir.isEmpty() ? new File(dir) : null);
            }
            return;
        }
        if (action.equals("openUri")) {
            String uri = data.getStringExtra("uri");
            if (uri != null) {
                openUriTab(Uri.parse(uri), data.getStringExtra("name"),
                        null, data.getStringExtra("projectName"), true);
            }
            return;
        }
        String path = data.getStringExtra("path");
        if (path != null) {
            if (action.equals("run")) {
                openFile(new File(path), false);
                runCurrent();
            } else {
                openFile(new File(path), true);
            }
            return;
        }
        String uri = data.getStringExtra("uri");
        if (uri != null) {
            int idx = openUriTab(Uri.parse(uri), data.getStringExtra("name"),
                    data.getStringExtra("treeUri"),
                    data.getStringExtra("projectName"), true);
            if (idx >= 0 && action.equals("run")) runCurrent();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        switch (requestCode) {
            case REQ_OPEN: {
                Uri uri = data.getData();
                if (uri == null) return;
                takePersistable(uri);
                openPickedFileAsProject(uri, queryDisplayName(uri));
                break;
            }
            case REQ_PROJECTS:
            case REQ_DIRECTORY: {
                handleOpenResult(data);
                break;
            }
            case REQ_CONSOLE: {
                int line = data.getIntExtra("errorLine", -1);
                if (line > 0) gotoLine(line);
                break;
            }
            case REQ_IMPORT_ANALYSIS: {
                int line = data.getIntExtra("line", -1);
                if (line > 0) gotoLine(line);
                break;
            }
            case REQ_SNIPPETS:
                if (data != null) insertSnippet(data.getStringExtra("code"));
                break;
            case REQ_LEARN:
            case REQ_EXAMPLES: {
                String name = data.getStringExtra("name");
                String code = data.getStringExtra("code");
                if (code != null) {
                    newUntitled(code, name != null ? name : "示例.py");
                }
                break;
            }
        }
    }

    // ---------- IDE wiring (v1.8.0) ----------
    // Breakpoints, black formatting, jedi goto, IDE tools menu,
    // run config, project file tree, crash recovery. Search/replace,
    // tests, Git, requirements and templates live in IdeTools'
    // menu; this class only connects the editor to it.

    private LinearLayout treeContainer;
    private volatile int fmRenderGen;
    private List<FmDrawerRow> fmPendingRows;
    private List<FmDrawerRow> fmLastRows;
    private int fmPendingFrom;
    private int fmPendingGen;

    // ----- breakpoints (tap gutter, persisted per file) -----

    private void toggleBreakpointAt(float gutterY) {
        if (editor == null || editor.getLayout() == null) return;
        int contentY = (int) (gutterY - editor.getPaddingTop()
                + editor.getScrollY());
        int layoutLine = editor.getLayout().getLineForVertical(
                Math.max(0, contentY));
        int line = logicalLineForOffset(
                editor.getLayout().getLineStart(layoutLine));
        line = Math.max(1, Math.min(line, lineCount()));
        if (breakpoints.contains(line)) {
            breakpoints.remove(line);
            Ui.notice(this, "已取消第 " + line + " 行断点");
        } else {
            breakpoints.add(line);
            // vc376: a breakpoint on a blank/comment line never
            // pauses (no line event); say so instead of letting
            // the user wait for a stop that cannot happen.
            String lineText376 = "";
            try {
                CharSequence all376 = editor.getText();
                int start376 = editor.getLayout()
                        .getLineStart(layoutLine);
                int end376 = start376;
                while (end376 < all376.length()
                        && all376.charAt(end376) != '\n') end376++;
                lineText376 = all376.subSequence(start376, end376)
                        .toString().trim();
            } catch (Exception ignored) { }
            Ui.notice(this, lineText376.isEmpty()
                    || lineText376.startsWith("#")
                    ? "断点 · 第 " + line + " 行（空行/注释行不会暂停）"
                    : "断点 · 第 " + line + " 行");
        }
        persistBreakpoints();
        lastGutterMarkSig = "";
        updateGutter();
    }

    private String breakpointsText() {
        StringBuilder sb = new StringBuilder();
        for (int line : breakpoints) {
            if (sb.length() > 0) sb.append(',');
            sb.append(line);
        }
        return sb.toString();
    }

    private String breakpointKey() {
        if (filePath != null) return canonicalPath(filePath);
        if (fileUri != null) return fileUri.toString();
        return "untitled:" + displayName;
    }

    private File breakpointsFile() {
        return new File(getFilesDir(), "ide_breakpoints.json");
    }

    private JSONObject readBreakpointMap() {
        try {
            File f = breakpointsFile();
            if (f.isFile()) return new JSONObject(Io.read(f));
        } catch (Exception ignored) {
        }
        return new JSONObject();
    }

    private void loadBreakpoints() {
        breakpoints.clear();
        try {
            JSONArray arr = readBreakpointMap().optJSONArray(breakpointKey());
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    int line = arr.optInt(i, 0);
                    if (line > 0) breakpoints.add(line);
                }
            }
        } catch (Exception ignored) {
        }
        lastGutterMarkSig = "";
    }

    private void persistBreakpoints() {
        try {
            JSONObject map = readBreakpointMap();
            if (breakpoints.isEmpty()) {
                map.remove(breakpointKey());
            } else {
                JSONArray arr = new JSONArray();
                for (int line : breakpoints) arr.put(line);
                map.put(breakpointKey(), arr);
            }
            Io.write(breakpointsFile(), map.toString());
        } catch (Exception ignored) {
        }
    }

    /**
     * Breakpoints extra for ConsoleActivity: plain lines for the
     * running file, "abs/path.py:line" for other open project files.
     * External projects run in the mirror, so sibling files are
     * named by display name (mirror root).
     */
    private String breakpointsExtra(File projectRoot) {
        StringBuilder sb = new StringBuilder(breakpointsText());
        JSONObject map = readBreakpointMap();
        captureActiveTab();
        for (int i = 0; i < tabs.size(); i++) {
            if (i == activeTab) continue;
            Tab t = tabs.get(i);
            String key = t.filePath != null ? canonicalPath(t.filePath)
                    : t.fileUri != null ? t.fileUri.toString() : null;
            if (key == null) continue;
            JSONArray arr = map.optJSONArray(key);
            if (arr == null) continue;
            String target;
            if (t.filePath != null) {
                target = canonicalPath(t.filePath);
            } else if (treeUri != null && treeUri.equals(t.treeUri)) {
                target = Io.sanitizeName(t.displayName, "main.py");
            } else {
                continue;
            }
            for (int j = 0; j < arr.length(); j++) {
                int line = arr.optInt(j, 0);
                if (line <= 0) continue;
                if (sb.length() > 0) sb.append(',');
                sb.append(target).append(':').append(line);
            }
        }
        return sb.toString();
    }

    // ----- black formatting -----

    private void formatCurrent() {
        if (formatBusy) return;
        formatBusy = true;
        hideCompletion();
        Ui.notice(this, "正在格式化…");
        // vc374: black can take up to 60s; capture the exact
        // buffer + tab it was asked to format. The callback
        // used to replace whatever editor was current then,
        // wiping edits typed meanwhile (or formatting the
        // wrong tab's file with the old tab's code).
        final String snapCode374 = sharedSnapshot();
        final String snapPath374 = filePath;
        IdeTools.formatCode(this, snapCode374, json -> {
            formatBusy = false;
            if (isFinishing() || isDestroyed()) return;
            if (!java.util.Objects.equals(snapPath374, filePath)
                    || !snapCode374.equals(sharedSnapshot())) {
                Ui.notice(this, "代码已变化，未应用格式化，请重试");
                return;
            }
            try {
                JSONObject o = new JSONObject(json);
                if (!o.optBoolean("ok")) {
                    int line = o.optInt("line", 0);
                    int col = o.optInt("col", 0);
                    Ui.showInfoDialog(this, "格式化失败",
                            o.optString("message", "未知错误")
                                    + (line > 0 ? "\n位置：第 " + line
                                            + " 行第 " + col + " 列" : ""));
                    if (line > 0) gotoLineCol(line, Math.max(1, col),
                            Math.max(1, col) + 1);
                    return;
                }
                if (!o.optBoolean("changed")) {
                    Ui.notice(this, "已经是 black 格式了");
                    return;
                }
                applyFormatted(o.optString("code", ""));
            } catch (Exception e) {
                Ui.notice(this, "格式化失败：" + e.getMessage());
            }
        });
    }

    /** Replace editor content with formatted code, one undo step. */
    private void applyFormatted(String code) {
        if (code == null || code.equals(sharedSnapshot())) return;
        int cursor = editor.getSelectionStart();
        int scrollY = editor.getScrollY();
        pushUndoSnapshot();
        applyingEdit = true;
        loadingFile = true;
        try {
            editor.setText(code);
        } finally {
            applyingEdit = false;
            loadingFile = false;
        }
        cachedLineCount = -1;
        int at = Math.max(0, Math.min(cursor, code.length()));
        editor.setSelection(at);
        editor.post(() -> editor.scrollTo(editor.getScrollX(),
                Math.max(0, Math.min(scrollY, maxEditorScrollY()))));
        afterEdit();
        Ui.notice(this, "已格式化");
    }

    // ----- jedi goto definition (local fallback) -----

    private void gotoDefinition() {
        String name = wordAtCursor();
        if (name == null) {
            Ui.notice(this, "先把光标放到一个名字上");
            return;
        }
        int cursor = Math.max(0, editor.getSelectionStart());
        int[] lc = lineColOf(cursor);
        final String snapCode = sharedSnapshot();
        final String snapPath = filePath;
        IdeTools.gotoDefinition(this, snapCode,
                lc[0], lc[1], filePath != null ? filePath : "", json -> {
                    if (isFinishing() || isDestroyed()) return;
                    // Jedi may answer up to 60s later: if the user
                    // edited or switched tabs meanwhile, the old
                    // coordinates (and a local fallback re-reading
                    // the new cursor) would jump to the wrong place.
                    if (!java.util.Objects.equals(snapPath, filePath)
                            || !snapCode.equals(
                                    sharedSnapshot())) {
                        Ui.notice(this, "代码已变化，请重新跳转");
                        return;
                    }
                    try {
                        JSONObject o = new JSONObject(json);
                        JSONArray arr = o.optBoolean("ok")
                                ? o.optJSONArray("definitions") : null;
                        if (arr == null || arr.length() == 0) {
                            gotoDefinitionLocal();
                            return;
                        }
                        if (arr.length() == 1) {
                            JSONObject d = arr.optJSONObject(0);
                            if (d != null) {
                                openDefinitionTarget(d.optString("path", ""),
                                        d.optInt("line", 1),
                                        d.optInt("col", 0),
                                        d.optString("name", name));
                                return;
                            }
                        }
                        List<Ui.MenuItem> items = new ArrayList<>();
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject d = arr.optJSONObject(i);
                            if (d == null) continue;
                            final String path = d.optString("path", "");
                            final int line = d.optInt("line", 1);
                            final int col = d.optInt("col", 0);
                            final String defName = d.optString("name", name);
                            File f = new File(path);
                            items.add(new Ui.MenuItem(R.drawable.ic_code,
                                    defName + "  " + d.optString("type", ""),
                                    (path.isEmpty() ? displayName
                                            : f.getName()) + ":" + line,
                                    () -> openDefinitionTarget(path, line,
                                            col, defName)));
                        }
                        Ui.showMenu(this, editor, "跳转到定义", items, false);
                    } catch (Exception e) {
                        gotoDefinitionLocal();
                    }
                });
    }

    /** col is 0-based (jedi). Same file: jump; project file: open. */
    private void openDefinitionTarget(String path, int line, int col,
                                      String name) {
        int nameLen = name != null && !name.isEmpty() ? name.length() : 1;
        if (path == null || path.isEmpty()
                || (filePath != null
                        && canonicalPath(path).equals(canonicalPath(filePath)))) {
            gotoLineCpCol(Math.max(1, line), col, name);
            Ui.notice(this, (name == null || name.isEmpty()
                    ? "定义" : name) + " 在第 " + line + " 行");
            return;
        }
        File f = new File(path);
        if (!f.isFile()) {
            Ui.notice(this, "定义在内置模块里，无法打开文件");
            return;
        }
        String abs = canonicalPath(path);
        File root = projectRootDir();
        boolean inProject = root != null
                && abs.startsWith(canonicalPath(root.getAbsolutePath())
                        + File.separator);
        boolean inApp = abs.startsWith(canonicalPath(
                prefs.projectsDir().getAbsolutePath()) + File.separator);
        boolean inStorage = abs.startsWith(Environment
                .getExternalStorageDirectory().getAbsolutePath()
                + File.separator);
        if (!inProject && !inApp && !inStorage) {
            Ui.notice(this, "定义在内置/第三方模块：" + f.getName()
                    + ":" + line);
            return;
        }
        openFile(f, true);
        // Large files open asynchronously and a failed open leaves
        // the old file current: poll until the target is really
        // current (max ~3s) instead of jumping in the old file
        // after a fixed 150ms.
        final String target = abs;
        final long deadline = System.currentTimeMillis() + 3000;
        Runnable[] poll = new Runnable[1];
        poll[0] = () -> {
            if (isFinishing() || isDestroyed()) return;
            if (filePath != null
                    && (target.equals(filePath)
                            || canonicalPath(filePath)
                                    .equals(target))) {
                gotoLineCpCol(Math.max(1, line), col, name);
            } else if (System.currentTimeMillis() < deadline) {
                editor.postDelayed(poll[0], 150);
            }
        };
        editor.postDelayed(poll[0], 150);
    }

    // ----- IDE tools menu (tests/git/search/requirements/templates) -----

    private IdeTools.Host ideHost() {
        return new IdeTools.Host() {
            @Override public String currentCode() {
                return editor == null ? null : sharedSnapshot();
            }

            @Override public int cursorLine() {
                return lineColOf(editor.getSelectionStart())[0];
            }

            @Override public int cursorCol() {
                return lineColOf(editor.getSelectionStart())[1];
            }

            @Override public void onFormatted(String code) {
                applyFormatted(code);
            }

            @Override public void onInsertCompletion(String name,
                                                     String complete) {
                insertCompletionName(name);
            }

            @Override public void onOpenFile(String path, int line,
                                             int col) {
                onOpenFile(path, line, col, "");
            }

            @Override public void onOpenFile(String path, int line,
                                             int col, String name) {
                openDefinitionTarget(path, line, col,
                        name == null ? "" : name);
            }

            @Override public void onProjectChanged() {
                // Search/replace, template, rollback, requirements
                // export touched files on disk.
                reloadIfExternallyChanged();
                lastGutterMarkSig = "";
                updateGutter();
                updateTitle();
                renderTabs();
                writeAiContext();
            }

            @Override public void onMessage(String message) {
                if (message != null && !message.isEmpty()) {
                    Ui.notice(MainActivity.this, message);
                }
            }
        };
    }

    private void insertCompletionName(String name) {
        if (name == null || name.isEmpty()) return;
        CharSequence text = editor.getText();
        int cursor = Math.max(0, Math.min(editor.getSelectionStart(),
                text.length()));
        int start = cursor;
        while (start > 0) {
            char c = text.charAt(start - 1);
            if (Character.isLetterOrDigit(c) || c == '_') start--;
            else break;
        }
        int end = cursor;
        while (end < text.length()) {
            char c = text.charAt(end);
            if (Character.isLetterOrDigit(c) || c == '_') end++;
            else break;
        }
        pushUndoSnapshot();
        applyingEdit = true;
        try {
            editor.getText().replace(start, end, name);
            editor.setSelection(start + name.length());
        } finally {
            applyingEdit = false;
        }
        editor.requestFocus();
        afterEdit();
    }

    private void showIdeTools(View anchor) {
        if (treeUri != null && filePath == null) {
            // External SAF project: IDE tools need a real directory,
            // so they run on the mirror copy. Editor-bound actions
            // (format/completion/goto) still apply to the editor via
            // Host; disk writes (search-replace/Git) stay in the
            // mirror and do not write back to the original folder.
            final String tree = treeUri;
            final String entryName = Io.sanitizeName(displayName, "main.py");
            final String content = sharedSnapshot();
            Ui.notice(this, "正在准备外部项目…");
            new Thread(() -> {
                try {
                    File dir = syncMirror(tree);
                    File entry = new File(dir, entryName);
                    Io.write(entry, content);
                    ui.post(() -> {
                        Ui.notice(this,
                                "外部项目：搜索替换/Git 在镜像副本上，不写回原文件夹");
                        IdeTools.showIdeMenu(this, anchor, dir, entry,
                                ideHost());
                    });
                } catch (Exception e) {
                    ui.post(() -> Ui.notice(this,
                            "准备失败：" + e.getMessage()));
                }
            }).start();
            return;
        }
        File project = projectRootDir();
        if (project == null) {
            project = new File(prefs.projectsDir(), "默认项目");
            if (!project.exists()) project.mkdirs();
        }
        File current = filePath != null ? new File(filePath) : null;
        IdeTools.showIdeMenu(this, anchor, project, current, ideHost());
    }

    // ----- run config (argv/stdin/env/cwd, persisted per project) -----

    private String runConfigKey() {
        if (treeUri != null) return "tree:" + treeUri;
        File root = projectRootDir();
        if (root != null) return root.getAbsolutePath();
        return "untitled";
    }

    private File runConfigsFile() {
        return new File(getFilesDir(), "ide_run_configs.json");
    }

    private JSONObject loadRunConfig() {
        try {
            File f = runConfigsFile();
            if (f.isFile()) {
                JSONObject all = new JSONObject(Io.read(f));
                JSONObject cfg = all.optJSONObject(runConfigKey());
                if (cfg != null) return cfg;
            }
        } catch (Exception ignored) {
        }
        return new JSONObject();
    }

    private void saveRunConfig(JSONObject cfg) {
        try {
            JSONObject all = new JSONObject();
            File f = runConfigsFile();
            if (f.isFile()) {
                try {
                    all = new JSONObject(Io.read(f));
                } catch (Exception ignored) {
                }
            }
            all.put(runConfigKey(), cfg);
            Io.write(f, all.toString());
        } catch (Exception ignored) {
        }
    }

    private EditText configInput(LinearLayout parent, String label,
                                 String hint, String initial,
                                 boolean multiline) {
        TextView t = Ui.text(this, label, 13, Ui.TEXT, true);
        LinearLayout.LayoutParams tp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = Ui.dp(this, 12);
        tp.bottomMargin = Ui.dp(this, 8);
        parent.addView(t, tp);
        EditText input = Ui.input(this, hint, initial);
        input.setTypeface(Typeface.MONOSPACE);
        input.setTextSize(14);
        if (multiline) {
            input.setSingleLine(false);
            input.setMinLines(2);
            input.setMaxLines(5);
            input.setGravity(Gravity.TOP | Gravity.START);
        }
        parent.addView(input, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return input;
    }

    private void showRunConfig() {
        JSONObject cfg = loadRunConfig();
        LinearLayout form = Ui.col(this);
        EditText argv = configInput(form, "参数 argv",
                "如 input.txt --verbose \"a b\"",
                cfg.optString("argv", ""), false);
        EditText stdin = configInput(form, "标准输入 stdin（每行喂给一次 input()）",
                "第一行\n第二行", cfg.optString("stdin", ""), true);
        EditText env = configInput(form, "环境变量（每行 KEY=VAL）",
                "DEBUG=1", cfg.optString("env", ""), true);
        EditText cwd = configInput(form, "工作目录 cwd（留空 = 项目根）",
                "如 . 或 data 或 /storage/emulated/0",
                cfg.optString("cwd", ""), false);
        Ui.showDialog(this, "运行配置", null, form,
                new String[]{"取消", "保存"}, null,
                new Ui.DialogButton[]{null, () -> {
                    try {
                        JSONObject out = new JSONObject();
                        out.put("argv", argv.getText().toString().trim());
                        out.put("stdin", stdin.getText().toString());
                        out.put("env", env.getText().toString());
                        out.put("cwd", cwd.getText().toString().trim());
                        saveRunConfig(out);
                        Ui.notice(this, "运行配置已保存（按项目）");
                    } catch (Exception e) {
                        Ui.notice(this, "保存失败：" + e.getMessage());
                    }
                }});
    }

    // ----- file manager (drawer; same state as full-screen page) -----
    // One directory at a time: folder tap enters it, file tap opens
    // it and the list keeps its scroll position (instant restore,
    // never a slide to the top). A folder IS the project: entering
    // it lists its children, there is no separate project page.
    // Long-press starts checkbox multi-select; compress/unzip and
    // the rest live in the bottom selection bar / its 更多 menu.
    // The top menu holds only 保存当前文件 / 新建文件 / 加入书签.

    private File treeRootDir() {
        if (treeRootOverride != null && treeRootOverride.isDirectory()) {
            return treeRootOverride;
        }
        File root = projectRootDir();
        if (root != null) return root;
        if (filePath != null) {
            File parent = new File(filePath).getParentFile();
            if (parent != null) return parent;
        }
        File def = new File(prefs.projectsDir(), "默认项目");
        if (!def.exists()) def.mkdirs();
        return def;
    }

    private String fmCurrentDocId() {
        if (!fmExtTrailIds.isEmpty()) {
            return fmExtTrailIds.get(fmExtTrailIds.size() - 1);
        }
        return fmExtTreeUri != null
                ? android.provider.DocumentsContract.getTreeDocumentId(
                        Uri.parse(fmExtTreeUri)) : "";
    }

    private String fmDirKey() {
        return fmExternal
                ? "ext:" + fmExtTreeUri + ":" + fmCurrentDocId()
                : "int:" + treeRootDir().getAbsolutePath();
    }

    private String fmDisplayPath() {
        if (!fmExternal) return Io.displayPath(treeRootDir().getAbsolutePath());
        StringBuilder sb = new StringBuilder(
                fmExtProject != null ? fmExtProject : "外部文件夹");
        for (int i = 1; i < fmExtTrailNames.size(); i++) {
            sb.append('/').append(fmExtTrailNames.get(i));
        }
        return sb.toString();
    }

    private void saveFmScroll() {
        if (fmScrollView != null && fmScrollViewKey != null
                && fmScrollViewKey.equals(fmDirKey())) {
            fmScrollByDir.put(fmDirKey(), fmScrollView.getScrollY());
        }
    }

    private void syncFmState() {
        // One SP edit for state+selection, key/root computed
        // once (299 hot-path): fmDirKey() re-ran treeRootDir()
        // (isDirectory stat + project lookup) three times and
        // the two apply() calls each scheduled a whole-file
        // write, on every drawer navigation/selection tap.
        String fmKey299 = fmDirKey();
        Integer fmSavedY299 = fmScrollByDir.get(fmKey299);
        int y = fmSavedY299 != null ? fmSavedY299 : 0;
        DirectoryActivity.writeFmStateAndSelection(this, fmExternal,
                fmExternal ? "" : treeRootDir().getAbsolutePath(),
                fmExternal ? fmExtTreeUri : "",
                fmExternal ? fmCurrentDocId() : "",
                fmExternal ? fmExtProject : "", fmHighlight,
                fmExternal ? DirectoryActivity.joinTrail(fmExtTrailIds) : "",
                fmExternal ? DirectoryActivity.joinTrail(fmExtTrailNames)
                        : "",
                fmKey299, y, fmSelectMode, fmSelected);
    }

    /** Adopt the shared state (full-screen page may have navigated). */
    private void applyFmSharedState() {
        android.content.SharedPreferences sp =
                DirectoryActivity.fmPrefs(this);
        String mode = sp.getString("fm_state_mode", "");
        if (mode == null || mode.isEmpty()) return;
        String scrollKey = sp.getString("fm_state_scroll_key", "");
        if (scrollKey != null && !scrollKey.isEmpty()) {
            fmScrollByDir.put(scrollKey,
                    sp.getInt("fm_state_scroll_y", 0));
        }
        if ("external".equals(mode)) {
            String tree = sp.getString("fm_state_tree", "");
            if (tree == null || tree.isEmpty()
                    || !DirectoryActivity.hasPersistedAccess(
                            this, Uri.parse(tree))) {
                return;
            }
            fmExternal = true;
            fmExtTreeUri = tree;
            fmExtProject = sp.getString("fm_state_project", "");
            if (fmExtProject == null || fmExtProject.isEmpty()) {
                fmExtProject = DirectoryActivity.treeDisplayName(
                        this, Uri.parse(tree));
            }
            fmExtTrailIds.clear();
            fmExtTrailIds.addAll(DirectoryActivity.splitTrail(
                    sp.getString("fm_state_trail_ids", "")));
            fmExtTrailNames.clear();
            fmExtTrailNames.addAll(DirectoryActivity.splitTrail(
                    sp.getString("fm_state_trail_names", "")));
            if (fmExtTrailIds.isEmpty()) {
                fmExtTrailIds.add(android.provider.DocumentsContract
                        .getTreeDocumentId(Uri.parse(tree)));
                fmExtTrailNames.add(fmExtProject);
            }
            while (fmExtTrailNames.size() < fmExtTrailIds.size()) {
                fmExtTrailNames.add(fmExtProject);
            }
        } else {
            String path = sp.getString("fm_state_path", "");
            if (path == null || path.isEmpty()) return;
            File f = new File(path);
            if (f.isFile()) f = f.getParentFile();
            if (f == null || !f.isDirectory()) return;
            fmExternal = false;
            treeRootOverride = f;
        }
        String hl = sp.getString("fm_state_highlight", "");
        fmHighlight = hl != null ? hl : "";
        fmSelected.clear();
        if (sp.getBoolean("fm_state_select_mode", false)) {
            String saved = sp.getString("fm_state_selected", "");
            if (saved != null) {
                for (String k : saved.split("\n")) {
                    if (!k.isEmpty()) fmSelected.add(k);
                }
            }
        }
        fmSelectMode = !fmSelected.isEmpty();
        fmInitialized = true;
    }

    private void ensureFmState() {
        if (fmInitialized) return;
        applyFmSharedState();
        if (fmInitialized) return;
        String home = prefs.homeDir();
        if (home != null && !home.isEmpty()
                && new File(home).isDirectory()) {
            treeRootOverride = new File(home);
            fmExternal = false;
        } else if (treeUri != null && filePath == null
                && DirectoryActivity.hasPersistedAccess(
                        this, Uri.parse(treeUri))) {
            fmExternal = true;
            fmExtTreeUri = treeUri;
            fmExtProject = projectName != null ? projectName
                    : DirectoryActivity.treeDisplayName(
                            this, Uri.parse(treeUri));
            fmExtTrailIds.clear();
            fmExtTrailNames.clear();
            fmExtTrailIds.add(android.provider.DocumentsContract
                    .getTreeDocumentId(Uri.parse(treeUri)));
            fmExtTrailNames.add(fmExtProject);
        } else {
            fmExternal = false;
            treeRootOverride = treeRootDir();
        }
        fmInitialized = true;
    }

    private void clearFmSelection() {
        fmSelectMode = false;
        fmSelected.clear();
        DirectoryActivity.writeFmSelection(this, false, fmSelected);
    }


    private static String canonPath(File f) {
        try { return f.getCanonicalPath(); }
        catch (Exception e) { return f.getAbsolutePath(); }
    }

    /** App-private projects root (/data/user/0/<pkg>/files/projects):
     *  reachable in the file manager, but its plumbing ancestors
     *  (files/, <pkg>/, /data/...) are not browsable levels. */
    // Canonical projects path, resolved once per page:
    // getCanonicalPath hits the filesystem, and the paired
    // root/ancestor checks below used to canonicalize both
    // the candidate and the projects dir twice per render /
    // navigation (audit P1-4/P2-9 startup + file-list path).
    private String projectsCanonCache;

    private String projectsCanon() {
        if (projectsCanonCache == null) {
            projectsCanonCache = canonPath(prefs.projectsDir());
        }
        return projectsCanonCache;
    }

    private boolean isProjectsRoot(File f) {
        return f != null && canonPath(f).equals(projectsCanon());
    }

    private boolean isProjectsAncestor(File f) {
        if (f == null) return false;
        return projectsCanon().startsWith(
                canonPath(f) + File.separator);
    }

    /** Root-or-ancestor with one canonicalization of f. */
    private boolean isProjectsRootOrAncestor(File f) {
        if (f == null) return false;
        String path = canonPath(f);
        String projects = projectsCanon();
        return path.equals(projects)
                || projects.startsWith(path + File.separator);
    }

    /** File manager must not leave /storage/emulated/0 upward
     *  (Yue), except the app-private projects dir which is
     *  reachable; ancestors of either root clamp back to
     *  /storage/emulated/0. */
    private File clampStorageRoot(File target) {
        if (target == null) return new File("/storage/emulated/0");
        String path = target.getAbsolutePath();
        if ("/storage".equals(path) || "/storage/emulated".equals(path)
                || "/".equals(path) || isProjectsAncestor(target)) {
            return new File("/storage/emulated/0");
        }
        return target;
    }

    private void enterFmInternal(File target) {
        target = clampStorageRoot(target);
        saveFmScroll();
        fmExternal = false;
        treeRootOverride = target;
        treeQuery = "";
        fmHighlight = "";
        showBookmarks = false;
        clearFmSelection();
        fmInitialized = true;
        refreshFileTree();
    }

    private void enterFmExternal(String tree, String project, String docId,
                                 String name) {
        if (!DirectoryActivity.hasPersistedAccess(this, Uri.parse(tree))) {
            Ui.notice(this, "文件夹授权已失效，请在书签菜单重新选择文件夹");
            return;
        }
        saveFmScroll();
        fmExternal = true;
        fmExtTreeUri = tree;
        fmExtProject = project != null && !project.isEmpty() ? project
                : DirectoryActivity.treeDisplayName(this, Uri.parse(tree));
        fmExtTrailIds.clear();
        fmExtTrailNames.clear();
        String rootId = android.provider.DocumentsContract
                .getTreeDocumentId(Uri.parse(tree));
        fmExtTrailIds.add(rootId);
        fmExtTrailNames.add(fmExtProject);
        if (docId != null && !docId.isEmpty() && !docId.equals(rootId)) {
            fmExtTrailIds.add(docId);
            fmExtTrailNames.add(name != null && !name.isEmpty() ? name
                    : fmExtProject);
        }
        treeQuery = "";
        fmHighlight = "";
        showBookmarks = false;
        clearFmSelection();
        fmInitialized = true;
        prefs.addExternalProject(fmExtProject, tree);
        refreshFileTree();
    }


    /** @return true when handled (up / exit bookmarks / cancel select) */
    private boolean fmGoUp() {
        if (fmSelectMode) {
            clearFmSelection();
            refreshFileTree();
            return true;
        }
        if (showBookmarks) {
            showBookmarks = false;
            refreshFileTree();
            return true;
        }
        if (fmExternal) {
            if (fmExtTrailIds.size() > 1) {
                saveFmScroll();
                fmExtTrailIds.remove(fmExtTrailIds.size() - 1);
                fmExtTrailNames.remove(fmExtTrailNames.size() - 1);
                treeQuery = "";
                fmHighlight = "";
                clearFmSelection();
                refreshFileTree();
                return true;
            }
            return false;
        }
        File cur = treeRootDir();
        if ("/storage/emulated/0".equals(cur.getAbsolutePath())) {
            return false;
        }
        // From the private projects root (or any plumbing ancestor
        // of it) up goes straight to internal storage, never
        // through files/ -> <pkg>/ -> /data/... levels.
        if (isProjectsRootOrAncestor(cur)) {
            enterFmInternal(new File("/storage/emulated/0"));
            return true;
        }
        File parent = cur.getParentFile();
        if (parent != null) {
            enterFmInternal(parent);
            return true;
        }
        return false;
    }

    private String fmQueryLowerCache;
    private String fmQueryLowerFor;

    private boolean fmMatchesQuery(String name) {
        if (treeQuery.isEmpty()) return true;
        // Lowercase the query once, not once per directory entry.
        if (!treeQuery.equals(fmQueryLowerFor)) {
            fmQueryLowerFor = treeQuery;
            fmQueryLowerCache = treeQuery.toLowerCase(
                    java.util.Locale.ROOT);
        }
        return fmQueryMatch(name, fmQueryLowerCache);
    }

    // Drawer rows are scanned off the UI thread (listFiles / SAF
    // query, stat snapshot, sort, meta strings) and built in
    // batches, mirroring DirectoryActivity; the old list stays
    // visible until the swap, and a newer render supersedes an
    // in-flight scan via fmRenderGen.
    private static final class FmDrawerRow {
        final File file;
        final DirectoryActivity.Doc doc;
        final String name;
        final String sub;
        final boolean isDir;
        final boolean hl;
        final String key;
        FmDrawerRow(File file, DirectoryActivity.Doc doc, String name,
                    String sub, boolean isDir, boolean hl, String key) {
            this.file = file; this.doc = doc; this.name = name;
            this.sub = sub; this.isDir = isDir; this.hl = hl;
            this.key = key;
        }
    }

    private void renderTree() {
        if (treeContainer == null) return;
        fmPendingRows = null;
        final int gen = ++fmRenderGen;
        int keepY = fmDesiredScroll >= 0 ? fmDesiredScroll
                : fmScrollView != null ? fmScrollView.getScrollY() : 0;
        fmDesiredScroll = -1;
        if (showBookmarks) {
            fmHighlightRow = null;
            treeContainer.removeAllViews();
            renderFmBookmarks();
            postFmScrollRestore(gen, keepY);
            return;
        }
        final boolean ext = fmExternal;
        final File scanDir = ext ? null : treeRootDir();
        final String treeUri = fmExtTreeUri;
        final String docId = ext ? fmCurrentDocId() : null;
        final String q = treeQuery;
        final boolean selMode = fmSelectMode;
        final String hl = fmHighlight;
        final String curPath = filePath;
        final Uri curUri = fileUri;
        final int trailSize = fmExtTrailIds.size();
        final boolean wantHl = fmScrollToHighlight;
        Thread t = new Thread(() -> {
            List<FmDrawerRow> rows;
            String upSub;
            try {
                if (ext) {
                    upSub = !selMode && q.isEmpty()
                            ? (trailSize > 1 ? "返回上一级" : "返回") : null;
                    rows = scanFmExternal(treeUri, docId, q, hl, curUri, gen);
                } else {
                    boolean atRoot = "/storage/emulated/0".equals(
                            scanDir.getAbsolutePath());
                    upSub = !selMode && q.isEmpty()
                            ? (atRoot ? "返回"
                                    : isProjectsRootOrAncestor(scanDir)
                                            ? "返回内部存储" : "返回上一级")
                            : null;
                    rows = scanFmInternal(scanDir, q, hl, curPath, gen);
                }
            } catch (Exception e) {
                rows = new ArrayList<>();
                upSub = null;
            }
            if (rows == null) return; // superseded mid-scan
            final List<FmDrawerRow> result = rows;
            final String up = upSub;
            runOnUiThread(() -> {
                if (gen != fmRenderGen || isFinishing() || isDestroyed()
                        || treeContainer == null) return;
                applyFmScan(result, up, q, gen, keepY, wantHl);
            });
        });
        t.setDaemon(true);
        t.start();
    }

    private static boolean fmQueryMatch(String name, String lowerQ) {
        if (lowerQ.isEmpty()) return true;
        // ASCII fast path (289 hot-path), same as
        // DirectoryActivity.matchesQuery: no per-entry
        // toLowerCase copy during drawer search scans;
        // non-ASCII keeps Locale.ROOT semantics.
        if (isAsciiText(name) && isAsciiText(lowerQ)) {
            int max = name.length() - lowerQ.length();
            for (int i = 0; i <= max; i++) {
                if (name.regionMatches(true, i, lowerQ, 0,
                        lowerQ.length())) return true;
            }
            return false;
        }
        return name.toLowerCase(java.util.Locale.ROOT)
                .contains(lowerQ);
    }

    private static boolean isAsciiText(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > 127) return false;
        }
        return true;
    }

    private List<FmDrawerRow> scanFmInternal(File dir, String q,
            String hl, String curPath, int gen) {
        String lowerQ = q.toLowerCase(java.util.Locale.ROOT);
        File[] kids = dir.listFiles();
        List<File> sorted = new ArrayList<>();
        java.util.Map<File, Boolean> dirSnap = new java.util.HashMap<>();
        if (kids != null) {
            int seen = 0;
            for (File k : kids) {
                if ((++seen & 63) == 0 && gen != fmRenderGen) return null;
                String n = k.getName();
                if (n.equals(".git") || n.equals("__pycache__")
                        || n.equals(".external")) continue;
                if (!fmQueryMatch(n, lowerQ)) continue;
                sorted.add(k);
                dirSnap.put(k, k.isDirectory());
            }
        }
        sorted.sort((a, b) -> {
            boolean ad = dirSnap.get(a), bd = dirSnap.get(b);
            if (ad != bd) return ad ? -1 : 1;
            return a.getName().compareToIgnoreCase(b.getName());
        });
        String curCanon = curPath != null ? canonicalPath(curPath) : null;
        // Basename prefilter (291 hot-path): canonicalPath()
        // hits the filesystem and ran for every row of every
        // drawer scan/search keystroke, though at most one row
        // can be the current file. A direct string hit is
        // exact (canonical form is idempotent); otherwise only
        // a same-named row can canonicalize to curCanon, bar a
        // differently-named symlink to the current file, whose
        // row would merely lose the current highlight.
        String curName = curCanon == null ? null
                : curCanon.substring(
                        curCanon.lastIndexOf(File.separator) + 1);
        List<FmDrawerRow> rows = new ArrayList<>(sorted.size());
        int seen = 0;
        for (File kid : sorted) {
            if ((++seen & 63) == 0 && gen != fmRenderGen) return null;
            boolean isDir = dirSnap.get(kid);
            String key = kid.getAbsolutePath();
            boolean current = curCanon != null
                    && (key.equals(curCanon)
                            || (kid.getName().equals(curName)
                                    && canonicalPath(key)
                                            .equals(curCanon)));
            String[] names = isDir ? kid.list() : null;
            rows.add(new FmDrawerRow(kid, null, kid.getName(),
                    DirectoryActivity.fmMeta(kid.lastModified(), isDir,
                            // fmMeta ignores size for folders;
                            // don't stat it (291 hot-path).
                            isDir ? 0 : kid.length(),
                            names != null ? names.length : -1),
                    isDir, key.equals(hl) || current, key));
        }
        return rows;
    }

    private List<FmDrawerRow> scanFmExternal(String treeUri, String docId,
            String q, String hl, Uri curUri, int gen) {
        String lowerQ = q.toLowerCase(java.util.Locale.ROOT);
        List<DirectoryActivity.Doc> docs = DirectoryActivity
                .listChildrenOf(this, Uri.parse(treeUri), docId);
        docs.sort((a, b) -> {
            if (a.isDir != b.isDir) return a.isDir ? -1 : 1;
            return a.name.compareToIgnoreCase(b.name);
        });
        List<FmDrawerRow> rows = new ArrayList<>(docs.size());
        int seen = 0;
        for (DirectoryActivity.Doc d : docs) {
            if ((++seen & 63) == 0 && gen != fmRenderGen) return null;
            if (d.name.equals(".git") || d.name.equals("__pycache__")) {
                continue;
            }
            if (!fmQueryMatch(d.name, lowerQ)) continue;
            boolean current = curUri != null && curUri.equals(d.uri);
            rows.add(new FmDrawerRow(null, d, d.name,
                    DirectoryActivity.fmMeta(d.lastModified, d.isDir,
                            d.size, -1),
                    d.isDir, d.uri.toString().equals(hl) || current,
                    d.documentId));
        }
        return rows;
    }

    private void applyFmScan(List<FmDrawerRow> rows, String upSub,
            String q, int gen, int keepY, boolean wantHl) {
        fmLastRows = rows;
        fmHighlightRow = null;
        treeContainer.removeAllViews();
        if (upSub != null) {
            addFmRow(DirectoryActivity.fmRow(this, "..", upSub,
                    true, false, null,
                    () -> { if (!fmGoUp()) setSidePanel(null); },
                    null), false);
        }
        if (rows.isEmpty()) {
            treeContainer.addView(Ui.emptyState(this, R.drawable.ic_folder,
                    q.isEmpty() ? "文件夹是空的"
                            : "没有匹配「" + q + "」的文件",
                    q.isEmpty() ? "也可能是无权限被系统隐藏了文件，可授权所有文件访问。点右上角菜单新建文件。"
                            : "搜索只查当前目录，不含子文件夹"));
            postFmScrollRestore(gen, keepY);
            return;
        }
        int first = 48;
        if (wantHl) {
            for (int i = 0; i < rows.size(); i++) {
                if (rows.get(i).hl) {
                    first = Math.max(first, i + 24);
                    break;
                }
            }
        } else if (keepY > 0) {
            first = Math.max(first,
                    keepY / Math.max(1, Ui.dp(this, 50)) + 24);
        }
        first = Math.min(first, rows.size());
        buildFmRows(rows, 0, first);
        postFmScrollRestore(gen, keepY);
        if (first < rows.size()) postFmRowBatch(rows, first, gen);
    }

    private void buildFmRows(List<FmDrawerRow> rows, int from, int to) {
        for (int i = from; i < to; i++) {
            FmDrawerRow r = rows.get(i);
            addFmRow(DirectoryActivity.fmRow(this, r.name, r.sub, r.isDir,
                    r.hl, fmSelectMode ? fmSelected.contains(r.key) : null,
                    r.file != null
                            ? () -> onFmInternalClick(r.file)
                            : () -> onFmExternalClick(r.doc),
                    () -> onFmLongPress(r.key), r.file), r.hl, r.key);
        }
    }

    private void postFmRowBatch(List<FmDrawerRow> rows, int from, int gen) {
        fmPendingRows = rows;
        fmPendingFrom = from;
        fmPendingGen = gen;
        treeContainer.post(this::maybeBuildMoreFmRows);
    }

    /** Windowed drawer rows: build more only near the bottom. */
    private void maybeBuildMoreFmRows() {
        if (fmPendingRows == null || fmPendingGen != fmRenderGen
                || isFinishing() || isDestroyed()
                || fmScrollView == null || treeContainer == null) return;
        int viewport = fmScrollView.getHeight();
        if (viewport <= 0) return;
        int remaining = treeContainer.getHeight()
                - (fmScrollView.getScrollY() + viewport);
        if (remaining > viewport * 2) return;
        int to = Math.min(fmPendingRows.size(), fmPendingFrom + 32);
        buildFmRows(fmPendingRows, fmPendingFrom, to);
        fmPendingFrom = to;
        if (fmPendingFrom >= fmPendingRows.size()) {
            fmPendingRows = null;
        } else {
            treeContainer.post(this::maybeBuildMoreFmRows);
        }
    }

    private void postFmScrollRestore(int gen, int keepY) {
        if (fmScrollView == null) return;
        final ScrollView sv = fmScrollView;
        sv.post(() -> {
            if (gen != fmRenderGen) return;
            if (fmScrollToHighlight && fmHighlightRow != null) {
                fmScrollToHighlight = false;
                sv.scrollTo(0, Math.max(0,
                        fmHighlightRow.getTop() - Ui.dp(this, 72)));
            } else {
                sv.scrollTo(0, keepY);
            }
            saveFmScroll();
        });
    }

    private void addFmRow(View row, boolean highlighted) {
        treeContainer.addView(row);
        if (highlighted) fmHighlightRow = row;
        View line = Ui.divider(this);
        LinearLayout.LayoutParams lp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, Ui.dp(this, 1) / 2));
        lp.setMarginStart(Ui.dp(this, 52));
        line.setLayoutParams(lp);
        treeContainer.addView(line);
    }

    private void addFmRow(View row, boolean hl, String key) {
        row.setTag(key);
        addFmRow(row, hl);
    }

    private void onFmInternalClick(File kid) {
        if (fmSelectMode) {
            toggleFmSelected(kid.getAbsolutePath());
            return;
        }
        if (kid.isDirectory()) {
            enterFmInternal(kid);
        } else if (DirectoryActivity.isZipName(kid.getName())) {
            fmHighlight = kid.getAbsolutePath();
            renderTree();
            promptUnzipInternal(Arrays.asList(kid));
        } else {
            // Open the file; the manager keeps folder + scroll for
            // the next time it is shown.
            saveFmScroll();
            fmHighlight = kid.getAbsolutePath();
            syncFmState();
            openTreeFile(kid);
        }
    }

    private void onFmExternalClick(DirectoryActivity.Doc d) {
        if (fmSelectMode) {
            toggleFmSelected(d.documentId);
            return;
        }
        if (d.isDir) {
            saveFmScroll();
            fmExtTrailIds.add(d.documentId);
            fmExtTrailNames.add(d.name);
            treeQuery = "";
            fmHighlight = "";
            clearFmSelection();
            refreshFileTree();
        } else if (DirectoryActivity.isZipName(d.name)) {
            fmHighlight = d.uri.toString();
            renderTree();
            promptUnzipExternal(Arrays.asList(d));
        } else if (!mediaKind(d.name).isEmpty()) {
            // vc376: preview without closing the drawer
            fmHighlight = d.uri.toString();
            renderTree();
            showMediaPreview(null, d.uri, d.name);
        } else {
            saveFmScroll();
            fmHighlight = d.uri.toString();
            syncFmState();
            setSidePanel(null);
            openUriTab(d.uri, d.name, fmExtTreeUri, fmExtProject, true);
        }
    }

    /** vc376: in-app image/video preview (downsampled image with
     *  EXIF rotation, VideoView with controls; playback stops
     *  when the dialog dismisses). */
    private void showMediaPreview(File file, Uri uri, String name) {
        String kind = mediaKind(name);
        if (kind.isEmpty()) return;
        LinearLayout col = Ui.col(this);
        if ("video".equals(kind)) {
            android.widget.VideoView vv =
                    new android.widget.VideoView(this);
            android.widget.MediaController mc =
                    new android.widget.MediaController(this);
            mc.setAnchorView(vv);
            vv.setMediaController(mc);
            vv.setOnErrorListener((mp, what, extra) -> {
                Ui.notice(this, "这个视频播放不了（编码不支持）");
                return true;
            });
            if (file != null) vv.setVideoPath(file.getAbsolutePath());
            else vv.setVideoURI(uri);
            col.addView(vv, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Ui.dp(this, 280)));
            Dialog dlg = Ui.showDialog(this, name, null, col,
                    new String[]{"关闭"}, null,
                    new Ui.DialogButton[]{null});
            if (dlg != null) {
                dlg.setOnDismissListener(d -> {
                    try { vv.stopPlayback(); } catch (Exception ignored) { }
                });
            }
            vv.setOnPreparedListener(mp -> vv.start());
            return;
        }
        ImageView iv = new ImageView(this);
        iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setContentDescription(name);
        col.addView(iv, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        Ui.showDialog(this, name, null, col,
                new String[]{"关闭"}, null, new Ui.DialogButton[]{null});
        // Decode off the UI thread, downsampled to <=1024px.
        new Thread(() -> {
            android.graphics.Bitmap bmp = null;
            try {
                android.graphics.BitmapFactory.Options o =
                        new android.graphics.BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                if (file != null) {
                    android.graphics.BitmapFactory.decodeFile(
                            file.getAbsolutePath(), o);
                } else {
                    try (InputStream in = getContentResolver()
                            .openInputStream(uri)) {
                        android.graphics.BitmapFactory
                                .decodeStream(in, null, o);
                    }
                }
                int sample = 1;
                while (o.outWidth / (sample * 2) >= 1024
                        || o.outHeight / (sample * 2) >= 1024) {
                    sample *= 2;
                }
                o.inJustDecodeBounds = false;
                o.inSampleSize = sample;
                if (file != null) {
                    bmp = android.graphics.BitmapFactory.decodeFile(
                            file.getAbsolutePath(), o);
                    bmp = DirectoryActivity.rotateExif(file, bmp);
                } else {
                    try (InputStream in = getContentResolver()
                            .openInputStream(uri)) {
                        bmp = android.graphics.BitmapFactory
                                .decodeStream(in, null, o);
                    }
                }
            } catch (Throwable ignored) { bmp = null; }
            final android.graphics.Bitmap done = bmp;
            ui.post(() -> {
                if (done != null) iv.setImageBitmap(done);
                else Ui.notice(this, "这张图片预览不了（文件可能已损坏）");
            });
        }, "yupy-media-preview").start();
    }

    private void openTreeFile(File f) {
        // vc376: shared classification; media previews in place.
        if (!mediaKind(f.getName()).isEmpty()) {
            showMediaPreview(f, null, f.getName());
            return;
        }
        if (!isTextFileName(f.getName())) {
            Ui.notice(this, "这个文件不是文本，编辑器打不开");
            return;
        }
        if (f.length() > EDITOR_MAX_BYTES) {
            Ui.notice(this, "文件太大，无法在编辑器打开："
                    + f.getName() + "（上限 "
                    + (EDITOR_MAX_BYTES / 1024 / 1024) + "MB）");
            return;
        }
        setSidePanel(null);
        openFile(f, true);
    }

    // ----- multi-select (long-press) + bottom selection bar actions -----

    private void onFmLongPress(String key) {
        if (showBookmarks) return;
        if (!fmSelectMode) {
            fmSelectMode = true;
            fmSelected.clear();
            fmSelected.add(key);
        } else if (!fmSelected.remove(key)) {
            fmSelected.add(key);
        }
        if (fmSelected.isEmpty()) fmSelectMode = false;
        DirectoryActivity.writeFmSelection(this, fmSelectMode, fmSelected);
        renderTree();
        rebuildFmFooter();
        updateFmTitle();
    }

    private void toggleFmSelected(String key) {
        if (!fmSelected.remove(key)) fmSelected.add(key);
        if (fmSelected.isEmpty()) {
            fmSelectMode = false;
            renderTree();
        } else if (treeContainer != null) {
            for (int i = 0; i < treeContainer.getChildCount(); i++) {
                View row = treeContainer.getChildAt(i);
                if (key.equals(row.getTag())) {
                    DirectoryActivity.updateFmRowSelection(row,
                            fmSelected.contains(key));
                    break;
                }
            }
        }
        DirectoryActivity.writeFmSelection(this, fmSelectMode, fmSelected);
        rebuildFmFooter();
        updateFmTitle();
    }

    private void selectAllFmVisible() {
        // From the last scan's rows: no second listFiles/SAF
        // scan, and selection matches exactly what is shown.
        fmSelected.clear();
        if (fmLastRows != null) {
            for (FmDrawerRow r : fmLastRows) fmSelected.add(r.key);
        }
        fmSelectMode = !fmSelected.isEmpty();
        refreshFmSelectionInPlace();
        rebuildFmFooter();
        updateFmTitle();
    }

    /** Update built rows' checkboxes in place; pending rows
     *  read fmSelected when built. Falls back to a rescan
     *  render only when leaving select mode (checkboxes must
     *  disappear) or no scan is cached. */
    private void refreshFmSelectionInPlace() {
        if (!fmSelectMode || fmLastRows == null || treeContainer == null) {
            renderTree();
            return;
        }
        for (int i = 0; i < treeContainer.getChildCount(); i++) {
            View row = treeContainer.getChildAt(i);
            Object tag = row.getTag();
            if (tag instanceof String) {
                DirectoryActivity.updateFmRowSelection(row,
                        fmSelected.contains(tag));
            }
        }
    }

    private List<File> fmSelectedFiles() {
        List<File> out = new ArrayList<>();
        for (String p : fmSelected) {
            File f = new File(p);
            if (f.exists()) out.add(f);
        }
        return out;
    }

    private List<DirectoryActivity.Doc> fmSelectedDocs() {
        List<DirectoryActivity.Doc> out = new ArrayList<>();
        if (fmLastRows != null) {
            for (FmDrawerRow r : fmLastRows) {
                if (r.doc != null && fmSelected.contains(r.key)) {
                    out.add(r.doc);
                }
            }
            return out;
        }
        for (DirectoryActivity.Doc d : DirectoryActivity.listChildrenOf(
                this, Uri.parse(fmExtTreeUri), fmCurrentDocId())) {
            if (fmSelected.contains(d.documentId)) out.add(d);
        }
        return out;
    }

    private void compressFmSelected() {
        if (fmExternal) {
            List<DirectoryActivity.Doc> docs = fmSelectedDocs();
            if (docs.isEmpty()) { Ui.notice(this, "先选择文件"); return; }
            String def = docs.size() == 1
                    ? DirectoryActivity.zipBaseName(docs.get(0).name)
                            + ".zip" : "压缩包.zip";
            Ui.showInputDialog(this, "压缩为", "压缩包文件名", def, "压缩",
                    value -> {
                        String name = Io.sanitizeName(
                                value != null ? value.trim() : "", def);
                        if (!DirectoryActivity.isZipName(name)) {
                            name += ".zip";
                        }
                        final String zipName = name;
                        final String parentId = fmCurrentDocId();
                        final String tree = fmExtTreeUri;
                        Ui.notice(this, "正在压缩…");
                        new Thread(() -> {
                            try {
                                String actual = DirectoryActivity
                                        .zipExternal(this,
                                                Uri.parse(tree), docs,
                                                parentId, zipName);
                                ui.post(() -> {
                                    clearFmSelection();
                                    refreshFileTree();
                                    Ui.notice(this,
                                            "已压缩为 " + actual);
                                });
                            } catch (Exception e) {
                                ui.post(() -> Ui.notice(this,
                                        "压缩失败：" + e.getMessage()));
                            }
                        }).start();
                    });
            return;
        }
        List<File> files = fmSelectedFiles();
        if (files.isEmpty()) { Ui.notice(this, "先选择文件"); return; }
        String def = files.size() == 1
                ? DirectoryActivity.zipBaseName(files.get(0).getName())
                        + ".zip" : "压缩包.zip";
        Ui.showInputDialog(this, "压缩为", "压缩包文件名", def, "压缩",
                value -> {
                    String name = Io.sanitizeName(
                            value != null ? value.trim() : "", def);
                    if (!DirectoryActivity.isZipName(name)) name += ".zip";
                    File dest = DirectoryActivity.uniqueChild(
                            treeRootDir(), name);
                    Ui.notice(this, "正在压缩…");
                    new Thread(() -> {
                        try {
                            int n = DirectoryActivity.zipFiles(files, dest);
                            ui.post(() -> {
                                clearFmSelection();
                                fmHighlight = dest.getAbsolutePath();
                                refreshFileTree();
                                Ui.notice(this, "已压缩 " + n + " 项为 "
                                        + dest.getName());
                            });
                        } catch (Exception e) {
                            ui.post(() -> Ui.notice(this,
                                    "压缩失败：" + e.getMessage()));
                        }
                    }).start();
                });
    }

    private void unzipFmSelected() {
        if (fmExternal) {
            List<DirectoryActivity.Doc> zips = new ArrayList<>();
            for (DirectoryActivity.Doc d : fmSelectedDocs()) {
                if (!d.isDir && DirectoryActivity.isZipName(d.name)) {
                    zips.add(d);
                }
            }
            if (zips.isEmpty()) {
                Ui.notice(this, "先选择 .zip 压缩包");
                return;
            }
            promptUnzipExternal(zips);
        } else {
            List<File> zips = new ArrayList<>();
            for (File f : fmSelectedFiles()) {
                if (f.isFile() && DirectoryActivity.isZipName(
                        f.getName())) {
                    zips.add(f);
                }
            }
            if (zips.isEmpty()) {
                Ui.notice(this, "先选择 .zip 压缩包");
                return;
            }
            promptUnzipInternal(zips);
        }
    }

    private void promptUnzipInternal(List<File> zips) {
        String label = zips.size() == 1 ? zips.get(0).getName()
                : zips.size() + " 个压缩包";
        Ui.showDialog(this, "解压 " + label,
                "解压到当前目录，或每个压缩包一个同名文件夹。同名文件不覆盖，自动改名。",
                null, new String[]{"取消", "当前目录", "同名文件夹"}, null,
                new Ui.DialogButton[]{null,
                        () -> runUnzipInternal(zips, false),
                        () -> runUnzipInternal(zips, true)});
    }

    private void runUnzipInternal(List<File> zips, boolean toFolder) {
        Ui.notice(this, "正在解压…");
        File destBase = treeRootDir();
        new Thread(() -> {
            int total = 0;
            int failed = 0;
            String firstError = "";
            File firstDest = null;
            for (File zip : zips) {
                try {
                    File dest = toFolder
                            ? DirectoryActivity.uniqueChild(destBase,
                                    DirectoryActivity.zipBaseName(
                                            zip.getName()))
                            : destBase;
                    if (firstDest == null) firstDest = dest;
                    total += DirectoryActivity.unzipFile(zip, dest);
                } catch (Exception e) {
                    failed++;
                    if (firstError.isEmpty()) {
                        firstError = zip.getName() + "："
                                + e.getMessage();
                    }
                }
            }
            final int done = total;
            final int bad = failed;
            final String err = firstError;
            final File hl = toFolder ? firstDest : null;
            ui.post(() -> {
                clearFmSelection();
                if (hl != null) fmHighlight = hl.getAbsolutePath();
                refreshFileTree();
                Ui.notice(this, bad == 0
                        ? "已解压 " + done + " 个文件"
                        : "已解压 " + done + " 个文件，"
                                + bad + " 个压缩包失败（"
                                + err + "）");
            });
        }).start();
    }

    private void promptUnzipExternal(List<DirectoryActivity.Doc> zips) {
        String label = zips.size() == 1 ? zips.get(0).name
                : zips.size() + " 个压缩包";
        Ui.showDialog(this, "解压 " + label,
                "解压到当前目录，或每个压缩包一个同名文件夹。",
                null, new String[]{"取消", "当前目录", "同名文件夹"}, null,
                new Ui.DialogButton[]{null,
                        () -> runUnzipExternal(zips, false),
                        () -> runUnzipExternal(zips, true)});
    }

    private void runUnzipExternal(List<DirectoryActivity.Doc> zips,
                                  boolean toFolder) {
        Ui.notice(this, "正在解压…");
        final String parentId = fmCurrentDocId();
        final String tree = fmExtTreeUri;
        new Thread(() -> {
            int total = 0;
            int failed = 0;
            String firstError = "";
            for (DirectoryActivity.Doc zip : zips) {
                try {
                    total += DirectoryActivity.unzipExternal(this,
                            Uri.parse(tree), zip, parentId,
                            toFolder ? DirectoryActivity.zipBaseName(
                                    zip.name) : null);
                } catch (Exception e) {
                    failed++;
                    if (firstError.isEmpty()) {
                        firstError = zip.name + "："
                                + e.getMessage();
                    }
                }
            }
            final int done = total;
            final int bad = failed;
            final String err = firstError;
            ui.post(() -> {
                clearFmSelection();
                refreshFileTree();
                Ui.notice(this, bad == 0
                        ? "已解压 " + done + " 个文件"
                        : "已解压 " + done + " 个文件，"
                                + bad + " 个压缩包失败（"
                                + err + "）");
            });
        }).start();
    }

    private boolean fmHasClipboard() {
        if (fmExternal) {
            return fmClipDocs != null && !fmClipDocs.isEmpty()
                    && fmExtTreeUri != null
                    && fmExtTreeUri.equals(fmClipDocsTree);
        }
        return fmClipFiles != null && !fmClipFiles.isEmpty()
                || !DirectoryActivity.readFmClipboard(this).isEmpty();
    }

    private void fmSelectionMoreMenu(View anchor) {
        if (fmExternal) {
            List<DirectoryActivity.Doc> docs = fmSelectedDocs();
            if (docs.isEmpty()) return;
            List<Ui.MenuItem> items = new ArrayList<>();
            if (docs.size() == 1) {
                DirectoryActivity.Doc d = docs.get(0);
                items.add(new Ui.MenuItem(
                        d.isDir ? R.drawable.ic_folder : R.drawable.ic_open,
                        d.isDir ? "进入文件夹" : "打开", () -> {
                            clearFmSelection();
                            onFmExternalClick(d);
                        }));
                if (d.isDir) {
                    items.add(new Ui.MenuItem(R.drawable.ic_plus,
                            "在此新建文件",
                            () -> promptCreateExternal(d.documentId, false)));
                    items.add(new Ui.MenuItem(R.drawable.ic_folder,
                            "在此新建文件夹",
                            () -> promptCreateExternal(d.documentId, true)));
        items.add(new Ui.MenuItem(R.drawable.ic_bookmark, "加入书签",
                            () -> {
                                boolean added =
                                        DirectoryActivity.addExtBookmark(
                                                this, d.name, fmExtTreeUri,
                                                d.documentId, fmExtProject);
                                Ui.notice(this,
                                        added ? "已加入书签" : "已在书签中");
                            }));
                    if (fmHasClipboard()) {
                        items.add(new Ui.MenuItem(R.drawable.ic_paste,
                                "粘贴到此",
                                () -> pasteExternal(d.documentId)));
                    }
                }
                items.add(new Ui.MenuItem(R.drawable.ic_edit, "重命名",
                        () -> promptRenameExternal(d)));
            }
            PyFileActions.addExternalItems(this, items, docs, () -> {
                clearFmSelection();
                refreshFileTree();
            });
            items.add(new Ui.MenuItem(R.drawable.ic_copy, "复制", () -> {
                fmClipDocs = docs;
                fmClipDocsCut = false;
                fmClipDocsTree = fmExtTreeUri;
                clearFmSelection();
                refreshFileTree();
                Ui.notice(this, "已复制 " + docs.size() + " 项");
            }));
            items.add(new Ui.MenuItem(R.drawable.ic_cut, "剪切", () -> {
                fmClipDocs = docs;
                fmClipDocsCut = true;
                fmClipDocsTree = fmExtTreeUri;
                clearFmSelection();
                refreshFileTree();
                Ui.notice(this, "已剪切 " + docs.size() + " 项");
            }));
            items.add(new Ui.MenuItem(R.drawable.ic_archive, "压缩",
                    this::compressFmSelected));
            items.add(new Ui.MenuItem(R.drawable.ic_unarchive, "解压",
                    this::unzipFmSelected));
            items.add(new Ui.MenuItem(R.drawable.ic_trash, "删除", true,
                    () -> confirmDeleteExternalDocs(docs)));
            Ui.showMenu(this, anchor,
                    docs.size() == 1 ? docs.get(0).name
                            : "已选 " + docs.size() + " 项", items, false);
            return;
        }
        List<File> files = fmSelectedFiles();
        if (files.isEmpty()) return;
        List<Ui.MenuItem> items = new ArrayList<>();
        if (files.size() == 1) {
            File f = files.get(0);
            items.add(new Ui.MenuItem(
                    f.isDirectory() ? R.drawable.ic_folder
                            : R.drawable.ic_open,
                    f.isDirectory() ? "进入文件夹" : "打开", () -> {
                        clearFmSelection();
                        onFmInternalClick(f);
                    }));
            if (f.isDirectory()) {
                items.add(new Ui.MenuItem(R.drawable.ic_plus, "在此新建文件",
                        () -> promptCreateInternal(f, false)));
                items.add(new Ui.MenuItem(R.drawable.ic_folder,
                        "在此新建文件夹",
                        () -> promptCreateInternal(f, true)));
                items.add(new Ui.MenuItem(R.drawable.ic_bookmark, "加入书签",
                        () -> {
                            String p = f.getAbsolutePath();
                            if (prefs.bookmarks().contains(p)) {
                                Ui.notice(this, "已在书签中");
                            } else {
                                prefs.addBookmark(p);
                                Ui.notice(this, "已加入书签");
                            }
                        }));
                if (fmHasClipboard()) {
                    items.add(new Ui.MenuItem(R.drawable.ic_paste, "粘贴到此",
                            () -> pasteInternal(f)));
                }
            }
            items.add(new Ui.MenuItem(R.drawable.ic_copy, "复制路径",
                    () -> copyToolText(f.getAbsolutePath())));
            items.add(new Ui.MenuItem(R.drawable.ic_edit, "重命名",
                    () -> promptRenameInternal(f)));
            PyFileActions.addItems(this, items, f, () -> {
                clearFmSelection();
                refreshFileTree();
            });
        }
        if (files.size() > 1) {
            PyFileActions.addMultiItems(this, items, files, () -> {
                clearFmSelection();
                refreshFileTree();
            });
        }
        items.add(new Ui.MenuItem(R.drawable.ic_copy, "复制", () -> {
            fmClipFiles = files;
            fmClipCut = false;
            DirectoryActivity.writeFmClipboard(this, files, false);
            clearFmSelection();
            refreshFileTree();
            Ui.notice(this, "已复制 " + files.size() + " 项");
        }));
        items.add(new Ui.MenuItem(R.drawable.ic_cut, "剪切", () -> {
            fmClipFiles = files;
            fmClipCut = true;
            DirectoryActivity.writeFmClipboard(this, files, true);
            clearFmSelection();
            refreshFileTree();
            Ui.notice(this, "已剪切 " + files.size() + " 项");
        }));
        items.add(new Ui.MenuItem(R.drawable.ic_archive, "压缩",
                this::compressFmSelected));
        items.add(new Ui.MenuItem(R.drawable.ic_unarchive, "解压",
                this::unzipFmSelected));
        items.add(new Ui.MenuItem(R.drawable.ic_trash, "删除", true,
                () -> confirmDeleteInternalFiles(files)));
        Ui.showMenu(this, anchor,
                files.size() == 1 ? files.get(0).getName()
                        : "已选 " + files.size() + " 项", items, false);
    }

    private void confirmDeleteInternalFiles(List<File> files) {
        // Name the single target (vc360): "删除 1 项？" did not
        // say which file a tab long-press was about to delete.
        Ui.showDialog(this, files.size() == 1
                        ? "删除 " + files.get(0).getName() + "？"
                        : "删除 " + files.size() + " 项？",
                "文件和文件夹及里面全部内容都会删除，不可恢复。",
                null, new String[]{"取消", "删除"},
                new boolean[]{false, true},
                new Ui.DialogButton[]{null, () -> {
                    boolean ok = true;
                    for (File f : files) {
                        String deleted = canonicalPath(
                                f.getAbsolutePath());
                        if (deleteRecursive(f)) {
                            onInternalPathDeleted(deleted);
                        } else {
                            ok = false;
                        }
                    }
                    clearFmSelection();
                    refreshFileTree();
                    Ui.notice(this, ok ? "已删除" : "部分删除失败");
                }});
    }

    private void confirmDeleteExternalDocs(
            List<DirectoryActivity.Doc> docs) {
        Ui.showDialog(this, docs.size() == 1
                        ? "删除 " + docs.get(0).name + "？"
                        : "删除 " + docs.size() + " 项？",
                "文件和文件夹及里面全部内容都会删除，不可恢复。",
                null, new String[]{"取消", "删除"},
                new boolean[]{false, true},
                new Ui.DialogButton[]{null, () -> {
                    boolean ok = true;
                    for (DirectoryActivity.Doc d : docs) {
                        try {
                            if (!android.provider.DocumentsContract
                                    .deleteDocument(getContentResolver(),
                                            d.uri)) {
                                ok = false;
                            }
                        } catch (Exception e) {
                            ok = false;
                        }
                    }
                    clearFmSelection();
                    refreshFileTree();
                    Ui.notice(this, ok ? "已删除" : "部分删除失败");
                }});
    }

    // ----- path jump: tap path bar, type, validate, highlight -----

    private void promptFmPathJump() {
        if (showBookmarks) {
            showBookmarks = false;
            refreshFileTree();
            return;
        }
        Ui.showInputDialog(this, "输入路径跳转",
                fmExternal ? "文件夹内相对路径，或内部存储绝对路径"
                        : "目录或文件完整路径",
                fmDisplayPath(), "跳转",
                value -> value == null || value.trim().isEmpty()
                        ? "路径不能为空" : null, value -> {
                    String raw = value != null ? value.trim() : "";
                    if (raw.isEmpty()) return;
                    if (raw.equals("~") || raw.startsWith("~/")) {
                        raw = "/storage/emulated/0" + raw.substring(1);
                    }
                    File asFile = new File(raw);
                    if (asFile.isDirectory()) {
                        enterFmInternal(asFile);
                        return;
                    }
                    if (asFile.isFile()) {
                        jumpFmToFile(asFile);
                        return;
                    }
                    if (!fmExternal && !raw.startsWith("/")) {
                        File rel = new File(treeRootDir(), raw);
                        if (rel.isDirectory()) {
                            enterFmInternal(rel);
                            return;
                        }
                        if (rel.isFile()) {
                            jumpFmToFile(rel);
                            return;
                        }
                    }
                    if (fmExternal && jumpFmExternalPath(raw)) return;
                    Ui.notice(this, "路径不存在：" + raw);
                });
    }

    private void jumpFmToFile(File f) {
        File parent = f.getParentFile();
        if (parent == null) {
            Ui.notice(this, "路径不存在：" + f.getAbsolutePath());
            return;
        }
        saveFmScroll();
        fmExternal = false;
        treeRootOverride = parent;
        treeQuery = "";
        fmHighlight = f.getAbsolutePath();
        showBookmarks = false;
        clearFmSelection();
        fmScrollToHighlight = true;
        refreshFileTree();
        Ui.notice(this, "已定位 " + f.getName());
    }

    private boolean jumpFmExternalPath(String raw) {
        String rel = raw;
        if (fmExtProject != null && rel.startsWith(fmExtProject + "/")) {
            rel = rel.substring(fmExtProject.length() + 1);
        }
        if (rel.startsWith("/")) rel = rel.substring(1);
        if (rel.isEmpty() || rel.equals(fmExtProject)) {
            enterFmExternal(fmExtTreeUri, fmExtProject, null, null);
            return true;
        }
        Uri tree = Uri.parse(fmExtTreeUri);
        String parentId = android.provider.DocumentsContract
                .getTreeDocumentId(tree);
        List<String> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ids.add(parentId);
        names.add(fmExtProject);
        String[] parts = rel.split("/");
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i].trim();
            if (part.isEmpty() || part.equals(".")) continue;
            DirectoryActivity.Doc found = null;
            for (DirectoryActivity.Doc d : DirectoryActivity
                    .listChildrenOf(this, tree, parentId)) {
                if (d.name.equals(part)) { found = d; break; }
            }
            if (found == null) return false;
            boolean last = i == parts.length - 1;
            if (found.isDir) {
                ids.add(found.documentId);
                names.add(found.name);
                parentId = found.documentId;
                if (last) {
                    saveFmScroll();
                    fmExtTrailIds.clear();
                    fmExtTrailIds.addAll(ids);
                    fmExtTrailNames.clear();
                    fmExtTrailNames.addAll(names);
                    treeQuery = "";
                    fmHighlight = "";
                    clearFmSelection();
                    refreshFileTree();
                    return true;
                }
            } else if (last) {
                saveFmScroll();
                fmExtTrailIds.clear();
                fmExtTrailIds.addAll(ids);
                fmExtTrailNames.clear();
                fmExtTrailNames.addAll(names);
                treeQuery = "";
                fmHighlight = found.uri.toString();
                clearFmSelection();
                fmScrollToHighlight = true;
                refreshFileTree();
                Ui.notice(this, "已定位 " + found.name);
                return true;
            } else {
                return false;
            }
        }
        return false;
    }

    // ----- top menu: only the three marked items -----

    private void fileDrawerMenu(View anchor) {
        ensureFmState();
        List<Ui.MenuItem> items = new ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_save_as, "另存为",
                () -> {
                    pendingSaveAs = true;
                    showBookmarks = false;
                    refreshFileTree();
                    Ui.notice(this, "选择文件夹后点底部「另存到此文件夹」");
                }));
        items.add(new Ui.MenuItem(R.drawable.ic_plus, "新建文件", () -> {
            if (fmExternal) {
                promptCreateExternal(fmCurrentDocId(), false);
            } else {
                promptCreateInternal(treeRootDir(), false);
            }
        }));
        items.add(new Ui.MenuItem(R.drawable.ic_folder_plus, "新建文件夹", () -> {
            if (fmExternal) {
                promptCreateExternal(fmCurrentDocId(), true);
            } else {
                promptCreateInternal(treeRootDir(), true);
            }
        }));
        items.add(new Ui.MenuItem(R.drawable.ic_bookmark, "加入书签",
                this::addFmCurrentBookmark));
        Ui.showMenu(this, anchor, null, items, false);
    }

    private void addFmCurrentBookmark() {
        ensureFmState();
        if (fmExternal) {
            String name = fmExtTrailNames.isEmpty() ? fmExtProject
                    : fmExtTrailNames.get(fmExtTrailNames.size() - 1);
            boolean added = DirectoryActivity.addExtBookmark(this, name,
                    fmExtTreeUri, fmCurrentDocId(), fmExtProject);
            Ui.notice(this, added ? "已加入书签" : "已在书签中");
        } else {
            String path = treeRootDir().getAbsolutePath();
            if (prefs.bookmarks().contains(path)) {
                Ui.notice(this, "已在书签中");
            } else {
                prefs.addBookmark(path);
                Ui.notice(this, "已加入书签");
            }
        }
    }

    /** Expand to the full-screen file manager, same directory state. */
    private void openFullscreenFm(boolean reopenDrawer) {
        ensureFmState();
        saveFmScroll();
        syncFmState();
        Intent i = new Intent(this, DirectoryActivity.class);
        // Full-screen manager also locates the current tab file.
        File tabParent = filePath != null
                ? new File(filePath).getParentFile() : null;
        boolean locateTab = !fmSelectMode && tabParent != null
                && tabParent.isDirectory();
        i.putExtra("fm_mode", locateTab ? "internal"
                : fmExternal ? "external" : "internal");
        i.putExtra("fm_path", locateTab ? tabParent.getAbsolutePath()
                : fmExternal ? "" : treeRootDir().getAbsolutePath());
        i.putExtra("fm_tree", fmExternal ? fmExtTreeUri : "");
        i.putExtra("fm_doc", fmExternal ? fmCurrentDocId() : "");
        i.putExtra("fm_project", fmExternal ? fmExtProject : "");
        i.putExtra("fm_highlight", filePath != null ? filePath : fileUri != null ? fileUri.toString() : fmHighlight);
        i.putExtra("fm_trail_ids",
                fmExternal ? DirectoryActivity.joinTrail(fmExtTrailIds)
                        : "");
        i.putExtra("fm_trail_names",
                fmExternal ? DirectoryActivity.joinTrail(fmExtTrailNames)
                        : "");
        i.putExtra("fm_reopen_drawer", reopenDrawer);
        i.putExtra("fm_select_mode", fmSelectMode && !fmSelected.isEmpty());
        i.putStringArrayListExtra("fm_selected",
                new java.util.ArrayList<>(fmSelected));
        if (filePanel != null
                && filePanel.getVisibility() == View.VISIBLE) {
            setSidePanel(null);
        }
        startActivityForResult(i, REQ_DIRECTORY);
    }

    // ----- bookmarks: star opens a menu; manage list long-press menu -----

    private void fmBookmarkMenu(View anchor) {
        ensureFmState();
        List<Ui.MenuItem> items = new ArrayList<>();
        if (showBookmarks) {
            items.add(new Ui.MenuItem(R.drawable.ic_folder, "返回文件管理",
                    () -> {
                        showBookmarks = false;
                        refreshFileTree();
                    }));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_folder, "内部存储",
                "/storage/emulated/0",
                () -> enterFmInternal(new File("/storage/emulated/0"))));
        File download = new File("/storage/emulated/0/Download");
        if (download.isDirectory()) {
            items.add(new Ui.MenuItem(R.drawable.ic_download, "Download",
                    "内部存储 / Download",
                    () -> enterFmInternal(download)));
        }
        File projects = new File(getFilesDir(), "projects");
        items.add(new Ui.MenuItem(R.drawable.ic_folder, "项目目录",
                "App 私有目录", () -> {
                    if (!projects.exists()) projects.mkdirs();
                    enterFmInternal(projects);
                }));
        for (Prefs.ExternalProject e : prefs.externalProjects()) {
            items.add(new Ui.MenuItem(R.drawable.ic_folder, e.name,
                    "外部文件夹",
                    () -> enterFmExternal(e.treeUri, e.name, null, null)));
        }
        for (DirectoryActivity.ExtBookmark b
                : DirectoryActivity.extBookmarks(this)) {
            items.add(new Ui.MenuItem(R.drawable.ic_star, b.name,
                    "书签 · " + (b.project != null ? b.project : ""),
                    () -> enterFmExternal(b.treeUri, b.project, b.docId,
                            b.name)));
        }
        int shown = 0;
        for (String mark : prefs.bookmarks()) {
            if (shown++ >= 20) break;
            File f = new File(mark);
            items.add(new Ui.MenuItem(R.drawable.ic_star, f.getName(),
                    mark, () -> {
                        if (f.isDirectory()) enterFmInternal(f);
                        else Ui.notice(this, "路径不存在：" + mark);
                    }));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_edit, "管理书签…", () -> {
            showBookmarks = true;
            clearFmSelection();
            refreshFileTree();
        }));
        Ui.showMenu(this, anchor, "书签", items, false);
    }

    private void renderFmBookmarks() {
        treeContainer.addView(Ui.sectionTitle(this, "常用路径"));
        String[][] rows = {
                {"内部存储", "/storage/emulated/0"},
                {"Download", "/storage/emulated/0/Download"},
                {"项目目录", new File(getFilesDir(), "projects")
                        .getAbsolutePath()},
        };
        for (String[] row : rows) {
            if (!fmMatchesQuery(row[0]) && !fmMatchesQuery(row[1])) {
                continue;
            }
            File f = new File(row[1]);
            if (!f.isDirectory()) continue;
            addFmRow(DirectoryActivity.fmRowAnchored(this, row[0], row[1], true,
                    false, null, () -> enterFmInternal(f),
                    anchorL19 -> fmBookmarkRowMenu(row[0], row[1], null, anchorL19)), false);
        }
        List<Prefs.ExternalProject> externals = prefs.externalProjects();
        if (!externals.isEmpty()) {
            treeContainer.addView(Ui.sectionTitle(this, "外部文件夹"));
            for (Prefs.ExternalProject e : externals) {
                if (!fmMatchesQuery(e.name)) continue;
                addFmRow(DirectoryActivity.fmRowAnchored(this, e.name,
                        "外部文件夹 · 长按菜单", true, false, null,
                        () -> enterFmExternal(e.treeUri, e.name, null, null),
                        anchorL19 -> Ui.showMenu(this, anchorL19, e.name, Arrays.asList(
                                new Ui.MenuItem(R.drawable.ic_open, "打开",
                                        () -> enterFmExternal(e.treeUri,
                                                e.name, null, null)),
                                new Ui.MenuItem(R.drawable.ic_trash,
                                        "移除记录", true, () ->
                                            Ui.showDialog(this,
                                                    "移除这条记录？",
                                                    "只移除外部文件夹记录，"
                                                            + "文件夹和里面的文件不删。",
                                                    "移除", true, () -> {
                                                        prefs.removeExternalProject(
                                                                e.treeUri);
                                                        renderTree();
                                                    }))), false)), false);
            }
        }
        treeContainer.addView(Ui.sectionTitle(this, "我的书签"));
        List<DirectoryActivity.ExtBookmark> extMarks =
                DirectoryActivity.extBookmarks(this);
        List<String> marks = prefs.bookmarks();
        if (extMarks.isEmpty() && marks.isEmpty()) {
            TextView empty = Ui.text(this,
                    "暂无书签，点右上角菜单「加入书签」", 12, Ui.MUTED, false);
            empty.setPadding(Ui.dp(this, 10), Ui.dp(this, 6),
                    Ui.dp(this, 10), Ui.dp(this, 6));
            treeContainer.addView(empty);
        }
        for (DirectoryActivity.ExtBookmark b : extMarks) {
            if (!fmMatchesQuery(b.name)) continue;
            addFmRow(DirectoryActivity.fmRowAnchored(this, b.name,
                    "外部文件夹 · " + (b.project != null ? b.project : ""),
                    true, false, null,
                    () -> enterFmExternal(b.treeUri, b.project, b.docId,
                            b.name),
                    anchorL19 -> Ui.showMenu(this, anchorL19, b.name, Arrays.asList(
                            new Ui.MenuItem(R.drawable.ic_open, "打开",
                                    () -> enterFmExternal(b.treeUri,
                                            b.project, b.docId, b.name)),
                            new Ui.MenuItem(R.drawable.ic_trash, "删除书签",
                                    true, () -> Ui.showDialog(this,
                                            "删除这个书签？",
                                            "只删除书签，文件夹本身不删。",
                                            "删除", true, () -> {
                                                DirectoryActivity
                                                        .removeExtBookmark(
                                                                this, b.treeUri,
                                                                b.docId);
                                                Ui.notice(this, "已删除书签");
                                                renderTree();
                                            }))), false)), false);
        }
        for (String mark : marks) {
            if (!fmMatchesQuery(mark)) continue;
            File f = new File(mark);
            addFmRow(DirectoryActivity.fmRowAnchored(this, f.getName(), mark, true,
                    false, null,
                    () -> {
                        if (f.isDirectory()) enterFmInternal(f);
                        else Ui.notice(this, "路径不存在：" + mark);
                    },
                    anchorL19 -> fmBookmarkRowMenu(f.getName(), mark, mark, anchorL19)),
                    false);
        }
    }

    private void fmBookmarkRowMenu(String label, String path,
                                   String removablePath, View anchor) {
        List<Ui.MenuItem> items = new ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_open, "打开", () -> {
            File f = new File(path);
            if (f.isDirectory()) enterFmInternal(f);
            else Ui.notice(this, "路径不存在：" + path);
        }));
        items.add(new Ui.MenuItem(R.drawable.ic_copy, "复制路径",
                () -> copyToolText(path)));
        if (removablePath != null) {
            items.add(new Ui.MenuItem(R.drawable.ic_trash, "删除书签",
                    true, () -> Ui.showDialog(this, "删除这个书签？",
                            "只删除书签，文件夹本身不删。",
                            "删除", true, () -> {
                                prefs.removeBookmark(removablePath);
                                Ui.notice(this, "已删除书签");
                                renderTree();
                            })));
        }
        Ui.showMenu(this, anchor, label, items, false);
    }

    private List<File> fmClipFiles;
    private boolean fmClipCut;
    private List<DirectoryActivity.Doc> fmClipDocs;
    private boolean fmClipDocsCut;
    private String fmClipDocsTree;

    private static String remapPathPrefix(String path, String oldPrefix,
                                          String newPrefix) {
        if (path == null) return null;
        String p = canonicalPath(path);
        if (p == null) return path;
        if (p.equals(oldPrefix)) return newPrefix;
        if (p.startsWith(oldPrefix + "/")) {
            return newPrefix + p.substring(oldPrefix.length());
        }
        return path;
    }

    private static boolean pathUnder(String path, String prefix) {
        if (path == null) return false;
        String p = canonicalPath(path);
        return p != null && (p.equals(prefix)
                || p.startsWith(prefix + "/"));
    }

    /** Rename/cut-move of a file or folder: tabs, current file,
     *  drawer root, clipboard and stored paths all follow. */
    private void onInternalPathMoved(String oldPath, String newPath) {
        captureActiveTab();
        for (Tab t : tabs) {
            if (t.filePath != null && pathUnder(t.filePath, oldPath)) {
                t.filePath = remapPathPrefix(t.filePath, oldPath, newPath);
                if (t.filePath.equals(newPath)) {
                    t.displayName = new File(newPath).getName();
                }
            }
        }
        if (filePath != null && pathUnder(filePath, oldPath)) {
            filePath = remapPathPrefix(filePath, oldPath, newPath);
            if (filePath.equals(newPath)) {
                displayName = new File(newPath).getName();
            }
        }
        if (treeRootOverride != null
                && pathUnder(treeRootOverride.getAbsolutePath(), oldPath)) {
            treeRootOverride = new File(remapPathPrefix(
                    treeRootOverride.getAbsolutePath(), oldPath, newPath));
        }
        if (fmClipFiles != null) {
            for (int i = 0; i < fmClipFiles.size(); i++) {
                File c = fmClipFiles.get(i);
                if (pathUnder(c.getAbsolutePath(), oldPath)) {
                    fmClipFiles.set(i, new File(remapPathPrefix(
                            c.getAbsolutePath(), oldPath, newPath)));
                }
            }
        }
        if (fmHighlight != null && pathUnder(fmHighlight, oldPath)) {
            fmHighlight = remapPathPrefix(fmHighlight, oldPath, newPath);
        }
        prefs.remapStoredPaths(oldPath, newPath);
        lastTabSignature = "";
        renderTabs();
        updateTitle();
        persistTabs();
    }

    /** Delete of a file/folder: open tabs under it become unsaved
     *  copies (content kept, path dropped) instead of resurrecting
     *  the deleted file on the next save. */
    private void onInternalPathDeleted(String deletedPath) {
        captureActiveTab();
        for (Tab t : tabs) {
            if (t.filePath != null && pathUnder(t.filePath, deletedPath)) {
                materializeTab(t);
                t.filePath = null;
                t.savedContent = "";
            }
        }
        if (filePath != null && pathUnder(filePath, deletedPath)) {
            filePath = null;
            savedContent = "";
            // The buffer is now an unsaved copy (vc360 device
            // audit): without dropping the cached clean flag
            // the tab/title showed no * after deleting the
            // open file, reading as if the delete had failed.
            dirtyCache = null;
        }
        if (treeRootOverride != null
                && pathUnder(treeRootOverride.getAbsolutePath(), deletedPath)) {
            treeRootOverride = null;
        }
        if (fmClipFiles != null) {
            fmClipFiles.removeIf(c -> pathUnder(
                    c.getAbsolutePath(), deletedPath));
            if (fmClipFiles.isEmpty()) fmClipCut = false;
        }
        fmSelected.removeIf(p -> pathUnder(p, deletedPath));
        if (fmSelected.isEmpty()) fmSelectMode = false;
        if (fmHighlight != null && pathUnder(fmHighlight, deletedPath)) {
            fmHighlight = "";
        }
        prefs.removeStoredPathsUnder(deletedPath);
        lastTabSignature = "";
        renderTabs();
        updateTitle();
        persistTabs();
    }

    private void pasteInternal(File destDir) {
        List<File> sources = fmClipFiles != null && !fmClipFiles.isEmpty()
                ? new ArrayList<>(fmClipFiles)
                : DirectoryActivity.readFmClipboard(this);
        boolean cut = fmClipFiles != null && !fmClipFiles.isEmpty()
                ? fmClipCut : DirectoryActivity.fmClipboardCut(this);
        if (sources.isEmpty()) {
            Ui.notice(this, "剪贴板是空的");
            return;
        }
        Ui.notice(this, "正在粘贴…");
        new Thread(() -> {
            try {
                File last = null;
                List<String[]> moved = new ArrayList<>();
                for (File src : sources) {
                    if (!src.exists()) continue;
                    String srcCanon = src.getCanonicalPath();
                    String destCanon = destDir.getCanonicalPath();
                    if (src.isDirectory() && (destCanon.equals(srcCanon)
                            || destCanon.startsWith(
                                    srcCanon + File.separator))) {
                        throw new IllegalStateException(
                                "不能粘贴到自己或自己的子目录");
                    }
                    File target = DirectoryActivity.uniqueChild(
                            destDir, src.getName());
                    copyRecursive(src, target, new HashSet<>());
                    last = target;
                    if (cut) {
                        if (!deleteRecursive(src)) {
                            throw new IllegalStateException(
                                    "已复制，但原文件删除失败");
                        }
                        moved.add(new String[]{srcCanon,
                                canonicalPath(target.getAbsolutePath())});
                    }
                }
                if (cut) {
                    fmClipFiles = null;
                    fmClipCut = false;
                    DirectoryActivity.writeFmClipboard(this, null, false);
                }
                final File hl = last;
                ui.post(() -> {
                    for (String[] m : moved) {
                        onInternalPathMoved(m[0], m[1]);
                    }
                    clearFmSelection();
                    if (hl != null && destDir.equals(treeRootDir())) {
                        fmHighlight = hl.getAbsolutePath();
                    }
                    refreshFileTree();
                    Ui.notice(this, "已粘贴 " + sources.size() + " 项");
                });
            } catch (Exception e) {
                ui.post(() -> Ui.notice(this,
                        "粘贴失败：" + e.getMessage()));
            }
        }).start();
    }

    private void copyRecursive(File src, File target,
                               java.util.Set<String> visitedDirs)
            throws Exception {
        if (src.isDirectory()) {
            // Symlink cycles must not recurse forever. Ancestor
            // set: a sibling symlink to an already copied folder
            // is a second branch, not a cycle.
            String canon = src.getCanonicalPath();
            if (!visitedDirs.add(canon)) {
                throw new IllegalStateException(
                        "文件夹含循环链接：" + src.getName());
            }
            try {
                if (!target.mkdirs() && !target.isDirectory()) {
                    throw new IllegalStateException("创建文件夹失败");
                }
                File[] kids = src.listFiles();
                if (kids == null) {
                    throw new IllegalStateException(
                            "无法读取文件夹：" + src.getName());
                }
                // Snapshot first: never enumerate a directory that the
                // copy itself is still writing into.
                java.util.List<File> snapshot =
                        new ArrayList<>(java.util.Arrays.asList(kids));
                for (File kid : snapshot) {
                    copyRecursive(kid, new File(target, kid.getName()),
                            visitedDirs);
                }
            } finally {
                visitedDirs.remove(canon);
            }
        } else {
            try (java.io.InputStream in =
                         new java.io.FileInputStream(src);
                 java.io.OutputStream out =
                         new java.io.FileOutputStream(target)) {
                byte[] buf = new byte[65536];
                int len;
                while ((len = in.read(buf)) > 0) out.write(buf, 0, len);
            }
        }
    }

    private boolean deleteRecursive(File f) {
        if (Io.isSymlink(f)) return f.delete();
        boolean ok = true;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids == null) return false;
            for (File kid : kids) {
                if (!deleteRecursive(kid)) ok = false;
            }
        }
        return f.delete() && ok;
    }

    private void confirmDeleteInternal(File f) {
        confirmDeleteInternalFiles(Arrays.asList(f));
    }

    private void pasteExternal(String destDocId) {
        if (fmClipDocs == null || fmClipDocs.isEmpty()) return;
        if (fmClipDocsTree == null
                || !fmClipDocsTree.equals(fmExtTreeUri)) {
            Ui.notice(this, "剪贴板来自其他文件夹，请在原文件夹内粘贴");
            return;
        }
        List<DirectoryActivity.Doc> sources = new ArrayList<>(fmClipDocs);
        boolean cut = fmClipDocsCut;
        String srcTree = fmExtTreeUri;
        Ui.notice(this, "正在粘贴…");
        new Thread(() -> {
            try {
                for (DirectoryActivity.Doc src : sources) {
                    if (src.isDir && (destDocId.equals(src.documentId)
                            || destDocId.startsWith(
                                    src.documentId + "/"))) {
                        throw new IllegalStateException(
                                "不能粘贴到自己或自己的子目录");
                    }
                    copyExternal(src, destDocId, srcTree,
                            new HashSet<>());
                    if (cut && !android.provider.DocumentsContract
                            .deleteDocument(getContentResolver(), src.uri)) {
                        throw new IllegalStateException(
                                "已复制，但原文件删除失败");
                    }
                }
                if (cut) {
                    fmClipDocs = null;
                    fmClipDocsCut = false;
                    fmClipDocsTree = null;
                }
                ui.post(() -> {
                    clearFmSelection();
                    refreshFileTree();
                    Ui.notice(this, "已粘贴 " + sources.size() + " 项");
                });
            } catch (Exception e) {
                ui.post(() -> Ui.notice(this,
                        "粘贴失败：" + e.getMessage()));
            }
        }).start();
    }

    private void copyExternal(DirectoryActivity.Doc src, String parentDocId,
                              String srcTree,
                              java.util.Set<String> visitedDirs)
            throws Exception {
        Uri parentUri = android.provider.DocumentsContract
                .buildDocumentUriUsingTree(Uri.parse(srcTree), parentDocId);
        String mime = src.isDir
                ? android.provider.DocumentsContract.Document.MIME_TYPE_DIR
                : src.mime != null && !src.mime.isEmpty() ? src.mime
                : src.name.toLowerCase(java.util.Locale.ROOT)
                        .endsWith(".py") ? "text/x-python" : "text/plain";
        Uri created = android.provider.DocumentsContract.createDocument(
                getContentResolver(), parentUri, mime, src.name);
        if (created == null) throw new IllegalStateException("创建失败");
        try {
            if (src.isDir) {
                if (!visitedDirs.add(src.documentId)) {
                    throw new IllegalStateException(
                            "文件夹含循环链接：" + src.name);
                }
                try {
                    String newDocId = android.provider.DocumentsContract
                            .getDocumentId(created);
                    for (DirectoryActivity.Doc kid : DirectoryActivity
                            .listChildrenOfStrict(this, Uri.parse(srcTree),
                                    src.documentId)) {
                        copyExternal(kid, newDocId, srcTree, visitedDirs);
                    }
                } finally {
                    visitedDirs.remove(src.documentId);
                }
            } else {
                try (java.io.InputStream in = getContentResolver()
                             .openInputStream(src.uri);
                     java.io.OutputStream out = getContentResolver()
                             .openOutputStream(created)) {
                    if (in == null || out == null) {
                        throw new IllegalStateException(
                                "无法打开文件：" + src.name);
                    }
                    byte[] buf = new byte[65536];
                    int len;
                    long total = 0;
                    while ((len = in.read(buf)) > 0) {
                        out.write(buf, 0, len);
                        total += len;
                    }
                    out.flush();
                    if (src.size > 0 && total != src.size) {
                        throw new IllegalStateException(
                                "复制不完整：" + src.name);
                    }
                }
            }
        } catch (Exception e) {
            // Roll back the half-copied document.
            try {
                android.provider.DocumentsContract.deleteDocument(
                        getContentResolver(), created);
            } catch (Exception ignored) {}
            throw e;
        }
    }

    private void confirmDeleteExternal(DirectoryActivity.Doc d) {
        confirmDeleteExternalDocs(Arrays.asList(d));
    }

    private void promptCreateInternal(File dir, boolean folder) {
        Ui.showInputDialog(this, folder ? "新建文件夹" : "新建文件",
                folder ? "文件夹名" : "文件名，如 helper.py（可带子目录/）",
                "", "创建", value -> {
                    String raw = value == null ? "" : value.trim();
                    if (raw.isEmpty()) return "名字不能为空";
                    File target = dir;
                    for (String part : raw.split("/")) {
                        if (part.trim().isEmpty()) continue;
                        target = new File(target,
                                Io.sanitizeName(part, "file"));
                    }
                    return target.exists() ? "已存在：" + target.getName() : null;
                }, value -> {
                    String raw = value == null ? "" : value.trim();
                    if (raw.isEmpty()) return;
                    File target = dir;
                    for (String part : raw.split("/")) {
                        if (part.trim().isEmpty()) continue;
                        target = new File(target,
                                Io.sanitizeName(part, "file"));
                    }
                    if (target.exists()) {
                        Ui.notice(this, "已存在：" + target.getName());
                        return;
                    }
                    try {
                        if (folder) {
                            if (!target.mkdirs()) {
                                throw new IllegalStateException("创建失败");
                            }
                            clearFmSelection();
                            treeQuery = "";
                            if (!dir.equals(treeRootDir())) {
                                fmExternal = false;
                                treeRootOverride = dir;
                                showBookmarks = false;
                            }
                            fmHighlight = target.getAbsolutePath();
                            refreshFileTree();
                            Ui.notice(this,
                                    "已创建文件夹 " + target.getName());
                        } else {
                            Io.write(target, target.getName()
                                    .endsWith(".py") ? "# " + target.getName()
                                            + "\n" : "");
                            File parent = target.getParentFile();
                            if (parent != null) {
                                fmExternal = false;
                                treeRootOverride = parent;
                            }
                            fmHighlight = target.getAbsolutePath();
                            clearFmSelection();
                            saveFmScroll();
                            syncFmState();
                            setSidePanel(null);
                            openFile(target, false);
                        }
                    } catch (Exception e) {
                        Ui.notice(this, "创建失败：" + e.getMessage());
                    }
                });
    }

    private void promptRenameInternal(File f) {
        Ui.showInputDialog(this, "重命名", "新名字", f.getName(), "重命名",
                value -> {
                    String raw = value == null ? "" : value.trim();
                    if (raw.isEmpty() || raw.equals(".") || raw.equals("..")) {
                        return "名字不合法";
                    }
                    String name = Io.sanitizeName(raw, f.getName());
                    if (!name.equals(f.getName())
                            && new File(f.getParentFile(), name).exists()) {
                        return "已存在：" + name;
                    }
                    return null;
                }, value -> {
                    String raw = value == null ? "" : value.trim();
                    if (raw.isEmpty() || raw.equals(".")
                            || raw.equals("..")) {
                        Ui.notice(this, "名字不合法");
                        return;
                    }
                    String name = Io.sanitizeName(raw, f.getName());
                    if (name.equals(f.getName())) return;
                    File parent = f.getParentFile();
                    File target = new File(parent, name);
                    if (target.exists()) {
                        Ui.notice(this, "已存在：" + name);
                        return;
                    }
                    String oldPath = canonicalPath(f.getAbsolutePath());
                    if (!f.renameTo(target)) {
                        Ui.notice(this, "重命名失败");
                        return;
                    }
                    String newPath = canonicalPath(
                            target.getAbsolutePath());
                    // Tabs under a renamed folder, bookmarks, home,
                    // recent and the drawer root all follow.
                    onInternalPathMoved(oldPath, newPath);
                    try {
                        JSONObject map = readBreakpointMap();
                        JSONArray arr = map.optJSONArray(oldPath);
                        if (arr != null) {
                            map.remove(oldPath);
                            map.put(newPath, arr);
                            Io.write(breakpointsFile(), map.toString());
                        }
                    } catch (Exception ignored) {
                    }
                    clearFmSelection();
                    refreshFileTree();
                    Ui.notice(this, "已重命名为 " + name);
                });
    }

    private void promptCreateExternal(String parentDocId, boolean folder) {
        Ui.showInputDialog(this, folder ? "新建文件夹" : "新建文件",
                folder ? "文件夹名" : "文件名，如 helper.py",
                "", "创建", value -> {
                    String raw = value == null ? "" : value.trim();
                    return raw.isEmpty() || raw.equals(".") || raw.equals("..")
                            ? "名字不合法" : null;
                }, value -> {
                    String raw = value == null ? "" : value.trim();
                    if (raw.isEmpty() || raw.equals(".")
                            || raw.equals("..")) {
                        Ui.notice(this, "名字不合法");
                        return;
                    }
                    String name = Io.sanitizeName(raw, "helper.py");
                    try {
                        Uri parentUri = android.provider.DocumentsContract
                                .buildDocumentUriUsingTree(
                                        Uri.parse(fmExtTreeUri), parentDocId);
                        Uri created = android.provider.DocumentsContract
                                .createDocument(getContentResolver(),
                                        parentUri,
                                        folder ? android.provider
                                                .DocumentsContract.Document
                                                .MIME_TYPE_DIR
                                                : DirectoryActivity
                                                        .mimeForName(name),
                                        name);
                        if (created == null) {
                            throw new IllegalStateException("创建失败");
                        }
                        if (folder) {
                            clearFmSelection();
                            refreshFileTree();
                            Ui.notice(this, "已创建文件夹 " + name);
                        } else {
                            fmHighlight = created.toString();
                            clearFmSelection();
                            saveFmScroll();
                            syncFmState();
                            setSidePanel(null);
                            openUriTab(created, name, fmExtTreeUri,
                                    fmExtProject, true);
                        }
                    } catch (Exception e) {
                        Ui.notice(this, "创建失败：" + e.getMessage());
                    }
                });
    }

    private void promptRenameExternal(DirectoryActivity.Doc d) {
        Ui.showInputDialog(this, "重命名", "新名字", d.name, "重命名",
                value -> {
                    String raw = value == null ? "" : value.trim();
                    return raw.isEmpty() || raw.equals(".") || raw.equals("..")
                            ? "名字不合法" : null;
                }, value -> {
                    String name = Io.sanitizeName(
                            value == null ? "" : value.trim(), d.name);
                    if (name.equals(d.name)) return;
                    try {
                        Uri renamed = android.provider.DocumentsContract
                                .renameDocument(getContentResolver(),
                                        d.uri, name);
                        if (renamed == null) {
                            Ui.notice(this, "重命名失败");
                            return;
                        }
                        captureActiveTab();
                        for (Tab t : tabs) {
                            if (t.fileUri != null
                                    && t.fileUri.equals(d.uri)) {
                                if (renamed != null) t.fileUri = renamed;
                                t.displayName = name;
                            }
                        }
                        if (fileUri != null && fileUri.equals(d.uri)) {
                            if (renamed != null) fileUri = renamed;
                            displayName = name;
                        }
                        lastTabSignature = "";
                        renderTabs();
                        updateTitle();
                        persistTabs();
                        clearFmSelection();
                        refreshFileTree();
                        Ui.notice(this, "已重命名为 " + name);
                    } catch (Exception e) {
                        Ui.notice(this, "重命名失败：" + e.getMessage());
                    }
                });
    }

    // ----- autosave flush + crash recovery -----

    /** Drafts for every dirty tab + tab snapshot, right now. */
    private void flushDraftsNow() {
        try {
            captureActiveTab();
            for (Tab t : tabs) {
                if (t.dirty()) {
                    if (prefs.autoSave() && t.filePath != null) {
                        // Same generation guard: a queued
                        // autosave must not land after this
                        // onPause flush of newer content.
                        syncRealWrite(new File(t.filePath),
                                t.content,
                                java.nio.charset.StandardCharsets
                                        .UTF_8);
                        t.savedContent = t.content;
                        t.flushedDraftRef = null;
                        t.flushedDraftKey = null;
                        syncDraftWrite(draftFileFor(t), null);
                        syncDraftWrite(legacyDraftFileFor(t), null);
                    } else {
                        // vc375: write the SHA-named draft (the
                        // existing-file fallback is read-only).
                        // Untitled tabs too: their only copy used to be
                        // a cache snapshot the system may reclaim.
                        // Repeat flush of the identical content
                        // reference (pause -> resume -> pause with
                        // no edit) already has these bytes on
                        // disk; still bump the generation so a
                        // queued async write cannot land after.
                        File draft = draftFileFor(t);
                        if (t.content == t.flushedDraftRef
                                && draft.getAbsolutePath().equals(
                                        t.flushedDraftKey)
                                && draft.isFile()
                                && draft.length()
                                        == t.flushedDraftLength) {
                            bumpDraftGen(draft.getAbsolutePath());
                            syncDraftWrite(legacyDraftFileFor(t),
                                    null);
                        } else {
                            syncDraftWrite(draft, t.content);
                            syncDraftWrite(legacyDraftFileFor(t),
                                    null);
                            t.flushedDraftRef = t.content;
                            t.flushedDraftKey =
                                    draft.getAbsolutePath();
                            t.flushedDraftLength = draft.length();
                        }
                    }
                } else {
                    // Clean tab: delete any stale draft now (and
                    // invalidate queued async writes) so undone
                    // edits cannot resurrect after process death.
                    t.flushedDraftRef = null;
                    t.flushedDraftKey = null;
                    File draft = draftFileFor(t);
                    if (draft.isFile()) {
                        syncDraftWrite(draft, null);
                    } else {
                        bumpDraftGen(draft.getAbsolutePath());
                    }
                    File legacy375 = legacyDraftFileFor(t);
                    if (legacy375.isFile()) {
                        syncDraftWrite(legacy375, null);
                    } else {
                        bumpDraftGen(legacy375.getAbsolutePath());
                    }
                }
            }
            persistTabsSync();
        } catch (Exception ignored) {
        }
    }

    private List<File> orphanDrafts() {
        List<File> out = new ArrayList<>();
        try {
            Set<String> known = new HashSet<>();
            for (Tab t : tabs) {
                known.add(draftFileFor(t).getName());
                // vc375: a legacy draft of an open tab is not
                // an orphan (it would reopen as 恢复草稿).
                known.add(legacyDraftFileFor(t).getName());
            }
            known.add(draftFile().getName());
            known.add(legacyDraftFile().getName());
            File[] files = prefs.draftsDir().listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.isFile() && f.getName().endsWith(".draft")
                            && !known.contains(f.getName())
                            && f.length() > 0) {
                        out.add(f);
                    }
                }
            }
            out.sort((a, b) -> Long.compare(b.lastModified(),
                    a.lastModified()));
        } catch (Exception ignored) {
        }
        return out;
    }

    /**
     * Last exit was abnormal (crash/kill): dirty tabs were already
     * restored from drafts/snapshots by restoreTabs(). Yue 2026-12-23:
     * restore by default, never pop the recovery dialog on launch.
     * Orphan drafts open as recovered tabs automatically; discarding
     * stays available by closing the dirty tab (不保存关闭).
     */
    private void autoRestoreRecovery() {
        if (isFinishing() || isDestroyed()) return;
        List<File> orphans = orphanDrafts();
        int opened = 0;
        for (File f : orphans) {
            if (opened >= 5) break;
            try {
                String content = readDraftText(f);
                if (content.trim().isEmpty()) { f.delete(); continue; }
                opened++;
                newUntitled(content, opened == 1
                        ? "恢复草稿.py"
                        : "恢复草稿" + opened + ".py");
                f.delete();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void onBackPressed() {
        // Back unwinds the innermost state first (270): file
        // multi-select, drawer, editor selection, completion bar,
        // find bar, file panel — only then exit. Previously a
        // selection or completion bar meant back exited the app.
        if (filePanel != null
                && filePanel.getVisibility() == View.VISIBLE
                && fmSelectMode) {
            clearFmSelection();
            refreshFileTree();
            return;
        }
        if (drawerOpen && !wideRail) {
            setDrawer(false);
            return;
        }
        if (editor != null
                && editor.getSelectionEnd() > editor.getSelectionStart()) {
            editor.setSelection(editor.getSelectionEnd());
            updateSelectionBar();
            return;
        }
        if (completionScroll != null
                && completionScroll.getVisibility() == View.VISIBLE) {
            hideCompletion();
            return;
        }
        if (findBar.getVisibility() == View.VISIBLE) {
            findBar.setVisibility(View.GONE);
            if (editor != null) editor.requestFocus();
            return;
        }
        if (filePanel != null
                && filePanel.getVisibility() == View.VISIBLE) {
            if (!fmGoUp()) setSidePanel(null);
            return;
        }
        // No exit confirmation: drafts and open tabs are persisted and
        // restored automatically on the next launch.
        flushDraftsNow();
        super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        ideResumed = false;
        if (!leavingToAi) writeAiContextAsync();
        // Flush drafts + open tabs immediately so a kill does not lose work.
        flushDraftsNow();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(analysisTask);
        analysisExec.shutdownNow();
        occurrenceExec.shutdownNow();
        // apply(), not commit(): onDestroy is on the exit
        // animation path and a synchronous disk flush there
        // only guards against a spurious recovery prompt
        // (the startup clean_exit=false stays commit()).
        getSharedPreferences("yupy_ide", MODE_PRIVATE).edit()
                .putBoolean("clean_exit", true).apply();
        super.onDestroy();
    }

    // ---------- Side panels: file tree (left of tabs) / tools (right) ----------

    private FrameLayout sideScrim;
    private LinearLayout filePanel;

    /** Selection-bar icon tier for a pane width in dp;
     *  no-op when the tier is unchanged. */
    private void applySelectionIconSize(int paneDp) {
        if (selectionBar == null) return;
        // Landscape19: icons shrank to 36dp in a narrow pane,
        // under the 44dp touch floor. Keep 44dp and hide
        // undo/redo there instead (both are in the 更多 menu
        // now); the count keeps the freed width.
        int selIconDp = 44;
        int selIconPx = Ui.dp(this, selIconDp);
        int selIconPad = Ui.dp(this, 12);
        int selUndoVisL19 = paneDp < 380
                ? View.GONE : View.VISIBLE;
        if (selUndoBtn != null
                && selUndoBtn.getVisibility() != selUndoVisL19) {
            selUndoBtn.setVisibility(selUndoVisL19);
        }
        if (selRedoBtn != null
                && selRedoBtn.getVisibility() != selUndoVisL19) {
            selRedoBtn.setVisibility(selUndoVisL19);
        }
        for (int idx2 = 0; idx2 < selectionBar.getChildCount();
                idx2++) {
            View selChild = selectionBar.getChildAt(idx2);
            if (selChild instanceof ImageView
                    && (selChild.getLayoutParams() == null
                            || selChild.getLayoutParams().width
                                    != selIconPx)) {
                selChild.setLayoutParams(
                        Ui.lp(selIconPx, selIconPx));
                selChild.setPadding(selIconPad, selIconPad,
                        selIconPad, selIconPad);
            }
        }
    }

    /** Re-derive drawer/rail/file-panel widths for the
     *  current window width (split-screen drag, fold
     *  posture) without recreating. Only touches layout
     *  params that actually changed, so the layout pass
     *  this triggers settles immediately. */
    private void applyPanelWidths(int rootW) {
        boolean wideNow = Ui.isWide(this);
        int wantDrawer = Math.min(
                Ui.dp(this, wideNow
                        ? (Ui.columnCount(this) >= 3 ? 284 : 252)
                        : 320),
                (int) (rootW * (wideNow ? 0.28f : 0.82f)));
        if (wantDrawer > 0 && wantDrawer != drawerWidth) {
            drawerWidth = wantDrawer;
            if (drawerPanel != null
                    && drawerPanel.getLayoutParams() != null) {
                drawerPanel.getLayoutParams().width = drawerWidth;
                drawerPanel.setLayoutParams(
                        drawerPanel.getLayoutParams());
            }
            if (!wideRail && !drawerOpen && drawerPanel != null
                    && drawerPanel.getVisibility() != View.VISIBLE) {
                drawerPanel.setTranslationX(
                        I18n.rtl(this) ? drawerWidth : -drawerWidth);
            }
            if (wideRail && contentView != null
                    && contentView.getLayoutParams()
                            instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams contentLp =
                        (FrameLayout.LayoutParams)
                                contentView.getLayoutParams();
                if (I18n.rtl(this)) {
                    if (contentLp.rightMargin != drawerWidth) {
                        contentLp.rightMargin = drawerWidth;
                        contentView.setLayoutParams(contentLp);
                    }
                } else if (contentLp.leftMargin != drawerWidth) {
                    contentLp.leftMargin = drawerWidth;
                    contentView.setLayoutParams(contentLp);
                }
            }
        }
        if (filePanel != null
                && filePanel.getLayoutParams()
                        instanceof FrameLayout.LayoutParams) {
            int wantFile = wideNow
                    ? Math.max(Ui.dp(this, 240),
                            Math.min(Ui.dp(this, 340),
                                    rootW - drawerWidth
                                            - Ui.dp(this, 120)))
                    : Math.min(Ui.dp(this, 300),
                            (int) (rootW * 0.8f));
            FrameLayout.LayoutParams fileLp =
                    (FrameLayout.LayoutParams)
                            filePanel.getLayoutParams();
            int wantStart = wideNow ? drawerWidth : 0;
            if (fileLp.width != wantFile
                    || fileLp.getMarginStart() != wantStart) {
                fileLp.width = wantFile;
                fileLp.setMarginStart(wantStart);
                filePanel.setLayoutParams(fileLp);
            }
            if (sideScrim != null
                    && sideScrim.getLayoutParams()
                            instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams scrimLp2 =
                        (FrameLayout.LayoutParams)
                                sideScrim.getLayoutParams();
                int wantScrim = wideNow
                        ? drawerWidth + wantFile : 0;
                if (scrimLp2.getMarginStart() != wantScrim) {
                    scrimLp2.setMarginStart(wantScrim);
                    sideScrim.setLayoutParams(scrimLp2);
                }
            }
        }
    }

    private void buildSidePanels(FrameLayout root) {
        sideScrim = new FrameLayout(this);
        sideScrim.setBackgroundColor(0x66000000);
        sideScrim.setVisibility(View.GONE);
        sideScrim.setOnClickListener(v -> setSidePanel(null));
        // Wide split (286 landscape audit): the file panel
        // used to overlay the permanent rail and its scrim
        // dimmed it, so the rail vanished whenever files
        // opened. Sit beside the rail instead; only the
        // editor area is scrimmed. Phone keeps the overlay.
        boolean wide = Ui.isWide(this);
        int screenW = Ui.windowWidthPx(this);
        int width = wide
                ? Math.max(Ui.dp(this, 240), Math.min(Ui.dp(this, 340),
                        screenW - drawerWidth - Ui.dp(this, 120)))
                : Math.min(Ui.dp(this, 300), (int) (screenW * 0.8f));
        FrameLayout.LayoutParams scrimLp =
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT);
        if (wide) scrimLp.setMarginStart(drawerWidth + width);
        root.addView(sideScrim, scrimLp);
        filePanel = Ui.col(this);
        filePanel.setBackgroundColor(Ui.panelColor());
        filePanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                width, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.gravity = Gravity.START;
        if (wide) lp.setMarginStart(drawerWidth);
        root.addView(filePanel, lp);
    }

    private void setSidePanel(String which) {
        if (sideScrim == null) return;
        boolean showFile = "file".equals(which);
        if (showFile && drawerOpen) setDrawer(false);
        if (!showFile && filePanel.getVisibility() == View.VISIBLE) {
            saveFmScroll();
            if (fmInitialized) syncFmState();
        }
        sideScrim.setVisibility(showFile ? View.VISIBLE : View.GONE);
        filePanel.setVisibility(showFile ? View.VISIBLE : View.GONE);
        int fabVis = showFile ? View.GONE : View.VISIBLE;
        if (runFab != null) runFab.setVisibility(fabVis);
        if (fabToolsBtn != null) fabToolsBtn.setVisibility(fabVis);
        if (showFile) {
            // Full-screen page may have navigated: same state here.
            applyFmSharedState();
            // Opening the folder drawer locates the current tab:
            // jump to its folder (incl. the private projects dir)
            // and scroll to the file, wherever the manager was.
            if (fmSelectMode) {
                // Keep the folder the selection belongs to; only
                // the current-file highlight follows the tab.
                if (filePath != null) fmHighlight = filePath;
                else if (fileUri != null) fmHighlight = fileUri.toString();
            } else if (filePath != null) {
                File cur = new File(filePath);
                File parent = cur.getParentFile();
                if (parent != null && parent.isDirectory()) {
                    fmExternal = false;
                    treeRootOverride = parent;
                    fmInitialized = true;
                }
                fmHighlight = filePath;
            } else if (fileUri != null) {
                fmHighlight = fileUri.toString();
            }
            showBookmarks = false;
            fmScrollToHighlight = true;
            refreshFileTree();
        }
    }


    private File treeRootOverride;
    private String treeQuery = "";
    private Runnable fmSearchTask;
    private boolean showBookmarks;
    private boolean fmInitialized;
    private boolean fmExternal;
    private String fmExtTreeUri;
    private String fmExtProject;
    private final List<String> fmExtTrailIds = new ArrayList<>();
    private final List<String> fmExtTrailNames = new ArrayList<>();
    private String fmHighlight = "";
    private boolean fmSelectMode;
    private final Set<String> fmSelected = new java.util.LinkedHashSet<>();
    private ScrollView fmScrollView;
    private String fmScrollViewKey;
    private final java.util.Map<String, Integer> fmScrollByDir =
            new HashMap<>();
    private int fmDesiredScroll = -1;
    private boolean fmScrollToHighlight;
    private boolean fmFirstOpen = true;
    private View fmHighlightRow;
    private TextView fmTitleView;
    private LinearLayout fmFooterBox;

    private void updateFmTitle() {
        DirectoryActivity.writeFmSelection(this, fmSelectMode, fmSelected);
        if (fmTitleView == null) return;
        fmTitleView.setText(I18n.t(this, fmSelectMode
                ? "已选 " + fmSelected.size()
                : showBookmarks ? "书签" : "文件管理"));
    }

    private void refreshFileTree() {
        ensureFmState();
        if (fmScrollView != null && fmScrollViewKey != null
                && fmScrollViewKey.equals(fmDirKey())) {
            saveFmScroll();
        }
        filePanel.removeAllViews();
        LinearLayout head = Ui.col(this);
        head.setPaddingRelative(Ui.dp(this, 8), Ui.dp(this, 10),
                Ui.dp(this, 4), Ui.dp(this, 2));
        LinearLayout titleRow = Ui.row(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        ImageView upBtn = Ui.iconBtn(this, R.drawable.ic_back, "返回");
        upBtn.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        upBtn.setColorFilter(Ui.TEXT);
        upBtn.setOnClickListener(v -> setSidePanel(null)); // top back exits
        titleRow.addView(upBtn);
        fmTitleView = Ui.text(this, "文件管理", 15, Ui.TEXT, true);
        fmTitleView.setSingleLine(true);
        fmTitleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleRow.addView(fmTitleView, Ui.lp(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        updateFmTitle();
        ImageView expandBtn = Ui.iconBtn(this, R.drawable.ic_expand,
                "放大为全屏文件管理");
        expandBtn.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        expandBtn.setOnClickListener(v -> openFullscreenFm(true));
        titleRow.addView(expandBtn);
        ImageView menuBtn = Ui.iconBtn(this, R.drawable.ic_dots, "菜单");
        menuBtn.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        menuBtn.setOnClickListener(this::fileDrawerMenu);
        titleRow.addView(menuBtn);
        head.addView(titleRow);
        // Accurate current path; tap to type a path and jump.
        TextView pathView = Ui.text(this,
                showBookmarks ? "书签 · 点按打开，长按菜单" : fmDisplayPath(),
                11, Ui.MUTED, false);
        pathView.setTypeface(Typeface.MONOSPACE);
        pathView.setSingleLine(false);
        pathView.setMaxLines(3);
        pathView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        @android.annotation.SuppressLint("InlinedApi")
        int breakSimple = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE;
        pathView.setBreakStrategy(breakSimple);
        pathView.setBackground(Ui.bg(Ui.TRACK, Ui.R_SELECT, this));
        pathView.setPadding(Ui.dp(this, 9), Ui.dp(this, 6),
                Ui.dp(this, 9), Ui.dp(this, 6));
        pathView.setMinHeight(Ui.dp(this, 44));
        pathView.setGravity(Gravity.CENTER_VERTICAL);
        pathView.setClickable(true);
        Ui.addRipple(pathView, 8);
        pathView.setContentDescription(I18n.t(this, "当前路径 " + fmDisplayPath()
                + "，点击输入路径跳转，长按复制路径"));
        pathView.setOnClickListener(v -> promptFmPathJump());
        pathView.setOnLongClickListener(v -> {
            setClipboard(fmDisplayPath());
            Ui.notice(this, "已复制路径");
            return true;
        });
        LinearLayout.LayoutParams pp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.setMarginStart(Ui.dp(this, 6));
        pp.setMarginEnd(Ui.dp(this, 6));
        pp.topMargin = Ui.dp(this, 4);
        pp.bottomMargin = Ui.dp(this, 8);
        head.addView(pathView, pp);
        filePanel.addView(head);
        filePanel.addView(Ui.divider(this));

        fmScrollView = new ScrollView(this);
        fmScrollView.setOnScrollChangeListener(
                (v, x, y, ox, oy) -> maybeBuildMoreFmRows());
        fmScrollView.setVerticalScrollBarEnabled(false);
        fmScrollView.setFillViewport(true);
        fmScrollViewKey = fmDirKey();
        treeContainer = Ui.col(this);
        treeContainer.setPadding(Ui.dp(this, 4), Ui.dp(this, 2),
                Ui.dp(this, 4), Ui.dp(this, 12));
        fmScrollView.addView(treeContainer);
        filePanel.addView(fmScrollView, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        filePanel.addView(Ui.divider(this));
        fmFooterBox = Ui.col(this);
        filePanel.addView(fmFooterBox);
        rebuildFmFooter();
        // First open starts at the top (never parked at the
        // bottom from a saved position); later opens in this
        // session keep the directory's scroll position.
        boolean fmVisible = filePanel != null
                && filePanel.getVisibility() == View.VISIBLE;
        // Highlight restore overrides this when the row is
        // found; when the current file is a temp copy absent
        // from the listing, first open must still start at
        // the top instead of the saved half-row position.
        fmDesiredScroll = fmFirstOpen && fmVisible ? 0
                : fmScrollByDir.containsKey(fmDirKey())
                        ? fmScrollByDir.get(fmDirKey()) : 0;
        if (fmVisible) fmFirstOpen = false;
        renderTree();
        syncFmState();
    }

    private void rebuildFmFooter() {
        if (fmFooterBox == null) return;
        fmFooterBox.removeAllViews();
        if (fmSelectMode) {
            fmFooterBox.addView(fmSelectionBar());
            return;
        }
        if (pendingSaveAs) {
            LinearLayout saveBar = Ui.row(this);
            saveBar.setGravity(Gravity.CENTER_VERTICAL);
            saveBar.setPaddingRelative(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 4));
            TextView saveHere = Ui.text(this, "另存到此文件夹", 13, Ui.BLUE_DARK, true);
            saveHere.setGravity(Gravity.CENTER);
            saveHere.setPadding(Ui.dp(this, 12), Ui.dp(this, 5), Ui.dp(this, 12), Ui.dp(this, 5));
            saveHere.setMinHeight(Ui.dp(this, 44));
            saveHere.setBackground(Ui.bg(Ui.BLUE_SOFT, Ui.R_SELECT, this));
            saveHere.setClickable(true);
            Ui.addRipple(saveHere, Ui.R_SELECT);
            saveHere.setOnClickListener(v -> saveAsToDrawerDir());
            saveBar.addView(saveHere, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            TextView cancel = Ui.text(this, "取消", 13, Ui.MUTED, false);
            cancel.setGravity(Gravity.CENTER);
            cancel.setPadding(Ui.dp(this, 12), Ui.dp(this, 5), Ui.dp(this, 12), Ui.dp(this, 5));
            cancel.setMinHeight(Ui.dp(this, 44));
            cancel.setClickable(true);
            cancel.setOnClickListener(v -> { pendingSaveAs = false; rebuildFmFooter(); });
            saveBar.addView(cancel);
            fmFooterBox.addView(saveBar);
        }
        LinearLayout footer = Ui.row(this);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPaddingRelative(Ui.dp(this, 12), Ui.dp(this, 8),
                Ui.dp(this, 6), Ui.dp(this, 10));
        EditText search = new EditText(this);
        search.setHint(I18n.t(this, "搜索当前目录"));
        search.setText(treeQuery);
        search.setTextSize(13);
        search.setTextColor(Ui.TEXT);
        search.setHintTextColor(Ui.FAINT);
        search.setSingleLine(true);
        search.setBackground(Ui.bgStroke(Ui.BG, Ui.BORDER, 10, this));
        search.setMinHeight(Ui.dp(this, 44));
        search.setPadding(Ui.dp(this, 12), Ui.dp(this, 8),
                Ui.dp(this, 12), Ui.dp(this, 8));
        ImageView clearSearch = Ui.iconBtn(this, R.drawable.ic_close,
                "清除搜索");
        clearSearch.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        clearSearch.setVisibility(treeQuery.isEmpty()
                ? View.GONE : View.VISIBLE);
        clearSearch.setOnClickListener(v -> search.setText(""));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,
                    int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s,
                    int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                // Trim once (296 hot-path): the query was
                // copied + trimmed twice per keystroke, once
                // for the clear button and once for the search.
                String next = s.toString().trim();
                clearSearch.setVisibility(next.isEmpty()
                        ? View.GONE : View.VISIBLE);
                // Debounce: every keystroke used to rescan and
                // rebuild the whole drawer list synchronously.
                ui.removeCallbacks(fmSearchTask);
                fmSearchTask = () -> {
                    if (!next.equals(treeQuery)) {
                        treeQuery = next;
                        fmDesiredScroll = 0;
                        renderTree();
                    }
                };
                ui.postDelayed(fmSearchTask, 150);
            }
        });
        footer.addView(search, Ui.lp(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        footer.addView(clearSearch);
        if (fmHasClipboard()) {
            ImageView paste = Ui.iconBtn(this, R.drawable.ic_paste,
                    "粘贴到当前目录");
            paste.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
            paste.setOnClickListener(v -> {
                if (fmExternal) pasteExternal(fmCurrentDocId());
                else pasteInternal(treeRootDir());
            });
            footer.addView(paste);
        }
        ImageView star = Ui.iconBtn(this, R.drawable.ic_bookmark, "书签菜单");
        star.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        star.setColorFilter(showBookmarks ? Ui.BLUE : Ui.MUTED);
        star.setOnClickListener(this::fmBookmarkMenu);
        footer.addView(star);
        fmFooterBox.addView(footer);
    }

    private View fmSelectionBar() {
        TextView count = Ui.text(this, fmSelected.size() + " 项", 12.5f,
                Ui.TEXT, true);
        count.setSingleLine(true);
        View[] icons = {
            fmSelIcon(R.drawable.ic_select_all, "全选", this::selectAllFmVisible),
            fmSelIcon(R.drawable.ic_invert, "反选", this::invertFmVisible),
            fmSelIcon(R.drawable.ic_archive, "压缩", this::compressFmSelected),
            fmSelIcon(R.drawable.ic_unarchive, "解压", this::unzipFmSelected),
            fmSelIconView(R.drawable.ic_dots, "更多", this::fmSelectionMoreMenu),
            fmSelIcon(R.drawable.ic_close, "取消", () -> {
                clearFmSelection();
                refreshFileTree();
            }),
        };
        if (!Ui.isNarrow(this)) {
            LinearLayout bar = Ui.row(this);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setPaddingRelative(Ui.dp(this, 10), Ui.dp(this, 6),
                    Ui.dp(this, 4), Ui.dp(this, 18));
            count.setMinWidth(Ui.dp(this, 44));
            bar.addView(count, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            for (View v : icons) bar.addView(v);
            return bar;
        }
        // Narrow drawer (~256dp at 320dp screen): six columns in
        // one row gave ~33dp touch targets. Two rows of three
        // keep every target >=44dp wide.
        LinearLayout box = Ui.col(this);
        box.setPaddingRelative(Ui.dp(this, 10), Ui.dp(this, 6),
                Ui.dp(this, 4), Ui.dp(this, 18));
        LinearLayout row1 = Ui.row(this);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        row1.addView(count, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        for (int i = 0; i < 3; i++) row1.addView(icons[i]);
        box.addView(row1);
        LinearLayout row2 = Ui.row(this);
        for (int i = 3; i < 6; i++) row2.addView(icons[i]);
        box.addView(row2);
        return box;
    }

    private View fmSelIconView(int icon, String desc,
                               java.util.function.Consumer<View> action) {
        View[] ref = new View[1];
        View v = fmSelIcon(icon, desc, () -> action.accept(ref[0]));
        ref[0] = v;
        return v;
    }

    private View fmSelIcon(int icon, String desc, Runnable action) {
        // Icon + small label: bare icons were unreadable (Yue).
        LinearLayout col = Ui.col(this);
        col.setGravity(Gravity.CENTER);
        // Weight-shared width: six fixed 44dp columns plus the
        // count overflowed the 300dp drawer and clipped "50 项".
        col.setLayoutParams(Ui.lp(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        col.setMinimumHeight(Ui.dp(this, 48));
        col.setContentDescription(desc);
        ImageView b = Ui.iconBtn(this, icon, desc);
        // iconBtn pads 11dp for 44dp targets; at 24dp that
        // squeezes the glyph to nothing (Yue screenshot).
        int ip = Ui.dp(this, 2);
        b.setPadding(ip, ip, ip, ip);
        b.setLayoutParams(Ui.lp(Ui.dp(this, 24), Ui.dp(this, 24)));
        col.addView(b);
        TextView label = Ui.text(this, desc, 11, Ui.MUTED, false);
        label.setGravity(Gravity.CENTER);
        col.addView(label);
        col.setClickable(true);
        Ui.addRipple(col, 8);
        Ui.pressable(col);
        col.setOnClickListener(v -> action.run());
        return col;
    }

    private void invertFmVisible() {
        if (fmLastRows != null) {
            for (FmDrawerRow r : fmLastRows) {
                if (!fmSelected.remove(r.key)) fmSelected.add(r.key);
            }
        }
        fmSelectMode = !fmSelected.isEmpty();
        refreshFmSelectionInPlace();
        rebuildFmFooter();
        updateFmTitle();
    }


    private void copyToolText(String text) {
        Ui.notice(this, Ui.copyToClipboard(this, "tool", text)
                ? "已复制" : "内容太长，复制失败（超过剪贴板上限）");
    }

}
