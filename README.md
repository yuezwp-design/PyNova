# PyNova

**English** · [简体中文](README.zh-CN.md)

**A Python interpreter and editor for Android**

PyNova puts a full CPython on your phone: write, run and debug code, install packages, read docs, ask an AI assistant to edit your code, and package your own Python project into an installable APK — all in one app.

| | |
|---|---|
| Current version | **v3.0.0** |
| Package | `com.yuez.yupy` |
| Requires | Android 7.0+ (minSdk 24) |
| 64-bit | arm64-v8a · Python 3.12 |
| 32-bit | armeabi-v7a · Python 3.11 (older phones) |
| License | GPL-3.0 |

Download: [GitHub Releases](https://github.com/yuezwp-design/PyNova/releases)

## Screenshots

<p>
<img src="docs/screenshots/editor-menu.jpg" width="220" alt="Editor">
<img src="docs/screenshots/snippets.jpg" width="220" alt="Snippets">
<img src="docs/screenshots/edit-tools.jpg" width="220" alt="Edit tools">
</p>
<p>
<img src="docs/screenshots/pip-packs.jpg" width="220" alt="Pip packs">
<img src="docs/screenshots/ai.jpg" width="220" alt="AI assistant">
<img src="docs/screenshots/appearance.jpg" width="220" alt="Appearance">
</p>

## What's new in 3.0.0 (vs 2.0.4)

- **Package to APK**: six templates, visual layout editing, build an installable APK on the phone. Packaged apps carry only the standard library plus `pynova_ui`; missing imports are listed before packing.
- **Toolbox**: breakpoint debugging, profiling, API testing, database, regex, JSON, image tools with captcha OCR, encrypted script sharing.
- **Home-screen widget** bound to any `.py` file; **AI fix-on-error** with diff review and automatic backup.
- **Redacted log copy**: one-tap copy of run/Pip errors with keys, tokens, passwords, cookies and local paths hidden.
- **Pip failure classification**: network, 404, rate-limit, SSL, storage and corrupt-download errors are distinguished from "no pure-Python wheel".
- **English / Traditional Chinese** completed (6,888 English entries).
- File-manager `.py` menu, new `pynova_browser` APIs, alternative-library docs on the Pip page.

## Features

- Multi-tab editor with autosaved drafts, syntax highlighting, completion, live diagnostics, formatting, outline and import analysis; 300 snippets.
- User code runs in its own process — stop kills it; interactive `input()` console, REPL and sh terminal.
- Pip: preinstalled libraries plus 328 optional native packs; pure-Python wheels install from the selected source.
- Built-in browser automation (`pynova_browser`, system WebView), examples and lessons, AI assistant, themes and fonts.
- No ads; code and configuration stay on device. Same signing key as before — install over the old version, no uninstall needed.
## License

GPL-3.0 — see [LICENSE](LICENSE).
