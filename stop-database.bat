@echo off
rem Stops the local PostgreSQL database that start-job-hunter.bat started (safe: it finishes writing first).
"%USERPROFILE%\pgsql\bin\pg_ctl.exe" -D "%USERPROFILE%\pgsql-data" stop -m fast
pause
