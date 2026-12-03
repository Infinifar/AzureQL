package com.autopanel.feature.script

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SoraCodeEditorTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun reusesEditorAndCapturesOnlyAtBoundaries() {
        var visible by mutableStateOf(true)
        var editing by mutableStateOf(false)
        var revision by mutableStateOf(1L)
        var value by mutableStateOf("")
        val state = SoraEditorState()
        val snapshots = mutableListOf<Pair<String, Long>>()
        val onSnapshot: (String, Long) -> Unit = { content, capturedRevision ->
            snapshots += content to capturedRevision
            value = content
        }
        composeRule.setContent {
            MaterialTheme {
                if (visible) {
                    SoraCodeEditor(
                        state = state,
                        revision = revision,
                        value = value,
                        languageMode = ScriptLanguageMode.PLAIN_TEXT,
                        editable = editing,
                        emptyPreviewText = if (editing) null else "(empty file)",
                        onContentSnapshot = onSnapshot
                    )
                }
            }
        }

        val editor = composeRule.runOnIdle {
            requireNotNull(state.editor).also {
                assertEquals("(empty file)", it.text.toString())
                editing = true
            }
        }
        composeRule.runOnIdle {
            assertSame(editor, state.editor)
            assertEquals("", editor.text.toString())
            editor.text.insert(0, 0, "first")
            assertTrue(snapshots.isEmpty())
            state.captureChanges(onSnapshot)
            state.captureChanges(onSnapshot)
            assertEquals(listOf("first" to 1L), snapshots)
        }
        composeRule.runOnIdle {
            assertEquals("first", editor.text.toString())
            value = "fresh"
            revision = 2L
        }
        composeRule.runOnIdle {
            assertSame(editor, state.editor)
            assertEquals("fresh", editor.text.toString())
            state.captureChanges(onSnapshot)
            assertEquals(listOf("first" to 1L), snapshots)
            editor.text.insert(0, 5, " edit")
            visible = false
        }
        composeRule.runOnIdle {
            assertNull(state.editor)
            assertEquals(listOf("first" to 1L, "fresh edit" to 2L), snapshots)
        }
    }
}
