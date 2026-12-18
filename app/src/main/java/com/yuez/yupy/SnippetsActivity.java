package com.yuez.yupy;

import android.app.Activity;
import android.content.Intent;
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
import android.graphics.drawable.GradientDrawable;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Code library as a bottom-sheet window over the editor (not a page):
 * search + flat category tabs + flat text rows. Tap a row and it
 * inserts at the cursor immediately (result extra "code"); long-press
 * previews / edits custom ones. No cards, pills or preview boxes.
 */
public class SnippetsActivity extends Activity {

    private LinearLayout list;
    private LinearLayout chipRow;
    private TextView countView;
    private EditText search;
    private String category = "全部";
    private View backdropView;
    private View sheetView;
    private boolean closing;
    private boolean firstRefresh = true;
    private final android.os.Handler searchHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable pendingRefresh;
    // Fewer, wider tabs (Yue: 标签减少): data categories stay
    // as-is, the tab row groups them.
    private static final String[] TABS = {"全部", "我的", "控制流",
            "函数与类", "数据", "文件与网络", "工具"};

    private boolean inTab(String cat) {
        if ("全部".equals(category)) return true;
        if ("数据".equals(category)) {
            return "字符串".equals(cat) || "列表与字典".equals(cat)
                    || "数据处理".equals(cat);
        }
        if ("文件与网络".equals(category)) {
            return "文件".equals(cat) || "网络".equals(cat);
        }
        return category.equals(cat);
    }
    private final List<String[]> custom = new ArrayList<>();
    // Built-in edits: key = category + "\0" + original title,
    // value = {editedTitle, editedCode}. Reset removes the entry.
    private final java.util.Map<String, String[]> overrides =
            new java.util.HashMap<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        loadCustom();
        loadOverrides();
        buildUi();
        refresh();
    }

    private void buildUi() {
        // Window over the editor: dim backdrop, rounded sheet sliding up.
        getWindow().setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        FrameLayout backdrop = new FrameLayout(this);
        backdropView = backdrop;
        backdrop.setBackgroundColor(0x66000000);
        backdrop.setOnClickListener(v -> finish());

        LinearLayout sheet = Ui.col(this);
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(Ui.CARD);
        float r = Ui.dp(this, 16);
        sheetBg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        sheet.setBackground(sheetBg);
        sheet.setClickable(true);
        int screenH = getResources().getDisplayMetrics().heightPixels;
        FrameLayout.LayoutParams sheetLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (screenH * 0.88f));
        sheetLp.gravity = Gravity.BOTTOM;
        backdrop.addView(sheet, sheetLp);
        sheetView = sheet;

        View handle = new View(this);
        handle.setBackground(Ui.bg(Ui.BORDER, 999, this));
        LinearLayout.LayoutParams handleLp = Ui.lp(Ui.dp(this, 40), Ui.dp(this, 4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.topMargin = Ui.dp(this, 10);
        sheet.addView(handle, handleLp);

        LinearLayout header = Ui.row(this);
        header.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 8), 0);
        LinearLayout titles = Ui.col(this);
        titles.addView(Ui.text(this, "代码库", 17, Ui.TEXT, true));
        TextView sub = Ui.text(this, "点一下直接插入光标处，长按可编辑", 12, Ui.MUTED, false);
        LinearLayout.LayoutParams subLp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = Ui.dp(this, 2);
        titles.addView(sub, subLp);
        header.addView(titles, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ImageView add = Ui.iconBtn(this, R.drawable.ic_plus, "新建我的代码");
        add.setOnClickListener(v -> editCustom(-1));
        header.addView(add);
        ImageView close = Ui.iconBtn(this, R.drawable.ic_close, "关闭");
        close.setOnClickListener(v -> finish());
        header.addView(close);
        sheet.addView(header);

        LinearLayout searchRow = Ui.row(this);
        searchRow.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), 0);
        search = Ui.input(this, "搜索片段", "");
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                if (pendingRefresh != null) {
                    searchHandler.removeCallbacks(pendingRefresh);
                }
                pendingRefresh = () -> refresh();
                searchHandler.postDelayed(pendingRefresh, 120);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        searchRow.addView(search, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        searchRow.addView(Ui.spacer(this, 8, 1));
        countView = Ui.text(this, "", 12, Ui.MUTED, false);
        searchRow.addView(countView);
        sheet.addView(searchRow);

        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipRow = Ui.row(this);
        chipRow.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 2));
        chipScroll.addView(chipRow);
        sheet.addView(chipScroll);
        buildChips();

        ScrollView scroll = new ScrollView(this);
        list = Ui.col(this);
        int pad = Ui.dp(this, 16);
        list.setPadding(pad, Ui.dp(this, 4), pad, pad);
        scroll.addView(list);
        sheet.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        Ui.safeBottom(list);
        setContentView(backdrop);
        // Smooth popup: sheet slides up with decelerate easing,
        // backdrop fades in (was a hard cut).
        backdrop.setAlpha(0f);
        backdrop.animate().alpha(1f).setDuration(200).start();
        sheet.post(() -> {
            sheet.setTranslationY(sheet.getHeight() * 0.35f);
            sheet.setAlpha(0.6f);
            sheet.animate().translationY(0f).alpha(1f)
                    .setDuration(280)
                    .setInterpolator(new android.view.animation
                            .DecelerateInterpolator(1.6f))
                    .start();
        });
    }

    @Override
    public void finish() {
        if (closing || sheetView == null) {
            super.finish();
            return;
        }
        closing = true;
        if (backdropView != null) {
            backdropView.animate().alpha(0f).setDuration(180).start();
        }
        sheetView.animate()
                .translationY(sheetView.getHeight() * 0.4f)
                .alpha(0.4f).setDuration(200)
                .setInterpolator(new android.view.animation
                        .AccelerateInterpolator(1.4f))
                .withEndAction(super::finish)
                .start();
    }

    private void buildChips() {
        chipRow.removeAllViews();
        for (String cat : TABS) {
            TextView chip = Ui.chip(this, cat, cat.equals(category));
            chip.setOnClickListener(v -> {
                category = cat;
                buildChips();
                refresh();
            });
            if (chipRow.getChildCount() > 0) chipRow.addView(Ui.spacer(this, 8, 1));
            chipRow.addView(chip);
        }
    }

    private List<String[]> visible() {
        String q = search == null ? "" : search.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
        List<String[]> out = new ArrayList<>();
        List<String[]> all = new ArrayList<>();
        // The user's own snippets first (newest stored at index 0),
        // builtins below.
        all.addAll(custom);
        for (String[] s : Snippets.BUILTIN) {
            String key = s[0] + "\0" + s[1];
            String[] ov = overrides.get(key);
            all.add(ov != null
                    ? new String[]{s[0], ov[0], ov[1], key}
                    : new String[]{s[0], s[1], s[2], key});
        }
        for (String[] s : all) {
            if (!inTab(s[0])) continue;
            if (!q.isEmpty() && !(s[1].toLowerCase(java.util.Locale.ROOT).contains(q)
                    || s[2].toLowerCase(java.util.Locale.ROOT).contains(q))) continue;
            out.add(s);
        }
        return out;
    }

    private void refresh() {
        List<String[]> items = visible();
        countView.setText(items.size() + " 条");
        list.removeAllViews();
        if (items.isEmpty()) {
            list.addView(Ui.emptyState(this, R.drawable.ic_book, "没有找到代码",
                    "换个关键字，或点右上角加号新建自己的代码"));
            return;
        }
        int index = 1;
        for (String[] item : items) {
            list.addView(row(index++, item));
        }
        if (firstRefresh) {
            firstRefresh = false;
            Ui.enterChildren(list, 12);
        }
    }

    private View row(int index, String[] item) {
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.flatTint(this, Ui.CARD));
        row.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        TextView num = Ui.text(this, String.valueOf(index), 12, Ui.FAINT, false);
        num.setGravity(Gravity.CENTER);
        row.addView(num, Ui.lp(Ui.dp(this, 24), Ui.dp(this, 24)));
        row.addView(Ui.spacer(this, 8, 1));
        LinearLayout texts = Ui.col(this);
        TextView snippetTitle = Ui.text(this, item[1], 15, Ui.TEXT, true);
        snippetTitle.setSingleLine(true);
        snippetTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        snippetTitle.setContentDescription(item[1]);
        texts.addView(snippetTitle);
        String firstLine = item[2].split("\n")[0].replace("$0", "");
        TextView preview = Ui.text(this, firstLine, 12, Ui.MUTED, false);
        preview.setSingleLine(true);
        preview.setEllipsize(android.text.TextUtils.TruncateAt.END);
        preview.setContentDescription(firstLine);
        preview.setTypeface(android.graphics.Typeface.MONOSPACE);
        LinearLayout.LayoutParams pp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.topMargin = Ui.dp(this, 2);
        texts.addView(preview, pp);
        row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Ui.addRipple(row, 0);
        row.setClickable(true);
        row.setMinimumHeight(Ui.dp(this, 48));
        Ui.pressable(row);
        // One tap inserts at the cursor right away, no preview step.
        row.setOnClickListener(v -> {
            Intent data = new Intent();
            data.putExtra("code", item[2]);
            setResult(RESULT_OK, data);
            finish();
        });
        row.setOnLongClickListener(v -> {
            showItemMenu(v, item);
            return true;
        });
        return row;
    }

    private void showItemMenu(View anchor, String[] item) {
        List<Ui.MenuItem> items = new ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_code, "预览", item[1], () ->
                Ui.showDialog(this, item[1], item[2].replace("$0", ""), "插入", false, () -> {
                    Intent data = new Intent();
                    data.putExtra("code", item[2]);
                    setResult(RESULT_OK, data);
                    finish();
                })));
        int customIndex = custom.indexOf(item);
        if (item.length > 3) {
            String key = item[3];
            items.add(new Ui.MenuItem(R.drawable.ic_edit, "编辑", null,
                    () -> editBuiltin(key, item[1], item[2])));
            if (overrides.containsKey(key)) {
                items.add(new Ui.MenuItem(R.drawable.ic_refresh, "恢复默认",
                        null, () -> {
                            overrides.remove(key);
                            saveOverrides();
                            refresh();
                        }));
            }
        } else if (customIndex >= 0) {
            items.add(new Ui.MenuItem(R.drawable.ic_edit, "编辑", null,
                    () -> editCustom(customIndex)));
            items.add(new Ui.MenuItem(R.drawable.ic_trash, "删除", true, () -> {
                custom.remove(customIndex);
                saveCustom();
                refresh();
            }));
        }
        Ui.showMenu(this, anchor, null, items, false);
    }

    private void editCustom(int index) {
        String title = index >= 0 ? custom.get(index)[1] : "";
        String code = index >= 0 ? custom.get(index)[2] : "";
        Ui.showInputDialog(this, index >= 0 ? "编辑代码" : "新建我的代码",
                "标题", title, "下一步", newTitle -> {
                    if (newTitle.trim().isEmpty()) {
                        Ui.notice(this, "标题不能为空");
                        return;
                    }
                    Ui.showInputDialog(this, "代码内容", "粘贴或输入 Python 代码", code,
                            "保存", true, newCode -> {
                                if (newCode.trim().isEmpty()) {
                                    Ui.notice(this, "代码不能为空");
                                    return;
                                }
                                String[] item = {"我的", newTitle.trim(),
                                        newCode.endsWith("\n") ? newCode : newCode + "\n"};
                                if (index >= 0) custom.set(index, item);
                                else custom.add(0, item); // newest snippet on top
                                saveCustom();
                                category = "我的";
                                buildChips();
                                refresh();
                            });
                });
    }

    private void editBuiltin(String key, String title, String code) {
        Ui.showInputDialog(this, "编辑代码", "标题", title, "下一步",
                newTitle -> {
                    if (newTitle.trim().isEmpty()) {
                        Ui.notice(this, "标题不能为空");
                        return;
                    }
                    Ui.showInputDialog(this, "代码内容",
                            "Python 代码，$0 是插入后光标位置", code,
                            "保存", true, newCode -> {
                                if (newCode.trim().isEmpty()) {
                                    Ui.notice(this, "代码不能为空");
                                    return;
                                }
                                overrides.put(key, new String[]{
                                        newTitle.trim(),
                                        newCode.endsWith("\n")
                                                ? newCode : newCode + "\n"});
                                saveOverrides();
                                refresh();
                            });
                });
    }

    private File overridesFile() {
        return new File(getFilesDir(), "snippets_overrides.json");
    }

    private void loadOverrides() {
        try {
            File f = overridesFile();
            if (!f.exists()) return;
            JSONObject root = new JSONObject(Io.read(f));
            java.util.Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                JSONObject o = root.optJSONObject(key);
                if (o != null) {
                    overrides.put(key, new String[]{
                            o.optString("title"), o.optString("code")});
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void saveOverrides() {
        try {
            JSONObject root = new JSONObject();
            for (java.util.Map.Entry<String, String[]> e
                    : overrides.entrySet()) {
                JSONObject o = new JSONObject();
                o.put("title", e.getValue()[0]);
                o.put("code", e.getValue()[1]);
                root.put(e.getKey(), o);
            }
            Io.write(overridesFile(), root.toString());
        } catch (Exception ignored) {
        }
    }

    private File customFile() {
        return new File(getFilesDir(), "snippets.json");
    }

    private void loadCustom() {
        try {
            File f = customFile();
            if (!f.exists()) return;
            JSONArray arr = new JSONArray(Io.read(f));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                custom.add(new String[]{"我的", o.optString("title"), o.optString("code")});
            }
        } catch (Exception ignored) {
        }
    }

    private void saveCustom() {
        try {
            JSONArray arr = new JSONArray();
            for (String[] s : custom) {
                JSONObject o = new JSONObject();
                o.put("title", s[1]);
                o.put("code", s[2]);
                arr.put(o);
            }
            Io.write(customFile(), arr.toString());
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.recreateIfThemeStale(this);
    }
}
