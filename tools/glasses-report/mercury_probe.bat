@echo off
echo Looking at RayNeo's launcher on the glasses (read-only)...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0glasses_report.ps1" mercury_probe.sh mercury_probe.txt
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0mercury_pull.ps1"
echo Done. The result is in mercury_probe.txt and the mercury folder
timeout /t 8 >nul
