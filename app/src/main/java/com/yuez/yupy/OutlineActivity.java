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
        int line;
        int indent;
        boolean collapsed;
        final List<Node> children = new ArrayList<>();
        float x, y, w, h;
        Node(String label, String kind, int line, int indent) {
            this.label = label; this.kind = kind;
            this.line = line; this.indent = indent;
        }
    }

    private MindMapView map;
    private Node root;
    private final List<Node> categories = new ArrayList<>();
    private int counts;
    private int totalLines;
    private String filter = "全部";

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Ui.applyTheme(this);
        String name = getIntent().getStringExtra("name");
        if (name == null || name.isEmpty()) name = "代码大纲";
        String code = "";
        String path = getIntent().getStringExtra("codePath");
        try {
            if (path != null) code = Io.read(new File(path));
        } catch (Exception ignored) {}
        root = buildTree(name, code);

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
            toggle.setText(anyOpen ? "展开" : "折叠");
            map.relayout(true);
            map.fit(true);
        });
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
        statsView.setSingleLine(true);
        statsView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        legendBox.addView(statsView);
        page.addView(legendBox);

        // Category filter chips (square slight-round, soft selected).
        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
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
        page.addView(chipScroll);
        page.addView(Ui.divider(this));

        FrameLayout host = new FrameLayout(this);
        map = new MindMapView(this, root, node -> {
            if (node.line > 0) {
                Intent data = new Intent();
                data.putExtra("line", node.line);
                setResult(RESULT_OK, data);
                finish();
            }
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
        Ui.safeBottom(page);
        setContentView(page);
        Ui.enterChildren(page, 4);
    }

    private void applyFilter() {
        root.children.clear();
        for (Node c : categories)
            if ("全部".equals(filter) || c.label.equals(filter))
                root.children.add(c);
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
            "^(\\s*)class\\s+([\\p{L}_][\\p{L}\\p{N}_]*)\\s*(?:\\((.*)\\))?\\s*:");
    private static final Pattern FN = Pattern.compile(
            "^(\\s*)(async\\s+)?def\\s+([\\p{L}_][\\p{L}\\p{N}_]*)\\s*\\((.*)\\)\\s*(?:->\\s*([^:]+))?:");
    private static final Pattern IMP = Pattern.compile(
            "^\\s*(?:from\\s+([\\w.]+)\\s+import\\s+(.+)|import\\s+(.+))$");
    private static final Pattern ASSIGN = Pattern.compile(
            "^(\\s*)([\\p{L}_][\\p{L}\\p{N}_]*(?:\\s*,\\s*[\\p{L}_][\\p{L}\\p{N}_]*)*)"
                    + "\\s*(?::\\s*([^=]+?))?\\s*=(?!=)\\s*(.*)$");
    private static final Pattern ANN_ONLY = Pattern.compile(
            "^(\\s*)([\\p{L}_][\\p{L}\\p{N}_]*)\\s*:\\s*([^=]+)$");
    private static final Pattern TODO = Pattern.compile(
            "(TODO|FIXME|XXX|HACK)\\b[:：]?\\s*(.*)");

    /** One logical line: physical lines joined while brackets are
     *  unbalanced or the line ends with a backslash. */
    private static final class Logical {
        final int startLine;
        final String masked;
        Logical(int s, String m) { startLine = s; masked = m; }
    }

    private static List<Logical> logicalLines(String[] masked) {
        List<Logical> out = new ArrayList<>();
        int i = 0;
        while (i < masked.length) {
            StringBuilder sb = new StringBuilder(masked[i]);
            int start = i;
            int depth = bracketDepth(masked[i]);
            while ((depth > 0 || sb.toString().trim().endsWith("\\"))
                    && i + 1 < masked.length && i - start < 12) {
                i++;
                String t = masked[i].trim();
                if (sb.toString().trim().endsWith("\\"))
                    sb.setLength(sb.lastIndexOf("\\"));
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
        totalLines = code.isEmpty() ? 0 : rawLines.length;
        List<Logical> lines = logicalLines(masked.split("\n", -1));
        List<Node> stack = new ArrayList<>();
        List<String> pendingDecos = new ArrayList<>();
        int decoIndent = -1;
        for (Logical ll : lines) {
            String line = ll.masked;
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            int indent = indentOf(line);
            // Decorators attach to the next class/def at same indent.
            if (trimmed.startsWith("@")) {
                if (decoIndent != indent) { pendingDecos.clear(); decoIndent = indent; }
                pendingDecos.add(shorten(trimmed, 34));
                continue;
            }
            Matcher cm = CLS.matcher(line);
            Matcher fm = FN.matcher(line);
            boolean isClass = cm.find();
            boolean isFn = !isClass && fm.find();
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
                stack.add(node);
                counts++;
                continue;
            }
            pendingDecos.clear();
            Matcher im = IMP.matcher(trimmed);
            if (im.find()) {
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
                entry.children.add(new Node("if __name__ == \"__main__\"",
                        "entry", ll.startLine, 0));
                stack.clear();
                counts++;
                continue;
            }
            if (indent == 0 && (trimmed.startsWith("for ")
                    || trimmed.startsWith("while ")
                    || trimmed.startsWith("try:")
                    || trimmed.startsWith("with "))) {
                entry.children.add(new Node(shorten(trimmed, 40),
                        "entry", ll.startLine, 0));
                stack.clear();
                counts++;
                continue;
            }
            Matcher anm = ANN_ONLY.matcher(line);
            if (anm.find() && !isKeyword(anm.group(2))) {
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
            Matcher am = ASSIGN.matcher(line);
            if (am.find() && !trimmed.startsWith("return")) {
                while (!stack.isEmpty()
                        && stack.get(stack.size() - 1).indent >= indent)
                    stack.remove(stack.size() - 1);
                Node parent = stack.isEmpty() ? null : stack.get(stack.size() - 1);
                boolean inClass = parent != null && "class".equals(parent.kind);
                if (indent == 0 || inClass) {
                    String targets = am.group(2).replaceAll("\\s+", "");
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
                if (trimmed.matches("[\\p{L}_][\\w.]*(\\(.*\\))")
                        && !trimmed.startsWith("print(")) {
                    entry.children.add(new Node(shorten(trimmed, 40),
                            "entry", ll.startLine, 0));
                    counts++;
                }
            }
        }
        // TODO/FIXME from raw comments (masked text has none).
        for (int i = 0; i < rawLines.length; i++) {
            String raw = rawLines[i];
            int hash = raw.indexOf('#');
            if (hash < 0) continue;
            Matcher tm = TODO.matcher(raw.substring(hash + 1).trim());
            if (tm.find()) {
                String label = tm.group(1)
                        + (tm.group(2).trim().isEmpty() ? ""
                                : " " + shorten(tm.group(2).trim(), 30));
                todos.children.add(new Node(label, "todo", i + 1, 0));
                counts++;
            }
        }
        for (Node c : new Node[]{imports, vars, classes, funcs, entry, todos}) {
            if (!c.children.isEmpty()) {
                categories.add(c);
                rootNode.children.add(c);
            }
        }
        return rootNode;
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
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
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
        private final float density;
        private float scale = 1f, tx, ty;
        private float contentW, contentH;
        private boolean fitted;
        private final GestureDetector gestures;
        private final ScaleGestureDetector scaler;
        private float animT = 1f;
        private final List<Float> colX = new ArrayList<>();

        MindMapView(Context c, Node root, OnNodeTap onTap) {
            super(c);
            this.root = root;
            this.onTap = onTap;
            density = c.getResources().getDisplayMetrics().density;
            setBackgroundColor(Ui.BG);
            setContentDescription("代码大纲思维导图，拖动平移，双指缩放，点节点跳转");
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
            float margin = dp(80);
            tx = Math.max(margin - cw, Math.min(getWidth() - margin, tx));
            ty = Math.max(margin - ch, Math.min(getHeight() - margin, ty));
        }

        void relayout(boolean animate) {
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
                final long start = System.currentTimeMillis();
                post(new Runnable() {
                    @Override public void run() {
                        float t = Math.min(1f,
                                (System.currentTimeMillis() - start) / 240f);
                        animT = 1f - (1f - t) * (1f - t);
                        invalidate();
                        if (t < 1f) post(this);
                    }
                });
            }
            invalidate();
        }

        private void columnWidths(Node n, int depth, List<Float> colW) {
            while (colW.size() <= depth) colW.add(0f);
            colW.set(depth, Math.max(colW.get(depth), n.w));
            if (!n.collapsed)
                for (Node c : n.children) columnWidths(c, depth + 1, colW);
        }

        private void measure(Node n) {
            boolean rootNode = "root".equals(n.kind);
            boolean category = "category".equals(n.kind);
            textPaint.setTextSize(dp(rootNode ? 16 : category ? 14 : 13.5f));
            textPaint.setTypeface(rootNode || category || "class".equals(n.kind)
                    ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            float labelW = textPaint.measureText(n.label) / density;
            subPaint.setTextSize(dp(10.5f));
            float subW = n.sub.isEmpty() ? 0
                    : subPaint.measureText(n.sub) / density;
            float lineW = 0;
            if (n.line > 0)
                lineW = subPaint.measureText("第 " + n.line + " 行") / density + 10;
            float knobW = (!n.children.isEmpty() && !rootNode) ? 30 : 0;
            // Line number shares the sub row only; reserving it on
            // the label row too truncated long signatures early.
            float content = Math.max(labelW,
                    subW + (n.sub.isEmpty() ? lineW : lineW));
            float need = Math.max(labelW + knobW,
                    (n.sub.isEmpty() ? labelW + lineW : subW + lineW)
                            + knobW);
            n.w = Math.min(360, Math.max(rootNode ? 110 : 76,
                    Math.max(content, need) + 26));
            n.h = rootNode ? 46 : n.sub.isEmpty() ? 38 : 52;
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
                tx = dp(16);
                ty = Math.max(dp(16), (getHeight() - dp(contentH) * scale) / 2);
            } else {
                // Long map: start readable, centred on the root,
                // instead of shrinking everything to unreadable.
                // 「适配」 still shows the whole map.
                scale = 0.62f;
                tx = dp(16);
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
            tx = dp(16);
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
            final float[] v = {vx, vy};
            post(new Runnable() {
                @Override public void run() {
                    tx += v[0] / 60f; ty += v[1] / 60f;
                    clampPan();
                    v[0] *= 0.92f; v[1] *= 0.92f;
                    invalidate();
                    if (Math.abs(v[0]) > 30 || Math.abs(v[1]) > 30) post(this);
                }
            });
        }

        private Node hit(Node n, float mx, float my) {
            float left = dp(n.x), top = dp(n.y - n.h / 2);
            if (mx >= left && mx <= left + dp(n.w)
                    && my >= top && my <= top + dp(n.h)) return n;
            if (!n.collapsed)
                for (Node c : n.children) {
                    Node hit = hit(c, mx, my);
                    if (hit != null) return hit;
                }
            return null;
        }

        private void handleTap(float sx, float sy) {
            float mx = (sx - tx) / scale, my = (sy - ty) / scale;
            Node n = hit(root, mx, my);
            if (n == null) return;
            float knobX = dp(n.x + n.w) - dp(15);
            if (!n.children.isEmpty() && mx >= knobX - dp(12)
                    && !"root".equals(n.kind)) {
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

        private float downX, downY;
        private long downAt;
        @Override public boolean onTouchEvent(MotionEvent e) {
            scaler.onTouchEvent(e);
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                downX = e.getX(); downY = e.getY();
                downAt = e.getEventTime();
            }
            if (!scaler.isInProgress()) gestures.onTouchEvent(e);
            if (e.getActionMasked() == MotionEvent.ACTION_UP
                    && e.getEventTime() - downAt < 350
                    && Math.hypot(e.getX() - downX, e.getY() - downY) < dp(12)) {
                handleTap(e.getX(), e.getY());
            }
            return true;
        }

        @Override protected void onDetachedFromWindow() {
            animate().cancel();
            animT = 1f;
            super.onDetachedFromWindow();
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            relayout(false);
            if (!fitted) fit(false);
        }

        private int accent(Node n) {
            switch (n.kind) {
                case "class": return Ui.BLUE_DARK;
                case "import": return Ui.GREEN;
                case "var": return Ui.YELLOW;
                case "entry": return Ui.RED;
                case "todo": return Ui.RED;
                case "category": return Ui.MUTED;
                default: return Ui.TEXT;
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.save();
            canvas.translate(tx, ty);
            canvas.scale(scale, scale);
            // Visible window in content coords for culling long maps.
            float vx0 = -tx / scale, vy0 = -ty / scale;
            float vx1 = vx0 + getWidth() / scale;
            float vy1 = vy0 + getHeight() / scale;
            drawCurves(canvas, root, vx0, vy0, vx1, vy1);
            drawNode(canvas, root, vx0, vy0, vx1, vy1);
            canvas.restore();
        }

        private boolean visible(Node n, float vx0, float vy0,
                float vx1, float vy1) {
            return dp(n.x + n.w) >= vx0 - dp(80) && dp(n.x) <= vx1 + dp(80)
                    && dp(n.y + n.h / 2) >= vy0 - dp(80)
                    && dp(n.y - n.h / 2) <= vy1 + dp(80);
        }

        private void drawCurves(Canvas canvas, Node n,
                float vx0, float vy0, float vx1, float vy1) {
            if (n.collapsed) return;
            for (Node c : n.children) {
                if (visible(n, vx0, vy0, vx1, vy1)
                        || visible(c, vx0, vy0, vx1, vy1)) {
                    float x1 = dp(n.x + n.w), y1 = dp(n.y);
                    float x2 = dp(c.x), y2 = dp(c.y);
                    float bend = Math.max(dp(30), (x2 - x1) * 0.55f);
                    curvePath.reset();
                    curvePath.moveTo(x1, y1);
                    curvePath.cubicTo(x1 + bend, y1, x2 - bend, y2, x2, y2);
                    curve.setColor(accent(c));
                    curve.setAlpha("category".equals(c.kind) ? 90 : 150);
                    curve.setStrokeWidth(dp("category".equals(c.kind) ? 1.4f : 2f));
                    canvas.drawPath(curvePath, curve);
                }
                drawCurves(canvas, c, vx0, vy0, vx1, vy1);
            }
        }

        private void drawNode(Canvas canvas, Node n,
                float vx0, float vy0, float vx1, float vy1) {
            if (!("root".equals(n.kind) && n.children.isEmpty())
                    && visible(n, vx0, vy0, vx1, vy1)) {
                drawOne(canvas, n);
            }
            if (!n.collapsed)
                for (Node c : n.children) drawNode(canvas, c, vx0, vy0, vx1, vy1);
        }

        private void drawOne(Canvas canvas, Node n) {
            float left = dp(n.x), top = dp(n.y - n.h / 2);
            float right = left + dp(n.w), bottom = top + dp(n.h);
            float grow = 0.96f + 0.04f * animT;
            canvas.save();
            canvas.scale(grow, grow, (left + right) / 2, (top + bottom) / 2);
            RectF rect = new RectF(left, top, right, bottom);
            float radius = dp("root".equals(n.kind) ? 14 : 11);
            boolean rootNode = "root".equals(n.kind);
            boolean category = "category".equals(n.kind);
            fill.setColor(rootNode ? Ui.TEXT : category ? Ui.TRACK : Ui.CARD);
            canvas.drawRoundRect(rect, radius, radius, fill);
            if (!rootNode) {
                stroke.setColor(category ? Ui.BORDER : accent(n));
                stroke.setAlpha(category ? 255 : 110);
                stroke.setStrokeWidth(dp(1));
                canvas.drawRoundRect(rect, radius, radius, stroke);
            }
            if (!rootNode && !category) {
                fill.setColor(accent(n));
                RectF bar = new RectF(left, top + dp(8),
                        left + dp(3.5f), bottom - dp(8));
                canvas.drawRoundRect(bar, dp(2), dp(2), fill);
            }
            // Reserve exactly: right pad + knob + line-number width.
            // The old fixed 44dp reserve let long labels run under
            // the line number (Yue screenshot).
            boolean hasKnob = !n.children.isEmpty() && !rootNode;
            subPaint.setTextSize(dp(10.5f));
            String lineText = n.line > 0 ? "第 " + n.line + " 行" : "";
            float lineW = lineText.isEmpty() ? 0
                    : subPaint.measureText(lineText) + dp(10);
            float knobReserve = dp(12) + (hasKnob ? dp(30) : 0);
            float textX = left + dp(rootNode || category ? 14 : 12);
            float maxLabelW = Math.max(dp(30),
                    dp(n.w) - (textX - left) - knobReserve
                            - (n.sub.isEmpty() ? lineW : 0));
            float maxSubW = Math.max(dp(30),
                    dp(n.w) - (textX - left) - knobReserve - lineW);
            textPaint.setTextSize(dp(rootNode ? 16 : category ? 14 : 13.5f));
            textPaint.setTypeface(rootNode || category || "class".equals(n.kind)
                    ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            textPaint.setColor(rootNode
                    ? (Ui.dark ? 0xFF171815 : 0xFFF7F7F5) : Ui.TEXT);
            float labelBase = n.sub.isEmpty()
                    ? dp(n.y) - (textPaint.descent() + textPaint.ascent()) / 2
                    : dp(n.y) - dp(4);
            canvas.drawText(ellipsize(n.label, textPaint, maxLabelW),
                    textX, labelBase, textPaint);
            if (!n.sub.isEmpty()) {
                subPaint.setColor(Ui.MUTED);
                canvas.drawText(ellipsize(n.sub, subPaint, maxSubW),
                        textX, dp(n.y) + dp(14), subPaint);
            }
            if (!lineText.isEmpty()) {
                subPaint.setColor(Ui.FAINT);
                float sw = subPaint.measureText(lineText);
                float subBase = n.sub.isEmpty()
                        ? dp(n.y)
                        - (subPaint.descent() + subPaint.ascent()) / 2
                        : dp(n.y) + dp(14);
                float lineRight = right - dp(12) - (hasKnob ? dp(30) : 0);
                canvas.drawText(lineText, lineRight - sw, subBase, subPaint);
            }
            if (hasKnob) {
                float cx = right - dp(15), cy = dp(n.y);
                fill.setColor(Ui.TRACK);
                canvas.drawCircle(cx, cy, dp(9), fill);
                stroke.setColor(Ui.BORDER);
                stroke.setAlpha(255);
                stroke.setStrokeWidth(dp(1));
                canvas.drawCircle(cx, cy, dp(9), stroke);
                textPaint.setTextSize(dp(13));
                textPaint.setTypeface(Typeface.DEFAULT_BOLD);
                textPaint.setColor(Ui.MUTED);
                String sign = n.collapsed ? "+" : "−";
                float sw = textPaint.measureText(sign);
                float sb = cy - (textPaint.descent() + textPaint.ascent()) / 2;
                canvas.drawText(sign, cx - sw / 2, sb, textPaint);
            }
            canvas.restore();
        }

        private String ellipsize(String s, Paint p, float maxW) {
            if (p.measureText(s) <= maxW) return s;
            String t = s;
            while (t.length() > 1 && p.measureText(t + "…") > maxW)
                t = t.substring(0, t.length() - 1);
            return t + "…";
        }
    }
}
