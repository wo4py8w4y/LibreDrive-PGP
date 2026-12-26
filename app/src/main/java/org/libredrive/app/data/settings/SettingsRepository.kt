package org.libredrive.app.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.libredrive.app.domain.model.OAuthScopeOption

data class AppSettings(
    val chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES,
    val verifyChecksumOnMove: Boolean = true,
    val trashOnDriveMove: Boolean = true,
    val wifiOnlyTransfers: Boolean = false,
    val tokenRefreshBufferSeconds: Long = 300L,
    val selectedScope: OAuthScopeOption = OAuthScopeOption.FULL_DRIVE,
    val safTreeUris: Set<String> = emptySet(),
    val wizardCompletedSteps: Set<Int> = emptySet(),
    val pgpEnabled: Boolean = false,
    val pgpEncryptDiskWrites: Boolean = true,
    val pgpEncryptInTransit: Boolean = true,
    val pgpStorePassphrase: Boolean = false,
) {
    companion object {
        const val CHUNK_ALIGNMENT_BYTES = 262_144 // 256 KiB required by Google Drive resumable upload
        const val DEFAULT_CHUNK_SIZE_BYTES = 1_048_576 // 1 MiB
        val AVAILABLE_CHUNK_SIZES = listOf(262_144, 524_288, 1_048_576, 4_194_304)
        val AVAILABLE_REFRESH_BUFFERS = listOf(60L, 180L, 300L, 600L)

        fun normalizeChunkSize(bytes: Int): Int {
            val minAligned = CHUNK_ALIGNMENT_BYTES
            if (bytes < minAligned) return minAligned
            val multiples = bytes / CHUNK_ALIGNMENT_BYTES
            return multiples * CHUNK_ALIGNMENT_BYTES
        }
    }
}

class SettingsRepository(
    private val dataStore: DataStore<Preferences>,
) {
    val settings: Flow<AppSettings> = dataStore.data.map { prefs ->
        AppSettings(
            chunkSizeBytes = AppSettings.normalizeChunkSize(
                prefs[KEY_CHUNK_SIZE_BYTES] ?: AppSettings.DEFAULT_CHUNK_SIZE_BYTES,
            ),
            verifyChecksumOnMove = prefs[KEY_VERIFY_CHECKSUM_ON_MOVE] ?: true,
            trashOnDriveMove = prefs[KEY_TRASH_ON_DRIVE_MOVE] ?: true,
            wifiOnlyTransfers = prefs[KEY_WIFI_ONLY_TRANSFERS] ?: false,
            tokenRefreshBufferSeconds = (prefs[KEY_TOKEN_REFRESH_BUFFER_SECONDS] ?: 300L).coerceIn(30L, 1800L),
            selectedScope = OAuthScopeOption.fromScopeUri(
                prefs[KEY_SELECTED_SCOPE] ?: OAuthScopeOption.FULL_DRIVE.scopeUri,
            ),
            safTreeUris = prefs[KEY_SAF_TREE_URIS] ?: emptySet(),
            wizardCompletedSteps = (prefs[KEY_WIZARD_COMPLETED_STEPS] ?: emptySet())
                .mapNotNull { it.toIntOrNull() }
                .toSet(),
            pgpEnabled = prefs[KEY_PGP_ENABLED] ?: false,
            pgpEncryptDiskWrites = prefs[KEY_PGP_ENCRYPT_DISK_WRITES] ?: true,
            pgpEncryptInTransit = prefs[KEY_PGP_ENCRYPT_IN_TRANSIT] ?: true,
            pgpStorePassphrase = prefs[KEY_PGP_STORE_PASSPHRASE] ?: false,
        )
    }

    suspend fun setChunkSizeBytes(bytes: Int) {
        val normalized = AppSettings.normalizeChunkSize(bytes)
        dataStore.edit { it[KEY_CHUNK_SIZE_BYTES] = normalized }
    }

    suspend fun setVerifyChecksumOnMove(enabled: Boolean) {
        dataStore.edit { it[KEY_VERIFY_CHECKSUM_ON_MOVE] = enabled }
    }

    suspend fun setTrashOnDriveMove(enabled: Boolean) {
        dataStore.edit { it[KEY_TRASH_ON_DRIVE_MOVE] = enabled }
    }

    suspend fun setWifiOnlyTransfers(enabled: Boolean) {
        dataStore.edit { it[KEY_WIFI_ONLY_TRANSFERS] = enabled }
    }

    suspend fun setTokenRefreshBufferSeconds(seconds: Long) {
        dataStore.edit { it[KEY_TOKEN_REFRESH_BUFFER_SECONDS] = seconds.coerceIn(30L, 1800L) }
    }

    suspend fun setSelectedScope(scope: OAuthScopeOption) {
        dataStore.edit { it[KEY_SELECTED_SCOPE] = scope.scopeUri }
    }

    suspend fun addSafTreeUri(uriString: String) {
        dataStore.edit { prefs ->
            val current = prefs[KEY_SAF_TREE_URIS] ?: emptySet()
            prefs[KEY_SAF_TREE_URIS] = current + uriString
        }
    }

    suspend fun removeSafTreeUri(uriString: String) {
        dataStore.edit { prefs ->
            val current = prefs[KEY_SAF_TREE_URIS] ?: emptySet()
            prefs[KEY_SAF_TREE_URIS] = current - uriString
        }
    }

    suspend fun setWizardStepCompleted(step: Int, completed: Boolean) {
        dataStore.edit { prefs ->
            val current = prefs[KEY_WIZARD_COMPLETED_STEPS] ?: emptySet()
            prefs[KEY_WIZARD_COMPLETED_STEPS] = if (completed) {
                current + step.toString()
            } else {
                current - step.toString()
            }
        }
    }

    suspend fun setPgpEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_PGP_ENABLED] = enabled }
    }

    suspend fun setPgpEncryptDiskWrites(enabled: Boolean) {
        dataStore.edit { it[KEY_PGP_ENCRYPT_DISK_WRITES] = enabled }
    }

    suspend fun setPgpEncryptInTransit(enabled: Boolean) {
        dataStore.edit { it[KEY_PGP_ENCRYPT_IN_TRANSIT] = enabled }
    }

    suspend fun setPgpStorePassphrase(enabled: Boolean) {
        dataStore.edit { it[KEY_PGP_STORE_PASSPHRASE] = enabled }
    }

    suspend fun resetWizard() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_WIZARD_COMPLETED_STEPS)
        }
    }

    suspend fun clearAll() {
        dataStore.edit { it.clear() }
    }

    private companion object {
        val KEY_CHUNK_SIZE_BYTES = intPreferencesKey("chunk_size_bytes")
        val KEY_VERIFY_CHECKSUM_ON_MOVE = booleanPreferencesKey("verify_checksum_on_move")
        val KEY_TRASH_ON_DRIVE_MOVE = booleanPreferencesKey("trash_on_drive_move")
        val KEY_WIFI_ONLY_TRANSFERS = booleanPreferencesKey("wifi_only_transfers")
        val KEY_TOKEN_REFRESH_BUFFER_SECONDS = longPreferencesKey("token_refresh_buffer_seconds")
        val KEY_SELECTED_SCOPE = stringPreferencesKey("selected_scope")
        val KEY_SAF_TREE_URIS = stringSetPreferencesKey("saf_tree_uris")
        val KEY_WIZARD_COMPLETED_STEPS = stringSetPreferencesKey("wizard_completed_steps")
        val KEY_PGP_ENABLED = booleanPreferencesKey("pgp_enabled")
        val KEY_PGP_ENCRYPT_DISK_WRITES = booleanPreferencesKey("pgp_encrypt_disk_writes")
        val KEY_PGP_ENCRYPT_IN_TRANSIT = booleanPreferencesKey("pgp_encrypt_in_transit")
        val KEY_PGP_STORE_PASSPHRASE = booleanPreferencesKey("pgp_store_passphrase")
    }
}
