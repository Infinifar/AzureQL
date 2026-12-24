package com.autopanel.feature.task

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Surface
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.autopanel.core.ui.components.WindowedLogViewer
import com.autopanel.core.ui.i18n.localizedText
import com.autopanel.core.ui.i18n.englishQuantity
import com.autopanel.core.ui.i18n.isEnglishUi
import com.autopanel.core.ui.i18n.localizedMessage
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskScreen(
    onOpenScript: (String) -> Unit = {},
    isPageVisible: Boolean = true,
    viewModel: TaskViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            context.contentResolver.openInputStream(it)?.let(viewModel::importTasks)
        }
    }
    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) viewModel.exportTasks(uri)
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val currentEnglishUi by rememberUpdatedState(isEnglishUi())
    var showMenu by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf<com.autopanel.core.model.TaskInfo?>(null) }
    // A refresh may remove selected tasks. Never confirm an action against a changed selection.
    var stopping by remember(state.selectedIds) { mutableStateOf<List<Int>>(emptyList()) }
    var showBatchDeleteConfirm by remember(state.selectedIds) { mutableStateOf(false) }
    var showLabelManager by remember { mutableStateOf(false) }

    BackHandler(enabled = isPageVisible && state.isBatchMode, onBack = viewModel::toggleBatchMode)

    LaunchedEffect(viewModel.events) {
        viewModel.events.collect { event ->
            when (event) {
                is TaskEvent.Message -> snackbarHostState.showSnackbar(
                    localizedMessage(event.text, currentEnglishUi)
                )
            }
        }
    }

    if (state.showDuplicateDialog && state.duplicateTask != null) {
        AlertDialog(
            onDismissRequest = viewModel::dismissDuplicate,
            icon = { Icon(Icons.Default.Warning, contentDescription = null) },
            title = { Text(localizedText("检测到重复任务", "Duplicate task")) },
            text = {
                Text(
                    localizedText(
                        "已存在相同名称和命令的任务「${state.duplicateTask!!.name}」，是否仍然新建？",
                        "A task with the same name and command already exists: “${state.duplicateTask!!.name}”. Create another one?"
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::confirmDuplicate) {
                    Text(localizedText("仍然新建", "Create anyway"))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissDuplicate) {
                    Text(localizedText("取消", "Cancel"))
                }
            }
        )
    }

    if (showLabelManager) {
        TaskLabelManagementDialog(
            labels = state.labelSummaries,
            isLoading = state.isLoadingLabelSummaries,
            isUpdating = state.isUpdatingLabel,
            onRename = viewModel::renameLabel,
            onDelete = viewModel::deleteUnusedLabel,
            onDismiss = { showLabelManager = false }
        )
    }

    if (showBatchDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            icon = { Icon(Icons.Default.Warning, contentDescription = null) },
            title = { Text(localizedText("确认删除", "Delete tasks?")) },
            text = {
                Text(
                    localizedText(
                        "确定删除选中的 ${state.selectedIds.size} 个任务吗？此操作不可撤销。",
                        "Delete ${englishQuantity(state.selectedIds.size, "selected task")}? This cannot be undone."
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showBatchDeleteConfirm = false
                    viewModel.batchDeleteSelected()
                }) { Text(localizedText("删除", "Delete"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirm = false }) {
                    Text(localizedText("取消", "Cancel"))
                }
            }
        )
    }

    history?.let { task ->
        ExecutionHistory(task, viewModel, onDismiss = { history = null })
    }
    if (stopping.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { stopping = emptyList() },
            title = { Text(localizedText("停止全部实例？", "Stop all instances?")) },
            text = {
                Text(localizedText(
                    "将停止所选任务的全部运行实例并取消排队。如需只停止一个实例，请打开执行记录。",
                    "Stops all runs and cancels queued triggers of selected tasks. To stop just one, open execution history."
                ))
            },
            confirmButton = {
                TextButton(onClick = { viewModel.batchStop(stopping); stopping = emptyList() }) {
                    Text(localizedText("全部停止", "Stop all"))
                }
            },
            dismissButton = {
                TextButton(onClick = { stopping = emptyList() }) { Text(localizedText("取消", "Cancel")) }
            }
        )
    }

    if (state.showEditDialog) {
        TaskEditDialog(
            task = state.editingTask,
            error = state.editError,
            onDismiss = viewModel::dismissEditDialog,
            onSubmit = viewModel::submitEdit,
            preview = viewModel::previewSchedule,
            onOpenScript = { path ->
                viewModel.dismissEditDialog()
                onOpenScript(path)
            }
        )
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            when {
                state.isBatchMode -> BatchTopBar(
                    selectedCount = state.selectedIds.size,
                    totalCount = remember(state.tasks) { state.tasks.count { it.id != null } },
                    hasMore = state.hasMore,
                    onBack = viewModel::toggleBatchMode,
                    onSelectAll = viewModel::selectAll,
                    onRun = viewModel::batchRunSelected,
                    onStop = { stopping = state.selectedIds.toList() },
                    onEnable = viewModel::batchEnableSelected,
                    onDisable = viewModel::batchDisableSelected,
                    onPin = viewModel::batchPinSelected,
                    onUnpin = viewModel::batchUnpinSelected,
                    onDelete = { showBatchDeleteConfirm = true }
                )
                else -> DefaultTopBar(
                    onMenuClick = { showMenu = true },
                    onSearch = { viewModel.onSearch(it) },
                    showMenu = showMenu,
                    onDismissMenu = { showMenu = false },
                    onNewTask = {
                        showMenu = false
                        viewModel.showEditDialog(null)
                    },
                    onBatchMode = {
                        showMenu = false
                        viewModel.toggleBatchMode()
                    },
                    onManageLabels = {
                        showMenu = false
                        showLabelManager = true
                        viewModel.loadLabelSummaries()
                    },
                    onExport = {
                        showMenu = false
                        exportBackupLauncher.launch("tasks_backup.json")
                    },
                    onImport = {
                        showMenu = false
                        importBackupLauncher.launch(
                            arrayOf("application/json", "text/json", "text/plain", "application/octet-stream")
                        )
                    }
                )
            }
        }
        ) { padding ->
            Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
        ) {
            if (state.availableLabels.isNotEmpty() || state.selectedLabels.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        FilterChip(
                            selected = state.selectedLabels.isEmpty(),
                            onClick = viewModel::clearLabelFilters,
                            label = { Text(localizedText("全部", "All")) }
                        )
                    }
                    items(state.availableLabels, key = { "label:$it" }) { label ->
                        FilterChip(
                            selected = label in state.selectedLabels,
                            onClick = { viewModel.toggleLabelFilter(label) },
                            label = { Text(label, maxLines = 1) }
                        )
                    }
                }
            }

            PullToRefreshBox(
                isRefreshing = state.isRefreshing,
                onRefresh = viewModel::refresh,
                modifier = Modifier.weight(1f)
            ) {
                if (state.tasks.isEmpty() && !state.isLoading) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            if (state.selectedLabels.isEmpty()) {
                                localizedText("暂无任务", "No tasks")
                            } else {
                                localizedText("没有符合标签筛选的任务", "No tasks match the selected labels")
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(state.tasks, key = { it.id ?: it.hashCode().toString() }) { task ->
                        TaskItem(
                            task = task,
                            isBatchMode = state.isBatchMode,
                            isSelected = task.id?.let { state.selectedIds.contains(it) } ?: false,
                            onToggleSelection = { task.id?.let { viewModel.toggleSelection(it) } },
                            onRun = { viewModel.runTask(task) },
                            onStop = { stopping = listOfNotNull(task.id) },
                            onHistory = { history = task },
                            onTogglePin = { viewModel.togglePin(task) },
                            onClickTitle = { viewModel.showLog(task) },
                            onLongPress = { viewModel.showEditDialog(task) }
                        )
                    }

                    if (state.isLoadingMore) {
                        item {
                            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                    }

                    if (state.hasMore && !state.isLoadingMore) {
                        item {
                            TextButton(
                                onClick = viewModel::loadMore,
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(localizedText("加载更多", "Load more")) }
                        }
                    }
                }
            }
            }
        }

        TaskLogOverlay(
            visible = state.showLogSheet,
            logContent = state.logContent,
            logTruncated = state.logTruncated,
            logError = state.logError,
            logStreaming = state.logStreaming,
            onDismiss = viewModel::dismissLog
        )
    }
}

@Composable
private fun TaskLogOverlay(
    visible: Boolean,
    logContent: String?,
    logTruncated: Boolean,
    logError: String?,
    logStreaming: Boolean,
    onDismiss: () -> Unit
) {
    BackHandler(enabled = visible, onBack = onDismiss)
    val noRippleInteraction = remember { MutableInteractionSource() }
    val dragOffsetY = remember { Animatable(0f) }
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dismissDistancePx = with(density) { LOG_OVERLAY_DISMISS_DISTANCE.toPx() }
    val dismissVelocityPx = with(density) { LOG_OVERLAY_DISMISS_VELOCITY.toPx() }
    val dragHandleDescription = localizedText(
        "下拉关闭任务日志",
        "Swipe down to close task log"
    )
    val dragState = rememberDraggableState { delta ->
        coroutineScope.launch {
            dragOffsetY.snapTo((dragOffsetY.value + delta).coerceAtLeast(0f))
        }
    }

    LaunchedEffect(visible) {
        if (visible) dragOffsetY.snapTo(0f)
    }

    AnimatedVisibility(
        visible = visible,
        modifier = Modifier
            .fillMaxSize()
            .zIndex(1f),
        enter = fadeIn(tween(LOG_OVERLAY_FADE_MILLIS)),
        exit = fadeOut(tween(LOG_OVERLAY_FADE_MILLIS))
    ) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.32f))
                    .clickable(
                        interactionSource = noRippleInteraction,
                        indication = null,
                        onClick = onDismiss
                    )
                    .clearAndSetSemantics { }
            )
            Surface(
                onClick = {},
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(0.9f)
                    .graphicsLayer { translationY = dragOffsetY.value }
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)),
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(Modifier.padding(16.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(32.dp)
                            .draggable(
                                state = dragState,
                                orientation = Orientation.Vertical,
                                onDragStopped = { velocity ->
                                    if (
                                        dragOffsetY.value >= dismissDistancePx ||
                                        velocity >= dismissVelocityPx
                                    ) {
                                        onDismiss()
                                    } else {
                                        coroutineScope.launch {
                                            dragOffsetY.animateTo(
                                                targetValue = 0f,
                                                animationSpec = spring()
                                            )
                                        }
                                    }
                                }
                            )
                            .semantics {
                                contentDescription = dragHandleDescription
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            Modifier
                                .width(32.dp)
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            localizedText("任务日志", "Task log"),
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (logStreaming) {
                            Text(
                                text = localizedText(" · 实时更新中", " · Live"),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    if (logError != null) {
                        Text(
                            text = "${localizedText("加载失败", "Load failed")}: $logError",
                            color = MaterialTheme.colorScheme.error
                        )
                    } else if (logTruncated) {
                        Text(
                            localizedText(
                                "仅显示日志末尾，服务端保留完整内容",
                                "Showing the end of the log. The server retains the full file."
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (logContent == null && logError == null) {
                        CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                    } else if (logContent != null) {
                        if (logContent.isEmpty()) {
                            Text(
                                localizedText("暂无日志", "No log output"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            WindowedLogViewer(
                                content = logContent,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val LOG_OVERLAY_FADE_MILLIS = 120
private val LOG_OVERLAY_DISMISS_DISTANCE = 96.dp
private val LOG_OVERLAY_DISMISS_VELOCITY = 800.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DefaultTopBar(
    onMenuClick: () -> Unit,
    onSearch: (String) -> Unit,
    showMenu: Boolean,
    onDismissMenu: () -> Unit,
    onNewTask: () -> Unit,
    onBatchMode: () -> Unit,
    onManageLabels: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit
) {
    var isSearching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val searchActionEndSpacing = LocalConfiguration.current.screenWidthDp.dp * 0.1f

    if (isSearching) {
        TopAppBar(
            title = {
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    placeholder = { Text(localizedText("搜索任务...", "Search tasks…")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(0.9f)
                )
            },
            navigationIcon = {
                IconButton(onClick = {
                    isSearching = false
                    query = ""
                    onSearch("")
                }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, localizedText("返回", "Back")) }
            },
            actions = {
                IconButton(onClick = {
                    isSearching = false
                    onSearch(query)
                }) { Icon(Icons.Default.Search, localizedText("搜索", "Search")) }
                Spacer(Modifier.width(searchActionEndSpacing))
            }
        )
    } else {
        TopAppBar(
            title = { Text(localizedText("任务管理", "Tasks")) },
            actions = {
                IconButton(onClick = { isSearching = true }) {
                    Icon(Icons.Default.Search, localizedText("搜索", "Search"))
                }
                Box {
                    IconButton(onClick = onMenuClick) {
                        Icon(Icons.Default.MoreVert, localizedText("更多", "More"))
                    }
                    DropdownMenu(expanded = showMenu, onDismissRequest = onDismissMenu) {
                        DropdownMenuItem(
                            text = { Text(localizedText("新建任务", "New task")) },
                            onClick = onNewTask,
                            leadingIcon = { Icon(Icons.Default.Add, null) }
                        )
                        DropdownMenuItem(
                            text = { Text(localizedText("批量操作", "Batch actions")) },
                            onClick = onBatchMode,
                            leadingIcon = { Icon(Icons.Default.SelectAll, null) }
                        )
                        DropdownMenuItem(
                            text = { Text(localizedText("标签管理", "Label management")) },
                            onClick = onManageLabels,
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.Label, null) }
                        )
                        DropdownMenuItem(
                            text = { Text(localizedText("导出备份", "Export backup")) },
                            onClick = onExport,
                            leadingIcon = { Icon(Icons.Default.FileUpload, null) }
                        )
                        DropdownMenuItem(
                            text = { Text(localizedText("导入备份", "Import backup")) },
                            onClick = onImport,
                            leadingIcon = { Icon(Icons.Default.FileDownload, null) }
                        )
                    }
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BatchTopBar(
    selectedCount: Int,
    totalCount: Int,
    hasMore: Boolean,
    onBack: () -> Unit,
    onSelectAll: () -> Unit,
    onRun: () -> Unit,
    onStop: () -> Unit,
    onEnable: () -> Unit,
    onDisable: () -> Unit,
    onPin: () -> Unit,
    onUnpin: () -> Unit,
    onDelete: () -> Unit
) {
    var showMore by remember { mutableStateOf(false) }

    @Composable
    fun Action(
        label: String,
        icon: ImageVector,
        enabled: Boolean = selectedCount > 0,
        destructive: Boolean = false,
        onClick: () -> Unit
    ) {
        DropdownMenuItem(
            text = { Text(label) },
            leadingIcon = { Icon(icon, contentDescription = null) },
            enabled = enabled,
            colors = if (destructive) MenuDefaults.itemColors(
                textColor = MaterialTheme.colorScheme.error,
                leadingIconColor = MaterialTheme.colorScheme.error
            ) else MenuDefaults.itemColors(),
            onClick = {
                showMore = false
                onClick()
            }
        )
    }

    TopAppBar(
        title = {
            Text(
                if (hasMore) localizedText("已选 $selectedCount / 已加载 $totalCount", "$selectedCount selected · $totalCount loaded")
                else localizedText("已选 $selectedCount / $totalCount", "$selectedCount / $totalCount selected"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.Default.Close, localizedText("退出批量", "Exit batch mode")) }
        },
        actions = {
            Box {
                IconButton(onClick = { showMore = true }) {
                    Icon(Icons.Default.MoreVert, localizedText("更多", "More"))
                }
                DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                    val selectLabel = when {
                        selectedCount > 0 && selectedCount == totalCount -> localizedText("清空选择", "Clear selection")
                        hasMore -> localizedText("全选已加载", "Select all loaded")
                        else -> localizedText("全选", "Select all")
                    }
                    Action(selectLabel, Icons.Default.SelectAll, enabled = totalCount > 0, onClick = onSelectAll)
                    HorizontalDivider()
                    Action(localizedText("执行", "Run"), Icons.Default.PlayArrow, onClick = onRun)
                    Action(localizedText("停止", "Stop"), Icons.Default.Stop, onClick = onStop)
                    Action(localizedText("启用", "Enable"), Icons.Default.CheckCircle, onClick = onEnable)
                    Action(localizedText("禁用", "Disable"), Icons.Default.Block, onClick = onDisable)
                    Action(localizedText("置顶", "Pin"), Icons.Default.PushPin, onClick = onPin)
                    Action(localizedText("取消置顶", "Unpin"), Icons.Default.PushPin, onClick = onUnpin)
                    HorizontalDivider()
                    Action(localizedText("删除", "Delete"), Icons.Default.Delete, destructive = true, onClick = onDelete)
                }
            }
        }
    )
}
