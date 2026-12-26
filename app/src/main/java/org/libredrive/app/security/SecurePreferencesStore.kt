package org.libredrive.app.security

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.libredrive.app.domain.model.OAuthClientCredentials
import org.libredrive.app.domain.model.PgpStoredKeyMaterial
import org.libredrive.app.domain.model.TokenBundle

interface SecureCredentialStorage {
    val isHardwareBacked: Boolean
    suspend fun saveCredentials(credentials: OAuthClientCredentials)
    suspend fun loadCredentials(): OAuthClientCredentials?
    suspend fun saveTokenBundle(bundle: TokenBundle)
    suspend fun loadTokenBundle(): TokenBundle?
    suspend fun savePgpMaterial(material: PgpStoredKeyMaterial)
    suspend fun loadPgpMaterial(): PgpStoredKeyMaterial?
    suspend fun clearPgpMaterial()
    suspend fun clearTokens()
    suspend fun wipeAll()
}

class SecurePreferencesStore(
    private val dataStore: DataStore<Preferences>,
    private val cipher: SecretCipher,
) : SecureCredentialStorage {

    private val json = Json { ignoreUnknownKeys = true }

    override val isHardwareBacked: Boolean
        get() = cipher.isHardwareBacked

    override suspend fun saveCredentials(credentials: OAuthClientCredentials) {
        val encoded = json.encodeToString(credentials)
        val encrypted = cipher.encrypt(encoded)
        dataStore.edit { prefs ->
            prefs[KEY_CREDENTIALS] = encrypted
        }
    }

    override suspend fun loadCredentials(): OAuthClientCredentials? {
        val encrypted = dataStore.data.first()[KEY_CREDENTIALS] ?: return null
        return try {
            val decrypted = cipher.decrypt(encrypted)
            json.decodeFromString<OAuthClientCredentials>(decrypted)
        } catch (_: Exception) {
            dataStore.edit { it.remove(KEY_CREDENTIALS) }
            null
        }
    }

    override suspend fun saveTokenBundle(bundle: TokenBundle) {
        val encoded = json.encodeToString(bundle)
        val encrypted = cipher.encrypt(encoded)
        dataStore.edit { prefs ->
            prefs[KEY_TOKENS] = encrypted
        }
    }

    override suspend fun loadTokenBundle(): TokenBundle? {
        val encrypted = dataStore.data.first()[KEY_TOKENS] ?: return null
        return try {
            val decrypted = cipher.decrypt(encrypted)
            json.decodeFromString<TokenBundle>(decrypted)
        } catch (_: Exception) {
            dataStore.edit { it.remove(KEY_TOKENS) }
            null
        }
    }

    override suspend fun savePgpMaterial(material: PgpStoredKeyMaterial) {
        val encoded = json.encodeToString(material)
        val encrypted = cipher.encrypt(encoded)
        dataStore.edit { prefs ->
            prefs[KEY_PGP_MATERIAL] = encrypted
        }
    }

    override suspend fun loadPgpMaterial(): PgpStoredKeyMaterial? {
        val encrypted = dataStore.data.first()[KEY_PGP_MATERIAL] ?: return null
        return try {
            val decrypted = cipher.decrypt(encrypted)
            json.decodeFromString<PgpStoredKeyMaterial>(decrypted)
        } catch (_: Exception) {
            dataStore.edit { it.remove(KEY_PGP_MATERIAL) }
            null
        }
    }

    override suspend fun clearPgpMaterial() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_PGP_MATERIAL)
        }
    }

    override suspend fun clearTokens() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_TOKENS)
        }
    }

    override suspend fun wipeAll() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_CREDENTIALS)
            prefs.remove(KEY_TOKENS)
            prefs.remove(KEY_PGP_MATERIAL)
        }
    }

    private companion object {
        val KEY_CREDENTIALS = stringPreferencesKey("enc_oauth_credentials_v1")
        val KEY_TOKENS = stringPreferencesKey("enc_oauth_tokens_v1")
        val KEY_PGP_MATERIAL = stringPreferencesKey("enc_pgp_material_v1")
    }
}
