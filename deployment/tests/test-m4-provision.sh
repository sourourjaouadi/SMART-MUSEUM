#!/usr/bin/env bash
# Tests deployment/aws/m4-provision.sh against a stub "aws" command: no AWS account, network or
# credential is used. Every call is logged and classified as read-only or mutating.
#
#   bash deployment/tests/test-m4-provision.sh
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
P="$HERE/aws/m4-provision.sh"
WORK=$(mktemp -d)
trap 'rm -rf -- "${WORK:?}"' EXIT
mkdir -p "$WORK/bin" "$WORK/home/.smart-museum" "$WORK/state"
export HOME="$WORK/home" STATE="$WORK/state" PATH="$WORK/bin:$PATH"
MUTATING='create-budget|import-key-pair|create-security-group|authorize-security-group-ingress|run-instances|create-volume|attach-volume|allocate-address|associate-address|stop-instances|start-instances|terminate-instances|delete-|release-address|modify-'

cat > "$WORK/bin/aws" << 'STUB'
#!/usr/bin/env bash
echo "$*" >> "$STATE/calls"
has() { [ -f "$STATE/$1" ] || [ "${STUB_EXISTING:-0}" = 1 ]; }
args=" $* "
case "$args" in
  *" sts get-caller-identity "*) echo 123456789012 ;;
  *" describe-instance-types "*free-tier-eligible*) printf 't3.micro\tt3.small\tc7i-flex.large\tm7i-flex.large\n' ;;
  *" describe-instance-types "*) echo x86_64 ;;
  *" ssm get-parameter "*) echo ami-0123456789abcdef0 ;;
  *" describe-vpcs "*) echo vpc-1 ;;
  *" describe-subnets "*) printf 'subnet-1\teu-north-1a\n' ;;
  *" describe-instance-type-offerings "*) echo "${STUB_TYPE:-c7i-flex.large}" ;;
  *" describe-budgets "*) has budget && echo smart-museum-monthly || echo None ;;
  *" describe-key-pairs "*) has key || exit 254; echo smart-museum ;;
  *" describe-instances "*Placement*) echo eu-north-1a ;;
  *" describe-instances "*State.Name*) printf 'running\tc7i-flex.large\trequired\n' ;;
  *" describe-instances "*SecurityGroups*) echo sg-1 ;;
  *" describe-instances "*) has instance && echo i-1 || echo None ;;
  *" describe-volumes "*attachment.device*) echo True ;;
  *" describe-volumes "*"Volumes[0].Attachments[0].InstanceId"*) has attached && echo i-1 || echo None ;;
  *" describe-volumes "*State,Attachments*) printf 'in-use\ti-1\tTrue\t20\n' ;;
  *" describe-volumes "*) has volume && echo vol-1 || echo None ;;
  *" describe-addresses "*"[PublicIp,InstanceId]"*) printf '198.51.100.10\ti-1\n' ;;
  *" describe-addresses "*PublicIp*) echo 198.51.100.10 ;;
  *" describe-addresses "*"Addresses[0].InstanceId"*) has associated && echo i-1 || echo None ;;
  *" describe-addresses "*) has eip && echo eipalloc-1 || echo None ;;
  *" describe-security-groups "*IpPermissions*)
    printf '22\t22\ttcp\t203.0.113.7/32\n80\t80\ttcp\t0.0.0.0/0\n443\t443\ttcp\t0.0.0.0/0\n'
    [ -z "${STUB_EXTRA_RULE:-}" ] || printf '%s\n' "$STUB_EXTRA_RULE" ;;
  *" describe-security-groups "*) has sg && echo sg-1 || echo None ;;
  *" create-budget "*) touch "$STATE/budget" ;;
  *" import-key-pair "*) touch "$STATE/key" ;;
  *" create-security-group "*) touch "$STATE/sg"; echo sg-1 ;;
  *" authorize-security-group-ingress "*) ;;
  *" run-instances "*) touch "$STATE/instance"; echo i-1 ;;
  *" create-volume "*) touch "$STATE/volume"; echo vol-1 ;;
  *" attach-volume "*) touch "$STATE/attached" ;;
  *" allocate-address "*) touch "$STATE/eip"; echo eipalloc-1 ;;
  *" associate-address "*) touch "$STATE/associated" ;;
  *" wait "* | *" stop-instances "* | *" start-instances "*) ;;
  *) echo "stub: unhandled: $*" >&2; exit 99 ;;
esac
STUB
chmod +x "$WORK/bin/aws"

ssh-keygen -q -t ed25519 -N '' -f "$WORK/home/.ssh-key" > /dev/null 2>&1 || { mkdir -p "$WORK/home"; echo "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIStub test@example" > "$WORK/home/.ssh-key.pub"; }
config() { # config <file> [overrides...]
  local file=$1 o
  sed -e "s#^SSH_CIDR=.*#SSH_CIDR=203.0.113.7/32#" -e "s#^ALERT_EMAIL=.*#ALERT_EMAIL=team@example.org#" \
      -e "s#^SSH_PUBLIC_KEY_FILE=.*#SSH_PUBLIC_KEY_FILE=$WORK/home/.ssh-key.pub#" "$HERE/aws/m4.env.example" > "$file"
  shift
  for o in "$@"; do
    sed -i "s#^${o%%=*}=.*#$o#" "$file"
    grep -q "^${o%%=*}=" "$file" || echo "$o" >> "$file"
  done
}
CFG="$WORK/home/.smart-museum/m4.env"
config "$CFG"

passed=0; failed=0
ok() { passed=$((passed + 1)); printf 'PASS  %s\n' "$1"; }
ko() { failed=$((failed + 1)); printf 'FAIL  %s\n%s\n' "$1" "${2:-}"; }
reset() { rm -f "$STATE"/*; : > "$STATE/calls"; }
mutations() { grep -cE "$MUTATING" "$STATE/calls" || true; }
run() { set +e; OUT=$(bash "$P" "$@" < /dev/null 2>&1); STATUS=$?; set -e; }

reset; run plan
[ $STATUS = 0 ] && [ ! -s "$STATE/calls" ] && grep -q 'TOTAL' <<< "$OUT" && ok "plan: no AWS call, cost estimate printed" || ko "plan" "$OUT"
grep -q '22 22 tcp 203.0.113.7/32' <<< "$OUT" && ! grep -q 8883 <<< "$OUT" && ok "plan: port matrix 22 restricted, 80, 443, no 8883" || ko "plan port matrix" "$OUT"
grep -q 'always on (730 h)' <<< "$OUT" && ok "plan: always-on and stopped costs shown" || ko "plan costs" "$OUT"

for bad in "SSH_CIDR=0.0.0.0/0|must be your own address" "SSH_CIDR=10.0.0.0/8|must be your own address" "SSH_CIDR=|IPv4 CIDR" \
           "INSTANCE_TYPE=t3.medium|cannot be launched on an AWS Free plan" "INSTANCE_TYPE=t4g.small|Graviton" \
           "INSTANCE_TYPE=t3.small|1-2 GiB" "ROOT_GB=8|ROOT_GB must be" "DATA_GB=500|DATA_GB must be" "ENABLE_MQTT=yes|ENABLE_MQTT"; do
  setting=${bad%%|*}; text=${bad#*|}
  config "$WORK/home/.smart-museum/bad.env" "$setting"; reset; run plan --config "$WORK/home/.smart-museum/bad.env"
  [ $STATUS != 0 ] && grep -qF "$text" <<< "$OUT" && [ ! -s "$STATE/calls" ] && ok "rejected: $setting" || ko "rejected: $setting" "$OUT"
done
mkdir -p "$HERE/../build"; inrepo=$(mktemp "$HERE/../build/m4-test-XXXX.env"); cp "$CFG" "$inrepo"
reset; run plan --config "$inrepo"; rm -f "$inrepo"
[ $STATUS != 0 ] && grep -q 'outside the repository' <<< "$OUT" && ok "config inside the repository refused" || ko "config in repo" "$OUT"

reset; run preflight
[ $STATUS = 0 ] && [ "$(mutations)" = 0 ] && grep -q 'eligible' <<< "$OUT" && ok "preflight: read-only ($(wc -l < "$STATE/calls") calls, 0 mutating)" || ko "preflight" "$OUT"
reset; STUB_TYPE=None run preflight
[ $STATUS != 0 ] && grep -q 'not offered' <<< "$OUT" && ok "preflight: instance type not offered in the AZ" || ko "preflight AZ" "$OUT"

reset; run apply
[ $STATUS != 0 ] && grep -q -- '--confirm-cost' <<< "$OUT" && [ ! -s "$STATE/calls" ] && ok "apply without --confirm-cost: no AWS call" || ko "apply no flag" "$OUT"
reset; CONFIRM_APPLY="yes" run apply --confirm-cost
[ $STATUS != 0 ] && grep -q 'Not confirmed' <<< "$OUT" && [ "$(mutations)" = 0 ] && ok "apply with a wrong confirmation: nothing created" || ko "apply wrong phrase" "$OUT"
config "$WORK/home/.smart-museum/priv.env" "SSH_PUBLIC_KEY_FILE=$WORK/home/.smart-museum/fake"; printf -- '-----BEGIN OPENSSH %s-----\n' "PRIVATE KEY" > "$WORK/home/.smart-museum/fake"  # built at run time: no key marker in the repository
reset; CONFIRM_APPLY="create smart-museum resources" run apply --confirm-cost --config "$WORK/home/.smart-museum/priv.env"
[ $STATUS != 0 ] && grep -q 'PRIVATE key' <<< "$OUT" && [ "$(mutations)" = 0 ] && ok "apply refuses a private key as the public key" || ko "private key" "$OUT"

reset; CONFIRM_APPLY="create smart-museum resources" run apply --confirm-cost
if [ $STATUS = 0 ]; then ok "apply (confirmed) succeeds"; else ko "apply confirmed" "$OUT"; fi
order=$(grep -oE "$MUTATING" "$STATE/calls" | paste -sd' ')
[ "$order" = "create-budget import-key-pair create-security-group authorize-security-group-ingress authorize-security-group-ingress authorize-security-group-ingress run-instances create-volume attach-volume allocate-address associate-address" ] \
  && ok "apply order: budget first, 3 ingress rules, instance, volume, EIP" || ko "apply order" "$order"
grep -q 'run-instances .*HttpTokens=required' "$STATE/calls" && grep -q 'run-instances .*Encrypted=true' "$STATE/calls" \
  && grep -q 'run-instances .*ami-0123456789abcdef0' "$STATE/calls" && ok "instance: Ubuntu 24.04 AMI, IMDSv2 required, encrypted root" || ko "run-instances args" "$(grep run-instances "$STATE/calls")"
grep -q 'create-volume .*--size 20 --volume-type gp3 --encrypted' "$STATE/calls" && grep -q 'create-volume .*eu-north-1a' "$STATE/calls" \
  && ok "data volume: 20 GiB gp3 encrypted in the instance AZ" || ko "create-volume args" "$(grep create-volume "$STATE/calls")"
grep -q 'authorize-security-group-ingress .*--port 22 --cidr 203.0.113.7/32' "$STATE/calls" && ! grep -q -- '--port 8883' "$STATE/calls" \
  && ! grep -q -- '--port 22 --cidr 0.0.0.0/0' "$STATE/calls" && ok "SSH limited to SSH_CIDR; 8883 closed" || ko "ingress" "$(grep authorize "$STATE/calls")"
grep -q 'create-budget .*FORECASTED' "$STATE/calls" && grep -q 'create-budget .*team@example.org' "$STATE/calls" && ok "budget with e-mail alerts" || ko "budget"
: > "$STATE/calls"; CONFIRM_APPLY="create smart-museum resources" run apply --confirm-cost
[ $STATUS = 0 ] && [ "$(mutations)" = 0 ] && ok "apply rerun: idempotent, nothing created twice" || ko "apply rerun" "$(grep -E "$MUTATING" "$STATE/calls")"

config "$WORK/home/.smart-museum/mqtt.env" ENABLE_MQTT=1; reset; CONFIRM_APPLY="create smart-museum resources" run apply --confirm-cost --config "$WORK/home/.smart-museum/mqtt.env"
grep -q -- '--port 8883 --cidr 0.0.0.0/0' "$STATE/calls" && ok "ENABLE_MQTT=1 opens 8883" || ko "mqtt" "$OUT"

reset; STUB_EXISTING=1 run verify
[ $STATUS = 0 ] && grep -q 'M4 acceptance: PASS' <<< "$OUT" && [ "$(mutations)" = 0 ] && ok "verify: PASS, read-only" || ko "verify" "$OUT"
grep -q 'SKIP SSH check' <<< "$OUT" && ok "verify: SSH check skipped without a private key (not faked)" || ko "verify ssh skip" "$OUT"
reset; STUB_EXISTING=1 STUB_EXTRA_RULE=$'27017\t27017\ttcp\t0.0.0.0/0' run verify
[ $STATUS != 0 ] && grep -q 'rules differ' <<< "$OUT" && ok "verify: detects an extra open port (27017)" || ko "verify extra rule" "$OUT"

reset; STUB_EXISTING=1 run stop
[ $STATUS = 0 ] && grep -q 'stop-instances --instance-ids i-1' "$STATE/calls" && grep -q 'still billed' <<< "$OUT" && ok "stop: stops the instance, warns about remaining costs" || ko "stop" "$OUT"
reset; run teardown-plan
[ $STATUS = 0 ] && [ ! -s "$STATE/calls" ] && grep -q 'NOT executed' <<< "$OUT" && ok "teardown-plan: prints only, no AWS call" || ko "teardown" "$OUT"

echo "$passed passed, $failed failed"
[ "$failed" -eq 0 ]
