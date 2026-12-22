package com.autopanel.core.data.remote

import com.autopanel.core.data.security.CertificatePassword
import com.autopanel.core.data.security.ClientCertificateManager
import com.autopanel.core.data.security.CredentialCipher
import com.autopanel.core.data.security.TlsConfigurationException
import com.autopanel.core.data.session.SessionSnapshot
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

class ApiClientRegistryTest {
    private val certificateManager = mockk<ClientCertificateManager>()
    private lateinit var registry: ApiClientRegistry

    @Before
    fun setUp() {
        every { certificateManager.createSslConfig(null, null, null) } returns null
        registry = ApiClientRegistry(
            baseOkHttpClient = OkHttpClient(),
            json = Json { ignoreUnknownKeys = true },
            certificateManager = certificateManager,
            keyFactory = ConnectionProfileKeyFactory()
        )
    }

    @Test
    fun `sixty requests reuse one client and token is not part of key`() {
        val initial = SessionSnapshot(
            host = "https://example.com",
            token = "token-0"
        )

        val clients = (0 until 60).map { index ->
            registry.getOrCreate(
                host = initial.host!!,
                session = initial.copy(token = "token-$index")
            )
        }

        clients.drop(1).forEach { assertSame(clients.first(), it) }
        assertEquals(
            ApiClientBuildMetrics(okHttpBuilds = 1, retrofitBuilds = 1),
            registry.buildMetrics()
        )
    }

    @Test
    fun `parallel first access creates one client`() = runTest {
        val session = SessionSnapshot(host = "https://example.com")

        val clients = withContext(Dispatchers.Default) {
            (0 until 20).map {
                async { registry.getOrCreate(session.host!!, session) }
            }.awaitAll()
        }

        clients.drop(1).forEach { assertSame(clients.first(), it) }
        assertEquals(1, registry.buildMetrics().retrofitBuilds)
    }

    @Test
    fun `slow certificate loading does not block another host or restore an invalidated client`() {
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        val password = mockk<CertificatePassword>(relaxed = true)
        val slow = SessionSnapshot(host = "https://slow.example.com", certPassword = password)
        val other = SessionSnapshot(host = "https://other.example.com")
        every { certificateManager.createSslConfig(null, password, null) } answers {
            started.countDown()
            check(resume.await(10, TimeUnit.SECONDS))
            null
        }
        try {
            val first = pool.submit<CachedClient> { registry.getOrCreate(slow.host!!, slow) }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val next = pool.submit<CachedClient> {
                registry.invalidateHost(slow.host!!)
                registry.getOrCreate(other.host!!, other)
            }
            val independent = next.get(5, TimeUnit.SECONDS)
            resume.countDown()
            assertNotSame(first.get(5, TimeUnit.SECONDS), registry.getOrCreate(slow.host!!, slow))
            assertSame(independent, registry.getOrCreate(other.host!!, other))
            assertEquals(3, registry.buildMetrics().okHttpBuilds)
        } finally {
            resume.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun `restoring the same sealed password reuses the client without opening it`() {
        val file = File.createTempFile("identity", ".p12")
        try {
            val key = KeyGenerator.getInstance("AES").generateKey()
            val cipher = CredentialCipher { key }
            val initial = cipher.protect("first".toCharArray())!!
            val restored = CredentialCipher { error("cache must not read the key") }.restore(initial.encrypted)
            val updated = cipher.protect("second".toCharArray())
            val host = "https://panel.example.com"
            val session = SessionSnapshot(host = host, certPath = file.path, certPassword = initial)
            every { certificateManager.createSslConfig(file.path, any(), null) } returns null
            val client = registry.getOrCreate(host, session)
            assertSame(client, registry.getOrCreate(host, session.copy(certPassword = restored, connectionRevision = 1)))
            assertNotSame(client, registry.getOrCreate(host, session.copy(certPassword = updated)))
            assertEquals(2, registry.buildMetrics().okHttpBuilds)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `failed profile builds are not cached`() {
        val host = "https://retry.example.com"
        val session = SessionSnapshot(host = host)
        every { certificateManager.createSslConfig(null, null, null) } throws
            TlsConfigurationException("invalid identity") andThen null
        assertThrows(TlsConfigurationException::class.java) { registry.getOrCreate(host, session) }
        val retried = registry.getOrCreate(host, session)
        assertSame(retried, registry.getOrCreate(host, session))
        assertEquals(1, registry.buildMetrics().okHttpBuilds)
    }

    @Test
    fun `host change creates a separate client`() {
        val first = registry.getOrCreate(
            host = "https://one.example.com",
            session = SessionSnapshot(host = "https://one.example.com")
        )
        val second = registry.getOrCreate(
            host = "https://two.example.com",
            session = SessionSnapshot(host = "https://two.example.com", connectionRevision = 1)
        )

        assertNotSame(first, second)
        assertEquals(2, registry.buildMetrics().retrofitBuilds)
    }

    @Test
    fun `connection generation without material change reuses existing key`() {
        val session = SessionSnapshot(host = "https://example.com")
        val first = registry.getOrCreate(session.host!!, session)
        val second = registry.getOrCreate(
            session.host,
            session.copy(connectionRevision = session.connectionRevision + 1)
        )

        assertSame(first, second)
        assertEquals(1, registry.buildMetrics().retrofitBuilds)
    }
}
