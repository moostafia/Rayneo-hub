@echo off
echo Making the Glasses App the glasses' home screen (RayNeo's launcher stays installed)...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0glasses_report.ps1" make_home.sh make_home.txt
echo Done. The result is in make_home.txt
timeout /t 5 >nul
