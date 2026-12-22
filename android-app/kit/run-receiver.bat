@echo off
rem Start only the LAN Render Offload receiver on Windows 11.
rem START-HERE.bat normally starts the receiver and the package server together.
rem Set LANRENDER_TOKEN and LANRENDER_PORT in the environment to override.
setlocal
cd /d "%~dp0"

set "TOKEN=change-me"
if not "%LANRENDER_TOKEN%"=="" set "TOKEN=%LANRENDER_TOKEN%"
set "PORT=25570"
if not "%LANRENDER_PORT%"=="" set "PORT=%LANRENDER_PORT%"
set "CACHE_MB=2048"
if not "%LANRENDER_CACHE_MB%"=="" set "CACHE_MB=%LANRENDER_CACHE_MB%"

if exist "lanrender-receiver.exe" (
  set "EXE=lanrender-receiver.exe"
) else if exist "dist\lanrender-receiver.exe" (
  set "EXE=dist\lanrender-receiver.exe"
) else (
  echo lanrender-receiver.exe was not found.
  echo Run build-windows.bat first, or copy the exe next to this script.
  pause
  exit /b 1
)

echo Starting LAN Render Offload receiver on TCP port %PORT%.
echo Token: %TOKEN%
echo Use START-HERE.bat to start the receiver and package server together for pairing.
echo Press Ctrl+C to stop.
echo.
"%EXE%" -listen ":%PORT%" -token "%TOKEN%" -cache-mb %CACHE_MB%
if errorlevel 1 pause
