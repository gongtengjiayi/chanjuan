@echo off
chcp 65001 >nul
cd /d "%~dp0"
title Chanyuan - Shared Music Room

rem Prefer JAVA_HOME, and require Java 17+ (Spring Boot 3 class version 61.0)
set "JAVA_BIN=java"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_BIN=%JAVA_HOME%\bin\java.exe"
set "JAVA_FULL="
set "JAVA_MAJOR=0"
set "JV_TMP=%TEMP%\chanyuan-javaver-%RANDOM%.txt"
"%JAVA_BIN%" -XshowSettings:properties -version > "%JV_TMP%" 2>&1
for /f "tokens=3" %%v in ('findstr /i /c:"java.version" "%JV_TMP%"') do set "JAVA_FULL=%%v"
del "%JV_TMP%" >nul 2>&1
if defined JAVA_FULL for /f "tokens=1 delims=." %%m in ("%JAVA_FULL%") do set "JAVA_MAJOR=%%m"
if %JAVA_MAJOR% LSS 17 (
  echo.
  echo   [ERROR] Spring Boot 3 needs Java 17 or higher; the current Java is too old.
  echo   Install JDK 17, or set JAVA_HOME to a JDK 17 folder, then try again.
  echo   Port example: run.bat --server.port=8090
  "%JAVA_BIN%" -version
  pause
  exit /b 1
)

if not exist "target\chanyuan.jar" (
  echo Building for the first time, please wait...
  call mvn -q -DskipTests package
  if errorlevel 1 ( echo Build failed. & pause & exit /b 1 )
)
echo.
echo   Chanyuan is starting. Default port: 8080.
echo   To change it: run.bat --server.port=8090
echo   Phones on the same network: http://^<server-ip^>:^<port^>
echo   Music folders: %CD%\music       Secret room code: 0924
echo   Press Ctrl+C to stop.
echo.
"%JAVA_BIN%" -Dfile.encoding=UTF-8 -jar target\chanyuan.jar %*
pause
