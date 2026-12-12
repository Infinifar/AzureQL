package com.autopanel.core.data.remote

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.Proxy

class LocalNetworkAccessTest {
    @Test
    fun `direct and DNS resolved local requests fail until granted and recheck on revocation`() {
        MockWebServer().use { server ->
            var granted = false
            val local = InetAddress.getByName("127.0.0.1")
            val access = LocalNetworkAccess(
                enforced = true,
                permissionGranted = { granted },
                isLocalName = { false },
                isLocalAddress = { it == local }
            )
            val client = access.configure(OkHttpClient.Builder(), object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = listOf(local)
            }).build()
            val literal = Request.Builder().url(server.url("/").newBuilder().host("127.0.0.1").build()).build()
            val hostname = literal.newBuilder().url(literal.url.newBuilder().host("panel.example").build()).build()

            assertThrows(LocalNetworkPermissionException::class.java) { client.newCall(literal).execute() }
            assertTrue(access.permissionNeeded.value)
            assertEquals(0, server.requestCount)
            granted = true
            access.dismissNotice()
            server.enqueue(MockResponse().setBody("ready").addHeader("Connection", "close"))
            client.newCall(hostname).execute().use { assertEquals("ready", it.body?.string()) }
            granted = false

            assertThrows(LocalNetworkPermissionException::class.java) { client.newCall(hostname).execute() }
            assertTrue(access.permissionNeeded.value)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `local service name fails before DNS but same-device and previous Android connections are allowed`() {
        MockWebServer().use { server ->
            val active = LocalNetworkAccess(true, { false }, { it.endsWith(".local") }, { false })
            var resolved = false
            val activeClient = active.configure(OkHttpClient.Builder(), object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    resolved = true
                    return listOf(InetAddress.getByName("127.0.0.1"))
                }
            }).build()
            val localName = server.url("/").newBuilder().host("nas.local").build()
            assertThrows(LocalNetworkPermissionException::class.java) {
                activeClient.newCall(Request.Builder().url(localName).build()).execute()
            }
            assertFalse(resolved)

            server.enqueue(MockResponse())
            activeClient.newCall(Request.Builder().url(server.url("/")).build()).execute().close()
            assertEquals(1, server.requestCount)

            val legacy = LocalNetworkAccess(false, { false }, { true }, { true })
            assertTrue(legacy.checkOrNotify())
            assertFalse(legacy.permissionNeeded.value)
        }
    }

    @Test
    fun `failed address fallback preserves the permission error without warning on a usable route`() {
        val address = InetAddress.getByName("127.0.0.1")
        val alternate = InetAddress.getByName("127.0.0.2")
        MockWebServer().use { server ->
            server.start(address, 0)
            val request = Request.Builder().url(server.url("/").newBuilder().host("panel.example").build()).build()
            for (routes in listOf(listOf(address, alternate), listOf(alternate, address))) {
                val access = LocalNetworkAccess(true, { false }, { false }, { it == address })
                val client = access.configure(OkHttpClient.Builder().proxy(Proxy.NO_PROXY), object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> = routes
                }).build()
                assertThrows(LocalNetworkPermissionException::class.java) { client.newCall(request).execute() }
                assertTrue(access.permissionNeeded.value)
            }

            val access = LocalNetworkAccess(true, { false }, { false }, { it == alternate })
            val client = access.configure(OkHttpClient.Builder().proxy(Proxy.NO_PROXY), object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = listOf(alternate, address)
            }).build()
            server.enqueue(MockResponse())
            client.newCall(request).execute().use { assertEquals(200, it.code) }
            assertFalse(access.permissionNeeded.value)
            assertEquals(1, server.requestCount)
        }
    }
}
