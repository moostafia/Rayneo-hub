@echo off
echo Probing the glasses for settings control (READ ONLY, changes nothing)...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0glasses_report.ps1" settings_probe.sh settings_probe.txt
echo Done. Result is in settings_probe.txt
timeout /t 5 >nul
