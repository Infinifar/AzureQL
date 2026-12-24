package com.autopanel.core.data.repository

import com.autopanel.core.data.remote.AutoPanelApiService
import com.autopanel.core.data.session.SessionManager
import com.autopanel.core.data.session.SessionSnapshot
import com.autopanel.core.model.ApiResponse
import com.autopanel.core.model.DependencyCreateRequest
import com.autopanel.core.model.DependencyInfo
import com.autopanel.core.model.DependencyStatus
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import javax.inject.Provider

class DependencyRepositoryImplTest {
    private val api = mockk<AutoPanelApiService>()
    private var activeSession = SessionSnapshot(host = "https://panel.example", username = "alice", token = "session-a")
    private val sessions = mockk<SessionManager> {
        every { currentSession } answers { activeSession }
        coEvery { getSession() } coAnswers { activeSession }
    }
    private val repository = DependencyRepositoryImpl(Provider { api }, sessions)

    @Test fun oldResultCannotClearNewJobAndSwitchingAccountsDropsItsId() = runTest {
        val old = com.autopanel.core.model.DependencyRefresh("old", "python3", "running")
        val fresh = old.copy(id = "new")
        coEvery { api.startDependencyRefresh(any()) } returnsMany listOf(
            ApiResponse(code = 200, data = old), ApiResponse(code = 200, data = fresh)
        )
        coEvery { api.dependencyRefresh("old") } returns ApiResponse(code = 200, data = old.copy(state = "completed"))
        coEvery { api.dependencyRefresh("new") } returns ApiResponse(code = 200, data = fresh)
        coEvery { api.activeDependencyRefresh() } returns ApiResponse(code = 200)
        repository.startRefresh("python3").getOrThrow()
        repository.startRefresh("python3").getOrThrow()
        repository.refreshStatus("old").getOrThrow()
        assertEquals(fresh, repository.refreshStatus().getOrThrow())
        activeSession = activeSession.copy(username = "bob")
        assertNull(repository.refreshStatus().getOrThrow())
        coVerify(exactly = 1) { api.dependencyRefresh("new") }
    }

    @Test fun conflictResumesTheActiveServerCheckAndInvalidatesSnapshotOnCompletion() = runTest {
        val repo = browsingRepository()
        val active = com.autopanel.core.model.DependencyRefresh("abc", "python3", "running")
        coEvery { api.getDependencies("", "") } returns ApiResponse(code = 200, data = emptyList())
        coEvery { api.startDependencyRefresh(any()) } throws retrofit2.HttpException(
            retrofit2.Response.error<Any>(409, "busy".toResponseBody())
        )
        coEvery { api.activeDependencyRefresh() } returns ApiResponse(code = 200, data = active)
        coEvery { api.dependencyRefresh("abc") } returns ApiResponse(code = 200, data = active.copy(state = "completed"))
        repo.loadDependencyList().getOrThrow()
        assertTrue(repo.startRefresh("linux").isFailure)
        assertEquals(active.copy(resumed = true), repo.startRefresh("nodejs").getOrThrow())
        assertEquals("completed", repo.refreshStatus().getOrThrow()?.state)
        repo.loadDependencyList().getOrThrow()
        coVerify(exactly = 1) { api.startDependencyRefresh(any()) }
        coVerify(exactly = 2) { api.getDependencies("", "") }
    }

    @Test
    fun `full snapshot is reused until it expires and survives a failed refresh`() = runTest {
        var now = 10L
        val repo = browsingRepository { now }
        val rows = listOf(DependencyInfo(id = 1, name = "requests"))
        coEvery { api.getDependencies("", "") } returnsMany listOf(
            ApiResponse(code = 200, data = rows),
            ApiResponse(code = 503)
        )

        assertEquals(rows, repo.loadDependencyList().getOrThrow())
        assertEquals(rows, repo.loadDependencyList().getOrThrow())
        coVerify(exactly = 1) { api.getDependencies("", "") }

        now += 120_000L
        assertEquals(rows, repo.getCachedDependencies())
        assertTrue(repo.loadDependencyList().isFailure)
        assertEquals(rows, repo.getCachedDependencies())
        coVerify(exactly = 2) { api.getDependencies("", "") }
    }

    @Test
    fun `snapshots with pending operations expire quickly without retaining embedded logs`() = runTest {
        var now = 10L
        val repo = browsingRepository { now }
        val queued = DependencyInfo(id = 1, status = DependencyStatus.QUEUED, log = listOf("install output"))
        val installed = queued.copy(status = DependencyStatus.INSTALLED)
        coEvery { api.getDependencies("", "") } returnsMany listOf(
            ApiResponse(code = 200, data = listOf(queued)),
            ApiResponse(code = 200, data = listOf(installed))
        )

        assertEquals(listOf(queued.copy(log = null)), repo.loadDependencyList().getOrThrow())
        now += 5_000L
        assertEquals(listOf(queued.copy(log = null)), repo.getCachedDependencies())
        assertEquals(listOf(installed.copy(log = null)), repo.loadDependencyList().getOrThrow())
        coVerify(exactly = 2) { api.getDependencies("", "") }
    }

    @Test
    fun `session lookup failure does not throw or make a network request`() = runTest {
        val repo = browsingRepository()
        val failure = IllegalStateException("could not read session")
        coEvery { sessions.getSession() } throws failure

        assertSame(failure, repo.loadDependencyList().exceptionOrNull())
        coVerify(exactly = 0) { api.getDependencies(any(), any()) }
    }

    @Test
    fun `overlapping preload and open coalesce and force bypasses freshness`() = runTest {
        val repo = browsingRepository()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val rows = listOf(DependencyInfo(id = 1, name = "requests"))
        coEvery { api.getDependencies("", "") } coAnswers {
            entered.complete(Unit)
            release.await()
            ApiResponse(code = 200, data = rows)
        }

        val preload = async { repo.loadDependencyList() }
        entered.await()
        val page = async { repo.loadDependencyList() }
        preload.cancel()
        release.complete(Unit)

        assertEquals(rows, page.await().getOrThrow())
        coVerify(exactly = 1) { api.getDependencies("", "") }
        assertEquals(rows, repo.loadDependencyList(forceRefresh = true).getOrThrow())
        coVerify(exactly = 2) { api.getDependencies("", "") }
    }

    @Test
    fun `account change rejects the previous account in-flight snapshot`() = runTest {
        val repo = browsingRepository()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val previousRows = listOf(DependencyInfo(id = 1, name = "first-account"))
        val currentRows = listOf(DependencyInfo(id = 2, name = "second-account"))
        coEvery { api.getDependencies("", "") } coAnswers {
            if (activeSession.username == "alice") {
                entered.complete(Unit)
                release.await()
                ApiResponse(code = 200, data = previousRows)
            } else {
                ApiResponse(code = 200, data = currentRows)
            }
        }

        val previous = async { repo.loadDependencyList() }
        entered.await()
        activeSession = activeSession.copy(username = "bob", token = "session-b")
        assertNull(repo.getCachedDependencies())
        assertEquals(currentRows, repo.loadDependencyList().getOrThrow())
        release.complete(Unit)

        assertTrue(previous.await().isFailure)
        assertEquals(currentRows, repo.getCachedDependencies())
    }

    @Test
    fun `successful mutation invalidates both cached and in-flight snapshots`() = runTest {
        val repo = browsingRepository()
        val before = listOf(DependencyInfo(id = 1, name = "requests"))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { api.getDependencies("", "") } returns ApiResponse(code = 200, data = before)
        coEvery { api.deleteDependencies(listOf(1)) } returns ApiResponse(code = 200, data = emptyList())
        repo.loadDependencyList().getOrThrow()
        coEvery { api.getDependencies("", "") } coAnswers {
            entered.complete(Unit)
            release.await()
            ApiResponse(code = 200, data = before)
        }

        val previous = async { repo.loadDependencyList(forceRefresh = true) }
        entered.await()
        repo.deleteDependencies(listOf(1)).getOrThrow()
        assertNull(repo.getCachedDependencies())

        coEvery { api.getDependencies("", "") } returns ApiResponse(code = 200, data = emptyList())
        assertEquals(emptyList<DependencyInfo>(), repo.loadDependencyList().getOrThrow())
        release.complete(Unit)
        previous.await()
        assertEquals(emptyList<DependencyInfo>(), repo.getCachedDependencies())
    }

    @Test
    fun `add maps linux type to official numeric code and returns queued record`() = runTest {
        val body = slot<List<DependencyCreateRequest>>()
        val queued = DependencyInfo(id = 9, name = "tesseract-ocr", type = 2, status = DependencyStatus.QUEUED)
        coEvery { api.addDependencies(capture(body)) } returns ApiResponse(code = 200, data = listOf(queued))

        val result = repository.addDependency("tesseract-ocr", "linux")

        assertEquals(listOf(queued), result.getOrThrow())
        assertEquals(listOf(DependencyCreateRequest("tesseract-ocr", 2)), body.captured)
    }

    @Test
    fun `python source dependencies are sent without changing URLs or paths with spaces`() = runTest {
        coEvery { api.addDependencies(any()) } returns ApiResponse(code = 200, data = emptyList())
        val sources = listOf("git+https://example.com/repo.git", "folder with spaces/requirements.txt", "repo/project/pyproject.toml")

        sources.forEach { source ->
            assertTrue(repository.addDependency(source, "python3").isSuccess)
            coVerify(exactly = 1) { api.addDependencies(listOf(DependencyCreateRequest(source, 1))) }
        }
    }

    @Test
    fun `reinstall accepts array response and forwards exact ids`() = runTest {
        val queued = DependencyInfo(id = 4, name = "axios", status = DependencyStatus.QUEUED)
        coEvery { api.reinstallDependencies(listOf(4)) } returns ApiResponse(code = 200, data = listOf(queued))

        assertEquals(listOf(queued), repository.reinstallDependencies(listOf(4)).getOrThrow())
        coVerify(exactly = 1) { api.reinstallDependencies(listOf(4)) }
    }

    @Test
    fun `force delete accepts array or empty data`() = runTest {
        val deleting = DependencyInfo(id = 5, name = "requests", status = DependencyStatus.UNINSTALLING)
        coEvery { api.deleteDependencies(listOf(5)) } returns ApiResponse(code = 200, data = listOf(deleting))
        coEvery { api.deleteDependencies(listOf(6)) } returns ApiResponse(code = 200)

        assertEquals(listOf(deleting), repository.deleteDependencies(listOf(5)).getOrThrow())
        assertTrue(repository.deleteDependencies(listOf(6)).getOrThrow().isEmpty())
    }

    @Test
    fun `mutation business error is preserved`() = runTest {
        coEvery { api.reinstallDependencies(any()) } returns ApiResponse(code = 500, message = "queue rejected")

        assertEquals("queue rejected", repository.reinstallDependencies(listOf(8)).exceptionOrNull()?.message)
    }

    @Test
    fun `cancellation is never converted to dependency failure`() = runTest {
        val cancellation = CancellationException("cancel test")
        coEvery { api.getDependencies(any(), any()) } throws cancellation

        try {
            repository.getDependencies("", "")
            fail("Expected CancellationException")
        } catch (actual: CancellationException) {
            assertSame(cancellation, actual)
        }
    }

    private fun TestScope.browsingRepository(nowMillis: () -> Long = { 0L }) =
        DependencyRepositoryImpl(Provider { api }, sessions, backgroundScope, nowMillis)
}
