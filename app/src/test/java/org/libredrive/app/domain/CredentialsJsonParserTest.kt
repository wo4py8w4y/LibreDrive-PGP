package org.libredrive.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libredrive.app.domain.util.CredentialsJsonParser
import org.libredrive.app.domain.util.CredentialsParseResult

class CredentialsJsonParserTest {

    @Test
    fun parsesStandardDesktopClientWithSecret() {
        val json = """
            {
              "installed": {
                "client_id": "123456789-abcdef.apps.googleusercontent.com",
                "client_secret": "GOCSPX-fake-test-secret",
                "project_id": "my-libredrive"
              }
            }
        """.trimIndent()
        val result = CredentialsJsonParser.parse(json)
        assertTrue(result is CredentialsParseResult.Success)
        val creds = (result as CredentialsParseResult.Success).credentials
        assertEquals("123456789-abcdef.apps.googleusercontent.com", creds.clientId)
        assertEquals("GOCSPX-fake-test-secret", creds.clientSecret)
    }

    @Test
    fun parsesPkceOnlyDesktopClientWithoutSecret() {
        val json = """
            {
              "installed": {
                "client_id": "999999-xyz.apps.googleusercontent.com"
              }
            }
        """.trimIndent()
        val result = CredentialsJsonParser.parse(json)
        assertTrue(result is CredentialsParseResult.Success)
        val creds = (result as CredentialsParseResult.Success).credentials
        assertEquals("999999-xyz.apps.googleusercontent.com", creds.clientId)
        assertNull(creds.clientSecret)
    }

    @Test
    fun rejectsWebClientWithHelpfulDesktopGuidance() {
        val json = """
            {
              "web": {
                "client_id": "123456789-web.apps.googleusercontent.com"
              }
            }
        """.trimIndent()
        val result = CredentialsJsonParser.parse(json)
        assertTrue(result is CredentialsParseResult.Error)
        val msg = (result as CredentialsParseResult.Error).userMessage
        assertTrue(msg.contains("Desktop app"))
        assertTrue(msg.contains("Web application"))
    }

    @Test
    fun rejectsInvalidJsonAndBadClientId() {
        assertTrue(CredentialsJsonParser.parse("not json") is CredentialsParseResult.Error)
        assertTrue(
            CredentialsJsonParser.parse("""{"installed":{"client_id":"bad-id"}}""") is CredentialsParseResult.Error,
        )
        assertTrue(CredentialsJsonParser.parse("") is CredentialsParseResult.Error)
    }
}
