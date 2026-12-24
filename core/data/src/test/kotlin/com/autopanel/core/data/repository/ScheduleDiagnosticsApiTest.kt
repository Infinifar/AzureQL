package com.autopanel.core.data.repository

import com.autopanel.core.data.di.NetworkModule
import com.autopanel.core.data.remote.AutoPanelApiService
import com.autopanel.core.domain.DashboardException
import com.autopanel.core.domain.DashboardIssue
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import javax.inject.Provider

class ScheduleDiagnosticsApiTest {
    private val server = MockWebServer()
    private val api = Retrofit.Builder()
        .baseUrl(server.url("/"))
        .addConverterFactory(NetworkModule.provideJson().asConverterFactory("application/json".toMediaType()))
        .build().create(AutoPanelApiService::class.java)
    private val repository = DashboardRepositoryImpl(Provider { api }, mockk(relaxed = true))

    @After fun close() = server.shutdown()

    @Test
    fun `live system query preserves revision and accepts rows with only an observation time`() = runTest {
        val revision = "a".repeat(64)
        server.enqueue(MockResponse().setBody("""
            {"code":200,"data":{
                "rows":[{"task":3,"time":null,"observed":1700000000000,"reason":"pending","hasLog":false}],
                "total":26,"page":2,"pageSize":25,"revision":"$revision","changed":false,
                "summary":{"systemAudit":{"expected":31,"observed":30,"pending":true}},
                "zone":"Asia/Shanghai"
            }}
        """.trimIndent()))

        val page = repository.anomalies("system", "skipped", 1700000000300, 2, revision).getOrThrow()
        val url = requireNotNull(server.takeRequest().requestUrl)
        assertEquals("/api/dashboard/schedule-anomalies", url.encodedPath)
        assertEquals("true", url.queryParameter("live"))
        assertEquals("system", url.queryParameter("source"))
        assertEquals("skipped", url.queryParameter("kind"))
        assertEquals("1700000000300", url.queryParameter("at"))
        assertEquals("2", url.queryParameter("page"))
        assertEquals(revision, url.queryParameter("revision"))
        assertEquals(31, page.summary?.systemAudit?.expected)
        assertEquals("Asia/Shanghai", page.zone)
        assertNull(page.rows.single().time)
        assertEquals(1700000000000L, page.rows.single().observed)
    }

    @Test
    fun `expired and unavailable are distinct from a valid empty result`() = runTest {
        for ((status, issue) in listOf("expired" to DashboardIssue.EXPIRED, "unavailable" to DashboardIssue.UNAVAILABLE)) {
            server.enqueue(MockResponse().setBody("""{"code":200,"data":{"status":"$status"}}"""))
            val error = repository.anomalies("panel", "missing", 100, 1, null).exceptionOrNull()
            assertEquals(issue, (error as DashboardException).issue)
            assertNull(server.takeRequest().requestUrl?.queryParameter("revision"))
        }
        server.enqueue(MockResponse().setBody("""
            {"code":200,"data":{"rows":[],"page":1,"pageSize":25,"total":0,"revision":"${"c".repeat(64)}",
            "summary":{"audit":{"expected":12,"observed":12}}}}
        """.trimIndent()))
        val page = repository.anomalies("panel", "missing", 100, 1, null).getOrThrow()
        assertTrue(page.rows.isEmpty())
        assertEquals(12, page.summary?.audit?.observed)
    }

    @Test
    fun `http errors and permission failures are not presented as an empty list`() = runTest {
        for ((code, issue) in listOf(409 to DashboardIssue.UNAVAILABLE, 403 to DashboardIssue.ACCESS_DENIED, 404 to DashboardIssue.UNSUPPORTED)) {
            server.enqueue(MockResponse().setResponseCode(code))
            val error = repository.anomalies("system", "missing", 100, 1, null).exceptionOrNull()
            assertEquals(issue, (error as DashboardException).issue)
        }
        server.enqueue(MockResponse().setBody("""{"code":403}"""))
        assertEquals(DashboardIssue.ACCESS_DENIED, (repository.getOverview().exceptionOrNull() as DashboardException).issue)
    }

    @Test
    fun `invalid result never becomes a successful empty page`() = runTest {
        for (body in listOf("{}", """{"status":"unknown"}""", """{"rows":[],"total":5,"pageSize":0,"page":1,"revision":"abc"}""")) {
            server.enqueue(MockResponse().setBody("""{"code":200,"data":$body}"""))
            assertTrue(repository.anomalies("panel", "missing", 100, 1, null).isFailure)
        }
    }
}
