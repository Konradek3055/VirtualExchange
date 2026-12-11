@echo off
rem Serwer VirtualExchange: start, tunel, zapowiedzi dla graczy, kopie zapasowe (skrypty w tools\serwer).
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0tools\serwer\menu.ps1" %*
