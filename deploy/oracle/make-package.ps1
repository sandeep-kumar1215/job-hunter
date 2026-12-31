# Makes the folder (and zip) to copy to the Oracle Cloud server: the built app (job-hunter.jar) and this kit.
# No secrets go in: no .env, no local.yml, no secret.key, no data. Run on the laptop after building the app:
#   powershell -ExecutionPolicy Bypass -File deploy\oracle\make-package.ps1
# Result: Downloads\JobHunter-oracle-<date>\ and Downloads\JobHunter-oracle-<date>.zip
$ErrorActionPreference = 'Stop'

$kit = $PSScriptRoot
$root = (Resolve-Path (Join-Path $kit '..\..')).Path
$jar = Join-Path $root 'target\job-hunter-0.0.1-SNAPSHOT.jar'
if (-not (Test-Path $jar)) { throw "The app is not built yet: $jar is missing. Build it first: .\mvnw.cmd -q package -DskipTests" }

$stamp = Get-Date -Format 'yyyy-MM-dd'
$out = Join-Path ([Environment]::GetFolderPath('UserProfile')) "Downloads\JobHunter-oracle-$stamp"
if (Test-Path $out) { Remove-Item -Recurse -Force $out }
New-Item -ItemType Directory -Force (Join-Path $out 'scripts') | Out-Null

Copy-Item $jar (Join-Path $out 'job-hunter.jar')
foreach ($file in 'Dockerfile', 'docker-compose.yml', 'Caddyfile', '.env.example', 'DEPLOY-ORACLE.md') {
    Copy-Item (Join-Path $kit $file) (Join-Path $out $file)
}
Copy-Item (Join-Path $kit 'scripts\*.sh') (Join-Path $out 'scripts')

# Linux needs plain LF line endings in the scripts and settings files
foreach ($file in Get-ChildItem $out -Recurse -File | Where-Object { $_.Extension -in '.sh', '.yml', '.example', '' -or $_.Name -eq 'Caddyfile' -or $_.Name -eq 'Dockerfile' }) {
    $text = [IO.File]::ReadAllText($file.FullName) -replace "`r`n", "`n"
    [IO.File]::WriteAllText($file.FullName, $text, (New-Object Text.UTF8Encoding $false))
}

# Never a secret in the package
$forbidden = Get-ChildItem $out -Recurse -File | Where-Object { $_.Name -in '.env', 'local.yml', 'secret.key' -or $_.Extension -in '.dump', '.mv.db' }
if ($forbidden) { throw "Refused: secret files in the package: $($forbidden.Name -join ', ')" }

$zip = "$out.zip"
if (Test-Path $zip) { Remove-Item -Force $zip }
Compress-Archive -Path (Join-Path $out '*') -DestinationPath $zip
Write-Host "Package ready:"
Write-Host "  folder: $out"
Write-Host "  zip:    $zip  ($([math]::Round((Get-Item $zip).Length / 1MB, 1)) MB)"
Write-Host "Next: DEPLOY-ORACLE.md step 6 (copy it to the server)."
