@echo off
echo Taking the settings permissions back from the Glasses App...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0glasses_report.ps1" settings_permission_undo.sh settings_permission_undo.txt
echo Done. The result is in settings_permission_undo.txt
timeout /t 5 >nul
