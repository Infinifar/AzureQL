package com.autopanel.feature.log

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.autopanel.core.model.DirectoryPage
import com.autopanel.core.model.LogFile
import com.autopanel.core.ui.components.WindowedLogViewer
import com.autopanel.core.ui.i18n.localizedText

@Composable
internal fun LogBrowser(viewModel: SystemLogViewModel, close: () -> Unit) {
    var path by remember { mutableStateOf("") }
    var file by remember { mutableStateOf<LogFile?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val cache = remember { mutableMapOf<String, DirectoryPage<LogFile>>() }
    fun back() {
        when {
            file != null -> file = null
            path.isNotEmpty() -> path = path.substringBeforeLast('/', "")
            else -> close()
        }
    }
    AlertDialog(
        onDismissRequest = ::back,
        title = { Text(file?.title ?: "/$path", maxLines = 2) },
        text = {
            key(path, revision, file) {
                val selected = file
                if (selected != null) {
                    val result by produceState<Result<String>?>(null) {
                        value = viewModel.readTail(selected.title.orEmpty(), path)
                    }
                    Column {
                        Text(localizedText("日志末尾 · 最多 64 KiB", "Log tail · up to 64 KiB"))
                        when {
                            result == null -> LinearProgressIndicator()
                            result?.isFailure == true -> Text(localizedText("读取失败", "Read failed"))
                            else -> WindowedLogViewer(result?.getOrNull().orEmpty(), Modifier.fillMaxWidth().height(360.dp))
                        }
                    }
                } else {
                    var page by remember { mutableStateOf(cache[path]) }
                    var after by remember { mutableStateOf<String?>(null) }
                    var failed by remember { mutableStateOf(false) }
                    var loading by remember { mutableStateOf(true) }
                    LaunchedEffect(after) {
                        loading = true
                        viewModel.browse(path, after, cache[path]).onSuccess {
                            page = it
                            cache[path] = it
                        }.onFailure {
                            cache.remove(path)
                            page = null
                            failed = true
                        }
                        loading = false
                    }
                    LazyColumn(Modifier.heightIn(max = 410.dp).fillMaxWidth()) {
                        items(page?.data.orEmpty(), key = { it.key.orEmpty() }) { entry ->
                            TextButton(onClick = {
                                if (entry.isDirectory) path = entry.key.orEmpty() else file = entry
                            }) {
                                Text(entry.title.orEmpty() + if (entry.isDirectory) "/" else "")
                            }
                        }
                        item {
                            when {
                                loading -> LinearProgressIndicator()
                                failed -> Text(localizedText("目录已变化或读取失败，请刷新", "Directory changed or unavailable. Refresh to retry."))
                                page?.next != null -> TextButton(onClick = { after = page?.next }) {
                                    Text(localizedText("加载更多", "Load more"))
                                }
                                page?.data.isNullOrEmpty() -> Text(localizedText("目录为空", "Empty directory"))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = ::back) {
            Text(if (file != null || path.isNotEmpty()) localizedText("返回", "Back") else localizedText("关闭", "Close"))
        } },
        dismissButton = { TextButton(onClick = { cache.remove(path); revision++ }) { Text(localizedText("刷新", "Refresh")) } }
    )
}
