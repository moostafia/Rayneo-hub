@echo off
echo.
echo  This WATCHES for ~110 seconds. Put the glasses on and use an app window:
echo    open Apps, tap FX, go into folders, tap things, press Back, until it misbehaves.
echo  Leave this window open until it says Done.
echo.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0glasses_report.ps1" window_watch.sh window_watch.txt
echo Done. The result is in window_watch.txt
timeout /t 8 >nul
