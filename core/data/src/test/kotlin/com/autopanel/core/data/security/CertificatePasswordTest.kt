package com.autopanel.core.data.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator

class CertificatePasswordTest {
    private val key = KeyGenerator.getInstance("AES").generateKey()

    @Test
    fun `previous v1 records are read lazily without repopulating plain strings`() {
        val original = "密碼 🗝️ é"
        val legacy = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        val encoder = Base64.getEncoder()
        val record = "v1:" + encoder.encodeToString(legacy.iv) + ":" +
            encoder.encodeToString(legacy.doFinal(original.toByteArray()))
        var reads = 0
        val cipher = CredentialCipher {
            reads++
            key
        }
        val restored = cipher.restore(record)!!
        assertEquals(0, reads)
        assertEquals(record, restored.encrypted)
        assertEquals("[redacted]", restored.toString())
        val observed = restored.withChars {
            assertArrayEquals(original.toCharArray(), it)
            it
        }
        assertEquals(1, reads)
        assertTrue(observed.all { it == '\u0000' })
        assertEquals(original, cipher.decryptString(record))
    }

    @Test
    fun `envelope equality survives a reload without consulting the keystore`() {
        val cipher = CredentialCipher { key }
        val password = cipher.protect("password".toCharArray())!!
        val restored = CredentialCipher { error("must not decrypt") }.restore(password.encrypted)!!
        assertEquals(password, restored)
        assertEquals(password.hashCode(), restored.hashCode())
        assertEquals(
            SecureCredentialStore.Credentials(certificatePassword = password),
            SecureCredentialStore.Credentials(certificatePassword = restored)
        )
        assertNotEquals(password, cipher.protect("password".toCharArray()))
    }

    @Test
    fun `temporary characters are cleared on failure and retries still work`() {
        val cipher = CredentialCipher { key }
        val secret = cipher.protect("password".toCharArray())!!
        lateinit var observed: CharArray
        assertThrows(IllegalStateException::class.java) {
            secret.withChars {
                observed = it
                error("failed to build client")
            }
        }
        assertTrue(observed.all { it == '\u0000' })
        cipher.restore(secret.encrypted)!!.withChars { assertArrayEquals("password".toCharArray(), it) }
        assertNull(cipher.protect(charArrayOf()))
        assertNull(cipher.restore(null))
    }

    @Test
    fun `unreadable saved passwords fail closed before opening the certificate`() {
        val original = CredentialCipher { key }.protect("sensitive".toCharArray())!!
        val otherKey = KeyGenerator.getInstance("AES").generateKey()
        val cipher = CredentialCipher { otherKey }
        for (record in listOf(original.encrypted, "invalid")) {
            val error = assertThrows(CertificatePasswordException::class.java) {
                ClientCertificateManager().createSslConfig("private.p12", cipher.restore(record), null)
            }
            assertEquals("无法读取已保存的 mTLS 证书密码，请重新输入", error.message)
        }
    }
}
