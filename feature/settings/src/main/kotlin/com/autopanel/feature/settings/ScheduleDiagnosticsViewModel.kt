package com.autopanel.feature.settings

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.autopanel.core.domain.DashboardException
import com.autopanel.core.domain.DashboardIssue
import com.autopanel.core.domain.DashboardRepository
import com.autopanel.core.model.AnomalyPage
import com.autopanel.core.model.DashboardOverview
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

internal enum class ScheduleSource(val value: String) { PANEL("panel"), SYSTEM("system") }
internal enum class AnomalyKind(val value: String) { MISSING("missing"), SKIPPED("skipped"), UNCONFIRMED("unconfirmed") }

internal data class DiagnosticsState(
    val source: ScheduleSource = ScheduleSource.PANEL,
    val kind: AnomalyKind = AnomalyKind.MISSING,
    val overview: DashboardOverview? = null,
    val refreshAtElapsedMs: Long? = null,
    val concurrency: Int? = null,
    val page: AnomalyPage? = null,
    val issue: DashboardIssue? = null
)

@HiltViewModel
class ScheduleDiagnosticsViewModel @Inject constructor(
    private val repository: DashboardRepository
) : ViewModel() {
    private val state = MutableStateFlow(DiagnosticsState())
    internal val uiState = state.asStateFlow()
    private var request: Job? = null
    private var configRequest: Job? = null

    init { refresh() }

    internal fun refresh() {
        load(state.value.copy(overview = null, refreshAtElapsedMs = null, concurrency = null))
        // System configuration is optional for accounts with only dashboard read access.
        configRequest?.cancel()
        configRequest = viewModelScope.launch {
            val concurrency = repository.concurrency()
            ensureActive()
            state.update { it.copy(concurrency = concurrency) }
        }
    }

    internal fun selectSource(source: ScheduleSource) {
        if (source != state.value.source) load(state.value.copy(source = source))
    }

    internal fun selectKind(kind: AnomalyKind) {
        if (kind != state.value.kind) load(state.value.copy(kind = kind))
    }

    internal fun goToPage(number: Int) {
        val current = state.value
        val page = current.page ?: return
        if (number < 1 || number == page.page || (number - 1L) * page.pageSize >= page.total) return
        load(current, number, page.revision)
    }

    private fun load(selection: DiagnosticsState, number: Int = 1, revision: String? = null) {
        request?.cancel()
        state.value = selection.copy(page = null, issue = null)
        request = viewModelScope.launch {
            try {
                // Keep the server's time fixed across filters and pages. A new day needs a new revision.
                val result = try {
                    fetch(selection, number, revision)
                } catch (e: DashboardException) {
                    if (e.issue != DashboardIssue.EXPIRED) throw e
                    fetch(selection.copy(overview = null), 1, null)
                }
                ensureActive()
                state.update { it.copy(page = result) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                val issue = (e as? DashboardException)?.issue ?: DashboardIssue.READ_FAILED
                state.update { it.copy(issue = issue) }
            }
        }
    }

    private suspend fun fetch(selection: DiagnosticsState, number: Int, revision: String?): AnomalyPage {
        val overview = selection.overview ?: repository.getOverview().getOrThrow()
        currentCoroutineContext().ensureActive()
        val at = overview.serverNow?.takeIf { it > 0 } ?: throw DashboardException(DashboardIssue.UNSUPPORTED)
        if (selection.overview == null) {
            val deadline = overview.nextAuditRefresh { SystemClock.elapsedRealtime() }
            state.update { it.copy(overview = overview, refreshAtElapsedMs = deadline) }
        }
        return repository.anomalies(selection.source.value, selection.kind.value, at, number, revision).getOrThrow()
    }
}

// QingLong audits through serverNow - 5s. Let the first complete window open after panel midnight.
internal fun DashboardOverview.nextAuditRefresh(elapsedMs: () -> Long): Long? {
    val now = serverNow ?: return null
    val expiry = expiresAt ?: return null
    if (now <= 0 || expiry <= now) return null
    val remaining = expiry - now
    if (remaining > 48 * 60 * 60 * 1_000L) return null
    return elapsedMs() + remaining + 6_000L
}
