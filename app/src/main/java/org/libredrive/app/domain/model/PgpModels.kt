package org.libredrive.app.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class PgpKeyMetadata(
    val fingerprintHex: String,
    val keyIdHex: String,
    val primaryUserId: String,
    val algorithmName: String,
    val bitStrength: Int,
    val isExpired: Boolean,
    val hasEncryptionSubkey: Boolean,
) {
    val formattedFingerprint: String
        get() = fingerprintHex.uppercase().chunked(4).joinToString(" ")
}

@Serializable
data class PgpStoredKeyMaterial(
    val publicKeyArmored: String? = null,
    val secretKeyArmored: String? = null,
    val storedPassphrase: String? = null,
    val publicKeyMeta: PgpKeyMetadata? = null,
    val secretKeyMeta: PgpKeyMetadata? = null,
)

data class PgpUiState(
    val isEnabled: Boolean = false,
    val encryptLocalDiskWrites: Boolean = true,
    val encryptUploadsInTransit: Boolean = true,
    val storePassphraseInKeystore: Boolean = false,
    val publicKeyMeta: PgpKeyMetadata? = null,
    val secretKeyMeta: PgpKeyMetadata? = null,
    val hasStoredPassphrase: Boolean = false,
    val hasSessionPassphrase: Boolean = false,
    val isReadyToEncrypt: Boolean = false,
    val isReadyToDecrypt: Boolean = false,
)
