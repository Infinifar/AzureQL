package com.autopanel.core.domain

import com.autopanel.core.model.DependencyRefresh
import com.autopanel.core.model.DependencyInfo

interface DependencyRepository {
    suspend fun startRefresh(type: String): Result<DependencyRefresh>
    suspend fun refreshStatus(id: String? = null): Result<DependencyRefresh?>

    /** Last full browsing snapshot for the active account, including when it needs a refresh. */
    suspend fun getCachedDependencies(): List<DependencyInfo>?

    /** Loads the full browsing list, reusing a fresh snapshot unless explicitly refreshed. */
    suspend fun loadDependencyList(forceRefresh: Boolean = false): Result<List<DependencyInfo>>

    suspend fun getDependencies(search: String = "", type: String = ""): Result<List<DependencyInfo>>
    suspend fun addDependency(name: String, type: String): Result<List<DependencyInfo>>
    suspend fun reinstallDependencies(ids: List<Int>): Result<List<DependencyInfo>>
    suspend fun deleteDependencies(ids: List<Int>): Result<List<DependencyInfo>>
    suspend fun getDependenceLog(id: Int): Result<String>
}
