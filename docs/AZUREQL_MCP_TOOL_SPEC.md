# AzureQL MCP Phase 2 工具规范

所有工具均针对当前登录且与 Agent 绑定的青龙账户。成功响应为 JSON 文本；失败使用 MCP `isError=true`，正文含稳定的 `code` 和安全消息。

| 工具 | Scope | 风险 | 输出限制 |
|---|---|---|---|
| `server_status` | `STATUS_READ` | LOW_READ | 任务汇总含今日停止数，CPU 可为小数，queued_count 为排队触发次数，queued_tasks 为排队任务数 |
| `list_tasks` | `TASK_READ` | LOW_READ | 每页 1–100 条，含下次执行时间和排队设置，省略命令与日志 |
| `list_task_triggers` | `TASK_READ` | LOW_READ | 按 task_id 查询，每页最多 25 条。有下一页时原样传回 before_time（毫秒）和 before_id（字符串） |
| `list_task_instances` | `TASK_READ` | LOW_READ | 按 task_id 查询，每页最多 25 条。下一页使用数值 before_id，时间单位为秒 |
| `get_task_daily_results` | `TASK_READ` | LOW_READ | 按 task_id 查询面板近七日的退出、记账及补录数据。两种统计口径应分别展示 |
| `list_scripts` | `SCRIPT_READ` | LOW_READ | 最多 100 个文件/目录元数据；不读正文 |
| `read_script` | `SCRIPT_READ` | SENSITIVE_READ | 相对路径；拒绝 `.`、`..`、绝对路径；最多 64 KiB；返回完整正文 SHA-256 与截断标志 |
| `list_dependencies` | `DEPENDENCY_READ` | LOW_READ | 最多 100 条；不返回安装日志 |
| `get_dependency_refresh` | `DEPENDENCY_READ` | LOW_READ | 可选 job_id（UUID），省略时查询当前账户的待复查任务。只查询状态，不触发新任务 |
| `check_dependency` | `DEPENDENCY_READ` | LOW_READ | 精确匹配名称，可按类型过滤，返回是否存在及安装状态 |
| `list_envs` | `ENV_READ_METADATA` | SENSITIVE_READ | 最多 100 条；`values_included=false`，每项 `value_masked=true` |
| `list_logs` | `LOG_READ` | SENSITIVE_READ | 仅列举服务端日志树中的文件，最多 100 条，不返回正文 |
| `read_log_tail` | `LOG_READ` | SENSITIVE_READ | 路径必须存在于日志树；最多 1000 行、64 KiB UTF-8 尾部 |
| `get_task_log` | `LOG_READ` | SENSITIVE_READ | task_id 必填，可指定 trigger_id 或 instance_id，二者互斥。最多返回末尾 1000 行和 64 KiB |

## 受控工具

| 工具 | Scope | 风险 | 关键限制 |
|---|---|---|---|
| `get_operation` | `STATUS_READ` | LOW_READ | 只能读取当前 Agent 自己的 Operation |
| `create_script` | `SCRIPT_WRITE` | CONTROLLED_WRITE | 相对路径；UTF-8 正文最多 512 KiB；目标必须不存在 |
| `update_script` | `SCRIPT_WRITE` | CONTROLLED_WRITE | 正文最多 512 KiB；必须提供 `expected_sha256`；不允许 force |
| `run_task` | `TASK_EXECUTE` | EXECUTION | 单个正整数 id，查看 submitted、trigger_state 和可用的 trigger_id。未确认时先核对触发记录 |
| `stop_task` | `TASK_EXECUTE` | EXECUTION | 指定 id 时停止该任务的全部执行，附带有效的 instance_id 时仅停止对应实例。实例已结束时返回 outcome=ended 和 stopped=false |
| `refresh_dependencies` | `DEPENDENCY_WRITE` | EXECUTION | 只接受 nodejs 或 python3。已有复查任务时返回实际 job_id、job_state、type 和 resumed=true，此时 submitted=false |
| `install_dependency` | `DEPENDENCY_WRITE` | EXECUTION | 类型仅 `nodejs` / `python3` / `linux`；已存在时拒绝并提示重装 |
| `reinstall_dependency` | `DEPENDENCY_WRITE` | EXECUTION | 单个已存在依赖 ID |
| `create_env` | `ENV_WRITE` | CONTROLLED_WRITE | value 最多 64 KiB；响应、Operation、审计均不回显 value |
| `update_env` | `ENV_WRITE` | CONTROLLED_WRITE | 正整数 ID + 完整新 name/value；不读取或返回旧 value |
| `enable_env` | `ENV_WRITE` | CONTROLLED_WRITE | 单个已存在环境变量 ID |
| `disable_env` | `ENV_WRITE` | CONTROLLED_WRITE | 单个已存在环境变量 ID |
| `create_task` | `TASK_WRITE` | CONTROLLED_WRITE | 只接受客户端已经建模并校验的显式任务字段 |
| `update_task` | `TASK_WRITE` | CONTROLLED_WRITE | 正整数 ID；按提供字段合并，至少提供一个可修改字段 |

受控工具的 `state` 表示 MCP 操作状态。即使操作已成功返回，青龙任务仍可能排队或跳过，依赖复查也可能仍在运行。请分别查看 `trigger_state` 与 `job_state`。调用前后检测到账户变更时，客户端会拒绝返回业务数据。此时应先核实原账户的执行记录，避免重复提交。

除 `get_operation` 外，每个受控工具都要求：

```json
{
  "idempotency_key": "client-generated-stable-key",
  "operation_id": "op_... only after approval"
}
```

默认的逐次确认模式下，第一次调用不执行青龙写入，而是返回：

```json
{
  "operation_id": "op_...",
  "state": "waiting_confirmation",
  "confirmation_required": true,
  "next_action": "Ask the user to approve in AzureQL, then poll get_operation"
}
```

用户在应用内验证并批准后，`get_operation` 返回 `approved`。Agent 必须用原工具、完全相同的
业务参数与 `idempotency_key`，并加入返回的 `operation_id` 重试。已完成请求会回放原结果，
不会再次调用青龙。不同参数复用同一 key 返回 `IDEMPOTENCY_CONFLICT`。

若用户已经为该 Agent 显式开启静默授权，当前注册的 `CONTROLLED_WRITE` / `EXECUTION` 工具会在
首次请求时直接执行，不需要 `operation_id` 重试。Operation、幂等、账户绑定、Scope、路径与参数上限、
写入串行化、脚本冲突检查和审计仍然生效；`HIGH_RISK` 工具不会被静默批准。

`update_script` 的最小输入为：

```json
{
  "idempotency_key": "update-foo-20260831-1",
  "path": "scripts/foo.py",
  "content": "...",
  "expected_sha256": "<read_script sha256>"
}
```

`create_task` 支持 `name`、`command`、`schedule_type`、`schedule`、`extra_schedules`、`labels`、
`allow_multiple_instances`、`log_name`、`work_dir`、`task_before` 和 `task_after`；
`schedule_type` 仅为 `normal`、`once`、`boot`。`update_task` 额外要求 `id`，其余字段可选。

## 通用错误码

- `UNAUTHORIZED`：缺失或无效 Agent Token。
- `HOST_OR_ORIGIN_REJECTED`：Host 不属于当前允许地址，或浏览器 Origin 与请求 Host 不匹配。
- `ACCOUNT_NOT_ALLOWED`：Agent 未绑定当前账户。
- `AUTH_RATE_LIMITED` / `RATE_LIMITED`：鉴权或请求限流。
- `REQUEST_TOO_LARGE`：请求体超过 1 MiB。
- `SCOPE_DENIED`：Agent 缺少工具 Scope。
- `CONFIRMATION_DENIED` / `CONFIRMATION_EXPIRED`：应用内拒绝或十分钟内未批准。
- `OPERATION_NOT_FOUND` / `OPERATION_IN_PROGRESS`：Operation 不匹配或 Agent 已有写操作运行中。
- `IDEMPOTENCY_CONFLICT`：同一幂等键用于不同工具、账户或参数。
- `ALREADY_EXISTS`：脚本或依赖目标已存在。
- `SCRIPT_CONFLICT`：脚本 SHA-256 或服务端版本在写入前发生变化。
- `RESULT_TOO_LARGE`：脚本写入超过 512 KiB。
- `INVALID_ARGUMENT`：路径或参数不满足约束。
- `NOT_FOUND`：指定脚本或日志不在当前服务端的可访问列表中。
- `QINGLONG_UNAVAILABLE`：当前青龙服务端无法完成请求。
- `INTERNAL_ERROR`：已隐藏内部实现细节的未知错误。
