package com.yuez.yupy;

/**
 * 平替 / 内置桥接库介绍（Pip 页「平替/内置桥接」分类）。
 * 内容与 python/pynova_docs.py 的 DOCS 同步，展开为
 * 用途 / 用法 / API / 示例 / 差异限制，详情可复制，
 * 示例可一键填入编辑器。标注属性区分内置与平替，
 * 不与 GitHub 库包（327 个）条目混淆：这些都不用下载安装
 * （ddddocr 模型包除外，条目里注明）。
 */
final class AltLibDocs {
    static final class Entry {
        final String name;
        final String tag;
        final String subtitle;
        final String detail;
        final String example;
        Entry(String name, String tag, String subtitle,
              String detail, String example) {
            this.name = name;
            this.tag = tag;
            this.subtitle = subtitle;
            this.detail = detail;
            this.example = example;
        }
    }

    static final Entry[] ENTRIES = {
        new Entry("pynova_browser", "平替 · 内置",
                "playwright 平替 · WebView 自动化",
                "用途：手机 WebView 自动化，playwright sync 写法抓页面、填表、点击、截图。\n\n"
                + "用法：from pynova_browser import sync_playwright，launch 后 new_context(profile=配置名) 可绑定指纹配置。\n\n"
                + "API：sync_playwright / chromium.launch / new_context(profile=) / new_page / goto / locator / click / fill / wait_for_selector / inner_text / evaluate / screenshot / pdf / storage_state / get_by_text。\n"
                + "新增兼容：page.on('response', handler) 事件监听（收到状态码）、context.request.get/post（APIRequestContext，带 cookies）、page.mouse.click(x, y) 坐标真点击、locator.bounding_box() 元素坐标、page.route(pattern, handler) 回调拦截（handler 里 route.fulfill/abort/continue_）。\n\n"
                + "示例：见下方示例代码，也可看示例「浏览器抓页面.py」等。\n\n"
                + "与 playwright 差异/限制：不是真 Chromium（系统 WebView 内核），TLS/IP 指纹改不了，无 firefox/webkit，无 CDP/视频录制/trace；response 事件不带响应体（拿内容用 context.request）。",
                "from pynova_browser import sync_playwright\n\n"
                + "with sync_playwright() as p:\n"
                + "    browser = p.chromium.launch()\n"
                + "    context = browser.new_context()\n"
                + "    page = context.new_page()\n"
                + "    page.on('response', lambda r: print('响应', r.status, r.url))\n"
                + "    page.route('**/api/data', lambda route, req: route.fulfill(\n"
                + "        status=200, body='{\"msg\": \"拦截成功\"}',\n"
                + "        content_type='application/json'))\n"
                + "    page.goto('https://example.com')\n"
                + "    print(page.title())\n"
                + "    box = page.locator('h1').bounding_box()\n"
                + "    print('标题坐标', box)\n"
                + "    if box:\n"
                + "        page.mouse.click(box['x'] + 5, box['y'] + 5)\n"
                + "    resp = context.request.get('https://example.com')\n"
                + "    print('request 状态', resp.status, len(resp.text()))\n"
                + "    browser.close()\n"),
        new Entry("pynova_ml", "平替 · 内置",
                "tensorflow/pytorch 推理平替 · ONNX",
                "用途：ONNX 模型推理（只推理不训练），图像分类/YOLO 解码等。\n\n"
                + "用法：import pynova_ml，load_onnx(path) 后 run/predict；电脑上导出 .onnx 拷到手机。\n\n"
                + "API：load_onnx(path).run/predict（list 自动转数组）、inputs/outputs/input_info、classify 一键图像分类、preprocess_image、softmax/topk、yolo_decode/nms、cosine_similarity、load_tflite（需 Pip 可选包 tflite-runtime）。\n\n"
                + "示例：示例「ML 推理.py」。\n\n"
                + "差异/限制：训练明确报错；ONNX Runtime 原生库随包（约 19MB）。",
                "import pynova_ml as ml\n\n"
                + "# 把电脑导出的 model.onnx 放到项目目录\n"
                + "model = ml.load_onnx('model.onnx')\n"
                + "print('输入', model.input_info)\n"
                + "result = model.predict([[0.1, 0.2, 0.3]])\n"
                + "print(result)\n"),
        new Entry("kivy", "平替 · 内置",
                "Kivy 子集 · App 界面",
                "用途：Kivy 写法写 App 界面（按钮/输入框/布局/多屏）。\n\n"
                + "用法：from kivy.app import App，build() 返回根控件，run() 显示。\n\n"
                + "API：App/build/run/refresh、Label/Button/TextInput/CheckBox/Switch/Slider/ProgressBar/Spinner/Image、BoxLayout/GridLayout/FloatLayout、ScreenManager/Screen、Clock.schedule_once/interval、canvas Color/Rectangle/Ellipse/Line、Animation、bind on_press/on_text/on_active/on_value。\n\n"
                + "示例：示例「Kivy 计数器.py」。\n\n"
                + "差异/限制：子集非 Kivy 本体；不支持 kv 语言（Builder 明确报错）、手势/粒子；改属性后调 refresh()（回调后自动刷）；逻辑宽 360。",
                "from kivy.app import App\n"
                + "from kivy.uix.boxlayout import BoxLayout\n"
                + "from kivy.uix.button import Button\n"
                + "from kivy.uix.label import Label\n\n"
                + "class MyApp(App):\n"
                + "    def build(self):\n"
                + "        self.count = 0\n"
                + "        root = BoxLayout(orientation='vertical')\n"
                + "        self.label = Label(text='点了 0 次')\n"
                + "        btn = Button(text='点我')\n"
                + "        btn.bind(on_press=self.on_click)\n"
                + "        root.add_widget(self.label)\n"
                + "        root.add_widget(btn)\n"
                + "        return root\n"
                + "    def on_click(self, *args):\n"
                + "        self.count += 1\n"
                + "        self.label.text = f'点了 {self.count} 次'\n"
                + "        self.refresh()\n\n"
                + "MyApp().run()\n"),
        new Entry("pynova_video", "平替 · 内置",
                "moviepy/ffmpeg 平替子集 · 视频抽帧/GIF",
                "用途：视频信息/抽帧/GIF；转码/裁剪需 Pip 可选包 av（PyAV）。\n\n"
                + "API：probe、extract_frame/extract_frames（真解码抽帧）、images_to_gif/gif_to_images、VideoFileClip(duration/size/save_frame/write_gif/subclip)、transcode/trim（需 av）。\n\n"
                + "示例：示例「视频抽帧做GIF.py」。\n\n"
                + "差异/限制：没装 av 时转码明确报错引导装包，不假装。",
                "import pynova_video as video\n\n"
                + "info = video.probe('input.mp4')\n"
                + "print(info)\n"
                + "video.extract_frame('input.mp4', 1.0, 'frame.jpg')\n"
                + "print('已抽帧 frame.jpg')\n"),
        new Entry("pynova_audio", "平替 · 内置",
                "pyaudio 平替 · 录音/播放/WAV",
                "用途：录音/播放/WAV 处理；录音需系统麦克风权限。\n\n"
                + "API：write_wav/read_wav/tone/mix/set_volume/trim/concat/resample、play_file、record(path, 秒)、PyAudio().open(output/input) 流 write/read（paInt16）。\n\n"
                + "示例：示例「音频生成播放.py」。\n\n"
                + "差异/限制：只支持 paInt16；没麦克风权限明确报错引导开权限。",
                "import pynova_audio as audio\n\n"
                + "samples = audio.tone(freq=440, duration=1.0)\n"
                + "audio.write_wav('tone.wav', samples, 44100)\n"
                + "audio.play_file('tone.wav')\n"
                + "print('已生成并播放 tone.wav')\n"),
        new Entry("pynova_serial", "平替 · 内置",
                "pyserial 平替 · 串口/USB/蓝牙",
                "用途：串口通信；USB 需 OTG+系统授权，蓝牙需配对+权限。\n\n"
                + "API：Serial(port, baudrate, timeout).write/read/readline/in_waiting/close、list_ports() 枚举 USB/蓝牙；port 支持 loopback://、socket://主机:端口、bluetooth://MAC、USB 设备名（CDC-ACM）。\n\n"
                + "示例：示例「串口回环.py」。\n\n"
                + "差异/限制：安卓无 /dev/tty 直连，明确报错；USB 只支持 CDC-ACM bulk 端点。",
                "import pynova_serial as serial\n\n"
                + "print(serial.list_ports())\n"
                + "ser = serial.Serial('loopback://', 9600, timeout=1)\n"
                + "ser.write(b'hello')\n"
                + "print(ser.read(5))\n"
                + "ser.close()\n"),
        new Entry("pynova_auto", "平替 · 内置",
                "pyautogui 平替 · 自动点击/滑动",
                "用途：自动点击/滑动/输入/截屏控制其他 App；需在系统设置→无障碍开启「PyNova 自动操作」。\n\n"
                + "API：size/position/moveTo/click/doubleClick/rightClick/dragTo/swipe/scroll/press(back/home/recents/enter 等)/typewrite/set_text/hotkey(ctrl+c/v/x/a)/screenshot/pixel/locateOnScreen、is_enabled/open_settings。\n\n"
                + "示例：示例「自动点击.py」。\n\n"
                + "差异/限制：没开无障碍明确报错；backspace/其他组合键做不到明确报错；坐标为屏幕像素。",
                "import pynova_auto as auto\n\n"
                + "print('无障碍已开启:', auto.is_enabled())\n"
                + "print('屏幕尺寸:', auto.size())\n"
                + "# auto.click(500, 800)  # 坐标点击\n"),
        new Entry("ddddocr", "平替 · 代码内置/模型下载",
                "验证码 OCR · 模型包在 Pip 库包下载",
                "用途：验证码 OCR/滑块识别。\n\n"
                + "用法：代码已内置，模型包需在 Pip 页「组合」下载「ddddocr 模型包」，装好后 import ddddocr。\n\n"
                + "API：ddddocr.DdddOcr().classification(bytes) 返回识别文字。\n\n"
                + "示例：见下方。工具箱「图片」页也有验证码 OCR 入口。\n\n"
                + "差异/限制：模型按需下载，未装时明确报错引导安装，不假装识别。",
                "import ddddocr\n\n"
                + "ocr = ddddocr.DdddOcr(show_ad=False)\n"
                + "with open('captcha.png', 'rb') as f:\n"
                + "    print(ocr.classification(f.read()))\n"),
        new Entry("tkinter", "平替 · 内置",
                "tkinter 兼容层 · 窗口控件",
                "用途：tkinter 写法写窗口。\n\n"
                + "API：Label/Button/Entry/Checkbutton/Radiobutton/Listbox/Scale/Canvas、ttk.Combobox/Progressbar，pack/grid/place。\n\n"
                + "示例：示例「tkinter 窗口.py」。\n\n"
                + "差异/限制：常用控件子集，非桌面 Tk。",
                "import tkinter as tk\n\n"
                + "root = tk.Tk()\n"
                + "root.title('你好')\n"
                + "label = tk.Label(root, text='点了 0 次')\n"
                + "label.pack()\n"
                + "count = [0]\n"
                + "def on_click():\n"
                + "    count[0] += 1\n"
                + "    label.config(text=f'点了 {count[0]} 次')\n"
                + "tk.Button(root, text='点我', command=on_click).pack()\n"
                + "root.mainloop()\n"),
        new Entry("pynova_game", "平替 · 内置",
                "pygame 平替 · 2D 小游戏",
                "用途：2D 小游戏，照 pygame 写法。\n\n"
                + "API：init/display.set_mode/set_caption/flip、draw.rect/circle/ellipse/arc/line/lines/polygon、event.get/post/wait、time.Clock/get_ticks/delay、font.Font.render、Rect 碰撞、image.load/save、transform、sprite、mixer 真播放、mouse.get_pos/get_pressed。\n\n"
                + "示例：示例「小游戏接球.py」。\n\n"
                + "差异/限制：子集非 pygame 本体；无键盘事件（get_pressed 恒 False）、无 joystick/OpenGL，调用明确报错。",
                "import pynova_game as game\n\n"
                + "game.init()\n"
                + "screen = game.display.set_mode((360, 480))\n"
                + "clock = game.time.Clock()\n"
                + "x = 180\n"
                + "running = True\n"
                + "while running:\n"
                + "    for event in game.event.get():\n"
                + "        if event.type == game.QUIT:\n"
                + "            running = False\n"
                + "    screen.fill((255, 255, 255))\n"
                + "    game.draw.circle(screen, (200, 60, 60), (x, 240), 30)\n"
                + "    game.display.flip()\n"
                + "    clock.tick(60)\n"),
        new Entry("pynova_gui", "内置桥接",
                "原生真窗口 · 标签/按钮/图形",
                "用途：不用 pygame/Kivy 也能开真窗口：标签/按钮/矩形/圆，逻辑像素，窗口宽 360。\n\n"
                + "API：Window(title, bg)、label/button/rect/circle、set_text(id, text)、push/close、show() 阻塞到窗口关闭。\n\n"
                + "示例：示例「GUI 布局.py」。\n\n"
                + "差异/限制：控件子集（无输入框/列表，输入用 kivy/tkinter 平替）；回调里改文字用 set_text。",
                "import pynova_gui as gui\n\n"
                + "w = gui.Window('布局示例')\n"
                + "w.label(20, 20, '你好', size=24)\n"
                + "w.label(20, 70, '还没点', id='n')\n"
                + "w.button(20, 120, 140, 48, '点我',\n"
                + "         on_click=lambda: w.set_text('n', '点了'))\n"
                + "w.show()\n"),
        new Entry("pynova_clipboard", "内置桥接",
                "剪贴板 · 复制文本",
                "用途：把文本复制到系统剪贴板（终端 OSC52 通道）。\n\n"
                + "API：copy(text) 返回 True；paste() 当前不支持，固定返回空字符串。\n\n"
                + "差异/限制：只能写不能读；paste 不假装有内容。",
                "import pynova_clipboard\n\n"
                + "pynova_clipboard.copy('要复制的文字')\n"
                + "print('已复制')\n"),
    };

    private AltLibDocs() {}
}
