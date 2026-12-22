package com.autopanel.core.data.security

import java.io.File
import java.io.IOException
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
        val trustManager: X509TrustManager,
        val tls13Only: Boolean = false
    )

    /**
     * Returns null when no custom TLS material is configured. Invalid files and passwords throw a
     * sanitized [TlsConfigurationException] so callers never silently retry without mTLS.
     */
    fun createSslConfig(
        certPath: String?,
        password: CertificatePassword?,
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

        fun configure(pass: CharArray): ClientSslConfig = try {
            if (certPath == null) {
                ClientSslConfig(platformSocketFactory(null, pass, trustManager), trustManager)
            } else {
                loadIdentity(File(certPath), pass, trustManager)
            }
        } catch (e: TlsConfigurationException) {
            throw e
        } catch (e: Exception) {
            throw clientError(e, pass.isEmpty())
        }
        return if (certPath == null || password == null) configure(charArrayOf()) else password.withChars(::configure)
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

    private fun loadIdentity(file: File, pass: CharArray, trust: X509TrustManager): ClientSslConfig {
        // Parse once with a provider that understands every supported ML-DSA private key encoding.
        val store = try {
            MlDsaClientTls.readIdentity(file, pass)
        } catch (failure: IOException) {
            // Keep platform compatibility for legacy classic files, including some empty-password PBE.
            if (failure.cause is UnrecoverableKeyException) throw failure
            val classic = try {
                KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, pass) } }
            } catch (platformFailure: Exception) {
                failure.addSuppressed(platformFailure)
                throw failure
            }
            return configureIdentity(classic, pass, trust, failure)
        }
        return configureIdentity(store, pass, trust)
    }

    private fun configureIdentity(
        store: KeyStore,
        pass: CharArray,
        trust: X509TrustManager,
        fallbackCause: IOException? = null
    ): ClientSslConfig {
        val aliases = store.aliases().asSequence().filter(store::isKeyEntry).toList()
        if (aliases.isEmpty()) throw TlsConfigurationException(MISSING_CLIENT_KEY)
        var mlDsa = false
        for (alias in aliases) {
            // Android may decode a seed-only key without supporting ML-DSA in TLS.
            when (val algorithm = store.getCertificate(alias)?.publicKey?.algorithm?.uppercase()) {
                "RSA", "RSASSA-PSS", "EC", "ECDSA", "EDDSA", "ED25519", "ED448" -> Unit
                null -> throw TlsConfigurationException("mTLS 文件缺少对应的客户端证书")
                else -> {
                    if (!isMlDsaAlgorithm(algorithm)) throw TlsConfigurationException(UNSUPPORTED_CLIENT_ALGORITHM)
                    mlDsa = true
                }
            }
        }
        if (mlDsa) {
            if (fallbackCause != null) throw fallbackCause
            val alias = aliases.singleOrNull()
                ?: throw TlsConfigurationException("请为每个账户单独导出一份仅包含一个客户端身份的 mTLS 文件")
            val sockets = MlDsaClientTls.socketFactory(store, alias, pass, trust)
            return ClientSslConfig(sockets, trust, tls13Only = true)
        }
        return ClientSslConfig(platformSocketFactory(store, pass, trust), trust)
    }

    private fun clientError(error: Exception, emptyPassword: Boolean): TlsConfigurationException {
        val causes = generateSequence<Throwable>(error) { it.cause }.toList()
        return when {
            causes.any { it is InvalidKeyException } ->
                TlsConfigurationException("无法解析 mTLS 私钥，请检查私钥编码和证书密码", error)
            causes.any { it is UnrecoverableKeyException } ->
                CertificatePasswordException("mTLS 证书密码错误或文件已损坏", error)
            causes.any { it is NoSuchAlgorithmException } ->
                TlsConfigurationException(UNSUPPORTED_CLIENT_ALGORITHM, error)
            emptyPassword && error is IOException && error.cause is IllegalArgumentException ->
                CertificatePasswordException("此 mTLS 文件不支持空密码，请设置非空密码后重新导出 .p12/.pfx", error)
            else -> TlsConfigurationException("无法加载 mTLS 客户端证书，请检查 .p12/.pfx 文件和密码", error)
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

internal const val MISSING_CLIENT_KEY = "mTLS 文件缺少客户端私钥，请导入包含私钥的 .p12/.pfx 文件"
internal const val UNSUPPORTED_CLIENT_ALGORITHM = "不支持此 mTLS 证书的密钥或加密算法"

open class TlsConfigurationException(message: String, cause: Throwable? = null) : Exception(message, cause)

class CertificatePasswordException(message: String, cause: Throwable? = null) :
    TlsConfigurationException(message, cause)
