#!/usr/bin/env bash
# M4 — AWS VM provisioning for SMART-MUSEUM (M1 roadmap section 16), with the AWS CLI v2.
#
#   bash deployment/aws/m4-provision.sh plan       [--config FILE]   no AWS call: resources, cost, steps
#   bash deployment/aws/m4-provision.sh preflight  [--config FILE]   read-only AWS checks
#   bash deployment/aws/m4-provision.sh apply --confirm-cost [--config FILE]
#        creates what is missing (idempotent): budget, key pair, security group, EC2 instance,
#        dedicated encrypted gp3 data volume, Elastic IP. Asks for a typed confirmation
#        (or CONFIRM_APPLY="create smart-museum resources"). THIS COSTS MONEY / CREDITS.
#   bash deployment/aws/m4-provision.sh verify     [--config FILE]   read-only M4 acceptance (+ SSH)
#   bash deployment/aws/m4-provision.sh stop|start [--config FILE]   stop the instance when idle
#   bash deployment/aws/m4-provision.sh teardown-plan                prints deletion commands only
#
# Config: deployment/aws/m4.env.example copied outside the repository (default ~/.smart-museum/m4.env).
# Every resource is tagged Project=smart-museum and found again by tag, so a rerun never duplicates.
# Nothing is ever deleted by this script; the data volume has DeleteOnTermination=false.
set -euo pipefail
die() { echo "ERROR: $*" >&2; exit 1; }
say() { printf '%s\n' "$*"; }
PHRASE="create smart-museum resources"
FREE_PLAN_TYPES="t3.micro t3.small t4g.micro t4g.small c7i-flex.large m7i-flex.large"
UBUNTU_AMI_PARAM=/aws/service/canonical/ubuntu/server/24.04/stable/current/amd64/hvm/ebs-gp3/ami-id
BUDGET_NAME=smart-museum-monthly

command=${1:-plan}
[ $# -eq 0 ] || shift
config=${M4_CONFIG:-$HOME/.smart-museum/m4.env}
confirm_cost=0
while [ $# -gt 0 ]; do
  case "$1" in
    --config) config=${2:?--config needs a file}; shift 2 ;;
    --confirm-cost) confirm_cost=1; shift ;;
    *) die "unknown argument $1" ;;
  esac
done
case "$command" in
  -h | --help) sed -n '2,19p' "${BASH_SOURCE[0]}"; exit 0 ;;
  teardown-plan)
    cat << 'EOF'
Teardown (NOT executed; run by hand after a final backup and snapshot, in this order):
  1. bash deployment/production/backup-db.sh <file>  (on the server) and copy the file off the server
  2. aws ec2 create-snapshot --volume-id <data volume> --description "smart-museum final"
  3. aws ec2 disassociate-address / release-address --allocation-id <eipalloc>   (public IPv4 is billed while allocated)
  4. aws ec2 terminate-instances --instance-ids <i-...>    (root volume is deleted with it)
  5. aws ec2 delete-volume --volume-id <data volume>       (only after the snapshot completed)
  6. aws ec2 delete-security-group --group-id <sg-...>; aws ec2 delete-key-pair --key-name <name>
  7. aws ec2 delete-snapshot when the snapshot is no longer needed (snapshots are billed per GB-month)
EOF
    exit 0 ;;
  plan | preflight | apply | verify | stop | start) ;;
  *) die "unknown command $command (see --help)" ;;
esac

[ -f "$config" ] || die "$config not found: copy deployment/aws/m4.env.example there and fill it."
case "$(cd "$(dirname "$config")" && pwd)/" in
  "$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"/*) die "keep the config outside the repository (it names your IP and key)." ;;
esac
# shellcheck disable=SC1090
. "$config"
SSH_PUBLIC_KEY_FILE=${SSH_PUBLIC_KEY_FILE/#\~/$HOME}

# ---- Validation (no AWS call) -------------------------------------------------------------------
[[ "${AWS_REGION:-}" =~ ^[a-z]{2}(-[a-z]+)+-[0-9]$ ]] || die "AWS_REGION is invalid."
[[ " $FREE_PLAN_TYPES " == *" ${INSTANCE_TYPE:-} "* ]] || [ "${ALLOW_PAID_INSTANCE_TYPE:-0}" = 1 ] \
  || die "INSTANCE_TYPE ${INSTANCE_TYPE:-} cannot be launched on an AWS Free plan account ($FREE_PLAN_TYPES)."
case "$INSTANCE_TYPE" in t4g.*) die "Graviton (arm64) is not validated for this stack (M1: x86_64)." ;; t3.micro | t3.small)
  die "$INSTANCE_TYPE has 1-2 GiB of RAM; the stack needs 4 GiB (M1 section 7)." ;; esac
[[ "${ROOT_GB:-}" =~ ^[0-9]+$ ]] && [ "$ROOT_GB" -ge 16 ] && [ "$ROOT_GB" -le 50 ] || die "ROOT_GB must be 16-50."
[[ "${DATA_GB:-}" =~ ^[0-9]+$ ]] && [ "$DATA_GB" -ge 10 ] && [ "$DATA_GB" -le 100 ] || die "DATA_GB must be 10-100."
if [[ "${SSH_CIDR:-}" =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}/([0-9]{1,2})$ ]]; then
  [ "${BASH_REMATCH[2]}" -ge 24 ] || die "SSH_CIDR must be your own address (/24 to /32), never a wide range."
else
  die "SSH_CIDR must be an IPv4 CIDR such as 203.0.113.7/32 (your public IP)."
fi
[[ "${KEY_NAME:-}" =~ ^[A-Za-z0-9._-]{1,64}$ ]] || die "KEY_NAME is invalid."
[[ "${NAME:-}" =~ ^[a-z0-9-]{3,40}$ ]] || die "NAME must be lowercase letters, digits and dashes."
case "${ENABLE_MQTT:-0}" in 0 | 1) ;; *) die "ENABLE_MQTT must be 0 or 1." ;; esac
[[ "${BUDGET_USD:-}" =~ ^[0-9]+$ ]] && [ "$BUDGET_USD" -gt 0 ] || die "BUDGET_USD must be a positive whole number."
for p in PRICE_INSTANCE_HOUR PRICE_GP3_GB_MONTH PRICE_IPV4_HOUR PRICE_SNAPSHOT_GB_MONTH; do
  [[ "${!p:-}" =~ ^[0-9]+(\.[0-9]+)?$ ]] || die "$p must be a number."
done
[[ "${RUN_HOURS_MONTH:-730}" =~ ^[0-9]+$ ]] && [ "${RUN_HOURS_MONTH:-730}" -le 744 ] || die "RUN_HOURS_MONTH must be 0-744."

expected_rules() { # port port protocol cidr, sorted
  { printf '22 22 tcp %s\n' "$SSH_CIDR"; printf '80 80 tcp 0.0.0.0/0\n443 443 tcp 0.0.0.0/0\n'
    [ "$ENABLE_MQTT" = 0 ] || printf '8883 8883 tcp 0.0.0.0/0\n'; } | sort
}

plan() {
  say "SMART-MUSEUM M4 plan (no AWS call made)"
  say "  Region            $AWS_REGION"
  say "  Instance          $INSTANCE_TYPE, Ubuntu 24.04 LTS amd64 (Canonical SSM parameter), IMDSv2 required"
  say "  Root volume       ${ROOT_GB} GiB gp3, encrypted, deleted with the instance"
  say "  Data volume       ${DATA_GB} GiB gp3, encrypted, KEPT on termination, same AZ, /dev/sdf -> /srv/smart-museum"
  say "  Public IPv4       1 Elastic IP (billed every hour while allocated, even if the instance is stopped)"
  say "  Security group    ${NAME}-sg:"
  expected_rules | sed 's/^/                      /'
  say "  Key pair          $KEY_NAME (imported from $SSH_PUBLIC_KEY_FILE)"
  say "  Budget            $BUDGET_NAME: ${BUDGET_USD} USD/month, e-mail alerts at 50/80/100 % to ${ALERT_EMAIL:-<ALERT_EMAIL unset>}"
  awk -v h="${RUN_HOURS_MONTH:-730}" -v pi="$PRICE_INSTANCE_HOUR" -v gb=$((ROOT_GB + DATA_GB)) -v pg="$PRICE_GP3_GB_MONTH" \
      -v pip="$PRICE_IPV4_HOUR" -v data="$DATA_GB" -v ps="$PRICE_SNAPSHOT_GB_MONTH" 'BEGIN {
    inst = h * pi; ebs = gb * pg; ip = 730 * pip; snap = data * ps
    printf "  Estimated monthly cost (USD, assumptions in the config, VERIFY in the AWS Pricing Calculator)\n"
    printf "    instance %d h x %.4f      %7.2f\n", h, pi, inst
    printf "    gp3 %d GiB x %.4f          %7.2f\n", gb, pg, ebs
    printf "    public IPv4 730 h x %.3f   %7.2f\n", pip, ip
    printf "    snapshots <= %d GiB x %.3f  %7.2f (upper bound, incremental)\n", data, ps, snap
    printf "    TOTAL                       %7.2f   (stopped all month: %.2f)\n", inst + ebs + ip + snap, ebs + ip + snap
    printf "    always on (730 h)           %7.2f\n", 730 * pi + ebs + ip + snap
  }'
  say "  Apply order: budget -> key pair -> security group -> instance -> data volume + attach -> Elastic IP"
  say "  Then: verify, ssh ubuntu@<ip>, prepare-data-volume.sh --volume-id <vol> --format (M5 starts there)."
}

AWS() { aws --region "$AWS_REGION" --output text "$@"; }
none() { [ -z "$1" ] || [ "$1" = None ]; }
account=
find_instance() { AWS ec2 describe-instances --filters "Name=tag:Project,Values=smart-museum" "Name=tag:Name,Values=$NAME" \
  "Name=instance-state-name,Values=pending,running,stopping,stopped" --query 'Reservations[].Instances[0].InstanceId | [0]'; }
find_volume() { AWS ec2 describe-volumes --filters "Name=tag:Project,Values=smart-museum" "Name=tag:Role,Values=mongo-data" \
  --query 'Volumes[0].VolumeId'; }
find_eip() { AWS ec2 describe-addresses --filters "Name=tag:Project,Values=smart-museum" --query 'Addresses[0].AllocationId'; }
find_sg() { AWS ec2 describe-security-groups --filters "Name=group-name,Values=${NAME}-sg" "Name=vpc-id,Values=$vpc" --query 'SecurityGroups[0].GroupId'; }
tags() { printf 'ResourceType=%s,Tags=[{Key=Project,Value=smart-museum},{Key=Name,Value=%s}%s]' "$1" "$NAME" "${2:+,$2}"; }

preflight() {
  command -v aws > /dev/null || die "AWS CLI v2 is required (https://docs.aws.amazon.com/cli/)."
  account=$(AWS sts get-caller-identity --query Account) || die "AWS credentials are not configured."
  say "Account $account, region $AWS_REGION"
  eligible=$(AWS ec2 describe-instance-types --filters Name=free-tier-eligible,Values=true --query 'InstanceTypes[].InstanceType' | tr '\t\n' '  ')
  if [[ " $eligible " == *" $INSTANCE_TYPE "* ]]; then say "OK   $INSTANCE_TYPE is free-tier/credit eligible for this account"
  elif [ "${ALLOW_PAID_INSTANCE_TYPE:-0}" = 1 ]; then say "WARN $INSTANCE_TYPE is NOT eligible: it is billed outside the credits"
  else die "$INSTANCE_TYPE is not eligible for this account (eligible: $eligible)."; fi
  arch=$(AWS ec2 describe-instance-types --instance-types "$INSTANCE_TYPE" --query 'InstanceTypes[0].ProcessorInfo.SupportedArchitectures')
  [[ "$arch" == *x86_64* ]] || die "$INSTANCE_TYPE is not x86_64 ($arch)."
  ami=$(AWS ssm get-parameter --name "$UBUNTU_AMI_PARAM" --query Parameter.Value)
  [[ "$ami" =~ ^ami-[0-9a-f]+$ ]] || die "Ubuntu 24.04 AMI not found in $AWS_REGION."
  say "OK   Ubuntu 24.04 AMI $ami"
  vpc=$(AWS ec2 describe-vpcs --filters Name=is-default,Values=true --query 'Vpcs[0].VpcId')
  none "$vpc" && die "No default VPC in $AWS_REGION."
  az_filter=("Name=vpc-id,Values=$vpc" "Name=default-for-az,Values=true")
  [ -z "${AVAILABILITY_ZONE:-}" ] || az_filter+=("Name=availability-zone,Values=$AVAILABILITY_ZONE")
  read -r subnet az <<< "$(AWS ec2 describe-subnets --filters "${az_filter[@]}" --query 'Subnets[0].[SubnetId,AvailabilityZone]')"
  none "$subnet" && die "No default subnet${AVAILABILITY_ZONE:+ in $AVAILABILITY_ZONE}."
  offered=$(AWS ec2 describe-instance-type-offerings --location-type availability-zone \
    --filters Name=instance-type,Values="$INSTANCE_TYPE" Name=location,Values="$az" --query 'InstanceTypeOfferings[0].InstanceType')
  [ "$offered" = "$INSTANCE_TYPE" ] || die "$INSTANCE_TYPE is not offered in $az; set AVAILABILITY_ZONE."
  say "OK   VPC $vpc, subnet $subnet, AZ $az"
  say "     existing: instance $(find_instance), data volume $(find_volume), Elastic IP $(find_eip), SG $(find_sg)"
  budget=$(aws budgets describe-budgets --account-id "$account" --output text \
    --query "Budgets[?BudgetName=='$BUDGET_NAME'].BudgetName | [0]" 2> /dev/null || echo None)
  if none "$budget"; then say "WARN budget $BUDGET_NAME does not exist yet (apply creates it first)"; else say "OK   budget $BUDGET_NAME"; fi
}

apply() {
  [ "$confirm_cost" = 1 ] || die "apply creates billable resources: add --confirm-cost after reading 'plan'."
  [[ "${ALERT_EMAIL:-}" =~ ^[^@[:space:]]+@[^@[:space:]]+\.[a-z]{2,}$ ]] || die "ALERT_EMAIL is required for the budget alerts."
  [ -s "$SSH_PUBLIC_KEY_FILE" ] || die "SSH public key $SSH_PUBLIC_KEY_FILE not found."
  grep -q 'PRIVATE KEY' "$SSH_PUBLIC_KEY_FILE" && die "$SSH_PUBLIC_KEY_FILE is a PRIVATE key; give the .pub file."
  plan
  if [ "${CONFIRM_APPLY:-}" != "$PHRASE" ]; then
    read -rp "Type '$PHRASE' to create the resources above: " answer || true
    [ "${answer:-}" = "$PHRASE" ] || die "Not confirmed; nothing was created."
  fi
  preflight

  if none "$budget"; then
    aws budgets create-budget --account-id "$account" \
      --budget "{\"BudgetName\":\"$BUDGET_NAME\",\"BudgetLimit\":{\"Amount\":\"$BUDGET_USD\",\"Unit\":\"USD\"},\"TimeUnit\":\"MONTHLY\",\"BudgetType\":\"COST\"}" \
      --notifications-with-subscribers "$(for t in 50 80 100; do printf '{"Notification":{"NotificationType":"%s","ComparisonOperator":"GREATER_THAN","Threshold":%s,"ThresholdType":"PERCENTAGE"},"Subscribers":[{"SubscriptionType":"EMAIL","Address":"%s"}]}\n' "$([ $t = 100 ] && echo FORECASTED || echo ACTUAL)" "$t" "$ALERT_EMAIL"; done | paste -sd, | sed 's/^/[/; s/$/]/')"
    say "Created budget $BUDGET_NAME"
  fi
  if ! AWS ec2 describe-key-pairs --key-names "$KEY_NAME" --query 'KeyPairs[0].KeyName' > /dev/null 2>&1; then
    AWS ec2 import-key-pair --key-name "$KEY_NAME" --public-key-material "fileb://$SSH_PUBLIC_KEY_FILE" \
      --tag-specifications "$(tags key-pair)" > /dev/null
    say "Imported key pair $KEY_NAME"
  fi
  sg=$(find_sg)
  if none "$sg"; then
    sg=$(AWS ec2 create-security-group --group-name "${NAME}-sg" --description "SMART-MUSEUM: SSH (restricted), HTTP, HTTPS" \
      --vpc-id "$vpc" --tag-specifications "$(tags security-group)" --query GroupId)
    while read -r from _ proto cidr; do
      AWS ec2 authorize-security-group-ingress --group-id "$sg" --protocol "$proto" --port "$from" --cidr "$cidr" > /dev/null
    done < <(expected_rules)
    say "Created security group $sg"
  fi
  instance=$(find_instance)
  if none "$instance"; then
    instance=$(AWS ec2 run-instances --image-id "$ami" --instance-type "$INSTANCE_TYPE" --key-name "$KEY_NAME" \
      --security-group-ids "$sg" --subnet-id "$subnet" --count 1 \
      --metadata-options HttpTokens=required,HttpEndpoint=enabled,HttpPutResponseHopLimit=1 \
      --block-device-mappings "DeviceName=/dev/sda1,Ebs={VolumeSize=$ROOT_GB,VolumeType=gp3,Encrypted=true,DeleteOnTermination=true}" \
      --tag-specifications "$(tags instance)" "$(tags volume "{Key=Role,Value=root}")" --query 'Instances[0].InstanceId')
    say "Launched instance $instance"
  fi
  AWS ec2 wait instance-running --instance-ids "$instance"
  az=$(AWS ec2 describe-instances --instance-ids "$instance" --query 'Reservations[0].Instances[0].Placement.AvailabilityZone')
  volume=$(find_volume)
  if none "$volume"; then
    volume=$(AWS ec2 create-volume --availability-zone "$az" --size "$DATA_GB" --volume-type gp3 --encrypted \
      --tag-specifications "$(tags volume "{Key=Role,Value=mongo-data}")" --query VolumeId)
    AWS ec2 wait volume-available --volume-ids "$volume"
    say "Created data volume $volume"
  fi
  attached=$(AWS ec2 describe-volumes --volume-ids "$volume" --query 'Volumes[0].Attachments[0].InstanceId')
  if none "$attached"; then
    AWS ec2 attach-volume --volume-id "$volume" --instance-id "$instance" --device /dev/sdf > /dev/null
    AWS ec2 wait volume-in-use --volume-ids "$volume"
  elif [ "$attached" != "$instance" ]; then die "Data volume $volume is attached to $attached, not $instance."; fi
  eip=$(find_eip)
  if none "$eip"; then
    eip=$(AWS ec2 allocate-address --domain vpc --tag-specifications "$(tags elastic-ip)" --query AllocationId)
    say "Allocated Elastic IP $eip"
  fi
  associated=$(AWS ec2 describe-addresses --allocation-ids "$eip" --query 'Addresses[0].InstanceId')
  none "$associated" && AWS ec2 associate-address --allocation-id "$eip" --instance-id "$instance" > /dev/null
  ip=$(AWS ec2 describe-addresses --allocation-ids "$eip" --query 'Addresses[0].PublicIp')
  say "Done: instance $instance ($INSTANCE_TYPE, $az), data volume $volume, public IP $ip"
  say "Next: bash deployment/aws/m4-provision.sh verify; ssh ubuntu@$ip; sudo bash deployment/production/prepare-data-volume.sh --volume-id $volume --format"
}

verify() {
  preflight > /dev/null
  failures=0
  ok() { say "PASS $*"; }
  ko() { say "FAIL $*"; failures=$((failures + 1)); }
  instance=$(find_instance)
  none "$instance" && die "No smart-museum instance found."
  read -r state itype tokens <<< "$(AWS ec2 describe-instances --instance-ids "$instance" \
    --query 'Reservations[0].Instances[0].[State.Name,InstanceType,MetadataOptions.HttpTokens]')"
  [ "$state" = running ] && ok "instance $instance running" || ko "instance $instance is $state"
  [ "$itype" = "$INSTANCE_TYPE" ] && ok "type $itype" || ko "type $itype, expected $INSTANCE_TYPE"
  [ "$tokens" = required ] && ok "IMDSv2 required" || ko "IMDSv2 not required ($tokens)"
  root_enc=$(AWS ec2 describe-volumes --filters Name=attachment.instance-id,Values="$instance" Name=attachment.device,Values=/dev/sda1 --query 'Volumes[0].Encrypted')
  [ "$root_enc" = True ] && ok "root volume encrypted" || ko "root volume not encrypted"
  sg=$(AWS ec2 describe-instances --instance-ids "$instance" --query 'Reservations[0].Instances[0].SecurityGroups[0].GroupId')
  actual=$(AWS ec2 describe-security-groups --group-ids "$sg" \
    --query 'SecurityGroups[0].IpPermissions[].[FromPort,ToPort,IpProtocol,join(`,`,IpRanges[].CidrIp)]' | tr '\t' ' ' | sort)
  if [ "$actual" = "$(expected_rules)" ]; then ok "security group $sg matches the port matrix"
  else ko "security group $sg rules differ: $(tr '\n' ';' <<< "$actual") expected $(expected_rules | tr '\n' ';')"; fi
  volume=$(find_volume)
  if none "$volume"; then ko "no data volume"; else
    read -r vstate vinst venc vsize <<< "$(AWS ec2 describe-volumes --volume-ids "$volume" \
      --query 'Volumes[0].[State,Attachments[0].InstanceId,Encrypted,Size]')"
    [ "$vinst" = "$instance" ] && [ "$vstate" = in-use ] && ok "data volume $volume attached" || ko "data volume $volume not attached to $instance"
    [ "$venc" = True ] && ok "data volume encrypted (${vsize} GiB)" || ko "data volume not encrypted"
  fi
  eip=$(find_eip)
  read -r ip einst <<< "$(AWS ec2 describe-addresses --allocation-ids "$eip" --query 'Addresses[0].[PublicIp,InstanceId]' 2> /dev/null || echo "None None")"
  [ "$einst" = "$instance" ] && ok "Elastic IP $ip associated" || ko "Elastic IP not associated with $instance"
  if [ -n "${SSH_PRIVATE_KEY_FILE:-}" ] && [ "$einst" = "$instance" ]; then
    out=$(ssh -i "${SSH_PRIVATE_KEY_FILE/#\~/$HOME}" -o BatchMode=yes -o ConnectTimeout=10 -o StrictHostKeyChecking=accept-new \
      "ubuntu@$ip" '. /etc/os-release; echo "$VERSION_ID $(uname -m) $(nproc) $(awk "/MemTotal/ {print int(\$2/1024)}" /proc/meminfo)"' 2>&1) || true
    read -r os arch cpus mem <<< "$out"
    [ "${os:-}" = 24.04 ] && [ "${arch:-}" = x86_64 ] && ok "SSH as ubuntu@$ip: Ubuntu $os $arch, $cpus vCPU, ${mem} MiB" \
      || ko "SSH check failed: $out"
  else
    say "SKIP SSH check (set SSH_PRIVATE_KEY_FILE in the config to run it)"
  fi
  say "$([ $failures = 0 ] && echo "M4 acceptance: PASS" || echo "M4 acceptance: $failures failure(s)")"
  [ "$failures" = 0 ]
}

power() {
  command -v aws > /dev/null || die "AWS CLI v2 is required."
  instance=$(find_instance)
  none "$instance" && die "No smart-museum instance found."
  if [ "$1" = stop ]; then AWS ec2 stop-instances --instance-ids "$instance" > /dev/null; AWS ec2 wait instance-stopped --instance-ids "$instance"
    say "Stopped $instance (EBS and the Elastic IP are still billed)."
  else AWS ec2 start-instances --instance-ids "$instance" > /dev/null; AWS ec2 wait instance-running --instance-ids "$instance"
    say "Started $instance."; fi
}

case "$command" in
  plan) plan ;;
  preflight) preflight ;;
  apply) apply ;;
  verify) verify ;;
  stop | start) power "$command" ;;
esac
