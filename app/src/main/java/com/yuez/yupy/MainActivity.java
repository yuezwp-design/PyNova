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
    private static final int REQ_SAVE_AS = 12;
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

    private static String codingCookie(byte[] bytes) {
        int limit = Math.min(bytes.length, 512);
        String head = new String(bytes, 0, limit,
                StandardCharsets.ISO_8859_1);
        String[] lines = head.split("\n", 3);
        for (int i = 0; i < Math.min(2, lines.length); i++) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("coding[:=]\\s*([-\\w.]+)")
                    .matcher(lines[i]);
            if (m.find()) {
                String enc = m.group(1).toLowerCase(java.util.Locale.US);
                if (enc.startsWith("gb") || enc.equals("cp936")) {
                    return "GB18030";
                }
                if (enc.contains("utf")) return "UTF-8";
                return enc;
            }
        }
        return null;
    }

    /** Save encoding follows a gbk coding cookie in the content
     *  (runner decodes by cookie, so UTF-8 bytes would break);
     *  everything else saves UTF-8 (GBK-no-cookie converts). */
    static java.nio.charset.Charset saveCharset(String content) {
        String head = content.length() > 512
                ? content.substring(0, 512) : content;
        String[] lines = head.split("\n", 3);
        for (int i = 0; i < Math.min(2, lines.length); i++) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("coding[:=]\\s*([-\\w.]+)")
                    .matcher(lines[i]);
            if (m.find()) {
                String enc = m.group(1).toLowerCase(java.util.Locale.US);
                if (enc.startsWith("gb") || enc.equals("cp936")) {
                    try {
                        return java.nio.charset.Charset
                                .forName("GB18030");
                    } catch (Exception ignored) { }
                }
                break;
            }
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
    private TextView drawerInfo;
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
    private int editorDownSelStart;
    private int editorDownSelEnd;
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
            scheduleDrawerInfo();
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
    private Runnable analysisTask;
    private int analysisGen;
    private String analysisSource = "";
    private boolean analysisRan;
    private PopupWindow issuesPopup;
    private String lastGutterMarkSig = "";
    private final ExecutorService analysisExec =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "yupy-analysis");
                t.setDaemon(true);
                return t;
            });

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
        private java.util.Map<Integer, String> marks = new java.util.HashMap<>();
        private Set<Integer> breakpoints = Collections.emptySet();
        private final Paint bpPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int scrollOffset;
        private int textColor = 0xFF8494A9;

        GutterView(android.content.Context context) {
            super(context);
            paint.setTypeface(Typeface.MONOSPACE);
            paint.setTextAlign(Paint.Align.RIGHT);
        }

        void setData(int lineCount, java.util.Map<Integer, String> lineMarks) {
            boolean digitsChanged = String.valueOf(Math.max(1, lineCount)).length()
                    != String.valueOf(Math.max(1, lines)).length();
            lines = Math.max(1, lineCount);
            marks = lineMarks == null ? new java.util.HashMap<>() : lineMarks;
            if (digitsChanged) requestLayout();
            invalidate();
        }

        void setBreakpoints(Set<Integer> bps) {
            breakpoints = bps == null ? Collections.emptySet() : bps;
            invalidate();
        }

        void setScrollOffset(int y) {
            if (scrollOffset != y) {
                scrollOffset = y;
                invalidate();
            }
        }

        void setGutterTextSize(float sp) {
            paint.setTextSize(android.util.TypedValue.applyDimension(
                    android.util.TypedValue.COMPLEX_UNIT_SP, sp,
                    getResources().getDisplayMetrics()));
            requestLayout();
            invalidate();
        }

        void setGutterTextColor(int color) {
            textColor = color;
            invalidate();
        }

        void setGutterTypeface(Typeface face) {
            paint.setTypeface(face);
            requestLayout();
            invalidate();
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int digits = Math.max(2, String.valueOf(lines).length());
            float charW = paint.measureText("0");
            int width = Math.max(Ui.dp(getContext(), 44),
                    (int) Math.ceil(charW * digits)
                            + Ui.dp(getContext(), 27));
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
            float x = getWidth() - Ui.dp(getContext(), 8);
            float bpX = Ui.dp(getContext(), 8);
            float bpR = Ui.dp(getContext(), 4.5f);
            int bpColor = prefs != null && prefs.editorDark()
                    ? 0xFFFF6B6E : 0xFFE5484D;
            for (int line = first; line <= last; line++) {
                int number = line + 1;
                if (number > lines) break;
                float y = editor.getPaddingTop()
                        + layout.getLineBaseline(line) - scrollOffset;
                if (breakpoints.contains(number)) {
                    bpPaint.setColor(bpColor);
                    canvas.drawCircle(bpX,
                            y - paint.getTextSize() * 0.34f,
                            bpR, bpPaint);
                }
                String level = marks.get(number);
                if (level != null) {
                    paint.setColor(issueColor(level));
                    paint.setFakeBoldText(true);
                } else {
                    paint.setColor(textColor);
                    paint.setFakeBoldText(false);
                }
                canvas.drawText(String.valueOf(number), x, y, paint);
            }
            paint.setFakeBoldText(false);
        }
    }
    private LinearLayout tabBar;
    private ImageView undoBtn;
    private ImageView redoBtn;
    private FrameLayout drawerScrim;
    private LinearLayout drawerPanel;
    private boolean wideRail;
    private boolean drawerOpen;
    private LinearLayout drawerMenu;
    private int drawerWidth;
    private int cachedLineCount = -1;
    private int lastGutterLines = -1;
    private Runnable drawerInfoTask;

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
    private String lastInsert = "";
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
    private Runnable highlightTask;
    private Runnable visibleHighlightTask;
    private final Paint wavePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int[] guideIndents = new int[64];
    private final Path wavePath = new Path();
    private Runnable draftTask;
    private Runnable completionTask;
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
            ui.postDelayed(this::maybeShowRecovery, 450);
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
            String text = editor.getText().toString();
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
        }
        if (uri == null) return false;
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
    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Split-screen drags / keyboard changes fire this constantly;
        // full recreate loses undo/scroll/find state. Only rebuild
        // when orientation or wide-split category actually flips.
        int key = newConfig.orientation * 2 + (Ui.isWide(this) ? 1 : 0);
        if (lastConfigKey != -1 && key == lastConfigKey) {
            if (editor != null) editor.requestLayout();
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
        if (drawerOpen) updateDrawerInfo();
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
        menu.setOnClickListener(v -> setDrawer(true));
        bar.addView(menu);
        LinearLayout titles = Ui.col(this);
        titleView = Ui.text(this, "新建.py", 18, Ui.TEXT, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        titles.addView(titleView);
        subtitleView = Ui.text(this, "PyNova", 12, Ui.MUTED, false);
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams subP = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subP.topMargin = Ui.dp(this, 4);
        titles.addView(subtitleView, subP);
        titles.setMinimumHeight(Ui.dp(this, 44));
        titles.setGravity(Gravity.CENTER_VERTICAL);
        titles.setContentDescription("当前文件");
        titles.setClickable(true);
        Ui.addRipple(titles, 8);
        titles.setOnClickListener(v -> Ui.showInfoDialog(this,
                titleView.getText().toString(),
                subtitleView.getText().toString()));
        bar.addView(titles, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        undoBtn = Ui.iconBtn(this, R.drawable.ic_undo, "撤销");
        undoBtn.setOnClickListener(v -> doUndo());
        bar.addView(undoBtn);
        redoBtn = Ui.iconBtn(this, R.drawable.ic_redo, "重做");
        redoBtn.setOnClickListener(v -> doRedo());
        bar.addView(redoBtn);
        ImageView bulb = Ui.iconBtn(this, R.drawable.ic_plus, "代码库");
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
        // Fixed-height top slot: normal bar and selection bar overlay
        // the same 54dp slot at the very top. Swapping them never
        // changes column height, so nothing below can jump or strand
        // the selection bar mid-screen.
        topSlot = new FrameLayout(this);
        topSlot.setBackgroundColor(Ui.BG);
        content.addView(topSlot, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 56)));
        topSlot.addView(bar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        buildSelectionBar(topSlot);
        content.addView(divider());

        tabScroll = new HorizontalScrollView(this);
        Ui.hFade(tabScroll);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabScroll.setBackgroundColor(Ui.BG);
        tabBar = Ui.row(this);
        tabBar.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
        tabScroll.addView(tabBar);
        // Expand button beside the tabs: file-management drawer.
        LinearLayout tabRow = Ui.row(this);
        tabRow.setBackgroundColor(Ui.BG);
        ImageView expandFiles = Ui.iconBtn(this, R.drawable.ic_panel_left,
                "展开文件管理");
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
        gutter.setContentDescription("行号：点按切换断点，长按查看问题");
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
                        @Override public boolean onScale(
                                android.view.ScaleGestureDetector d) {
                            float cur = prefs.fontSize();
                            float next = Math.max(10f, Math.min(28f,
                                    cur * d.getScaleFactor()));
                            if (Math.abs(next - cur) >= 0.05f) {
                                prefs.setFontSize(next);
                                setTextSize(next);
                                if (gutter != null) gutter.setGutterTextSize(next);
                                setLineSpacing(0, prefs.lineHeight());
                            }
                            return true;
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
                scheduleDrawerInfo();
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
                    maxX = Math.max(0, layout.getWidth()
                            + getPaddingLeft() + getPaddingRight()
                            + Ui.dp(MainActivity.this, 8) - getWidth());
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
                if (pinch.isInProgress()) return true;
                int action = ev.getActionMasked();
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
                        int slop = android.view.ViewConfiguration
                                .get(MainActivity.this)
                                .getScaledTouchSlop();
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
                        boolean canScroll = maxEditorScrollX() > 0
                                || maxEditorScrollY() > 0;
                        if (quick && canScroll
                                && Math.max(Math.abs(dxTotal),
                                        Math.abs(dyTotal)) > slop) {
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
                                    maxEditorScrollX())),
                            Math.max(0, Math.min(targetY,
                                    maxEditorScrollY())));
                    return true;
                }
                if (action == android.view.MotionEvent.ACTION_UP
                        || action == android.view.MotionEvent.ACTION_CANCEL) {
                    boolean wasScrolling = editorDragScrolling;
                    editorDragScrolling = false;
                    if (wasScrolling
                            && action == android.view.MotionEvent.ACTION_UP
                            && editorVelocity != null) {
                        editorVelocity.computeCurrentVelocity(1000,
                                android.view.ViewConfiguration
                                        .get(MainActivity.this)
                                        .getScaledMaximumFlingVelocity());
                        int vx = Math.round(editorVelocity.getXVelocity());
                        int vy = Math.round(editorVelocity.getYVelocity());
                        int minFling = android.view.ViewConfiguration
                                .get(MainActivity.this)
                                .getScaledMinimumFlingVelocity();
                        if (Math.abs(vx) > minFling
                                || Math.abs(vy) > minFling) {
                            editorScroller.fling(getScrollX(), getScrollY(),
                                    -vx, -vy, 0, maxEditorScrollX(),
                                    0, maxEditorScrollY());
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
        editor.setGravity(Gravity.TOP | Gravity.LEFT);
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
        editor.setHighlightColor(prefs.editorDark() ? 0x59C9B37E : 0x4DA18B4E);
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
        analysisFormatBtn.setContentDescription("格式化");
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
        analysisErrors.setGravity(Gravity.CENTER);
        analysisErrors.setClickable(true);
        analysisErrors.setOnClickListener(v -> showIssueDetailOfLevel(true));
        analysisBar.addView(analysisErrors);
        analysisDiv1 = barDivider();
        analysisBar.addView(analysisDiv1);
        analysisWarnings = Ui.text(this, "", 12, Ui.YELLOW, true);
        analysisWarnings.setPadding(Ui.dp(this, 6), Ui.dp(this, 2), Ui.dp(this, 6), Ui.dp(this, 2));
        analysisWarnings.setMinHeight(Ui.dp(this, 44));
        analysisWarnings.setGravity(Gravity.CENTER);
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
        analysisText.setClickable(true);
        Ui.addRipple(analysisText, 0);
        analysisText.setOnClickListener(v -> {
            if (!currentIssues.isEmpty()) showIssues();
        });
        analysisBar.addView(analysisText, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        cursorPos = Ui.text(this, "", 11, Ui.FAINT, false);
        cursorPos.setSingleLine(true);
        cursorPos.setPaddingRelative(Ui.dp(this, 6), 0, Ui.dp(this, 8), 0);
        cursorPos.setMinHeight(Ui.dp(this, 44));
        cursorPos.setGravity(Gravity.CENTER);
        cursorPos.setContentDescription("光标位置，点按跳转到行");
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
        Ui.hFade(completionScroll);
        completionScroll.setHorizontalScrollBarEnabled(false);
        completionBar = Ui.row(this);
        completionBar.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
        completionBar.setGravity(Gravity.CENTER_VERTICAL);
        completionScroll.addView(completionBar);
        completionScroll.setVisibility(View.GONE);
        content.addView(completionScroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Symbol bar
        symbolScroll = new HorizontalScrollView(this);
        Ui.hFade(symbolScroll);
        symbolScroll.setHorizontalScrollBarEnabled(false);
        symbolBar = Ui.row(this);
        // Low flat symbol bar: 1 + 30 + 1 = 32dp tall, text keys + dividers.
        symbolBar.setPadding(Ui.dp(this, 4), Ui.dp(this, 1), Ui.dp(this, 4), Ui.dp(this, 1));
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
        Ui.roundedShadow(fab, 999, 6);
        fab.setContentDescription("运行");
        Ui.pressable(fab);
        fab.setOnClickListener(v -> runCurrent());
        fab.setOnLongClickListener(v -> {
            Ui.notice(this, breakpoints.isEmpty()
                    ? "调试运行（将在第一行暂停）"
                    : "调试运行 · 断点 " + breakpointsText());
            runCurrent(true);
            return true;
        });
        FrameLayout.LayoutParams fabP = new FrameLayout.LayoutParams(Ui.dp(this, 52), Ui.dp(this, 52));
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
        Ui.roundedShadow(fabTools, 999, 6);
        fabTools.setContentDescription("功能窗口");
        Ui.pressable(fabTools);
        fabTools.setOnClickListener(v -> showFunctionWindow());
        FrameLayout.LayoutParams ftp2 = new FrameLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 44));
        ftp2.gravity = Gravity.BOTTOM | Gravity.END;
        ftp2.setMarginEnd(Ui.dp(this, 76));
        ftp2.bottomMargin = Ui.dp(this, 80);
        root.addView(fabTools, ftp2);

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
            drawerPanel.setVisibility(View.VISIBLE);
            drawerPanel.setTranslationX(0f);
            drawerOpen = true;
            if (drawerScrim != null) drawerScrim.setVisibility(View.GONE);
            updateDrawerInfo();
        }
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
    private void updateFabMargin() {
        if (runFab == null) return;
        runFab.post(() -> {
            if (runFab == null) return;
            int h = Ui.dp(this, 12);
            if (symbolScroll != null) {
                h += symbolScroll.getHeight() > 0
                        ? symbolScroll.getHeight() : Ui.dp(this, 32);
            }
            if (analysisBar != null
                    && analysisBar.getVisibility() == View.VISIBLE) {
                h += analysisBar.getHeight() > 0
                        ? analysisBar.getHeight() : Ui.dp(this, 32);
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
        selectionBar.addView(selBtn(R.drawable.ic_dots, "更多", () -> {
            Ui.showMenu(this, selectionBar, "选中代码", Arrays.asList(
                    new Ui.MenuItem(R.drawable.ic_comment, "注释 / 取消注释",
                            this::toggleComment),
                    new Ui.MenuItem(R.drawable.ic_select_all, "全选",
                            () -> editor.setSelection(0, editor.getText().length())),
                    new Ui.MenuItem(R.drawable.ic_share, "分享", this::shareSelection),
                    new Ui.MenuItem(R.drawable.ic_play, "运行选中", this::runSelection),
                    new Ui.MenuItem(R.drawable.ic_goto, "跳转到定义",
                            this::gotoDefinition),
                    new Ui.MenuItem(R.drawable.ic_code, "名称菜单",
                            () -> showNameMenu(selectionBar))
            ), false);
        }));
        // 8 icons at the 44dp touch floor on one line; the count
        // flexes/ellipsizes between back and the action icons.
        int iconDp = getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().density < 380 ? 36 : 44;
        int iconPad = iconDp == 36 ? 8 : 12;
        for (int i = 0; i < selectionBar.getChildCount(); i++) {
            View child = selectionBar.getChildAt(i);
            if (child instanceof ImageView) {
                child.setLayoutParams(Ui.lp(Ui.dp(this, iconDp), Ui.dp(this, iconDp)));
                child.setPadding(Ui.dp(this, iconPad), Ui.dp(this, iconPad),
                        Ui.dp(this, iconPad), Ui.dp(this, iconPad));
            }
        }
        slot.addView(selectionBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private ImageView selBtn(int icon, String desc, Runnable action) {
        ImageView iv = Ui.iconBtn(this, icon, desc);
        iv.setOnClickListener(v -> action.run());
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
                selectionCount.setContentDescription(
                        "已选中 " + (end - start) + " 字");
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
        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                getSystemService(android.content.Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(android.content.ClipData.newPlainText("PyNova 代码", text));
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
        String text = editor.getText().toString();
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
        close.setOnClickListener(v -> findBar.setVisibility(View.GONE));
        row1.addView(close);
        findBar.addView(row1);
        LinearLayout row2 = Ui.row(this);
        LinearLayout.LayoutParams r2 = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2.topMargin = Ui.dp(this, 2);
        r2.setMarginStart(Ui.isNarrow(this) ? 0 : Ui.dp(this, 40));
        findCaseChip = findOptionChip("Aa", "区分大小写",
                prefs.findCase(), v -> prefs.setFindCase(v));
        row2.addView(findCaseChip);
        findWordChip = findOptionChip("全词", "全词匹配",
                prefs.findWord(), v -> prefs.setFindWord(v));
        row2.addView(findWordChip);
        findRegexChip = findOptionChip(".*", "正则表达式",
                prefs.findRegex(), v -> prefs.setFindRegex(v));
        row2.addView(findRegexChip);
        LinearLayout replaceRow = row2;
        if (Ui.isNarrow(this)) {
            findBar.addView(row2, r2);
            replaceRow = Ui.row(this);
            LinearLayout.LayoutParams r3 = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            r3.topMargin = Ui.dp(this, 2);
            findBar.addView(replaceRow, r3);
        } else {
            row2.addView(Ui.spacer(this, 4, 1));
        }
        replaceInput = smallInput("替换为");
        replaceRow.addView(replaceInput, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        replaceRow.addView(Ui.spacer(this, 6, 1));
        TextView rep = flatTextBtn("替换", false);
        rep.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        rep.setOnClickListener(v -> replaceOne());
        replaceRow.addView(rep);
        replaceRow.addView(Ui.spacer(this, 6, 1));
        TextView repAll = flatTextBtn("全部替换", true);
        repAll.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        repAll.setOnClickListener(v -> replaceAll());
        replaceRow.addView(repAll);
        replaceRow.addView(Ui.spacer(this, 4, 1));
        if (!Ui.isNarrow(this)) findBar.addView(row2, r2);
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

    private void buildSymbolBar() {
        symbolBar.removeAllViews();
        org.json.JSONArray keys = prefs.shortcutKeys();
        for (int i = 0; i < keys.length(); i++) {
            org.json.JSONObject k = keys.optJSONObject(i);
            if (k == null) continue;
            String title = k.optString("title", "");
            if (title.isEmpty()) continue;
            TextView b = Ui.text(this, title, 13, Ui.TEXT, false);
            b.setGravity(Gravity.CENTER);
            b.setSingleLine(true);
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
                if ("none".equals(lt)) return false;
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
            if (selStart >= 0 && selEnd >= selStart) {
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
        if (op == 0 || op == 1) setClipboard(line);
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

    private void setClipboard(String text) {
        android.content.ClipboardManager cm =
                (android.content.ClipboardManager)
                        getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(
                android.content.ClipData.newPlainText("code", text));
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
        setClipboard(editor.getText().subSequence(s, e).toString());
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
        // Wide split: rail capped at 38% so a 600dp landscape phone
        // keeps a usable editor column (320dp rail left only 280dp).
        drawerWidth = Math.min(Ui.dp(this, 320),
                (int) (getResources().getDisplayMetrics().widthPixels
                        * (Ui.isWide(this) ? 0.38f : 0.82f)));
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
                drawerWidth, ViewGroup.LayoutParams.MATCH_PARENT);
        p.gravity = Gravity.START;
        root.addView(drawerPanel, p);

        ScrollView scroll = new ScrollView(this);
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
        TextView brandSub = Ui.text(this, "Python 解释器 · 编辑器", 13, Ui.MUTED, false);
        LinearLayout.LayoutParams bs = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bs.topMargin = Ui.dp(this, 4);
        brandTexts.addView(brandSub, bs);
        brandRow.addView(brandTexts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        menu.addView(brandRow);

        LinearLayout infoCard = Ui.col(this);
        infoCard.setBackground(Ui.bg(Ui.BLUE_SOFT, 16, this));
        infoCard.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        drawerInfo = Ui.text(this, "", 13, Ui.TEXT, false);
        drawerInfo.setLineSpacing(0, 1.4f);
        infoCard.addView(drawerInfo);
        LinearLayout.LayoutParams ic = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ic.topMargin = Ui.dp(this, 16);
        menu.addView(infoCard, ic);

        menu.addView(drawerSection("运行"));
        menu.addView(drawerItem(R.drawable.ic_code, "解释器",
                () -> { setDrawer(false); openRepl(); }));
        menu.addView(drawerItem(R.drawable.ic_terminal, "终端",
                () -> { setDrawer(false); startActivity(new Intent(this, TerminalActivity.class)); }));

        menu.addView(drawerSection("工具"));
        menu.addView(drawerItem(R.drawable.ic_tools, "IDE 工具", () -> {
            setDrawer(false);
            showIdeTools(null);
        }));
        menu.addView(drawerItem(R.drawable.ic_package, "Pip 装包",
                () -> { setDrawer(false); startActivity(new Intent(this, PipActivity.class)); }));
        menu.addView(drawerItem(R.drawable.ic_sparkle, "AI 助手", () -> {
            setDrawer(false);
            openMainAiChat();
        }));
        menu.addView(drawerItem(R.drawable.ic_code, "示例",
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
        int pad = Ui.dp(this, 9);
        iv.setPadding(pad, pad, pad, pad);
        tile.addView(iv, new FrameLayout.LayoutParams(Ui.dp(this, 34), Ui.dp(this, 34)));
        row.addView(tile, Ui.lp(Ui.dp(this, 34), Ui.dp(this, 34)));
        row.addView(Ui.spacer(this, 12, 1));
        row.addView(Ui.text(this, label, 16, Ui.TEXT, false),
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ImageView chev = new ImageView(this);
        chev.setImageResource(R.drawable.ic_chevron);
        chev.setColorFilter(Ui.FAINT);
        int cp = Ui.dp(this, 7);
        chev.setPadding(cp, cp, cp, cp);
        row.addView(chev, Ui.lp(Ui.dp(this, 30), Ui.dp(this, 30)));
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
                new String[]{"取消", "重新选择文件", "重新授权文件夹"},
                null,
                new Ui.DialogButton[]{null, this::openSaf, this::openDirectory});
    }

    private void setDrawer(boolean open) {
        if (wideRail) {
            // Permanent rail: never hide, never scrim, FAB stays.
            drawerOpen = true;
            if (drawerPanel != null) {
                drawerPanel.animate().cancel();
                drawerPanel.setTranslationX(0f);
                drawerPanel.setVisibility(View.VISIBLE);
            }
            if (drawerScrim != null) drawerScrim.setVisibility(View.GONE);
            if (runFab != null) runFab.setVisibility(View.VISIBLE);
            if (fabToolsBtn != null) fabToolsBtn.setVisibility(View.VISIBLE);
            if (open) updateDrawerInfo();
            return;
        }
        drawerOpen = open;
        if (open) {
            // The two left panels are mutually exclusive.
            if (filePanel != null
                    && filePanel.getVisibility() == View.VISIBLE) {
                setSidePanel(null);
            }
            // Selection handles/cursor must not leak over the drawer:
            // collapse any editor selection and drop focus first.
            if (editor != null) {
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
            updateDrawerInfo();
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

    /** Drawer info is only worth computing while the drawer is visible. */
    private void scheduleDrawerInfo() {
        if (!drawerOpen) return;
        if (drawerInfoTask != null) ui.removeCallbacks(drawerInfoTask);
        drawerInfoTask = this::updateDrawerInfo;
        ui.postDelayed(drawerInfoTask, 120);
    }

    private void updateDrawerInfo() {
        if (drawerInfo == null || editor == null || !drawerOpen) return;
        int len = editor.getText().length();
        int cursor = Math.max(0, Math.min(editor.getSelectionStart(), len));
        int total = lineCount();
        int line = 1;
        int lineStart = 0;
        android.text.Layout layout = editor.getLayout();
        if (layout != null) {
            line = layout.getLineForOffset(cursor) + 1;
            lineStart = layout.getLineStart(line - 1);
        } else {
            CharSequence text = editor.getText();
            for (int i = 0; i < cursor; i++) {
                if (text.charAt(i) == '\n') { line++; lineStart = i + 1; }
            }
        }
        String where;
        if (treeUri != null) {
            where = (projectName != null ? projectName : "外部项目") + " · 外部文件夹";
        } else if (filePath != null) {
            File parent = new File(filePath).getParentFile();
            where = parent != null ? parent.getName() : "应用内项目";
        } else if (fileUri != null) {
            where = "外部文件";
        } else {
            where = "未保存的新文件";
        }
        drawerInfo.setText(displayName + (isDirty() ? "  ·  未保存" : "")
                + "\n" + where
                + "\n行 " + line + " / " + total + "  ·  列 " + (cursor - lineStart + 1));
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
        Ui.EditorTheme theme = Ui.EditorTheme.of(prefs.editorDark());
        editorArea.setBackgroundColor(theme.bg);
        editor.setBackgroundColor(theme.bg);
        // Whole column below the tab bar carries the editor colour:
        // no grey strip where the code area ends.
        if (contentView != null) contentView.setBackgroundColor(theme.bg);
        editor.setTextColor(theme.fg);
        editor.setHighlightColor(theme.dark ? 0x59C9B37E : 0x4DA18B4E);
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

    private void updateTitle() {
        if (titleView == null) return;
        String title = displayName + (isDirtyFast() ? "  *" : "");
        if (!title.contentEquals(titleView.getText())) {
            titleView.setText(title);
        }
        String sub;
        if (treeUri != null) {
            sub = (projectName != null ? projectName : "外部项目") + " / " + displayName;
        } else if (filePath != null) {
            File f = new File(filePath);
            sub = projectNameFor(f) + " / " + f.getName();
        } else if (fileUri != null) {
            sub = "外部文件";
        } else {
            sub = "未保存的新文件";
        }
        if (filePath == null && fileUri == null) {
            sub = sub + " · 临时副本";
        }
        if (!sub.contentEquals(subtitleView.getText())) {
            subtitleView.setText(sub);
        }
        titleView.setContentDescription(displayName);
        subtitleView.setContentDescription(sub);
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
        if (filePath == null && fileUri == null
                && editor.getText().toString().trim().length() > 0) {
            return true;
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
        boolean dark = prefs != null && prefs.editorDark();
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
        if (currentIssues.isEmpty() && lines == lastGutterLines
                && lastGutterMarkSig.equals("#" + breakpoints)) {
            return;
        }
        // Worst level per line, for the line-number marks.
        java.util.Map<Integer, String> marks = new java.util.HashMap<>();
        for (Analyzer.Issue issue : currentIssues) {
            String cur = marks.get(issue.line);
            if (cur == null || levelRank(issue.level) < levelRank(cur)) {
                marks.put(issue.line, issue.level);
            }
        }
        StringBuilder sig = new StringBuilder();
        for (java.util.Map.Entry<Integer, String> e
                : new java.util.TreeMap<>(marks).entrySet()) {
            sig.append(e.getKey()).append(':').append(e.getValue()).append(';');
        }
        sig.append('#').append(breakpoints);
        if (lines == lastGutterLines && sig.toString().equals(lastGutterMarkSig)) {
            return;
        }
        lastGutterLines = lines;
        lastGutterMarkSig = sig.toString();
        gutter.setData(lines, marks);
        gutter.setBreakpoints(new TreeSet<>(breakpoints));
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
                deletedText = s.subSequence(start,
                        Math.min(s.length(), start + count)).toString();
                editStart = start;
                insertedLen = 0;
                composingBefore = android.view.inputmethod
                        .BaseInputConnection.getComposingSpanStart(
                                editor.getText()) != -1;
                beforeSel = editor.getSelectionStart();
                beforeSelEnd = editor.getSelectionEnd();
                lastInsertStart = start;
                lastInsert = "";
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (cachedLineCount >= 0) {
                    for (int i = start; i < start + count && i < s.length(); i++) {
                        if (s.charAt(i) == '\n') cachedLineCount++;
                    }
                }
                if (applyingEdit) return;
                insertedLen = count;
                if (count > 0 && start + count <= s.length()) {
                    lastInsert = s.subSequence(start, start + count).toString();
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
                    afterEdit(true);
                    return;
                }
                long now = System.currentTimeMillis();
                if (history.beginTypingEdit(now, lastInsert, deletedText)) {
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
                afterEdit(true);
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
    private static int lineContext(CharSequence line, int upto) {
        char quote = 0;
        for (int i = 0; i < upto && i < line.length(); i++) {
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

    private void handleAutoInsert() {
        if (editorComposing()) return;
        if (lastInsert.length() != 1) return;
        char c = lastInsert.charAt(0);
        int pos = lastInsertStart + 1;
        Editable text = editor.getText();
        if (pos > text.length()) return;
        int lineStart0 = lastInsertStart;
        while (lineStart0 > 0 && text.charAt(lineStart0 - 1) != '\n') lineStart0--;
        int ctx = lineContext(
                text.subSequence(lineStart0, lastInsertStart),
                lastInsertStart - lineStart0);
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
                String prevLine = text.subSequence(lineStart0, lastInsertStart).toString();
                // Preserve the exact leading whitespace (tabs too);
                // counting only spaces dropped tab indentation.
                int ws = 0;
                while (ws < prevLine.length()
                        && (prevLine.charAt(ws) == ' '
                                || prevLine.charAt(ws) == '\t')) ws++;
                String indentStr = prevLine.substring(0, ws);
                String code = prevLine.substring(ws);
                // Strip a trailing comment before the colon test so
                // "if x:  # note" still indents the block.
                int hash = -1;
                char q = 0;
                for (int i = 0; i < code.length(); i++) {
                    char ch = code.charAt(i);
                    if (q != 0) {
                        if (ch == '\\') i++;
                        else if (ch == q) q = 0;
                    } else if (ch == '\'' || ch == '"') q = ch;
                    else if (ch == '#') { hash = i; break; }
                }
                String trimmed = (hash >= 0
                        ? code.substring(0, hash) : code).trim();
                if (trimmed.endsWith(":")) {
                    if (indentStr.indexOf('\t') >= 0) {
                        indentStr += "\t";
                    } else {
                        for (int i = 0; i < prefs.tabWidth(); i++) indentStr += " ";
                    }
                } else if (trimmed.equals("pass") || trimmed.equals("break")
                        || trimmed.equals("continue")
                        || trimmed.equals("return") || trimmed.startsWith("return ")
                        || trimmed.equals("raise") || trimmed.startsWith("raise ")) {
                    // Word-boundary: return_value = 1 must not dedent.
                    if (indentStr.endsWith("\t")) {
                        indentStr = indentStr.substring(0, indentStr.length() - 1);
                    } else {
                        int cut = Math.min(prefs.tabWidth(), indentStr.length());
                        indentStr = indentStr.substring(0, indentStr.length() - cut);
                    }
                }
                if (!indentStr.isEmpty()) {
                    text.insert(pos, indentStr);
                    editor.setSelection(pos + indentStr.length());
                }
            }
        } finally {
            applyingEdit = false;
        }
        editorScrolling = false;
        editor.post(() -> {
            if (editor.hasFocus()) editor.setCursorVisible(true);
            editor.invalidate();
        });
    }

    /** Programmatic edits (format/undo/snippet/paste/replace/AI)
     *  clear stale completion; only user typing may show it. */
    private void afterEdit() {
        afterEdit(false);
    }

    private void afterEdit(boolean userTyping) {
        if (editor != null
                && editor.getText().length() != savedContent.length()) {
            dirtyCache = true;
        }
        scheduleEditorBottomPadding();
        updateGutter();
        updateTitle();
        renderTabs();
        updateUndoButtons();
        scheduleDrawerInfo();
        scheduleHighlight();
        scheduleDraft();
        if (userTyping) scheduleCompletion();
        else hideCompletion();
        scheduleAnalysis();
        if (findBar != null && findBar.getVisibility() == View.VISIBLE) updateFindCount();
        guardLayoutSoon();
    }

    // ---------- Real-time analysis (PyCharm-style) ----------

    private void scheduleAnalysis() {
        if (editor == null || analysisBar == null) return;
        analysisGen++;
        if (analysisTask != null) ui.removeCallbacks(analysisTask);
        analysisTask = this::runAnalysis;
        ui.postDelayed(analysisTask, 250);
    }

    private String currentExt() {
        String name = displayName == null ? "" : displayName;
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot + 1)
                .toLowerCase(java.util.Locale.ROOT) : "";
    }

    private void runAnalysis() {
        if (editor == null || analysisBar == null) return;
        if (editorComposing()) {
            if (analysisTask != null) ui.removeCallbacks(analysisTask);
            analysisTask = this::runAnalysis;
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
            Editable text = editor.getText();
            if (text != null) {
                for (IssueSpan span : text.getSpans(0, text.length(),
                        IssueSpan.class)) text.removeSpan(span);
                for (IssueLineSpan span : text.getSpans(0, text.length(),
                        IssueLineSpan.class)) text.removeSpan(span);
                for (IssueTextSpan span : text.getSpans(0, text.length(),
                        IssueTextSpan.class)) text.removeSpan(span);
            }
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
            Editable text = editor.getText();
            if (text != null) {
                for (IssueSpan span : text.getSpans(0, text.length(),
                        IssueSpan.class)) text.removeSpan(span);
                for (IssueLineSpan span : text.getSpans(0,
                        text.length(), IssueLineSpan.class)) {
                    text.removeSpan(span);
                }
                for (IssueTextSpan span : text.getSpans(0,
                        text.length(), IssueTextSpan.class)) {
                    text.removeSpan(span);
                }
            }
            if (analysisText != null) {
                analysisText.setText("大文件降级：已停实时检查，高亮按可见区增量");
            }
            if (analysisBar != null) {
                analysisBar.setVisibility(View.VISIBLE);
            }
            return;
        }
        final String source = editor.getText().toString();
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
                applyIssues(filtered, source);
            });
          } catch (Throwable ignored) {
            // Background analysis failure must never crash the app.
          }
        });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Activity recreated (rotation/tablet) after scheduling.
        }
    }

    private void applyIssues(List<Analyzer.Issue> issues, String source) {
        currentIssues = issues;
        analysisSource = source;
        analysisRan = true;
        Editable text = editor.getText();
        int selStart = editor.getSelectionStart();
        int selEnd = editor.getSelectionEnd();
        for (IssueSpan span : text.getSpans(0, text.length(), IssueSpan.class)) {
            text.removeSpan(span);
        }
        for (IssueLineSpan span
                : text.getSpans(0, text.length(), IssueLineSpan.class)) {
            text.removeSpan(span);
        }
        for (IssueTextSpan span
                : text.getSpans(0, text.length(), IssueTextSpan.class)) {
            text.removeSpan(span);
        }
        int lineTotal = 1;
        for (int i = 0; i < source.length(); i++) {
            if (source.charAt(i) == '\n') lineTotal++;
        }
        int[] starts = new int[lineTotal];
        int lineIdx = 1;
        for (int i = 0; i < source.length() && lineIdx < lineTotal; i++) {
            if (source.charAt(i) == '\n') starts[lineIdx++] = i + 1;
        }
        boolean dark = prefs.editorDark();
        java.util.Set<Integer> tinted = new java.util.HashSet<>();
        java.util.Set<Integer> severeLines = new java.util.HashSet<>();
        for (Analyzer.Issue issue : issues) {
            if (issue.severe()) severeLines.add(issue.line);
        }
        for (Analyzer.Issue issue : issues) {
            int line0 = issue.line - 1;
            if (line0 < 0 || line0 >= starts.length) continue;
            int lineStart = starts[line0];
            int lineEnd = line0 + 1 < starts.length
                    ? starts[line0 + 1] - 1 : source.length();
            int from = Math.min(lineEnd, lineStart + Math.max(0, issue.col - 1));
            int to = Math.min(lineEnd, lineStart + Math.max(0, issue.endCol - 1));
            if (to <= from) to = Math.min(text.length(), from + 1);
            if (from < to && from < text.length()) {
                text.setSpan(new IssueSpan(issue.level), from,
                        Math.min(to, text.length()),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (issue.severe()) {
                    // PyCharm-style 爆红: the name itself turns red,
                    // not only the wavy underline under it.
                    text.setSpan(new IssueTextSpan(
                                    issueColor(issue.level)),
                            from, Math.min(to, text.length()),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
            if (issue.severe() || Analyzer.WARNING.equals(issue.level)) {
                if (tinted.add(issue.line) && lineStart < lineEnd) {
                    int tint = severeLines.contains(issue.line)
                            ? (dark ? 0x1AFF7A7E : 0x14E5484D)
                            : (dark ? 0x14FFC94D : 0x12D97706);
                    text.setSpan(new IssueLineSpan(tint), lineStart, lineEnd,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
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
        float charW = editor.getPaint().measureText(" ");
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
        for (int i = 0; i < indentCount; i++) {
            if (indents[i] >= 0) continue;
            int prev = -1, next = -1;
            for (int j = i - 1; j >= 0; j--)
                if (indents[j] >= 0) { prev = indents[j]; break; }
            for (int j = i + 1; j < indentCount; j++)
                if (indents[j] >= 0) { next = indents[j]; break; }
            if (prev < 0) prev = lineIndentCols(layout, text,
                    Math.max(0, first - 1), tab);
            indents[i] = prev < 0 ? Math.max(0, next)
                    : next < 0 ? prev : Math.min(prev, next);
        }
        int cursorLine = layout.getLineForOffset(
                Math.max(0, Math.min(editor.getSelectionStart(), text.length())));
        int cursorIndent = lineIndentCols(layout, text, cursorLine, tab);
        int activeLevel = cursorIndent > 0 ? cursorIndent / tab - 1 : -1;
        boolean dark = prefs.editorDark();
        Paint paint = guidePaint;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, Ui.dp(this, 1)));
        for (int line = first; line <= last; line++) {
            int levels = indents[line - first] / tab;
            if (levels <= 0) continue;
            float top = editor.getPaddingTop() + layout.getLineTop(line);
            float bottom = editor.getPaddingTop() + layout.getLineBottom(line);
            for (int level = 0; level < levels; level++) {
                float x = editor.getPaddingLeft()
                        + level * tab * charW + charW * 0.5f;
                boolean active = level == activeLevel
                        && Math.abs(line - cursorLine) <= 60
                        && indents[line - first] > level * tab;
                paint.setColor(active
                        ? (dark ? 0x66C9B37E : 0x59A18B4E)
                        : (dark ? 0xFF2C2D29 : 0xFFE6E3D8));
                canvas.drawLine(x, top, x, bottom, paint);
            }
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
        // Same spot, red wins: draw warnings first, errors last so
        // the red wave paints over the yellow one.
        Arrays.sort(spans, (a, b) ->
                Integer.compare(levelRank(b.level), levelRank(a.level)));
        Rect clip = canvas.getClipBounds();
        Paint paint = wavePaint;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, Ui.dp(this, 1.3f)));
        float amp = Ui.dp(this, 1.5f);
        float step = Math.max(2f, Ui.dp(this, 2));
        float waveLen = Math.max(4f, Ui.dp(this, 6));
        float descent = editor.getPaint().descent();
        for (IssueSpan span : spans) {
            int from = Math.max(0, text.getSpanStart(span));
            int to = Math.min(text.length(), text.getSpanEnd(span));
            if (to <= from) continue;
            paint.setColor(issueColor(span.level));
            paint.setStrokeWidth(Math.max(1f, Ui.dp(this,
                    Analyzer.WARNING.equals(span.level) ? 1.6f : 1.3f)));
            int firstLine = layout.getLineForOffset(from);
            int lastLine = layout.getLineForOffset(Math.max(from, to - 1));
            for (int line = firstLine; line <= lastLine; line++) {
                int segFrom = Math.max(from, layout.getLineStart(line));
                int segTo = Math.min(to, layout.getLineEnd(line));
                while (segTo > segFrom && text.charAt(segTo - 1) == '\n') segTo--;
                if (segTo <= segFrom) continue;
                float y = editor.getPaddingTop() + layout.getLineBaseline(line)
                        + descent * 0.55f + amp;
                if (y < clip.top - amp * 2 || y > clip.bottom + amp * 2) continue;
                float x1 = editor.getPaddingLeft()
                        + layout.getPrimaryHorizontal(segFrom);
                float x2 = editor.getPaddingLeft()
                        + layout.getPrimaryHorizontal(segTo);
                if (x2 - x1 < step) x2 = x1 + step * 2;
                Path path = wavePath;
                path.reset();
                for (float x = x1; x <= x2; x += step) {
                    float yy = y + (float) Math.sin(
                            (x - x1) / waveLen * Math.PI * 2) * amp;
                    if (x == x1) path.moveTo(x, yy);
                    else path.lineTo(x, yy);
                }
                canvas.drawPath(path, paint);
            }
        }
    }

    private Analyzer.Issue cursorLineIssue() {
        if (editor == null || currentIssues.isEmpty()) return null;
        int cursor = Math.max(0, Math.min(editor.getSelectionStart(),
                editor.getText().length()));
        Layout layout = editor.getLayout();
        int line = layout != null
                ? layout.getLineForOffset(cursor) + 1 : 1;
        Analyzer.Issue best = null;
        for (Analyzer.Issue issue : currentIssues) {
            if (issue.line == line && (best == null
                    || levelRank(issue.level) < levelRank(best.level))) {
                best = issue;
            }
        }
        return best;
    }

    /** Cursor Ln/Col + total lines at the status bar right end;
     *  tap jumps to line. Layout-based, no full-text scan. */
    private void updateCursorPos() {
        if (cursorPos == null || editor == null) return;
        try {
            int off = Math.max(0, editor.getSelectionStart());
            android.text.Layout lay = editor.getLayout();
            int line = lay != null ? lay.getLineForOffset(off) : 0;
            int col = lay != null ? off - lay.getLineStart(line) : off;
            int total = lay != null ? lay.getLineCount() : 1;
            String t = (line + 1) + ":" + (col + 1) + " / " + total + " 行";
            if (!t.equals(cursorPos.getText().toString())) cursorPos.setText(t);
        } catch (Exception ignored) {}
    }

    private void renderAnalysisBar() {
        if (analysisBar == null || analysisText == null || prefs == null) return;
        if (!analysisRan) {
            analysisBar.setVisibility(View.GONE);
            lastAnalysisSig = "";
            return;
        }
        int errors = 0;
        int warnings = 0;
        int others = 0;
        for (Analyzer.Issue issue : currentIssues) {
            if (issue.severe()) errors++;
            else if (Analyzer.WARNING.equals(issue.level)) warnings++;
            else others++;
        }
        boolean dark = prefs.editorDark();
        String label;
        if (currentIssues.isEmpty()) {
            analysisIcon.setImageResource(R.drawable.ic_check);
            analysisIcon.setColorFilter(dark ? 0xFF3ECF8E : 0xFF1F9D66);
            analysisErrors.setVisibility(View.GONE);
            analysisWarnings.setVisibility(View.GONE);
            if (analysisDiv1 != null) analysisDiv1.setVisibility(View.GONE);
            if (analysisDiv2 != null) analysisDiv2.setVisibility(View.GONE);
            if (analysisDiv3 != null) analysisDiv3.setVisibility(View.GONE);
            if (analysisAiBtn != null) analysisAiBtn.setVisibility(View.GONE);
            label = "无问题 · 代码检查通过";
        } else {
            analysisIcon.setImageResource(R.drawable.ic_info);
            analysisIcon.setColorFilter(issueColor(errors > 0
                    ? Analyzer.ERROR : Analyzer.WARNING));
            // Both counts always show together (警告 0 included):
            // an undefined-name-only file must still display its
            // warning count, not hide the segment entirely.
            boolean narrowBar = Ui.isTightText(this);
            analysisErrors.setText(narrowBar
                    ? "错 " + errors : "错误 " + errors);
            analysisErrors.setTextColor(errors > 0
                    ? issueColor(Analyzer.ERROR)
                    : (dark ? 0xFF718096 : 0xFF9AA6B5));
            analysisErrors.setVisibility(View.VISIBLE);
            analysisWarnings.setText(narrowBar
                    ? "警 " + warnings : "警告 " + warnings);
            analysisWarnings.setTextColor(warnings > 0
                    ? issueColor(Analyzer.WARNING)
                    : (dark ? 0xFF718096 : 0xFF9AA6B5));
            analysisWarnings.setVisibility(View.VISIBLE);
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
            StringBuilder sb = new StringBuilder();
            if (others > 0) sb.append("其他 ").append(others).append(" · ");
            Analyzer.Issue focus = cursorLineIssue();
            if (focus == null) focus = currentIssues.get(0);
            String shortMsg = focus.message
                    .replaceFirst("^导入了 (.+) 但没有使用$", "$1 未使用")
                    .replaceFirst("^未定义的名字[:：]?\\s*", "未定义 ");
            sb.append("第 ").append(focus.line).append(" 行：")
                    .append(shortMsg);
            label = sb.toString();
        }
        String ext = currentExt();
        boolean pyFile = ext.isEmpty() || ext.equals("py")
                || ext.equals("pyw");
        if (analysisFormatBtn != null) {
            // 320dp: format + counts + message + cursor + AI
            // overflowed and squeezed the message to 0 width.
            // Narrow keeps counts/message/AI; format stays in
            // the editor menu, cursor pos in goto-line.
            analysisFormatBtn.setVisibility(pyFile
                    && !Ui.isTightText(this)
                    ? View.VISIBLE : View.GONE);
            if (analysisDiv0 != null) {
                analysisDiv0.setVisibility(
                        analysisFormatBtn.getVisibility());
            }
            if (cursorPos != null) {
                cursorPos.setVisibility(Ui.isTightText(this)
                        ? View.GONE : View.VISIBLE);
            }
        }
        if (analysisDiv0 != null) {
            analysisDiv0.setVisibility(pyFile
                    ? View.VISIBLE : View.GONE);
        }
        updateCursorPos();
        String sig = errors + "/" + warnings + "/" + others + "/"
                + dark + "/" + ext + "/" + label;
        if (sig.equals(lastAnalysisSig)
                && analysisBar.getVisibility() == View.VISIBLE) {
            return; // nothing visible changed; skip re-layout
        }
        lastAnalysisSig = sig;
        if (!label.equals(analysisText.getText().toString())) {
            analysisText.setText(label);
        }
        analysisText.setContentDescription(label
                + (currentIssues.isEmpty() ? "" : "，点按查看全部问题"));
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
        String text = editor.getText().toString();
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
        else showIssues();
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
        String code = editor == null ? "" : editor.getText().toString();
        if (code.length() > 12000) code = code.substring(0, 12000) + "\n# …（已截断）";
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
        panel.setBackground(Ui.bgStroke(Ui.CARD, Ui.BORDER, 16, this));
        Ui.roundedShadow(panel, 16, 6);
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
        int shown = Math.min(currentIssues.size(), 100);
        for (int i = 0; i < shown; i++) {
            list.addView(issueRow(currentIssues.get(i)));
        }
        if (currentIssues.size() > shown) {
            TextView more = Ui.text(this,
                    "还有 " + (currentIssues.size() - shown) + " 个问题未显示，先修上面的",
                    12, Ui.MUTED, false);
            more.setPadding(Ui.dp(this, 12), Ui.dp(this, 8),
                    Ui.dp(this, 12), Ui.dp(this, 8));
            list.addView(more);
        }
        panel.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        // Shadow margin inside the popup window (see Ui dialogs).
        int shadowPad = Ui.dp(this, 14);
        android.widget.FrameLayout issuesWrap =
                new android.widget.FrameLayout(this);
        issuesWrap.setPadding(shadowPad, shadowPad, shadowPad, shadowPad);
        issuesWrap.addView(panel, new android.widget.FrameLayout.LayoutParams(
                screenW - Ui.dp(this, 16) - shadowPad * 2,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        issuesPopup = new PopupWindow(issuesWrap,
                screenW - Ui.dp(this, 16),
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        issuesPopup.setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(
                        android.graphics.Color.TRANSPARENT));
        issuesPopup.setElevation(0);
        issuesPopup.setOutsideTouchable(true);
        close.setOnClickListener(v -> issuesPopup.dismiss());
        panel.measure(View.MeasureSpec.makeMeasureSpec(
                        screenW - Ui.dp(this, 16) - shadowPad * 2,
                        View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0,
                        View.MeasureSpec.UNSPECIFIED));
        int maxH = (int) (screenH * 0.55f);
        if (panel.getMeasuredHeight() > maxH) {
            issuesPopup.setHeight(maxH + shadowPad * 2);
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
        row.setOnLongClickListener(v -> {
            if (issuesPopup != null) issuesPopup.dismiss();
            showIssueDetail(issue);
            return true;
        });
        return row;
    }

    /** Flat issue detail: code line + explanation + actions as text
     *  rows with hairlines, theme-following, moderate radius. */
    private void showIssueDetail(Analyzer.Issue issue) {
        android.app.Dialog dialog = new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout panel = Ui.col(this);
        panel.setBackground(Ui.bgStroke(Ui.CARD, Ui.BORDER, 16, this));
        panel.setPadding(Ui.dp(this, 20), Ui.dp(this, 18),
                Ui.dp(this, 20), Ui.dp(this, 16));
        String title = issue.severe() ? "错误"
                : Analyzer.WARNING.equals(issue.level) ? "警告"
                : levelName(issue.level);
        TextView t = Ui.text(this, title, 16,
                issueColor(issue.level), true);
        panel.addView(t);
        TextView where = Ui.text(this,
                "第 " + issue.line + " 行:" + issue.col
                        + (issue.code != null && !issue.code.isEmpty()
                                ? " · " + issue.code : ""),
                12, Ui.MUTED, false);
        LinearLayout.LayoutParams whereP = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        whereP.topMargin = Ui.dp(this, 4);
        panel.addView(where, whereP);
        String codeLine = "";
        if (analysisSource != null && !analysisSource.isEmpty()) {
            String[] lines = analysisSource.split("\n", -1);
            if (issue.line >= 1 && issue.line <= lines.length) {
                codeLine = lines[issue.line - 1].trim();
            }
        }
        if (!codeLine.isEmpty()) {
            TextView code = Ui.rawText(this, codeLine, 13, Ui.TEXT, false);
            code.setSingleLine(true);
            code.setEllipsize(android.text.TextUtils.TruncateAt.END);
            code.setContentDescription(codeLine);
            code.setTypeface(Typeface.MONOSPACE);
            code.setBackground(Ui.bg(Ui.BG, 8, this));
            code.setPadding(Ui.dp(this, 10), Ui.dp(this, 8),
                    Ui.dp(this, 10), Ui.dp(this, 8));
            LinearLayout.LayoutParams codeP = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            codeP.topMargin = Ui.dp(this, 12);
            panel.addView(code, codeP);
        }
        TextView msg = Ui.text(this, issue.message, 14, Ui.TEXT, false);
        msg.setMaxLines(6);
        msg.setEllipsize(android.text.TextUtils.TruncateAt.END);
        msg.setLineSpacing(0, 1.45f);
        LinearLayout.LayoutParams msgP = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        msgP.topMargin = Ui.dp(this, 12);
        panel.addView(msg, msgP);
        if (!issue.suggestion.isEmpty()) {
            TextView sug = Ui.text(this, issue.suggestion, 13, Ui.MUTED, false);
            sug.setMaxLines(4);
            sug.setEllipsize(android.text.TextUtils.TruncateAt.END);
            sug.setLineSpacing(0, 1.45f);
            LinearLayout.LayoutParams sugP = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sugP.topMargin = Ui.dp(this, 6);
            panel.addView(sug, sugP);
        }
        LinearLayout.LayoutParams divP = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, Ui.dp(this, 1)));
        divP.topMargin = Ui.dp(this, 14);
        View div = new View(this);
        div.setBackgroundColor(Ui.BORDER);
        panel.addView(div, divP);
        // Actions horizontal (Yue: 窗口按钮不要上下): primary row
        // 跳转/AI/关闭, secondary row 禁用/修复 when present.
        java.util.List<String[]> primary = new java.util.ArrayList<>();
        primary.add(new String[]{"跳转到该行", "goto"});
        primary.add(new String[]{"AI 分析", "ai"});
        primary.add(new String[]{"关闭", "close"});
        java.util.List<String[]> secondary = new java.util.ArrayList<>();
        secondary.add(new String[]{"禁用此消息", "disable"});
        if (issue.hasFix()) {
            secondary.add(new String[]{issue.fixLabel, "fix"});
        }
        for (java.util.List<String[]> group
                : java.util.Arrays.asList(secondary, primary)) {
            LinearLayout btnRow = Ui.row(this);
            btnRow.setGravity(Gravity.CENTER_VERTICAL);
            for (int i = 0; i < group.size(); i++) {
                String[] act = group.get(i);
                boolean isPrimary = group == primary
                        && "goto".equals(act[1]);
                TextView btn = Ui.text(this, act[0], 14,
                        "disable".equals(act[1]) ? Ui.RED
                                : isPrimary ? (Ui.dark ? 0xFF191A18
                                        : android.graphics.Color.WHITE)
                                : Ui.BLUE_DARK, isPrimary);
                btn.setSingleLine(true);
                btn.setEllipsize(android.text.TextUtils.TruncateAt.END);
                btn.setGravity(Gravity.CENTER);
                btn.setMinHeight(Ui.dp(this, 44));
                btn.setPadding(Ui.dp(this, 8), Ui.dp(this, 10),
                        Ui.dp(this, 8), Ui.dp(this, 10));
                if (isPrimary) {
                    btn.setBackground(Ui.bg(Ui.BLUE, 12, this));
                }
                Ui.addRipple(btn, 12);
                btn.setClickable(true);
                Ui.pressable(btn);
                btn.setOnClickListener(v -> {
                    dialog.dismiss();
                    switch (act[1]) {
                        case "disable":
                            prefs.setIssueDisabled(issueKey(issue), true);
                            if (issuesPopup != null) {
                                issuesPopup.dismiss();
                            }
                            Ui.notice(this,
                                    "已禁用此消息，可在设置-代码分析中恢复");
                            scheduleAnalysis();
                            break;
                        case "fix": applyFix(issue); break;
                        case "goto": gotoIssue(issue); break;
                        case "ai": aiAnalyzeIssues(); break;
                        default: break;
                    }
                });
                if (i > 0) btnRow.addView(Ui.spacer(this, 8, 1));
                btnRow.addView(btn, Ui.lp(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            }
            LinearLayout.LayoutParams rowP = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rowP.topMargin = Ui.dp(this, 8);
            panel.addView(btnRow, rowP);
        }
        dialog.setContentView(panel);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(
                            android.graphics.Color.TRANSPARENT));
            int w = getResources().getDisplayMetrics().widthPixels
                    - Ui.dp(this, 40);
            dialog.getWindow().setLayout(w,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    private void applyFix(Analyzer.Issue issue) {
        if (!issue.hasFix()) return;
        String current = editor.getText().toString();
        if (!current.equals(analysisSource)) {
            Ui.notice(this, "代码已变化，正在重新检测");
            scheduleAnalysis();
            return;
        }
        if (current.substring(issue.fixFrom, issue.fixTo).equals(issue.fixText)) return;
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
        if (rootView != null) {
            if (rootView.getScrollX() != 0 || rootView.getScrollY() != 0) {
                rootView.scrollTo(0, 0);
            }
            rootView.setTranslationX(0f);
            rootView.setTranslationY(0f);
        }
        if (contentView != null) {
            if (contentView.getScrollX() != 0 || contentView.getScrollY() != 0) {
                contentView.scrollTo(0, 0);
            }
            contentView.setTranslationX(0f);
            contentView.setTranslationY(0f);
            contentView.setAlpha(1f);
        }
        if (topSlot != null) {
            topSlot.setTranslationX(0f);
            topSlot.setTranslationY(0f);
            topSlot.setAlpha(1f);
        }
        if (selectionBar != null) {
            selectionBar.animate().cancel();
            selectionBar.setAlpha(1f);
            selectionBar.setTranslationY(0f);
        }
        clampEditorScroll();
    }

    /** Post-operation guard: run once now and once after layout. */
    private void guardLayoutSoon() {
        guardLayout();
        if (contentView != null) contentView.post(this::guardLayout);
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
        String text = editor.getText().toString();
        int line = 1;
        int offset = 0;
        while (line < lineNumber && offset < text.length()) {
            if (text.charAt(offset) == '\n') line++;
            offset++;
        }
        int lineEnd = text.indexOf('\n', offset);
        if (lineEnd < 0) lineEnd = text.length();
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

    /** Name at the cursor (or current selection), or null. */
    private String wordAtCursor() {
        String text = editor.getText().toString();
        int selStart = Math.max(0, Math.min(editor.getSelectionStart(),
                text.length()));
        int selEnd = Math.max(selStart, Math.min(editor.getSelectionEnd(),
                text.length()));
        if (selEnd > selStart) {
            String sel = text.substring(selStart, selEnd).trim();
            if (sel.matches("[\\p{L}_][\\p{L}\\p{Nd}_]*")) return sel;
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
        String name = text.substring(start, end);
        return name.matches("[\\p{L}_][\\p{L}\\p{Nd}_]*") ? name : null;
    }

    private void showNameMenu(View anchor) {
        String name = wordAtCursor();
        if (name == null) {
            Ui.notice(this, "先把光标放到一个名字上");
            return;
        }
        String text = editor.getText().toString();
        Analyzer.Pos def = Analyzer.findDefinitionPos(text, name);
        Analyzer.Pos assign = Analyzer.findAssignmentPos(text, name);
        List<Ui.MenuItem> items = new ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_copy, "获取名称",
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
        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                getSystemService(android.content.Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(android.content.ClipData.newPlainText(
                    "PyNova 名称", name));
        }
        Ui.notice(this, "名称：" + name + "（"
                + Analyzer.nameKind(editor.getText().toString(), name)
                + "，已复制）");
    }

    private void gotoDefinitionLocal() {
        String name = wordAtCursor();
        if (name == null) {
            Ui.notice(this, "先把光标放到一个名字上");
            return;
        }
        Analyzer.Pos def = Analyzer.findDefinitionPos(
                editor.getText().toString(), name);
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
                editor.getText().toString(), name);
        if (assign != null) {
            gotoLineCol(assign.line, assign.col, assign.col + name.length());
            Ui.notice(this, name + " 在第 " + assign.line + " 行赋值");
        } else {
            Ui.notice(this, "没找到 " + name + " 的赋值");
        }
    }

    private Runnable occurrenceTask;
    private String occurrenceName = "";

    /** Tap/click a variable: every same-name reference lights up.
     *  Debounced so typing/selection drags never scan per frame;
     *  identifier-boundary match, keywords excluded. */
    private void scheduleOccurrences() {
        if (editor == null) return;
        if (occurrenceTask != null) ui.removeCallbacks(occurrenceTask);
        occurrenceTask = this::applyOccurrences;
        ui.postDelayed(occurrenceTask, 140);
    }

    private void applyOccurrences() {
        if (editor == null || editor.getText() == null) return;
        if (editorComposing()) {
            if (occurrenceTask != null) ui.removeCallbacks(occurrenceTask);
            occurrenceTask = this::applyOccurrences;
            ui.postDelayed(occurrenceTask, 300);
            return;
        }
        if (editorScrolling) {
            // Scope scan + span churn mid-fling = jank.
            if (occurrenceTask != null) ui.removeCallbacks(occurrenceTask);
            occurrenceTask = this::applyOccurrences;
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
        String key = "";
        java.util.List<Analyzer.Occurrence> occ =
                new java.util.ArrayList<>();
        if (editor.getSelectionStart() == editor.getSelectionEnd()) {
            occ = Analyzer.findOccurrences(text.toString(),
                    editor.getSelectionStart());
            if (!occ.isEmpty()) {
                StringBuilder kb = new StringBuilder();
                // Key must not collide across files/theme: same
                // positions in another tab or after dark switch
                // previously suppressed re-highlighting.
                kb.append(System.identityHashCode(text)).append(':')
                        .append(text.length()).append(':')
                        .append(prefs != null && prefs.editorDark())
                        .append(':');
                for (Analyzer.Occurrence o : occ) {
                    kb.append(o.start).append(o.definition ? 'd' : 'u')
                            .append(',');
                }
                key = kb.toString();
            }
        }
        if (key.equals(occurrenceName) && !key.isEmpty()) return;
        occurrenceName = key;
        for (OccurrenceSpan span
                : text.getSpans(0, text.length(), OccurrenceSpan.class)) {
            text.removeSpan(span);
        }
        boolean dark = prefs != null && prefs.editorDark();
        // Uses: soft amber/blue. Definitions (write access):
        // stronger orange/green, like PyCharm's write highlight.
        int useColor = dark ? 0x664C9AFF : 0x59FFC94D;
        int defColor = dark ? 0x8058C472 : 0x73FF9F43;
        for (Analyzer.Occurrence o : occ) {
            if (o.end > text.length()) continue;
            text.setSpan(new OccurrenceSpan(
                    o.definition ? defColor : useColor),
                    o.start, o.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        editor.invalidate();
    }

    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private void scheduleHighlight() {
        if (highlightTask != null) ui.removeCallbacks(highlightTask);
        highlightTask = () -> {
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
        };
        ui.postDelayed(highlightTask, 250);
    }

    /** Large files highlight incrementally: when scrolling settles,
     *  colour the newly visible window (edit-time highlighting only
     *  covers the cursor window). Debounced so flings stay smooth. */
    private void scheduleVisibleHighlight() {
        if (editor == null || editor.getText().length() <= 12000) return;
        if (visibleHighlightTask != null) ui.removeCallbacks(visibleHighlightTask);
        visibleHighlightTask = () -> {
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
        };
        ui.postDelayed(visibleHighlightTask, 60);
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

    private void scheduleDraft() {
        // Bind to the tab being edited now; switching tabs before
        // the delay must not write this content into another draft.
        // Snapshot is taken when the debounce fires, not per
        // keystroke (a 100KB file used to be copied + compared
        // on every character).
        final File target = draftFile();
        Runnable previous = draftTasks.remove(target.getAbsolutePath());
        if (previous != null) ui.removeCallbacks(previous);
        final Tab editedTab = activeTab >= 0 && activeTab < tabs.size()
                ? tabs.get(activeTab) : null;
        final String editedPath = filePath;
        final boolean editedHasFile = filePath != null || fileUri != null;
        final String editedSaved = savedContent;
        final Runnable[] draftSelf = new Runnable[1];
        Runnable task = () -> {
            if (editorComposing()) {
                // Never persist uncommitted pinyin to draft/file.
                ui.postDelayed(draftSelf[0], 300);
                return;
            }
            draftTasks.remove(target.getAbsolutePath());
            final String snapshot;
            if (editedTab != null && activeTab >= 0
                    && activeTab < tabs.size()
                    && tabs.get(activeTab) == editedTab) {
                snapshot = editor.getText().toString();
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
                } else if (prefs.autoSave() && editedPath != null) {
                    // Autosave stays synchronous: it writes the
                    // user's real file, and an async write could
                    // land after a manual save of newer content.
                    // The draft delete still bumps the generation
                    // so a queued older draft write cannot
                    // resurrect the draft afterwards.
                    Io.write(new File(editedPath), snapshot);
                    syncDraftWrite(target, null);
                    if (editedTab != null) {
                        editedTab.savedContent = snapshot;
                        editedTab.content = snapshot;
                    }
                    if (editedPath.equals(filePath)) {
                        savedContent = snapshot;
                        dirtyCache = false;
                        updateTitle();
                    }
                    lastTabSignature = "";
                    renderTabs();
                } else {
                    enqueueDraftWrite(target, snapshot, () -> {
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
                                ? editor.getText().toString()
                                : editedTab.content;
                        boolean hasFile = editedTab.filePath != null
                                || editedTab.fileUri != null;
                        if (current.equals(saved)
                                && (hasFile
                                        || current.trim().isEmpty())) {
                            enqueueDraftWrite(target, null, null);
                        }
                    });
                }
            } catch (Exception ignored) {}
            persistTabs();
        };
        draftSelf[0] = task;
        draftTasks.put(target.getAbsolutePath(), task);
        ui.postDelayed(task, editor != null
                && editor.getText().length() > 512_000 ? 2500 : 800);
    }

    private File draftFile() {
        if (activeTab >= 0 && activeTab < tabs.size()) {
            return draftFileFor(tabs.get(activeTab));
        }
        String key = filePath != null ? filePath : (fileUri != null ? fileUri.toString() : "untitled");
        return new File(prefs.draftsDir(), Integer.toHexString(key.hashCode()) + ".draft");
    }

    /** Drop shown chips and invalidate every pending completion
     *  (debounced local task and in-flight jedi result alike), so a
     *  suggestion computed for older text/cursor can never resurface
     *  after format, undo, tab switch, snippet insert and friends. */
    private void hideCompletion() {
        completionGen++;
        jediGen++;
        lastJediKey = "";
        if (completionTask != null) ui.removeCallbacks(completionTask);
        if (jediTask != null) ui.removeCallbacks(jediTask);
        if (completionFallback != null) ui.removeCallbacks(completionFallback);
        if (completionScroll != null) {
            completionScroll.setVisibility(View.GONE);
        }
        if (completionBar != null) completionBar.removeAllViews();
        updateFabMargin();
    }

    private void scheduleCompletion() {
        if (editorComposing()) { hideCompletion(); return; }
        if (!prefs.completion()) {
            hideCompletion();
            return;
        }
        if (completionTask != null) ui.removeCallbacks(completionTask);
        final int gen = completionGen;
        completionTask = () -> showCompletion(gen);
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
        int winFrom = Math.max(0, cursor - 20000);
        int winTo = Math.min(full.length(), cursor + 20000);
        String window = full.subSequence(winFrom, winTo).toString();
        List<String> local = !prefix.isEmpty()
                ? Highlight.complete(prefix, window) : new ArrayList<>();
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
        completionFallback = () -> {
            if (gen != completionGen || rendered[0]
                    || editorComposing()) return;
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
        final String code = editor.getText().toString();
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
                    || rendered[0] || !ideResumed || isFinishing()) return;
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
        for (int i = 0; i < merged.size(); i++) {
            String cand = merged.get(i);
            if (i > 0) completionBar.addView(barDivider());
            TextView chip = Ui.text(this, cand, 13, theme.barFg, false);
            chip.setSingleLine(true);
            chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
            chip.setMaxWidth(Ui.dp(this, 180));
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
                String curWord = editor.getText()
                        .subSequence(wordStart, wordEnd).toString();
                if (!cand.startsWith(curWord) && !curWord.isEmpty()) {
                    hideCompletion();
                    return;
                }
                if (!cand.equals(editor.getText()
                        .subSequence(wordStart, wordEnd).toString())) {
                    pushUndoSnapshot();
                }
                applyingEdit = true;
                try {
                    editor.getText().replace(wordStart, wordEnd, cand);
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
        String text = editor.getText().toString();
        int line = 1;
        int offset = 0;
        while (line < lineNumber && offset < text.length()) {
            if (text.charAt(offset) == '\n') line++;
            offset++;
        }
        int lineEnd = text.indexOf('\n', offset);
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
        String[] snap = history.undo(editor.getText().toString(),
                editor.getSelectionStart(), editor.getSelectionEnd());
        if (snap == null) { Ui.notice(this, "没有可撤销的修改"); return; }
        restoreSnapshot(snap);
    }

    private void doRedo() {
        String[] snap = history.redo(editor.getText().toString(),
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
        t.content = editor.getText().toString();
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
                File draft = draftFileFor(t);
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
                    File draft = draftFileFor(t);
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
            prefs.setLastFile(filePath);
            prefs.pushRecent(filePath);
        }
        updateTitle();
        scheduleDrawerInfo();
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
            if (target != null && target.equals(canonicalPath(tabs.get(i).filePath))) return i;
        }
        return -1;
    }

    /** Same-named tabs get a parent-folder hint so they can be told apart. */
    private String tabLabel(Tab t) {
        int same = 0;
        for (Tab other : tabs) if (other.displayName.equals(t.displayName)) same++;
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
        StringBuilder sig = new StringBuilder();
        sig.append(activeTab);
        for (int i = 0; i < tabs.size(); i++) {
            Tab t = tabs.get(i);
            boolean dirty = i == activeTab ? isDirtyFast() : t.dirty();
            sig.append('|').append(tabLabel(t)).append(dirty ? "*" : "");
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
            TextView label = Ui.text(this, tabLabel(t) + (dirty ? " *" : ""),
                    13, active ? Ui.BLUE : Ui.MUTED, active);
            label.setSingleLine(true);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            label.setMaxWidth(Ui.dp(this, 190));
            label.setContentDescription(tabLabel(t));
            row.addView(label);
            ImageView close = new ImageView(this);
            close.setImageResource(R.drawable.ic_close);
            close.setColorFilter(active ? Ui.BLUE : Ui.FAINT);
            int cp = Ui.dp(this, 14);
            close.setPadding(cp, cp, cp, cp);
            close.setBackground(Ui.ripple(this));
            close.setClickable(true);
            Ui.pressable(close);
            close.setContentDescription("关闭标签 " + t.displayName);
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
        t.content = editor.getText().toString();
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
        items.add(new Ui.MenuItem(R.drawable.ic_refresh, "重新导入",
                path.isEmpty() ? "未保存文件无可重新导入" : "从磁盘重新读取，丢弃未保存修改",
                () -> reimportTab(index)));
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
        items.add(new Ui.MenuItem(R.drawable.ic_edit, "重命名", () -> {
            if (t.filePath != null) {
                promptRenameInternal(new File(t.filePath));
            } else {
                Ui.showInputDialog(this, "重命名标签", "新名字",
                        t.displayName, "重命名", value -> {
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
            try { draftFileFor(t).delete(); } catch (Exception ignored) {}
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
            try { draftFileFor(t).delete(); } catch (Exception ignored) {}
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

    private File draftFileFor(Tab t) {
        // Untitled tabs key by their stable aiId: sharing one
        // "untitled" draft let tabs overwrite each other.
        String key = t.filePath != null ? t.filePath
                : (t.fileUri != null ? t.fileUri.toString()
                        : "untitled:" + t.aiId + ":" + t.displayName);
        return new File(prefs.draftsDir(), Integer.toHexString(key.hashCode()) + ".draft");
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

    /** Synchronous persistTabs for flushDraftsNow (onPause). */
    private void persistTabsSync() {
        try {
            List<String[]> rows = captureTabsSnapshot();
            syncDraftWrite(tabsStateFile(),
                    buildTabsJson(rows, activeTab));
        } catch (Exception ignored) {}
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
            if (arr == null || arr.length() == 0) return false;
            List<Tab> restored = new ArrayList<>();
            int skippedLarge = 0;
            for (int i = 0; i < arr.length() && restored.size() < 32; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                // One corrupt/oversize tab must not abort recovery
                // of every other tab, and startup must stay bounded.
                if (o.optString("content", "").length() > 2_100_000
                        || o.optString("saved", "").length() > 2_100_000) continue;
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
                    if (!f.isFile()) continue;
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
                            && !draftFileFor(t).isFile()) {
                        // Lazy restore: startup used to read every
                        // tab body + draft; clean tabs load on
                        // first activation instead.
                        t.lazy = true;
                        t.content = "";
                        t.savedContent = "";
                        restored.add(t);
                        continue;
                    }
                    if (cleanSnap && f.length() > EDITOR_MAX_BYTES
                            && !draftFileFor(t).isFile()) {
                        skippedLarge++;
                        continue;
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
                            File draft = draftFileFor(t);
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
                            File draft = draftFileFor(t);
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
                            skippedLarge++;
                            continue;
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
                            && !draftFileFor(t).isFile()) {
                        t.lazy = true;
                        restored.add(t);
                        continue;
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
                    File uriDraft = draftFileFor(t);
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
                    File draft = draftFileFor(t);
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
                restored.add(t);
            }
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
            if (active < 0 || active >= remap.length) active = 0;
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
        String unique = name;
        if (name.equals("新建.py")) {
            int n = 1;
            boolean clash = true;
            while (clash) {
                clash = false;
                for (Tab t : tabs) {
                    if (t.filePath == null && t.fileUri == null
                            && t.displayName.equals(unique)) { clash = true; break; }
                }
                if (clash) { n++; unique = "新建" + n + ".py"; }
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
                        File draft = draftFileFor(t);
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
                File draft = draftFileFor(t);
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
        String content = editor.getText().toString();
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
                Io.write(new File(filePath), content, saveCharset(content));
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
            draftFile().delete();
            persistBreakpoints();
            if (filePath != null) prefs.pushRecent(filePath);
            updateTitle();
            scheduleDrawerInfo();
            renderTabs();
            persistTabs();
            if (toast) {
                boolean overCap = content.length() > EDITOR_MAX_CHARS
                        || content.getBytes(StandardCharsets.UTF_8).length
                                > EDITOR_MAX_BYTES;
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
                        }
                    } catch (Exception e) {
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

    private void saveWithNameFallback() {
        Ui.showInputDialog(this, "保存文件", "文件名，如 main.py",
                displayName, "保存", value -> {
                    String name = Io.sanitizeName(value, "main.py");
                    if (!name.contains(".")) name += ".py";
                    File target = new File(new File(prefs.projectsDir(), "默认项目"), name);
                    final String saveName = name;
                    final String oldAiIdentity = aiFileKey();
                    Runnable doSave = () -> {
                        int dup = findTabByPath(target.getAbsolutePath());
                        if (dup >= 0 && dup != activeTab) {
                            tabs.remove(dup);
                            if (dup < activeTab) activeTab--;
                            lastTabSignature = "";
                        }
                        filePath = target.getAbsolutePath();
                        fileUri = null;
                        treeUri = null;
                        projectName = null;
                        displayName = saveName;
                        if (saveCurrent(true)) {
                            migrateAiFileIdentity(oldAiIdentity);
                            prefs.setLastFile(filePath);
                        }
                    };
                    if (target.isFile()) {
                        Ui.showDialog(this, "文件已存在",
                                "默认项目里已有「" + name + "」，覆盖它吗？",
                                "覆盖", true, doSave::run);
                    } else {
                        doSave.run();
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
                ? "" : editor.getText().toString();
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
        String[] blockLines = text.substring(blockStart, blockEnd)
                .split("\n", -1);
        boolean commentOk = false;
        for (String line : blockLines) {
            if (!line.trim().isEmpty()) { commentOk = true; break; }
        }
        commentOk = py && commentOk;
        int lines = lineCount();
        int commentCount = py ? countCommentLines(text) : 0;
        int blankCount = countBlankLines(text);

        int[] icons = {
                R.drawable.ic_copy, R.drawable.ic_goto, R.drawable.ic_goto,
                R.drawable.ic_comment, R.drawable.ic_find, R.drawable.ic_context,
                R.drawable.ic_uncomment, R.drawable.ic_blank_lines};
        String[] labels = {
                "获取名称", "跳转到赋值", "跳转到定义", "注释/取消",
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
                        : blockLines.length > 1
                                ? "选中 " + blockLines.length + " 行" : "当前行",
                text.isEmpty() ? "文件是空的" : "在全文中查找",
                lines > 1 ? "共 " + lines + " 行" : "只有 1 行",
                !py ? "非 Python 文件"
                        : commentCount > 0 ? commentCount + " 处注释" : "没有注释",
                blankCount > 0 ? blankCount + " 个空行" : "没有空行"};

        LinearLayout grid = Ui.col(this);
        grid.setPadding(0, Ui.dp(this, 4), 0, 0);
        final Dialog[] ref = new Dialog[1];
        int cols = Ui.isNarrow(this) ? 1 : 2;
        for (int i = 0; i < labels.length; i += cols) {
            LinearLayout row = Ui.row(this);
            for (int j = i; j < Math.min(i + cols, labels.length); j++) {
                final String action = actions[j];
                boolean on = enabled[j];
                LinearLayout cell = Ui.row(this);
                cell.setGravity(Gravity.CENTER_VERTICAL);
                cell.setPaddingRelative(Ui.dp(this, 10), Ui.dp(this, 8),
                        Ui.dp(this, 6), Ui.dp(this, 8));
                cell.setMinimumHeight(Ui.dp(this, 60));
                cell.setEnabled(on);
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
                sub.setSingleLine(true);
                sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams subP = Ui.lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                subP.topMargin = Ui.dp(this, 3);
                texts.addView(sub, subP);
                cell.addView(texts, Ui.lp(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                row.addView(cell, Ui.lp(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                if (j == i) {
                    View div = new View(this);
                    div.setBackgroundColor(Ui.BORDER);
                    LinearLayout.LayoutParams divP = Ui.lp(
                            Math.max(1, Ui.dp(this, 1)), Ui.dp(this, 36));
                    divP.gravity = Gravity.CENTER_VERTICAL;
                    row.addView(div, divP);
                }
            }
            if (i > 0) grid.addView(Ui.divider(this));
            grid.addView(row);
        }
        ref[0] = Ui.showDialog(this, "功能", null, grid,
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

    /** Comment lines the 去除注释 action would touch (same
     *  triple-quote tracking as transformCode, so the count and
     *  the action agree). */
    private int countCommentLines(String text) {
        int count = 0;
        boolean inTriple = false;
        String tripleQuote = "";
        for (String line : text.split("\n", -1)) {
            if (!inTriple && commentHashIndex(line) >= 0) count++;
            String trimmed = line.trim();
            if (!inTriple && (trimmed.contains("\"\"\"")
                    || trimmed.contains("'''"))) {
                String q = trimmed.contains("\"\"\"") ? "\"\"\"" : "'''";
                int first = trimmed.indexOf(q);
                if (trimmed.indexOf(q, first + 3) < 0) {
                    inTriple = true;
                    tripleQuote = q;
                }
            } else if (inTriple && line.contains(tripleQuote)) {
                inTriple = false;
            }
        }
        return count;
    }

    /** Blank lines 去除空行 would remove; the phantom element
     *  after a trailing newline does not count. */
    private int countBlankLines(String text) {
        if (text.isEmpty()) return 0;
        String[] lines = text.split("\n", -1);
        int count = 0;
        for (int i = 0; i < lines.length; i++) {
            if (i == lines.length - 1 && text.endsWith("\n")) break;
            if (lines[i].trim().isEmpty()) count++;
        }
        return count;
    }

    /**
     * No FAB-avoidance padding: the run/function FABs float over
     * the editor. Keep the uniform 12dp inset on right/bottom so
     * neither edge shows a blank strip (Yue, repeatedly).
     */
    private void scheduleEditorBottomPadding() {
        if (editor == null || editorPaddingPending) return;
        editorPaddingPending = true;
        editor.post(() -> {
            editorPaddingPending = false;
            updateEditorBottomPadding();
        });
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
            Io.write(f, editor.getText().toString());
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
            Io.write(f, editor.getText().toString());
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
        if (Ui.isNarrow(this)) {
            items.add(new Ui.MenuItem(R.drawable.ic_code, "代码库",
                    () -> showSnippets(anchor)));
        }
        items.addAll(Arrays.asList(
                new Ui.MenuItem(R.drawable.ic_save, "保存",
                        filePath == null && fileUri == null ? "保存为新文件" : "保存当前文件",
                        () -> {
                            if (filePath == null && fileUri == null) saveWithNameDialog();
                            else saveCurrent(true);
                        }),
                new Ui.MenuItem(R.drawable.ic_bug, "调试运行",
                        breakpoints.isEmpty() ? "点行号设断点"
                                : "断点 " + breakpointsText(),
                        () -> runCurrent(true)),
                new Ui.MenuItem(R.drawable.ic_gear, "运行配置",
                        "参数 · 输入 · 环境 · 目录",
                        this::showRunConfig),
                new Ui.MenuItem(R.drawable.ic_package, "导入分析",
                        "代码需要的库，勾选复制 import",
                        this::openImportAnalysis),
                new Ui.MenuItem(R.drawable.ic_outline, "代码大纲",
                        "思维导图 · 导入/变量/类/函数/入口，点节点跳转",
                        () -> showClassImportAnalysis(anchor)),
                new Ui.MenuItem(R.drawable.ic_eye, "布局预览",
                        "预览同目录 layout.html（Python 生成）",
                        this::openHtmlPreview),
                new Ui.MenuItem(R.drawable.ic_copy, "复制代码",
                        "整文件复制到剪贴板",
                        () -> {
                            setClipboard(editor.getText().toString());
                            Ui.notice(this, "已复制全部代码");
                        }),
                new Ui.MenuItem(R.drawable.ic_sparkle, "AI 辅助",
                        "解释 / 修改 / 生成",
                        () -> showAiMenu(anchor))
        ));
        Ui.showMenu(this, anchor, displayName, items, false);
    }

    /** Record one undo step before a programmatic edit. Every path
     *  that changes editor text outside typing must call this first:
     *  snippet insert, AI apply, paste, cut, symbol bar, completion,
     *  find/replace, comment toggle, quick fix, external reload. */
    private void pushUndoSnapshot() {
        history.pushProgrammatic(editor.getText().toString(),
                editor.getSelectionStart(), editor.getSelectionEnd());
        updateUndoButtons();
    }

    /** Code cleanup tools (editor menu + small-tools drawer). */
    private void transformCode(String kind) {
        String text = editor.getText().toString();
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
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < line.length(); i++) {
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
        return line.substring(0, hash).replaceAll("\\s+$", "");
    }

    private void toggleComment() {
        String text = editor.getText().toString();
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

    private void showRecent(View anchor) {
        List<String> recent = new ArrayList<>();
        for (String path : prefs.recentFiles()) {
            if (new File(path).isFile()) recent.add(path);
        }
        if (recent.isEmpty()) {
            Ui.notice(this, "还没有最近文件");
            return;
        }
        List<Ui.MenuItem> items = new ArrayList<>();
        for (String path : recent) {
            File f = new File(path);
            File parent = f.getParentFile();
            items.add(new Ui.MenuItem(R.drawable.ic_file, f.getName(),
                    parent != null ? parent.getName() : "",
                    () -> openFile(f, true)));
        }
        Ui.showMenu(this, anchor, "最近文件", items, false);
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

    private void saveAsSaf() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("text/x-python");
        String title = displayName != null && displayName.contains(".")
                ? displayName : "main.py";
        intent.putExtra(Intent.EXTRA_TITLE, title);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_SAVE_AS);
        } catch (Exception e) {
            saveWithNameFallback();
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
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Exception ignored) {}
        return "外部文件.py";
    }

    // ---------- External folder projects ----------

    /** Open one SAF document as a tab (deduped by uri). Returns tab index or -1. */
    private int openUriTab(Uri uri, String name, String tree, String proj,
                           boolean activate) {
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
                content = readEditorText(in);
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

    /** Explicit folder/project open: sibling .py files become tabs. */
    private void openInternalProject(File dir, File entry) {
        if (dir == null || !dir.isDirectory()) {
            openFile(entry, true);
            return;
        }
        File[] files = dir.listFiles();
        List<File> py = new ArrayList<>();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.getName().endsWith(".py")) py.add(f);
            }
        }
        py.sort((a, b) -> {
            boolean ae = a.getAbsolutePath().equals(entry.getAbsolutePath());
            boolean be = b.getAbsolutePath().equals(entry.getAbsolutePath());
            if (ae != be) return ae ? -1 : 1;
            boolean am = a.getName().equals("main.py");
            boolean bm = b.getName().equals("main.py");
            if (am != bm) return am ? -1 : 1;
            return a.getName().compareToIgnoreCase(b.getName());
        });
        if (py.size() > 10) py = py.subList(0, 10);
        captureActiveTab();
        int entryIndex = -1;
        int skippedLarge = 0;
        for (File f : py) {
            int existing = findTabByPath(f.getAbsolutePath());
            if (existing >= 0) {
                Tab t = tabs.get(existing);
                if (t.projectName == null) t.projectName = dir.getName();
                if (f.getAbsolutePath().equals(entry.getAbsolutePath())) {
                    entryIndex = existing;
                }
                continue;
            }
            try {
                String content = readEditorText(f);
                Tab t = new Tab();
                t.filePath = canonicalPath(f.getAbsolutePath());
                t.displayName = f.getName();
                t.projectName = dir.getName();
                t.savedContent = content;
                t.content = content;
                tabs.add(t);
                if (f.getAbsolutePath().equals(entry.getAbsolutePath())) {
                    entryIndex = tabs.size() - 1;
                }
            } catch (Exception e) {
                if (isEditorTooLarge(e)) skippedLarge++;
            }
        }
        if (entryIndex >= 0) {
            activeTab = -1;
            activateTab(entryIndex);
            Ui.notice(this, "已打开项目「" + dir.getName() + "」"
                    + (skippedLarge > 0
                            ? "（" + skippedLarge + " 个文件超过 "
                                    + (EDITOR_MAX_BYTES / 1024 / 1024)
                                    + "MB 未打开）" : ""));
        } else {
            openFile(entry, true);
        }
    }

    private File mirrorDirFor(String tree) {
        return new File(new File(prefs.projectsDir(), ".external"),
                Integer.toHexString(tree.hashCode()));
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
                                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                        android.net.Uri.parse("package:" + getPackageName()));
                                startActivity(i);
                                Ui.notice(this, "授权后回来再点运行，产物就会落到内部存储根目录");
                            } catch (Exception e) {
                                try {
                                    startActivity(new Intent(
                                            Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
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
            final String content = editor.getText().toString();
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
                Io.write(runFile, editor.getText().toString());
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

    /**
     * Snapshot for the built-in AI tools (filesDir/ai_context.json):
     * current file + code + selection + open tabs + project file list.
     * Merged into the shared document so console fields survive.
     * Called on pause, before opening AI chat and before running.
     */
    private void writeAiContext() {
        if (editor == null || prefs == null) return;
        captureActiveTab();
        writeAiContextInternal(editor.getText().toString(),
                editor.getSelectionStart(), selectedText());
    }

    /** Capture on UI thread, do the file/JSON work off it: opening
     *  AI chat must not jank on snapshot IO + project walk. */
    private void writeAiContextAsync() {
        if (editor == null || prefs == null) return;
        captureActiveTab();
        final String code = editor.getText().toString();
        final int sel = editor.getSelectionStart();
        final String selection = selectedText();
        new Thread(() -> writeAiContextInternal(code, sel, selection),
                "ai-context").start();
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
        Arrays.sort(kids, (a, b) -> {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            return a.getName().compareToIgnoreCase(b.getName());
        });
        for (File kid : kids) {
            if (out.length() >= 200) return;
            String name = kid.getName();
            if (kid.isDirectory()) {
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
                disk = readEditorText(f);
            } else if (fileUri != null) {
                try (InputStream in = getContentResolver().openInputStream(fileUri)) {
                    if (in == null) return;
                    // Capped while streaming: an oversize external
                    // write must not be buffered whole first.
                    // readEditorText throws past the cap, caught
                    // below as "no reload" (editor untouched).
                    disk = readEditorText(in);
                }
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
        draftFile().delete();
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
        String text = editor.getText().toString();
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
        String text = editor.getText().toString();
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
            if (newContent.equals(editor.getText().toString())) return;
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

    private void showAiMenu(View anchor) {
        String selected = selectedText();
        String code = editor.getText().toString();
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_bulb, "解释代码",
                selected.isEmpty() ? "解释整个文件" : "解释选中部分", () -> askAi(
                        "解释这段 Python 代码：\n```python\n"
                                + (selected.isEmpty() ? code : selected) + "\n```")));
        items.add(new Ui.MenuItem(R.drawable.ic_edit, "修改代码",
                "输入需求，AI 直接改当前文件", () -> Ui.showInputDialog(this, "修改代码",
                        "如：把循环改成列表推导式，并加上输入校验", "", "发送",
                        value -> {
                            if (value == null || value.trim().isEmpty()) return;
                            askAi("请按我的需求直接修改当前文件 " + displayName
                                    + "，用 propose_edit 写入，不要只把代码贴在回复里。"
                                    + "\n我的需求：" + value.trim()
                                    + "\n当前代码：\n```python\n" + code + "\n```");
                        })));
        items.add(new Ui.MenuItem(R.drawable.ic_sparkle, "生成代码",
                "描述需求，生成后复制回来", () -> Ui.showInputDialog(this, "生成代码",
                        "如：写一个爬取网页标题的脚本", "", "生成",
                        value -> askAi("用 Python " + BuildConfig.PY_VERSION + " 写代码：" + value
                                + "\n只给完整可运行代码和简短说明。"))));
        Ui.showMenu(this, anchor, "AI 辅助", items, false);
    }

    private void shareCode() {
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_SUBJECT, displayName);
        intent.putExtra(Intent.EXTRA_TEXT, editor.getText().toString());
        startActivity(Intent.createChooser(intent, "分享代码"));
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
        String text = editor.getText().toString();
        int lineStart = text.lastIndexOf('\n', Math.max(0, start - 1)) + 1;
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
                findPat = java.util.regex.Pattern.compile(needle,
                        prefs.findCase() ? 0
                                : java.util.regex.Pattern.CASE_INSENSITIVE
                                        | java.util.regex.Pattern.UNICODE_CASE);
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
        String text = editor.getText().toString();
        boolean cs = prefs.findCase();
        boolean word = prefs.findWord();
        if (prefs.findRegex()) {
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
            return out;
        }
        int idx = 0;
        while (idx + needle.length() <= text.length()) {
            int found = cs ? text.indexOf(needle, idx) : -1;
            if (!cs) {
                for (int i = idx; i + needle.length() <= text.length(); i++) {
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
            findCount.setText("正则错误");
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
                    editor.getText().toString(), start, end,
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
        String text = editor.getText().toString();
        String replRaw = replaceInput.getText().toString();
        StringBuilder out = new StringBuilder();
        int last = 0;
        for (int[] m : matches) {
            out.append(text, last, m[0]);
            out.append(replacementFor(needle, text, m[0], m[1], replRaw));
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
        String text = editor.getText().toString();
        int line = 1;
        int offset = 0;
        while (line < lineNumber && offset < text.length()) {
            if (text.charAt(offset) == '\n') line++;
            offset++;
        }
        int lineEnd = text.indexOf('\n', offset);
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
            case REQ_SAVE_AS: {
                Uri uri = data.getData();
                if (uri == null) return;
                String oldAiIdentity = aiFileKey();
                takePersistable(uri);
                int dup = findTabByUri(uri);
                if (dup >= 0 && dup != activeTab) {
                    tabs.remove(dup);
                    if (dup < activeTab) activeTab--;
                    lastTabSignature = "";
                }
                fileUri = uri;
                filePath = null;
                treeUri = null;
                projectName = null;
                displayName = queryDisplayName(uri);
                if (saveCurrent(true)) {
                    migrateAiFileIdentity(oldAiIdentity);
                    rememberSaveFolderAsProject(uri);
                }
                renderTabs();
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

    /** After saving into a system folder: remember it as the project
     *  when a covering grant exists, else just infer the folder name.
     *  No second picker or dialog interrupting the user. */
    private void rememberSaveFolderAsProject(Uri savedUri) {
        Uri covering = DirectoryActivity.coveringTreeGrant(this, savedUri);
        if (covering != null) {
            String projName = DirectoryActivity.treeDisplayName(this, covering);
            prefs.addExternalProject(projName, covering.toString());
            treeUri = covering.toString();
            projectName = projName;
        } else {
            projectName = DirectoryActivity.inferredProjectName(savedUri);
        }
        captureActiveTab();
        renderTabs();
        persistTabs();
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
        int line = editor.getLayout().getLineForVertical(
                Math.max(0, contentY)) + 1;
        line = Math.max(1, Math.min(line, lineCount()));
        if (breakpoints.contains(line)) {
            breakpoints.remove(line);
            Ui.notice(this, "已取消第 " + line + " 行断点");
        } else {
            breakpoints.add(line);
            Ui.notice(this, "断点 · 第 " + line + " 行");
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
        IdeTools.formatCode(this, editor.getText().toString(), json -> {
            formatBusy = false;
            if (isFinishing() || isDestroyed()) return;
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
        if (code == null || code.equals(editor.getText().toString())) return;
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
        final String snapCode = editor.getText().toString();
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
                                    editor.getText().toString())) {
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
                        Ui.showMenu(this, null, "跳转到定义", items, false);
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
                    && canonicalPath(filePath).equals(target)) {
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
                return editor == null ? null : editor.getText().toString();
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
            final String content = editor.getText().toString();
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
        DirectoryActivity.writeFmSelection(this, fmSelectMode, fmSelected);
        int y = fmScrollByDir.containsKey(fmDirKey())
                ? fmScrollByDir.get(fmDirKey()) : 0;
        DirectoryActivity.writeFmState(this, fmExternal,
                fmExternal ? "" : treeRootDir().getAbsolutePath(),
                fmExternal ? fmExtTreeUri : "",
                fmExternal ? fmCurrentDocId() : "",
                fmExternal ? fmExtProject : "", fmHighlight,
                fmExternal ? DirectoryActivity.joinTrail(fmExtTrailIds) : "",
                fmExternal ? DirectoryActivity.joinTrail(fmExtTrailNames)
                        : "",
                fmDirKey(), y);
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
    private boolean isProjectsRoot(File f) {
        return f != null && canonPath(f).equals(
                canonPath(prefs.projectsDir()));
    }

    private boolean isProjectsAncestor(File f) {
        if (f == null) return false;
        String path = canonPath(f);
        return canonPath(prefs.projectsDir()).startsWith(
                path + File.separator);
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

    private boolean fmCanGoUp() {
        if (showBookmarks || fmSelectMode) return true;
        if (fmExternal) return fmExtTrailIds.size() > 1;
        // Projects root can go up too: straight to internal storage.
        return !"/storage/emulated/0".equals(
                treeRootDir().getAbsolutePath());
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
        if (isProjectsRoot(cur) || isProjectsAncestor(cur)) {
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
        return name.toLowerCase(java.util.Locale.ROOT)
                .contains(fmQueryLowerCache);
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
                                    : isProjectsRoot(scanDir)
                                            || isProjectsAncestor(scanDir)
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
        return lowerQ.isEmpty() || name.toLowerCase(
                java.util.Locale.ROOT).contains(lowerQ);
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
        List<FmDrawerRow> rows = new ArrayList<>(sorted.size());
        int seen = 0;
        for (File kid : sorted) {
            if ((++seen & 63) == 0 && gen != fmRenderGen) return null;
            boolean isDir = dirSnap.get(kid);
            String key = kid.getAbsolutePath();
            boolean current = curCanon != null
                    && canonicalPath(key).equals(curCanon);
            String[] names = isDir ? kid.list() : null;
            rows.add(new FmDrawerRow(kid, null, kid.getName(),
                    DirectoryActivity.fmMeta(kid.lastModified(), isDir,
                            kid.length(),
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
                    q.isEmpty() ? "无法读取或文件夹是空的（无权限时系统会隐藏文件，请授权所有文件访问）"
                            : "当前目录没有匹配「" + q + "」的文件",
                    q.isEmpty() ? "点右上角菜单新建文件"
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
        } else {
            saveFmScroll();
            fmHighlight = d.uri.toString();
            syncFmState();
            setSidePanel(null);
            openUriTab(d.uri, d.name, fmExtTreeUri, fmExtProject, true);
        }
    }

    private void openTreeFile(File f) {
        String name = f.getName().toLowerCase(java.util.Locale.US);
        boolean text = name.endsWith(".py") || name.endsWith(".pyw")
                || name.endsWith(".txt") || name.endsWith(".md")
                || name.endsWith(".json") || name.endsWith(".toml")
                || name.endsWith(".cfg") || name.endsWith(".ini")
                || name.endsWith(".csv") || name.endsWith(".html")
                || name.endsWith(".css") || name.endsWith(".js")
                || !name.contains(".");
        if (!text) {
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
                                DirectoryActivity.zipExternal(this,
                                        Uri.parse(tree), docs, parentId,
                                        zipName);
                                ui.post(() -> {
                                    clearFmSelection();
                                    refreshFileTree();
                                    Ui.notice(this, "已压缩为 " + zipName);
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
            try {
                int total = 0;
                File firstDest = null;
                for (File zip : zips) {
                    File dest = toFolder
                            ? DirectoryActivity.uniqueChild(destBase,
                                    DirectoryActivity.zipBaseName(
                                            zip.getName()))
                            : destBase;
                    if (firstDest == null) firstDest = dest;
                    total += DirectoryActivity.unzipFile(zip, dest);
                }
                final int done = total;
                final File hl = toFolder ? firstDest : null;
                ui.post(() -> {
                    clearFmSelection();
                    if (hl != null) fmHighlight = hl.getAbsolutePath();
                    refreshFileTree();
                    Ui.notice(this, "已解压 " + done + " 个文件");
                });
            } catch (Exception e) {
                ui.post(() -> Ui.notice(this,
                        "解压失败：" + e.getMessage()));
            }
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
            try {
                int total = 0;
                for (DirectoryActivity.Doc zip : zips) {
                    total += DirectoryActivity.unzipExternal(this,
                            Uri.parse(tree), zip, parentId,
                            toFolder ? DirectoryActivity.zipBaseName(
                                    zip.name) : null);
                }
                final int done = total;
                ui.post(() -> {
                    clearFmSelection();
                    refreshFileTree();
                    Ui.notice(this, "已解压 " + done + " 个文件");
                });
            } catch (Exception e) {
                ui.post(() -> Ui.notice(this,
                        "解压失败：" + e.getMessage()));
            }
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
        Ui.showDialog(this, "删除 " + files.size() + " 项？",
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
        Ui.showDialog(this, "删除 " + docs.size() + " 项？",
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
                fmDisplayPath(), "跳转", value -> {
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
            addFmRow(DirectoryActivity.fmRow(this, row[0], row[1], true,
                    false, null, () -> enterFmInternal(f),
                    () -> fmBookmarkRowMenu(row[0], row[1], null)), false);
        }
        List<Prefs.ExternalProject> externals = prefs.externalProjects();
        if (!externals.isEmpty()) {
            treeContainer.addView(Ui.sectionTitle(this, "外部文件夹"));
            for (Prefs.ExternalProject e : externals) {
                if (!fmMatchesQuery(e.name)) continue;
                addFmRow(DirectoryActivity.fmRow(this, e.name,
                        "外部文件夹 · 长按菜单", true, false, null,
                        () -> enterFmExternal(e.treeUri, e.name, null, null),
                        () -> Ui.showMenu(this, null, e.name, Arrays.asList(
                                new Ui.MenuItem(R.drawable.ic_open, "打开",
                                        () -> enterFmExternal(e.treeUri,
                                                e.name, null, null)),
                                new Ui.MenuItem(R.drawable.ic_trash,
                                        "移除记录", true, () -> {
                                            prefs.removeExternalProject(
                                                    e.treeUri);
                                            renderTree();
                                        })), false)), false);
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
            addFmRow(DirectoryActivity.fmRow(this, b.name,
                    "外部文件夹 · " + (b.project != null ? b.project : ""),
                    true, false, null,
                    () -> enterFmExternal(b.treeUri, b.project, b.docId,
                            b.name),
                    () -> Ui.showMenu(this, null, b.name, Arrays.asList(
                            new Ui.MenuItem(R.drawable.ic_open, "打开",
                                    () -> enterFmExternal(b.treeUri,
                                            b.project, b.docId, b.name)),
                            new Ui.MenuItem(R.drawable.ic_trash, "删除书签",
                                    true, () -> {
                                        DirectoryActivity
                                                .removeExtBookmark(this,
                                                        b.treeUri, b.docId);
                                        Ui.notice(this, "已删除书签");
                                        renderTree();
                                    })), false)), false);
        }
        for (String mark : marks) {
            if (!fmMatchesQuery(mark)) continue;
            File f = new File(mark);
            addFmRow(DirectoryActivity.fmRow(this, f.getName(), mark, true,
                    false, null,
                    () -> {
                        if (f.isDirectory()) enterFmInternal(f);
                        else Ui.notice(this, "路径不存在：" + mark);
                    },
                    () -> fmBookmarkRowMenu(f.getName(), mark, mark)),
                    false);
        }
    }

    private void fmBookmarkRowMenu(String label, String path,
                                   String removablePath) {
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
                    true, () -> {
                        prefs.removeBookmark(removablePath);
                        Ui.notice(this, "已删除书签");
                        renderTree();
                    }));
        }
        Ui.showMenu(this, null, label, items, false);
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
            // Symlink cycles must not recurse forever.
            if (!visitedDirs.add(src.getCanonicalPath())) {
                throw new IllegalStateException(
                        "文件夹含循环链接：" + src.getName());
            }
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
                String newDocId = android.provider.DocumentsContract
                        .getDocumentId(created);
                for (DirectoryActivity.Doc kid : DirectoryActivity
                        .listChildrenOfStrict(this, Uri.parse(srcTree),
                                src.documentId)) {
                    copyExternal(kid, newDocId, srcTree, visitedDirs);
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
                        Io.write(new File(t.filePath), t.content);
                        t.savedContent = t.content;
                        syncDraftWrite(draftFileFor(t), null);
                    } else {
                        // Untitled tabs too: their only copy used to be
                        // a cache snapshot the system may reclaim.
                        syncDraftWrite(draftFileFor(t), t.content);
                    }
                } else {
                    // Clean tab: delete any stale draft now (and
                    // invalidate queued async writes) so undone
                    // edits cannot resurrect after process death.
                    syncDraftWrite(draftFileFor(t), null);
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
            for (Tab t : tabs) known.add(draftFileFor(t).getName());
            known.add(draftFile().getName());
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
     * restored from drafts/snapshots by restoreTabs(); ask whether
     * to keep them, and offer orphan drafts as recovered tabs.
     */
    private void maybeShowRecovery() {
        if (isFinishing() || isDestroyed()) return;
        captureActiveTab();
        List<Tab> dirty = new ArrayList<>();
        for (Tab t : tabs) if (t.dirty()) dirty.add(t);
        List<File> orphans = orphanDrafts();
        if (dirty.isEmpty() && orphans.isEmpty()) return;
        StringBuilder msg = new StringBuilder(
                "上次没有正常退出，未保存内容已自动保存为草稿。\n");
        java.util.Map<String, Integer> seenLabels = new java.util.HashMap<>();
        for (Tab t : dirty) {
            String label = tabLabel(t);
            int nth = seenLabels.getOrDefault(label, 0) + 1;
            seenLabels.put(label, nth);
            if (nth > 1) label = label + "（第 " + nth + " 个）";
            msg.append("\n· ").append(label).append("（未保存修改）");
        }
        if (!orphans.isEmpty()) {
            msg.append("\n· ").append(orphans.size())
                    .append(" 个未恢复草稿");
        }
        Ui.showDialog(this, "恢复未保存内容？", msg.toString(), null,
                new String[]{"丢弃草稿", "稍后", "恢复草稿"},
                new boolean[]{true, false, false},
                new Ui.DialogButton[]{
                        () -> discardRecovery(dirty, orphans),
                        null,
                        () -> {
                            int opened = 0;
                            for (File f : orphans) {
                                if (opened >= 5) break;
                                try {
                                    String content = readDraftText(f);
                                    if (content.trim().isEmpty()) continue;
                                    opened++;
                                    newUntitled(content, opened == 1
                                            ? "恢复草稿.py"
                                            : "恢复草稿" + opened + ".py");
                                    f.delete();
                                } catch (Exception ignored) {
                                }
                            }
                            Ui.notice(this, "已恢复未保存内容");
                        }});
    }

    private void discardRecovery(List<Tab> dirty, List<File> orphans) {
        boolean activeDirty = false;
        for (Tab t : dirty) {
            if (tabs.indexOf(t) == activeTab) activeDirty = true;
            t.content = t.savedContent;
            try {
                draftFileFor(t).delete();
            } catch (Exception ignored) {
            }
        }
        for (File f : orphans) {
            try {
                f.delete();
            } catch (Exception ignored) {
            }
        }
        if (activeDirty) setEditorContent(savedContent);
        lastTabSignature = "";
        renderTabs();
        updateTitle();
        persistTabs();
        Ui.notice(this, "已丢弃草稿");
    }

    @Override
    public void onBackPressed() {
        if (filePanel != null
                && filePanel.getVisibility() == View.VISIBLE) {
            if (!fmGoUp()) setSidePanel(null);
            return;
        }
        if (drawerOpen && !wideRail) {
            setDrawer(false);
            return;
        }
        if (findBar.getVisibility() == View.VISIBLE) {
            findBar.setVisibility(View.GONE);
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
        if (analysisTask != null) ui.removeCallbacks(analysisTask);
        analysisExec.shutdownNow();
        getSharedPreferences("yupy_ide", MODE_PRIVATE).edit()
                .putBoolean("clean_exit", true).commit();
        super.onDestroy();
    }

    // ---------- Side panels: file tree (left of tabs) / tools (right) ----------

    private FrameLayout sideScrim;
    private LinearLayout filePanel;

    private void buildSidePanels(FrameLayout root) {
        sideScrim = new FrameLayout(this);
        sideScrim.setBackgroundColor(0x66000000);
        sideScrim.setVisibility(View.GONE);
        sideScrim.setOnClickListener(v -> setSidePanel(null));
        root.addView(sideScrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        int width = Math.min(Ui.dp(this, 300),
                (int) (getResources().getDisplayMetrics().widthPixels * 0.8f));
        filePanel = Ui.col(this);
        filePanel.setBackgroundColor(Ui.panelColor());
        filePanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                width, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.gravity = Gravity.START;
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

    /** Friendly short path: never show /data/user/0/<pkg> plumbing. */
    private String shortPath(String path) {
        String projects = new File(getFilesDir(), "projects")
                .getAbsolutePath();
        if (path.equals(projects)) return "项目目录";
        if (path.startsWith(projects + "/")) {
            return "项目 / " + path.substring(projects.length() + 1)
                    .replace("/", " / ");
        }
        String files = getFilesDir().getAbsolutePath();
        if (path.startsWith(files)) {
            String rest = path.substring(files.length());
            return "应用文件" + rest.replace("/", " / ");
        }
        if (path.equals("/storage/emulated/0")) return "内部存储";
        if (path.startsWith("/storage/emulated/0/")) {
            return "内部存储 / " + path.substring(
                    "/storage/emulated/0/".length()).replace("/", " / ");
        }
        return path;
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
        fmTitleView.setText(fmSelectMode
                ? "已选 " + fmSelected.size()
                : showBookmarks ? "书签" : "文件管理");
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
        pathView.setEllipsize(null);
        pathView.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
        pathView.setBackground(Ui.bg(Ui.TRACK, Ui.R_SELECT, this));
        pathView.setPadding(Ui.dp(this, 9), Ui.dp(this, 6),
                Ui.dp(this, 9), Ui.dp(this, 6));
        pathView.setMinHeight(Ui.dp(this, 44));
        pathView.setGravity(Gravity.CENTER_VERTICAL);
        pathView.setClickable(true);
        Ui.addRipple(pathView, 8);
        pathView.setContentDescription("当前路径 " + fmDisplayPath()
                + "，点击输入路径跳转");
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
        fmDesiredScroll = fmFirstOpen && fmVisible
                && !fmScrollToHighlight ? 0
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
        search.setHint("搜索当前目录");
        search.setText(treeQuery);
        search.setTextSize(13);
        search.setTextColor(Ui.TEXT);
        search.setHintTextColor(Ui.FAINT);
        search.setSingleLine(true);
        search.setBackground(Ui.bgStroke(Ui.BG, Ui.BORDER, 10, this));
        search.setMinHeight(Ui.dp(this, 44));
        search.setPadding(Ui.dp(this, 12), Ui.dp(this, 8),
                Ui.dp(this, 12), Ui.dp(this, 8));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,
                    int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s,
                    int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                // Debounce: every keystroke used to rescan and
                // rebuild the whole drawer list synchronously.
                String next = s.toString().trim();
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

    private TextView fmSelBtn(String label, Runnable action) {
        TextView b = Ui.text(this, label, 12.5f, Ui.BLUE_DARK, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dp(this, 7), Ui.dp(this, 9),
                Ui.dp(this, 7), Ui.dp(this, 9));
        b.setMinHeight(Ui.dp(this, 44));
        b.setMinWidth(Ui.dp(this, 44));
        b.setClickable(true);
        Ui.addRipple(b, 8);
        Ui.pressable(b);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private void copyToolText(String text) {
        android.content.ClipboardManager cm =
                (android.content.ClipboardManager)
                        getSystemService(android.content.Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(android.content.ClipData
                    .newPlainText("tool", text));
            Ui.notice(this, "已复制");
        }
    }

}
