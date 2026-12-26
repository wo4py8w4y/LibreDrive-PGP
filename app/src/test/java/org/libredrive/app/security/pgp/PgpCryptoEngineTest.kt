package org.libredrive.app.security.pgp

import org.bouncycastle.asn1.nist.NISTNamedCurves
import org.bouncycastle.bcpg.ArmoredOutputStream
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags
import org.bouncycastle.crypto.generators.ECKeyPairGenerator
import org.bouncycastle.crypto.generators.RSAKeyPairGenerator
import org.bouncycastle.crypto.params.ECKeyGenerationParameters
import org.bouncycastle.crypto.params.ECNamedDomainParameters
import org.bouncycastle.crypto.params.RSAKeyGenerationParameters
import org.bouncycastle.openpgp.PGPKeyRingGenerator
import org.bouncycastle.openpgp.PGPPublicKey
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPSignatureSubpacketGenerator
import org.bouncycastle.openpgp.operator.bc.BcPGPKeyPair
import org.bouncycastle.openpgp.operator.bc.BcPBESecretKeyEncryptorBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPContentSignerBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Date

data class TestPgpKeyBundle(
    val publicKeyArmored: String,
    val secretKeyArmored: String,
    val publicKeyBinary: ByteArray,
    val passphrase: String,
)

/**
 * Test-only ephemeral OpenPGP keypair generator for JVM unit tests.
 * Production code under src/main contains ZERO key generation.
 */
object TestPgpKeyFactory {
    private val rng = SecureRandom()

    @Suppress("DEPRECATION")
    fun generateRsaKeyPair(
        userId: String = "Ada Lovelace <ada@example.org>",
        passphrase: String = "test-passphrase-123",
    ): TestPgpKeyBundle {
        val rsaGen = RSAKeyPairGenerator()
        rsaGen.init(RSAKeyGenerationParameters(BigInteger.valueOf(0x10001), rng, 2048, 80))
        val masterPair = BcPGPKeyPair(PGPPublicKey.RSA_GENERAL, rsaGen.generateKeyPair(), Date())
        return buildBundle(masterPair, null, userId, passphrase)
    }

    @Suppress("DEPRECATION")
    fun generateEcdhP256KeyPair(
        userId: String = "Grace Hopper <grace@example.org>",
        passphrase: String = "ec-pass-456",
    ): TestPgpKeyBundle {
        val curveOid = NISTNamedCurves.getOID("P-256")
        val curve = NISTNamedCurves.getByOID(curveOid)
        val domain = ECNamedDomainParameters(curveOid, curve.curve, curve.g, curve.n, curve.h, curve.seed)
        val ecGen = ECKeyPairGenerator()
        ecGen.init(ECKeyGenerationParameters(domain, rng))
        val masterPair = BcPGPKeyPair(PGPPublicKey.ECDSA, ecGen.generateKeyPair(), Date())
        val encSubPair = BcPGPKeyPair(PGPPublicKey.ECDH, ecGen.generateKeyPair(), Date())
        return buildBundle(masterPair, encSubPair, userId, passphrase)
    }

    private fun buildBundle(
        masterPair: BcPGPKeyPair,
        encSubPair: BcPGPKeyPair?,
        userId: String,
        passphrase: String,
    ): TestPgpKeyBundle {
        val sha1Calc = BcPGPDigestCalculatorProvider().get(HashAlgorithmTags.SHA1)
        val signer = BcPGPContentSignerBuilder(masterPair.publicKey.algorithm, HashAlgorithmTags.SHA256)
        val encryptor = if (passphrase.isEmpty()) {
            null
        } else {
            BcPBESecretKeyEncryptorBuilder(SymmetricKeyAlgorithmTags.AES_256, sha1Calc)
                .build(passphrase.toCharArray())
        }

        val masterSubGen = PGPSignatureSubpacketGenerator().apply {
            setKeyFlags(false, if (encSubPair == null) 0x01 or 0x02 or 0x04 or 0x08 else 0x01 or 0x02)
            setPreferredSymmetricAlgorithms(false, intArrayOf(SymmetricKeyAlgorithmTags.AES_256))
            setPreferredHashAlgorithms(false, intArrayOf(HashAlgorithmTags.SHA256))
        }

        val keyRingGen = PGPKeyRingGenerator(
            PGPSignature.POSITIVE_CERTIFICATION,
            masterPair,
            userId,
            sha1Calc,
            masterSubGen.generate(),
            null,
            signer,
            encryptor,
        )
        if (encSubPair != null) {
            keyRingGen.addSubKey(encSubPair)
        }

        val pubRing = keyRingGen.generatePublicKeyRing()
        val secRing = keyRingGen.generateSecretKeyRing()
        return TestPgpKeyBundle(
            publicKeyArmored = toArmor(pubRing.encoded),
            secretKeyArmored = toArmor(secRing.encoded),
            publicKeyBinary = pubRing.encoded,
            passphrase = passphrase,
        )
    }

    private fun toArmor(bytes: ByteArray): String {
        val baos = ByteArrayOutputStream()
        ArmoredOutputStream(baos).use { it.write(bytes) }
        return baos.toString(StandardCharsets.UTF_8.name())
    }
}

class PgpCryptoEngineTest {
    private val engine = PgpCryptoEngine()

    @Test
    fun parseArmoredAndBinaryPublicKey_andSecretKeyPassphraseValidation() {
        val bundle = TestPgpKeyFactory.generateRsaKeyPair()

        val pubArmored = engine.parsePublicKey(bundle.publicKeyArmored.toByteArray(Charsets.UTF_8))
        val pubBinary = engine.parsePublicKey(bundle.publicKeyBinary)
        assertEquals(pubArmored.metadata.fingerprintHex, pubBinary.metadata.fingerprintHex)
        assertEquals("RSA", pubArmored.metadata.algorithmName)
        assertEquals(2048, pubArmored.metadata.bitStrength)
        assertTrue(pubArmored.metadata.primaryUserId.contains("Ada Lovelace"))
        assertFalse(pubArmored.metadata.isExpired)

        // Supplying secret key block to parsePublicKey extracts public key seamlessly
        val extractedPub = engine.parsePublicKey(bundle.secretKeyArmored.toByteArray(Charsets.UTF_8))
        assertEquals(pubArmored.metadata.fingerprintHex, extractedPub.metadata.fingerprintHex)

        // Correct passphrase unlocks secret key
        val secParsed = engine.parseSecretKey(
            bundle.secretKeyArmored.toByteArray(Charsets.UTF_8),
            bundle.passphrase.toCharArray(),
        )
        assertEquals(pubArmored.metadata.keyIdHex, secParsed.secretMetadata.keyIdHex)

        // Wrong passphrase throws PgpCryptoException
        var threwWrongPass = false
        try {
            engine.parseSecretKey(bundle.secretKeyArmored.toByteArray(Charsets.UTF_8), "wrong".toCharArray())
        } catch (_: PgpCryptoException) {
            threwWrongPass = true
        }
        assertTrue(threwWrongPass)
    }

    @Test
    fun roundTripStreamingEncryption_rsa_emptySmallAndLargePayloads() {
        val bundle = TestPgpKeyFactory.generateRsaKeyPair()
        val payloads = listOf(
            ByteArray(0),
            "Secret FOSS message!".toByteArray(Charsets.UTF_8),
            ByteArray(1_572_864) { (it * 31 % 251).toByte() }, // 1.5 MiB streaming across 64 KiB chunks
        )

        payloads.forEach { original ->
            val cipherOut = ByteArrayOutputStream()
            engine.encryptStream(
                input = ByteArrayInputStream(original),
                output = cipherOut,
                publicKeyArmored = bundle.publicKeyArmored,
                embeddedFileName = "test.bin",
            )
            val ciphertext = cipherOut.toByteArray()
            assertTrue("Ciphertext must be non-empty even for 0-byte input", ciphertext.isNotEmpty())
            assertTrue(PgpFileNaming.looksLikeOpenPgpStream(ciphertext))
            if (original.isNotEmpty()) {
                assertFalse(ciphertext.contentEquals(original))
            }

            val plainOut = ByteArrayOutputStream()
            engine.decryptStream(
                input = ByteArrayInputStream(ciphertext),
                output = plainOut,
                secretKeyArmored = bundle.secretKeyArmored,
                passphrase = bundle.passphrase.toCharArray(),
            )
            assertArrayEquals(original, plainOut.toByteArray())
        }
    }

    @Test
    fun roundTripStreamingEncryption_ecdhP256Subkey() {
        val ecBundle = TestPgpKeyFactory.generateEcdhP256KeyPair()
        val parsed = engine.parsePublicKey(ecBundle.publicKeyArmored.toByteArray(Charsets.UTF_8))
        assertEquals("ECDH", parsed.metadata.algorithmName)
        assertTrue(parsed.metadata.hasEncryptionSubkey)

        val original = "Elliptic curve OpenPGP payload with MDC check!".toByteArray(Charsets.UTF_8)
        val cipherOut = ByteArrayOutputStream()
        engine.encryptStream(ByteArrayInputStream(original), cipherOut, ecBundle.publicKeyArmored)

        val plainOut = ByteArrayOutputStream()
        engine.decryptStream(
            input = ByteArrayInputStream(cipherOut.toByteArray()),
            output = plainOut,
            secretKeyArmored = ecBundle.secretKeyArmored,
            passphrase = ecBundle.passphrase.toCharArray(),
        )
        assertArrayEquals(original, plainOut.toByteArray())
    }

    @Test
    fun tamperingCiphertext_failsMdcIntegrityCheck() {
        val bundle = TestPgpKeyFactory.generateRsaKeyPair()
        val original = "Integrity matters! ".repeat(50).toByteArray(Charsets.UTF_8)
        val cipherOut = ByteArrayOutputStream()
        engine.encryptStream(ByteArrayInputStream(original), cipherOut, bundle.publicKeyArmored)
        val tampered = cipherOut.toByteArray()
        // Flip a byte inside the encrypted payload near the end (MDC / ciphertext region)
        val idx = tampered.size - 10
        tampered[idx] = (tampered[idx].toInt() xor 0xFF).toByte()

        var threw = false
        try {
            engine.decryptStream(
                input = ByteArrayInputStream(tampered),
                output = ByteArrayOutputStream(),
                secretKeyArmored = bundle.secretKeyArmored,
                passphrase = bundle.passphrase.toCharArray(),
            )
        } catch (e: PgpCryptoException) {
            threw = e.message?.contains("integrity", ignoreCase = true) == true ||
                e.message?.contains("MDC", ignoreCase = true) == true
        }
        assertTrue("Tampered OpenPGP message MUST fail MDC verification", threw)
    }

    @Test
    fun wrongKeyDecryption_throwsFriendlyError() {
        val senderBundle = TestPgpKeyFactory.generateRsaKeyPair("Alice <a@example.org>", "passA")
        val otherBundle = TestPgpKeyFactory.generateRsaKeyPair("Bob <b@example.org>", "passB")
        val cipherOut = ByteArrayOutputStream()
        engine.encryptStream(ByteArrayInputStream("For Alice only".toByteArray()), cipherOut, senderBundle.publicKeyArmored)

        var threw = false
        try {
            engine.decryptStream(
                input = ByteArrayInputStream(cipherOut.toByteArray()),
                output = ByteArrayOutputStream(),
                secretKeyArmored = otherBundle.secretKeyArmored,
                passphrase = otherBundle.passphrase.toCharArray(),
            )
        } catch (e: PgpCryptoException) {
            threw = e.message?.contains("different PGP key", ignoreCase = true) == true
        }
        assertTrue("Wrong secret key must raise clear PgpCryptoException", threw)
    }
}
