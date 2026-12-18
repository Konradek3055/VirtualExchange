@echo off
rem Vexa (język VX + VX Engine) – budowanie na Windows jednym kliknięciem.
rem Wynik: out\VXEngine\vxengine.exe (edytor, gra, API dla AI) i out\VXEngine\vx.exe (sam język).
rem   build.bat           – Release, potem uruchamia edytor
rem   build.bat Debug     – wersja do debugowania
rem   build.bat Release nostart – bez uruchamiania
call "%~dp0build_pc.bat" %*
