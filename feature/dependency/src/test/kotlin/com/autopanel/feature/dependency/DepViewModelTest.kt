package com.autopanel.feature.dependency

import com.autopanel.core.domain.DependencyRepository
import com.autopanel.core.model.DependencyInfo
import com.autopanel.core.model.DependencyStatus
import com.autopanel.core.model.DependencyType
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DepViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val repository = mockk<DependencyRepository>()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        coEvery { repository.getCachedDependencies() } returns null
        coEvery { repository.loadDependencyList(any()) } returns Result.success(emptyList())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test fun statusFailureOffersReadOnlyRetryBeforeAnotherCheck() = runTest(dispatcher) {
        coEvery { repository.refreshStatus(null) } returnsMany listOf(
            Result.failure(IllegalStateException("offline")), Result.success(null)
        )
        val vm = DepViewModel(repository)
        vm.checkInstalled()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.refreshStatusUnknown)
        vm.checkInstalled()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.refreshStatusUnknown)
        coVerify(exactly = 0) { repository.startRefresh(any()) }
    }

    @Test fun reopeningResumesOneCheckAndRefreshesOnce() = runTest(dispatcher) {
        val active = com.autopanel.core.model.DependencyRefresh("job", "python3", "running")
        coEvery { repository.refreshStatus(null) } returns Result.success(active)
        coEvery { repository.refreshStatus("job") } returns Result.success(active.copy(state = "completed"))
        val vm = DepViewModel(repository)
        vm.checkInstalled()
        vm.checkInstalled("nodejs")
        runCurrent()
        assertEquals("python3", vm.uiState.value.checkingType)
        advanceUntilIdle()
        assertNull(vm.uiState.value.checkingType)
        coVerify(exactly = 0) { repository.startRefresh(any()) }
        coVerify(exactly = 1) { repository.loadDependencyList(true) }
    }

    @Test
    fun `name and type filters reuse the loaded list without new server queries`() = runTest(dispatcher) {
        val node = DependencyInfo(id = 1, name = "request", type = 0)
        val python = DependencyInfo(id = 2, name = "requests", type = 1)
        val otherPython = DependencyInfo(id = 3, name = "numpy", type = 1)
        coEvery { repository.loadDependencyList(any()) } returns Result.success(listOf(node, python, otherPython))
        val viewModel = DepViewModel(repository)
        advanceUntilIdle()

        viewModel.onSearch("REQUEST")
        viewModel.setTypeFilter(DependencyType.PYTHON)
        advanceUntilIdle()

        assertEquals(listOf(python), viewModel.uiState.value.deps)
        coVerify(exactly = 1) { repository.loadDependencyList(any()) }
    }

    @Test
    fun `cached list stays visible during revalidation and pull to refresh`() = runTest(dispatcher) {
        val cached = listOf(DependencyInfo(id = 1, name = "cached"))
        val updated = listOf(DependencyInfo(id = 2, name = "updated"))
        val initialResponse = CompletableDeferred<Result<List<DependencyInfo>>>()
        val pullResponse = CompletableDeferred<Result<List<DependencyInfo>>>()
        coEvery { repository.getCachedDependencies() } returns cached
        coEvery { repository.loadDependencyList(false) } coAnswers { initialResponse.await() }
        coEvery { repository.loadDependencyList(true) } coAnswers { pullResponse.await() }

        val viewModel = DepViewModel(repository)
        runCurrent()
        assertEquals(cached, viewModel.uiState.value.deps)
        assertFalse(viewModel.uiState.value.isLoading)

        initialResponse.complete(Result.failure(IllegalStateException("Unavailable")))
        runCurrent()
        assertEquals(cached, viewModel.uiState.value.deps)

        viewModel.refresh()
        runCurrent()
        assertEquals(cached, viewModel.uiState.value.deps)
        assertTrue(viewModel.uiState.value.isRefreshing)
        pullResponse.complete(Result.success(updated))
        advanceUntilIdle()
        assertEquals(updated, viewModel.uiState.value.deps)
        assertFalse(viewModel.uiState.value.isRefreshing)
    }

    @Test
    fun `confirmed item reinstall submits only selected dependency`() = runTest(dispatcher) {
        val dependency = DependencyInfo(id = 42, name = "axios")
        coEvery { repository.reinstallDependencies(listOf(42)) } returns Result.success(
            listOf(dependency.copy(status = DependencyStatus.QUEUED))
        )
        val viewModel = DepViewModel(repository)
        advanceUntilIdle()

        viewModel.requestReinstall(dependency)
        assertEquals(dependency, viewModel.uiState.value.confirmReinstall)
        viewModel.confirmReinstall()
        advanceUntilIdle()

        coVerify(exactly = 1) { repository.reinstallDependencies(listOf(42)) }
        assertNull(viewModel.uiState.value.confirmReinstall)
        assertEquals(DepEvent.Message("axios重装任务已提交"), viewModel.events.first())
    }

    @Test
    fun `confirmed long press delete removes only selected dependency`() = runTest(dispatcher) {
        val dependency = DependencyInfo(id = 7, name = "requests")
        coEvery { repository.deleteDependencies(listOf(7)) } returns Result.success(listOf(dependency))
        val viewModel = DepViewModel(repository)
        advanceUntilIdle()

        viewModel.requestDelete(dependency)
        assertEquals(dependency, viewModel.uiState.value.confirmDelete)
        viewModel.confirmDelete()
        advanceUntilIdle()

        coVerify(exactly = 1) { repository.deleteDependencies(listOf(7)) }
        assertNull(viewModel.uiState.value.confirmDelete)
        assertEquals(DepEvent.Message("requests删除任务已提交"), viewModel.events.first())
    }

    @Test
    fun `reinstall polling keeps queued active and stops at installed terminal state`() = runTest(dispatcher) {
        val installedBefore = DependencyInfo(id = 42, name = "axios", status = DependencyStatus.INSTALLED)
        val queued = installedBefore.copy(status = DependencyStatus.QUEUED)
        val installing = queued.copy(status = DependencyStatus.INSTALLING)
        val installed = queued.copy(status = DependencyStatus.INSTALLED)
        coEvery { repository.loadDependencyList(any()) } returnsMany listOf(
            Result.success(listOf(installedBefore)),
            Result.success(listOf(installing)),
            Result.success(listOf(installed))
        )
        coEvery { repository.reinstallDependencies(listOf(42)) } returns Result.success(listOf(queued))
        val viewModel = DepViewModel(repository)
        advanceUntilIdle()

        viewModel.requestReinstall(installedBefore)
        viewModel.confirmReinstall()
        advanceUntilIdle()

        assertEquals(DependencyStatus.INSTALLED, viewModel.uiState.value.deps.single().status)
        assertFalse(viewModel.uiState.value.isMutating)
        coVerify(exactly = 1) { repository.reinstallDependencies(listOf(42)) }
    }

    @Test
    fun `reinstall polling stops only after server reports install failure`() = runTest(dispatcher) {
        val installedBefore = DependencyInfo(id = 43, name = "broken", status = DependencyStatus.INSTALLED)
        val queued = installedBefore.copy(status = DependencyStatus.QUEUED)
        val installing = queued.copy(status = DependencyStatus.INSTALLING)
        val failed = queued.copy(status = DependencyStatus.INSTALL_FAILED)
        coEvery { repository.loadDependencyList(any()) } returnsMany listOf(
            Result.success(listOf(installedBefore)),
            Result.success(listOf(installing)),
            Result.success(listOf(failed))
        )
        coEvery { repository.reinstallDependencies(listOf(43)) } returns Result.success(listOf(queued))
        val viewModel = DepViewModel(repository)
        advanceUntilIdle()

        viewModel.requestReinstall(installedBefore)
        viewModel.confirmReinstall()
        advanceUntilIdle()

        assertEquals(DependencyStatus.INSTALL_FAILED, viewModel.uiState.value.deps.single().status)
        coVerify(exactly = 3) { repository.loadDependencyList(any()) }
    }

    @Test
    fun `delete polling preserves server delete failure as terminal state`() = runTest(dispatcher) {
        val installed = DependencyInfo(id = 44, name = "undeletable", status = DependencyStatus.INSTALLED)
        val deleting = installed.copy(status = DependencyStatus.UNINSTALLING)
        val failed = installed.copy(status = DependencyStatus.UNINSTALL_FAILED)
        coEvery { repository.loadDependencyList(any()) } returnsMany listOf(
            Result.success(listOf(installed)),
            Result.success(listOf(deleting)),
            Result.success(listOf(failed))
        )
        coEvery { repository.deleteDependencies(listOf(44)) } returns Result.success(listOf(deleting))
        val viewModel = DepViewModel(repository)
        advanceUntilIdle()

        viewModel.requestDelete(installed)
        viewModel.confirmDelete()
        advanceUntilIdle()

        assertEquals(DependencyStatus.UNINSTALL_FAILED, viewModel.uiState.value.deps.single().status)
        coVerify(exactly = 3) { repository.loadDependencyList(any()) }
    }

    @Test
    fun `mutation gate prevents a second item request while first call is running`() = runTest(dispatcher) {
        val first = DependencyInfo(id = 1, name = "first")
        val second = DependencyInfo(id = 2, name = "second")
        val gate = CompletableDeferred<Unit>()
        coEvery { repository.reinstallDependencies(listOf(1)) } coAnswers {
            gate.await()
            Result.success(listOf(first.copy(status = DependencyStatus.QUEUED)))
        }
        val viewModel = DepViewModel(repository)
        advanceUntilIdle()

        viewModel.requestReinstall(first)
        viewModel.confirmReinstall()
        runCurrent()
        assertTrue(viewModel.uiState.value.isMutating)

        viewModel.requestDelete(second)
        assertNull(viewModel.uiState.value.confirmDelete)

        gate.complete(Unit)
        advanceUntilIdle()
        coVerify(exactly = 0) { repository.deleteDependencies(listOf(2)) }
    }

    @Test
    fun `failed reinstall clears mutation gate and reports failure without polling`() = runTest(dispatcher) {
        val dependency = DependencyInfo(id = 9, name = "broken")
        coEvery { repository.reinstallDependencies(listOf(9)) } returns
            Result.failure(IllegalStateException("queue rejected"))
        val viewModel = DepViewModel(repository)
        advanceUntilIdle()

        viewModel.requestReinstall(dependency)
        viewModel.confirmReinstall()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isMutating)
        assertEquals(DepEvent.Message("重新安装失败: queue rejected"), viewModel.events.first())
        coVerify(exactly = 1) { repository.loadDependencyList(any()) }
    }

    @Test
    fun `queued dependency rejects repeat item operations`() = runTest(dispatcher) {
        val queued = DependencyInfo(id = 11, name = "queued", status = DependencyStatus.QUEUED)
        coEvery { repository.loadDependencyList(any()) } returns Result.success(listOf(queued))
        val viewModel = DepViewModel(repository)
        advanceUntilIdle()

        viewModel.requestReinstall(queued)
        viewModel.requestDelete(queued)

        assertNull(viewModel.uiState.value.confirmReinstall)
        assertNull(viewModel.uiState.value.confirmDelete)
        coVerify(exactly = 0) { repository.reinstallDependencies(any()) }
        coVerify(exactly = 0) { repository.deleteDependencies(any()) }
    }

    @Test
    fun `add dependency gate prevents duplicate submit while first call is running`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val added = DependencyInfo(id = 50, name = "axios", status = DependencyStatus.QUEUED)
        coEvery { repository.addDependency("axios", "nodejs") } coAnswers {
            gate.await()
            Result.success(listOf(added))
        }
        val viewModel = DepViewModel(repository)
        advanceUntilIdle()

        viewModel.showAddDialog()
        viewModel.onEditNameChanged("axios")
        viewModel.addDependency()
        runCurrent()
        assertTrue(viewModel.uiState.value.isMutating)

        viewModel.addDependency()
        gate.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { repository.addDependency("axios", "nodejs") }
        assertFalse(viewModel.uiState.value.isMutating)
    }

    @Test
    fun `batch operation excludes dependencies that are already active`() = runTest(dispatcher) {
        val queued = DependencyInfo(id = 11, name = "queued", status = DependencyStatus.QUEUED)
        val installed = DependencyInfo(id = 12, name = "installed", status = DependencyStatus.INSTALLED)
        coEvery { repository.loadDependencyList(any()) } returns Result.success(listOf(queued, installed))
        coEvery { repository.reinstallDependencies(listOf(12)) } returns Result.success(
            listOf(installed.copy(status = DependencyStatus.QUEUED))
        )
        val viewModel = DepViewModel(repository)
        advanceUntilIdle()

        viewModel.batchReinstall(listOf(11, 12))
        advanceUntilIdle()

        coVerify(exactly = 1) { repository.reinstallDependencies(listOf(12)) }
        coVerify(exactly = 0) { repository.reinstallDependencies(listOf(11, 12)) }
    }

    @Test
    fun `batch reinstall gate prevents duplicate submit while first call is running`() = runTest(dispatcher) {
        val first = DependencyInfo(id = 1, name = "first", status = DependencyStatus.INSTALLED)
        val second = DependencyInfo(id = 2, name = "second", status = DependencyStatus.INSTALLED)
        val gate = CompletableDeferred<Unit>()
        coEvery { repository.reinstallDependencies(listOf(1, 2)) } coAnswers {
            gate.await()
            Result.success(listOf(first.copy(status = DependencyStatus.QUEUED), second.copy(status = DependencyStatus.QUEUED)))
        }
        val viewModel = DepViewModel(repository)
        advanceUntilIdle()

        viewModel.batchReinstall(listOf(1, 2))
        runCurrent()
        assertTrue(viewModel.uiState.value.isMutating)
        viewModel.batchReinstall(listOf(1, 2))

        gate.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { repository.reinstallDependencies(listOf(1, 2)) }
        assertFalse(viewModel.uiState.value.isMutating)
    }

    @Test
    fun `batch delete gate prevents duplicate submit while first call is running`() = runTest(dispatcher) {
        val first = DependencyInfo(id = 3, name = "first", status = DependencyStatus.INSTALLED)
        val second = DependencyInfo(id = 4, name = "second", status = DependencyStatus.INSTALLED)
        val gate = CompletableDeferred<Unit>()
        coEvery { repository.deleteDependencies(listOf(3, 4)) } coAnswers {
            gate.await()
            Result.success(listOf(first.copy(status = DependencyStatus.UNINSTALLING), second.copy(status = DependencyStatus.UNINSTALLING)))
        }
        val viewModel = DepViewModel(repository)
        advanceUntilIdle()

        viewModel.batchDelete(listOf(3, 4))
        runCurrent()
        assertTrue(viewModel.uiState.value.isMutating)
        viewModel.batchDelete(listOf(3, 4))

        gate.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { repository.deleteDependencies(listOf(3, 4)) }
        assertFalse(viewModel.uiState.value.isMutating)
    }
}
