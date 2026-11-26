@echo off
echo Stopping the floating-windows helper on the glasses...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0glasses_report.ps1" app_windows_off.sh app_windows_off.txt
echo Done. The result is in app_windows_off.txt
timeout /t 5 >nul
