#!/usr/bin/env bash
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
bin="${1:?usage: install.sh <bin-dir> [cache-dir]}"
cache="${2:-$(mktemp -d)}"
[ "$(uname -s)/$(uname -m)" = Linux/x86_64 ] || { echo "install.sh: linux x86_64 only (this is $(uname -s)/$(uname -m)), so every run uses the same binaries"; exit 2; }
. "$here/pins.sh"
mkdir -p "$bin" "$cache"
fetch() {
  local f="$cache/$1"
  if [ ! -f "$f" ] || ! echo "$3  $f" | sha256sum -c --status -; then
    rm -f "$f"
    curl -fsSL --retry 3 -o "$f.part" "$2"
    mv "$f.part" "$f"
  fi
  echo "$3  $f" | sha256sum -c - || { echo "install.sh: $1 does not match its pinned SHA-256"; exit 1; }
}
fetch "actionlint_${ACTIONLINT_VERSION}_linux_amd64.tar.gz" \
  "https://github.com/rhysd/actionlint/releases/download/v${ACTIONLINT_VERSION}/actionlint_${ACTIONLINT_VERSION}_linux_amd64.tar.gz" "$ACTIONLINT_SHA256"
fetch "shellcheck-v${SHELLCHECK_VERSION}.linux.x86_64.tar.xz" \
  "https://github.com/koalaman/shellcheck/releases/download/v${SHELLCHECK_VERSION}/shellcheck-v${SHELLCHECK_VERSION}.linux.x86_64.tar.xz" "$SHELLCHECK_SHA256"
fetch "zizmor-${ZIZMOR_VERSION}-x86_64-unknown-linux-gnu.tar.gz" \
  "https://github.com/zizmorcore/zizmor/releases/download/v${ZIZMOR_VERSION}/zizmor-x86_64-unknown-linux-gnu.tar.gz" "$ZIZMOR_SHA256"
tar -xzf "$cache/actionlint_${ACTIONLINT_VERSION}_linux_amd64.tar.gz" -C "$bin" actionlint
tar -xJf "$cache/shellcheck-v${SHELLCHECK_VERSION}.linux.x86_64.tar.xz" -C "$bin" --strip-components=1 "shellcheck-v${SHELLCHECK_VERSION}/shellcheck"
tar -xzf "$cache/zizmor-${ZIZMOR_VERSION}-x86_64-unknown-linux-gnu.tar.gz" -C "$bin" zizmor
echo "install.sh: actionlint $ACTIONLINT_VERSION, shellcheck $SHELLCHECK_VERSION, zizmor $ZIZMOR_VERSION in $bin"
