# Third-Party Open Source Licenses

LibreDrive (`org.libredrive.app`) depends exclusively on Free and Open Source Software (FOSS). No Google Play Services, Firebase, proprietary SDKs, ads, or analytics binaries are included.

| Dependency | License | Purpose |
| --- | --- | --- |
| `androidx.core:core-ktx` | Apache-2.0 | Kotlin extensions for Android APIs |
| `androidx.activity:activity-compose` | Apache-2.0 | Edge-to-edge activity & ActivityResult Compose bridges |
| `androidx.lifecycle:*` | Apache-2.0 | Lifecycle-aware ViewModel & StateFlow integration |
| `androidx.navigation:navigation-compose` | Apache-2.0 | Type-safe Compose navigation graph |
| `androidx.compose.*` (BOM `2025.02.00`) | Apache-2.0 | Declarative UI, Canvas charts, Material 3 components & icons |
| `androidx.datastore:datastore-preferences` | Apache-2.0 | Local encrypted preference persistence |
| `androidx.browser:browser` | Apache-2.0 | Custom Tabs for RFC 8252 browser OAuth |
| `androidx.documentfile:documentfile` | Apache-2.0 | Storage Access Framework (SAF) tree browsing |
| `com.squareup.okhttp3:okhttp` | Apache-2.0 | HTTPS/TLS REST client for OAuth 2.0 & Drive API v3 |
| `org.jetbrains.kotlinx:kotlinx-serialization-json` | Apache-2.0 | JSON serialization for API DTOs and credentials |
| `org.jetbrains.kotlinx:kotlinx-coroutines-android` | Apache-2.0 | Structured concurrency & reactive Flows |
| `org.bouncycastle:bcprov-jdk18on` | MIT-style (Bouncy Castle License) | Pure-Java cryptographic primitives (lightweight `Bc*` API) |
| `org.bouncycastle:bcutil-jdk18on` | MIT-style (Bouncy Castle License) | ASN.1 / Cryptlib utility definitions required by OpenPGP |
| `org.bouncycastle:bcpg-jdk18on` | MIT-style (Bouncy Castle License) | OpenPGP (RFC 4880/9580) streaming encryption, decryption & key parsing |

## Test-Only Dependencies

| Dependency | License |
| --- | --- |
| `junit:junit` | EPL-1.0 |
| `org.jetbrains.kotlinx:kotlinx-coroutines-test` | Apache-2.0 |
| `com.squareup.okhttp3:mockwebserver` | Apache-2.0 |
