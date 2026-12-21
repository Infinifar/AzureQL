package com.autopanel.core.data.security

import java.io.File
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.NoSuchAlgorithmException
import java.security.UnrecoverableKeyException
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Builds TLS configuration from an optional PKCS#12 client identity and optional private CA.
 * System trust and hostname verification always remain enabled.
 */
@Singleton
class ClientCertificateManager @Inject constructor() {

    data class ClientSslConfig(
        val socketFactory: SSLSocketFactory,
        val trustManager: X509TrustManager
    )

    /**
     * Returns null when no custom TLS material is configured. Invalid files and passwords throw a
     * sanitized [TlsConfigurationException] so callers never silently retry without mTLS.
     */
    fun createSslConfig(
        certPath: String?,
        password: String?,
        customCaPath: String?
    ): ClientSslConfig? {
        if (certPath == null && customCaPath == null) return null

        val system = try {
            defaultTrustManager()
        } catch (e: Exception) {
            throw TlsConfigurationException("无法初始化系统证书校验", e)
        }
        val trustManager = customCaPath?.let {
            try {
                CompositeTrustManager(system, loadCustomTrustManager(it))
            } catch (e: Exception) {
                throw TlsConfigurationException("无法加载私有 CA 证书，请检查证书文件", e)
            }
        } ?: system

        val pass = password.orEmpty().toCharArray()
        return try {
            val file = certPath?.let(::File)
            val store = file?.let { loadPlatformIdentity(it, pass) }
            val sockets = if (file != null && store == null) {
                MlDsaClientTls.socketFactory(file, pass, trustManager)
            } else {
                platformSocketFactory(store, pass, trustManager)
            }
            ClientSslConfig(sockets, trustManager)
        } catch (e: TlsConfigurationException) {
            throw e
        } catch (e: Exception) {
            throw TlsConfigurationException(clientErrorMessage(e), e)
        } finally {
            pass.fill('\u0000')
        }
    }

    private fun platformSocketFactory(
        store: KeyStore?,
        pass: CharArray,
        trust: X509TrustManager
    ): SSLSocketFactory {
        val keys = store?.let { identity ->
            KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(identity, pass)
            }.keyManagers
        }
        return SSLContext.getInstance("TLS").apply { init(keys, arrayOf(trust), null) }.socketFactory
    }

    // Android can parse some ML-DSA keys without being able to use them for TLS.
    // Only a recognized platform identity may use the platform socket factory.
    private fun loadPlatformIdentity(file: File, pass: CharArray): KeyStore? {
        return try {
            val store = KeyStore.getInstance("PKCS12")
            file.inputStream().use { store.load(it, pass) }
            val aliases = store.aliases().asSequence().filter(store::isKeyEntry).toList()
            store.takeIf {
                aliases.isNotEmpty() && aliases.all { alias ->
                    when (store.getCertificate(alias)?.publicKey?.algorithm) {
                        "RSA", "RSASSA-PSS", "EC", "ECDSA", "DSA", "EdDSA", "Ed25519", "Ed448" -> true
                        else -> false
                    }
                }
            }
        } catch (_: Exception) {
            // Retry parsing only. The bundled provider independently verifies the PKCS#12.
            null
        }
    }

    private fun clientErrorMessage(error: Exception): String {
        val causes = generateSequence<Throwable>(error) { it.cause }.toList()
        return when {
            causes.any { it is IllegalArgumentException && it.message == "password empty" } ->
                "此 mTLS 文件不支持空密码，请设置非空密码后重新导出 .p12/.pfx"
            causes.any { it is InvalidKeyException || it.message.orEmpty().contains("unwrapping private key", true) } ->
                "无法解析 mTLS 私钥，请检查私钥编码和证书密码"
            causes.any { it is UnrecoverableKeyException || it.message.orEmpty().contains("mac invalid", true) } ->
                "mTLS 证书密码错误或文件已损坏"
            causes.any { it is NoSuchAlgorithmException } ->
                "不支持此 mTLS 证书的密钥或加密算法"
            else -> "无法加载 mTLS 客户端证书，请检查 .p12/.pfx 文件和密码"
        }
    }

    private fun defaultTrustManager(): X509TrustManager {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private fun loadCustomTrustManager(path: String): X509TrustManager {
        val certificates = File(path).inputStream().use {
            CertificateFactory.getInstance("X.509").generateCertificates(it)
        }
        require(certificates.isNotEmpty()) { "CA file contains no certificates" }

        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }
        certificates.forEachIndexed { index, certificate ->
            keyStore.setCertificateEntry("private-ca-$index", certificate)
        }
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(keyStore)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private class CompositeTrustManager(
        private val system: X509TrustManager,
        private val custom: X509TrustManager
    ) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
            system.checkClientTrusted(chain, authType)
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            try {
                system.checkServerTrusted(chain, authType)
            } catch (systemFailure: CertificateException) {
                try {
                    custom.checkServerTrusted(chain, authType)
                } catch (customFailure: CertificateException) {
                    customFailure.addSuppressed(systemFailure)
                    throw customFailure
                }
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> =
            system.acceptedIssuers + custom.acceptedIssuers
    }
}

class TlsConfigurationException(message: String, cause: Throwable? = null) : Exception(message, cause)
