@echo off
rem Build the prism-offline tool on Windows 11. Requires Go 1.22 or newer in PATH.
setlocal
cd /d "%~dp0"

where go >nul 2>nul
if errorlevel 1 (
  echo Go 1.22+ is required. Install it from https://go.dev/dl/ and try again.
  exit /b 1
)

if not exist dist mkdir dist
set CGO_ENABLED=0

echo ==^> go test ./...
go test ./...
if errorlevel 1 exit /b 1

echo ==^> windows/amd64 -^> dist\prism-offline.exe
go build -trimpath -ldflags "-s -w" -o dist\prism-offline.exe .
if errorlevel 1 exit /b 1

echo.
echo Built dist\prism-offline.exe
dir dist\prism-offline.exe
