#!/usr/bin/env bash
# Server-side M6 deployment entrypoint. It verifies the release before deployment and writes a
# secret-free JSON report. It never creates AWS resources or secrets.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
[ "$(id -u)" = 0 ] || die "Run as root."

release_dir=
expected_commit=
ci_run_id=
repository=
while [ $# -gt 0 ]; do
  case "$1" in
    --release-dir) [ $# -ge 2 ] || die "--release-dir needs a value."; release_dir=$2; shift 2 ;;
    --expected-commit) [ $# -ge 2 ] || die "--expected-commit needs a value."; expected_commit=$2; shift 2 ;;
    --ci-run-id) [ $# -ge 2 ] || die "--ci-run-id needs a value."; ci_run_id=$2; shift 2 ;;
    --repository) [ $# -ge 2 ] || die "--repository needs a value."; repository=$2; shift 2 ;;
    *) die "unknown option: $1" ;;
  esac
done
[ -n "$release_dir" ] || die "--release-dir is required."
[ -n "$expected_commit" ] || die "--expected-commit is required."
[ -n "$ci_run_id" ] || die "--ci-run-id is required."
[ -n "$repository" ] || die "--repository is required."
[ -d "$release_dir" ] || die "Release directory does not exist: $release_dir"
[[ "$expected_commit" =~ ^[0-9a-f]{40}$ ]] || die "expected commit must be a 40-character SHA."
[[ "$ci_run_id" =~ ^[0-9]+$ ]] || die "CI run ID must be numeric."

report_dir=/var/log/smart-museum
install -d -m 700 "$report_dir"
report="$report_dir/m6-deploy-$(date -u +%Y%m%dT%H%M%SZ).json"

set +e
bash "$HERE/../../verify-release.sh" --require-ci \
  --ci-run-id "$ci_run_id" --repository "$repository" \
  --ref refs/heads/main --expected-commit "$expected_commit" "$release_dir"
verify_status=$?
set -e
if [ "$verify_status" -ne 0 ]; then
  python3 -I - "$report" "$expected_commit" "$ci_run_id" "$repository" << 'PY'
import datetime, json, sys
json.dump({"kind":"smart-museum-m6-deployment","status":"FAIL","reason":"release verification failed","executed_at":datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H%M%SZ"),"git_commit":sys.argv[2],"ci_run_id":sys.argv[3],"repository":sys.argv[4]}, open(sys.argv[1],"w"), indent=2)
PY
  chmod 600 "$report"
  die "Release verification failed; nothing was deployed."
fi

set +e
bash "$HERE/../../deploy-linux.sh" --expected-commit "$expected_commit" "$release_dir"
deploy_status=$?
set -e
status=PASS
reason=completed
if [ "$deploy_status" -ne 0 ]; then status=FAIL; reason=deployment_or_rollback_failed; fi
python3 -I - "$report" "$status" "$reason" "$expected_commit" "$ci_run_id" "$repository" << 'PY'
import datetime, json, sys
json.dump({"kind":"smart-museum-m6-deployment","status":sys.argv[2],"reason":sys.argv[3],"executed_at":datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H%M%SZ"),"git_commit":sys.argv[4],"ci_run_id":sys.argv[5],"repository":sys.argv[6]}, open(sys.argv[1],"w"), indent=2)
PY
chmod 600 "$report"
echo "M6 deployment report: $report"
[ "$deploy_status" -eq 0 ]
