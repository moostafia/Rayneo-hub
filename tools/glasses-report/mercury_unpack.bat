@echo off
echo Unpacking the launcher's code on this PC...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0mercury_unpack.ps1"
echo Done.
timeout /t 8 >nul
