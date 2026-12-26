package org.libredrive.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PkceGeneratorTest {

    @Test
    fun rfc7636_s256TestVector_matchesSpecification() {
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        val expectedChallenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        assertEquals(expectedChallenge, PkceGenerator.computeS256Challenge(verifier))
    }

    @Test
    fun generatedPair_hasValidLengthCharsetAndChallenge() {
        val pair = PkceGenerator.generate()
        assertTrue(pair.codeVerifier.length in 43..128)
        assertTrue(pair.codeVerifier.matches(Regex("^[A-Za-z0-9_-]+$")))
        assertEquals("S256", pair.challengeMethod)
        assertEquals(PkceGenerator.computeS256Challenge(pair.codeVerifier), pair.codeChallenge)
        assertTrue(pair.state.length >= 32)
        assertFalse(pair.codeChallenge.contains('='))
    }

    @Test
    fun generatedPairs_areUnique() {
        val first = PkceGenerator.generate()
        val second = PkceGenerator.generate()
        assertNotEquals(first.codeVerifier, second.codeVerifier)
        assertNotEquals(first.state, second.state)
    }

    @Test
    fun verifyState_constantTimeEquality() {
        assertTrue(PkceGenerator.verifyState("abc123XYZ", "abc123XYZ"))
        assertFalse(PkceGenerator.verifyState("abc123XYZ", "abc123XYz"))
        assertFalse(PkceGenerator.verifyState("abc123XYZ", null))
        assertFalse(PkceGenerator.verifyState("", ""))
    }
}
