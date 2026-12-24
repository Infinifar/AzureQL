package com.autopanel.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder

/** 任务状态码 */
object TaskStatus {
    const val RUNNING = 0
    const val QUEUED = 1      // UI code, distinct from the server value (3)
    const val IDLE = 2
    const val DISABLED = 3
    const val UNKNOWN = 4
}

/**
 * 定时任务（青龙 v2.23.0，主键为数字 id）
 */
@Serializable
data class TaskInfo(
    val id: Int? = null,
    val name: String? = null,
    val command: String? = null,
    val schedule: String? = null,
    val status: Double? = null,   // QingLong wire values: running 0, idle 1, disabled 2, queued 3
    val pid: Int? = null,
    @SerialName("isDisabled") val isDisabled: Int? = null,
    @SerialName("isSystem") val isSystem: Int? = null,
    @SerialName("isPinned") val isPinned: Int? = null,
    val labels: List<String>? = null,
    @SerialName("last_running_time") val lastRunningTime: Long? = null,
    @SerialName("last_execution_time") val lastExecutionTime: Long? = null,
    @SerialName("sub_id") val subId: Int? = null,
    @SerialName("log_path") val logPath: String? = null,
    @SerialName("log_name") val logName: String? = null,
    @SerialName("extra_schedules") val extraSchedules: List<TaskExtraSchedule>? = null,
    @SerialName("task_before") val taskBefore: String? = null,
    @SerialName("task_after") val taskAfter: String? = null,
    @SerialName("allow_multiple_instances") val allowMultipleInstances: Int? = null,
    val nextRunTime: Long? = null,
    @SerialName("skip_if_pending") val skipIfPending: Boolean = false,
    @SerialName("max_queue_wait") val maxQueueWait: Int = 0,
    @SerialName("catchup_seconds") val catchupSeconds: Int = 0,
    @SerialName("work_dir") val workDir: String? = null,
    @SerialName("createdAt") val createdAt: String? = null,
    @SerialName("updatedAt") val updatedAt: String? = null
) {
    val statusCode: Int
        get() = when {
            isDisabled == 1 || status == 2.0 -> TaskStatus.DISABLED
            status == 0.0 -> TaskStatus.RUNNING
            status == 3.0 || status == 0.5 -> TaskStatus.QUEUED
            else -> TaskStatus.IDLE
        }

    val statusText: String
        get() = when (statusCode) {
            TaskStatus.RUNNING -> "运行中"
            TaskStatus.QUEUED -> "队列中"
            TaskStatus.DISABLED -> "已禁用"
            else -> "空闲中"
        }

    val pinned: Boolean get() = isPinned == 1
}

/** 青龙 v2.23.0 分页任务列表响应。 */
@Serializable
data class TaskListData(
    val data: List<TaskInfo>? = null,
    val total: Int? = null
)

/** Response returned by QingLong's incremental task log endpoint. */
@Serializable
data class TaskLogResponse(
    val code: Int = 0,
    val message: String? = null,
    val data: String = "",
    val content: String = "",
    @SerialName("logStatus") val logStatus: JsonElement? = null,
    val offset: Long = 0,
    @SerialName("nextOffset") val nextOffset: Long = 0,
    val total: Long = 0,
    val truncated: Boolean = false,
    val triggerId: String? = null,
    val logPath: String? = null,
    val cursor: String? = null,
    val reset: Boolean = false
)

/** A bounded or incremental task-log payload with the server cursor preserved. */
data class TaskLogChunk(
    val content: String,
    val offset: Long,
    val nextOffset: Long,
    val total: Long,
    val truncated: Boolean,
    val logStatus: String? = null,
    val triggerId: String? = null,
    val logPath: String? = null,
    val cursor: String? = null,
    val reset: Boolean = false
)

@Serializable(with = TaskExtraScheduleSerializer::class)
data class TaskExtraSchedule(
    val schedule: String,
    val extraFields: JsonObject = JsonObject(emptyMap())
)

object TaskExtraScheduleSerializer : KSerializer<TaskExtraSchedule> {
    override val descriptor: SerialDescriptor = JsonObject.serializer().descriptor

    override fun deserialize(decoder: Decoder): TaskExtraSchedule {
        val json = decoder as? JsonDecoder ?: throw SerializationException("JSON required")
        val element = json.decodeJsonElement() as? JsonObject
            ?: throw SerializationException("Additional schedule must be an object")
        val schedule = element["schedule"] as? JsonPrimitive
        if (schedule == null || !schedule.isString) {
            throw SerializationException("Additional schedule must have a string schedule")
        }
        return TaskExtraSchedule(schedule.content, JsonObject(element.filterKeys { it != "schedule" }))
    }

    override fun serialize(encoder: Encoder, value: TaskExtraSchedule) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("JSON required")
        json.encodeJsonElement(JsonObject(value.extraFields + ("schedule" to JsonPrimitive(value.schedule))))
    }
}

enum class TaskScheduleType {
    NORMAL,
    ONCE,
    BOOT;

    fun toSchedule(normalSchedule: String): String = when (this) {
        NORMAL -> normalSchedule
        ONCE -> normalSchedule.takeIf { it == "@once" || it.startsWith("@once ") } ?: "@once"
        BOOT -> normalSchedule.takeIf { it == "@boot" || it.startsWith("@boot ") } ?: "@boot"
    }

    companion object {
        fun fromSchedule(schedule: String?): TaskScheduleType = when {
            schedule?.startsWith("@once") == true -> ONCE
            schedule?.startsWith("@boot") == true -> BOOT
            else -> NORMAL
        }
    }
}

data class TaskDraft(
    val id: Int? = null,
    val name: String = "",
    val command: String = "",
    val scheduleType: TaskScheduleType = TaskScheduleType.NORMAL,
    val schedule: String = "",
    val extraSchedules: List<TaskExtraSchedule> = emptyList(),
    val labels: List<String> = emptyList(),
    val allowMultipleInstances: Boolean = false,
    val logName: String = "",
    val workDir: String = "",
    val taskBefore: String = "",
    val taskAfter: String = "",
    val skipIfPending: Boolean = false,
    val maxQueueWait: Int = 0,
    val catchupSeconds: Int = 0
)

fun TaskInfo.toDraft(): TaskDraft = TaskDraft(
    id = id,
    name = name.orEmpty(),
    command = command.orEmpty(),
    scheduleType = TaskScheduleType.fromSchedule(schedule),
    schedule = schedule.orEmpty(),
    extraSchedules = extraSchedules.orEmpty(),
    labels = labels.orEmpty(),
    allowMultipleInstances = allowMultipleInstances == 1,
    logName = logName.orEmpty(),
    workDir = workDir.orEmpty(),
    taskBefore = taskBefore.orEmpty(),
    taskAfter = taskAfter.orEmpty(),
    skipIfPending = skipIfPending,
    maxQueueWait = maxQueueWait,
    catchupSeconds = catchupSeconds
)

/** 创建任务请求体（POST /api/crons） */
@Serializable
data class TaskCreateRequest(
    val name: String,
    val command: String,
    val schedule: String,
    val labels: List<String>,
    @SerialName("extra_schedules") val extraSchedules: List<TaskExtraSchedule>,
    @SerialName("task_before") val taskBefore: String,
    @SerialName("task_after") val taskAfter: String,
    @SerialName("log_name") val logName: String,
    @SerialName("allow_multiple_instances") val allowMultipleInstances: Int,
    @SerialName("work_dir") val workDir: String,
    @SerialName("skip_if_pending") val skipIfPending: Boolean,
    @SerialName("max_queue_wait") val maxQueueWait: Int,
    @SerialName("catchup_seconds") val catchupSeconds: Int
)

/** 更新任务请求体（PUT /api/crons） */
@Serializable
data class TaskUpdateRequest(
    val id: Int,
    val name: String,
    val command: String,
    val schedule: String,
    val labels: List<String>,
    @SerialName("extra_schedules") val extraSchedules: List<TaskExtraSchedule>,
    @SerialName("task_before") val taskBefore: String,
    @SerialName("task_after") val taskAfter: String,
    @SerialName("log_name") val logName: String,
    @SerialName("allow_multiple_instances") val allowMultipleInstances: Int,
    @SerialName("work_dir") val workDir: String,
    @SerialName("skip_if_pending") val skipIfPending: Boolean,
    @SerialName("max_queue_wait") val maxQueueWait: Int,
    @SerialName("catchup_seconds") val catchupSeconds: Int
)
