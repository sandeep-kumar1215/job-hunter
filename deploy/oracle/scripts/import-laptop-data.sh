#!/usr/bin/env bash
# Moves the laptop's Job Hunter to the server: its database and its secret.key (made on the laptop by
# deploy\oracle\export-laptop-data.ps1, copied here with scp). Run once, after the first "docker compose up -d".
#   bash scripts/import-laptop-data.sh laptop-data/jobhunter.dump laptop-data/secret.key
# Every account, job, company, setting and saved secret comes along; the laptop keeps its own copy.
set -euo pipefail

DUMP="${1:?Give the laptop dump, e.g. laptop-data/jobhunter.dump}"
KEY="${2:?Give the laptop secret.key, e.g. laptop-data/secret.key}"
KIT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$KIT"

# The private folder as backup.sh writes it: .jobhunter/secret.key
WORK="$(mktemp -d)"
mkdir -p "$WORK/.jobhunter"
cp "$KEY" "$WORK/.jobhunter/secret.key"
mkdir -p backups
tar -C "$WORK" -czf backups/laptop-private.tgz .jobhunter
rm -rf "$WORK"
chmod 600 backups/laptop-private.tgz

bash scripts/restore.sh "$DUMP" backups/laptop-private.tgz
