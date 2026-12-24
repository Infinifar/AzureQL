# AzureQL v2.5.0

## 中文

**Android 12 及以上 · versionCode 33 · 适配青龙 2.25.0**

建议先升级青龙面板，再安装本版。旧版面板可能缺少触发记录、执行实例和目录分页接口。

- **任务执行**　手动运行后可看出哪些任务已排队、已跳过或尚未确认。打开执行记录即可追踪指定触发或实例的日志，也可以只停止其中一个实例。
- **调度与首页**　按面板时区预览下次执行，设置已有任务待处理时跳过、最长排队时间和补跑窗口。首页区分排队任务数与触发次数，显示调度异常、今日停止数和容器 CPU 配额。
- **脚本与日志**　展开目录时按页加载，目录发生变化后重新取第一页。系统日志支持按目录浏览并查看文件末尾。
- **依赖管理**　支持复查 Node.js 和 Python 的实际安装状态。离开后再进入页面，会查询进行中的复查任务。
- **账户与通知**　支持青龙应用的分资源只读权限，权限不足时保留有效会话。新增 Opush，Server 酱支持 Max、SC3 和 Turbo 的 SendKey。
- **MCP**　新增触发记录、执行实例、近七日结果和依赖复查状态查询。日志可指定执行目标，单实例停止和发起复查沿用现有授权与确认流程。

## English

**Android 12+ · versionCode 33 · Targets QingLong 2.25.0**

Upgrade the panel first. Earlier versions may lack execution history and directory paging APIs.

- Check submission receipts, follow an individual trigger or instance log, and stop one instance independently.
- Preview schedules in the panel time zone, configure queue limits and catch-up windows, and inspect missed triggers, stopped tasks and fractional CPU quotas.
- Browse script and log directories in pages. Recheck installed Node.js and Python dependencies and resume monitoring an active check.
- Use read-only app scopes, configure Opush and enter ServerChan Max, SC3 or Turbo SendKeys.
- MCP adds execution history, daily results, targeted logs and dependency checks. Stopping an instance and starting a check follow the configured approval policy.

[完整变更 / Full changelog](https://github.com/Infinifar/AzureQL/compare/v2.4.3...v2.5.0) · [第三方组件声明 / Third-party notices](https://github.com/Infinifar/AzureQL/blob/v2.5.0/THIRD_PARTY_NOTICES.md)
