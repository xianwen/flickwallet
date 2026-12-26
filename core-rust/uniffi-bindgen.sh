#!/usr/bin/env bash
set -euo pipefail
want="$(awk '$0 == "name = \"uniffi\"" { getline; if ($1 == "version") { gsub(/"/, "", $3); print $3; exit } }' Cargo.lock)"
[ -n "$want" ] || { echo "uniffi-bindgen.sh: no uniffi version in $(pwd)/Cargo.lock" >&2; exit 1; }
if bin="$(command -v uniffi-bindgen)"; then
  have="$("$bin" --version 2>/dev/null | awk '{ print $NF }')" || have=""
  if [ "$have" != "$want" ]; then
    echo "uniffi-bindgen.sh: $bin is version ${have:-unknown}, but Cargo.lock pins uniffi $want." >&2
    echo "Rebuild the toolchain image with UNIFFI_VERSION=$want (ci/toolchain/Dockerfile), or remove $bin from PATH to build it from source." >&2
    exit 1
  fi
  echo "uniffi-bindgen $have: preinstalled ($bin)"
  exec "$bin" "$@"
fi
echo "uniffi-bindgen $want: building from source (none on PATH)"
exec "${CARGO:-cargo}" run --locked --features bindgen-cli --bin uniffi-bindgen --target-dir target/bindgen -- "$@"
