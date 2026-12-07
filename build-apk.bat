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
if exist "%SWDS_KEYSTORE_PATH%" (
  if "%SIGNING_PASSWORD%"=="" (
    echo [WARN] Private keystore exists but SIGNING_PASSWORD is empty.
    echo [WARN] Gradle will use the repository fallback key instead.
    set "SWDS_KEYSTORE_PATH="
  ) else (
    for %%I in ("%SWDS_KEYSTORE_PATH%") do set "SWDS_KEYSTORE_PATH=%%~fI"
  )
) else (
  echo [INFO] Private keystore not found. Using app\ci-fallback.jks.
  set "SWDS_KEYSTORE_PATH="
)
call gradlew.bat --no-daemon :app:assembleRelease
if errorlevel 1 exit /b %errorlevel%
echo.
echo APK: app\build\outputs\apk\release\app-release.apk
endlocal
