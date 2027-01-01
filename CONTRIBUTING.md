# Contributing to Flick Wallet

## Ask, report or suggest

- Bugs and feature requests: open an issue in this repository's issue tracker. Say which app
  version (Settings > About) and Android version you use, and how to reproduce the problem.
- Security problems: do not open a public issue. Follow [SECURITY.md](SECURITY.md).
- Questions and design discussion: open an issue, or comment on an existing issue or pull
  request.

Never post a recovery phrase, a PIN or a private key, yours or anyone else's.

## How changes reach this repository

This repository's `main` has exactly one commit per release. The maintainer develops in a
private repository and publishes each release here as one commit with a tag.

Pull requests are welcome, but they are not merged on GitHub. When the maintainer accepts a
change, they apply it in the private repository, and it appears here in the next release
commit.

Contributions are accepted under the project's license, GPL-3.0-only (see `LICENSE`).

## What a pull request needs

- One topic per pull request, with a description of what changes and why.
- Tests. New functionality comes with tests for it. A bug fix comes with a test that
  fails before the fix and passes after it. Say in the pull request how you ran the tests.
- No new warnings. Rust code must pass `cargo clippy` with warnings denied (below).
- Code that matches the style of the code around it. Kotlin uses the official Kotlin code style
  (`kotlin.code.style=official` in `gradle.properties`).
- No new network request, permission, dependency or tracking code without a reason stated in
  the pull request. A new dependency needs its entry in `rust/core/Cargo.lock` or
  `gradle/verification-metadata.xml`; the build refuses a dependency without one.

## Run the tests and checks

The Rust core (`rust/core`) holds the key, address and signing code. Its unit tests are in
this repository. You need Rust through `rustup`; the version is pinned in `rust-toolchain.toml`.

```sh
cd rust/core
cargo test --locked
cargo clippy --locked --all-targets -- -D warnings
```

`cargo test` builds with Cargo's dev profile, so
debug assertions and integer overflow checks are on in the tests: a failed `debug_assert!` or
an overflow makes the test fail.

### Generated-input tests

`rust/core/src/dynamic.rs` has 13 tests. Each runs many cases built from a seeded generator
against code that reads outside input: Base58 text, decimal amounts, address text for every
chain, recovery phrases, vault seed files, account keys, the Bitcoin coin choice, and the
Ethereum and Tron signed-transaction readers. The seed is fixed by default, so `cargo test`
repeats the same cases. Three environment variables change that:

- `FLICK_SEED`: the run seed, decimal or `0x` hex
- `FLICK_SCALE`: a multiplier for the case counts, 1 to 200 (default 1; other values are
  clamped to that range)
- `FLICK_CASE`: run only this case

A failed case prints its seed, its case number and a command that replays only that case:

```sh
cd rust/core
FLICK_SEED=<seed> FLICK_CASE=<case> cargo test --locked --lib dynamic::<test> -- --exact --nocapture
```

Limits: these tests cover the Rust core only, not the Kotlin app. They check fixed properties
on generated inputs. They are not coverage-guided fuzzing, and no code coverage is measured.
The inputs are generated keys, seeds and bytes that never held funds.

The app's Kotlin unit tests and device tests are not in this repository. The maintainer runs
them before each release.

## Checks before each release

Before a release is published, the maintainer's private CI runs on the release tag. It runs
`cargo test --locked`, `cargo clippy --locked --all-targets -- -D warnings` and the Kotlin unit
tests. A release is published only when they pass.

To build the APK, see [Reproducible build](README.md#reproducible-build) in the README.

## Checks on every pull request

The workflows in `.github/workflows/` run on every pull request, on every push to `main` and on
every push to a release branch (`release/vX.Y.Z`):

- `tests.yml`: the Rust unit tests, `cargo clippy` with warnings denied, and an unsigned
  release APK build with the build checks
- `semgrep.yml`: static analysis
- `static-analysis.yml`: three parallel jobs: Android Lint (reported to code scanning), a secret
  scan of every commit in the repository's history with gitleaks' default rules, and actionlint
  and zizmor on `.github/`
- `cargo-audit.yml` and `cargo-deny.yml`: known vulnerabilities, licenses and sources of the
  Rust dependencies
- `dynamic.yml`: the generated-input tests with a new seed for each run (taken from the run's
  id and attempt) and scale 100, within a 20-minute limit. The run summary shows the seed and
  the command that repeats the run. A manual run can set the seed and the scale.

`codeql.yml` (static analysis) runs on every push to `main` and every night, not on pull
requests or release branches. Semgrep and cargo-deny also run on a schedule every week, and
cargo-audit and `dynamic.yml` every day.
