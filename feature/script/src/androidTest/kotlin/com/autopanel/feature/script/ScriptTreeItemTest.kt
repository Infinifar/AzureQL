package com.autopanel.feature.script

import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.autopanel.core.model.ScriptFile
import com.autopanel.core.model.SubscriptionInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class ScriptTreeItemTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun fileLongPressForwardsTheExactScriptWithoutOpeningIt() {
        val script = ScriptFile(title = "daily.py", key = "jobs/daily.py", type = "file")
        var opened: ScriptFile? = null
        var longPressed: ScriptFile? = null
        setItem(script, onClick = { opened = it }, onLongClick = { longPressed = it })

        composeRule.onNodeWithText("daily.py").performTouchInput { longClick() }

        assertEquals(script, longPressed)
        assertNull(opened)
    }

    @Test
    fun fileClickOpensWithoutTriggeringLongPress() {
        val script = ScriptFile(title = "daily.py", key = "jobs/daily.py", type = "file")
        var opened: ScriptFile? = null
        var longPressed: ScriptFile? = null
        setItem(script, onClick = { opened = it }, onLongClick = { longPressed = it })

        composeRule.onNodeWithText("daily.py").performClick()

        assertEquals(script, opened)
        assertNull(longPressed)
    }

    @Test
    fun expandedDirectoryComposesRowsInTheViewportAndKeepsExpansionWhileScrolling() {
        val files = List(200) { ScriptFile(title = "task-$it.py") }
        val folder = ScriptFile(title = "jobs", type = "directory", children = files)
        val composed = mutableSetOf<String>()
        composeRule.setContent {
            MaterialTheme {
                ScriptTree(
                    files = listOf(folder),
                    onClick = {},
                    onLongClick = {},
                    modifier = Modifier.height(240.dp).testTag("script-tree"),
                    actions = { file -> SideEffect { composed += file.title.orEmpty() } }
                )
            }
        }

        composeRule.onNodeWithText("jobs").performClick()
        composeRule.onNodeWithText("task-0.py").assertIsDisplayed()
        composeRule.runOnIdle { assertFalse("task-199.py" in composed) }

        composeRule.onNodeWithTag("script-tree").performScrollToKey("file:jobs/task-199.py")
        composeRule.onNodeWithText("task-199.py").assertIsDisplayed()
        composeRule.onNodeWithTag("script-tree").performScrollToKey("directory:jobs")
        composeRule.onNodeWithText("task-0.py").assertIsDisplayed()
    }

    @Test
    fun subscriptionCardHidesRepositoryUrlAndKeepsPrimaryDetails() {
        composeRule.setContent {
            MaterialTheme {
                SubscriptionsContent(
                    subscriptions = listOf(
                        SubscriptionInfo(
                            id = 7,
                            name = "Daily scripts",
                            url = "https://example.invalid/private/repository",
                            schedule = "0 0 * * *",
                            scheduleType = "crontab",
                            status = 1
                        )
                    ),
                    isLoading = false,
                    isRefreshing = false,
                    busyIds = emptySet(),
                    onRefresh = {},
                    onEdit = {},
                    onDelete = {},
                    onToggleEnabled = {},
                    onRunOrStop = {},
                    onOpenLog = {}
                )
            }
        }

        composeRule.onNodeWithText("Daily scripts").assertIsDisplayed()
        composeRule.onNodeWithText("0 0 * * *").assertIsDisplayed()
        composeRule.onNodeWithText("https://example.invalid/private/repository").assertDoesNotExist()
    }

    private fun setItem(
        script: ScriptFile,
        onClick: (ScriptFile) -> Unit,
        onLongClick: (ScriptFile) -> Unit
    ) {
        composeRule.setContent {
            MaterialTheme {
                ScriptTreeItem(
                    file = script,
                    depth = 0,
                    onClick = onClick,
                    onLongClick = onLongClick,
                    actions = EmptyActions
                )
            }
        }
    }

    private companion object {
        val EmptyActions: @Composable (ScriptFile) -> Unit = {}
    }
}
