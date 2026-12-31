# Job Hunter on Oracle Cloud (Always Free): step by step

**Written:** 2026-12-29.

**What you end up with:** Job Hunter on the internet at `https://<your name>` with a free HTTPS certificate,
PostgreSQL, a daily backup, and the same app as on the laptop.

**Cost:** nothing, when everything stays inside Oracle's **Always Free** limits (step 2 picks only Always Free
things). Oracle asks for a card at sign-up to check who you are.

**Time:** about 1–2 hours the first time.

**Not tested on this laptop:** Docker cannot run here. The kit uses only standard, widely used pieces, but read the
output of each step, and see "When something goes wrong" at the end.

**How it fits together:**

```
internet ──► Caddy (ports 80/443, HTTPS certificate) ──► Job Hunter (app, port 8080 inside) ──► PostgreSQL
             all three run in Docker on one Oracle Cloud machine; only Caddy is reachable from outside
```

**The kit's files** (`deploy\oracle\` in the project; `make-package.ps1` copies them with the app):

| File | What it is |
|---|---|
| `Dockerfile` | the app's container (Java 21 + `job-hunter.jar`) |
| `docker-compose.yml` | the three containers and their data volumes |
| `Caddyfile` | HTTPS and forwarding to the app |
| `.env.example` | the settings to fill in, becomes `.env` on the server (secret) |
| `scripts/setup-server.sh` | one time: Docker, firewall, daily backup |
| `scripts/backup.sh`, `restore.sh` | backups (database + `secret.key`) and putting one back |
| `scripts/update.sh` | putting a new version live |
| `scripts/import-laptop-data.sh` | moving the laptop's data to the server |
| `make-package.ps1`, `export-laptop-data.ps1` | run on the laptop (Windows) |

---

## 0. Before going public (do these first)

The app becomes reachable by anyone. On the laptop it was reachable only by you.

1. **Change the secrets that were ever shared:**
   - make a new Telegram bot token (@BotFather → /revoke);
   - make a new Gmail app password (Google Account → Security → App passwords) and enter it in Admin → Sources;
   - the server gets its own new database password (step 7).
2. **Switch off Remotive and Arbeitnow** in Admin → Sources: their terms do not allow this kind of public use.
3. **Sign-up mode:** keep "Admin approval" (Admin → Settings) until you are sure.
4. **Privacy:** the Privacy and Terms pages must name you as the contact. Give a grievance contact in Admin →
   Settings → Contact details (India's DPDP Act).
5. **The admin's 2-step verification** stays on (it is required).

## 1. Make the Oracle Cloud account

1. Open https://www.oracle.com/cloud/free/ → **Start for free**.
2. Choose a **home region** close to your users: India West (Mumbai) or India South (Hyderabad). **You cannot change
   it later.**
3. Verify the e-mail, the phone and the card. Always Free resources are not charged.

## 2. Make the machine (Compute instance)

1. Console → ☰ → **Compute → Instances → Create instance**.
2. **Name:** `jobhunter`.
3. **Image:** click *Change image* → **Canonical Ubuntu 24.04** (pick the *aarch64* build if asked).
4. **Shape:** *Change shape* → **Ampere** → **VM.Standard.A1.Flex**, **2 OCPUs and 12 GB memory**. The Always Free
   allowance is up to 4 OCPUs and 24 GB in all.
   - "Out of capacity": try another *availability domain*, or try again later. This is common for free Arm machines.
5. **Networking:** keep "Create new virtual cloud network" and **Assign a public IPv4 address**.
6. **SSH keys:** make a key on the laptop first (PowerShell):
   ```
   ssh-keygen -t ed25519 -f $HOME\.ssh\oracle-jobhunter
   ```
   (Enter twice for no passphrase, or set one.) Then choose **Upload public key files** and pick
   `C:\Users\<you>\.ssh\oracle-jobhunter.pub`.
   - The file without `.pub` is your private key: never share it.
7. **Boot volume:** keep the default. Up to 200 GB in all is Always Free.
8. **Create**. When it shows *Running*, copy its **Public IP address** (e.g. `140.238.x.x`).

## 3. Log in to the machine

From the laptop (PowerShell):
```
ssh -i $HOME\.ssh\oracle-jobhunter ubuntu@<public IP>
```
Answer `yes` the first time. You now type commands on the server.

## 4. Open the web ports in Oracle's network (security list)

1. Console → the instance → **Primary VNIC → Subnet** → **Security Lists** → the *Default Security List*.
2. **Add Ingress Rules**, two rules:
   - Source CIDR `0.0.0.0/0`, IP Protocol **TCP**, Destination port **80**;
   - Source CIDR `0.0.0.0/0`, IP Protocol **TCP**, Destination port **443**.
3. Keep the existing rule for port 22 (SSH).

The machine's own firewall is opened by `setup-server.sh` in step 7.

## 5. Give it a name (domain)

HTTPS needs a name, not only an IP address. Choose one:

- **Free:** https://www.duckdns.org
  1. Sign in and pick a sub-domain, e.g. `jobhunter-yourname`.
  2. Put the server's **public IP** in *current ip* → **update ip**.
  3. Your name is then `jobhunter-yourname.duckdns.org`.
- **Your own domain:** at your domain seller add an **A record**, e.g. `jobs.yourdomain.in` → the public IP.

Check it from the laptop: `nslookup jobhunter-yourname.duckdns.org` must show the server's IP.

## 6. Make the package on the laptop and copy it to the server

On the laptop (PowerShell, in the app folder):

1. Build the current version if needed (`.\mvnw.cmd -q package -DskipTests`).
2. Make the package:
   ```
   powershell -ExecutionPolicy Bypass -File deploy\oracle\make-package.ps1
   ```
3. Copy the folder to the server (it takes a minute: the app is about 70 MB):
   ```
   scp -i $HOME\.ssh\oracle-jobhunter -r $HOME\Downloads\JobHunter-oracle-<date> ubuntu@<public IP>:~/jobhunter
   ```

## 7. Set up the server (one time)

On the server (ssh):
```
cd ~/jobhunter
bash scripts/setup-server.sh
```
It installs Docker, opens ports 80/443 in the machine's firewall, makes `.env`, and plans the nightly backup.

Then **log out (`exit`) and log in again** (step 3), so Docker works without `sudo`.

Fill in the settings:
```
cd ~/jobhunter
nano .env
```
- `DOMAIN=` your name from step 5, without `https://` (e.g. `jobhunter-yourname.duckdns.org`).
- `POSTGRES_PASSWORD=` the random password that setup-server.sh printed (or make one: `openssl rand -base64 24`).
- Optional: the free Jooble / Careerjet / Adzuna keys (docs/USER-GUIDE.md, "Set up the optional sources").

Save with Ctrl+O, Enter, then leave with Ctrl+X.

## 8. Start it

```
docker compose up -d --build
docker compose logs -f app
```
The first start downloads the images (a few minutes). Wait for `Started JobHunterApplication`.

Ctrl+C stops *watching*, not the app.

Then choose **A** (start fresh) or **B** (bring the laptop's data). Not both.

### A. Start fresh: create the admin with the setup code

1. In the log you see:
   ```
   FIRST START: no admin yet. Open /setup and enter the setup code ABCD-EFGH-JKMN-PQRS ...
   ```
   (Or later: `docker compose logs app | grep "FIRST START"`.)
2. Open `https://<your name>/setup`. The first visit may take up to a minute while Caddy gets the certificate.
3. Enter the setup code, a username and a password (12+ characters), then set up 2-step verification.
4. **Why the code:** on a server, whoever opens /setup first would become admin. Only you can read the server's
   log, so only you have the code.

## 9. B. Or: bring the laptop's data (all accounts, jobs, companies, settings)

1. On the laptop, with Job Hunter's database running:
   ```
   powershell -ExecutionPolicy Bypass -File deploy\oracle\export-laptop-data.ps1
   scp -i $HOME\.ssh\oracle-jobhunter -r $HOME\Downloads\JobHunter-laptop-data-<date> ubuntu@<public IP>:~/jobhunter/laptop-data
   ```
2. On the server:
   ```
   cd ~/jobhunter
   bash scripts/import-laptop-data.sh laptop-data/jobhunter.dump laptop-data/secret.key
   ```
   Type `yes` when asked.
3. Then delete the copies, which hold every secret:
   - on the server: `rm -rf ~/jobhunter/laptop-data`;
   - on the laptop: delete the `JobHunter-laptop-data-<date>` folder in Downloads.
4. Sign in at `https://<your name>/login` with your laptop admin account and its 2-step code.

## 10. After the start

- **Admin → Sources:** Remotive and Arbeitnow off (step 0); look at the other sources' counts after the first refresh.
- **Admin → Overview → Health:** after the first refresh it should be green or amber.
- **Admin → Settings:** sign-up mode, contact details, site texts.
- **Test like a visitor** in a private browser window: sign up, get approved, search "intern", save a search.

## 11. Backups

- **Every night at 03:00:** `scripts/backup.sh` writes `backups/jobhunter-<date>.dump` (the database) and
  `backups/private-<date>.tgz` (secret.key). It keeps 14 days.
- **By hand:** `bash scripts/backup.sh`.
- **Copy them off the server now and then** (a backup on the same machine does not survive the loss of the machine).
  On the laptop:
  ```
  scp -i $HOME\.ssh\oracle-jobhunter -r ubuntu@<public IP>:~/jobhunter/backups $HOME\job-hunter-backups\server
  ```
- **Put a backup back:** `bash scripts/restore.sh backups/jobhunter-<date>.dump backups/private-<date>.tgz`.

## 12. Updates (a new version of the app)

1. On the laptop: build the app (`.\mvnw.cmd -q package -DskipTests`), then copy just the jar:
   ```
   scp -i $HOME\.ssh\oracle-jobhunter target\job-hunter-0.0.1-SNAPSHOT.jar ubuntu@<public IP>:~/jobhunter/job-hunter.jar
   ```
2. On the server: `cd ~/jobhunter && bash scripts/update.sh`. It makes a backup first. The site is down for about
   30 seconds.

## 13. Everyday commands (on the server, in ~/jobhunter)

| What | Command |
|---|---|
| Is it running? | `docker compose ps` |
| App log, live | `docker compose logs -f app` (Ctrl+C to stop watching) |
| Last 200 lines | `docker compose logs --tail 200 app` |
| Restart the app | `docker compose restart app` |
| Stop everything | `docker compose down` (data stays) |
| Start everything | `docker compose up -d` |
| Disk space | `df -h` and `docker system df` |
| Machine updates | `sudo apt update && sudo apt upgrade -y`, then `sudo reboot` now and then (the app starts again by itself) |

**Never** run `docker compose down -v`: `-v` deletes the database volume.

## 14. Oracle's rules to know

- **Idle machines:** Oracle may reclaim Always Free machines that stay almost idle (very low CPU, network and memory
  use) for 7 days. A site that people use, plus the 4-hourly refresh, normally keeps it busy enough. To be safe you
  can upgrade the account to *Pay As You Go*: Always Free resources stay free and are then never reclaimed. Check
  Oracle's current rules on their Always Free page.
- **Limits:** up to 4 Arm OCPUs and 24 GB memory, 200 GB of disk, and 10 TB of outbound traffic a month, more than
  Job Hunter needs.

## 15. When something goes wrong

| Symptom | Likely cause | What to do |
|---|---|---|
| The site does not open at all | Port 80/443 not open, or the name does not point at the server | Step 4 (security list) and `sudo iptables -L INPUT -n` (80 and 443 ACCEPT, before REJECT); `nslookup <your name>` shows the public IP |
| Browser says the certificate is wrong or missing | Caddy could not get one: DNS not ready, or port 80 closed | `docker compose logs caddy`; fix DNS/ports, then `docker compose restart caddy` |
| Page says "Open the dashboard at http://localhost:8080" | `DOMAIN` in `.env` is not the name you typed in the browser | Correct `.env`, then `docker compose up -d` |
| `/setup` says "The setup code is wrong" | Typo, or an older code | `docker compose logs app \| grep "FIRST START"`: the newest line is the code |
| The app restarts again and again | Wrong database password, or the database not ready | `docker compose logs app \| tail -50`; `POSTGRES_PASSWORD` must not change after the first start (the database keeps the first one) |
| Saved mailbox / Telegram stop working after the move | The laptop's `secret.key` did not come along | Run step 9 again with `secret.key`, or enter those secrets again in Admin → Sources |
| Disk almost full | Old images and logs | `docker image prune -f`; backups older than 14 days are deleted by themselves |

When asking ChatGPT for help, show the command and the last 30 lines of `docker compose logs app`. Check first that
no password or key is in them.
