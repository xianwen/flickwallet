# OWASP MASVS self-assessment

Flick Wallet's self-assessment against [OWASP MASVS v2](https://mas.owasp.org/MASVS/). Each row
says what the code does and where.

Status values: met, partly, not met, not applicable.

Tests named below are in the project's internal test suite. The public repository holds the
source needed to build the APK and the Rust unit tests inside `rust/core/src`; the Kotlin and
Rust integration tests are not published.

Details: [architecture.md](architecture.md).

## STORAGE

| Control | Status | Evidence |
|---|---|---|
| MASVS-STORAGE-1: stores sensitive data securely | met | Only the wallet entropy is stored, sealed with XChaCha20-Poly1305 under a master key wrapped by Argon2id over the PIN plus an Android Keystore HMAC chain. [vault.rs](../../rust/core/src/vault.rs), [PinVault.kt](../../core/src/main/java/app/flickwallet/core/security/PinVault.kt). Tests: `rust/core/tests/vault.rs`, `PinVaultTest`. |
| MASVS-STORAGE-2: prevents leakage of sensitive data | met | `allowBackup="false"` and every domain excluded from cloud backup and device transfer ([AndroidManifest.xml](../../app/src/main/AndroidManifest.xml), [data_extraction_rules.xml](../../app/src/main/res/xml/data_extraction_rules.xml)). Release builds strip `android.util.Log` ([proguard-rules.pro](../../app/proguard-rules.pro)). The diagnostic log stays in private storage, is filtered for secrets before each line is written and leaves the phone only through Export logs, whose copy goes to Downloads ([architecture.md](architecture.md#overview)). The phrase is never put on the clipboard. Addresses, balances and history are kept unencrypted in app-private storage. |

## CRYPTO

| Control | Status | Evidence |
|---|---|---|
| MASVS-CRYPTO-1: uses current, strong cryptography | met | Argon2id, XChaCha20-Poly1305, HMAC-SHA256 (RustCrypto crates, versions pinned in [Cargo.lock](../../rust/core/Cargo.lock)); AES-256-GCM and RSA-2048 OAEP in the Android Keystore. Randomness from the OS CSPRNG (`getrandom`). |
| MASVS-CRYPTO-2: manages keys per best practices | met | Non-exportable Keystore keys, StrongBox when present, TEE otherwise ([DeviceKey.kt](../../core/src/main/java/app/flickwallet/core/security/DeviceKey.kt), [KeystoreAead.kt](../../core/src/main/java/app/flickwallet/core/security/KeystoreAead.kt)). The master key stays in Rust, is opened per action and wiped with `zeroize`. New salt and nonce on every PIN change. |

## AUTH

| Control | Status | Evidence |
|---|---|---|
| MASVS-AUTH-1: secure remote authentication | not applicable | No accounts, no login and no backend. |
| MASVS-AUTH-2: secure local authentication | met | The PIN unwraps the key (it is not a flag check). Wrong tries are rate-limited and counted before the check ([PinLimiter.kt](../../core/src/main/java/app/flickwallet/core/security/PinLimiter.kt)). Fingerprint unlock uses a Keystore key bound to a strong biometric and used through `BiometricPrompt` with a `CryptoObject` ([Wraps.kt](../../core/src/main/java/app/flickwallet/core/security/Wraps.kt)). Tests: `PinLimiterTest`, `ForgotPinTest`. |
| MASVS-AUTH-3: extra authentication for sensitive operations | met | Sending, showing the phrase, adding or removing a wallet, weakening App lock, turning on fingerprint unlock and changing the PIN each ask for the PIN or fingerprint. |

## NETWORK

| Control | Status | Evidence |
|---|---|---|
| MASVS-NETWORK-1: secures all network traffic | partly | Every built-in server is HTTPS or WSS with system trust anchors. The platform config allows cleartext ([network_security_config.xml](../../app/src/main/res/xml/network_security_config.xml)) so users can reach their own server at a private IP; the app refuses plain HTTP to any other host on every request, redirects included ([CleartextGuard.kt](../../data/src/transport/kotlin/app/flickwallet/data/rpc/CleartextGuard.kt)). A static check of the platform config reports cleartext as allowed. Test: `CleartextGuardTest`. |
| MASVS-NETWORK-2: identity pinning for endpoints the developer controls | not met | The one endpoint the project runs, the update check at `flickwallet.app`, uses standard TLS without pinning. It returns only a version number, and the update banner opens a fixed web address ([UpdateFeed.kt](../../data/src/main/java/app/flickwallet/data/update/UpdateFeed.kt)). A user's own Electrum server can be pinned to its certificate's SHA-256. |

## PLATFORM

| Control | Status | Evidence |
|---|---|---|
| MASVS-PLATFORM-1: uses IPC securely | met | Exported components: the launcher activity, and AndroidX's `ProfileInstallReceiver`, protected by the `DUMP` permission. Job services are not exported. No content provider. No deep links. |
| MASVS-PLATFORM-2: uses WebViews securely | not applicable | The app has no WebView. |
| MASVS-PLATFORM-3: uses the user interface securely | met | `FLAG_SECURE` on secret screens and PIN pads, overlays hidden and accessibility marked data-sensitive on PIN pads ([MainActivity.kt](../../app/src/main/java/app/flickwallet/MainActivity.kt)). Review warns on look-alike addresses ([ReviewLookAlike.kt](../../app/src/main/java/app/flickwallet/screens/ReviewLookAlike.kt)). |

## CODE

| Control | Status | Evidence |
|---|---|---|
| MASVS-CODE-1: requires an up-to-date platform | met | `minSdk` 31 (Android 12), `targetSdk` 36 ([app/build.gradle.kts](../../app/build.gradle.kts)). |
| MASVS-CODE-2: has a mechanism to enforce updates | partly | A daily check tells the user when a newer version exists ([UpdateCheck.kt](../../app/src/main/java/app/flickwallet/model/UpdateCheck.kt)). It does not force the update. |
| MASVS-CODE-3: uses components without known vulnerabilities | partly | Gradle dependencies are pinned and checked by checksum ([verification-metadata.xml](../../gradle/verification-metadata.xml)) and against an allow-list at build time. Rust dependencies are checked by [cargo-audit](../../.github/workflows/cargo-audit.yml) and [cargo-deny](../../.github/workflows/cargo-deny.yml). Gradle dependencies have no automated vulnerability scan. |
| MASVS-CODE-4: validates and sanitizes untrusted input | met | Addresses are validated in Rust before a send (format and checksum). Server responses have size caps and are parsed as typed values. [CodeQL](../../.github/workflows/codeql.yml) and [Semgrep](../../.github/workflows/semgrep.yml) scan the source. Not exhaustively reviewed. |

## RESILIENCE

Flick is open source and its APK is reproducible, so it relies on Android's signature check and
on rebuilding from source rather than on hiding its code.

| Control | Status | Evidence |
|---|---|---|
| MASVS-RESILIENCE-1: validates platform integrity | not met | No root or emulator detection. |
| MASVS-RESILIENCE-2: implements anti-tampering | not met | No self-check of the APK. Android verifies the APK signature at install and update; the signing certificate SHA-256 is published in the README. |
| MASVS-RESILIENCE-3: implements anti-static analysis | not met | R8 shrinks and renames code in release builds. The source is public. |
| MASVS-RESILIENCE-4: implements anti-dynamic analysis | not met | No debugger or hooking detection. Release builds are not debuggable. |

## PRIVACY

| Control | Status | Evidence |
|---|---|---|
| MASVS-PRIVACY-1: minimizes access to sensitive data and resources | met | Six platform permissions (plus one signature permission that the AndroidX library defines), none for location, contacts, camera, storage or phone. Notifications are asked for in context ([architecture.md](architecture.md#permissions)). |
| MASVS-PRIVACY-2: prevents identification of the user | partly | No account, analytics, advertising ID or device identifier. Public blockchain servers see the phone's IP address and the wallet's addresses. Ethereum servers can link the addresses read in one request, and before a send is confirmed, the fee and recipient checks send its recipient on Ethereum, Tron and Solana, and its amount on Ethereum and Solana ([architecture.md](architecture.md#before-you-confirm-a-send)). The price services and the update check see the IP address. Users can use their own Bitcoin or Ethereum server. |
| MASVS-PRIVACY-3: is transparent about data collection and usage | partly | Every server and what it receives is listed in [architecture.md](architecture.md#servers-the-app-contacts). The website's Security page lists the hosts. The [privacy policy](https://flickwallet.app/privacy/) does not list the servers or what each receives. |
| MASVS-PRIVACY-4: offers user control over their data | partly | Own servers for Bitcoin and Ethereum, notifications can be turned off, removing a wallet deletes its data. The price and update requests cannot be turned off (the update check is off for F-Droid installs). |
