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
    private boolean lastCompact296b;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        Ui.applyTheme(this);
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        // Tablet/landscape: rows stretched full width with
        // the delete action a screen away from its title.
        Ui.applySidePad(root,
                () -> Ui.capForWidth(this, 760, 880));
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
                Ui.dp(this, 16), Ui.dp(this,
                        Ui.isCompactHeight(this) ? 24 : 56));
        scroll.addView(list);
        root.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        Ui.safeBottom(root);
        keys = prefs.shortcutKeys();
        lastCompact296b = Ui.isCompactHeight(this);
        render();
    }

    @Override
    public void onConfigurationChanged(
            android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Row heights are baked at render (296b landscape
        // audit): rotating to phone landscape kept 56dp
        // rows + 56dp bottom padding on a ~360dp-tall
        // screen, and back kept the trim. The list holds
        // no input state (editing is a dialog), so rebuild
        // only on a real compact-tier flip, keeping scroll.
        boolean compactNow296b = Ui.isCompactHeight(this);
        if (compactNow296b == lastCompact296b || list == null) {
            return;
        }
        lastCompact296b = compactNow296b;
        final android.widget.ScrollView scroll296b =
                list.getParent() instanceof
                        android.widget.ScrollView
                        ? (android.widget.ScrollView)
                                list.getParent() : null;
        final int scrollY296b = scroll296b == null ? 0
                : scroll296b.getScrollY();
        list.post(() -> {
            render();
            if (scroll296b != null) {
                scroll296b.post(() ->
                        scroll296b.scrollTo(0, scrollY296b));
            }
        });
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
        list.setPadding(Ui.dp(this, 16), Ui.dp(this, 8),
                Ui.dp(this, 16), Ui.dp(this,
                        Ui.isCompactHeight(this) ? 24 : 56));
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
        // Tablet: reset stretched the full 880dp cap; centre
        // at 560dp (vc294). Key rows stay one column: drag
        // reorder is vertical, pairing would break it.
        list.addView(Ui.capped(this, reset, 560));
    }

    private View keyRow(int idx, JSONObject k) {
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        // Compact-height trim (296b): 48dp still clears the
        // touch floor; drag math reads the real row height.
        int rowH296b = Ui.isCompactHeight(this) ? 48 : 56;
        row.setMinimumHeight(Ui.dp(this, rowH296b));
        row.setTag(idx);
        android.widget.ImageView handle =
                new android.widget.ImageView(this);
        handle.setImageResource(R.drawable.ic_drag);
        handle.setColorFilter(Ui.FAINT);
        handle.setContentDescription(I18n.t(this, "拖动排序"));
        int hp = Ui.dp(this, 10);
        handle.setPadding(hp, hp, hp, hp);
        row.addView(handle, Ui.lp(Ui.dp(this, 44),
                Ui.dp(this, rowH296b)));
        LinearLayout texts = Ui.col(this);
        TextView title = Ui.text(this, k.optString("title", ""), 15,
                Ui.TEXT, true);
        title.setSingleLine(true);
        // Landscape15: sub below ellipsized but the title
        // hard-clipped mid-glyph in a narrow split pane;
        // full title stays in the content description.
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setContentDescription(k.optString("title", ""));
        texts.addView(title);
        TextView sub = Ui.text(this,
                "短按 " + describe(k.optString("st", ""), k.optString("sv", ""))
                        + " · 长按 " + describe(k.optString("lt", ""),
                        k.optString("lv", "")),
                12, Ui.MUTED, false);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // Landscape19: insert-template text ellipsized with
        // the full value only inside the edit dialog.
        sub.setContentDescription(sub.getText());
        row.setContentDescription(k.optString("title", "")
                + "，" + sub.getText());
        texts.addView(sub);
        row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView del = Ui.text(this, "删除", 13, Ui.RED, true);
        del.setGravity(Gravity.CENTER);
        del.setMinWidth(Ui.dp(this, 52));
        del.setMinHeight(Ui.dp(this, rowH296b));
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
                        if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                            v.performClick();
                        }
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
        // Landscape21: hand-rolled field under the 44dp floor.
        e.setMinHeight(Ui.dp(this, 44));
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
            type.setText(I18n.t(this, label + "："
                    + ("insert".equals(typeHolder[0]) ? "插入文本"
                    : "action".equals(typeHolder[0]) ? "功能" : "无")
                    + "（点切换）"));
            insert.setVisibility("insert".equals(typeHolder[0])
                    ? View.VISIBLE : View.GONE);
            pick.setVisibility("action".equals(typeHolder[0])
                    ? View.VISIBLE : View.GONE);
            pick.setText(Prefs.shortcutActionLabel(valueHolder[0])
                    + "  ›");
            pick.setContentDescription(
                    Prefs.shortcutActionLabel(valueHolder[0]));
            type.setContentDescription(type.getText());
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
        // Tablet/landscape: the action list was one long
        // column in a 720dp dialog, scrolling in phone
        // landscape while the right half sat empty. Pair
        // rows when the window is wide (vc293); the dialog
        // cap keeps each cell readable.
        java.util.List<View> pickRows293 =
                new java.util.ArrayList<>();
        for (String action : Prefs.SHORTCUT_ACTIONS) {
            TextView row = Ui.text(this,
                    Prefs.shortcutActionLabel(action), 15, Ui.TEXT, false);
            row.setMinHeight(Ui.dp(this, 48));
            row.setMaxLines(2);
            row.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.setContentDescription(
                    Prefs.shortcutActionLabel(action));
            // Landscape21: ellipsized action names in paired
            // cells had no full-text path.
            Ui.bindLongPressFullText(this, row, "完整功能名");
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
            row.setClickable(true);
            Ui.addRipple(row, 0);
            row.setOnClickListener(v -> {
                valueHolder[0] = action;
                refresh.run();
                if (holder[0] != null) holder[0].dismiss();
            });
            pickRows293.add(row);
        }
        // Column count follows the dialog tier (296): at
        // >=1080dp the dialog widens to 880dp and the action
        // list triples instead of pairing into wide cells.
        // Re-paired on rotation (297) instead of baked.
        Ui.addRowsResponsive(body, pickRows293, 6, true);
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
        // Tablet/landscape: the custom dialog widens to
        // 720dp, but short/long-press editors stayed stacked
        // and the dialog scrolled in phone landscape. Put
        // them side by side when the body is wide enough;
        // re-evaluated on layout so rotating with the dialog
        // open flips instead of squeezing (vc292 audit).
        LinearLayout pressRow = Ui.row(this);
        pressRow.setOrientation(LinearLayout.VERTICAL);
        pressRow.setGravity(Gravity.TOP);
        LinearLayout shortBox = pressEditor("短按", st, sv);
        LinearLayout longBox = pressEditor("长按", lt, lv);
        pressRow.addView(shortBox, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        pressRow.addView(longBox, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        pressRow.addOnLayoutChangeListener(
                (pressV, pressL, pressT, pressR, pressB,
                        pressOl, pressOt, pressOr, pressOb) -> {
                    boolean pressWide = pressR - pressL
                            >= Ui.dp(this, 560);
                    int pressOrient = pressWide
                            ? LinearLayout.HORIZONTAL
                            : LinearLayout.VERTICAL;
                    if (pressRow.getOrientation() == pressOrient) {
                        return;
                    }
                    pressRow.setOrientation(pressOrient);
                    LinearLayout.LayoutParams shortLp = Ui.lp(
                            pressWide ? 0
                                    : ViewGroup.LayoutParams
                                            .MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            pressWide ? 1 : 0);
                    LinearLayout.LayoutParams longLp = Ui.lp(
                            pressWide ? 0
                                    : ViewGroup.LayoutParams
                                            .MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            pressWide ? 1 : 0);
                    if (pressWide) {
                        longLp.setMarginStart(Ui.dp(this, 16));
                    }
                    shortBox.setLayoutParams(shortLp);
                    longBox.setLayoutParams(longLp);
                });
        body.addView(pressRow);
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
