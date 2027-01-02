#!/usr/bin/env bash
set -uo pipefail

emit() {
  local reused="$1" line="$2"
  echo "reused=$reused" >> "$GITHUB_OUTPUT"
  [ -z "${GITHUB_STEP_SUMMARY:-}" ] || echo "$line" >> "$GITHUB_STEP_SUMMARY"
  echo "$line"
}
no() { emit false "push-proof: no reuse, the job runs its own steps: $*"; exit 0; }

if [ "${GITHUB_EVENT_NAME:-}" != pull_request ]; then
  emit false "push-proof: ${GITHUB_EVENT_NAME:-unknown} run, the job runs its own steps"
  exit 0
fi
for v in GITHUB_OUTPUT GITHUB_SHA GITHUB_REPOSITORY GITHUB_REPOSITORY_ID GITHUB_EVENT_PATH PROOF_JOB PROOF_WORKFLOW PROOF_RUNNER PROOF_WAIT; do
  [ -n "${!v:-}" ] || no "$v is not set"
done
poll="${PROOF_POLL:-30}"
case "$PROOF_WAIT$poll" in *[!0-9]*) no "PROOF_WAIT and PROOF_POLL must be decimal" ;; esac
deadline=$((SECONDS + PROOF_WAIT))
tmp="$(mktemp -d)" || no "mktemp failed"
trap 'rm -rf "$tmp"' EXIT

sha="$GITHUB_SHA"
[ "$(git rev-parse HEAD 2> /dev/null)" = "$sha" ] || no "the checkout is not GITHUB_SHA"
read -r -a parents <<< "$(git rev-list --parents -n 1 "$sha" 2> /dev/null)"
[ "${#parents[@]}" = 3 ] || no "the checkout is not a merge commit with two parents"
base="${parents[1]}" head="${parents[2]}"
pr="$(jq -r --arg id "$GITHUB_REPOSITORY_ID" '.pull_request | if ((.head.repo.id | tostring) == $id)
    and ((.base.repo.id | tostring) == $id) then "\(.head.sha) \(.base.sha) \(.head.ref) \(.base.ref)" else "" end' \
  "$GITHUB_EVENT_PATH" 2> /dev/null)"
[ -n "$pr" ] || no "the pull request is not from a branch of this repository"
read -r pr_head pr_base head_ref base_ref <<< "$pr"
[ "$pr_head $pr_base" = "$head $base" ] || no "the pull request's head and base ($pr_head $pr_base) are not this merge's parents ($head $base)"
re3='^release/v([0-9]+\.[0-9]+\.[0-9]+)$' re4='^release/v([0-9]+\.[0-9]+\.[0-9]+)\.[0-9]+$'
repair=""
if [ "$base_ref" = main ] && [[ "$head_ref" =~ $re3 ]]; then :
elif [[ "$head_ref" =~ $re4 ]] && [ "$base_ref" = "release/v${BASH_REMATCH[1]}" ]; then repair=1
else no "the pull request $head_ref into $base_ref is not release/vX.Y.Z into main or a repair release/vX.Y.Z.N into release/vX.Y.Z"
fi
t1="$(git rev-parse "$sha^{tree}" 2> /dev/null)"; t2="$(git rev-parse "$head^{tree}" 2> /dev/null)"
{ [ -n "$t1" ] && [ "$t1" = "$t2" ]; } || no "the merge result's tree differs from the head's tree (the base changed it)"

left() { left_s=$((deadline - SECONDS)); [ "$left_s" -gt 0 ]; }

api() {
  local rc=0
  left || no "the proof deadline of $PROOF_WAIT s passed before reading ${2%%\?*}"
  timeout "$left_s" gh api -H 'Accept: application/vnd.github+json' "$2" > "$1" 2> "$tmp/err" || rc=$?
  [ "$rc" != 124 ] || no "reading ${2%%\?*} reached the proof deadline of $PROOF_WAIT s"
  [ "$rc" = 0 ] || no "cannot read ${2%%\?*}: $(tail -1 "$tmp/err")"
}

push_job() {
  local want="$1" want_branch="$2" run job status conclusion job_sha job_run labels
  while :; do
    api "$tmp/runs.json" "repos/$GITHUB_REPOSITORY/actions/workflows/$PROOF_WORKFLOW/runs?head_sha=$want&event=push&per_page=100"
    run="$(jq -r --arg wf ".github/workflows/$PROOF_WORKFLOW" --arg sha "$want" --arg br "$want_branch" --arg id "$GITHUB_REPOSITORY_ID" '
      [.workflow_runs[]? | select(.path == $wf and .head_sha == $sha and .event == "push" and .head_branch == $br
        and ((.repository.id | tostring) == $id) and ((.head_repository.id | tostring) == $id))]
      | max_by(.id) | if . == null then "" else "\(.id)" end' "$tmp/runs.json" 2> /dev/null)" \
      || no "cannot parse the push runs"
    [ -n "$run" ] || no "no push run of $PROOF_WORKFLOW at $want on $want_branch in this repository"
    run_id="$run"
    api "$tmp/jobs.json" "repos/$GITHUB_REPOSITORY/actions/runs/$run_id/jobs?filter=latest&per_page=100"
    job="$(jq -r --arg name "$PROOF_JOB" '[.jobs[]? | select(.name == $name)]
      | if length == 1 then .[0] | "\(.status) \(.conclusion) \(.head_sha) \(.run_id) \(.labels | join(",")) \(.html_url)" else "count \(length)" end' \
      "$tmp/jobs.json" 2> /dev/null)" || no "cannot parse the jobs of push run $run_id"
    read -r status conclusion job_sha job_run labels url <<< "$job"
    [ "$status" != count ] || no "push run $run_id has $conclusion jobs named $PROOF_JOB"
    if [ "$status" = completed ]; then
      { [ "$conclusion" = success ] && [ "$job_sha" = "$want" ] && [ "$job_run" = "$run_id" ]; } \
        || no "push job $url ended $conclusion at $job_sha in run $job_run"
      [ "$labels" = "$PROOF_RUNNER" ] || no "push job $url ran on $labels, not $PROOF_RUNNER"
      return 0
    fi
    [ $((SECONDS + poll)) -lt "$deadline" ] || no "push job $url still $status at the proof deadline ($PROOF_WAIT s)"
    echo "push-proof: waiting for push job $url ($status)"
    sleep "$poll"
  done
}

base_note=""
if [ -n "$repair" ]; then
  push_job "$base" "$base_ref"
  base_note=", base $base verified by push job $url"
fi
push_job "$head" "$head_ref"
emit true "push-proof: reused the push job $url (run $run_id, branch $head_ref, commit $head, same tree as this merge$base_note)"
