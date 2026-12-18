package com.yuez.yupy;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;

public class ExamplesActivity extends Activity {
    private static final String[][] EXAMPLES = {
            {"你好世界.py", "入门", "print(\"你好，PyNova！\")\nprint(1 + 1)\n"},
            {"猜数字.py", "input 输入与循环",
                    "import random\n\nanswer = random.randint(1, 100)\nprint(\"我心里想了一个 1-100 的数字\")\n"
                            + "while True:\n    try:\n        guess = int(input(\"猜猜看：\"))\n    except ValueError:\n        print(\"请输入数字\")\n        continue\n"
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
                    "with open(\"note.txt\", \"w\", encoding=\"utf-8\") as f:\n"
                            + "    f.write(\"PyNova 写下的第一行\\n\")\n\n"
                            + "with open(\"note.txt\", \"r\", encoding=\"utf-8\") as f:\n"
                            + "    print(f.read())\n"},
            {"网络请求.py", "requests 预置包",
                    "import requests\n\nresp = requests.get(\"https://example.com\", timeout=10)\n"
                            + "print(\"状态码\", resp.status_code)\nprint(resp.text[:200])\n"},
            {"类与对象.py", "面向对象",
                    "class Dog:\n    def __init__(self, name):\n        self.name = name\n\n"
                            + "    def bark(self):\n        print(f\"{self.name}: 汪汪！\")\n\n"
                            + "dog = Dog(\"小黄\")\ndog.bark()\n"},
            {"列表推导.py", "Python 风格写法",
                    "squares = [x * x for x in range(10)]\nprint(squares)\n"
                            + "evens = [x for x in range(20) if x % 2 == 0]\nprint(evens)\n"},
            {"numpy 入门.py", "数值计算 · 已预置", "import numpy as np\n\na = np.arange(1, 13).reshape(3, 4)\nprint(a)\nprint('平均值', a.mean())\nprint('每列最大值', a.max(axis=0))\n"},
            {"画折线图.py", "matplotlib · 已预置", "import matplotlib\nmatplotlib.use('Agg')\nimport matplotlib.pyplot as plt\n\nx = list(range(10))\nplt.plot(x, [i * i for i in x])\nplt.savefig('chart.png')\nprint('已保存 chart.png，在项目目录里')\n"},
            {"进度条.py", "tqdm · 已预置", "from tqdm import tqdm\nimport time\n\nfor _ in tqdm(range(100), desc='处理中'):\n    time.sleep(0.02)\nprint('完成')\n"},
            {"彩色输出.py", "colorama · 已预置", "from colorama import Fore, Back, Style\n\nprint(Fore.RED + '红色文字' + Style.RESET_ALL)\nprint(Fore.GREEN + '绿色文字' + Style.RESET_ALL)\nprint(Back.BLUE + '蓝底白字' + Style.RESET_ALL)\n"},
    };

    private static final int[] ICONS = {
            R.drawable.ic_play, R.drawable.ic_bulb, R.drawable.ic_layers, R.drawable.ic_refresh,
            R.drawable.ic_file, R.drawable.ic_download, R.drawable.ic_package, R.drawable.ic_code,
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        root.addView(Ui.topBar(this, "示例", "点任意示例，在编辑器里打开", true),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = Ui.col(this);
        list.setPadding(Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 8), Ui.dp(this, Ui.PAGE_PAD), Ui.dp(this, 24));
        scroll.addView(list);
        root.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        int i = 0;
        for (String[] ex : EXAMPLES) {
            int icon = ICONS[i++ % ICONS.length];
            int lines = ex[2].split("\n").length;
            list.addView(Ui.listRow(this, icon, ex[0], ex[1] + " · " + lines + " 行", () -> {
                Intent data = new Intent();
                data.putExtra("name", ex[0]);
                data.putExtra("code", ex[2]);
                setResult(RESULT_OK, data);
                finish();
            }, null));
        }
        setContentView(root);
        Ui.safeBottom(root);
        Ui.enterChildren(list, 10);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.recreateIfThemeStale(this);
    }
}
