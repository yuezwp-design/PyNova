# 更新日志 Changelog

## v2.0.3

### 新增 Added
- 32 位兼容版（armeabi-v7a · Python 3.11），老手机也能装；64 位版保持 arm64 · Python 3.12
- 编辑器双指捏合缩放字号；代码库扩充到 310 条，按实用度排行，可管理/导入/导出
- 22 种界面语言、9 套主题、自定义主题、字体更换与导入、风格包导出导入、横屏与平板分栏
- 控制台 OSC 52 剪贴板、OSC 8 超链接；文件管理图片缩略图与视频首帧预览
- 可选原生库包扩充到 49 个；`pynova_gui` 原生画布与布局预览
- 32-bit edition (armeabi-v7a · Python 3.11); pinch-to-zoom editor; 310 snippets
- 22 UI languages, 9 themes, custom themes/fonts, style packs, landscape & tablet layouts
- OSC 52 clipboard and OSC 8 links in console; image/video previews in file manager
- 49 optional native packs; `pynova_gui` canvas and layout preview

### 改进 Improved
- 语法高亮配色分明，深色主题提亮去纯黑；全 App 层级、菜单位置、弹窗与按钮间距统一美化，去阴影、少卡片
- AI 默认开启推理，流式等待与首字超时处理，用量只按供应商 usage 显示
- Pip 安装校验、依赖与冲突处理更严谨；分析器误报大幅减少
- Distinct syntax colors, brighter dark theme, unified menus/dialogs/spacing, no shadows, fewer cards
- AI reasoning on by default, better streaming waits, usage from provider data only
- Stricter Pip verification; far fewer analyzer false positives

### 修复 Fixed
- 方向闪烁、菜单遮挡与截断、悬浮小窗残留（已移除该功能，系统小窗由系统开启）、多处闪退与卡顿
- Orientation flicker, menu overlap/truncation, floating-window leftovers (feature removed), crashes and jank

签名与之前一致，可覆盖安装，不用卸载旧版。Same signing key as before — install over the old version, no uninstall needed.
