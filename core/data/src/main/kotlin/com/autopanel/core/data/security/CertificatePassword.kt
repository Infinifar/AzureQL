package com.autopanel.core.data.security

import com.autopanel.core.data.performance.performanceTrace
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.util.Base64
import java.util.function.Supplier
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Only the encrypted v1 value travels with a session, saved account or pending rollback. */
class CertificatePassword internal constructor(
    internal val encrypted: String,
    private val cipher: CredentialCipher
) {
    // Equality tracks the stored envelope, without accessing the key or comparing plaintext.
    override fun equals(other: Any?): Boolean = other is CertificatePassword && encrypted == other.encrypted

    override fun hashCode(): Int = encrypted.hashCode()

    override fun toString() = "[redacted]"

    internal fun <T> withChars(block: (CharArray) -> T): T {
        val password = try {
            cipher.decryptChars(encrypted)
        } catch (failure: Exception) {
            throw CertificatePasswordException("无法读取已保存的 mTLS 证书密码，请重新输入", failure)
        }
        return try {
            block(password)
        } finally {
            password.fill('\u0000')
        }
    }
}

/** Keep the existing Android Keystore envelope compatible with previously saved credentials. */
internal class CredentialCipher(private val key: Supplier<SecretKey>) {
    fun protect(password: CharArray): CertificatePassword? =
        if (password.isEmpty()) null else CertificatePassword(encrypt(CharBuffer.wrap(password)), this)

    fun restore(encrypted: String?): CertificatePassword? =
        encrypted?.let { CertificatePassword(it, this) }

    fun encrypt(value: String): String = encrypt(CharBuffer.wrap(value))

    // Each encryption uses a random IV. Preserve the original envelope on restore and save,
    // since it participates in the connection cache key.
    private fun encrypt(value: CharBuffer): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key.get())
        val encoder = Base64.getEncoder()
        val bytes = Charsets.UTF_8.encode(value)
        return try {
            val ciphertext = cipher.doFinal(bytes.array(), bytes.arrayOffset() + bytes.position(), bytes.remaining())
            "v1:${encoder.encodeToString(cipher.iv)}:${encoder.encodeToString(ciphertext)}"
        } finally {
            bytes.array().fill(0)
        }
    }

    fun decryptChars(value: String): CharArray {
        val bytes = decryptBytes(value)
        return try {
            val decoded = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes))
            try {
                CharArray(decoded.remaining()).also { decoded.get(it) }
            } finally {
                decoded.array().fill('\u0000')
            }
        } finally {
            bytes.fill(0)
        }
    }

    fun decryptString(value: String?): String? {
        if (value == null) return null
        return runCatching {
            val bytes = decryptBytes(value)
            try {
                String(bytes, Charsets.UTF_8)
            } finally {
                bytes.fill(0)
            }
        }.getOrNull()
    }

    private fun decryptBytes(value: String): ByteArray = performanceTrace("AzureQL:Keystore.decrypt") {
        val parts = value.split(':', limit = 3)
        require(parts.size == 3 && parts[0] == "v1")
        val decoder = Base64.getDecoder()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key.get(), GCMParameterSpec(128, decoder.decode(parts[1])))
        cipher.doFinal(decoder.decode(parts[2]))
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
