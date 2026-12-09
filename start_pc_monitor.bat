@echo off
setlocal EnableDelayedExpansion
chcp 65001 >nul
cd /d "%~dp0"
title BackPeek (Xiaomi 17 Pro Max Rear Eyes) Monitor v1.7.1

echo ============================================================
echo   BackPeek (背屏盯盯) - Xiaomi 17 Pro Max PC Monitor v1.7.1
echo ============================================================
echo [1/3] Stopping any existing monitor on port 18765...
for /f "tokens=5" %%a in ('netstat -ano -p TCP ^| findstr ":18765 " ^| findstr "LISTENING"') do (
    if not "%%a"=="0" (
        echo       Killing PID %%a ...
        taskkill /F /PID %%a >nul 2>&1
    )
)
timeout /t 1 /nobreak >nul

echo [2/3] Locating Python environment with aiohttp...
set "PY_EXE="
for %%P in (
    "%USERPROFILE%\anaconda3\python.exe"
    "%USERPROFILE%\miniconda3\python.exe"
    "C:\ProgramData\anaconda3\python.exe"
    "C:\ProgramData\miniconda3\python.exe"
) do (
    if not defined PY_EXE if exist "%%~P" (
        "%%~P" -c "import aiohttp" >nul 2>&1
        if !errorlevel! equ 0 (
            set "PY_EXE=%%~P"
        )
    )
)
if not defined PY_EXE (
    python -c "import aiohttp" >nul 2>&1
    if !errorlevel! equ 0 set "PY_EXE=python"
)

if not defined PY_EXE (
    echo [ERROR] No Python with 'aiohttp' found!
    echo         Run: pip install -r pc\requirements.txt
    pause
    exit /b 1
)

echo       Using Python: !PY_EXE!
echo [3/3] Starting interactive desktop server (supports phone-to-PC reply)...
echo       Keep this window open (you may minimize it).
echo.
"!PY_EXE!" pc\server.py --open
echo.
echo [EXIT] Monitor stopped with code %errorlevel%.
pause
