@echo off
setlocal EnableDelayedExpansion
chcp 65001 >nul
cd /d "%~dp0"

echo ============================================================
echo   Xiaomi 17 Pro Max Rear Eyes - Android Debug APK Builder
echo ============================================================

REM 1) Auto-detect JAVA_HOME (JDK 17+) if not already configured
if not defined JAVA_HOME (
    for /d %%D in (
        "%LOCALAPPDATA%\Android\jdk17\*"
        "C:\Program Files\Android\Android Studio\jbr"
        "C:\Program Files\Eclipse Adoptium\jdk-17*"
        "C:\Program Files\Java\jdk-17*"
        "C:\Program Files\Microsoft\jdk-17*"
    ) do (
        if not defined JAVA_HOME if exist "%%~D\bin\java.exe" set "JAVA_HOME=%%~D"
    )
)
if defined JAVA_HOME (
    set "PATH=%JAVA_HOME%\bin;%PATH%"
) else (
    where java >nul 2>&1
    if errorlevel 1 (
        echo [ERR] JDK 17+ not found. Please install JDK 17 and set JAVA_HOME.
        pause
        exit /b 1
    )
)

REM 2) Auto-detect Android SDK
if not defined ANDROID_HOME (
    if defined ANDROID_SDK_ROOT (
        set "ANDROID_HOME=%ANDROID_SDK_ROOT%"
    ) else if exist "%LOCALAPPDATA%\Android\Sdk" (
        set "ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk"
    )
)
if not defined ANDROID_HOME (
    echo [ERR] Android SDK not found. Please install Android SDK 35 and set ANDROID_HOME.
    pause
    exit /b 1
)
set "ANDROID_SDK_ROOT=%ANDROID_HOME%"
set "PATH=%ANDROID_HOME%\platform-tools;%PATH%"

REM 3) Auto-detect Gradle executable
set "GRADLE_BIN="
if exist "%~dp0android\gradlew.bat" (
    set "GRADLE_BIN=%~dp0android\gradlew.bat"
) else (
    where gradle >nul 2>&1
    if not errorlevel 1 (
        set "GRADLE_BIN=gradle"
    ) else (
        for /d %%G in ("%LOCALAPPDATA%\Android\gradle\gradle-*") do (
            if not defined GRADLE_BIN if exist "%%~G\bin\gradle.bat" set "GRADLE_BIN=%%~G\bin\gradle.bat"
        )
    )
)
if not defined GRADLE_BIN (
    echo [ERR] Gradle 8.x not found. Please install Gradle or add it to PATH.
    pause
    exit /b 1
)

echo [INFO] JAVA_HOME    = %JAVA_HOME%
echo [INFO] ANDROID_HOME = %ANDROID_HOME%
echo [INFO] GRADLE_BIN   = %GRADLE_BIN%
echo.

cd /d "%~dp0android"
call "%GRADLE_BIN%" assembleDebug --no-daemon
if errorlevel 1 (
    echo [ERR] APK build failed.
    pause
    exit /b 1
)

if not exist "%~dp0dist" mkdir "%~dp0dist"
copy /Y "%~dp0android\app\build\outputs\apk\debug\app-debug.apk" "%~dp0dist\BackPeek-Xiaomi17ProMax.apk" >nul
echo [OK] Built APK: %~dp0dist\BackPeek-Xiaomi17ProMax.apk
pause
