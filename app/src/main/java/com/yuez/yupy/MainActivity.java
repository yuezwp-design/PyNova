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
    private EditText replaceInput;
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
    private View analysisDiv1;
    private View analysisDiv2;
    private View analysisDiv3;
    private ImageView selUndoBtn;
    private ImageView selRedoBtn;
    private ImageView analysisIcon;
    private ImageView runFab;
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
    private boolean drawerOpen;
    private LinearLayout drawerMenu;
    private int drawerWidth;
    private int cachedLineCount = -1;
    private int lastGutterLines = -1;
    private Runnable drawerInfoTask;

    private String filePath;      // absolute path inside app storage, or null
    private Uri fileUri;          // SAF uri, or null
    private String treeUri;       // external folder project this tab belongs to
    private String projectName;   // external folder project display name
    private String displayName = "新建.py";
    private String savedContent = "";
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
        UndoHistory history = new UndoHistory();
        boolean dirty() {
            return content.length() != savedContent.length()
                    || !content.equals(savedContent);
        }
    }
    private final List<Tab> tabs = new ArrayList<>();
    private int activeTab = -1;
    private String lastTabSignature = "";
    private Runnable highlightTask;
    private Runnable visibleHighlightTask;
    private final Paint wavePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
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
        Ui.applyTheme(this);
        prefs = new Prefs(this);
        // Crash/kill detection: clean_exit is cleared here and set in
        // onDestroy; still cleared at next launch = abnormal exit.
        android.content.SharedPreferences ideSp =
                getSharedPreferences("yupy_ide", MODE_PRIVATE);
        abnormalExit = !ideSp.getBoolean("clean_exit", true);
        ideSp.edit().putBoolean("clean_exit", false).commit();
        buildUi();
        ensureDefaultProject();
        boolean restored = restoreTabs();
        if (handleRevealIntent(getIntent())) return;
        String start = getIntent().getStringExtra("path");
        if (handleIncomingIntent(getIntent())) {
            // Opened from another app / document provider (.py association)
        } else if (start != null && !start.isEmpty() && new File(start).isFile()) {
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
        consumePendingGoto();
        scheduleAnalysis();
        updateTitle();
        if (drawerOpen) updateDrawerInfo();
        writeAiContext();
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
        bar.setBackgroundColor(Ui.CARD);
        bar.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        ImageView menu = Ui.iconBtn(this, R.drawable.ic_menu, "菜单");
        menu.setOnClickListener(v -> setDrawer(true));
        bar.addView(menu);
        LinearLayout titles = Ui.col(this);
        titleView = Ui.text(this, "新建.py", 18, Ui.TEXT, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titles.addView(titleView);
        subtitleView = Ui.text(this, "PyNova", 12, Ui.MUTED, false);
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams subP = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subP.topMargin = Ui.dp(this, 4);
        titles.addView(subtitleView, subP);
        titles.setMinimumHeight(Ui.dp(this, 44));
        titles.setGravity(Gravity.CENTER_VERTICAL);
        titles.setClickable(true);
        titles.setOnClickListener(v -> Ui.showInfoDialog(this, "完整文件名",
                titleView.getText() + "\n" + subtitleView.getText()
                        + (filePath != null ? "\n" + filePath : "")));
        bar.addView(titles, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        undoBtn = Ui.iconBtn(this, R.drawable.ic_undo, "撤销");
        undoBtn.setOnClickListener(v -> doUndo());
        bar.addView(undoBtn);
        redoBtn = Ui.iconBtn(this, R.drawable.ic_redo, "重做");
        redoBtn.setOnClickListener(v -> doRedo());
        bar.addView(redoBtn);
        ImageView folder = Ui.iconBtn(this, R.drawable.ic_folder, "项目与文件");
        folder.setOnClickListener(this::showFileMenu);
        bar.addView(folder);
        ImageView bulb = Ui.iconBtn(this, R.drawable.ic_plus, "代码库");
        bulb.setOnClickListener(v -> showSnippets(v));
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
        topSlot.setBackgroundColor(Ui.CARD);
        content.addView(topSlot, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 56)));
        topSlot.addView(bar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        buildSelectionBar(topSlot);
        content.addView(divider());

        tabScroll = new HorizontalScrollView(this);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabScroll.setBackgroundColor(Ui.CARD);
        tabBar = Ui.row(this);
        tabBar.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
        tabScroll.addView(tabBar);
        content.addView(tabScroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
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
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setBackground(null);
        editor.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 16));
        editor.setLineSpacing(0, 1.3f);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        editor.setHorizontallyScrolling(true);
        editor.setHighlightColor(prefs.editorDark() ? 0x8C3B8BFF : 0x8C7FB2FF);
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
        analysisBar.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 4), 0);
        analysisBar.setMinimumHeight(Ui.dp(this, 32));
        analysisBar.setGravity(Gravity.CENTER_VERTICAL);
        analysisBar.setVisibility(View.GONE);
        Ui.addRipple(analysisBar, 0);
        analysisBar.setClickable(true);
        analysisIcon = new ImageView(this);
        analysisIcon.setImageResource(R.drawable.ic_info);
        int aip = Ui.dp(this, 2);
        analysisIcon.setPadding(aip, aip, aip, aip);
        analysisBar.addView(analysisIcon, Ui.lp(Ui.dp(this, 18), Ui.dp(this, 18)));
        analysisErrors = Ui.text(this, "", 12, Ui.RED, true);
        analysisErrors.setPadding(Ui.dp(this, 6), Ui.dp(this, 2), Ui.dp(this, 6), Ui.dp(this, 2));
        analysisErrors.setMinHeight(Ui.dp(this, 32));
        analysisErrors.setGravity(Gravity.CENTER);
        analysisErrors.setClickable(true);
        analysisErrors.setOnClickListener(v -> showIssueDetailOfLevel(true));
        analysisBar.addView(analysisErrors);
        analysisDiv1 = barDivider();
        analysisBar.addView(analysisDiv1);
        analysisWarnings = Ui.text(this, "", 12, Ui.YELLOW, true);
        analysisWarnings.setPadding(Ui.dp(this, 6), Ui.dp(this, 2), Ui.dp(this, 6), Ui.dp(this, 2));
        analysisWarnings.setMinHeight(Ui.dp(this, 32));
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
        analysisBar.addView(analysisText, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        analysisDiv3 = barDivider();
        analysisBar.addView(analysisDiv3);
        analysisAiBtn = Ui.text(this, "AI 分析", 12, Ui.BLUE_DARK, true);
        analysisAiBtn.setBackground(null);
        analysisAiBtn.setPadding(Ui.dp(this, 8), Ui.dp(this, 2),
                Ui.dp(this, 8), Ui.dp(this, 2));
        analysisAiBtn.setMinHeight(Ui.dp(this, 32));
        analysisAiBtn.setGravity(Gravity.CENTER);
        Ui.addRipple(analysisAiBtn, 0);
        analysisAiBtn.setClickable(true);
        analysisAiBtn.setVisibility(View.GONE);
        analysisAiBtn.setOnClickListener(v -> aiAnalyzeIssues());
        LinearLayout.LayoutParams aiP = Ui.lp(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        aiP.leftMargin = 0;
        analysisBar.addView(analysisAiBtn, aiP);
        analysisBar.setOnClickListener(v -> showIssues());
        content.addView(analysisBar, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // Completion: flat text row, vertical dividers, no capsules.
        completionScroll = new HorizontalScrollView(this);
        completionScroll.setHorizontalScrollBarEnabled(false);
        completionBar = Ui.row(this);
        completionBar.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
        completionBar.setGravity(Gravity.CENTER_VERTICAL);
        completionScroll.addView(completionBar);
        completionScroll.setVisibility(View.GONE);
        content.addView(completionScroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Symbol bar
        symbolScroll = new HorizontalScrollView(this);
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
        fab.setColorFilter(android.graphics.Color.WHITE);
        fab.setScaleType(ImageView.ScaleType.CENTER);
        fab.setBackground(Ui.bg(Ui.BLUE, 999, this));
        fab.setElevation(Ui.dp(this, 6));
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
        fabP.rightMargin = Ui.dp(this, 16);
        // Clear of the symbol bar (and completion bar when it shows).
        fabP.bottomMargin = Ui.dp(this, 76);
        root.addView(fab, fabP);
        Ui.enter(fab, 120);

        buildDrawer(root);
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
        selectionBar.setBackgroundColor(Ui.CARD);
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
            copySelection(true);
        }));
        selectionBar.addView(selBtn(R.drawable.ic_copy, "复制", () -> {
            copySelection(false);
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
                    new Ui.MenuItem(R.drawable.ic_select, "全选",
                            () -> editor.setSelection(0, editor.getText().length())),
                    new Ui.MenuItem(R.drawable.ic_share, "分享", this::shareSelection),
                    new Ui.MenuItem(R.drawable.ic_play, "运行选中", this::runSelection),
                    new Ui.MenuItem(R.drawable.ic_code, "跳转到定义",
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

    private void copySelection(boolean cut) {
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
        findBar.setBackgroundColor(Ui.CARD);
        findBar.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        findBar.setVisibility(View.GONE);
        LinearLayout row1 = Ui.row(this);
        ImageView findIcon = new ImageView(this);
        findIcon.setImageResource(R.drawable.ic_find);
        findIcon.setColorFilter(Ui.MUTED);
        int ip = Ui.dp(this, 8);
        findIcon.setPadding(ip, ip, ip, ip);
        row1.addView(findIcon, Ui.lp(Ui.dp(this, 38), Ui.dp(this, 38)));
        findInput = smallInput("查找");
        row1.addView(findInput, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        findCount = Ui.text(this, "0/0", 13, Ui.MUTED, true);
        findCount.setGravity(Gravity.CENTER);
        findCount.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 4), 0);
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
        r2.topMargin = Ui.dp(this, 8);
        r2.leftMargin = Ui.dp(this, 40);
        replaceInput = smallInput("替换为");
        row2.addView(replaceInput, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row2.addView(Ui.spacer(this, 6, 1));
        TextView rep = Ui.button(this, "替换", false);
        rep.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        rep.setOnClickListener(v -> replaceOne());
        row2.addView(rep);
        row2.addView(Ui.spacer(this, 6, 1));
        TextView repAll = Ui.button(this, "全部替换", false);
        repAll.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        repAll.setOnClickListener(v -> replaceAll());
        row2.addView(repAll);
        row2.addView(Ui.spacer(this, 4, 1));
        findBar.addView(row2, r2);
        content.addView(findBar, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private EditText smallInput(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextSize(14);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.FAINT);
        e.setBackground(Ui.bgStroke(Ui.BG, Ui.BORDER, 12, this));
        e.setMinimumHeight(Ui.dp(this, 44));
        e.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        return e;
    }

    private void buildSymbolBar() {
        String[] symbols = {"Tab", ":", ";", "'", "\"", "#", "(", ")", "[", "]", "{", "}",
                "=", "<", ">", "+", "-", "*", "/", "_", ".", ",", "%", "!", "&", "|"};
        for (String s : symbols) {
            TextView b = Ui.text(this, s, 14, Ui.TEXT, false);
            b.setGravity(Gravity.CENTER);
            b.setTypeface(Typeface.MONOSPACE);
            b.setMinWidth(Ui.dp(this, s.equals("Tab") ? 48 : 36));
            b.setMinHeight(Ui.dp(this, 30));
            b.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
            // Flat text key: no card, just a hairline divider.
            b.setBackground(null);
            Ui.addRipple(b, 0);
            b.setClickable(true);
            Ui.pressable(b);
            b.setOnClickListener(v -> insertSymbol(s));
            LinearLayout.LayoutParams bp = Ui.lp(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 30));
            symbolBar.addView(b, bp);
            View divider = new View(this);
            divider.setBackgroundColor(Ui.BORDER);
            LinearLayout.LayoutParams dlp = Ui.lp(Math.max(1, Ui.dp(this, 1)),
                    Ui.dp(this, 14));
            dlp.gravity = Gravity.CENTER_VERTICAL;
            symbolBar.addView(divider, dlp);
        }
    }

    private void insertSymbol(String s) {
        int start = Math.max(0, editor.getSelectionStart());
        int end = Math.max(start, editor.getSelectionEnd());
        String selected = editor.getText().subSequence(start, end).toString();
        String insert;
        int cursor;
        if (s.equals("Tab")) {
            StringBuilder spaces = new StringBuilder();
            for (int i = 0; i < prefs.tabWidth(); i++) spaces.append(' ');
            insert = spaces.toString();
            cursor = start + insert.length();
        } else if (s.equals("(") || s.equals("[") || s.equals("{")) {
            String close = s.equals("(") ? ")" : s.equals("[") ? "]" : "}";
            insert = s + selected + close;
            cursor = start + 1 + selected.length();
        } else {
            insert = s;
            cursor = start + s.length();
        }
        if (insert.equals(selected)) return;
        pushUndoSnapshot();
        applyingEdit = true;
        try {
            editor.getText().replace(start, end, insert);
            editor.setSelection(cursor);
        } finally {
            applyingEdit = false;
        }
        editor.requestFocus();
        afterEdit(true);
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
        drawerPanel.setBackgroundColor(Ui.CARD);
        drawerPanel.setVisibility(View.GONE);
        drawerWidth = Math.min(Ui.dp(this, 320),
                (int) (getResources().getDisplayMetrics().widthPixels * 0.82f));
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
        menu.addView(drawerItem(R.drawable.ic_layers, "IDE 工具", () -> {
            setDrawer(false);
            showIdeTools(null);
        }));
        menu.addView(drawerItem(R.drawable.ic_package, "Pip 装包",
                () -> { setDrawer(false); startActivity(new Intent(this, PipActivity.class)); }));
        menu.addView(drawerItem(R.drawable.ic_sparkle, "AI 助手", () -> {
            setDrawer(false);
            openMainAiChat();
        }));
        menu.addView(drawerItem(R.drawable.ic_book, "示例",
                () -> {
                    setDrawer(false);
                    startActivityForResult(new Intent(this, ExamplesActivity.class), REQ_EXAMPLES);
                }));

        menu.addView(drawerSection("设置"));
        menu.addView(drawerItem(R.drawable.ic_gear, "设置",
                () -> { setDrawer(false); startActivity(new Intent(this, SettingsActivity.class)); }));
        menu.addView(drawerItem(R.drawable.ic_bulb, "学习",
                () -> {
                    setDrawer(false);
                    startActivityForResult(new Intent(this, LearnActivity.class), REQ_LEARN);
                }));
    }

    private TextView drawerSection(String s) {
        TextView t = Ui.text(this, s, 13, Ui.MUTED, true);
        LinearLayout.LayoutParams p = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, 14);
        p.bottomMargin = Ui.dp(this, 4);
        p.leftMargin = Ui.dp(this, 4);
        t.setLayoutParams(p);
        return t;
    }

    private View drawerItem(int iconRes, String label, Runnable action) {
        LinearLayout row = Ui.row(this);
        row.setPadding(Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6));
        row.setMinimumHeight(Ui.dp(this, 44));
        row.setBackground(Ui.ripple(this, 12));
        row.setClickable(true);
        FrameLayout tile = new FrameLayout(this);
        tile.setBackground(Ui.bg(Ui.BLUE_SOFT, 11, this));
        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        iv.setColorFilter(Ui.BLUE_DARK);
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
        startActivityForResult(new Intent(this, DirectoryActivity.class), REQ_DIRECTORY);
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
        drawerOpen = open;
        if (open) {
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
            drawerScrim.setVisibility(View.VISIBLE);
            drawerPanel.setVisibility(View.VISIBLE);
            drawerScrim.setAlpha(0f);
            drawerPanel.setTranslationX(-drawerWidth);
            drawerScrim.animate().alpha(1f).setDuration(220)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator())
                    .start();
            if (drawerMenu != null) Ui.enterChildren(drawerMenu, 14);
            drawerPanel.animate().translationX(0f).setDuration(240)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator())
                    .start();
        } else {
            if (runFab != null) runFab.setVisibility(View.VISIBLE);
            drawerScrim.animate().alpha(0f).setDuration(200)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator())
                    .withEndAction(() -> {
                        if (!drawerOpen) drawerScrim.setVisibility(View.GONE);
                    }).start();
            drawerPanel.animate().translationX(-drawerWidth).setDuration(220)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator())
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
        editor.setHighlightColor(theme.dark ? 0x8C3B8BFF : 0x8C7FB2FF);
        editor.setHintTextColor(theme.comment);
        editor.setTextSize(prefs.fontSize());
        gutter.setGutterTextSize(prefs.fontSize());
        Typeface face = "serif".equals(prefs.fontFamily()) ? Typeface.SERIF
                : "sans".equals(prefs.fontFamily()) ? Typeface.SANS_SERIF
                : Typeface.MONOSPACE;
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
        lastGutterMarkSig = "";
        updateGutter();
        renderAnalysisBar();
        if (editor != null) editor.invalidate();
    }

    private void updateTitle() {
        if (titleView == null) return;
        titleView.setText(displayName + (isDirty() ? "  *" : ""));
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
            sub = sub + " · 运行快照（临时副本）";
        }
        subtitleView.setText(sub);
        titleView.setContentDescription(displayName);
        subtitleView.setContentDescription(sub);
    }

    /** Project name for the subtitle: first path segment under
     *  the projects root (nested files still show their project,
     *  not the immediate parent folder); cache temp copies are
     *  labelled 临时运行. */
    private String projectNameFor(File f) {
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

    private boolean isDirty() {
        if (editor == null) return false;
        CharSequence text = editor.getText();
        if (text.length() != savedContent.length()) return true;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) != savedContent.charAt(i)) return true;
        }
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
                return dark ? 0xFFFFC94D : 0xFFEAB308;
            default:
                return dark ? 0xFF8A9BB0 : 0xFF8494A9;
        }
    }

    private void updateGutter() {
        if (gutter == null || editor == null) return;
        int lines = lineCount();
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
        editor.addTextChangedListener(new TextWatcher() {
            private String deletedText = "";
            private int editStart;
            private int insertedLen;
            private int beforeSel;
            private int beforeSelEnd;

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
                long now = System.currentTimeMillis();
                if (history.beginTypingEdit(now, lastInsert, deletedText)) {
                    // Rebuild the pre-edit text by reversing this one edit
                    // instead of copying the whole file on every keystroke.
                    String cur = s.toString();
                    int from = Math.max(0, Math.min(editStart, cur.length()));
                    int to = Math.max(from, Math.min(editStart + insertedLen, cur.length()));
                    String beforeText = cur.substring(0, from) + deletedText
                            + cur.substring(to);
                    history.commitTypingSnapshot(beforeText, beforeSel, beforeSelEnd);
                }
                handleAutoInsert();
                afterEdit(true);
            }
        });
    }

    private void handleAutoInsert() {
        if (lastInsert.length() != 1) return;
        char c = lastInsert.charAt(0);
        int pos = lastInsertStart + 1;
        Editable text = editor.getText();
        if (pos > text.length()) return;
        applyingEdit = true;
        try {
            if (c == '(' || c == '[' || c == '{') {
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
                int lineStart = lastInsertStart;
                while (lineStart > 0 && text.charAt(lineStart - 1) != '\n') lineStart--;
                String prevLine = text.subSequence(lineStart, lastInsertStart).toString();
                int indent = 0;
                while (indent < prevLine.length() && prevLine.charAt(indent) == ' ') indent++;
                String trimmed = prevLine.trim();
                if (trimmed.endsWith(":")) {
                    indent += prefs.tabWidth();
                } else if (trimmed.equals("pass") || trimmed.equals("break")
                        || trimmed.equals("continue") || trimmed.startsWith("return")
                        || trimmed.startsWith("raise")) {
                    indent = Math.max(0, indent - prefs.tabWidth());
                }
                if (indent > 0) {
                    StringBuilder spaces = new StringBuilder();
                    for (int i = 0; i < indent; i++) spaces.append(' ');
                    text.insert(pos, spaces.toString());
                    editor.setSelection(pos + indent);
                }
            }
        } finally {
            applyingEdit = false;
        }
    }

    /** Programmatic edits (format/undo/snippet/paste/replace/AI)
     *  clear stale completion; only user typing may show it. */
    private void afterEdit() {
        afterEdit(false);
    }

    private void afterEdit(boolean userTyping) {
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
        if (editor.getText().length() > 1_500_000) {
            // Huge file (tens/hundreds of thousands of lines):
            // realtime analysis off, highlight stays windowed.
            currentIssues = new ArrayList<>();
            analysisRan = true;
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
                if (!source.equals(editor.getText().toString())) return;
                applyIssues(filtered, source);
            });
          } catch (Throwable ignored) {
            // Background analysis failure must never crash the app.
          }
        });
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
        String[] lines = source.split("\n", -1);
        int[] starts = new int[lines.length];
        int pos = 0;
        for (int i = 0; i < lines.length; i++) {
            starts[i] = pos;
            pos += lines[i].length() + 1;
        }
        boolean dark = prefs.editorDark();
        java.util.Set<Integer> tinted = new java.util.HashSet<>();
        java.util.Set<Integer> severeLines = new java.util.HashSet<>();
        for (Analyzer.Issue issue : issues) {
            if (issue.severe()) severeLines.add(issue.line);
        }
        for (Analyzer.Issue issue : issues) {
            int line0 = issue.line - 1;
            if (line0 < 0 || line0 >= lines.length) continue;
            int lineStart = starts[line0];
            int lineEnd = lineStart + lines[line0].length();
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
            analysisErrors.setText("错误 " + errors);
            analysisErrors.setTextColor(issueColor(Analyzer.ERROR));
            analysisErrors.setVisibility(errors > 0 ? View.VISIBLE : View.GONE);
            analysisWarnings.setText("警告 " + warnings);
            analysisWarnings.setTextColor(issueColor(Analyzer.WARNING));
            analysisWarnings.setVisibility(warnings > 0 ? View.VISIBLE : View.GONE);
            if (analysisAiBtn != null) {
                analysisAiBtn.setVisibility(errors > 0 ? View.VISIBLE : View.GONE);
            }
            if (analysisDiv1 != null) {
                analysisDiv1.setVisibility(errors > 0 && warnings > 0
                        ? View.VISIBLE : View.GONE);
            }
            if (analysisDiv2 != null) {
                analysisDiv2.setVisibility(errors > 0 || warnings > 0
                        ? View.VISIBLE : View.GONE);
            }
            if (analysisDiv3 != null) {
                analysisDiv3.setVisibility(errors > 0
                        ? View.VISIBLE : View.GONE);
            }
            StringBuilder sb = new StringBuilder();
            if (others > 0) sb.append("其他 ").append(others).append(" · ");
            Analyzer.Issue focus = cursorLineIssue();
            if (focus == null) focus = currentIssues.get(0);
            sb.append("第 ").append(focus.line).append(" 行：")
                    .append(focus.message);
            label = sb.toString();
        }
        String sig = errors + "/" + warnings + "/" + others + "/"
                + dark + "/" + label;
        if (sig.equals(lastAnalysisSig)
                && analysisBar.getVisibility() == View.VISIBLE) {
            return; // nothing visible changed; skip re-layout
        }
        lastAnalysisSig = sig;
        if (!label.equals(analysisText.getText().toString())) {
            analysisText.setText(label);
        }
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
        panel.setPadding(Ui.dp(this, 8), Ui.dp(this, 8),
                Ui.dp(this, 8), Ui.dp(this, 8));
        LinearLayout header = Ui.row(this);
        header.setPadding(Ui.dp(this, 8), Ui.dp(this, 4),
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
        issuesPopup = new PopupWindow(panel, screenW - Ui.dp(this, 16),
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        issuesPopup.setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(
                        android.graphics.Color.TRANSPARENT));
        issuesPopup.setElevation(Ui.dp(this, 12));
        issuesPopup.setOutsideTouchable(true);
        close.setOnClickListener(v -> issuesPopup.dismiss());
        panel.measure(View.MeasureSpec.makeMeasureSpec(
                        screenW - Ui.dp(this, 16), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0,
                        View.MeasureSpec.UNSPECIFIED));
        int maxH = (int) (screenH * 0.55f);
        if (panel.getMeasuredHeight() > maxH) issuesPopup.setHeight(maxH);
        View root = getWindow().getDecorView();
        issuesPopup.showAtLocation(root, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL,
                0, Ui.dp(this, 8));
        panel.setAlpha(0f);
        panel.setTranslationY(Ui.dp(this, 16));
        panel.animate().alpha(1f).translationY(0f).setDuration(180)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .withEndAction(() -> { panel.setAlpha(1f); panel.setTranslationY(0f); })
                .start();
        panel.postDelayed(() -> { panel.setAlpha(1f); panel.setTranslationY(0f); }, 700);
    }

    private View issueRow(Analyzer.Issue issue) {
        LinearLayout row = Ui.row(this);
        row.setPadding(Ui.dp(this, 12), Ui.dp(this, 8),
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
            fixP.leftMargin = Ui.dp(this, 8);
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
                Ui.dp(this, 20), Ui.dp(this, 8));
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
            TextView code = Ui.text(this, codeLine, 13, Ui.TEXT, false);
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
        msg.setLineSpacing(0, 1.45f);
        LinearLayout.LayoutParams msgP = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        msgP.topMargin = Ui.dp(this, 12);
        panel.addView(msg, msgP);
        if (!issue.suggestion.isEmpty()) {
            TextView sug = Ui.text(this, issue.suggestion, 13, Ui.MUTED, false);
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
        // Flat text action rows.
        java.util.List<String[]> actions = new java.util.ArrayList<>();
        actions.add(new String[]{"禁用此消息", "disable"});
        if (issue.hasFix()) actions.add(new String[]{issue.fixLabel, "fix"});
        actions.add(new String[]{"跳转到该行", "goto"});
        actions.add(new String[]{"AI 分析", "ai"});
        actions.add(new String[]{"关闭", "close"});
        for (int i = 0; i < actions.size(); i++) {
            String[] act = actions.get(i);
            if (i > 0) {
                View d = new View(this);
                d.setBackgroundColor(Ui.BORDER);
                panel.addView(d, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        Math.max(1, Ui.dp(this, 1))));
            }
            TextView row = Ui.text(this, act[0], 14,
                    "disable".equals(act[1]) ? Ui.RED : Ui.BLUE_DARK, false);
            row.setMinHeight(Ui.dp(this, 44));
            row.setGravity(Gravity.CENTER_VERTICAL);
            Ui.addRipple(row, 0);
            row.setClickable(true);
            row.setOnClickListener(v -> {
                dialog.dismiss();
                switch (act[1]) {
                    case "disable":
                        prefs.setIssueDisabled(issueKey(issue), true);
                        if (issuesPopup != null) issuesPopup.dismiss();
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
            panel.addView(row);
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
                + Ui.dp(this, 48);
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
            items.add(new Ui.MenuItem(R.drawable.ic_edit, "跳转到赋值",
                    "第 " + assign.line + " 行",
                    () -> gotoLineCol(assign.line, assign.col,
                            assign.col + name.length())));
        } else {
            items.add(Ui.MenuItem.disabled(R.drawable.ic_edit, "跳转到赋值",
                    "没找到赋值"));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_code, "跳转到定义",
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
        if (editorScrolling) {
            // Scope scan + span churn mid-fling = jank.
            if (occurrenceTask != null) ui.removeCallbacks(occurrenceTask);
            occurrenceTask = this::applyOccurrences;
            ui.postDelayed(occurrenceTask, 220);
            return;
        }
        Editable text = editor.getText();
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
    }

    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private void scheduleHighlight() {
        if (highlightTask != null) ui.removeCallbacks(highlightTask);
        highlightTask = () -> {
            if (editor == null) return;
            if (editorScrolling) {
                ui.postDelayed(highlightTask, 320);
                return;
            }
            int selStart = editor.getSelectionStart();
            int selEnd = editor.getSelectionEnd();
            Highlight.applyAround(editor.getText(),
                    Ui.EditorTheme.of(prefs.editorDark()), editor.getSelectionStart());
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
            Layout layout = editor.getLayout();
            int scrollY = editor.getScrollY();
            int first = Math.max(0, layout.getLineForVertical(scrollY) - 2);
            int last = Math.min(layout.getLineCount() - 1,
                    layout.getLineForVertical(scrollY + editor.getHeight()) + 2);
            int selStart = editor.getSelectionStart();
            int selEnd = editor.getSelectionEnd();
            Highlight.applyWindow(editor.getText(),
                    Ui.EditorTheme.of(prefs.editorDark()),
                    layout.getLineStart(first), layout.getLineEnd(last));
            int len = editor.getText().length();
            if (selStart >= 0 && selEnd >= selStart && selEnd <= len) {
                editor.setSelection(selStart, selEnd);
            }
        };
        ui.postDelayed(visibleHighlightTask, 60);
    }

    private final java.util.Map<String, Runnable> draftTasks = new java.util.HashMap<>();

    private void scheduleDraft() {
        // Bind the snapshot to the tab being edited now; switching tabs
        // before the delay must not write this content into another draft.
        final File target = draftFile();
        final String snapshot = editor.getText().toString();
        // Debounce per file, so editing tab B never cancels tab A's draft.
        Runnable previous = draftTasks.remove(target.getAbsolutePath());
        if (previous != null) ui.removeCallbacks(previous);
        final boolean clean = snapshot.equals(savedContent);
        Runnable task = () -> {
            draftTasks.remove(target.getAbsolutePath());
            try {
                if (clean) target.delete();
                else Io.write(target, snapshot);
            } catch (Exception ignored) {}
            persistTabs();
        };
        draftTasks.put(target.getAbsolutePath(), task);
        ui.postDelayed(task, 800);
    }

    private File draftFile() {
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
        if ((!afterDot && prefix.length() < 2)
                || (prefix.length() > 0 && Character.isDigit(prefix.charAt(0)))) {
            completionScroll.setVisibility(View.GONE);
            updateFabMargin();
            return;
        }
        int winFrom = Math.max(0, cursor - 20000);
        int winTo = Math.min(full.length(), cursor + 20000);
        String window = full.subSequence(winFrom, winTo).toString();
        List<String> local = prefix.length() >= 2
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
            if (gen != completionGen || rendered[0]) return;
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
        final String code = editor.getText().toString();
        if (code.length() > 200000) return false;
        final int cursor = wordEnd;
        final String key = code.hashCode() + ":" + cursor + ":" + prefix;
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
            chip.setMinHeight(Ui.dp(this, 32));
            chip.setGravity(Gravity.CENTER);
            chip.setContentDescription(cand);
            chip.setBackground(null);
            Ui.addRipple(chip, 0);
            chip.setClickable(true);
            Ui.pressable(chip);
            chip.setOnClickListener(v -> {
                if (wordEnd > editor.getText().length()) return;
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

    /** 1-based line, 0-based col for an editor offset (jedi convention). */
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
        return new int[]{line, at - lineStart};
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

    private void activateTab(int index) {
        if (index < 0 || index >= tabs.size()) return;
        hideCompletion();
        captureActiveTab();
        activeTab = index;
        Tab t = tabs.get(index);
        filePath = t.filePath;
        fileUri = t.fileUri;
        treeUri = t.treeUri;
        projectName = t.projectName;
        displayName = t.displayName;
        savedContent = t.savedContent;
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
            boolean dirty = i == activeTab ? isDirty() : t.dirty();
            sig.append('|').append(tabLabel(t)).append(dirty ? "*" : "");
        }
        if (sig.toString().equals(lastTabSignature)) return;
        lastTabSignature = sig.toString();
        tabBar.removeAllViews();
        for (int i = 0; i < tabs.size(); i++) {
            final int index = i;
            Tab t = tabs.get(i);
            boolean active = i == activeTab;
            boolean dirty = active ? isDirty() : t.dirty();
            LinearLayout tab = Ui.col(this);
            tab.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 4), 0);
            tab.setMinimumHeight(Ui.dp(this, 36));
            tab.setBackground(Ui.ripple(this));
            tab.setClickable(true);
            LinearLayout row = Ui.row(this);
            TextView label = Ui.text(this, tabLabel(t) + (dirty ? " *" : ""),
                    13, active ? Ui.BLUE : Ui.MUTED, active);
            label.setSingleLine(true);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            label.setMaxWidth(Ui.dp(this, 150));
            label.setContentDescription(tabLabel(t));
            row.addView(label);
            ImageView close = new ImageView(this);
            close.setImageResource(R.drawable.ic_close);
            close.setColorFilter(active ? Ui.BLUE : Ui.FAINT);
            int cp = Ui.dp(this, 10);
            close.setPadding(cp, cp, cp, cp);
            close.setBackground(Ui.ripple(this));
            close.setClickable(true);
            Ui.pressable(close);
            close.setContentDescription("关闭标签 " + t.displayName);
            close.setOnClickListener(v -> closeTab(index));
            row.addView(close, Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
            tab.addView(row);
            View underline = new View(this);
            underline.setBackground(Ui.bg(
                    active ? Ui.BLUE : android.graphics.Color.TRANSPARENT, 999, this));
            LinearLayout.LayoutParams up = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 3));
            up.topMargin = Ui.dp(this, 0);
            tab.addView(underline, up);
            tab.setOnClickListener(v -> activateTab(index));
            tab.setOnLongClickListener(v -> { closeTab(index); return true; });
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
        LinearLayout.LayoutParams ap = Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36));
        ap.leftMargin = Ui.dp(this, 4);
        tabBar.addView(add, ap);
    }

    /** Refresh active tab content for dirty markers without moving state. */
    private void captureActiveTabQuiet() {
        if (activeTab < 0 || activeTab >= tabs.size() || editor == null) return;
        Tab t = tabs.get(activeTab);
        t.content = editor.getText().toString();
        t.savedContent = savedContent;
        t.displayName = displayName;
        t.filePath = filePath;
        t.fileUri = fileUri;
        t.treeUri = treeUri;
        t.projectName = projectName;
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
        String key = t.filePath != null ? t.filePath
                : (t.fileUri != null ? t.fileUri.toString() : "untitled");
        return new File(prefs.draftsDir(), Integer.toHexString(key.hashCode()) + ".draft");
    }

    private File tabsStateFile() {
        return new File(prefs.draftsDir(), "tabs.json");
    }

    private void persistTabs() {
        try {
            captureActiveTabQuiet();
            JSONArray arr = new JSONArray();
            for (Tab t : tabs) {
                JSONObject o = new JSONObject();
                if (t.filePath != null) o.put("path", t.filePath);
                if (t.fileUri != null) o.put("uri", t.fileUri.toString());
                if (t.treeUri != null) o.put("treeUri", t.treeUri);
                if (t.projectName != null) o.put("projectName", t.projectName);
                o.put("name", t.displayName);
                if (t.aiId != null) o.put("aiId", t.aiId);
                o.put("sel", t.selStart);
                o.put("selEnd", t.selEnd);
                if (t.filePath == null || t.dirty()) {
                    // Keep a content snapshot so unsaved edits survive
                    // a restart even if the draft write has not fired.
                    o.put("content", t.content);
                    o.put("saved", t.savedContent);
                }
                arr.put(o);
            }
            JSONObject root = new JSONObject();
            root.put("active", activeTab);
            root.put("tabs", arr);
            Io.write(tabsStateFile(), root.toString());
        } catch (Exception ignored) {}
    }

    private boolean restoreTabs() {
        try {
            File state = tabsStateFile();
            if (!state.isFile()) return false;
            JSONObject root = new JSONObject(Io.read(state));
            JSONArray arr = root.optJSONArray("tabs");
            if (arr == null || arr.length() == 0) return false;
            List<Tab> restored = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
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
                    t.savedContent = Io.read(f);
                    String snapshot = o.optString("content", null);
                    String draftContent = null;
                    File draft = draftFileFor(t);
                    if (draft.isFile()) draftContent = Io.read(draft);
                    t.content = convergeContent(t.savedContent,
                            snapshot, draftContent);
                } else if (!uri.isEmpty()) {
                    t.fileUri = Uri.parse(uri);
                    String tree = o.optString("treeUri", "");
                    if (!tree.isEmpty()) t.treeUri = tree;
                    String proj = o.optString("projectName", "");
                    if (!proj.isEmpty()) t.projectName = proj;
                    t.savedContent = o.optString("saved", "");
                    t.content = o.optString("content", "");
                    try (InputStream in = getContentResolver().openInputStream(t.fileUri)) {
                        if (in != null) {
                            String fresh = new String(Io.readAll(in), StandardCharsets.UTF_8);
                            if (t.content.equals(t.savedContent)
                                    || (t.content.isEmpty()
                                            && !fresh.isEmpty())) {
                                t.content = fresh;
                                t.savedContent = fresh;
                            }
                        }
                    } catch (Exception ignored) {}
                } else {
                    t.content = o.optString("content", "");
                    t.savedContent = o.optString("saved", t.content);
                }
                restored.add(t);
            }
            if (restored.isEmpty()) return false;
            // Dedupe restored tabs: same canonical path / same uri merges
            // into one tab (dirty snapshot wins), active index remapped.
            List<Tab> deduped = new ArrayList<>();
            int[] remap = new int[restored.size()];
            for (int i = 0; i < restored.size(); i++) {
                Tab t = restored.get(i);
                int found = -1;
                for (int j = 0; j < deduped.size(); j++) {
                    Tab d = deduped.get(j);
                    boolean samePath = t.filePath != null && d.filePath != null
                            && canonicalPath(t.filePath).equals(canonicalPath(d.filePath));
                    boolean sameUri = t.fileUri != null && t.fileUri.equals(d.fileUri);
                    if (samePath || sameUri) { found = j; break; }
                }
                if (found >= 0) {
                    if (t.dirty() && !deduped.get(found).dirty()) deduped.set(found, t);
                    remap[i] = found;
                } else {
                    remap[i] = deduped.size();
                    deduped.add(t);
                }
            }
            tabs.clear();
            tabs.addAll(deduped);
            int active = root.optInt("active", 0);
            if (active < 0 || active >= remap.length) active = 0;
            activeTab = -1;
            activateTab(remap[active]);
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
        scheduleHighlight();
        scheduleAnalysis();
    }

    private void openFile(File f, boolean checkDraft) {
        int existing = findTabByPath(f.getAbsolutePath());
        if (existing >= 0) {
            activateTab(existing);
            return;
        }
        if (f.length() > 512 * 1024) {
            Ui.notice(this, "正在打开大文件…");
            new Thread(() -> {
                try {
                    String content = Io.read(f);
                    ui.post(() -> {
                        Tab t = new Tab();
                        t.filePath = canonicalPath(f.getAbsolutePath());
                        t.displayName = f.getName();
                        t.savedContent = content;
                        t.content = content;
                        addTab(t);
                    });
                } catch (Exception e) {
                    ui.post(() -> Ui.notice(this,
                            "打开失败：" + e.getMessage()));
                }
            }, "yupy-open-large").start();
            return;
        }
        try {
            String content = Io.read(f);
            Tab t = new Tab();
            t.filePath = canonicalPath(f.getAbsolutePath());
            t.displayName = f.getName();
            t.savedContent = content;
            t.content = content;
            if (checkDraft) {
                File draft = draftFileFor(t);
                if (draft.isFile()) {
                    String draftContent = Io.read(draft);
                    t.content = convergeContent(content, null, draftContent);
                    if (!t.content.equals(content)) {
                        Ui.notice(this, "已恢复未保存草稿");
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
                Io.write(new File(filePath), content);
            } else if (fileUri != null) {
                try (OutputStream out = getContentResolver().openOutputStream(fileUri, "wt")) {
                    if (out == null) throw new IllegalStateException("无法写入该文件");
                    out.write(content.getBytes(StandardCharsets.UTF_8));
                }
            } else {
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
            if (toast) Ui.notice(this, "已保存");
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
        saveAsSaf();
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
    private void showFileMenu(View anchor) {
        Ui.showMenu(this, anchor, displayName, Arrays.asList(
                new Ui.MenuItem(R.drawable.ic_plus, "新建",
                        () -> newUntitled("", "新建.py")),
                new Ui.MenuItem(R.drawable.ic_layers, "项目文件树",
                        "展开目录 · 点开文件 · 长按重命名",
                        this::showFileTree),
                new Ui.MenuItem(R.drawable.ic_folder, "打开",
                        "选 .py 文件，所在文件夹就是项目", this::openDirectory),
                new Ui.MenuItem(R.drawable.ic_save, "保存", () -> {
                    if (!saveCurrent(true)) saveWithNameDialog();
                }),
                new Ui.MenuItem(R.drawable.ic_download, "另存为",
                        "系统选择器选文件夹和文件名", this::saveAsSaf),
                new Ui.MenuItem(R.drawable.ic_recent, "最近文件",
                        () -> showRecent(anchor))
        ), false);
    }

    /** Overflow (three dots): edit actions only, nothing that
     *  already has a home elsewhere (file menu / run button / tab X). */
    private void showOverflow(View anchor) {
        Ui.showMenu(this, anchor, displayName, Arrays.asList(
                new Ui.MenuItem(R.drawable.ic_find, "查找替换", () -> {
                    findBar.setVisibility(View.VISIBLE);
                    updateFindCount();
                    findInput.requestFocus();
                }),
                new Ui.MenuItem(R.drawable.ic_copy, "获取名称", () -> {
                    String name = wordAtCursor();
                    if (name == null) Ui.notice(this, "先把光标放到一个名字上");
                    else copyName(name);
                }),
                new Ui.MenuItem(R.drawable.ic_edit, "跳转到赋值", this::gotoAssignment),
                new Ui.MenuItem(R.drawable.ic_code, "跳转到定义", "jedi 跨文件",
                        this::gotoDefinition),
                new Ui.MenuItem(R.drawable.ic_play, "调试运行",
                        breakpoints.isEmpty() ? "点行号设断点，长按运行按钮也可"
                                : "断点 " + breakpointsText(),
                        () -> runCurrent(true)),
                new Ui.MenuItem(R.drawable.ic_code, "格式化代码", "black",
                        this::formatCurrent),
                new Ui.MenuItem(R.drawable.ic_gear, "运行配置",
                        "参数 / 输入 / 环境变量 / 工作目录",
                        this::showRunConfig),
                new Ui.MenuItem(R.drawable.ic_comment, "注释 / 取消注释", this::toggleComment),
                new Ui.MenuItem(R.drawable.ic_layers, "跳转到行", () ->
                        Ui.showInputDialog(this, "跳转到行", "输入行号", "", "跳转", value -> {
                            try {
                                gotoLine(Integer.parseInt(value.trim()));
                            } catch (Exception e) {
                                Ui.notice(this, "行号不对");
                            }
                        })),
                new Ui.MenuItem(R.drawable.ic_sparkle, "AI 辅助", "解释 / 修改 / 生成",
                        () -> showAiMenu(anchor))
        ), false);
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
            byte[] bytes = Io.readAll(in);
            if (bytes.length > 2 * 1024 * 1024) {
                Ui.notice(this, "文件太大，无法在编辑器打开：" + name);
                return -1;
            }
            String content = new String(bytes, StandardCharsets.UTF_8);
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
                String content = Io.read(f);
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
            } catch (Exception ignored) {}
        }
        if (entryIndex >= 0) {
            activeTab = -1;
            activateTab(entryIndex);
            Ui.notice(this, "已打开项目「" + dir.getName() + "」");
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
                if (d.size > 2L * 1024 * 1024) continue;
                try (InputStream in = getContentResolver().openInputStream(d.uri);
                     OutputStream out = new FileOutputStream(new File(destDir, safe))) {
                    if (in == null) continue;
                    byte[] buf = new byte[8192];
                    int n;
                    long written = 0;
                    while ((n = in.read(buf)) != -1) {
                        written += n;
                        if (written > 2L * 1024 * 1024 || written > budget[0]) break;
                        out.write(buf, 0, n);
                    }
                    budget[0] -= written;
                    count[0]++;
                } catch (Exception ignored) {}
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

    private void askAi(String prompt) {
        writeAiContext();
        Intent intent = new Intent(this, AiActivity.class);
        intent.putExtra("prompt", prompt);
        putAiFileExtras(intent);
        startActivity(intent);
    }

    /** Drawer AI entry always lands in the one main conversation,
     *  regardless of which file is open. */
    private void openMainAiChat() {
        writeAiContext();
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
        try {
            captureActiveTab();
            String code = editor.getText().toString();
            int cursor = Math.max(0, Math.min(editor.getSelectionStart(), code.length()));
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
                    AiContextSnapshotWriter.head(selectedText(), 20000));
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
                if (name.startsWith(".") || name.equals("__pycache__")) continue;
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
                if (d.name.startsWith(".") || d.name.equals("__pycache__")) continue;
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
                if (!f.isFile() || f.length() > 2L * 1024 * 1024) return;
                disk = Io.read(f);
            } else if (fileUri != null) {
                try (InputStream in = getContentResolver().openInputStream(fileUri)) {
                    if (in == null) return;
                    byte[] bytes = Io.readAll(in);
                    if (bytes.length > 2 * 1024 * 1024) return;
                    disk = new String(bytes, StandardCharsets.UTF_8);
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
        try {
            raw = Io.read(pending);
        } catch (Exception e) {
            return;
        }
        pending.delete();
        try {
            JSONObject o = new JSONObject(raw);
            String name = o.optString("name", "");
            String newContent = o.optString("newContent", "");
            boolean mine = name.isEmpty() || name.equals(displayName)
                    || (filePath == null && fileUri == null);
            if (!mine) {
                // Another open tab: update its stored content.
                for (Tab t : tabs) {
                    if (name.equals(t.displayName)) {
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
        try {
            text = Io.read(pending);
        } catch (Exception e) {
            return;
        }
        // Delete before inserting so a recreation cannot insert twice.
        pending.delete();
        if (text.isEmpty()) return;
        int start = Math.max(0, editor.getSelectionStart());
        int end = Math.max(start, editor.getSelectionEnd());
        String insert = wrapInsert(text, start, end);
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

    /** AI line reference: jump to the line and flash it. */
    private void consumePendingGoto() {
        if (editor == null) return;
        File pending = new File(getFilesDir(), "pending_goto.txt");
        if (!pending.isFile()) return;
        String text;
        try { text = Io.read(pending).trim(); } catch (Exception e) { return; }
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
        items.add(new Ui.MenuItem(R.drawable.ic_plus, "生成代码",
                "描述需求，生成后复制回来", () -> Ui.showInputDialog(this, "生成代码",
                        "如：写一个爬取网页标题的脚本", "", "生成",
                        value -> askAi("用 Python 3.12 写代码：" + value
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

    /** 查找计数：当前第几个/匹配总数，无匹配 0/0。 */
    private void updateFindCount() {
        if (findCount == null || findInput == null || editor == null) return;
        String needle = findInput.getText().toString();
        if (needle.isEmpty()) {
            findCount.setText("0/0");
            findCount.setTextColor(Ui.MUTED);
            return;
        }
        String text = editor.getText().toString();
        int total = 0;
        int current = 0;
        int selStart = editor.getSelectionStart();
        int selEnd = editor.getSelectionEnd();
        int idx = 0;
        while ((idx = text.indexOf(needle, idx)) >= 0) {
            total++;
            if (idx == selStart && selEnd == idx + needle.length()) current = total;
            idx += needle.length();
        }
        findCount.setText(current + "/" + total);
        findCount.setTextColor(total == 0 ? Ui.RED : Ui.MUTED);
    }

    private void findNext(boolean forward) {
        String needle = findInput.getText().toString();
        if (needle.isEmpty()) {
            updateFindCount();
            return;
        }
        String text = editor.getText().toString();
        int cursor = editor.getSelectionEnd();
        int idx;
        if (forward) {
            idx = text.indexOf(needle, cursor);
            if (idx < 0) idx = text.indexOf(needle);
        } else {
            int from = Math.max(0, editor.getSelectionStart() - 1);
            idx = text.lastIndexOf(needle, from);
            if (idx < 0) idx = text.lastIndexOf(needle);
        }
        if (idx < 0) {
            updateFindCount();
            Ui.notice(this, "没有找到");
            return;
        }
        editor.requestFocus();
        editor.setSelection(idx, idx + needle.length());
        updateFindCount();
        scrollToOffset(idx);
    }

    private void replaceOne() {
        String needle = findInput.getText().toString();
        if (needle.isEmpty()) return;
        int start = editor.getSelectionStart();
        int end = editor.getSelectionEnd();
        String selected = editor.getText().subSequence(Math.max(0, start), Math.max(start, end)).toString();
        if (selected.equals(needle)
                && !replaceInput.getText().toString().equals(needle)) {
            pushUndoSnapshot();
            applyingEdit = true;
            try {
                editor.getText().replace(start, end, replaceInput.getText().toString());
                editor.setSelection(start + replaceInput.getText().length());
            } finally {
                applyingEdit = false;
            }
            afterEdit();
        }
        findNext(true);
    }

    private void replaceAll() {
        String needle = findInput.getText().toString();
        if (needle.isEmpty()) return;
        String text = editor.getText().toString();
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        if (count == 0) {
            Ui.notice(this, "没有找到");
            return;
        }
        if (replaceInput.getText().toString().equals(needle)) return;
        pushUndoSnapshot();
        applyingEdit = true;
        loadingFile = true;
        try {
            editor.setText(text.replace(needle, replaceInput.getText().toString()));
        } finally {
            applyingEdit = false;
            loadingFile = false;
        }
        afterEdit();
        updateFindCount();
        Ui.notice(this, "已替换 " + count + " 处");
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
     * Shared open protocol from ProjectsActivity / DirectoryActivity:
     * open|run + path (internal), open|run + uri/treeUri (external file),
     * openTree + treeUri (folder project), openUri + uri (single file).
     */
    private void handleOpenResult(Intent data) {
        String action = data.getStringExtra("action");
        if (action == null) return;
        if (action.equals("openTree")) {
            String tree = data.getStringExtra("treeUri");
            if (tree != null) openExternalProject(tree, data.getStringExtra("name"));
            return;
        }
        if (action.equals("openProjectFile")) {
            String tree = data.getStringExtra("treeUri");
            String uri = data.getStringExtra("uri");
            if (tree != null && uri != null) {
                // Clicked one file in the manager: only that file.
                prefs.addExternalProject(
                        data.getStringExtra("projectName"), tree);
                openUriTab(Uri.parse(uri), data.getStringExtra("name"),
                        tree, data.getStringExtra("projectName"), true);
            }
            return;
        }
        if (action.equals("openProjectPath")) {
            String path = data.getStringExtra("path");
            String dir = data.getStringExtra("projectDir");
            if (path != null) {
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

    private Dialog treeDialog;
    private LinearLayout treeContainer;
    private final Set<String> treeExpanded = new HashSet<>();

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
        IdeTools.gotoDefinition(this, editor.getText().toString(),
                lc[0], lc[1], filePath != null ? filePath : "", json -> {
                    if (isFinishing() || isDestroyed()) return;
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
            gotoLineCol(Math.max(1, line), col + 1, col + 1 + nameLen);
            Ui.notice(this, name + " 定义在第 " + line + " 行");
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
        editor.postDelayed(() -> gotoLineCol(Math.max(1, line),
                col + 1, col + 1 + nameLen), 150);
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
                openDefinitionTarget(path, line, col,
                        new File(path).getName());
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
        TextView t = Ui.text(this, label, 13, Ui.MUTED, true);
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

    // ----- project file tree -----

    private File treeRootDir() {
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

    private void showFileTree() {
        treeContainer = Ui.col(this);
        renderTree();
        boolean external = treeUri != null && filePath == null;
        String title = external
                ? (projectName != null ? projectName : "外部项目")
                : treeRootDir().getName();
        treeDialog = Ui.showDialog(this, title, null, treeContainer,
                new String[]{"关闭", "新建文件"}, null,
                new Ui.DialogButton[]{null, () -> {
                    if (external) {
                        promptCreateExternal(
                                android.provider.DocumentsContract
                                        .getTreeDocumentId(Uri.parse(treeUri)),
                                false);
                    } else {
                        promptCreateInternal(treeRootDir(), false);
                    }
                }});
    }

    private void renderTree() {
        if (treeContainer == null) return;
        treeContainer.removeAllViews();
        boolean external = treeUri != null && filePath == null;
        TextView hint = Ui.text(this, external
                ? "外部文件夹 · 点开文件，长按重命名/新建"
                : treeRootDir().getAbsolutePath()
                        + "\n点开文件，长按重命名/新建",
                12, Ui.MUTED, false);
        hint.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), Ui.dp(this, 8));
        treeContainer.addView(hint);
        int[] count = {0};
        if (external) {
            walkExternalTree(android.provider.DocumentsContract
                    .getTreeDocumentId(Uri.parse(treeUri)), 0, count);
        } else {
            walkInternalTree(treeRootDir(), 0, count);
        }
        if (count[0] == 0) {
            treeContainer.addView(Ui.text(this, "（空项目）", 14,
                    Ui.MUTED, false));
        }
    }

    private View treeRow(String name, boolean dir, int depth,
                         boolean current, Runnable onClick,
                         Runnable onLongClick) {
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 8 + depth * 16), Ui.dp(this, 8),
                Ui.dp(this, 8), Ui.dp(this, 8));
        row.setMinimumHeight(Ui.dp(this, 44));
        row.setBackground(Ui.ripple(this, 10));
        row.setClickable(true);
        ImageView icon = new ImageView(this);
        icon.setImageResource(dir ? R.drawable.ic_folder
                : R.drawable.ic_file);
        icon.setColorFilter(dir ? Ui.BLUE_DARK : Ui.MUTED);
        int pad = Ui.dp(this, 3);
        icon.setPadding(pad, pad, pad, pad);
        row.addView(icon, Ui.lp(Ui.dp(this, 26), Ui.dp(this, 26)));
        row.addView(Ui.spacer(this, 6, 1));
        TextView label = Ui.text(this, name, 14,
                current ? Ui.BLUE : Ui.TEXT, dir || current);
        label.setSingleLine(true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        label.setContentDescription(name);
        row.addView(label, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (dir) {
            row.addView(Ui.text(this, "›", 16, Ui.FAINT, false));
        }
        Ui.pressable(row);
        row.setOnClickListener(v -> onClick.run());
        row.setOnLongClickListener(v -> {
            onLongClick.run();
            return true;
        });
        return row;
    }

    private void walkInternalTree(File dir, int depth, int[] count) {
        if (depth > 6 || count[0] >= 400) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        Arrays.sort(kids, (a, b) -> {
            if (a.isDirectory() != b.isDirectory()) {
                return a.isDirectory() ? -1 : 1;
            }
            return a.getName().compareToIgnoreCase(b.getName());
        });
        for (File kid : kids) {
            if (count[0] >= 400) return;
            String name = kid.getName();
            if (name.equals(".git") || name.equals("__pycache__")
                    || name.equals(".external")) {
                continue;
            }
            count[0]++;
            boolean isDir = kid.isDirectory();
            String key = kid.getAbsolutePath();
            boolean current = filePath != null
                    && canonicalPath(key).equals(canonicalPath(filePath));
            treeContainer.addView(treeRow(
                    (isDir && treeExpanded.contains(key) ? "▾ " : isDir
                            ? "▸ " : "") + name,
                    isDir, depth, current,
                    () -> {
                        if (isDir) {
                            if (!treeExpanded.remove(key)) {
                                treeExpanded.add(key);
                            }
                            renderTree();
                        } else {
                            openTreeFile(kid);
                        }
                    },
                    () -> treeLongPressInternal(kid)));
            if (isDir && treeExpanded.contains(key)) {
                walkInternalTree(kid, depth + 1, count);
            }
        }
    }

    private void walkExternalTree(String parentDocId, int depth,
                                  int[] count) {
        if (depth > 6 || count[0] >= 400) return;
        List<DirectoryActivity.Doc> docs = DirectoryActivity
                .listChildrenOf(this, Uri.parse(treeUri), parentDocId);
        docs.sort((a, b) -> {
            if (a.isDir != b.isDir) return a.isDir ? -1 : 1;
            return a.name.compareToIgnoreCase(b.name);
        });
        for (DirectoryActivity.Doc d : docs) {
            if (count[0] >= 400) return;
            if (d.name.equals(".git") || d.name.equals("__pycache__")) {
                continue;
            }
            count[0]++;
            boolean current = fileUri != null && fileUri.equals(d.uri);
            treeContainer.addView(treeRow(
                    (d.isDir && treeExpanded.contains(d.documentId)
                            ? "▾ " : d.isDir ? "▸ " : "") + d.name,
                    d.isDir, depth, current,
                    () -> {
                        if (d.isDir) {
                            if (!treeExpanded.remove(d.documentId)) {
                                treeExpanded.add(d.documentId);
                            }
                            renderTree();
                        } else {
                            if (treeDialog != null) treeDialog.dismiss();
                            openUriTab(d.uri, d.name, treeUri,
                                    projectName, true);
                        }
                    },
                    () -> treeLongPressExternal(d)));
            if (d.isDir && treeExpanded.contains(d.documentId)) {
                walkExternalTree(d.documentId, depth + 1, count);
            }
        }
    }

    private void openTreeFile(File f) {
        String name = f.getName().toLowerCase(java.util.Locale.US);
        boolean text = name.endsWith(".py") || name.endsWith(".txt")
                || name.endsWith(".md") || name.endsWith(".json")
                || name.endsWith(".toml") || name.endsWith(".cfg")
                || name.endsWith(".ini") || name.endsWith(".csv")
                || name.endsWith(".html") || name.endsWith(".css")
                || name.endsWith(".js") || !name.contains(".");
        if (!text) {
            Ui.notice(this, "这个文件不是文本，编辑器打不开");
            return;
        }
        if (f.length() > 2L * 1024 * 1024) {
            Ui.notice(this, "文件太大，无法在编辑器打开");
            return;
        }
        if (treeDialog != null) treeDialog.dismiss();
        openFile(f, true);
    }

    private void treeLongPressInternal(File f) {
        List<Ui.MenuItem> items = new ArrayList<>();
        if (f.isDirectory()) {
            items.add(new Ui.MenuItem(R.drawable.ic_plus, "在此新建文件",
                    () -> promptCreateInternal(f, false)));
            items.add(new Ui.MenuItem(R.drawable.ic_folder, "在此新建文件夹",
                    () -> promptCreateInternal(f, true)));
        } else {
            items.add(new Ui.MenuItem(R.drawable.ic_file, "打开",
                    () -> openTreeFile(f)));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_edit, "重命名",
                () -> promptRenameInternal(f)));
        Ui.showMenu(this, null, f.getName(), items, false);
    }

    private void treeLongPressExternal(DirectoryActivity.Doc d) {
        List<Ui.MenuItem> items = new ArrayList<>();
        if (d.isDir) {
            items.add(new Ui.MenuItem(R.drawable.ic_plus, "在此新建文件",
                    () -> promptCreateExternal(d.documentId, false)));
            items.add(new Ui.MenuItem(R.drawable.ic_folder, "在此新建文件夹",
                    () -> promptCreateExternal(d.documentId, true)));
        } else {
            items.add(new Ui.MenuItem(R.drawable.ic_file, "打开", () -> {
                if (treeDialog != null) treeDialog.dismiss();
                openUriTab(d.uri, d.name, treeUri, projectName, true);
            }));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_edit, "重命名",
                () -> promptRenameExternal(d)));
        Ui.showMenu(this, null, d.name, items, false);
    }

    private void promptCreateInternal(File dir, boolean folder) {
        Ui.showInputDialog(this, folder ? "新建文件夹" : "新建文件",
                folder ? "文件夹名" : "文件名，如 helper.py（可带子目录/）",
                folder ? "" : "helper.py", "创建", value -> {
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
                            treeExpanded.add(dir.getAbsolutePath());
                            renderTree();
                            Ui.notice(this, "已创建文件夹 " + target.getName());
                        } else {
                            Io.write(target, target.getName()
                                    .endsWith(".py") ? "# " + target.getName()
                                            + "\n" : "");
                            if (treeDialog != null) treeDialog.dismiss();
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
                    String name = Io.sanitizeName(
                            value == null ? "" : value.trim(), f.getName());
                    if (name.equals(f.getName())) return;
                    File parent = f.getParentFile();
                    File target = new File(parent, name);
                    if (target.exists()) {
                        Ui.notice(this, "已存在：" + name);
                        return;
                    }
                    captureActiveTab();
                    String oldPath = canonicalPath(f.getAbsolutePath());
                    if (!f.renameTo(target)) {
                        Ui.notice(this, "重命名失败");
                        return;
                    }
                    String newPath = canonicalPath(target.getAbsolutePath());
                    for (Tab t : tabs) {
                        if (t.filePath != null && canonicalPath(t.filePath)
                                .equals(oldPath)) {
                            t.filePath = newPath;
                            t.displayName = name;
                        }
                    }
                    if (filePath != null
                            && canonicalPath(filePath).equals(oldPath)) {
                        filePath = newPath;
                        displayName = name;
                        persistBreakpoints();
                    }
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
                    prefs.removeRecent(oldPath);
                    if (!target.isDirectory()) prefs.pushRecent(newPath);
                    lastTabSignature = "";
                    renderTabs();
                    updateTitle();
                    persistTabs();
                    renderTree();
                    Ui.notice(this, "已重命名为 " + name);
                });
    }

    private void promptCreateExternal(String parentDocId, boolean folder) {
        Ui.showInputDialog(this, folder ? "新建文件夹" : "新建文件",
                folder ? "文件夹名" : "文件名，如 helper.py",
                folder ? "" : "helper.py", "创建", value -> {
                    String name = Io.sanitizeName(
                            value == null ? "" : value.trim(), "helper.py");
                    try {
                        Uri parentUri = android.provider.DocumentsContract
                                .buildDocumentUriUsingTree(
                                        Uri.parse(treeUri), parentDocId);
                        String mime = folder
                                ? android.provider.DocumentsContract.Document
                                        .MIME_TYPE_DIR
                                : name.endsWith(".py") ? "text/x-python"
                                : "text/plain";
                        Uri created = android.provider.DocumentsContract
                                .createDocument(getContentResolver(),
                                        parentUri, mime, name);
                        if (created == null) {
                            throw new IllegalStateException("创建失败");
                        }
                        if (folder) {
                            treeExpanded.add(parentDocId);
                            renderTree();
                            Ui.notice(this, "已创建文件夹 " + name);
                        } else {
                            if (treeDialog != null) treeDialog.dismiss();
                            openUriTab(created, name, treeUri,
                                    projectName, true);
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
                        renderTree();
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
                if (t.dirty() && (t.filePath != null || t.fileUri != null)) {
                    Io.write(draftFileFor(t), t.content);
                }
            }
            persistTabs();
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
        for (Tab t : dirty) {
            msg.append("\n· ").append(t.displayName).append("（未保存修改）");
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
                                    String content = Io.read(f);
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
        if (drawerOpen) {
            setDrawer(false);
            return;
        }
        if (findBar.getVisibility() == View.VISIBLE) {
            findBar.setVisibility(View.GONE);
            return;
        }
        // No exit confirmation: drafts and open tabs are persisted and
        // restored automatically on the next launch.
        captureActiveTab();
        persistTabs();
        super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        ideResumed = false;
        writeAiContext();
        // Flush drafts + open tabs immediately so a kill does not lose work.
        flushDraftsNow();
    }

    @Override
    protected void onDestroy() {
        getSharedPreferences("yupy_ide", MODE_PRIVATE).edit()
                .putBoolean("clean_exit", true).commit();
        super.onDestroy();
    }
}
