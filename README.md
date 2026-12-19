# PyNova

手机上的 Python 解释器 + 编辑器，arm64，内置 Python 3.12。

[中文](#中文) · [English](#english)

## v2.0.2 更新介绍

相对 v2.0.1 的体验与稳定性大修：

- **代码大纲思维导图**：独立页面展示，导入 / 变量 / 类与方法 / 函数 / 入口 / 待办六类节点，顶部统计与分类筛选，点节点跳回编辑器对应行；长代码实测无重叠。
- **编辑器**：缩进竖线（当前层级高亮，可关）、括号光标与符号栏整链修复、菜单去副标题、长文字不再截断、滚动时悬浮钮淡出不挡代码、状态栏问题摘要可点开。
- **文件管理**：修复闪退，抽屉多选进全屏保留状态、切标签跟随定位、当前文件与多选底色分开、顶栏返回退出页面、长按路径复制。
- **Pip 清单闭环**：库页一键复制 requirements 清单，安装页粘贴清单多包一键装齐（注释/重复/失败逐项汇总）；页面重排变短、进入更快，内置库常用 8 / 全部 27 口径统一，「删除」改与实际一致的「禁用」。
- **AI 不答非所问**：提问只答问题，不自作主张写文件跑脚本；附件只进当前对话不转项目，支持多选（上限 10、去重、满额拦截），草稿按对话落盘切对话不串、杀进程可恢复；引用长文保留头尾，历史旧图省略后如实说明不编造；工具/思考展开原地不跳，输入框焦点修复。
- **更新检测**：启动后台查 GitHub 新版，有新版才弹窗，关闭后当天不再弹，断网不检测，非强制；关于页可手动检测。
- **深色与丝滑**：深色逐页补齐，冷启动与切主题不再闪白；图标换经典易懂款并统一描边，状态栏与顶栏同色，动画与页面衔接统一。

包名与签名不变，可覆盖安装 v2.0.1，数据不丢；仅 arm64。完整更新内容见 [CHANGELOG.md](CHANGELOG.md)。

### 界面预览（v2.0.2）

| 编辑器（缩进竖线） | 代码大纲思维导图 | AI 助手 |
| --- | --- | --- |
| ![编辑器（v2.0.2）](docs/screenshots/18-editor-v202.svg) | ![代码大纲（v2.0.2）](docs/screenshots/19-outline-v202.svg) | ![AI 助手（v2.0.2）](docs/screenshots/20-ai-v202.svg) |

| Pip 库页 | 文件管理 | 深色编辑器 |
| --- | --- | --- |
| ![Pip 库页（v2.0.2）](docs/screenshots/21-pip-v202.svg) | ![文件管理（v2.0.2）](docs/screenshots/22-files-v202.svg) | ![深色编辑器（v2.0.2）](docs/screenshots/23-dark-editor-v202.svg) |

## v2.0.1 更新介绍

**这一版 UI 风格和配色整体换了**：从之前的蓝色主色 + 大量悬浮卡片，换成 **Minimal Studio 极简高级风**。

- **新配色**：浅色暖白背景 `#F7F7F5`、墨黑文字 `#191A18`、雾灰分割线 `#E9E9E5`，橄榄金 `#A18B4E` 只做小面积强调；深色单独设计为炭黑 `#171815` + 柔和金点缀，不简单反色。蓝色渐变、浅黄色底块全部去掉。
- **新排版**：少用卡片，改用分组标题 + 细分割线 + 扁平列表；页面边距、顶栏、列表行、按钮与输入框高度统一，图标统一细线条、无彩色底块。
- **选择态**：选中项保持方形微圆角（6dp）柔和底色，不再点击变圆/变胶囊/变黑块；选择卡片等宽、文字留边距。秒数签等小标签同步方形微圆角。
- **窗口与衔接**：全局窗口按 MD 风格统一圆角、边距、行高与按钮；标签切换、代码库弹出、工具/思考展开加轻量淡入过渡，整体更丝滑；状态栏颜色自动适配浅/深主题。
- **AI 更稳**：流断开自动续写、连接错误自动重试、生成期间防息屏断网；中断后思考与工具调用按顺序保留、不丢失、不乱序；长上下文只渲染最近消息、加载更早锚定滚动。
- **新功能与修复**：导入分析页（不管有没有 import 都列出代码需要的库，复选复制 import 语句，默认不选）；编辑器保存/另存为/新建文件夹与同名判断、文件管理自动定位当前文件、私有项目目录可达；Pip 源全处统一、更新真执行校验、搜索旧版显示「更新」；未保存草稿落盘、设置新增自动保存开关；收藏保位与实心金星、代码框仅 Python 显示运行/插入。

包名与签名不变，可覆盖安装 v2.0.0，数据不丢。完整更新内容见 [CHANGELOG.md](CHANGELOG.md)。

### 界面预览（v2.0.1）

| 编辑器 | 代码库 | 导入分析 |
| --- | --- | --- |
| ![编辑器（v2.0.1）](docs/screenshots/12-editor-minimal.svg) | ![代码库（v2.0.1）](docs/screenshots/13-snippets.svg) | ![导入分析（v2.0.1）](docs/screenshots/14-import-analysis.svg) |

| 功能窗口 | AI 助手 | Pip 装包 |
| --- | --- | --- |
| ![功能窗口（v2.0.1）](docs/screenshots/15-function-window-minimal.svg) | ![AI 助手（v2.0.1）](docs/screenshots/16-ai-minimal.svg) | ![Pip 装包（v2.0.1）](docs/screenshots/17-pip-minimal.svg) |

## v2.0.0 更新介绍

相对 v1.9.8 的大版本更新：

- **文件管理重做**：左侧抽屉文件管理（面包屑路径、点击路径输入跳转、书签菜单、返回上一级，范围不离开 `/storage/emulated/0`），长按多选批量压缩/解压，可放大为全屏并与抽屉实时同步；打开文件夹即项目。
- **编辑器**：底部/右侧空白真修（悬浮球直接浮在编辑器上），功能窗口只保留常用项且不可用变灰，底栏快捷键可自定义，代码整理、标签长按菜单，弹窗与布局全面扁平美化。
- **AI 助手**：工具/思考低高度时间线（就地展开、显示时长，生成完与中断后不消失），点底部 token 行弹用量窗，代码框与来源胶囊美化，深色模式白底白字修复，长会话只渲染最近消息解决卡顿，MCP 工具增至 86 个（客户端）。
- **Pip 与预制库包**：新增「方案」标签（5 个预制方案 + 自建方案，点方案查看全部库），GitHub 预制库包共 29 个原生库（sha256 校验，Releases 的 `packs-v1` 下载），Flask+MarkupSafe 整链预置。
- **关于页**：新增开源地址、GitHub 检测更新、预制库包列表。包名与签名不变，可覆盖安装 v1.9.8，数据不丢。

完整更新内容见 [CHANGELOG.md](CHANGELOG.md)。

### 界面预览（v2.0.0）

| 编辑器工具 | 功能窗口 | 文件管理 |
| --- | --- | --- |
| ![编辑器工具（v2.0.0）](docs/screenshots/07-editor-tools.jpg) | ![功能窗口（v2.0.0）](docs/screenshots/08-function-window.jpg) | ![文件管理（v2.0.0）](docs/screenshots/09-file-manager.jpg) |

| AI 添加 | Pip 方案与库包 |  |
| --- | --- | --- |
| ![AI 添加（v2.0.0）](docs/screenshots/10-ai-add.jpg) | ![Pip 方案与库包（v2.0.0）](docs/screenshots/11-pip-packs.jpg) |  |

## 中文

### 界面预览（v1.9.8）

以下为 v1.9.8 的界面截图，v2.0.0 界面见上方。

| 编辑器 | 终端 | 解释器 |
| --- | --- | --- |
| ![编辑器（v1.9.8）](docs/screenshots/01-editor.jpg) | ![终端（v1.9.8）](docs/screenshots/02-terminal.jpg) | ![解释器（v1.9.8）](docs/screenshots/03-interpreter.jpg) |

| 控制台 | AI 助手 | 设置 |
| --- | --- | --- |
| ![控制台（v1.9.8）](docs/screenshots/04-console.jpg) | ![AI 助手（v1.9.8）](docs/screenshots/05-ai.jpg) | ![设置（v1.9.8）](docs/screenshots/06-settings.jpg) |

### 功能

1. Python 3.12 解释器与代码编辑器，语法高亮、行号、实时查错（错误红波浪、警告黄波浪）
2. 运行、带 `input()` 的控制台、REPL 与终端分离，停止可杀进程
3. 多文件标签、项目与文件管理、代码补全、代码库点选插入、查找替换、格式化
4. Pip 安装纯 Python 包（清华源默认，可切换镜像源），预置 requests、numpy、pillow、matplotlib 等常用库
5. AI 助手：OpenAI 兼容供应商/模型本地配置，流式聊天、工具调用、外部 MCP 接入
6. 学习章节：讲解、示例、练习，进度本地保存
7. 扁平简约界面，浅色/深色主题，编辑器主题可切换

### AI 助手

- **供应商与模型**：OpenAI 兼容接口，预置 DeepSeek、OpenAI、Anthropic、Gemini、OpenRouter、SiliconFlow 与自定义网关；获取模型后勾选添加，已添加模型不会被刷新覆盖；上下文长度默认 1M，支持视觉（图片输入）、思考深度、自定义 Headers/Body。API Key 只存本机，AndroidKeyStore 加密。
- **聊天体验**：流式逐字输出、思考过程就地展开、Markdown 实时渲染（表格真网格、代码块一键运行/保存）、图片附件与全屏查看、引用回复、导出对话为 Markdown、收藏消息、长按选择复制；回复末尾小灰字显示步数、tok/s 与上下文用量（来自供应商真实 usage，含缓存量）。
- **直接改代码**：AI 可读取当前文件与项目、提出修改并写回编辑器（未保存文件同步），写前自动备份，可撤销 AI 修改；编辑器内「AI 辅助」提供解释 / 修改 / 生成，错误栏可一键 AI 分析。
- **联网搜索**：内置 `web_search`，结果注入上下文并标注来源。
- **历史与压缩**：聊天实时保存，杀进程可恢复；历史压缩默认无限，可按需设置。

### MCP 工具

AI 通过内置 MCP 工具真正操作 App 与项目，共 **80 余个**（客户端），按分类可在设置中逐项开关：

| 分类 | 工具 |
| --- | --- |
| 文件 | `list_project_files`、`read_project_file`、`read_file_range`、`read_external_file`、`read_binary`、`file_info`、`create_file`、`write_file`、`delete_file`、`rename_file`、`move_file`、`mkdir`、`zip_project`、`unzip_file`、`list_backups`、`restore_backup`、`cleanup_backups` |
| 编辑 | `get_current_code`、`patch_file`、`edit_lines`、`apply_multi_edits`、`preview_edit`、`propose_edit`、`format_code`、`search_project`、`outline`、`project_outline`、`editor_reveal`、`add_snippet`、`delete_snippet`、`project_notes` |
| 运行 | `run_current_file`、`run_python_file`、`run_python_code`、`run_python_image`、`run_and_locate`、`run_lint`、`run_tests`、`check_import`、`get_console_output`、`repl_start`、`repl_send`、`repl_close`、`start_process`、`poll_process`、`kill_process`、`run_terminal_command` |
| Pip | `pip_list`、`pip_probe`、`pip_install`、`pip_install_requirements`、`pip_uninstall`、`pip_backup`、`pip_rollback`、`pip_uninstall_backup`、`pip_install_log`、`list_installed_packages`、`export_requirements` |
| Git | `git_init`、`git_status`、`git_log`、`git_diff`、`git_commit`（基于 dulwich，纯 Python） |
| 系统 | `get_runtime_info`、`get_settings`、`set_setting`、`get_permission_level`、`get_audit_log`、`read_crash_log`、`read_clipboard`、`write_clipboard`、`show_image`、`open_page`、`web_search` |

- **权限三级**：只读 / 询问用户（默认，写文件、运行、装包等先弹确认）/ 完全权限；可按分类单独设置，工具调用有审计日志。
- **工具展示**：连续工具调用就地折叠，点任意工具打开底部窗口看参数与结果 JSON，可复制/下载；失败结果回传模型自动续跑修正。
- **外部 MCP**：可接入外部 MCP server（保存时先连接验证），其工具与内置工具一起供 AI 调用，同样受权限与开关控制。

**用法**：设置 → AI 助手，添加供应商填地址与 Key → 获取模型勾选添加 → 回到 AI 页直接提问，例如「读一下当前文件并修掉报错」「给这个项目加一个计算器模块并运行测试」，AI 会调用工具完成并汇报结果。

### 更新日志

见 [CHANGELOG.md](CHANGELOG.md)，v2.0.2、v2.0.1（UI 风格与配色整体更换）与 v2.0.0 的更新内容在其中。

### 说明

- 仅支持 arm64-v8a 设备，minSdk 24。
- Pip 运行时只能安装纯 Python wheel；需要原生编译的包无法在手机上现场安装。
- AI 功能需要自行配置供应商与 API Key，Key 只保存在本机（AndroidKeyStore 加密）。
- 本仓库为客户端源码；APK 请在 Releases 下载。

### 构建

需要 JDK 17、Android SDK（compileSdk 36）、Gradle 8.13、Python 3.12（Chaquopy 构建期使用）。

```bash
export JAVA_HOME=<JDK 17 路径>
export ANDROID_HOME=<Android SDK 路径>
gradle :app:assembleDebug
```

或运行 `./build.sh`（使用 PATH 中的 `gradle`，可用 `GRADLE_BIN` 指定）。

### 协议

本项目以 MIT 协议开源，见 [LICENSE](LICENSE)。第三方组件声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

---

## English

PyNova is a Python interpreter and code editor for Android (arm64), with Python 3.12 built in.

### What's new in v2.0.2

A major experience and stability pass over v2.0.1: a mind-map code outline page (imports / variables / classes & methods / functions / entry point / TODOs, tap a node to jump to its line), editor indent guides, file-manager crash fix with multi-select state kept into full screen and tab-following location, a Pip requirements loop (copy the installed list, paste a list to install many packages at once), an AI assistant that answers the question first without writing files or running code unasked (attachments stay in the current chat, multi-select up to 10 with de-duplication, per-chat drafts persisted to disk, long quotes keep head and tail, omitted history images are reported honestly instead of hallucinated), startup update check (only prompts when a new release exists, dismissing silences it for the day, no check offline, never forced), dark mode completed page by page with no white flash on cold start or theme switch, classic icons, and unified animation. Same package and signature — installs over v2.0.1 without losing data; arm64 only. Screenshots are in the v2.0.2 preview above. See [CHANGELOG.md](CHANGELOG.md).

### What's new in v2.0.1

**The UI style and color scheme have been completely redesigned** — from the previous blue theme with many floating cards to a **Minimal Studio** look: warm-white background (`#F7F7F5`), ink text (`#191A18`), mist-gray dividers (`#E9E9E5`), and olive-gold (`#A18B4E`) used only as a small accent; dark mode is separately designed in charcoal (`#171815`) with soft gold accents. Layouts use flat lists, group titles, and hairlines instead of cards, with unified margins, row heights, and thin-line icons. Selected items stay square with slight rounding (6dp) in a soft fill instead of turning round or black on tap. Dialogs follow a unified MD style, transitions are smoother, and the status bar adapts to light/dark themes automatically. Also included: AI stream auto-resume/retry with thinking and tool calls preserved in order after interruption, an import-analysis page, editor save/save-as improvements, Pip source/update fixes, draft persistence with an auto-save toggle, and more. Same package and signature — installs over v2.0.0 without losing data. Screenshots are in the v2.0.1 preview above. See [CHANGELOG.md](CHANGELOG.md).

### What's new in v2.0.0

A major update over v1.9.8: redesigned drawer file manager (breadcrumb path, tap-to-jump path input, bookmarks, multi-select zip/unzip, full-screen sync; open a folder as a project), editor blank-area fixes with floating buttons over the editor, customizable bottom shortcut bar, AI tool/thinking timeline with token usage popup and long-chat rendering fix, 86 client MCP tools, Pip plans plus 29 GitHub native library packs, and an About page with open-source link, GitHub update check, and pack list. Same package and signature — installs over v1.9.8 without losing data. See [CHANGELOG.md](CHANGELOG.md) and the screenshots above.


### Features

1. Python 3.12 interpreter and code editor with syntax highlighting, line numbers, and real-time diagnostics (red wavy underlines for errors, yellow for warnings)
2. Run scripts in a console with `input()` support; separate REPL and terminal; stopping a run kills the process
3. Multi-file tabs, project and file management, code completion, tap-to-insert snippet library, find & replace, and code formatting
4. Install pure-Python packages with Pip (Tsinghua mirror by default, switchable mirrors); requests, numpy, pillow, matplotlib and other common libraries preinstalled
5. AI assistant: locally configured OpenAI-compatible providers and models, streaming chat, tool calling, and external MCP server support
6. Built-in learning chapters with explanations, examples, and exercises; progress saved locally
7. Flat, minimal UI with light/dark themes and switchable editor themes

### AI Assistant

- **Providers & models**: OpenAI-compatible API with presets for DeepSeek, OpenAI, Anthropic, Gemini, OpenRouter, SiliconFlow, and custom gateways. Fetch models and tick the ones to add; added models are never overwritten by a refresh. Context length defaults to 1M, with vision (image input), thinking depth, and custom Headers/Body. API keys stay on-device, encrypted with AndroidKeyStore.
- **Chat experience**: streaming output, thinking expandable in place, live Markdown rendering (real table grids, one-tap run/save on code blocks), image attachments with full-screen view, quote-reply, export conversation as Markdown, favorite messages, long-press to select and copy. A small grey line under each reply shows steps, tok/s, and context usage from the provider's real usage data, including cached tokens.
- **Edits your code directly**: the AI reads the current file and project, proposes changes, and writes them back into the editor (unsaved files stay in sync), with automatic backup before writing and undo for AI edits. In-editor "AI Assist" offers Explain / Modify / Generate, and the error bar has one-tap AI analysis.
- **Web search**: built-in `web_search` injects results into context with sources cited.
- **History**: chats are saved in real time and survive process death; history compression is unlimited by default and configurable.

### MCP Tools

The AI operates the app and your project through built-in MCP tools — **80+** in the client build — each toggleable by category in settings:

| Category | Tools |
| --- | --- |
| Files | `list_project_files`, `read_project_file`, `read_file_range`, `read_external_file`, `read_binary`, `file_info`, `create_file`, `write_file`, `delete_file`, `rename_file`, `move_file`, `mkdir`, `zip_project`, `unzip_file`, `list_backups`, `restore_backup`, `cleanup_backups` |
| Editing | `get_current_code`, `patch_file`, `edit_lines`, `apply_multi_edits`, `preview_edit`, `propose_edit`, `format_code`, `search_project`, `outline`, `project_outline`, `editor_reveal`, `add_snippet`, `delete_snippet`, `project_notes` |
| Running | `run_current_file`, `run_python_file`, `run_python_code`, `run_python_image`, `run_and_locate`, `run_lint`, `run_tests`, `check_import`, `get_console_output`, `repl_start`, `repl_send`, `repl_close`, `start_process`, `poll_process`, `kill_process`, `run_terminal_command` |
| Pip | `pip_list`, `pip_probe`, `pip_install`, `pip_install_requirements`, `pip_uninstall`, `pip_backup`, `pip_rollback`, `pip_uninstall_backup`, `pip_install_log`, `list_installed_packages`, `export_requirements` |
| Git | `git_init`, `git_status`, `git_log`, `git_diff`, `git_commit` (pure Python, via dulwich) |
| System | `get_runtime_info`, `get_settings`, `set_setting`, `get_permission_level`, `get_audit_log`, `read_crash_log`, `read_clipboard`, `write_clipboard`, `show_image`, `open_page`, `web_search` |

- **Three permission levels**: Read-only / Ask user (default; writes, runs, and installs prompt first) / Full access, configurable per category, with an audit log of tool calls.
- **Tool display**: consecutive calls fold in place; tap any tool to see its parameters and result JSON in a bottom sheet, with copy/download. Failures are fed back to the model so it can correct itself and continue.
- **External MCP**: connect external MCP servers (validated on save); their tools join the built-in set under the same permission and toggle controls.

**Usage**: Settings → AI Assistant, add a provider with its endpoint and key → fetch models and tick the ones to add → ask in the AI tab, e.g. "read the current file and fix the errors" or "add a calculator module to this project and run the tests"; the AI calls tools to do the work and reports back.

### Notes

- arm64-v8a devices only, minSdk 24.
- Pip can only install pure-Python wheels at runtime; packages that need native compilation cannot be installed on-device.
- The AI features require your own provider and API key; keys are stored only on your device (encrypted with AndroidKeyStore).
- This repository contains the client source code; download the APK from Releases.

### Building

Requires JDK 17, Android SDK (compileSdk 36), Gradle 8.13, and Python 3.12 (used by Chaquopy at build time).

```bash
export JAVA_HOME=<path to JDK 17>
export ANDROID_HOME=<path to Android SDK>
gradle :app:assembleDebug
```

Or run `./build.sh` (uses `gradle` from PATH; override with `GRADLE_BIN`).

### License

This project is open source under the MIT License; see [LICENSE](LICENSE). Third-party component notices are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
