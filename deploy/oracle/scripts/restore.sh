#!/usr/bin/env bash
# Puts a database backup back (REPLACES the current data) and, if given, the private folder of the same time.
#   bash scripts/restore.sh backups/jobhunter-2026-12-30-0300.dump [backups/private-2026-12-30-0300.tgz]
# Also how the laptop's data comes to the server (import-laptop-data.sh calls it).
set -euo pipefail

DUMP="$(realpath "${1:?Give the .dump file, e.g. backups/jobhunter-2026-12-30-0300.dump}")"
PRIVATE="${2:+$(realpath "$2")}"
KIT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$KIT"

read -r -p "This REPLACES the data on this server with $DUMP. Type yes to go on: " answer
[ "$answer" = "yes" ] || { echo "Stopped, nothing changed."; exit 1; }

echo "== Backup of the current state first"
bash scripts/backup.sh || echo "   (no current data to back up)"

echo "== Stop the app, restore the database"
docker compose stop app
docker compose exec -T db pg_restore -U jobhunter -d jobhunter --clean --if-exists --no-owner --role=jobhunter < "$DUMP" \
  || echo "   pg_restore reported warnings (usually harmless: objects that did not exist yet)"

if [ -n "$PRIVATE" ]; then
  echo "== Private folder (secret.key)"
  PRIVATE_DIR="$(cd "$(dirname "$PRIVATE")" && pwd)"
  docker compose run --rm --no-deps --user 0 --entrypoint sh -v "$PRIVATE_DIR":/restore:ro app \
    -c "tar -C /home/app -xzf /restore/$(basename "$PRIVATE") && chown -R app:app /home/app/.jobhunter && chmod 700 /home/app/.jobhunter"
fi

echo "== Start the app"
docker compose up -d app
echo "Done. Watch it start:  docker compose logs -f app"
