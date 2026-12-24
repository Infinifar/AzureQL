package com.autopanel.feature.settings

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.autopanel.core.domain.DashboardIssue
import com.autopanel.core.model.AnomalyPage
import com.autopanel.core.ui.i18n.englishQuantity
import com.autopanel.core.ui.i18n.localizedText
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun ScheduleDiagnosticsScreen(
    onBack: () -> Unit,
    viewModel: ScheduleDiagnosticsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val refreshAt = state.refreshAtElapsedMs
    LaunchedEffect(lifecycle, refreshAt) {
        if (refreshAt == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(refreshAt - SystemClock.elapsedRealtime())
            if (viewModel.uiState.value.refreshAtElapsedMs == refreshAt) viewModel.refresh()
        }
    }
    ScheduleDiagnosticsContent(
        state, onBack, viewModel::refresh, viewModel::selectSource, viewModel::selectKind, viewModel::goToPage
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScheduleDiagnosticsContent(
    state: DiagnosticsState,
    onBack: () -> Unit,
    refresh: () -> Unit,
    selectSource: (ScheduleSource) -> Unit,
    selectKind: (AnomalyKind) -> Unit,
    goToPage: (Int) -> Unit
) {
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(localizedText("调度诊断", "Schedule diagnostics")) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, localizedText("返回", "Back"))
                }
            },
            actions = {
                IconButton(onClick = refresh) { Icon(Icons.Default.Refresh, localizedText("刷新", "Refresh")) }
            }
        )
    }) { padding ->
        val page = state.page
        val zone = remember(page?.zone) {
            page?.zone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
        }
        val format = remember(zone) { DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(zone) }
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (state.overview?.triggers != null) item { Overview(state) }
            item {
                Selector(state.source, listOf(
                    ScheduleSource.PANEL to localizedText("内置调度", "Panel"),
                    ScheduleSource.SYSTEM to localizedText("系统调度", "System")
                ), selectSource)
                Selector(state.kind, listOf(
                    AnomalyKind.MISSING to localizedText("未触发", "Missed"),
                    AnomalyKind.SKIPPED to localizedText("跳过", "Skipped"),
                    AnomalyKind.UNCONFIRMED to localizedText("未确认", "Unconfirmed")
                ), selectKind)
            }
            when {
                state.issue != null -> item { DiagnosticsError(state.issue, state.source, refresh) }
                page == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                else -> {
                    item { Summary(page, state.source, zone) }
                    items(page.rows) { row ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(row.name?.takeIf { it.isNotBlank() } ?: "#${row.task}", style = MaterialTheme.typography.titleMedium)
                            val time = row.time?.let { format.format(Instant.ofEpochMilli(it)) }
                                ?: row.observed?.let {
                                    val observed = format.format(Instant.ofEpochMilli(it))
                                    localizedText("收到记录 $observed", "Observed $observed")
                                }
                            val details = listOfNotNull(
                                time, row.rule, row.reason
                            )
                            if (details.isNotEmpty()) {
                                Text(details.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                            }
                            HorizontalDivider(Modifier.padding(top = 8.dp))
                        }
                    }
                    if (page.total > page.pageSize) item {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { goToPage(page.page - 1) }, enabled = page.page > 1) {
                                Text(localizedText("上一页", "Previous"))
                            }
                            Text("${page.page} / ${(page.total - 1) / page.pageSize + 1}")
                            TextButton(
                                onClick = { goToPage(page.page + 1) },
                                enabled = page.page.toLong() * page.pageSize < page.total
                            ) { Text(localizedText("下一页", "Next")) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Overview(state: DiagnosticsState) {
    val metrics = state.overview?.triggers ?: return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(localizedText("今日调度总览", "All schedules today"), style = MaterialTheme.typography.titleMedium)
            val rate = if (metrics.planned == 0) "--" else "${100L * metrics.triggerOnTime / metrics.planned}%"
            Text(localizedText(
                "准时触发 $rate · 跳过 ${metrics.skipped} · 并发 ${state.concurrency ?: "--"}",
                "On time $rate · Skipped ${metrics.skipped} · Concurrency ${state.concurrency ?: "--"}"
            ))
            val wait = metrics.waitP95?.let { "$it ms" } ?: "--"
            val start = metrics.scriptStartP95?.let { "$it ms" } ?: "--"
            Text(localizedText("P95 等待 $wait · 启动 $start", "P95 wait $wait · start $start"))
        }
    }
}

@Composable
private fun Summary(page: AnomalyPage, source: ScheduleSource, zone: ZoneId) {
    val audit = when (source) {
        ScheduleSource.PANEL -> page.summary?.audit
        ScheduleSource.SYSTEM -> page.summary?.systemAudit
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (audit != null) {
            Text(localizedText(
                "计划触发 ${audit.expected} 次 · 已观测 ${audit.observed} 次",
                "Expected ${audit.expected} · Observed ${audit.observed}"
            ), style = MaterialTheme.typography.titleMedium)
            if (audit.pending || audit.partial) {
                Text(localizedText("部分调度计划尚未确认，统计可能不完整。", "Some schedule changes are unconfirmed. Counts may be incomplete."))
            }
        }
        Text(when {
            page.rows.isNotEmpty() -> localizedText("共 ${page.total} 条 · ${zone.id}", "${englishQuantity(page.total, "record")} · ${zone.id}")
            audit?.expected == 0 -> noCoverage(source)
            else -> localizedText("当前筛选条件下暂无异常", "No anomalies match these filters")
        }, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (page.changed) Text(localizedText("记录有更新，已返回第一页", "Records changed. Showing the first page."))
    }
}

@Composable
private fun noCoverage(source: ScheduleSource) = when (source) {
    ScheduleSource.PANEL -> localizedText("今天暂无可核对的内置调度计划。", "No panel schedules to check today.")
    ScheduleSource.SYSTEM -> localizedText(
        "今天暂无可核对的系统调度计划。由青龙内置调度执行的任务，请切换到「内置调度」查看。",
        "No system schedules to check today. For tasks scheduled by QingLong, select Panel."
    )
}

@Composable
private fun DiagnosticsError(issue: DashboardIssue, source: ScheduleSource, retry: () -> Unit) {
    Column {
        Text(when (issue) {
            DashboardIssue.UNAVAILABLE -> when (source) {
                ScheduleSource.PANEL -> localizedText(
                    "当前时段的内置调度记录暂不可用，请稍后重试。",
                    "Panel schedule records are unavailable for this period. Try again later."
                )
                ScheduleSource.SYSTEM -> localizedText(
                    "当前时段的系统调度记录暂不可用。请稍后重试，或切换到「内置调度」。",
                    "System schedule records are unavailable for this period. Try again later or select Panel."
                )
            }
            DashboardIssue.EXPIRED -> localizedText("统计时间已过期，请刷新。", "This snapshot has expired. Refresh to continue.")
            DashboardIssue.ACCESS_DENIED -> localizedText("请检查登录状态和仪表盘读取权限。", "Check your login and dashboard read permission.")
            DashboardIssue.UNSUPPORTED -> localizedText("面板未提供调度诊断，请确认青龙版本为 2.25.0 或更高。", "Schedule diagnostics require QingLong 2.25.0 or later.")
            DashboardIssue.READ_FAILED -> localizedText("读取调度诊断失败，请检查面板连接。", "Could not load diagnostics. Check your connection.")
        })
        TextButton(onClick = retry) { Text(localizedText("重试", "Retry")) }
    }
}

@Composable
private fun <T> Selector(current: T, options: List<Pair<T, String>>, choose: (T) -> Unit) {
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
