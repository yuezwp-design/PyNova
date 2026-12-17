package com.yuez.yupy;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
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

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        prefs = getSharedPreferences("yupy_learn", MODE_PRIVATE);
        root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        Ui.safeBottom(root);
        setContentView(root);
        showList();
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
        content.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 28));
        scroll.addView(content);
        return scroll;
    }

    private int tagColor(String tag) {
        switch (tag) {
            case "重点": return Ui.RED;
            case "难点": return Ui.dark ? 0xFFFFC94D : 0xFFB7791F;
            case "实战": return Ui.GREEN;
            case "项目": return Ui.dark ? 0xFFC4A7E7 : 0xFF7C3AED;
            case "进阶": return Ui.dark ? 0xFF7FD8B2 : 0xFF0B7A55;
            default: return Ui.BLUE_DARK;
        }
    }

    private int tagSoft(String tag) {
        switch (tag) {
            case "重点": return Ui.RED_SOFT;
            case "难点": return Ui.dark ? 0xFF3A2F1A : 0xFFFFF3D6;
            case "实战": return Ui.dark ? 0xFF17352A : 0xFFE3F5EC;
            case "项目": return Ui.dark ? 0xFF2E2440 : 0xFFF0EAFE;
            case "进阶": return Ui.dark ? 0xFF17352A : 0xFFE3F5EC;
            default: return Ui.BLUE_SOFT;
        }
    }

    private TextView tagCapsule(String tag) {
        TextView t = Ui.text(this, tag, 11, tagColor(tag), true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Ui.bg(tagSoft(tag), 999, this));
        t.setPadding(Ui.dp(this, 7), Ui.dp(this, 2), Ui.dp(this, 7), Ui.dp(this, 2));
        return t;
    }

    private LinearLayout tagRow(String[] tags) {
        LinearLayout row = Ui.row(this);
        for (String tag : tags) {
            TextView c = tagCapsule(tag);
            LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.rightMargin = Ui.dp(this, 6);
            row.addView(c, p);
        }
        return row;
    }

    /** Sticky horizontal tab bar under the top bar. */
    private View tabBar(List<String> labels, List<String> values, String active,
                        java.util.function.Consumer<String> onPick) {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setBackgroundColor(Ui.CARD);
        LinearLayout bar = Ui.row(this);
        bar.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        for (int i = 0; i < labels.size(); i++) {
            final String value = values.get(i);
            TextView chip = Ui.chip(this, labels.get(i), value.equals(active));
            LinearLayout.LayoutParams cp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.rightMargin = Ui.dp(this, 8);
            chip.setOnClickListener(v -> onPick.accept(value));
            bar.addView(chip, cp);
        }
        hs.addView(bar);
        return hs;
    }

    private int firstUndone() {
        for (int i = 0; i < LearnData.CHAPTERS.length; i++) {
            if (!isDone(i)) return i;
        }
        return -1;
    }

    private boolean matches(int i) {
        if ("未学".equals(filter) && isDone(i)) return false;
        if ("已学".equals(filter) && !isDone(i)) return false;
        if (!"全部".equals(filter) && !"未学".equals(filter) && !"已学".equals(filter)) {
            boolean hit = false;
            for (String t : LearnData.TAGS[i]) if (t.equals(filter)) hit = true;
            if (!hit) return false;
        }
        String q = query.trim().toLowerCase();
        if (q.isEmpty()) return true;
        LearnData.Chapter ch = LearnData.CHAPTERS[i];
        if (ch.title.toLowerCase().contains(q) || ch.sub.toLowerCase().contains(q)
                || ch.intro.toLowerCase().contains(q)) return true;
        for (String[] sec : ch.sections) {
            if (sec[0].toLowerCase().contains(q)) return true;
        }
        for (String[] sec : LearnData.EXTRA_SECTIONS[i]) {
            if (sec[0].toLowerCase().contains(q)) return true;
        }
        return false;
    }

    private void showList() {
        current = -1;
        root.removeAllViews();
        int done = doneSet().size();
        int total = LearnData.CHAPTERS.length;

        LinearLayout bar = Ui.topBar(this, "学习",
                "Python 程序设计项目化教程 · 已学 " + done + "/" + total + " 章", true);
        ImageView searchBtn = Ui.iconBtn(this, R.drawable.ic_search, "搜索章节");
        searchBtn.setOnClickListener(v -> {
            searchOpen = !searchOpen;
            if (!searchOpen) query = "";
            showList();
        });
        bar.addView(searchBtn);
        int next = firstUndone();
        if (next >= 0) {
            ImageView playBtn = Ui.iconBtn(this, R.drawable.ic_play, "继续学习");
            playBtn.setOnClickListener(v -> showChapter(next));
            bar.addView(playBtn);
        }
        ImageView dotsBtn = Ui.iconBtn(this, R.drawable.ic_dots, "更多");
        dotsBtn.setOnClickListener(v -> {
            List<Ui.MenuItem> items = new ArrayList<>();
            if (next >= 0) {
                items.add(new Ui.MenuItem(R.drawable.ic_play,
                        "继续学习第 " + (next + 1) + " 章",
                        LearnData.CHAPTERS[next].title, () -> showChapter(next)));
            }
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
            searchRow.setPadding(Ui.dp(this, 16), Ui.dp(this, 2), Ui.dp(this, 8), Ui.dp(this, 8));
            EditText input = Ui.input(this, "搜索章节、知识点，如：循环", query);
            input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
            searchRow.addView(input, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (!query.isEmpty()) {
                ImageView clear = Ui.iconBtn(this, R.drawable.ic_close, "清空搜索");
                clear.setOnClickListener(v -> {
                    query = "";
                    showList();
                });
                searchRow.addView(clear);
            }
            root.addView(searchRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            input.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
                @Override public void afterTextChanged(Editable s) {
                    String v = s.toString();
                    if (v.equals(query)) return;
                    query = v;
                    refreshChapterList();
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
        Set<String> allTags = new LinkedHashSet<>();
        for (String[] tags : LearnData.TAGS) {
            for (String t : tags) allTags.add(t);
        }
        for (String tag : allTags) {
            int count = 0;
            for (String[] tags : LearnData.TAGS) {
                for (String t : tags) if (t.equals(tag)) count++;
            }
            labels.add(tag + " " + count);
            values.add(tag);
        }
        root.addView(tabBar(labels, values, filter, value -> {
            filter = value;
            showList();
        }), Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));

        chapterListHost = Ui.col(this);
        root.addView(scrollWith(chapterListHost),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        refreshChapterList();
    }

    private LinearLayout chapterListHost;

    private void refreshChapterList() {
        if (chapterListHost == null) return;
        LinearLayout list = chapterListHost;
        list.removeAllViews();
        int done = doneSet().size();
        int total = LearnData.CHAPTERS.length;
        int next = firstUndone();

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
        TextView psub = Ui.text(this, done == total ? "全部学完，继续刷练习和项目"
                : "已学 " + done + " 章，还剩 " + (total - done) + " 章", 12, Ui.MUTED, false);
        LinearLayout.LayoutParams psp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        psp.topMargin = Ui.dp(this, 6);
        progress.addView(psub, psp);
        if (next >= 0) {
            TextView cont = Ui.button(this,
                    "继续学习 · 第 " + (next + 1) + " 章 " + LearnData.CHAPTERS[next].title, true);
            cont.setTextSize(13);
            LinearLayout.LayoutParams cp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.topMargin = Ui.dp(this, 10);
            cont.setOnClickListener(v -> showChapter(next));
            progress.addView(cont, cp);
        }
        LinearLayout.LayoutParams pp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.bottomMargin = Ui.dp(this, 8);
        list.addView(progress, pp);

        int shown = 0;
        for (int i = 0; i < total; i++) {
            if (!matches(i)) continue;
            shown++;
            list.addView(chapterRow(i));
        }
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
        Ui.enterChildren(list, 14);
    }

    private View chapterRow(int idx) {
        LearnData.Chapter ch = LearnData.CHAPTERS[idx];
        boolean done = isDone(idx);
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.flatBg(this));
        Ui.addRipple(row, 0);
        row.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        row.setClickable(true);
        Ui.pressable(row);
        row.setOnClickListener(v -> showChapter(idx));

        TextView num = Ui.text(this, done ? "✓" : String.valueOf(idx + 1), 14,
                done ? android.graphics.Color.WHITE : Ui.BLUE_DARK, true);
        num.setGravity(Gravity.CENTER);
        num.setBackground(Ui.bg(done ? Ui.GREEN : Ui.BLUE_SOFT, 10, this));
        row.addView(num, Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        row.addView(Ui.spacer(this, 10, 1));

        LinearLayout texts = Ui.col(this);
        TextView t = Ui.text(this, ch.title, 15, Ui.TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(t);
        int sections = ch.sections.length + LearnData.EXTRA_SECTIONS[idx].length;
        TextView sub = Ui.text(this, ch.sub + " · " + sections + " 节"
                + (done ? " · 已学" : ""), 12, Ui.MUTED, false);
        sub.setSingleLine(true);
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
        hs.setHorizontalScrollBarEnabled(false);
        TextView tv = Ui.text(this, code, 13, Ui.TEXT, false);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setLineSpacing(0, 1.4f);
        tv.setTextIsSelectable(true);
        hs.addView(tv);
        box.addView(hs, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView run = Ui.button(this, "打开到编辑器运行", true);
        run.setTextSize(13);
        run.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        LinearLayout.LayoutParams rp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = Ui.dp(this, 10);
        run.setOnClickListener(v -> openInEditor(fileName, code));
        box.addView(run, rp);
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
                + "\n\n附件：\n```file:" + fileName + "\n"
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
                "第 " + (idx + 1) + " 章 · " + ch.sub, true);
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
            doneBtn.setContentDescription(now ? "取消已学" : "标记为已学");
            Ui.notice(this, now ? "已标记为已学" : "已取消已学");
        });
        bar.addView(doneBtn);
        root.addView(bar, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // 标签栏：讲解/常见坑/示例/练习/更多，点击定位，滚动跟随高亮
        String[] tabNames = {"讲解", "常见坑", "示例", "练习", "更多"};
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setBackgroundColor(Ui.CARD);
        LinearLayout tabRow = Ui.row(this);
        tabRow.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        tabViews.clear();
        anchors.clear();
        activeTab = 0;
        for (int i = 0; i < tabNames.length; i++) {
            final int tab = i;
            TextView chip = Ui.chip(this, tabNames[i], i == 0);
            LinearLayout.LayoutParams cp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.rightMargin = Ui.dp(this, 8);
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
                Ui.dark ? 0xFF2A2118 : 0xFFFFF8EC,
                Ui.dark ? 0xFF4A3A22 : 0xFFF3DFB8));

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
        page.addView(answerBtn, abp);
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
            answerBtn.setText(answersShown ? "收起参考答案" : "查看参考答案");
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
        page.addView(ai, ap);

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
        page.addView(nav, navP);

        chapterScroll = scrollWith(page);
        chapterScroll.setOnScrollChangeListener((v, x, y, ox, oy) -> updateActiveTab(y));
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

    private void updateActiveTab(int scrollY) {
        if (anchors.isEmpty()) return;
        int currentTab = 0;
        for (int i = 0; i < anchors.size(); i++) {
            if (anchors.get(i).getTop() <= scrollY + Ui.dp(this, 40)) currentTab = i;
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
