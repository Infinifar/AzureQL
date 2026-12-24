package com.autopanel.core.domain

import com.autopanel.core.model.*

interface TaskRepository {
    suspend fun getCachedTasks(
        search: String = "",
        page: Int = 1,
        size: Int = 50,
        labels: Set<String> = emptySet()
    ): Pair<List<TaskInfo>, Int>?
    suspend fun getTasks(
        search: String = "",
        page: Int = 1,
        size: Int = 50,
        labels: Set<String> = emptySet()
    ): Result<Pair<List<TaskInfo>, Int>>
    suspend fun addTask(draft: TaskDraft): Result<Unit>
    suspend fun updateTask(draft: TaskDraft): Result<Unit>
    suspend fun deleteTasks(ids: List<Int>): Result<Unit>
    suspend fun runTasks(ids: List<Int>): Result<TaskSubmission>
    suspend fun previewSchedule(schedule: String): Result<SchedulePreview>
    suspend fun taskTriggers(id: Int, before: TriggerCursor? = null): Result<List<TaskTrigger>>
    suspend fun taskInstances(id: Int, before: Long? = null): Result<List<TaskInstance>>
    suspend fun taskDailyResults(id: Int): Result<List<TaskDailyResult>>
    suspend fun stopInstance(id: Int, instance: Long): Result<String>
    suspend fun stopTasks(ids: List<Int>): Result<Unit>
    suspend fun enableTasks(ids: List<Int>): Result<Unit>
    suspend fun disableTasks(ids: List<Int>): Result<Unit>
    suspend fun pinTasks(ids: List<Int>): Result<Unit>
    suspend fun unpinTasks(ids: List<Int>): Result<Unit>
    suspend fun getTask(id: Int): Result<TaskInfo>
    suspend fun getTaskLog(id: Int): Result<String>
    suspend fun getTaskLogChunk(
        id: Int,
        offset: Long? = null,
        limit: Int = 65_536,
        tail: Boolean = false,
        query: TaskLogQuery = TaskLogQuery()
    ): Result<TaskLogChunk>
}
