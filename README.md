# LibreDrive

**LibreDrive** (`org.libredrive.app`) is a 100% Free and Open Source (GPL-3.0) Android file manager for Google Drive and local storage.

It uses **zero Google Play Services**, **zero Firebase**, **zero analytics/ads/crash SDKs**, and **zero proprietary blobs** — making it suitable for F-Droid, de-Googled Android ROMs (GrapheneOS, CalyxOS, LineageOS), and privacy-conscious users.

## Features

- **Unified File Manager (Local Storage & Google Drive)**
  - Browse your App Workspace, user-linked Storage Access Framework (SAF) folders (`Downloads`, `DCIM`, SD cards), or optional full device storage (`MANAGE_EXTERNAL_STORAGE`).
  - Browse **My Drive** and **Trash**, search, sort (Name / Modified / Size), create folders, rename, move between Drive folders, duplicate, star/unstar, trash, restore, and permanently delete.
  - Multi-select contextual actions: **Copy → Drive**, **Move → Drive**, **Copy → Local**, **Move → Local**.
  - **Safe Verified Moves**: Before deleting any source file on a Move operation, LibreDrive verifies the returned ID, byte size, and MD5 checksum (for regular files). If transfer fails, is cancelled, or checksum mismatches, the source file is preserved intact.
  - Exports native Google Workspace docs (Docs → PDF, Sheets → XLSX, Slides → PPTX, Drawings → PNG) on download.

- **Novice-Friendly Setup Wizard (Setup Tab)**
  - Interactive 5-step walkthrough explaining how to create your own free Google Cloud **Desktop app** OAuth Client ID.
  - Direct links to each Google Cloud Console screen, Test User warning, one-tap **`credentials.json` import**, and manual Client ID / optional Client Secret entry with live format validation.
  - Choice between **Full Google Drive** (`drive`) and least-privilege **App-Created Files Only** (`drive.file`) scopes.

- **Live Telemetry & Status Page (Status Tab)**
  - **Token Lifetime Gauge**: Animated 270° radial countdown, issued time, refresh token presence, refresh counter, and manual **Refresh Token Now**.
  - **Connection & Copying Speed**: Real-time rolling 60-second Upload/Download line chart (Compose Canvas), current/peak/average throughput, total bytes transferred, network type badge, and active transfer progress cards with ETA and cancel.
  - **API Calls Telemetry**: Total calls, calls/minute, success rate %, P95 latency, category breakdown bar chart, copyable sanitized JSON summary, and recent sanitized API call log (query strings, auth codes, and tokens are stripped before recording).

- **Storage Space Breakdown (Storage Tab)**
  - Instant account quota bar (**Drive Files**, **Trash**, **Other Google Services**, **Free Space**).
  - Deep paginated scanner producing a **file-type donut chart** (Videos, Images, Audio, Documents, Archives, Other, Trash), top 15 largest files (with quick Trash action), top 10 folders by recursive descendant size (with cycle protection), and **exact duplicate detection by MD5** showing reclaimable space.

## Security Architecture

- **RFC 8252 + RFC 7636 OAuth 2.0 PKCE (`S256`)** via AndroidX Custom Tabs (`androidx.browser`) and an ephemeral loopback callback server strictly bound to `127.0.0.1:0`.
- **Constant-time `state` verification** (`MessageDigest.isEqual`) to prevent CSRF attacks.
- **Android Keystore `AES-256-GCM`** encryption at rest for OAuth Client ID/Secret and access/refresh tokens in Jetpack DataStore.
- **`allowBackup="false"`**, explicit backup/device-transfer exclusion rules, and **TLS-only** `network_security_config.xml`.
- **Drive query escaping** (`\` and `'`), filename traversal checks, and zero secret logging in telemetry.

## Building & Testing

```bash
./gradlew testDebugUnitTest
./gradlew lintDebug
./gradlew assembleDebug
```

Debug APK output: `app/build/outputs/apk/debug/app-debug.apk`.

## License

GNU General Public License v3.0 — see [LICENSE](LICENSE) and [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).
