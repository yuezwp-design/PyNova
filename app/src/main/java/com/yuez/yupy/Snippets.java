package com.yuez.yupy;

/**
 * Built-in code library: 90 short, everyday forms only (the way people
 * actually type them: "if :", "for i in range():", one-liners),
 * ordered by practicality (most-used first, both overall and inside
 * each category). No pass skeletons or trailing demo lines. "$0"
 * marks where the cursor lands after insertion -- always the spot
 * that must be filled first (e.g. the ternary condition); it is
 * stripped before inserting. Tap a row and it inserts at the cursor
 * immediately. Built-ins are editable: user edits are stored as
 * overrides (snippets_overrides.json) and can be reset to default.
 */
final class Snippets {
    static final String[] CATEGORIES = {"全部", "我的", "控制", "函数", "字符", "列表", "文件", "网络", "数据", "工具", "模板", "动作"};

    private static final String[][] BASE = {
            {"工具", "input 转 int", "n = int(input('$0'))\n"},
            {"工具", "print", "print($0)\n"},
            {"工具", "input 输入", "input('$0')\n"},
            {"控制", "if", "if $0:\n"},
            {"控制", "for range", "for i in range($0):\n"},
            {"控制", "for 遍历", "for item in $0:\n"},
            {"列表", "append 添加", "items.append($0)\n"},
            {"控制", "while", "while $0:\n"},
            {"列表", "len 长度", "len($0)\n"},
            {"函数", "函数定义", "def $0():\n"},
            {"文件", "with 读文件", "with open('$0', encoding='utf-8') as f:\n    text = f.read()\n"},
            {"工具", "try / except", "try:\n    $0\nexcept Exception as e:\n    print(e)\n"},
            {"工具", "main 入口", "if __name__ == '__main__':\n    $0\n"},
            {"列表", "字典键值", "keys = list(data.keys())\nvalues = list(data.values())$0\n"},
            {"字符", "f-string", "text = f'{$0}'\n"},
            {"列表", "any / all", "any($0 for x in items)\n"},
            {"列表", "列表推导式", "[x for x in $0]\n"},
            {"列表", "dict.get", "data.get('$0', '')\n"},
            {"文件", "with 写文件", "with open('$0', 'w', encoding='utf-8') as f:\n    f.write(text)\n"},
            {"文件", "读文件", "with open('$0', encoding='utf-8') as f:\n    text = f.read()\n"},
            {"文件", "写文件", "with open('$0', 'w', encoding='utf-8') as f:\n    f.write(text)\n"},
            {"字符", "find 查找位置", "text.find('$0')\n"},
            {"字符", "split", "parts = text.split('$0')\n"},
            {"字符", "join", "text = '$0'.join(parts)\n"},
            {"控制", "range 步长", "for i in range(0, $0, 2):\n"},
            {"控制", "for enumerate", "for i, item in enumerate($0):\n"},
            {"控制", "elif / else", "elif $0:\n"},
            {"列表", "解包赋值", "a, b = $0\n"},
            {"控制", "三元表达式", "x = a if $0 else b\n"},
            {"列表", "sorted 按键", "sorted(items, key=lambda x: x[$0])\n"},
            {"函数", "lambda", "f = lambda x: $0\n"},
            {"函数", "类定义", "class $0:\n"},
            {"函数", "__init__", "def __init__(self, $0):\n"},
            {"列表", "sort 原地排序", "items.sort(key=lambda x: x[$0])\n"},
            {"列表", "sorted 排序", "sorted($0, reverse=True)\n"},
            {"列表", "zip", "for a, b in zip($0, ys):\n"},
            {"列表", "字典更新", "data.update($0)\n"},
            {"列表", "字典遍历", "for k, v in $0.items():\n"},
            {"字符", "strip", "text = text.strip($0)\n"},
            {"字符", "replace", "text = text.replace('$0', '')\n"},
            {"文件", "JSON 字符串", "import json\ntext = json.dumps($0, ensure_ascii=False)\n"},
            {"文件", "JSON 读取", "import json\nwith open('$0', encoding='utf-8') as f:\n    data = json.load(f)\n"},
            {"文件", "JSON 写入", "import json\nwith open('$0', 'w', encoding='utf-8') as f:\n    json.dump(data, f, ensure_ascii=False, indent=2)\n"},
            {"控制", "match", "match $0:\n    case _:\n        pass\n"},
            {"函数", "类型判断", "isinstance($0, str)\n"},
            {"函数", "默认参数", "def func(a=$0):\n"},
            {"函数", "*args / **kwargs", "def func(*args, **kwargs):\n    $0\n"},
            {"函数", "super 初始化", "super().__init__($0)\n"},
            {"函数", "继承", "class Child($0):\n"},
            {"函数", "yield", "yield $0\n"},
            {"列表", "字典推导式", "{k: v for k, v in $0}\n"},
            {"列表", "反转", "list(reversed($0))\n"},
            {"列表", "切片", "items[$0:]\n"},
            {"列表", "去重", "list(dict.fromkeys($0))\n"},
            {"列表", "Counter 计数", "from collections import Counter\nCounter($0)\n"},
            {"文件", "路径存在", "import os\nos.path.exists('$0')\n"},
            {"文件", "路径拼接", "import os\nos.path.join($0, name)\n"},
            {"文件", "列目录", "import os\nos.listdir('$0')\n"},
            {"文件", "创建目录", "import os\nos.makedirs('$0', exist_ok=True)\n"},
            {"文件", "逐行读取", "with open('$0', encoding='utf-8') as f:\n    for line in f:\n        print(line.rstrip())\n"},
            {"文件", "追加写入", "with open('$0', 'a', encoding='utf-8') as f:\n    f.write(line + '\\n')\n"},
            {"文件", "CSV 读取", "import csv\nwith open('$0', newline='', encoding='utf-8') as f:\n    rows = list(csv.DictReader(f))\n"},
            {"网络", "请求头", "import requests\nresp = requests.get(url, headers={'User-Agent': '$0'}, timeout=10)\n"},
            {"网络", "requests GET", "import requests\nresp = requests.get('$0', timeout=10)\n"},
            {"网络", "requests JSON", "import requests\ndata = requests.get('$0', timeout=10).json()\n"},
            {"网络", "requests POST", "import requests\nresp = requests.post('$0', json=data, timeout=10)\n"},
            {"网络", "请求参数", "import requests\nresp = requests.get(url, params={'q': $0}, timeout=10)\n"},
            {"网络", "下载文件", "import requests\ndata = requests.get('$0', timeout=30).content\nopen('file.bin', 'wb').write(data)\n"},
            {"字符", "正则替换", "import re\nre.sub(r'$0', '', text)\n"},
            {"字符", "正则查找", "import re\nre.findall(r'$0', text)\n"},
            {"字符", "startswith / endswith", "name.endswith('$0')\n"},
            {"字符", "in 查找", "'$0' in text\n"},
            {"字符", "大小写", "text = text.upper()  # 转小写用 text.lower()$0\n"},
            {"工具", "打乱列表", "import random\nrandom.shuffle($0)\n"},
            {"工具", "随机整数", "import random\nrandom.randint(1, $0)\n"},
            {"工具", "随机选择", "import random\nrandom.choice($0)\n"},
            {"工具", "sleep 等待", "import time\ntime.sleep($0)\n"},
            {"工具", "当前时间", "from datetime import datetime\nnow = datetime.now().strftime('%Y-%m-%d %H:%M:%S')$0\n"},
            {"工具", "计时", "import time\nstart = time.time()\n$0\n"},
            {"工具", "int 转换", "int($0)\n"},
            {"数据", "最小值", "min($0)\n"},
            {"数据", "最大值", "max($0)\n"},
            {"数据", "求和平均", "avg = sum($0) / len(nums)\n"},
            {"数据", "分组统计", "groups.setdefault(key, []).append($0)\n"},
            {"数据", "pandas 读 CSV（需先装库包）", "import pandas as pd\ndf = pd.read_csv('$0')\n"},
            {"数据", "numpy 数组", "import numpy as np\na = np.array($0)\n"},
            {"数据", "numpy 统计", "print(a.mean(), a.sum(), a.max())$0\n"},
            {"数据", "matplotlib 画图", "import matplotlib.pyplot as plt\nplt.plot($0)\nplt.savefig('chart.png')\n"},
            {"工具", "tqdm 进度条", "from tqdm import tqdm\nfor item in tqdm($0):\n"},
            {"工具", "命令行参数", "import sys\nsys.argv[$0:]\n"},
    };

    /** Base (most practical first) + extra templates/actions. */
    static final String[][] BUILTIN = merge();

    private static String[][] merge() {
        String[][] out = new String[BASE.length
                + SnippetsExtra.EXTRA.length][];
        System.arraycopy(BASE, 0, out, 0, BASE.length);
        System.arraycopy(SnippetsExtra.EXTRA, 0, out,
                BASE.length, SnippetsExtra.EXTRA.length);
        return out;
    }
}
