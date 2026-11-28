@echo off
rem Double-click launcher for provision_key.ps1 -- runs it with just
rem enough execution-policy bypass for this one script (not a global
rem policy change) and keeps the window open afterward so the result is
rem visible instead of flashing shut.
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0provision_key.ps1"
echo.
pause
