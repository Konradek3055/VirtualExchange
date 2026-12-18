@echo off
rem Silnik gier Vexa (jezyk VX + VX Engine) z folderu engine - budowanie na PC.
rem Wynik: engine\out\VXEngine\vxengine.exe (edytor) i vx.exe (sam jezyk).
rem   build_engine.bat            - Release i uruchomienie edytora
rem   build_engine.bat Debug      - wersja do debugowania
call "%~dp0engine\build_pc.bat" %*
