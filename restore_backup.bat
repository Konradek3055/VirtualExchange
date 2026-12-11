@echo off
powershell -ExecutionPolicy Bypass -File "%~dp0restore_backup.ps1" %*
pause
