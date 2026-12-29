@echo off
rem sign-release.cmd - double-click this on the Forge to sign the Favilla Android release build.
rem It runs sign-release.ps1 from this folder, whatever folder the window opened in, and keeps the
rem window open at the end so the result can be read. It holds no password and no key.
title Sign the Favilla Android release build
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0sign-release.ps1"
echo.
if errorlevel 1 (
  echo The script stopped. Nothing signed was left behind. Read the line above that says STOPPED.
) else (
  echo Done. The signed APK and its .sha256 are in this folder.
)
echo.
pause
