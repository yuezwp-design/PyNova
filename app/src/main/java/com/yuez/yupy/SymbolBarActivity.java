package com.yuez.yupy;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/** MT-style editor shortcut bar settings: title / short-press /
 *  long-press (insert template or action), drag to reorder. */
public class SymbolBarActivity extends Activity {
    private Prefs prefs;
    private LinearLayout list;
    private JSONArray keys;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        Ui.applyTheme(this);
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        LinearLayout bar = Ui.topBar(this, "底栏快捷键",
                "短按/长按功能 · 拖动排序", true);
        android.widget.ImageView addBtn = Ui.iconBtn(this,
                R.drawable.ic_plus, "添加快捷键");
        addBtn.setOnClickListener(v -> editKey(-1));
        bar.addView(addBtn);
        root.addView(bar, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        list = Ui.col(this);
        list.setPadding(Ui.dp(this, 16), Ui.dp(this, 8),
                Ui.dp(this, 16), Ui.dp(this, 56));
        scroll.addView(list);
        root.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        Ui.safeBottom(root);
        keys = prefs.shortcutKeys();
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        Ui.recreateIfThemeStale(this);
    }

    private void save() { prefs.setShortcutKeys(keys); }

    private String describe(String type, String value) {
        if ("action".equals(type)) return Prefs.shortcutActionLabel(value);
        if ("insert".equals(type)) return "插入 " + value;
        return "无";
    }

    private void render() {
        list.removeAllViews();
        TextView note = Ui.text(this,
                "点一行编辑标题、短按与长按功能；按住 ≡ 拖动排序。\n"
                        + "插入文本占位符：$$ 光标位置，$S…$E 选中范围，$T Tab。",
                12, Ui.MUTED, false);
        note.setLineSpacing(0, 1.35f);
        list.addView(note);
        for (int i = 0; i < keys.length(); i++) {
            JSONObject k = keys.optJSONObject(i);
            if (k == null) continue;
            list.addView(keyRow(i, k));
            list.addView(Ui.divider(this));
        }
        TextView reset = Ui.text(this, "恢复默认", 14, Ui.MUTED, true);
        reset.setGravity(Gravity.CENTER);
        reset.setMinHeight(Ui.dp(this, 48));
        reset.setClickable(true);
        Ui.addRipple(reset, 0);
        reset.setOnClickListener(v -> {
            prefs.setShortcutKeys(null);
            keys = prefs.shortcutKeys();
            render();
            Ui.notice(this, "已恢复默认快捷键");
        });
        list.addView(reset);
    }

    private View keyRow(int idx, JSONObject k) {
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(this, 56));
        row.setTag(idx);
        android.widget.ImageView handle =
                new android.widget.ImageView(this);
        handle.setImageResource(R.drawable.ic_drag);
        handle.setColorFilter(Ui.FAINT);
        handle.setContentDescription("拖动排序");
        int hp = Ui.dp(this, 10);
        handle.setPadding(hp, hp, hp, hp);
        row.addView(handle, Ui.lp(Ui.dp(this, 44), Ui.dp(this, 56)));
        LinearLayout texts = Ui.col(this);
        TextView title = Ui.text(this, k.optString("title", ""), 15,
                Ui.TEXT, true);
        title.setSingleLine(true);
        texts.addView(title);
        TextView sub = Ui.text(this,
                "短按 " + describe(k.optString("st", ""), k.optString("sv", ""))
                        + " · 长按 " + describe(k.optString("lt", ""),
                        k.optString("lv", "")),
                12, Ui.MUTED, false);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(sub);
        row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView del = Ui.text(this, "删除", 13, Ui.RED, true);
        del.setGravity(Gravity.CENTER);
        del.setMinWidth(Ui.dp(this, 52));
        del.setMinHeight(Ui.dp(this, 56));
        del.setClickable(true);
        Ui.addRipple(del, 0);
        del.setOnClickListener(v -> {
            keys.remove(idx);
            save();
            render();
        });
        row.addView(del);
        row.setClickable(true);
        Ui.addRipple(row, 0);
        row.setOnClickListener(v -> editKey(idx));
        attachDrag(handle, row);
        return row;
    }

    /** Drag the ≡ handle vertically to reorder. The list is NOT
     *  re-rendered during the move: render() removes the very view
     *  being touched from the hierarchy, which crashed on device
     *  (touch target detached mid-gesture). Only translation moves
     *  during the drag; the reorder + render happens once on release. */
    private void attachDrag(View handle, View row) {
        handle.setOnTouchListener(new View.OnTouchListener() {
            private float startY;
            private int from;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startY = e.getRawY();
                        Object tag = row.getTag();
                        from = tag instanceof Integer ? (Integer) tag : -1;
                        row.setAlpha(0.7f);
                        // No bringToFront(): it remove/adds the child
                        // mid-gesture and crashed dispatchDraw (NPE
                        // on a null child). Elevation lifts it instead.
                        row.setElevation(0);
                        if (row.getParent() != null) {
                            row.getParent()
                                    .requestDisallowInterceptTouchEvent(true);
                        }
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (from >= 0) {
                            row.setTranslationY(e.getRawY() - startY);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        float dy = e.getRawY() - startY;
                        row.setAlpha(1f);
                        row.setElevation(0);
                        row.setTranslationY(0);
                        if (row.getParent() != null) {
                            row.getParent()
                                    .requestDisallowInterceptTouchEvent(false);
                        }
                        if (e.getActionMasked() == MotionEvent.ACTION_UP
                                && from >= 0 && from < keys.length()) {
                            // Row height incl. divider below it.
                            int rowH = Math.max(1, row.getHeight()
                                    + Ui.dp(SymbolBarActivity.this, 1));
                            int target = from + Math.round(dy / rowH);
                            target = Math.max(0,
                                    Math.min(keys.length() - 1, target));
                            boolean changed = target != from;
                            if (changed) {
                                try {
                                    JSONObject item =
                                            keys.getJSONObject(from);
                                    keys.remove(from);
                                    JSONArray next = new JSONArray();
                                    for (int i = 0; i < keys.length(); i++) {
                                        if (i == target) next.put(item);
                                        next.put(keys.get(i));
                                    }
                                    if (target >= keys.length()) {
                                        next.put(item);
                                    }
                                    keys = next;
                                    save();
                                } catch (Exception ignored) {}
                                // Post: render() removeAllViews must
                                // not run inside touch dispatch/draw.
                                list.post(SymbolBarActivity.this::render);
                            }
                        }
                        return true;
                    }
                    default:
                        return false;
                }
            }
        });
    }

    private EditText field(String hint, String value) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setSingleLine(true);
        e.setTextSize(15);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.FAINT);
        e.setBackground(Ui.bgStroke(Ui.BG, Ui.BORDER, 12, this));
        e.setPadding(Ui.dp(this, 12), Ui.dp(this, 10),
                Ui.dp(this, 12), Ui.dp(this, 10));
        LinearLayout.LayoutParams p = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, 8);
        e.setLayoutParams(p);
        return e;
    }

    /** One press slot editor: type cycler + insert-text field, or a
     *  Chinese action picker (no English ids to type by hand). */
    private LinearLayout pressEditor(String label, String[] typeHolder,
                                     String[] valueHolder) {
        LinearLayout box = Ui.col(this);
        TextView type = Ui.text(this, "", 14, Ui.BLUE_DARK, true);
        type.setMinHeight(Ui.dp(this, 48));
        type.setGravity(Gravity.CENTER_VERTICAL);
        type.setClickable(true);
        Ui.addRipple(type, 0);
        EditText insert = field(label + "插入文本（$$ 光标，$S…$E 选中，$T Tab）",
                "insert".equals(typeHolder[0]) ? valueHolder[0] : "");
        TextView pick = Ui.text(this, "", 15, Ui.TEXT, false);
        pick.setMinHeight(Ui.dp(this, 48));
        pick.setGravity(Gravity.CENTER_VERTICAL);
        pick.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
        pick.setBackground(Ui.bgStroke(Ui.BG, Ui.BORDER, 12, this));
        pick.setClickable(true);
        Ui.addRipple(pick, 12);
        Runnable refresh = () -> {
            type.setText(label + "："
                    + ("insert".equals(typeHolder[0]) ? "插入文本"
                    : "action".equals(typeHolder[0]) ? "功能" : "无")
                    + "（点切换）");
            insert.setVisibility("insert".equals(typeHolder[0])
                    ? View.VISIBLE : View.GONE);
            pick.setVisibility("action".equals(typeHolder[0])
                    ? View.VISIBLE : View.GONE);
            pick.setText(Prefs.shortcutActionLabel(valueHolder[0])
                    + "  ›");
        };
        type.setOnClickListener(v -> {
            // Preserve the insert text before switching away.
            if ("insert".equals(typeHolder[0])) {
                valueHolder[0] = insert.getText().toString();
            }
            typeHolder[0] = "insert".equals(typeHolder[0]) ? "action"
                    : "action".equals(typeHolder[0]) ? "none" : "insert";
            if ("action".equals(typeHolder[0])
                    && !isKnownAction(valueHolder[0])) {
                valueHolder[0] = Prefs.SHORTCUT_ACTIONS[0];
            }
            refresh.run();
        });
        pick.setOnClickListener(v -> pickAction(valueHolder, refresh));
        insert.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a,
                    int b, int d) {}
            @Override public void onTextChanged(CharSequence c, int a,
                    int b, int d) {
                if ("insert".equals(typeHolder[0])) {
                    valueHolder[0] = c.toString();
                }
            }
            @Override public void afterTextChanged(
                    android.text.Editable e) {}
        });
        box.addView(type);
        box.addView(insert);
        LinearLayout.LayoutParams pp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.topMargin = Ui.dp(this, 8);
        box.addView(pick, pp);
        refresh.run();
        return box;
    }

    private boolean isKnownAction(String id) {
        for (String a : Prefs.SHORTCUT_ACTIONS) {
            if (a.equals(id)) return true;
        }
        return false;
    }

    /** Chinese action list; tapping one selects it. */
    private void pickAction(String[] valueHolder, Runnable refresh) {
        LinearLayout body = Ui.col(this);
        final android.app.Dialog[] holder = new android.app.Dialog[1];
        for (String action : Prefs.SHORTCUT_ACTIONS) {
            TextView row = Ui.text(this,
                    Prefs.shortcutActionLabel(action), 15, Ui.TEXT, false);
            row.setMinHeight(Ui.dp(this, 48));
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
            row.setClickable(true);
            Ui.addRipple(row, 0);
            row.setOnClickListener(v -> {
                valueHolder[0] = action;
                refresh.run();
                if (holder[0] != null) holder[0].dismiss();
            });
            body.addView(row);
            body.addView(Ui.divider(this));
        }
        holder[0] = Ui.showDialog(this, "选择功能", null, body,
                new String[]{"取消"}, null, new Ui.DialogButton[]{null});
    }

    private void editKey(int idx) {
        JSONObject k = idx >= 0 ? keys.optJSONObject(idx)
                : Prefs.shortcut("", "insert", "", "none", "");
        if (k == null) return;
        LinearLayout body = Ui.col(this);
        EditText title = field("标题，如 复制行", k.optString("title", ""));
        body.addView(title);
        String[] st = {k.optString("st", "insert")};
        String[] sv = {k.optString("sv", "")};
        String[] lt = {k.optString("lt", "none")};
        String[] lv = {k.optString("lv", "")};
        body.addView(pressEditor("短按", st, sv));
        body.addView(pressEditor("长按", lt, lv));
        Ui.showDialog(this, idx >= 0 ? "编辑快捷键" : "添加快捷键", null,
                body, new String[]{"取消", "保存"}, null,
                new Ui.DialogButton[]{null, () -> {
                    String t = title.getText().toString().trim();
                    if (t.isEmpty()) {
                        Ui.notice(this, "标题不能为空");
                        return;
                    }
                    JSONObject next = Prefs.shortcut(t, st[0], sv[0],
                            lt[0], lv[0]);
                    try {
                        if (idx >= 0) keys.put(idx, next);
                        else keys.put(next);
                    } catch (Exception ignored) {}
                    save();
                    render();
                }});
    }
}
