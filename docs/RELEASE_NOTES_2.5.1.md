# AzureQL v2.5.1

## 中文

**Android 12 及以上 · versionCode 34 · 适配青龙 2.25.0**

- **任务多选**　普通模式保留搜索按钮。进入批量操作后，点按整张卡片即可选择任务，已选任务高亮显示。全选、执行、停止、启用、禁用、置顶、取消置顶和删除统一放在右上角的三点菜单中。按返回键即可退出多选。
- **批量操作范围**　全选仅覆盖已加载的任务，加载下一页不会自动选中新任务。刷新后移除已不在列表中的选择。停止和删除仍需确认。
- **首页**　任务总览下方依次展示任务趋势和系统状态。保留七天趋势和内存使用率，隐藏今日停止次数、容器内存总量及宿主机配置。
- **调度诊断**　入口移至「设置 → 服务器管理 → 调度诊断」。可分别查看内置调度和系统调度的异常，按面板时区显示记录。查询跨天时自动重新获取面板时间，区分记录暂不可用、暂无异常和权限不足。

## English

**Android 12+ · versionCode 34 · Targets QingLong 2.25.0**

- **Task selection** keeps Search on the regular toolbar. In batch mode, tap a card to select it and use the overflow menu for all batch actions. Selected cards are highlighted. Press Back to exit selection mode.
- **Select all** applies to loaded tasks only. Loading another page leaves new tasks unselected. Refreshing drops selections that are no longer listed. Stop and Delete still require confirmation.
- **Home** shows the seven-day task trend above system status. Memory usage remains visible. The daily stop count, container memory capacity and host details are hidden.
- **Schedule diagnostics** now lives under Settings → Server management. Check panel and system schedules separately in the panel’s time zone. Queries refresh across midnight and distinguish unavailable records, empty results and access errors.

[完整变更 / Full changelog](https://github.com/Infinifar/AzureQL/compare/v2.5.0...v2.5.1) · [第三方组件声明 / Third-party notices](https://github.com/Infinifar/AzureQL/blob/v2.5.1/THIRD_PARTY_NOTICES.md)
