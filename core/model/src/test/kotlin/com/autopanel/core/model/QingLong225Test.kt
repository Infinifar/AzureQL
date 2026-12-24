package com.autopanel.core.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class QingLong225Test {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun batchReceiptHandlesSkippedMissingAndUnorderedTasks() {
        val result = json.decodeFromString<ApiResponse<List<TaskRunReceipt>>>(
            """{"code":200,"data":[{"taskId":2,"triggerId":"t-2","state":"skipped","reason":"overlap"},
                {"taskId":1,"triggerId":"t-1","state":"queued","reason":null}]}"""
        )
        val submission = TaskSubmission(listOf(1, 2, 3), result.data.orEmpty())
        assertEquals("t-1", submission.receipts.first().triggerId)
        assertEquals(1, submission.queued)
        assertEquals(1, submission.skipped)
        assertEquals(1, submission.unknown)
    }

    @Test fun queueIsNotDisabledAndFractionalCpuIsValid() {
        assertEquals(TaskStatus.QUEUED, TaskInfo(status = 3.0).statusCode)
        assertEquals(TaskStatus.DISABLED, TaskInfo(isDisabled = 1, status = 3.0).statusCode)
        listOf("4", "0.5", "1.5").forEach {
            assertEquals(it.toDouble(), json.decodeFromString<DashboardSystem>("""{"cpus":$it}""").cpus)
        }
    }

    @Test fun changingAccessKeepsUnrelatedScopes() {
        val scopes = setOf("crons", "other")
        val read = AppScopes.select(scopes, "crons", "crons:read")
        assertEquals(setOf("crons:read", "other"), read)
        assertEquals(setOf("other"), AppScopes.select(read, "crons", null))
        assertEquals(listOf(null, "system"), AppScopes.options("system"))
    }
}
