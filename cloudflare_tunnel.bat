@echo off
powershell -ExecutionPolicy Bypass -File "%~dp0cloudflare_tunnel.ps1" %*
pause
