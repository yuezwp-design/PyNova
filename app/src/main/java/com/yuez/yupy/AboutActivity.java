package com.yuez.yupy;

import android.app.Activity;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public class AboutActivity extends Activity {
    private boolean lastTwoColumn;
    private boolean lastCompact297;
    // Landscape22: column/compact flips recreate() the
    // page (split drag across 720dp, rotation into
    // compact height) and the scroll position was lost.
    private ScrollView aboutScrollL22;
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        boolean privacy = "privacy".equals(getIntent().getStringExtra("focus"));
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        // Tablet/landscape: prose and the author buttons
        // stretched the full width (286 landscape audit).
        Ui.applySidePad(root,
                () -> Ui.capForWidth(this, 760, 880));
        lastTwoColumn = Ui.twoColumn(this);
        lastCompact297 = Ui.isCompactHeight(this);
        root.addView(Ui.topBar(this, privacy ? "隐私政策" : "关于 PyNova",
                        "版本 " + BuildConfig.VERSION_NAME + "（" + BuildConfig.VERSION_CODE + " · " + BuildConfig.EDITION + "）", true),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));

        ScrollView scroll = new ScrollView(this);
        aboutScrollL22 = scroll;
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = Ui.col(this);
        list.setPadding(Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 4), Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 24));
        scroll.addView(list);
        root.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        list.addView(hero());
        // Cap the author block at the 560dp its button pair
        // already uses (landscape14): the avatar/name row
        // stretched across the 880dp cap with the right
        // half empty and misaligned with the buttons.
        if (!privacy) list.addView(
                Ui.capped(this, authorSection(), 560));

        View intro = section(R.drawable.ic_info, "这是什么",
                "PyNova 是一个能在手机上写和运行 Python 的 App：带语法高亮和代码补全的编辑器、"
                        + "可交互的解释器、控制台、终端、多文件项目，还能安装纯 Python 包。"
                        + "你的代码在独立进程里运行，死循环也能用停止按钮停掉，不会拖死 App。");
        View whatsNew = section(R.drawable.ic_package, "3.0.0 新功能",
                "· 打包成 App：六种模板新建工程，改 main.py、加布局，"
                        + "在手机上直接打包出可安装的 APK 并分享。首次打包需下载模板（约 23MB）；"
                        + "打包出的 App 只带 Python 标准库和 pynova_ui：numpy、requests、flask 等 PyNova 预置库和 Pip 后装的库包都不会打进去，工程里 import 了这些库时点打包会先列出来提醒，可继续或取消。\n"
                        + "· 工具箱：断点调试、性能分析、API 测试、数据库、正则、JSON、"
                        + "图片（含验证码 OCR，需在 Pip 页下载模型包）、脚本加密分享。\n"
                        + "· 桌面小组件：把 .py 绑到桌面，点一下直接运行。\n"
                        + "· AI 一键修报错：运行报错后让已配置的 AI 给修复代码，"
                        + "应用前看差异并自动备份原文件（需先配置 AI 接口）。\n"
                        + "· 文件管理 .py 菜单：选中 .py 的更多菜单可加密分享（多选批量）、"
                        + "打包成 App、添加到桌面小组件、断点调试、性能分析；"
                        + "外部文件会先导入内部再处理。\n"
                        + "· pynova_browser 新增 page.on('response')、context.request、"
                        + "page.mouse.click、locator.bounding_box()、page.route 回调拦截；"
                        + "它是系统 WebView 自动化，不是真 Chromium。\n"
                        + "· Pip 页新增平替/内置桥接库介绍，含用途、API、示例和限制说明。");
        View support = section(R.drawable.ic_check, "支持范围",
                ("armeabi-v7a".equals(BuildConfig.APP_ABI)
                        ? "32 位兼容版（armeabi-v7a），Python 3.11；GitHub 原生库包为 64 位版，本版不可用，纯 Python 包可正常安装。已预置 36 个包（含依赖）："
                        : "64 位版（arm64-v8a），Python 3.12，另有 32 位兼容版可选。已预置 36 个包（含依赖）：")
                        + "requests、tqdm、colorama、numpy、pillow、matplotlib、flask、markupsafe 等，"
                        + "完整清单在 Pip 页「内置库」里看；其他原生包需要打包时预置，"
                        + "不能运行时 pip 安装，纯 Python 包可用 Pip 从清华源/官方源安装。");
        View privacySection = section(R.drawable.ic_lock, "隐私政策",
                "你的代码、项目文件和设置都保存在本机 App 私有目录里，不会上传。\n\n"
                        + "只有在你主动使用 Pip 装包、运行需要联网的代码、"
                        + "或自己配置了 AI 接口并使用 AI 功能时，"
                        + "App 才会访问网络（Pip 访问所选装包源：清华源或 PyPI 官方源）。\n\n"
                        + "AI 接口全部由你在本机配置，API Key 用系统 Keystore 加密只存本机，聊天记录只存本机，"
                        + "内容只发给你自己配置的接口。App 不收集账号信息，不内置广告和第三方统计。你运行的代码能访问什么，取决于代码本身，请只运行你信任的代码。");
        View openSource = section(R.drawable.ic_book, "开源",
                "PyNova 已开源（GPL-3.0 许可），源码地址：\n"
                        + "https://github.com/yuezwp-design/PyNova\n\n"
                        + "Python 解释器由 Chaquopy 提供（MIT 许可），CPython 遵循 Python Software Foundation 许可。");
        openSource.setClickable(true);
        Ui.addRipple(openSource, 0);
        openSource.setContentDescription(I18n.t(this, 
                "开源地址 https://github.com/yuezwp-design/PyNova，点击打开"));
        openSource.setOnClickListener(v -> {
            try {
                startActivity(new android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(
                                "https://github.com/yuezwp-design/PyNova")));
            } catch (Exception e) {
                copyText("https://github.com/yuezwp-design/PyNova",
                        "开源地址已复制");
            }
        });
        openSource.setOnLongClickListener(v -> {
            copyText("https://github.com/yuezwp-design/PyNova",
                    "开源地址已复制");
            return true;
        });
        // Tablet/landscape: prose sections pair into two columns
        // instead of one long 760dp column with half the screen
        // empty below the fold (vc290 landscape audit).
        java.util.List<View> sections = new java.util.ArrayList<>();
        if (privacy) {
            sections.add(privacySection);
            sections.add(intro);
            sections.add(support);
        } else {
            sections.add(intro);
            sections.add(whatsNew);
            sections.add(support);
            sections.add(privacySection);
        }
        sections.add(openSource);
        Ui.addRows(list, sections, Ui.twoColumn(this));
        if (!privacy) {
            // Landscape16: update row/status stretched the
            // full 880dp cap while the author block above is
            // centred at 560dp, so its button sat far right
            // of every other action pair on tablet.
            list.addView(Ui.capped(this, updateSection(), 560));
        }

        setContentView(root);
        Ui.safeBottom(root);
        Ui.enterChildren(list, 8);
        if (savedInstanceState != null) {
            int aboutYL22 = savedInstanceState
                    .getInt("about_scroll_y_l22", 0);
            if (aboutYL22 > 0) {
                scroll.post(() ->
                        scroll.scrollTo(0, aboutYL22));
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (aboutScrollL22 != null) {
            outState.putInt("about_scroll_y_l22",
                    aboutScrollL22.getScrollY());
        }
    }

    private View hero() {
        LinearLayout hero = Ui.col(this);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        // Compact-height trim (297 landscape audit): the
        // full hero ate ~150dp of a 360dp phone-landscape
        // window before the first section.
        boolean heroCompact297 = Ui.isCompactHeight(this);
        int heroTile297 = heroCompact297 ? 44 : 64;
        hero.setPadding(Ui.dp(this, 16),
                Ui.dp(this, heroCompact297 ? 8 : 20),
                Ui.dp(this, 16),
                Ui.dp(this, heroCompact297 ? 4 : 8));

        // Formal white Yu lettermark, same as the desktop icon,
        // on a white rounded tile with a hairline border so it
        // reads cleanly in both light and dark shells.
        FrameLayout tile = new FrameLayout(this);
        tile.setBackground(null);
        ImageView iv = new ImageView(this);
        iv.setImageResource(R.mipmap.ic_launcher);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int pad = Ui.dp(this, 6);
        iv.setPadding(pad, pad, pad, pad);
        tile.addView(iv, new FrameLayout.LayoutParams(
                Ui.dp(this, heroTile297),
                Ui.dp(this, heroTile297)));
        hero.addView(tile, Ui.lp(Ui.dp(this, heroTile297),
                Ui.dp(this, heroTile297)));

        TextView logo = Ui.text(this, "PyNova", 28, Ui.TEXT, true);
        SpannableString wordmark = new SpannableString("PyNova");
        wordmark.setSpan(new ForegroundColorSpan(Ui.BLUE), 0, 2,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        logo.setText(wordmark);
        logo.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, heroCompact297 ? 6 : 12);
        hero.addView(logo, lp);

        TextView sub = Ui.text(this, "Python " + BuildConfig.PY_VERSION + " 解释器 · 代码编辑器", 13, Ui.MUTED, false);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.dp(this, 4);
        hero.addView(sub, sp);

        TextView version = Ui.text(this,
                "版本 " + BuildConfig.VERSION_NAME + "（" + BuildConfig.VERSION_CODE + "） · " + BuildConfig.EDITION, 12, Ui.BLUE_DARK, true);
        version.setGravity(Gravity.CENTER);
        version.setPadding(Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 4));
        LinearLayout.LayoutParams vp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        vp.topMargin = Ui.dp(this, 8);
        hero.addView(version, vp);
        return hero;
    }

    /** Author section, same style as Linux命令手册 / Yu云签. */
    private View authorSection() {
        LinearLayout box = Ui.col(this);
        box.setBackground(null);
        box.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
        LinearLayout head = Ui.row(this);
        ImageView avatar = new ImageView(this);
        avatar.setImageResource(R.drawable.ic_sparkle);
        avatar.setColorFilter(Ui.TEXT);
        avatar.setBackground(null);
        int ap = Ui.dp(this, 10);
        avatar.setPadding(ap, ap, ap, ap);
        avatar.setScaleType(ImageView.ScaleType.FIT_CENTER);
        // True circular avatar once the QQ photo loads.
        avatar.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        avatar.setClipToOutline(true);
        head.addView(avatar, Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        loadAvatar(avatar);
        head.addView(Ui.spacer(this, 10, 1));
        LinearLayout texts = Ui.col(this);
        texts.addView(Ui.text(this, "yue", 15, Ui.TEXT, true));
        TextView sub = Ui.text(this, "作者 · QQ 3988965606", 13, Ui.MUTED, false);
        LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.dp(this, 4);
        texts.addView(sub, sp);
        head.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        box.addView(head);
        LinearLayout row = Ui.row(this);
        LinearLayout.LayoutParams rp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = Ui.dp(this, 12);
        TextView group = Ui.text(this, "官方群聊", 14, Ui.BLUE_DARK, true);
        // Landscape20: at large font in a narrow pane the
        // pair wrapped to uneven heights; one line each.
        group.setSingleLine(true);
        group.setEllipsize(android.text.TextUtils.TruncateAt.END);
        group.setContentDescription(I18n.t(this, "官方群聊"));
        group.setClickable(true);
        Ui.addRipple(group, 0);
        group.setGravity(Gravity.CENTER);
        group.setMinHeight(Ui.dp(this, 44));
        group.setOnClickListener(v -> joinGroup());
        row.addView(group, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(Ui.spacer(this, 8, 1));
        TextView copy = Ui.text(this, "复制群号", 14, Ui.MUTED, true);
        copy.setSingleLine(true);
        copy.setEllipsize(android.text.TextUtils.TruncateAt.END);
        copy.setContentDescription(I18n.t(this, "复制群号"));
        copy.setClickable(true);
        Ui.addRipple(copy, 0);
        copy.setGravity(Gravity.CENTER);
        copy.setMinHeight(Ui.dp(this, 44));
        copy.setOnClickListener(v -> copyText("565310763", "群号已复制"));
        row.addView(copy, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        // Tablet: 官方群聊/复制群号 each stretched to ~430dp
        // inside the 880dp cap; centre the pair at 560dp
        // like the other action pairs (vc294).
        box.addView(Ui.capped(this, row, 560), rp);
        return box;
    }

    private void loadAvatar(ImageView avatar) {
        java.io.File cache = new java.io.File(getCacheDir(), "author_avatar.png");
        new Thread(() -> {
            try {
                android.graphics.Bitmap bmp = null;
                if (cache.isFile()) {
                    bmp = android.graphics.BitmapFactory.decodeFile(
                            cache.getAbsolutePath());
                }
                if (bmp == null) {
                    java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                            new java.net.URL("https://q1.qlogo.cn/g?b=qq&nk=3988965606&s=100")
                                    .openConnection();
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(8000);
                    try (java.io.InputStream in = conn.getInputStream()) {
                        byte[] bytes = Io.readAll(in, 2L * 1024 * 1024);
                        try (java.io.FileOutputStream fos =
                                new java.io.FileOutputStream(cache)) {
                            fos.write(bytes);
                        }
                        bmp = android.graphics.BitmapFactory.decodeByteArray(
                                bytes, 0, bytes.length);
                    } finally {
                        conn.disconnect();
                    }
                }
                if (bmp != null) {
                    android.graphics.Bitmap shown = bmp;
                    runOnUiThread(() -> {
                        avatar.setPadding(0, 0, 0, 0);
                        avatar.setColorFilter(null);
                        avatar.setImageBitmap(shown);
                    });
                }
            } catch (Exception ignored) {}
        }).start();
    }

    private void joinGroup() {
        try {
            android.content.Intent intent = new android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse("mqqapi://card/show_pslcard"
                            + "?src_type=internal&version=1&uin=565310763"
                            + "&card_type=group&source=qrcode"));
            startActivity(intent);
        } catch (Exception e) {
            copyText("565310763", "没装 QQ，群号已复制");
        }
    }

    private void copyText(String text, String notice) {
        Ui.notice(this, Ui.copyToClipboard(this, "PyNova", text)
                ? notice : "复制失败，剪贴板不可用");
    }

    private View section(int iconRes, String title, String body) {
        LinearLayout box = Ui.col(this);
        box.setBackground(null);
        box.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
        LinearLayout head = Ui.row(this);
        FrameLayout tile = new FrameLayout(this);
        tile.setBackground(null);
        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        iv.setColorFilter(Ui.TEXT);
        int pad = Ui.dp(this, 8);
        iv.setPadding(pad, pad, pad, pad);
        tile.addView(iv, new FrameLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36)));
        head.addView(tile, Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        head.addView(Ui.spacer(this, 10, 1));
        TextView titleView = Ui.text(this, title, 15, Ui.TEXT, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // Landscape22: ellipsised section title carried
        // no full text anywhere.
        titleView.setContentDescription(title);
        head.addView(titleView, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        box.addView(head);
        TextView b = Ui.text(this, body, 13, Ui.MUTED, false);
        b.setLineSpacing(0, 1.45f);
        LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, 8);
        box.addView(b, p);
        return box;
    }

    /** GitHub update check: latest release tag vs this version.
     *  Startup also checks (popup if newer); this is the manual path. */
    private View updateSection() {
        LinearLayout box = Ui.col(this);
        box.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
        LinearLayout head = Ui.row(this);
        TextView title = Ui.text(this, "检测更新", 15, Ui.TEXT, true);
        head.addView(title, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView btn = Ui.text(this, "检查", 13, Ui.BLUE_DARK, true);
        btn.setGravity(Gravity.CENTER);
        btn.setMinHeight(Ui.dp(this, 44));
        btn.setMinWidth(Ui.dp(this, 64));
        btn.setClickable(true);
        Ui.addRipple(btn, 0);
        head.addView(btn);
        box.addView(head);
        TextView status = Ui.text(this,
                "当前版本 " + BuildConfig.VERSION_NAME
                        + "，点「检查」从 GitHub 查看最新发布。",
                13, Ui.MUTED, false);
        status.setLineSpacing(0, 1.45f);
        // Landscape18: when a new version exists this text
        // is the download tap target and was one ~20dp
        // line; 44dp floor either way so it never jumps.
        status.setMinHeight(Ui.dp(this, 44));
        status.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams sp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.dp(this, 8);
        box.addView(status, sp);
        btn.setOnClickListener(v -> {
            btn.setText(I18n.t(this, "检查中…"));
            btn.setEnabled(false);
            // Landscape22: disabled but full-strength, so
            // it still looked tappable while checking.
            btn.setAlpha(0.35f);
            UpdateCheck.check((latest, url, failed) -> runOnUiThread(() -> {
                btn.setText(I18n.t(this, "检查"));
                btn.setEnabled(true);
                btn.setAlpha(1f);
                String text;
                if (failed) {
                    text = "检查失败：网络不通或 GitHub 暂时不可用，稍后再试。";
                } else if (PipCore.isNewer(latest, BuildConfig.VERSION_NAME)) {
                    text = "有新版本 " + latest + "（当前 "
                            + BuildConfig.VERSION_NAME
                            + "），点这里打开 GitHub 下载。";
                } else {
                    text = "已是最新版本 " + BuildConfig.VERSION_NAME
                            + "（GitHub 最新 " + latest + "）。";
                }
                status.setText(text);
                if (text.startsWith("有新版本")) {
                    status.setClickable(true);
                    Ui.addRipple(status, 0);
                    status.setOnClickListener(x -> UpdateCheck.open(this, url));
                } else {
                    status.setClickable(false);
                    status.setOnClickListener(null);
                    status.setBackground(null);
                }
            }));
        });
        return box;
    }


    @Override
    protected void onResume() {
        super.onResume();
        Ui.recreateIfThemeStale(this);
    }

    @Override
    public void onConfigurationChanged(
            android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Section pairing is baked at build; this page has no
        // input state, so rebuild only when the column count
        // actually flips (rotation / split-screen drag end).
        boolean two = Ui.twoColumn(this);
        boolean compactNow297 = Ui.isCompactHeight(this);
        if (two != lastTwoColumn
                || compactNow297 != lastCompact297) {
            lastTwoColumn = two;
            lastCompact297 = compactNow297;
            recreate();
        }
    }
}
