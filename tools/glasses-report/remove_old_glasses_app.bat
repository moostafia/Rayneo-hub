@echo off
echo Removing the OLD copy of the Glasses App from the glasses (the new one stays)...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0glasses_report.ps1" remove_old_glasses_app.sh remove_old_glasses_app.txt
echo Done. The result is in remove_old_glasses_app.txt
timeout /t 5 >nul
