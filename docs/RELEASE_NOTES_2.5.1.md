# AzureQL v2.5.1

## 中文

**Android 12 及以上 · versionCode 35 · 适配青龙 2.25.0**

本次重发保留 2.5.1 版本名。已安装首版（versionCode 34）的用户可下载新版 APK 直接覆盖安装。

- **环境变量**　普通模式保留搜索。多选时点按整张卡片即可选择，右上角三点菜单集中提供全选、启用、禁用、置顶、取消置顶和删除。刷新会移除失效的选择。
- **脚本与日志**　修复目录刷新和重新加载时的 Retrofit 参数类型错误，正确处理空版本标记。
- **依赖管理**　复查标题与列表文字对齐，Node.js 和 Python 可在同一行分别启动复查。
- **MCP 服务**　启停开关移到顶部，按服务、Agent 和审计记录分组。精简说明，保留设备验证和敏感操作确认。
- **任务多选**　普通模式保留搜索按钮。进入批量操作后，点按整张卡片即可选择任务，已选任务高亮显示。全选、执行、停止、启用、禁用、置顶、取消置顶和删除统一放在右上角的三点菜单中。按返回键即可退出多选。
- **批量操作范围**　全选仅覆盖已加载的任务，加载下一页不会自动选中新任务。刷新后移除已不在列表中的选择。停止和删除仍需确认。
- **首页**　任务总览下方依次展示任务趋势和系统状态。保留七天趋势和内存使用率，隐藏今日停止次数、容器内存总量及宿主机配置。
- **调度诊断**　入口移至「设置 → 服务器管理 → 调度诊断」。可分别查看内置调度和系统调度的异常，按面板时区显示记录。查询跨天时自动重新获取面板时间，区分记录暂不可用、暂无异常和权限不足。

## English

**Android 12+ · versionCode 35 · Targets QingLong 2.25.0**

This reissue keeps the 2.5.1 version name. Install the new APK over the original build (versionCode 34) to update.

- **Environment variables** keep Search in normal mode. Tap cards to select them and use the overflow menu for all batch actions. Refresh clears stale selections.
- **Scripts and logs** fix directory reloads that failed Retrofit validation and preserve null version markers.
- **Dependencies** align the installation check with the list and group the Node.js and Python actions on one row.
- **MCP** moves the service switch to the top and groups agents and audit records. Shorter labels keep existing device authentication and approval requirements.
- **Task selection** keeps Search on the regular toolbar. In batch mode, tap a card to select it and use the overflow menu for all batch actions. Selected cards are highlighted. Press Back to exit selection mode.
- **Select all** applies to loaded tasks only. Loading another page leaves new tasks unselected. Refreshing drops selections that are no longer listed. Stop and Delete still require confirmation.
- **Home** shows the seven-day task trend above system status. Memory usage remains visible. The daily stop count, container memory capacity and host details are hidden.
- **Schedule diagnostics** now lives under Settings → Server management. Check panel and system schedules separately in the panel’s time zone. Queries refresh across midnight and distinguish unavailable records, empty results and access errors.

[完整变更 / Full changelog](https://github.com/Infinifar/AzureQL/compare/v2.5.0...v2.5.1) · [第三方组件声明 / Third-party notices](https://github.com/Infinifar/AzureQL/blob/v2.5.1/THIRD_PARTY_NOTICES.md)
