@echo off
rem Makes a zip of Job Hunter that is safe to share: the code, the docs and the company lists, never your
rem passwords, keys, database or logs. The zip lands in your Downloads folder. Details: make-share-zip.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0make-share-zip.ps1"
pause
