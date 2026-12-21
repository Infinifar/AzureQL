package com.autopanel.core.data.security

import org.bouncycastle.jcajce.interfaces.MLDSAPrivateKey
import org.bouncycastle.jcajce.spec.MLDSAParameterSpec
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.jsse.BCSSLSocket
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/** Explicit providers leave Android's process-wide provider order and other accounts untouched. */
internal object MlDsaClientTls {
    private val crypto = BouncyCastleProvider()
    private val jsse = BouncyCastleJsseProvider(crypto)

    fun socketFactory(file: File, pass: CharArray, trust: X509TrustManager): SSLSocketFactory {
        val store = KeyStore.getInstance("PKCS12", crypto)
        file.inputStream().use { store.load(it, pass) }
        val aliases = store.aliases().asSequence().filter(store::isKeyEntry).toList()
        if (aliases.isEmpty()) {
            throw TlsConfigurationException("mTLS 文件缺少客户端私钥，请导入包含私钥的 .p12/.pfx 文件")
        }
        val alias = aliases.singleOrNull()
            ?: throw TlsConfigurationException("请为每个账户单独导出一份仅包含一个客户端身份的 mTLS 文件")
        val key = store.getKey(alias, pass) as? MLDSAPrivateKey
        if (key == null || key.parameterSpec != MLDSAParameterSpec.ml_dsa_65) {
            throw TlsConfigurationException("无法使用此 mTLS 私钥，请检查算法和编码。ML-DSA 仅支持 ML-DSA-65")
        }
        val certificate = store.getCertificate(alias)
            ?: throw TlsConfigurationException("mTLS 文件缺少对应的客户端证书")
        if (!key.publicKey.encoded.contentEquals(certificate.publicKey.encoded)) {
            throw TlsConfigurationException("mTLS 客户端证书与私钥不匹配")
        }

        val keys = KeyManagerFactory.getInstance("PKIX", jsse)
        keys.init(store, pass)
        val context = SSLContext.getInstance("TLS", jsse)
        context.init(keys.keyManagers, arrayOf(trust), null)
        return MlDsaSocketFactory(context.socketFactory)
    }
}

private class MlDsaSocketFactory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {
    // BCJSSE requires explicit opt-in. Keep the usual HTTPS signature schemes available
    // for the server's certificate chain and CertificateVerify, independently of the client key.
    private fun configure(socket: Socket): Socket {
        val tls = socket as BCSSLSocket
        tls.parameters = tls.parameters.apply {
            protocols = arrayOf("TLSv1.3")
            endpointIdentificationAlgorithm = "HTTPS"
            signatureSchemes = arrayOf(
                "mldsa65", "ed25519", "ed448",
                "ecdsa_secp256r1_sha256", "ecdsa_secp384r1_sha384", "ecdsa_secp521r1_sha512",
                "rsa_pss_rsae_sha256", "rsa_pss_rsae_sha384", "rsa_pss_rsae_sha512",
                "rsa_pss_pss_sha256", "rsa_pss_pss_sha384", "rsa_pss_pss_sha512",
                "rsa_pkcs1_sha256", "rsa_pkcs1_sha384", "rsa_pkcs1_sha512"
            )
        }
        return socket
    }

    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
    override fun createSocket(): Socket = configure(delegate.createSocket())
    override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
        configure(delegate.createSocket(s, host, port, autoClose))
    override fun createSocket(host: String, port: Int): Socket = configure(delegate.createSocket(host, port))
    override fun createSocket(host: InetAddress, port: Int): Socket = configure(delegate.createSocket(host, port))
    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket =
        configure(delegate.createSocket(host, port, local, localPort))
    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket =
        configure(delegate.createSocket(host, port, local, localPort))
}
