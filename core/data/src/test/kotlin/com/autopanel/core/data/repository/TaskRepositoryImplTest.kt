package com.autopanel.core.data.repository

import com.autopanel.core.data.cache.ResponseCache
import com.autopanel.core.data.remote.AutoPanelApiService
import com.autopanel.core.model.ApiResponse
import com.autopanel.core.model.TaskCreateRequest
import com.autopanel.core.model.TaskDraft
import com.autopanel.core.model.TaskExtraSchedule
import com.autopanel.core.model.TaskInfo
import com.autopanel.core.model.TaskListData
import com.autopanel.core.model.TaskLogResponse
import com.autopanel.core.model.TaskScheduleType
import com.autopanel.core.model.TaskUpdateRequest
import com.autopanel.core.model.toDraft
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.HttpException
import retrofit2.Response
import javax.inject.Provider

class TaskRepositoryImplTest {
    private val api = mockk<AutoPanelApiService>()
    private val provider = mockk<Provider<AutoPanelApiService>> {
        every { get() } returns api
    }
    private val cache = mockk<ResponseCache>(relaxed = true)
    private val repository = TaskRepositoryImpl(provider, cache)

    @Test fun runDistinguishesPreflightFailureFromLostResponse() = runTest {
        val ids = listOf(8)
        val denied = com.autopanel.core.data.remote.LocalNetworkPermissionException()
        coEvery { api.runTasks(ids) } throws denied
        assertEquals(denied, repository.runTasks(ids).exceptionOrNull())
        coEvery { api.runTasks(ids) } throws java.net.SocketTimeoutException()
        assertEquals(1, repository.runTasks(ids).getOrThrow().unknown)
        val configuration = IllegalStateException("configuration")
        every { provider.get() } throws configuration
        assertEquals(configuration, repository.runTasks(ids).exceptionOrNull())
        coVerify(exactly = 2) { api.runTasks(ids) }
    }

    @Test fun updatesPreserveOrExplicitlyClearQueuePolicy() = runTest {
        val task = Json.decodeFromString<TaskInfo>(
            """{"id":8,"skip_if_pending":true,"max_queue_wait":30,"catchup_seconds":60}"""
        )
        val sent = slot<TaskUpdateRequest>()
        coEvery { api.updateTask(capture(sent)) } returns ApiResponse(code = 200, data = task)
        repository.updateTask(task.toDraft()).getOrThrow()
        assertTrue(sent.captured.skipIfPending)
        assertEquals(30, sent.captured.maxQueueWait)
        assertEquals(60, sent.captured.catchupSeconds)
        repository.updateTask(task.toDraft().copy(skipIfPending = false, maxQueueWait = 0, catchupSeconds = 0)).getOrThrow()
        val json = Json.parseToJsonElement(Json.encodeToString(sent.captured)).jsonObject
        assertEquals(JsonPrimitive(false), json["skip_if_pending"])
        assertEquals(JsonPrimitive(0), json["max_queue_wait"])
        assertEquals(JsonPrimitive(0), json["catchup_seconds"])
    }

    @Test
    fun `updating a task preserves all extra schedule fields`() = runTest {
        val task = Json.decodeFromString<TaskInfo>("""{"id":8,"name":"daily","command":"task test.py","schedule":"@daily","extra_schedules":[{"schedule":"0 2 * * *","remarks":"keep","custom":{"n":2}}]}""")
        val sent = slot<TaskUpdateRequest>()
        coEvery { api.updateTask(capture(sent)) } returns ApiResponse(code = 200, data = task)
        assertTrue(repository.updateTask(task.toDraft().copy(name = "renamed")).isSuccess)
        coVerify(exactly = 1) {
            api.updateTask(match { it.name == "renamed" && it.extraSchedules == task.extraSchedules })
        }
        val wire = Json.parseToJsonElement(Json.encodeToString(sent.captured)).jsonObject
        assertEquals(Json.parseToJsonElement("""[{"schedule":"0 2 * * *","remarks":"keep","custom":{"n":2}}]"""), wire["extra_schedules"])
    }

    @Test
    fun `server validation failure identifies additional schedule on create and update`() = runTest {
        fun failure() = HttpException(Response.error<Any>(400,
            """{"statusCode":400,"message":"Validation failed","validation":{"body":{"keys":["extra_schedules.0.schedule"],"message":"无效的定时规则"}}}"""
                .toResponseBody("application/json".toMediaType())))
        coEvery { api.addTask(any()) } answers { throw failure() }
        coEvery { api.updateTask(any()) } answers { throw failure() }
        val draft = TaskDraft(id = 3, name = "test", command = "test.py", schedule = "@daily", extraSchedules = listOf(TaskExtraSchedule("bad")))

        listOf(repository.addTask(draft), repository.updateTask(draft)).forEach { result ->
            assertEquals("附加定时规则未通过服务端校验，请检查规则格式", result.exceptionOrNull()?.message)
        }
    }

    @Test
    fun `unrelated HTTP error is not mislabeled as an invalid schedule`() = runTest {
        val failure = HttpException(Response.error<Any>(400,
            """{"validation":{"body":{"keys":["name"],"message":"Invalid"}}}"""
                .toResponseBody("application/json".toMediaType())))
        coEvery { api.addTask(any()) } throws failure
        val result = repository.addTask(TaskDraft(name = "test", command = "test.py", schedule = "@daily"))
        assertTrue(result.exceptionOrNull() === failure)
    }

    @Test
    fun `create task maps all QingLong 221 fields`() = runTest {
        coEvery { api.addTask(any()) } returns ApiResponse(code = 200, data = TaskInfo(id = 3))
        val draft = TaskDraft(
            name = "Lenovo",
            command = "python3 Lenovo.py",
            scheduleType = TaskScheduleType.NORMAL,
            schedule = "0 1 * * *",
            extraSchedules = listOf(TaskExtraSchedule("0 2 * * *")),
            labels = listOf("daily", "reward"),
            allowMultipleInstances = true,
            logName = "Lenovo_LenovoClub_347",
            workDir = "automation/lenovo",
            taskBefore = "echo before",
            taskAfter = "echo after"
        )

        val result = repository.addTask(draft)

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) {
            api.addTask(match<TaskCreateRequest> { body ->
                body.schedule == "0 1 * * *" &&
                    body.extraSchedules.single().schedule == "0 2 * * *" &&
                    body.labels == listOf("daily", "reward") &&
                    body.allowMultipleInstances == 1 &&
                    body.logName == "Lenovo_LenovoClub_347" &&
                    body.workDir == "automation/lenovo" &&
                    body.taskBefore == "echo before" &&
                    body.taskAfter == "echo after"
            })
        }
    }

    @Test
    fun `boot task maps schedule marker and preserves extra schedules`() = runTest {
        coEvery { api.addTask(any()) } returns ApiResponse(code = 200, data = TaskInfo(id = 4))

        val result = repository.addTask(
            TaskDraft(
                name = "boot",
                command = "python3 boot.py",
                scheduleType = TaskScheduleType.BOOT,
                extraSchedules = listOf(TaskExtraSchedule("0 2 * * *"))
            )
        )

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) {
            api.addTask(match<TaskCreateRequest> { body ->
                body.schedule == "@boot" && body.extraSchedules.single().schedule == "0 2 * * *"
            })
        }
    }

    @Test
    fun `update task sends empty values so advanced fields can be cleared`() = runTest {
        coEvery { api.updateTask(any()) } returns ApiResponse(code = 200, data = TaskInfo(id = 8))

        val result = repository.updateTask(
            TaskDraft(
                id = 8,
                name = "manual",
                command = "node manual.js",
                scheduleType = TaskScheduleType.ONCE
            )
        )

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) {
            api.updateTask(match<TaskUpdateRequest> { body ->
                body.id == 8 &&
                    body.schedule == "@once" &&
                    body.labels.isEmpty() &&
                    body.extraSchedules.isEmpty() &&
                    body.allowMultipleInstances == 0 &&
                    body.logName.isEmpty() &&
                    body.workDir.isEmpty() &&
                    body.taskBefore.isEmpty() &&
                    body.taskAfter.isEmpty()
            })
        }
    }

    @Test
    fun `task list sends QingLong view query for every selected label`() = runTest {
        coEvery { api.getTasks("weibo", 1, 50, any()) } returns
            ApiResponse(code = 200, data = TaskListData(data = emptyList(), total = 0))

        val result = repository.getTasks(
            search = "weibo",
            page = 1,
            size = 50,
            labels = setOf("reward", "daily")
        )

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) {
            api.getTasks("weibo", 1, 50, match { queryString ->
                val query = Json.parseToJsonElement(requireNotNull(queryString)).jsonObject
                val filters = query.getValue("filters").jsonArray
                query.getValue("filterRelation").jsonPrimitive.content == "and" &&
                    filters.map { it.jsonObject.getValue("property").jsonPrimitive.content }
                        .all { it == "labels" } &&
                    filters.map { it.jsonObject.getValue("value").jsonPrimitive.content } ==
                        listOf("daily", "reward") &&
                    filters.map { it.jsonObject.getValue("operation").jsonPrimitive.content }
                        .all { it == "Reg" }
            })
        }
    }

    @Test
    fun `task log keeps incremental cursor metadata`() = runTest {
        coEvery { api.getTaskLogChunk(9, 128, 4096, false) } returns TaskLogResponse(
            code = 200,
            data = "next lines",
            logStatus = JsonPrimitive("running"),
            offset = 128,
            nextOffset = 138,
            total = 138,
            truncated = false
        )

        val result = repository.getTaskLogChunk(9, offset = 128, limit = 4096, tail = false)

        assertTrue(result.isSuccess)
        assertEquals("next lines", result.getOrThrow().content)
        assertEquals(128L, result.getOrThrow().offset)
        assertEquals(138L, result.getOrThrow().nextOffset)
        assertEquals("running", result.getOrThrow().logStatus)
    }

    @Test
    fun `task log preserves zero cursor values for empty content`() = runTest {
        coEvery { api.getTaskLogChunk(9, 128, 4096, false) } returns TaskLogResponse(
            code = 200,
            content = "",
            offset = 0,
            nextOffset = 0,
            total = 0,
            truncated = false
        )

        val result = repository.getTaskLogChunk(9, offset = 128, limit = 4096, tail = false)

        assertTrue(result.isSuccess)
        assertEquals("", result.getOrThrow().content)
        assertEquals(0L, result.getOrThrow().offset)
        assertEquals(0L, result.getOrThrow().nextOffset)
        assertEquals(0L, result.getOrThrow().total)
    }

    @Test
    fun `task log response accepts string and numeric status values`() {
        val parser = Json { ignoreUnknownKeys = true }

        val missing = parser.decodeFromString<TaskLogResponse>(
            """{"code":200,"data":"日志不存在","content":"日志不存在","logStatus":"notFound","offset":0,"nextOffset":15,"total":15,"truncated":false}"""
        )
        val running = parser.decodeFromString<TaskLogResponse>(
            """{"code":200,"data":"running","content":"running","logStatus":0,"offset":0,"nextOffset":7,"total":7,"truncated":false}"""
        )

        assertEquals("notFound", missing.logStatus?.jsonPrimitive?.content)
        assertEquals("0", running.logStatus?.jsonPrimitive?.content)
    }
}
