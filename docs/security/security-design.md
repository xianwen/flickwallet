# Secure design and cryptography

This page lists the secure design principles the Flick Wallet code applies, every cryptographic
algorithm it uses with its key length, and how it avoids weak algorithms. Each statement links to
the code that does it. The [security architecture](architecture.md) page has the full detail on
keys, data, permissions and network.

## Design principles

| Principle | What the code does |
|---|---|
| Small attack surface | The only exported activity is the launcher activity, and its only intent filter is `MAIN`/`LAUNCHER` ([AndroidManifest.xml](../../app/src/main/AndroidManifest.xml)). The app declares no deep links, no links that open it from a web page and no share targets. The other exported component is AndroidX's profile receiver, protected by the `DUMP` permission. See [Permissions](architecture.md#permissions). |
| Input validation with an allowlist | Pasted text on Send reads only `bitcoin:` payment links ([SendPick.kt](../../app/src/main/java/app/flickwallet/model/SendPick.kt), [app reference](../app-reference.md#recipient)). A scanned QR code is read only if it is a plain address or a link with one of four schemes: `bitcoin`, `ethereum`, `solana`, `tron`. Any other scheme is refused ([ScanPayload.kt](../../app/src/main/java/app/flickwallet/model/ScanPayload.kt), `SCHEMES`). Every address, typed, pasted or scanned, goes through the same per-chain validator with its checksum. |
| Least privilege | The app asks for 7 Android permissions, none for location, contacts, storage or phone. The camera is optional and asked for only on a tap on Scan; notifications are asked for only when turned on. See [Permissions](architecture.md#permissions). |
| Keys never touch the network | The Rust core ([rust/core/src](../../rust/core/src)) makes keys, derives addresses and signs. It has no networking and no logging, and none of its dependencies does networking ([Cargo.toml](../../rust/core/Cargo.toml)). The Kotlin network code receives addresses, unsigned transaction data for fee estimates and signed transactions, never a private key or the phrase. |
| Separation of privilege | Opening the vault needs the PIN and an Android Keystore key that never leaves the phone's secure hardware, so PIN guesses cannot run off the phone. See [Encrypted vault](architecture.md#encrypted-vault). |
| Fail-safe defaults | Every built-in server uses HTTPS or WSS. Plain HTTP is allowed only to loopback or private addresses, so a user can reach their own node on a home network. One OkHttp client enforces this in [CleartextGuard.kt](../../data/src/transport/kotlin/app/flickwallet/data/rpc/CleartextGuard.kt). Any other plain-HTTP request is refused before it connects. Plain-TCP Electrum connections follow the same private-address rule. See [Cleartext traffic](architecture.md#cleartext-traffic). |
| Complete mediation | CleartextGuard checks every request twice: before it connects, and again on the wire, including redirects. HTTPS never follows a redirect to HTTP. |
| Open design | The code, this page and the threat model are public. Security does not depend on keeping the design secret. |
| Short-lived secrets in memory | The master key lives in the Rust core behind a handle and is wiped when the last handle closes. Phrases, seeds and private keys are derived when needed, in buffers wiped after use (`zeroize`). |

## Algorithms and key lengths

All of these are fixed in the code. None is configurable.

| Use | Algorithm | Key or output length | Source |
|---|---|---|---|
| Recovery phrase entropy | OS CSPRNG (`getrandom`) | 128 bits (12 words) or 256 bits (24 words) | [mnemonic.rs](../../rust/core/src/mnemonic.rs) |
| Recovery phrase checksum | SHA-256 (BIP-39) | 4 or 8 bits of a 256-bit hash | [mnemonic.rs](../../rust/core/src/mnemonic.rs) |
| Seed from phrase | PBKDF2-HMAC-SHA512, 2048 rounds (BIP-39) | 512-bit seed | [mnemonic.rs](../../rust/core/src/mnemonic.rs) |
| Key derivation for Bitcoin, Ethereum and Tron | BIP-32 with HMAC-SHA512 | 256-bit secp256k1 private keys | [hd.rs](../../rust/core/src/hd.rs), [btc/xpub.rs](../../rust/core/src/btc/xpub.rs) |
| Key derivation for Solana | SLIP-0010 with HMAC-SHA512, hardened children only | 256-bit Ed25519 keys | [slip10.rs](../../rust/core/src/slip10.rs) |
| Bitcoin signatures | ECDSA on secp256k1, BIP-143 signature hash, low-S strict DER (BIP-66) | 256-bit keys | [btc/tx.rs](../../rust/core/src/btc/tx.rs) |
| Ethereum and Tron signatures | ECDSA on secp256k1, recoverable, low-S | 256-bit keys | [eth/tx.rs](../../rust/core/src/eth/tx.rs), [tron/tx.rs](../../rust/core/src/tron/tx.rs) |
| Solana signatures | Ed25519 | 256-bit keys | [solana/message.rs](../../rust/core/src/solana/message.rs) |
| Bitcoin addresses | HASH160 = RIPEMD-160 of SHA-256 | 160-bit address hash, fixed by the Bitcoin protocol | [btc/encoding.rs](../../rust/core/src/btc/encoding.rs) |
| Ethereum and Tron addresses, Ethereum transaction hashes | Keccak-256 | 256 bits | [keccak.rs](../../rust/core/src/keccak.rs) |
| Tron transaction IDs (the hash that is signed) | SHA-256 | 256 bits | [tron/tx.rs](../../rust/core/src/tron/tx.rs) |
| Base58Check checksums (Bitcoin, Tron) | double SHA-256 | 32-bit checksum | [codec.rs](../../rust/core/src/codec.rs) |
| Vault: wallet entropy under the master key | XChaCha20-Poly1305 | 256-bit key, 192-bit random nonce | [vault.rs](../../rust/core/src/vault.rs) |
| Vault master key | OS CSPRNG | 256 bits | [vault.rs](../../rust/core/src/vault.rs) |
| PIN stretching | Argon2id v1.3, 16-byte random salt, 46 MiB and 1 pass (19 MiB and 2 passes on a low-memory phone), 1 lane | 256-bit output | [vault.rs](../../rust/core/src/vault.rs), [PinVault.kt](../../core/src/main/java/app/flickwallet/core/security/PinVault.kt) |
| PIN device-key chain | HMAC-SHA256 with a non-exportable Android Keystore key | 256-bit output | [DeviceKey.kt](../../core/src/main/java/app/flickwallet/core/security/DeviceKey.kt) |
| Key that seals the master key | HMAC-SHA256 over the Argon2id output and the chain output | 256 bits | [vault.rs](../../rust/core/src/vault.rs) |
| Fingerprint wrap, your own server address, older-format wallet files | Android Keystore AES-GCM, 128-bit tag | 256-bit key | [Wraps.kt](../../core/src/main/java/app/flickwallet/core/security/Wraps.kt), [KeystoreAead.kt](../../core/src/main/java/app/flickwallet/core/security/KeystoreAead.kt), [KeyVault.kt](../../core/src/main/java/app/flickwallet/core/security/KeyVault.kt) |
| Temporary wrap after an update from the older vault format (at most 7 days) | Android Keystore RSA-OAEP, SHA-256 digest, MGF1 with SHA-1 | 2048-bit key | [Wraps.kt](../../core/src/main/java/app/flickwallet/core/security/Wraps.kt), `KeystoreWindowKey` |
| Pinned certificate for your own Electrum server (optional) | SHA-256 of the server certificate | 256 bits | [ElectrumConnection.kt](../../data/src/main/java/app/flickwallet/data/btc/electrum/ElectrumConnection.kt) |
| Network connections | Android platform TLS with the system trust store | set by the platform | [network_security_config.xml](../../app/src/main/res/xml/network_security_config.xml) |

The Rust crates that implement these are listed in [Cargo.toml](../../rust/core/Cargo.toml):
`k256`, `ed25519-dalek`, `sha2`, `sha3`, `hmac`, `pbkdf2`, `ripemd`, `argon2`,
`chacha20poly1305`, `getrandom` and `zeroize`. The core has no `unsafe` code of its own and no
C or C++.

## Weak algorithms

- No MD5, SHA-1, DES, 3DES or RC4 is used for any security purpose. The Kotlin code computes no
  hash other than SHA-256. The Rust core uses only the hashes in the table above, plus BLAKE2b,
  which Argon2id uses internally.
- The one use of SHA-1 is inside MGF1, the mask generation function of the temporary RSA-OAEP
  wrap above. The OAEP digest itself is SHA-256. The known SHA-1 weakness is collisions, and
  MGF1 does not depend on collision resistance: it only stretches a seed into a mask. The key
  exists only on installs that updated from the older vault format, lasts at most 7 days, and
  its private key needs the phone credential or a fingerprint on every use.
- `RSA/ECB/...` in that wrap is the Java name for single-block RSA. No block cipher runs in ECB
  mode.
- RIPEMD-160 appears only in Bitcoin addresses, where the protocol fixes it. It identifies an
  address and protects no secret.
- Bitcoin, Ethereum and Tron signatures are normalized to low-S, so a third party cannot change
  a signed transaction's hash by flipping the signature.
