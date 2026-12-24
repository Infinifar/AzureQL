package com.autopanel.core.data.repository

import com.autopanel.core.model.DirectoryCheck
import com.autopanel.core.model.DirectoryPage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DirectoryPagingTest {
    private val first = DirectoryPage(200, listOf("a"), "1a", listOf(listOf("", "v1")))

    @Test fun validateBeforeReuseAndFetchOnChange() = runTest {
        val cached = directoryPage(first, null, { it }, { DirectoryCheck(200, true) }, { error("unnecessary fetch") })
        assertEquals(first, cached.getOrThrow())
        val fresh = first.copy(data = listOf("new"))
        assertEquals(fresh, directoryPage(first, null, { it }, { DirectoryCheck(200, false) }, { fresh }).getOrThrow())
    }

    @Test fun changedDirectoryWhilePagingRestartsAtFirstPage() = runTest {
        val requests = mutableListOf<String?>()
        val fresh = first.copy(data = listOf("new"), versions = listOf(listOf("", "v2")))
        val result = directoryPage(first, first.next, { it }, { error("do not reuse") }) { cursor ->
            requests.add(cursor)
            if (cursor == null) fresh else fresh.copy(data = listOf("stale"), next = null)
        }
        assertEquals(listOf("1a", null), requests)
        assertEquals(fresh, result.getOrThrow())
    }

    @Test fun adjacentPagesAreMergedOnlyWithinTheSameDirectoryVersion() {
        val next = first.copy(data = listOf("a", "b"), next = null)
        assertEquals(listOf("a", "b"), first.append(next) { it }.data)
        assertThrows(IllegalArgumentException::class.java) { first.append(first) { it } }
        assertThrows(IllegalArgumentException::class.java) { first.append(next.copy(versions = emptyList())) { it } }
    }
}
