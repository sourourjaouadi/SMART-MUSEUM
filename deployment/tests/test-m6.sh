#!/usr/bin/env bash
# Static and mock-contract tests for M6. It does not SSH, access AWS or deploy to a server.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
DEPLOY="$HERE/../.github/workflows/deploy.yml"
SERVER="$HERE/production/m6-deploy.sh"
WARS="$HERE/production/deploy-wars.sh"
WORK=$(mktemp -d)
trap 'rm -rf -- "${WORK:?}"' EXIT
passed=0; failed=0
pass_test() { passed=$((passed + 1)); printf 'PASS  %s\n' "$1"; }
fail_test() { failed=$((failed + 1)); printf 'FAIL  %s\n%s\n' "$1" "${2:-}"; }

grep -q 'workflow_dispatch' "$DEPLOY" && grep -q 'environment: production' "$DEPLOY" &&
  grep -q 'confirm:' "$DEPLOY" && grep -q 'DEPLOY' "$DEPLOY" &&
  pass_test "workflow: manual, protected and explicitly confirmed" ||
  fail_test "workflow deployment protections"
grep -q 'SSH_DEPLOY_KEY' "$DEPLOY" && grep -q 'WILDFLY_SSH_KNOWN_HOSTS' "$DEPLOY" &&
  grep -q 'WILDFLY_SSH_HOST' "$DEPLOY" && grep -q 'UserKnownHostsFile' "$DEPLOY" &&
  pass_test "workflow: SSH key, host key and host are configured safely" ||
  fail_test "workflow SSH configuration"
grep -q 'download-artifact@v4' "$DEPLOY" && grep -q 'run-id: ${!{ inputs.ci_run_id }}' "$DEPLOY" ||
  { grep -q 'run-id: ${{ inputs.ci_run_id }}' "$DEPLOY" &&
    pass_test "workflow: downloads the exact CI run artifact" ||
    fail_test "workflow artifact source"; }
grep -q -- '--require-ci' "$DEPLOY" && grep -q '"$event" != "push"' "$DEPLOY" &&
  grep -q '"$branch" != "main"' "$DEPLOY" && grep -q '"$head_repo" != "$GITHUB_REPOSITORY"' "$DEPLOY" &&
  pass_test "workflow: CI run provenance gates are present" || fail_test "workflow provenance gates"
grep -q 'm6-deploy.sh' "$DEPLOY" &&
  pass_test "workflow: invokes the server deployment entrypoint" || fail_test "workflow server entrypoint"

grep -q -- '--release-dir' "$SERVER" && grep -q -- '--expected-commit' "$SERVER" &&
  grep -q -- '--ci-run-id' "$SERVER" && grep -q -- '--repository' "$SERVER" &&
  grep -q 'verify-release.sh' "$SERVER" && grep -q 'deploy-linux.sh' "$SERVER" &&
  grep -q 'm6-deploy-' "$SERVER" && pass_test "server entrypoint: strict verify, deploy and report" ||
  fail_test "server entrypoint contract"
# Every script m6-deploy.sh calls through $HERE (deployment/production) must exist.
missing=$(grep -oE '"\$HERE/[^"]+\.sh"' "$SERVER" | tr -d '"' | sed "s#\$HERE#$HERE/production#" |
  while read -r p; do [ -f "$p" ] || echo "$p"; done)
[ -z "$missing" ] && pass_test "server entrypoint: every called script exists" ||
  fail_test "server entrypoint calls missing scripts" "$missing"
grep -q 'chmod 600 "$report"' "$SERVER" &&
  pass_test "server entrypoint: secret-free report is mode 600" || fail_test "server report permissions"

grep -q 'CORE.*IAM.*API.*Client.*Admin' "$WARS" || true
grep -q 'WARS=(smart-museum-core.war smart-museum-iam.war smart-museum.war smart-museum-client.war smart-museum-admin.war)' "$WARS" &&
  pass_test "deployment order: CORE, IAM, API, Client, Admin" || fail_test "deployment order"
grep -q 'Restoring the previous release' "$WARS" && grep -q 'ln -sfn "$source" "$releases/current"' "$WARS" &&
  grep -q 'releases/previous/SHA256SUMS' "$WARS" &&
  pass_test "rollback: previous release validation and current-release tracking" || fail_test "rollback contract"

bash -n "$SERVER" && pass_test "shell syntax: m6-deploy.sh" || fail_test "server shell syntax"
bash -n "$WARS" && pass_test "shell syntax: deploy-wars.sh" || fail_test "deploy-wars shell syntax"

printf '%d passed, %d failed\n' "$passed" "$failed"
[ "$failed" -eq 0 ]
