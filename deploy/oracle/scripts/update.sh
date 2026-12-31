#!/usr/bin/env bash
# Puts a new version of Job Hunter live. First copy the new job-hunter.jar from the laptop into this folder
# (DEPLOY-ORACLE.md, "Updates"), then:  bash scripts/update.sh
# The data stays (it is in the volumes); a backup is made first.
set -euo pipefail

KIT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$KIT"
[ -f job-hunter.jar ] || { echo "job-hunter.jar is missing in $KIT"; exit 1; }

bash scripts/backup.sh
docker compose build app
docker compose up -d app
echo "Updated. Watch it start:  docker compose logs -f app   (Ctrl+C stops watching, not the app)"
