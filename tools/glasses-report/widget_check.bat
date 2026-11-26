@echo off
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0glasses_report.ps1" widget_check.sh widget_check.txt
