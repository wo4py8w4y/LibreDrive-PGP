package org.libredrive.app.data.pgp

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.libredrive.app.data.settings.AppSettings
import org.libredrive.app.data.settings.SettingsRepository
import org.libredrive.app.domain.model.PgpKeyMetadata
import org.libredrive.app.domain.model.PgpStoredKeyMaterial
import org.libredrive.app.domain.model.PgpUiState
import org.libredrive.app.security.SecureCredentialStorage
import org.libredrive.app.security.pgp.PgpCryptoEngine
import org.libredrive.app.security.pgp.PgpCryptoException
import java.util.Arrays

class PgpKeyRepository(
    private val credentialStorage: SecureCredentialStorage,
    private val settingsRepository: SettingsRepository,
    private val cryptoEngine: PgpCryptoEngine = PgpCryptoEngine(),
) {
    private val lock = Any()
    private var cachedMaterial = PgpStoredKeyMaterial()
    private var sessionPassphrase: CharArray? = null
    private var secretKeyRequiresPassphrase: Boolean = true
    private var latestSettings = AppSettings()

    private val _state = MutableStateFlow(PgpUiState())
    val state: StateFlow<PgpUiState> = _state.asStateFlow()

    suspend fun initialize() {
        val loaded = credentialStorage.loadPgpMaterial() ?: PgpStoredKeyMaterial()
        val requiresPass = loaded.secretKeyArmored?.let { cryptoEngine.isSecretKeyPassphraseProtected(it) } ?: true
        synchronized(lock) {
            cachedMaterial = loaded
            secretKeyRequiresPassphrase = requiresPass
            emitLocked()
        }
    }

    fun onSettingsUpdated(settings: AppSettings) {
        synchronized(lock) {
            latestSettings = settings
            emitLocked()
        }
    }

    suspend fun importPublicKey(rawBytes: ByteArray): Result<PgpKeyMetadata> = try {
        val parsed = cryptoEngine.parsePublicKey(rawBytes)
        val updated = synchronized(lock) {
            cachedMaterial.copy(
                publicKeyArmored = parsed.armored,
                publicKeyMeta = parsed.metadata,
            )
        }
        credentialStorage.savePgpMaterial(updated)
        synchronized(lock) {
            cachedMaterial = updated
            emitLocked()
        }
        Result.success(parsed.metadata)
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun importSecretKey(
        rawBytes: ByteArray,
        passphrase: CharArray?,
        rememberPassphraseInKeystore: Boolean,
    ): Result<PgpKeyMetadata> = try {
        val parsed = cryptoEngine.parseSecretKey(rawBytes, passphrase)
        val requiresPass = cryptoEngine.isSecretKeyPassphraseProtected(parsed.secretArmored)
        val updated = synchronized(lock) {
            // Fill public key automatically if user only imported a secret key export
            val publicArmored = cachedMaterial.publicKeyArmored ?: parsed.derivedPublicArmored
            val publicMeta = cachedMaterial.publicKeyMeta ?: parsed.derivedPublicMetadata
            cachedMaterial.copy(
                publicKeyArmored = publicArmored,
                publicKeyMeta = publicMeta,
                secretKeyArmored = parsed.secretArmored,
                secretKeyMeta = parsed.secretMetadata,
                storedPassphrase = if (rememberPassphraseInKeystore && passphrase != null && passphrase.isNotEmpty()) {
                    String(passphrase)
                } else {
                    null
                },
            )
        }
        settingsRepository.setPgpStorePassphrase(rememberPassphraseInKeystore)
        credentialStorage.savePgpMaterial(updated)
        synchronized(lock) {
            zeroSessionPassphraseLocked()
            cachedMaterial = updated
            secretKeyRequiresPassphrase = requiresPass
            sessionPassphrase = passphrase?.copyOf()
            emitLocked()
        }
        Result.success(parsed.secretMetadata)
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun unlockSessionPassphrase(
        passphrase: CharArray,
        rememberInKeystore: Boolean,
    ): Result<Unit> {
        val secretArmored = synchronized(lock) { cachedMaterial.secretKeyArmored }
            ?: return Result.failure(PgpCryptoException("Import a PGP secret key first."))
        if (!cryptoEngine.verifySecretKeyPassphrase(secretArmored, passphrase)) {
            return Result.failure(PgpCryptoException("Incorrect passphrase for your imported PGP secret key."))
        }
        val updated = synchronized(lock) {
            cachedMaterial.copy(
                storedPassphrase = if (rememberInKeystore) String(passphrase) else null,
            )
        }
        settingsRepository.setPgpStorePassphrase(rememberInKeystore)
        credentialStorage.savePgpMaterial(updated)
        synchronized(lock) {
            zeroSessionPassphraseLocked()
            cachedMaterial = updated
            sessionPassphrase = passphrase.copyOf()
            emitLocked()
        }
        return Result.success(Unit)
    }

    fun lockSessionPassphrase() {
        synchronized(lock) {
            zeroSessionPassphraseLocked()
            emitLocked()
        }
    }

    suspend fun forgetStoredPassphrase() {
        val updated = synchronized(lock) {
            cachedMaterial.copy(storedPassphrase = null)
        }
        credentialStorage.savePgpMaterial(updated)
        settingsRepository.setPgpStorePassphrase(false)
        synchronized(lock) {
            zeroSessionPassphraseLocked()
            cachedMaterial = updated
            emitLocked()
        }
    }

    suspend fun clearPgpKeys() {
        credentialStorage.clearPgpMaterial()
        settingsRepository.setPgpEnabled(false)
        settingsRepository.setPgpStorePassphrase(false)
        synchronized(lock) {
            zeroSessionPassphraseLocked()
            cachedMaterial = PgpStoredKeyMaterial()
            secretKeyRequiresPassphrase = true
            emitLocked()
        }
    }

    fun clearSessionMemoryOnly() {
        synchronized(lock) {
            zeroSessionPassphraseLocked()
            emitLocked()
        }
    }

    fun getActivePublicKeyArmored(): String? = synchronized(lock) {
        cachedMaterial.publicKeyArmored
    }

    fun getActiveSecretKeyAndPassphrase(): Pair<String, CharArray?>? = synchronized(lock) {
        val secret = cachedMaterial.secretKeyArmored ?: return null
        val pass = sessionPassphrase?.copyOf() ?: cachedMaterial.storedPassphrase?.toCharArray()
        secret to pass
    }

    fun getUnlockedSecretKeyAndPassphrase(): Pair<String, CharArray?>? = synchronized(lock) {
        val secret = cachedMaterial.secretKeyArmored ?: return null
        if (secretKeyRequiresPassphrase && sessionPassphrase == null && cachedMaterial.storedPassphrase.isNullOrEmpty()) {
            return null
        }
        val pass = sessionPassphrase?.copyOf() ?: cachedMaterial.storedPassphrase?.toCharArray()
        secret to pass
    }

    private fun zeroSessionPassphraseLocked() {
        sessionPassphrase?.let { Arrays.fill(it, '\u0000') }
        sessionPassphrase = null
    }

    private fun emitLocked() {
        val pubMeta = cachedMaterial.publicKeyMeta
        val secMeta = cachedMaterial.secretKeyMeta
        val hasStoredPass = !cachedMaterial.storedPassphrase.isNullOrEmpty()
        val hasSessionPass = sessionPassphrase != null
        val readyToEncrypt = cachedMaterial.publicKeyArmored != null && pubMeta?.isExpired == false
        val readyToDecrypt = cachedMaterial.secretKeyArmored != null &&
            (hasStoredPass || hasSessionPass || !secretKeyRequiresPassphrase)
        _state.value = PgpUiState(
            isEnabled = latestSettings.pgpEnabled,
            encryptLocalDiskWrites = latestSettings.pgpEncryptDiskWrites,
            encryptUploadsInTransit = latestSettings.pgpEncryptInTransit,
            storePassphraseInKeystore = latestSettings.pgpStorePassphrase,
            publicKeyMeta = pubMeta,
            secretKeyMeta = secMeta,
            hasStoredPassphrase = hasStoredPass,
            hasSessionPassphrase = hasSessionPass,
            isReadyToEncrypt = readyToEncrypt,
            isReadyToDecrypt = readyToDecrypt,
        )
    }
}
