package com.autopanel.core.mcp

import com.autopanel.core.domain.DependencyRepository
import com.autopanel.core.domain.EnvRepository
import com.autopanel.core.domain.ScriptDraft
import com.autopanel.core.domain.ScriptRepository
import com.autopanel.core.domain.TaskRepository
import com.autopanel.core.model.DependencyRefresh
import com.autopanel.core.model.ScriptFile
import com.autopanel.core.model.TaskExtraSchedule
import com.autopanel.core.model.TaskInfo
import com.autopanel.core.model.TaskRunReceipt
import com.autopanel.core.model.TaskSubmission
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpWriteToolsTest {
    @Test fun successfulOperationKeepsTheSkippedTriggerReceipt() = runBlocking {
        val repository = mockk<TaskRepository>()
        val task = TaskInfo(id = 42, name = "scheduled")
        coEvery { repository.getTasks(any(), any(), any(), any()) } returns Result.success(listOf(task) to 1)
        coEvery { repository.runTasks(listOf(42)) } returns Result.success(
            TaskSubmission(listOf(42), listOf(TaskRunReceipt(42, "t42", "skipped", "overlap")))
        )
        val manager = WaitingOperationManager()
        manager.decision = McpOperationDecision.Execute(manager.operation)
        val result = RunTaskTool(repository, manager).invoke(writeToolContext(), buildJsonObject {
            put("id", 42)
            put("idempotency_key", "run-task-0001")
        }) as McpToolOutcome.Success
        val json = result.payload.toString()
        assertTrue("\"state\":\"succeeded\"" in json)
        assertTrue("\"trigger_state\":\"skipped\"" in json)
        assertTrue("\"submitted\":false" in json)
    }

    @Test fun instanceStopRequiresConfirmationAndNeverFallsBackToStopAll() = runBlocking {
        val repository = mockk<TaskRepository>()
        val manager = WaitingOperationManager()
        val tool = StopTaskTool(repository, manager)
        fun args(instance: Long) = buildJsonObject {
            put("id", 42)
            put("idempotency_key", "stop-instance-0001")
            put("instance_id", instance)
        }
        assertTrue(tool.invoke(writeToolContext(), args(0)) is McpToolOutcome.Failure)
        tool.invoke(writeToolContext(), args(7))
        coVerify(exactly = 0) { repository.stopInstance(any(), any()) }
        manager.decision = McpOperationDecision.Execute(manager.operation)
        coEvery { repository.stopInstance(42, 7) } returns Result.success("ended")
        val result = tool.invoke(writeToolContext(), args(7)) as McpToolOutcome.Success
        assertTrue("\"ok\":true" in result.payload.toString())
        assertTrue("\"outcome\":\"ended\"" in result.payload.toString())
        assertTrue("\"stopped\":false" in result.payload.toString())
        coVerify(exactly = 0) { repository.stopTasks(any()) }
    }

    @Test fun dependencyRefreshRequiresConfirmationAndReportsConflicts() = runBlocking {
        val repository = mockk<DependencyRepository>()
        val manager = WaitingOperationManager()
        val tool = RefreshDependenciesTool(repository, manager)
        fun args(type: String) = buildJsonObject {
            put("type", type)
            put("idempotency_key", "recheck-deps-0001")
        }
        assertTrue(tool.invoke(writeToolContext(), args("linux")) is McpToolOutcome.Failure)
        tool.invoke(writeToolContext(), args("nodejs"))
        coVerify(exactly = 0) { repository.startRefresh(any()) }
        manager.decision = McpOperationDecision.Execute(manager.operation)
        coEvery { repository.startRefresh("nodejs") } returns
            Result.success(DependencyRefresh("active", "python3", "running", resumed = true))
        val result = tool.invoke(writeToolContext(), args("nodejs")) as McpToolOutcome.Success
        assertTrue("\"submitted\":false" in result.payload.toString())
        assertTrue("\"type\":\"python3\"" in result.payload.toString())
        assertTrue("\"job_state\":\"running\"" in result.payload.toString())
        assertTrue("\"state\":\"succeeded\"" in result.payload.toString())
    }

    @Test
    fun `task update preserves metadata and rejects ambiguous replacement`() = runBlocking {
        val repository = mockk<TaskRepository>()
        val extra = TaskExtraSchedule("@daily", buildJsonObject { put("remarks", "keep") })
        val task = TaskInfo(id = 5, name = "before", command = "task a.py", schedule = "@daily", extraSchedules = listOf(extra))
        coEvery { repository.getTasks(any(), any(), any(), any()) } returns Result.success(listOf(task) to 1)
        coEvery { repository.updateTask(any()) } returns Result.success(Unit)
        val manager = WaitingOperationManager()
        manager.decision = McpOperationDecision.Execute(manager.operation)
        val tool = UpdateTaskTool(repository, manager)
        val ok = tool.invoke(writeToolContext(), buildJsonObject {
            put("id", 5); put("name", "after"); put("idempotency_key", "task-metadata-update")
        })
        assertTrue(ok is McpToolOutcome.Success)
        coVerify(exactly = 1) { repository.updateTask(match { it.name == "after" && it.extraSchedules == listOf(extra) }) }

        val blocked = tool.invoke(writeToolContext(), buildJsonObject {
            put("id", 5); put("idempotency_key", "task-metadata-replace")
            putJsonArray("extra_schedules") { add(kotlinx.serialization.json.JsonPrimitive("@weekly")) }
        }) as McpToolOutcome.Failure
        assertTrue(blocked.message.contains("extra fields"))
        coVerify(exactly = 1) { repository.updateTask(any()) }
    }
    @Test
    fun `create script rejects traversal before reading repository`() = runBlocking {
        val repository = mockk<ScriptRepository>(relaxed = true)
        val tool = CreateScriptTool(repository, WaitingOperationManager())
        val outcome = tool.invoke(writeToolContext(), buildJsonObject {
            put("idempotency_key", "script-create-1")
            put("path", "../config.sh")
            put("content", "echo unsafe")
        })
        assertTrue(outcome is McpToolOutcome.Failure)
        coVerify(exactly = 0) { repository.getScripts() }
        coVerify(exactly = 0) { repository.addScript(any(), any(), any()) }
    }

    @Test
    fun `environment secret waits for confirmation and is never returned`() = runBlocking {
        val repository = mockk<EnvRepository>()
        val operationManager = WaitingOperationManager()
        val tool = CreateEnvTool(repository, operationManager)
        val arguments = buildJsonObject {
            put("idempotency_key", "env-create-0001")
            put("name", "SECRET_TOKEN")
            put("value", "never-return-this")
        }
        val waiting = tool.invoke(writeToolContext(), arguments) as McpToolOutcome.Success
        assertTrue(waiting.payload.toString().contains("waiting_confirmation"))
        assertFalse(waiting.payload.toString().contains("never-return-this"))
        coVerify(exactly = 0) { repository.addEnvs(any()) }

        operationManager.decision = McpOperationDecision.Execute(operationManager.operation)
        coEvery { repository.addEnvs(any()) } returns Result.success(emptyList())
        val executed = tool.invoke(
            writeToolContext(),
            JsonObject(arguments + ("operation_id" to kotlinx.serialization.json.JsonPrimitive(operationManager.operation.id)))
        ) as McpToolOutcome.Success
        assertFalse(executed.payload.toString().contains("never-return-this"))
        assertTrue(executed.payload.toString().contains("value_included"))
        coVerify(exactly = 1) { repository.addEnvs(any()) }
    }

    @Test
    fun `create environment rejects names containing spaces before writing`() = runBlocking {
        val repository = mockk<EnvRepository>(relaxed = true)
        val outcome = CreateEnvTool(repository, WaitingOperationManager()).invoke(
            writeToolContext(),
            buildJsonObject {
                put("idempotency_key", "env-create-invalid")
                put("name", "INVALID NAME")
                put("value", "value")
            }
        )

        assertTrue(outcome is McpToolOutcome.Failure)
        coVerify(exactly = 0) { repository.addEnvs(any()) }
    }

    @Test
    fun `update script rejects stale sha before creating an operation`() = runBlocking {
        val repository = mockk<ScriptRepository>()
        val script = ScriptFile(title = "test.py", key = "scripts/test.py", parent = "scripts", type = "file")
        val draft = ScriptDraft(
            cacheToken = "draft",
            filename = "test.py",
            path = "scripts",
            sourceKey = "scripts/test.py",
            sizeBytes = 4,
            characterCount = 4,
            pageCount = 1,
            hasUtf8Bom = false,
            isUtf8Valid = true,
            editorUri = "content://draft",
            sourceSizeBytes = 4,
            sourceModifiedTime = 1.0,
            originalSha256 = "a".repeat(64)
        )
        coEvery { repository.getScripts() } returns Result.success(listOf(script))
        coEvery { repository.prepareDraft(script) } returns Result.success(draft)
        coEvery { repository.discardDraft(draft) } returns Unit
        val outcome = UpdateScriptTool(repository, WaitingOperationManager()).invoke(
            writeToolContext(),
            buildJsonObject {
                put("idempotency_key", "script-update-1")
                put("path", "scripts/test.py")
                put("content", "new")
                put("expected_sha256", "b".repeat(64))
            }
        ) as McpToolOutcome.Failure
        assertTrue(outcome.code == "SCRIPT_CONFLICT")
        coVerify(exactly = 0) { repository.replaceDraftText(any(), any(), any()) }
        coVerify(exactly = 1) { repository.discardDraft(draft) }
    }

    @Test
    fun `task hooks cannot invoke task command`() = runBlocking {
        val repository = mockk<TaskRepository>(relaxed = true)
        val outcome = CreateTaskTool(repository, WaitingOperationManager()).invoke(
            writeToolContext(),
            buildJsonObject {
                put("idempotency_key", "task-create-1")
                put("name", "safe name")
                put("command", "python test.py")
                put("schedule_type", "normal")
                put("schedule", "0 0 * * *")
                put("task_before", "task another-command")
            }
        )
        assertTrue(outcome is McpToolOutcome.Failure)
        coVerify(exactly = 0) { repository.addTask(any()) }
    }

    @Test
    fun `silent execution remains auditable and executes exactly once`() = runBlocking {
        val repository = mockk<EnvRepository>()
        coEvery { repository.addEnvs(any()) } returns Result.success(emptyList())
        val operationManager = WaitingOperationManager(
            approvalMode = McpWriteApprovalMode.SILENT_FOR_REGISTERED_TOOLS,
            operationState = McpOperationState.RUNNING
        ).apply {
            decision = McpOperationDecision.Execute(operation)
        }
        val outcome = CreateEnvTool(repository, operationManager).invoke(
            writeToolContext(),
            buildJsonObject {
                put("idempotency_key", "env-silent-0001")
                put("name", "SILENT_TEST")
                put("value", "redacted-value")
            }
        ) as McpToolOutcome.Success

        assertTrue(outcome.auditOutcome == "SILENT_APPROVED_SUCCESS")
        assertFalse(outcome.payload.toString().contains("redacted-value"))
        coVerify(exactly = 1) { repository.addEnvs(any()) }
    }
}

private class WaitingOperationManager(
    approvalMode: McpWriteApprovalMode = McpWriteApprovalMode.PER_OPERATION,
    operationState: McpOperationState = McpOperationState.WAITING_CONFIRMATION
) : McpOperationManager {
    val operation = McpOperation(
        id = "op_test",
        agentId = "agent",
        agentName = "Agent",
        accountId = "account",
        tool = "test",
        risk = McpRiskLevel.CONTROLLED_WRITE.name,
        state = operationState,
        targetSummary = "target",
        idempotencyKeyHash = "hash",
        requestHash = "request-hash",
        createdAtEpochMs = 1L,
        updatedAtEpochMs = 1L,
        expiresAtEpochMs = Long.MAX_VALUE,
        approvalMode = approvalMode
    )
    var decision: McpOperationDecision = McpOperationDecision.Waiting(operation)
    override val operations: StateFlow<List<McpOperation>> = MutableStateFlow(listOf(operation))
    override suspend fun requestExecution(
        context: McpCallContext,
        tool: McpToolDefinition,
        arguments: JsonObject,
        idempotencyKey: String,
        operationId: String?,
        targetSummary: String
    ): McpOperationDecision = decision
    override suspend fun approve(operationId: String): Result<Unit> = Result.success(Unit)
    override suspend fun deny(operationId: String): Result<Unit> = Result.success(Unit)
    override suspend fun get(operationId: String, agentId: McpAgentId): McpOperation? = operation
    override suspend fun complete(operationId: String, outcome: McpToolOutcome) = Unit
}

private fun writeToolContext() = McpCallContext(
    requestId = "request",
    agent = McpAgent(
        id = McpAgentId("agent"),
        name = "Agent",
        scopes = McpAgentManager.DEFAULT_READ_SCOPES + McpAgentManager.PHASE_2_SCOPES,
        allowedAccountIds = setOf("account"),
        createdAtEpochMs = 1L
    ),
    accountId = "account"
)
