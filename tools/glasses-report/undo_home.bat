@echo off
echo Putting RayNeo's launcher back as the glasses' home screen...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0glasses_report.ps1" undo_home.sh undo_home.txt
echo Done. The result is in undo_home.txt
timeout /t 5 >nul
