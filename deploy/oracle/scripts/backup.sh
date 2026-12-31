#!/usr/bin/env bash
# Backs up Job Hunter: the database (pg_dump) and the private folder (secret.key: without it the saved mailbox
# passwords, the Telegram token and the 2-step secrets cannot be read). Keeps the last 14 days in backups/.
# Runs every night by cron (setup-server.sh); by hand:  bash scripts/backup.sh
# Copy the backups off the server now and then (scp, see DEPLOY-ORACLE.md): a backup on the same disk does not
# survive the loss of the machine.
set -euo pipefail

KIT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$KIT"
STAMP="$(date +%Y-%m-%d-%H%M)"
mkdir -p backups
chmod 700 backups

docker compose exec -T db pg_dump -U jobhunter -d jobhunter -F c > "backups/jobhunter-$STAMP.dump"
docker compose exec -T app tar -C /home/app -czf - .jobhunter > "backups/private-$STAMP.tgz"
chmod 600 "backups/jobhunter-$STAMP.dump" "backups/private-$STAMP.tgz"

# Keep 14 days
find backups -name 'jobhunter-*.dump' -mtime +14 -delete
find backups -name 'private-*.tgz' -mtime +14 -delete

echo "$(date '+%F %T') backup ok: backups/jobhunter-$STAMP.dump ($(du -h "backups/jobhunter-$STAMP.dump" | cut -f1))"
