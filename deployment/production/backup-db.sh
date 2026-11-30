#!/usr/bin/env bash
# backup-db.sh <file>             writes a compressed backup of the production database
# backup-db.sh --restore <file>   replaces the database content with a backup (asks first)
# The file contains personal data (accounts): keep it private.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
container=${MONGO_CONTAINER:-smart-museum-prod-mongo}
# Runs inside the container (its environment comes from mongo.env). The root password goes through a
# temporary 0600 --config file, never through the command line (visible in the process list).
read -r -d '' ROOT_AUTH << 'SH' || true
umask 077
cfg=$(mktemp)
trap 'rm -f "$cfg"' EXIT
printf 'password: "%s"\n' "$MONGO_INITDB_ROOT_PASSWORD" > "$cfg"
set -- --config "$cfg" --username "$MONGO_INITDB_ROOT_USERNAME" --authenticationDatabase admin
SH
umask 077
if [ "${1:-}" = --restore ]; then
  file=${2:?backup file}
  [ -s "$file" ] || die "$file is missing or empty."
  gzip -t "$file" || die "$file is damaged."
  if [ "${CONFIRM:-}" != RESTORE ]; then
    read -rp "This replaces the production data. Type RESTORE to continue: " CONFIRM || true
    [ "$CONFIRM" = RESTORE ] || die "Cancelled; nothing was changed."
  fi
  docker exec -i "$container" sh -c "$ROOT_AUTH"$'\n''mongorestore --quiet --archive --gzip --drop --nsInclude "$MONGO_APP_DATABASE.*" "$@"' < "$file"
  echo "Database restored from $file."
  exit 0
fi
file=${1:?output file}
[ ! -e "$file" ] || die "$file already exists."
docker exec "$container" sh -c "$ROOT_AUTH"$'\n''mongodump --quiet --archive --gzip --db "$MONGO_APP_DATABASE" "$@"' > "$file"
gzip -t "$file" || die "The backup is damaged."
echo "Backup written to $file ($(wc -c < "$file") bytes)."
