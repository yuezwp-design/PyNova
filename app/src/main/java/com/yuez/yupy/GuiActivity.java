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
import android.view.MotionEvent;
import android.view.View;

import com.chaquo.python.Python;

import org.json.JSONArray;
import org.json.JSONObject;

/** Real GUI window for pynova_gui scripts (native canvas).
 *  Runs in the :run process beside the Python interpreter. */
public class GuiActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private GuiView view;
    private volatile String stateJson = "";
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            try {
                // Static holder only: calling into Python from the
                // main thread deadlocks against show() waiting in
                // the interpreter (blank window on real devices).
                String s = RunnerService.guiStateJson;
                if (s != null && !s.equals(stateJson)) {
                    stateJson = s;
                    view.setState(s);
                }
            } catch (Exception ignored) {
            }
            handler.postDelayed(this, 120);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        YuPyApp.applyOrientation(this);
        view = new GuiView(this);
        setContentView(view);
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
        Ui.recreateIfThemeStale(this);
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
        new Thread(() -> {
            try {
                Python.getInstance().getModule("pynova_gui")
                        .callAttr("_closed_window");
            } catch (Exception ignored) {
            }
        }).start();
        super.onDestroy();
    }

    private final class GuiView extends View {
        private JSONObject state;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Paint.FontMetrics fontMetrics = new Paint.FontMetrics();

        GuiView(Context c) { super(c); setWillNotDraw(false); setLayerType(LAYER_TYPE_SOFTWARE, null); }

        void setState(String json) {
            try {
                state = new JSONObject(json);
                setTitle(state.optString("title", "PyNova GUI"));
            } catch (Exception ignored) {
            }
            invalidate();
        }

        private float designHeight() {
            float maxY = 320f;
            try {
                JSONArray items = state == null ? null
                        : state.optJSONArray("items");
                if (items != null) {
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject it = items.optJSONObject(i);
                        if (it == null) continue;
                        float bottom = (float) it.optDouble("y", 0)
                                + (float) Math.max(it.optDouble("h", 0),
                                        it.optDouble("r", 0) * 2);
                        maxY = Math.max(maxY, bottom + 20);
                    }
                }
            } catch (Exception ignored) {
            }
            return maxY;
        }

        private float scale() {
            // Landscape/tablet: fit height too, letterbox centered
            // instead of cropping controls below the fold.
            return Math.min(getWidth() / 360f,
                    getHeight() / designHeight());
        }

        private float offsetX() {
            return (getWidth() - 360f * scale()) / 2f;
        }

        private float offsetY() {
            return (getHeight() - designHeight() * scale()) / 2f;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (state == null) {
                canvas.drawColor(0xFFF7F7F5);
                paint.setColor(0xFF6E6F6A);
                paint.setTextSize(15 * getResources()
                        .getDisplayMetrics().density);
                paint.setTextAlign(Paint.Align.CENTER);
                canvas.drawText("正在打开窗口…", getWidth() / 2f,
                        getHeight() / 2f, paint);
                return;
            }
            canvas.drawColor(parse(state.optString("bg", "#F7F7F5"),
                    Color.WHITE));
            float k = scale();
            canvas.translate(offsetX(), offsetY());
            JSONArray items = state.optJSONArray("items");
            if (items == null || items.length() == 0) {
                paint.setColor(0xFF6E6F6A);
                paint.setTextSize(15 * getResources()
                        .getDisplayMetrics().density);
                paint.setTextAlign(Paint.Align.CENTER);
                canvas.drawText("窗口没有内容", getWidth() / 2f,
                        getHeight() / 2f - 12, paint);
                paint.setTextSize(13 * getResources()
                        .getDisplayMetrics().density);
                canvas.drawText("在代码里添加 label / button 后再 show()",
                        getWidth() / 2f, getHeight() / 2f + 16, paint);
                return;
            }
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                String type = it.optString("type");
                float x = (float) it.optDouble("x", 0) * k;
                float y = (float) it.optDouble("y", 0) * k;
                if ("rect".equals(type)) {
                    paint.setColor(parse(it.optString("color"),
                            Color.GRAY));
                    rect.set(x, y,
                            x + (float) it.optDouble("w", 0) * k,
                            y + (float) it.optDouble("h", 0) * k);
                    canvas.drawRoundRect(rect,
                            (float) it.optDouble("radius", 12) * k,
                            (float) it.optDouble("radius", 12) * k,
                            paint);
                } else if ("circle".equals(type)) {
                    paint.setColor(parse(it.optString("color"),
                            Color.GRAY));
                    canvas.drawCircle(x, y,
                            (float) it.optDouble("r", 0) * k, paint);
                } else if ("button".equals(type)) {
                    float w = (float) it.optDouble("w", 0) * k;
                    float h = (float) it.optDouble("h", 0) * k;
                    paint.setColor(0xFF191A18);
                    rect.set(x, y, x + w, y + h);
                    canvas.drawRoundRect(rect, 14 * k, 14 * k, paint);
                    paint.setColor(Color.WHITE);
                    paint.setTextSize(16 * k);
                    paint.setTextAlign(Paint.Align.CENTER);
                    paint.getFontMetrics(fontMetrics);
                    canvas.drawText(it.optString("text"), x + w / 2,
                            y + h / 2 - (fontMetrics.ascent
                                    + fontMetrics.descent) / 2,
                            paint);
                } else if ("label".equals(type)) {
                    paint.setColor(parse(it.optString("color"),
                            Color.BLACK));
                    paint.setTextSize((float) it.optDouble("size", 16)
                            * k);
                    paint.setTextAlign(Paint.Align.LEFT);
                    canvas.drawText(it.optString("text"), x,
                            y + paint.getTextSize(), paint);
                }
            }
        }

        @Override public boolean performClick() { return super.performClick(); }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() != MotionEvent.ACTION_UP
                    || state == null) return true;
            performClick();
            float k = scale();
            float ox = offsetX(), oy = offsetY();
            JSONArray items = state.optJSONArray("items");
            if (items == null) return true;
            for (int i = items.length() - 1; i >= 0; i--) {
                JSONObject it = items.optJSONObject(i);
                if (it == null || !"button".equals(
                        it.optString("type"))) continue;
                float x = (float) it.optDouble("x", 0) * k + ox;
                float y = (float) it.optDouble("y", 0) * k + oy;
                float w = (float) it.optDouble("w", 0) * k;
                float h = (float) it.optDouble("h", 0) * k;
                if (e.getX() >= x && e.getX() <= x + w
                        && e.getY() >= y && e.getY() <= y + h) {
                    final String id = it.optString("id");
                    new Thread(() -> {
                        try {
                            Python.getInstance()
                                    .getModule("pynova_gui")
                                    .callAttr("_click", id);
                        } catch (Exception ignored) {
                        }
                    }).start();
                    break;
                }
            }
            return true;
        }

        private int parse(String hex, int fallback) {
            try { return Color.parseColor(hex); }
            catch (Exception e) { return fallback; }
        }
    }
}

