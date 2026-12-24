package com.autopanel.feature.script

import kotlinx.coroutines.ensureActive
import android.app.Activity
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.autopanel.core.domain.ScriptRepository
import com.autopanel.core.domain.ScriptDraft
import com.autopanel.core.domain.ScriptDraftUploadResult
import com.autopanel.core.domain.ScriptHistoryConflictException
import com.autopanel.core.domain.SubscriptionRepository
import com.autopanel.core.model.ScriptFile
import com.autopanel.core.model.SubscriptionDraft
import com.autopanel.core.model.SubscriptionInfo
import com.autopanel.core.model.SubscriptionLogChunk
import com.autopanel.core.model.boundedUtf8Head
import com.autopanel.core.model.boundedUtf8Tail
import com.autopanel.core.model.toDraft
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import javax.inject.Inject

private const val INLINE_EDITOR_MAX_BYTES = 512L * 1024L
private const val EXTERNAL_EDITOR_MAX_BYTES = 10L * 1024L * 1024L
private const val SCRIPT_HISTORY_MAX_BYTES = 1L * 1024L * 1024L
private const val MAX_IMPORTED_SCRIPT_BYTES = 10 * 1024 * 1024
private const val SUBSCRIPTION_LOG_CHUNK_BYTES = 64 * 1024
private const val SUBSCRIPTION_LOG_POLL_MS = 2_000L
private const val SUBSCRIPTION_LOG_STARTUP_POLLS = 3
private const val EXTERNAL_EDITOR_RETURN_DELAY_MS = 300L
private const val KEY_EXTERNAL_EDITOR_FILENAME = "externalEditorFilename"
private const val KEY_EXTERNAL_EDITOR_PATH = "externalEditorPath"

@HiltViewModel
class ScriptViewModel @Inject constructor(
    private val scriptRepo: ScriptRepository,
    private val subscriptionRepo: SubscriptionRepository,
    @param:ApplicationContext private val context: Context,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle()
) : ViewModel() {

    private val _uiState = MutableStateFlow(ScriptUiState())
    val uiState: StateFlow<ScriptUiState> = _uiState.asStateFlow()

    private val _events = Channel<ScriptEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private var subscriptionLogJob: Job? = null
    private var olderSubscriptionLogJob: Job? = null
    private var contentJob: Job? = null
    private var pageJob: Job? = null
    private var historyJob: Job? = null
    private var currentScript: ScriptFile? = null
    private var scriptsLoadedFromServer = false
    private var lastOpenRequestId = 0L
    private var pendingOpenScript: Pair<Long, String>? = null
    private var preparingExternalEditor = false

    private val directoryJobs = mutableMapOf<String, Job>()

    init { loadScripts() }

    // ── 列表加载 ──

    fun loadScripts() {
        directoryJobs.values.forEach { it.cancel() }
        directoryJobs.clear()
        _uiState.update { it.copy(loadingPaths = emptySet(), failedPaths = emptySet()) }
        loadDirectory("", refresh = true)
    }

    fun loadDirectory(path: String, append: Boolean = false, refresh: Boolean = false) {
        if (directoryJobs[path]?.isActive == true || (path.isNotEmpty() && _uiState.value.isRefreshing)) return
        val prior = _uiState.value.directories[path]
        if (append && prior?.next == null) return
        val root = path.isEmpty()
        directoryJobs[path] = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    loadingPaths = it.loadingPaths + path,
                    failedPaths = it.failedPaths - path,
                    isLoading = it.isLoading || (root && it.scripts.isEmpty()),
                    isRefreshing = it.isRefreshing || (root && refresh)
                )
            }
            val cached = when {
                prior != null -> prior
                root -> scriptRepo.cachedRoot()?.also { page ->
                    _uiState.update { it.copy(scripts = page.data, isLoading = false) }
                }
                else -> null
            }
            val result = scriptRepo.scriptPage(path, if (append) prior?.next else null, cached)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            _uiState.update { state ->
                val page = result.getOrNull()
                val reset = refresh || (prior != null && prior.versions != page?.versions)
                val dirs = when {
                    !reset -> state.directories
                    root -> emptyMap()
                    else -> state.directories.filterKeys { !it.startsWith("$path/") }
                }
                state.copy(
                    scripts = if (root && page != null) page.data else state.scripts,
                    directories = if (page != null) dirs + (path to page) else state.directories,
                    failedPaths = if (page == null) state.failedPaths + path else state.failedPaths,
                    loadingPaths = state.loadingPaths - path,
                    isLoading = !root && state.isLoading,
                    isRefreshing = !root && state.isRefreshing
                )
            }
            result.onFailure { _events.trySend(ScriptEvent.Message(it.message ?: "加载失败")) }
            if (root && result.isSuccess) {
                scriptsLoadedFromServer = true
                openPendingScriptIfAvailable()
                restoreExternalEditorSessionIfNeeded()
            }
        }
    }

    fun selectSection(section: ScriptSection) {
        _uiState.update { it.copy(section = section) }
        if (section == ScriptSection.SUBSCRIPTIONS && !_uiState.value.hasLoadedSubscriptions) {
            loadSubscriptions()
        }
    }

    fun refresh() {
        if (_uiState.value.section == ScriptSection.SCRIPTS) loadScripts()
        else loadSubscriptions(isRefresh = true)
    }

    // ── 查看/编辑内容 ──

    fun loadContent(filename: String, path: String) = loadContent(
        ScriptFile(title = filename, parent = path, type = "file")
    )

    fun loadContent(script: ScriptFile) {
        if (script.isDirectory || script.title.isNullOrBlank()) return
        contentJob?.cancel()
        pageJob?.cancel()
        currentScript = script
        contentJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    editingFilename = script.title.orEmpty(),
                    editingPath = script.parent.orEmpty(),
                    editContent = "",
                    editorRevision = it.editorRevision + 1,
                    originalContent = "",
                    isEditing = false,
                    isLoadingContent = true,
                    contentLoadFailed = false,
                    contentWarning = null,
                    isContentReadOnly = false,
                    showContent = true,
                    contentMode = ScriptContentMode.INLINE,
                    draft = null,
                    previewPage = null,
                    isLoadingPreviewPage = false,
                    hasLocalDraftChanges = false,
                    isPendingUpload = false,
                    showOverwriteConfirm = false,
                    showDiscardDraftConfirm = false,
                    scriptHistory = null
                )
            }
            val prepared = scriptRepo.prepareDraft(script)
            val draft = prepared.getOrNull()
            if (draft == null) {
                showContentLoadFailure(prepared.exceptionOrNull())
                return@launch
            }
            val hasLocalChanges = scriptRepo.hasDraftChanges(draft).getOrNull() ?: false
            when {
                !draft.isUtf8Valid -> showUnavailableDraft(draft)
                draft.sizeBytes <= INLINE_EDITOR_MAX_BYTES -> showInlineDraft(draft, hasLocalChanges)
                else -> showPagedDraft(draft, hasLocalChanges)
            }
        }
    }

    fun openScriptPath(path: String, requestId: Long) {
        if (requestId == 0L || requestId == lastOpenRequestId) return
        lastOpenRequestId = requestId
        pendingOpenScript = requestId to path
        selectSection(ScriptSection.SCRIPTS)
        if (scriptsLoadedFromServer) openPendingScriptIfAvailable()
    }

    private fun openPendingScriptIfAvailable() {
        val (request, path) = pendingOpenScript ?: return
        pendingOpenScript = null
        viewModelScope.launch {
            val script = findScriptByPath(_uiState.value.scripts, path)
                ?: findScriptByPath(scriptRepo.getScripts().getOrNull().orEmpty(), path)
            if (lastOpenRequestId != request || _uiState.value.showContent) return@launch
            if (script == null) _events.trySend(ScriptEvent.Message("未在脚本管理中找到脚本: $path"))
            else loadContent(script)
        }
    }

    fun closeContent() {
        val state = _uiState.value
        if (state.isPendingUpload ||
            state.hasLocalDraftChanges ||
            (state.isEditing && state.editContent != state.originalContent)
        ) {
            _uiState.update { it.copy(showDiscardDraftConfirm = true) }
        } else {
            closeContentInternal(discard = false)
        }
    }

    fun dismissDiscardDraftConfirm() {
        _uiState.update { it.copy(showDiscardDraftConfirm = false) }
    }

    fun confirmDiscardDraft() {
        _uiState.update { it.copy(showDiscardDraftConfirm = false) }
        closeContentInternal(discard = true)
    }

    fun enterEditMode() {
        val state = _uiState.value
        if (state.contentLoadFailed || state.isContentReadOnly) {
            _events.trySend(ScriptEvent.Message(state.contentWarning ?: "脚本内容尚未成功加载，不能编辑"))
        } else if (state.contentMode != ScriptContentMode.INLINE) {
            _events.trySend(ScriptEvent.Message("大文件请使用本地编辑器修改后回传"))
        } else {
            _uiState.update { it.copy(isEditing = true) }
        }
    }

    internal fun onContentChanged(content: String, editorRevision: Long = _uiState.value.editorRevision) {
        _uiState.update {
            if (it.editorRevision != editorRevision || !it.showContent || !it.isEditing) {
                it
            } else {
                it.copy(editContent = content, hasLocalDraftChanges = content != it.originalContent)
            }
        }
    }

    fun saveContent() {
        val s = _uiState.value
        val draft = s.draft ?: return
        if (s.contentLoadFailed || s.isContentReadOnly || s.isSavingContent) return
        _uiState.update { it.copy(isSavingContent = true) }
        viewModelScope.launch {
            val localDraft = if (s.contentMode == ScriptContentMode.INLINE) {
                val replaced = scriptRepo.replaceDraftText(draft, s.editContent, s.hasUtf8Bom)
                replaced.getOrNull() ?: run {
                    _uiState.update { it.copy(isSavingContent = false) }
                    _events.trySend(ScriptEvent.Message(replaced.exceptionOrNull()?.message ?: "保存失败"))
                    return@launch
                }
            } else {
                draft
            }
            uploadDraft(localDraft, force = false)
        }
    }

    fun confirmOverwriteDraft() {
        val draft = _uiState.value.draft ?: return
        _uiState.update { it.copy(showOverwriteConfirm = false, isSavingContent = true) }
        viewModelScope.launch { uploadDraft(draft, force = true) }
    }

    fun dismissOverwriteDraft() {
        _uiState.update { it.copy(showOverwriteConfirm = false, isSavingContent = false) }
    }

    fun previousPreviewPage() {
        val page = _uiState.value.previewPage ?: return
        loadPreviewPage(page.index - 1)
    }

    fun nextPreviewPage() {
        val page = _uiState.value.previewPage ?: return
        loadPreviewPage(page.index + 1)
    }

    fun launchExternalEditor(onLaunch: (ScriptDraft) -> Unit) {
        val draft = _uiState.value.draft ?: return
        if (preparingExternalEditor) return
        preparingExternalEditor = true
        viewModelScope.launch {
            try {
                val snapshot = scriptRepo.snapshotDraft(draft)
                val snapshotBytes = snapshot.getOrNull()
                if (snapshotBytes == null) {
                    _events.trySend(
                        ScriptEvent.Message(snapshot.exceptionOrNull()?.message ?: "无法准备本地编辑")
                    )
                    return@launch
                }
                savedStateHandle[KEY_EXTERNAL_EDITOR_FILENAME] = draft.filename
                savedStateHandle[KEY_EXTERNAL_EDITOR_PATH] = draft.path
                _uiState.update { it.copy(externalEditorSnapshotBytes = snapshotBytes) }
                onLaunch(draft)
            } finally {
                preparingExternalEditor = false
            }
        }
    }

    fun onExternalEditorReturned(resultCode: Int) {
        val state = _uiState.value
        val draft = state.draft ?: return
        clearEditorSessionKeys()
        val cancelled = resultCode != Activity.RESULT_OK
        val snapshotBytes = state.externalEditorSnapshotBytes
        pageJob?.cancel()
        pageJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingPreviewPage = true) }
            delay(EXTERNAL_EDITOR_RETURN_DELAY_MS)
            val refreshedResult = scriptRepo.refreshDraft(draft)
            var refreshed = refreshedResult.getOrNull()
            if (refreshed == null) {
                _uiState.update { it.copy(isLoadingPreviewPage = false) }
                _events.trySend(
                    ScriptEvent.Message(refreshedResult.exceptionOrNull()?.message ?: "读取本地修改失败")
                )
                return@launch
            }
            if (cancelled && refreshed.sizeBytes == 0L && snapshotBytes != null && snapshotBytes > 0L) {
                val restoreResult = scriptRepo.restoreDraftSnapshot(refreshed)
                if (restoreResult.isSuccess) {
                    refreshed = scriptRepo.refreshDraft(refreshed).getOrNull() ?: refreshed
                    _events.trySend(ScriptEvent.Message("已取消编辑，本地文件已还原。"))
                }
            }
            if (!refreshed.isUtf8Valid) {
                _uiState.update {
                    it.copy(
                        draft = refreshed,
                        contentMode = ScriptContentMode.UNAVAILABLE,
                        isContentReadOnly = true,
                        contentWarning = "本地编辑后的文件不是有效的 UTF-8 文本，已阻止回传。",
                        isLoadingPreviewPage = false,
                        hasLocalDraftChanges = true,
                        externalEditorSnapshotBytes = null
                    )
                }
                return@launch
            }
            val changesResult = scriptRepo.hasDraftChanges(refreshed)
            val changed = changesResult.getOrNull()
            if (changed == null) {
                _uiState.update {
                    it.copy(
                        draft = refreshed,
                        isLoadingPreviewPage = false,
                        externalEditorSnapshotBytes = null
                    )
                }
                _events.trySend(
                    ScriptEvent.Message(changesResult.exceptionOrNull()?.message ?: "检查本地修改失败")
                )
                return@launch
            }
            val requestedPage = _uiState.value.previewPage?.index ?: 0
            val pageResult = scriptRepo.readDraftPage(refreshed, requestedPage)
            val page = pageResult.getOrNull()
            val exceedsEditableLimit = refreshed.sizeBytes > EXTERNAL_EDITOR_MAX_BYTES
            _uiState.update {
                it.copy(
                    draft = refreshed,
                    previewPage = page,
                    editContent = page?.content.orEmpty(),
                    editorRevision = it.editorRevision + 1,
                    hasUtf8Bom = refreshed.hasUtf8Bom,
                    hasLocalDraftChanges = changed,
                    isContentReadOnly = exceedsEditableLimit,
                    isLoadingPreviewPage = false,
                    contentLoadFailed = page == null,
                    externalEditorSnapshotBytes = null,
                    contentWarning = if (exceedsEditableLimit) {
                        pagedDraftMessage(refreshed)
                    } else if (changed) {
                        "已检测到本地修改。上传前会检查服务端脚本是否同时发生变化。"
                    } else {
                        pagedDraftMessage(refreshed)
                    }
                )
            }
            if (page == null) {
                _events.trySend(ScriptEvent.Message(pageResult.exceptionOrNull()?.message ?: "读取本地修改失败"))
            }
        }
    }

    fun onExternalEditorUnavailable() {
        clearEditorSessionKeys()
        _uiState.update { it.copy(externalEditorSnapshotBytes = null) }
        _events.trySend(ScriptEvent.Message("未找到可编辑文本文件的本地应用"))
    }

    private fun restoreExternalEditorSessionIfNeeded() {
        val filename = savedStateHandle.get<String>(KEY_EXTERNAL_EDITOR_FILENAME) ?: return
        val path = savedStateHandle.get<String>(KEY_EXTERNAL_EDITOR_PATH).orEmpty()
        clearEditorSessionKeys()
        if (_uiState.value.showContent) return
        loadContent(filename, path)
    }

    private fun clearEditorSessionKeys() {
        savedStateHandle.remove<String>(KEY_EXTERNAL_EDITOR_FILENAME)
        savedStateHandle.remove<String>(KEY_EXTERNAL_EDITOR_PATH)
    }

    fun retryContent() {
        val script = currentScript ?: return
        if (!_uiState.value.isLoadingContent) loadContent(script)
    }

    fun cancelEdit() {
        _uiState.update {
            it.copy(
                editContent = it.originalContent,
                editorRevision = it.editorRevision + 1,
                isEditing = false,
                hasLocalDraftChanges = false
            )
        }
    }

    fun openScriptHistory() {
        val state = _uiState.value
        val draft = state.draft ?: return
        if (draft.sizeBytes > SCRIPT_HISTORY_MAX_BYTES) {
            _events.trySend(ScriptEvent.Message("青龙仅为不超过 1 MB 的 UTF-8 脚本保留历史版本"))
            return
        }
        if (state.scriptHistory?.isLoading == true) return
        historyJob?.cancel()
        _uiState.update { it.copy(scriptHistory = ScriptHistoryUiState(isLoading = true)) }
        historyJob = viewModelScope.launch {
            val result = scriptRepo.getScriptHistory(draft.filename, draft.path)
            val history = result.getOrNull()
            if (history == null) {
                _uiState.update {
                    it.copy(
                        scriptHistory = ScriptHistoryUiState(
                            isLoading = false,
                            error = result.exceptionOrNull()?.message ?: "获取脚本历史失败"
                        )
                    )
                }
                return@launch
            }
            val selectedId = history.versions.firstOrNull()?.id
            _uiState.update {
                it.copy(
                    scriptHistory = ScriptHistoryUiState(
                        versions = history.versions,
                        currentHash = history.currentHash,
                        limit = history.limit,
                        selectedVersionId = selectedId,
                        isLoading = false
                    )
                )
            }
            if (selectedId != null) loadScriptHistoryDetail(selectedId)
        }
    }

    fun closeScriptHistory() {
        if (_uiState.value.scriptHistory?.isRestoring == true) return
        historyJob?.cancel()
        historyJob = null
        _uiState.update { it.copy(scriptHistory = null) }
    }

    fun selectScriptHistoryVersion(versionId: String) {
        if (_uiState.value.scriptHistory?.selectedVersionId == versionId) return
        historyJob?.cancel()
        loadScriptHistoryDetail(versionId)
    }

    private fun loadScriptHistoryDetail(versionId: String) {
        val state = _uiState.value
        val draft = state.draft ?: return
        _uiState.update {
            it.copy(
                scriptHistory = it.scriptHistory?.copy(
                    selectedVersionId = versionId,
                    detail = null,
                    isLoadingDetail = true,
                    error = null
                )
            )
        }
        historyJob = viewModelScope.launch {
            val result = scriptRepo.getScriptHistoryDetail(draft.filename, draft.path, versionId)
            _uiState.update {
                it.copy(
                    scriptHistory = it.scriptHistory?.copy(
                        detail = result.getOrNull(),
                        isLoadingDetail = false,
                        error = result.exceptionOrNull()?.message
                    )
                )
            }
        }
    }

    fun requestRestoreScriptHistory() {
        val state = _uiState.value
        val hasUnsavedChanges = state.hasLocalDraftChanges ||
            (state.isEditing && state.editContent != state.originalContent)
        if (hasUnsavedChanges) {
            _events.trySend(ScriptEvent.Message("请先保存或放弃本地修改，再恢复历史版本"))
            return
        }
        if (state.scriptHistory?.detail == null) return
        _uiState.update {
            it.copy(scriptHistory = it.scriptHistory?.copy(showRestoreConfirm = true))
        }
    }

    fun dismissRestoreScriptHistory() {
        _uiState.update {
            it.copy(scriptHistory = it.scriptHistory?.copy(showRestoreConfirm = false))
        }
    }

    fun confirmRestoreScriptHistory() {
        val state = _uiState.value
        val draft = state.draft ?: return
        val history = state.scriptHistory ?: return
        val versionId = history.selectedVersionId ?: return
        val script = currentScript ?: return
        if (history.isRestoring) return
        _uiState.update {
            it.copy(
                scriptHistory = it.scriptHistory?.copy(
                    showRestoreConfirm = false,
                    isRestoring = true,
                    error = null
                )
            )
        }
        historyJob?.cancel()
        historyJob = viewModelScope.launch {
            val result = scriptRepo.restoreScriptHistory(
                filename = draft.filename,
                path = draft.path,
                versionId = versionId,
                expectedHash = history.currentHash
            )
            val mutation = result.getOrNull()
            if (mutation == null) {
                val error = result.exceptionOrNull()
                _uiState.update {
                    it.copy(
                        scriptHistory = it.scriptHistory?.copy(
                            isRestoring = false,
                            error = error?.message ?: "恢复脚本历史失败"
                        )
                    )
                }
                if (error is ScriptHistoryConflictException) {
                    _events.trySend(ScriptEvent.Message("服务端脚本已变化，已阻止覆盖；请刷新历史后重试"))
                }
                return@launch
            }
            scriptRepo.discardDraft(draft)
            _events.trySend(
                ScriptEvent.Message(
                    if (mutation.cleanupPending) "已恢复历史版本，旧版本清理将在后台继续"
                    else "已恢复历史版本"
                )
            )
            _uiState.update { it.copy(scriptHistory = null) }
            loadContent(script)
            loadScripts()
        }
    }

    private suspend fun showInlineDraft(draft: ScriptDraft, hasLocalChanges: Boolean) {
        val contentResult = scriptRepo.readDraftText(draft, INLINE_EDITOR_MAX_BYTES)
        val content = contentResult.getOrNull()
        if (content == null) {
            showContentLoadFailure(contentResult.exceptionOrNull(), draft)
            return
        }
        _uiState.update {
            it.copy(
                editContent = content,
                originalContent = content,
                isEditing = false,
                isLoadingContent = false,
                contentLoadFailed = false,
                isContentReadOnly = false,
                contentWarning = pendingUploadWarning(hasLocalChanges),
                hasUtf8Bom = draft.hasUtf8Bom,
                contentMode = ScriptContentMode.INLINE,
                draft = draft,
                previewPage = null,
                hasLocalDraftChanges = hasLocalChanges,
                isPendingUpload = hasLocalChanges
            )
        }
    }

    private suspend fun showPagedDraft(draft: ScriptDraft, hasLocalChanges: Boolean) {
        val pageResult = scriptRepo.readDraftPage(draft, 0)
        val page = pageResult.getOrNull()
        if (page == null) {
            showContentLoadFailure(pageResult.exceptionOrNull(), draft)
            return
        }
        val exceedsEditableLimit = draft.sizeBytes > EXTERNAL_EDITOR_MAX_BYTES
        _uiState.update {
            it.copy(
                editContent = page.content,
                originalContent = "",
                isEditing = false,
                isLoadingContent = false,
                contentLoadFailed = false,
                isContentReadOnly = exceedsEditableLimit,
                contentWarning = pendingUploadWarning(hasLocalChanges) ?: pagedDraftMessage(draft),
                hasUtf8Bom = draft.hasUtf8Bom,
                contentMode = ScriptContentMode.PAGED,
                draft = draft,
                previewPage = page,
                hasLocalDraftChanges = hasLocalChanges,
                isPendingUpload = hasLocalChanges
            )
        }
    }

    private fun pendingUploadWarning(hasLocalChanges: Boolean): String? =
        if (hasLocalChanges) {
            "存在尚未确认上传的本地修改，请在上传成功后离开。"
        } else {
            null
        }

    private fun showUnavailableDraft(draft: ScriptDraft) {
        _uiState.update {
            it.copy(
                isEditing = false,
                isLoadingContent = false,
                contentLoadFailed = false,
                isContentReadOnly = true,
                contentWarning = "文件不是有效的 UTF-8 文本。为避免乱码和误覆盖，仅保留原始文件下载。",
                hasUtf8Bom = draft.hasUtf8Bom,
                contentMode = ScriptContentMode.UNAVAILABLE,
                draft = draft,
                previewPage = null
            )
        }
    }

    private fun showContentLoadFailure(error: Throwable?, draft: ScriptDraft? = null) {
        _uiState.update {
            it.copy(
                isLoadingContent = false,
                contentLoadFailed = true,
                editContent = "",
                originalContent = "",
                draft = draft
            )
        }
        _events.trySend(ScriptEvent.Message(error?.message ?: "加载失败"))
    }

    private fun loadPreviewPage(pageIndex: Int) {
        val draft = _uiState.value.draft ?: return
        if (_uiState.value.isLoadingPreviewPage) return
        pageJob?.cancel()
        pageJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingPreviewPage = true) }
            val result = scriptRepo.readDraftPage(draft, pageIndex)
            val page = result.getOrNull()
            _uiState.update {
                if (page == null) {
                    it.copy(isLoadingPreviewPage = false)
                } else {
                    it.copy(
                        previewPage = page,
                        editContent = page.content,
                        isLoadingPreviewPage = false
                    )
                }
            }
            if (page == null) {
                _events.trySend(ScriptEvent.Message(result.exceptionOrNull()?.message ?: "加载分段失败"))
            }
        }
    }

    private suspend fun uploadDraft(draft: ScriptDraft, force: Boolean) {
        val result = scriptRepo.uploadDraft(draft, force)
        when (result.getOrNull()) {
            ScriptDraftUploadResult.SAVED,
            ScriptDraftUploadResult.SAVED_WITHOUT_HISTORY,
            ScriptDraftUploadResult.SAVED_CLEANUP_PENDING -> {
                scriptRepo.discardDraft(draft)
                currentScript = null
                _uiState.update { clearContentState(it) }
                _events.trySend(
                    ScriptEvent.Message(
                        when (result.getOrNull()) {
                            ScriptDraftUploadResult.SAVED_WITHOUT_HISTORY ->
                                "已保存；文件超过历史记录上限，本次未生成历史版本"
                            ScriptDraftUploadResult.SAVED_CLEANUP_PENDING ->
                                "已保存；旧历史版本将在后台继续清理"
                            else -> "已保存"
                        }
                    )
                )
                loadScripts()
            }
            ScriptDraftUploadResult.CONFLICT -> {
                _uiState.update {
                    it.copy(
                        draft = draft,
                        isSavingContent = false,
                        showOverwriteConfirm = true
                    )
                }
            }
            null -> {
                _uiState.update {
                    it.copy(
                        draft = draft,
                        isSavingContent = false,
                        hasLocalDraftChanges = true,
                        isPendingUpload = true
                    )
                }
                _events.trySend(
                    ScriptEvent.Message(
                        result.exceptionOrNull()?.message ?: "保存失败，本地修改已保留"
                    )
                )
            }
        }
    }

    private fun closeContentInternal(discard: Boolean) {
        contentJob?.cancel()
        pageJob?.cancel()
        historyJob?.cancel()
        contentJob = null
        pageJob = null
        historyJob = null
        currentScript = null
        clearEditorSessionKeys()
        val draft = _uiState.value.draft
        _uiState.update { clearContentState(it) }
        if (discard && draft != null) {
            viewModelScope.launch { scriptRepo.discardDraft(draft) }
        }
    }

    private fun clearContentState(state: ScriptUiState): ScriptUiState = state.copy(
        editingFilename = "",
        editingPath = "",
        editContent = "",
        originalContent = "",
        isEditing = false,
        isLoadingContent = false,
        isSavingContent = false,
        contentLoadFailed = false,
        isContentReadOnly = false,
        contentWarning = null,
        hasUtf8Bom = false,
        showContent = false,
        contentMode = ScriptContentMode.INLINE,
        draft = null,
        previewPage = null,
        isLoadingPreviewPage = false,
        hasLocalDraftChanges = false,
        isPendingUpload = false,
        externalEditorSnapshotBytes = null,
        showOverwriteConfirm = false,
        showDiscardDraftConfirm = false,
        scriptHistory = null
    )

    private fun pagedDraftMessage(draft: ScriptDraft): String =
        if (draft.sizeBytes > EXTERNAL_EDITOR_MAX_BYTES) {
            "文件超过 10 MB，当前仅按段预览和下载，不允许从客户端回传。"
        } else {
            "大文件已缓存到应用私有目录并按段预览。请选择“本地编辑”，返回后再上传修改。"
        }

    // ── 新建文件 ──

    fun showNewFileDialog(path: String = "") {
        _uiState.update {
            it.copy(
                showNewFileDialog = true,
                newFileName = "",
                newFilePath = normalizeScriptManagerPath(path),
                newEntryType = ScriptEntryType.FILE,
                newEntryError = null
            )
        }
    }

    fun showNewDirectoryDialog(path: String = "") {
        _uiState.update {
            it.copy(
                showNewFileDialog = true,
                newFileName = "",
                newFilePath = normalizeScriptManagerPath(path),
                newEntryType = ScriptEntryType.DIRECTORY,
                newEntryError = null
            )
        }
    }

    fun dismissNewFileDialog() {
        if (_uiState.value.isCreatingEntry) return
        _uiState.update {
            it.copy(
                showNewFileDialog = false,
                newFileName = "",
                newFilePath = "",
                newEntryError = null
            )
        }
    }

    fun onNewFileNameChanged(name: String) {
        _uiState.update { it.copy(newFileName = name, newEntryError = null) }
    }

    fun createNewEntry() {
        val s = _uiState.value
        if (s.isCreatingEntry) return
        val name = s.newFileName.trim()
        val validationError = validateScriptEntryName(name, s.newEntryType)
        if (validationError != null) {
            _uiState.update { it.copy(newEntryError = validationError) }
            return
        }
        val targetPath = normalizeScriptManagerPath(
            listOf(s.newFilePath, name).filter(String::isNotBlank).joinToString("/")
        )
        if (findScriptEntryByPath(s.scripts, targetPath) != null) {
            _uiState.update { it.copy(newEntryError = "同名文件或文件夹已存在") }
            return
        }
        _uiState.update { it.copy(isCreatingEntry = true, newEntryError = null) }
        viewModelScope.launch {
            // The currently expanded pages cannot prove a name is unused.
            val existing = scriptRepo.getScripts().getOrElse { error ->
                _uiState.update { it.copy(isCreatingEntry = false, newEntryError = error.message ?: "加载失败") }
                return@launch
            }
            if (findScriptEntryByPath(existing, targetPath) != null) {
                _uiState.update { it.copy(isCreatingEntry = false, newEntryError = "同名文件或文件夹已存在") }
                return@launch
            }
            val result = when (s.newEntryType) {
                ScriptEntryType.FILE -> scriptRepo.addScript(name, s.newFilePath, "")
                ScriptEntryType.DIRECTORY -> scriptRepo.createScriptDirectory(name, s.newFilePath)
            }
            result
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            showNewFileDialog = false,
                            newFileName = "",
                            newFilePath = "",
                            newEntryError = null,
                            isCreatingEntry = false
                        )
                    }
                    _events.trySend(ScriptEvent.Message("已创建 $name"))
                    loadScripts()
                }
                .onFailure { e ->
                    _uiState.update {
                        it.copy(
                            isCreatingEntry = false,
                            newEntryError = e.message ?: "操作失败"
                        )
                    }
                    _events.trySend(ScriptEvent.Message(e.message ?: "操作失败"))
                }
        }
    }

    fun createNewFile() = createNewEntry()

    fun importScripts(uris: List<Uri>) {
        if (uris.isEmpty() || _uiState.value.isImportingScripts) return
        viewModelScope.launch {
            _uiState.update { it.copy(isImportingScripts = true) }
            var imported = 0
            val failures = mutableListOf<String>()

            for (uri in uris) {
                val document = try {
                    Result.success(withContext(Dispatchers.IO) { readImportedScript(uri) })
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Result.failure(e)
                }
                val name = document.getOrNull()?.first ?: uri.lastPathSegment.orEmpty()
                document.fold(
                    onSuccess = { (filename, content) ->
                        scriptRepo.addScript(filename, "", content)
                            .onSuccess { imported++ }
                            .onFailure { failures += "$filename: ${it.message ?: "上传失败"}" }
                    },
                    onFailure = { failures += "$name: ${it.message ?: "读取失败"}" }
                )
            }

            _uiState.update {
                it.copy(isImportingScripts = false)
            }
            if (imported > 0) _events.trySend(ScriptEvent.Message("已导入 $imported 个脚本"))
            if (failures.isNotEmpty()) _events.trySend(ScriptEvent.Message(failures.joinToString("；")))
            if (imported > 0) loadScripts()
        }
    }

    private fun readImportedScript(uri: Uri): Pair<String, String> {
        val resolver = context.contentResolver
        val filename = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.takeIf(String::isNotBlank)
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf(String::isNotBlank)
            ?: "imported-script.txt"
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= MAX_IMPORTED_SCRIPT_BYTES) { "文件超过 10 MB" }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        } ?: error("无法读取文件")
        val content = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
        return filename to content
    }

    // ── 操作菜单 ──

    fun showActionMenu(script: ScriptFile) {
        _uiState.update { it.copy(selectedScript = script, showActionMenu = true) }
    }

    fun dismissActionMenu() {
        _uiState.update { it.copy(selectedScript = null, showActionMenu = false) }
    }

    // ── 删除 ──

    fun showDeleteConfirm() {
        _uiState.update { it.copy(showDeleteConfirm = true, showActionMenu = false) }
    }

    fun dismissDeleteConfirm() {
        _uiState.update { it.copy(showDeleteConfirm = false) }
    }

    fun confirmDelete() {
        val script = _uiState.value.selectedScript ?: return
        val name = script.title ?: return
        viewModelScope.launch {
            scriptRepo.deleteScript(
                filename = name,
                path = script.parent ?: "",
                isDir = script.isDirectory
            )
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            selectedScript = null,
                            showDeleteConfirm = false
                        )
                    }
                    _events.trySend(ScriptEvent.Message("已删除 $name"))
                    loadScripts()
                }
                .onFailure { e ->
                    _events.trySend(ScriptEvent.Message(e.message ?: "删除失败"))
                }
        }
    }

    // ── 订阅管理 ──

    fun openSubscriptionLog(subscription: SubscriptionInfo) {
        val id = subscription.id ?: return
        closeSubscriptionLog()
        _uiState.update { it.copy(subscriptionLog = SubscriptionLogUiState(subscription)) }
        subscriptionLogJob = viewModelScope.launch {
            val initial = subscriptionRepo.getSubscriptionLog(
                id = id,
                limit = SUBSCRIPTION_LOG_CHUNK_BYTES,
                tail = true
            )
            initial
                .onSuccess { chunk ->
                    _uiState.update { state ->
                        val current = state.subscriptionLog
                        if (current?.subscription?.id != id) state else state.copy(
                            subscriptionLog = current.mergeNewerChunk(chunk).copy(
                                isLoading = false,
                                isStreaming = true,
                                error = null
                            )
                        )
                    }
                }
                .onFailure { error ->
                    _uiState.update { state ->
                        val current = state.subscriptionLog
                        if (current?.subscription?.id != id) state else state.copy(
                            subscriptionLog = current.copy(isLoading = false, error = error.message)
                        )
                    }
                }

            var wasActive = subscription.isActiveSubscription()
            var startupPollsRemaining = if (wasActive) 0 else SUBSCRIPTION_LOG_STARTUP_POLLS
            var keepPolling = true
            while (isActive && keepPolling && _uiState.value.subscriptionLog?.subscription?.id == id) {
                delay(SUBSCRIPTION_LOG_POLL_MS)
                appendSubscriptionLog(id)
                val subscriptionsResult = subscriptionRepo.getSubscriptions()
                subscriptionsResult.onSuccess { subscriptions ->
                    val latest = subscriptions.firstOrNull { it.id == id }
                    _uiState.update { state ->
                        val log = state.subscriptionLog
                        if (log?.subscription?.id != id) state else state.copy(
                            subscriptions = subscriptions.sortedWith(
                                compareBy<SubscriptionInfo> { item -> item.disabled }
                                    .thenByDescending { item -> item.id ?: 0 }
                            ),
                            subscriptionLog = log.copy(subscription = latest ?: log.subscription)
                        )
                    }
                }
                val latestActive = subscriptionsResult.getOrNull()
                    ?.firstOrNull { it.id == id }
                    ?.isActiveSubscription()
                if (latestActive == true) {
                    wasActive = true
                    startupPollsRemaining = 0
                } else if (latestActive == false && wasActive) {
                    keepPolling = false
                } else if (latestActive == false || !wasActive) {
                    startupPollsRemaining--
                    keepPolling = startupPollsRemaining > 0
                }
                _uiState.update { state ->
                    val log = state.subscriptionLog
                    if (log?.subscription?.id != id) state else state.copy(
                        subscriptionLog = log.copy(isStreaming = keepPolling)
                    )
                }
            }
        }
    }

    fun retrySubscriptionLog() {
        _uiState.value.subscriptionLog?.subscription?.let(::openSubscriptionLog)
    }

    fun loadOlderSubscriptionLog() {
        val current = _uiState.value.subscriptionLog ?: return
        val id = current.subscription.id ?: return
        if (!current.canLoadOlder || current.isLoadingOlder) return
        val start = (current.offset - SUBSCRIPTION_LOG_CHUNK_BYTES).coerceAtLeast(0)
        val limit = (current.offset - start).coerceAtMost(SUBSCRIPTION_LOG_CHUNK_BYTES.toLong()).toInt()
        olderSubscriptionLogJob?.cancel()
        olderSubscriptionLogJob = viewModelScope.launch {
            _uiState.update { state ->
                state.copy(subscriptionLog = state.subscriptionLog?.copy(isLoadingOlder = true))
            }
            subscriptionRepo.getSubscriptionLog(id, offset = start, limit = limit, tail = false)
                .onSuccess { chunk ->
                    _uiState.update { state ->
                        val log = state.subscriptionLog
                        if (log?.subscription?.id != id) state else {
                            val window = (chunk.content + log.content).boundedUtf8Head()
                            state.copy(
                                subscriptionLog = log.copy(
                                    content = window.content,
                                    offset = chunk.offset,
                                    nextOffset = chunk.offset + window.contentBytes,
                                    total = maxOf(log.total, chunk.total),
                                    truncated = chunk.truncated || window.truncated,
                                    isLoadingOlder = false,
                                    error = null
                                )
                            )
                        }
                    }
                }
                .onFailure { error ->
                    _uiState.update { state ->
                        val log = state.subscriptionLog
                        if (log?.subscription?.id != id) state else state.copy(
                            subscriptionLog = log.copy(isLoadingOlder = false, error = error.message)
                        )
                    }
                }
        }
    }

    fun loadNewerSubscriptionLog() {
        val current = _uiState.value.subscriptionLog ?: return
        val id = current.subscription.id ?: return
        if (!current.canLoadNewer || current.isLoadingOlder) return
        olderSubscriptionLogJob?.cancel()
        olderSubscriptionLogJob = viewModelScope.launch {
            _uiState.update { state ->
                state.copy(subscriptionLog = state.subscriptionLog?.copy(isLoadingOlder = true))
            }
            subscriptionRepo.getSubscriptionLog(
                id = id,
                offset = current.nextOffset,
                limit = SUBSCRIPTION_LOG_CHUNK_BYTES,
                tail = false
            ).onSuccess { chunk ->
                _uiState.update { state ->
                    val log = state.subscriptionLog
                    if (log?.subscription?.id != id) state else {
                        state.copy(
                            subscriptionLog = log.mergeNewerChunk(chunk).copy(isLoadingOlder = false)
                        )
                    }
                }
            }.onFailure { error ->
                _uiState.update { state ->
                    val log = state.subscriptionLog
                    if (log?.subscription?.id != id) state else state.copy(
                        subscriptionLog = log.copy(isLoadingOlder = false, error = error.message)
                    )
                }
            }
        }
    }

    fun closeSubscriptionLog() {
        subscriptionLogJob?.cancel()
        olderSubscriptionLogJob?.cancel()
        subscriptionLogJob = null
        olderSubscriptionLogJob = null
        _uiState.update { it.copy(subscriptionLog = null) }
    }

    private suspend fun appendSubscriptionLog(id: Int) {
        val current = _uiState.value.subscriptionLog?.takeIf { it.subscription.id == id } ?: return
        if (current.canLoadNewer) return
        subscriptionRepo.getSubscriptionLog(
            id = id,
            offset = current.nextOffset,
            limit = SUBSCRIPTION_LOG_CHUNK_BYTES,
            tail = false
        ).onSuccess { chunk ->
            _uiState.update { state ->
                val log = state.subscriptionLog
                if (log?.subscription?.id != id) state else state.copy(
                    subscriptionLog = log.mergeNewerChunk(chunk)
                )
            }
        }.onFailure { error ->
            _uiState.update { state ->
                val log = state.subscriptionLog
                if (log?.subscription?.id != id) state else state.copy(
                    subscriptionLog = log.copy(error = error.message)
                )
            }
        }
    }

    fun loadSubscriptions(isRefresh: Boolean = false) {
        if (_uiState.value.isLoadingSubscriptions) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingSubscriptions = !it.hasLoadedSubscriptions,
                    isRefreshingSubscriptions = isRefresh
                )
            }
            subscriptionRepo.getSubscriptions()
                .onSuccess { subscriptions ->
                    _uiState.update {
                        it.copy(
                            subscriptions = subscriptions.sortedWith(
                                compareBy<SubscriptionInfo> { item -> item.disabled }
                                    .thenByDescending { item -> item.id ?: 0 }
                            ),
                            hasLoadedSubscriptions = true,
                            isLoadingSubscriptions = false,
                            isRefreshingSubscriptions = false
                        )
                    }
                }
                .onFailure { error ->
                    _uiState.update {
                        it.copy(
                            hasLoadedSubscriptions = true,
                            isLoadingSubscriptions = false,
                            isRefreshingSubscriptions = false
                        )
                    }
                    _events.trySend(ScriptEvent.Message(error.message ?: "加载失败"))
                }
        }
    }

    fun showNewSubscription() {
        _uiState.update {
            it.copy(
                showSubscriptionEditor = true,
                subscriptionDraft = SubscriptionDraft()
            )
        }
    }

    fun showEditSubscription(subscription: SubscriptionInfo) {
        _uiState.update {
            it.copy(
                showSubscriptionEditor = true,
                subscriptionDraft = subscription.toDraft()
            )
        }
    }

    fun dismissSubscriptionEditor() {
        if (_uiState.value.isSavingSubscription) return
        _uiState.update {
            it.copy(showSubscriptionEditor = false, subscriptionDraft = SubscriptionDraft())
        }
    }

    fun onSubscriptionDraftChanged(draft: SubscriptionDraft) {
        _uiState.update { it.copy(subscriptionDraft = draft) }
    }

    fun saveSubscription() {
        if (_uiState.value.isSavingSubscription) return
        val current = _uiState.value.subscriptionDraft
        val normalized = current.copy(
            name = current.name.trim(),
            url = current.url.trim(),
            schedule = current.schedule.trim(),
            branch = current.branch.trim(),
            alias = current.alias.trim().ifBlank {
                defaultSubscriptionAlias(current.url, current.branch, current.name)
            },
            whitelist = current.whitelist.trim(),
            blacklist = current.blacklist.trim(),
            dependences = current.dependences.trim(),
            extensions = current.extensions.trim(),
            subBefore = current.subBefore.trim(),
            subAfter = current.subAfter.trim(),
            proxy = current.proxy.trim(),
            privateKey = current.privateKey.trim(),
            username = current.username.trim(),
            password = current.password.trim(),
            intervalValue = current.intervalValue.coerceAtLeast(1)
        )
        val validationError = when {
            normalized.name.isBlank() -> "请输入订阅名称"
            normalized.url.isBlank() -> "请输入订阅链接"
            normalized.alias.isBlank() -> "无法生成订阅唯一值"
            normalized.scheduleType == "crontab" && normalized.schedule.isBlank() -> "请输入定时规则"
            normalized.type == "private-repo" && normalized.pullType == "ssh-key" &&
                normalized.privateKey.isBlank() -> "请输入私钥"
            normalized.type == "private-repo" && normalized.pullType == "user-pwd" &&
                normalized.username.isBlank() -> "请输入认证用户名"
            normalized.type == "private-repo" && normalized.pullType == "user-pwd" &&
                normalized.password.isBlank() -> "请输入密码或 Token"
            else -> null
        }
        if (validationError != null) {
            _events.trySend(ScriptEvent.Message(validationError))
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isSavingSubscription = true, subscriptionDraft = normalized) }
            val result = if (normalized.id == null) {
                subscriptionRepo.addSubscription(normalized)
            } else {
                subscriptionRepo.updateSubscription(normalized)
            }
            result
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            showSubscriptionEditor = false,
                            subscriptionDraft = SubscriptionDraft(),
                            isSavingSubscription = false
                        )
                    }
                    _events.trySend(ScriptEvent.Message(if (normalized.id == null) "订阅已创建" else "订阅已更新"))
                    loadSubscriptions(isRefresh = true)
                }
                .onFailure { error ->
                    _uiState.update { it.copy(isSavingSubscription = false) }
                    _events.trySend(ScriptEvent.Message(error.message ?: "操作失败"))
                }
        }
    }

    fun requestDeleteSubscription(subscription: SubscriptionInfo) {
        _uiState.update { it.copy(pendingDeleteSubscription = subscription) }
    }

    fun dismissDeleteSubscription() {
        _uiState.update { it.copy(pendingDeleteSubscription = null) }
    }

    fun confirmDeleteSubscription() {
        val subscription = _uiState.value.pendingDeleteSubscription ?: return
        val id = subscription.id ?: return
        performSubscriptionAction(id, "订阅已删除") {
            subscriptionRepo.deleteSubscription(id)
        }
        _uiState.update { it.copy(pendingDeleteSubscription = null) }
    }

    fun toggleSubscriptionEnabled(subscription: SubscriptionInfo) {
        val id = subscription.id ?: return
        val enable = subscription.disabled
        performSubscriptionAction(id, if (enable) "订阅已启用" else "订阅已禁用") {
            subscriptionRepo.setSubscriptionEnabled(id, enable)
        }
    }

    fun runOrStopSubscription(subscription: SubscriptionInfo) {
        val id = subscription.id ?: return
        val shouldStop = subscription.status == 0 || subscription.status == 3
        performSubscriptionAction(id, if (shouldStop) "停止指令已发送" else "订阅已加入运行队列") {
            if (shouldStop) subscriptionRepo.stopSubscription(id)
            else subscriptionRepo.runSubscription(id)
        }
    }

    private fun performSubscriptionAction(
        id: Int,
        successMessage: String,
        action: suspend () -> Result<Unit>
    ) {
        if (id in _uiState.value.busySubscriptionIds) return
        viewModelScope.launch {
            _uiState.update { it.copy(busySubscriptionIds = it.busySubscriptionIds + id) }
            action()
                .onSuccess {
                    _uiState.update {
                        it.copy(busySubscriptionIds = it.busySubscriptionIds - id)
                    }
                    _events.trySend(ScriptEvent.Message(successMessage))
                    loadSubscriptions(isRefresh = true)
                }
                .onFailure { error ->
                    _uiState.update {
                        it.copy(busySubscriptionIds = it.busySubscriptionIds - id)
                    }
                    _events.trySend(ScriptEvent.Message(error.message ?: "操作失败"))
                }
        }
    }

    // ── 下载脚本到本地 ──

    fun prepareScriptDownload() {
        _uiState.update { it.copy(showActionMenu = false) }
    }

    fun cancelScriptDownloadSelection() {
        _uiState.update { it.copy(selectedScript = null, showActionMenu = false) }
    }

    fun clearDownloadedScript() {
        _uiState.update { it.copy(downloadedScript = null) }
    }

    fun downloadScript(destination: Uri) {
        val script = _uiState.value.selectedScript ?: return
        val name = script.title ?: return
        val dir = script.parent ?: ""   // 所在目录（相对脚本根目录）
        _uiState.update { it.copy(showActionMenu = false, isDownloadingScript = true) }

        viewModelScope.launch {
            scriptRepo.exportScript(name, dir, destination.toString())
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            selectedScript = null,
                            isDownloadingScript = false,
                            downloadedScript = SavedScriptDocument(destination.toString(), name)
                        )
                    }
                }
                .onFailure { e ->
                    runCatching { context.contentResolver.delete(destination, null, null) }
                    _uiState.update {
                        it.copy(selectedScript = null, isDownloadingScript = false)
                    }
                    _events.trySend(ScriptEvent.Message(e.message ?: "下载失败"))
                }
        }
    }
}

internal fun validateScriptEntryName(name: String, type: ScriptEntryType): String? = when {
    name.isBlank() -> if (type == ScriptEntryType.DIRECTORY) "文件夹名称不能为空" else "文件名不能为空"
    name == "." || name == ".." -> "名称不能为 . 或 .."
    '/' in name || '\\' in name -> "名称不能包含路径分隔符"
    name.any(Char::isISOControl) -> "名称不能包含控制字符"
    name.length > 255 -> "名称不能超过 255 个字符"
    else -> null
}

internal fun defaultSubscriptionAlias(url: String, branch: String, name: String): String {
    val withoutQuery = url.substringBefore('?').substringBefore('#').removeSuffix(".git").trimEnd('/')
    val schemeLess = withoutQuery.substringAfter("://", withoutQuery)
    val path = schemeLess.substringAfter('@', schemeLess)
    val segments = path.split('/', ':').filter(String::isNotBlank)
    val source = segments.takeLast(2).joinToString("_").ifBlank { name }
    val withBranch = listOf(source, branch.trim()).filter(String::isNotBlank).joinToString("_")
    return withBranch.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_')
}

private fun SubscriptionInfo.isActiveSubscription(): Boolean = status == 0 || status == 3

private fun SubscriptionLogUiState.mergeNewerChunk(chunk: SubscriptionLogChunk): SubscriptionLogUiState {
    if (chunk.total < nextOffset) {
        val window = chunk.content.boundedUtf8Tail()
        return copy(
            content = window.content,
            offset = chunk.offset + window.droppedPrefixBytes,
            nextOffset = chunk.nextOffset,
            total = chunk.total,
            truncated = chunk.truncated || window.truncated,
            error = null
        )
    }

    // Log rotation or truncation can move the server window. Keep only bytes after the cursor so
    // a repeated snapshot cannot duplicate the rendered log.
    val overlapBytes = (nextOffset - chunk.offset).coerceAtLeast(0)
    val unseenContent = chunk.content.dropUtf8PrefixBytes(overlapBytes)
    val hasGap = chunk.offset > nextOffset
    if (!hasGap && unseenContent.isEmpty()) {
        return copy(
            nextOffset = maxOf(nextOffset, chunk.nextOffset),
            total = maxOf(total, chunk.total),
            truncated = truncated || chunk.truncated,
            error = null
        )
    }
    val combined = if (hasGap) chunk.content else content + unseenContent
    val window = combined.boundedUtf8Tail()
    return copy(
        content = window.content,
        offset = (if (hasGap) chunk.offset else offset) + window.droppedPrefixBytes,
        nextOffset = maxOf(nextOffset, chunk.nextOffset),
        total = maxOf(total, chunk.total),
        truncated = truncated || chunk.truncated || hasGap || window.truncated,
        error = null
    )
}

private fun String.dropUtf8PrefixBytes(byteCount: Long): String {
    if (isEmpty() || byteCount <= 0) return this
    val bytes = toByteArray(StandardCharsets.UTF_8)
    if (byteCount >= bytes.size) return ""
    var start = byteCount.toInt()
    while (start < bytes.size && (bytes[start].toInt() and 0xC0) == 0x80) start++
    return String(bytes, start, bytes.size - start, StandardCharsets.UTF_8)
}
