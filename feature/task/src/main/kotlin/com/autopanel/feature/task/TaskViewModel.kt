package com.autopanel.feature.task

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.autopanel.core.domain.TaskRepository
import com.autopanel.core.model.TaskDraft
import com.autopanel.core.model.TaskInfo
import com.autopanel.core.model.TaskLogChunk
import com.autopanel.core.model.TaskLogQuery
import com.autopanel.core.model.TaskTrigger
import com.autopanel.core.model.boundedUtf8Tail
import com.autopanel.core.model.TaskScheduleType
import com.autopanel.core.model.TaskStatus
import com.autopanel.core.model.toDraft
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject

private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
private const val BACKUP_DIR = "tasks"
private const val BACKUP_FILE = "tasks_backup.json"
private const val TASK_LOG_CHUNK_BYTES = 64 * 1024
private const val TASK_LOG_POLL_MS = 2_000L

@HiltViewModel
class TaskViewModel @Inject constructor(
    private val taskRepo: TaskRepository,
    @param:ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(TaskUiState())
    val uiState: StateFlow<TaskUiState> = _uiState.asStateFlow()

    private val _events = Channel<TaskEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private var pendingDraft: TaskDraft? = null
    private var refreshJob: Job? = null
    private var logJob: Job? = null
    private val lastSubmissions = mutableMapOf<Int, String>()

    init { loadTasks() }

    fun loadTasks(page: Int = 1) {
        if (page == 1) refreshJob?.cancel() else if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            val search = _uiState.value.searchQuery
            val labels = _uiState.value.selectedLabels
            _uiState.update {
                if (page == 1) it.copy(isRefreshing = true, isLoading = true, isLoadingMore = false)
                else it.copy(isLoadingMore = true)
            }
            if (page == 1 && !_uiState.value.isBatchMode) {
                taskRepo.getCachedTasks(search = search, page = page, size = PAGE_SIZE, labels = labels)
                    ?.let { (list, total) ->
                        ensureActive()
                        _uiState.update {
                            if (it.isBatchMode) it else it.copy(
                                tasks = list,
                                availableLabels = mergeLabels(it.availableLabels, list),
                                currentPage = page,
                                hasMore = hasMoreTasks(page, list.size, total),
                                isLoading = false
                            )
                        }
                    }
            }
            taskRepo.getTasks(search = search, page = page, size = PAGE_SIZE, labels = labels)
                .onSuccess { (list, total) ->
                    ensureActive()
                    _uiState.update {
                        val tasks = if (page == 1) list else it.tasks + list
                        it.copy(
                            tasks = tasks,
                            selectedIds = if (it.selectedIds.isEmpty() || page != 1) it.selectedIds
                                else it.selectedIds.intersect(tasks.mapNotNull(TaskInfo::id).toSet()),
                            availableLabels = mergeLabels(it.availableLabels, list),
                            currentPage = page,
                            hasMore = hasMoreTasks(page, list.size, total),
                            isRefreshing = false,
                            isLoading = false,
                            isLoadingMore = false
                        )
                    }
                }
                .onFailure { e ->
                    ensureActive()
                    _uiState.update {
                        it.copy(
                            isRefreshing = false,
                            isLoading = false,
                            isLoadingMore = false
                        )
                    }
                    _events.trySend(TaskEvent.Message(e.message ?: "加载失败"))
                }
        }
    }

    fun loadMore() {
        val s = _uiState.value
        if (!s.isRefreshing && !s.isLoadingMore && s.hasMore) loadTasks(s.currentPage + 1)
    }

    fun refresh() = loadTasks(1)

    fun onSearch(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        loadTasks(1)
    }

    fun toggleLabelFilter(label: String) {
        _uiState.update { state ->
            val selected = state.selectedLabels.toMutableSet().apply {
                if (!add(label)) remove(label)
            }
            state.copy(
                selectedLabels = selected,
                isBatchMode = false,
                selectedIds = emptySet()
            )
        }
        loadTasks(1)
    }

    fun clearLabelFilters() {
        if (_uiState.value.selectedLabels.isEmpty()) return
        _uiState.update {
            it.copy(selectedLabels = emptySet(), isBatchMode = false, selectedIds = emptySet())
        }
        loadTasks(1)
    }

    fun loadLabelSummaries() {
        if (_uiState.value.isLoadingLabelSummaries || _uiState.value.isUpdatingLabel) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingLabelSummaries = true) }
            fetchAllTasksForLabels()
                .onSuccess { tasks ->
                    _uiState.update { state ->
                        val summaries = buildLabelSummaries(state.availableLabels, tasks)
                        state.copy(
                            availableLabels = summaries.map(TaskLabelSummary::name),
                            labelSummaries = summaries,
                            isLoadingLabelSummaries = false
                        )
                    }
                }
                .onFailure { error ->
                    _uiState.update { it.copy(isLoadingLabelSummaries = false) }
                    _events.trySend(TaskEvent.Message("加载标签失败: ${error.message}"))
                }
        }
    }

    fun renameLabel(oldName: String, requestedName: String) {
        val newName = requestedName.trim()
        when {
            newName.isEmpty() -> {
                _events.trySend(TaskEvent.Message("标签名称不能为空"))
                return
            }
            newName.length > MAX_LABEL_LENGTH -> {
                _events.trySend(TaskEvent.Message("标签名称不能超过 $MAX_LABEL_LENGTH 个字符"))
                return
            }
            newName == oldName -> return
        }
        if (_uiState.value.isUpdatingLabel) return

        viewModelScope.launch {
            _uiState.update { it.copy(isUpdatingLabel = true) }
            val tasks = fetchAllTasksForLabels().getOrElse { error ->
                _uiState.update { it.copy(isUpdatingLabel = false) }
                _events.trySend(TaskEvent.Message("加载标签失败: ${error.message}"))
                return@launch
            }
            val knownLabels = (_uiState.value.availableLabels + tasks.flatMap { it.labels.orEmpty() })
                .map(String::trim)
                .filter(String::isNotEmpty)
            if (knownLabels.any { it != oldName && it.equals(newName, ignoreCase = true) }) {
                _uiState.update { it.copy(isUpdatingLabel = false) }
                _events.trySend(TaskEvent.Message("标签已存在: $newName"))
                return@launch
            }

            val referencedTasks = tasks.filter { task ->
                task.labels.orEmpty().any { it.trim() == oldName }
            }
            val updatedTasks = tasks.toMutableList()
            var successCount = 0
            var failedCount = 0
            referencedTasks.forEach { task ->
                if (task.id == null) {
                    failedCount++
                    return@forEach
                }
                val updatedLabels = task.labels.orEmpty()
                    .map { label -> if (label.trim() == oldName) newName else label.trim() }
                    .filter(String::isNotEmpty)
                    .distinct()
                taskRepo.updateTask(task.toDraft().copy(labels = updatedLabels))
                    .onSuccess {
                        successCount++
                        val index = updatedTasks.indexOf(task)
                        if (index >= 0) updatedTasks[index] = task.copy(labels = updatedLabels)
                    }
                    .onFailure { failedCount++ }
            }

            val completed = failedCount == 0
            _uiState.update { state ->
                val retainedLabels = if (completed) {
                    state.availableLabels.map { if (it == oldName) newName else it }
                } else {
                    state.availableLabels + newName
                }
                val summaries = buildLabelSummaries(retainedLabels, updatedTasks)
                state.copy(
                    availableLabels = summaries.map(TaskLabelSummary::name),
                    labelSummaries = summaries,
                    selectedLabels = if (completed) {
                        state.selectedLabels.mapTo(linkedSetOf()) {
                            if (it == oldName) newName else it
                        }
                    } else {
                        state.selectedLabels
                    },
                    isUpdatingLabel = false
                )
            }
            if (completed) {
                _events.trySend(TaskEvent.Message("标签已重命名"))
            } else {
                _events.trySend(
                    TaskEvent.Message("标签部分更新: 成功 $successCount，失败 $failedCount")
                )
            }
            if (successCount > 0 || referencedTasks.isEmpty()) loadTasks(1)
        }
    }

    fun deleteUnusedLabel(label: String) {
        if (_uiState.value.isUpdatingLabel) return
        viewModelScope.launch {
            _uiState.update { it.copy(isUpdatingLabel = true) }
            val tasks = fetchAllTasksForLabels().getOrElse { error ->
                _uiState.update { it.copy(isUpdatingLabel = false) }
                _events.trySend(TaskEvent.Message("加载标签失败: ${error.message}"))
                return@launch
            }
            val referenceCount = tasks.count { task ->
                task.labels.orEmpty().any { it.trim() == label }
            }
            if (referenceCount > 0) {
                _uiState.update { state ->
                    val summaries = buildLabelSummaries(state.availableLabels, tasks)
                    state.copy(
                        availableLabels = summaries.map(TaskLabelSummary::name),
                        labelSummaries = summaries,
                        isUpdatingLabel = false
                    )
                }
                _events.trySend(TaskEvent.Message("标签被 $referenceCount 个任务引用，不能删除"))
                return@launch
            }

            val wasSelected = label in _uiState.value.selectedLabels
            _uiState.update { state ->
                state.copy(
                    availableLabels = state.availableLabels - label,
                    labelSummaries = state.labelSummaries.filterNot { it.name == label },
                    selectedLabels = state.selectedLabels - label,
                    isUpdatingLabel = false
                )
            }
            _events.trySend(TaskEvent.Message("标签已删除"))
            if (wasSelected) loadTasks(1)
        }
    }

    private suspend fun fetchAllTasksForLabels(): Result<List<TaskInfo>> {
        val tasks = mutableListOf<TaskInfo>()
        var page = 1
        while (page <= MAX_LABEL_PAGES) {
            val (items, total) = taskRepo.getTasks(
                search = "",
                page = page,
                size = LABEL_PAGE_SIZE,
                labels = emptySet()
            ).getOrElse { return Result.failure(it) }
            tasks += items
            if (items.isEmpty() || items.size < LABEL_PAGE_SIZE || (total > 0 && tasks.size >= total)) {
                return Result.success(tasks.distinctBy(TaskInfo::stableLabelKey))
            }
            page++
        }
        return Result.failure(IllegalStateException("任务数量超过标签管理的安全分页上限"))
    }

    fun toggleBatchMode() {
        _uiState.update { it.copy(isBatchMode = !it.isBatchMode, selectedIds = emptySet()) }
    }

    fun toggleSelection(id: Int) {
        _uiState.update {
            if (!it.isBatchMode || it.tasks.none { task -> task.id == id }) return@update it
            val new = it.selectedIds.toMutableSet()
            if (new.contains(id)) new.remove(id) else new.add(id)
            it.copy(selectedIds = new)
        }
    }

    fun selectAll() {
        _uiState.update {
            if (!it.isBatchMode) return@update it
            val loaded = it.tasks.mapNotNullTo(linkedSetOf(), TaskInfo::id)
            it.copy(selectedIds = if (it.selectedIds == loaded) emptySet() else loaded)
        }
    }

    fun runTask(task: TaskInfo) {
        task.id?.let { batchRun(listOf(it)) }
    }

    fun stopTask(task: TaskInfo) {
        task.id?.let { batchStop(listOf(it)) }
    }

    fun batchRun(ids: List<Int>) = batchOp(ids) { selected ->
        taskRepo.runTasks(selected).onSuccess { result ->
            selected.forEach(lastSubmissions::remove)
            result.receipts.filter { it.queued }.forEach { lastSubmissions[it.taskId] = it.triggerId }
            val receipt = result.receipts.singleOrNull()
            val message = when {
                result.unknown > 0 -> "已排队 ${result.queued}，已跳过 ${result.skipped}，未确认 ${result.unknown}，请先核对触发记录"
                result.queued == 1 && result.skipped == 0 -> "任务已加入队列"
                receipt?.reason == "overlap" -> "任务正在运行，已跳过本次触发"
                else -> "已排队 ${result.queued}，已跳过 ${result.skipped}"
            }
            _events.trySend(TaskEvent.Message(message))
        }
    }
    fun batchStop(ids: List<Int>) = batchOp(ids) { taskRepo.stopTasks(it) }
    fun batchEnable(ids: List<Int>) = batchOp(ids) { taskRepo.enableTasks(it) }
    fun batchDisable(ids: List<Int>) = batchOp(ids) { taskRepo.disableTasks(it) }
    fun batchPin(ids: List<Int>) = batchOp(ids) { taskRepo.pinTasks(it) }
    fun batchUnpin(ids: List<Int>) = batchOp(ids) { taskRepo.unpinTasks(it) }
    fun batchDelete(ids: List<Int>) = batchOp(ids) { taskRepo.deleteTasks(it) }

    fun togglePin(task: TaskInfo) {
        val id = task.id ?: return
        val pin = !task.pinned
        updatePinnedState(setOf(id), pin)
        viewModelScope.launch {
            val result = if (pin) taskRepo.pinTasks(listOf(id)) else taskRepo.unpinTasks(listOf(id))
            result
                .onSuccess { loadTasks(1) }
                .onFailure { error ->
                    updatePinnedState(setOf(id), !pin)
                    _events.trySend(
                        TaskEvent.Message(
                            if (pin) "置顶失败: ${error.message}" else "取消置顶失败: ${error.message}"
                        )
                    )
                }
        }
    }

    private fun updatePinnedState(ids: Set<Int>, pinned: Boolean) {
        _uiState.update { state ->
            state.copy(
                tasks = state.tasks
                    .map { task ->
                        if (task.id?.let(ids::contains) == true) {
                            task.copy(isPinned = if (pinned) 1 else 0)
                        } else {
                            task
                        }
                    }
                    .sortedByDescending(TaskInfo::pinned)
            )
        }
    }

    private companion object {
        const val PAGE_SIZE = 50
        const val LABEL_PAGE_SIZE = 100
        const val MAX_LABEL_PAGES = 100
        const val MAX_LABEL_LENGTH = 100

        fun hasMoreTasks(page: Int, pageItemCount: Int, total: Int): Boolean =
            if (total > 0) page * PAGE_SIZE < total else pageItemCount >= PAGE_SIZE

        fun mergeLabels(existing: List<String>, tasks: List<TaskInfo>): List<String> =
            (existing + tasks.flatMap { it.labels.orEmpty() })
                .map(String::trim)
                .filter(String::isNotEmpty)
                .distinct()
                .sortedWith(String.CASE_INSENSITIVE_ORDER)

        fun buildLabelSummaries(knownLabels: List<String>, tasks: List<TaskInfo>): List<TaskLabelSummary> {
            val normalizedTaskLabels = tasks.map { task ->
                task.labels.orEmpty().map(String::trim).filter(String::isNotEmpty).distinct()
            }
            return (knownLabels + normalizedTaskLabels.flatten())
                .map(String::trim)
                .filter(String::isNotEmpty)
                .distinct()
                .sortedWith(String.CASE_INSENSITIVE_ORDER)
                .map { label ->
                    TaskLabelSummary(
                        name = label,
                        referenceCount = normalizedTaskLabels.count { label in it }
                    )
                }
        }
    }

    fun batchRunSelected() = batchRun(_uiState.value.selectedIds.toList())
    fun batchStopSelected() = batchStop(_uiState.value.selectedIds.toList())
    fun batchEnableSelected() = batchEnable(_uiState.value.selectedIds.toList())
    fun batchDisableSelected() = batchDisable(_uiState.value.selectedIds.toList())
    fun batchPinSelected() = batchPin(_uiState.value.selectedIds.toList())
    fun batchUnpinSelected() = batchUnpin(_uiState.value.selectedIds.toList())
    fun batchDeleteSelected() = batchDelete(_uiState.value.selectedIds.toList())

    private fun <T> batchOp(ids: List<Int>, op: suspend (List<Int>) -> Result<T>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            op(ids)
                .onFailure { e -> _events.trySend(TaskEvent.Message("操作失败: ${e.message}")) }
            _uiState.update { it.copy(isBatchMode = false, selectedIds = emptySet()) }
            loadTasks(1)
        }
    }

    fun showEditDialog(task: TaskInfo? = null) {
        _uiState.update { it.copy(editingTask = task, showEditDialog = true, editError = null) }
    }

    fun dismissEditDialog() {
        _uiState.update { it.copy(editingTask = null, showEditDialog = false, editError = null) }
    }

    fun submitEdit(draft: TaskDraft) {
        val normalized = draft.copy(
            name = draft.name.trim(),
            command = draft.command.trim(),
            schedule = draft.schedule.trim(),
            extraSchedules = draft.extraSchedules.map { it.copy(schedule = it.schedule.trim()) },
            labels = draft.labels.map(String::trim).filter(String::isNotBlank).distinct(),
            logName = draft.logName.trim(),
            workDir = draft.workDir.trim(),
            taskBefore = draft.taskBefore.trim(),
            taskAfter = draft.taskAfter.trim()
        )
        validateTaskDraft(normalized)?.let { message ->
            _uiState.update { it.copy(editError = message) }
            return
        }
        _uiState.update { it.copy(editError = null) }

        if (normalized.id == null) {
            val dup = _uiState.value.tasks.find {
                it.name == normalized.name && it.command == normalized.command
            }
            if (dup != null) {
                pendingDraft = normalized
                _uiState.update { it.copy(duplicateTask = dup, showDuplicateDialog = true) }
                return
            }
        }
        doSubmitEdit(normalized)
    }

    fun confirmDuplicate() {
        val draft = pendingDraft ?: return
        pendingDraft = null
        _uiState.update { it.copy(duplicateTask = null, showDuplicateDialog = false) }
        doSubmitEdit(draft)
    }

    fun dismissDuplicate() {
        pendingDraft = null
        _uiState.update { it.copy(duplicateTask = null, showDuplicateDialog = false) }
    }

    private fun doSubmitEdit(draft: TaskDraft) {
        viewModelScope.launch {
            val result = if (draft.id == null) taskRepo.addTask(draft) else taskRepo.updateTask(draft)
            result
                .onSuccess {
                    _uiState.update { it.copy(editingTask = null, showEditDialog = false, editError = null) }
                    loadTasks(1)
                }
                .onFailure { e ->
                    _uiState.update { it.copy(editError = e.message ?: "保存失败") }
                }
        }
    }

    suspend fun previewSchedule(schedule: String) = taskRepo.previewSchedule(schedule)
    suspend fun triggers(id: Int, before: TaskTrigger?) = taskRepo.taskTriggers(id, before?.cursor)
    suspend fun instances(id: Int, before: Long?) = taskRepo.taskInstances(id, before)
    suspend fun dailyResults(id: Int) = taskRepo.taskDailyResults(id)
    fun lastSubmission(id: Int) = lastSubmissions[id]

    fun stopInstance(id: Int, instance: Long) {
        viewModelScope.launch {
            val message = taskRepo.stopInstance(id, instance).fold(
                onSuccess = { if (it == "ended") "实例已经结束" else "已停止该实例" },
                onFailure = { "停止实例失败，请刷新执行记录" }
            )
            _events.trySend(TaskEvent.Message(message))
            loadTasks(1)
        }
    }

    fun showLog(task: TaskInfo, target: TaskLogQuery = TaskLogQuery()) {
        val id = task.id ?: return
        logJob?.cancel()
        val initiallyStreaming = task.statusCode == TaskStatus.RUNNING ||
            task.statusCode == TaskStatus.QUEUED
        _uiState.update {
            it.copy(
                logTaskId = id,
                logContent = null,
                logTruncated = false,
                logError = null,
                logStreaming = initiallyStreaming,
                showLogSheet = true
            )
        }
        logJob = viewModelScope.launch {
            streamTaskLog(id, initiallyStreaming, target)
        }
    }

    fun dismissLog() {
        logJob?.cancel()
        logJob = null
        // The overlay remains composed until its exit transition completes. Retain the rendered
        // payload so dismissal cannot replace the log with a one-frame loading indicator.
        _uiState.update { it.copy(showLogSheet = false, logStreaming = false) }
    }

    private suspend fun streamTaskLog(id: Int, initiallyStreaming: Boolean, target: TaskLogQuery) {
        var query = target
        var firstRequest = true
        var nextOffset: Long? = null
        var renderedContent = ""
        var renderedTruncated = false
        var taskActive = initiallyStreaming
        var drainRemaining = false

        while (isActiveLog(id)) {
            val requestedOffset = if (firstRequest) null else nextOffset
            var chunkSucceeded = false
            val result = taskRepo.getTaskLogChunk(
                id = id,
                offset = requestedOffset,
                limit = TASK_LOG_CHUNK_BYTES,
                tail = firstRequest,
                query = query
            )
            if (!isActiveLog(id)) return
            result
                .onSuccess { chunk ->
                    chunkSucceeded = true
                    val previous = query
                    query = query.advance(chunk)
                    if (query.targeted) {
                        taskActive = chunk.logStatus.isRunningLogStatus()
                    } else if (chunk.logStatus.isRunningLogStatus()) {
                        taskActive = true
                    }
                    val pathChanged = previous.previousPath != null && chunk.logPath != previous.previousPath
                    val replaceContent = firstRequest || chunk.reset || pathChanged || shouldResetLog(nextOffset, chunk)
                    if (replaceContent || chunk.content.isNotEmpty()) {
                        val combined = if (replaceContent) chunk.content else renderedContent + chunk.content
                        val window = combined.boundedUtf8Tail()
                        renderedContent = window.content
                        renderedTruncated = (!replaceContent && renderedTruncated) || window.truncated
                    }
                    // QingLong marks *every* non-zero offset truncated, including empty EOF polls.
                    // The visible tail lost its prefix only on an initial/rotated read or a local trim.
                    renderedTruncated = renderedTruncated || (replaceContent && chunk.offset > 0)
                    nextOffset = chunk.nextOffset
                    drainRemaining = chunk.nextOffset < chunk.total &&
                        (replaceContent || requestedOffset == null || chunk.nextOffset > requestedOffset)
                    _uiState.update { state ->
                        if (state.logTaskId != id) state else state.copy(
                            logContent = renderedContent,
                            logTruncated = renderedTruncated,
                            logError = null,
                            logStreaming = taskActive || drainRemaining,
                            showLogSheet = true
                        )
                    }
                }
                .onFailure { error ->
                    if (query.targeted) taskActive = false
                    _uiState.update { state ->
                        if (state.logTaskId != id) state else state.copy(
                            logError = error.message ?: "未知错误",
                            logStreaming = taskActive,
                            showLogSheet = true
                        )
                    }
                    drainRemaining = false
                }
            firstRequest = false
            if (taskActive) {
                delay(TASK_LOG_POLL_MS)
                // Instance/trigger status is authoritative. Another overlapping run may still be live.
                if (query.targeted) continue
                taskRepo.getTask(id)
                    .onSuccess { latest ->
                        taskActive = latest.statusCode == TaskStatus.RUNNING ||
                            latest.statusCode == TaskStatus.QUEUED
                        _uiState.update { state ->
                            if (state.logTaskId != id) state else state.copy(
                                tasks = state.tasks.map { item ->
                                    if (item.id == id) latest else item
                                },
                                // A terminal status still requires one final cursor read; QingLong
                                // The remaining log may span more than one bounded page.
                                logStreaming = true
                            )
                        }
                    }
                    // A transient status failure must not stop an already-running log stream. The
                    // next cursor request will surface a real log error and the next status call can
                    // recover the terminal state.
                continue
            }
            if (!chunkSucceeded || !drainRemaining) break
        }
        if (!isActiveLog(id)) return
        if (query.targeted && initiallyStreaming && !taskActive) loadTasks(1)
        _uiState.update { state ->
            if (state.logTaskId != id) state else state.copy(logStreaming = false)
        }
    }

    private suspend fun isActiveLog(id: Int): Boolean =
        kotlinx.coroutines.currentCoroutineContext().isActive && _uiState.value.logTaskId == id &&
            _uiState.value.showLogSheet

    private fun shouldResetLog(previousOffset: Long?, chunk: TaskLogChunk): Boolean =
        previousOffset != null &&
            (chunk.offset < previousOffset || chunk.total < previousOffset)

    private fun String?.isRunningLogStatus(): Boolean = when (this?.lowercase()) {
        "running", "queued", "0", "0.0", "0.5", "3" -> true
        else -> false
    }

    fun exportTasks(uri: Uri? = null) {
        viewModelScope.launch {
            try {
                val tasks = _uiState.value.tasks
                val jsonText = json.encodeToString(tasks)
                if (uri != null) {
                    withContext(Dispatchers.IO) {
                        val out = context.contentResolver.openOutputStream(uri, "rwt")
                            ?: context.contentResolver.openOutputStream(uri, "w")
                            ?: throw IOException("无法写入所选位置")
                        out.use { it.write(jsonText.toByteArray(Charsets.UTF_8)) }
                    }
                    _events.trySend(TaskEvent.Message("已导出 ${tasks.size} 条任务"))
                } else {
                    val dir = File(context.getExternalFilesDir(null), BACKUP_DIR)
                    dir.mkdirs()
                    val file = File(dir, BACKUP_FILE)
                    withContext(Dispatchers.IO) {
                        file.writeText(jsonText)
                    }
                    _events.trySend(TaskEvent.Message("已导出 ${tasks.size} 条任务到 ${file.absolutePath}"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.trySend(TaskEvent.Message("导出失败: ${e.message}"))
            }
        }
    }

    fun importTasks(source: InputStream? = null) {
        viewModelScope.launch {
            try {
                val text = if (source != null) {
                    source.use { input ->
                        withContext(Dispatchers.IO) {
                            input.bufferedReader().use { it.readText() }
                        }
                    }
                } else {
                    val dir = File(context.getExternalFilesDir(null), BACKUP_DIR)
                    val file = File(dir, BACKUP_FILE)
                    if (!file.exists()) {
                        _events.trySend(TaskEvent.Message("备份文件不存在: ${file.absolutePath}"))
                        return@launch
                    }
                    withContext(Dispatchers.IO) { file.readText() }
                }
                val imported = json.decodeFromString<List<TaskInfo>>(text)
                if (imported.isEmpty()) {
                    _events.trySend(TaskEvent.Message("备份文件为空"))
                    return@launch
                }
                var success = 0
                for (task in imported) {
                    if (task.name.isNullOrBlank() || task.command.isNullOrBlank() || task.schedule.isNullOrBlank()) {
                        continue
                    }
                    taskRepo.addTask(task.toDraft().copy(id = null))
                        .onSuccess { success++ }
                }
                _events.trySend(TaskEvent.Message("已导入 $success / ${imported.size} 条任务"))
                loadTasks(1)
            } catch (e: Exception) {
                _events.trySend(TaskEvent.Message("导入失败: ${e.message}"))
            }
        }
    }
}

private fun TaskInfo.stableLabelKey(): String =
    id?.let { "id:$it" } ?: "${name.orEmpty()}|${command.orEmpty()}|${schedule.orEmpty()}"

internal fun containsTaskCommand(command: String): Boolean =
    Regex("(^|[;&|\\r\\n])\\s*task(?:\\s|$)", RegexOption.IGNORE_CASE).containsMatchIn(command)

private fun validateTaskDraft(draft: TaskDraft): String? = when {
    draft.name.isBlank() -> "请输入任务名称"
    draft.command.isBlank() -> "请输入任务命令"
    draft.scheduleType == TaskScheduleType.NORMAL && draft.schedule.isBlank() -> "请输入定时规则"
    draft.extraSchedules.any { it.schedule.isBlank() } ->
        "请填写或删除空的附加定时规则"
    draft.maxQueueWait !in 0..86400 || draft.catchupSeconds !in 0..86400 -> "时间范围为 0–86400 秒"
    draft.logName.length > 100 -> "日志名称不能超过 100 个字符"
    containsTaskCommand(draft.taskBefore) -> "执行前不能包含 task 命令"
    containsTaskCommand(draft.taskAfter) -> "执行后不能包含 task 命令"
    else -> null
}
