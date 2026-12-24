package com.autopanel.feature.task

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.autopanel.core.model.TaskDailyResult
import com.autopanel.core.model.TaskInfo
import com.autopanel.core.model.TaskInstance
import com.autopanel.core.model.TaskLogQuery
import com.autopanel.core.model.TaskTrigger
import com.autopanel.core.ui.i18n.localizedText

@Composable
internal fun ExecutionHistory(task: TaskInfo, viewModel: TaskViewModel, onDismiss: () -> Unit) {
    val id = task.id ?: return
    var tab by remember(id) { mutableIntStateOf(0) }
    var revision by remember(id) { mutableIntStateOf(0) }
    var stopping by remember(id) { mutableStateOf<Long?>(null) }
    fun open(query: TaskLogQuery) {
        onDismiss()
        viewModel.showLog(task, query)
    }
    stopping?.let { instance ->
        AlertDialog(
            onDismissRequest = { stopping = null },
            title = { Text(localizedText("仅停止实例 #$instance？", "Stop only instance #$instance?")) },
            confirmButton = {
                TextButton(onClick = { viewModel.stopInstance(id, instance); onDismiss() }) {
                    Text(localizedText("停止", "Stop"))
                }
            },
            dismissButton = { TextButton(onClick = { stopping = null }) { Text(localizedText("取消", "Cancel")) } }
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(task.name.orEmpty(), maxLines = 2) },
        text = {
            Column {
                val titles = listOf(localizedText("触发", "Triggers"), localizedText("实例", "Runs"), localizedText("每日", "Daily"))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    titles.forEachIndexed { index, label ->
                        SegmentedButton(
                            selected = index == tab,
                            onClick = { tab = index },
                            shape = SegmentedButtonDefaults.itemShape(index, titles.size),
                            icon = {}
                        ) { Text(label) }
                    }
                }
                if (tab == 0) viewModel.lastSubmission(id)?.let { trigger ->
                    TextButton(onClick = { open(TaskLogQuery(triggerId = trigger)) }) {
                        Text(localizedText("上次手动提交的日志", "Last manual submission"))
                    }
                }
                key(id, revision, tab) {
                    when (tab) {
                        0 -> HistoryRows<TaskTrigger>(
                            load = { viewModel.triggers(id, it) },
                            identity = { it.id }
                        ) { row ->
                            Text("${row.source} · ${row.state} · ${formatTimestamp(row.observedAt / 1000)}")
                            Text(row.id, style = MaterialTheme.typography.labelSmall)
                            row.reason?.let { Text(it) }
                            row.queueWaitMs?.let { Text(localizedText("已等待 $it ms", "Waiting $it ms")) }
                            ExitCode(row.exitCode)
                            TextButton(onClick = { open(TaskLogQuery(triggerId = row.id)) }) {
                                Text(localizedText("查看日志", "View log"))
                            }
                        }
                        1 -> HistoryRows<TaskInstance>(
                            load = { viewModel.instances(id, it?.id) },
                            identity = { it.id }
                        ) { row ->
                            val status = when (row.status) {
                                0 -> localizedText("运行中", "Running")
                                1 -> localizedText("已完成", "Finished")
                                2 -> localizedText("已停止", "Stopped")
                                3 -> localizedText("失败", "Failed")
                                else -> localizedText("未知", "Unknown")
                            }
                            Text("#${row.id} · $status · ${formatTimestamp(row.startedAtSeconds)}")
                            row.finishedAtSeconds?.let { Text(localizedText("结束 ", "Ended ") + formatTimestamp(it)) }
                            ExitCode(row.exitCode)
                            Row {
                                TextButton(onClick = { open(TaskLogQuery(instanceId = row.id)) }) {
                                    Text(localizedText("查看日志", "View log"))
                                }
                                if (row.running) TextButton(onClick = { stopping = row.id }) {
                                    Text(localizedText("停止此实例", "Stop instance"))
                                }
                            }
                        }
                        else -> HistoryRows<TaskDailyResult>(
                            load = { viewModel.dailyResults(id) },
                            identity = { it.day }
                        ) { row ->
                            Text(row.day, style = MaterialTheme.typography.titleSmall)
                            Text(localizedText(
                                "退出成功 ${row.exitSuccess} · 失败 ${row.exitFail}",
                                "Exits · ${row.exitSuccess} succeeded · ${row.exitFail} failed"
                            ))
                            Text(localizedText(
                                "面板统计 ${row.bookedSuccess} 成功 · ${row.bookedFail} 失败",
                                "Recorded · ${row.bookedSuccess} succeeded · ${row.bookedFail} failed"
                            ))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(localizedText("关闭", "Close")) } },
        dismissButton = { TextButton(onClick = { revision++ }) { Text(localizedText("刷新", "Refresh")) } }
    )
}

@Composable
private fun ExitCode(code: Int?) {
    if (code != null) Text(localizedText("退出码 $code", "Exit code $code"))
}

private const val PAGE_SIZE = 25

@Composable
private fun <T> HistoryRows(
    load: suspend (T?) -> Result<List<T>>,
    identity: (T) -> Any,
    content: @Composable (T) -> Unit
) {
    var rows by remember { mutableStateOf(emptyList<T>()) }
    var page by remember { mutableIntStateOf(0) }
    var more by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(page) {
        loading = true
        // Request one extra item so the final page never needs a speculative network round trip.
        val result = load(rows.lastOrNull())
        result.onSuccess { next ->
            rows = (rows + next.take(PAGE_SIZE)).distinctBy(identity)
            more = next.size > PAGE_SIZE
        }
        failed = result.isFailure
        loading = false
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
        items(rows, key = identity) { row ->
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) { content(row) }
            HorizontalDivider()
        }
        item {
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                failed || more -> TextButton(onClick = { page++ }) {
                    Text(if (failed) localizedText("加载失败，重试", "Failed, retry") else localizedText("加载更多", "Load more"))
                }
                rows.isEmpty() -> Text(localizedText("暂无记录", "No records"))
            }
        }
    }
}
