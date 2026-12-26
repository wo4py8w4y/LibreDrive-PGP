package org.libredrive.app.data.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.libredrive.app.security.PkceGenerator
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

sealed interface LoopbackAuthResult {
    data class Success(val code: String) : LoopbackAuthResult
    data class Error(val message: String) : LoopbackAuthResult
}

/**
 * RFC 8252 loopback HTTP callback listener strictly bound to 127.0.0.1 on an ephemeral port.
 * Always closes its ServerSocket immediately after handling the callback or timing out.
 */
class LoopbackOAuthServer(
    private val callbackPath: String = CALLBACK_PATH,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    private val serverSocket: ServerSocket = ServerSocket(
        0,
        4,
        InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)),
    )

    val port: Int get() = serverSocket.localPort
    val redirectUri: String get() = "http://127.0.0.1:$port$callbackPath"
    val isClosed: Boolean get() = serverSocket.isClosed

    suspend fun awaitCallback(expectedState: String): LoopbackAuthResult = withContext(Dispatchers.IO) {
        val deadlineMs = System.currentTimeMillis() + timeoutMs
        var finalResult: LoopbackAuthResult? = null
        try {
            while (finalResult == null) {
                val remainingMs = deadlineMs - System.currentTimeMillis()
                if (remainingMs <= 0L) {
                    finalResult = LoopbackAuthResult.Error("Sign-in timed out waiting for browser redirect.")
                    break
                }
                serverSocket.soTimeout = remainingMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

                val socket: Socket = try {
                    serverSocket.accept()
                } catch (_: SocketTimeoutException) {
                    finalResult = LoopbackAuthResult.Error("Sign-in timed out waiting for browser redirect.")
                    break
                }

                finalResult = handleClient(socket, expectedState)
            }
        } catch (e: Exception) {
            finalResult = LoopbackAuthResult.Error("Local loopback sign-in listener stopped: ${e.message ?: "unknown error"}")
        } finally {
            close()
        }
        finalResult ?: LoopbackAuthResult.Error("Sign-in listener closed before completing.")
    }

    fun close() {
        try {
            if (!serverSocket.isClosed) {
                serverSocket.close()
            }
        } catch (_: Exception) {
            // Safe best-effort close
        }
    }

    private fun handleClient(socket: Socket, expectedState: String): LoopbackAuthResult? {
        socket.use { client ->
            client.soTimeout = 5_000
            val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII))
            val requestLine = reader.readLine() ?: return null
            // Drain headers up to empty line to keep HTTP connection clean
            var line = reader.readLine()
            var headerCount = 0
            while (!line.isNullOrEmpty() && headerCount < 64) {
                line = reader.readLine()
                headerCount++
            }

            val parts = requestLine.split(' ')
            if (parts.size < 2 || !parts[0].equals("GET", ignoreCase = true)) {
                writeResponse(client.getOutputStream(), 405, "Method Not Allowed", "Invalid request method.")
                return null
            }

            val target = parts[1]
            val path = target.substringBefore('?')
            if (path != callbackPath) {
                writeResponse(client.getOutputStream(), 404, "Not Found", "Ignoring unrelated local request.")
                return null
            }

            val query = target.substringAfter('?', missingDelimiterValue = "")
            val params = parseQuery(query)

            val oauthError = params["error"]
            if (!oauthError.isNullOrBlank()) {
                val detail = params["error_description"]?.takeIf { it.isNotBlank() } ?: oauthError
                writeHtmlPage(
                    out = client.getOutputStream(),
                    statusCode = 400,
                    statusText = "Bad Request",
                    heading = "Authorization cancelled",
                    message = "Google returned an error: $detail. You can close this tab and return to LibreDrive.",
                    isSuccess = false,
                )
                return LoopbackAuthResult.Error("Google authorization failed: $detail")
            }

            val receivedState = params["state"]
            if (!PkceGenerator.verifyState(expectedState, receivedState)) {
                writeHtmlPage(
                    out = client.getOutputStream(),
                    statusCode = 400,
                    statusText = "Bad Request",
                    heading = "Security check failed",
                    message = "The OAuth state token did not match this sign-in session. Please close this tab and try again from LibreDrive.",
                    isSuccess = false,
                )
                return LoopbackAuthResult.Error("OAuth state verification failed (possible CSRF mismatch).")
            }

            val code = params["code"]
            if (code.isNullOrBlank()) {
                writeHtmlPage(
                    out = client.getOutputStream(),
                    statusCode = 400,
                    statusText = "Bad Request",
                    heading = "Missing authorization code",
                    message = "No authorization code was included in the redirect. Please close this tab and try again.",
                    isSuccess = false,
                )
                return LoopbackAuthResult.Error("Missing authorization code in Google callback.")
            }

            writeHtmlPage(
                out = client.getOutputStream(),
                statusCode = 200,
                statusText = "OK",
                heading = "Connected to LibreDrive",
                message = "Authorization succeeded! You can close this browser tab and return to the LibreDrive app.",
                isSuccess = true,
            )
            return LoopbackAuthResult.Success(code)
        }
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isEmpty()) return emptyMap()
        val result = mutableMapOf<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val key = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8.name())
            val value = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8.name())
            result[key] = value
        }
        return result
    }

    private fun writeResponse(out: OutputStream, statusCode: Int, statusText: String, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $statusCode $statusText\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Connection: close\r\n")
            append("Cache-Control: no-store\r\n\r\n")
        }
        out.write(headers.toByteArray(StandardCharsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    private fun writeHtmlPage(
        out: OutputStream,
        statusCode: Int,
        statusText: String,
        heading: String,
        message: String,
        isSuccess: Boolean,
    ) {
        val accent = if (isSuccess) "#0F766E" else "#B91C1C"
        val bgTint = if (isSuccess) "#F0FDFA" else "#FEF2F2"
        val safeHeading = escapeHtml(heading)
        val safeMessage = escapeHtml(message)
        val html = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1" />
              <title>LibreDrive</title>
              <style>
                body { font-family: system-ui, -apple-system, sans-serif; background: $bgTint; color: #0F172A; display: flex; align-items: center; justify-content: center; min-height: 100vh; margin: 0; padding: 24px; }
                .card { background: #ffffff; border-radius: 16px; padding: 28px; max-width: 420px; box-shadow: 0 8px 30px rgba(15, 23, 42, 0.08); border-top: 5px solid $accent; }
                h1 { font-size: 20px; margin: 0 0 12px 0; color: $accent; }
                p { font-size: 15px; line-height: 1.5; margin: 0; color: #334155; }
              </style>
            </head>
            <body>
              <div class="card">
                <h1>$safeHeading</h1>
                <p>$safeMessage</p>
              </div>
            </body>
            </html>
        """.trimIndent()
        val bytes = html.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $statusCode $statusText\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Cache-Control: no-store\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(StandardCharsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    private fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    companion object {
        const val CALLBACK_PATH = "/oauth2callback"
        const val DEFAULT_TIMEOUT_MS = 180_000L
    }
}
