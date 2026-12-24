package com.autopanel.feature.env

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.autopanel.core.domain.EnvRepository
import com.autopanel.core.model.EnvInfo
import com.autopanel.core.model.EnvStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject

private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
private const val BACKUP_DIR = "environments"
private const val BACKUP_FILE = "envs_backup.json"
private const val IMPORT_BATCH_SIZE = 25
private val exportRegex = Regex("""export\s+(\w+)\s*=\s*["']([^"']*)["']""")

/** 环境变量名称合法规则：以字母/下划线开头，后续为字母数字下划线 */
private val envNameRegex = Regex("^[a-zA-Z_][a-zA-Z0-9_]*\$")

@Serializable
private data class EnvBackupEntry(
    val name: String? = null,
    val value: String? = null,
    val remarks: String? = null,
    val status: Int? = null,
    val isPinned: Int? = null
)

private data class EnvBackupKey(val name: String, val value: String)

@HiltViewModel
class EnvViewModel @Inject constructor(
    private val envRepo: EnvRepository,
    @param:ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(EnvUiState())
    val uiState: StateFlow<EnvUiState> = _uiState.asStateFlow()

    private val _events = Channel<EnvEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private var pendingName = ""
    private var pendingValue = ""
    private var pendingRemarks = ""

    private var loadJob: Job? = null

    init { loadEnvs() }

    fun loadEnvs() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, isLoading = true) }
            val result = envRepo.getEnvs(search = _uiState.value.searchQuery)
            ensureActive()
            _uiState.update { state ->
                val envs = result.getOrNull() ?: state.envs
                val selected = if (state.selectedIds.isEmpty()) emptySet()
                    else state.selectedIds.intersect(envs.mapNotNull { it.id }.toSet())
                state.copy(
                    envs = envs, isRefreshing = false, isLoading = false,
                    selectedIds = selected,
                    showDeleteConfirm = state.showDeleteConfirm && selected == state.selectedIds
                )
            }
            result.onFailure { _events.trySend(EnvEvent.Message(it.message ?: "加载失败")) }
        }
    }

    fun refresh() = loadEnvs()

    fun onSearch(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        loadEnvs()
    }

    fun toggleBatchMode() {
        _uiState.update {
            it.copy(isBatchMode = !it.isBatchMode, selectedIds = emptySet(), showDeleteConfirm = false)
        }
    }

    fun toggleSelection(id: Int) {
        _uiState.update { state ->
            if (!state.isBatchMode || state.envs.none { it.id == id }) return@update state
            val ids = state.selectedIds
            state.copy(selectedIds = if (id in ids) ids - id else ids + id, showDeleteConfirm = false)
        }
    }

    fun selectAll() {
        _uiState.update { state ->
            if (!state.isBatchMode) return@update state
            val ids = state.envs.mapNotNullTo(mutableSetOf()) { it.id }
            state.copy(selectedIds = if (state.selectedIds == ids) emptySet() else ids, showDeleteConfirm = false)
        }
    }

    fun batchEnable(ids: List<Int>) = batchOp(ids) { envRepo.enableEnvs(it) }
    fun batchDisable(ids: List<Int>) = batchOp(ids) { envRepo.disableEnvs(it) }
    fun batchDelete(ids: List<Int>) = batchOp(ids) { envRepo.deleteEnvs(it) }
    fun batchPin(ids: List<Int>) = batchOp(ids) { envRepo.pinEnvs(it) }
    fun batchUnpin(ids: List<Int>) = batchOp(ids) { envRepo.unpinEnvs(it) }

    fun batchEnableSelected() = batchEnable(_uiState.value.selectedIds.toList())
    fun batchDisableSelected() = batchDisable(_uiState.value.selectedIds.toList())
    fun batchPinSelected() = batchPin(_uiState.value.selectedIds.toList())
    fun batchUnpinSelected() = batchUnpin(_uiState.value.selectedIds.toList())

    /** 单个变量开关切换：绿=启用，红=禁用 */
    fun toggleStatus(env: EnvInfo) {
        val id = env.id ?: return
        val enable = env.status != EnvStatus.ENABLED
        // 乐观更新，开关立即翻转
        _uiState.update { s ->
            s.copy(envs = s.envs.map {
                if (it.id == id) it.copy(status = if (enable) EnvStatus.ENABLED else EnvStatus.DISABLED)
                else it
            })
        }
        viewModelScope.launch {
            val result = if (enable) envRepo.enableEnvs(listOf(id)) else envRepo.disableEnvs(listOf(id))
            result.onFailure { e ->
                _events.trySend(EnvEvent.Message("操作失败: ${e.message}"))
                loadEnvs() // 失败回滚到服务端真实状态
            }
        }
    }

    fun togglePin(env: EnvInfo) {
        val id = env.id ?: return
        val pin = !env.pinned
        updatePinnedState(setOf(id), pin)
        viewModelScope.launch {
            val result = if (pin) envRepo.pinEnvs(listOf(id)) else envRepo.unpinEnvs(listOf(id))
            result
                .onSuccess { loadEnvs() }
                .onFailure { error ->
                    updatePinnedState(setOf(id), !pin)
                    _events.trySend(
                        EnvEvent.Message(
                            if (pin) "置顶失败: ${error.message}" else "取消置顶失败: ${error.message}"
                        )
                    )
                }
        }
    }

    private fun updatePinnedState(ids: Set<Int>, pinned: Boolean) {
        _uiState.update { state ->
            state.copy(
                envs = state.envs
                    .map { env ->
                        if (env.id?.let(ids::contains) == true) {
                            env.copy(isPinned = if (pinned) 1 else 0)
                        } else {
                            env
                        }
                    }
                    .sortedByDescending(EnvInfo::pinned)
            )
        }
    }

    fun batchDeleteSelected() {
        if (_uiState.value.selectedIds.isEmpty()) return
        _uiState.update { it.copy(showDeleteConfirm = true) }
    }

    fun confirmDeleteSelected() {
        val state = _uiState.value
        if (!state.showDeleteConfirm) return
        val ids = state.selectedIds.toList()
        _uiState.update { it.copy(showDeleteConfirm = false) }
        batchDelete(ids)
    }

    fun dismissDeleteConfirm() {
        _uiState.update { it.copy(showDeleteConfirm = false) }
    }

    private fun batchOp(ids: List<Int>, op: suspend (List<Int>) -> Result<Unit>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            op(ids)
                .onFailure { e -> _events.trySend(EnvEvent.Message("操作失败: ${e.message}")) }
            _uiState.update { it.copy(isBatchMode = false, selectedIds = emptySet()) }
            loadEnvs()
        }
    }

    fun showEditDialog(env: EnvInfo? = null) {
        _uiState.update { it.copy(editingEnv = env, showEditDialog = true) }
    }

    fun dismissEditDialog() {
        _uiState.update { it.copy(editingEnv = null, showEditDialog = false) }
    }

    fun submitEdit(name: String, value: String, remarks: String?) {
        val existing = _uiState.value.editingEnv
        if (existing == null) {
            val dup = _uiState.value.envs.find { it.name == name }
            if (dup != null) {
                pendingName = name
                pendingValue = value
                pendingRemarks = remarks ?: ""
                _uiState.update { it.copy(duplicateEnv = dup, showDuplicateDialog = true) }
                return
            }
        }
        doSubmitEdit(name, value, remarks)
    }

    fun confirmDuplicate() {
        _uiState.update { it.copy(duplicateEnv = null, showDuplicateDialog = false) }
        doSubmitEdit(pendingName, pendingValue, pendingRemarks)
    }

    fun dismissDuplicate() {
        _uiState.update { it.copy(duplicateEnv = null, showDuplicateDialog = false) }
    }

    private fun doSubmitEdit(name: String, value: String, remarks: String?) {
        val existing = _uiState.value.editingEnv
        viewModelScope.launch {
            val result: Result<Unit> = existing?.id?.let { id ->
                envRepo.updateEnv(id, name, value, remarks)
            } ?: envRepo.addEnvs(listOf(Triple(name, value, remarks))).map { }
            result
                .onSuccess {
                    _uiState.update { it.copy(editingEnv = null, showEditDialog = false) }
                    _events.trySend(EnvEvent.Message("保存成功"))
                    loadEnvs()
                }
                .onFailure { e ->
                    _events.trySend(EnvEvent.Message(e.message ?: "保存失败"))
                }
        }
    }

    fun showImportDialog() {
        _uiState.update { it.copy(showImportDialog = true, importText = "") }
    }

    fun dismissImportDialog() {
        _uiState.update { it.copy(showImportDialog = false, importText = "") }
    }

    fun onImportTextChanged(text: String) {
        _uiState.update { it.copy(importText = text) }
    }

    fun parseAndImport() {
        val text = _uiState.value.importText.trim()
        if (text.isEmpty()) return

        val parsed = exportRegex.findAll(text).map { mr ->
            Triple(mr.groupValues[1], mr.groupValues[2], null as String?)
        }.toList()

        if (parsed.isEmpty()) {
            _events.trySend(EnvEvent.Message("未找到有效的 export 语句"))
            return
        }

        viewModelScope.launch {
            envRepo.addEnvs(parsed)
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            showImportDialog = false,
                            importText = ""
                        )
                    }
                    _events.trySend(EnvEvent.Message("已导入 ${parsed.size} 条变量"))
                    loadEnvs()
                }
                .onFailure { e ->
                    _events.trySend(EnvEvent.Message("导入失败: ${e.message}"))
                }
        }
    }

    fun exportEnvs(uri: Uri? = null) {
        viewModelScope.launch {
            try {
                val envs = envRepo.getEnvs("").getOrElse { throw it }
                val backup = envs.map { env ->
                    EnvBackupEntry(
                        name = env.name,
                        value = env.value,
                        remarks = env.remarks,
                        status = env.status,
                        isPinned = env.isPinned
                    )
                }
                val jsonText = json.encodeToString(backup)
                if (uri != null) {
                    withContext(Dispatchers.IO) {
                        val out = context.contentResolver.openOutputStream(uri, "rwt")
                            ?: context.contentResolver.openOutputStream(uri, "w")
                            ?: throw IOException("无法写入所选位置")
                        out.use { it.write(jsonText.toByteArray(Charsets.UTF_8)) }
                    }
                    _events.trySend(EnvEvent.Message("已导出 ${envs.size} 条变量"))
                } else {
                    val dir = File(context.getExternalFilesDir(null), BACKUP_DIR)
                    dir.mkdirs()
                    val file = File(dir, BACKUP_FILE)
                    withContext(Dispatchers.IO) {
                        file.writeText(jsonText)
                    }
                    _events.trySend(EnvEvent.Message("已导出 ${envs.size} 条变量到 ${file.absolutePath}"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.trySend(EnvEvent.Message("导出失败: ${e.message}"))
            }
        }
    }

    fun importEnvs(source: InputStream? = null) {
        if (_uiState.value.isImportingBackup) {
            runCatching { source?.close() }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isImportingBackup = true) }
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
                        _events.trySend(EnvEvent.Message("备份文件不存在: ${file.absolutePath}"))
                        return@launch
                    }
                    withContext(Dispatchers.IO) { file.readText() }
                }
                if (text.isBlank()) {
                    _events.trySend(EnvEvent.Message("备份文件为空"))
                    return@launch
                }
                val imported = json.decodeFromString<List<EnvBackupEntry>>(text)
                if (imported.isEmpty()) {
                    _events.trySend(EnvEvent.Message("备份文件为空"))
                    return@launch
                }

                val structurallyValidEntries = imported.mapNotNull { entry ->
                    val name = entry.name?.takeIf(envNameRegex::matches) ?: return@mapNotNull null
                    val value = entry.value ?: return@mapNotNull null
                    entry.copy(name = name, value = value)
                }
                val invalidCount = imported.size - structurallyValidEntries.size
                val validEntries = structurallyValidEntries
                    .distinctBy { EnvBackupKey(it.name.orEmpty(), it.value.orEmpty()) }
                val duplicateInBackupCount = structurallyValidEntries.size - validEntries.size
                if (validEntries.isEmpty()) {
                    _events.trySend(EnvEvent.Message("备份中没有有效环境变量"))
                    return@launch
                }

                val before = envRepo.getEnvs("").getOrElse { throw it }
                val beforeKeys = before.mapNotNull { env -> env.backupKey() }.toSet()
                val candidates = validEntries.filter { it.backupKey() !in beforeKeys }

                candidates.chunked(IMPORT_BATCH_SIZE).forEach { batch ->
                    val request = batch.map { Triple(it.name.orEmpty(), it.value.orEmpty(), it.remarks) }
                    val batchResult = envRepo.addEnvs(request)
                    if (batchResult.isFailure) {
                        val currentKeys = envRepo.getEnvs("")
                            .getOrDefault(emptyList())
                            .mapNotNull { env -> env.backupKey() }
                            .toSet()
                        batch
                            .filter { it.backupKey() !in currentKeys }
                            .forEach { entry ->
                                envRepo.addEnvs(
                                    listOf(Triple(entry.name.orEmpty(), entry.value.orEmpty(), entry.remarks))
                                )
                            }
                    }
                }

                val after = envRepo.getEnvs("").getOrElse { throw it }
                val afterByKey = after.mapNotNull { env -> env.backupKey()?.let { it to env } }.toMap()
                val successful = candidates.count { entry ->
                    afterByKey.containsKey(entry.backupKey())
                }
                val skipped = validEntries.size - candidates.size + duplicateInBackupCount
                val failed = candidates.size - successful

                val pinIds = validEntries
                    .filter { it.isPinned == 1 }
                    .mapNotNull { afterByKey[it.backupKey()]?.id }
                val disableIds = validEntries
                    .filter { it.status == EnvStatus.DISABLED }
                    .mapNotNull { afterByKey[it.backupKey()]?.id }
                if (pinIds.isNotEmpty()) envRepo.pinEnvs(pinIds)
                if (disableIds.isNotEmpty()) envRepo.disableEnvs(disableIds)

                _events.trySend(
                    EnvEvent.Message(
                        buildString {
                            append("环境变量导入完成：新增 ").append(successful)
                            append("，跳过重复 ").append(skipped)
                            if (invalidCount > 0) append("，无效 ").append(invalidCount)
                            if (failed > 0) append("，失败 ").append(failed)
                        }
                    )
                )
                loadEnvs()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.trySend(EnvEvent.Message("导入失败: ${e.message}"))
            } finally {
                _uiState.update { it.copy(isImportingBackup = false) }
            }
        }
    }

    private fun EnvBackupEntry.backupKey(): EnvBackupKey =
        EnvBackupKey(name.orEmpty(), value.orEmpty())

    private fun EnvInfo.backupKey(): EnvBackupKey? {
        val validName = name ?: return null
        val validValue = value ?: return null
        return EnvBackupKey(validName, validValue)
    }
}
