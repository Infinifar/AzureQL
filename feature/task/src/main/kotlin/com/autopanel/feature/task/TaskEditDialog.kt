package com.autopanel.feature.task

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import com.autopanel.core.model.SchedulePreview
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autopanel.core.model.TaskDraft
import com.autopanel.core.model.TaskInfo
import com.autopanel.core.model.TaskExtraSchedule
import com.autopanel.core.model.TaskScheduleType
import com.autopanel.core.model.toDraft
import com.autopanel.core.ui.i18n.localizedText
import com.autopanel.core.ui.i18n.localizedMessage
import com.autopanel.core.ui.i18n.isEnglishUi

@Composable
fun TaskEditDialog(
    task: TaskInfo?,
    error: String?,
    onDismiss: () -> Unit,
    onSubmit: (TaskDraft) -> Unit,
    preview: suspend (String) -> Result<SchedulePreview>,
    onOpenScript: (String) -> Unit = {}
) {
    var draft by remember(task) { mutableStateOf(task?.toDraft() ?: TaskDraft()) }
    var maximum by remember(task) { mutableStateOf(draft.maxQueueWait.toString()) }
    var catchup by remember(task) { mutableStateOf(draft.catchupSeconds.toString()) }
    val maxSeconds = maximum.toIntOrNull() ?: 0
    val catchupSeconds = catchup.toIntOrNull() ?: 0
    var labelInput by remember(task) { mutableStateOf("") }
    val beforeHasTaskCommand = containsTaskCommand(draft.taskBefore)
    val afterHasTaskCommand = containsTaskCommand(draft.taskAfter)
    val resolvedScriptPath = resolveTaskScriptPath(draft.command)
    val canSubmit = maxSeconds <= 86400 && catchupSeconds <= 86400 && draft.name.isNotBlank() &&
        draft.command.isNotBlank() &&
        (draft.scheduleType != TaskScheduleType.NORMAL || draft.schedule.isNotBlank()) &&
        draft.extraSchedules.none { it.schedule.isBlank() } &&
        !beforeHasTaskCommand &&
        !afterHasTaskCommand &&
        draft.logName.length <= 100

    fun addLabel() {
        val label = labelInput.trim()
        if (label.isNotEmpty() && label !in draft.labels) {
            draft = draft.copy(labels = draft.labels + label)
        }
        labelInput = ""
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (task != null) localizedText("编辑任务", "Edit task")
                    else localizedText("新建任务", "New task")
                )
                if (error != null) {
                    Text(localizedMessage(error, isEnglishUi()), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 620.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = draft.name,
                    onValueChange = { draft = draft.copy(name = it) },
                    label = { Text(localizedText("名称", "Name")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = draft.command,
                    onValueChange = { draft = draft.copy(command = it) },
                    label = { Text(localizedText("命令/脚本", "Command / script")) },
                    placeholder = {
                        Text(localizedText("支持脚本路径或系统可执行命令", "Enter a script path or executable command"))
                    },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
                if (resolvedScriptPath != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = { onOpenScript(resolvedScriptPath) }) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
                            Text(localizedText("打开脚本", "Open script"))
                        }
                    }
                }

                Text(localizedText("定时类型", "Schedule type"), style = MaterialTheme.typography.labelMedium)
                ScheduleTypeSelector(
                    selected = draft.scheduleType,
                    onSelected = { draft = draft.copy(scheduleType = it) },
                    modifier = Modifier.fillMaxWidth()
                )

                if (draft.scheduleType == TaskScheduleType.NORMAL) {
                    OutlinedTextField(
                        value = draft.schedule,
                        onValueChange = { draft = draft.copy(schedule = it) },
                        label = { Text(localizedText("定时规则", "Schedule")) },
                        placeholder = { Text(localizedText("秒(可选) 分 时 天 月 周", "Optional seconds, minute, hour, day, month, weekday")) },
                        supportingText = {
                            Text(
                                localizedText(
                                    "支持 @hourly、@daily 等宏；日期与星期同时受限时按 OR 执行，夏令时按服务器时区处理。",
                                    "Supports macros such as @hourly and @daily. Restricted day-of-month and weekday use OR; DST follows the server time zone."
                                )
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    SchedulePreviewText(draft.schedule.trim(), preview)
                    draft.extraSchedules.forEachIndexed { index, schedule ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = schedule.schedule,
                                onValueChange = { value ->
                                    draft = draft.copy(
                                        extraSchedules = draft.extraSchedules.toMutableList().also { it[index] = schedule.copy(schedule = value) }
                                    )
                                },
                                label = { Text(localizedText("附加定时规则", "Additional schedule")) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = {
                                    draft = draft.copy(
                                        extraSchedules = draft.extraSchedules.filterIndexed { itemIndex, _ -> itemIndex != index }
                                    )
                                }
                            ) {
                                Icon(Icons.Default.Delete, localizedText("删除定时规则", "Remove schedule"))
                            }
                        }
                    }
                    TextButton(onClick = { draft = draft.copy(extraSchedules = draft.extraSchedules + TaskExtraSchedule("")) }) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Text(localizedText("新增定时规则", "Add schedule"))
                    }
                }

                Text(localizedText("标签", "Labels"), style = MaterialTheme.typography.labelMedium)
                if (draft.labels.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        draft.labels.forEach { label ->
                            InputChip(
                                selected = false,
                                onClick = { draft = draft.copy(labels = draft.labels - label) },
                                label = { Text(label) },
                                trailingIcon = { Icon(Icons.Default.Close, localizedText("删除标签", "Remove label")) }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = labelInput,
                    onValueChange = { labelInput = it },
                    label = { Text(localizedText("新建标签", "New label")) },
                    singleLine = true,
                    trailingIcon = {
                        IconButton(onClick = ::addLabel, enabled = labelInput.isNotBlank()) {
                            Icon(Icons.Default.Add, localizedText("添加标签", "Add label"))
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Text(localizedText("实例模式", "Instance mode"), style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = !draft.allowMultipleInstances,
                        onClick = { draft = draft.copy(allowMultipleInstances = false) },
                        label = {
                            Text(
                                localizedText("单实例", "Single instance"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = draft.allowMultipleInstances,
                        onClick = { draft = draft.copy(allowMultipleInstances = true) },
                        label = {
                            Text(
                                localizedText("多实例", "Multiple instances"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                FilterChip(
                    selected = draft.skipIfPending,
                    onClick = { draft = draft.copy(skipIfPending = !draft.skipIfPending) },
                    label = { Text(localizedText("排队或运行时跳过重复触发", "Skip if queued or running")) }
                )
                SecondsField(localizedText("最长排队时间", "Max queue wait"), maximum) { maximum = it }
                SecondsField(localizedText("重启补跑回看时长", "Restart catch-up"), catchup) { catchup = it }

                OutlinedTextField(
                    value = draft.logName,
                    onValueChange = { draft = draft.copy(logName = it) },
                    label = { Text(localizedText("日志名称", "Log name")) },
                    placeholder = { Text("Lenovo_LenovoClub_347") },
                    supportingText = {
                        Text(
                            if (draft.logName.length > 100) {
                                localizedText("日志名称不能超过 100 个字符", "Log name cannot exceed 100 characters")
                            } else {
                                localizedText("留空自动生成；也可使用 /dev/null 丢弃日志", "Leave blank to generate automatically, or use /dev/null")
                            }
                        )
                    },
                    isError = draft.logName.length > 100,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = draft.workDir,
                    onValueChange = { draft = draft.copy(workDir = it) },
                    label = { Text(localizedText("工作目录", "Working directory")) },
                    placeholder = { Text(localizedText("留空自动检测，或输入相对/绝对路径", "Leave blank for auto-detection, or enter a relative/absolute path")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = draft.taskBefore,
                    onValueChange = { draft = draft.copy(taskBefore = it) },
                    label = { Text(localizedText("执行前", "Before task")) },
                    placeholder = { Text(localizedText("请输入运行任务前要执行的命令，不能包含 task 命令", "Enter commands to run before the task; task commands are not allowed")) },
                    supportingText = if (beforeHasTaskCommand) {
                        { Text(localizedText("不能包含 task 命令", "A task command is not allowed")) }
                    } else null,
                    isError = beforeHasTaskCommand,
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = draft.taskAfter,
                    onValueChange = { draft = draft.copy(taskAfter = it) },
                    label = { Text(localizedText("执行后", "After task")) },
                    placeholder = { Text(localizedText("请输入运行任务后要执行的命令，不能包含 task 命令", "Enter commands to run after the task; task commands are not allowed")) },
                    supportingText = if (afterHasTaskCommand) {
                        { Text(localizedText("不能包含 task 命令", "A task command is not allowed")) }
                    } else null,
                    isError = afterHasTaskCommand,
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSubmit(draft.copy(maxQueueWait = maxSeconds, catchupSeconds = catchupSeconds)) }, enabled = canSubmit) {
                Text(localizedText("保存", "Save"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(localizedText("取消", "Cancel")) }
        }
    )
}

@Composable
private fun ScheduleTypeSelector(
    selected: TaskScheduleType,
    onSelected: (TaskScheduleType) -> Unit,
    modifier: Modifier = Modifier
) {
    val options = listOf(
        TaskScheduleType.NORMAL to localizedText("常规定时", "Regular"),
        TaskScheduleType.ONCE to localizedText("手动运行", "Manual"),
        TaskScheduleType.BOOT to localizedText("开机运行", "At boot")
    )

    SingleChoiceSegmentedButtonRow(modifier = modifier) {
        options.forEachIndexed { index, (type, label) ->
            SegmentedButton(
                selected = selected == type,
                onClick = { onSelected(type) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                modifier = Modifier.weight(1f),
                icon = {}
            ) {
                Text(
                    text = label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }
}

@Composable
private fun SecondsField(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.length <= 5 && it.all { c -> c in '0'..'9' }) change(it) },
        label = { Text(label) },
        isError = (value.toIntOrNull() ?: 0) > 86400,
        supportingText = { Text(localizedText("0–86400 秒，0 表示关闭", "0–86400 seconds, 0 disables")) },
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun SchedulePreviewText(schedule: String, preview: suspend (String) -> Result<SchedulePreview>) {
    if (schedule.isBlank()) return
    val result by produceState<Result<SchedulePreview>?>(null, schedule) {
        value = null
        delay(550)
        value = preview(schedule)
    }
    val data = result?.getOrNull()
    if (data != null) {
        val zone = runCatching { ZoneId.of(data.timezone) }.getOrDefault(ZoneId.of("UTC"))
        val formatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(zone)
        Text(
            localizedText("主规则预览", "Main schedule") + " · $zone\n" +
                data.times.joinToString(" · ") { formatter.format(Instant.ofEpochMilli(it)) },
            style = MaterialTheme.typography.bodySmall
        )
    } else if (result != null) {
        Text(localizedText("无法预览，请检查定时规则", "Preview unavailable. Check the schedule."))
    }
}
