# PyNova

手机上的 Python 解释器 + 编辑器，arm64，内置 Python 3.12。

[中文](#中文) · [English](#english)

## 中文

### 功能

1. Python 3.12 解释器与代码编辑器，语法高亮、行号、实时查错（错误红波浪、警告黄波浪）
2. 运行、带 `input()` 的控制台、REPL 与终端分离，停止可杀进程
3. 多文件标签、项目与文件管理、代码补全、代码库点选插入、查找替换、格式化
4. Pip 安装纯 Python 包（清华源默认，可切换镜像源），预置 requests、numpy、pillow、matplotlib 等常用库
5. AI 助手：OpenAI 兼容供应商/模型本地配置，流式聊天、工具调用、外部 MCP 接入
6. 学习章节：讲解、示例、练习，进度本地保存
7. 扁平简约界面，浅色/深色主题，编辑器主题可切换

### 界面预览

| 编辑器 | 终端 | 解释器 |
| --- | --- | --- |
| ![编辑器](docs/screenshots/01-editor.jpg) | ![终端](docs/screenshots/02-terminal.jpg) | ![解释器](docs/screenshots/03-interpreter.jpg) |

| 控制台 | AI 助手 | 设置 |
| --- | --- | --- |
| ![控制台](docs/screenshots/04-console.jpg) | ![AI 助手](docs/screenshots/05-ai.jpg) | ![设置](docs/screenshots/06-settings.jpg) |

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

### Features

1. Python 3.12 interpreter and code editor with syntax highlighting, line numbers, and real-time diagnostics (red wavy underlines for errors, yellow for warnings)
2. Run scripts in a console with `input()` support; separate REPL and terminal; stopping a run kills the process
3. Multi-file tabs, project and file management, code completion, tap-to-insert snippet library, find & replace, and code formatting
4. Install pure-Python packages with Pip (Tsinghua mirror by default, switchable mirrors); requests, numpy, pillow, matplotlib and other common libraries preinstalled
5. AI assistant: locally configured OpenAI-compatible providers and models, streaming chat, tool calling, and external MCP server support
6. Built-in learning chapters with explanations, examples, and exercises; progress saved locally
7. Flat, minimal UI with light/dark themes and switchable editor themes

### Screenshots

| Editor | Terminal | Interpreter |
| --- | --- | --- |
| ![Editor](docs/screenshots/01-editor.jpg) | ![Terminal](docs/screenshots/02-terminal.jpg) | ![Interpreter](docs/screenshots/03-interpreter.jpg) |

| Console | AI Assistant | Settings |
| --- | --- | --- |
| ![Console](docs/screenshots/04-console.jpg) | ![AI Assistant](docs/screenshots/05-ai.jpg) | ![Settings](docs/screenshots/06-settings.jpg) |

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
