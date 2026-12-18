@echo off
rem ============================================================================
rem  VX Engine - budowanie na PC (Windows)
rem  Potrzebne: Visual Studio 2022 (albo Build Tools) z "Programowanie aplikacji
rem  klasycznych w C++" oraz CMake (jest w Visual Studio), Git i internet przy
rem  pierwszym budowaniu (pobiera GLFW, Dear ImGui i edytor kodu).
rem
rem  Uruchom dwuklikiem albo z wiersza poleceń:  build_pc.bat [Debug]
rem  Wynik: folder engine\out\VXEngine\  (vxengine.exe + przykłady)
rem ============================================================================
setlocal
cd /d "%~dp0"
set CONFIG=Release
if /I "%1"=="Debug" set CONFIG=Debug

where cmake >nul 2>nul
if not errorlevel 1 goto mamcmake
rem CMake z Visual Studio, jeśli nie ma go w PATH (bez nawiasów: "(x86)" psułoby blok)
set "VSWHERE=%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe"
if not exist "%VSWHERE%" goto brakcmake
for /f "usebackq tokens=*" %%i in (`"%VSWHERE%" -latest -products * -property installationPath`) do set "VSDIR=%%i"
if defined VSDIR set "PATH=%VSDIR%\Common7\IDE\CommonExtensions\Microsoft\CMake\CMake\bin;%PATH%"
where cmake >nul 2>nul
if not errorlevel 1 goto mamcmake
:brakcmake
echo Nie znaleziono CMake. Zainstaluj Visual Studio 2022 z obsluga C++ albo CMake z cmake.org.
pause
exit /b 1

:mamcmake
echo [1/3] Konfiguracja (%CONFIG%)...
cmake -S . -B build-pc -DVXE_DESKTOP=ON -A x64
if errorlevel 1 goto blad

echo [2/3] Kompilacja...
cmake --build build-pc --config %CONFIG% --target vxengine vx --parallel
if errorlevel 1 goto blad

echo [3/3] Pakowanie do out\VXEngine...
if exist out\VXEngine rmdir /s /q out\VXEngine
mkdir out\VXEngine
copy /y build-pc\%CONFIG%\vxengine.exe out\VXEngine\ >nul
copy /y build-pc\%CONFIG%\vx.exe out\VXEngine\ >nul
xcopy /e /i /y build-pc\%CONFIG%\examples out\VXEngine\examples >nul
if exist docs\VXENGINE.md copy /y docs\VXENGINE.md out\VXEngine\ >nul
if exist ..\docs\VXENGINE.md copy /y ..\docs\VXENGINE.md out\VXEngine\ >nul

echo.
echo Gotowe: %CD%\out\VXEngine\vxengine.exe
echo   vxengine.exe                 - edytor
echo   vxengine.exe --play gra.vxp  - sama gra
echo   vxengine.exe --api gra.vxp   - API dla AI (JSON na wejsciu)
echo   vx.exe                       - sam jezyk VX: konsola
echo   vx.exe program.vx            - uruchom program w VX
if /I not "%2"=="nostart" start "" "%CD%\out\VXEngine\vxengine.exe"
exit /b 0

:blad
echo.
echo Budowanie nie powiodlo sie - szczegoly powyzej.
pause
exit /b 1
