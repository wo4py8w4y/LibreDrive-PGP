package org.libredrive.app.data.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.libredrive.app.domain.model.OAuthClientCredentials
import org.libredrive.app.domain.model.TokenBundle
import java.io.IOException

class OAuthException(
    val errorCode: String,
    override val message: String,
) : IOException(message)

@Serializable
private data class TokenResponseDto(
    @SerialName("access_token") val accessToken: String,
    @SerialName("expires_in") val expiresIn: Long = 3600L,
    @SerialName("refresh_token") val refreshToken: String? = null,
    val scope: String = "",
    @SerialName("token_type") val tokenType: String = "Bearer",
)

@Serializable
private data class OAuthErrorDto(
    val error: String = "unknown_error",
    @SerialName("error_description") val errorDescription: String? = null,
)

class GoogleOAuthClient(
    private val httpClient: OkHttpClient,
    private val tokenUrl: String = DEFAULT_TOKEN_URL,
    private val revokeUrl: String = DEFAULT_REVOKE_URL,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun exchangeAuthorizationCode(
        credentials: OAuthClientCredentials,
        code: String,
        codeVerifier: String,
        redirectUri: String,
        requestedScope: String,
    ): TokenBundle = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("client_id", credentials.clientId)
            .add("code", code)
            .add("code_verifier", codeVerifier)
            .add("redirect_uri", redirectUri)
            .apply {
                credentials.clientSecret?.takeIf { it.isNotBlank() }?.let { secret ->
                    add("client_secret", secret)
                }
            }
            .build()

        executeTokenRequest(form, fallbackRefreshToken = null, fallbackScope = requestedScope)
    }

    suspend fun refreshAccessToken(
        credentials: OAuthClientCredentials,
        refreshToken: String,
        existingScope: String,
    ): TokenBundle = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("client_id", credentials.clientId)
            .add("refresh_token", refreshToken)
            .apply {
                credentials.clientSecret?.takeIf { it.isNotBlank() }?.let { secret ->
                    add("client_secret", secret)
                }
            }
            .build()

        // Google omits refresh_token on refresh responses; preserve the existing one.
        executeTokenRequest(form, fallbackRefreshToken = refreshToken, fallbackScope = existingScope)
    }

    suspend fun revokeToken(token: String): Boolean = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("token", token)
            .build()
        val request = Request.Builder()
            .url(revokeUrl)
            .post(form)
            .build()
        try {
            httpClient.newCall(request).execute().use { response ->
                response.isSuccessful
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun executeTokenRequest(
        formBody: FormBody,
        fallbackRefreshToken: String?,
        fallbackScope: String,
    ): TokenBundle {
        val request = Request.Builder()
            .url(tokenUrl)
            .post(formBody)
            .header("Accept", "application/json")
            .build()

        httpClient.newCall(request).execute().use { response ->
            val rawBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val errorDto = try {
                    json.decodeFromString<OAuthErrorDto>(rawBody)
                } catch (_: Exception) {
                    null
                }
                val code = errorDto?.error ?: "http_${response.code}"
                val friendlyMessage = mapFriendlyError(code, errorDto?.errorDescription, response.code)
                throw OAuthException(code, friendlyMessage)
            }

            val dto = try {
                json.decodeFromString<TokenResponseDto>(rawBody)
            } catch (e: Exception) {
                throw OAuthException("invalid_response", "Google returned an unexpected token response: ${e.message}")
            }

            val nowMs = clock()
            val expiresInMs = dto.expiresIn.coerceAtLeast(60L) * 1000L
            return TokenBundle(
                accessToken = dto.accessToken,
                refreshToken = dto.refreshToken?.takeIf { it.isNotBlank() } ?: fallbackRefreshToken,
                issuedAtEpochMs = nowMs,
                expiresAtEpochMs = nowMs + expiresInMs,
                scope = dto.scope.ifBlank { fallbackScope },
                tokenType = dto.tokenType,
            )
        }
    }

    private fun mapFriendlyError(code: String, description: String?, statusCode: Int): String {
        val detail = description?.takeIf { it.isNotBlank() }
        return when (code) {
            "invalid_grant" -> "Authorization expired or revoked. Please sign in again."
            "invalid_client" -> "Client ID or secret was rejected by Google. Double-check your Desktop App credentials."
            "unauthorized_client" -> "This OAuth client isn't authorized for this flow. Verify it uses the 'Desktop app' type."
            "access_denied" -> "Access was denied. Make sure your Google account is listed under 'Test users' in Google Cloud Console."
            else -> detail ?: "OAuth token request failed (HTTP $statusCode: $code)."
        }
    }

    companion object {
        const val DEFAULT_AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
        const val DEFAULT_TOKEN_URL = "https://oauth2.googleapis.com/token"
        const val DEFAULT_REVOKE_URL = "https://oauth2.googleapis.com/revoke"
    }
}
