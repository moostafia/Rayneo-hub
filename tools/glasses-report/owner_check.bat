@echo off
echo Checking the glasses for Device Owner (read only)...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0glasses_report.ps1" owner_check.sh owner_check.txt
echo Done.
timeout /t 3 >nul
