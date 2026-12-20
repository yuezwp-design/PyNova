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
        root.addView(Ui.topBar(this, "布局预览", name, true),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));
        web = new WebView(this);
        web.setBackgroundColor(Ui.BG);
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
        root.addView(web, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                0, 1));
        Ui.safeBottom(root);
        setContentView(root);
        if (path != null && new File(path).isFile()) {
            web.loadUrl("file://" + path);
        } else {
            web.loadDataWithBaseURL(null,
                    "<meta charset=utf-8><p>没有找到要预览的 HTML 文件。</p>",
                    "text/html", "utf-8", null);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.recreateIfThemeStale(this);
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
