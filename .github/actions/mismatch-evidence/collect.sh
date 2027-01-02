#!/usr/bin/env bash
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd -P)"
APPROVED_RECIPIENTS=()
die() { echo "mismatch-evidence: $*" >&2; exit 2; }
HEX64='^[0-9a-f]{64}$'

put() { cat > "$1.tmp" && mv -f "$1.tmp" "$1"; }

list_files() {
  local dir="$1" kind="$2" raw sorted f n1 n2
  raw="$(mktemp)" || return 1
  sorted="$(mktemp)" || { rm -f "$raw"; return 1; }
  case "$kind" in
    gen) (cd "$dir" && find . -type f ! -path ./SHA256SUMS ! -path ./INPUTS.sha256 ! -name '*.tmp') > "$raw" ;;
    all) (cd "$dir" && find . -type f ! -path ./SHA256SUMS) > "$raw" ;;
    apk) (cd "$dir" && find . -maxdepth 1 -type f -name '*.apk') > "$raw" ;;
    *) false ;;
  esac || { rm -f "$raw" "$sorted"; return 1; }
  LC_ALL=C sort "$raw" > "$sorted" || { rm -f "$raw" "$sorted"; return 1; }
  n1="$(wc -l < "$raw" | tr -d ' ')"; n2="$(wc -l < "$sorted" | tr -d ' ')"
  [ -n "$n1" ] && [ "$n1" = "$n2" ] || { rm -f "$raw" "$sorted"; return 1; }
  while IFS= read -r f; do printf '%s\n' "${f#./}"; done < "$sorted"
  rm -f "$raw" "$sorted"
}

manifest() {
  local dir="$1" name="$2" kind=gen f n=0 lines list
  [ "$name" = INPUTS.sha256 ] && kind=apk
  list="$(mktemp)" || return 1
  list_files "$dir" "$kind" > "$list" || { rm -f "$list"; return 1; }
  : > "$dir/$name.tmp" || { rm -f "$list"; return 1; }
  while IFS= read -r f; do
    [ -n "$f" ] || continue
    n=$((n + 1))
    (cd "$dir" && sha256sum -- "$f") >> "$dir/$name.tmp" || { rm -f "$list" "$dir/$name.tmp"; return 1; }
  done < "$list"
  rm -f "$list"
  if [ "$name" = SHA256SUMS ] && [ -f "$dir/INPUTS.sha256" ]; then
    n=$((n + 1)); (cd "$dir" && sha256sum -- INPUTS.sha256) >> "$dir/$name.tmp" || { rm -f "$dir/$name.tmp"; return 1; }
  fi
  lines="$(wc -l < "$dir/$name.tmp" | tr -d ' ')"
  [ "$n" -gt 0 ] && [ "$lines" = "$n" ] && ! grep -qvE '^[0-9a-f]{64}  [A-Za-z0-9._/-]+$' "$dir/$name.tmp" \
    || { rm -f "$dir/$name.tmp"; return 1; }
  mv -f "$dir/$name.tmp" "$dir/$name" && check_manifest "$dir" "$name" || { rm -f "$dir/$name"; return 1; }
}

check_manifest() {
  local dir="$1" name="$2" kind=all names listed actual f
  [ "$name" = INPUTS.sha256 ] && kind=apk
  [ -s "$dir/$name" ] || return 1
  grep -qvE '^[0-9a-f]{64}  [A-Za-z0-9._/-]+$' "$dir/$name" && return 1
  (cd "$dir" && sha256sum --quiet --strict -c "$name") > /dev/null 2>&1 || return 1
  names="$(mktemp)" || return 1
  while IFS= read -r f; do printf '%s\n' "${f:66}"; done < "$dir/$name" > "$names"
  listed="$(LC_ALL=C sort "$names")" || { rm -f "$names"; return 1; }
  rm -f "$names"
  actual="$(list_files "$dir" "$kind")" || return 1
  [ -n "$actual" ] && [ "$listed" = "$actual" ]
}

verify() {
  local dir="$1"
  if [ -f "$dir/SHA256SUMS" ] && check_manifest "$dir" SHA256SUMS \
     && jq -e 'type == "object" and (.result | type == "string") and (.commit | test("^[0-9a-f]{40}$"))' "$dir/identity.json" > /dev/null 2>&1; then
    echo "verified: complete=$(jq -r .complete "$dir/identity.json") files=$(wc -l < "$dir/SHA256SUMS" | tr -d ' ')"
    return 0
  fi
  [ -f "$dir/SHA256SUMS" ] && echo "mismatch-evidence: SHA256SUMS or identity.json does not match the files" >&2
  if [ -f "$dir/INPUTS.sha256" ] && check_manifest "$dir" INPUTS.sha256; then
    echo "verified: inputs only: $(wc -l < "$dir/INPUTS.sha256" | tr -d ' ') APKs"
    return 4
  fi
  echo "mismatch-evidence: no valid SHA256SUMS or INPUTS.sha256 in $dir" >&2
  return 1
}

mapping_row() {
  local role="$1" m="$2" key val cv="-" api="-" id="-" hash="-" line sha lines
  if [ -z "$m" ] || [ ! -f "$m" ]; then printf '%s\tmissing\t-\t-\t-\t-\t-\t' "$role"; return 1; fi
  while IFS= read -r line; do
    key="${line%%: *}"; val="${line#*: }"
    case "$key" in
      '# compiler_version') if [[ "$val" =~ ^[0-9]{1,3}(\.[0-9]{1,4}){1,3}(-dev)?$ ]]; then cv="$val"; else cv=invalid; fi ;;
      '# min_api') if [[ "$val" =~ ^[0-9]{1,3}$ ]]; then api="$val"; else api=invalid; fi ;;
      '# pg_map_id') if [[ "$val" =~ ^[0-9a-f]{7,64}$ ]]; then id="$val"; else id=invalid; fi ;;
      '# pg_map_hash') if [[ "$val" =~ ^SHA-256\ [0-9a-f]{64}$ ]]; then hash="${val#SHA-256 }"; else hash=invalid; fi ;;
    esac
  done < <(head -n 20 "$m" | grep -E '^# (compiler_version|min_api|pg_map_id|pg_map_hash): ')
  sha="$(sha256sum < "$m" | cut -d' ' -f1)"; lines="$(wc -l < "$m" | tr -d ' ')"
  [[ "$sha" =~ $HEX64 ]] || { printf '%s\tunreadable\t-\t-\t-\t-\t-\t' "$role"; return 1; }
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t' "$role" "$sha" "$lines" "$cv" "$api" "$id" "$hash"
}

settings() {
  local v f label
  v="$(timeout 30 java -version 2>&1 | head -1 | grep -oE '"[0-9][0-9._+-]{0,30}"' | tr -d '"')"; echo "jdk: ${v:--}"
  v="$(timeout 30 rustc --version 2>/dev/null | grep -oE '^rustc [0-9][0-9.a-z-]{0,30}')"; echo "rust: ${v:--}"
  v="$(timeout 30 cargo ndk --version 2>/dev/null | head -1 | grep -oE '[0-9]+\.[0-9]+\.[0-9]+')"; echo "cargo-ndk: ${v:--}"
  v="$(sed -n 's|^distributionUrl=.*/gradle-\([0-9][0-9.]*\)-bin\.zip$|\1|p' gradle/wrapper/gradle-wrapper.properties 2>/dev/null)"; echo "gradle: ${v:--}"
  v="$(sed -n 's/^agp = "\([0-9][0-9.]*\)"$/\1/p' gradle/libs.versions.toml 2>/dev/null)"; echo "agp: ${v:--}"
  v="${ImageOS:-}"; [[ "$v" =~ ^[a-z0-9]{1,20}$ ]] || v=-; echo "runner image: $v"
  v="${ImageVersion:-}"; [[ "$v" =~ ^[0-9.]{1,20}$ ]] || v=-; echo "runner image version: $v"
  for f in gradle.properties app/proguard-rules.pro gradle/libs.versions.toml gradle/verification-metadata.xml \
           rust-toolchain.toml "$HOME/.gradle/gradle.properties"; do
    label="$f"; [ "$f" = "$HOME/.gradle/gradle.properties" ] && label="user gradle.properties"
    if [ -f "$f" ]; then echo "sha256 $label: $(sha256sum < "$f" | cut -d' ' -f1)"; else echo "sha256 $label: missing"; fi
  done
}

identity_run() {
  jq -n --arg repo "${GITHUB_REPOSITORY:-}" --arg wf "${GITHUB_WORKFLOW:-}" \
    --arg run "${GITHUB_RUN_ID:-}" --arg num "${GITHUB_RUN_NUMBER:-}" --arg att "${GITHUB_RUN_ATTEMPT:-}" \
    --arg job "${GITHUB_JOB:-}" --arg ev "${GITHUB_EVENT_NAME:-}" --arg ref "${GITHUB_REF:-}" --arg sha "${GITHUB_SHA:-}" '
    def safe(p): if test(p) then . else "invalid" end;
    {repository: ($repo | safe("^([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)?$")), workflow: ($wf | safe("^[A-Za-z0-9 _.-]{0,60}$")),
     run_id: ($run | safe("^[0-9]{0,20}$")), run_number: ($num | safe("^[0-9]{0,20}$")), attempt: ($att | safe("^[0-9]{0,5}$")),
     job: ($job | safe("^[A-Za-z0-9_-]{0,60}$")), event: ($ev | safe("^[a-z_]{0,40}$")),
     ref: ($ref | safe("^(refs/(heads|tags)/[A-Za-z0-9._/-]{1,100})?$")), event_sha: ($sha | safe("^([0-9a-f]{40})?$"))}'
}

mode="${1:-}"
[ "$mode" = verify ] && { [ $# -eq 2 ] || die "usage: collect.sh verify DIR"; verify "$2"; exit $?; }
[ "$mode" = collect ] || [ "$mode" = record ] || die "usage: collect.sh collect|record|verify ..."
shift
out="" result="" commit="" tree="" first="" second="" also="" flabel="" slabel="" alabel="" fmap="" smap="" recipient="" dtime=600
apk="" label="" map=""
while [ $# -gt 0 ]; do
  [ $# -ge 2 ] || die "$1 needs a value"
  case "$1" in
    --out) out="$2" ;; --result) result="$2" ;; --commit) commit="$2" ;; --tree) tree="$2" ;;
    --first) first="$2" ;; --second) second="$2" ;; --also) also="$2" ;;
    --first-label) flabel="$2" ;; --second-label) slabel="$2" ;; --also-label) alabel="$2" ;;
    --first-mapping) fmap="$2" ;; --second-mapping) smap="$2" ;; --recipient) recipient="$2" ;;
    --diag-timeout) dtime="$2" ;; --apk) apk="$2" ;; --label) label="$2" ;; --mapping) map="$2" ;;
    *) die "unknown option $1" ;;
  esac
  shift 2
done
[[ "$commit" =~ ^[0-9a-f]{40}$ ]] && [[ "$tree" =~ ^[0-9a-f]{40}$ ]] || die "--commit and --tree are full SHA-1s"
for l in "$flabel" "$slabel" "$alabel" "$label"; do [[ "$l" =~ ^[A-Za-z0-9\ ._-]{0,60}$ ]] || die "labels are letters, digits, spaces, . _ -"; done
[[ "$dtime" =~ ^[1-9][0-9]{0,4}$ ]] || die "--diag-timeout is whole seconds"
[ -n "$out" ] || die "--out is needed"
if [ "$mode" = collect ]; then
  [ -n "$first" ] && [ -n "$second" ] || die "--first and --second are needed"
  [[ "$result" =~ ^(MISMATCH|error)$ ]] || die "--result is MISMATCH or error"
  { [ -z "$also" ] && [ -z "$alabel" ]; } || { [ -n "$also" ] && [ -n "$alabel" ]; } || die "--also and --also-label go together"
else
  [ -n "$apk" ] || die "--apk is needed"
fi
[ -d "$(dirname "$out")" ] || die "the parent of $out does not exist"
mkdir "$out" 2> /dev/null || die "$out exists or cannot be created; evidence is never overwritten"
missing=()

finish() {
  put "$out/identity.json" || missing+=("identity.json")
  if ! manifest "$out" SHA256SUMS; then
    echo "mismatch-evidence: could not write SHA256SUMS: incomplete evidence" >&2
    exit 3
  fi
  cat "$out/identity.json"
  [ "${#missing[@]}" -eq 0 ] || { echo "mismatch-evidence: incomplete: ${missing[*]}" >&2; exit 3; }
  exit 0
}

if [ "$mode" = record ]; then
  asha=missing; [ -f "$apk" ] && asha="$(sha256sum < "$apk" | cut -d' ' -f1)"
  [[ "$asha" =~ $HEX64 ]] || { asha=missing; missing+=("APK"); }
  { printf 'role\tsha256\tlines\tcompiler_version\tmin_api\tpg_map_id\tpg_map_hash\tencrypted\n'
    mapping_row build "$map"; printf 'no\n'; } | put "$out/mappings.tsv"
  grep -qE $'^build\t(missing|unreadable)\t' "$out/mappings.tsv" && missing+=("mapping digest")
  missing+=("mapping text (no approved recipient: digests only)")
  settings | put "$out/build.txt" || missing+=("build.txt")
  miss_json="$(printf '%s\n' ${missing[@]+"${missing[@]}"} | jq -R . | jq -s 'map(select(length > 0)) | unique')"
  jq -n --arg c "$commit" --arg t "$tree" --arg l "$label" --arg s "$asha" --argjson run "$(identity_run)" --argjson m "$miss_json" \
    '{result: "record", commit: $c, tree: $t, build: {label: $l, apk_sha256: $s}, run: $run,
      mapping_evidence: "digests only: no approved recipient, so mapping retention is incomplete",
      missing: $m, complete: ($m | length == 0)}' | finish
  exit $?
fi

for role in first second also; do
  src="${!role}"
  [ "$role" = also ] && [ -z "$also" ] && continue
  if [ -f "$src" ] && cp -- "$src" "$out/$role.apk.tmp" && mv -f "$out/$role.apk.tmp" "$out/$role.apk"; then
    v="$(sha256sum < "$out/$role.apk" | cut -d' ' -f1)"
    [[ "$v" =~ $HEX64 ]] || { v=missing; missing+=("$role APK digest"); }
  else
    rm -f "$out/$role.apk.tmp"; v=missing; missing+=("$role APK")
  fi
  printf -v "sha_$role" '%s' "$v"
done
if ls "$out"/*.apk > /dev/null 2>&1; then manifest "$out" INPUTS.sha256 || missing+=("INPUTS.sha256"); fi

approved_fpr=""
if [ -n "$recipient" ]; then
  if ! command -v gpg > /dev/null; then missing+=("gpg for the mapping recipient")
  elif [ ! -f "$recipient" ]; then missing+=("recipient key file")
  else
    home="$(mktemp -d)"
    fpr="$(GNUPGHOME="$home" gpg --batch --with-colons --import-options show-only --import "$recipient" 2>/dev/null | awk -F: '$1=="fpr"{print $10; exit}')"
    rm -rf "$home"
    [[ "$fpr" =~ ^[0-9A-F]{40}$ ]] || fpr=""
    for a in "${APPROVED_RECIPIENTS[@]+"${APPROVED_RECIPIENTS[@]}"}"; do [ -n "$fpr" ] && [ "$a" = "$fpr" ] && approved_fpr="$fpr"; done
    [ -n "$approved_fpr" ] || missing+=("approved mapping recipient (the key is not approved)")
  fi
fi
{
  printf 'role\tsha256\tlines\tcompiler_version\tmin_api\tpg_map_id\tpg_map_hash\tencrypted\n'
  for role in first second; do
    m="$fmap"; [ "$role" = second ] && m="$smap"
    enc=no
    if mapping_row "$role" "$m" && [ -n "$approved_fpr" ]; then
      home="$(mktemp -d)"
      GNUPGHOME="$home" gpg --batch --quiet --trust-model always --recipient-file "$recipient" \
        --output "$out/$role-mapping.txt.gpg.tmp" --encrypt "$m" 2>/dev/null \
        && mv -f "$out/$role-mapping.txt.gpg.tmp" "$out/$role-mapping.txt.gpg" && enc=yes
      rm -rf "$home" "$out/$role-mapping.txt.gpg.tmp"
    fi
    printf '%s\n' "$enc"
  done
} | put "$out/mappings.tsv"
for role in first second; do
  grep -qE "^$role"$'\t(missing|unreadable)\t' "$out/mappings.tsv" && missing+=("$role mapping digest")
  [ -n "$approved_fpr" ] && grep -qE "^$role"$'\t[0-9a-f]{64}\t.*\tno$' "$out/mappings.tsv" && missing+=("$role mapping encryption")
done
[ -n "$approved_fpr" ] || missing+=("mapping text (no approved recipient: digests only)")

settings | put "$out/build.txt" || missing+=("build.txt")

if [ "$sha_first" != missing ] && [ "$sha_second" != missing ]; then
  diag="$(mktemp -d "$(dirname "$out")/diagnostics.XXXXXX")" || die "cannot create a diagnostics directory"
  drc=0
  timeout --kill-after=10 "$dtime" java "$here/MismatchEvidence.java" "$out/first.apk" "$out/second.apk" "$diag" > "$diag/summary.txt" 2> /dev/null || drc=$?
  if [ "$drc" = 0 ] && [ -s "$diag/dex.tsv" ] && [ -s "$diag/entries.tsv" ] && [ -s "$diag/profile.tsv" ]; then
    mv "$diag" "$out/diagnostics" || { rm -rf "$diag"; missing+=("diagnostics (move)"); }
  else
    rm -rf "$diag"
    if [ "$drc" = 124 ] || [ "$drc" = 137 ]; then missing+=("diagnostics (time limit ${dtime}s)"); else missing+=("diagnostics (exit $drc)"); fi
  fi
fi

miss_json="$(printf '%s\n' ${missing[@]+"${missing[@]}"} | jq -R . | jq -s 'map(select(length > 0)) | unique')"
jq -n --arg result "$result" --arg commit "$commit" --arg tree "$tree" \
  --arg fl "$flabel" --arg sl "$slabel" --arg al "$alabel" --arg fs "$sha_first" --arg ss "$sha_second" --arg as "${sha_also:-}" \
  --arg fpr "${approved_fpr:-none}" --argjson run "$(identity_run)" --argjson missing "$miss_json" '{
    result: $result, commit: $commit, tree: $tree,
    compared: {first: {label: $fl, file: "first.apk", sha256: $fs}, second: {label: $sl, file: "second.apk", sha256: $ss}},
    also: (if $al == "" then null else {label: $al, file: "also.apk", sha256: $as} end),
    run: $run, mapping_recipient: $fpr,
    mapping_evidence: (if $fpr == "none" then "digests only: no approved recipient, so mapping retention is incomplete" else "digests and gpg ciphertext to the approved recipient" end),
    missing: $missing, complete: ($missing | length == 0)}' | finish
exit $?
