# AzureQL v2.4.0 — 更新内容 / What’s changed

## 中文

客户端版本 **AzureQL 2.4.0** · versionCode **29** · 服务端适配目标 **青龙 2.24.0**

- **依赖管理**在进入设置时预取列表。回到依赖页时优先显示当前账户的缓存，下拉刷新时保留列表。分类和名称搜索在本地完成。
- **首页任务结果弹层**在加载、显示列表、空结果和重试时保持位置，修复「今日失败」打开后内容跳动的问题。
- **Baseline Profile** 随 Release APK 提供，覆盖 AzureQL 的冷启动、主导航和脚本目录滚动。

支持 Android 12 及以上。依赖和弹层流程已在 Android 35 模拟器上验证，实机帧耗时尚未测量。

## English

Client **AzureQL 2.4.0** · versionCode **29** · Target server **QingLong 2.24.0**

- **Dependency management** prefetches the list when you open Settings. Returning to Dependencies shows the active account’s cached list, and pull-to-refresh keeps it visible. Type filtering and name search run locally.
- **Dashboard task results** stay in place as the dialog loads, displays results, or shows an empty or retry state. This fixes the visible jump after opening “Failed today.”
- The Release APK includes an **AzureQL Baseline Profile** covering cold start, primary navigation, and scrolling through script directories.

Requires Android 12 or later. The dependency and dialog flows were verified on an Android 35 emulator. Frame timings on physical devices are pending.

[完整变更 / Full changelog](https://github.com/Infinifar/AzureQL/compare/v2.3.9...v2.4.0) · [第三方组件声明 / Third-party notices](https://github.com/Infinifar/AzureQL/blob/v2.4.0/THIRD_PARTY_NOTICES.md)
