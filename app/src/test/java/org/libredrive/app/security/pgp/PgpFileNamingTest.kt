package org.libredrive.app.security.pgp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PgpFileNamingTest {

    @Test
    fun pgpSuffixDetectionAndIdempotentEncryptionNaming() {
        assertTrue(PgpFileNaming.isPgpFileName("report.pdf.pgp"))
        assertTrue(PgpFileNaming.isPgpFileName("ARCHIVE.TAR.GPG"))
        assertFalse(PgpFileNaming.isPgpFileName("report.pdf"))

        assertEquals("report.pdf.pgp", PgpFileNaming.encryptedName("report.pdf"))
        assertEquals("report.pdf.pgp", PgpFileNaming.encryptedName("report.pdf.pgp"))
        assertEquals("archive.gpg", PgpFileNaming.encryptedName("archive.gpg"))
    }

    @Test
    fun seamlessDisplayNameAndSuffixPreservationOnRename() {
        assertEquals("budget.xlsx", PgpFileNaming.displayName("budget.xlsx.pgp", pgpUiSeamless = true))
        assertEquals("budget.xlsx.pgp", PgpFileNaming.displayName("budget.xlsx.pgp", pgpUiSeamless = false))
        assertEquals("budget-2027.xlsx.pgp", PgpFileNaming.preserveSuffixOnRename("budget.xlsx.pgp", "budget-2027.xlsx"))
        assertEquals("notes.txt.gpg", PgpFileNaming.preserveSuffixOnRename("old.txt.gpg", "notes.txt"))
        assertEquals("plain.txt", PgpFileNaming.preserveSuffixOnRename("old.txt", "plain.txt"))
    }

    @Test
    fun decryptedNameAndUnderlyingCategoryName() {
        assertEquals("movie.mp4", PgpFileNaming.decryptedName("movie.mp4.pgp"))
        assertEquals("decrypted_file", PgpFileNaming.decryptedName(".pgp"))
        assertEquals("movie.mp4", PgpFileNaming.underlyingFileNameForIconAndCategory("movie.mp4.pgp"))
        assertEquals("plain.pdf", PgpFileNaming.underlyingFileNameForIconAndCategory("plain.pdf"))
    }

    @Test
    fun headerDetectionRecognizesArmorAndBinaryOpenPgpPackets() {
        val armored = "-----BEGIN PGP MESSAGE-----\nVersion: Test\n".toByteArray(Charsets.US_ASCII)
        assertTrue(PgpFileNaming.looksLikeOpenPgpStream(armored))

        // Valid new-format packet tag 1 (PKESK): 0xC1, length 12, v3, 8-byte keyId, RSA algo (1)
        val newPkesk = byteArrayOf(
            0xC1.toByte(), 12, 3,
            0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x08,
            1, 0x01, 0x02,
        )
        assertTrue(PgpFileNaming.looksLikeOpenPgpStream(newPkesk))

        // Valid old-format packet tag 1 (PKESK) with 2-byte length: 0x85, len 0x000C, v3, 8-byte keyId, ECDH algo (18)
        val oldPkesk = byteArrayOf(
            0x85.toByte(), 0x00, 12, 3,
            0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x08,
            18, 0x01, 0x02,
        )
        assertTrue(PgpFileNaming.looksLikeOpenPgpStream(oldPkesk))

        // Valid new-format packet tag 3 (SKESK): 0xC3, length 13, v4, AES-256 (9)
        val newSkesk = byteArrayOf(
            0xC3.toByte(), 13, 4, 9,
            0x03, 0x08, 1, 2, 3, 4, 5, 6, 7, 8, 96,
        )
        assertTrue(PgpFileNaming.looksLikeOpenPgpStream(newSkesk))

        // Plain ASCII and UTF-8 leading accented characters (start with 0xC3!) must NOT be misclassified
        assertFalse(PgpFileNaming.looksLikeOpenPgpStream("Hello plain world!".toByteArray(Charsets.UTF_8)))
        assertFalse(PgpFileNaming.looksLikeOpenPgpStream("Équipe confidentielle\n".toByteArray(Charsets.UTF_8)))
        assertFalse(PgpFileNaming.looksLikeOpenPgpStream("À bientôt".toByteArray(Charsets.UTF_8)))
        // PNG header (0x89 0x50 0x4E 0x47) must NOT be misclassified
        assertFalse(PgpFileNaming.looksLikeOpenPgpStream(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A)))
        assertFalse(PgpFileNaming.looksLikeOpenPgpStream(ByteArray(0)))
    }
}
