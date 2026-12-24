package com.autopanel.core.data.repository

import com.autopanel.core.data.cache.ResponseCache
import com.autopanel.core.data.remote.AutoPanelApiService
import com.autopanel.core.data.remote.LocalNetworkPermissionException
import com.autopanel.core.domain.TaskRepository
import com.autopanel.core.model.ApiResponse
import com.autopanel.core.model.TaskCreateRequest
import com.autopanel.core.model.TaskDraft
import com.autopanel.core.model.TaskInfo
import com.autopanel.core.model.TaskListData
import com.autopanel.core.model.TaskLogChunk
import com.autopanel.core.model.TaskLogQuery
import com.autopanel.core.model.TaskSubmission
import com.autopanel.core.model.TaskUpdateRequest
import com.autopanel.core.model.TriggerCursor
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import retrofit2.HttpException

@Singleton
class TaskRepositoryImpl @Inject constructor(
    private val apiProvider: Provider<AutoPanelApiService>,
    private val responseCache: ResponseCache
) : TaskRepository {

    private val api: AutoPanelApiService
        get() = apiProvider.get()

    override suspend fun getCachedTasks(
        search: String,
        page: Int,
        size: Int,
        labels: Set<String>
    ): Pair<List<TaskInfo>, Int>? {
        val cached = responseCache.read(
            ResponseCache.taskPageKey(search, page, size, labels),
            TaskListData.serializer()
        ) ?: return null
        return cached.data.orEmpty() to (cached.total ?: 0)
    }

    override suspend fun getTasks(
        search: String,
        page: Int,
        size: Int,
        labels: Set<String>
    ): Result<Pair<List<TaskInfo>, Int>> {
        return try {
            val res = api.getTasks(search, page, size, labels.toQingLongViewQuery())
            if (res.code == 200) {
                val listData = res.data
                if (listData != null) {
                    responseCache.write(
                        ResponseCache.taskPageKey(search, page, size, labels),
                        TaskListData.serializer(),
                        listData
                    )
                    Result.success(Pair(listData.data.orEmpty(), listData.total ?: 0))
                } else {
                    Result.success(Pair(emptyList(), 0))
                }
            } else {
                Result.failure(Exception(res.message ?: "获取任务列表失败"))
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
    }

    override suspend fun addTask(draft: TaskDraft): Result<Unit> {
        return try {
            val res = api.addTask(draft.toCreateRequest())
            if (res.code == 200) {
                responseCache.invalidate(ResponseCache.TASKS_PREFIX)
                Result.success(Unit)
            }
            else Result.failure(Exception(res.message ?: "添加任务失败"))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(taskSaveFailure(e))
        }
    }

    override suspend fun updateTask(draft: TaskDraft): Result<Unit> {
        return try {
            val res = api.updateTask(draft.toUpdateRequest())
            if (res.code == 200) {
                responseCache.invalidate(ResponseCache.TASKS_PREFIX)
                Result.success(Unit)
            }
            else Result.failure(Exception(res.message ?: "更新任务失败"))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(taskSaveFailure(e))
        }
    }

    override suspend fun deleteTasks(ids: List<Int>) = apiCall { api.deleteTasks(ids) }
    override suspend fun runTasks(ids: List<Int>): Result<TaskSubmission> = try {
        val response = api.runTasks(ids.distinct())
        if (response.code == 200) Result.success(TaskSubmission(ids, response.data.orEmpty()))
        else Result.failure(Exception(response.message ?: "提交任务失败"))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Only an ambiguous response should prompt the user to check history before retrying.
        when (e) {
            is LocalNetworkPermissionException, is ConnectException, is UnknownHostException,
            is SSLHandshakeException, is SSLPeerUnverifiedException -> Result.failure(e)
            is IOException, is SerializationException -> Result.success(TaskSubmission(ids, emptyList()))
            else -> Result.failure(e)
        }
    } finally {
        responseCache.invalidate(ResponseCache.TASKS_PREFIX)
    }
    override suspend fun previewSchedule(schedule: String) = read { api.previewSchedule(schedule) }

    override suspend fun taskTriggers(id: Int, before: TriggerCursor?) =
        read { api.taskTriggers(id, before?.observedAt, before?.id) }

    override suspend fun taskInstances(id: Int, before: Long?) = read { api.taskInstances(id, before) }

    override suspend fun taskDailyResults(id: Int) = read { api.taskDailyResults(id) }

    override suspend fun stopInstance(id: Int, instance: Long): Result<String> =
        read { api.stopInstance(id, instance) }.map { data ->
            responseCache.invalidate(ResponseCache.TASKS_PREFIX)
            (data["outcome"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        }

    private suspend fun <T : Any> read(call: suspend () -> ApiResponse<T>): Result<T> = try {
        val response = call()
        val data = response.data
        if (response.code == 200 && data != null) Result.success(data)
        else Result.failure(Exception(response.message ?: "操作失败"))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    override suspend fun stopTasks(ids: List<Int>) = apiCall { api.stopTasks(ids) }
    override suspend fun enableTasks(ids: List<Int>) = apiCall { api.enableTasks(ids) }
    override suspend fun disableTasks(ids: List<Int>) = apiCall { api.disableTasks(ids) }
    override suspend fun pinTasks(ids: List<Int>) = apiCall { api.pinTasks(ids) }
    override suspend fun unpinTasks(ids: List<Int>) = apiCall { api.unpinTasks(ids) }

    override suspend fun getTask(id: Int): Result<TaskInfo> {
        return try {
            val res = api.getTaskDetail(id)
            val data = res.data
            if (res.code == 200 && data != null) {
                Result.success(data)
            } else {
                Result.failure(Exception(res.message ?: "获取任务详情失败"))
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
    }

    override suspend fun getTaskLog(id: Int): Result<String> {
        return try {
            val res = api.getTaskLog(id)
            if (res.code == 200) {
                Result.success(res.data ?: "")
            } else {
                Result.failure(Exception(res.message ?: "加载日志失败"))
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
    }

    override suspend fun getTaskLogChunk(
        id: Int,
        offset: Long?,
        limit: Int,
        tail: Boolean,
        query: TaskLogQuery
    ): Result<TaskLogChunk> {
        return try {
            val response = api.getTaskLogChunk(
                id = id,
                offset = offset,
                limit = limit.coerceIn(1, 1024 * 1024),
                tail = tail,
                triggerId = query.triggerId,
                instanceId = query.instanceId,
                previousPath = query.previousPath,
                cursor = query.cursor
            )
            if (response.code == 200) {
                val content = response.content.ifEmpty { response.data }
                Result.success(
                    TaskLogChunk(
                        content = content,
                        offset = response.offset,
                        nextOffset = response.nextOffset,
                        total = response.total,
                        truncated = response.truncated,
                        logPath = response.logPath,
                        triggerId = response.triggerId,
                        cursor = response.cursor,
                        reset = response.reset,
                        logStatus = (response.logStatus as? JsonPrimitive)?.contentOrNull
                    )
                )
            } else {
                Result.failure(Exception(response.message ?: "加载日志失败"))
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
    }

    private suspend fun apiCall(call: suspend () -> com.autopanel.core.model.ApiResponse<Unit>): Result<Unit> {
        return try {
            val res = call()
            if (res.code == 200) {
                responseCache.invalidate(ResponseCache.TASKS_PREFIX)
                Result.success(Unit)
            }
            else Result.failure(Exception(res.message ?: "操作失败"))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
    }
}

private fun taskSaveFailure(error: Exception): Exception {
    if (error !is HttpException || error.code() != 400) return error
    val keys = runCatching {
        val raw = error.response()?.errorBody()?.use { body ->
            val source = body.source()
            source.request(8193)
            source.buffer.clone().readUtf8(minOf(source.buffer.size, 8192L))
        }.orEmpty()
        val root = Json.parseToJsonElement(raw) as? JsonObject
        val validation = root?.get("validation") as? JsonObject
        val body = validation?.get("body") as? JsonObject
        (body?.get("keys") as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    }.getOrDefault(emptyList())
    return when {
        keys.any { it == "extra_schedules" || it.startsWith("extra_schedules.") || it.startsWith("extra_schedules[") } ->
            Exception("附加定时规则未通过服务端校验，请检查规则格式")
        keys.any { it == "schedule" } -> Exception("定时规则未通过服务端校验，请检查规则格式")
        else -> error
    }
}

private fun Set<String>.toQingLongViewQuery(): String? {
    val normalized = map(String::trim).filter(String::isNotEmpty).distinct().sorted()
    if (normalized.isEmpty()) return null
    return buildJsonObject {
        put("filterRelation", "and")
        putJsonArray("filters") {
            normalized.forEach { label ->
                addJsonObject {
                    put("property", "labels")
                    put("value", label)
                    put("operation", "Reg")
                }
            }
        }
    }.toString()
}

private fun TaskDraft.toCreateRequest() = TaskCreateRequest(
    name = name,
    command = command,
    schedule = scheduleType.toSchedule(schedule),
    labels = labels,
    extraSchedules = extraSchedules,
    taskBefore = taskBefore,
    taskAfter = taskAfter,
    logName = logName,
    allowMultipleInstances = if (allowMultipleInstances) 1 else 0,
    workDir = workDir,
    skipIfPending = skipIfPending,
    maxQueueWait = maxQueueWait,
    catchupSeconds = catchupSeconds
)

private fun TaskDraft.toUpdateRequest() = TaskUpdateRequest(
    id = requireNotNull(id) { "任务 ID 不能为空" },
    name = name,
    command = command,
    schedule = scheduleType.toSchedule(schedule),
    labels = labels,
    extraSchedules = extraSchedules,
    taskBefore = taskBefore,
    taskAfter = taskAfter,
    logName = logName,
    allowMultipleInstances = if (allowMultipleInstances) 1 else 0,
    workDir = workDir,
    skipIfPending = skipIfPending,
    maxQueueWait = maxQueueWait,
    catchupSeconds = catchupSeconds
)
