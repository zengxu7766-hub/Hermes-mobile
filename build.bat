@echo off
setlocal
chcp 65001 >nul
title Hermes Mobile 构建
call "%~dp0gradlew.bat" :app:assembleBootstrapDebug %*
set "build_exit=%ERRORLEVEL%"
if not "%HERMES_BUILD_NO_PAUSE%"=="1" pause
exit /b %build_exit%
