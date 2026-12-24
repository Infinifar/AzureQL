package com.autopanel.feature.dependency

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.autopanel.core.domain.DependencyRepository
import com.autopanel.core.model.DependencyInfo
import com.autopanel.core.model.DependencyStatus
import com.autopanel.core.model.DependencyType
import com.autopanel.core.model.boundedUtf8Tail
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.URLDecoder
import javax.inject.Inject

@HiltViewModel
class DepViewModel @Inject constructor(
    private val depRepo: DependencyRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(DepUiState(isLoading = true))
    val uiState: StateFlow<DepUiState> = _uiState.asStateFlow()

    private val _events = Channel<DepEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private var dependencies: List<DependencyInfo>? = null
    private var loadJob: Job? = null
    private var statusPollJob: Job? = null

    init { loadDeps() }

    private fun loadDeps(forceRefresh: Boolean = false) {
        if (loadJob?.isActive == true) return
        loadJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = dependencies == null, isRefreshing = forceRefresh) }
            try {
                if (dependencies == null) {
                    depRepo.getCachedDependencies()?.let { cached ->
                        showDependencies(cached)
                        _uiState.update { it.copy(isLoading = false) }
                    }
                }
                depRepo.loadDependencyList(forceRefresh)
                    .onSuccess(::showDependencies)
                    .onFailure { e -> _events.trySend(DepEvent.Message(e.message ?: "加载失败")) }
            } finally {
                _uiState.update { it.copy(isLoading = false, isRefreshing = false) }
            }
        }
    }

    fun refresh() = loadDeps(forceRefresh = true)

    private var checkJob: Job? = null

    /** Opening the page only resumes a job. A new scan always needs an explicit click. */
    fun checkInstalled(type: String? = null) {
        if (checkJob?.isActive == true) return
        checkJob = viewModelScope.launch {
            try {
                _uiState.update { it.copy(checkingType = type, lookingForRefresh = type == null, refreshStatusUnknown = false) }
                val initial = if (type == null) depRepo.refreshStatus() else depRepo.startRefresh(type)
                var job = initial.getOrElse {
                    _uiState.update { state -> state.copy(refreshStatusUnknown = true) }
                    if (type != null) _events.trySend(DepEvent.Message("复查失败"))
                    return@launch
                } ?: return@launch
                if (type != null && job.type != type) _events.trySend(DepEvent.Message("已有其他复查任务运行中"))
                while (job.running) {
                    val active = job
                    _uiState.update { it.copy(checkingType = active.type) }
                    delay(1500)
                    job = depRepo.refreshStatus(active.id).onFailure {
                        _uiState.update { state -> state.copy(refreshStatusUnknown = true) }
                    }.getOrNull() ?: break
                }
                loadJob?.join()
                refresh()
                _events.trySend(DepEvent.Message(when (job.state) {
                    "completed" -> "安装状态复查完成"
                    "failed" -> "复查失败"
                    else -> "无法确认复查结果，请刷新列表"
                }))
            } finally {
                _uiState.update { it.copy(checkingType = null, lookingForRefresh = false) }
            }
        }
    }

    fun onSearch(query: String) {
        _uiState.update { state -> state.copy(searchQuery = query).withFilteredDependencies() }
    }

    fun setTypeFilter(type: String) {
        _uiState.update { state ->
            state.copy(typeFilter = if (state.typeFilter == type) "" else type).withFilteredDependencies()
        }
    }

    fun toggleBatchMode() {
        _uiState.update {
            if (it.isBatchMode) it.copy(isBatchMode = false, selectedIds = emptySet())
            else it.copy(isBatchMode = true, selectedIds = emptySet())
        }
    }

    fun toggleSelection(id: Int) {
        _uiState.update {
            val new = it.selectedIds.toMutableSet()
            if (new.contains(id)) new.remove(id) else new.add(id)
            it.copy(selectedIds = new)
        }
    }

    fun selectAll() {
        _uiState.update {
            if (it.selectedIds.size == it.deps.size) it.copy(selectedIds = emptySet())
            else it.copy(selectedIds = it.deps.mapNotNull { d -> d.id }.toSet())
        }
    }

    fun batchDelete(ids: List<Int>) {
        if (_uiState.value.isMutating) return
        val actionableIds = ids.filterNot(::isDependencyOperationActive)
        if (actionableIds.isEmpty()) return
        _uiState.update { it.copy(isMutating = true) }
        viewModelScope.launch {
            try {
                depRepo.deleteDependencies(actionableIds)
                    .onSuccess { returned ->
                        mergeDependencies(
                            returned.map { dependency ->
                                if (dependency.id?.let(actionableIds::contains) == true) {
                                    dependency.copy(status = DependencyStatus.UNINSTALLING)
                                } else {
                                    dependency
                                }
                            }
                        )
                        _uiState.update {
                            it.copy(
                                isBatchMode = false,
                                selectedIds = emptySet()
                            )
                        }
                        _events.trySend(DepEvent.Message("删除任务已提交"))
                        startStatusPolling(actionableIds.toSet())
                    }
                    .onFailure { e -> _events.trySend(DepEvent.Message("删除失败: ${e.message}")) }
            } finally {
                _uiState.update { it.copy(isMutating = false) }
            }
        }
    }

    fun batchDeleteSelected() = batchDelete(_uiState.value.selectedIds.toList())

    fun batchReinstall(ids: List<Int>) {
        if (_uiState.value.isMutating) return
        val actionableIds = ids.filterNot(::isDependencyOperationActive)
        if (actionableIds.isEmpty()) return
        _uiState.update { it.copy(isMutating = true) }
        viewModelScope.launch {
            try {
                depRepo.reinstallDependencies(actionableIds)
                    .onSuccess { returned ->
                        mergeDependencies(returned)
                        _uiState.update {
                            it.copy(isBatchMode = false, selectedIds = emptySet())
                        }
                        _events.trySend(DepEvent.Message("重新安装已提交"))
                        startStatusPolling(actionableIds.toSet())
                    }
                    .onFailure { e -> _events.trySend(DepEvent.Message("重新安装失败: ${e.message}")) }
            } finally {
                _uiState.update { it.copy(isMutating = false) }
            }
        }
    }

    fun batchReinstallSelected() = batchReinstall(_uiState.value.selectedIds.toList())

    fun requestReinstall(dep: DependencyInfo) {
        if (dep.id == null || dep.isOperationActive() || _uiState.value.isMutating) return
        _uiState.update { it.copy(confirmReinstall = dep) }
    }

    fun dismissReinstall() {
        _uiState.update { it.copy(confirmReinstall = null) }
    }

    fun confirmReinstall() {
        val dep = _uiState.value.confirmReinstall ?: return
        val id = dep.id ?: return
        _uiState.update { it.copy(confirmReinstall = null, isMutating = true) }
        viewModelScope.launch {
            depRepo.reinstallDependencies(listOf(id))
                .onSuccess { returned ->
                    mergeDependencies(returned)
                    _events.trySend(DepEvent.Message("${dep.name ?: "依赖"}重装任务已提交"))
                    startStatusPolling(setOf(id))
                }
                .onFailure { error ->
                    _events.trySend(DepEvent.Message("重新安装失败: ${error.message}"))
            }
            _uiState.update { it.copy(isMutating = false) }
        }
    }

    fun requestDelete(dep: DependencyInfo) {
        if (dep.id == null || dep.isOperationActive() || _uiState.value.isMutating) return
        _uiState.update { it.copy(confirmDelete = dep) }
    }

    fun dismissDelete() {
        _uiState.update { it.copy(confirmDelete = null) }
    }

    fun confirmDelete() {
        val dep = _uiState.value.confirmDelete ?: return
        val id = dep.id ?: return
        _uiState.update { it.copy(confirmDelete = null, isMutating = true) }
        viewModelScope.launch {
            depRepo.deleteDependencies(listOf(id))
                .onSuccess { returned ->
                    mergeDependencies(
                        returned.map { dependency ->
                            if (dependency.id == id) {
                                dependency.copy(status = DependencyStatus.UNINSTALLING)
                            } else {
                                dependency
                            }
                        }
                    )
                    _events.trySend(DepEvent.Message("${dep.name ?: "依赖"}删除任务已提交"))
                    startStatusPolling(setOf(id))
                }
                .onFailure { error ->
                    _events.trySend(DepEvent.Message("删除失败: ${error.message}"))
            }
            _uiState.update { it.copy(isMutating = false) }
        }
    }

    fun showAddDialog() {
        _uiState.update { it.copy(showAddDialog = true, editName = "", editType = "nodejs") }
    }

    fun dismissAddDialog() {
        _uiState.update { it.copy(showAddDialog = false) }
    }

    fun onEditNameChanged(name: String) {
        _uiState.update { it.copy(editName = name) }
    }

    fun onEditTypeChanged(type: String) {
        _uiState.update { it.copy(editType = type) }
    }

    fun addDependency() {
        val s = _uiState.value
        val name = s.editName.trim()
        if (name.isEmpty() || s.isMutating) return
        _uiState.update { it.copy(isMutating = true) }
        viewModelScope.launch {
            try {
                depRepo.addDependency(name, s.editType)
                    .onSuccess { returned ->
                        mergeDependencies(returned)
                        _uiState.update {
                            it.copy(
                                showAddDialog = false,
                                editName = ""
                            )
                        }
                        _events.trySend(DepEvent.Message("$name 安装任务已提交"))
                        startStatusPolling(returned.mapNotNull(DependencyInfo::id).toSet())
                    }
                    .onFailure { e ->
                        _events.trySend(DepEvent.Message(e.message ?: "安装失败"))
                    }
            } finally {
                _uiState.update { it.copy(isMutating = false) }
            }
        }
    }

    fun showLog(dep: DependencyInfo) {
        val id = dep.id ?: return
        val name = dep.name ?: "依赖"
        viewModelScope.launch {
            _uiState.update { it.copy(logDepName = name, isLoadingLog = true, showLogSheet = true) }
            depRepo.getDependenceLog(id)
                .onSuccess { log ->
                    val window = log.boundedUtf8Tail()
                    _uiState.update {
                        it.copy(
                            logContent = window.content,
                            logTruncated = window.truncated,
                            logError = null,
                            isLoadingLog = false
                        )
                    }
                }
                .onFailure { e ->
                    _uiState.update {
                        it.copy(
                            logContent = null,
                            logTruncated = false,
                            logError = e.message ?: "未知错误",
                            isLoadingLog = false
                        )
                    }
                }
        }
    }

    fun dismissLog() {
        _uiState.update {
            it.copy(
                logContent = null,
                logTruncated = false,
                logError = null,
                logDepName = "",
                showLogSheet = false
            )
        }
    }

    private fun showDependencies(list: List<DependencyInfo>) {
        dependencies = list
        _uiState.update { it.withFilteredDependencies() }
    }

    private fun DepUiState.withFilteredDependencies(): DepUiState {
        val list = dependencies ?: return this
        if (searchQuery.isEmpty() && typeFilter.isEmpty()) return copy(deps = list)
        val type = typeFilter.takeIf(String::isNotEmpty)?.let(DependencyType::toCode)
        val matchesName = dependencyNameFilter(searchQuery)
        return copy(deps = list.filter { (type == null || it.type == type) && matchesName(it.name.orEmpty()) })
    }

    private fun mergeDependencies(updates: List<DependencyInfo>) {
        loadJob?.cancel()
        val current = dependencies
        if (current == null || updates.isEmpty()) {
            loadDeps(forceRefresh = true)
            return
        }
        val updatesById = updates.mapNotNull { item -> item.id?.let { it to item } }.toMap()
        val existingIds = current.mapNotNull(DependencyInfo::id).toSet()
        showDependencies(current.map { dependency ->
            dependency.id?.let(updatesById::get) ?: dependency
        } + updates.filter { it.id !in existingIds })
    }

    private fun startStatusPolling(ids: Set<Int>) {
        if (ids.isEmpty()) return
        statusPollJob?.cancel()
        statusPollJob = viewModelScope.launch {
            repeat(DEPENDENCY_STATUS_POLL_ATTEMPTS) {
                delay(DEPENDENCY_STATUS_POLL_DELAY_MS)
                val result = depRepo.loadDependencyList(forceRefresh = true)
                val dependencies = result.getOrNull() ?: return@repeat
                showDependencies(dependencies)
                val tracked = dependencies.filter { it.id?.let(ids::contains) == true }
                if (tracked.isEmpty() || tracked.none(DependencyInfo::isOperationActive)) {
                    return@launch
                }
            }
        }
    }

    private fun isDependencyOperationActive(id: Int): Boolean =
        _uiState.value.deps.firstOrNull { it.id == id }?.isOperationActive() == true

    private companion object {
        const val DEPENDENCY_STATUS_POLL_ATTEMPTS = 300
        const val DEPENDENCY_STATUS_POLL_DELAY_MS = 1_000L
    }
}

private fun dependencyNameFilter(query: String): (String) -> Boolean {
    if (query.isEmpty()) return { true }
    // QingLong searches with LIKE and also matches URL-encoded dependency names.
    val patterns = query.takeIf { '%' in it || '_' in it }?.split('%')?.filter(String::isNotEmpty)
        ?.map { segment ->
            val pattern = segment.split('_').joinToString(".") { Regex.escape(it) }
            Regex(pattern, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        }
    fun matches(value: String): Boolean {
        if (patterns == null) return value.contains(query, ignoreCase = true)
        var offset = 0
        for (pattern in patterns) {
            offset = (pattern.find(value, offset) ?: return false).range.last + 1
        }
        return true
    }
    return { name ->
        matches(name) || ('%' in name && runCatching {
            matches(URLDecoder.decode(name.replace("+", "%2B"), Charsets.UTF_8.name()))
        }.getOrDefault(false))
    }
}
