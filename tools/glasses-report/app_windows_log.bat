@echo off
echo Reading what happened to the last app window on the glasses...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0glasses_report.ps1" app_windows_log.sh app_windows_log.txt
echo Done. The result is in app_windows_log.txt
timeout /t 5 >nul
