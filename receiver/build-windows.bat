@echo off
rem Build the Go receiver on Windows 11. Requires Go 1.22 or newer in PATH.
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

echo ==^> windows/amd64 -^> dist\lanrender-receiver.exe
go build -trimpath -ldflags "-s -w" -o dist\lanrender-receiver.exe .
if errorlevel 1 exit /b 1

echo.
echo Built dist\lanrender-receiver.exe
dir dist\lanrender-receiver.exe
