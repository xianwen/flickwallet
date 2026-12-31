# Security architecture

This page describes what the Flick Wallet code does to protect keys and data, which servers it
contacts, and what it does not protect against. It covers the official release build
(`app.flickwallet`). Every statement links to the source that implements it.

Related: [secure design and cryptography](security-design.md) (design principles, every algorithm and key length, weak algorithms), [OWASP MASVS self-assessment](owasp-masvs.md), [security policy](../../SECURITY.md).

## Overview

- The app is a native Android app (Kotlin) with a Rust core. The Rust core
  ([rust/core/src](../../rust/core/src)) makes keys, derives addresses, and builds and signs
  transactions. It has no networking and no logging.
- Transactions are built and signed on the phone, and the recovery phrase and private keys
  never leave it. The only transactions the app broadcasts are signed ones. Before you confirm a
  send, some servers also receive the recipient, and on some networks the amount, to check the
  recipient and estimate the fee. See [Before you confirm a send](#before-you-confirm-a-send).
- The release build runs on mainnet only. Testnet servers named in the code are used by debug
  builds only ([release DebugEndpoints](../../app/src/release/java/app/flickwallet/model/DebugEndpoints.kt)).
- The app has no analytics, crash reporting or advertising SDK. Dependencies are checked against
  an allow-list at build time ([app/build.gradle.kts](../../app/build.gradle.kts), `checkDependencies`).
- Release builds remove `android.util.Log` calls with R8 ([app/proguard-rules.pro](../../app/proguard-rules.pro)).
- Every build keeps a diagnostic log in the app's private storage, which is excluded from backup:
  sync and notification events and the last crash, at most 1 MiB of lines plus 32,000 characters
  of crash text ([Diag.kt](../../data/src/main/java/app/flickwallet/data/diag/Diag.kt),
  [Diagnostics.kt](../../app/src/main/java/app/flickwallet/diag/Diagnostics.kt)). The app never
  sends it. Export logs in Settings copies it to Downloads/flick-wallet-log.txt, where it stays
  until deleted, and opens the share sheet. Lines name wallets by number, shorten transaction
  hashes to their first 6 and last 4 characters and name an error by its exception class only,
  never its message. No call writes a key, phrase, PIN, address or amount. The last crash is the
  exception's full stack trace, messages included. Each line also passes a pattern filter before it is written. The filter removes the
  value after a sensitive name (`pin=`, `seed=`, `key=`, `balance=` and similar), runs of 6 or more
  words of 3 to 8 letters, runs of 25 or more letters and digits, 16 or more hex digits, derivation
  paths, 12 or more digits, decimal numbers and numbers with a coin unit. The crash stack trace
  passes it as one text, so a value split across its lines is still caught. It cannot recognize a short number written without a label, such as a PIN or a
  small amount in base units.

## Keys

### Recovery phrase

- A new wallet gets 16 bytes (12 words) or 32 bytes (24 words) of entropy from the operating
  system's CSPRNG (`getrandom`). See `generate_entropy` in
  [rust/core/src/mnemonic.rs](../../rust/core/src/mnemonic.rs).
- The app stores only this entropy. The phrase, seed and private keys are derived from it in the
  Rust core when they are needed, in buffers that are wiped after use (`zeroize`).

### Encrypted vault

The vault is in [rust/core/src/vault.rs](../../rust/core/src/vault.rs) and
[core/src/main/java/app/flickwallet/core/security](../../core/src/main/java/app/flickwallet/core/security).

- Each wallet's entropy is sealed with XChaCha20-Poly1305 under the install's master key. The
  associated data binds the file format, the vault id and the key id. The entropy does not cross
  into Kotlin.
- The master key is 32 random bytes. It lives in the Rust core behind a handle, is opened for one
  action at a time, and is wiped when the last handle closes. It is not cached.
- The master key is stored wrapped under the PIN:
  1. Argon2id over the 6-digit PIN and a 16-byte random salt: 46 MiB, 1 pass, 1 lane, or
     19 MiB and 2 passes on a low-memory phone ([PinVault.kt](../../core/src/main/java/app/flickwallet/core/security/PinVault.kt)).
     The stored parameters have a floor and a ceiling, checked before Argon2id runs.
  2. A chain of HMAC-SHA256 calls with an Android Keystore key that never leaves the phone's
     secure hardware ([DeviceKey.kt](../../core/src/main/java/app/flickwallet/core/security/DeviceKey.kt)).
     The chain length is set at PIN setup to what fits in about 100 ms. Every PIN guess needs this
     key, so guesses cannot be run off the phone.
  3. The key that seals the master key is derived in Rust from the Argon2id output and the chain
     output. The Argon2id output never leaves Rust.
- A new salt and nonce are used on every PIN change.
- Optional fingerprint unlock adds a second wrap under a Keystore AES key that needs a strong
  biometric on every use and is invalidated when a fingerprint is added
  ([Wraps.kt](../../core/src/main/java/app/flickwallet/core/security/Wraps.kt)).
- Installs that updated from the older vault format get a third wrap for at most 7 days: an
  RSA-2048 OAEP Keystore key whose private key needs the phone credential or a fingerprint
  ([Wraps.kt](../../core/src/main/java/app/flickwallet/core/security/Wraps.kt)).
- Every error for a wrong PIN, a wrong key or a changed file is the same error, so a caller learns
  only that the open failed.

### Android Keystore and StrongBox

- Keystore keys are created in StrongBox when the phone has it, and in the TEE otherwise
  ([DeviceKey.kt](../../core/src/main/java/app/flickwallet/core/security/DeviceKey.kt),
  [KeystoreAead.kt](../../core/src/main/java/app/flickwallet/core/security/KeystoreAead.kt)).
- The device key for the PIN chain needs no user authentication, so it survives removing the
  phone's screen lock.
- A user's own server address (which can hold an API key) is encrypted with a separate Keystore
  AES-256-GCM key that needs no authentication, because the app uses it without a prompt
  (`EndpointSecrets` in [KeyVault.kt](../../core/src/main/java/app/flickwallet/core/security/KeyVault.kt)).

### PIN limiter

[PinLimiter.kt](../../core/src/main/java/app/flickwallet/core/security/PinLimiter.kt):

- The first 5 wrong PINs are free. After that, the waits before the next try are 1 min, 5 min,
  15 min, 1 h, 3 h, 8 h, then 24 h before every later try. The limiter never wipes the wallet.
- Each try is counted and written to disk (with fsync) before the PIN is checked, so killing the
  app during a try still counts it.
- Waits use the time since boot, not the wall clock. A reboot restarts the current wait in full.
- A missing or unreadable limiter file is treated as the 24 h step.

### What asks for the PIN

Unlocking the app (when App lock is on; the default is after 1 minute away), sending, showing the
phrase, adding or removing a wallet, a weaker App lock, turning on fingerprint unlock and changing
the PIN.

## Data on the phone

- Vault files are in the app's `noBackupFilesDir`.
- `android:allowBackup="false"`, and
  [data_extraction_rules.xml](../../app/src/main/res/xml/data_extraction_rules.xml) excludes every
  domain from cloud backup and from device transfer.
- Addresses, balances, prices and transaction history are stored unencrypted in the app's private
  SQLite database, so Home can draw before unlock. They are not secret keys, but they show what the
  wallet holds to anyone who can read the app's private storage.
- Removing the last wallet deletes the vault files, the Keystore keys, the database and the
  cached history.

## Screen protections

[MainActivity.kt](../../app/src/main/java/app/flickwallet/MainActivity.kt), `applySecure`:

- `FLAG_SECURE` (no screenshots, no screen recording, blank in recents) on the phrase backup,
  phrase view, import, every PIN pad, Set PIN, Review and while the app is locked.
- The PIN pads hide other apps' overlay windows (`setHideOverlayWindows`), are marked
  data-sensitive for accessibility services on Android 14 and later, and show no digit.
- With App lock on, the recents thumbnail is disabled on Android 13 and later.
- The app never copies a phrase or key to the clipboard.

## Permissions

The merged manifest of the release APK declares 7 Android permissions and 1 permission it
defines itself (`CAMERA` from FEAT-3; the rest as listed below). Verified with `aapt2 dump xmltree` on the official v0.6.26 APK and on a release
build of v0.6.27; both lists are the same.

| Permission | Declared by | Why |
|---|---|---|
| `INTERNET` | app ([AndroidManifest.xml](../../app/src/main/AndroidManifest.xml)); also OkHttp | Talk to blockchain servers |
| `ACCESS_NETWORK_STATE` | app | Know when the phone is offline |
| `USE_BIOMETRIC` | app | Fingerprint unlock |
| `POST_NOTIFICATIONS` | app | Incoming transaction notifications; asked when turned on |
| `HIDE_OVERLAY_WINDOWS` | app | Hide other apps' overlays on PIN pads |
| `CAMERA` | app | Scan a recipient's QR code on Send; asked on the scan tap. Frames are decoded on the phone by ZXing and never stored or sent |
| `RECEIVE_BOOT_COMPLETED` | app's `data` module ([data AndroidManifest.xml](../../data/src/main/AndroidManifest.xml)) | Keep a pending-send check scheduled across a reboot |
| `app.flickwallet.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` (defined, `signature`) | AndroidX Core library | Protects the app's own runtime broadcast receivers; only apps signed with the same key can hold it |

No permission has a `maxSdkVersion`. The app asks for no location, contacts, storage or phone
permission. The camera is optional (`uses-feature android:required="false"`).

Components in the merged manifest:

- `MainActivity`: exported, as the launcher activity.
- Three `JobService`s (pending send, history backfill, periodic refresh): not exported, and
  protected by `BIND_JOB_SERVICE`.
- `androidx.profileinstaller.ProfileInstallReceiver`: exported by the AndroidX library and
  protected by the `DUMP` permission, which only the system and adb hold.
- The `androidx.startup` content provider is removed; the merged manifest has no provider.

## Network

All network code uses one OkHttp client ([Http.kt](../../data/src/transport/kotlin/app/flickwallet/data/rpc/Http.kt)),
except Bitcoin Electrum connections to a user's own server, which use their own sockets.

### Servers the app contacts

Every built-in server uses HTTPS or WSS. Each operator sees the phone's IP address and the
requests it receives.

| Host | Purpose | Chain | Default | What a request contains |
|---|---|---|---|---|
| `ethereum-rpc.publicnode.com` | JSON-RPC and WebSocket | Ethereum | yes | wallet addresses (balances, nonces, token balances, logs); before you confirm a send, the recipient and the unsigned transaction (see below); signed transactions |
| `eth.drpc.org` | JSON-RPC and WebSocket | Ethereum | yes | same |
| `api.routescan.io` | transaction history | Ethereum | yes | wallet address |
| `mempool.space` | Esplora API | Bitcoin | yes | wallet addresses (balances, history, coins), fee rates (no address), signed transactions |
| `blockstream.info` | Esplora API, fallback | Bitcoin | yes | same |
| `mempool.bullbitcoin.com` | Esplora API, last resort: asked only when both servers above fail, stall or are rate limited | Bitcoin | yes | same, and the status of a pending transaction it listed (see notes) |
| `api.trongrid.io` | node API and history | Tron | yes | wallet address; before you confirm a send, the recipient (see below); signed transactions |
| `tron-rpc.publicnode.com` | node API | Tron | yes | same |
| `api.mainnet-beta.solana.com` | JSON-RPC | Solana | yes | wallet address and token accounts; before you confirm a send, the recipient's accounts and the unsigned transaction (see below); signed transactions |
| `solana-rpc.publicnode.com` | JSON-RPC | Solana | yes | same |
| `api.coinbase.com` | USD prices | none | yes | the price pair only |
| `api.kraken.com` | USD prices | none | yes | the price pair only |
| `flickwallet.app` | update check, `GET /app/latest.json` | none | yes, at most once a day | `User-Agent: FlickWallet-App` only; no app version or device data |
| your Ethereum server | JSON-RPC | Ethereum | optional | as for the public Ethereum servers |
| your Electrum server | Electrum protocol | Bitcoin | optional | as for the public Bitcoin servers |

Sources: [Profiles.kt](../../data/src/protocol/kotlin/app/flickwallet/data/protocol/Profiles.kt),
[Networks.kt](../../data/src/main/java/app/flickwallet/data/model/Networks.kt),
[BtcSync.kt](../../data/src/main/java/app/flickwallet/data/btc/BtcSync.kt),
[PriceFeed.kt](../../data/src/main/java/app/flickwallet/data/price/PriceFeed.kt),
[UpdateFeed.kt](../../data/src/main/java/app/flickwallet/data/update/UpdateFeed.kt),
[UpdateCheck.kt](../../app/src/main/java/app/flickwallet/model/UpdateCheck.kt).

Notes:

- On Ethereum, the balances of up to 10 accounts are read in one call
  ([RoundBuilder.kt](../../data/src/main/java/app/flickwallet/data/sync/RoundBuilder.kt),
  `BALANCE_GROUP`), so the server can see that those addresses belong together.
- Prices also come from Chainlink price feed contracts on Ethereum, read with `eth_call` through
  the Ethereum servers above. That call contains no wallet address.
- The automatic update check is off for installs made by an F-Droid client.
- Bitcoin reads on a cold start (no server answered yet) go to `mempool.space` and
  `blockstream.info` at once, and the first answer is used, so both see the addresses read then.
  This was already so with two servers (v0.4.2). `mempool.bullbitcoin.com` gets none of these
  reads unless both fail ([Esplora.kt](../../data/src/main/java/app/flickwallet/data/btc/Esplora.kt),
  `FailoverIndexer`).
- A pending Bitcoin transaction that drops out of the listing is checked by transaction ID
  ([BtcDropCheck.kt](../../data/src/main/java/app/flickwallet/data/btc/BtcDropCheck.kt)). The
  servers are asked one at a time and the check stops at the first answer that is not "not
  found". `mempool.bullbitcoin.com` is asked only about a transaction it listed, after both
  other servers said "not found". While it has the transaction or gives no clear answer, it is
  asked again after 15 minutes, then after twice as long each time, up to 4 hours. With your own
  server and public fallback off, its answer decides. With public fallback on, the public servers
  are asked when it gives no answer or a server error, or when it says "not found" about a
  transaction they listed themselves.
- A broadcast refused for good is sent to one more server to confirm the refusal
  ([BtcRefusalCheck.kt](../../data/src/main/java/app/flickwallet/data/btc/BtcRefusalCheck.kt)):
  `mempool.space` and `blockstream.info` confirm each other's refusals, and
  `mempool.bullbitcoin.com` never gets a transaction one of them answered. Your own server's
  refusal decides alone.
- With your own Electrum server on, Bitcoin requests go only to it. Your own Ethereum server is
  added to the public ones.
- Your own Electrum server can use TLS checked by the system trust store, or TLS pinned to the
  server certificate's SHA-256.
- Block explorer links (mempool.space, etherscan.io, tronscan.org, explorer.solana.com) open in
  the browser only when you tap them.

### Before you confirm a send

The servers of the chosen network receive these requests while Send and Review prepare a
transaction, before you confirm it. Nothing here is signed, and none of it contains a key.

| Network | Sent before you confirm | Recipient | Amount |
|---|---|---|---|
| Bitcoin | Your own addresses (balances, history and coins) and a request for fee rates with no address ([BtcSync.kt](../../data/src/main/java/app/flickwallet/data/btc/BtcSync.kt), [Esplora.kt](../../data/src/main/java/app/flickwallet/data/btc/Esplora.kt)) | no | no |
| Ethereum | A code check of the recipient address (`eth_getCode`) and a gas estimate (`eth_estimateGas`) with your address, the recipient or token contract, the value and the call data. For a token, the call data holds the recipient and the amount ([SendService.kt](../../data/src/main/java/app/flickwallet/data/send/SendService.kt), [EthReads.kt](../../data/src/main/java/app/flickwallet/data/eth/EthReads.kt)) | yes | yes |
| Tron | An account lookup of the recipient (`getaccount`). For USDT, an energy estimate (`triggerconstantcontract`) of a transfer of 1 unit from your address to the recipient ([TronProviders.kt](../../data/src/main/java/app/flickwallet/data/chain/tron/TronProviders.kt), [TronClient.kt](../../data/src/main/java/app/flickwallet/data/chain/tron/TronClient.kt)) | yes | no |
| Solana | The recipient's accounts, the unsigned message for the fee (`getFeeForMessage`), and a simulation of the unsigned transaction with an empty signature (`simulateTransaction`). The message holds the recipient and the amount ([SolanaSend.kt](../../data/src/main/java/app/flickwallet/data/chain/solana/SolanaSend.kt)) | yes | yes |

The signed transaction is broadcast only after you confirm (Bitcoin `POST /tx`, Ethereum
`eth_sendRawTransaction`, Tron `broadcasthex`, Solana `sendTransaction`).

### Cleartext traffic

[network_security_config.xml](../../app/src/main/res/xml/network_security_config.xml) sets
`cleartextTrafficPermitted="true"` with system trust anchors only. Scanners such as Android Lint
and MobSF report this.

The reason: a user can run their own Ethereum node on their home network, often at a plain
`http://192.168.x.x:8545` address. Android's network security config can list domain names but
not IP address ranges, so it cannot allow "any private address" and refuse the rest.

The app enforces the rule itself in
[CleartextGuard.kt](../../data/src/transport/kotlin/app/flickwallet/data/rpc/CleartextGuard.kt),
on its one OkHttp client:

- Plain `http` and `ws` are refused before connecting unless the host is loopback (`localhost`,
  `127.0.0.1`, `::1`) or a private address: `10/8`, `172.16/12`, `192.168/16`,
  `fc00::/7`, `fe80::/10`, or a `.local` name.
- A network interceptor checks every request again on the wire, including redirects, and checks
  that a `.local` name resolved to a private or loopback address.
- `.onion` hosts are refused.
- HTTPS never follows a redirect to HTTP, and the update check follows no redirects.
- The settings screens refuse to save a plain-HTTP server outside these ranges
  ([Endpoints.kt](../../app/src/main/java/app/flickwallet/model/Endpoints.kt),
  [RpcServerSetup.kt](../../app/src/main/java/app/flickwallet/model/RpcServerSetup.kt)).

Electrum plain TCP follows the same private-address rule
([ElectrumAddress.kt](../../data/src/main/java/app/flickwallet/data/btc/electrum/ElectrumAddress.kt)).

## Threat model

### What Flick defends against

| Threat | What the code does |
|---|---|
| Lost or stolen phone, locked | The phrase is encrypted under a key that needs the PIN and this phone's Keystore key. PIN tries are rate-limited. App lock hides balances. |
| Offline guessing from a copy of the app's files | Each PIN guess needs the phone's Keystore key, so a copy of the files alone cannot be brute-forced elsewhere. |
| Cloud backup or device transfer leaking the vault | Backup is off and every domain is excluded from extraction. |
| Screenshots, screen recording, recents thumbnail | `FLAG_SECURE` on secret screens and PIN pads. |
| Overlay (tapjacking) attacks on the PIN pad | Other apps' overlays are hidden while a pad is shown. |
| Clipboard reading of the phrase | The phrase is never put on the clipboard. |
| Swapped or poisoned recipient address | Review shows the full recipient address. It warns, and needs a second tap, when an address has the same first 4 and last 4 characters as one of your own addresses, or as an address the sending account sent to before, but a different middle ([ReviewLookAlike.kt](../../app/src/main/java/app/flickwallet/screens/ReviewLookAlike.kt)). |
| A malicious or faulty public server | Transactions are built and signed locally. A server can hide or misreport balances and history, or refuse to broadcast. It cannot sign or change a signed transaction. |
| Network eavesdropping | Built-in servers use TLS with the system trust store. Plain HTTP only to private or loopback addresses. |
| Leaking secrets through logs | Release builds strip `android.util.Log` calls; the Rust core does not log. The on-device diagnostic log's lines get no keys, phrases, PINs, addresses or amounts from the code, and its last crash keeps exception messages. A pattern filter removes text shaped like those from both before anything is written; it cannot catch a short number without a label. The log leaves the phone only through Export logs, and the exported copy stays in Downloads until deleted ([Overview](#overview)). |

### What Flick does not defend against

| Threat | Why |
|---|---|
| Someone who knows your PIN and has your unlocked phone | They can send funds. |
| A rooted or compromised phone | Code with root can read app memory and files, skip the PIN limiter and try PINs on the phone itself. Each guess still costs Argon2id plus the Keystore chain; the project's estimate for trying all 1,000,000 six-digit PINs is about 1 to 4 days. |
| Malware using Android accessibility services | It can read the screen outside the PIN pads. |
| A malicious keyboard | Flick uses its own PIN pad, but recipient addresses and amounts are typed with the system keyboard. |
| Approving a bad transaction | The app shows what will be sent; it cannot know the user's intent. |
| A lost recovery phrase | Without the phrase, a wallet on a lost or reset phone cannot be recovered. |
| Server privacy | Public servers see your IP address and your addresses, can link the Ethereum addresses read together, and before you confirm a send can see its recipient and, on Ethereum and Solana, its amount ([Before you confirm a send](#before-you-confirm-a-send)). Use your own Bitcoin or Ethereum server, or a VPN, if this matters to you. |
| Wrong balances from servers | The app does not run a light client; balances are what the servers report. |
| Supply-chain attacks on dependencies | Versions are pinned, Gradle dependencies are checked by checksum, and Rust uses a locked `Cargo.lock`. This narrows but does not remove the risk. |

## Checking a release

- The release APK is reproducible: see "Reproducible build" in the [README](../../README.md).
  The [rebuild workflow](../../.github/workflows/reproduce.yml) rebuilds each release from its tag,
  compares it with the published APK and records a build attestation.
- The official signing certificate SHA-256 is in the [README](../../README.md).
