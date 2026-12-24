package com.autopanel.core.model

import kotlinx.serialization.Serializable

/** Opaque server cursors and [relative path, version] pairs are echoed verbatim. */
@Serializable
data class DirectoryPage<T>(
    val code: Int,
    val data: List<T> = emptyList(),
    val next: String? = null,
    val versions: List<List<String?>> = emptyList(),
    val message: String? = null
) {
    fun append(page: DirectoryPage<T>, key: (T) -> String?): DirectoryPage<T> {
        require(next != null && page.next != next) { "目录分页未前进，请刷新" }
        require(versions == page.versions) { "目录已变化，请刷新" }
        return page.copy(data = (data + page.data).distinctBy(key))
    }
}

@Serializable
data class DirectoryCheck(val code: Int, val current: Boolean = false)
