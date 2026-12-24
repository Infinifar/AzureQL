package com.autopanel.core.data.repository

import android.os.SystemClock
import com.autopanel.core.data.remote.AutoPanelApiService
import com.autopanel.core.data.session.AuthMode
import com.autopanel.core.data.session.SessionManager
import com.autopanel.core.data.session.SessionSnapshot
import com.autopanel.core.domain.DependencyRepository
import com.autopanel.core.model.ApiResponse
import com.autopanel.core.model.DependencyCreateRequest
import com.autopanel.core.model.DependencyRefresh
import retrofit2.HttpException
import com.autopanel.core.model.DependencyInfo
import com.autopanel.core.model.DependencyStatus
import com.autopanel.core.model.DependencyType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

@Singleton
class DependencyRepositoryImpl internal constructor(
    private val apiProvider: Provider<AutoPanelApiService>,
    private val sessionManager: SessionManager,
    private val listRequestScope: CoroutineScope,
    private val elapsedRealtime: () -> Long
) : DependencyRepository {

    @Inject constructor(apiProvider: Provider<AutoPanelApiService>, sessionManager: SessionManager) : this(
        apiProvider,
        sessionManager,
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
        SystemClock::elapsedRealtime
    )

    private val api: AutoPanelApiService
        get() = apiProvider.get()

    private val listLock = Any()
    private var listAccount: ListAccount? = null
    private var listGeneration = 0L
    private var snapshot: ListSnapshot? = null
    private var inFlight: Deferred<Result<List<DependencyInfo>>>? = null

    override suspend fun getCachedDependencies(): List<DependencyInfo>? = synchronized(listLock) {
        updateListAccount()
        snapshot?.rows
    }

    override suspend fun loadDependencyList(forceRefresh: Boolean): Result<List<DependencyInfo>> {
        try {
            sessionManager.getSession()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }
        val request = synchronized(listLock) {
            val account = updateListAccount()
                ?: return Result.failure(IllegalStateException("请先登录"))
            if (!forceRefresh) {
                snapshot?.let { cached ->
                    if (elapsedRealtime() < cached.expiresAtMillis) {
                        return Result.success(cached.rows)
                    }
                }
            }
            inFlight ?: startListRequest(account, listGeneration).also { inFlight = it }
        }
        return request.await()
    }

    private fun startListRequest(account: ListAccount, generation: Long) =
        listRequestScope.async(start = CoroutineStart.LAZY) {
            try {
                if (sessionManager.currentSession.listAccount() != account) return@async accountChanged()
                val result = getDependencies().map { rows ->
                    rows.map { dependency ->
                        if (dependency.log == null) dependency else dependency.copy(log = null)
                    }
                }
                val refreshed = result.getOrNull()?.let { rows ->
                    val hasPendingOperation = rows.any {
                        when (it.status) {
                            DependencyStatus.QUEUED, DependencyStatus.INSTALLING, DependencyStatus.UNINSTALLING -> true
                            else -> false
                        }
                    }
                    val ttl = if (hasPendingOperation) ACTIVE_LIST_TTL_MILLIS else LIST_TTL_MILLIS
                    ListSnapshot(rows, elapsedRealtime() + ttl)
                }
                synchronized(listLock) {
                    if (sessionManager.currentSession.listAccount() != account || listAccount != account) {
                        return@synchronized accountChanged()
                    }
                    if (listGeneration == generation && refreshed != null) snapshot = refreshed
                    result
                }
            } finally {
                synchronized(listLock) {
                    if (listGeneration == generation) inFlight = null
                }
            }
        }

    // Retain the id while the screen is closed. A short job can finish between visits.
    private var pendingRefresh: String? = null

    override suspend fun startRefresh(type: String): Result<DependencyRefresh> = refreshRequest(starting = true) {
        require(type == DependencyType.NODEJS || type == DependencyType.PYTHON)
        try {
            api.startDependencyRefresh(mapOf("type" to type))
        } catch (e: HttpException) {
            if (e.code() != 409) throw e
            val existing = api.activeDependencyRefresh()
            existing.copy(data = existing.data?.copy(resumed = true))
        }
    }.mapCatching { checkNotNull(it) { "复查任务已结束，请刷新列表" } }

    override suspend fun refreshStatus(id: String?): Result<DependencyRefresh?> = refreshRequest(requestedId = id) { pending ->
        val target = id ?: pending
        if (target == null) api.activeDependencyRefresh()
        else try {
            api.dependencyRefresh(target)
        } catch (e: HttpException) {
            if (e.code() != 404) throw e
            api.activeDependencyRefresh()
        }
    }

    private suspend fun refreshRequest(
        requestedId: String? = null,
        starting: Boolean = false,
        request: suspend (String?) -> ApiResponse<DependencyRefresh>
    ): Result<DependencyRefresh?> {
        return try {
            sessionManager.getSession()
            val (account, pending) = synchronized(listLock) { updateListAccount() to pendingRefresh }
            checkNotNull(account) { "请先登录" }
            val response = request(pending)
            check(response.code == 200) { response.message ?: "复查失败" }
            val job = response.data
            synchronized(listLock) {
                check(account == updateListAccount()) { "已切换账户，请重试" }
                if (job != null || pending != null) {
                    // A late poll for an older job must not replace a newly accepted check.
                    val trackingCurrent = (requestedId == null || requestedId == pending) && pendingRefresh == pending
                    if (starting || trackingCurrent || pendingRefresh == job?.id) {
                        pendingRefresh = job?.takeIf { it.running }?.id
                    }
                    if (job?.running != true) invalidateList()
                }
            }
            Result.success(job)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun updateListAccount(): ListAccount? {
        val account = sessionManager.currentSession.listAccount()
        if (listAccount != account) {
            listAccount = account
            pendingRefresh = null
            invalidateList()
        }
        return account
    }

    private fun invalidateList() {
        listGeneration++
        snapshot = null
        inFlight = null
    }

    private fun SessionSnapshot.listAccount(): ListAccount? {
        val server = host ?: return null
        if (token == null) return null
        return ListAccount(server, username, authMode, connectionRevision)
    }

    private fun accountChanged(): Result<List<DependencyInfo>> =
        Result.failure(IllegalStateException("已切换账户，请重试"))

    override suspend fun getDependencies(search: String, type: String): Result<List<DependencyInfo>> {
        return try {
            val res = api.getDependencies(search, type)
            if (res.code == 200) Result.success(res.data.orEmpty())
            else Result.failure(Exception(res.message ?: "获取依赖列表失败"))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
    }

    override suspend fun addDependency(name: String, type: String) = dependencyMutationCall("新建依赖失败") {
        api.addDependencies(listOf(DependencyCreateRequest(name, DependencyType.toCode(type))))
    }

    override suspend fun reinstallDependencies(ids: List<Int>) = dependencyMutationCall {
        api.reinstallDependencies(ids)
    }

    override suspend fun deleteDependencies(ids: List<Int>) = dependencyMutationCall {
        api.deleteDependencies(ids)
    }

    override suspend fun getDependenceLog(id: Int): Result<String> {
        return try {
            val res = api.getDependenceLog(id)
            if (res.code == 200) {
                val logEntry = res.data
                if (logEntry != null) {
                    Result.success(logEntry.log?.joinToString("\n").orEmpty())
                } else {
                    Result.success("")
                }
            } else {
                Result.failure(Exception(res.message ?: "获取日志失败"))
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
    }

    private suspend fun dependencyMutationCall(
        fallbackMessage: String = "操作失败",
        call: suspend () -> ApiResponse<List<DependencyInfo>>
    ): Result<List<DependencyInfo>> {
        val account = sessionManager.currentSession.listAccount()
        return try {
            val res = call()
            if (res.code == 200) {
                synchronized(listLock) {
                    if (account != null && listAccount == account) invalidateList()
                }
                Result.success(res.data.orEmpty())
            } else {
                Result.failure(Exception(res.message ?: fallbackMessage))
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
    }

    private data class ListAccount(
        val host: String,
        val username: String?,
        val authMode: AuthMode,
        val connectionRevision: Long
    )

    private data class ListSnapshot(val rows: List<DependencyInfo>, val expiresAtMillis: Long)

    private companion object {
        const val LIST_TTL_MILLIS = 120_000L
        const val ACTIVE_LIST_TTL_MILLIS = 5_000L
    }
}
