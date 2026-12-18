@echo off
rem ============================================================================
rem  Vexa (VX language + VX Engine) - build on Windows
rem  Needs: Visual Studio 2022 or 2026 (or Build Tools) with "Desktop development
rem  with C++" (includes CMake), Git, and internet on the first build
rem  (downloads GLFW, Dear ImGui and the code editor).
rem
rem  Double-click or run:  build_pc.bat [Debug]
rem  Output: out\VXEngine\  (vxengine.exe, vx.exe, examples)
rem ============================================================================
setlocal
cd /d "%~dp0"
set CONFIG=Release
if /I "%1"=="Debug" set CONFIG=Debug

where cmake >nul 2>nul
if not errorlevel 1 goto mamcmake
rem CMake from Visual Studio when it is not on PATH (no parentheses: "(x86)" would break the block)
set "VSWHERE=%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe"
if not exist "%VSWHERE%" goto brakcmake
for /f "usebackq tokens=*" %%i in (`"%VSWHERE%" -latest -products * -property installationPath`) do set "VSDIR=%%i"
if defined VSDIR set "PATH=%VSDIR%\Common7\IDE\CommonExtensions\Microsoft\CMake\CMake\bin;%PATH%"
where cmake >nul 2>nul
if not errorlevel 1 goto mamcmake
:brakcmake
echo CMake not found. Install Visual Studio 2022/2026 with C++ or CMake from cmake.org.
pause
exit /b 1

:mamcmake
echo [1/3] Configure (%CONFIG%)...
cmake -S . -B build-pc -DVXE_DESKTOP=ON -A x64
if errorlevel 1 goto blad

echo [2/3] Compile...
cmake --build build-pc --config %CONFIG% --target vxengine vx --parallel
if errorlevel 1 goto blad

echo [3/3] Package to out\VXEngine...
if exist out\VXEngine rmdir /s /q out\VXEngine
mkdir out\VXEngine
copy /y build-pc\%CONFIG%\vxengine.exe out\VXEngine\ >nul
copy /y build-pc\%CONFIG%\vx.exe out\VXEngine\ >nul
xcopy /e /i /y build-pc\%CONFIG%\examples out\VXEngine\examples >nul
if exist docs\VXENGINE.md copy /y docs\VXENGINE.md out\VXEngine\ >nul
if exist ..\docs\VXENGINE.md copy /y ..\docs\VXENGINE.md out\VXEngine\ >nul

echo.
echo Done: %CD%\out\VXEngine\vxengine.exe
echo   vxengine.exe                 - editor
echo   vxengine.exe --play game.vxp - run a game
echo   vxengine.exe --api game.vxp  - JSON API for AI tools
echo   vx.exe                       - VX language console
echo   vx.exe program.vx            - run a VX program
if /I not "%2"=="nostart" start "" "%CD%\out\VXEngine\vxengine.exe"
exit /b 0

:blad
echo.
echo Build failed - details above.
pause
exit /b 1
