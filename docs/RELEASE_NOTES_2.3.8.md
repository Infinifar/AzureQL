# AzureQL v2.3.8 — What’s Changed / 更新内容

## 中文

客户端版本：**AzureQL 2.3.8** · versionCode：**27** · 服务端适配目标：**青龙 2.24.0**

- **MCP SDK 升级：** 官方 MCP Kotlin SDK 从 `0.15.0` 升至 `0.16.0`，服务端与测试客户端同步更新。现有适配器兼容新版 API，继续使用无状态 Streamable HTTP。
- **兼容性验证：** 通过官方 `0.16.0` 客户端验证认证、握手、工具发现、工具调用和服务停止；Kotlin `2.4.21`、Ktor `3.5.2` 与新版 SDK 的依赖基线一致。
- **文档更新：** 同步 MCP 架构、兼容性和开源参考说明，区分本次自动化验证与历史实机验收。

**本地验证：** 311 项 Debug 单元测试全部通过，包含 40 项 MCP 测试；全项目 Lint 无错误，Debug 构建与 backup/log/settings 三组 Compose 测试源码编译通过。

支持 Android 12 及以上，面向青龙 2.24.0。新版 SDK 的手机验收及青龙 2.24.0 真实服务端验收仍待进行。

## English

Client version: **AzureQL 2.3.8** · versionCode: **27** · Target server: **QingLong 2.24.0**

- **MCP SDK update:** Updated the official MCP Kotlin SDK from `0.15.0` to `0.16.0` for both the server and the test client. The existing adapter supports the new APIs and continues to use stateless Streamable HTTP.
- **Compatibility checks:** Verified authentication, initialization, tool discovery, tool invocation and server shutdown with the official `0.16.0` client. Kotlin `2.4.21` and Ktor `3.5.2` match the new SDK's dependency baseline.
- **Documentation:** Updated the MCP architecture, compatibility and open-source reference documents, keeping this upgrade's automated results separate from historical device acceptance.

**Local validation:** All 311 Debug unit tests passed, including 40 MCP tests. Full-project Lint reported no errors; the Debug build and Compose test-source compilation for backup, log and settings passed.

Requires Android 12 or later and targets QingLong 2.24.0. Device acceptance for the new SDK and testing against a live QingLong 2.24.0 server remain pending.

## Third-party software / 第三方组件

See [THIRD_PARTY_NOTICES.md](https://github.com/Infinifar/AzureQL/blob/v2.3.8/THIRD_PARTY_NOTICES.md) for third-party licenses. 第三方组件许可证详见 [第三方组件声明](https://github.com/Infinifar/AzureQL/blob/v2.3.8/THIRD_PARTY_NOTICES.md)。

Full Changelog: https://github.com/Infinifar/AzureQL/compare/v2.3.7...v2.3.8
