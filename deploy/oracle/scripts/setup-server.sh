#!/usr/bin/env bash
# One time, on a new Oracle Cloud Ubuntu 24.04 machine (Arm or x86): installs Docker, opens the web ports in the
# machine's own firewall, and sets up the daily backup. Run from the kit's folder:  bash scripts/setup-server.sh
# Oracle's Ubuntu images block every port but SSH (22) in iptables, even when the VCN's security list allows 80/443:
# both must be opened (the security list in the Oracle console, see DEPLOY-ORACLE.md step 4).
set -euo pipefail

KIT="$(cd "$(dirname "$0")/.." && pwd)"
echo "== Job Hunter server setup in $KIT"

echo "== 1/4 Docker"
sudo apt-get update -y
sudo apt-get install -y docker.io docker-compose-v2 iptables-persistent
sudo systemctl enable --now docker
sudo usermod -aG docker "$USER"

echo "== 2/4 Firewall: allow HTTP (80) and HTTPS (443, TCP and UDP)"
for rule in "-p tcp --dport 80" "-p tcp --dport 443" "-p udp --dport 443"; do
  # shellcheck disable=SC2086
  if ! sudo iptables -C INPUT -m state --state NEW $rule -j ACCEPT 2>/dev/null; then
    # before Oracle's final REJECT rule
    # shellcheck disable=SC2086
    sudo iptables -I INPUT 5 -m state --state NEW $rule -j ACCEPT
  fi
done
sudo netfilter-persistent save

echo "== 3/4 Settings file"
if [ ! -f "$KIT/.env" ]; then
  cp "$KIT/.env.example" "$KIT/.env"
  chmod 600 "$KIT/.env"
  echo "   Made $KIT/.env: fill in DOMAIN and POSTGRES_PASSWORD (nano $KIT/.env)."
  echo "   A random password:  $(openssl rand -base64 24)"
fi

echo "== 4/4 Daily backup at 03:00 (keeps 14 days in $KIT/backups)"
chmod +x "$KIT"/scripts/*.sh
CRON_LINE="0 3 * * * $KIT/scripts/backup.sh >> $KIT/backups/backup.log 2>&1"
mkdir -p "$KIT/backups"
( crontab -l 2>/dev/null | grep -v "scripts/backup.sh" ; echo "$CRON_LINE" ) | crontab -

echo
echo "Done. Log out and in again (so Docker works without sudo), fill in .env, then:"
echo "   cd $KIT && docker compose up -d --build && docker compose logs -f app"
