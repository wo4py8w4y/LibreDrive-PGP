package org.libredrive.app.data.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoopbackOAuthServerTest {

    private val client = OkHttpClient()

    @Test
    fun ignoresFavicon_returnsCodeOnValidState_andClosesSocket() = runBlocking {
        val server = LoopbackOAuthServer(timeoutMs = 5_000L)
        val expectedState = "secure-state-123456"
        val deferred = async(Dispatchers.IO) { server.awaitCallback(expectedState) }

        // Unrelated request should be ignored with 404
        val faviconRes = client.newCall(
            Request.Builder().url("http://127.0.0.1:${server.port}/favicon.ico").get().build(),
        ).execute()
        assertEquals(404, faviconRes.code)
        faviconRes.close()

        // Valid callback returns 200 HTML with CSP header
        val callbackRes = client.newCall(
            Request.Builder()
                .url("${server.redirectUri}?code=auth-code-xyz&state=$expectedState")
                .get()
                .build(),
        ).execute()
        assertEquals(200, callbackRes.code)
        assertTrue(callbackRes.header("Content-Security-Policy")?.contains("default-src 'none'") == true)
        callbackRes.close()

        val result = deferred.await()
        assertTrue(result is LoopbackAuthResult.Success)
        assertEquals("auth-code-xyz", (result as LoopbackAuthResult.Success).code)
        assertTrue("Loopback socket must close after callback", server.isClosed)
    }

    @Test
    fun rejectsStateMismatchAndClosesSocket() = runBlocking {
        val server = LoopbackOAuthServer(timeoutMs = 5_000L)
        val deferred = async(Dispatchers.IO) { server.awaitCallback("expected-state-abc") }

        val res = client.newCall(
            Request.Builder()
                .url("${server.redirectUri}?code=evil-code&state=wrong-state")
                .get()
                .build(),
        ).execute()
        assertEquals(400, res.code)
        res.close()

        val result = deferred.await()
        assertTrue(result is LoopbackAuthResult.Error)
        assertTrue((result as LoopbackAuthResult.Error).message.contains("state", ignoreCase = true))
        assertTrue(server.isClosed)
    }

    @Test
    fun returnsErrorOnOAuthDenial() = runBlocking {
        val server = LoopbackOAuthServer(timeoutMs = 5_000L)
        val deferred = async(Dispatchers.IO) { server.awaitCallback("expected-state-abc") }

        val res = client.newCall(
            Request.Builder()
                .url("${server.redirectUri}?error=access_denied&error_description=User+cancelled")
                .get()
                .build(),
        ).execute()
        assertEquals(400, res.code)
        res.close()

        val result = deferred.await()
        assertTrue(result is LoopbackAuthResult.Error)
        assertTrue((result as LoopbackAuthResult.Error).message.contains("User cancelled"))
        assertTrue(server.isClosed)
    }
}
