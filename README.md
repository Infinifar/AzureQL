<p align="center">
  <img src="docs/images/azureql-icon.png" width="112" alt="AzureQL app icon" />
</p>

<h1 align="center">AzureQL</h1>

<p align="center"><strong>Azure Dragon Panel</strong><br>面向青龙面板的原生 Android 管理客户端</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-12%2B-3DDC84?logo=android&logoColor=white" alt="Android 12+" />
  <img src="https://img.shields.io/badge/UI-Material%203-blue?logo=jetpackcompose" alt="Material 3" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-yellow.svg" alt="MIT License" /></a>
</p>

<p align="center">
  <a href="https://github.com/Infinifar/AzureQL/releases">下载 APK</a> ·
  <a href="https://github.com/Infinifar/AzureQL/issues">反馈问题</a> ·
  <a href="https://github.com/whyour/qinglong">青龙面板</a>
</p>

## 应用展示

截图使用青龙 2.25.0 演示数据，启用了天蓝色主题和 Material 3 Expressive。点击图片可查看原图。

<table>
  <tr>
    <td align="center"><strong>首页仪表盘</strong><br><a href="docs/images/azureql-home.png"><img src="docs/images/azureql-home.png" width="240" alt="任务总览、任务趋势和系统状态" /></a></td>
    <td align="center"><strong>定时任务</strong><br><a href="docs/images/azureql-tasks.png"><img src="docs/images/azureql-tasks.png" width="240" alt="定时任务列表和标签筛选栏" /></a></td>
    <td align="center"><strong>脚本管理</strong><br><a href="docs/images/azureql-scripts.png"><img src="docs/images/azureql-scripts.png" width="240" alt="展开的脚本目录和文件列表" /></a></td>
  </tr>
</table>

<details>
<summary>更多截图（环境变量、订阅管理和设置）</summary>

<table>
  <tr>
    <td align="center"><strong>环境变量</strong><br><a href="docs/images/azureql-environments.png"><img src="docs/images/azureql-environments.png" width="240" alt="环境变量的置顶和启用状态" /></a></td>
    <td align="center"><strong>订阅管理</strong><br><a href="docs/images/azureql-subscribe.png"><img src="docs/images/azureql-subscribe.png" width="240" alt="订阅列表和定时规则" /></a></td>
    <td align="center"><strong>设置</strong><br><a href="docs/images/azureql-settings.png"><img src="docs/images/azureql-settings.png" width="240" alt="客户端主题设置和服务器管理中的调度诊断入口" /></a></td>
  </tr>
</table>

</details>

## 主要功能

| 功能 | 说明 |
| --- | --- |
| 面板管理 | 查看容器资源、任务排队和调度异常，管理环境变量与订阅，复查 Python、Node.js 依赖的安装状态。 |
| 定时任务 | 预览触发时间、设置排队策略、查看近七日结果，按触发记录或执行实例追踪日志并单独停止实例。 |
| 脚本编辑 | 按需展开和分页加载目录，内置代码编辑器、语法高亮、历史版本对比与恢复、批量导入、大文件分段预览与草稿恢复。 |
| 多账户与服务器 | 保存、编辑和切换账户，支持密码与 Client ID 登录。 |
| 安全登录 | 两步验证、mTLS 客户端证书（含 ML-DSA-65）、私有 CA 与加密凭据存储。 |
| 备份与恢复 | 支持本机存储、WebDAV 和 S3 兼容存储。 |
| 通知与系统日志 | 配置 Opush、Server 酱等通知渠道，按日期或目录查阅日志。 |
| MCP 集成 | 为 Agent 提供只读查询与受控操作，支持独立授权和本地脱敏审计。 |
| 界面体验 | Material You 动态配色、浅色 / 深色主题、滑动导航与缓存优先加载。 |

## 开始使用

**系统要求：Android 12（API 31）及以上。** [AzureQL 2.5.1](docs/RELEASE_NOTES_2.5.1.md) 面向 [青龙 2.25.0](https://github.com/whyour/qinglong/releases/tag/v2.25.0)。请先升级面板，旧版缺少部分调度与目录接口。

1. 从 [GitHub Releases](https://github.com/Infinifar/AzureQL/releases) 下载并安装 APK。
2. 输入面板地址与登录信息；如需 mTLS，先导入 `.p12` / `.pfx` 客户端证书，可选配置私有 CA。
3. 按提示完成两步验证（如已启用）。登录后即可管理面板，多账户、通知与备份可在 **设置** 中配置。

在 **任务管理 → ⋮ → 批量操作** 中，点按任务卡片即可多选。全选只包含已加载的任务，加载下一页后需再次全选才能包含新增任务。调度异常可在 **设置 → 服务器管理 → 调度诊断** 中查看。

使用 Client ID 登录时，请按需给对应资源授予只读或完整权限。只读账户可以查阅授权范围内的数据，执行任务和发起依赖复查需要相应写权限。如果手动运行后显示“未确认”，请先核对触发记录，避免重复执行。

**ML-DSA-65 双向认证**需要 TLS 终止端（例如 Nginx）支持 TLS 1.3 和 `mldsa65` 客户端签名。AzureQL 自动选择 TLS 实现。每个账户请单独导出一份带非空密码的 PKCS#12 文件，包含一张客户端证书、配对私钥和所需的证书链。ML-DSA 模式会拒绝包含多个客户端身份的文件。私有 CA 选项用于验证面板的 HTTPS 服务端证书，客户端签发 CA 的私钥应留在签发端。

登录页会随历史账户切换客户端证书和私有 CA。显示“证书密码已保存”时，留空即可沿用，输入新密码可替换。更换证书文件后，请重新输入对应密码。登录页会先用新密码加载证书。加载失败时可在原输入框修改，错误密码不会覆盖已保存的密码。

仅当地址为 `http://` 且已明确允许不安全 HTTP 时，配置了 ML-DSA 证书的账户才能使用明文连接。HTTP 不提供双向认证，登录凭据也会明文传输。

> **MCP 安全提示**：服务默认仅监听本机；局域网模式使用明文 HTTP，仅适用于可信网络，请勿暴露到公网。写入与执行权限需按 Agent 单独授权。接入方式见 [MCP 文档](docs/AZUREQL_MCP_ARCHITECTURE.md)。

## 开发

<details>
<summary>源码构建与技术文档</summary>

使用 Kotlin、Jetpack Compose 与 Material 3 构建。可用 Android Studio 打开项目；配置好 Android 构建环境后，也可执行：

```bash
git clone https://github.com/Infinifar/AzureQL.git
cd AzureQL
./gradlew :app:assembleDebug
```

**MCP**：[架构与接入](docs/AZUREQL_MCP_ARCHITECTURE.md) · [安全模型](docs/AZUREQL_MCP_SECURITY.md) · [工具契约](docs/AZUREQL_MCP_TOOL_SPEC.md) · [兼容说明](docs/MCP_COMPATIBILITY.md)

**工程文档**：[性能测试](benchmark/README.md) · [改进计划](docs/IMPROVEMENT_PLAN.md) · [日常构建](docs/GITLAB_CI.md)

</details>

## 许可证

AzureQL 使用 [MIT License](LICENSE)。Sora Editor、Monarch 语法定义等第三方组件适用各自许可证，详见 [第三方组件声明](THIRD_PARTY_NOTICES.md)。
