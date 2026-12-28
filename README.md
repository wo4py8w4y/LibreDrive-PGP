# LibreDrive PGP

**LibreDrive PGP** (`org.libredrive.pgp`) is a fork of [LibreDrive](../LibreDrive) (`org.libredrive.app`) that adds optional, seamless **OpenPGP (AES-256 + MDC)** encryption for files written to local disk and files in transit to/from Google Drive — using user-supplied PGP keys (no in-app key generation required).

It remains **100% Free and Open Source (GPL-3.0)** with **zero Google Play Services**, **zero Firebase**, **zero analytics/ads/crash SDKs**, and **zero proprietary blobs**.

## What's New in This Fork

- **Optional Seamless OpenPGP Encryption (Setup → PGP Encryption)**
  - **Bring your own key**: Import an ASCII-armored (`.asc`) or binary OpenPGP public key (and optionally a secret key + passphrase for decryption) by file picker or paste dialog. LibreDrive PGP never generates keys inside the app.
  - **Encrypt files written to local disk**: Downloads from Google Drive (and existing local files via **Encrypt on Disk (PGP)**) are streamed straight through OpenPGP `AES-256` with an MDC integrity packet so plaintext never touches local storage.
  - **Encrypt files in transit & on Google Drive**: Local files are encrypted into a ciphertext staging stream before upload and uploaded with `.pgp` suffix and `application/pgp-encrypted` MIME type. Already-encrypted `.pgp`/`.gpg` files are uploaded/downloaded without double-encrypting.
  - **Seamless UX**: In the Files view, encrypted files display clean filenames (with a compact `PGP` badge), retain their underlying file-type icon and **Storage Breakdown** category (e.g., `vacation.mp4.pgp` categorizes under **Videos**), and preserve `.pgp` automatically on rename.
  - **Pure Bouncy Castle lightweight (`Bc*`) APIs**: Avoids Android's stripped built-in JCA `"BC"` provider entirely.
  - **Android Keystore at rest**: Imported PGP key material (and optional remembered passphrase) is encrypted with Android Keystore `AES-256-GCM` and excluded from backups. Session-only passphrases live in memory as a `CharArray` and are zeroed on lock/sign-out/wipe.

## Core LibreDrive Features

- Unified Local Storage (App Workspace, SAF tree folders, optional full device storage) and Google Drive (`My Drive` & `Trash`) file manager.
- Verified Safe Moves (ID + size + MD5 checksum verified before deleting source; corrupt local downloads removed on mismatch).
- Novice 5-step guided Google Cloud Desktop OAuth PKCE setup wizard (`credentials.json` import or manual entry).
- Live Status & Telemetry dashboard (token lifetime gauge, rolling 60-second throughput line chart, sanitized API logs).
- Drive storage breakdown (stacked quota bar, category donut chart, largest files, top folders with cycle guard, exact MD5 duplicates).

## Building & Testing

```bash
./gradlew clean testDebugUnitTest lintDebug assembleDebug assembleRelease --no-daemon
```

## Publishing a Signed Release APK

Pushing a version tag runs [`.github/workflows/publish.yml`](.github/workflows/publish.yml), which follows the same signing and release pattern as `SoundKandee`:

- **Signed release tags** (e.g., `v1.0.0-pgp`): verifies unit tests and the FOSS classpath, builds a keystore-signed `app-release.apk`, uploads it as a workflow artifact, and attaches it to the tag's GitHub Release.
- **Debug pre-release tags** (e.g., `v1.0.0-pgp-debug`): requires no signing secrets, builds a pre-signed debug `app-debug.apk`, uploads it as a workflow artifact, and attaches it to a GitHub Pre-release for testing.

Before publishing, add these repository Actions secrets:

- `RELEASE_KEYSTORE_BASE64`: base64-encoded contents of the release JKS keystore
- `RELEASE_KEYSTORE_PASSWORD`: keystore store password
- `RELEASE_KEY_PASSWORD`: password for the key alias (`upload` by default)
- `RELEASE_KEY_ALIAS` *(optional)*: overrides the default `upload` key alias

To build a signed release APK locally:

```bash
KEYSTORE_PATH=/path/to/my-upload-key.jks \
STORE_PASSWORD=... \
KEY_PASSWORD=... \
./gradlew :app:assembleRelease --no-daemon
```

## License

GNU General Public License v3.0 — see [LICENSE](LICENSE) and [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).
