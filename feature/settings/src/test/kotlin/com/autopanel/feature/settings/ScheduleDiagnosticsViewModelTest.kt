package com.autopanel.feature.settings

import com.autopanel.core.domain.DashboardException
import com.autopanel.core.domain.DashboardIssue
import com.autopanel.core.domain.DashboardRepository
import com.autopanel.core.model.AnomalyPage
import com.autopanel.core.model.DashboardOverview
import com.autopanel.core.model.ScheduleAnomaly
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleDiagnosticsViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val repository = mockk<DashboardRepository>()
    private val first = AnomalyPage(listOf(ScheduleAnomaly(1)), 1, 25, 26, "a".repeat(64))

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        coEvery { repository.getOverview() } returns Result.success(DashboardOverview(serverNow = 100))
        coEvery { repository.concurrency() } returns null
        coEvery { repository.anomalies("panel", "missing", 100, 1, null) } returns Result.success(first)
    }

    @After fun tearDown() { Dispatchers.resetMain() }

    @Test
    fun `idle page refresh follows panel midnight and waits for the first audit window`() {
        val panel = DashboardOverview(serverNow = 1_700_000_000_000, expiresAt = 1_700_000_020_000)
        assertEquals(27_000L, panel.nextAuditRefresh { 1_000L })
        assertNull(panel.copy(expiresAt = null).nextAuditRefresh { 1_000L })
        assertNull(panel.copy(expiresAt = panel.serverNow).nextAuditRefresh { 1_000L })
        assertNull(panel.copy(expiresAt = Long.MAX_VALUE).nextAuditRefresh { 1_000L })
    }

    @Test
    fun `diagnostics never needs a cached home or system configuration and uses returned page after a revision change`() = runTest(dispatcher) {
        val reset = first.copy(changed = true, revision = "b".repeat(64))
        coEvery { repository.anomalies("panel", "missing", 100, 2, first.revision) } returns Result.success(reset)
        coEvery { repository.anomalies("panel", "missing", 100, 2, reset.revision) } returns Result.success(first.copy(page = 2))
        val vm = ScheduleDiagnosticsViewModel(repository)
        advanceUntilIdle()
        assertEquals(first, vm.uiState.value.page)
        assertNull(vm.uiState.value.concurrency)
        vm.goToPage(2)
        advanceUntilIdle()
        assertEquals(reset, vm.uiState.value.page)
        vm.goToPage(2)
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.page?.page)
        coVerify(exactly = 0) { repository.getCachedOverview() }
        coVerify(exactly = 1) { repository.getOverview() }
    }

    @Test
    fun `switching scheduler or kind discards revision and cancels slow response`() = runTest(dispatcher) {
        coEvery { repository.anomalies("system", "missing", 100, 1, null) } coAnswers {
            delay(1000)
            Result.success(first)
        }
        val skipped = first.copy(rows = listOf(ScheduleAnomaly(22)))
        coEvery { repository.anomalies("system", "skipped", 100, 1, null) } returns Result.success(skipped)
        val vm = ScheduleDiagnosticsViewModel(repository)
        advanceUntilIdle()
        vm.selectSource(ScheduleSource.SYSTEM)
        runCurrent()
        assertNull(vm.uiState.value.page)
        vm.selectKind(AnomalyKind.SKIPPED)
        advanceUntilIdle()
        assertEquals(skipped, vm.uiState.value.page)
        assertEquals(ScheduleSource.SYSTEM, vm.uiState.value.source)
        coVerify(exactly = 1) { repository.getOverview() }
    }

    @Test
    fun `unavailable system history allows both switching back and retrying with a new time`() = runTest(dispatcher) {
        coEvery { repository.getOverview() } returnsMany listOf(100L, 200L).map { Result.success(DashboardOverview(serverNow = it)) }
        coEvery { repository.anomalies("system", "missing", 100, 1, null) } returns
            Result.failure(DashboardException(DashboardIssue.UNAVAILABLE))
        coEvery { repository.anomalies("system", "missing", 200, 1, null) } returns Result.success(first)
        val vm = ScheduleDiagnosticsViewModel(repository)
        advanceUntilIdle()
        vm.selectSource(ScheduleSource.SYSTEM)
        advanceUntilIdle()
        assertEquals(DashboardIssue.UNAVAILABLE, vm.uiState.value.issue)
        assertNull(vm.uiState.value.page)
        vm.selectSource(ScheduleSource.PANEL)
        advanceUntilIdle()
        assertEquals(first, vm.uiState.value.page)
        vm.selectSource(ScheduleSource.SYSTEM)
        advanceUntilIdle()
        vm.refresh()
        advanceUntilIdle()
        assertEquals(ScheduleSource.SYSTEM, vm.uiState.value.source)
        assertEquals(200L, vm.uiState.value.overview?.serverNow)
        assertEquals(first, vm.uiState.value.page)
        assertNull(vm.uiState.value.issue)
    }

    @Test
    fun `midnight during pagination fetches new server time and restarts on page one`() = runTest(dispatcher) {
        coEvery { repository.getOverview() } returnsMany listOf(100L, 200L).map { Result.success(DashboardOverview(serverNow = it)) }
        coEvery { repository.anomalies("panel", "missing", 100, 2, first.revision) } returns Result.failure(DashboardException(DashboardIssue.EXPIRED))
        val fresh = first.copy(rows = emptyList(), total = 0)
        coEvery { repository.anomalies("panel", "missing", 200, 1, null) } returns Result.success(fresh)
        val vm = ScheduleDiagnosticsViewModel(repository)
        advanceUntilIdle()
        vm.goToPage(2)
        advanceUntilIdle()
        assertEquals(fresh, vm.uiState.value.page)
        assertEquals(200L, vm.uiState.value.overview?.serverNow)
        assertNull(vm.uiState.value.issue)
    }

    @Test
    fun `repeated expiry stops after one automatic retry`() = runTest(dispatcher) {
        coEvery { repository.anomalies(any(), any(), any(), any(), any()) } returns Result.failure(DashboardException(DashboardIssue.EXPIRED))
        val vm = ScheduleDiagnosticsViewModel(repository)
        advanceUntilIdle()
        assertEquals(DashboardIssue.EXPIRED, vm.uiState.value.issue)
        coVerify(exactly = 2) { repository.getOverview() }
    }

    @Test
    fun `missing server clock shows compatibility message and manual retry recovers`() = runTest(dispatcher) {
        coEvery { repository.getOverview() } returnsMany listOf(Result.success(DashboardOverview()), Result.success(DashboardOverview(serverNow = 100)))
        val vm = ScheduleDiagnosticsViewModel(repository)
        advanceUntilIdle()
        assertEquals(DashboardIssue.UNSUPPORTED, vm.uiState.value.issue)
        coVerify(exactly = 0) { repository.anomalies(any(), any(), any(), any(), any()) }
        vm.refresh()
        advanceUntilIdle()
        assertNull(vm.uiState.value.issue)
        assertEquals(first, vm.uiState.value.page)
    }
}
