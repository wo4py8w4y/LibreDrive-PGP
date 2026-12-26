package org.libredrive.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libredrive.app.domain.model.TokenBundle
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SoftwareAesGcmCipher : SecretCipher {
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val rng = SecureRandom()
    override val isHardwareBacked: Boolean = false

    override fun encrypt(plaintext: String): String {
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        return "${Base64.getEncoder().encodeToString(iv)}:${Base64.getEncoder().encodeToString(encrypted)}"
    }

    override fun decrypt(ciphertext: String): String {
        val parts = ciphertext.split(':')
        if (parts.size != 2) throw SecretDecryptionException("Malformed payload")
        return try {
            val iv = Base64.getDecoder().decode(parts[0])
            val payload = Base64.getDecoder().decode(parts[1])
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(payload), StandardCharsets.UTF_8)
        } catch (e: Exception) {
            throw SecretDecryptionException("Decrypt failed", e)
        }
    }
}

class SecureCipherAndTokenTest {

    @Test
    fun aesGcmRoundTrip_usesRandomIvAndRejectsTampering() {
        val cipher = SoftwareAesGcmCipher()
        val secret = """{"accessToken":"ya29.test-token","refreshToken":"1//test-refresh"}"""
        val enc1 = cipher.encrypt(secret)
        val enc2 = cipher.encrypt(secret)

        assertNotEquals("Same plaintext must produce different IV/ciphertext", enc1, enc2)
        assertEquals(secret, cipher.decrypt(enc1))
        assertEquals(secret, cipher.decrypt(enc2))

        // Tamper with ciphertext
        val parts = enc1.split(':')
        val tamperedPayload = Base64.getDecoder().decode(parts[1]).also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
        val tampered = "${parts[0]}:${Base64.getEncoder().encodeToString(tamperedPayload)}"
        var threw = false
        try {
            cipher.decrypt(tampered)
        } catch (_: SecretDecryptionException) {
            threw = true
        }
        assertTrue("Tampered ciphertext must fail authentication", threw)
    }

    @Test
    fun tokenBundle_expiryAndBufferCalculations() {
        val bundle = TokenBundle(
            accessToken = "tok",
            refreshToken = "ref",
            issuedAtEpochMs = 1_000_000L,
            expiresAtEpochMs = 4_600_000L, // 3600s
            scope = "https://www.googleapis.com/auth/drive",
        )
        assertEquals(3600L, bundle.totalLifetimeSeconds)
        assertEquals(1800L, bundle.remainingSeconds(2_800_000L))
        assertEquals(0.5f, bundle.remainingFraction(2_800_000L), 0.001f)
        assertFalse(bundle.isExpired(4_299_000L, bufferSeconds = 300L))
        assertTrue(bundle.isExpired(4_300_000L, bufferSeconds = 300L))
        assertEquals(0L, bundle.remainingSeconds(9_000_000L))
    }
}
