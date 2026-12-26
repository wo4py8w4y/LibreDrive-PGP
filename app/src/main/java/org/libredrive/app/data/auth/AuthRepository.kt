package org.libredrive.app.data.auth

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.libredrive.app.data.telemetry.TelemetryRepository
import org.libredrive.app.domain.model.AuthStatus
import org.libredrive.app.domain.model.AuthUiState
import org.libredrive.app.domain.model.DriveUser
import org.libredrive.app.domain.model.OAuthClientCredentials
import org.libredrive.app.domain.model.OAuthScopeOption
import org.libredrive.app.domain.model.TokenBundle
import org.libredrive.app.security.PkceGenerator
import org.libredrive.app.security.SecureCredentialStorage
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

class AuthRepository(
    private val credentialStorage: SecureCredentialStorage,
    private val oauthClient: GoogleOAuthClient,
    private val telemetryRepository: TelemetryRepository,
    private val refreshBufferSecondsProvider: () -> Long = { 300L },
    private val authEndpointUrl: String = GoogleOAuthClient.DEFAULT_AUTH_URL,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val tokenMutex = Mutex()
    private var activeServer: LoopbackOAuthServer? = null

    private val _state = MutableStateFlow(
        AuthUiState(isHardwareBackedKeystore = credentialStorage.isHardwareBacked),
    )
    val state: StateFlow<AuthUiState> = _state.asStateFlow()

    suspend fun initialize() {
        val creds = credentialStorage.loadCredentials()
        val tokens = credentialStorage.loadTokenBundle()
        val now = clock()
        val status = when {
            creds == null -> AuthStatus.NOT_CONFIGURED
            tokens == null -> AuthStatus.CONFIGURED_SIGNED_OUT
            tokens.isExpired(now) && tokens.refreshToken.isNullOrBlank() -> AuthStatus.TOKEN_EXPIRED
            else -> AuthStatus.CONNECTED
        }
        _state.value = AuthUiState(
            status = status,
            credentials = creds,
            tokenBundle = tokens,
            isHardwareBackedKeystore = credentialStorage.isHardwareBacked,
        )
    }

    suspend fun saveCredentials(credentials: OAuthClientCredentials) {
        val clean = OAuthClientCredentials(
            clientId = credentials.clientId.trim(),
            clientSecret = credentials.clientSecret?.trim()?.takeIf { it.isNotEmpty() },
        )
        credentialStorage.saveCredentials(clean)
        val current = _state.value
        val newStatus = if (current.tokenBundle != null) current.status else AuthStatus.CONFIGURED_SIGNED_OUT
        _state.value = current.copy(
            credentials = clean,
            status = newStatus,
            lastError = null,
        )
    }

    fun updateUserProfile(user: DriveUser) {
        _state.value = _state.value.copy(user = user)
    }

    fun buildAuthorizationUrl(
        clientId: String,
        redirectUri: String,
        scope: OAuthScopeOption,
        codeChallenge: String,
        state: String,
    ): String {
        val params = linkedMapOf(
            "client_id" to clientId,
            "redirect_uri" to redirectUri,
            "response_type" to "code",
            "scope" to scope.scopeUri,
            "access_type" to "offline",
            "prompt" to "consent",
            "code_challenge" to codeChallenge,
            "code_challenge_method" to "S256",
            "state" to state,
        )
        val query = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, StandardCharsets.UTF_8.name())}=${URLEncoder.encode(v, StandardCharsets.UTF_8.name())}"
        }
        return "$authEndpointUrl?$query"
    }

    suspend fun performBrowserSignIn(
        scope: OAuthScopeOption,
        openBrowser: (authUrl: String) -> Unit,
    ): Result<TokenBundle> {
        val credentials = _state.value.credentials ?: credentialStorage.loadCredentials()
            ?: return Result.failure(IllegalStateException("Save your OAuth Client ID before signing in."))

        activeServer?.close()
        val pkce = PkceGenerator.generate()
        val server = LoopbackOAuthServer()
        activeServer = server

        _state.value = _state.value.copy(
            status = AuthStatus.AUTHORIZING,
            lastError = null,
        )

        return try {
            val authUrl = buildAuthorizationUrl(
                clientId = credentials.clientId,
                redirectUri = server.redirectUri,
                scope = scope,
                codeChallenge = pkce.codeChallenge,
                state = pkce.state,
            )
            openBrowser(authUrl)

            when (val callback = server.awaitCallback(pkce.state)) {
                is LoopbackAuthResult.Error -> {
                    _state.value = _state.value.copy(
                        status = if (_state.value.tokenBundle != null) AuthStatus.CONNECTED else AuthStatus.ERROR,
                        lastError = callback.message,
                    )
                    Result.failure(OAuthException("callback_error", callback.message))
                }
                is LoopbackAuthResult.Success -> {
                    val bundle = oauthClient.exchangeAuthorizationCode(
                        credentials = credentials,
                        code = callback.code,
                        codeVerifier = pkce.codeVerifier,
                        redirectUri = server.redirectUri,
                        requestedScope = scope.scopeUri,
                    )
                    tokenMutex.withLock {
                        credentialStorage.saveTokenBundle(bundle)
                        _state.value = _state.value.copy(
                            status = AuthStatus.CONNECTED,
                            tokenBundle = bundle,
                            lastError = null,
                        )
                    }
                    telemetryRepository.recordTokenRefresh(clock())
                    Result.success(bundle)
                }
            }
        } catch (e: Exception) {
            val message = e.message ?: "Sign-in failed."
            _state.value = _state.value.copy(
                status = if (_state.value.credentials != null) AuthStatus.ERROR else AuthStatus.NOT_CONFIGURED,
                lastError = message,
            )
            Result.failure(e)
        } finally {
            server.close()
            if (activeServer === server) activeServer = null
        }
    }

    fun cancelActiveSignIn() {
        activeServer?.close()
        activeServer = null
        val current = _state.value
        if (current.status == AuthStatus.AUTHORIZING) {
            _state.value = current.copy(
                status = when {
                    current.tokenBundle != null -> AuthStatus.CONNECTED
                    current.credentials != null -> AuthStatus.CONFIGURED_SIGNED_OUT
                    else -> AuthStatus.NOT_CONFIGURED
                },
                lastError = "Sign-in cancelled.",
            )
        }
    }

    /**
     * Returns a valid Bearer access token, refreshing proactively before expiration.
     * Guarded by [tokenMutex] so concurrent callers coalesce into a single refresh request.
     */
    suspend fun getValidAccessToken(forceRefresh: Boolean = false): String = tokenMutex.withLock {
        val credentials = _state.value.credentials ?: credentialStorage.loadCredentials()
            ?: throw OAuthException("not_configured", "Google OAuth Client ID is not configured.")
        val currentBundle = _state.value.tokenBundle ?: credentialStorage.loadTokenBundle()
            ?: throw OAuthException("not_signed_in", "Please sign in with Google in the Setup tab.")

        val now = clock()
        val bufferSec = refreshBufferSecondsProvider()
        val needsRefresh = forceRefresh || currentBundle.isExpired(now, bufferSec)

        if (!needsRefresh) {
            return@withLock currentBundle.accessToken
        }

        val refreshToken = currentBundle.refreshToken
        if (refreshToken.isNullOrBlank()) {
            _state.value = _state.value.copy(
                status = AuthStatus.TOKEN_EXPIRED,
                lastError = "Access token expired and no refresh token is available. Please sign in again.",
            )
            throw OAuthException(
                "missing_refresh_token",
                "Access token expired and no refresh token is available. Please sign in again.",
            )
        }

        _state.value = _state.value.copy(isRefreshingToken = true)
        try {
            val refreshed = oauthClient.refreshAccessToken(
                credentials = credentials,
                refreshToken = refreshToken,
                existingScope = currentBundle.scope,
            )
            credentialStorage.saveTokenBundle(refreshed)
            telemetryRepository.recordTokenRefresh(clock())
            _state.value = _state.value.copy(
                status = AuthStatus.CONNECTED,
                tokenBundle = refreshed,
                isRefreshingToken = false,
                lastError = null,
            )
            refreshed.accessToken
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                status = AuthStatus.TOKEN_EXPIRED,
                isRefreshingToken = false,
                lastError = e.message ?: "Failed to refresh access token.",
            )
            throw e
        }
    }

    suspend fun forceRefreshNow(): Result<TokenBundle> = try {
        getValidAccessToken(forceRefresh = true)
        val bundle = _state.value.tokenBundle
        if (bundle != null) Result.success(bundle)
        else Result.failure(IllegalStateException("Token missing after refresh."))
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun signOutAndRevoke() {
        cancelActiveSignIn()
        val currentBundle = tokenMutex.withLock {
            _state.value.tokenBundle ?: credentialStorage.loadTokenBundle()
        }
        val tokenToRevoke = currentBundle?.refreshToken?.takeIf { it.isNotBlank() } ?: currentBundle?.accessToken
        if (!tokenToRevoke.isNullOrBlank()) {
            oauthClient.revokeToken(tokenToRevoke)
        }
        tokenMutex.withLock {
            credentialStorage.clearTokens()
            val hasCreds = _state.value.credentials != null
            _state.value = _state.value.copy(
                status = if (hasCreds) AuthStatus.CONFIGURED_SIGNED_OUT else AuthStatus.NOT_CONFIGURED,
                tokenBundle = null,
                user = null,
                isRefreshingToken = false,
                lastError = null,
            )
        }
    }

    suspend fun wipeAllData() {
        cancelActiveSignIn()
        val currentBundle = tokenMutex.withLock {
            _state.value.tokenBundle ?: credentialStorage.loadTokenBundle()
        }
        val tokenToRevoke = currentBundle?.refreshToken?.takeIf { it.isNotBlank() } ?: currentBundle?.accessToken
        if (!tokenToRevoke.isNullOrBlank()) {
            oauthClient.revokeToken(tokenToRevoke)
        }
        tokenMutex.withLock {
            credentialStorage.wipeAll()
            _state.value = AuthUiState(
                status = AuthStatus.NOT_CONFIGURED,
                credentials = null,
                tokenBundle = null,
                user = null,
                isHardwareBackedKeystore = credentialStorage.isHardwareBacked,
            )
        }
    }
}
