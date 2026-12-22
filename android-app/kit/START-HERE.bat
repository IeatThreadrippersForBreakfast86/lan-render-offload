@echo off
rem Start the render receiver and the offline Prism package server with one token.
rem Set LANRENDER_TOKEN, LANRENDER_HOST, LANRENDER_PORT and LANRENDER_PRISM_PORT to override.
setlocal
cd /d "%~dp0"

set "TOKEN=change-me"
if not "%LANRENDER_TOKEN%"=="" set "TOKEN=%LANRENDER_TOKEN%"
set "RPORT=25570"
if not "%LANRENDER_PORT%"=="" set "RPORT=%LANRENDER_PORT%"
set "EXTRA="
if not "%LANRENDER_HOST%"=="" set "EXTRA=-host %LANRENDER_HOST%"
if not "%LANRENDER_PRISM_PORT%"=="" set "EXTRA=%EXTRA% -port %LANRENDER_PRISM_PORT%"

if not exist "prism-offline.exe" (
  echo prism-offline.exe was not found next to this script.
  echo Unzip the whole kit ZIP first, then run START-HERE.bat from the unzipped folder.
  pause
  exit /b 1
)
if not exist "lanrender-receiver.exe" (
  echo lanrender-receiver.exe was not found next to this script.
  echo Unzip the whole kit ZIP first, then run START-HERE.bat from the unzipped folder.
  pause
  exit /b 1
)
if not exist "prism-pack.tar" (
  echo prism-pack.tar was not found next to this script.
  echo Unzip the whole kit ZIP first, then run START-HERE.bat from the unzipped folder.
  pause
  exit /b 1
)

echo Starting the render receiver and offline Prism package server in this window.
echo Keep this window open while you play. Press Ctrl+C to stop both.
echo.
"prism-offline.exe" serve -dir "%~dp0." -token "%TOKEN%" -receiver "%~dp0lanrender-receiver.exe" -receiver-port %RPORT% %EXTRA%
if errorlevel 1 pause
