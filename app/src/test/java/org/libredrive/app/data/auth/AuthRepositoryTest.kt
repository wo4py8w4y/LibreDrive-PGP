package org.libredrive.app.data.auth

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.libredrive.app.data.telemetry.TelemetryRepository
import org.libredrive.app.domain.model.AuthStatus
import org.libredrive.app.domain.model.OAuthClientCredentials
import org.libredrive.app.domain.model.TokenBundle
import org.libredrive.app.security.SecureCredentialStorage
import java.util.concurrent.TimeUnit

private class InMemoryCredentialStorage : SecureCredentialStorage {
    var creds: OAuthClientCredentials? = null
    var tokens: TokenBundle? = null
    var pgp: org.libredrive.app.domain.model.PgpStoredKeyMaterial? = null
    override val isHardwareBacked: Boolean = false
    override suspend fun saveCredentials(credentials: OAuthClientCredentials) { creds = credentials }
    override suspend fun loadCredentials(): OAuthClientCredentials? = creds
    override suspend fun saveTokenBundle(bundle: TokenBundle) { tokens = bundle }
    override suspend fun loadTokenBundle(): TokenBundle? = tokens
    override suspend fun savePgpMaterial(material: org.libredrive.app.domain.model.PgpStoredKeyMaterial) { pgp = material }
    override suspend fun loadPgpMaterial(): org.libredrive.app.domain.model.PgpStoredKeyMaterial? = pgp
    override suspend fun clearPgpMaterial() { pgp = null }
    override suspend fun clearTokens() { tokens = null }
    override suspend fun wipeAll() { creds = null; tokens = null; pgp = null }
}

class AuthRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var storage: InMemoryCredentialStorage
    private lateinit var telemetry: TelemetryRepository
    private var fakeNowMs = 1_000_000L

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        storage = InMemoryCredentialStorage()
        telemetry = TelemetryRepository(clock = { fakeNowMs })
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun codeExchange_omitsClientSecretWhenNull_andIncludesWhenPresent() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"tok1","refresh_token":"ref1","expires_in":3600,"scope":"https://www.googleapis.com/auth/drive"}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"tok2","refresh_token":"ref2","expires_in":3600,"scope":"https://www.googleapis.com/auth/drive"}""",
            ),
        )

        val oauthClient = GoogleOAuthClient(
            httpClient = OkHttpClient(),
            tokenUrl = server.url("/token").toString(),
            revokeUrl = server.url("/revoke").toString(),
            clock = { fakeNowMs },
        )

        val t1 = oauthClient.exchangeAuthorizationCode(
            credentials = OAuthClientCredentials("id.apps.googleusercontent.com", null),
            code = "code1",
            codeVerifier = "verifier1",
            redirectUri = "http://127.0.0.1:12345/oauth2callback",
            requestedScope = "https://www.googleapis.com/auth/drive",
        )
        val req1Body = server.takeRequest().body.readUtf8()
        assertFalse(req1Body.contains("client_secret="))
        assertEquals("tok1", t1.accessToken)
        assertEquals("ref1", t1.refreshToken)

        oauthClient.exchangeAuthorizationCode(
            credentials = OAuthClientCredentials("id.apps.googleusercontent.com", "GOCSPX-secret"),
            code = "code2",
            codeVerifier = "verifier2",
            redirectUri = "http://127.0.0.1:12345/oauth2callback",
            requestedScope = "https://www.googleapis.com/auth/drive",
        )
        val req2Body = server.takeRequest().body.readUtf8()
        assertTrue(req2Body.contains("client_secret=GOCSPX-secret"))
    }

    @Test
    fun concurrentGetValidAccessToken_coalescesRefresh_andPreservesRefreshToken() = runTest {
        storage.saveCredentials(OAuthClientCredentials("abc.apps.googleusercontent.com", null))
        storage.saveTokenBundle(
            TokenBundle(
                accessToken = "old-access-token",
                refreshToken = "persistent-refresh-token",
                issuedAtEpochMs = fakeNowMs - 3_500_000L,
                expiresAtEpochMs = fakeNowMs + 60_000L, // inside 300s refresh buffer
                scope = "https://www.googleapis.com/auth/drive",
            ),
        )

        // Response intentionally omits refresh_token, mimicking Google OAuth behavior
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBodyDelay(150, TimeUnit.MILLISECONDS)
                .setBody("""{"access_token":"new-access-token","expires_in":3600}"""),
        )

        val oauthClient = GoogleOAuthClient(
            httpClient = OkHttpClient(),
            tokenUrl = server.url("/token").toString(),
            revokeUrl = server.url("/revoke").toString(),
            clock = { fakeNowMs },
        )
        val repo = AuthRepository(
            credentialStorage = storage,
            oauthClient = oauthClient,
            telemetryRepository = telemetry,
            refreshBufferSecondsProvider = { 300L },
            clock = { fakeNowMs },
        )
        repo.initialize()

        val tokens = (1..5).map {
            async { repo.getValidAccessToken() }
        }.awaitAll()

        assertEquals(listOf("new-access-token", "new-access-token", "new-access-token", "new-access-token", "new-access-token"), tokens)
        assertEquals("Only one HTTP refresh must occur across 5 concurrent callers", 1, server.requestCount)
        assertEquals("persistent-refresh-token", storage.tokens?.refreshToken)
        assertEquals(1, telemetry.snapshot.value.tokenRefreshCount)
    }

    @Test
    fun signOutAndRevoke_callsRevokeEndpointAndClearsTokensOnly() = runTest {
        storage.saveCredentials(OAuthClientCredentials("abc.apps.googleusercontent.com", null))
        storage.saveTokenBundle(
            TokenBundle(
                accessToken = "acc",
                refreshToken = "ref-to-revoke",
                issuedAtEpochMs = fakeNowMs,
                expiresAtEpochMs = fakeNowMs + 3_600_000L,
                scope = "https://www.googleapis.com/auth/drive",
            ),
        )
        server.enqueue(MockResponse().setResponseCode(200))

        val oauthClient = GoogleOAuthClient(
            httpClient = OkHttpClient(),
            tokenUrl = server.url("/token").toString(),
            revokeUrl = server.url("/revoke").toString(),
            clock = { fakeNowMs },
        )
        val repo = AuthRepository(storage, oauthClient, telemetry, clock = { fakeNowMs })
        repo.initialize()
        repo.signOutAndRevoke()

        val req = server.takeRequest()
        assertEquals("/revoke", req.path)
        assertTrue(req.body.readUtf8().contains("token=ref-to-revoke"))
        assertNull(storage.tokens)
        assertEquals(AuthStatus.CONFIGURED_SIGNED_OUT, repo.state.value.status)
    }
}
