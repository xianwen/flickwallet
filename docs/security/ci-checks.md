# Security checks in GitHub Actions

Every workflow is in [`.github/workflows/`](../../.github/workflows/). Each job runs only on
github.com.

| Workflow | When | What it checks |
|---|---|---|
| [codeql](../../.github/workflows/codeql.yml) | push to main, pull request, weekly | CodeQL `security-extended` queries on Kotlin/Java (release build), Rust and the workflows |
| [semgrep](../../.github/workflows/semgrep.yml) | push to main, pull request, weekly | Semgrep rules for Kotlin, Java, Rust, secrets and GitHub Actions |
| [static-analysis](../../.github/workflows/static-analysis.yml), job Android Lint | push to main, pull request | Android Lint on the release variant |
| [cargo-audit](../../.github/workflows/cargo-audit.yml) | push to main, pull request, daily | RustSec advisories against `rust/core/Cargo.lock` |
| [cargo-deny](../../.github/workflows/cargo-deny.yml) | push to main, pull request, weekly | Rust licenses, sources, banned crates and advisories (`rust/core/deny.toml`) |
| [dependency-review](../../.github/workflows/dependency-review.yml) | pull request | Fails a pull request that adds a dependency with a known vulnerability |
| [static-analysis](../../.github/workflows/static-analysis.yml), job Secret scan of the full history | push to main, pull request | Secrets in every commit of the history (gitleaks) |
| [static-analysis](../../.github/workflows/static-analysis.yml), job actionlint and zizmor on .github | push to main, pull request | actionlint and zizmor on `.github/` (the rules below) |
| [scorecard](../../.github/workflows/scorecard.yml) | push to main, weekly | OpenSSF Scorecard; results go to code scanning and the Scorecard API |
| [mobsf](../../.github/workflows/mobsf.yml) | release | MobSF static scan of the published APK |
| [reproduce](../../.github/workflows/reproduce.yml) | release | Rebuilds the APK from the tag, compares it with the published APK and attests its provenance |

Code scanning results (CodeQL, Semgrep, Android Lint, Scorecard) are in the repository's
Security tab.

## Rules for workflows

workflow-audit fails a pull request that breaks one of these:

- Every action, including `actions/*`, is pinned to a full commit SHA with the version in a
  comment: `uses: actions/checkout@<40-hex SHA> # v7.0.1`. Local actions (`./.github/actions/`)
  are the only exception.
- Every workflow has a top-level `permissions:` with no write grant (here always
  `contents: read`). A job that needs more grants it at job level.
- `actions/checkout` sets `persist-credentials: false`.
- No `${{ }}` expression from event data inside a `run:` block. Pass it through `env:`.
- No `pull_request_target` or `workflow_run` triggers.

Reviewers check two more by hand:

- A job-level grant has a comment that says why.
- A tool downloaded in a workflow has its version and SHA-256 in `env:` (or, for the workflow
  audit's tools, in [`.github/audit/pins.sh`](../../.github/audit/pins.sh)) and is checked with
  `sha256sum -c` before it runs (see static-analysis.yml).

workflow-audit runs actionlint, shellcheck and zizmor at the versions in `.github/audit/pins.sh`.
It fails when shellcheck is missing or at another version, and before every audit it checks that
the tools still fail a known bad workflow.
