# PyNova

[English](README.md) · **简体中文**

**手机上的 Python 解释器 + 编辑器** · A Python interpreter and editor for Android

PyNova 把完整的 CPython 装进手机：写代码、运行、调试、装包、查文档、用 AI 助手改代码，还能把自己的 Python 工程直接打包成可安装的 APK，都在一个 App 里完成。适合学习 Python、随手验证想法、写小脚本和移动办公。

PyNova puts a full CPython on your phone: write, run and debug code, install packages, read docs, ask an AI assistant to edit your code, and even package your own Python project into an installable APK — all in one app. Built for learning Python, quick experiments, small scripts and coding on the go.

| | |
|---|---|
| 当前版本 Current version | **v3.0.0** |
| 包名 Package | `com.yuez.yupy` |
| 系统要求 Requires | Android 7.0+（minSdk 24） |
| 64 位版 64-bit | arm64-v8a · Python 3.12 |
| 32 位兼容版 32-bit | armeabi-v7a · Python 3.11（老手机 / older phones） |
| 许可证 License | GPL-3.0 |

下载 Download: [GitHub Releases](https://github.com/yuezwp-design/PyNova/releases) · 仓库 Repository: https://github.com/yuezwp-design/PyNova

## 截图 Screenshots

<p>
<img src="docs/screenshots/editor-menu.jpg" width="220" alt="编辑器 Editor">
<img src="docs/screenshots/snippets.jpg" width="220" alt="代码库 Snippets">
<img src="docs/screenshots/edit-tools.jpg" width="220" alt="编辑功能 Edit tools">
</p>
<p>
<img src="docs/screenshots/pip-packs.jpg" width="220" alt="Pip 库包 Pip packs">
<img src="docs/screenshots/ai.jpg" width="220" alt="AI 助手 AI assistant">
<img src="docs/screenshots/appearance.jpg" width="220" alt="外观 Appearance">
</p>

## 3.0.0 新功能 What's new in 3.0.0

- **打包成 App**：六种模板新建工程，改 `main.py`、加可视化布局，在手机上直接打包出可安装的 APK 并分享；首次打包需下载模板（约 23 MB）。打包出的 App 只带 Python 标准库和 `pynova_ui`，numpy、requests、flask 等预置库与 Pip 后装的库包不会打进去；工程里 import 了这些库时，点打包会先逐个列出来提醒，可继续或取消。
- **工具箱**：断点调试、性能分析、API 测试、数据库、正则、JSON、图片（含验证码 OCR，模型包在 Pip 页下载）、脚本加密分享。
- **桌面小组件**：把 `.py` 绑到桌面，点一下直接运行。
- **AI 一键修报错**：运行报错后让已配置的 AI 给修复代码，应用前看差异并自动备份原文件（需先配置 AI 接口）。
- **文件管理 .py 菜单**：选中 `.py` 的更多菜单可加密分享（多选批量）、打包成 App、添加到桌面小组件、断点调试、性能分析；外部文件会先导入内部再处理。
- **浏览器新 API**：`pynova_browser` 新增 `page.on('response')`、`context.request`、`page.mouse.click`、`locator.bounding_box()`、`page.route` 回调拦截；它是系统 WebView 自动化，不是真 Chromium。
- **脱敏日志与 Pip 失败分类**：报错一键复制脱敏日志；装包失败分清网络与无 wheel
- **Pip 平替/内置桥接库介绍**：每个平替库都有用途、API、示例和限制说明。
- **Package to APK**: six project templates, edit `main.py`, design a layout visually, and build an installable APK on the phone. The first pack downloads a template (~23 MB). Packaged apps carry only the Python standard library plus `pynova_ui` — preinstalled libraries such as numpy/requests/flask and Pip-installed packs are not included; if your project imports them, packing lists each one first and lets you continue or cancel.
- **Toolbox**: breakpoint debugging, profiling, API testing, database, regex, JSON, image tools (including captcha OCR with a model pack from the Pip page) and encrypted script sharing.
- **Home-screen widget**: bind a `.py` file to the launcher and run it with one tap.
- **AI fix-on-error**: after a run fails, your configured AI proposes a fix; you review the diff and the original file is backed up first.
- **File-manager .py menu**: encrypt-share (batch for multi-select), package to APK, add to home-screen widget, debug and profile; external files are imported first.
- **Browser API additions**: `page.on('response')`, `context.request`, `page.mouse.click`, `locator.bounding_box()` and `page.route` interception in `pynova_browser` (system WebView automation, not real Chromium).
- **Alternative/bridge library docs** on the Pip page, with purpose, API, examples and limits for each.

## 功能 Features

### 编辑器 Editor
- 多标签编辑，草稿自动保存，异常退出可恢复；双指捏合缩放字号
- 语法高亮（关键字/字符串/数字/内置分明配色，深浅两套）、行号、缩进参考线、当前行高亮
- 代码补全、符号快捷栏（可自定义）、查找替换、跳转到行/定义/赋值、注释与去空行
- 实时代码检查：语法与未定义等问题当场提示，格式化一键完成
- 代码大纲思维导图：导入/变量/类/函数/入口分类，搜索筛选，点节点跳行
- 导入分析：自动列出代码需要的库，勾选复制 import 语句
- Multi-tab editing with autosaved drafts and crash recovery; pinch to zoom font size
- Syntax highlighting with distinct colors in light and dark themes, line numbers, indent guides
- Completion, customizable symbol bar, find/replace, go to line/definition/assignment
- Live diagnostics and one-tap formatting; outline mind-map with search and jump-to-line
- Import analysis that lists required libraries for one-tap copying

### 运行与终端 Run & terminal
- 独立进程运行用户代码，停止即杀进程；`input()` 交互控制台、REPL 解释器、sh 终端分离
- 控制台支持 ANSI 颜色、OSC 8 超链接点击、OSC 52 剪贴板、进度条刷新、长按选字复制
- 运行配置、调试运行、布局预览（HTML / matplotlib 图 / `pynova_gui` 原生画布控件）
- 常用兼容垫片：`plt.show()` 自动出图、turtle 渲染成图、multiprocessing 线程垫片
- User code runs in its own process; stop kills it. Interactive `input()` console, REPL and sh terminal
- ANSI colors, OSC 8 links, OSC 52 clipboard, progress-bar refresh, long-press copy
- Run configurations, debug runs and layout preview (HTML / matplotlib / `pynova_gui` canvas)
- Compatibility shims: `plt.show()` renders figures, turtle renders to image, multiprocessing via threads

### 打包成 App Package to APK
- 六种模板（终端类与布局类），工程文件管理、可视化布局编辑（控件库/属性/点击事件绑定 Python 函数）、打包配置（应用名/包名/版本/图标）
- 打包产物可直接安装或分享；模板首次下载后离线可用，损坏会自动重新下载
- 依赖检测：import 了打包 App 里没有的库时打包前明确列出，不会打完才发现运行报错
- Six templates (console and layout), project files, visual layout editing with click handlers bound to Python functions, and pack configuration (name/package/version/icon)
- Install or share the result directly; the template works offline after the first download and re-downloads itself if corrupted
- Dependency check: imports missing from the packaged app are listed before packing, not discovered at runtime

### 工具箱与小组件 Toolbox & widget
- 断点调试、性能分析、API 测试（跨域重定向不带自定义请求头）、SQLite 数据库、正则、JSON、图片处理与验证码 OCR、脚本加密分享（多文件批量）
- 桌面小组件绑定任意 `.py`，点按运行，配置页可更换绑定
- Breakpoint debugging, profiling, API testing (custom headers are dropped on cross-host redirects), SQLite, regex, JSON, image tools with captcha OCR, encrypted script sharing with batch support
- Home-screen widget bound to any `.py` file, one tap to run, rebindable in its config page

### 文件管理 Files
- 抽屉式文件管理：书签、路径面包屑、多选、复制/剪切/压缩/解压、新建文件与文件夹
- `.py` 专属菜单：加密分享、打包成 App、桌面小组件、断点调试、性能分析
- 图片缩略图、视频首帧预览（异步缓存，不卡滚动）；压缩包经典图标
- Drawer file manager: bookmarks, breadcrumbs, multi-select, copy/cut/zip/unzip, new file/folder
- A `.py` menu: encrypt-share, package to APK, home-screen widget, debug, profile
- Image thumbnails and video first-frame previews with async caching; classic archive icons

### 代码库 Snippets
- 306 条内置片段与模板，按实用度排行，分类标签、收藏、最近使用
- 全局/标题/内容/项标四种搜索范围，记住上次分类与滚动位置；可新增、编辑、批量导入、导出分享
- 306 built-in snippets and templates ranked by usefulness, with categories, favorites and recents
- Four search scopes, remembered position, plus add/edit/batch-import/export of your own snippets

### Pip 装包 Packages
- 纯 Python wheel 运行时安装到私有目录，清华源默认可切换；搜索、快速安装、清单复制与批量安装
- 预置 requests、numpy、pillow、matplotlib、flask 等常用库（含依赖共 36 个）
- 327 个可选库包（scipy、scikit-learn、opencv、pandas、lxml、cryptography 等，含中文名、搜索与分类）从 GitHub Releases 按需下载，arm64 版可用
- 平替/内置桥接库介绍页：用途、API、示例、限制写清楚
- Runtime install of pure-Python wheels into a private directory, switchable mirrors, batch install
- Common libraries preinstalled (36 with dependencies); 327 optional packs downloadable on demand with search and categories (arm64)
- Alternative/bridge library pages documenting purpose, API, examples and limits

### 浏览器 Browser
- 内置浏览器（系统 WebView）：多配置、指纹选项，`pynova_browser` 用 Playwright 风格写法自动化页面
- Built-in browser on the system WebView with multiple profiles; automate pages with the Playwright-style `pynova_browser` API

### AI 助手 AI assistant
- OpenAI 兼容接口，供应商/模型/Key 只存本机（加密保存）；也支持 Anthropic 与 Responses 接口
- 真流式输出、思考过程折叠、工具调用就地展示；默认开启推理
- AI 能读改当前文件、跑代码、查文档、联网搜索；附件只进当前对话，不会自动转成项目文件
- 运行报错一键修复：看差异再应用，原文件自动备份
- 用量按供应商返回的 usage 显示，不编造数字
- OpenAI-compatible providers with local-only encrypted config; Anthropic and Responses also supported
- True streaming, collapsible reasoning, inline tool calls; reasoning on by default
- Reads/edits your files, runs code, searches docs and the web; attachments stay in the chat
- One-tap fix after a failed run, with diff review and automatic backup
- Token usage shown only from the provider's own usage data

### 外观与个性化 Appearance
- 浅色/深色/跟随系统，9 套主题风格、自定义主题设计器、图标/卡片/窗口风格预设
- 界面与代码字体可换（内置思源字体，可导入）；风格包导出、备份、分享、导入
- 23 种界面语言（含繁體中文）；横屏与平板全面适配，编辑器占比优先、双列布局
- Light/dark/system themes, 9 style presets, custom theme designer, icon/card/window styles
- Switchable UI and code fonts (bundled Source fonts, importable); style-pack export/import
- 23 UI languages including Traditional Chinese; full landscape and tablet layouts

### 其他 More
- 示例与学习内容开箱即跑；启动时后台检查新版本（有新版才提示，可关闭当天不再提醒）
- 无广告，配置与代码只存本机
- Runnable examples and learning content; background update check that only prompts when a new version exists
- No ads; your code and config stay on your device

## 已知限制 Known limitations

- 打包出的 App 只带 Python 标准库和 `pynova_ui`：预置库（numpy/requests/flask 等）与 Pip 库包不会打进去，打包前会检测并列出缺失的 import。首次打包需联网下载模板（约 23 MB），之后离线可用。
- Tkinter / pygame / Kivy 真窗口在 Android 上没有可用轮子，PyNova 用原生画布 `pynova_gui` 与 HTML 布局预览替代，不假装支持。
- tensorflow / pytorch 真训练、真 Tkinter 窗口暂不支持；ddddocr 为内置兼容桥接（old/beta 模型，模型包需在 Pip 页下载），tkinter 为兼容层子集。原生库包仅 arm64 版可用，32 位版请用纯 Python 包。
- 浏览器是系统 WebView 自动化，不是真 Chromium；AI 功能需自己配置接口。
- 32 位兼容版为 Python 3.11，没有 3.12 的 `type` 语句等新语法。
- Packaged apps carry only the standard library plus `pynova_ui`; preinstalled libraries and Pip packs are not included, and missing imports are listed before packing. The first pack downloads a template (~23 MB), then works offline.
- No Tkinter/pygame/Kivy windows on Android (no wheels); `pynova_gui` canvas and HTML preview are the alternative.
- No TensorFlow/PyTorch training or real Tkinter windows; ddddocr ships as a built-in bridge (model pack downloaded from the Pip page) and tkinter as a compatibility subset. Native packs are arm64-only.
- The browser automates the system WebView, not real Chromium; AI features need your own provider config.
- The 32-bit edition runs Python 3.11, without 3.12-only syntax such as `type` statements.

## 从源码构建 Build from source

需要 JDK 17、Android SDK、Gradle 8.13、Python 3.12（构建 32 位版还需 Python 3.11）。在 `local.properties` 写好 `sdk.dir` 后：

Requires JDK 17, Android SDK, Gradle 8.13 and Python 3.12 (plus 3.11 for the 32-bit flavor). Set `sdk.dir` in `local.properties`, then:

```bash
./build.sh                              # arm64 客户端 arm64 client
TASK=assembleClient32Debug ./build.sh   # 32 位兼容版 32-bit edition
```

技术栈 Stack: Java 原生壳 + Chaquopy 17.2.0 内嵌 CPython，AGP 8.13 / Gradle 8.13，compileSdk 36 / minSdk 24 / targetSdk 34。

## 许可证 License

GPL-3.0，见 [LICENSE](LICENSE)。第三方组件见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

GPL-3.0 — see [LICENSE](LICENSE). Third-party components are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
