@echo off
rem Menjalankan musefarm dengan data login di folder .data
cd /d "%~dp0"
if not exist "target\debug\musefarm.exe" (
  echo Program belum dibangun. Jalankan dulu: cargo build
  pause
  exit /b 1
)
set "MUSEFARM_DIR=%~dp0.data"
start "musefarm" "target\debug\musefarm.exe"
