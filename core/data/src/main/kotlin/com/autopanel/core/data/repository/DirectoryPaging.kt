package com.autopanel.core.data.repository

import com.autopanel.core.model.DirectoryCheck
import com.autopanel.core.model.DirectoryPage
import kotlinx.coroutines.CancellationException

internal suspend fun <T> directoryPage(
    cached: DirectoryPage<T>?,
    after: String?,
    key: (T) -> String?,
    validate: suspend (List<List<String?>>) -> DirectoryCheck,
    fetch: suspend (String?) -> DirectoryPage<T>
): Result<DirectoryPage<T>> = try {
    val page = when {
        cached == null -> fetch(null)
        after != null -> {
            check(cached.next == after) { "目录分页未前进，请刷新" }
            val next = fetch(after)
            check(next.code == 200) { next.message ?: "获取目录失败" }
            // A rename between requests invalidates both the cursor and the previous rows.
            if (cached.versions != next.versions) fetch(null) else cached.append(next, key)
        }
        cached.versions.size in 1..128 &&
            validate(cached.versions).let { it.code == 200 && it.current } -> cached
        else -> fetch(null)
    }
    check(page.code == 200) { page.message ?: "获取目录失败" }
    Result.success(page)
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
