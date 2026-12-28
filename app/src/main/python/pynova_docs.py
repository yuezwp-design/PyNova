"""平替库介绍文档：DOCS dict，可导出 Markdown。
每条含用途/安装/API/示例/差异。export() 写成 .md 文件。"""
DOCS = {
"pynova_browser": """# pynova_browser（playwright 平替）
用途：手机 WebView 自动化，playwright sync 写法。
安装：内置，import pynova_browser。
API：sync_playwright/chromium.launch/new_context(profile=)/new_page/goto/locator/click/fill/wait_for_selector/inner_text/evaluate/screenshot/pdf/storage_state/get_by_text；page.on('response')事件、context.request.get/post（带cookies）、page.mouse.click(x,y)坐标点击、locator.bounding_box()、page.route(pattern,handler)回调（fulfill/abort/continue_）。
示例：见示例「浏览器抓页面.py」等 5 个。
差异：不是真 Chromium，TLS/IP 改不了，无 firefox/webkit。click 会等它触发的跳转完成（如登录 POST 跳转），page.url 实时反映重定向与 SPA pushState 地址；另有 page.wait_for_url('/home') 可显式等地址。
""",
"ddddocr": """# ddddocr
用途：验证码 OCR/滑块。
安装：代码内置，模型包 Pip 页下载「ddddocr 模型包」。
API：ddddocr.DdddOcr().classification(bytes)。
示例：ocr = ddddocr.DdddOcr(); print(ocr.classification(open("captcha.png","rb").read()))。
差异：模型按需下载，未装报错引导安装。
""",
"pynova_game": """# pynova_game（pygame 平替）
用途：2D 小游戏，照 pygame 写法。
安装：内置，import pynova_game as game。
API：init/display.set_mode/set_caption/flip、draw.rect/circle/ellipse/arc/line/lines/polygon（width 描边）、event.get/post/wait（QUIT/触摸）、time.Clock/get_ticks/delay/set_timer、font.Font.render、Rect 碰撞、Color/Vector2、image.load/save（真画图）、transform.scale/flip/rotate、sprite.Sprite/Group/spritecollide、mixer.Sound/music 真播放、mouse.get_pos/get_pressed、key.get_pressed。
示例：示例「小游戏接球.py」「小游戏图片精灵.py」。
差异：子集非 pygame 本体；无键盘事件（get_pressed 恒 False）、无 joystick/OpenGL，调用明确报错。
""",
"kivy": """# kivy 平替
用途：Kivy 写法写 App 界面。
安装：内置，from kivy.app import App 等子模块导入可用。
API：App/build/run/refresh、Label/Button/TextInput/CheckBox/Switch/Slider/ProgressBar/Spinner/Image、BoxLayout/GridLayout/FloatLayout、ScreenManager/Screen、Clock.schedule_once/interval、canvas Color/Rectangle/Ellipse/Line、Animation、bind on_press/on_text/on_active/on_value。
示例：示例「Kivy 计数器.py」。
差异：子集非 Kivy 本体；不支持 kv 语言（Builder 明确报错）、手势/粒子；改属性后调 refresh()（回调后自动刷）；逻辑宽 360。
""",
"pynova_ml": """# pynova_ml（tensorflow/pytorch 推理平替）
用途：ONNX 模型推理（只推理不训练）。
安装：内置（ONNX Runtime 原生库随包，约 19MB）；TFLite 需 Pip 可选包 tflite-runtime。
API：load_onnx(path).run/predict（list 自动转数组）、inputs/outputs/input_info、classify 一键图像分类、preprocess_image、softmax/topk、yolo_decode/nms、cosine_similarity、load_tflite。
示例：示例「ML 推理.py」。
差异：训练明确报错，电脑导出 .onnx 拷手机；可选包拆分评估见下。
## ONNX 原生库拆可选包评估（vc337 实测）
libonnxruntime.so 19.3MB，占客户端 APK 59MB 的约 33%；Java 类层很小。
拆法：packaging 排除 jni 里的 .so 保留 AAR 类，.so 做成 Pip 可选包下载到 chaquopy/lib，OrtBridge 在建 OrtEnvironment 前 System.load 该路径，没装时报错引导去 Pip 页装。
代价/风险：ddddocr 与 pynova_ml 首次用要先下载约 11MB 压缩包；32 位 .so 需单独打包校验；包需上传 GitHub packs 并更新 sha256； preload 顺序改错会让 OCR 全挂。
结论：能拆、收益约 -19MB 安装包，但要动 OCR 主链路，建议单独一轮做并真机验 ddddocr 后再上，本批不拆。
""",
"pynova_video": """# pynova_video（moviepy/ffmpeg 平替子集）
用途：视频信息/抽帧/GIF。
安装：内置；转码/裁剪需 Pip 可选包「av」(PyAV)。
API：probe、extract_frame/extract_frames（真解码抽帧）、images_to_gif/gif_to_images、VideoFileClip(duration/size/save_frame/write_gif/subclip)、transcode/trim（需 av）。
示例：示例「视频抽帧做GIF.py」。
差异：没装 av 时转码明确报错引导装包，不假装。
""",
"pynova_audio": """# pynova_audio（pyaudio 平替）
用途：录音/播放/WAV 处理。
安装：内置；录音需系统麦克风权限。
API：write_wav/read_wav/tone/mix/set_volume/trim/concat/resample、play_file、record(path,秒)、PyAudio().open(output/input) 流 write/read（paInt16）。
示例：示例「音频生成播放.py」。
差异：只支持 paInt16；没麦克风权限明确报错引导开权限。
""",
"pynova_serial": """# pynova_serial（pyserial 平替）
用途：串口通信。
安装：内置；USB 需 OTG+系统授权，蓝牙需配对+权限。
API：Serial(port,baudrate,timeout).write/read/readline/in_waiting/close、list_ports() 枚举 USB/蓝牙；port 支持 loopback://、socket://主机:端口、bluetooth://MAC、USB 设备名（CDC-ACM）。
示例：示例「串口回环.py」。
差异：安卓无 /dev/tty 直连，明确报错；USB 只支持 CDC-ACM bulk 端点。
""",
"pynova_auto": """# pynova_auto（pyautogui 平替）
用途：自动点击/滑动/输入/截屏控制其他 App。
安装：内置；需在系统设置→无障碍开启「PyNova 自动操作」。
API：size/position/moveTo/click/doubleClick/rightClick/dragTo/swipe/scroll/press(back/home/recents/enter 等)/typewrite/set_text/hotkey(ctrl+c/v/x/a)/screenshot/pixel/locateOnScreen、is_enabled/open_settings。
示例：示例「自动点击.py」。
差异：没开无障碍明确报错；backspace/其他组合键做不到明确报错；坐标为屏幕像素。
""",
"tkinter": """# tkinter 兼容层
用途：tkinter 写法写窗口。
安装：内置，import tkinter。
API：Label/Button/Entry/Checkbutton/Radiobutton/Listbox/Scale/Canvas、ttk.Combobox/Progressbar，pack/grid/place。
示例：示例「tkinter 窗口.py」。
差异：常用控件子集，非桌面 Tk；Scale 可点按/拖动连续改值。
""",
"pynova_gui": """# pynova_gui（原生真窗口）
用途：不用 pygame/Kivy 也能开真窗口：标签/按钮/矩形/圆，坐标为逻辑像素，窗口宽 360、高自适应。
安装：内置，import pynova_gui as gui。
API：Window(title,bg)、label(x,y,text,size,color,id)、button(x,y,w,h,text,on_click,id)、rect(x,y,w,h,color,radius)、circle(cx,cy,r,color)、set_text(id,text)、push/close、show() 阻塞到窗口关闭。
示例：w = gui.Window("布局示例"); w.label(20, 20, "你好", size=24); w.button(20, 120, 140, 48, "点我", on_click=lambda: w.set_text("n", "点了")); w.show()。示例「GUI 布局.py」。
差异：控件子集（无输入框/列表，输入用 kivy/tkinter 平替）；回调里改文字用 set_text。
""",
"pynova_clipboard": """# pynova_clipboard（剪贴板）
用途：把文本复制到系统剪贴板（走终端 OSC52 通道）。
安装：内置，import pynova_clipboard。
API：copy(text) 返回 True；paste() 当前不支持，固定返回空字符串。
示例：pynova_clipboard.copy("要复制的文字")。
差异：只能写不能读；paste 不假装有内容，明确返回 ''。
""",
}

def markdown():
    return "\n".join(DOCS.values())

def export(path="pynova平替库介绍.md"):
    with open(path, "w", encoding="utf-8") as f:
        f.write(markdown())
    return path
