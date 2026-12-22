package com.yuez.yupy;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.EditText;
import android.widget.TextView;

public class ExamplesActivity extends Activity {
    private Runnable renderRows;
    private int lastExamplesColumns293;
    // Landscape22: column-tier rebuilds lost the list
    // scroll position on split-screen drags.
    private ScrollView examplesScrollL22;
    private final Runnable searchRender = () -> {
        if (renderRows != null) renderRows.run();
    };
    private final android.os.Handler searchHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    // Lowercased search text / line count / icon per example,
    // computed once: render used to re-concat and re-lowercase
    // every example's full code on every keystroke.
    private static String[] searchTextCache;
    private static int[] lineCountCache;
    private static int[] iconCache;
    private static final String[][] EXAMPLES = {
            {"你好世界.py", "入门", "print(\"你好，PyNova！\")\nprint(1 + 1)\n"},
            {"猜数字.py", "input 输入与循环",
                    "import random\n\nanswer = random.randint(1, 100)\nprint(\"我心里想了一个 1-100 的数字\")\n"
                            + "while True:\n    try:\n        guess = int(input(\"猜猜看：\"))\n    except EOFError:\n        print('已退出')\n        break\n    except ValueError:\n        print(\"请输入数字\")\n        continue\n"
                            + "    if guess < answer:\n        print(\"太小了\")\n"
                            + "    elif guess > answer:\n        print(\"太大了\")\n"
                            + "    else:\n        print(\"猜对了！\")\n        break\n"},
            {"九九乘法表.py", "嵌套循环",
                    "for i in range(1, 10):\n    row = \"\"\n    for j in range(1, i + 1):\n"
                            + "        row += f\"{j}x{i}={i * j}\\t\"\n    print(row)\n"},
            {"斐波那契.py", "函数与递归",
                    "def fib(n):\n    if n < 2:\n        return n\n    return fib(n - 1) + fib(n - 2)\n\n"
                            + "for i in range(15):\n    print(i, fib(i))\n"},
            {"读写文件.py", "文件操作",
                    "import os\n\nwith open(\"note.txt\", \"w\", encoding=\"utf-8\") as f:\n"
                            + "    f.write(\"PyNova 写下的第一行\\n\")\n\n"
                            + "with open(\"note.txt\", \"r\", encoding=\"utf-8\") as f:\n"
                            + "    print(f.read())\n"
                            + "print('文件在', os.path.join(os.getcwd(), 'note.txt'))\n"},
            {"网络请求.py", "requests 预置包",
                    "import requests\n\ntry:\n    resp = requests.get('https://example.com', timeout=10)\n"
                            + "    print('状态码', resp.status_code)\n    print(resp.text[:200])\n"
                            + "except requests.RequestException as e:\n    print('网络请求失败：', e)\n"},
            {"类与对象.py", "面向对象",
                    "class Dog:\n    def __init__(self, name):\n        self.name = name\n\n"
                            + "    def bark(self):\n        print(f\"{self.name}: 汪汪！\")\n\n"
                            + "dog = Dog(\"小黄\")\ndog.bark()\n"},
            {"列表推导.py", "Python 风格写法",
                    "squares = [x * x for x in range(10)]\nprint(squares)\n"
                            + "evens = [x for x in range(20) if x % 2 == 0]\nprint(evens)\n"},
            {"numpy 入门.py", "数值计算 · 已预置", "import numpy as np\n\na = np.arange(1, 13).reshape(3, 4)\nprint(a)\nprint('平均值', a.mean())\nprint('每列最大值', a.max(axis=0))\n"},
            {"画折线图.py", "matplotlib · 已预置", "import os\nimport matplotlib\nmatplotlib.use('Agg')\nimport matplotlib.pyplot as plt\n\nx = list(range(10))\nplt.plot(x, [i * i for i in x])\nplt.savefig('chart.png')\nprint('已保存', os.path.join(os.getcwd(), 'chart.png'))\n"},
            {"进度条.py", "tqdm · 已预置", "from tqdm import tqdm\nimport time\n\nfor _ in tqdm(range(100), desc='处理中'):\n    time.sleep(0.02)\nprint('完成')\n"},
            {"彩色输出.py", "colorama · 已预置", "from colorama import Fore, Back, Style\n\nprint(Fore.RED + '红色文字' + Style.RESET_ALL)\nprint(Fore.GREEN + '绿色文字' + Style.RESET_ALL)\nprint(Back.BLUE + Fore.WHITE + '蓝底白字' + Style.RESET_ALL)\n"},
            {"GUI 布局.py", "pynova_gui 真窗口",
                    "import pynova_gui as gui\n\nw = gui.Window('布局示例')\nw.rect(20, 20, 320, 90, color='#E9E9E5')\nw.label(36, 36, '你好，PyNova', size=24)\nw.label(36, 72, '点了 0 次', id='n')\ncount = [0]\n\ndef tap():\n    count[0] += 1\n    w.set_text('n', f'点了 {count[0]} 次')\n\nw.button(20, 140, 150, 52, '点我', on_click=tap)\nw.circle(290, 166, 26, color='#A18B4E')\nw.show()\nprint('窗口已关闭')\n"},
            {"小游戏接球.py", "pynova_game · pygame 风格小 API（非 pygame）",
                    "# PyNova 小游戏 API：pygame 风格子集，不是 pygame 本体\n"
                            + "# （pygame/Kivy 没有 Android 轮子，装不进来）。\n"
                            + "# 手指左右滑移动挡板接球，按返回键退出。\n"
                            + "import random\nimport pynova_game as game\n\n"
                            + "game.init()\n"
                            + "screen = game.display.set_mode((360, 640))\n"
                            + "game.display.set_caption('接球小游戏')\n"
                            + "clock = game.time.Clock()\n"
                            + "font = game.font.Font(None, 28)\n"
                            + "paddle = game.Rect(140, 580, 80, 14)\n"
                            + "ball_x, ball_y = 180, 120\n"
                            + "vx, vy = 3, 4\n"
                            + "score = 0\nrunning = True\n"
                            + "while running:\n"
                            + "    for e in game.event.get():\n"
                            + "        if e.type == game.QUIT:\n"
                            + "            running = False\n"
                            + "        elif e.type in (game.MOUSEBUTTONDOWN, game.MOUSEMOTION):\n"
                            + "            paddle.x = max(0, min(280, e.pos[0] - 40))\n"
                            + "    ball_x += vx\n    ball_y += vy\n"
                            + "    if ball_x < 12 or ball_x > 348:\n        vx = -vx\n"
                            + "    if ball_y < 12:\n        vy = abs(vy)\n"
                            + "    if paddle.collidepoint((ball_x, ball_y + 12)) and vy > 0:\n"
                            + "        vy = -abs(vy)\n        score += 1\n"
                            + "        vx = max(-6, min(6, vx + random.choice([-1, 0, 1])))\n"
                            + "    if ball_y > 660:\n"
                            + "        ball_x, ball_y, vy = 180, 120, 4\n"
                            + "    screen.fill((24, 26, 32))\n"
                            + "    game.draw.circle(screen, (240, 240, 240), (ball_x, ball_y), 12)\n"
                            + "    game.draw.rect(screen, (240, 200, 90), paddle, border_radius=7)\n"
                            + "    text = font.render(f'得分 {score}', True, (255, 255, 255))\n"
                            + "    screen.blit(text, (16, 16))\n"
                            + "    game.display.flip()\n"
                            + "    clock.tick(30)\n"
                            + "game.quit()\nprint('游戏结束，得分', score)\n"},
            {"tkinter 窗口.py", "tkinter 兼容层 · 常用控件子集",
                    "# PyNova 内置 tkinter 兼容层（不是桌面版 Tk）：常用控件子集\n"
                            + "# 支持 Label/Button/Entry/Checkbutton/Radiobutton/Listbox/\n"
                            + "# Scale/Canvas 与 ttk.Combobox/Progressbar，pack/grid/place 布局。\n"
                            + "# 输入框点按后用系统输入框编辑，下拉点按后用系统列表选。\n"
                            + "import tkinter as tk\nfrom tkinter import ttk\n\n"
                            + "root = tk.Tk()\nroot.title('tkinter 兼容层示例')\n\n"
                            + "name = tk.StringVar(value='小明')\nagree = tk.BooleanVar(value=False)\n\n"
                            + "tk.Label(root, text='你好，tkinter 兼容层', font=('Arial', 16)).pack(pady=8)\n"
                            + "tk.Entry(root, textvariable=name).pack(fill='x', padx=20)\n"
                            + "result = tk.Label(root, text='点下面的按钮打招呼')\nresult.pack(pady=6)\n\n"
                            + "def greet():\n    result.config(text=f'你好，{name.get()}！同意={agree.get()}')\n\n"
                            + "tk.Button(root, text='打招呼', command=greet).pack(pady=4)\n"
                            + "tk.Checkbutton(root, text='我同意', variable=agree).pack()\n"
                            + "tk.Scale(root, from_=0, to=100, label='音量').pack()\n"
                            + "combo = ttk.Combobox(root, values=['红色', '绿色', '蓝色'])\ncombo.current(0)\ncombo.pack(pady=6)\n"
                            + "root.mainloop()\nprint('窗口已关闭')\n"},
    };

    /** Icon by what the example teaches, stable under search
     *  filtering (the old index rotation gave download/refresh
     *  glyphs to unrelated examples and changed on filter). */
    private static int iconFor(String[] ex) {
        String all = ex[0] + ex[1] + ex[2];
        if (all.contains("matplotlib") || all.contains("画")) {
            return R.drawable.ic_image;
        }
        if (all.contains("numpy") || all.contains("数值")) {
            return R.drawable.ic_context;
        }
        if (all.contains("tqdm") || all.contains("进度")) {
            return R.drawable.ic_refresh;
        }
        if (all.contains("colorama") || all.contains("彩色")) {
            return R.drawable.ic_palette;
        }
        if (all.contains("GUI") || all.contains("窗口")) {
            return R.drawable.ic_expand;
        }
        if (all.contains("class ") || all.contains("类")) {
            return R.drawable.ic_outline;
        }
        if (all.contains("def ") || all.contains("函数")) {
            return R.drawable.ic_fn;
        }
        return R.drawable.ic_code;
    }

    @Override
    protected void onDestroy() {
        searchHandler.removeCallbacks(searchRender);
        super.onDestroy();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        // Top bar aligns with the 760dp search/list column
        // instead of spanning a tablet edge to edge.
        Ui.applySidePad(root,
                () -> Ui.capForWidth(this, 760, 960));
        root.addView(Ui.topBar(this, "示例", "点任意示例，在编辑器里打开", true),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));
        EditText search = Ui.input(this, "搜索示例", "");
        // Landscape20: the only search field with no clear
        // button (Pip/Snippets/Learn all have one); a long
        // query in a narrow pane meant deleting by hand.
        LinearLayout searchWrap = Ui.row(this);
        searchWrap.setGravity(android.view.Gravity.CENTER_VERTICAL);
        searchWrap.setPadding(Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 10),
                Ui.dp(this, Ui.PAGE_PAD), 0);
        searchWrap.addView(search, Ui.lp(
                0, Ui.dp(this, 48), 1));
        android.widget.ImageView clearSearchL20 =
                Ui.iconBtn(this, R.drawable.ic_close,
                        "清除搜索");
        clearSearchL20.setVisibility(View.GONE);
        clearSearchL20.setOnClickListener(
                vClearL20 -> search.setText(""));
        searchWrap.addView(clearSearchL20);
        root.addView(Ui.centered(this, searchWrap,
                () -> Ui.capForWidth(this, 760, 960)));

        ScrollView scroll = new ScrollView(this);
        examplesScrollL22 = scroll;
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = Ui.col(this);
        list.setPadding(Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 8), Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 24));
        scroll.addView(Ui.centered(this, list,
                () -> Ui.capForWidth(this, 760, 960)));
        root.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        // Compact-height trim re-derived on layout (297):
        // top bar + 48dp search + pads ate ~106dp of a
        // 360dp phone-landscape window; rotating kept the
        // tall chrome baked at open.
        root.addOnLayoutChangeListener(
                (exV297, exL297, exT297, exR297, exB297,
                        exOl297, exOt297, exOr297, exOb297) -> {
                    boolean exCompact297 =
                            Ui.isCompactHeight(this);
                    int exSearchH297 = Ui.dp(this,
                            exCompact297 ? 44 : 48);
                    ViewGroup.LayoutParams exSearchLp297 =
                            search.getLayoutParams();
                    if (exSearchLp297 != null
                            && exSearchLp297.height
                                    != exSearchH297) {
                        exSearchLp297.height = exSearchH297;
                        search.setLayoutParams(exSearchLp297);
                    }
                    int exWrapTop297 = Ui.dp(this,
                            exCompact297 ? 6 : 10);
                    if (searchWrap.getPaddingTop()
                            != exWrapTop297) {
                        searchWrap.setPadding(
                                Ui.dp(this, Ui.PAGE_PAD),
                                exWrapTop297,
                                Ui.dp(this, Ui.PAGE_PAD), 0);
                    }
                    int exListTop297 = Ui.dp(this,
                            exCompact297 ? 4 : 8);
                    if (list.getPaddingTop() != exListTop297) {
                        list.setPadding(
                                Ui.dp(this, Ui.PAGE_PAD),
                                exListTop297,
                                Ui.dp(this, Ui.PAGE_PAD),
                                Ui.dp(this, 24));
                    }
                });

        Runnable[] render = new Runnable[1];
        render[0] = () -> {
            list.removeAllViews();
            String q = search.getText().toString().trim()
                    .toLowerCase(java.util.Locale.ROOT);
            if (searchTextCache == null) {
                searchTextCache = new String[EXAMPLES.length];
                lineCountCache = new int[EXAMPLES.length];
                iconCache = new int[EXAMPLES.length];
                for (int j = 0; j < EXAMPLES.length; j++) {
                    String[] e = EXAMPLES[j];
                    searchTextCache[j] = (e[0] + e[1] + e[2])
                            .toLowerCase(java.util.Locale.ROOT);
                    // split("\\n").length without the regex
                    // compile + segment array per example
                    // (295 hot-path), trailing-empty drop
                    // included: "" -> 1, all-newlines -> 0.
                    lineCountCache[j] = splitLineCount(e[2]);
                    iconCache[j] = iconFor(e);
                }
            }
            int shown = 0;
            java.util.List<View> rows = new java.util.ArrayList<>();
            for (int i = 0; i < EXAMPLES.length; i++) {
                String[] ex = EXAMPLES[i];
                int icon = iconCache[i];
                if (!q.isEmpty() && !searchTextCache[i].contains(q)) {
                    continue;
                }
                shown++;
                int lines = lineCountCache[i];
                rows.add(Ui.listRow(this, icon, ex[0],
                        ex[1] + " · " + lines + " 行", () -> {
                    Intent data = new Intent();
                    data.putExtra("name", ex[0]);
                    data.putExtra("code", ex[2]);
                    setResult(RESULT_OK, data);
                    finish();
                }, null));
            }
            Ui.addRows(list, rows, Ui.columnCount(this));
            if (shown == 0) {
                TextView empty = Ui.text(this, "没有匹配的示例",
                        14, Ui.MUTED, false);
                empty.setPadding(0, Ui.dp(this, 24), 0, 0);
                // Centre in the wide cap (landscape14).
                empty.setGravity(android.view.Gravity.CENTER);
                list.addView(empty, Ui.lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                // Landscape22: the empty state was a dead
                // end in the list area (the only clear was
                // the small icon up in the search row,
                // off-screen in compact landscape once the
                // list had scrolled); offer it here too.
                if (!q.isEmpty()) {
                    TextView clearEmptyL22 = Ui.button(this,
                            "清空搜索", false);
                    clearEmptyL22.setOnClickListener(
                            v -> search.setText(""));
                    LinearLayout.LayoutParams clearLpL22 =
                            Ui.lp(ViewGroup.LayoutParams
                                            .MATCH_PARENT,
                                    ViewGroup.LayoutParams
                                            .WRAP_CONTENT);
                    clearLpL22.topMargin = Ui.dp(this, 12);
                    list.addView(Ui.capped(this,
                            clearEmptyL22, 560), clearLpL22);
                }
            }
        };
        renderRows = render[0];
        lastExamplesColumns293 = Ui.columnCount(this);
        render[0].run();
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c,
                    int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence c,
                    int a, int b, int d) {}
            @Override public void afterTextChanged(
                    android.text.Editable e) {
                clearSearchL20.setVisibility(e.length() == 0
                        ? View.GONE : View.VISIBLE);
                // Debounce like Learn/Snippets: rebuilding the
                // whole list per keystroke janked while typing.
                searchHandler.removeCallbacks(searchRender);
                searchHandler.postDelayed(searchRender, 120);
            }
        });
        setContentView(root);
        Ui.safeBottom(root);
        Ui.enterChildren(list, 10);
    }

    private static int splitLineCount(String code) {
        int end = code.length();
        while (end > 0 && code.charAt(end - 1) == '\n') end--;
        if (end == 0) return code.isEmpty() ? 1 : 0;
        int lines = 1;
        for (int i = 0; i < end; i++) {
            if (code.charAt(i) == '\n') lines++;
        }
        return lines;
    }

    @Override
    public void onConfigurationChanged(
            android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Rotation flips column count without losing search;
        // keyboard/split drags within one tier used to rebuild
        // the whole list (and lose scroll) on every config
        // event, and 720->1080dp never gained the third
        // column because twoColumn stayed true (vc293).
        int colsEx293 = Ui.columnCount(this);
        if (colsEx293 != lastExamplesColumns293) {
            lastExamplesColumns293 = colsEx293;
            if (renderRows != null) {
                int exYL22 = examplesScrollL22 == null ? 0
                        : examplesScrollL22.getScrollY();
                renderRows.run();
                if (examplesScrollL22 != null && exYL22 > 0) {
                    examplesScrollL22.post(() ->
                            examplesScrollL22.scrollTo(
                                    0, exYL22));
                }
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.recreateIfThemeStale(this);
    }
}
