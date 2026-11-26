@echo off
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0glasses_report.ps1" cpuidle_check.sh cpuidle_check.txt
