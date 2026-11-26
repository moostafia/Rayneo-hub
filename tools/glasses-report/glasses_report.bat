@echo off
echo Reading info from the RayNeo glasses (read only)...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0glasses_report.ps1"
echo.
echo Done. Results saved to glasses_report.txt in this folder.
timeout /t 5 >nul
