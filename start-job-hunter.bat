@echo off
rem Starts Job Hunter on this PC and opens the dashboard. Close this window to stop it.
cd /d "%~dp0"
title Job Hunter (close this window to stop)
if not exist target\job-hunter-0.0.1-SNAPSHOT.jar (
  echo First start: building the app, this takes a minute...
  call mvnw.cmd -q -DskipTests package
  if errorlevel 1 (
    echo Build failed. See the messages above.
    pause
    exit /b 1
  )
)
rem The database: PostgreSQL if it is installed on this PC (settings in local.yml in your private folder,
rem see README "Your passwords and keys"), otherwise built-in H2
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0start-database.ps1"
rem Exit code 1 = the database did not start: the app would stop at once without it, so it is not started
if errorlevel 1 (
  echo.
  echo Job Hunter was NOT started: its database did not start. The reason is shown above.
  echo Fix it, then double-click start-job-hunter.bat again.
  pause
  exit /b 1
)
start "" /b cmd /c "timeout /t 20 /nobreak >nul & start http://localhost:8080"
java -jar target\job-hunter-0.0.1-SNAPSHOT.jar
pause
