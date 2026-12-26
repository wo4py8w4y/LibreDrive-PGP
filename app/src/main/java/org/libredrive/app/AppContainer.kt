package org.libredrive.app

import android.content.Context
import android.net.ConnectivityManager
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.libredrive.app.data.auth.AuthRepository
import org.libredrive.app.data.auth.GoogleOAuthClient
import org.libredrive.app.data.drive.GoogleDriveApiClient
import org.libredrive.app.data.drive.StorageAnalyzer
import org.libredrive.app.data.local.LocalFileRepository
import org.libredrive.app.data.settings.AppSettings
import org.libredrive.app.data.settings.SettingsRepository
import org.libredrive.app.data.telemetry.TelemetryInterceptor
import org.libredrive.app.data.telemetry.TelemetryRepository
import org.libredrive.app.data.transfer.TransferManager
import org.libredrive.app.security.AndroidKeyStoreCipher
import org.libredrive.app.security.SecurePreferencesStore
import java.util.concurrent.TimeUnit

private val Context.libreDriveDataStore: DataStore<Preferences> by preferencesDataStore(name = "libredrive_secure_store")

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val dataStore: DataStore<Preferences> = appContext.libreDriveDataStore
    val settingsRepository = SettingsRepository(dataStore)

    @Volatile
    private var latestSettings = AppSettings()

    val telemetryRepository = TelemetryRepository()

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .addInterceptor(TelemetryInterceptor(telemetryRepository))
        .build()

    private val cipher = AndroidKeyStoreCipher()
    private val credentialStorage = SecurePreferencesStore(dataStore, cipher)
    private val oauthClient = GoogleOAuthClient(httpClient = httpClient)

    val authRepository = AuthRepository(
        credentialStorage = credentialStorage,
        oauthClient = oauthClient,
        telemetryRepository = telemetryRepository,
        refreshBufferSecondsProvider = { latestSettings.tokenRefreshBufferSeconds },
    )

    val driveClient = GoogleDriveApiClient(
        httpClient = httpClient,
        tokenProvider = { forceRefresh -> authRepository.getValidAccessToken(forceRefresh) },
        telemetryRepository = telemetryRepository,
    )

    val storageAnalyzer = StorageAnalyzer(driveClient = driveClient)
    val localFileRepository = LocalFileRepository(appContext)

    val transferManager = TransferManager(
        scope = appScope,
        driveClient = driveClient,
        localStorage = localFileRepository,
        settingsProvider = { latestSettings },
        isMeteredNetworkProvider = { isNetworkMetered() },
    )

    init {
        appScope.launch {
            settingsRepository.settings.collect { settings ->
                latestSettings = settings
            }
        }
        appScope.launch {
            latestSettings = settingsRepository.settings.first()
            authRepository.initialize()
        }
    }

    fun networkStatusLabel(): String {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return "Unknown"
        val network = cm.activeNetwork ?: return "Offline"
        val caps = cm.getNetworkCapabilities(network) ?: return "Offline"
        val isWifi = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
        val isCell = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
        val isEthernet = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
        val metered = cm.isActiveNetworkMetered
        val base = when {
            isWifi -> "Wi-Fi"
            isEthernet -> "Ethernet"
            isCell -> "Cellular"
            else -> "Connected"
        }
        return if (metered) "$base (Metered)" else base
    }

    private fun isNetworkMetered(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        return cm.isActiveNetworkMetered
    }
}
