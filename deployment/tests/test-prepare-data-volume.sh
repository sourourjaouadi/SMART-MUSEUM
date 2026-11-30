#!/usr/bin/env bash
# Tests deployment/production/prepare-data-volume.sh with stub disk tools (no real disk is touched):
#
#   bash deployment/tests/test-prepare-data-volume.sh
#
# Checks every refusal (root disk, partitions, existing file system, signature, mounted, too small,
# not confirmed, unknown volume), inspection-only mode, formatting after confirmation, fstab entry
# by UUID with nofail, idempotent re-run (never reformats), and volume-id resolution.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
S="$HERE/production/prepare-data-volume.sh"
WORK=$(mktemp -d)
trap 'rm -rf -- "${WORK:?}"' EXIT
BIN="$WORK/bin"
mkdir -p "$BIN"
export PATH="$BIN:$PATH" SMART_MUSEUM_TEST=1

# Stub state lives in $STATE (one file per property); every stub call is logged.
stub() { printf '#!/usr/bin/env bash\nSTATE=${STATE:?}\n%s\n' "$2" > "$BIN/$1"; chmod +x "$BIN/$1"; }
stub id 'echo 0'
stub lsblk '
echo "lsblk $*" >> "$STATE/log"
dev=${!#}
case "$*" in
  *PKNAME*) cat "$STATE/root_disk" ;;
  *-o\ TYPE*) cat "$STATE/type" ;;
  *-o\ SIZE*) cat "$STATE/size" ;;
  *-o\ NAME*) basename "$dev"; cat "$STATE/children" 2>/dev/null || true ;;
  *-o\ MOUNTPOINT*) cat "$STATE/mounted_dev" 2>/dev/null || echo ;;
esac'
stub blkid '
case "$*" in
  *TYPE*) cat "$STATE/fstype" 2>/dev/null || exit 2 ;;
  *LABEL*) cat "$STATE/label" 2>/dev/null || exit 2 ;;
  *UUID*) cat "$STATE/uuid" 2>/dev/null || exit 2 ;;
esac'
stub wipefs 'cat "$STATE/wipefs" 2>/dev/null || true'
stub mkfs.ext4 '
echo "mkfs.ext4 $*" >> "$STATE/log"
echo ext4 > "$STATE/fstype"; echo museum-data > "$STATE/label"; echo 1111-2222 > "$STATE/uuid"'
stub mount 'echo "mount $*" >> "$STATE/log"; echo yes > "$STATE/mp_mounted"'
stub findmnt '
case "$*" in
  "-n -o SOURCE /") echo /dev/nvme0n1p1 ;;
  *--target*) [ -f "$STATE/mp_mounted" ] && echo /dev/nvme1n1 || echo /dev/nvme0n1p1 ;;
  *) [ -f "$STATE/mp_mounted" ] ;;
esac'

passed=0; failed=0
# fresh <name>: an empty 20 GiB data disk, root on nvme0n1
fresh() {
  export STATE="$WORK/$1"; mkdir -p "$STATE"
  echo disk > "$STATE/type"; echo $((20 * 1073741824)) > "$STATE/size"; echo nvme0n1 > "$STATE/root_disk"
  : > "$STATE/log"; printf '# fstab\nUUID=root / ext4 defaults 0 1\n' > "$STATE/fstab"
  export SMART_MUSEUM_FSTAB="$STATE/fstab"
}
run_case() { # run_case <pass|fail> <name> <expected text> <args...>
  local want=$1 name=$2 text=$3 out status
  shift 3
  set +e; out=$(bash "$S" --mount-point "$WORK/mnt-$name" "$@" 2>&1 < /dev/null); status=$?; set -e
  if { [ "$want" = pass ] && [ $status -eq 0 ]; } || { [ "$want" = fail ] && [ $status -ne 0 ]; }; then
    if grep -qF -- "$text" <<< "$out"; then passed=$((passed + 1)); printf 'PASS  %s\n' "$name"; return; fi
  fi
  failed=$((failed + 1)); printf 'FAIL  %s (exit %s)\n%s\n' "$name" "$status" "$(sed 's/^/      /' <<< "$out")"
}
formatted() { grep -q '^mkfs.ext4' "$STATE/log"; }

fresh inspect;   run_case pass inspect "Inspection only" --device /dev/nvme1n1
formatted && { failed=$((failed + 1)); echo "FAIL  inspection formatted the disk"; } || { passed=$((passed + 1)); echo "PASS  inspection does not format"; }
fresh rootdisk;  echo nvme1n1 > "$STATE/root_disk"
run_case fail rootdisk "holds the root file system" --device /dev/nvme1n1 --format
fresh partition; echo nvme1n1p1 > "$STATE/children"
run_case fail partition "has partitions" --device /dev/nvme1n1 --format
fresh hasfs;     echo xfs > "$STATE/fstype"
run_case fail hasfs "already contains a xfs file system" --device /dev/nvme1n1 --format
fresh notempty;  echo xfs > "$STATE/fstype"
run_case fail notempty "refusing to touch it" --device /dev/nvme1n1
fresh signature; printf 'DEVICE OFFSET TYPE\nnvme1n1 0x0 LVM2_member\n' > "$STATE/wipefs"
run_case fail signature "existing signature" --device /dev/nvme1n1 --format
fresh mounted;   echo /data > "$STATE/mounted_dev"
run_case fail mounted "is mounted" --device /dev/nvme1n1 --format
fresh small;     echo $((4 * 1073741824)) > "$STATE/size"
run_case fail small "smaller than 8 GiB" --device /dev/nvme1n1 --format
fresh part;      echo part > "$STATE/type"
run_case fail part "not a whole disk" --device /dev/nvme1n1p1 --format
fresh noconfirm
run_case fail noconfirm "Not confirmed" --device /dev/nvme1n1 --format
formatted && { failed=$((failed + 1)); echo "FAIL  unconfirmed run formatted"; } || { passed=$((passed + 1)); echo "PASS  unconfirmed run does not format"; }
fresh wrongconfirm
CONFIRM_FORMAT=/dev/nvme2n1 run_case fail wrongconfirm "Not confirmed" --device /dev/nvme1n1 --format

fresh format
CONFIRM_FORMAT=/dev/nvme1n1 run_case pass format "mounted on" --device /dev/nvme1n1 --format
formatted && { passed=$((passed + 1)); echo "PASS  confirmed run formats with label museum-data"; } || { failed=$((failed + 1)); echo "FAIL  confirmed run did not format"; }
grep -q '^mkfs.ext4 -q -L museum-data /dev/nvme1n1$' "$STATE/log" && { passed=$((passed + 1)); echo "PASS  mkfs arguments"; } || { failed=$((failed + 1)); echo "FAIL  mkfs arguments"; }
grep -qE "^UUID=1111-2222 $WORK/mnt-format ext4 defaults,nofail,noatime 0 2$" "$STATE/fstab" && { passed=$((passed + 1)); echo "PASS  fstab entry by UUID with nofail"; } || { failed=$((failed + 1)); echo "FAIL  fstab entry"; cat "$STATE/fstab"; }
ls "$STATE"/fstab.before-smart-museum-* > /dev/null 2>&1 && { passed=$((passed + 1)); echo "PASS  fstab backed up"; } || { failed=$((failed + 1)); echo "FAIL  fstab backup"; }

# Re-run on the prepared disk (even with --format): no new mkfs, no duplicate fstab line.
: > "$STATE/log"; rm -f "$STATE/mp_mounted"
CONFIRM_FORMAT=/dev/nvme1n1 run_case pass rerun "will not be formatted" --device /dev/nvme1n1 --format
STATE="$WORK/format"
formatted && { failed=$((failed + 1)); echo "FAIL  re-run reformatted"; } || { passed=$((passed + 1)); echo "PASS  re-run never reformats"; }
[ "$(grep -c '^UUID=1111-2222' "$STATE/fstab")" = 1 ] && { passed=$((passed + 1)); echo "PASS  re-run keeps one fstab line"; } || { failed=$((failed + 1)); echo "FAIL  duplicate fstab line"; }

fresh conflict; printf 'UUID=other %s ext4 defaults 0 2\n' "$WORK/mnt-conflict" >> "$STATE/fstab"; echo ext4 > "$STATE/fstype"; echo museum-data > "$STATE/label"; echo 3333 > "$STATE/uuid"
run_case fail conflict "already mounts something else" --device /dev/nvme1n1

# Volume id resolution
fresh byid; mkdir -p "$WORK/by-id"; ln -s /dev/nvme1n1 "$WORK/by-id/nvme-Amazon_Elastic_Block_Store_vol0123456789abcdef0" 2> /dev/null \
  || printf '' > "$WORK/by-id/nvme-Amazon_Elastic_Block_Store_vol0123456789abcdef0"
export SMART_MUSEUM_BY_ID="$WORK/by-id"
run_case fail badid "must look like vol-" --volume-id volume-1
run_case fail unknownid "Attach the volume" --volume-id vol-00000000000000000
unset SMART_MUSEUM_BY_ID

fresh norun; run_case fail nodevice "Give --volume-id"
echo "$passed passed, $failed failed"
[ "$failed" -eq 0 ]
