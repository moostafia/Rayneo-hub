@echo off
echo Allowing the Glasses App to change the glasses' settings (brightness, sleep, animations)...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0glasses_report.ps1" settings_permission.sh settings_permission.txt
echo Done. The result is in settings_permission.txt
timeout /t 5 >nul
