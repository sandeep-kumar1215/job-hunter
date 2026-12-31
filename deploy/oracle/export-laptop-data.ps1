# Exports the laptop's Job Hunter for the move to the server: the database (pg_dump) and secret.key (it decrypts the
# saved mailbox passwords, the Telegram token and the 2-step secrets). Run on the laptop, with PostgreSQL running:
#   powershell -ExecutionPolicy Bypass -File deploy\oracle\export-laptop-data.ps1
# Result: Downloads\JobHunter-laptop-data-<date>\ with jobhunter.dump and secret.key.
# PRIVATE: it holds every account, contact and secret. Copy it only to your own server (scp), never to a chat or a
# shared drive, and delete it from Downloads after the move.
$ErrorActionPreference = 'Stop'

$private = Join-Path ([Environment]::GetFolderPath('UserProfile')) '.jobhunter'
$config = Join-Path $private 'local.yml'
$key = Join-Path $private 'secret.key'
$pgDump = Join-Path ([Environment]::GetFolderPath('UserProfile')) 'pgsql\bin\pg_dump.exe'
foreach ($needed in $config, $key, $pgDump) { if (-not (Test-Path $needed)) { throw "Missing: $needed" } }

# The database password from local.yml (spring.datasource.password), never printed
$line = Get-Content $config | Where-Object { $_ -match '^\s+password:' } | Select-Object -First 1
if (-not $line) { throw "No database password in $config" }
$env:PGPASSWORD = (($line -replace '^\s*password:\s*', '').Trim().Trim('"').Trim("'"))

$stamp = Get-Date -Format 'yyyy-MM-dd-HHmm'
$out = Join-Path ([Environment]::GetFolderPath('UserProfile')) "Downloads\JobHunter-laptop-data-$stamp"
New-Item -ItemType Directory -Force $out | Out-Null
try {
    & $pgDump -w -h localhost -U jobhunter -d jobhunter -F c -f (Join-Path $out 'jobhunter.dump')
    if ($LASTEXITCODE -ne 0) { throw "pg_dump failed (is PostgreSQL running? start-job-hunter.bat starts it)" }
} finally {
    Remove-Item Env:\PGPASSWORD -ErrorAction SilentlyContinue
}
Copy-Item $key (Join-Path $out 'secret.key')
Set-Content -Path (Join-Path $out 'READ-ME-PRIVATE.txt') -Encoding utf8 -Value @(
    'PRIVATE: every account, contact and secret of Job Hunter is in this folder.',
    'Copy it only to your own server (DEPLOY-ORACLE.md step 9), then delete it here.')
$size = [math]::Round((Get-Item (Join-Path $out 'jobhunter.dump')).Length / 1MB, 1)
Write-Host "Exported to $out (database $size MB + secret.key). PRIVATE: see READ-ME-PRIVATE.txt"
