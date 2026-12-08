@echo off
setlocal
rem VS Music — update from Mochy Music and install on the phone.
rem Double-click this file, or run:  vs-sync.cmd -Check
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0vs-sync.ps1" %*
echo.
pause
