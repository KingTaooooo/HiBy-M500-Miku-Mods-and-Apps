@echo off
chcp 65001 >nul
set PS=pwsh
where pwsh >nul 2>nul || set PS=powershell
"%PS%" -NoProfile -ExecutionPolicy Bypass -File "%~dp0连接M500无线调试.ps1" %*
if errorlevel 1 (
  echo.
  pause
)
