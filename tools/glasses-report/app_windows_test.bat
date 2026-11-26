@echo off
echo.
echo  This listens for 75 seconds. Put the glasses on NOW and:
echo    open Apps, tap FX, go into a folder, tap something.
echo  Leave this window open until it says Done.
echo.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0glasses_report.ps1" app_windows_test.sh app_windows_test.txt
echo Done. The result is in app_windows_test.txt
timeout /t 8 >nul
