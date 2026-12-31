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
  <a href="docs/USAGE.md">使用指南</a> ·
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

最低要求为 Android 12 和青龙服务端 2.25.0。下载并安装 APK，输入面板地址。如需双向认证，先导入客户端证书。用账号密码或 Client ID 登录。若已启用两步验证，请输入验证码。

## 开发

配置 JDK 25 和 Android SDK 37 后，在仓库根目录运行 `scripts/check.sh`。仅构建 Debug APK 可运行 `./gradlew :app:assembleDebug`。

[开发与验证](docs/DEVELOPMENT.md) · [代码审查](REVIEW.md) · [性能测试](benchmark/README.md) · [版本说明](docs/RELEASE_NOTES_2.5.1.md)

MCP [架构与接入](docs/AZUREQL_MCP_ARCHITECTURE.md) · [安全模型](docs/AZUREQL_MCP_SECURITY.md) · [工具契约](docs/AZUREQL_MCP_TOOL_SPEC.md) · [兼容说明](docs/MCP_COMPATIBILITY.md)

## 许可证

AzureQL 使用 [MIT License](LICENSE)。Sora Editor、Monarch 语法定义等第三方组件适用各自许可证，详见 [第三方组件声明](THIRD_PARTY_NOTICES.md)。
