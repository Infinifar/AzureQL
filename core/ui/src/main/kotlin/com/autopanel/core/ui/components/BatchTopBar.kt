package com.autopanel.core.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import com.autopanel.core.ui.i18n.localizedText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchTopBar(
    selectedCount: Int,
    totalCount: Int,
    onBack: () -> Unit,
    onSelectAll: () -> Unit,
    onEnable: () -> Unit,
    onDisable: () -> Unit,
    onPin: () -> Unit,
    onUnpin: () -> Unit,
    onDelete: () -> Unit,
    hasMore: Boolean = false,
    onRun: (() -> Unit)? = null,
    onStop: (() -> Unit)? = null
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
                    if (onRun != null) Action(localizedText("执行", "Run"), Icons.Default.PlayArrow, onClick = onRun)
                    if (onStop != null) Action(localizedText("停止", "Stop"), Icons.Default.Stop, onClick = onStop)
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
