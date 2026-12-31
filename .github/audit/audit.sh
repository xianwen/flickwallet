#!/usr/bin/env bash
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
bin="$(cd "${1:?usage: audit.sh <bin-dir> [root]}" && pwd)"
root="$(cd "${2:-.}" && pwd)"
. "$here/pins.sh"
al="$bin/actionlint" sc="$bin/shellcheck" zz="$bin/zizmor"
for t in "$al" "$sc" "$zz"; do [ -x "$t" ] || { echo "audit: $t is missing; run install.sh first"; exit 1; }; done
v="$("$al" --version 2>&1 | head -1)"; [ "$v" = "$ACTIONLINT_VERSION" ] || { echo "audit: actionlint is '$v', pinned $ACTIONLINT_VERSION"; exit 1; }
v="$("$sc" --version 2>&1 | sed -n 's/^version: //p')"; [ "$v" = "$SHELLCHECK_VERSION" ] || { echo "audit: shellcheck is '$v', pinned $SHELLCHECK_VERSION"; exit 1; }
v="$("$zz" --version 2>&1 | head -1)"; [ "$v" = "zizmor $ZIZMOR_VERSION" ] || { echo "audit: zizmor is '$v', pinned $ZIZMOR_VERSION"; exit 1; }
lint() { "$al" -shellcheck "$sc" -pyflakes '' "$@"; }
online=0; [ -n "${GH_TOKEN:-}" ] && online=1
zizmor_run() { if [ "$online" = 1 ]; then "$zz" --config "$here/zizmor.yml" "$@"; else "$zz" --offline --config "$here/zizmor.yml" "$@"; fi; }

canary="$(mktemp -d)"; trap 'rm -rf "$canary"' EXIT
mkdir -p "$canary/.github/workflows"
cat > "$canary/.github/workflows/canary.yml" << 'YML'
name: canary
on: push
permissions:
  contents: read
jobs:
  c:
    runs-on: ubuntu-24.04
    steps:
      - uses: actions/checkout@v4
        with:
          persist-credentials: false
      - run: |
          h="$(date)"
          [ -n "$h" ] && [ "$h" != null ] || { echo bad; exit 1; }
YML
out="$(cd "$canary" && lint .github/workflows/canary.yml 2>&1)" && { echo "audit: canary: actionlint passed a known bad workflow"; exit 1; }
printf '%s\n' "$out" | grep -q 'SC2015' || { echo "audit: canary: actionlint did not report SC2015 (shellcheck not running?):"; printf '%s\n' "$out"; exit 1; }
out="$(cd "$canary" && env -u GH_TOKEN -u GITHUB_TOKEN "$zz" --offline --config "$here/zizmor.yml" .github/ 2>&1)" && { echo "audit: canary: zizmor passed an unpinned action"; exit 1; }
printf '%s\n' "$out" | grep -q 'unpinned-uses' || { echo "audit: canary: zizmor did not report unpinned-uses:"; printf '%s\n' "$out"; exit 1; }
echo "audit: canary ok (actionlint+shellcheck report SC2015, zizmor reports unpinned-uses)"

cd "$root"
[ -d .github/workflows ] || { echo "audit: no .github/workflows in $root"; exit 1; }
rc=0
echo "audit: actionlint $ACTIONLINT_VERSION, shellcheck $SHELLCHECK_VERSION"
lint .github/workflows/*.yml || rc=1
echo "audit: zizmor $ZIZMOR_VERSION ($([ "$online" = 1 ] && echo online || echo 'offline: no GH_TOKEN, so no impostor-commit, known-vulnerable-actions, ref-version-mismatch or stale-action-refs'))"
zizmor_run ${ZIZMOR_FORMAT:+--format "$ZIZMOR_FORMAT"} .github/ || rc=1
[ "$rc" = 0 ] && echo "audit: clean" || echo "audit: FAILED"
exit "$rc"
