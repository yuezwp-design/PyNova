package com.yuez.yupy;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 学习：章节列表（搜索 + 标签栏 + 进度）+ 章节页（标签栏定位 +
 *  讲解/示例/练习/答案 + 每章独立会话的 AI 分析）。 */
public class LearnActivity extends Activity {
    private LinearLayout root;
    private SharedPreferences prefs;
    private int current = -1;
    private String filter = "全部";
    private String query = "";
    private boolean searchOpen = false;
    private boolean answersShown = false;
    private ScrollView chapterScroll;
    private final List<View> anchors = new ArrayList<>();
    private final List<TextView> tabViews = new ArrayList<>();
    private int activeTab = 0;
    // Search typing used to rebuild the whole chapter list (with
    // entrance animation) on every keystroke (perf audit P2-8):
    // debounce 120ms and refresh without animation instead.
    private final Handler searchHandler =
            new Handler(Looper.getMainLooper());
    private final Runnable searchRefresh =
            () -> refreshChapterList(false);
    // Tag counts are static LearnData; counting them was
    // O(tags x chapters x tags) on every list rebuild.
    private static java.util.Map<String, Integer> tagCounts;
    // Ordered tag set, same static data (302): showList
    // rebuilt the LinkedHashSet from every chapter's tags
    // on every list rebuild while only the counts were
    // cached. Built together with tagCounts below.
    private static List<String> allTags302;
    // Lowercased search fields per chapter, built once:
    // matches() used to toLowerCase title/sub/intro and
    // every section heading of every chapter on each
    // debounced search keystroke.
    private static String[][] searchIndex;

    private static String[] searchFields(int i) {
        if (searchIndex == null) {
            searchIndex = new String[LearnData.CHAPTERS.length][];
            for (int c = 0; c < LearnData.CHAPTERS.length; c++) {
                LearnData.Chapter ch = LearnData.CHAPTERS[c];
                java.util.List<String> fields = new ArrayList<>();
                fields.add(lower(ch.title));
                fields.add(lower(ch.sub));
                fields.add(lower(ch.intro));
                for (String[] sec : ch.sections) fields.add(lower(sec[0]));
                for (String[] sec : LearnData.EXTRA_SECTIONS[c]) {
                    fields.add(lower(sec[0]));
                }
                // vc375: search only covered titles/headings --
                // a word taught in the body (爬虫, 闭包...) found
                // nothing. Index body + example code + exercises
                // once here; the per-keystroke scan stays a
                // contains() over pre-lowered fields.
                for (String[] sec : ch.sections) {
                    if (sec.length > 1) fields.add(lower(sec[1]));
                    if (sec.length > 2) fields.add(lower(sec[2]));
                }
                for (String[] sec : LearnData.EXTRA_SECTIONS[c]) {
                    if (sec.length > 1) fields.add(lower(sec[1]));
                    if (sec.length > 2) fields.add(lower(sec[2]));
                }
                for (String[] ex : ch.examples) {
                    fields.add(lower(ex[0]));
                    if (ex.length > 1) fields.add(lower(ex[1]));
                }
                fields.add(lower(ch.exercises));
                fields.add(lower(ch.more));
                searchIndex[c] = fields.toArray(new String[0]);
            }
        }
        return searchIndex[i];
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        prefs = getSharedPreferences("yupy_learn", MODE_PRIVATE);
        root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        // Top/tab bars align with the capped reading column
        // on tablet/landscape instead of starting at the
        // screen edge far from the content. Very wide
        // tablets widen to 960dp like Examples: the chapter
        // list is two-column there and stayed cramped in a
        // 760dp column on a 1280dp screen (289 audit).
        Ui.applySidePad(root,
                () -> Ui.capForWidth(this, 760, 960));
        Ui.safeBottom(root);
        setContentView(root);
        showList();
    }

    @Override
    protected void onDestroy() {
        searchHandler.removeCallbacks(searchRefresh);
        super.onDestroy();
    }

    private Set<String> doneSet() {
        return new HashSet<>(prefs.getStringSet("done", new HashSet<>()));
    }

    private boolean isDone(int i) {
        return doneSet().contains(String.valueOf(i));
    }

    private void setDone(int i, boolean done) {
        Set<String> set = doneSet();
        if (done) set.add(String.valueOf(i));
        else set.remove(String.valueOf(i));
        prefs.edit().putStringSet("done", set).apply();
    }

    private ScrollView scrollWith(LinearLayout content) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        content.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 28));
        // Chapter list is two-column and widens to 960dp on
        // very wide tablets, but chapter prose at 960dp is
        // one unreadable long line: reading stays at the
        // 760dp measure, centred inside the wider root
        // (vc292 landscape audit).
        scroll.addView(Ui.centered(this, content,
                () -> current >= 0 ? 760
                        : Ui.capForWidth(this, 760, 960)));
        return scroll;
    }

    private int tagColor(String tag) {
        switch (tag) {
            case "重点": return Ui.RED;
            case "难点": return Ui.BLUE_DARK;
            case "实战": return Ui.GREEN;
            case "项目": return Ui.TEXT;
            case "进阶": return Ui.GREEN;
            default: return Ui.BLUE_DARK;
        }
    }

    private int tagSoft(String tag) {
        switch (tag) {
            case "重点": return Ui.TRACK;
            case "难点": return Ui.TRACK;
            case "实战": return Ui.TRACK;
            case "项目": return Ui.TRACK;
            case "进阶": return Ui.TRACK;
            default: return Ui.BLUE_SOFT;
        }
    }

    private TextView tagCapsule(String tag) {
        TextView t = Ui.text(this, tag, 11, tagColor(tag), true);
        t.setGravity(Gravity.CENTER);
        // Single-line ellipsise (landscape14): in a narrow
        // split pane the capsule text wrapped into a tall
        // narrow pill and pushed the row height up.
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // Landscape22: a capsule squeezed by a narrow
        // cell / large font ellipsised with no full text
        // anywhere; carry it in the description.
        t.setContentDescription(tag);
        t.setBackground(Ui.bg(tagSoft(tag), Ui.R_SELECT, this));
        t.setPadding(Ui.dp(this, 12), Ui.dp(this, 5), Ui.dp(this, 12), Ui.dp(this, 5));
        return t;
    }

    private LinearLayout tagRow(String[] tags) {
        LinearLayout row = Ui.row(this);
        for (String tag : tags) {
            TextView c = tagCapsule(tag);
            LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.setMarginEnd(Ui.dp(this, 6));
            row.addView(c, p);
        }
        return row;
    }

    /** Sticky horizontal tab bar under the top bar. */
    private View tabBar(List<String> labels, List<String> values, String active,
                        java.util.function.Consumer<String> onPick) {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        Ui.hFade(hs);
        hs.setBackgroundColor(Ui.CARD);
        // Centre tabs when they fit the wide cap
        // (landscape14); narrow panes still scroll.
        hs.setFillViewport(true);
        LinearLayout bar = Ui.row(this);
        bar.setGravity(Gravity.CENTER);
        bar.setPaddingRelative(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        for (int i = 0; i < labels.size(); i++) {
            final String value = values.get(i);
            TextView chip = Ui.chip(this, labels.get(i), value.equals(active));
            LinearLayout.LayoutParams cp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.setMarginEnd(Ui.dp(this, 8));
            chip.setOnClickListener(v -> onPick.accept(value));
            bar.addView(chip, cp);
        }
        hs.addView(bar);
        return hs;
    }

    private int firstUndone() {
        return firstUndone(doneSet());
    }

    private int firstUndone(Set<String> done) {
        return firstUndone(doneFlags(done));
    }

    private int firstUndone(boolean[] done) {
        for (int i = 0; i < done.length; i++) {
            if (!done[i]) return i;
        }
        return -1;
    }

    // Done set as flags (295 hot-path): list rebuilds
    // asked done.contains(String.valueOf(i)) per chapter
    // in firstUndone, matches() and the row builder --
    // a fresh String + hash lookup per chapter per
    // debounced search keystroke. Parsing the stored
    // indices once is exact (non-numeric / out-of-range
    // entries never matched a chapter anyway).
    private static boolean[] doneFlags(Set<String> done) {
        boolean[] flags =
                new boolean[LearnData.CHAPTERS.length];
        for (String s : done) {
            try {
                int i = Integer.parseInt(s);
                if (i >= 0 && i < flags.length) flags[i] = true;
            } catch (NumberFormatException ignored) { }
        }
        return flags;
    }

    private static int countDone374(boolean[] flags) {
        int n = 0;
        for (boolean f : flags) if (f) n++;
        return n;
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }

    private boolean matches(int i, boolean[] done, String q) {
        boolean learned = done[i];
        if ("未学".equals(filter) && learned) return false;
        if ("已学".equals(filter) && !learned) return false;
        if (!"全部".equals(filter) && !"未学".equals(filter) && !"已学".equals(filter)) {
            boolean hit = false;
            for (String t : LearnData.TAGS[i]) if (t.equals(filter)) hit = true;
            if (!hit) return false;
        }
        if (q.isEmpty()) return true;
        for (String field : searchFields(i)) {
            if (field.contains(q)) return true;
        }
        return false;
    }

    private void showList() {
        current = -1;
        root.removeAllViews();
        // One SP copy for the whole rebuild (295): the
        // count and firstUndone() each copied the set.
        Set<String> doneOnce = doneSet();
        // vc374: stale/non-numeric entries inflated the count
        // past the chapter total (已学 99/13, 未学 -86).
        final int done = countDone374(doneFlags(doneOnce));
        int total = LearnData.CHAPTERS.length;

        LinearLayout bar = Ui.topBar(this, "学习",
                "已学 " + done + "/" + total + " 章", true);
        // Landscape18: the toggle kept the search glyph and
        // description while search was open, so closing it
        // was undiscoverable.
        ImageView searchBtn = Ui.iconBtn(this,
                searchOpen ? R.drawable.ic_close : R.drawable.ic_search,
                searchOpen ? "关闭搜索" : "搜索章节");
        searchBtn.setOnClickListener(v -> {
            searchOpen = !searchOpen;
            if (!searchOpen) query = "";
            showList();
        });
        bar.addView(searchBtn);
        int next = firstUndone(doneOnce);
        if (next >= 0) {
            ImageView playBtn = Ui.iconBtn(this, R.drawable.ic_play, "继续学习");
            playBtn.setOnClickListener(v -> showChapter(next));
            bar.addView(playBtn);
        }
        ImageView dotsBtn = Ui.iconBtn(this, R.drawable.ic_dots, "更多");
        dotsBtn.setOnClickListener(v -> {
            List<Ui.MenuItem> items = new ArrayList<>();
            items.add(new Ui.MenuItem(R.drawable.ic_refresh, "重置学习进度",
                    "清空全部已学标记", () -> Ui.showDialog(this, "重置学习进度",
                            "确定清空全部 " + done + " 章的已学标记？", "重置", true, () -> {
                                prefs.edit().remove("done").apply();
                                filter = "全部";
                                showList();
                            })));
            Ui.showMenu(this, v, "学习", items, false);
        });
        bar.addView(dotsBtn);
        root.addView(bar, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        if (searchOpen) {
            LinearLayout searchRow = Ui.row(this);
            searchRow.setBackgroundColor(Ui.CARD);
            searchRow.setPaddingRelative(Ui.dp(this, 16), Ui.dp(this, 2), Ui.dp(this, 8), Ui.dp(this, 8));
            EditText input = Ui.input(this, "搜索章节、知识点，如：循环", query);
            input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
            searchRow.addView(input, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            // Landscape18: clear was only built when a query
            // already existed at page build, so typing the
            // first character never revealed it. Always
            // build it and toggle with the text.
            ImageView clear = Ui.iconBtn(this, R.drawable.ic_close, "清空搜索");
            clear.setVisibility(query.isEmpty()
                    ? View.GONE : View.VISIBLE);
            clear.setOnClickListener(v -> {
                query = "";
                showList();
            });
            searchRow.addView(clear);
            root.addView(searchRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            input.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
                @Override public void afterTextChanged(Editable s) {
                    String v = s.toString();
                    clear.setVisibility(v.isEmpty()
                            ? View.GONE : View.VISIBLE);
                    if (v.equals(query)) return;
                    query = v;
                    searchHandler.removeCallbacks(searchRefresh);
                    searchHandler.postDelayed(searchRefresh, 120);
                }
            });
            input.post(() -> {
                input.requestFocus();
                input.setSelection(input.getText().length());
            });
        }

        // 标签栏：全部/未学/已学 + 章节标签，带计数，吸顶
        List<String> labels = new ArrayList<>();
        List<String> values = new ArrayList<>();
        labels.add("全部 " + total);
        values.add("全部");
        labels.add("未学 " + (total - done));
        values.add("未学");
        labels.add("已学 " + done);
        values.add("已学");
        if (tagCounts == null) {
            tagCounts = new java.util.HashMap<>();
            Set<String> ordered302 = new LinkedHashSet<>();
            for (String[] tags : LearnData.TAGS) {
                for (String t : tags) {
                    ordered302.add(t);
                    Integer c = tagCounts.get(t);
                    tagCounts.put(t, c == null ? 1 : c + 1);
                }
            }
            allTags302 = new ArrayList<>(ordered302);
        }
        for (String tag : allTags302) {
            Integer count = tagCounts.get(tag);
            labels.add(tag + " " + (count == null ? 0 : count));
            values.add(tag);
        }
        root.addView(tabBar(labels, values, filter, value -> {
            filter = value;
            showList();
        }), Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));

        chapterListHost = Ui.col(this);
        lastLearnColumns293 = listColumns360();
        learnListScrollL22 = scrollWith(chapterListHost);
        root.addView(learnListScrollL22,
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        refreshChapterList();
    }

    private LinearLayout chapterListHost;
    private int lastLearnColumns293;
    // Landscape22: column-tier rebuilds lost the chapter
    // list scroll position on split-screen drags.
    private ScrollView learnListScrollL22;

    @Override
    public void onConfigurationChanged(
            android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Rotation flips chapter-list column count in place;
        // chapter reading page stays single-column capped.
        // Only on a real tier flip: keyboard config events
        // rebuilt the list and lost scroll, and crossing
        // 1080dp kept two stretched columns (vc293).
        int colsLearn293 = listColumns360();
        if (colsLearn293 != lastLearnColumns293) {
            lastLearnColumns293 = colsLearn293;
            if (chapterListHost != null && current < 0) {
                int learnYL22 = learnListScrollL22 == null
                        ? 0 : learnListScrollL22.getScrollY();
                refreshChapterList(false);
                if (learnListScrollL22 != null
                        && learnYL22 > 0) {
                    learnListScrollL22.post(() ->
                            learnListScrollL22.scrollTo(
                                    0, learnYL22));
                }
            }
        }
    }

    /** Phone-landscape (600-719dp) chapter rows stretched
     *  one per line across the full width (vc359 landscape
     *  audit); pair them from 600dp, wider tiers keep the
     *  established 2/3 columns. Reading pages stay capped
     *  single-column in scrollWith(). */
    private int listColumns360() {
        int w = getResources().getConfiguration().screenWidthDp;
        return w >= 1080 ? 3 : w >= 600 ? 2 : 1;
    }

    private void refreshChapterList() {
        refreshChapterList(true);
    }

    private void refreshChapterList(boolean animate) {
        if (chapterListHost == null) return;
        LinearLayout list = chapterListHost;
        list.removeAllViews();
        Set<String> doneSet = doneSet();
        boolean[] doneFlags = doneFlags(doneSet);
        int done = countDone374(doneFlags);
        int total = LearnData.CHAPTERS.length;
        int next = firstUndone(doneFlags);

        // Flat progress section with a hairline underneath.
        LinearLayout progress = Ui.col(this);
        progress.setBackground(Ui.flatBg(this));
        progress.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 14));
        LinearLayout prow = Ui.row(this);
        prow.addView(Ui.text(this, "学习进度", 14, Ui.TEXT, true),
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        int percent = total == 0 ? 0 : done * 100 / total;
        prow.addView(Ui.text(this, percent + "%", 14, Ui.BLUE_DARK, true));
        progress.addView(prow);
        LinearLayout barBg = Ui.row(this);
        barBg.setBackground(Ui.bg(Ui.BLUE_SOFT, 999, this));
        View bar = new View(this);
        bar.setBackground(Ui.bg(Ui.BLUE, 999, this));
        float ratio = total == 0 ? 0 : (float) done / total;
        barBg.addView(bar, Ui.lp(0, Ui.dp(this, 8), Math.max(ratio, 0.001f)));
        barBg.addView(Ui.spacer(this, 1, 8), Ui.lp(0, Ui.dp(this, 8), Math.max(1 - ratio, 0.001f)));
        LinearLayout.LayoutParams bp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 8));
        bp.topMargin = Ui.dp(this, 10);
        progress.addView(barBg, bp);
        if (done == total) {
            TextView psub = Ui.text(this, "全部学完，继续刷练习和项目",
                    12, Ui.MUTED, false);
            LinearLayout.LayoutParams psp = Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            psp.topMargin = Ui.dp(this, 6);
            progress.addView(psub, psp);
        }
        if (next >= 0) {
            TextView cont = Ui.button(this,
                    "继续学习 · " + LearnData.CHAPTERS[next].title, true);
            cont.setTextSize(13);
            LinearLayout.LayoutParams cp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.topMargin = Ui.dp(this, 10);
            cont.setOnClickListener(v -> showChapter(next));
            // Tablet: continue button stretched the full
            // 960dp list cap; centre it at 560dp (vc293).
            progress.addView(Ui.capped(this, cont, 560), cp);
        }
        LinearLayout.LayoutParams pp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.bottomMargin = Ui.dp(this, 8);
        list.addView(progress, pp);

        int shown = 0;
        String q = lower(query.trim());
        java.util.List<View> rows = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            if (!matches(i, doneFlags, q)) continue;
            shown++;
            rows.add(chapterRow(i, doneFlags[i]));
        }
        Ui.addRows(list, rows, listColumns360());
        if (shown == 0) {
            list.addView(Ui.emptyState(this, R.drawable.ic_book,
                    query.trim().isEmpty() ? "没有这个标签的章节" : "没有搜到相关章节",
                    query.trim().isEmpty() ? "换个标签看看" : "换个关键词试试"));
        }
        TextView note = Ui.text(this, "讲解与示例为 PyNova 原创编写，章节顺序对齐教材；点任意章节开始学习。",
                12, Ui.FAINT, false);
        note.setGravity(Gravity.CENTER);
        note.setLineSpacing(0, 1.4f);
        LinearLayout.LayoutParams np = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        np.topMargin = Ui.dp(this, 8);
        list.addView(note, np);
        if (animate) Ui.enterChildren(list, 14);
    }

    private View chapterRow(int idx, boolean done) {
        LearnData.Chapter ch = LearnData.CHAPTERS[idx];
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.flatBg(this));
        Ui.addRipple(row, 0);
        row.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        row.setClickable(true);
        Ui.pressable(row);
        // Landscape18: title/sub ellipsise in a narrow
        // two-column cell; the row description carries
        // the full text for accessibility.
        row.setContentDescription(I18n.t(this, ch.title) + I18n.sep(this) + I18n.t(this, ch.sub));
        row.setOnClickListener(v -> showChapter(idx));

        TextView num = Ui.text(this, done ? "✓" : String.valueOf(idx + 1), 14,
                done ? (Ui.dark ? 0xFF14231B
                        : android.graphics.Color.WHITE)
                        : Ui.BLUE_DARK, true);
        num.setGravity(Gravity.CENTER);
        num.setBackground(Ui.bg(done ? Ui.GREEN : Ui.BLUE_SOFT, Ui.R_SELECT, this));
        row.addView(num, Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        row.addView(Ui.spacer(this, 10, 1));

        LinearLayout texts = Ui.col(this);
        TextView t = Ui.text(this, ch.title, 15, Ui.TEXT, true);
        // Landscape20: single-line title ellipsised in a
        // narrow cell with no full-text path but opening
        // the chapter; two lines like Snippets/Pip rows.
        t.setMaxLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(t);
        int sections = ch.sections.length + LearnData.EXTRA_SECTIONS[idx].length;
        TextView sub = Ui.text(this, sections + " 节"
                + (done ? " · 已学 · " : " · ") + ch.sub, 12, Ui.MUTED, false);
        sub.setMaxLines(2);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.dp(this, 2);
        texts.addView(sub, sp);
        LinearLayout tags = tagRow(LearnData.TAGS[idx]);
        LinearLayout.LayoutParams tp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = Ui.dp(this, 6);
        texts.addView(tags, tp);
        row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        ImageView chev = new ImageView(this);
        chev.setImageResource(R.drawable.ic_chevron);
        chev.setColorFilter(Ui.FAINT);
        int cp = Ui.dp(this, 5);
        chev.setPadding(cp, cp, cp, cp);
        row.addView(chev, Ui.lp(Ui.dp(this, 26), Ui.dp(this, 26)));

        // Landscape22: title/sub ellipsise at two lines in
        // a narrow two-column cell and the only way to
        // read them was opening the chapter; long-press a
        // really-truncated row for the full text, like
        // Ui.listRow (tap still opens the chapter).
        row.setLongClickable(true);
        row.setOnLongClickListener(v -> {
            if (!Ui.isTruncated(t) && !Ui.isTruncated(sub)) {
                return false;
            }
            Ui.showInfoDialog(this, ch.title,
                    ch.title + "\n" + sub.getText());
            return true;
        });
        return row;
    }

    private TextView bodyText(String s, float sp, int color) {
        TextView t = Ui.text(this, s, sp, color, false);
        t.setLineSpacing(0, 1.5f);
        return t;
    }

    private View codeBlock(String code, String fileName) {
        LinearLayout box = Ui.col(this);
        box.setBackground(Ui.bg(Ui.TRACK, 10, this));
        box.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        // Landscape16: long code lines were cut at the box
        // edge with scrollbar hidden and no scroll hint.
        Ui.hFade(hs);
        TextView tv = Ui.rawText(this, code, 13, Ui.TEXT, false);
        tv.setTypeface(Ui.typeface(this, true, false));
        tv.setLineSpacing(0, 1.4f);
        tv.setTextIsSelectable(true);
        hs.addView(tv);
        box.addView(hs, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView run = Ui.button(this, "打开到编辑器运行", false);
        run.setTextSize(13);
        run.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        LinearLayout.LayoutParams rp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = Ui.dp(this, 10);
        run.setOnClickListener(v -> openInEditor(fileName, code));
        box.addView(Ui.capped(this, run, 560), rp);
        LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, 8);
        p.bottomMargin = Ui.dp(this, 4);
        box.setLayoutParams(p);
        return box;
    }

    private View textBlock(String body, int bg, int border) {
        LinearLayout box = Ui.col(this);
        box.setBackground(Ui.bg(bg, 10, this));
        box.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        box.addView(bodyText(body, 13, Ui.MUTED));
        LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.bottomMargin = Ui.dp(this, 4);
        box.setLayoutParams(p);
        return box;
    }

    private void openInEditor(String name, String code) {
        Intent data = new Intent();
        data.putExtra("name", name);
        data.putExtra("code", code);
        setResult(RESULT_OK, data);
        finish();
    }

    /**
     * AI 分析本章：每章自动创建并复用自己的会话，不进主会话。
     * 本章全部内容（讲解/示例/练习/答案/更多）以附件文件形式
     * 输入，气泡里只留问题；模型上下文里是完整内容。
     */
    private void askAiChapter(int idx, LearnData.Chapter ch, List<String[]> sections) {
        StringBuilder file = new StringBuilder();
        file.append("# ").append(ch.title).append("\n")
                .append(ch.sub).append("\n\n").append(ch.intro).append("\n");
        String[] tags = LearnData.TAGS[idx];
        if (tags != null && tags.length > 0) {
            file.append("\n标签：");
            for (String tag : tags) file.append(tag).append(" ");
            file.append("\n");
        }
        file.append("\n## 知识点讲解\n");
        int n = 0;
        for (String[] sec : sections) {
            n++;
            file.append("\n### ").append(n).append(". ").append(sec[0]);
            if (sec.length > 3 && sec[3] != null && !sec[3].isEmpty()) {
                file.append("（").append(sec[3]).append("）");
            }
            file.append("\n").append(sec[1]).append("\n");
            if (sec[2] != null && !sec[2].isEmpty()) {
                file.append("\n示例代码：\n").append(sec[2]).append("\n");
            }
        }
        file.append("\n## 常见坑\n").append(LearnData.PITFALLS[idx]).append("\n");
        file.append("\n## 完整示例\n");
        List<String[]> examples = new ArrayList<>();
        for (String[] ex : ch.examples) examples.add(ex);
        examples.add(LearnData.EXTRA_EXAMPLES[idx]);
        for (String[] ex : examples) {
            file.append("\n### ").append(ex[0]).append("\n")
                    .append(ex[1]).append("\n");
        }
        file.append("\n## 练习\n").append(ch.exercises).append("\n");
        file.append("\n## 参考答案（只用于点评我的回答，不要直接告诉我）\n")
                .append(LearnData.ANSWERS[idx]).append("\n");
        file.append("\n## 更多\n").append(ch.more).append("\n");
        String fileName = ch.title.replaceAll("[\\\\/:*?\"<>|\\s]+", "-") + ".md";
        String prompt = "我在 PyNova 学习《Python 程序设计项目化教程》" + ch.title
                + "，本章全部内容在附件文件里。"
                + "请用通俗的话分析本章重点和易错点，并出 2 道小练习考我，"
                + "我答完你再点评（参考答案不要直接告诉我）。"
                + "需要看我当前代码时用工具读取。"
                + "\n\n【附件："+fileName+"｜仅供阅读，不是项目文件】\n```attachment:" + fileName + "\n"
                + file.toString().trim() + "\n```";
        Intent intent = new Intent(this, AiActivity.class);
        intent.putExtra("prompt", prompt);
        intent.putExtra("aiFileKey", "learn:chapter:" + idx);
        intent.putExtra("aiFileName", "学习 · " + ch.title);
        startActivity(intent);
    }

    private void showChapter(int idx) {
        current = idx;
        answersShown = false;
        LearnData.Chapter ch = LearnData.CHAPTERS[idx];
        List<String[]> sections = new ArrayList<>();
        for (String[] sec : ch.sections) sections.add(sec);
        for (String[] sec : LearnData.EXTRA_SECTIONS[idx]) sections.add(sec);

        root.removeAllViews();
        LinearLayout bar = Ui.topBar(this, ch.title,
                ch.sub, true);
        ImageView aiBtn = Ui.iconBtn(this, R.drawable.ic_sparkle, "AI 分析本章");
        aiBtn.setOnClickListener(v -> askAiChapter(idx, ch, sections));
        bar.addView(aiBtn);
        ImageView doneBtn = Ui.iconBtn(this, R.drawable.ic_check,
                isDone(idx) ? "取消已学" : "标记为已学");
        doneBtn.setColorFilter(isDone(idx) ? Ui.GREEN : Ui.FAINT);
        doneBtn.setOnClickListener(v -> {
            boolean now = !isDone(idx);
            setDone(idx, now);
            doneBtn.setColorFilter(now ? Ui.GREEN : Ui.FAINT);
            doneBtn.setContentDescription(I18n.t(this, now ? "取消已学" : "标记为已学"));
            Ui.notice(this, now ? "已标记为已学" : "已取消已学");
        });
        bar.addView(doneBtn);
        root.addView(bar, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // 标签栏：讲解/常见坑/示例/练习/更多，点击定位，滚动跟随高亮
        String[] tabNames = {"讲解", "常见坑", "示例", "练习", "更多"};
        HorizontalScrollView hs = new HorizontalScrollView(this);
        Ui.hFade(hs);
        hs.setBackgroundColor(Ui.CARD);
        hs.setFillViewport(true);
        LinearLayout tabRow = Ui.row(this);
        tabRow.setGravity(Gravity.CENTER);
        tabRow.setPaddingRelative(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        tabViews.clear();
        anchors.clear();
        activeTab = 0;
        for (int i = 0; i < tabNames.length; i++) {
            final int tab = i;
            TextView chip = Ui.chip(this, tabNames[i], i == 0);
            LinearLayout.LayoutParams cp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.setMarginEnd(Ui.dp(this, 8));
            chip.setOnClickListener(v -> scrollToTab(tab));
            tabViews.add(chip);
            tabRow.addView(chip, cp);
        }
        hs.addView(tabRow);
        root.addView(hs, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));

        LinearLayout page = Ui.col(this);

        // Flat intro section + tags, hairline underneath.
        LinearLayout intro = Ui.col(this);
        intro.setBackground(Ui.flatBg(this));
        intro.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 14));
        intro.addView(tagRow(LearnData.TAGS[idx]));
        TextView introText = bodyText(ch.intro, 14, Ui.TEXT);
        LinearLayout.LayoutParams itp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        itp.topMargin = Ui.dp(this, 8);
        intro.addView(introText, itp);
        page.addView(intro);

        TextView secTitle = Ui.sectionTitle(this, "知识点讲解 · " + sections.size() + " 节");
        page.addView(secTitle);
        anchors.add(secTitle);
        int n = 0;
        for (String[] sec : sections) {
            n++;
            LinearLayout head = Ui.row(this);
            TextView h = Ui.text(this, n + ". " + sec[0], 15, Ui.TEXT, true);
            h.setMaxLines(2);
            h.setEllipsize(android.text.TextUtils.TruncateAt.END);
            Ui.bindLongPressFullText(this, h, "完整标题");
            // Landscape22: dead tap on the 44dp heading;
            // truncated heading opens in full on tap too.
            h.setOnClickListener(v -> {
                if (Ui.isTruncated(h)) {
                    Ui.showInfoDialog(this, "完整标题",
                            h.getText().toString());
                }
            });
            // Landscape20: long-press target under 44dp
            // when the heading fits on one line.
            h.setMinHeight(Ui.dp(this, 44));
            h.setGravity(Gravity.CENTER_VERTICAL);
            head.addView(h, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (sec.length > 3 && sec[3] != null && !sec[3].isEmpty()) {
                head.addView(tagCapsule(sec[3]));
            }
            LinearLayout.LayoutParams hp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            hp.topMargin = Ui.dp(this, 14);
            hp.bottomMargin = Ui.dp(this, 4);
            page.addView(head, hp);
            page.addView(bodyText(sec[1], 13, Ui.MUTED));
            if (sec[2] != null && !sec[2].isEmpty()) {
                page.addView(codeBlock(sec[2], ch.title + "-示例.py"));
            }
        }

        TextView pitTitle = Ui.sectionTitle(this, "常见坑");
        page.addView(pitTitle);
        anchors.add(pitTitle);
        page.addView(textBlock(LearnData.PITFALLS[idx],
                Ui.CARD,
                Ui.BORDER));

        List<String[]> examples = new ArrayList<>();
        for (String[] ex : ch.examples) examples.add(ex);
        examples.add(LearnData.EXTRA_EXAMPLES[idx]);
        TextView exTitle = Ui.sectionTitle(this, "完整示例 · " + examples.size() + " 个");
        page.addView(exTitle);
        anchors.add(exTitle);
        for (String[] ex : examples) {
            TextView h = Ui.text(this, ex[0], 14, Ui.TEXT, true);
            h.setSingleLine(true);
            h.setEllipsize(android.text.TextUtils.TruncateAt.END);
            Ui.bindLongPressFullText(this, h, "完整标题");
            // Landscape22: same dead tap as the section
            // headings above.
            h.setOnClickListener(v -> {
                if (Ui.isTruncated(h)) {
                    Ui.showInfoDialog(this, "完整标题",
                            h.getText().toString());
                }
            });
            h.setMinHeight(Ui.dp(this, 44));
            h.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams hp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            hp.topMargin = Ui.dp(this, 12);
            page.addView(h, hp);
            page.addView(codeBlock(ex[1], ex[0]));
        }

        TextView pracTitle = Ui.sectionTitle(this, "练习");
        page.addView(pracTitle);
        anchors.add(pracTitle);
        page.addView(textBlock(ch.exercises, Ui.TRACK, Ui.BORDER));

        TextView answerBtn = Ui.button(this, "查看参考答案", false);
        LinearLayout.LayoutParams abp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        abp.topMargin = Ui.dp(this, 10);
        page.addView(Ui.capped(this, answerBtn, 560), abp);
        View answerBlock = textBlock(LearnData.ANSWERS[idx], Ui.BLUE_SOFT, Ui.BORDER);
        LinearLayout.LayoutParams acp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        acp.topMargin = Ui.dp(this, 8);
        answerBlock.setLayoutParams(acp);
        answerBlock.setVisibility(View.GONE);
        page.addView(answerBlock);
        answerBtn.setOnClickListener(v -> {
            answersShown = !answersShown;
            answerBlock.setVisibility(answersShown ? View.VISIBLE : View.GONE);
            answerBtn.setText(I18n.t(this, answersShown ? "收起参考答案" : "查看参考答案"));
        });

        TextView moreTitle = Ui.sectionTitle(this, "更多");
        page.addView(moreTitle);
        anchors.add(moreTitle);
        page.addView(bodyText(ch.more, 13, Ui.MUTED));

        TextView ai = Ui.button(this, "AI 分析本章", true);
        LinearLayout.LayoutParams ap = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ap.topMargin = Ui.dp(this, 20);
        ai.setOnClickListener(v -> askAiChapter(idx, ch, sections));
        page.addView(Ui.capped(this, ai, 560), ap);

        LinearLayout nav = Ui.row(this);
        LinearLayout.LayoutParams navP = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        navP.topMargin = Ui.dp(this, 8);
        if (idx > 0) {
            TextView prev = Ui.button(this, "上一章", false);
            prev.setOnClickListener(v -> showChapter(idx - 1));
            nav.addView(prev, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        } else {
            nav.addView(new View(this),
                    Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        nav.addView(Ui.spacer(this, 8, 1));
        if (idx < LearnData.CHAPTERS.length - 1) {
            TextView next = Ui.button(this, "下一章", false);
            next.setOnClickListener(v -> showChapter(idx + 1));
            nav.addView(next, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        } else {
            nav.addView(new View(this),
                    Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        // Tablet: 上一章/下一章 each stretched to half the
        // 760dp reading column; centre the pair at 560dp
        // like the other chapter buttons (296).
        page.addView(Ui.capped(this, nav, 560), navP);

        chapterScroll = scrollWith(page);
        // Threshold hoisted (295 hot-path): Ui.dp ran on
        // every scroll frame of the chapter page. Density
        // changes recreate the activity, so this is exact.
        final int tabThresholdPx = Ui.dp(this, 40);
        chapterScroll.setOnScrollChangeListener(
                (v, x, y, ox, oy) ->
                        updateActiveTab(y, tabThresholdPx));
        root.addView(chapterScroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
    }

    private void scrollToTab(int tab) {
        if (chapterScroll == null || tab >= anchors.size()) return;
        View anchor = anchors.get(tab);
        chapterScroll.post(() -> {
            int y = Math.max(0, anchor.getTop() + Ui.dp(this, 6));
            chapterScroll.smoothScrollTo(0, y);
            setActiveTab(tab);
        });
    }

    private void updateActiveTab(int scrollY, int thresholdPx) {
        if (anchors.isEmpty()) return;
        // Anchors are in page order, so the first one below
        // the limit ends the scan.
        int limit = scrollY + thresholdPx;
        int currentTab = 0;
        for (int i = 0; i < anchors.size(); i++) {
            if (anchors.get(i).getTop() > limit) break;
            currentTab = i;
        }
        setActiveTab(currentTab);
    }

    private void setActiveTab(int tab) {
        if (tab == activeTab || tab >= tabViews.size()) return;
        activeTab = tab;
        String[] tabNames = {"讲解", "常见坑", "示例", "练习", "更多"};
        for (int i = 0; i < tabViews.size(); i++) {
            TextView chip = tabViews.get(i);
            boolean active = i == tab;
            chip.setTextColor(active ? Ui.BLUE : Ui.MUTED);
            chip.setBackground(active ? Ui.tabUnderline(this) : null);
            chip.setTypeface(active ? android.graphics.Typeface.DEFAULT_BOLD
                    : android.graphics.Typeface.DEFAULT);
        }
    }

    @Override
    public void onBackPressed() {
        if (current >= 0) {
            showList();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.recreateIfThemeStale(this);
    }
}
