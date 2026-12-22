package com.autopanel.core.data.security

import com.autopanel.core.data.remote.ApiClientRegistry
import com.autopanel.core.data.remote.ConnectionProfileKeyFactory
import com.autopanel.core.data.session.SessionSnapshot
import kotlinx.serialization.json.Json
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.TlsVersion
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.jsse.BCSSLSocket
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.bouncycastle.tls.AlertDescription
import org.bouncycastle.tls.TlsFatalAlertReceived
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.InetAddress
import java.net.Socket
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Security
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory

class ClientCertificateManagerTest {
    @get:Rule val temp = TemporaryFolder()
    private val manager = ClientCertificateManager()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val cipher = CredentialCipher { key }

    private fun config(path: String?, password: String?, ca: String?) =
        manager.createSslConfig(path, password?.let { cipher.protect(it.toCharArray()) }, ca)

    @Test
    fun `ML-DSA-65 authenticates with HTTP2 over TLS 1_3 without global providers`() {
        val providers = Security.getProviders().toList()
        val client = identity("ML-DSA-65")
        val server = identity("EC", server = true)
        server(server, client.root).use { listener ->
            val http = httpClient(listener, client, server.root)
            http.newCall(request(listener)).execute().use {
                assertEquals(200, it.code)
                assertEquals("TLSv1.3", it.handshake!!.tlsVersion.javaName)
                assertEquals(Protocol.HTTP_2, it.protocol)
            }
            assertEquals(client.leaf, listener.takeRequest(5, TimeUnit.SECONDS)!!.handshake!!.peerCertificates.first())
        }
        assertEquals(providers, Security.getProviders().toList())
    }

    @Test
    fun `only an explicitly authorized HTTP origin accepts cleartext with an ML-DSA identity`() {
        MockWebServer().use { listener ->
            listener.enqueue(MockResponse().setBody("ok"))
            listener.start(InetAddress.getByName("127.0.0.1"), 0)
            val url = "http://127.0.0.1:${listener.port}/"
            val profile = SessionSnapshot(
                host = url,
                certPath = export(identity("ML-DSA-65")).path,
                certPassword = cipher.protect(PASSWORD.toCharArray())
            )
            val registry = ApiClientRegistry(OkHttpClient(), Json, manager, ConnectionProfileKeyFactory())
            val refused = assertThrows(IllegalStateException::class.java) { registry.getOrCreate(url, profile) }
            assertEquals("当前服务器未授权使用不安全 HTTP", refused.message)
            assertEquals(0, listener.requestCount)

            val approved = profile.copy(allowInsecureHttp = true)
            val client = registry.getOrCreate(url, approved).okHttpClient
            assertTrue(ConnectionSpec.CLEARTEXT in client.connectionSpecs)
            assertEquals(listOf(TlsVersion.TLS_1_3), client.connectionSpecs.single { it.isTls }.tlsVersions)
            client.newCall(Request.Builder().url(url).build()).execute().use {
                assertEquals(200, it.code)
                assertNull(it.handshake)
            }
            assertThrows(IllegalStateException::class.java) { registry.getOrCreate(url, profile) }
            assertEquals(1, listener.requestCount)

            val secureUrl = url.replace("http://", "https://")
            val secure = registry.getOrCreate(secureUrl, approved.copy(host = secureUrl)).okHttpClient
            assertEquals(listOf(TlsVersion.TLS_1_3), secure.connectionSpecs.single().tlsVersions)
        }
    }

    @Test
    fun `ML-DSA certificate algorithm OIDs are recognized independently of key names`() {
        for (oid in listOf("2.16.840.1.101.3.4.3.17", "2.16.840.1.101.3.4.3.18", "2.16.840.1.101.3.4.3.19")) {
            assertTrue(isMlDsaAlgorithm(oid))
        }
        assertFalse(isMlDsaAlgorithm("1.2.840.113549.1.1.1"))
    }

    @Test
    fun `TLS 1_2 alone is refused even if server does not require client authentication`() {
        val client = identity("ML-DSA-65")
        val server = identity("EC", server = true)
        server(server, client.root, tls12Only = true).use { listener ->
            val http = httpClient(listener, client, server.root)
            assertEquals(listOf(TlsVersion.TLS_1_3), http.connectionSpecs.single().tlsVersions)
            (http.sslSocketFactory.createSocket() as SSLSocket).use {
                assertEquals(listOf("TLSv1.3"), it.enabledProtocols.toList())
            }
            val failure = assertThrows(TlsFatalAlertReceived::class.java) {
                http.newCall(request(listener)).execute().close()
            }
            assertEquals(AlertDescription.protocol_version, failure.alertDescription)
            assertEquals(0, listener.requestCount)
            httpClient(listener, null, server.root).newCall(request(listener)).execute().use {
                assertEquals("TLSv1.2", it.handshake!!.tlsVersion.javaName)
                assertEquals(200, it.code)
            }
        }
    }

    @Test
    fun `a valid ML-DSA client cannot authenticate an untrusted HTTPS server`() {
        val client = identity("ML-DSA-65")
        val server = identity("EC", server = true)
        server(server, client.root).use { listener ->
            val http = httpClient(listener, client, identity("EC", server = true).root)
            val failure = assertThrows(IOException::class.java) {
                http.newCall(request(listener)).execute().close()
            }
            assertTrue(generateSequence<Throwable>(failure) { it.cause }.any { it is CertificateException })
            assertEquals(0, listener.requestCount)
        }
    }

    @Test
    fun `RSA and EC stay on platform TLS and a CA alone never selects ML-DSA`() {
        assertNull(config(null, null, null))
        val platform = SSLContext.getInstance("TLS").apply { init(null, null, null) }.socketFactory.javaClass
        val server = identity("EC", server = true)
        val ca = temp.newFile().apply { writeBytes(server.root.encoded) }
        assertEquals(platform, config(null, null, ca.path)!!.socketFactory.javaClass)
        for (algorithm in listOf("RSA", "EC")) {
            val material = identity(algorithm)
            server(server, material.root).use { listener ->
                val client = httpClient(listener, material, server.root)
                assertEquals(platform, client.sslSocketFactory.javaClass)
                client.newCall(request(listener)).execute().use {
                    assertEquals(200, it.code)
                    assertEquals(TlsVersion.TLS_1_3, it.handshake!!.tlsVersion)
                }
                val handshake = listener.takeRequest(5, TimeUnit.SECONDS)!!.handshake!!
                assertEquals(material.leaf, handshake.peerCertificates.first())
            }
        }
    }

    @Test
    fun `wrong password and corrupt CA give distinct sanitized errors`() {
        val file = export(identity("ML-DSA-65"))
        val wrong = assertThrows(CertificatePasswordException::class.java) {
            config(file.path, "wrong-secret", null)
        }
        assertEquals("mTLS 证书密码错误或文件已损坏", wrong.message)
        assertFalse(wrong.message!!.contains("wrong-secret"))
        assertFalse(wrong.message!!.contains(file.path))
        val ca = assertThrows(TlsConfigurationException::class.java) {
            config(file.path, PASSWORD, temp.newFile().path)
        }
        assertEquals("无法加载私有 CA 证书，请检查证书文件", ca.message)
    }

    @Test
    fun `empty password PBES2 and missing password on a protected identity are distinct`() {
        val client = identity("ML-DSA-65")
        val empty = temp.newFile()
        // The JDK's default PKCS#12 writer uses PBES2. BC's default writer uses a different PBE.
        KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("client", client.pair.private, charArrayOf(), arrayOf(client.leaf, client.root))
            empty.outputStream().use { store(it, charArrayOf()) }
        }
        val unsupported = assertThrows(TlsConfigurationException::class.java) {
            config(empty.path, "", null)
        }
        assertTrue(unsupported.message!!.contains("不支持空密码"))
        val legacy = assertThrows(TlsConfigurationException::class.java) {
            manager.createSslConfig(empty.path, cipher.restore(cipher.encrypt("")), null)
        }
        assertEquals(unsupported.message, legacy.message)
        val protected = export(client)
        val missing = assertThrows(CertificatePasswordException::class.java) {
            config(protected.path, null, null)
        }
        assertEquals("mTLS 证书密码错误或文件已损坏", missing.message)
    }

    @Test
    fun `unsupported classic keys do not claim an ML-DSA problem`() {
        val unsupported = assertThrows(TlsConfigurationException::class.java) {
            config(export(identity("DSA")).path, PASSWORD, null)
        }
        assertEquals("不支持此 mTLS 证书的密钥或加密算法", unsupported.message)
    }

    @Test
    fun `multiple identities cannot silently select an ML-DSA key`() {
        val first = identity("ML-DSA-65")
        val second = identity("ML-DSA-65")
        val file = temp.newFile()
        keyStore(first).apply {
            setKeyEntry("second", second.pair.private, PASSWORD.toCharArray(), arrayOf(second.leaf, second.root))
            file.outputStream().use { store(it, PASSWORD.toCharArray()) }
        }
        val error = assertThrows(TlsConfigurationException::class.java) {
            config(file.path, PASSWORD, null)
        }
        assertTrue(error.message!!.contains("仅包含一个客户端身份"))
    }

    @Test
    fun `a mismatched ML-DSA certificate and key cannot create an identity`() {
        val first = identity("ML-DSA-65")
        val mismatched = first.copy(pair = identity("ML-DSA-65").pair)
        val file = export(mismatched)
        val error = assertThrows(TlsConfigurationException::class.java) {
            config(file.path, PASSWORD, null)
        }
        assertTrue(error.message!!.contains("不匹配"))
    }

    @Test
    fun `unsupported ML-DSA and missing private keys fail before connecting`() {
        val unsupported = assertThrows(TlsConfigurationException::class.java) {
            config(export(identity("ML-DSA-44")).path, PASSWORD, null)
        }
        assertTrue(unsupported.message!!.contains("仅支持 ML-DSA-65"))
        val noKey = assertThrows(TlsConfigurationException::class.java) {
            config(export(identity("EC"), certificateOnly = true).path, PASSWORD, null)
        }
        assertTrue(noKey.message!!.contains("缺少客户端私钥"))
    }

    private fun request(listener: MockWebServer) =
        Request.Builder().url("https://127.0.0.1:${listener.port}/").build()

    private fun httpClient(listener: MockWebServer, client: Identity?, ca: X509Certificate): OkHttpClient {
        val session = SessionSnapshot(
            host = request(listener).url.toString(),
            certPath = client?.let { export(it).path },
            certPassword = cipher.protect(PASSWORD.toCharArray()),
            customCaPath = temp.newFile().apply { writeBytes(ca.encoded) }.path
        )
        val base = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build()
        return ApiClientRegistry(base, Json, manager, ConnectionProfileKeyFactory())
            .getOrCreate(session.host!!, session).okHttpClient
    }

    private fun server(server: Identity, clientRoot: X509Certificate, tls12Only: Boolean = false): MockWebServer {
        val jsse = BouncyCastleJsseProvider(bc)
        val keys = KeyManagerFactory.getInstance("PKIX", jsse).apply {
            init(keyStore(server), PASSWORD.toCharArray())
        }
        val trust = TrustManagerFactory.getInstance("PKIX", jsse).apply {
            init(KeyStore.getInstance("PKCS12", bc).apply {
                load(null, null)
                setCertificateEntry("client-root", clientRoot)
            })
        }
        val ctx = SSLContext.getInstance("TLS", jsse).apply { init(keys.keyManagers, trust.trustManagers, null) }
        val delegate = ctx.socketFactory
        val factory = object : SSLSocketFactory() {
            override fun createSocket(socket: Socket, host: String, port: Int, close: Boolean): Socket {
                val result = delegate.createSocket(socket, host, port, close)
                val tls = result as BCSSLSocket
                tls.parameters = tls.parameters.apply {
                    protocols = arrayOf(if (tls12Only) "TLSv1.2" else "TLSv1.3")
                    signatureSchemes = arrayOf(
                        "mldsa65", "ecdsa_secp256r1_sha256", "rsa_pss_rsae_sha256", "rsa_pkcs1_sha256"
                    )
                }
                return result
            }
            override fun getDefaultCipherSuites() = delegate.defaultCipherSuites
            override fun getSupportedCipherSuites() = delegate.supportedCipherSuites
            override fun createSocket(h: String, p: Int) = error("Expected a layered socket")
            override fun createSocket(h: InetAddress, p: Int) = error("Expected a layered socket")
            override fun createSocket(h: String, p: Int, a: InetAddress, l: Int) = error("Expected a layered socket")
            override fun createSocket(h: InetAddress, p: Int, a: InetAddress, l: Int) = error("Expected a layered socket")
        }
        return MockWebServer().apply {
            useHttps(factory, false)
            if (!tls12Only) requireClientAuth()
            enqueue(MockResponse().setBody("ok"))
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
    }

    private data class Identity(val pair: KeyPair, val leaf: X509Certificate, val root: X509Certificate)

    private fun identity(algorithm: String, server: Boolean = false): Identity {
        val generator = KeyPairGenerator.getInstance(algorithm, bc)
        if (algorithm == "EC") generator.initialize(256)
        val issuer = generator.generateKeyPair()
        val leaf = generator.generateKeyPair()
        val signer = when (algorithm) {
            "EC" -> "SHA256withECDSA"
            "RSA" -> "SHA256withRSA"
            "DSA" -> "SHA256withDSA"
            else -> algorithm
        }
        val ca = X500Name("CN=Test root $algorithm")
        fun issue(pair: KeyPair, root: Boolean): X509Certificate {
            val now = System.currentTimeMillis()
            val builder = JcaX509v3CertificateBuilder(
                ca, if (root) BigInteger.ONE else BigInteger.TWO,
                Date(now - 60_000), Date(now + 3_600_000),
                if (root) ca else X500Name("CN=Test peer"), pair.public
            )
            builder.addExtension(Extension.basicConstraints, true, BasicConstraints(root))
            if (!root) {
                val purpose = if (server) KeyPurposeId.id_kp_serverAuth else KeyPurposeId.id_kp_clientAuth
                builder.addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(purpose))
                if (server) builder.addExtension(
                    Extension.subjectAlternativeName, false, GeneralNames(GeneralName(GeneralName.iPAddress, "127.0.0.1"))
                )
            }
            val signed = builder.build(JcaContentSignerBuilder(signer).setProvider(bc).build(issuer.private))
            return JcaX509CertificateConverter().setProvider(bc).getCertificate(signed)
        }
        return Identity(leaf, issue(leaf, false), issue(issuer, true))
    }

    private fun keyStore(id: Identity, certificateOnly: Boolean = false) = KeyStore.getInstance("PKCS12", bc).apply {
        load(null, null)
        if (certificateOnly) setCertificateEntry("cert", id.leaf)
        else setKeyEntry("key", id.pair.private, PASSWORD.toCharArray(), arrayOf(id.leaf, id.root))
    }

    private fun export(id: Identity, certificateOnly: Boolean = false): File = temp.newFile().apply {
        outputStream().use { keyStore(id, certificateOnly).store(it, PASSWORD.toCharArray()) }
    }

    private companion object {
        const val PASSWORD = "test-only"
        val bc = BouncyCastleProvider()
    }
}
