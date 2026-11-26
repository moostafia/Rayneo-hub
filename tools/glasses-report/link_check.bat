@echo off
echo Checking why the glasses and phone can't connect (both must be plugged in)...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0link_check.ps1"
echo Done. The result is in link_check.txt
timeout /t 8 >nul
