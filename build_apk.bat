@echo off
chcp 65001 >nul
set "JAVA_HOME=C:\Users\littl\AppData\Local\Android\jdk17\jdk-17.0.21.1+2"
set "ANDROID_HOME=C:\Users\littl\AppData\Local\Android\Sdk"
set "ANDROID_SDK_ROOT=%ANDROID_HOME%"
set "PATH=%JAVA_HOME%\bin;%ANDROID_HOME%\platform-tools;%PATH%"

cd /d "%~dp0android"
call "C:\Users\littl\AppData\Local\Android\gradle\gradle-8.11.1\bin\gradle.bat" assembleDebug --no-daemon
if errorlevel 1 (
  echo [ERR] 编译失败
  pause
  exit /b 1
)

if not exist "%~dp0dist" mkdir "%~dp0dist"
copy /Y "%~dp0android\app\build\outputs\apk\debug\app-debug.apk" "%~dp0dist\XiaomiRearEyes.apk" >nul
echo [OK] 已生成: %~dp0dist\XiaomiRearEyes.apk
pause
