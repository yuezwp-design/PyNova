package com.yuez.yupy;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 代码大纲 · 思维导图 (comprehensive): file root, then categories
 * 导入 / 变量 / 类 / 函数 / 入口 / 待办. Nested defs and methods hang
 * under their class/function, class attributes under their class,
 * decorators and return annotations ride as a second line, multi-line
 * signatures and parenthesised imports are joined before parsing.
 * Column x positions come from the widest node in each depth column,
 * so long labels never overlap the next column or their line number.
 * Drag to pan, pinch / double-tap to zoom, tap a node to jump,
 * +/- knob folds a branch, chips filter categories.
 */
public class OutlineActivity extends Activity {

    static final class Node {
        String label;
        String sub = "";   // decorator / bases / return annotation
        String kind;       // root/category/import/var/class/def/entry/todo
        // Kind flags resolved once at construction (288
        // hot-path): drawOne/drawCurves re-ran "root".equals /
        // "category".equals and a string switch in accent()
        // for every visible node on every pan/zoom frame.
        // kind never changes after construction (filterClone
        // builds fresh nodes), so these cannot go stale.
        final boolean rootNode;
        final boolean category;
        final boolean classNode;
        // Accent slot: 0 blue-dark, 1 green, 2 yellow,
        // 3 red, 4 blue, 5 muted, 6 text (see accent()).
        final int accentSlot;
        // Measured "第 N 行" width, filled by measure() where
        // subPaint already sits at the draw size; drawOne
        // used to measureText it per node per frame.
        float lineTextW;
        int line;
        int indent;
        boolean collapsed;
        final List<Node> children = new ArrayList<>();
        // Lowercased label/sub cached for search filtering:
        // filterClone runs per debounced keystroke over the
        // whole tree and used to toLowerCase both fields of
        // every node each time. Keyed by the source strings
        // because sub is assigned after construction.
        private String lowerLabelFor;
        private String lowerLabel;
        private String lowerSubFor;
        private String lowerSub;

        boolean matchesQuery(String q) {
            // Identity first (302): label/sub are the same
            // String objects across searches, so the value
            // compare re-scanned both fields per node per
            // debounced keystroke for a cache hit.
            if (label != lowerLabelFor
                    && !label.equals(lowerLabelFor)) {
                lowerLabelFor = label;
                lowerLabel = label.toLowerCase(java.util.Locale.ROOT);
            }
            if (lowerLabel.contains(q)) return true;
            String s = sub == null ? "" : sub;
            if (s != lowerSubFor && !s.equals(lowerSubFor)) {
                lowerSubFor = s;
                lowerSub = s.toLowerCase(java.util.Locale.ROOT);
            }
            return lowerSub.contains(q);
        }
        final List<String> labelLines = new ArrayList<>();
        final List<String> subLines = new ArrayList<>();
        float x, y, w, h;
        // "第 N 行" cached (287): drawOne rebuilt and measured
        // this string for every visible node on every pan/zoom
        // frame. Keyed by line value like the lowercase cache.
        private int lineTextFor = -1;
        private String lineTextCache = "";

        String lineText() {
            if (line != lineTextFor) {
                lineTextFor = line;
                lineTextCache = line > 0 ? "第 " + line + " 行" : "";
            }
            return lineTextCache;
        }
        Node(String label, String kind, int line, int indent) {
            this.label = label; this.kind = kind;
            this.line = line; this.indent = indent;
            rootNode = "root".equals(kind);
            category = "category".equals(kind);
            classNode = "class".equals(kind);
            switch (kind) {
                case "class": accentSlot = 0; break;
                case "import": accentSlot = 1; break;
                case "var": accentSlot = 2; break;
                case "entry": case "todo": accentSlot = 3; break;
                case "call": accentSlot = 4; break;
                case "category": accentSlot = 5; break;
                default: accentSlot = 6; break;
            }
        }
    }

    private MindMapView map;
    private Node root;
    private final List<Node> categories = new ArrayList<>();
    private int counts;
    private int totalLines;
    private String filter = "全部";
    private String searchQuery = "";
    private final Runnable searchApply = this::applyFilter;
    private final android.os.Handler searchHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private String[] codeLines = new String[0];
    private LinearLayout previewBar;
    private View previewDivider14;
    private TextView previewText;
    private Node previewNode;

    @Override
    protected void onDestroy() {
        searchHandler.removeCallbacks(searchApply);
        super.onDestroy();
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Ui.applyTheme(this);
        String name = getIntent().getStringExtra("name");
        if (name == null || name.isEmpty()) name = "代码大纲";
        final String title = name;
        String path = getIntent().getStringExtra("codePath");
        // Read + parse off the UI thread; large files froze the
        // page on open. Placeholder first, real page on ready.
        LinearLayout loading = Ui.col(this);
        loading.setBackgroundColor(Ui.BG);
        // Align the loading top bar with the 1040dp chrome
        // cap of the real page instead of spanning a tablet
        // edge to edge, then jumping inward (vc292 audit).
        Ui.applySidePad(loading,
                () -> Ui.capForWidth(this, 1040, 1280));
        loading.addView(Ui.topBar(this, "代码大纲", name, true));
        TextView wait = Ui.text(this, "正在分析…", 14, Ui.MUTED, false);
        wait.setGravity(Gravity.CENTER);
        loading.addView(wait, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        Ui.safeBottom(loading);
        setContentView(loading);
        new Thread(() -> {
            String code = "";
            try {
                File f = path == null ? null : new File(path);
                if (f != null && f.length() <= 4L * 1024 * 1024) {
                    code = Io.read(f);
                }
            } catch (Exception ignored) {}
            root = buildTree(title, code == null ? "" : code);
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) buildPage(title);
            });
        }, "outline").start();
    }

    private void buildPage(String name) {

        LinearLayout page = Ui.col(this);
        page.setBackgroundColor(Ui.BG);
        LinearLayout bar = Ui.topBar(this, "代码大纲", name + " · 思维导图", true);
        TextView fit = Ui.textBtn(this, "适配", "缩放适配屏幕");
        fit.setOnClickListener(v -> map.fitAll());
        bar.addView(fit);
        TextView toggle = Ui.textBtn(this, "折叠", "折叠或展开全部支路");
        toggle.setOnClickListener(v -> {
            boolean anyOpen = false;
            for (Node c : categories)
                for (Node n : c.children)
                    if (!n.children.isEmpty() && !n.collapsed) anyOpen = true;
            for (Node c : categories) setCollapsed(c, anyOpen);
            toggle.setText(I18n.t(this, anyOpen ? "展开" : "折叠"));
            map.relayout(true);
            map.fit(true);
        });
        // Landscape20: with no expandable branch the
        // toggle was a live-looking dead button.
        boolean expandableL20 = false;
        for (Node cL20 : categories)
            for (Node nL20 : cL20.children)
                if (!nL20.children.isEmpty())
                    expandableL20 = true;
        if (!expandableL20) {
            toggle.setEnabled(false);
            toggle.setAlpha(0.35f);
        }
        bar.addView(toggle);
        page.addView(bar);
        page.addView(Ui.divider(this));

        // Stats line: per-category counts so coverage is visible at
        // a glance; wraps by ellipsising, never truncates mid-item
        // because it is the only text on its row.
        LinearLayout legendBox = Ui.col(this);
        legendBox.setPadding(Ui.dp(this, 20), Ui.dp(this, 8),
                Ui.dp(this, 20), Ui.dp(this, 4));
        StringBuilder stats = new StringBuilder();
        stats.append(counts).append(" 项 · ").append(totalLines).append(" 行");
        for (Node c : categories)
            stats.append(" · ").append(c.label).append(' ')
                    .append(c.children.size());
        TextView statsView = Ui.text(this, stats.toString(), 12, Ui.MUTED, false);
        statsView.setMaxLines(2);
        // Landscape16: the comment above claimed ellipsising
        // but no ellipsize was set, so a long stats line in a
        // narrow split pane was hard-clipped with no way to
        // read the rest. Ellipsize + long-press full text.
        statsView.setEllipsize(
                android.text.TextUtils.TruncateAt.END);
        statsView.setContentDescription(stats.toString());
        // Landscape18: the long-press full-text target was
        // one ~18dp text line; give it the 44dp floor.
        statsView.setMinHeight(Ui.dp(this, 44));
        statsView.setGravity(Gravity.CENTER_VERTICAL);
        Ui.bindLongPressFullText(this, statsView, "完整统计");
        // Landscape22: tap was a dead zone on this 44dp
        // line; a really-truncated stats line now also
        // opens in full on tap, not only on long-press.
        statsView.setOnClickListener(v -> {
            if (Ui.isTruncated(statsView)) {
                Ui.showInfoDialog(this, "完整统计",
                        statsView.getText().toString());
            }
        });
        legendBox.addView(statsView);
        page.addView(legendBox);

        // Category filter chips (square slight-round, soft selected).
        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        // Landscape16: fading edge hints the chip row scrolls
        // in a narrow pane (scrollbar stays hidden via hFade).
        Ui.hFade(chipScroll);
        LinearLayout chipRow = Ui.row(this);
        chipRow.setPadding(Ui.dp(this, 14), Ui.dp(this, 2),
                Ui.dp(this, 14), Ui.dp(this, 6));
        List<TextView> chips = new ArrayList<>();
        List<String> names = new ArrayList<>();
        names.add("全部");
        for (Node c : categories) names.add(c.label);
        for (String n : names) {
            TextView chip = Ui.chip(this, n, n.equals(filter));
            chip.setMinimumWidth(Ui.dp(this, 48));
            chip.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6));
            chip.setOnClickListener(v -> {
                filter = n;
                for (int i = 0; i < chips.size(); i++)
                    Ui.styleChip(this, chips.get(i), names.get(i).equals(filter));
                applyFilter();
            });
            chips.add(chip);
            chipRow.addView(chip);
        }
        chipScroll.addView(chipRow);
        EditText search = new EditText(this);
        search.setHint(I18n.t(this, "搜索节点（名称 / 说明）"));
        search.setSingleLine(true);
        // Landscape16: raw EditText had no 44dp touch floor
        // (Ui.input sets one) and no a11y label.
        search.setMinimumHeight(Ui.dp(this, 44));
        search.setContentDescription(I18n.t(this, "搜索节点"));
        search.setTextSize(14);
        search.setTextColor(Ui.TEXT);
        search.setHintTextColor(Ui.FAINT);
        search.setBackground(Ui.bg(Ui.TRACK, 10, this));
        search.setPadding(Ui.dp(this, 14), Ui.dp(this, 8),
                Ui.dp(this, 14), Ui.dp(this, 8));
        LinearLayout.LayoutParams searchP = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        searchP.setMargins(Ui.dp(this, 16), Ui.dp(this, 2),
                Ui.dp(this, 16), Ui.dp(this, 8));
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void afterTextChanged(android.text.Editable e) {
                searchQuery = e.toString().trim();
                // Debounce: applyFilter clones the node tree and
                // relayouts + refits the map; per keystroke that
                // fought the typing on large outlines.
                searchHandler.removeCallbacks(searchApply);
                searchHandler.postDelayed(searchApply, 140);
            }
        });
        // 287 landscape audit: top bar + stats + chips + search
        // stacked ~180dp of chrome, leaving a phone-landscape
        // map under half the screen; on tablet the search also
        // stretched the full width. Wide screens put chips and
        // a capped search on one row, compact-height screens
        // drop the stats line (counts stay in the chips), and
        // both re-evaluate on layout for in-place rotation /
        // split-screen instead of baking at build time.
        LinearLayout chrome = Ui.row(this);
        boolean wide0 = getResources().getConfiguration()
                .screenWidthDp >= 600;
        chrome.setOrientation(wide0 ? LinearLayout.HORIZONTAL
                : LinearLayout.VERTICAL);
        chrome.addView(chipScroll, Ui.lp(
                wide0 ? 0 : ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, wide0 ? 1 : 0));
        if (wide0) {
            searchP.width = Ui.dp(this,
                    getResources().getConfiguration()
                            .screenWidthDp >= 1080 ? 360 : 300);
        }
        chrome.addView(search, searchP);
        page.addView(chrome);
        page.addView(Ui.divider(this));
        page.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, orr, ob) -> {
                    int wDp = (int) ((r - l)
                            / getResources().getDisplayMetrics().density);
                    boolean wide = wDp >= 600;
                    // Chrome (bar/stats/chips/search/preview)
                    // caps at 1040dp, widening to 1280dp at
                    // >=1080dp like Console/Terminal (landscape14:
                    // the fixed 1040 cap left the chrome inset
                    // far from the map edges on ultrawide while
                    // every other page widened); the mind map
                    // itself stays full-bleed.
                    int capDp14 = wDp >= 1080 ? 1280 : 1040;
                    int side = Ui.dp(this,
                            Math.max(0, (wDp - capDp14) / 2));
                    if (bar.getPaddingLeft() != Ui.dp(this, 8) + side) {
                        bar.setPadding(Ui.dp(this, 8) + side,
                                Ui.dp(this, 2),
                                Ui.dp(this, 16) + side, Ui.dp(this, 2));
                        legendBox.setPadding(Ui.dp(this, 20) + side,
                                Ui.dp(this, 8),
                                Ui.dp(this, 20) + side, Ui.dp(this, 4));
                        chrome.setPadding(side, 0, side, 0);
                    }
                    // previewBar is built after this listener is
                    // registered, so gating its padding on the
                    // bar-padding change above meant it never
                    // got the side cap on a wide tablet (the
                    // bar was already padded by then) and the
                    // preview text stretched full width while
                    // the chrome above it was capped (vc292).
                    if (previewBar != null
                            && previewBar.getPaddingLeft()
                                    != Ui.dp(this, 16) + side) {
                        previewBar.setPadding(
                                Ui.dp(this, 16) + side,
                                Ui.dp(this, 8),
                                Ui.dp(this, 8) + side,
                                Ui.dp(this, 8));
                    }
                    // Preview text: 3 lines plus buttons ate
                    // a third of a phone-landscape map; two
                    // lines in compact height (vc293).
                    if (previewText != null) {
                        int prevLines293 = Ui.isCompactHeight(this)
                                ? 2 : 3;
                        if (previewText.getMaxLines()
                                != prevLines293) {
                            previewText.setMaxLines(prevLines293);
                        }
                    }
                    int statsVis = Ui.isCompactHeight(this)
                            ? View.GONE : View.VISIBLE;
                    if (legendBox.getVisibility() != statsVis)
                        legendBox.setVisibility(statsVis);
                    // Crossing the 1080dp tier while staying
                    // wide kept the 300dp search (landscape14).
                    if (wide && chrome.getOrientation()
                            == LinearLayout.HORIZONTAL) {
                        int wantSearch14 = Ui.dp(this,
                                wDp >= 1080 ? 360 : 300);
                        ViewGroup.LayoutParams curSearch14 =
                                search.getLayoutParams();
                        if (curSearch14 != null
                                && curSearch14.width
                                        != wantSearch14) {
                            curSearch14.width = wantSearch14;
                            search.setLayoutParams(curSearch14);
                        }
                    }
                    int orient = wide ? LinearLayout.HORIZONTAL
                            : LinearLayout.VERTICAL;
                    if (chrome.getOrientation() != orient) {
                        chrome.setOrientation(orient);
                        LinearLayout.LayoutParams cp = Ui.lp(
                                wide ? 0 : ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                wide ? 1 : 0);
                        chipScroll.setLayoutParams(cp);
                        LinearLayout.LayoutParams sp = Ui.lp(
                                wide ? Ui.dp(this,
                                        wDp >= 1080 ? 360 : 300)
                                        : ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                        sp.setMargins(Ui.dp(this, 16), Ui.dp(this, 2),
                                Ui.dp(this, 16), Ui.dp(this, 8));
                        search.setLayoutParams(sp);
                    }
                });

        FrameLayout host = new FrameLayout(this);
        map = new MindMapView(this, root, node -> {
            if (node.line > 0) showPreview(node);
        });
        host.addView(map, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        if (counts == 0) {
            TextView empty = Ui.text(this,
                    "当前文件还没有可列入大纲的内容\n写下 import / 变量 / def / class 后再来看",
                    14, Ui.MUTED, false);
            empty.setGravity(Gravity.CENTER);
            host.addView(empty, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        }
        page.addView(host, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        // Hairline above the preview bar (landscape14): the
        // panel-coloured bar met the map with no boundary, so
        // on wide screens it read as part of the canvas.
        // Visibility rides with the bar (show/close below).
        previewDivider14 = Ui.divider(this);
        previewDivider14.setVisibility(View.GONE);
        page.addView(previewDivider14);
        previewBar = Ui.row(this);
        previewBar.setBackgroundColor(Ui.panelColor());
        previewBar.setPadding(Ui.dp(this, 16), Ui.dp(this, 8),
                Ui.dp(this, 8), Ui.dp(this, 8));
        previewText = Ui.text(this, "", 12, Ui.MUTED, false);
        previewText.setMaxLines(3);
        // Landscape16: snippet was hard-clipped at 2-3 lines
        // with no ellipsis; long-press reads the full text
        // (bindLongPressFullText reads the current text, so
        // showPreview updates need no extra wiring).
        previewText.setEllipsize(
                android.text.TextUtils.TruncateAt.END);
        Ui.bindLongPressFullText(this, previewText, "完整预览");
        // Landscape20: in compact height the preview is
        // capped at 2 lines (~30dp), so its long-press
        // full-text target sat under the 44dp floor.
        previewText.setMinHeight(Ui.dp(this, 44));
        previewText.setGravity(Gravity.CENTER_VERTICAL);
        // Landscape22: same dead tap as the stats line --
        // truncated preview opens in full on tap too
        // (跳转/关闭 keep their own buttons beside it).
        previewText.setOnClickListener(v -> {
            if (Ui.isTruncated(previewText)) {
                Ui.showInfoDialog(this, "完整预览",
                        previewText.getText().toString());
            }
        });
        previewBar.addView(previewText,
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView jump = Ui.textBtn(this, "跳转", "跳到该行");
        jump.setOnClickListener(v -> {
            if (previewNode != null && previewNode.line > 0) {
                Intent data = new Intent();
                data.putExtra("line", previewNode.line);
                setResult(RESULT_OK, data);
                finish();
            }
        });
        previewBar.addView(jump);
        TextView closePreview = Ui.textBtn(this, "关闭", "关闭预览");
        closePreview.setOnClickListener(v -> {
            previewBar.setVisibility(View.GONE);
            previewDivider14.setVisibility(View.GONE);
        });
        previewBar.addView(closePreview);
        previewBar.setVisibility(View.GONE);
        page.addView(previewBar);
        Ui.safeBottom(page);
        setContentView(page);
        Ui.enterChildren(page, 4);
    }

    private void showPreview(Node node) {
        previewNode = node;
        String snippet = "";
        if (node.line >= 1 && node.line <= codeLines.length) {
            StringBuilder sb = new StringBuilder();
            for (int i = node.line - 1;
                    i < Math.min(codeLines.length, node.line + 2); i++) {
                if (sb.length() > 0) sb.append("\n");
                sb.append(codeLines[i].trim());
            }
            snippet = sb.toString();
        }
        previewText.setText(I18n.t(this, node.label + " · 第 " + node.line + " 行"
                + (snippet.isEmpty() ? "" : "\n" + snippet)));
        previewBar.setVisibility(View.VISIBLE);
        if (previewDivider14 != null)
            previewDivider14.setVisibility(View.VISIBLE);
    }

    private Node filterClone(Node n, String q) {
        boolean selfMatch = q.isEmpty() || n.matchesQuery(q);
        // Lazy clone (302 hot-path batch 5): the old body
        // allocated a Node (three ArrayLists) for every node
        // in the tree per debounced search keystroke, then
        // discarded the whole non-matching majority. Same
        // traversal and match tests; a copy is built only
        // for nodes that survive. q-empty keeps the old
        // shape: self-matching nodes adopt original children.
        java.util.List<Node> kept302 = null;
        if (!q.isEmpty()) {
            for (Node c : n.children) {
                Node cc = filterClone(c, q);
                if (cc != null) {
                    if (kept302 == null) {
                        kept302 = new ArrayList<>();
                    }
                    kept302.add(cc);
                }
            }
        }
        if (!selfMatch && kept302 == null) return null;
        Node copy = new Node(n.label, n.kind, n.line, n.indent);
        copy.sub = n.sub;
        copy.collapsed = n.collapsed;
        if (q.isEmpty()) {
            copy.children.addAll(n.children);
        } else if (kept302 != null) {
            copy.children.addAll(kept302);
        }
        return copy;
    }

    private void applyFilter() {
        root.children.clear();
        String q = searchQuery.toLowerCase(java.util.Locale.ROOT);
        for (Node c : categories) {
            if (!"全部".equals(filter) && !c.label.equals(filter)) continue;
            if (q.isEmpty()) {
                root.children.add(c);
            } else {
                Node clone = filterClone(c, q);
                if (clone != null && !clone.children.isEmpty()) {
                    root.children.add(clone);
                }
            }
        }
        map.relayout(true);
        map.fit(true);
    }

    private static void setCollapsed(Node n, boolean collapsed) {
        if (!n.children.isEmpty() && !"root".equals(n.kind)
                && !"category".equals(n.kind)) n.collapsed = collapsed;
        for (Node c : n.children) setCollapsed(c, collapsed);
    }

    static int countDescendants(Node n) {
        int total = 0;
        for (Node c : n.children) total += 1 + countDescendants(c);
        return total;
    }

    // ---------- parsing ----------

    private static final Pattern CLS = Pattern.compile(
            "^(\\s*)class\\s+([\\p{L}_][\\p{L}\\p{N}_]*)\\s*(?:\\((.*?)\\))?\\s*:");
    private static final Pattern FN = Pattern.compile(
            "^(\\s*)(async\\s+)?def\\s+([\\p{L}_][\\p{L}\\p{N}_]*)\\s*\\((.*?)\\)\\s*(?:->\\s*([^:]+))?:");
    private static final Pattern IMP = Pattern.compile(
            "^\\s*(?:from\\s+([\\w.]+)\\s+import\\s+(.+)|import\\s+(.+))$");
    private static final Pattern ASSIGN = Pattern.compile(
            "^(\\s*)([\\p{L}_][\\p{L}\\p{N}_]*(?:\\s*,\\s*[\\p{L}_][\\p{L}\\p{N}_]*)*)"
                    + "\\s*(?::\\s*([^=]+?))?\\s*=(?!=)\\s*(.*)$");
    private static final Pattern ANN_ONLY = Pattern.compile(
            "^(\\s*)([\\p{L}_][\\p{L}\\p{N}_]*)\\s*:\\s*([^=]+)$");
    private static final Pattern TODO = Pattern.compile(
            "(TODO|FIXME|XXX|HACK)\\b[:：]?\\s*(.*)");
    // Precompiled once (300 hot-path batch 3): shorten()
    // runs per node label and recompiled \\s+ each time;
    // the bare-call test and assignment-target strip did
    // the same per top-level line, and the call-relation
    // scan compiled its pattern per buildTree.
    private static final Pattern WS_P = Pattern.compile("\\s+");
    private static final Pattern BARE_CALL_P = Pattern.compile(
            "[\\p{L}_][\\w.]*(\\(.*\\))");
    private static final Pattern CALL_P = Pattern.compile(
            "([\\p{L}_][\\p{L}\\p{N}_]*)\\s*\\(");

    /** trimmed starts with kw followed by regex whitespace
     *  (306 hot-path batch 9): buildTree ran up to five
     *  anchored regexes (CLS/FN/IMP/ANN_ONLY/ASSIGN), each
     *  with a fresh Matcher, on every logical line of the
     *  file. The patterns all require their keyword plus
     *  \\s+ at the line head (or a ':' / '=' in the line),
     *  so a line failing the gate cannot match and the
     *  regex is skipped with the identical outcome.
     *  trimmed has no leading/trailing chars <= ' ', and
     *  regex \\s is [ \t\n\x0B\f\r]. */
    private static boolean kwHead306(String trimmed,
                                     String kw) {
        if (!trimmed.startsWith(kw)
                || trimmed.length() <= kw.length()) {
            return false;
        }
        char c306 = trimmed.charAt(kw.length());
        return c306 == ' ' || c306 == '\t' || c306 == '\n'
                || c306 == '\u000B' || c306 == '\f'
                || c306 == '\r';
    }

    /** One logical line: physical lines joined while brackets are
     *  unbalanced or the line ends with a backslash. */
    private static final class Logical {
        final int startLine;
        final String masked;
        Logical(int s, String m) { startLine = s; masked = m; }
    }

    /** Index of the trailing backslash in
     *  sb.toString().trim(), or -1 (302 hot-path batch 5):
     *  logicalLines copied the whole line twice per line
     *  (toString + trim) just for this test. Trim strips
     *  chars <= ' ', so scan back over those; the backslash
     *  found is also sb.lastIndexOf("\\") in that case,
     *  since only trim chars follow it. */
    private static int trailingBackslash302(StringBuilder sb) {
        int e302 = sb.length();
        while (e302 > 0 && sb.charAt(e302 - 1) <= ' ') e302--;
        return e302 > 0 && sb.charAt(e302 - 1) == '\\'
                ? e302 - 1 : -1;
    }

    private static List<Logical> logicalLines(String[] masked) {
        List<Logical> out = new ArrayList<>();
        int i = 0;
        while (i < masked.length) {
            StringBuilder sb = new StringBuilder(masked[i]);
            int start = i;
            int depth = bracketDepth(masked[i]);
            // vc374: a 16-parameter signature spans >12
            // physical lines and vanished from the outline;
            // join up to 64 while brackets stay open.
            while ((depth > 0 || trailingBackslash302(sb) >= 0)
                    && i + 1 < masked.length && i - start < 64) {
                i++;
                String t = masked[i].trim();
                int slash302 = trailingBackslash302(sb);
                if (slash302 >= 0) sb.setLength(slash302);
                sb.append(' ').append(t);
                depth += bracketDepth(masked[i]);
            }
            out.add(new Logical(start + 1, sb.toString()));
            i++;
        }
        return out;
    }

    private static int bracketDepth(String s) {
        int d = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(' || c == '[' || c == '{') d++;
            else if (c == ')' || c == ']' || c == '}') d--;
        }
        return d;
    }

    private Node buildTree(String name, String code) {
        counts = 0; // vc376: cap/stats must not carry over builds
        Node rootNode = new Node(name, "root", 0, -1);
        Node imports = new Node("导入", "category", 0, -1);
        Node vars = new Node("变量", "category", 0, -1);
        Node classes = new Node("类", "category", 0, -1);
        Node funcs = new Node("函数", "category", 0, -1);
        Node entry = new Node("入口", "category", 0, -1);
        Node todos = new Node("待办", "category", 0, -1);
        String masked;
        try {
            masked = Analyzer.stripCommentAndStrings(code);
        } catch (Exception e) {
            masked = code;
        }
        String[] rawLines = code.split("\n", -1);
        codeLines = rawLines;
        totalLines = code.isEmpty() ? 0 : rawLines.length;
        List<Logical> lines = logicalLines(masked.split("\n", -1));
        // Matchers reused via reset() (306): one allocation
        // per pattern per buildTree instead of per line.
        // Single-threaded parse; groups are read before the
        // next reset of the same matcher.
        Matcher cm306 = CLS.matcher("");
        Matcher fm306 = FN.matcher("");
        Matcher im306 = IMP.matcher("");
        Matcher anm306 = ANN_ONLY.matcher("");
        Matcher am306 = ASSIGN.matcher("");
        Matcher bare306 = BARE_CALL_P.matcher("");
        List<Node> stack = new ArrayList<>();
        List<String> pendingDecos = new ArrayList<>();
        int decoIndent = -1;
        // vc376: depth was capped (vc375) but total nodes were
        // not -- a generated 20k-def file built 20002 nodes and
        // every layout/draw/filter walk paid for all of them.
        final int nodeCap376 = 5000;
        boolean truncated376 = false;
        for (Logical ll : lines) {
            if (counts >= nodeCap376) { truncated376 = true; break; }
            String line = ll.masked;
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            int indent = indentOf(line);
            // Decorators attach to the next class/def at same indent.
            if (trimmed.startsWith("@")) {
                if (decoIndent != indent) { pendingDecos.clear(); decoIndent = indent; }
                // vc375: cap decorator spam (join cost + label).
                if (pendingDecos.size() < 8)
                    pendingDecos.add(shorten(trimmed, 34));
                continue;
            }
            Matcher cm = cm306.reset(line);
            Matcher fm = fm306.reset(line);
            boolean isClass = kwHead306(trimmed, "class")
                    && cm.find();
            boolean isFn = !isClass
                    && (kwHead306(trimmed, "def")
                            || kwHead306(trimmed, "async"))
                    && fm.find();
            if (isClass || isFn) {
                Node node;
                if (isClass) {
                    node = new Node(cm.group(2), "class", ll.startLine, indent);
                    String bases = cm.group(3);
                    if (bases != null && !bases.trim().isEmpty())
                        node.sub = "(" + shorten(bases.trim(), 36) + ")";
                } else {
                    String params = fm.group(4) == null ? "" : fm.group(4).trim();
                    node = new Node((fm.group(2) != null ? "async " : "")
                            + fm.group(3) + "(" + shorten(params, 30) + ")",
                            "def", ll.startLine, indent);
                    String ret = fm.group(5);
                    if (ret != null && !ret.trim().isEmpty())
                        node.sub = "→ " + shorten(ret.trim(), 24);
                }
                if (!pendingDecos.isEmpty() && decoIndent == indent) {
                    String deco = String.join(" ", pendingDecos);
                    node.sub = node.sub.isEmpty() ? deco : deco + "  " + node.sub;
                }
                pendingDecos.clear();
                while (!stack.isEmpty()
                        && stack.get(stack.size() - 1).indent >= indent)
                    stack.remove(stack.size() - 1);
                if (!stack.isEmpty()) stack.get(stack.size() - 1).children.add(node);
                else if (isClass) classes.children.add(node);
                else funcs.children.add(node);
                // vc375: generated code nested 600 deep made a
                // 601-deep tree; every layout/draw/filter walk
                // recurses, so Android's small stack overflowed.
                // Past 48 levels nodes attach flat to the
                // deepest kept parent (still listed, still
                // tappable) instead of nesting further.
                if (stack.size() < 48) stack.add(node);
                counts++;
                continue;
            }
            pendingDecos.clear();
            Matcher im = im306.reset(trimmed);
            if ((kwHead306(trimmed, "from")
                    || kwHead306(trimmed, "import"))
                    && im.find()) {
                String label;
                if (im.group(1) != null)
                    label = "from " + im.group(1) + " import "
                            + shorten(im.group(2).trim(), 34);
                else
                    label = "import " + shorten(im.group(3).trim(), 40);
                Node node = new Node(label, "import", ll.startLine, indent);
                while (!stack.isEmpty()
                        && stack.get(stack.size() - 1).indent >= indent)
                    stack.remove(stack.size() - 1);
                if (!stack.isEmpty() && indent > 0)
                    stack.get(stack.size() - 1).children.add(node);
                else imports.children.add(node);
                counts++;
                continue;
            }
            // Entry / main flow at top level.
            if (indent == 0 && (trimmed.startsWith("if __name__")
                    || trimmed.startsWith("if __name__ =="))) {
                entry.children.add(new Node("主入口 · if __name__ == \"__main__\"",
                        "entry", ll.startLine, 0));
                stack.clear();
                counts++;
                continue;
            }
            if (indent == 0 && (trimmed.startsWith("for ")
                    || trimmed.startsWith("while ")
                    || trimmed.startsWith("try:")
                    || trimmed.startsWith("with "))) {
                String kindLabel = trimmed.startsWith("for ")
                        || trimmed.startsWith("while ") ? "循环 · "
                        : trimmed.startsWith("try:") ? "异常处理 · "
                        : "上下文 · ";
                entry.children.add(new Node(kindLabel + shorten(trimmed, 40),
                        "entry", ll.startLine, 0));
                stack.clear();
                counts++;
                continue;
            }
            Matcher anm = anm306.reset(line);
            if (line.indexOf(':') >= 0 && anm.find()
                    && !isKeyword(anm.group(2))) {
                while (!stack.isEmpty()
                        && stack.get(stack.size() - 1).indent >= indent)
                    stack.remove(stack.size() - 1);
                Node parent = stack.isEmpty() ? null : stack.get(stack.size() - 1);
                boolean inClass = parent != null && "class".equals(parent.kind);
                if (indent == 0 || inClass) {
                    Node node = new Node(anm.group(2), "var", ll.startLine, indent);
                    node.sub = ": " + shorten(anm.group(3).trim(), 24);
                    if (inClass) parent.children.add(node);
                    else vars.children.add(node);
                    counts++;
                    continue;
                }
            }
            // Assignments: top-level globals and class attributes.
            // Function locals are skipped (they would flood the map).
            Matcher am = am306.reset(line);
            if (line.indexOf('=') >= 0 && am.find()
                    && !trimmed.startsWith("return")) {
                while (!stack.isEmpty()
                        && stack.get(stack.size() - 1).indent >= indent)
                    stack.remove(stack.size() - 1);
                Node parent = stack.isEmpty() ? null : stack.get(stack.size() - 1);
                boolean inClass = parent != null && "class".equals(parent.kind);
                if (indent == 0 || inClass) {
                    String targets = WS_P.matcher(am.group(2)).replaceAll("");
                    String ann = am.group(3);
                    Node node = new Node(targets, "var", ll.startLine, indent);
                    if (ann != null && !ann.trim().isEmpty())
                        node.sub = ": " + shorten(ann.trim(), 24);
                    if (inClass) parent.children.add(node);
                    else vars.children.add(node);
                    counts++;
                    continue;
                }
            }
            if (indent == 0) {
                stack.clear();
                // Bare top-level call = script entry action.
                if (bare306.reset(trimmed).matches()
                        && !trimmed.startsWith("print(")) {
                    entry.children.add(new Node("调用 · " + shorten(trimmed.replace('§', '…'), 40),
                            "entry", ll.startLine, 0));
                    counts++;
                }
            }
        }
        // TODO/FIXME from raw comments (masked text has none).
        Matcher tm306 = TODO.matcher("");
        if (counts >= nodeCap376) truncated376 = true;
        // vc374: the first '#' may sit inside a string
        // (s = '# TODO fake'); scan quotes for the real
        // comment start.
        char[] triple374 = {0};
        for (int i = 0; i < rawLines.length; i++) {
            if (counts >= nodeCap376) { truncated376 = true; break; }
            String raw = rawLines[i];
            int hash = commentHash374(raw, triple374);
            if (hash < 0) continue;
            // Keyword gate (306): most comment lines hold
            // none of the four markers, yet each paid a
            // substring+trim copy and a regex scan. The
            // pattern cannot match without one present
            // after the '#'.
            if (raw.indexOf("TODO", hash) < 0
                    && raw.indexOf("FIXME", hash) < 0
                    && raw.indexOf("XXX", hash) < 0
                    && raw.indexOf("HACK", hash) < 0) {
                continue;
            }
            Matcher tm = tm306.reset(
                    raw.substring(hash + 1).trim());
            if (tm.find()) {
                String label = tm.group(1)
                        + (tm.group(2).trim().isEmpty() ? ""
                                : " " + shorten(tm.group(2).trim(), 30));
                todos.children.add(new Node(label, "todo", i + 1, 0));
                counts++;
            }
        }
        // Call relations: defined functions/classes and where
        // they are called (count + first call site, tap jumps).
        Node calls = new Node("调用", "category", 0, -1);
        java.util.Map<String, int[]> callStats = new java.util.LinkedHashMap<>();
        java.util.Set<String> definedNames = new java.util.HashSet<>();
        collectDefined(classes, definedNames);
        collectDefined(funcs, definedNames);
        Pattern callPat = CALL_P;
        Matcher cm2_306 = callPat.matcher("");
        for (Logical ll : lines) {
            // No '(' or no defined names: CALL_P cannot
            // produce a counted call on this line (306).
            if (definedNames.isEmpty()
                    || ll.masked.indexOf('(') < 0) {
                continue;
            }
            // Leading-trim prefix test without copying every
            // logical line (302): trim only strips <= ' '.
            int lead302 = 0;
            while (lead302 < ll.masked.length()
                    && ll.masked.charAt(lead302) <= ' ') {
                lead302++;
            }
            if (ll.masked.startsWith("def ", lead302)
                    || ll.masked.startsWith("async def", lead302)
                    || ll.masked.startsWith("class ", lead302)) {
                continue;
            }
            Matcher cm2 = cm2_306.reset(ll.masked);
            while (cm2.find()) {
                String nm = cm2.group(1);
                if (!definedNames.contains(nm)) continue;
                int[] st = callStats.computeIfAbsent(nm,
                        k -> new int[]{0, ll.startLine});
                st[0]++;
            }
        }
        for (java.util.Map.Entry<String, int[]> e : callStats.entrySet()) {
            if (counts >= nodeCap376) { truncated376 = true; break; }
            Node n = new Node(e.getKey() + "()", "call", e.getValue()[1], 0);
            n.sub = "被调用 " + e.getValue()[0] + " 次 · 首次第 "
                    + e.getValue()[1] + " 行";
            calls.children.add(n);
            counts++;
        }
        if (truncated376) {
            Node note = new Node("大纲已截断（节点超过 "
                    + nodeCap376 + " 个，后面的定义未列出）",
                    "todo", 0, 0);
            todos.children.add(note);
        }
        for (Node c : new Node[]{imports, vars, classes, funcs, entry, calls, todos}) {
            if (!c.children.isEmpty()) {
                categories.add(c);
                rootNode.children.add(c);
            }
        }
        return rootNode;
    }

    private static void collectDefined(Node n, java.util.Set<String> out) {
        if ("class".equals(n.kind)) out.add(n.label);
        if ("def".equals(n.kind)) {
            String label = n.label.startsWith("async ")
                    ? n.label.substring(6) : n.label;
            int paren = label.indexOf('(');
            out.add(paren > 0 ? label.substring(0, paren) : label);
        }
        for (Node c : n.children) collectDefined(c, out);
    }

    /** Index of the comment '#' on one raw line, skipping
     *  quoted strings; triple374 carries an open triple-quote
     *  char across lines (0 = none). vc374. */
    private static int commentHash374(String raw, char[] triple374) {
        int i = 0;
        int n = raw.length();
        while (i < n) {
            if (triple374[0] != 0) {
                String close = "" + triple374[0] + triple374[0]
                        + triple374[0];
                int at = raw.indexOf(close, i);
                if (at < 0) return -1;
                triple374[0] = 0;
                i = at + 3;
                continue;
            }
            char c = raw.charAt(i);
            if (c == '#') return i;
            if (c == '\'' || c == '"') {
                if (i + 2 < n && raw.charAt(i + 1) == c
                        && raw.charAt(i + 2) == c) {
                    triple374[0] = c;
                    i += 3;
                    continue;
                }
                i++;
                while (i < n && raw.charAt(i) != c) {
                    if (raw.charAt(i) == '\\') i++;
                    i++;
                }
                i++;
                continue;
            }
            i++;
        }
        return -1;
    }

    private static boolean isKeyword(String w) {
        switch (w) {
            case "if": case "elif": case "else": case "for": case "while":
            case "try": case "except": case "finally": case "with":
            case "return": case "def": case "class": case "case":
            case "match": case "lambda": case "yield": case "raise":
                return true;
            default:
                return false;
        }
    }

    private static String shorten(String s, int max) {
        // WS collapse + trim is identity when s has no
        // leading/trailing space, no whitespace run and no
        // non-space \\s char (302): most labels qualify and
        // paid a regex scan + copy per node.
        boolean clean302 = !s.isEmpty()
                && s.charAt(0) != ' '
                && s.charAt(s.length() - 1) != ' ';
        for (int i302 = 0; clean302 && i302 < s.length(); i302++) {
            char c302 = s.charAt(i302);
            if (c302 == '\t' || c302 == '\n' || c302 == '\u000B'
                    || c302 == '\f' || c302 == '\r'
                    || (c302 == ' ' && i302 + 1 < s.length()
                            && s.charAt(i302 + 1) == ' ')) {
                clean302 = false;
            }
        }
        String t = clean302 ? s
                : WS_P.matcher(s).replaceAll(" ").trim();
        if (t.length() <= max) return t;
        // vc374: never split a surrogate pair at the cut.
        int cut374 = max;
        if (cut374 > 0 && Character.isHighSurrogate(
                t.charAt(cut374 - 1))) cut374--;
        return t.substring(0, cut374) + "…";
    }

    private static int indentOf(String line) {
        int n = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ') n++;
            else if (c == '\t') n += 4 - (n % 4);
            else break;
        }
        return n;
    }

    // ---------- mind map view ----------

    interface OnNodeTap { void tap(Node node); }

    static final class MindMapView extends View {
        private final Node root;
        private final OnNodeTap onTap;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint curve = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path curvePath = new Path();
        // Reused node rects (287): drawOne allocated two RectF
        // per visible node per pan/zoom frame.
        private final android.graphics.RectF nodeRect =
                new android.graphics.RectF();
        private final android.graphics.RectF barRect =
                new android.graphics.RectF();
        private final float density;
        // Fold-knob sign widths at the fixed 13dp bold draw
        // size (288): drawOne measured "+" / "−" per node
        // with a knob on every pan/zoom frame.
        private final float plusW;
        private final float minusW;
        private float scale = 1f, tx, ty;
        private float contentW, contentH;
        private boolean fitted;
        private boolean laidOut;
        // Paint-state cache for drawOne (292 hot-path): every
        // visible node re-set text size/typeface/colour on
        // both paints per pan/zoom frame, and setTextSize /
        // setTypeface invalidate the paint's font metrics.
        // Traversal order repeats the same state for runs of
        // sibling nodes. measure() also drives these paints,
        // so relayout() resets the cache.
        private boolean drawnValid;
        private float drawnTextSize = -1f;
        private boolean drawnBold;
        private int drawnTextColor;
        // Font metrics for the cached size/typeface (302):
        // drawOne called ascent()+descent() twice per
        // visible node per pan/zoom frame.
        private float drawnAscent302;
        private float drawnDescent302;
        private boolean drawnSubSize;
        private int drawnSubColor;
        private final GestureDetector gestures;
        private final ScaleGestureDetector scaler;
        private float animT = 1f;
        // Vsync-driven fling/grow (297 hot-path): both used
        // post(this) loops, which run as fast as the message
        // queue drains -- several steps could land inside one
        // frame (decay/step counted posts, not time), so the
        // map jumped on 120Hz and after any jank. One reused
        // postOnAnimation runnable each, stepped by elapsed
        // time, cancelled on touch-down/detach.
        private float flingVx;
        private float flingVy;
        private long flingLastNs;
        private boolean flingActive;
        private final Runnable flingTask = new Runnable() {
            @Override public void run() {
                if (!flingActive) return;
                long now = System.nanoTime();
                float dt = Math.min(0.05f,
                        (now - flingLastNs) / 1_000_000_000f);
                flingLastNs = now;
                tx += flingVx * dt;
                ty += flingVy * dt;
                clampPan();
                float decay = (float) Math.pow(0.92,
                        dt * 60f);
                flingVx *= decay;
                flingVy *= decay;
                invalidate();
                if (Math.abs(flingVx) > 30
                        || Math.abs(flingVy) > 30) {
                    postOnAnimation(this);
                } else {
                    flingActive = false;
                }
            }
        };
        private long growStartMs;
        private boolean growActive;
        private final Runnable growTask = new Runnable() {
            @Override public void run() {
                if (!growActive) return;
                float t = Math.min(1f, (System
                        .currentTimeMillis() - growStartMs)
                        / 240f);
                animT = 1f - (1f - t) * (1f - t);
                invalidate();
                if (t < 1f) postOnAnimation(this);
                else growActive = false;
            }
        };
        private void cancelFling() {
            flingActive = false;
            removeCallbacks(flingTask);
        }
        private final List<Float> colX = new ArrayList<>();

        MindMapView(Context c, Node root, OnNodeTap onTap) {
            super(c);
            this.root = root;
            this.onTap = onTap;
            density = c.getResources().getDisplayMetrics().density;
            textPaint.setTextSize(dp(13));
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            // Fixed draw size from birth: drawOne's lineTextW
            // fallback measures with subPaint before any
            // setSubPaint call on that node.
            subPaint.setTextSize(dp(10.5f));
            plusW = textPaint.measureText("+");
            minusW = textPaint.measureText("−");
            setBackgroundColor(Ui.BG);
            setContentDescription(I18n.t(getContext(), "代码大纲思维导图，拖动平移，双指缩放，点节点跳转"));
            stroke.setStyle(Paint.Style.STROKE);
            curve.setStyle(Paint.Style.STROKE);
            curve.setStrokeCap(Paint.Cap.ROUND);
            gestures = new GestureDetector(c,
                    new GestureDetector.SimpleOnGestureListener() {
                        @Override public boolean onDown(MotionEvent e) { return true; }
                        @Override public boolean onScroll(MotionEvent e1,
                                MotionEvent e2, float dx, float dy) {
                            tx -= dx; ty -= dy;
                            clampPan();
                            invalidate();
                            return true;
                        }
                        @Override public boolean onFling(MotionEvent e1,
                                MotionEvent e2, float vx, float vy) {
                            fling(vx, vy);
                            return true;
                        }
                        @Override public boolean onDoubleTap(MotionEvent e) {
                            zoomTo(scale < 1.15f ? 1.6f : 1f, e.getX(), e.getY());
                            return true;
                        }
                        // Landscape22: taps were handled on
                        // ACTION_UP by hand, so the second
                        // tap of a double-tap zoom ALSO fired
                        // the node tap (preview opened /
                        // branch folded while zooming).
                        // Confirmed single tap waits out the
                        // double-tap window instead.
                        @Override public boolean
                                onSingleTapConfirmed(
                                        MotionEvent e) {
                            performClick();
                            handleTap(e.getX(), e.getY());
                            return true;
                        }
                    });
            scaler = new ScaleGestureDetector(c,
                    new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        @Override public boolean onScale(ScaleGestureDetector d) {
                            zoomTo(scale * d.getScaleFactor(),
                                    d.getFocusX(), d.getFocusY());
                            return true;
                        }
                    });
        }

        private float dp(float v) { return v * density; }

        /** Keep at least part of the map on screen: unbounded
         *  pan/fling could lose the whole map off-screen. */
        private void clampPan() {
            if (getWidth() == 0 || contentW == 0) return;
            float cw = dp(contentW) * scale;
            float ch = dp(Math.max(contentH, 1)) * scale;
            // Margin shrinks with tiny split panes
            // (landscape14): a fixed 80dp exceeded a third
            // of a 200dp-tall pane and inverted the clamp.
            float margin = Math.min(dp(80),
                    Math.min(getWidth(), getHeight()) / 3f);
            tx = Math.max(margin - cw, Math.min(getWidth() - margin, tx));
            ty = Math.max(margin - ch, Math.min(getHeight() - margin, ty));
        }

        void relayout(boolean animate) {
            laidOut = true;
            drawnValid = false;
            drawnSubSize = false;
            measure(root);
            // Dynamic columns: each depth starts after the widest
            // node of the previous depth + gap. Fixed 165dp columns
            // let 260dp nodes overlap the next column.
            List<Float> colW = new ArrayList<>();
            columnWidths(root, 0, colW);
            colX.clear();
            float x = 0;
            for (float w : colW) { colX.add(x); x += w + 58; }
            contentW = colW.isEmpty() ? 0 : x - 58;
            float[] cursor = {0};
            place(root, 0, cursor);
            contentH = cursor[0];
            if (animate) {
                animT = 0f;
                animate().cancel();
                growStartMs = System.currentTimeMillis();
                if (!growActive) {
                    growActive = true;
                    postOnAnimation(growTask);
                }
            }
            invalidate();
        }

        private void columnWidths(Node n, int depth, List<Float> colW) {
            while (colW.size() <= depth) colW.add(0f);
            colW.set(depth, Math.max(colW.get(depth), n.w));
            if (!n.collapsed)
                for (Node c : n.children) columnWidths(c, depth + 1, colW);
        }

        private List<String> wrap(String text, Paint paint, float maxWdp) {
            List<String> out = new ArrayList<>();
            String rest = text;
            float maxW = dp(maxWdp);
            while (!rest.isEmpty() && out.size() < 3) {
                int count = paint.breakText(rest, true, maxW, null);
                if (count <= 0) count = 1;
                if (count >= rest.length()) { out.add(rest); break; }
                int cut = count;
                int space = rest.lastIndexOf(' ', count);
                if (space > count / 2) cut = space;
                out.add(rest.substring(0, cut).trim());
                rest = rest.substring(cut).trim();
            }
            if (!rest.isEmpty() && out.size() == 3) {
                out.set(2, ellipsize(out.get(2) + rest, paint, maxW));
            }
            if (out.isEmpty()) out.add("");
            return out;
        }

        private void measure(Node n) {
            boolean rootNode = n.rootNode;
            boolean category = n.category;
            textPaint.setTextSize(dp(rootNode ? 16 : category ? 14 : 13.5f));
            textPaint.setTypeface(rootNode || category || n.classNode
                    ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            subPaint.setTextSize(dp(10.5f));
            float knobW = (!n.children.isEmpty() && !rootNode) ? 30 : 0;
            // Cache the px width for drawOne (288); subPaint
            // is at the exact draw size here.
            n.lineTextW = n.line > 0
                    ? subPaint.measureText(n.lineText()) : 0;
            float lineW = n.line > 0 ? n.lineTextW / density + 10 : 0;
            float maxText = 272;
            n.labelLines.clear();
            n.labelLines.addAll(wrap(n.label, textPaint, maxText));
            n.subLines.clear();
            if (!n.sub.isEmpty()) n.subLines.addAll(wrap(n.sub, subPaint, maxText));
            float widest = 0;
            for (String l : n.labelLines)
                widest = Math.max(widest, textPaint.measureText(l) / density);
            for (String l : n.subLines)
                widest = Math.max(widest, subPaint.measureText(l) / density);
            n.w = Math.min(340, Math.max(rootNode ? 110 : 76,
                    widest + 26 + knobW + (n.subLines.isEmpty() ? lineW : 0)));
            float labelH = n.labelLines.size() * 19;
            float subH = n.subLines.size() * 15;
            n.h = Math.max(rootNode ? 46 : 38, labelH + subH + 16);
            if (!n.collapsed)
                for (Node c : n.children) measure(c);
        }

        private float place(Node n, int depth, float[] cursor) {
            n.x = depth < colX.size() ? colX.get(depth) : depth * 200f;
            List<Node> kids = n.collapsed
                    ? java.util.Collections.emptyList() : n.children;
            if (kids.isEmpty()) {
                n.y = cursor[0] + n.h / 2;
                cursor[0] += n.h + 12;
            } else {
                float first = -1, last = -1;
                for (Node c : kids) {
                    float cy = place(c, depth + 1, cursor);
                    if (first < 0) first = cy;
                    last = cy;
                }
                n.y = (first + last) / 2;
            }
            return n.y;
        }

        void fit(boolean animate) {
            if (getWidth() == 0 || contentW == 0) return;
            float sx = (getWidth() - dp(32)) / dp(contentW);
            float sy = (getHeight() - dp(32)) / dp(Math.max(contentH, 1));
            float all = Math.min(sx, sy);
            if (all >= 0.55f) {
                scale = Math.min(1.15f, all);
                // Centre a small map on a wide canvas
                // (landscape14): scale caps at 1.15, so a
                // 600dp map sat against the left edge of a
                // 1280dp tablet with the right half empty.
                tx = Math.max(dp(20),
                        (getWidth() - dp(contentW) * scale) / 2);
                ty = Math.max(dp(16), (getHeight() - dp(contentH) * scale) / 2);
            } else {
                // Long map: start readable, centred on the root,
                // instead of shrinking everything to unreadable.
                // 「适配」 still shows the whole map.
                scale = 0.62f;
                tx = dp(20);
                ty = getHeight() / 2f - dp(root.y) * scale;
            }
            fitted = true;
            invalidate();
        }

        void fitAll() {
            if (getWidth() == 0 || contentW == 0) return;
            float sx = (getWidth() - dp(32)) / dp(contentW);
            float sy = (getHeight() - dp(32)) / dp(Math.max(contentH, 1));
            scale = Math.max(0.18f, Math.min(1.15f, Math.min(sx, sy)));
            tx = Math.max(dp(20),
                    (getWidth() - dp(contentW) * scale) / 2);
            ty = Math.max(dp(16), (getHeight() - dp(contentH) * scale) / 2);
            fitted = true;
            invalidate();
        }

        private void zoomTo(float target, float fx, float fy) {
            float clamped = Math.max(0.2f, Math.min(2.6f, target));
            float ratio = clamped / scale;
            tx = fx - (fx - tx) * ratio;
            ty = fy - (fy - ty) * ratio;
            scale = clamped;
            invalidate();
        }

        private void fling(float vx, float vy) {
            // Velocity is px/sec (GestureDetector); the old
            // post loop divided by 60 per post regardless of
            // how many posts ran per frame.
            flingVx = vx;
            flingVy = vy;
            flingLastNs = System.nanoTime();
            if (!flingActive) {
                flingActive = true;
                postOnAnimation(flingTask);
            }
        }

        // Landscape22: node boxes are 38dp tall and the
        // fit scale is 0.62 (0.18 for 适配 on a long map),
        // so the real tap target was ~24dp -- ~7dp at
        // fit-all. Expand each node's hit rect to a 44dp
        // screen target and, where expanded rects
        // overlap, take the node whose centre is nearest
        // (normalised by its expanded half-size).
        private Node hit(Node n, float mx, float my) {
            Node[] bestL22 = new Node[1];
            float[] bestScoreL22 = {Float.MAX_VALUE};
            hitScanL22(n, mx, my, bestL22, bestScoreL22);
            return bestL22[0];
        }

        private void hitScanL22(Node n, float mx, float my,
                Node[] bestL22, float[] bestScoreL22) {
            float wPxL22 = dp(n.w), hPxL22 = dp(n.h);
            float padXL22 = Math.max(0f,
                    (dp(44) / scale - wPxL22) / 2f);
            float padYL22 = Math.max(0f,
                    (dp(44) / scale - hPxL22) / 2f);
            float leftL22 = dp(n.x) - padXL22;
            float topL22 = dp(n.y - n.h / 2) - padYL22;
            if (mx >= leftL22
                    && mx <= leftL22 + wPxL22 + padXL22 * 2f
                    && my >= topL22
                    && my <= topL22 + hPxL22 + padYL22 * 2f) {
                float dxL22 = (mx - dp(n.x + n.w / 2f))
                        / (wPxL22 / 2f + padXL22);
                float dyL22 = (my - dp(n.y))
                        / (hPxL22 / 2f + padYL22);
                float scoreL22 = dxL22 * dxL22
                        + dyL22 * dyL22;
                if (scoreL22 < bestScoreL22[0]) {
                    bestScoreL22[0] = scoreL22;
                    bestL22[0] = n;
                }
            }
            if (!n.collapsed)
                for (Node c : n.children)
                    hitScanL22(c, mx, my, bestL22,
                            bestScoreL22);
        }

        private void handleTap(float sx, float sy) {
            float mx = (sx - tx) / scale, my = (sy - ty) / scale;
            Node n = hit(root, mx, my);
            if (n == null) return;
            float knobX = dp(n.x + n.w) - dp(15);
            // Landscape22: the fold knob is an 18dp circle
            // whose hit zone was 27 content-dp wide --
            // ~17 screen-dp at the 0.62 fit scale. Widen
            // toward a 44dp screen target, capped at the
            // 30dp knob reserve so it cannot swallow the
            // whole node body on narrow nodes.
            float knobHalfL22 = Math.min(dp(30),
                    Math.max(dp(12), dp(22) / scale));
            if (!n.children.isEmpty()
                    && mx >= knobX - knobHalfL22
                    && !n.rootNode) {
                n.collapsed = !n.collapsed;
                relayout(true);
                return;
            }
            if (n.line > 0) onTap.tap(n);
            else if (!n.children.isEmpty() && !"root".equals(n.kind)) {
                n.collapsed = !n.collapsed;
                relayout(true);
            }
        }

        @Override public boolean performClick() { return super.performClick(); }
        @Override public boolean onTouchEvent(MotionEvent e) {
            scaler.onTouchEvent(e);
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                cancelFling();
            }
            if (!scaler.isInProgress()) gestures.onTouchEvent(e);
            // Node taps arrive via onSingleTapConfirmed
            // (landscape22, see the gesture listener).
            return true;
        }

        @Override protected void onDetachedFromWindow() {
            animate().cancel();
            cancelFling();
            growActive = false;
            removeCallbacks(growTask);
            animT = 1f;
            super.onDetachedFromWindow();
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            // Node measure/place does not depend on the view
            // size (292 hot-path): split-screen drags and
            // keyboard resizes fired this per frame and
            // re-wrapped every node's text each time. Collapse
            // toggles and filter changes call relayout()
            // themselves; a size change only re-clamps pan.
            if (!laidOut) relayout(false);
            if (!fitted) fit(false);
            else if (ow > 0 && oh > 0
                    && (w > h) != (ow > oh)) {
                // Landscape20: rotation / split drag across
                // square kept the old orientation's scale
                // and pan, stranding the root off-fold in
                // the shorter window; re-fit on aspect flip
                // only, so plain drags keep the user's pan.
                fit(false);
            } else {
                clampPan();
                invalidate();
            }
        }

        private void setTextPaint(float sizePx, boolean bold,
                int color) {
            boolean metrics302 = !drawnValid
                    || sizePx != drawnTextSize || bold != drawnBold;
            if (!drawnValid || sizePx != drawnTextSize) {
                textPaint.setTextSize(sizePx);
                drawnTextSize = sizePx;
            }
            if (!drawnValid || bold != drawnBold) {
                textPaint.setTypeface(bold
                        ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                drawnBold = bold;
            }
            if (metrics302) {
                drawnAscent302 = textPaint.ascent();
                drawnDescent302 = textPaint.descent();
            }
            if (!drawnValid || color != drawnTextColor) {
                textPaint.setColor(color);
                drawnTextColor = color;
            }
            drawnValid = true;
        }

        private void setSubPaint(int color) {
            if (!drawnSubSize) {
                subPaint.setTextSize(dp(10.5f));
                drawnSubSize = true;
                drawnSubColor = color;
                subPaint.setColor(color);
            } else if (color != drawnSubColor) {
                subPaint.setColor(color);
                drawnSubColor = color;
            }
        }

        private int accent(Node n) {
            // Slot precomputed on the node (288); palette
            // fields still read live per draw.
            switch (n.accentSlot) {
                case 0: return Ui.BLUE_DARK;
                case 1: return Ui.GREEN;
                case 2: return Ui.YELLOW;
                case 3: return Ui.RED;
                case 4: return Ui.BLUE;
                case 5: return Ui.MUTED;
                default: return Ui.TEXT;
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.save();
            canvas.translate(tx, ty);
            canvas.scale(scale, scale);
            // Visible window in content coords for culling
            // long maps, converted to dp once (293 hot-path):
            // visible() used to dp()-multiply every node's
            // x/y/w/h on every pan/zoom frame.
            float vx0 = -tx / scale / density;
            float vy0 = -ty / scale / density;
            float vx1 = vx0 + getWidth() / scale / density;
            float vy1 = vy0 + getHeight() / scale / density;
            drawCurves(canvas, root, vx0, vy0, vx1, vy1);
            drawNode(canvas, root, vx0, vy0, vx1, vy1);
            canvas.restore();
        }

        // Bounds are in dp (see onDraw); cull margin is 80dp.
        private boolean visible(Node n, float vx0, float vy0,
                float vx1, float vy1) {
            return n.x + n.w >= vx0 - 80f
                    && n.x <= vx1 + 80f
                    && n.y + n.h / 2 >= vy0 - 80f
                    && n.y - n.h / 2 <= vy1 + 80f;
        }

        // Curve paint state cache (293 hot-path): sibling
        // curves share colour/alpha/width for long runs.
        private int curveColor;
        private int curveAlpha = -1;
        private float curveWidth = -1f;
        // Fill/stroke paint-state cache (304 hot-path
        // batch 7): drawOne re-set fill colour up to 3x
        // and stroke colour/alpha/width up to 2x per
        // visible node per pan/zoom frame (native Paint
        // setters), the same churn curve/text caches
        // already removed. Desired values are compared
        // live each call, so a palette change still
        // lands; fill alpha is never set separately, so
        // colour alone keys it (setColor resets alpha).
        private boolean fillValid304;
        private int fillColor304;
        private boolean strokeValid304;
        private int strokeColor304;
        private int strokeAlpha304;
        private float strokeWidth304;

        private void setFill304(int color) {
            if (!fillValid304 || color != fillColor304) {
                fillValid304 = true;
                fillColor304 = color;
                fill.setColor(color);
            }
        }

        private void setStroke304(int color, int alpha,
                float width) {
            if (!strokeValid304 || color != strokeColor304) {
                strokeColor304 = color;
                stroke.setColor(color);
                // setColor resets alpha; force re-apply.
                strokeAlpha304 = -1;
            }
            if (!strokeValid304 || alpha != strokeAlpha304) {
                strokeAlpha304 = alpha;
                stroke.setAlpha(alpha);
            }
            if (!strokeValid304 || width != strokeWidth304) {
                strokeWidth304 = width;
                stroke.setStrokeWidth(width);
            }
            strokeValid304 = true;
        }

        private void drawCurves(Canvas canvas, Node n,
                float vx0, float vy0, float vx1, float vy1) {
            if (n.collapsed) return;
            // Parent visibility/anchor hoisted (293): both
            // were recomputed for every child, every frame.
            boolean parentVisible = visible(n, vx0, vy0, vx1, vy1);
            float x1 = dp(n.x + n.w), y1 = dp(n.y);
            for (Node c : n.children) {
                if (parentVisible
                        || visible(c, vx0, vy0, vx1, vy1)) {
                    float x2 = dp(c.x), y2 = dp(c.y);
                    float bend = Math.max(dp(30), (x2 - x1) * 0.55f);
                    curvePath.reset();
                    curvePath.moveTo(x1, y1);
                    curvePath.cubicTo(x1 + bend, y1, x2 - bend, y2, x2, y2);
                    int color = accent(c);
                    if (curveAlpha < 0 || color != curveColor) {
                        curveColor = color;
                        curve.setColor(color);
                        // setColor resets alpha to the colour's
                        // own; force the alpha re-apply below.
                        curveAlpha = -1;
                    }
                    int alpha = c.category ? 170 : 220;
                    if (alpha != curveAlpha) {
                        curveAlpha = alpha;
                        curve.setAlpha(alpha);
                    }
                    float width = dp(c.category ? 2f : 2.4f);
                    if (width != curveWidth) {
                        curveWidth = width;
                        curve.setStrokeWidth(width);
                    }
                    canvas.drawPath(curvePath, curve);
                }
                drawCurves(canvas, c, vx0, vy0, vx1, vy1);
            }
        }

        private void drawNode(Canvas canvas, Node n,
                float vx0, float vy0, float vx1, float vy1) {
            if (!(n.rootNode && n.children.isEmpty())
                    && visible(n, vx0, vy0, vx1, vy1)) {
                drawOne(canvas, n);
            }
            if (!n.collapsed)
                for (Node c : n.children) drawNode(canvas, c, vx0, vy0, vx1, vy1);
        }

        private void drawOne(Canvas canvas, Node n) {
            float left = dp(n.x), top = dp(n.y - n.h / 2);
            float right = left + dp(n.w), bottom = top + dp(n.h);
            // Settled animation (animT == 1, grow == 1):
            // save/scale/restore per node per pan frame was
            // pure matrix churn (293 hot-path).
            boolean growing = animT < 1f;
            if (growing) {
                float grow = 0.96f + 0.04f * animT;
                canvas.save();
                canvas.scale(grow, grow,
                        (left + right) / 2, (top + bottom) / 2);
            }
            android.graphics.RectF rect = nodeRect;
            rect.set(left, top, right, bottom);
            boolean rootNode = n.rootNode;
            boolean category = n.category;
            float radius = dp(rootNode ? 14 : 11);
            setFill304(rootNode ? Ui.TEXT : category ? Ui.TRACK : Ui.CARD);
            canvas.drawRoundRect(rect, radius, radius, fill);
            if (!rootNode) {
                setStroke304(category ? Ui.BORDER : accent(n),
                        category ? 255 : 110, dp(1));
                canvas.drawRoundRect(rect, radius, radius, stroke);
            }
            if (!rootNode && !category) {
                setFill304(accent(n));
                android.graphics.RectF bar = barRect;
                bar.set(left, top + dp(8),
                        left + dp(3.5f), bottom - dp(8));
                canvas.drawRoundRect(bar, dp(2), dp(2), fill);
            }
            // Reserve exactly: right pad + knob + line-number width.
            // The old fixed 44dp reserve let long labels run under
            // the line number (Yue screenshot).
            boolean hasKnob = !n.children.isEmpty() && !rootNode;
            String lineText = n.lineText();
            float lineTextW = n.lineTextW > 0 ? n.lineTextW
                    : lineText.isEmpty() ? 0
                    : subPaint.measureText(lineText);
            float textX = left + dp(rootNode || category ? 14 : 12);
            // (Dead maxLabelW/maxSubW/lineW/knobReserve locals
            // removed, 287: computed per node per frame,
            // never read.)
            setTextPaint(dp(rootNode ? 16 : category ? 14 : 13.5f),
                    rootNode || category || n.classNode,
                    rootNode ? (Ui.dark ? 0xFF171815 : 0xFFF7F7F5)
                            : Ui.TEXT);
            float cursorY = top + dp(14)
                    - (drawnAscent302 + drawnDescent302) / 2;
            for (String line : n.labelLines) {
                canvas.drawText(line, textX, cursorY, textPaint);
                cursorY += dp(19);
            }
            if (!n.subLines.isEmpty()) {
                setSubPaint(Ui.MUTED);
                cursorY += dp(1);
                for (String line : n.subLines) {
                    canvas.drawText(line, textX, cursorY, subPaint);
                    cursorY += dp(15);
                }
            }
            if (!lineText.isEmpty()) {
                setSubPaint(Ui.FAINT);
                float sw = lineTextW;
                float subBase = bottom - dp(8);
                float lineRight = right - dp(12) - (hasKnob ? dp(30) : 0);
                canvas.drawText(lineText, lineRight - sw, subBase, subPaint);
            }
            if (hasKnob) {
                float cx = right - dp(15), cy = dp(n.y);
                setFill304(Ui.TRACK);
                canvas.drawCircle(cx, cy, dp(9), fill);
                setStroke304(Ui.BORDER, 255, dp(1));
                canvas.drawCircle(cx, cy, dp(9), stroke);
                setTextPaint(dp(13), true, Ui.MUTED);
                String sign = n.collapsed ? "+" : "−";
                float sw = n.collapsed ? plusW : minusW;
                float sb = cy
                        - (drawnDescent302 + drawnAscent302) / 2;
                canvas.drawText(sign, cx - sw / 2, sb, textPaint);
            }
            if (growing) canvas.restore();
        }

        private String ellipsize(String s, Paint p, float maxW) {
            if (p.measureText(s) <= maxW) return s;
            String t = s;
            while (t.length() > 1 && p.measureText(t + "…") > maxW)
                t = t.substring(0, t.length() - 1);
            return t + "…";
        }
    }
    @Override
    protected void onResume() {
        super.onResume();
        Ui.recreateIfThemeStale(this);
    }
}
