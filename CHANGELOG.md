# 更新日志

## 紧急修复（2027-01-03）

- **修复 iOS 左右翻页模式排版/切页闪退（仅影响 `:shared`）**：
  - 修复 `WordMeasureCache` 将排版协程的取消检查回调泄漏到绘制阶段的问题：新增 `detachCancellation()` 并在 `measureChapterItemsSuspend` 结束时清理，绘制期重着色改走不触发取消检查的 `measureForDraw`，避免主线程渲染帧抛出未捕获的 `CancellationException` 导致直接退回桌面。
  - 补全 `readerDrawTimeBaseColor` 对 `isNoteSurface`（摘要、作者注释、章末注释、后记正文）的颜色规则：浅色背景下保留 `#444444`，深色背景下跟随正文色，避免注释段落被误判触发绘制期重着色。
- **修复 iOS 从左右翻页切换到上下滚动时进度跳回开头（仅影响 `:shared`）**：
  - 为 `ScrollingReader` 的排版 `LaunchedEffect` 补上 `contentWidthPx <= 0` 保护，避免 `LazyColumn` 尚未挂载时提前消费 `appliedInitial` 并丢失段内偏移。
  - 为 `liveAnchorNow` 捕获及 `scrollSnapshot` 进度/章末上报补上 `settledItems === items` 保护，防止初始定位完成前以 `(0, 0)` 覆盖位置记忆与已保存进度。

## v2.0（2027-01-01）

- **正式支持 iOS 端（跨平台架构）**：完成数据层、解析层、翻译层及完整阅读器与界面向 Kotlin Multiplatform + Compose Multiplatform 迁移，接入 iOS 平台原生能力（WKWebView 登录验证、系统文件选择、本地通知、后台任务、音频播放、亮度调节、Keychain 与 PDFKit 解析）。
- **注释区富文本与多媒体支持**：摘要、章前注、章末注与后记升级支持完整段落排版、内嵌图片、超链接及音频播放。
- **下载更新核对与强制替换**：下载作品如果对应原先在线拉取的目录关系失败，会给用户提供弹窗提示，由用户决定是否强制替换。
- **优化英文排版和显示**：更新了分行和断词策略，限定词间距上限。
- **MOBI 解析增强**：新增内嵌图片解析，配合超链接等富文本完整展示。
- **底部提示条功能入口优化**：失败提示现在提供了查看具体失败原因的入口。
- **视觉和 UI 优化**：优化了部分 UI 设计与图标显示。
