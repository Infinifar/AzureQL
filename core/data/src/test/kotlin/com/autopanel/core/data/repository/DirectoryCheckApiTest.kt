package com.autopanel.core.data.repository

import com.autopanel.core.data.di.NetworkModule
import com.autopanel.core.data.remote.AutoPanelApiService
import com.autopanel.core.model.DirectoryPage
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class DirectoryCheckApiTest {
    private val server = MockWebServer()
    private val api = Retrofit.Builder()
        .baseUrl(server.url("/"))
        .addConverterFactory(NetworkModule.provideJson().asConverterFactory("application/json".toMediaType()))
        .build().create(AutoPanelApiService::class.java)
    private val cached = DirectoryPage(
        code = 200, data = listOf("old"), versions = listOf(listOf("", "v1"), listOf("sub", null))
    )

    @After fun close() = server.shutdown()

    @Test
    fun `script refresh posts the cached versions with nullable entries`() = runTest {
        server.enqueue(MockResponse().setBody("""{"code":200,"current":true}"""))
        val page = directoryPage(cached, null, { it }, api::checkScriptEntries) { error("unnecessary reload") }
        assertEquals(cached, page.getOrThrow())
        assertRequest("/api/scripts/entries/check")
    }

    @Test
    fun `log refresh accepts a stale directory response`() = runTest {
        server.enqueue(MockResponse().setBody("""{"code":200,"current":false}"""))
        val fresh = cached.copy(data = listOf("new"))
        val page = directoryPage(cached, null, { it }, api::checkLogEntries) { fresh }
        assertEquals(fresh, page.getOrThrow())
        assertRequest("/api/logs/entries/check")
    }

    private fun assertRequest(path: String) {
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals(path, request.path)
        assertEquals("""[["","v1"],["sub",null]]""", request.body.readUtf8())
    }
}
