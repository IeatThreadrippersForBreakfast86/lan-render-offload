@echo off
rem Build prism-pack.tar with the latest LanRender mod and pack the offline kit ZIP.
rem Needs internet on this Windows PC for prism-offline build (about 1.2 GB).
rem Run this script from the repository root or from the release folder.
setlocal EnableExtensions
set "HERE=%~dp0"

set "PRISM_EXE="
for %%P in (
  "%HERE%prism-offline.exe"
  "%HERE%release\prism-offline.exe"
  "%HERE%..\release\prism-offline.exe"
  "%HERE%dist\prism-offline.exe"
  "%HERE%prism-offline\dist\prism-offline.exe"
) do if not defined PRISM_EXE if exist "%%~P" set "PRISM_EXE=%%~fP"

set "RECEIVER_EXE="
for %%P in (
  "%HERE%lanrender-receiver.exe"
  "%HERE%release\lanrender-receiver.exe"
  "%HERE%..\release\lanrender-receiver.exe"
  "%HERE%dist\lanrender-receiver.exe"
  "%HERE%receiver\dist\lanrender-receiver.exe"
) do if not defined RECEIVER_EXE if exist "%%~P" set "RECEIVER_EXE=%%~fP"

set "MOD_JAR="
for %%P in (
  "%HERE%lanrender-0.2.0.jar"
  "%HERE%release\lanrender-0.2.0.jar"
  "%HERE%..\release\lanrender-0.2.0.jar"
  "%HERE%mod\build\libs\lanrender-0.2.0.jar"
) do if not defined MOD_JAR if exist "%%~P" set "MOD_JAR=%%~fP"

set "KIT_SRC="
if exist "%HERE%android-app\kit\START-HERE.bat" if exist "%HERE%android-app\kit\README.txt" set "KIT_SRC=%HERE%android-app\kit"
if not defined KIT_SRC if exist "%HERE%..\android-app\kit\START-HERE.bat" if exist "%HERE%..\android-app\kit\README.txt" set "KIT_SRC=%HERE%..\android-app\kit"
if not defined KIT_SRC if exist "%HERE%START-HERE.bat" if exist "%HERE%README.txt" set "KIT_SRC=%HERE%"

set "INSTALL_LOCAL="
for %%P in (
  "%HERE%install-local.sh"
  "%HERE%prism-offline\install-local.sh"
  "%HERE%release\install-local.sh"
  "%HERE%..\release\install-local.sh"
  "%HERE%..\prism-offline\install-local.sh"
) do if not defined INSTALL_LOCAL if exist "%%~P" set "INSTALL_LOCAL=%%~fP"

if not defined PRISM_EXE (
  echo ERROR: prism-offline.exe was not found.
  echo Put it next to this script or in the release folder.
  pause
  exit /b 1
)
if not defined RECEIVER_EXE (
  echo ERROR: lanrender-receiver.exe was not found.
  echo Put it next to this script or in the release folder.
  pause
  exit /b 1
)
if not defined MOD_JAR (
  echo ERROR: lanrender-0.2.0.jar was not found.
  echo Put it next to this script or in the release folder.
  pause
  exit /b 1
)
if not defined KIT_SRC (
  echo ERROR: START-HERE.bat and README.txt were not found.
  echo Run this script from the repository root, or put the kit files next to it.
  pause
  exit /b 1
)
if not defined INSTALL_LOCAL (
  echo ERROR: install-local.sh was not found.
  echo Run this script from the repository root, or put install-local.sh next to it.
  pause
  exit /b 1
)

set "STAGE_ROOT=%HERE%kit-build"
set "KIT_DIR=%STAGE_ROOT%\lanrender-offline"
if not exist "%KIT_DIR%" mkdir "%KIT_DIR%"
if exist "%KIT_DIR%\prism-pack.tar" del /q "%KIT_DIR%\prism-pack.tar"

echo Using mod jar: "%MOD_JAR%"
echo Using prism-offline: "%PRISM_EXE%"
echo.
echo === Building prism-pack.tar (about 1.2 GB of downloads on the first run) ===
"%PRISM_EXE%" build -mod "%MOD_JAR%" -out "%KIT_DIR%"
if errorlevel 1 (
  echo.
  echo ERROR: prism-offline build failed. Check internet access and the messages above.
  echo Partial downloads are kept in "%KIT_DIR%" so you can run this script again.
  pause
  exit /b 1
)
if not exist "%KIT_DIR%\prism-pack.tar" (
  echo ERROR: prism-pack.tar was not created.
  pause
  exit /b 1
)

echo.
echo === Adding latest kit files and profile installer ===
copy /y "%KIT_SRC%\START-HERE.bat" "%KIT_DIR%\START-HERE.bat" >nul
if errorlevel 1 goto copyfail
copy /y "%KIT_SRC%\README.txt" "%KIT_DIR%\README.txt" >nul
if errorlevel 1 goto copyfail
copy /y "%KIT_SRC%\run-receiver.bat" "%KIT_DIR%\run-receiver.bat" >nul
if errorlevel 1 goto copyfail
copy /y "%INSTALL_LOCAL%" "%KIT_DIR%\install-local.sh" >nul
if errorlevel 1 goto copyfail
copy /y "%PRISM_EXE%" "%KIT_DIR%\prism-offline.exe" >nul
if errorlevel 1 goto copyfail
copy /y "%RECEIVER_EXE%" "%KIT_DIR%\lanrender-receiver.exe" >nul
if errorlevel 1 goto copyfail
copy /y "%MOD_JAR%" "%KIT_DIR%\lanrender-0.2.0.jar" >nul
if errorlevel 1 goto copyfail

set "ZIP=%HERE%lanrender-offline-kit.zip"
if exist "%ZIP%" del /q "%ZIP%"
echo.
echo === Packing "%ZIP%" ===
set "LANRENDER_KITDIR=%KIT_DIR%"
set "LANRENDER_ZIP=%ZIP%"
powershell -NoProfile -ExecutionPolicy Bypass -Command "Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem; $src=$env:LANRENDER_KITDIR; $dst=$env:LANRENDER_ZIP; if (Test-Path -LiteralPath $dst) { Remove-Item -LiteralPath $dst -Force }; $zip=[System.IO.Compression.ZipFile]::Open($dst,'Create'); try { Get-ChildItem -LiteralPath $src -Recurse -File | ForEach-Object { $rel='lanrender-offline/'+$_.FullName.Substring($src.Length+1).Replace([string][char]92,'/'); [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,$_.FullName,$rel,[System.IO.Compression.CompressionLevel]::NoCompression) | Out-Null } } finally { $zip.Dispose() }"
if errorlevel 1 (
  echo PowerShell zip failed. Trying Windows tar.exe...
  if exist "%ZIP%" del /q "%ZIP%"
  "%SystemRoot%\System32\tar.exe" --options zip:compression=store -a -c -f "%ZIP%" -C "%STAGE_ROOT%" lanrender-offline
  if errorlevel 1 goto zipfail
)
if not exist "%ZIP%" goto zipfail
for %%F in ("%ZIP%") do echo Kit ZIP ready: %%~fF (%%~zF bytes)
echo.
echo Next steps:
echo   1. Unzip the kit ZIP on the Windows 11 PC and run START-HERE.bat.
echo   2. On the Lubuntu laptop, run the install line shown in that window.
echo   3. To install without the Windows PC, copy the unzipped folder to the Lubuntu laptop
echo      and run: bash install-local.sh
echo   4. In Minecraft, open Mods, select LAN Render Offload, and click Config.
echo.
rmdir /s /q "%STAGE_ROOT%" >nul 2>nul
pause
exit /b 0

:copyfail
echo ERROR: Could not copy a kit file into "%KIT_DIR%".
echo The partial build is kept for a retry.
pause
exit /b 1

:zipfail
echo ERROR: Could not create "%ZIP%".
echo The ready files are kept in "%STAGE_ROOT%".
pause
exit /b 1
