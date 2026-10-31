package com.autopanel.core.model

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.SerializationException

class TaskDraftTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `extra schedule fields survive response draft and backup round trip`() {
        val original = """{"id":1,"name":"task","extra_schedules":[{"schedule":"@daily","remarks":"one","flags":{"enabled":true},"values":[1,null,"中"]},{"schedule":"@daily","remarks":"two"}]}"""
        val task = json.decodeFromString<TaskInfo>(original)
        val draft = task.toDraft()
        assertEquals(task.extraSchedules, draft.extraSchedules)
        assertEquals(json.parseToJsonElement(original).jsonObject["extra_schedules"],
            json.parseToJsonElement(json.encodeToString(task)).jsonObject["extra_schedules"])
    }

    @Test
    fun `editing and removing duplicate rules keeps metadata with the selected row`() {
        val task = json.decodeFromString<TaskInfo>("""{"extra_schedules":[{"schedule":"@daily","remarks":"one"},{"schedule":"@daily","remarks":"two"}]}""")
        val original = task.toDraft().extraSchedules
        val edited = original.toMutableList().also { it[1] = it[1].copy(schedule = "@hourly") }
        val remaining = edited.filterIndexed { index, _ -> index != 0 } + TaskExtraSchedule("@weekly")
        assertEquals("""{"remarks":"two","schedule":"@hourly"}""", json.encodeToString(remaining.first()))
        assertEquals("""{"schedule":"@weekly"}""", json.encodeToString(remaining.last()))
    }

    @Test(expected = SerializationException::class)
    fun `malformed schedule is rejected instead of silently losing metadata`() {
        json.decodeFromString<TaskInfo>("""{"extra_schedules":[{"remarks":"keep"}]}""")
    }
    @Test
    fun `ordinary cron macros and expressions survive editing`() {
        listOf("@daily", "@hourly", "@minutely", "0 2 * * *").forEach { schedule ->
            val draft = TaskInfo(schedule = schedule).toDraft()
            assertEquals(TaskScheduleType.NORMAL, draft.scheduleType)
            assertEquals(schedule, draft.scheduleType.toSchedule(draft.schedule))
        }
    }

    @Test
    fun `special once and boot markers retain their type`() {
        listOf("@once" to TaskScheduleType.ONCE, "@once 1792245000" to TaskScheduleType.ONCE, "@boot" to TaskScheduleType.BOOT).forEach { (schedule, type) ->
            val draft = TaskInfo(schedule = schedule).toDraft()
            assertEquals(type, draft.scheduleType)
            assertEquals(schedule, draft.schedule)
            assertEquals(schedule, type.toSchedule(draft.schedule))
        }
    }
}
