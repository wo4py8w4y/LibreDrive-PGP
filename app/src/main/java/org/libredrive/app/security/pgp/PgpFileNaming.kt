package org.libredrive.app.security.pgp

import java.nio.charset.StandardCharsets

object PgpFileNaming {
    const val PGP_SUFFIX = ".pgp"
    const val PGP_MIME_TYPE = "application/pgp-encrypted"
    private val recognizedSuffixes = listOf(".pgp", ".gpg")
    private val armorHeader = "-----BEGIN PGP MESSAGE-----".toByteArray(StandardCharsets.US_ASCII)

    fun isPgpFileName(name: String): Boolean {
        val lower = name.lowercase()
        return recognizedSuffixes.any { lower.endsWith(it) }
    }

    fun isPgpMimeType(mimeType: String): Boolean =
        mimeType.equals(PGP_MIME_TYPE, ignoreCase = true)

    fun isPgpFile(name: String, mimeType: String? = null): Boolean =
        isPgpFileName(name) || (mimeType != null && isPgpMimeType(mimeType))

    fun displayName(actualName: String, pgpUiSeamless: Boolean): String {
        if (!pgpUiSeamless || !isPgpFileName(actualName)) return actualName
        return stripPgpSuffix(actualName).ifBlank { actualName }
    }

    fun encryptedName(plainOrEncryptedName: String): String =
        if (isPgpFileName(plainOrEncryptedName)) plainOrEncryptedName else "$plainOrEncryptedName$PGP_SUFFIX"

    fun decryptedName(name: String): String {
        val stripped = stripPgpSuffix(name).trim()
        return stripped.ifBlank { "decrypted_file" }
    }

    fun underlyingFileNameForIconAndCategory(name: String): String =
        if (isPgpFileName(name)) stripPgpSuffix(name).ifBlank { name } else name

    fun preserveSuffixOnRename(currentActualName: String, newUserFacingName: String): String {
        val trimmed = newUserFacingName.trim()
        if (!isPgpFileName(currentActualName)) return trimmed
        if (isPgpFileName(trimmed)) return trimmed
        val suffix = recognizedSuffixes.firstOrNull { currentActualName.lowercase().endsWith(it) } ?: PGP_SUFFIX
        return "$trimmed$suffix"
    }

    private val VALID_PKESK_ALGOS = setOf(1, 2, 16, 18, 20, 25)

    /**
     * Checks whether the leading bytes look like an ASCII-armored or binary OpenPGP encrypted message.
     */
    fun looksLikeOpenPgpStream(headerBytes: ByteArray): Boolean {
        if (headerBytes.isEmpty()) return false
        if (headerBytes.size >= armorHeader.size) {
            val prefix = headerBytes.copyOfRange(0, minOf(headerBytes.size, 64))
            val text = String(prefix, StandardCharsets.US_ASCII).trimStart()
            if (text.startsWith("-----BEGIN PGP MESSAGE-----")) return true
        }
        if (headerBytes.size < 4) return false

        val first = headerBytes[0].toInt() and 0xFF
        // OpenPGP packet header bit 7 must always be 1
        if ((first and 0x80) == 0) return false
        val isNewFormat = (first and 0x40) != 0
        val tag = if (isNewFormat) {
            first and 0x3F
        } else {
            (first shr 2) and 0x0F
        }
        // Only encrypted-message leading packets: PKESK (1) or SKESK (3)
        if (tag != 1 && tag != 3) return false

        val bodyOffset: Int
        val bodyLength: Long
        if (isNewFormat) {
            val len0 = headerBytes[1].toInt() and 0xFF
            when {
                len0 < 192 -> {
                    bodyOffset = 2
                    bodyLength = len0.toLong()
                }
                len0 in 192..223 -> {
                    if (headerBytes.size < 3) return false
                    bodyOffset = 3
                    bodyLength = (((len0 - 192) shl 8) + (headerBytes[2].toInt() and 0xFF) + 192).toLong()
                }
                len0 == 255 -> {
                    if (headerBytes.size < 6) return false
                    bodyOffset = 6
                    val b2 = headerBytes[2].toLong() and 0xFF
                    val b3 = headerBytes[3].toLong() and 0xFF
                    val b4 = headerBytes[4].toLong() and 0xFF
                    val b5 = headerBytes[5].toLong() and 0xFF
                    bodyLength = (b2 shl 24) or (b3 shl 16) or (b4 shl 8) or b5
                }
                else -> {
                    // Partial body length (224..254)
                    bodyOffset = 2
                    bodyLength = -1L
                }
            }
        } else {
            val lenType = first and 0x03
            when (lenType) {
                0 -> {
                    bodyOffset = 2
                    bodyLength = (headerBytes[1].toInt() and 0xFF).toLong()
                }
                1 -> {
                    if (headerBytes.size < 3) return false
                    bodyOffset = 3
                    val b1 = headerBytes[1].toInt() and 0xFF
                    val b2 = headerBytes[2].toInt() and 0xFF
                    bodyLength = ((b1 shl 8) or b2).toLong()
                }
                2 -> {
                    if (headerBytes.size < 5) return false
                    bodyOffset = 5
                    val b1 = headerBytes[1].toLong() and 0xFF
                    val b2 = headerBytes[2].toLong() and 0xFF
                    val b3 = headerBytes[3].toLong() and 0xFF
                    val b4 = headerBytes[4].toLong() and 0xFF
                    bodyLength = (b1 shl 24) or (b2 shl 16) or (b3 shl 8) or b4
                }
                else -> {
                    // Indeterminate length (3)
                    bodyOffset = 1
                    bodyLength = -1L
                }
            }
        }

        if (bodyOffset >= headerBytes.size) return false
        val version = headerBytes[bodyOffset].toInt() and 0xFF
        return when (tag) {
            1 -> { // PKESK
                if (bodyLength != -1L && bodyLength < 12L) return false
                if (version != 3 && version != 6) return false
                if (version == 3 && bodyOffset + 9 < headerBytes.size) {
                    val pubAlgo = headerBytes[bodyOffset + 9].toInt() and 0xFF
                    if (pubAlgo !in VALID_PKESK_ALGOS) return false
                }
                true
            }
            3 -> { // SKESK
                if (bodyLength != -1L && bodyLength < 4L) return false
                if (bodyOffset + 1 >= headerBytes.size) return false
                if (version != 4 && version != 6) return false
                val symAlgo = headerBytes[bodyOffset + 1].toInt() and 0xFF
                symAlgo in 1..13
            }
            else -> false
        }
    }

    private fun stripPgpSuffix(name: String): String {
        val lower = name.lowercase()
        for (suffix in recognizedSuffixes) {
            if (lower.endsWith(suffix)) {
                return name.substring(0, name.length - suffix.length)
            }
        }
        return name
    }
}
