#!/usr/bin/env bash
# Prepares the dedicated MongoDB data volume (EBS) and mounts it on /srv/smart-museum (run as root,
# before setup-server.sh).
#
#   sudo bash deployment/production/prepare-data-volume.sh --volume-id vol-0123456789abcdef0
#   sudo bash deployment/production/prepare-data-volume.sh --device /dev/nvme1n1
#        inspect only: prints what is on the disk and what would be done; changes nothing
#   sudo bash deployment/production/prepare-data-volume.sh --volume-id vol-... --format
#        formats an EMPTY disk (ext4, label museum-data) after you type the device path
#
# Safe to rerun: a disk that already carries the museum-data file system is never formatted again;
# it is only added to /etc/fstab (by UUID, nofail) and mounted. Formatting is refused for the root
# disk, a disk with partitions, a mounted disk, a disk with any existing file system or signature,
# and a disk smaller than 8 GiB. CONFIRM_FORMAT=<device> replaces the typed confirmation.
set -euo pipefail
die() { echo "ERROR: $*" >&2; exit 1; }
LABEL=museum-data
MOUNT_POINT=/srv/smart-museum
FSTAB=${SMART_MUSEUM_FSTAB:-/etc/fstab}
MIN_BYTES=$((8 * 1024 * 1024 * 1024))
device=''
volume=''
format=0
while [ $# -gt 0 ]; do
  case "$1" in
    --device) device=${2:?--device needs a path}; shift 2 ;;
    --volume-id) volume=${2:?--volume-id needs vol-...}; shift 2 ;;
    --mount-point) MOUNT_POINT=${2:?}; shift 2 ;;
    --format) format=1; shift ;;
    -h | --help) sed -n '2,16p' "${BASH_SOURCE[0]}"; exit 0 ;;
    *) die "unknown argument $1 (see --help)" ;;
  esac
done
[ "$(id -u)" = 0 ] || die "Run as root."
for tool in lsblk blkid findmnt mount mkfs.ext4 wipefs; do command -v "$tool" > /dev/null || die "$tool is required."; done
[[ "$MOUNT_POINT" == /* ]] || die "--mount-point must be absolute."

# On Nitro instances the EBS volume id is the NVMe serial: /dev/disk/by-id/nvme-Amazon_Elastic_Block_Store_vol<id>.
if [ -n "$volume" ]; then
  [[ "$volume" =~ ^vol-[0-9a-f]{8,17}$ ]] || die "--volume-id must look like vol-0123456789abcdef0."
  link="${SMART_MUSEUM_BY_ID:-/dev/disk/by-id}/nvme-Amazon_Elastic_Block_Store_${volume/-/}"
  [ -e "$link" ] || die "No attached disk for $volume ($link). Attach the volume to this instance first."
  resolved=$(readlink -f "$link")
  [ -z "$device" ] || [ "$(readlink -f "$device")" = "$resolved" ] || die "--device $device is not volume $volume ($resolved)."
  device=$resolved
fi
[ -n "$device" ] || die "Give --volume-id (preferred) or --device."
[ -b "$device" ] || [ -n "${SMART_MUSEUM_TEST:-}" ] || die "$device is not a block device."

type=$(lsblk -dn -o TYPE "$device")
size=$(lsblk -bdn -o SIZE "$device")
children=$(lsblk -n -o NAME "$device" | tail -n +2)
mounted=$(lsblk -n -o MOUNTPOINT "$device" | grep -v '^$' || true)
fstype=$(blkid -o value -s TYPE "$device" 2> /dev/null || true)
label=$(blkid -o value -s LABEL "$device" 2> /dev/null || true)
root_source=$(findmnt -n -o SOURCE /)
root_disk=$(lsblk -n -o PKNAME "$root_source" 2> /dev/null | head -1 || true)
echo "Device $device: type=$type size=$((size / 1073741824))GiB fs=${fstype:-none} label=${label:-none} partitions=${children:-none} mounted=${mounted:-no}"

[ "$type" = disk ] || die "$device is not a whole disk (type $type)."
[ "$(basename "$device")" != "${root_disk:-}" ] || die "$device holds the root file system."

if [ "$fstype" = ext4 ] && [ "$label" = "$LABEL" ]; then
  echo "$device already carries the $LABEL file system: it will not be formatted."
elif [ "$format" = 0 ]; then
  if [ -n "$fstype" ] || [ -n "$children" ]; then
    die "$device is not empty (file system ${fstype:-?}, partitions ${children:-none}) and is not $LABEL: refusing to touch it."
  fi
  echo "Inspection only: $device is empty. Re-run with --format to create the $LABEL file system on it."
  exit 0
else
  [ -z "$children" ] || die "$device has partitions: refusing to format."
  [ -z "$mounted" ] || die "$device is mounted on $mounted: refusing to format."
  [ -z "$fstype" ] || die "$device already contains a $fstype file system: refusing to format."
  [ -z "$(wipefs -n "$device" 2> /dev/null | tail -n +2)" ] || die "$device has an existing signature (wipefs -n): refusing to format."
  [ "$size" -ge "$MIN_BYTES" ] || die "$device is smaller than 8 GiB."
  if [ "${CONFIRM_FORMAT:-}" != "$device" ]; then
    read -rp "Type $device to format it as ext4 ($LABEL). ALL DATA ON IT IS LOST: " answer || true
    [ "${answer:-}" = "$device" ] || die "Not confirmed; nothing was changed."
  fi
  mkfs.ext4 -q -L "$LABEL" "$device"
fi

uuid=$(blkid -o value -s UUID "$device")
[ -n "$uuid" ] || die "No UUID on $device."
mkdir -p "$MOUNT_POINT"
if ! grep -qE "^UUID=${uuid}[[:space:]]" "$FSTAB"; then
  grep -qE "^[^#]*[[:space:]]${MOUNT_POINT}[[:space:]]" "$FSTAB" && die "$FSTAB already mounts something else on $MOUNT_POINT."
  cp -p "$FSTAB" "$FSTAB.before-smart-museum-$(date +%Y%m%d-%H%M%S)"
  printf 'UUID=%s %s ext4 defaults,nofail,noatime 0 2\n' "$uuid" "$MOUNT_POINT" >> "$FSTAB"
fi
findmnt -n "$MOUNT_POINT" > /dev/null || mount "$MOUNT_POINT"
[ "$(findmnt -n -o SOURCE --target "$MOUNT_POINT")" != "$root_source" ] || die "$MOUNT_POINT is still on the root file system."
echo "OK: $device ($LABEL, UUID $uuid) mounted on $MOUNT_POINT. Set MONGO_DATA_DIR=$MOUNT_POINT/mongo in server.env."
