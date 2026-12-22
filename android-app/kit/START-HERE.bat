@echo off
rem Serve the offline Prism package from the Android kit to the Lubuntu laptop (A8 PC).
rem Set LANRENDER_TOKEN, LANRENDER_HOST and LANRENDER_PRISM_PORT to override.
setlocal
cd /d "%~dp0"

set "TOKEN=change-me"
if not "%LANRENDER_TOKEN%"=="" set "TOKEN=%LANRENDER_TOKEN%"
set "EXTRA="
if not "%LANRENDER_HOST%"=="" set "EXTRA=-host %LANRENDER_HOST%"
if not "%LANRENDER_PRISM_PORT%"=="" set "EXTRA=%EXTRA% -port %LANRENDER_PRISM_PORT%"

if not exist "prism-offline.exe" (
  echo prism-offline.exe was not found next to this script.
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

echo Starting the offline Prism package server. Keep this window open.
echo Use the two commands shown below on the Lubuntu laptop (A8 PC) on the same Wi-Fi or LAN.
echo Token: %TOKEN%
echo Press Ctrl+C to stop the server after the installer on the Lubuntu laptop finishes.
echo.
"prism-offline.exe" serve -dir "%~dp0." -token "%TOKEN%" %EXTRA%
if errorlevel 1 pause
