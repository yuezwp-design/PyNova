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
            {"浏览器抓页面.py", "pynova_browser · playwright 写法",
                    "# playwright 同款写法，抓 JS 渲染后的页面\n"
                            + "from pynova_browser import sync_playwright\n\n"
                            + "with sync_playwright() as pw:\n"
                            + "    browser = pw.chromium.launch()\n"
                            + "    page = browser.new_page()\n"
                            + "    page.goto('https://example.com')\n"
                            + "    print(page.title())\n"
                            + "    print(page.inner_text('body')[:120])\n"
                            + "    browser.close()\n"},
            {"浏览器填表单.py", "pynova_browser · fill/click",
                    "from pynova_browser import sync_playwright\n\n"
                            + "with sync_playwright() as pw:\n"
                            + "    page = pw.chromium.launch().new_page()\n"
                            + "    page.set_content('<input id=n><button id=b>\u6253\u62db\u547c</button>'\n"
                            + "                     '<p id=r></p><script>b.onclick=()=>r.textContent=\"\u4f60\u597d\"+n.value</script>')\n"
                            + "    page.fill('#n', '\u5c0f\u660e')\n"
                            + "    page.click('#b')\n"
                            + "    print(page.inner_text('#r'))\n"},
            {"浏览器配置打开.py", "pynova_browser · 浏览器配置",
                    "# 自动用抽屉「浏览器」里的第一个配置；没有配置就用默认指纹\n"
                            + "from pynova_browser import sync_playwright, list_profiles\n\n"
                            + "profiles = list_profiles()\n"
                            + "name = profiles[0]['name'] if profiles else None\n"
                            + "print('使用配置:', name or '默认（先去抽屉浏览器新建配置）')\n"
                            + "with sync_playwright() as pw:\n"
                            + "    browser = pw.chromium.launch()\n"
                            + "    ctx = browser.new_context(profile=name)\n"
                            + "    page = ctx.new_page()\n"
                            + "    page.goto('https://example.com')\n"
                            + "    print(page.evaluate('navigator.userAgent'))\n"
                            + "    print(page.evaluate('navigator.language'))\n"
                            + "    browser.close()\n"},
            {"浏览器拦截请求.py", "pynova_browser · route",
                    "from pynova_browser import sync_playwright\n\n"
                            + "with sync_playwright() as pw:\n"
                            + "    page = pw.chromium.launch().new_page()\n"
                            + "    page.route('**/api/data', body='{\"msg\": \"拦截成功\"}')\n"
                            + "    page.set_content('<p id=r>加载中</p><script>'\n"
                            + "                     'fetch(\"/api/data\").then(r=>r.text())'\n"
                            + "                     '.then(t=>r.textContent=t)</script>')\n"
                            + "    page.wait_for_timeout(800)\n"
                            + "    print(page.inner_text('#r'))\n"},
            {"浏览器截图.py", "pynova_browser · screenshot",
                    "import os\nfrom pynova_browser import sync_playwright\n\n"
                            + "with sync_playwright() as pw:\n"
                            + "    page = pw.chromium.launch().new_page()\n"
                            + "    page.goto('https://example.com')\n"
                            + "    path = os.path.join(os.getcwd(), 'page.png')\n"
                            + "    page.screenshot(path=path, full_page=True)\n"
                            + "    print('已保存', path)\n"},
            {"Kivy 计数器.py", "kivy 平替 · App/BoxLayout/Button",
                    "# Kivy 写法子集（非 Kivy 本体），改属性后 refresh()\n"
                            + "from kivy.app import App\n"
                            + "from kivy.uix.boxlayout import BoxLayout\n"
                            + "from kivy.uix.label import Label\n"
                            + "from kivy.uix.button import Button\n"
                            + "from kivy.uix.textinput import TextInput\n\n"
                            + "class CounterApp(App):\n"
                            + "    title = 'Kivy 计数器'\n"
                            + "    def build(self):\n"
                            + "        self.count = 0\n"
                            + "        root = BoxLayout(orientation='vertical', padding=16, spacing=10)\n"
                            + "        self.label = Label(text='点了 0 次', font_size=24)\n"
                            + "        self.input = TextInput(hint_text='输入名字', multiline=False)\n"
                            + "        btn = Button(text='点我')\n"
                            + "        btn.bind(on_press=self.tap)\n"
                            + "        root.add_widget(self.label)\n"
                            + "        root.add_widget(self.input)\n"
                            + "        root.add_widget(btn)\n"
                            + "        return root\n"
                            + "    def tap(self, *_):\n"
                            + "        self.count += 1\n"
                            + "        name = self.input.text or '朋友'\n"
                            + "        self.label.text = f'{name} 点了 {self.count} 次'\n\n"
                            + "CounterApp().run()\nprint('窗口已关闭')\n"},
            {"小游戏图片精灵.py", "pynova_game · image/sprite/transform",
                    "# 图片加载+精灵碰撞：手指移动小方块碰到圆得分\n"
                            + "import os\nfrom PIL import Image\n"
                            + "import pynova_game as game\n\n"
                            + "Image.new('RGB', (48, 48), (240, 200, 90)).save('hero.png')\n"
                            + "game.init()\n"
                            + "screen = game.display.set_mode((360, 640))\n"
                            + "game.display.set_caption('图片精灵')\n"
                            + "clock = game.time.Clock()\n"
                            + "hero = game.sprite.Sprite()\n"
                            + "hero.image = game.image.load('hero.png')\n"
                            + "hero.rect = game.Rect(150, 500, 48, 48)\n"
                            + "target = game.sprite.Sprite()\n"
                            + "target.rect = game.Rect(160, 120, 40, 40)\n"
                            + "group = game.sprite.Group(target)\n"
                            + "score = 0\nrunning = True\n"
                            + "while running:\n"
                            + "    for e in game.event.get():\n"
                            + "        if e.type == game.QUIT:\n"
                            + "            running = False\n"
                            + "        elif e.type in (game.MOUSEBUTTONDOWN, game.MOUSEMOTION):\n"
                            + "            hero.rect.x = e.pos[0] - 24\n"
                            + "            hero.rect.y = e.pos[1] - 24\n"
                            + "    if game.sprite.spritecollide(hero, group, False):\n"
                            + "        score += 1\n"
                            + "        target.rect.x = (target.rect.x + 97) % 300\n"
                            + "        target.rect.y = 80 + (score * 53) % 300\n"
                            + "    screen.fill((24, 26, 32))\n"
                            + "    game.draw.ellipse(screen, (120, 200, 120), target.rect)\n"
                            + "    screen.blit(hero.image, hero.rect)\n"
                            + "    game.display.flip()\n"
                            + "    clock.tick(30)\n"
                            + "game.quit()\nprint('得分', score)\n"},
            {"ML 推理.py", "pynova_ml · ONNX 推理/后处理",
                    "# 把电脑导出的 model.onnx 放到当前目录即可真推理\n"
                            + "import os\nimport pynova_ml as ml\n\n"
                            + "print('推理后端:', ml.available_providers())\n"
                            + "print('softmax 示例:', ml.topk([0.1, 2.0, 0.5], k=2))\n"
                            + "if os.path.exists('model.onnx'):\n"
                            + "    model = ml.load_onnx('model.onnx')\n"
                            + "    print('输入:', model.input_info())\n"
                            + "    print('输出:', model.output_info())\n"
                            + "else:\n"
                            + "    print('未找到 model.onnx：训练在电脑完成，导出 .onnx 拷到这里再跑')\n"},
            {"视频抽帧做GIF.py", "pynova_video · 抽帧/GIF",
                    "# 有 video.mp4 就真抽帧；没有就用图片做 GIF 演示\n"
                            + "import os\nimport pynova_video as video\n"
                            + "from PIL import Image\n\n"
                            + "if os.path.exists('video.mp4'):\n"
                            + "    print(video.probe('video.mp4'))\n"
                            + "    print(video.extract_frame('video.mp4', 1.0, 'frame.jpg'))\n"
                            + "frames = []\n"
                            + "for i, color in enumerate([(240, 200, 90), (120, 200, 120), (100, 150, 240)]):\n"
                            + "    p = f'gif_{i}.png'\n"
                            + "    Image.new('RGB', (160, 120), color).save(p)\n"
                            + "    frames.append(p)\n"
                            + "print('已生成', video.images_to_gif(frames, 'demo.gif', duration=400))\n"},
            {"音频生成播放.py", "pynova_audio · 生成/播放 WAV",
                    "import pynova_audio as audio\n\n"
                            + "notes = [audio.tone(f, 0.4) for f in (523, 659, 784)]\n"
                            + "song = audio.concat(notes)\n"
                            + "audio.write_wav('song.wav', song)\n"
                            + "print('时长', audio.duration_s('song.wav'), '秒')\n"
                            + "audio.play_file('song.wav', wait=True)\n"
                            + "print('播放完成')\n"},
            {"串口回环.py", "pynova_serial · pyserial 写法",
                    "import pynova_serial as serial\n\n"
                            + "print('可用设备:', serial.list_ports())\n"
                            + "with serial.Serial('loopback://', 9600, timeout=1) as ser:\n"
                            + "    ser.write(b'hello\\n')\n"
                            + "    print('回环收到:', ser.readline())\n"
                            + "# 真设备: Serial('bluetooth://MAC') 或 list_ports() 里的 USB 名\n"},
            {"自动点击.py", "pynova_auto · pyautogui 写法",
                    "import pynova_auto as auto\n\n"
                            + "print('屏幕尺寸:', auto.size())\n"
                            + "if not auto.is_enabled():\n"
                            + "    print('先去系统设置-无障碍开启 PyNova 自动操作')\n"
                            + "    auto.open_settings()\n"
                            + "else:\n"
                            + "    w, h = auto.size()\n"
                            + "    auto.click(w // 2, h // 2)\n"
                            + "    print('已点击屏幕中心')\n"},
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
            {"打包成App说明.py", "3.0.0 新功能 · 打包工程",
                    "# 把脚本打包成能安装的 APK（不用电脑）\n"
                            + "# 1. 抽屉点「打包成 App」，新建工程选模板\n"
                            + "#    （空白终端/工具类/游戏类/爬虫类/数据类/API类）\n"
                            + "# 2. 在工程文件里改 main.py，也可加布局做界面\n"
                            + "# 3. 打包页填应用名/包名/版本，点「打包」\n"
                            + "# 4. 打包完可直接安装或分享 APK\n"
                            + "# 也可以在文件管理里选中 .py，更多菜单点「打包成 App」\n"
                            + "# 首次打包要下载打包模板（约 23MB），之后离线可用。\n"
                            + "# 限制：打包出的 App 只带模板内置的库，\n"
                            + "#       Pip 后装的库不会自动打进去。\n\n"
                            + "print('去抽屉点「打包成 App」就能把脚本变成 APK')\n"},
            {"工具箱说明.py", "3.0.0 新功能 · 工具箱 8 页",
                    "# 抽屉「工具箱」里有 8 个工具：\n"
                            + "# 断点调试 / 性能分析 / API 测试 / 数据库 /\n"
                            + "# 正则 / JSON / 图片（含验证码 OCR）/ 加密分享\n"
                            + "# 文件管理选中 .py 的更多菜单可直达：\n"
                            + "# 加密分享（多选可批量）、断点调试、性能分析。\n"
                            + "# 加密分享用密码把 .py 加密成 .pynovaenc，\n"
                            + "# 对方在工具箱「加密分享」里解密导入。\n\n"
                            + "tools = ['断点调试', '性能分析', 'API 测试', '数据库',\n"
                            + "         '正则', 'JSON', '图片', '加密分享']\n"
                            + "for i, name in enumerate(tools, 1):\n"
                            + "    print(i, name)\n"},
            {"桌面小组件说明.py", "3.0.0 新功能 · 桌面小组件",
                    "# 把脚本放到桌面，点一下就运行：\n"
                            + "# 1. 抽屉点「桌面小组件」，选要绑定的 .py\n"
                            + "# 2. 按提示把小组件添加到桌面\n"
                            + "# 3. 之后点桌面上的小组件直接运行脚本\n"
                            + "# 也可以在文件管理选中 .py，更多菜单点\n"
                            + "# 「添加到桌面小组件」。\n"
                            + "# 下面这个脚本本身就适合绑小组件：\n\n"
                            + "import datetime\n\n"
                            + "now = datetime.datetime.now()\n"
                            + "print('现在是', now.strftime('%Y-%m-%d %H:%M:%S'))\n"},
            {"AI修报错说明.py", "3.0.0 新功能 · AI 一键修报错",
                    "# 脚本运行报错时，控制台会出现「AI 修复」入口：\n"
                            + "# 1. 先在 AI 页配置好供应商和模型（Key 只存本机）\n"
                            + "# 2. 运行脚本报错后点「AI 修复」\n"
                            + "# 3. AI 给出修复后的代码，先看差异再决定应用\n"
                            + "# 4. 应用前会自动备份原文件，可找回\n"
                            + "# 没配置 AI 时这个入口用不了，不会假装修复。\n"
                            + "# 试一试：把下面这行的注释去掉再运行，就会报错。\n\n"
                            + "print('把下一行取消注释运行，就能试 AI 修复')\n"
                            + "# print(1 / 0)\n"},
            {"浏览器新API.py", "pynova_browser · response/route/mouse",
                    "# 3.0.0 新增：on('response') / route 回调 /\n"
                            + "# mouse.click / bounding_box / context.request\n"
                            + "from pynova_browser import sync_playwright\n\n"
                            + "with sync_playwright() as pw:\n"
                            + "    browser = pw.chromium.launch()\n"
                            + "    context = browser.new_context()\n"
                            + "    page = context.new_page()\n"
                            + "    page.on('response',\n"
                            + "            lambda r: print('响应', r.status, r.url))\n"
                            + "    page.route('**/api/data',\n"
                            + "               lambda route, req: route.fulfill(\n"
                            + "                   status=200,\n"
                            + "                   body='{\"msg\": \"拦截成功\"}',\n"
                            + "                   content_type='application/json'))\n"
                            + "    page.set_content('<button id=b>点我</button>'\n"
                            + "                     '<p id=r></p><script>'\n"
                            + "                     'b.onclick=()=>fetch(\"/api/data\")'\n"
                            + "                     '.then(r=>r.text())'\n"
                            + "                     '.then(t=>r.textContent=t)</script>')\n"
                            + "    box = page.locator('#b').bounding_box()\n"
                            + "    print('按钮坐标', box)\n"
                            + "    page.mouse.click(box['x'] + box['width'] / 2,\n"
                            + "                     box['y'] + box['height'] / 2)\n"
                            + "    page.wait_for_timeout(800)\n"
                            + "    print(page.inner_text('#r'))\n"
                            + "    try:\n"
                            + "        resp = context.request.get(\n"
                            + "            'https://example.com')\n"
                            + "        print('request 状态', resp.status)\n"
                            + "    except Exception as e:\n"
                            + "        print('request 失败（可能没网）', e)\n"
                            + "    browser.close()\n"},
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
            Ui.addRows(list, rows, listColumns360());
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
        lastExamplesColumns293 = listColumns360();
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

    /** Phone-landscape (600-719dp) rows stretched one per
     *  line across the full width with ~3 visible (vc359
     *  landscape audit); example rows are short, so pair
     *  them from 600dp like the wide tier does at 720dp.
     *  Wider tiers keep Ui.columnCount's 2/3. */
    private int listColumns360() {
        int w = getResources().getConfiguration().screenWidthDp;
        return w >= 1080 ? 3 : w >= 600 ? 2 : 1;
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
        int colsEx293 = listColumns360();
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
