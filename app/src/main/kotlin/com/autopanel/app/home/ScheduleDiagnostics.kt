package com.autopanel.app.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.autopanel.core.model.AnomalyPage
import com.autopanel.core.model.DashboardOverview
import com.autopanel.core.ui.i18n.localizedText
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun ScheduleDiagnostics(overview: DashboardOverview, vm: HomeViewModel, close: () -> Unit) {
    // Keep the time boundary stable even if the dashboard refreshes while paging.
    val at = remember { overview.serverNow } ?: return
    val concurrency by produceState<Int?>(null) { value = vm.concurrency() }
    var source by remember { mutableStateOf("panel") }
    var kind by remember { mutableStateOf("missing") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(localizedText("调度诊断", "Schedules")) },
        text = {
            Column {
                overview.triggers?.let { metrics ->
                    val rate = if (metrics.planned == 0) "--" else "${100L * metrics.triggerOnTime / metrics.planned}%"
                    Text(localizedText(
                        "准时触发 $rate · 跳过 ${metrics.skipped} · 并发 ${concurrency ?: "--"}",
                        "On time $rate · Skipped ${metrics.skipped} · Concurrency ${concurrency ?: "--"}"
                    ))
                    val wait = metrics.waitP95?.let { "$it ms" } ?: "--"
                    val start = metrics.scriptStartP95?.let { "$it ms" } ?: "--"
                    Text(localizedText("P95 等待 $wait · 启动 $start", "P95 wait $wait · start $start"))
                }
                Selector(source, listOf(
                    "panel" to localizedText("内置调度", "Panel"),
                    "system" to localizedText("系统调度", "System")
                )) { source = it }
                Selector(kind, listOf(
                    "missing" to localizedText("未触发", "Missed"),
                    "skipped" to localizedText("跳过", "Skipped"),
                    "unconfirmed" to localizedText("未确认", "Unclear")
                )) { kind = it }
                key(source, kind) {
                    var request by remember { mutableIntStateOf(1) }
                    var page by remember { mutableStateOf<AnomalyPage?>(null) }
                    var busy by remember { mutableStateOf(true) }
                    var failed by remember { mutableStateOf(false) }
                    var retry by remember { mutableIntStateOf(0) }
                    LaunchedEffect(request, retry) {
                        busy = true
                        failed = vm.anomalies(source, kind, at, request, page?.revision)
                            .onSuccess { page = it }.isFailure
                        busy = false
                    }
                    val result = page
                    when {
                        busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        failed -> TextButton(onClick = { retry++ }) { Text(localizedText("读取失败，重试", "Retry")) }
                        result == null || result.rows.isEmpty() -> Text(localizedText("暂无异常", "No anomalies"))
                        else -> {
                            val format = remember { DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault()) }
                            LazyColumn(Modifier.heightIn(max = 260.dp).weight(1f, fill = false)) {
                                items(result.rows) { item ->
                                    Text(item.name ?: "#${item.task}")
                                    Text(listOfNotNull(
                                        item.time?.let { format.format(Instant.ofEpochMilli(it)) },
                                        item.rule, item.reason
                                    ).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                                    HorizontalDivider()
                                }
                            }
                            Row {
                                fun navigate(to: Int) { request = to; retry++ }
                                TextButton(enabled = result.page > 1, onClick = { navigate(result.page - 1) }) {
                                    Text(localizedText("上一页", "Prev"))
                                }
                                TextButton(enabled = result.page * result.pageSize < result.total, onClick = { navigate(result.page + 1) }) {
                                    Text(localizedText("下一页", "Next"))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(localizedText("关闭", "Close")) } }
    )
}

@Composable
private fun Selector(current: String, options: List<Pair<String, String>>, choose: (String) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, (value, label) ->
            SegmentedButton(
                selected = value == current,
                onClick = { choose(value) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                icon = {}
            ) { Text(label) }
        }
    }
}
