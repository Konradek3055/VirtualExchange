@echo off
rem Pomiar wydajności serwera na tym komputerze (osobny serwer testowy na porcie 8765 – gra może działać dalej).
rem Parametry: VirtualExchange.bat pomiar --players 10,50,100 --duration 60   (opis: --help)
chcp 65001 >nul
set PYTHONIOENCODING=utf-8
cd /d "%~dp0..\..\backend"
if not exist ".venv\Scripts\python.exe" (
    echo Brak srodowiska .venv - uruchom najpierw serwer: VirtualExchange.bat - 1
    pause
    exit /b 1
)
".venv\Scripts\python.exe" -m pip install -q -r requirements.txt -r ..\tools\loadtest\requirements.txt
".venv\Scripts\python.exe" ..\tools\loadtest\run_all.py %*
