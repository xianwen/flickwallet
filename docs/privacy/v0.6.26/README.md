# Tracker signature scan, v0.6.26

Exodus Standalone matched 0 of the 428 known tracker code signatures it applies to the official
v0.6.26 APK. This is a self-run check against known signatures, not proof of no tracking code.
Full output: [exodus-report.json](exodus-report.json).

- APK: `flick-wallet-mainnet-v0.6.26-release-signed.apk`, `app.flickwallet` 0.6.26 (62600),
  SHA-256 `09d4e2aad11363197631346658fdcef1b017efe750427a95bc6518c5cb31b0b0`. Signer certificate
  SHA-256 `0f7beb1e2b280cbd6be28921c91436197e5e0c8caea8024f66aedd63e943d667` (apksigner).
- Scanner: [exodus-standalone](https://github.com/Exodus-Privacy/exodus-standalone) commit
  `1c7e8ef151afa09822fc6235669c150a7da3c15f`, exodus-core 1.3.14, androguard 4.1.1, Python 3.11,
  Debian `dexdump` 11.0.0+r48-5. PyQt5 (androguard's GUI) was not installed: it has no arm64 build.
- Signatures: `https://reports.exodus-privacy.eu.org/api/trackers`, retrieved
  2026-12-27T03:59:34Z, SHA-256 `bf6922f7c95ceb130fcfabf96c32c615e60d62ca507a4b82dcd74b41061c5121`:
  432 trackers, 428 with a code signature.

## Coverage and limits

- `classes.dex` declares 5,090 class definitions, and `dexdump` decoded all of them. Exodus
  considered 532 names: only names with a package, plus classes the code refers to.
- R8 renamed most code: 4,874 definitions sit in the default package with short names, so a
  renamed tracker library would not match. Native libraries (`*.so`) are not scanned.
- Only code signatures are checked, not network traffic. The tracker list changes over time.

## Reproduce

```sh
sudo apt-get install dexdump
git clone https://github.com/Exodus-Privacy/exodus-standalone.git && cd exodus-standalone
git checkout 1c7e8ef151afa09822fc6235669c150a7da3c15f
python3.11 -m venv venv && venv/bin/pip install -r requirements.txt
# Download the APK from the v0.6.26 release and check its SHA-256, then:
venv/bin/python exodus_analyze.py -j -o report.json flick-wallet-mainnet-v0.6.26-release-signed.apk
echo "matched trackers: $?"
```

The script downloads the current tracker list. A different SHA-256 means the list has changed.
