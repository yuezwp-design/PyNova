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
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        boolean privacy = "privacy".equals(getIntent().getStringExtra("focus"));
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        root.addView(Ui.topBar(this, privacy ? "隐私政策" : "关于 PyNova",
                        "版本 " + BuildConfig.VERSION_NAME
                                + "（" + BuildConfig.EDITION + "）", true),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = Ui.col(this);
        list.setPadding(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 24));
        scroll.addView(list);
        root.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        list.addView(hero());
        if (!privacy) list.addView(authorSection());

        View intro = section(R.drawable.ic_info, "这是什么",
                "PyNova 是一个能在手机上写和运行 Python 的 App：带语法高亮和代码补全的编辑器、"
                        + "可交互的解释器、控制台、终端、多文件项目，还能安装纯 Python 包。"
                        + "你的代码在独立进程里运行，死循环也能用停止按钮停掉，不会拖死 App。");
        View support = section(R.drawable.ic_layers, "支持范围",
                "仅支持 64 位 ARM 设备（arm64-v8a），Python 3.12。已预置 requests、tqdm、"
                        + "colorama、numpy、pillow、matplotlib、flask（含 markupsafe）；其他原生包需要打包时预置，"
                        + "不能运行时 pip 安装，纯 Python 包可用 Pip 从清华源/官方源安装。");
        View privacySection = section(R.drawable.ic_lock, "隐私政策",
                "你的代码、项目文件和设置都保存在本机 App 私有目录里，不会上传。\n\n"
                        + "只有在你主动使用 Pip 装包、运行需要联网的代码、"
                        + "或自己配置了 AI 接口并使用 AI 功能时，"
                        + "App 才会访问网络（Pip 访问所选装包源：清华源或 PyPI 官方源）。\n\n"
                        + "AI 接口全部由你在本机配置，API Key 用系统 Keystore 加密只存本机，聊天记录只存本机，"
                        + "内容只发给你自己配置的接口。App 不收集账号信息，不内置广告和第三方统计。你运行的代码能访问什么，取决于代码本身，请只运行你信任的代码。");
        View openSource = section(R.drawable.ic_book, "开源",
                "PyNova 已开源（MIT 许可），源码地址：\n"
                        + "https://github.com/yuezwp-design/PyNova\n\n"
                        + "Python 解释器由 Chaquopy 提供（MIT 许可），CPython 遵循 Python Software Foundation 许可。");
        openSource.setClickable(true);
        Ui.addRipple(openSource, 0);
        openSource.setContentDescription(
                "开源地址 https://github.com/yuezwp-design/PyNova，点击打开");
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
        if (privacy) {
            list.addView(privacySection);
            list.addView(intro);
            list.addView(support);
        } else {
            list.addView(intro);
            list.addView(support);
            list.addView(privacySection);
        }
        list.addView(openSource);
        if (!privacy) {
            list.addView(updateSection());
            list.addView(packSection());
        }

        setContentView(root);
        Ui.safeBottom(root);
        Ui.enterChildren(list, 8);
    }

    private View hero() {
        LinearLayout hero = Ui.col(this);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.setPadding(Ui.dp(this, 16), Ui.dp(this, 20), Ui.dp(this, 16), Ui.dp(this, 8));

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
        tile.addView(iv, new FrameLayout.LayoutParams(Ui.dp(this, 64), Ui.dp(this, 64)));
        hero.addView(tile, Ui.lp(Ui.dp(this, 64), Ui.dp(this, 64)));

        TextView logo = Ui.text(this, "PyNova", 28, Ui.TEXT, true);
        SpannableString wordmark = new SpannableString("PyNova");
        wordmark.setSpan(new ForegroundColorSpan(Ui.BLUE), 0, 2,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        logo.setText(wordmark);
        logo.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 12);
        hero.addView(logo, lp);

        TextView sub = Ui.text(this, "Python 3.12 解释器 · 代码编辑器", 13, Ui.MUTED, false);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.dp(this, 4);
        hero.addView(sub, sp);

        TextView version = Ui.text(this,
                "版本 " + BuildConfig.VERSION_NAME
                        + " · " + BuildConfig.EDITION, 12, Ui.BLUE_DARK, true);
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
        box.addView(Ui.divider(this));
        LinearLayout head = Ui.row(this);
        ImageView avatar = new ImageView(this);
        avatar.setImageResource(R.drawable.ic_sparkle);
        avatar.setColorFilter(Ui.BLUE_DARK);
        avatar.setBackground(Ui.bg(Ui.BLUE_SOFT, 999, this));
        int ap = Ui.dp(this, 10);
        avatar.setPadding(ap, ap, ap, ap);
        avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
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
        group.setClickable(true);
        Ui.addRipple(group, 0);
        group.setGravity(Gravity.CENTER);
        group.setMinHeight(Ui.dp(this, 44));
        group.setOnClickListener(v -> joinGroup());
        row.addView(group, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(Ui.spacer(this, 8, 1));
        TextView copy = Ui.text(this, "复制群号", 14, Ui.MUTED, true);
        copy.setClickable(true);
        Ui.addRipple(copy, 0);
        copy.setGravity(Gravity.CENTER);
        copy.setMinHeight(Ui.dp(this, 44));
        copy.setOnClickListener(v -> copyText("565310763", "群号已复制"));
        row.addView(copy, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        box.addView(row, rp);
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
                        byte[] bytes = Io.readAll(in);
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
        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                getSystemService(android.content.Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(android.content.ClipData.newPlainText("PyNova", text));
        }
        Ui.notice(this, notice);
    }

    private View section(int iconRes, String title, String body) {
        LinearLayout box = Ui.col(this);
        box.setBackground(null);
        box.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
        box.addView(Ui.divider(this));
        LinearLayout head = Ui.row(this);
        FrameLayout tile = new FrameLayout(this);
        tile.setBackground(null);
        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        iv.setColorFilter(Ui.BLUE_DARK);
        int pad = Ui.dp(this, 8);
        iv.setPadding(pad, pad, pad, pad);
        tile.addView(iv, new FrameLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36)));
        head.addView(tile, Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        head.addView(Ui.spacer(this, 10, 1));
        TextView titleView = Ui.text(this, title, 15, Ui.TEXT, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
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
     *  Manual only (tap), never auto-checks on open. */
    private View updateSection() {
        LinearLayout box = Ui.col(this);
        box.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
        box.addView(Ui.divider(this));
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
        LinearLayout.LayoutParams sp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.dp(this, 8);
        box.addView(status, sp);
        btn.setOnClickListener(v -> {
            btn.setText("检查中…");
            btn.setEnabled(false);
            new Thread(() -> {
                String result;
                String url = null;
                try {
                    java.net.HttpURLConnection conn =
                            (java.net.HttpURLConnection) new java.net.URL(
                                    "https://api.github.com/repos/"
                                            + "yuezwp-design/PyNova/releases/latest")
                                    .openConnection();
                    conn.setConnectTimeout(10000);
                    conn.setReadTimeout(10000);
                    conn.setRequestProperty("Accept",
                            "application/vnd.github+json");
                    conn.setRequestProperty("User-Agent", "PyNova");
                    String body = new String(Io.readAll(conn.getInputStream()),
                            java.nio.charset.StandardCharsets.UTF_8);
                    org.json.JSONObject o = new org.json.JSONObject(body);
                    String tag = o.optString("tag_name", "");
                    url = o.optString("html_url", "");
                    String latest = tag.startsWith("v")
                            ? tag.substring(1) : tag;
                    if (latest.isEmpty()) {
                        result = "没读到最新版本信息，稍后再试。";
                    } else if (PipCore.isNewer(latest,
                            BuildConfig.VERSION_NAME)) {
                        result = "有新版本 " + latest + "（当前 "
                                + BuildConfig.VERSION_NAME
                                + "），点这里打开 GitHub 下载。";
                    } else {
                        result = "已是最新版本 " + BuildConfig.VERSION_NAME
                                + "（GitHub 最新 " + latest + "）。";
                    }
                } catch (Exception e) {
                    result = "检查失败：网络不通或 GitHub 暂时不可用，稍后再试。";
                }
                final String text = result;
                final String link = url;
                runOnUiThread(() -> {
                    btn.setText("检查");
                    btn.setEnabled(true);
                    status.setText(text);
                    if (link != null && !link.isEmpty()
                            && text.startsWith("有新版本")) {
                        status.setClickable(true);
                        Ui.addRipple(status, 0);
                        status.setOnClickListener(x -> {
                            try {
                                startActivity(new android.content.Intent(
                                        android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse(link)));
                            } catch (Exception e) {
                                copyText(link, "下载地址已复制");
                            }
                        });
                    }
                });
            }).start();
        });
        return box;
    }

    /** Prebuilt native pack list (GitHub packs-v1), flat rows. */
    private View packSection() {
        LinearLayout box = Ui.col(this);
        box.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
        box.addView(Ui.divider(this));
        box.addView(Ui.text(this,
                "预制库包（" + PipCore.GITHUB_PACKS.length + " 个）",
                15, Ui.TEXT, true));
        TextView note = Ui.text(this,
                "原生库按需从 GitHub 下载安装（Pip → 方案），带 sha256 校验。",
                13, Ui.MUTED, false);
        note.setLineSpacing(0, 1.45f);
        LinearLayout.LayoutParams np = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        np.topMargin = Ui.dp(this, 8);
        box.addView(note, np);
        PipCore core = new PipCore(this);
        for (String[] pack : PipCore.GITHUB_PACKS) {
            LinearLayout row = Ui.row(this);
            row.setMinimumHeight(Ui.dp(this, 44));
            TextView name = Ui.text(this, pack[1], 13, Ui.TEXT, false);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(name, Ui.lp(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            long size = 0;
            try { size = Long.parseLong(pack[3]); } catch (Exception ignored) {}
            String sizeText = size >= 1024 * 1024
                    ? String.format(java.util.Locale.US, "%.1f MB",
                            size / 1048576.0)
                    : Math.max(1, size / 1024) + " KB";
            boolean installed = core.isPackInstalled(pack[0]);
            TextView meta = Ui.text(this,
                    sizeText + (installed ? " · 已安装" : ""),
                    12, installed ? Ui.GREEN : Ui.FAINT, false);
            row.addView(meta);
            box.addView(row);
        }
        return box;
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.recreateIfThemeStale(this);
    }
}
