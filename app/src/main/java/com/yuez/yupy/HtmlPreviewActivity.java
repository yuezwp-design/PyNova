package com.yuez.yupy;

import android.app.Activity;
import android.os.Bundle;
import android.view.ViewGroup;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.LinearLayout;

import java.io.File;

/** Local HTML layout preview (GUI substitute): Python writes
 *  layout.html, this renders it in a WebView. No SDL/Tk runtime. */
public class HtmlPreviewActivity extends Activity {
    private WebView web;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        String path = getIntent().getStringExtra("path");
        String name = path == null ? "布局预览"
                : new File(path).getName();
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        // Tablet/landscape: top bar and preview stretched the
        // full width, so a phone-width layout rendered as one
        // unreadable wide column (vc292 landscape audit).
        // Cap like the other reading pages; responsive
        // layouts still get 840/1040dp to work with.
        Ui.applySidePad(root,
                () -> Ui.capForWidth(this, 840, 1040));
        root.addView(Ui.topBar(this, "布局预览", name, true),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));
        web = new WebView(this);
        web.setBackgroundColor(Ui.BG);
        web.setContentDescription(I18n.t(this, "布局预览 " + name));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(false);
        // Preview JS must not read other local files via file://
        // fetch/XHR (layout.html is user/AI-generated content).
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        // Pinch to inspect layout detail on tablet/landscape;
        // no on-screen zoom buttons over the preview.
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        // vc309: WebView ignores the system font scale by
        // default, so large-font users got small preview
        // text while every native page scaled.
        float fs309 = getResources().getConfiguration().fontScale;
        if (fs309 > 0) s.setTextZoom(Math.round(fs309 * 100));
        root.addView(web, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                0, 1));
        Ui.safeBottom(root);
        setContentView(root);
        if (path != null && new File(path).isFile()) {
            web.loadUrl(android.net.Uri.fromFile(new File(path)).toString());
        } else {
            // Landscape15: the missing-file page was bare
            // HTML -- default white background in dark theme
            // (white patch under the themed top bar) and no
            // viewport, so the text rendered tiny on a
            // tablet. Theme it like the page around it.
            String errBgL15 = String.format(
                    java.util.Locale.ROOT, "#%06X",
                    Ui.BG & 0xFFFFFF);
            String errFgL15 = String.format(
                    java.util.Locale.ROOT, "#%06X",
                    Ui.TEXT & 0xFFFFFF);
            web.loadDataWithBaseURL(null,
                    "<meta charset=utf-8>"
                            + "<meta name=viewport "
                            + "content='width=device-width,"
                            + "initial-scale=1'>"
                            + "<body style='background:"
                            + errBgL15 + ";color:" + errFgL15
                            + ";font-family:sans-serif;"
                            + "padding:24px;font-size:15px'>"
                            + "<p>没有找到要预览的 HTML 文件。</p>"
                            + "</body>",
                    "text/html", "utf-8", null);
        }
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
        Ui.recreateIfThemeStale(this);
    }

    @Override
    protected void onPause() {
        // vc309: pause JS timers/rendering with the page
        // instead of running behind the editor.
        if (web != null) web.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            // vc309: destroy() alone while still attached
            // leaks the WebView and can crash on some OEM
            // builds; stop, detach, then destroy.
            web.stopLoading();
            ViewGroup parent = (ViewGroup) web.getParent();
            if (parent != null) parent.removeView(web);
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
