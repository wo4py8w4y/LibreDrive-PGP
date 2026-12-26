package org.libredrive.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libredrive.app.domain.util.DriveQuerySanitizer

class DriveQuerySanitizerTest {

    @Test
    fun escapeQueryLiteral_escapesBackslashAndSingleQuote() {
        assertEquals("O\\'Reilly\\\\Notes", DriveQuerySanitizer.escapeQueryLiteral("O'Reilly\\Notes"))
        assertEquals("clean", DriveQuerySanitizer.escapeQueryLiteral("clean\u0000"))
    }

    @Test
    fun sanitizeFileName_rejectsTraversalAndControlChars() {
        assertFalse(DriveQuerySanitizer.isValidFileName(""))
        assertFalse(DriveQuerySanitizer.isValidFileName("   "))
        assertFalse(DriveQuerySanitizer.isValidFileName("."))
        assertFalse(DriveQuerySanitizer.isValidFileName(".."))
        assertFalse(DriveQuerySanitizer.isValidFileName("../secret.txt"))
        assertFalse(DriveQuerySanitizer.isValidFileName("a/b"))
        assertFalse(DriveQuerySanitizer.isValidFileName("a\\b"))
        assertFalse(DriveQuerySanitizer.isValidFileName("bad\u0000name"))
        assertTrue(DriveQuerySanitizer.isValidFileName("report 2026-12.pdf"))
        assertEquals("notes.txt", DriveQuerySanitizer.sanitizeFileName("  notes.txt  "))
    }

    @Test
    fun sanitizeUrlPathForTelemetry_stripsQueriesAndRedactsIds() {
        val oauthUrl = "https://oauth2.googleapis.com/token?code=SECRET_AUTH_CODE&client_secret=TOP_SECRET"
        val sanitizedOAuth = DriveQuerySanitizer.sanitizeUrlPathForTelemetry(oauthUrl)
        assertEquals("/token", sanitizedOAuth)
        assertFalse(sanitizedOAuth.contains("SECRET"))

        val driveFileUrl = "https://www.googleapis.com/drive/v3/files/1AbCdEfGhIjKlMnOpQrStUvWxYz012345?alt=media&access_token=ya29.secret"
        val sanitizedDrive = DriveQuerySanitizer.sanitizeUrlPathForTelemetry(driveFileUrl)
        assertEquals("/drive/v3/files/{id}", sanitizedDrive)
        assertFalse(sanitizedDrive.contains("ya29"))
        assertFalse(sanitizedDrive.contains("1AbCdEfGh"))
    }
}
