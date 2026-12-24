package com.autopanel.core.domain

import com.autopanel.core.model.AnomalyPage
import com.autopanel.core.model.DashboardOverview
import com.autopanel.core.model.DashboardRuntime
import com.autopanel.core.model.DashboardSystem
import com.autopanel.core.model.DashboardTrendItem
import com.autopanel.core.model.DashboardTopCountItem
import com.autopanel.core.model.DashboardTopTimeItem
import com.autopanel.core.model.DashboardTaskResultItem

enum class DashboardIssue { EXPIRED, UNAVAILABLE, ACCESS_DENIED, UNSUPPORTED, READ_FAILED }

class DashboardException(val issue: DashboardIssue) : Exception(issue.name)

interface DashboardRepository {
    suspend fun concurrency(): Int?
    suspend fun anomalies(source: String, kind: String, at: Long, page: Int, revision: String?): Result<AnomalyPage>

    suspend fun getCachedOverview(): DashboardOverview?
    suspend fun getCachedTrend(days: Int = 7): List<DashboardTrendItem>?
    suspend fun getCachedSystem(): DashboardSystem?
    suspend fun getCachedRuntime(): DashboardRuntime?
    suspend fun getCachedTopCount(): List<DashboardTopCountItem>?
    suspend fun getCachedTopTime(): List<DashboardTopTimeItem>?
    suspend fun getOverview(): Result<DashboardOverview>
    suspend fun getTrend(days: Int = 7): Result<List<DashboardTrendItem>>
    suspend fun getTopCount(): Result<List<DashboardTopCountItem>>
    suspend fun getTopTime(): Result<List<DashboardTopTimeItem>>
    suspend fun getSystem(): Result<DashboardSystem>
    suspend fun getRuntime(): Result<DashboardRuntime>
    suspend fun getTodaySuccesses(): Result<List<DashboardTaskResultItem>>
    suspend fun getTodayFailures(): Result<List<DashboardTaskResultItem>>
    suspend fun reloadSystem(): Result<Unit>
}
