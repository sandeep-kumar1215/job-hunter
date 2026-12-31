# Starts the local PostgreSQL database if it is not running yet.
# start-job-hunter.bat calls this before the app. PostgreSQL is the portable install in your user folder:
#   program: %USERPROFILE%\pgsql   data: %USERPROFILE%\pgsql-data   log: %USERPROFILE%\pgsql-log.txt
# pg_ctl runs in its own hidden window, so the database keeps running when other windows close.
# Stop it with stop-database.bat. If PostgreSQL is not installed, the app simply uses its built-in H2 database.
# Exit code: 0 = the database runs (or is not needed), 1 = it did not start (start-job-hunter.bat then stops).

$pgBin  = Join-Path $env:USERPROFILE 'pgsql\bin'
$pgCtl  = Join-Path $pgBin 'pg_ctl.exe'
$pgData = Join-Path $env:USERPROFILE 'pgsql-data'
$pgLog  = Join-Path $env:USERPROFILE 'pgsql-log.txt'

if (-not (Test-Path $pgCtl)) {
    Write-Host 'PostgreSQL is not installed on this PC: Job Hunter uses its built-in H2 database.'
    exit 0
}

& $pgCtl -D $pgData status *> $null
if ($LASTEXITCODE -eq 0) {
    Write-Host 'Database already running.'
    exit 0
}

Write-Host 'Starting the database...'
$arguments = @('start', '-w', '-D', "`"$pgData`"", '-l', "`"$pgLog`"")
# WaitForExit waits for pg_ctl only (it ends once the server is ready), not for the server itself
$process = Start-Process -FilePath $pgCtl -ArgumentList $arguments -WindowStyle Hidden -PassThru
$process.WaitForExit()

& $pgCtl -D $pgData status *> $null
if ($LASTEXITCODE -eq 0) {
    Write-Host 'Database started.'
} else {
    Write-Host 'The database (PostgreSQL) did not start.'
    if (Test-Path $pgLog) {
        # The reason is nearly always in the last lines of PostgreSQL's own log, e.g. a port already in use
        Write-Host "Last lines of its log ($pgLog):"
        Get-Content $pgLog -Tail 8 | ForEach-Object { Write-Host "    $_" }
    } else {
        Write-Host "It wrote no log ($pgLog is missing): is the data folder $pgData still there?"
    }
    exit 1
}
