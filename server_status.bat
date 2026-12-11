@echo off
powershell -ExecutionPolicy Bypass -File "%~dp0server_status.ps1" %*
pause
