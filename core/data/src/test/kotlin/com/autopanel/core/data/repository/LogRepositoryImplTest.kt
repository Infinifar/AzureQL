package com.autopanel.core.data.repository

import com.autopanel.core.data.remote.AutoPanelApiService
import com.autopanel.core.model.LogChunkResponse
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Provider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import okhttp3.Headers
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import retrofit2.Call
import retrofit2.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogRepositoryImplTest {
    @Test
    fun `general log uses bounded 2_23 detail response in tail mode`() = runTest {
        val api = mockk<AutoPanelApiService>()
        coEvery {
            api.getLogDetail("worker.log", "cron", null, 65_536, true)
        } returns LogChunkResponse(
            code = 200,
            data = "latest lines",
            offset = 120,
            nextOffset = 132,
            total = 132,
            truncated = true
        )

        val result = LogRepositoryImpl(Provider { api })
            .getLogContent("worker.log", "cron")
            .getOrThrow()

        assertEquals("latest lines", result)
        coVerify(exactly = 1) {
            api.getLogDetail("worker.log", "cron", null, 65_536, true)
        }
    }

    @Test
    fun `system log reads truncation metadata and content`() = runTest {
        val api = mockk<AutoPanelApiService>()
        every { api.getSystemLog("2026-09-09", "2026-09-09", 1_048_576) } returns systemLogCall(
            Response.success(
                "hello".toResponseBody(),
                Headers.headersOf("X-QL-Log-Total", "2000000", "X-QL-Log-Truncated", "true")
            )
        )
        val result = LogRepositoryImpl(Provider { api }).getSystemLog("2026-09-09").getOrThrow()

        assertEquals("hello", result.content)
        assertEquals(2_000_000, result.totalBytes)
        assertTrue(result.truncated)
    }

    @Test
    fun `system log accepts an empty successful response`() = runTest {
        val api = mockk<AutoPanelApiService>()
        every { api.getSystemLog("2026-09-08", "2026-09-08", 1_048_576) } returns
            systemLogCall(Response.success("".toResponseBody()))

        val result = LogRepositoryImpl(Provider { api }).getSystemLog("2026-09-08").getOrThrow()

        assertEquals("", result.content)
        assertFalse(result.truncated)
    }

    @Test
    fun `system log enforces client byte limit when server ignores it`() = runTest {
        val api = mockk<AutoPanelApiService>()
        every { api.getSystemLog("2026-09-07", "2026-09-07", 4) } returns
            systemLogCall(Response.success("abcdef".toResponseBody()))

        val result = LogRepositoryImpl(Provider { api }).getSystemLog("2026-09-07", limit = 4).getOrThrow()

        assertEquals("abcd", result.content)
        assertTrue(result.truncated)
    }

    @Test
    fun `system log does not retry invalid 2_23 request`() = runTest {
        val api = mockk<AutoPanelApiService>()
        every { api.getSystemLog("2026-09-06", "2026-09-06", 1_048_576) } returns
            systemLogCall(Response.error(400, "unsupported query".toResponseBody()))

        val result = LogRepositoryImpl(Provider { api }).getSystemLog("2026-09-06")

        assertTrue(result.isFailure)
        verify(exactly = 1) {
            api.getSystemLog("2026-09-06", "2026-09-06", 1_048_576)
        }
    }

    @Test
    fun `system log preserves caller cancellation`() = runTest {
        val api = mockk<AutoPanelApiService>()
        every { api.getSystemLog(any(), any(), any()) } throws CancellationException("cancelled")
        val repository = LogRepositoryImpl(Provider { api })

        var propagated = false
        try {
            repository.getSystemLog("2026-09-09")
        } catch (_: CancellationException) {
            propagated = true
        }

        assertTrue(propagated)
    }

    @Test
    fun `cancelling a system log read cancels the call and closes its body`() = runTest {
        val readStarted = CompletableDeferred<Unit>()
        val callCancelled = CountDownLatch(1)
        val bodyClosed = CompletableDeferred<Unit>()
        val body = object : ResponseBody() {
            private val stream = object : Source {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    readStarted.complete(Unit)
                    check(callCancelled.await(5, TimeUnit.SECONDS)) { "Streaming call was not cancelled" }
                    throw IOException("cancelled during read")
                }

                override fun timeout(): Timeout = Timeout.NONE
                override fun close() {
                    bodyClosed.complete(Unit)
                }
            }.buffer()

            override fun contentType() = null
            override fun contentLength() = -1L
            override fun source() = stream
        }
        val call = systemLogCall(Response.success(body))
        every { call.cancel() } answers { callCancelled.countDown() }
        val api = mockk<AutoPanelApiService>()
        every { api.getSystemLog(any(), any(), any()) } returns call
        val repository = LogRepositoryImpl(Provider { api })

        val load = async { repository.getSystemLog("2026-09-09") }
        readStarted.await()
        load.cancelAndJoin()

        verify(exactly = 1) { call.cancel() }
        assertTrue(bodyClosed.isCompleted)
    }

    @Test
    fun `log reads preserve caller cancellation`() = runTest {
        val api = mockk<AutoPanelApiService>()
        coEvery { api.getLogFiles() } throws CancellationException("cancelled")
        val repository = LogRepositoryImpl(Provider { api })

        var cancellationPropagated = false
        try {
            repository.getLogFiles()
        } catch (_: CancellationException) {
            cancellationPropagated = true
        }

        assertTrue(cancellationPropagated)
    }

    private fun systemLogCall(response: Response<ResponseBody>): Call<ResponseBody> =
        mockk { every { execute() } returns response }
}
