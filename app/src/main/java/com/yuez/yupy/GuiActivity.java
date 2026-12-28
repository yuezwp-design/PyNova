package com.yuez.yupy;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.chaquo.python.Python;

import org.json.JSONArray;
import org.json.JSONObject;

/** Real GUI window for pynova_gui scripts (native canvas) and for
 *  the tkinter compatibility layer, which renders its widget tree
 *  into the same item list (entry/check/radio/listbox/text/scale/
 *  progress/combobox/box/line items, taps and dialog input sent
 *  back through pynova_gui._event). This is a compatibility layer,
 *  not desktop Tk. Runs in the :run process beside Python. */
public class GuiActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private GuiView view;
    private volatile String stateJson = "";
    private int guiGen337 = 0;
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (RunnerService.guiCloseRequested) {
                RunnerService.guiCloseRequested = false;
                finish();
                return;
            }
            try {
                // Static holder only: calling into Python from the
                // main thread deadlocks against show() waiting in
                // the interpreter (blank window on real devices).
                String s = RunnerService.guiStateJson;
                // Identity first (292 hot-path): the holder is
                // replaced wholesale on change, so the same
                // object means unchanged -- the equals() scan
                // of a whole game frame ran every 16ms tick
                // even when nothing had moved.
                if (s != null && s != stateJson
                        && !s.equals(stateJson)) {
                    stateJson = s;
                    view.setState(s);
                }
            } catch (Exception ignored) {
            }
            // Game frames (pynova_game) need ~60Hz polling; the
            // static holder makes this cheap when nothing changed.
            handler.postDelayed(this, view.isGame() ? 16 : 120);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        YuPyApp.applyOrientation(this);
        view = new GuiView(this);
        setContentView(view);
        guiGen337 = getIntent() == null ? 0
                : getIntent().getIntExtra("gui_gen", 0);
        String initial = getIntent() == null ? null
                : getIntent().getStringExtra("gui_state");
        if (initial != null && !initial.isEmpty()) {
            stateJson = initial;
            view.setState(initial);
        }
        handler.post(poll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        YuPyApp.applyOrientation(this);
        // Live GUI window: theme recreate would close it; skip.
        handler.removeCallbacks(poll);
        handler.post(poll);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(poll);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(poll);
        // touchExec was never shut down: every GUI run leaked
        // its (non-daemon) thread for the :run process's life.
        if (view != null) view.touchExec.shutdownNow();
        new Thread(() -> {
            try {
                Python.getInstance().getModule("pynova_gui")
                        .callAttr("_closed_window", guiGen337);
            } catch (Exception ignored) {
            }
        }).start();
        super.onDestroy();
    }

    private final class GuiView extends View {
        private JSONObject state;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        // Reused for button-label ellipsize (landscape19):
        // TextUtils.ellipsize needs a TextPaint.
        private final android.text.TextPaint btnPaintL19 =
                new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Paint.FontMetrics fontMetrics = new Paint.FontMetrics();
        private float fontMetricsSize = -1f;
        private final android.graphics.Path polygonPath =
                new android.graphics.Path();
        // Parsed-state cache (287): game frames redraw at
        // ~60Hz and the poll loop asks isGame() every tick;
        // the old code re-read JSONObject fields per call and,
        // for non-game windows, rescanned every item to find
        // the design height three times per draw (scale +
        // offsetX + offsetY each recomputed it). Everything
        // below is derived once in setState, the only place
        // state changes.
        private boolean cachedGame;
        private float cachedDesignW = 360f;
        private float cachedDesignH = 320f;
        private boolean cachedAlignTop;
        private int cachedBg = Color.WHITE;
        private JSONArray cachedItems;
        private final float density;
        // Colour-string cache: parse() ran Color.parseColor
        // (with try/catch) for every item on every frame.
        // A null value marks a string that failed to parse,
        // so the per-call-site fallback still applies.
        private final java.util.HashMap<String, Integer> colorCache =
                new java.util.HashMap<>();
        // pynova_game/kivy image items: base64 PNG -> Bitmap,
        // keyed by content hash so game frames reuse decode.
        // vc374: keyed by the full base64 string -- a bare
        // hashCode collision showed the wrong sprite.
        private final java.util.HashMap<String, android.graphics.Bitmap>
                bitmapCache337 = new java.util.HashMap<>();

        GuiView(Context c) {
            super(c);
            setWillNotDraw(false);
            // No software layer (297 hot-path): every op this
            // view draws (round-rect/circle/line/path/text)
            // is hardware-accelerated, and the manifest
            // already enables HW accel. LAYER_TYPE_SOFTWARE
            // forced a full-window CPU raster + upload on
            // every game frame / GUI repaint.
            density = c.getResources().getDisplayMetrics().density;
            // Landscape side navigation bar / cutout: the
            // letterboxed design (and its touch mapping, via
            // scale()/offset) stays inside the safe box
            // instead of sliding controls under the bar.
            setOnApplyWindowInsetsListener((v, insets) -> {
                int[] ins = Ui.safeInsetsOf(insets);
                v.setPadding(ins[0], 0, ins[1], ins[2]);
                invalidate();
                return insets;
            });
        }

        private float contentWidth() {
            return Math.max(1, getWidth() - getPaddingLeft()
                    - getPaddingRight());
        }

        private float contentHeight() {
            return Math.max(1, getHeight() - getPaddingTop()
                    - getPaddingBottom());
        }

        void setState(String json) {
            try {
                state = new JSONObject(json);
                setTitle(state.optString("title", "PyNova GUI"));
                cachedGame = state.optBoolean("game", false);
                // vc374: gw/gh of 0/negative/NaN made scale()
                // infinite/NaN and the canvas blank.
                double gw374 = state.optDouble("gw", 360);
                cachedDesignW = cachedGame && gw374 > 0
                        && !Double.isNaN(gw374)
                        && !Double.isInfinite(gw374)
                        ? (float) Math.min(gw374, 8192) : 360f;
                cachedItems = state.optJSONArray("items");
                if (cachedGame) {
                    double gh374 = state.optDouble("gh", 640);
                    cachedDesignH = gh374 > 0
                            && !Double.isNaN(gh374)
                            && !Double.isInfinite(gh374)
                            ? (float) Math.min(gh374, 8192)
                            : 640f;
                } else {
                    float maxY = 320f;
                    if (cachedItems != null) {
                        for (int i = 0; i < cachedItems.length(); i++) {
                            JSONObject it =
                                    cachedItems.optJSONObject(i);
                            if (it == null) continue;
                            float bottom = (float) it.optDouble("y", 0)
                                    + (float) Math.max(
                                            it.optDouble("h", 0),
                                            it.optDouble("r", 0) * 2);
                            maxY = Math.max(maxY, bottom + 20);
                        }
                    }
                    cachedDesignH = maxY;
                }
                cachedAlignTop = "top".equals(state.optString("align"));
                cachedBg = parse(state.optString("bg", "#F7F7F5"),
                        Color.WHITE);
            } catch (Exception ignored) {
            }
            invalidate();
        }

        boolean isGame() {
            return cachedGame;
        }

        private float designWidth() {
            return cachedDesignW;
        }

        private float designHeight() {
            return cachedDesignH;
        }

        private float scale() {
            // Landscape/tablet: fit height too, letterbox centered
            // instead of cropping controls below the fold.
            // alignTop adds a 24dp top inset in offsetY(), so
            // reserve it here: when height was the limiting
            // axis the design filled the full height and the
            // inset pushed the bottom row off-screen in
            // phone landscape (vc292 landscape audit).
            float availH = contentHeight();
            if (!cachedGame && cachedAlignTop) {
                availH = Math.max(1f, availH - 24f * density);
            }
            return Math.min(contentWidth() / designWidth(),
                    availH / designHeight());
        }

        private float offsetX() {
            return offsetX(scale());
        }

        private float offsetY() {
            return offsetY(scale());
        }

        // Scale-once variants (292 hot-path): onDraw and the
        // game touch path each computed scale() three times
        // (directly + inside both offsets) per frame / move.
        private float offsetX(float k) {
            return getPaddingLeft()
                    + (contentWidth() - designWidth() * k) / 2f;
        }

        private float offsetY(float k) {
            // tkinter compatibility layer lays out from the top
            // like a desktop window; pynova_gui stays centered.
            if (!cachedGame && cachedAlignTop) {
                return getPaddingTop() + 24f * density;
            }
            return getPaddingTop()
                    + (contentHeight() - designHeight() * k) / 2f;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (state == null) {
                // Landscape19: hard-coded light bg was a white
                // patch in dark theme while the window opened.
                canvas.drawColor(Ui.BG);
                paint.setColor(Ui.MUTED);
                paint.setTextSize(15 * density);
                paint.setTextAlign(Paint.Align.CENTER);
                canvas.drawText(I18n.t(getContext(), "正在打开窗口…"),
                        getPaddingLeft() + contentWidth() / 2f,
                        getPaddingTop() + contentHeight() / 2f, paint);
                return;
            }
            canvas.drawColor(cachedBg);
            float k = scale();
            canvas.translate(offsetX(k), offsetY(k));
            JSONArray items = cachedItems;
            if ((items == null || items.length() == 0) && !cachedGame) {
                // On the script's own bg: pick a readable grey
                // for dark design backgrounds too.
                paint.setColor(Ui.luminance(cachedBg) < 0.3
                        ? 0xFFB8B9B2 : 0xFF6E6F6A);
                paint.setTextSize(15 * density);
                paint.setTextAlign(Paint.Align.CENTER);
                // Canvas is already translated by the letterbox
                // offset: centre inside the design box, not the
                // whole window, or the text shifted right/down
                // by the offset and clipped on tablet/landscape
                // (vc292 landscape audit).
                canvas.drawText(I18n.t(getContext(), "窗口没有内容"),
                        designWidth() * k / 2f,
                        designHeight() * k / 2f - 12 * density, paint);
                paint.setTextSize(13 * density);
                canvas.drawText(I18n.t(getContext(), "在代码里添加 label / button 后再 show()"),
                        designWidth() * k / 2f,
                        designHeight() * k / 2f + 16 * density, paint);
                return;
            }
            if (items == null) return;
            // Length hoisted (298 hot-path): JSONArray
            // length() per item per game frame.
            int itemCount298 = items.length();
            for (int i = 0; i < itemCount298; i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                String type = it.optString("type");
                float x = (float) it.optDouble("x", 0) * k;
                float y = (float) it.optDouble("y", 0) * k;
                // Batch337: per-item alpha (game Surface.set_alpha)
                paint.setAlpha(255);
                int alpha337 = Math.max(0, Math.min(255,
                        it.optInt("alpha", 255)));
                if ("ellipse".equals(type) || "arc".equals(type)) {
                    paint.setColor(parse(it.optString("color"),
                            Color.GRAY));
                    paint.setAlpha(alpha337);
                    rect.set(x, y,
                            x + (float) it.optDouble("w", 0) * k,
                            y + (float) it.optDouble("h", 0) * k);
                    double stroke337 = it.optDouble("width", 0);
                    if (stroke337 > 0) {
                        paint.setStyle(Paint.Style.STROKE);
                        paint.setStrokeWidth(Math.max(1f,
                                (float) stroke337 * k));
                    }
                    if ("ellipse".equals(type)) {
                        canvas.drawOval(rect, paint);
                    } else {
                        canvas.drawArc(rect,
                                (float) it.optDouble("start", 0),
                                (float) it.optDouble("sweep", 90),
                                false, paint);
                    }
                    paint.setStyle(Paint.Style.FILL);
                    paint.setAlpha(255);
                } else if ("image".equals(type)) {
                    String b64 = it.optString("data");
                    String key337 = b64;
                    android.graphics.Bitmap bmp =
                            bitmapCache337.get(key337);
                    // vc374: cap the payload before decode; a
                    // multi-MB base64 item decoded on the draw
                    // thread OOMed the window.
                    if (bmp == null && !b64.isEmpty()
                            && b64.length() <= 4_000_000) {
                        try {
                            byte[] raw = android.util.Base64.decode(
                                    b64, android.util.Base64.DEFAULT);
                            bmp = android.graphics.BitmapFactory
                                    .decodeByteArray(raw, 0,
                                            raw.length);
                            if (bmp != null && ((long) bmp.getWidth()
                                    * bmp.getHeight()
                                    > 16_000_000L)) {
                                bmp.recycle();
                                bmp = null;
                            }
                            if (bmp != null) {
                                if (bitmapCache337.size() >= 32) {
                                    bitmapCache337.clear();
                                }
                                bitmapCache337.put(key337, bmp);
                            }
                        } catch (Exception ignored337) {}
                    }
                    if (bmp != null) {
                        paint.setAlpha(alpha337);
                        rect.set(x, y,
                                x + (float) it.optDouble("w",
                                        bmp.getWidth()) * k,
                                y + (float) it.optDouble("h",
                                        bmp.getHeight()) * k);
                        canvas.drawBitmap(bmp, null, rect, paint);
                        paint.setAlpha(255);
                    }
                } else if ("rect".equals(type)) {
                    paint.setColor(parse(it.optString("color"),
                            Color.GRAY));
                    paint.setAlpha(alpha337);
                    double strokeR337 = it.optDouble("width", 0);
                    if (strokeR337 > 0) {
                        paint.setStyle(Paint.Style.STROKE);
                        paint.setStrokeWidth(Math.max(1f,
                                (float) strokeR337 * k));
                    }
                    rect.set(x, y,
                            x + (float) it.optDouble("w", 0) * k,
                            y + (float) it.optDouble("h", 0) * k);
                    float radius298 =
                            (float) it.optDouble("radius", 12) * k;
                    canvas.drawRoundRect(rect, radius298,
                            radius298, paint);
                    paint.setStyle(Paint.Style.FILL);
                    paint.setAlpha(255);
                } else if ("circle".equals(type)) {
                    paint.setColor(parse(it.optString("color"),
                            Color.GRAY));
                    paint.setAlpha(alpha337);
                    double strokeC337 = it.optDouble("width", 0);
                    if (strokeC337 > 0) {
                        paint.setStyle(Paint.Style.STROKE);
                        paint.setStrokeWidth(Math.max(1f,
                                (float) strokeC337 * k));
                    }
                    canvas.drawCircle(x, y,
                            (float) it.optDouble("r", 0) * k, paint);
                    paint.setStyle(Paint.Style.FILL);
                    paint.setAlpha(255);
                } else if ("button".equals(type)) {
                    float w = (float) it.optDouble("w", 0) * k;
                    float h = (float) it.optDouble("h", 0) * k;
                    paint.setColor(it.optBoolean("enabled", true)
                            ? parse(it.optString("bg"), 0xFF191A18)
                            : 0xFFC9C9C2);
                    rect.set(x, y, x + w, y + h);
                    canvas.drawRoundRect(rect, 14 * k, 14 * k, paint);
                    paint.setColor(Color.WHITE);
                    paint.setTextSize(16 * k);
                    paint.setTextAlign(Paint.Align.CENTER);
                    // Font metrics only depend on text size
                    // (293 hot-path): getFontMetrics per
                    // button per frame re-queried the font.
                    if (fontMetricsSize != 16 * k) {
                        fontMetricsSize = 16 * k;
                        paint.getFontMetrics(fontMetrics);
                    }
                    // Landscape15: long button labels drew
                    // past both edges of the button (centred,
                    // unclipped) over neighbouring controls.
                    canvas.save();
                    canvas.clipRect(x, y, x + w, y + h);
                    // Landscape19: clip cut long labels
                    // mid-glyph; ellipsize inside the button.
                    btnPaintL19.set(paint);
                    String btnRawH8 = it.optString("text");
                    float btnAvailH8 = Math.max(0f, w - 16 * k);
                    // Measure-first (306 hot-path8): ellipsize
                    // ran its full break/measure machinery for
                    // every button on every game frame, even
                    // when the label plainly fits (the common
                    // case), where it returns the text as-is.
                    // btnPaint is a copy of paint, so this
                    // measure is the same one ellipsize makes.
                    CharSequence btnTextL19 =
                            btnPaintL19.measureText(btnRawH8)
                                            <= btnAvailH8
                                    ? btnRawH8
                                    : android.text.TextUtils.ellipsize(
                                            btnRawH8, btnPaintL19,
                                            btnAvailH8,
                                            android.text.TextUtils
                                                    .TruncateAt.END);
                    canvas.drawText(btnTextL19, 0,
                            btnTextL19.length(), x + w / 2,
                            y + h / 2 - (fontMetrics.ascent
                                    + fontMetrics.descent) / 2,
                            paint);
                    canvas.restore();
                } else if ("label".equals(type)) {
                    float w = (float) it.optDouble("w", 340) * k;
                    float size = (float) it.optDouble("size", 16) * k;
                    drawLines(canvas, it.optString("text"), x, y, w,
                            size, parse(it.optString("color"),
                                    Color.BLACK),
                            it.optString("align", "left"));
                } else if ("box".equals(type)) {
                    float w = (float) it.optDouble("w", 0) * k;
                    float h = (float) it.optDouble("h", 0) * k;
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(Math.max(1f, 1.2f * k));
                    paint.setColor(parse(it.optString("color"),
                            0xFFC9C9C2));
                    rect.set(x, y, x + w, y + h);
                    canvas.drawRoundRect(rect, 10 * k, 10 * k, paint);
                    paint.setStyle(Paint.Style.FILL);
                    String t = it.optString("text");
                    if (!t.isEmpty()) {
                        paint.setColor(0xFF6E6F6A);
                        paint.setTextSize(13 * k);
                        paint.setTextAlign(Paint.Align.LEFT);
                        // Landscape17: box titles drew past
                        // the box's right edge over neighbours
                        // (button/entry/listbox were clipped
                        // in landscape15, this one was missed).
                        canvas.save();
                        canvas.clipRect(x, y, x + w, y + h);
                        canvas.drawText(t, x + 10 * k, y + 16 * k,
                                paint);
                        canvas.restore();
                    }
                } else if ("line".equals(type)) {
                    paint.setColor(parse(it.optString("color"),
                            Color.BLACK));
                    paint.setStrokeWidth(Math.max(1f,
                            (float) it.optDouble("width", 1) * k));
                    canvas.drawLine(x, y,
                            (float) it.optDouble("x2", 0) * k,
                            (float) it.optDouble("y2", 0) * k, paint);
                } else if ("text".equals(type)) {
                    // pynova_game font surface: single line,
                    // top-left anchored, no wrapping.
                    paint.setColor(parse(it.optString("color"),
                            Color.BLACK));
                    paint.setAlpha(alpha337);
                    float size = (float) it.optDouble("size", 24) * k;
                    paint.setTextSize(size);
                    paint.setTextAlign(Paint.Align.LEFT);
                    canvas.drawText(it.optString("text"), x,
                            y + size * 0.85f, paint);
                } else if ("polygon".equals(type)) {
                    JSONArray pts = it.optJSONArray("points");
                    int ptCount298 = pts == null ? 0 : pts.length();
                    if (ptCount298 >= 3) {
                        android.graphics.Path path = polygonPath;
                        path.reset();
                        for (int p = 0; p < ptCount298; p++) {
                            JSONArray pt = pts.optJSONArray(p);
                            if (pt == null) continue;
                            float px = (float) pt.optDouble(0, 0) * k;
                            float py = (float) pt.optDouble(1, 0) * k;
                            if (p == 0) path.moveTo(px, py);
                            else path.lineTo(px, py);
                        }
                        path.close();
                        paint.setColor(parse(it.optString("color"),
                                Color.GRAY));
                        paint.setAlpha(alpha337);
                        double strokeP337 =
                                it.optDouble("width", 0);
                        if (strokeP337 > 0) {
                            paint.setStyle(Paint.Style.STROKE);
                            paint.setStrokeWidth(Math.max(1f,
                                    (float) strokeP337 * k));
                        }
                        canvas.drawPath(path, paint);
                        paint.setStyle(Paint.Style.FILL);
                        paint.setAlpha(255);
                    }
                } else if ("entry".equals(type)
                        || "textview".equals(type)
                        || "combobox".equals(type)) {
                    float w = (float) it.optDouble("w", 200) * k;
                    float h = (float) it.optDouble("h", 44) * k;
                    paint.setColor(Color.WHITE);
                    rect.set(x, y, x + w, y + h);
                    canvas.drawRoundRect(rect, 10 * k, 10 * k, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(Math.max(1f, 1.2f * k));
                    paint.setColor(0xFFC9C9C2);
                    canvas.drawRoundRect(rect, 10 * k, 10 * k, paint);
                    paint.setStyle(Paint.Style.FILL);
                    String t = it.optString("text");
                    boolean hint = t.isEmpty();
                    // Landscape15: wrapped entry text spilled
                    // below the field box over the controls
                    // under it; clip to the field rect.
                    canvas.save();
                    canvas.clipRect(x, y, x + w, y + h);
                    drawLines(canvas, hint ? it.optString("hint")
                                    : t,
                            x + 10 * k, y + 6 * k, w - 34 * k,
                            15 * k, hint ? 0xFF9A9B94 : 0xFF191A18,
                            "left");
                    canvas.restore();
                    if ("combobox".equals(type)) {
                        paint.setColor(0xFF6E6F6A);
                        paint.setTextSize(14 * k);
                        paint.setTextAlign(Paint.Align.CENTER);
                        canvas.drawText("▾", x + w - 16 * k,
                                y + h / 2 + 5 * k, paint);
                    }
                } else if ("check".equals(type)
                        || "radio".equals(type)) {
                    float h = (float) it.optDouble("h", 36) * k;
                    float w = (float) it.optDouble("w", 200) * k;
                    boolean on = it.optBoolean("checked", false);
                    float cy = y + h / 2;
                    if ("check".equals(type)) {
                        paint.setColor(on ? 0xFF191A18 : Color.WHITE);
                        rect.set(x, cy - 10 * k, x + 20 * k,
                                cy + 10 * k);
                        canvas.drawRoundRect(rect, 5 * k, 5 * k,
                                paint);
                        if (on) {
                            paint.setColor(Color.WHITE);
                            paint.setTextSize(14 * k);
                            paint.setTextAlign(Paint.Align.CENTER);
                            canvas.drawText("✓", x + 10 * k,
                                    cy + 5 * k, paint);
                        } else {
                            paint.setStyle(Paint.Style.STROKE);
                            paint.setStrokeWidth(Math.max(1f,
                                    1.2f * k));
                            paint.setColor(0xFFC9C9C2);
                            canvas.drawRoundRect(rect, 5 * k, 5 * k,
                                    paint);
                            paint.setStyle(Paint.Style.FILL);
                        }
                    } else {
                        paint.setStyle(Paint.Style.STROKE);
                        paint.setStrokeWidth(Math.max(1f, 1.5f * k));
                        paint.setColor(on ? 0xFF191A18 : 0xFFC9C9C2);
                        canvas.drawCircle(x + 10 * k, cy, 10 * k,
                                paint);
                        paint.setStyle(Paint.Style.FILL);
                        if (on) {
                            paint.setColor(0xFF191A18);
                            canvas.drawCircle(x + 10 * k, cy, 5 * k,
                                    paint);
                        }
                    }
                    // Landscape17: a long check/radio label
                    // wrapped below its row over the next
                    // control; clip to the row rect.
                    canvas.save();
                    canvas.clipRect(x, y, x + w, y + h);
                    drawLines(canvas, it.optString("text"),
                            x + 28 * k, y + 4 * k, w - 28 * k,
                            15 * k, 0xFF191A18, "left");
                    canvas.restore();
                } else if ("listbox".equals(type)) {
                    float w = (float) it.optDouble("w", 200) * k;
                    float h = (float) it.optDouble("h", 120) * k;
                    paint.setColor(Color.WHITE);
                    rect.set(x, y, x + w, y + h);
                    canvas.drawRoundRect(rect, 10 * k, 10 * k, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(Math.max(1f, 1.2f * k));
                    paint.setColor(0xFFC9C9C2);
                    canvas.drawRoundRect(rect, 10 * k, 10 * k, paint);
                    paint.setStyle(Paint.Style.FILL);
                    JSONArray opts = it.optJSONArray("options");
                    int sel = it.optInt("selected", -1);
                    float rowH = 34 * k;
                    // Landscape15: long option text drew past
                    // the listbox's right edge; clip rows to
                    // the box (selection fill already inset).
                    canvas.save();
                    canvas.clipRect(x, y, x + w, y + h);
                    if (opts != null) {
                        // Row text state is constant (293):
                        // set once, not per row per frame.
                        paint.setTextSize(15 * k);
                        paint.setTextAlign(Paint.Align.LEFT);
                        int optCount298 = opts.length();
                        for (int r = 0; r < optCount298; r++) {
                            float ry = y + r * rowH;
                            if (ry + rowH > y + h) break;
                            if (r == sel) {
                                paint.setColor(0xFFE9E9E5);
                                rect.set(x + 4 * k, ry + 3 * k,
                                        x + w - 4 * k,
                                        ry + rowH - 3 * k);
                                canvas.drawRoundRect(rect, 7 * k,
                                        7 * k, paint);
                            }
                            paint.setColor(0xFF191A18);
                            canvas.drawText(opts.optString(r),
                                    x + 12 * k, ry + 22 * k, paint);
                        }
                    }
                    canvas.restore();
                } else if ("scale".equals(type)
                        || "progress".equals(type)) {
                    float w = (float) it.optDouble("w", 200) * k;
                    float h = (float) it.optDouble("h", 44) * k;
                    double frac = Math.max(0, Math.min(1,
                            it.optDouble("fraction", 0)));
                    float cy = y + h / 2;
                    paint.setColor(0xFFE9E9E5);
                    rect.set(x, cy - 4 * k, x + w, cy + 4 * k);
                    canvas.drawRoundRect(rect, 4 * k, 4 * k, paint);
                    paint.setColor(0xFFA18B4E);
                    rect.set(x, cy - 4 * k,
                            x + (float) (w * frac), cy + 4 * k);
                    canvas.drawRoundRect(rect, 4 * k, 4 * k, paint);
                    if ("scale".equals(type)) {
                        paint.setColor(0xFF191A18);
                        canvas.drawCircle(x + (float) (w * frac), cy,
                                11 * k, paint);
                        String t = it.optString("text");
                        if (!t.isEmpty()) {
                            paint.setTextSize(13 * k);
                            paint.setTextAlign(Paint.Align.LEFT);
                            // Landscape17: scale label/value
                            // drew past the track's right edge.
                            canvas.save();
                            canvas.clipRect(x, y, x + w, y + h);
                            canvas.drawText(t, x, y + 13 * k, paint);
                            canvas.restore();
                        }
                    }
                }
            }
        }

        /** Wrapped multi-line text inside width w (already scaled). */
        private void drawLines(Canvas canvas, String text, float x,
                               float y, float w, float size,
                               int color, String align) {
            if (text == null) text = "";
            paint.setColor(color);
            paint.setTextSize(size);
            paint.setTextAlign(Paint.Align.LEFT);
            float lineH = size * 1.35f;
            float cy = y + size;
            // Index-based wrapping (287): split() + substring
            // allocated a String per paragraph and per wrapped
            // line (O(n^2) copying on long labels) every frame.
            // Same paragraphs (trailing empty kept), same
            // breakText decisions, zero allocation.
            boolean center = "center".equals(align);
            boolean right = !center && ("right".equals(align)
                    || "e".equals(align));
            float maxW = Math.max(w, size);
            int len = text.length();
            int paraStart = 0;
            while (true) {
                int paraEnd = text.indexOf('\n', paraStart);
                if (paraEnd < 0) paraEnd = len;
                if (paraEnd == paraStart) {
                    cy += lineH;
                } else {
                    int rest = paraStart;
                    while (rest < paraEnd) {
                        int n = paint.breakText(text, rest, paraEnd,
                                true, maxW, null);
                        if (n <= 0) n = 1;
                        int lineEnd = Math.min(paraEnd, rest + n);
                        float lx = x;
                        if (center) {
                            lx = x + Math.max(0, (w - paint
                                    .measureText(text, rest, lineEnd))
                                    / 2);
                        } else if (right) {
                            lx = x + Math.max(0, w - paint
                                    .measureText(text, rest, lineEnd));
                        }
                        canvas.drawText(text, rest, lineEnd,
                                lx, cy, paint);
                        rest = lineEnd;
                        cy += lineH;
                    }
                }
                if (paraEnd >= len) break;
                paraStart = paraEnd + 1;
            }
        }

        private void sendEvent(String id, String value) {
            // vc374: one ordered executor like touch -- a
            // thread per event could deliver a later tap
            // (toggle/scale/choice) before an earlier one.
            if (touchExec.isShutdown()) return;
            touchExec.execute(() -> {
                try {
                    Python.getInstance().getModule("pynova_gui")
                            .callAttr("_event", id, value);
                } catch (Exception ignored) {
                }
            });
        }

        private void showEditDialog(JSONObject it, boolean multi) {
            EditText input = new EditText(GuiActivity.this);
            input.setText(it.optString("value",
                    it.optString("text")));
            input.setSelection(input.getText().length());
            input.setTextSize(15);
            input.setTextColor(Ui.TEXT);
            input.setHintTextColor(Ui.FAINT);
            input.setBackground(Ui.bgStroke(Ui.BG, Ui.BORDER, 12,
                    GuiActivity.this));
            input.setPadding(Ui.dp(GuiActivity.this, 12),
                    Ui.dp(GuiActivity.this, 10),
                    Ui.dp(GuiActivity.this, 12),
                    Ui.dp(GuiActivity.this, 10));
            // Landscape21: hand-rolled field missed the 44dp
            // floor Ui.input() already has.
            input.setMinHeight(Ui.dp(GuiActivity.this, 44));
            if (multi) {
                input.setInputType(InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
                input.setGravity(Gravity.TOP);
                // Phone landscape + IME (296b): 4 min lines
                // plus title/buttons overflowed the short
                // window; 2 lines there, body scrolls.
                // Re-derived on layout (297): rotating with
                // the dialog open kept the old lines.
                Runnable guiLines297 = () -> {
                    int guiMin297 = Ui.isCompactHeight(
                            GuiActivity.this) ? 2 : 4;
                    if (input.getMinLines() != guiMin297) {
                        input.setMinLines(guiMin297);
                    }
                };
                guiLines297.run();
                input.setMaxLines(8);
                input.addOnLayoutChangeListener(
                        (guiLineV297, guiLineL297, guiLineT297,
                                guiLineR297, guiLineB297,
                                guiLineOl297, guiLineOt297,
                                guiLineOr297, guiLineOb297) ->
                                guiLines297.run());
            } else {
                input.setSingleLine(true);
            }
            String title = it.optString("title", "输入");
            // Ui dialog, not AlertDialog (296b landscape
            // audit): the platform dialog kept its own
            // width/height rules -- no 560/720/880dp tier,
            // no compact-height body cap, input flush to
            // the edges -- while every other dialog in the
            // app re-derives on rotation.
            Ui.showDialog(GuiActivity.this,
                    title.isEmpty() ? "输入" : title, null, input,
                    new String[]{"取消", "确定"}, null,
                    new Ui.DialogButton[]{null, () ->
                            sendEvent(it.optString("id"),
                                    input.getText().toString())});
        }

        private void showChoiceDialog(JSONObject it) {
            showChoiceDialog(it, false);
        }

        /** sendIndex: listbox rows report their index, combobox
         *  rows report the label (landscape19 listbox picker). */
        private void showChoiceDialog(JSONObject it,
                                      boolean sendIndexL19) {
            JSONArray opts = it.optJSONArray("options");
            // Landscape21: empty options made combobox /
            // listbox a silent dead control.
            if (opts == null || opts.length() == 0) {
                Ui.notice(GuiActivity.this, "暂无可选项");
                return;
            }
            String[] labels = new String[opts.length()];
            for (int i = 0; i < opts.length(); i++) {
                labels[i] = opts.optString(i);
            }
            String title = it.optString("title", "请选择");
            // Paired/tripled rows on wide windows like
            // SymbolBar's action picker (296b): one long
            // AlertDialog list scrolled in phone landscape
            // while the right half sat empty.
            LinearLayout choiceBody296b = Ui.col(GuiActivity.this);
            final android.app.Dialog[] choiceHolder296b =
                    new android.app.Dialog[1];
            java.util.List<View> choiceRows296b =
                    new java.util.ArrayList<>();
            for (int i = 0; i < labels.length; i++) {
                final int choiceIdx296b = i;
                TextView choiceRow296b = Ui.text(GuiActivity.this,
                        labels[i], 15, Ui.TEXT, false);
                choiceRow296b.setMinHeight(
                        Ui.dp(GuiActivity.this, 48));
                choiceRow296b.setMaxLines(2);
                choiceRow296b.setEllipsize(
                        android.text.TextUtils.TruncateAt.END);
                choiceRow296b.setContentDescription(labels[i]);
                // Landscape21: long options ellipsized in
                // narrow cells with no full-text path.
                Ui.bindLongPressFullText(GuiActivity.this,
                        choiceRow296b, "完整选项");
                choiceRow296b.setGravity(Gravity.CENTER_VERTICAL);
                choiceRow296b.setPadding(
                        Ui.dp(GuiActivity.this, 8), 0,
                        Ui.dp(GuiActivity.this, 8), 0);
                choiceRow296b.setClickable(true);
                Ui.addRipple(choiceRow296b, 0);
                choiceRow296b.setOnClickListener(choiceV296b -> {
                    if (choiceHolder296b[0] != null) {
                        choiceHolder296b[0].dismiss();
                    }
                    sendEvent(it.optString("id"),
                            sendIndexL19
                                    ? String.valueOf(choiceIdx296b)
                                    : labels[choiceIdx296b]);
                });
                choiceRows296b.add(choiceRow296b);
            }
            // Re-paired on rotation (297): the column count
            // was baked at open while the dialog width
            // re-derived around it.
            Ui.addRowsResponsive(choiceBody296b,
                    choiceRows296b, 6, true);
            choiceHolder296b[0] = Ui.showDialog(GuiActivity.this,
                    title.isEmpty() ? "请选择" : title, null,
                    choiceBody296b, new String[]{"取消"}, null,
                    new Ui.DialogButton[]{null});
        }

        @Override public boolean performClick() { return super.performClick(); }

        private long lastMoveSent;
        // vc375: scale (slider) drag state. Only ACTION_UP was
        // handled, so dragging a slider did nothing until the
        // finger lifted -- no continuous value, no live redraw.
        private String dragScaleId375;
        private float dragScaleX375;
        private float dragScaleW375;
        private long lastScaleSent375;
        private double lastScaleValue375 = -1;
        // Single thread so down/move/up keep their order into
        // Python (a thread per event could deliver up before down).
        private final java.util.concurrent.ExecutorService touchExec =
                java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "pynova-gui-touch");
                    t.setDaemon(true);
                    return t;
                });

        private void sendTouch(String action, float ex, float ey) {
            float k = scale();
            if (k <= 0) return;
            final int lx = Math.round((ex - offsetX(k)) / k);
            final int ly = Math.round((ey - offsetY(k)) / k);
            if (touchExec.isShutdown()) return;
            touchExec.execute(() -> {
                try {
                    Python.getInstance().getModule("pynova_gui")
                            .callAttr("_touch", action, lx, ly);
                } catch (Exception ignored) {
                }
            });
        }

        /** vc375: topmost enabled scale item under the point;
         *  geomOut gets {xPx, wPx}. Null when none. */
        private String findScale375(float ex, float ey,
                                    float[] geomOut) {
            JSONArray items = cachedItems;
            if (items == null) return null;
            float k = scale();
            float ox = offsetX(k), oy = offsetY(k);
            for (int i = items.length() - 1; i >= 0; i--) {
                JSONObject it = items.optJSONObject(i);
                if (it == null || !"scale".equals(it.optString("type"))
                        || !it.optBoolean("enabled", true)) continue;
                float x = (float) it.optDouble("x", 0) * k + ox;
                float y = (float) it.optDouble("y", 0) * k + oy;
                float w = (float) it.optDouble("w", 200) * k;
                float h = (float) it.optDouble("h", 44) * k;
                float padX = Math.max(0f, (44f * density - w) / 2f);
                float padY = Math.max(0f, (44f * density - h) / 2f);
                if (ex < x - padX || ex > x + w + padX
                        || ey < y - padY || ey > y + h + padY) {
                    continue;
                }
                geomOut[0] = x;
                geomOut[1] = w;
                return it.optString("id");
            }
            return null;
        }

        private void sendScale375(float ex, boolean force) {
            double frac = dragScaleW375 <= 0 ? 0
                    : (ex - dragScaleX375) / dragScaleW375;
            frac = Math.max(0, Math.min(1, frac));
            long now = android.os.SystemClock.uptimeMillis();
            if (!force && (now - lastScaleSent375 < 16
                    || Math.abs(frac - lastScaleValue375) < 0.001)) {
                return;
            }
            lastScaleSent375 = now;
            lastScaleValue375 = frac;
            sendEvent(dragScaleId375, String.valueOf(frac));
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (state == null) return true;
            if (isGame()) {
                // pynova_game: forward down/move/up in logical
                // pixels; moves throttled to ~60Hz. One event per
                // touch (the SDL prototype double-fired mouse +
                // finger for one tap; this bridge does not).
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        performClick();
                        sendTouch("down", e.getX(), e.getY());
                        break;
                    case MotionEvent.ACTION_MOVE: {
                        long now = android.os.SystemClock.uptimeMillis();
                        if (now - lastMoveSent >= 16) {
                            lastMoveSent = now;
                            sendTouch("move", e.getX(), e.getY());
                        }
                        break;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        sendTouch("up", e.getX(), e.getY());
                        break;
                    default:
                        break;
                }
                return true;
            }
            // vc375: slider drag -- capture on DOWN, stream
            // throttled values on MOVE, final value on UP.
            int act375 = e.getActionMasked();
            if (act375 == MotionEvent.ACTION_DOWN) {
                float[] geom375 = new float[2];
                dragScaleId375 = findScale375(e.getX(), e.getY(),
                        geom375);
                if (dragScaleId375 != null) {
                    dragScaleX375 = geom375[0];
                    dragScaleW375 = geom375[1];
                    lastScaleValue375 = -1;
                    sendScale375(e.getX(), true);
                }
                return true;
            }
            if (act375 == MotionEvent.ACTION_MOVE) {
                if (dragScaleId375 != null) {
                    sendScale375(e.getX(), false);
                }
                return true;
            }
            if (act375 == MotionEvent.ACTION_CANCEL) {
                dragScaleId375 = null;
                return true;
            }
            if (act375 == MotionEvent.ACTION_UP
                    && dragScaleId375 != null) {
                sendScale375(e.getX(), true);
                dragScaleId375 = null;
                performClick();
                return true;
            }
            if (e.getAction() != MotionEvent.ACTION_UP) return true;
            performClick();
            float k = scale();
            float ox = offsetX(k), oy = offsetY(k);
            JSONArray items = cachedItems;
            if (items == null) return true;
            for (int i = items.length() - 1; i >= 0; i--) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                String type = it.optString("type");
                boolean interactive = "button".equals(type)
                        || "entry".equals(type)
                        || "textview".equals(type)
                        || "combobox".equals(type)
                        || "check".equals(type)
                        || "radio".equals(type)
                        || "listbox".equals(type)
                        || "scale".equals(type);
                if (!interactive
                        || !it.optBoolean("enabled", true)) continue;
                float x = (float) it.optDouble("x", 0) * k + ox;
                float y = (float) it.optDouble("y", 0) * k + oy;
                // Landscape21: hit defaults were 0 while the
                // draw defaults are 200x44/36/120 -- a script
                // omitting w/h drew a full box whose touch
                // area was a 44dp patch at its corner.
                double defWL21 = 0;
                double defHL21 = 0;
                if ("entry".equals(type) || "textview".equals(type)
                        || "combobox".equals(type)
                        || "scale".equals(type)) {
                    defWL21 = 200; defHL21 = 44;
                } else if ("check".equals(type)
                        || "radio".equals(type)) {
                    defWL21 = 200; defHL21 = 36;
                } else if ("listbox".equals(type)) {
                    defWL21 = 200; defHL21 = 120;
                }
                float w = (float) it.optDouble("w", defWL21) * k;
                float h = (float) it.optDouble("h", defHL21) * k;
                // Landscape17: letterbox-fit shrinks the
                // whole design in phone landscape / split
                // panes (k~0.55 for a 640-tall design), so a
                // 44-unit button hit-tested at ~24dp and
                // check/radio rows (36 units) at ~20dp.
                // Expand the hit rect to the 44dp floor,
                // centred; reverse iteration keeps the
                // topmost control winning overlaps, and the
                // drawn rect is unchanged.
                float hitPadXL17 = Math.max(0f,
                        (44f * density - w) / 2f);
                float hitPadYL17 = Math.max(0f,
                        (44f * density - h) / 2f);
                if (e.getX() < x - hitPadXL17
                        || e.getX() > x + w + hitPadXL17
                        || e.getY() < y - hitPadYL17
                        || e.getY() > y + h + hitPadYL17) {
                    continue;
                }
                String id = it.optString("id");
                if ("entry".equals(type)) {
                    showEditDialog(it, false);
                } else if ("textview".equals(type)) {
                    showEditDialog(it, true);
                } else if ("combobox".equals(type)) {
                    showChoiceDialog(it);
                } else if ("listbox".equals(type)) {
                    // Landscape19: letterbox shrink can make
                    // each 34-unit row ~19dp tall -- far under
                    // the touch floor, and neighbouring rows
                    // are the wrong target. Open the same
                    // 48dp-row picker combobox uses, reporting
                    // the row index like a direct tap.
                    // vc374: also when options overflow the
                    // drawn rows -- rows below the fold were
                    // unreachable by any tap.
                    JSONArray optsCount374 =
                            it.optJSONArray("options");
                    int visibleRows374 = (int) (h / (34 * k));
                    if (34 * k < 44 * density
                            || (optsCount374 != null
                                    && optsCount374.length()
                                            > visibleRows374)) {
                        showChoiceDialog(it, true);
                        break;
                    }
                    // Expanded hit area can land above/below
                    // the box; clamp to a real row.
                    int row = (int) ((e.getY() - y) / (34 * k));
                    JSONArray optsL17 = it.optJSONArray("options");
                    // Landscape21: empty options still reported
                    // row 0 -- a selection that does not exist.
                    if (optsL17 == null || optsL17.length() == 0) {
                        Ui.notice(GuiActivity.this, "暂无可选项");
                        break;
                    }
                    int maxRowL17 = optsL17.length() - 1;
                    row = Math.max(0, Math.min(maxRowL17, row));
                    sendEvent(id, String.valueOf(row));
                } else if ("scale".equals(type)) {
                    double frac = w <= 0 ? 0
                            : (e.getX() - x) / w;
                    sendEvent(id, String.valueOf(
                            Math.max(0, Math.min(1, frac))));
                } else {
                    sendEvent(id, "");
                }
                break;
            }
            return true;
        }

        private int parse(String hex, int fallback) {
            if (hex == null) return fallback;
            // One hash lookup on a hit (293 hot-path):
            // containsKey + get hashed the colour string
            // twice per item per frame. A null result is
            // either uncached or a cached parse failure;
            // containsKey only runs on that cold path.
            Integer cached = colorCache.get(hex);
            if (cached != null) return cached;
            if (colorCache.containsKey(hex)) return fallback;
            int parsed;
            try {
                parsed = Color.parseColor(hex);
            } catch (Exception e) {
                if (colorCache.size() >= 128) colorCache.clear();
                colorCache.put(hex, null);
                return fallback;
            }
            if (colorCache.size() >= 128) colorCache.clear();
            colorCache.put(hex, parsed);
            return parsed;
        }
    }
}

