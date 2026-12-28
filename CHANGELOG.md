# 更新日志 Changelog

## v3.0.0

### 新增 Added
- 打包成 App：六种模板新建工程，可视化布局编辑，在手机上直接打包出可安装的 APK 并分享；首次打包下载模板（约 23 MB），之后离线可用。打包出的 App 只带 Python 标准库和 pynova_ui，import 了预置库/Pip 库包时打包前会逐个列出提醒，可继续或取消
- 工具箱：断点调试、性能分析、API 测试、数据库、正则、JSON、图片（含验证码 OCR，模型包在 Pip 页下载）、脚本加密分享（多文件批量）
- 桌面小组件：把 .py 绑到桌面，点一下直接运行
- AI 一键修报错：看差异再应用，原文件自动备份（需先配置 AI 接口）
- 文件管理 .py 菜单：加密分享（多选批量）、打包成 App、添加到桌面小组件、断点调试、性能分析；外部文件先导入内部再处理
- pynova_browser 新增 page.on('response')、context.request、page.mouse.click、locator.bounding_box()、page.route 回调拦截
- Pip 页新增平替/内置桥接库介绍：用途、API、示例、限制
- Package to APK with six templates and visual layout editing; packaged apps carry only the standard library plus pynova_ui, and missing imports are listed before packing
- Toolbox: debugging, profiling, API testing, database, regex, JSON, image tools with captcha OCR, encrypted script sharing
- Home-screen widget bound to any .py file; AI fix-on-error with diff review and backup
- File-manager .py menu; new pynova_browser APIs; alternative/bridge library docs on the Pip page

- 脱敏日志一键复制、Pip 失败分类、英繁补齐

### 改进 Improved
- 新页面深色与横屏/宽屏全面适配；示例与关于页补齐 3.0.0 说明与限制
- API 测试跨 host 重定向时不带任何自定义请求头并明确提示；超时文案中文化
- Dark theme and landscape/wide layouts for all new pages; examples and About updated for 3.0.0
- API tester drops all custom headers on cross-host redirects and says so; clearer timeout messages

### 修复 Fixed
- 打包模板损坏时自动重新下载、不误报就绪；连点打包不重复执行
- 小组件待绑定脚本不串绑到已有组件；多选菜单置灰项文案与样式修正
- Corrupted pack template re-downloads instead of reporting ready; repeated pack taps do not double-run
- Widget pending script no longer binds to an existing widget; multi-select menu wording and disabled styling fixed

签名与之前一致，可覆盖安装，不用卸载旧版。Same signing key as before — install over the old version, no uninstall needed.

## v2.0.4

### 新增 Added
- 可选库包扩充到 327 个：scipy 科学计算栈、scikit-learn、opencv、msgpack、duckdb、pyarrow、polars 等，Pip 页可搜索、分类、纯文本列表
- ddddocr 内置兼容桥接（old/beta 模型）；tkinter 兼容层子集；繁體中文界面
- 327 optional packs including the scipy stack, scikit-learn and OpenCV, with Pip search and categories
- Built-in ddddocr bridge, tkinter compatibility subset, Traditional Chinese UI

### 改进 Improved
- 横屏与平板全面优化：编辑器占比优先、左侧补齐、双列布局、分屏适配
- 流畅度优化：Pip 搜索与列表、编辑器与 AI 热路径，帧率明显改善
- 抽屉去掉当前文件信息卡，菜单更简洁；去卡片、无阴影、层级分明保持
- Full landscape/tablet layouts, smoother Pip/editor/AI hot paths, cleaner drawer

### 修复 Fixed
- 横屏 Pip 已安装与代码库双列塌陷、设置中心点不动、繁體切换、菜单锚定与截断一批问题
- Landscape list collapse, settings tap targets, Traditional Chinese switching, menu anchoring

签名与之前一致，可覆盖安装，不用卸载旧版。Same signing key as before — install over the old version, no uninstall needed.
