# AzureQL v2.3.9 — What’s Changed / 更新内容

## 中文

客户端版本 **AzureQL 2.3.9** · versionCode **28** · 服务端适配目标 **青龙 2.24.0**

- **系统日志**在后台读取响应和解码。切换日期或关闭窗口时取消读取并关闭响应体。
- **日志查看**在后台分块，减少长单行日志的重复扫描。任务和订阅轮询收到空增量时复用已显示的正文。
- **脚本目录**只渲染视口附近的条目，滚动时保留展开状态。
- **脚本编辑**在预览和编辑间复用编辑器，输入期间由编辑器持有文本，保存或退出前读取最新内容。

166 项相关单元测试、日志与脚本 Android 测试源码编译及本地 R8 Release 构建均已通过。实机交互和帧耗时仍待复测。

支持 Android 12 及以上。

## English

Client **AzureQL 2.3.9** · versionCode **28** · Target server **QingLong 2.24.0**

- **System logs** are read and decoded off the UI thread. Changing the date or closing the viewer cancels the read and releases the response.
- **Log rendering** splits text into blocks off the UI thread and limits repeated scans of long lines. Empty polling updates reuse existing task and subscription log text.
- **Script directories** render rows near the viewport and retain their expanded state as you scroll.
- **Script editing** reuses the editor across preview and edit modes. The editor keeps the live text while you type and supplies the latest content when you save or exit.

All 166 related unit tests passed, the log and script Android tests compiled, and the local R8 release build succeeded. Device interaction and frame timing still need to be measured.

Requires Android 12 or later.

[完整变更 / Full changelog](https://github.com/Infinifar/AzureQL/compare/v2.3.8...v2.3.9) · [第三方组件声明 / Third-party notices](https://github.com/Infinifar/AzureQL/blob/v2.3.9/THIRD_PARTY_NOTICES.md)
