package org.libredrive.app.security

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

data class PkcePair(
    val codeVerifier: String,
    val codeChallenge: String,
    val state: String,
    val challengeMethod: String = "S256",
)

object PkceGenerator {
    private val secureRandom = SecureRandom()
    private val base64Encoder = Base64.getUrlEncoder().withoutPadding()

    fun generate(): PkcePair {
        val verifierBytes = ByteArray(64)
        secureRandom.nextBytes(verifierBytes)
        val verifier = base64Encoder.encodeToString(verifierBytes)

        val stateBytes = ByteArray(32)
        secureRandom.nextBytes(stateBytes)
        val state = base64Encoder.encodeToString(stateBytes)

        return PkcePair(
            codeVerifier = verifier,
            codeChallenge = computeS256Challenge(verifier),
            state = state,
        )
    }

    fun computeS256Challenge(codeVerifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(codeVerifier.toByteArray(StandardCharsets.US_ASCII))
        return base64Encoder.encodeToString(digest)
    }

    fun verifyState(expectedState: String, actualState: String?): Boolean {
        if (actualState.isNullOrEmpty() || expectedState.isEmpty()) return false
        return MessageDigest.isEqual(
            expectedState.toByteArray(StandardCharsets.UTF_8),
            actualState.toByteArray(StandardCharsets.UTF_8),
        )
    }
}
