# Flick Wallet

English · [Español](README.es.md) · [Português (Brasil)](README.pt-BR.md)

A fast, lightweight, self-custody native Android crypto wallet (~6 MB). Open source. No ads, no tracking.

<p>
  <img src="screenshots/home.png" width="240" alt="Home screen with balances">
  <img src="screenshots/send.png" width="240" alt="Reviewing a send">
  <img src="screenshots/receive.png" width="240" alt="Receive screen with a QR code">
</p>

- Bitcoin
- Ethereum: ETH, USDC, USDT
- Tron: TRX, USDT
- Solana: SOL, USDC, USDT

## Download

Get the APK at [flickwallet.app](https://flickwallet.app). It needs Android 12 or later on an
arm64 phone.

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

You need JDK 17, the Android SDK with NDK 27.3.13750724, Rust (through `rustup`) and
`cargo-ndk` 4.1.2. Check out the release tag, then:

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
