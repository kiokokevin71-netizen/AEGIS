@echo off
setlocal enabledelayedexpansion

echo ========================================================
echo   AEGIS Windows MetaTrader 5 Execution Bridge
echo ========================================================

cd /d "%~dp0"

where python >nul 2>nul
if %ERRORLEVEL% NEQ 0 (
    echo [ERROR] Python 3.11+ was not found in PATH.
    echo Please install Python 3.11 or newer from https://www.python.org/downloads/
    pause
    exit /b 1
)

if not exist ".venv\Scripts\python.exe" (
    echo [SETUP] Creating Python virtual environment in .venv ...
    python -m venv .venv
    if %ERRORLEVEL% NEQ 0 (
        echo [ERROR] Failed to create virtual environment.
        pause
        exit /b 1
    )
)

call ".venv\Scripts\activate.bat"

echo [SETUP] Checking dependencies from requirements.txt ...
pip install --disable-pip-version-check -r requirements.txt
if %ERRORLEVEL% NEQ 0 (
    echo [ERROR] Dependency installation failed.
    pause
    exit /b 1
)

if not exist ".env" (
    echo [WARN] .env file not found! Creating from .env.example ...
    copy ".env.example" ".env" >nul
    echo [ACTION REQUIRED] Edit windows_bridge\.env and set AEGIS_BRIDGE_TOKEN before connecting Android.
    pause
    exit /b 1
)

set "AEGIS_HOST=127.0.0.1"
set "AEGIS_PORT=8000"
for /f "usebackq tokens=1,* delims==" %%A in (".env") do (
    set "KEY=%%A"
    set "VAL=%%B"
    if /i "!KEY!"=="AEGIS_HOST" if not "!VAL!"=="" set "AEGIS_HOST=!VAL!"
    if /i "!KEY!"=="AEGIS_PORT" if not "!VAL!"=="" set "AEGIS_PORT=!VAL!"
)

echo [START] Starting AEGIS Bridge on !AEGIS_HOST!:!AEGIS_PORT! (execution disabled by default) ...
python -m uvicorn app.main:app --host !AEGIS_HOST! --port !AEGIS_PORT! --log-level info

endlocal
