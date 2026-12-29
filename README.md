# Flick Wallet

English · [Español](README.es.md) · [Português (Brasil)](README.pt-BR.md)

A fast, lightweight, self-custody native Android crypto wallet (~6 MB). Open source. No ads, no tracking.

Flick Wallet is made by [Xianwen Chen](https://xianwenchen.com). The source is licensed
GPL-3.0-only. You don't need an account, an email address or a phone number to use it.

- Bitcoin
- Ethereum: ETH, USDC, USDT
- Tron: TRX, USDT
- Solana: SOL, USDC, USDT

## Download

Get the APK at [flickwallet.app](https://flickwallet.app). It needs Android 12 or later on an
arm64 phone. The package ID is `app.flickwallet`. It is not on Google Play or F-Droid. See
[how to install it](https://flickwallet.app/help/install-flick-wallet-apk/).

To check your download, compare its SHA-256 with the `.sha256` file on the
[latest release](https://github.com/xianwen/flickwallet/releases/latest). The signing certificate
SHA-256, from `apksigner verify --print-certs`, is
`0f7beb1e2b280cbd6be28921c91436197e5e0c8caea8024f66aedd63e943d667`.

[Add to Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22app.flickwallet%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fxianwen%2Fflickwallet%22%2C%22author%22%3A%22Flick%20Wallet%22%2C%22name%22%3A%22Flick%20Wallet%22%2C%22additionalSettings%22%3A%22%7B%5C%22apkFilterRegEx%5C%22%3A%5C%22%5Eflick-wallet-mainnet-.%2A-release-signed%5C%5C%5C%5C.apk%24%5C%22%2C%5C%22appAuthor%5C%22%3A%5C%22Flick%20Wallet%5C%22%7D%22%7D). Obtainium installs Flick Wallet from our GitHub releases and offers new versions.

<p>
  <img src="screenshots/home.png" width="240" alt="Home screen with balances">
  <img src="screenshots/send.png" width="240" alt="Reviewing a send">
  <img src="screenshots/receive.png" width="240" alt="Receive screen with a QR code">
</p>

## Using the app

[docs/app-reference.md](docs/app-reference.md) describes what you can enter in the app and what
it shows or sends: wallet setup, Receive, Send, Activity, Settings and notifications.

## Verify the APK

Each release has the APK and its `.sha256` file. In the folder with both:

```sh
sha256sum -c flick-wallet-mainnet-vX.Y.Z-release-signed.apk.sha256
apksigner verify --print-certs flick-wallet-mainnet-vX.Y.Z-release-signed.apk
```

On macOS, use `shasum -a 256 -c` for the first line. `apksigner` is in the Android SDK
build-tools. It must print this signer certificate SHA-256:

```
0f7beb1e2b280cbd6be28921c91436197e5e0c8caea8024f66aedd63e943d667
```

## Reproducible build

Build on Linux x86-64. We rebuilt v0.6.26 there and it matched the release. A macOS build
does not match: `lib/arm64-v8a/libflick_core.so` comes out different.

You need:

- JDK 17 (we used Temurin 17.0.21.1)
- Android SDK platform 37.2, build-tools 36.0.0 and NDK 27.3.13750724
- Rust 1.100.1 through `rustup`, with the `aarch64-linux-android` and `x86_64-linux-android` targets
- `cargo-ndk` 4.1.2
- git and a C compiler
- [`apksigcopier`](https://github.com/obfusk/apksigcopier) 1.1.1

A Linux x86-64 container definition is in [`ci/toolchain/Dockerfile`](ci/toolchain/Dockerfile).

Check out the release tag. Download the APK of the same version from
[Releases](https://github.com/xianwen/flickwallet/releases) and save it as `official.apk`. Then:

```sh
./gradlew :app:assembleRelease -Pflick.unsigned=true
apksigcopier copy official.apk app/build/outputs/apk/release/app-release-unsigned.apk rebuilt.apk
cmp official.apk rebuilt.apk
```

`cmp` prints nothing when your build matches the released `app.flickwallet` APK.

## Tests

The unit tests of the Rust core (keys, addresses, signing) are in `rust/core`:

```sh
cd rust/core
cargo test --locked
```

GitHub runs them, with `cargo clippy` and the other checks in `.github/workflows/`, on every
push to `main` and every pull request.

## Report a bug or contribute

Report bugs and request features in this repository's issue tracker. See
[CONTRIBUTING.md](CONTRIBUTING.md) for how changes are accepted and what a pull request needs.

## Security

To report a vulnerability, see [SECURITY.md](SECURITY.md).

The website and the APK downloads use HTTPS. The app's own traffic is a separate matter: every
built-in server uses HTTPS or WSS, and the app refuses plain HTTP except to a private or
loopback address, such as your own node at home. The servers, what each one receives, and
the cleartext rule are in [docs/security/architecture.md](docs/security/architecture.md#network).

## Tracker scan

The project self-ran Exodus Standalone on the v0.6.26 APK against known tracker signatures. It
matched none of them. This is not proof of no tracking code. See
[docs/privacy/v0.6.26](docs/privacy/v0.6.26/README.md) for the scanner, signature list, coverage
and limits.

## License

GPL-3.0-only, see `LICENSE`. The bundled fonts have their own license, see
`ui/FONT-LICENSE.md`. The "Flick Wallet" name and logo are not covered by the GPL.
