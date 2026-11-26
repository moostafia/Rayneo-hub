@echo off
echo Starting the floating-windows helper on the glasses (lasts until they restart)...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0glasses_report.ps1" app_windows_on.sh app_windows_on.txt
echo Done. The result is in app_windows_on.txt
timeout /t 5 >nul
