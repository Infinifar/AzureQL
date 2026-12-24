package com.autopanel.feature.mcp

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.autopanel.core.mcp.McpAgent
import com.autopanel.core.mcp.McpAgentId
import com.autopanel.core.mcp.McpAgentManager
import com.autopanel.core.mcp.McpServerSettings
import com.autopanel.core.mcp.McpServerState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class McpSettingsScreenTest {
    @get:Rule val compose = createComposeRule()

    private val agent = McpAgent(
        McpAgentId("demo"), "Demo", McpAgentManager.DEFAULT_READ_SCOPES, setOf("local"), 0L
    )
    private val actions = mutableListOf<String>()

    @Test
    fun noAgentCannotStartAndLanRequiresExplicitConfirmation() {
        render()
        compose.onNodeWithText("启用服务").assertIsNotEnabled()
        compose.onNodeWithText("创建").performClick()
        compose.onNodeWithText("局域网访问").performClick()
        compose.onNodeWithText("允许局域网访问？").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        assertEquals(listOf("create"), actions)
        compose.onNodeWithText("局域网访问").performClick()
        compose.onNodeWithText("验证并开启").performClick()
        assertEquals(listOf("create", "lan:true"), actions)
    }

    @Test
    fun runningServiceCanStopButCannotChangeListenerOrCreateAgents() {
        val address = "http://127.0.0.1:12345/mcp"
        render(McpServerState.Running(address), listOf(agent))
        compose.onNodeWithText(address).assertIsDisplayed()
        compose.onNodeWithText("创建").assertIsNotEnabled()
        compose.onNodeWithText("局域网访问").assertIsNotEnabled()
        compose.onNodeWithText("静默执行").assertDoesNotExist()
        compose.onNodeWithText("启用服务").performClick()
        assertEquals(listOf("stop"), actions)
    }

    @Test
    fun onlyWritableAgentsShowSilentApprovalAndCancelDoesNotEnableIt() {
        render(agents = listOf(agent.copy(scopes = agent.scopes + McpAgentManager.PHASE_2_SCOPES)))
        compose.onNodeWithText("静默执行").performClick()
        compose.onNodeWithText("允许静默执行？").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("启用服务").performClick()
        assertEquals(listOf("start"), actions)
    }

    private fun render(state: McpServerState = McpServerState.Stopped, agents: List<McpAgent> = emptyList()) {
        compose.setContent {
            MaterialTheme {
                McpSettingsContent(
                    state, McpServerSettings(), agents, emptyList(), emptyList(),
                    credential = null, error = null, agentBusy = false,
                    onBack = {}, onStart = { actions.add("start") }, onStop = { actions.add("stop") },
                    onSetLocalNetworkAccess = { actions.add("lan:$it") },
                    onCreateAgent = { actions.add("create") }, onRenameAgent = { _, _ -> },
                    onSetPhase2Access = { _, _ -> actions.add("grant") },
                    onSetSilentWriteApproval = { _, _ -> actions.add("silent") },
                    onRevokeAgent = {}, onApproveOperation = {}, onDenyOperation = {},
                    onClearAudit = {}, onDismissCredential = {}, onDismissError = {}
                )
            }
        }
    }
}
