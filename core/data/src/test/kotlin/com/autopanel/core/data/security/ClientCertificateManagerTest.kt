package com.autopanel.core.data.security

import okhttp3.OkHttpClient
import okhttp3.Request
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
import org.bouncycastle.jsse.BCSSLServerSocket
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Security
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread

class ClientCertificateManagerTest {
    @get:Rule val temp = TemporaryFolder()
    private val manager = ClientCertificateManager()

    @Test
    fun `ML-DSA-65 client and CA authenticate over TLS 1_3 without global providers`() {
        val providers = Security.getProviders().toList()
        val client = identity("ML-DSA-65")
        val server = identity("EC", server = true)
        val serverCa = temp.newFile().apply { writeBytes(server.root.encoded) }
        val config = manager.createSslConfig(export(client).path, PASSWORD, serverCa.path)!!
        val http = OkHttpClient.Builder().sslSocketFactory(config.socketFactory, config.trustManager).build()

        serverSocket(server, client.root).use { listener ->
            val peer = FutureTask {
                (listener.accept() as SSLSocket).use { socket ->
                    socket.soTimeout = 10_000
                    socket.startHandshake()
                    val input = socket.inputStream.bufferedReader()
                    while (!input.readLine().isNullOrEmpty()) { /* consume request headers */ }
                    socket.outputStream.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    socket.session.peerCertificates.first()
                }
            }
            thread(isDaemon = true) { peer.run() }
            val request = Request.Builder().url("https://127.0.0.1:${listener.localPort}/").build()
            http.newCall(request).execute().use {
                assertEquals(200, it.code)
                assertEquals("TLSv1.3", it.handshake!!.tlsVersion.javaName)
            }
            assertEquals(client.leaf, peer.get(10, TimeUnit.SECONDS))
        }
        assertEquals(providers, Security.getProviders().toList())
    }

    @Test
    fun `RSA and EC stay on platform TLS and a CA alone never selects ML-DSA`() {
        assertNull(manager.createSslConfig(null, null, null))
        val platform = SSLContext.getInstance("TLS").apply { init(null, null, null) }.socketFactory.javaClass
        for (algorithm in listOf("RSA", "EC")) {
            val material = identity(algorithm)
            val ca = temp.newFile().apply { writeBytes(material.root.encoded) }
            assertEquals(platform, manager.createSslConfig(export(material).path, PASSWORD, null)!!.socketFactory.javaClass)
            assertEquals(platform, manager.createSslConfig(null, null, ca.path)!!.socketFactory.javaClass)
        }
    }

    @Test
    fun `wrong password and corrupt CA give distinct sanitized errors`() {
        val file = export(identity("ML-DSA-65"))
        val wrong = assertThrows(TlsConfigurationException::class.java) {
            manager.createSslConfig(file.path, "wrong-secret", null)
        }
        assertTrue(wrong.message!!.contains("密码"))
        assertFalse(wrong.message!!.contains("wrong-secret"))
        assertFalse(wrong.message!!.contains(file.path))
        val ca = assertThrows(TlsConfigurationException::class.java) {
            manager.createSslConfig(file.path, PASSWORD, temp.newFile().path)
        }
        assertTrue(ca.message!!.contains("CA"))
    }

    @Test
    fun `a mismatched ML-DSA certificate and key cannot create an identity`() {
        val first = identity("ML-DSA-65")
        val mismatched = first.copy(pair = identity("ML-DSA-65").pair)
        val file = export(mismatched)
        val error = assertThrows(TlsConfigurationException::class.java) {
            manager.createSslConfig(file.path, PASSWORD, null)
        }
        assertTrue(error.message!!.contains("不匹配"))
    }

    @Test
    fun `unsupported ML-DSA and missing private keys fail before connecting`() {
        val unsupported = assertThrows(TlsConfigurationException::class.java) {
            manager.createSslConfig(export(identity("ML-DSA-44")).path, PASSWORD, null)
        }
        assertTrue(unsupported.message!!.contains("ML-DSA-65"))
        val noKey = assertThrows(TlsConfigurationException::class.java) {
            manager.createSslConfig(export(identity("EC"), certificateOnly = true).path, PASSWORD, null)
        }
        assertTrue(noKey.message!!.contains("私钥"))
    }

    private fun serverSocket(server: Identity, clientRoot: X509Certificate): SSLServerSocket {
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
        val socket = ctx.serverSocketFactory.createServerSocket(0, 1, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
        val tls = socket as BCSSLServerSocket
        tls.parameters = tls.parameters.apply {
            protocols = arrayOf("TLSv1.3")
            signatureSchemes = arrayOf("mldsa65", "ecdsa_secp256r1_sha256")
            needClientAuth = true
        }
        socket.soTimeout = 10_000
        return socket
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
