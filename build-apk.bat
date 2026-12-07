@echo off
setlocal
cd /d "%~dp0"
if "%JAVA_HOME%"=="" (
  echo [ERROR] Set JAVA_HOME to JDK 17 first.
  exit /b 1
)
if "%ANDROID_HOME%"=="" if "%ANDROID_SDK_ROOT%"=="" (
  echo [ERROR] Set ANDROID_HOME or ANDROID_SDK_ROOT first.
  exit /b 1
)
if "%SWDS_KEYSTORE_PATH%"=="" set "SWDS_KEYSTORE_PATH=app\release.jks"
if not exist "%SWDS_KEYSTORE_PATH%" (
  echo [ERROR] Signing keystore not found: %SWDS_KEYSTORE_PATH%
  echo Copy your ORIGINAL private signing keystore here. Do not use ci-fallback.jks for an update.
  exit /b 1
)
if "%SIGNING_PASSWORD%"=="" (
  echo [ERROR] Set SIGNING_PASSWORD in the environment.
  exit /b 1
)
for %%I in ("%SWDS_KEYSTORE_PATH%") do set "SWDS_KEYSTORE_PATH=%%~fI"
call gradlew.bat --no-daemon :app:assembleRelease
if errorlevel 1 exit /b %errorlevel%
echo.
echo APK: app\build\outputs\apk\release\app-release.apk
endlocal
