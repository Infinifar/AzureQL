package com.autopanel.feature.mcp

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.autopanel.core.mcp.MAX_AGENT_NAME_LENGTH
import com.autopanel.core.mcp.McpAgent
import com.autopanel.core.mcp.McpAgentId
import com.autopanel.core.mcp.McpAuditEvent
import com.autopanel.core.mcp.McpIssuedCredential
import com.autopanel.core.mcp.McpNetworkAccess
import com.autopanel.core.mcp.McpOperation
import com.autopanel.core.mcp.McpOperationState
import com.autopanel.core.mcp.McpServerSettings
import com.autopanel.core.mcp.McpServerState
import com.autopanel.core.mcp.hasPhase2Access
import com.autopanel.core.mcp.hasSilentWriteApproval
import com.autopanel.core.ui.i18n.englishQuantity
import com.autopanel.core.ui.i18n.isEnglishUi
import com.autopanel.core.ui.i18n.localizedMessage
import com.autopanel.core.ui.i18n.localizedText
import com.autopanel.core.ui.security.AuthenticationResult
import com.autopanel.core.ui.security.DeviceAuthenticator
import java.text.DateFormat
import java.util.Date

@Composable
fun McpSettingsScreen(
    onBack: () -> Unit,
    viewModel: McpSettingsViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val serverSettings by viewModel.serverSettings.collectAsStateWithLifecycle()
    val agents by viewModel.agents.collectAsStateWithLifecycle()
    val operations by viewModel.operations.collectAsStateWithLifecycle()
    val auditEvents by viewModel.auditEvents.collectAsStateWithLifecycle()
    val credential by viewModel.credential.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val agentBusy by viewModel.agentOperationInProgress.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val agentAuthSubtitle = localizedText(
        "验证后创建只读 Agent",
        "Authenticate to create a read-only agent"
    )
    val permissionAuthSubtitle = localizedText(
        "验证身份后修改此 Agent 的写入与执行权限",
        "Authenticate to change this Agent's write and execution permissions"
    )
    val approvalAuthSubtitle = localizedText(
        "验证身份后批准这一次 MCP 操作",
        "Authenticate to approve this MCP operation"
    )
    val networkAuthSubtitle = localizedText(
        "验证身份后允许局域网设备连接 MCP 服务",
        "Authenticate to allow devices on the local network to connect to MCP"
    )
    val silentApprovalAuthSubtitle = localizedText(
        "验证后允许此 Agent 跳过逐次确认",
        "Allow this agent to skip individual confirmations"
    )
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) viewModel.startService() }
    val startService = start@{
        if (!viewModel.canStartService()) return@start
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.startService()
        }
    }
    val createAgent: () -> Unit = {
        context.findActivity()?.let { activity ->
            DeviceAuthenticator.authenticate(
                activity = activity,
                title = "AzureQL MCP",
                subtitle = agentAuthSubtitle
            ) { result -> if (result is AuthenticationResult.Success) viewModel.createReadOnlyAgent() }
        }
    }
    val setPhase2Access: (McpAgentId, Boolean) -> Unit = { agentId, enabled ->
        context.findActivity()?.let { activity ->
            DeviceAuthenticator.authenticate(
                activity = activity,
                title = "AzureQL MCP",
                subtitle = permissionAuthSubtitle
            ) { result ->
                if (result is AuthenticationResult.Success) viewModel.setPhase2Access(agentId, enabled)
            }
        }
    }
    val approveOperation: (String) -> Unit = { operationId ->
        context.findActivity()?.let { activity ->
            DeviceAuthenticator.authenticate(
                activity = activity,
                title = "AzureQL MCP",
                subtitle = approvalAuthSubtitle
            ) { result ->
                if (result is AuthenticationResult.Success) viewModel.approveOperation(operationId)
            }
        }
    }
    val setLocalNetworkAccess: (Boolean) -> Unit = { enabled ->
        if (!enabled) {
            viewModel.setLocalNetworkAccess(false)
        } else if (viewModel.checkLocalNetworkAccess()) {
            context.findActivity()?.let { activity ->
                DeviceAuthenticator.authenticate(
                    activity = activity,
                    title = "AzureQL MCP",
                    subtitle = networkAuthSubtitle
                ) { result ->
                    if (result is AuthenticationResult.Success) viewModel.setLocalNetworkAccess(true)
                }
            }
        }
    }
    val setSilentWriteApproval: (McpAgentId, Boolean) -> Unit = { agentId, enabled ->
        if (!enabled) {
            viewModel.setSilentWriteApproval(agentId, false)
        } else {
            context.findActivity()?.let { activity ->
                DeviceAuthenticator.authenticate(
                    activity = activity,
                    title = "AzureQL MCP",
                    subtitle = silentApprovalAuthSubtitle
                ) { result ->
                    if (result is AuthenticationResult.Success) {
                        viewModel.setSilentWriteApproval(agentId, true)
                    }
                }
            }
        }
    }

    McpSettingsContent(
        state = state,
        serverSettings = serverSettings,
        agents = agents,
        operations = operations,
        auditEvents = auditEvents,
        credential = credential,
        error = error,
        agentBusy = agentBusy,
        onBack = onBack,
        onStart = startService,
        onStop = viewModel::stopService,
        onSetLocalNetworkAccess = setLocalNetworkAccess,
        onCreateAgent = createAgent,
        onRenameAgent = viewModel::renameAgent,
        onSetPhase2Access = setPhase2Access,
        onSetSilentWriteApproval = setSilentWriteApproval,
        onRevokeAgent = viewModel::revokeAgent,
        onApproveOperation = approveOperation,
        onDenyOperation = viewModel::denyOperation,
        onClearAudit = viewModel::clearAudit,
        onDismissCredential = viewModel::dismissCredential,
        onDismissError = viewModel::dismissError
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun McpSettingsContent(
    state: McpServerState,
    serverSettings: McpServerSettings,
    agents: List<McpAgent>,
    operations: List<McpOperation>,
    auditEvents: List<McpAuditEvent>,
    credential: McpIssuedCredential?,
    error: String?,
    agentBusy: Boolean,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onSetLocalNetworkAccess: (Boolean) -> Unit,
    onCreateAgent: () -> Unit,
    onRenameAgent: (McpAgentId, String) -> Unit,
    onSetPhase2Access: (McpAgentId, Boolean) -> Unit,
    onSetSilentWriteApproval: (McpAgentId, Boolean) -> Unit,
    onRevokeAgent: (McpAgentId) -> Unit,
    onApproveOperation: (String) -> Unit,
    onDenyOperation: (String) -> Unit,
    onClearAudit: () -> Unit,
    onDismissCredential: () -> Unit,
    onDismissError: () -> Unit
) {
    val context = LocalContext.current
    val isBusy = state == McpServerState.Starting || state == McpServerState.Stopping
    val isRunning = state is McpServerState.Running
    val pendingOperations = operations.filter { it.state == McpOperationState.WAITING_CONFIRMATION }
    var renameTarget by remember { mutableStateOf<McpAgent?>(null) }
    var auditExpanded by rememberSaveable { mutableStateOf(false) }
    var showClearAuditConfirmation by rememberSaveable { mutableStateOf(false) }
    var showLocalNetworkWarning by rememberSaveable { mutableStateOf(false) }
    var silentApprovalTarget by remember { mutableStateOf<McpAgent?>(null) }
    var renameName by rememberSaveable(renameTarget?.id?.value) {
        mutableStateOf(renameTarget?.name.orEmpty())
    }

    credential?.let { issued ->
        AlertDialog(
            onDismissRequest = onDismissCredential,
            title = { Text(localizedText("复制 Agent Token", "Copy Agent token")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(localizedText(
                        "Token 仅显示一次，丢失后需撤销并重建 Agent。",
                        "Save this token now. If lost, revoke and recreate the agent."
                    ))
                    SelectionContainer { Text(issued.token, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(
                        ClipData.newPlainText("AzureQL MCP Agent token", issued.token)
                    )
                    onDismissCredential()
                }) { Text(localizedText("复制并关闭", "Copy and close")) }
            },
            dismissButton = { TextButton(onClick = onDismissCredential) { Text(localizedText("关闭", "Close")) } }
        )
    }
    if (error != null) {
        AlertDialog(
            onDismissRequest = onDismissError,
            title = { Text(localizedText("操作失败", "Operation failed")) },
            text = { Text(localizedMessage(error, isEnglishUi())) },
            confirmButton = { TextButton(onClick = onDismissError) { Text(localizedText("确定", "OK")) } }
        )
    }
    if (showClearAuditConfirmation) {
        AlertDialog(
            onDismissRequest = { showClearAuditConfirmation = false },
            title = { Text(localizedText("清除 MCP 审计", "Clear MCP audit")) },
            text = {
                Text(localizedText(
                    "清除本机全部审计记录？Agent 权限不变。",
                    "Clear all locally stored MCP audit records? Agent permissions will not change."
                ))
            },
            confirmButton = {
                TextButton(onClick = {
                    showClearAuditConfirmation = false
                    onClearAudit()
                }) { Text(localizedText("清除", "Clear")) }
            },
            dismissButton = {
                TextButton(onClick = { showClearAuditConfirmation = false }) {
                    Text(localizedText("取消", "Cancel"))
                }
            }
        )
    }
    if (showLocalNetworkWarning) {
        AlertDialog(
            onDismissRequest = { showLocalNetworkWarning = false },
            title = { Text(localizedText("允许局域网访问？", "Allow local network access?")) },
            text = {
                Text(localizedText(
                    "服务将监听所有网络接口，包括热点和 VPN。HTTP 明文传输 Token，持有者可使用 Agent 权限。仅在可信网络开启。",
                    "Listens on all interfaces, including hotspots and VPNs. HTTP sends the token in cleartext. Anyone with it can act as the agent. Use trusted networks only."
                ))
            },
            confirmButton = {
                TextButton(onClick = {
                    showLocalNetworkWarning = false
                    onSetLocalNetworkAccess(true)
                }) { Text(localizedText("验证并开启", "Authenticate & enable")) }
            },
            dismissButton = {
                TextButton(onClick = { showLocalNetworkWarning = false }) {
                    Text(localizedText("取消", "Cancel"))
                }
            }
        )
    }
    silentApprovalTarget?.let { agent ->
        AlertDialog(
            onDismissRequest = { silentApprovalTarget = null },
            title = { Text(localizedText("允许静默执行？", "Allow silent execution?")) },
            text = {
                Text(localizedText(
                    "${agent.name} 可直接调用已授权的写入与执行工具，手机不再逐次确认。账户、权限、路径等限制及审计仍然生效。",
                    "${agent.name} can use authorized write and execution tools without further prompts. Account, scope and path restrictions and auditing still apply."
                ))
            },
            confirmButton = {
                TextButton(onClick = {
                    silentApprovalTarget = null
                    onSetSilentWriteApproval(agent.id, true)
                }) { Text(localizedText("验证并开启", "Authenticate & enable")) }
            },
            dismissButton = {
                TextButton(onClick = { silentApprovalTarget = null }) {
                    Text(localizedText("取消", "Cancel"))
                }
            }
        )
    }
    renameTarget?.let { agent ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text(localizedText("修改 Agent 名称", "Rename Agent")) },
            text = {
                OutlinedTextField(
                    value = renameName,
                    onValueChange = { value ->
                        if (value.length <= MAX_AGENT_NAME_LENGTH) renameName = value
                    },
                    label = { Text(localizedText("名称", "Name")) },
                    supportingText = { Text("${renameName.length}/$MAX_AGENT_NAME_LENGTH") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRenameAgent(agent.id, renameName)
                        renameTarget = null
                    },
                    enabled = renameName.trim().isNotEmpty() && renameName.trim() != agent.name && !agentBusy
                ) { Text(localizedText("保存", "Save")) }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text(localizedText("取消", "Cancel"))
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(localizedText("MCP 服务", "MCP service")) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, localizedText("返回", "Back"))
                    }
                }
            )
        }
    ) { padding ->
        val running = state as? McpServerState.Running
        val lan = (running?.networkAccess ?: serverSettings.networkAccess) == McpNetworkAccess.LOCAL_NETWORK
        val canConfigure = !isBusy && !isRunning && !agentBusy
        val timeFormat = remember(LocalConfiguration.current.locales) {
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            item(key = "service") {
                McpSwitchRow(
                    icon = Icons.Default.PowerSettingsNew,
                    title = localizedText("启用服务", "Enable service"),
                    summary = when {
                        state is McpServerState.Failed -> localizedMessage(state.message, isEnglishUi())
                        state == McpServerState.Stopped && agents.isEmpty() ->
                            localizedText("请先创建只读 Agent", "Create a read-only agent first")
                        else -> statusLabel(state)
                    },
                    warning = state is McpServerState.Failed,
                    checked = isRunning || state == McpServerState.Starting,
                    enabled = !isBusy && (isRunning || (agents.isNotEmpty() && !agentBusy)),
                    onCheckedChange = { if (it) onStart() else onStop() }
                )
                McpSwitchRow(
                    icon = Icons.Default.Wifi,
                    title = localizedText("局域网访问", "LAN access"),
                    summary = when {
                        lan && isRunning -> localizedText("Token 明文传输，停止服务后可关闭", "Token sent in cleartext. Stop to disable.")
                        lan -> localizedText("Token 明文传输，仅限可信网络", "Cleartext token. Use trusted networks only.")
                        isRunning -> localizedText("仅限本机，停止服务后可更改", "This device only. Stop to change.")
                        else -> localizedText("仅限本机", "This device only") + " · " + serverSettings.toServerConfig().endpoint
                    },
                    warning = lan,
                    checked = lan,
                    enabled = canConfigure,
                    onCheckedChange = { if (it) showLocalNetworkWarning = true else onSetLocalNetworkAccess(false) }
                )
                if (running != null) {
                    McpEndpoints(running)
                }
            }

            if (pendingOperations.isNotEmpty()) {
                item(key = "confirmations") {
                    McpSectionHeader(localizedText("待确认操作", "Pending approvals"))
                }
                items(pendingOperations, key = { "operation:${it.id}" }) { operation ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                        Text(operation.tool, style = MaterialTheme.typography.titleSmall)
                        Text(operation.targetSummary, style = MaterialTheme.typography.bodyMedium)
                        Text(operation.agentName, style = MaterialTheme.typography.bodySmall)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { onDenyOperation(operation.id) }) {
                                Text(localizedText("拒绝", "Deny"))
                            }
                            TextButton(onClick = { onApproveOperation(operation.id) }) {
                                Text(localizedText("验证并允许", "Verify & allow"))
                            }
                        }
                    }
                }
            }

            item(key = "agent-header") {
                McpSectionHeader(localizedText("已授权 Agent", "Authorized agents")) {
                    TextButton(onClick = onCreateAgent, enabled = canConfigure) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                        Text(localizedText("创建", "Create"), Modifier.padding(start = 4.dp))
                    }
                }
                if (agents.isEmpty()) {
                    McpHint(localizedText("Token 仅在创建时显示一次。", "The token is shown once at creation."))
                } else if (isRunning) {
                    McpHint(localizedText("停止服务后可创建或撤销 Agent", "Stop the service to add or revoke agents."))
                }
            }
            items(agents, key = { "agent:${it.id.value}" }) { agent ->
                McpAgentSettings(
                    agent = agent,
                    createdAt = timeFormat.format(Date(agent.createdAtEpochMs)),
                    canRevoke = canConfigure,
                    agentBusy = agentBusy,
                    onRename = {
                        renameName = agent.name
                        renameTarget = agent
                    },
                    onRevoke = { onRevokeAgent(agent.id) },
                    onWriteAccess = { onSetPhase2Access(agent.id, it) },
                    onSilentApproval = {
                        if (it) silentApprovalTarget = agent else onSetSilentWriteApproval(agent.id, false)
                    }
                )
            }

            item(key = "audit-header") {
                McpSectionHeader(localizedText("审计记录", "Audit log")) {
                    if (auditEvents.isNotEmpty()) {
                        TextButton(onClick = { showClearAuditConfirmation = true }) {
                            Text(localizedText("清除", "Clear"), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                if (auditEvents.isEmpty()) McpHint(localizedText("暂无调用记录", "No calls yet"))
            }
            val limit = if (auditExpanded) MAX_VISIBLE_AUDIT_EVENTS else COLLAPSED_AUDIT_EVENTS
            items(auditEvents.take(limit)) { event ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(
                        listOfNotNull(event.tool, event.outcome).joinToString(" · "),
                        style = MaterialTheme.typography.titleSmall
                    )
                    val details = listOfNotNull(event.agentName, event.targetSummary).joinToString(" · ")
                    if (details.isNotBlank()) Text(details, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        timeFormat.format(Date(event.timestampEpochMs)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (auditEvents.size > COLLAPSED_AUDIT_EVENTS) {
                item(key = "audit-toggle") {
                    TextButton(onClick = { auditExpanded = !auditExpanded }, modifier = Modifier.fillMaxWidth()) {
                        Icon(if (auditExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
                        Text(if (auditExpanded) localizedText("收起", "Collapse") else localizedText("查看更多", "Show more"))
                    }
                }
            }
        }
    }
}

@Composable
private fun McpSectionHeader(title: String, action: @Composable () -> Unit = {}) {
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        action()
    }
}

@Composable
private fun McpHint(text: String) {
    Text(
        text,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun McpSwitchRow(
    icon: ImageVector,
    title: String,
    summary: String,
    checked: Boolean,
    enabled: Boolean,
    warning: Boolean = false,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        Modifier.fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun McpEndpoints(running: McpServerState.Running) {
    val addresses = running.accessibleEndpoints
    if (addresses.isEmpty()) {
        McpHint(localizedText("未找到可用地址，请检查网络后重启服务。", "No address available. Check the network and restart."))
        return
    }
    val primary = addresses.firstOrNull { !it.substringAfter("http://").startsWith('[') } ?: addresses.first()
    val others = addresses - primary
    var expanded by rememberSaveable(primary) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(localizedText("连接地址", "Endpoint"), style = MaterialTheme.typography.labelLarge)
        SelectionContainer {
            Column {
                Text(primary, style = MaterialTheme.typography.bodyMedium)
                if (expanded) others.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        }
        if (others.isNotEmpty()) {
            TextButton(onClick = { expanded = !expanded }) {
                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
                Text(
                    if (expanded) localizedText("收起", "Collapse")
                    else localizedText("其他 ${others.size} 个地址", englishQuantity(others.size, "other address"))
                )
            }
        }
    }
}

@Composable
private fun McpAgentSettings(
    agent: McpAgent,
    createdAt: String,
    canRevoke: Boolean,
    agentBusy: Boolean,
    onRename: () -> Unit,
    onRevoke: () -> Unit,
    onWriteAccess: (Boolean) -> Unit,
    onSilentApproval: (Boolean) -> Unit
) {
    val writable = agent.hasPhase2Access()
    val silent = agent.hasSilentWriteApproval()
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(agent.name, style = MaterialTheme.typography.titleMedium)
            Text(createdAt, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onRename, enabled = !agentBusy) {
            Icon(Icons.Default.Edit, localizedText("修改名称", "Rename"))
        }
        IconButton(onClick = onRevoke, enabled = canRevoke) {
            Icon(Icons.Default.Delete, localizedText("撤销", "Revoke"))
        }
    }
    McpSwitchRow(
        icon = Icons.Default.Security,
        title = localizedText("受控写入与执行", "Writes & execution"),
        summary = when {
            !writable -> localizedText("当前只读", "Read-only")
            silent -> localizedText("仅限已授权工具", "Authorized tools only")
            else -> localizedText("每次操作需确认", "Confirm each operation")
        },
        checked = writable,
        enabled = !agentBusy,
        onCheckedChange = onWriteAccess
    )
    if (writable) {
        McpSwitchRow(
            icon = Icons.Default.Bolt,
            title = localizedText("静默执行", "Silent execution"),
            summary = localizedText("跳过逐次确认，保留权限限制和审计", "Skip prompts. Permissions and auditing still apply."),
            checked = silent,
            enabled = !agentBusy,
            warning = silent,
            onCheckedChange = onSilentApproval
        )
    }
}

@Composable
private fun statusLabel(state: McpServerState): String = when (state) {
    McpServerState.Stopped -> localizedText("已停止", "Stopped")
    McpServerState.Starting -> localizedText("正在启动", "Starting")
    is McpServerState.Running -> localizedText("运行中", "Running")
    McpServerState.Stopping -> localizedText("正在停止", "Stopping")
    is McpServerState.Failed -> localizedText("启动失败", "Start failed")
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private const val MAX_VISIBLE_AUDIT_EVENTS = 20
private const val COLLAPSED_AUDIT_EVENTS = 3
