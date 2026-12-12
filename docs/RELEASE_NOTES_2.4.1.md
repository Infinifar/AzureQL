# AzureQL v2.4.1 — 更新内容 / What’s changed

## 中文

客户端版本 **AzureQL 2.4.1** · versionCode **30** · 服务端适配目标 **青龙 2.24.0**

- **Android 17 局域网访问**支持运行时授权，覆盖内网青龙、WebDAV/S3 和 MCP 局域网模式。拒绝或撤销权限后保留账户，并提示重新授权。
- **备份恢复**在权限中断时停止自动重试，避免恢复任务重复提交及 WebDAV 后续写入。
- **私有 CA**修复登录和账户编辑时无法选择 PEM 证书文件的问题。

支持 Android 12 及以上。335 项单元测试、Lint 和 R8 Release 构建通过。Android 17 模拟器已验证覆盖升级、授权与撤销、代理、PEM 导入和 mTLS 登录，实机及真实青龙服务端回归待进行。

## English

Client **AzureQL 2.4.1** · versionCode **30** · Target server **QingLong 2.24.0**

- **Android 17 local network access** supports runtime authorization for LAN-hosted QingLong, WebDAV/S3, and MCP LAN mode. Denying or revoking access preserves saved accounts and presents an authorization action.
- **Backup and restore** stop automatic retries after a local network permission failure, preventing repeated restore activation and follow-up WebDAV writes.
- **Private CA import** accepts PEM certificate files in both sign-in and account editing.

Requires Android 12 or later. All 335 unit tests, lint, and the R8 release build passed. Upgrade, permission, proxy, PEM import, and mTLS sign-in flows were verified on an Android 17 emulator. Physical-device and real QingLong server regression testing is pending.

[完整变更 / Full changelog](https://github.com/Infinifar/AzureQL/compare/v2.4.0...v2.4.1) · [第三方组件声明 / Third-party notices](https://github.com/Infinifar/AzureQL/blob/v2.4.1/THIRD_PARTY_NOTICES.md)
