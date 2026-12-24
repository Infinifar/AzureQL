package com.autopanel.feature.script

import com.autopanel.core.ui.i18n.localizedText
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.TextButton
import com.autopanel.core.model.DirectoryPage
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autopanel.core.model.ScriptFile

@Composable
internal fun ScriptTree(
    files: List<ScriptFile>,
    directories: Map<String, DirectoryPage<ScriptFile>> = emptyMap(),
    loading: Set<String> = emptySet(),
    failed: Set<String> = emptySet(),
    load: (String, Boolean) -> Unit = { _, _ -> },
    onClick: (ScriptFile) -> Unit,
    onLongClick: (ScriptFile) -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable (ScriptFile) -> Unit
) {
    var expandedKeys by rememberSaveable(stateSaver = expandedScriptFoldersSaver) {
        mutableStateOf(emptySet<String>())
    }
    val rows = remember(files, expandedKeys, directories, failed) {
        visibleScriptTreeRows(files, expandedKeys, directories, failed)
    }
    // Expansions survive configuration changes. Load only missing folders after a root refresh.
    LaunchedEffect(rows, directories.keys, loading) {
        if ("" in loading) return@LaunchedEffect
        rows.filter { it.expanded }.forEach { row ->
            val path = row.file.currentScriptPath()
            if (path !in directories && path !in failed && path !in loading) load(path, false)
        }
    }
    LazyColumn(modifier = modifier, contentPadding = PaddingValues(vertical = 8.dp)) {
        items(rows, key = { it.key }, contentType = { it.file.isDirectory }) { row ->
            val more = row.footer
            if (more != null) {
                TextButton(onClick = { load(more, more !in failed) }, enabled = more !in loading) {
                    val label = when (more) {
                        in failed -> localizedText("重新加载", "Retry")
                        in loading -> localizedText("加载中", "Loading")
                        else -> localizedText("加载更多", "Load more")
                    }
                    Text("$label · /${more}")
                }
                return@items
            }
            val key = row.key
            ScriptTreeItem(
                file = row.file,
                depth = row.depth,
                expanded = row.expanded,
                onClick = { file ->
                    if (file.isDirectory) {
                        expandedKeys = if (key in expandedKeys) {
                            expandedKeys - key
                        } else {
                            expandedKeys + key
                        }
                    } else {
                        onClick(file)
                    }
                },
                onLongClick = onLongClick,
                actions = actions
            )
        }
    }
}

private val expandedScriptFoldersSaver = listSaver<Set<String>, String>(
    save = { it.toList() },
    restore = { it.toSet() }
)

internal data class ScriptTreeRow(
    val file: ScriptFile,
    val key: String,
    val depth: Int,
    val expanded: Boolean,
    val footer: String? = null
)

internal fun visibleScriptTreeRows(
    files: List<ScriptFile>,
    expandedKeys: Set<String>,
    directories: Map<String, DirectoryPage<ScriptFile>> = emptyMap(),
    failed: Set<String> = emptySet()
): List<ScriptTreeRow> = buildList {
    val keyCounts = mutableMapOf<String, Int>()

    fun addRows(nodes: List<ScriptFile>, parentPath: String, depth: Int) {
        for (file in nodes) {
            val path = file.currentScriptPath(parentPath)
            val pathKey = file.scriptActionKey(path)
            val occurrence = keyCounts.getOrDefault(pathKey, 0)
            keyCounts[pathKey] = occurrence + 1
            // Keep even ambiguous server rows visible without passing duplicate keys to LazyColumn.
            val key = if (occurrence == 0) pathKey else "duplicate:$occurrence:$pathKey"

            val inferredParent = path.substringBeforeLast('/', missingDelimiterValue = "")
            val resolvedFile = if (file.parent.isNullOrBlank() && inferredParent.isNotEmpty()) {
                file.copy(parent = inferredParent)
            } else {
                file
            }
            val expanded = file.isDirectory && key in expandedKeys
            add(ScriptTreeRow(resolvedFile, key, depth, expanded))
            if (expanded) addRows(directories[path]?.data ?: file.children.orEmpty(), path, depth + 1)
        }
        if (directories[parentPath]?.next != null || parentPath in failed) {
            add(ScriptTreeRow(ScriptFile(), "more:$parentPath", depth, false, footer = parentPath))
        }
    }

    // The repository already sorts siblings before delivering the tree.
    addRows(files, "", 0)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ScriptTreeItem(
    file: ScriptFile,
    depth: Int,
    expanded: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: (ScriptFile) -> Unit,
    onLongClick: (ScriptFile) -> Unit,
    actions: @Composable (ScriptFile) -> Unit
) {
    val indent = (depth * 24).dp
    Row(
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { onClick(file) },
                onLongClick = { onLongClick(file) }
            )
            .padding(start = 16.dp + indent, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (file.isDirectory) {
            Icon(
                if (expanded) Icons.Default.FolderOpen else Icons.Default.Folder,
                null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(file.title ?: "--", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Icon(
                if (expanded) Icons.Default.ExpandMore else Icons.Default.ChevronRight,
                null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp)
            )
        } else {
            Icon(Icons.Default.Description, null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                file.title ?: "--", style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        actions(file)
    }
}
