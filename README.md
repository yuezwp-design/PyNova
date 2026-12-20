# PyNova

**手机上的 Python 解释器 + 编辑器** · A Python interpreter and editor for Android

PyNova 把完整的 CPython 装进手机：写代码、运行、调试、装包、查文档、用 AI 助手改代码，都在一个 App 里完成。适合学习 Python、随手验证想法、写小脚本和移动办公。

PyNova puts a full CPython on your phone: write, run and debug code, install packages, read docs and ask an AI assistant to edit your code — all in one app. Built for learning Python, quick experiments, small scripts and coding on the go.

| | |
|---|---|
| 当前版本 Current version | **v2.0.3** |
| 包名 Package | `com.yuez.yupy` |
| 系统要求 Requires | Android 7.0+（minSdk 24） |
| 64 位版 64-bit | arm64-v8a · Python 3.12 |
| 32 位兼容版 32-bit | armeabi-v7a · Python 3.11（老手机 / older phones） |
| 许可证 License | MIT |

下载 Download: [GitHub Releases](https://github.com/yuezwp-design/PyNova/releases) · 仓库 Repository: https://github.com/yuezwp-design/PyNova

## 截图 Screenshots

<p>
<img src="docs/screenshots/editor-v203.svg" width="220" alt="编辑器 Editor">
<img src="docs/screenshots/drawer-v203.svg" width="220" alt="抽屉导航 Drawer">
<img src="docs/screenshots/outline-v203.svg" width="220" alt="代码大纲 Outline">
<img src="docs/screenshots/snippets-v203.svg" width="220" alt="代码库 Snippets">
</p>
<p>
<img src="docs/screenshots/pip-v203.svg" width="220" alt="Pip 装包 Pip">
<img src="docs/screenshots/ai-v203.svg" width="220" alt="AI 助手 AI assistant">
<img src="docs/screenshots/files-v203.svg" width="220" alt="文件管理 Files">
<img src="docs/screenshots/tools-v203.svg" width="220" alt="功能工具 Tools">
</p>
<p>
<img src="docs/screenshots/appearance-v203.svg" width="220" alt="外观 Appearance">
<img src="docs/screenshots/settings-v203.svg" width="220" alt="设置 Settings">
<img src="docs/screenshots/menu-v203.svg" width="220" alt="编辑器菜单 Menu">
</p>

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

### 文件管理 Files
- 抽屉式文件管理：书签、路径面包屑、多选、复制/剪切/压缩/解压、新建文件与文件夹
- 图片缩略图、视频首帧预览（异步缓存，不卡滚动）；压缩包经典图标
- Drawer file manager: bookmarks, breadcrumbs, multi-select, copy/cut/zip/unzip, new file/folder
- Image thumbnails and video first-frame previews with async caching; classic archive icons

### 代码库 Snippets
- 310 条内置片段与模板，按实用度排行，分类标签、收藏、最近使用
- 全局/标题/内容/项标四种搜索范围，记住上次分类与滚动位置；可新增、编辑、批量导入、导出分享
- 310 built-in snippets and templates ranked by usefulness, with categories, favorites and recents
- Four search scopes, remembered position, plus add/edit/batch-import/export of your own snippets

### Pip 装包 Packages
- 纯 Python wheel 运行时安装到私有目录，清华源默认可切换；搜索、快速安装、清单复制与批量安装
- 预置 requests、numpy、pillow、matplotlib、flask 等常用库（含依赖共 27 个）
- 49 个可选原生库包（pandas、lxml、cryptography 等）从 GitHub Releases 按需下载，arm64 版可用
- Runtime install of pure-Python wheels into a private directory, switchable mirrors, batch install
- Common libraries preinstalled (27 with dependencies); 49 optional native packs downloadable on demand (arm64)

### AI 助手 AI assistant
- OpenAI 兼容接口，供应商/模型/Key 只存本机（加密保存）；也支持 Anthropic 与 Responses 接口
- 真流式输出、思考过程折叠、工具调用就地展示；默认开启推理
- AI 能读改当前文件、跑代码、查文档、联网搜索；附件只进当前对话，不会自动转成项目文件
- 用量按供应商返回的 usage 显示，不编造数字
- OpenAI-compatible providers with local-only encrypted config; Anthropic and Responses also supported
- True streaming, collapsible reasoning, inline tool calls; reasoning on by default
- Reads/edits your files, runs code, searches docs and the web; attachments stay in the chat
- Token usage shown only from the provider's own usage data

### 外观与个性化 Appearance
- 浅色/深色/跟随系统，9 套主题风格、自定义主题设计器、图标/卡片/窗口风格预设
- 界面与代码字体可换（内置思源字体，可导入）；风格包导出、备份、分享、导入
- 22 种界面语言；横屏版本与平板分栏适配
- Light/dark/system themes, 9 style presets, custom theme designer, icon/card/window styles
- Switchable UI and code fonts (bundled Source fonts, importable); style-pack export/import
- 22 UI languages; landscape mode and tablet split layouts

### 其他 More
- 示例与学习内容开箱即跑；启动时后台检查新版本（有新版才提示，可关闭当天不再提醒）
- 无广告，配置与代码只存本机
- Runnable examples and learning content; background update check that only prompts when a new version exists
- No ads; your code and config stay on your device

## 已知限制 Known limitations

- Tkinter / pygame / Kivy 真窗口在 Android 上没有可用轮子，PyNova 用原生画布 `pynova_gui` 与 HTML 布局预览替代，不假装支持。
- scipy / scikit-learn / opencv / ddddocr 等暂无 Android 轮子，不能安装；原生库包仅 arm64 版可用，32 位版请用纯 Python 包。
- 32 位兼容版为 Python 3.11，没有 3.12 的 `type` 语句等新语法。
- No Tkinter/pygame/Kivy windows on Android (no wheels); `pynova_gui` canvas and HTML preview are the alternative.
- scipy/scikit-learn/opencv/ddddocr have no Android wheels; native packs are arm64-only.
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

MIT，见 [LICENSE](LICENSE)。第三方组件见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

MIT — see [LICENSE](LICENSE). Third-party components are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
