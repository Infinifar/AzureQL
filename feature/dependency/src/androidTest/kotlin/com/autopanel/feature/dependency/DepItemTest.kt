package com.autopanel.feature.dependency

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.autopanel.core.model.DependencyInfo
import com.autopanel.core.model.DependencyStatus
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DepItemTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun bothCheckActionsShareOneRowAndSendTheirOwnPackageType() {
        val checks = mutableListOf<String?>()
        composeRule.setContent {
            MaterialTheme {
                InstallationCheckRow("", null, statusUnknown = false, lookingForRefresh = false) { checks.add(it) }
            }
        }
        val label = composeRule.onNodeWithText("复查安装状态").fetchSemanticsNode().boundsInRoot
        val node = composeRule.onNodeWithText("Node.js")
        val python = composeRule.onNodeWithText("Python")
        val nodeBounds = node.fetchSemanticsNode().boundsInRoot
        val pythonBounds = python.fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(label.left > 0f)
        assertEquals(nodeBounds.center.y, pythonBounds.center.y, 1f)
        node.performClick()
        python.performClick()
        assertEquals(listOf("nodejs", "python3"), checks)
    }

    @Test
    fun checkingStatusHidesActionsUntilTheJobEnds() {
        composeRule.setContent {
            MaterialTheme {
                InstallationCheckRow("", "python3", statusUnknown = false, lookingForRefresh = false) {}
            }
        }
        composeRule.onNodeWithText("正在复查 Python 安装状态").assertIsDisplayed()
        composeRule.onNodeWithText("Node.js").assertDoesNotExist()
    }

    @Test
    fun queuedDependencyShowsNeutralTerminalAwareLabelAndBlocksRepeatAction() {
        var reinstalls = 0
        setItem(
            dependency = DependencyInfo(id = 1, name = "queued-package", status = DependencyStatus.QUEUED),
            onReinstall = { reinstalls += 1 }
        )

        composeRule.onNodeWithText("队列中").assertIsDisplayed()
        composeRule.onNodeWithText("queued-package").assertIsNotEnabled()

        assertEquals(0, reinstalls)
    }

    @Test
    fun installingDependencyBlocksRepeatAction() {
        var reinstalls = 0
        setItem(
            dependency = DependencyInfo(id = 2, name = "installing-package", status = DependencyStatus.INSTALLING),
            onReinstall = { reinstalls += 1 }
        )

        composeRule.onNodeWithText("安装中").assertIsDisplayed()
        composeRule.onNodeWithText("installing-package").assertIsNotEnabled()

        assertEquals(0, reinstalls)
    }

    @Test
    fun installedDependencyCanRequestReinstall() {
        var reinstalls = 0
        setItem(
            dependency = DependencyInfo(id = 3, name = "installed-package", status = DependencyStatus.INSTALLED),
            onReinstall = { reinstalls += 1 }
        )

        composeRule.onNodeWithText("已安装").assertIsDisplayed()
        composeRule.onNodeWithText("installed-package").performClick()

        assertEquals(1, reinstalls)
    }

    @Test
    fun cancelledDependencyIsShownAsTerminalAndCanBeRetried() {
        var reinstalls = 0
        setItem(
            dependency = DependencyInfo(id = 4, name = "cancelled-package", status = DependencyStatus.CANCELLED),
            onReinstall = { reinstalls += 1 }
        )

        composeRule.onNodeWithText("已取消").assertIsDisplayed()
        composeRule.onNodeWithText("cancelled-package").performClick()

        assertEquals(1, reinstalls)
    }

    private fun setItem(
        dependency: DependencyInfo,
        onReinstall: () -> Unit = {}
    ) {
        composeRule.setContent {
            MaterialTheme {
                DepItem(
                    dep = dependency,
                    isBatchMode = false,
                    isSelected = false,
                    onToggleSelection = {},
                    onReinstall = onReinstall,
                    onDelete = {},
                    onShowLog = {}
                )
            }
        }
    }
}
