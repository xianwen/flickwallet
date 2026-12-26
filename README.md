# Flick Wallet

A fast, lightweight, self-custody native Android crypto wallet (~6 MB). Free and open source. No ads, no tracking.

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

## Reproducible build

You need JDK 17, the Android SDK with NDK 27.3.13750724, Rust (through `rustup`) and
`cargo-ndk` 4.1.2. Check out the release tag, then:

```sh
./gradlew :app:assembleRelease -Pflick.unsigned=true
apksigcopier copy official.apk app/build/outputs/apk/release/app-release-unsigned.apk rebuilt.apk
cmp official.apk rebuilt.apk
```

`cmp` prints nothing when your build matches the released `app.flickwallet` APK.

## License

GPL-3.0-only, see `LICENSE`. The bundled fonts have their own license, see
`ui/FONT-LICENSE.md`. The "Flick Wallet" name and logo are not covered by the GPL.
