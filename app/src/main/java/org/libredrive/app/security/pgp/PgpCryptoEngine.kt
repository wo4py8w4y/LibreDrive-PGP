package org.libredrive.app.security.pgp

import org.bouncycastle.bcpg.ArmoredOutputStream
import org.bouncycastle.bcpg.PublicKeyAlgorithmTags
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags
import org.bouncycastle.openpgp.PGPCompressedData
import org.bouncycastle.openpgp.PGPEncryptedData
import org.bouncycastle.openpgp.PGPEncryptedDataGenerator
import org.bouncycastle.openpgp.PGPEncryptedDataList
import org.bouncycastle.openpgp.PGPException
import org.bouncycastle.openpgp.PGPLiteralData
import org.bouncycastle.openpgp.PGPLiteralDataGenerator
import org.bouncycastle.openpgp.PGPMarker
import org.bouncycastle.openpgp.PGPObjectFactory
import org.bouncycastle.openpgp.PGPOnePassSignatureList
import org.bouncycastle.openpgp.PGPPrivateKey
import org.bouncycastle.openpgp.PGPPublicKey
import org.bouncycastle.openpgp.PGPPublicKeyEncryptedData
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection
import org.bouncycastle.openpgp.PGPSecretKey
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.bouncycastle.openpgp.PGPSecretKeyRingCollection
import org.bouncycastle.openpgp.PGPUtil
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator
import org.bouncycastle.openpgp.operator.bc.BcPBESecretKeyDecryptorBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPDataEncryptorBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider
import org.bouncycastle.openpgp.operator.bc.BcPublicKeyDataDecryptorFactory
import org.bouncycastle.openpgp.operator.bc.BcPublicKeyKeyEncryptionMethodGenerator
import org.libredrive.app.domain.model.PgpKeyMetadata
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Date
import java.util.Locale

class PgpCryptoException(message: String, cause: Throwable? = null) : IOException(message, cause)

data class ParsedPublicKey(
    val armored: String,
    val metadata: PgpKeyMetadata,
)

data class ParsedSecretKey(
    val secretArmored: String,
    val secretMetadata: PgpKeyMetadata,
    val derivedPublicArmored: String,
    val derivedPublicMetadata: PgpKeyMetadata,
)

/**
 * Pure FOSS OpenPGP streaming engine using Bouncy Castle lightweight Bc* operators only.
 * Does NOT register or depend on Android's bundled JCA "BC" provider and contains zero key generation.
 */
class PgpCryptoEngine(
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val fingerprintCalculator = BcKeyFingerprintCalculator()
    private val digestProvider = BcPGPDigestCalculatorProvider()
    private val secureRandom = SecureRandom()

    fun parsePublicKey(rawBytes: ByteArray): ParsedPublicKey {
        if (rawBytes.isEmpty()) {
            throw PgpCryptoException("The supplied public key file is empty.")
        }
        val ring = try {
            readFirstPublicOrExtractFromSecret(rawBytes)
        } catch (e: PgpCryptoException) {
            throw e
        } catch (e: Exception) {
            throw PgpCryptoException("Unable to read OpenPGP public key. Export a valid .asc or binary OpenPGP public key.", e)
        }

        val encKey = selectEncryptionKey(ring)
            ?: throw PgpCryptoException("This PGP key does not contain a valid encryption-capable key or subkey.")
        val masterKey = ring.publicKey
        val metadata = buildMetadata(
            targetKey = encKey,
            masterKey = masterKey,
            hasEncryptionSubkey = !encKey.isMasterKey,
        )
        if (metadata.isExpired) {
            throw PgpCryptoException("This PGP public key (${metadata.keyIdHex}) has expired.")
        }
        return ParsedPublicKey(
            armored = armorBytes(ring.encoded),
            metadata = metadata,
        )
    }

    fun parseSecretKey(rawBytes: ByteArray, passphrase: CharArray?): ParsedSecretKey {
        if (rawBytes.isEmpty()) {
            throw PgpCryptoException("The supplied secret key file is empty.")
        }
        val secretRingCollection = try {
            PGPUtil.getDecoderStream(ByteArrayInputStream(rawBytes)).use { decoded ->
                PGPSecretKeyRingCollection(decoded, fingerprintCalculator)
            }
        } catch (e: Exception) {
            throw PgpCryptoException(
                "Unable to read OpenPGP secret key. Make sure you imported a private/secret key block (BEGIN PGP PRIVATE KEY BLOCK).",
                e,
            )
        }

        val secretRing = secretRingCollection.keyRings.asSequence().firstOrNull()
            ?: throw PgpCryptoException("No OpenPGP secret key ring found in the supplied data.")

        val secretEncKey = selectSecretEncryptionKey(secretRing)
            ?: throw PgpCryptoException("This secret key does not contain an encryption/decryption-capable key or subkey.")

        // Immediately verify passphrase so bad/missing passphrases surface cleanly at import time
        unlockPrivateKey(secretEncKey, passphrase)

        val masterPub = secretRing.publicKey
        val secretMeta = buildMetadata(
            targetKey = secretEncKey.publicKey,
            masterKey = masterPub,
            hasEncryptionSubkey = !secretEncKey.isMasterKey,
        )

        val publicKeys = mutableListOf<PGPPublicKey>()
        secretRing.publicKeys.forEach { publicKeys.add(it) }
        val derivedPubRing = PGPPublicKeyRing(publicKeys)
        val derivedPubMeta = buildMetadata(
            targetKey = selectEncryptionKey(derivedPubRing) ?: masterPub,
            masterKey = masterPub,
            hasEncryptionSubkey = !(selectEncryptionKey(derivedPubRing)?.isMasterKey ?: true),
        )

        return ParsedSecretKey(
            secretArmored = armorBytes(secretRing.encoded),
            secretMetadata = secretMeta,
            derivedPublicArmored = armorBytes(derivedPubRing.encoded),
            derivedPublicMetadata = derivedPubMeta,
        )
    }

    fun isSecretKeyPassphraseProtected(secretKeyArmored: String): Boolean {
        return try {
            val ringCollection = readSecretKeyRingCollection(secretKeyArmored)
            val ring = ringCollection.keyRings.asSequence().firstOrNull() ?: return true
            val secretKey = selectSecretEncryptionKey(ring) ?: return true
            secretKey.keyEncryptionAlgorithm != SymmetricKeyAlgorithmTags.NULL
        } catch (_: Exception) {
            true
        }
    }

    fun verifySecretKeyPassphrase(secretKeyArmored: String, passphrase: CharArray?): Boolean {
        return try {
            val ringCollection = readSecretKeyRingCollection(secretKeyArmored)
            val ring = ringCollection.keyRings.asSequence().firstOrNull() ?: return false
            val secretKey = selectSecretEncryptionKey(ring) ?: return false
            unlockPrivateKey(secretKey, passphrase)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Opens a streaming OpenPGP AES-256 + MDC encrypting OutputStream.
     * Closing the returned stream finalizes the literal packet, MDC integrity tag, and closes [targetOut].
     */
    fun openEncryptingOutputStream(
        targetOut: OutputStream,
        publicKeyArmored: String,
        embeddedFileName: String = PGPLiteralData.CONSOLE,
    ): OutputStream {
        val pubRing = readPublicKeyRing(publicKeyArmored)
        val encKey = selectEncryptionKey(pubRing)
            ?: throw PgpCryptoException("Configured PGP public key has no valid encryption key.")
        if (isKeyExpired(encKey)) {
            throw PgpCryptoException("Configured PGP public key has expired.")
        }

        val encGen = PGPEncryptedDataGenerator(
            BcPGPDataEncryptorBuilder(PGPEncryptedData.AES_256)
                .setWithIntegrityPacket(true)
                .setSecureRandom(secureRandom),
        )
        encGen.addMethod(BcPublicKeyKeyEncryptionMethodGenerator(encKey))

        val encryptedOut = encGen.open(targetOut, ByteArray(STREAM_BUFFER_BYTES))
        val literalGen = PGPLiteralDataGenerator()
        val literalOut = literalGen.open(
            encryptedOut,
            PGPLiteralData.BINARY,
            embeddedFileName.ifBlank { PGPLiteralData.CONSOLE },
            Date(clock()),
            ByteArray(STREAM_BUFFER_BYTES),
        )
        return PgpEncryptingOutputStream(
            literalOut = literalOut,
            encryptedOut = encryptedOut,
            targetOut = targetOut,
        )
    }

    fun encryptStream(
        input: InputStream,
        output: OutputStream,
        publicKeyArmored: String,
        embeddedFileName: String = PGPLiteralData.CONSOLE,
    ): Long {
        var totalPlaintextBytes = 0L
        openEncryptingOutputStream(output, publicKeyArmored, embeddedFileName).use { pgpOut ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                pgpOut.write(buffer, 0, read)
                totalPlaintextBytes += read.toLong()
            }
        }
        return totalPlaintextBytes
    }

    /**
     * Decrypts an OpenPGP stream using [secretKeyArmored] and optional [passphrase].
     * Enforces MDC integrity packet verification when present (all messages created by LibreDrive include MDC).
     */
    fun decryptStream(
        input: InputStream,
        output: OutputStream,
        secretKeyArmored: String,
        passphrase: CharArray?,
    ): Long {
        val secretRings = readSecretKeyRingCollection(secretKeyArmored)
        val decoded = PGPUtil.getDecoderStream(input)
        val pgpFactory = PGPObjectFactory(decoded, fingerprintCalculator)

        var firstObj = pgpFactory.nextObject()
        while (firstObj is PGPMarker) {
            firstObj = pgpFactory.nextObject()
        }

        val encList = firstObj as? PGPEncryptedDataList
            ?: throw PgpCryptoException("Input stream is not a valid OpenPGP encrypted message.")

        var matchedEncryptedData: PGPPublicKeyEncryptedData? = null
        var matchedPrivateKey: PGPPrivateKey? = null

        val it = encList.encryptedDataObjects
        while (it.hasNext()) {
            val candidate = it.next()
            if (candidate is PGPPublicKeyEncryptedData) {
                val secretKey = secretRings.getSecretKey(candidate.keyIdentifier.keyId)
                if (secretKey != null) {
                    matchedPrivateKey = unlockPrivateKey(secretKey, passphrase)
                    matchedEncryptedData = candidate
                    break
                }
            }
        }

        val pbe = matchedEncryptedData
            ?: throw PgpCryptoException("This file was encrypted with a different PGP key that does not match your imported secret key.")
        val privateKey = matchedPrivateKey
            ?: throw PgpCryptoException("Unable to unlock matching private key for decryption.")

        var totalDecryptedBytes = 0L
        val clearStream = pbe.getDataStream(BcPublicKeyDataDecryptorFactory(privateKey))
        try {
            var plainFactory = PGPObjectFactory(clearStream, fingerprintCalculator)
            var message = plainFactory.nextObject()
            while (message != null) {
                when (message) {
                    is PGPMarker, is PGPOnePassSignatureList -> {
                        // Skip metadata/signature headers to reach literal payload
                    }
                    is PGPCompressedData -> {
                        plainFactory = PGPObjectFactory(message.dataStream, fingerprintCalculator)
                    }
                    is PGPLiteralData -> {
                        val literalIn = message.inputStream
                        val buf = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            val n = literalIn.read(buf)
                            if (n == -1) break
                            output.write(buf, 0, n)
                            totalDecryptedBytes += n.toLong()
                        }
                        output.flush()
                    }
                    else -> {
                        // Ignore unexpected non-fatal trailing packets
                    }
                }
                message = plainFactory.nextObject()
            }
        } finally {
            clearStream.close()
        }

        if (pbe.isIntegrityProtected && !pbe.verify()) {
            throw PgpCryptoException("PGP integrity check (MDC) failed: file may be corrupted or tampered with.")
        }
        return totalDecryptedBytes
    }

    private fun readFirstPublicOrExtractFromSecret(rawBytes: ByteArray): PGPPublicKeyRing {
        // Attempt public key ring collection first
        try {
            PGPUtil.getDecoderStream(ByteArrayInputStream(rawBytes)).use { decoded ->
                val pubCollection = PGPPublicKeyRingCollection(decoded, fingerprintCalculator)
                val first = pubCollection.keyRings.asSequence().firstOrNull()
                if (first != null) return first
            }
        } catch (_: Exception) {
            // Fall through to see if the user supplied a secret key block
        }

        PGPUtil.getDecoderStream(ByteArrayInputStream(rawBytes)).use { decoded ->
            val secCollection = PGPSecretKeyRingCollection(decoded, fingerprintCalculator)
            val firstSec = secCollection.keyRings.asSequence().firstOrNull()
                ?: throw PgpCryptoException("No OpenPGP public or secret key found in the supplied file.")
            val pubs = mutableListOf<PGPPublicKey>()
            firstSec.publicKeys.forEach { pubs.add(it) }
            return PGPPublicKeyRing(pubs)
        }
    }

    private fun readPublicKeyRing(publicKeyArmored: String): PGPPublicKeyRing {
        val raw = publicKeyArmored.toByteArray(StandardCharsets.UTF_8)
        return PGPUtil.getDecoderStream(ByteArrayInputStream(raw)).use { decoded ->
            PGPPublicKeyRingCollection(decoded, fingerprintCalculator)
                .keyRings.asSequence().firstOrNull()
                ?: throw PgpCryptoException("Stored PGP public key ring is empty.")
        }
    }

    private fun readSecretKeyRingCollection(secretKeyArmored: String): PGPSecretKeyRingCollection {
        val raw = secretKeyArmored.toByteArray(StandardCharsets.UTF_8)
        return PGPUtil.getDecoderStream(ByteArrayInputStream(raw)).use { decoded ->
            PGPSecretKeyRingCollection(decoded, fingerprintCalculator)
        }
    }

    private fun selectEncryptionKey(ring: PGPPublicKeyRing): PGPPublicKey? {
        val all = ring.publicKeys.asSequence().toList()
        val usableSubkeys = all.filter { !it.isMasterKey && it.isEncryptionKey && !it.hasRevocation() && !isKeyExpired(it) }
        if (usableSubkeys.isNotEmpty()) return usableSubkeys.last()
        val usableMaster = all.firstOrNull { it.isMasterKey && it.isEncryptionKey && !it.hasRevocation() && !isKeyExpired(it) }
        if (usableMaster != null) return usableMaster
        // Fallback to any encryption key so caller gets a clear expiry error
        return all.lastOrNull { it.isEncryptionKey && !it.hasRevocation() }
    }

    private fun selectSecretEncryptionKey(ring: PGPSecretKeyRing): PGPSecretKey? {
        val all = ring.secretKeys.asSequence().toList()
        val usableSubkeys = all.filter { !it.isMasterKey && it.publicKey.isEncryptionKey && !it.publicKey.hasRevocation() }
        if (usableSubkeys.isNotEmpty()) return usableSubkeys.last()
        return all.lastOrNull { it.publicKey.isEncryptionKey && !it.publicKey.hasRevocation() }
    }

    private fun unlockPrivateKey(secretKey: PGPSecretKey, passphrase: CharArray?): PGPPrivateKey {
        val effectivePass = if (secretKey.keyEncryptionAlgorithm == SymmetricKeyAlgorithmTags.NULL) {
            CharArray(0)
        } else {
            passphrase ?: throw PgpCryptoException("This PGP secret key is passphrase-protected. Please enter its passphrase.")
        }
        return try {
            val decryptor = BcPBESecretKeyDecryptorBuilder(digestProvider).build(effectivePass)
            secretKey.extractPrivateKey(decryptor)
        } catch (e: PGPException) {
            throw PgpCryptoException("Incorrect passphrase for the imported PGP secret key.", e)
        }
    }

    private fun isKeyExpired(key: PGPPublicKey): Boolean {
        val validSeconds = key.validSeconds
        if (validSeconds <= 0L) return false
        val expiresAtMs = key.creationTime.time + (validSeconds * 1000L)
        return clock() > expiresAtMs
    }

    private fun buildMetadata(
        targetKey: PGPPublicKey,
        masterKey: PGPPublicKey,
        hasEncryptionSubkey: Boolean,
    ): PgpKeyMetadata {
        val fingerprint = targetKey.fingerprint.joinToString("") { "%02X".format(it) }
        val keyIdHex = targetKey.keyID.toULong().toString(16).uppercase(Locale.US).padStart(16, '0')
        val userId = masterKey.userIDs.asSequence().firstOrNull().orEmpty().ifBlank { "PGP Key ($keyIdHex)" }
        return PgpKeyMetadata(
            fingerprintHex = fingerprint,
            keyIdHex = keyIdHex,
            primaryUserId = userId,
            algorithmName = algorithmDisplayName(targetKey.algorithm),
            bitStrength = targetKey.bitStrength,
            isExpired = isKeyExpired(targetKey),
            hasEncryptionSubkey = hasEncryptionSubkey,
        )
    }

    @Suppress("DEPRECATION")
    private fun algorithmDisplayName(tag: Int): String = when (tag) {
        PublicKeyAlgorithmTags.RSA_GENERAL,
        PublicKeyAlgorithmTags.RSA_ENCRYPT,
        PublicKeyAlgorithmTags.RSA_SIGN,
        -> "RSA"
        PublicKeyAlgorithmTags.ECDH -> "ECDH"
        PublicKeyAlgorithmTags.ECDSA -> "ECDSA"
        PublicKeyAlgorithmTags.ELGAMAL_ENCRYPT,
        PublicKeyAlgorithmTags.ELGAMAL_GENERAL,
        -> "ElGamal"
        PublicKeyAlgorithmTags.DSA -> "DSA"
        PublicKeyAlgorithmTags.EDDSA_LEGACY -> "EdDSA"
        else -> "OpenPGP ($tag)"
    }

    private fun armorBytes(encodedKey: ByteArray): String {
        val baos = ByteArrayOutputStream()
        ArmoredOutputStream(baos).use { aos ->
            aos.write(encodedKey)
        }
        return baos.toString(StandardCharsets.UTF_8.name())
    }

    private class PgpEncryptingOutputStream(
        private val literalOut: OutputStream,
        private val encryptedOut: OutputStream,
        private val targetOut: OutputStream,
    ) : OutputStream() {
        private var closed = false

        override fun write(b: Int) {
            literalOut.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            literalOut.write(b, off, len)
        }

        override fun flush() {
            literalOut.flush()
        }

        override fun close() {
            if (closed) return
            closed = true
            var firstError: Throwable? = null
            try {
                literalOut.close()
            } catch (t: Throwable) {
                firstError = t
            }
            try {
                encryptedOut.close()
            } catch (t: Throwable) {
                if (firstError == null) firstError = t
            }
            try {
                targetOut.flush()
                targetOut.close()
            } catch (t: Throwable) {
                if (firstError == null) firstError = t
            }
            if (firstError != null) throw firstError
        }
    }

    companion object {
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private const val COPY_BUFFER_BYTES = 32 * 1024
    }
}
