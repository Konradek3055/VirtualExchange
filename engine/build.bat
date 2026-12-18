@echo off
rem Vexa (VX language + VX Engine) - one-click build on Windows.
rem Output: out\VXEngine\vxengine.exe (editor, games, AI API) and out\VXEngine\vx.exe (language only).
rem   build.bat                 - Release, then opens the editor
rem   build.bat Debug           - debug build
rem   build.bat Release nostart - do not open the editor
call "%~dp0build_pc.bat" %*
