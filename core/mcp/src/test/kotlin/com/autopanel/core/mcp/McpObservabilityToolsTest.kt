package com.autopanel.core.mcp

import com.autopanel.core.domain.DependencyRepository
import com.autopanel.core.domain.LogRepository
import com.autopanel.core.domain.TaskRepository
import com.autopanel.core.model.DependencyInfo
import com.autopanel.core.model.DependencyRefresh
import com.autopanel.core.model.DependencyStatus
import com.autopanel.core.model.LogFile
import com.autopanel.core.model.TaskDailyResult
import com.autopanel.core.model.TaskInstance
import com.autopanel.core.model.TaskLogChunk
import com.autopanel.core.model.TaskLogQuery
import com.autopanel.core.model.TaskTrigger
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpObservabilityToolsTest {
    private val taskArgs = buildJsonObject { put("task_id", 42) }

    @Test fun historyReturnsTheLastVisibleCursorAndOmitsSensitiveFields() = runBlocking {
        val repository = mockk<TaskRepository>()
        val triggers = (1..26).map { TaskTrigger("t$it", "finished", "manual", 1000L, reason = "hidden") }
        coEvery { repository.taskTriggers(42) } returns Result.success(triggers)
        coEvery { repository.taskInstances(42) } returns Result.success(listOf(TaskInstance(123L, 0, 1000)))
        coEvery { repository.taskDailyResults(42) } returns Result.success(
            listOf(TaskDailyResult("2026-12-24", 1, 2, 3, 4, 5))
        )
        val tool = ListTaskTriggersTool(repository)
        assertEquals(setOf(McpScope.TASK_READ), tool.definition.requiredScopes)
        val result = tool.invoke(observabilityContext(), taskArgs) as McpToolOutcome.Success
        assertEquals(25, result.payload.getValue("items").jsonArray.size)
        assertEquals("\"t25\"", result.payload["before_id"].toString())
        assertFalse("hidden" in result.payload.toString())
        val partial = buildJsonObject {
            put("task_id", 42)
            put("before_id", "t25")
        }
        assertTrue(tool.invoke(observabilityContext(), partial) is McpToolOutcome.Failure)
        val instances = ListTaskInstancesTool(repository).invoke(observabilityContext(), taskArgs) as McpToolOutcome.Success
        assertTrue("\"running\":true" in instances.payload.toString())
        val days = GetTaskDailyResultsTool(repository).invoke(observabilityContext(), taskArgs) as McpToolOutcome.Success
        assertTrue("\"booked_fail\":4" in days.payload.toString())
        assertTrue("\"exit_fail\":2" in days.payload.toString())
    }

    @Test fun targetedLogsNeverFallBackToTheLatestRun() = runBlocking {
        val repository = mockk<TaskRepository>()
        coEvery { repository.getTaskLogChunk(42, tail = true, query = TaskLogQuery(instanceId = 7)) } returns
            Result.success(TaskLogChunk("last", 100, 104, 104, false, logPath = "secret-path"))
        val tool = GetTaskLogTool(repository)
        assertEquals(setOf(McpScope.LOG_READ), tool.definition.requiredScopes)
        val log = tool.invoke(observabilityContext(), buildJsonObject {
            put("task_id", 42)
            put("instance_id", 7)
        }) as McpToolOutcome.Success
        assertTrue("\"truncated\":true" in log.payload.toString())
        assertFalse("secret-path" in log.payload.toString())
        val invalid = buildJsonObject {
            put("task_id", 42)
            put("instance_id", 7)
            put("trigger_id", "t")
        }
        assertTrue(tool.invoke(observabilityContext(), invalid) is McpToolOutcome.Failure)
        coVerify(exactly = 1) { repository.getTaskLogChunk(any(), any(), any(), any(), any()) }
    }

    @Test fun readingAReplacedJobDoesNotReportAnotherCheckOrStartOne() = runBlocking {
        val repository = mockk<DependencyRepository>()
        val id = "00000000-0000-4000-8000-000000000000"
        coEvery { repository.refreshStatus(id) } returns Result.success(DependencyRefresh("other", "nodejs", "running"))
        val tool = GetDependencyRefreshTool(repository)
        val result = tool.invoke(observabilityContext(), buildJsonObject { put("job_id", id) })
        assertEquals("NOT_FOUND", (result as McpToolOutcome.Failure).code)
        coVerify(exactly = 0) { repository.startRefresh(any()) }
    }

    @Test
    fun `dependency check uses exact name and reports installed state`() = runBlocking {
        val repository = mockk<DependencyRepository>()
        coEvery { repository.getDependencies("requests", "python3") } returns Result.success(
            listOf(
                DependencyInfo(id = 1, name = "requests-cache", type = 1, status = DependencyStatus.INSTALLED),
                DependencyInfo(id = 2, name = "requests", type = 1, status = DependencyStatus.INSTALLED)
            )
        )
        val outcome = CheckDependencyTool(repository).invoke(
            observabilityContext(),
            buildJsonObject {
                put("name", "requests")
                put("type", "python3")
            }
        ) as McpToolOutcome.Success
        val json = outcome.payload.toString()
        assertTrue(json.contains("\"found\":true"))
        assertTrue(json.contains("\"installed\":true"))
        assertFalse(json.contains("requests-cache"))
    }

    @Test
    fun `log list returns bounded file paths without content`() = runBlocking {
        val repository = mockk<LogRepository>()
        coEvery { repository.getLogFiles() } returns Result.success(logTree())
        val outcome = ListLogsTool(repository).invoke(
            observabilityContext(),
            buildJsonObject { put("limit", 1) }
        ) as McpToolOutcome.Success
        val json = outcome.payload.toString()
        assertTrue(json.contains("task/first.log"))
        assertTrue(json.contains("\"truncated\":true"))
        coVerify(exactly = 0) { repository.getLogContent(any(), any()) }
    }

    @Test
    fun `log tail rejects traversal before repository access`() = runBlocking {
        val repository = mockk<LogRepository>(relaxed = true)
        val outcome = ReadLogTailTool(repository).invoke(
            observabilityContext(),
            buildJsonObject { put("path", "../config/auth.json") }
        )
        assertTrue(outcome is McpToolOutcome.Failure)
        coVerify(exactly = 0) { repository.getLogFiles() }
        coVerify(exactly = 0) { repository.getLogContent(any(), any()) }
    }

    @Test
    fun `log tail keeps only requested trailing lines`() = runBlocking {
        val repository = mockk<LogRepository>()
        coEvery { repository.getLogFiles() } returns Result.success(logTree())
        coEvery { repository.getLogContent("first.log", "task") } returns
            Result.success("old-secret\nline-one\n龙龙\nfinal")
        val outcome = ReadLogTailTool(repository).invoke(
            observabilityContext(),
            buildJsonObject {
                put("path", "task/first.log")
                put("lines", 2)
                put("max_bytes", 64)
            }
        ) as McpToolOutcome.Success
        val json = outcome.payload.toString()
        assertTrue(json.contains("龙龙\\nfinal"))
        assertFalse(json.contains("old-secret"))
        assertTrue(json.contains("\"truncated\":true"))
    }

    @Test
    fun `task log tail respects utf8 byte suffix limit`() = runBlocking {
        val repository = mockk<TaskRepository>()
        coEvery { repository.getTaskLogChunk(42, tail = true) } returns
            Result.success(TaskLogChunk("A龙B", 0, 5, 5, false))
        val outcome = GetTaskLogTool(repository).invoke(
            observabilityContext(),
            buildJsonObject {
                put("task_id", 42)
                put("lines", 10)
                put("max_bytes", 4)
            }
        ) as McpToolOutcome.Success
        val json = outcome.payload.toString()
        assertTrue(json.contains("龙B"))
        assertFalse(json.contains("A龙B"))
        assertTrue(json.contains("\"returned_bytes\":4"))
    }
}

private fun logTree() = listOf(
    LogFile(
        title = "task",
        key = "task",
        type = "directory",
        children = listOf(
            LogFile(title = "first.log", key = "task/first.log", parent = "task", type = "file", size = 100),
            LogFile(title = "second.log", key = "task/second.log", parent = "task", type = "file", size = 200)
        )
    )
)

private fun observabilityContext() = McpCallContext(
    requestId = "request",
    agent = McpAgent(
        id = McpAgentId("agent"),
        name = "Agent",
        scopes = McpAgentManager.DEFAULT_READ_SCOPES,
        allowedAccountIds = setOf("account"),
        createdAtEpochMs = 1L
    ),
    accountId = "account"
)
