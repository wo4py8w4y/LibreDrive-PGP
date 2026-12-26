package org.libredrive.app.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class OAuthClientCredentials(
    val clientId: String,
    val clientSecret: String? = null,
)

enum class OAuthScopeOption(
    val scopeUri: String,
    val title: String,
    val description: String,
) {
    FULL_DRIVE(
        scopeUri = "https://www.googleapis.com/auth/drive",
        title = "Full Google Drive",
        description = "Browse, upload, move, rename, delete, and analyze all files in your Google Drive.",
    ),
    APP_FILES_ONLY(
        scopeUri = "https://www.googleapis.com/auth/drive.file",
        title = "App-Created Files Only",
        description = "Least-privilege mode: only accesses files and folders created or opened with LibreDrive.",
    ),
    ;

    companion object {
        fun fromScopeUri(uri: String): OAuthScopeOption =
            entries.firstOrNull { it.scopeUri == uri } ?: FULL_DRIVE
    }
}

@Serializable
data class TokenBundle(
    val accessToken: String,
    val refreshToken: String? = null,
    val issuedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
    val scope: String,
    val tokenType: String = "Bearer",
) {
    val totalLifetimeSeconds: Long
        get() = ((expiresAtEpochMs - issuedAtEpochMs) / 1000L).coerceAtLeast(1L)

    fun remainingSeconds(nowEpochMs: Long): Long =
        ((expiresAtEpochMs - nowEpochMs) / 1000L).coerceAtLeast(0L)

    fun remainingFraction(nowEpochMs: Long): Float {
        val totalMs = (expiresAtEpochMs - issuedAtEpochMs).coerceAtLeast(1L)
        val remainingMs = (expiresAtEpochMs - nowEpochMs).coerceAtLeast(0L)
        return (remainingMs.toDouble() / totalMs.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    fun isExpired(nowEpochMs: Long, bufferSeconds: Long = 0L): Boolean =
        nowEpochMs >= (expiresAtEpochMs - (bufferSeconds.coerceAtLeast(0L) * 1000L))
}

enum class AuthStatus {
    NOT_CONFIGURED,
    CONFIGURED_SIGNED_OUT,
    AUTHORIZING,
    CONNECTED,
    TOKEN_EXPIRED,
    ERROR,
}

data class AuthUiState(
    val status: AuthStatus = AuthStatus.NOT_CONFIGURED,
    val credentials: OAuthClientCredentials? = null,
    val tokenBundle: TokenBundle? = null,
    val user: DriveUser? = null,
    val lastError: String? = null,
    val isRefreshingToken: Boolean = false,
    val isHardwareBackedKeystore: Boolean = false,
) {
    val isSignedIn: Boolean get() = tokenBundle != null
    val hasRefreshToken: Boolean get() = !tokenBundle?.refreshToken.isNullOrBlank()
}
