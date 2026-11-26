@echo off
echo Asking RayNeo's launcher two questions (read-only)...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0glasses_report.ps1" mercury_paired.sh mercury_paired.txt
echo Done. The result is in mercury_paired.txt
timeout /t 5 >nul
