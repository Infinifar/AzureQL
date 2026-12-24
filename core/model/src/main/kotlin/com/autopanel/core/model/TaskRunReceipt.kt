package com.autopanel.core.model

import kotlinx.serialization.Serializable

/** Submission acknowledgement. A queued trigger can still fail before it starts. */
@Serializable
data class TaskRunReceipt(
    val taskId: Int,
    val triggerId: String,
    val state: String,
    val reason: String? = null
) {
    val queued get() = state == "queued" && triggerId.isNotBlank()
    val skipped get() = state == "skipped"
}

/** QingLong omits missing IDs and does not guarantee request order. */
class TaskSubmission(ids: List<Int>, response: List<TaskRunReceipt>) {
    val receipts = response.groupBy { it.taskId }.let { byTask ->
        ids.distinct().mapNotNull { byTask[it]?.singleOrNull() }
    }
    val queued = receipts.count { it.queued }
    val skipped = receipts.count { it.skipped }
    val unknown = ids.distinct().size - queued - skipped
}
