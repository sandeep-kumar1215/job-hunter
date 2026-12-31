# Makes a zip of Job Hunter that is safe to give to someone else (a friend, a teacher, an AI tool): the source code,
# the docs, the scripts and the company lists, and nothing else. Never in it: your database (data\*.db), your logs,
# your company-lists workbook (data\research), config\local.yml, any secret.key, target\ and your private folder.
# The finished zip is then checked once more, file by file: if any name or text looks like a password or key, the zip
# is deleted and the files are named (never what was found in them), so that you can remove the secret first.
#
# Double-click make-share-zip.bat. The zip lands in your Downloads folder: job-hunter-share-<date>.zip
# (-AppFolder and -OutFolder let you choose other folders.) Exit code: 0 = zip made, 1 = refused or failed.
param(
    [string]$AppFolder = '',
    [string]$OutFolder = (Join-Path $env:USERPROFILE 'Downloads')
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

# ---------------------------------------------------------------- what goes in (everything else stays out)

$IncludedFolders = @('src', 'docs', '.mvn')
$IncludedFiles = @('pom.xml', 'mvnw', 'mvnw.cmd', 'README.md', '.gitignore', '.gitattributes',
    'config\local.example.yml', 'data\companies-seed.json', 'data\companies-feeds.json')
# ... and every .bat and .ps1 script directly in the app folder.
$TopFolder = 'job-hunter'

# ---------------------------------------------------------------- what must never be in it

# File names that hold secrets or personal data, wherever they are (* = any text)
$ForbiddenNames = @('secret.key', 'local.yml', '*.db', '*.log', '*.log.gz', '.env', '*.pem', '*.p12', '*.pfx', '*.jks')
# Folders of the app folder that hold personal data or build output
$ForbiddenFolders = @('target/', 'data/logs/', 'data/research/', '.jobhunter/')
# Secret-looking text. Each rule: what it is, and its pattern. The names of matching files are shown, never the text.
$SecretPatterns = [ordered]@{
    'a Telegram bot token'       = '\d{8,10}:[A-Za-z0-9_-]{35}'
    'a Google client secret'     = 'GOCSPX-[A-Za-z0-9_-]{20,}'
    'a Google API key'           = 'AIza[0-9A-Za-z_-]{35}'
    'a private key or certificate' = '-{5}BEGIN[ A-Z]*-{5}'
}
# A 16-letter Gmail app password as Google shows it ("abcd efgh ijkl mnop") in quotes; the two made-up samples are allowed
$AppPasswordPattern = '["''][a-z]{4} [a-z]{4} [a-z]{4} [a-z]{4}["'']'
$AppPasswordSamples = @('abcd efgh ijkl mnop', 'xxxx xxxx xxxx xxxx')
# In .yml / .yaml / .properties: a password, secret, token or key setting with a value (also in a # comment line)
$SecretSettingPattern = '^\s*#?\s*-?\s*["'']?[A-Za-z0-9_.\-]*(password|secret|token|key)["'']?\s*[:=](?<value>.*)$'
# Every text file the zip holds is read and checked: not only the settings files. A secret pasted into a guide, a
# note, a script or a data file (for example "password: Abc123" copied from local.yml into a .md for ChatGPT) must
# stop the zip just like one in application.yml. Each of these files gets the secret patterns above and the Gmail
# app-password check; the "setting with a value" check depends on the kind of file (see Find-Secrets).
$TextExtensions = @('.java', '.yml', '.yaml', '.properties', '.json', '.md', '.txt', '.html', '.js', '.css', '.bat',
    '.ps1', '.xml', '.csv')
$SettingsExtensions = @('.yml', '.yaml', '.properties')
# Code files: test code holds made-up passwords on purpose ("wrong-password-1") and real code reads passwords from
# variables, so a "password = ..." line there says nothing. Only the exact secret patterns above apply to them.
$CodeExtensions = @('.java', '.js', '.html', '.css')
# In the other text files (docs, notes, scripts, .json, .xml, .csv): a password or secret pasted as a setting line,
# such as "password: Abc123", "set PGPASSWORD=Abc123" or "$env:DB_PASSWORD = 'Abc123'". Not "token" or "key": the
# company feeds name their public job-board tokens that way.
$PastedSecretPattern = '^\s*(#\s*)?(-\s*)?(set\s+|\$env:|\$)?["'']?[A-Za-z0-9_.\-]*(password|passwd|secret)["'']?\s*[:=](?<value>.*)$'
# A pasted value counts when it is one word that looks like a real secret: at least 4 characters, no spaces, not a
# variable ($x, %X%, ${x}) and not a placeholder such as "GOCSPX-..." or "<your password>"
$PastedValueLooksReal = '^[^\s$%{(<\[@"'']{4,}$'
# This script itself names the patterns, so the pasted-secret check leaves it out (the exact patterns still apply)
$ThisScript = 'make-share-zip.ps1'
# Binary files: their names are checked, their contents not
$BinaryExtensions = @('.xlsx', '.jar', '.png', '.jpg', '.jpeg', '.gif', '.ico', '.zip', '.gz', '.woff', '.woff2', '.ttf', '.pdf', '.class')

# ---------------------------------------------------------------- collecting and zipping

function Get-ShareFiles([string]$root) {
    $found = New-Object System.Collections.Generic.List[System.IO.FileInfo]
    foreach ($folder in $IncludedFolders) {
        $path = Join-Path $root $folder
        if (Test-Path -LiteralPath $path -PathType Container) {
            Get-ChildItem -LiteralPath $path -Recurse -File -Force | ForEach-Object { $found.Add($_) }
        }
    }
    foreach ($file in $IncludedFiles) {
        $path = Join-Path $root $file
        if (Test-Path -LiteralPath $path -PathType Leaf) { $found.Add((Get-Item -LiteralPath $path -Force)) }
    }
    Get-ChildItem -LiteralPath $root -File -Force | Where-Object { $_.Extension -in @('.bat', '.ps1') } | ForEach-Object { $found.Add($_) }
    return $found
}

# The path inside the app folder with / between folders, e.g. src/main/java/...
function Get-RelativeName([string]$root, [System.IO.FileInfo]$file) {
    return $file.FullName.Substring($root.Length).TrimStart('\', '/').Replace('\', '/')
}

function New-ShareZip([string]$root, [string]$zipPath) {
    $files = Get-ShareFiles $root
    $zip = [System.IO.Compression.ZipFile]::Open($zipPath, [System.IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($file in $files) {
            $name = $TopFolder + '/' + (Get-RelativeName $root $file)
            [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $file.FullName, $name,
                [System.IO.Compression.CompressionLevel]::Optimal)
        }
    } finally {
        $zip.Dispose()
    }
    return $files.Count
}

# ---------------------------------------------------------------- checking the finished zip

function Test-ForbiddenName([string]$name) {
    $inside = $name.Substring($TopFolder.Length + 1)
    foreach ($folder in $ForbiddenFolders) {
        if ($inside.StartsWith($folder, [System.StringComparison]::OrdinalIgnoreCase)) { return "inside $folder" }
    }
    $fileName = [System.IO.Path]::GetFileName($name)
    foreach ($pattern in $ForbiddenNames) {
        if ($fileName -like $pattern) { return "a file called $pattern" }
    }
    return $null
}

function Read-Entry([System.IO.Compression.ZipArchiveEntry]$entry) {
    $reader = New-Object System.IO.StreamReader($entry.Open(), [System.Text.Encoding]::UTF8)
    try { return $reader.ReadToEnd() } finally { $reader.Dispose() }
}

# What looks like a secret in this text (rule names only), or nothing
function Find-Secrets([string]$name, [string]$text) {
    $found = New-Object System.Collections.Generic.List[string]
    foreach ($rule in $SecretPatterns.Keys) {
        if ($text -cmatch $SecretPatterns[$rule]) { $found.Add($rule) }
    }
    foreach ($match in [regex]::Matches($text, $AppPasswordPattern)) {
        $inner = $match.Value.Substring(1, $match.Value.Length - 2)
        if ($inner -notin $AppPasswordSamples) { $found.Add('a Gmail app password'); break }
    }
    $extension = [System.IO.Path]::GetExtension($name).ToLowerInvariant()
    if ($extension -in $SettingsExtensions) {
        foreach ($line in ($text -split "`r?`n")) {
            if (Test-SecretSetting $line) { $found.Add('a password or key setting with a value'); break }
        }
    } elseif ($extension -in $TextExtensions -and $extension -notin $CodeExtensions -and
              [System.IO.Path]::GetFileName($name) -ne $ThisScript) {
        foreach ($line in ($text -split "`r?`n")) {
            if (Test-PastedSecret $line) { $found.Add('a password or secret pasted as a setting'); break }
        }
    }
    return $found
}

# A line such as password: Abc123 or set PGPASSWORD=Abc123 in a doc, note, script or data file (see $PastedSecretPattern)
function Test-PastedSecret([string]$line) {
    $m = [regex]::Match($line, $PastedSecretPattern, [System.Text.RegularExpressions.RegexOptions]::IgnoreCase)
    if (-not $m.Success) { return $false }
    $value = $m.Groups['value'].Value.Trim().TrimEnd(',', ';')
    if ($value.Length -ge 2 -and $value[0] -eq $value[-1] -and $value[0] -in @('"', "'")) {
        $value = $value.Substring(1, $value.Length - 2)
    }
    return ($value -match $PastedValueLooksReal) -and ($value -notmatch '\.\.\.')
}

# A setting such as password: "abc" (an empty value, "" and ${PLACEHOLDER} are fine), or a value with password= in it
function Test-SecretSetting([string]$line) {
    if ($line -match 'password=[^&\s"'']') { return $true }
    $m = [regex]::Match($line, $SecretSettingPattern, [System.Text.RegularExpressions.RegexOptions]::IgnoreCase)
    if (-not $m.Success) { return $false }
    $value = $m.Groups['value'].Value.Trim()
    $comment = $value.IndexOf(' #')
    if ($value.StartsWith('#')) { $value = '' }
    elseif ($comment -ge 0) { $value = $value.Substring(0, $comment) }
    $value = $value.Replace('"', '').Replace("'", '').Trim()
    return ($value -ne '') -and (-not $value.StartsWith('${'))
}

function Test-ShareZip([string]$zipPath) {
    $problems = New-Object System.Collections.Generic.List[string]
    $zip = [System.IO.Compression.ZipFile]::OpenRead($zipPath)
    try {
        foreach ($entry in $zip.Entries) {
            $why = Test-ForbiddenName $entry.FullName
            if ($why) { $problems.Add("$($entry.FullName): $why"); continue }
            # Every other file is read as text: the listed text files and anything else that is not a known binary
            if ([System.IO.Path]::GetExtension($entry.FullName).ToLowerInvariant() -in $BinaryExtensions) { continue }
            foreach ($secret in (Find-Secrets $entry.FullName (Read-Entry $entry))) {
                $problems.Add("$($entry.FullName): looks like it contains $secret")
            }
        }
    } finally {
        $zip.Dispose()
    }
    return $problems
}

# ---------------------------------------------------------------- the steps

try {
    if (-not $AppFolder) { $AppFolder = $PSScriptRoot }
    $root = [System.IO.Path]::GetFullPath($AppFolder).TrimEnd('\', '/')
    if (-not (Test-Path -LiteralPath (Join-Path $root 'pom.xml'))) { throw "$root is not the Job Hunter folder (no pom.xml in it)" }
    New-Item -ItemType Directory -Force -Path $OutFolder | Out-Null
    $zipPath = Join-Path ([System.IO.Path]::GetFullPath($OutFolder)) ('job-hunter-share-{0}.zip' -f (Get-Date -Format 'yyyy-MM-dd'))
    if (Test-Path -LiteralPath $zipPath) { Remove-Item -LiteralPath $zipPath -Force }

    Write-Host "Making $zipPath ..."
    $count = New-ShareZip $root $zipPath
    $problems = @(Test-ShareZip $zipPath)
    if ($problems.Count -gt 0) {
        Remove-Item -LiteralPath $zipPath -Force
        Write-Host ''
        Write-Host 'NOT SHARED: the zip was deleted, because these files look like they hold a secret:'
        foreach ($problem in $problems) { Write-Host "  - $problem" }
        Write-Host ''
        Write-Host 'Remove the secret from those files (keep passwords and keys in your private folder, see README:'
        Write-Host '"Your passwords and keys"), then run make-share-zip.bat again.'
        exit 1
    }
    $size = [math]::Round((Get-Item -LiteralPath $zipPath).Length / 1MB, 1)
    Write-Host "Done: $count files, $size MB, checked: no passwords, keys, database or logs in it."
    Write-Host "Share this file: $zipPath"
    exit 0
} catch {
    Write-Host "The zip was not made: $($_.Exception.Message)"
    if ($zipPath -and (Test-Path -LiteralPath $zipPath)) { Remove-Item -LiteralPath $zipPath -Force }
    exit 1
}
