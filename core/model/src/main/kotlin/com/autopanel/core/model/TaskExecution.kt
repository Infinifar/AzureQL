package com.autopanel.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SchedulePreview(val times: List<Long>, val timezone: String)

data class TriggerCursor(val observedAt: Long, val id: String)

@Serializable
data class TaskTrigger(
    val id: String,
    val state: String,
    val source: String,
    @SerialName("observed_at") val observedAt: Long,
    @SerialName("started_at") val startedAt: Long? = null,
    @SerialName("finished_at") val finishedAt: Long? = null,
    @SerialName("queue_wait_ms") val queueWaitMs: Long? = null,
    @SerialName("exit_code") val exitCode: Int? = null,
    val reason: String? = null
) {
    val cursor get() = TriggerCursor(observedAt, id)
}

@Serializable
data class TaskInstance(
    val id: Long,
    val status: Int,
    @SerialName("started_at") val startedAtSeconds: Long,
    @SerialName("finished_at") val finishedAtSeconds: Long? = null,
    @SerialName("exit_code") val exitCode: Int? = null
) {
    val running get() = status == 0
}

@Serializable
data class TaskDailyResult(
    val day: String,
    val exitSuccess: Int,
    val exitFail: Int,
    val bookedSuccess: Int,
    val bookedFail: Int,
    val supplement: Int
)

/** Explicit targets stay pinned. The task-level viewer follows the current log across runs. */
data class TaskLogQuery(
    val triggerId: String? = null,
    val instanceId: Long? = null,
    val previousPath: String? = null,
    val cursor: String? = null
) {
    init { require(triggerId == null || instanceId == null) }

    val targeted get() = triggerId != null || instanceId != null

    fun advance(chunk: TaskLogChunk) = copy(
        previousPath = chunk.logPath ?: previousPath,
        cursor = chunk.cursor
    )
}
