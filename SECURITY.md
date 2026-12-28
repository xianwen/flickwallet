# Security policy

## Report a vulnerability

Please report security problems privately first. Use GitHub's private reporting:
open the [Security tab](../../security) of this repository and choose
"Report a vulnerability", or go straight to the [report form](../../security/advisories/new).

Do not open a public issue for a vulnerability until a fix is released.

A useful report has:

- the app version (Settings > About) and Android version
- the steps to reproduce, or a proof of concept
- what an attacker gains

Never send a recovery phrase, a PIN or a private key, yours or anyone else's. Test with a new
wallet that holds no funds or test amounts only.

## What to expect

- A first reply within 7 days.
- An assessment and a plan, or a request for more detail, after that.
- A fix in a new release, then a published advisory. You are credited unless you ask not to be.

There is no paid bug bounty.

## Supported versions

Only the latest release gets security fixes. Update to it before you report.

## Scope

In scope:

- the source in this repository
- the official APK (`app.flickwallet`) attached to the releases here and offered at
  flickwallet.app, and its signing certificate
- the release and verification workflows in `.github/workflows/`

Out of scope:

- the public blockchain servers the app contacts (report those to their operators)
- attacks that need a rooted phone, an unlocked bootloader or malware with root
- social engineering, and attacks that need the user's PIN or recovery phrase
- denial of service against public servers

How the app protects keys, and what it does not protect against, is in
[docs/security/architecture.md](docs/security/architecture.md).
