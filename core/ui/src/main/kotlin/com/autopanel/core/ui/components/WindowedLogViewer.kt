package com.autopanel.core.ui.components

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Renders already-bounded server text in a small number of lazy blocks. The caller owns loading,
 * paging and the byte window; this component never translates or rewrites the supplied content.
 */
@Composable
fun WindowedLogViewer(
    content: String,
    modifier: Modifier = Modifier
) {
    val blocks by produceState(initialValue = emptyList<LogDisplayBlock>(), content) {
        value = withContext(Dispatchers.Default) { content.toLogDisplayBlocks() }
    }
    LazyColumn(modifier = modifier.fillMaxSize()) {
        items(items = blocks, key = { it.start }, contentType = { "log-text" }) { block ->
            SelectionContainer {
                Text(
                    text = block.text,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

internal class LogDisplayBlock(val start: Int, val text: String)

internal fun String.toLogDisplayBlocks(): List<LogDisplayBlock> {
    if (isEmpty()) return emptyList()
    val result = ArrayList<LogDisplayBlock>((length / DISPLAY_BLOCK_CHARS) + 1)
    var start = 0
    while (start < length) {
        val targetEnd = (start + DISPLAY_BLOCK_CHARS).coerceAtMost(length)
        val searchEnd = (targetEnd + MAX_NEWLINE_LOOKAHEAD + 1).coerceAtMost(length)
        var end = targetEnd
        for (index in targetEnd until searchEnd) {
            if (this[index] == '\n') {
                end = index + 1
                break
            }
        }
        if (end < length && this[end - 1].isHighSurrogate() && this[end].isLowSurrogate()) {
            end++
        }
        result += LogDisplayBlock(start, substring(start, end))
        start = end
    }
    return result
}

private const val DISPLAY_BLOCK_CHARS = 4 * 1024
private const val MAX_NEWLINE_LOOKAHEAD = 512
