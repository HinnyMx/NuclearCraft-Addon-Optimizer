@echo off
setlocal
cd /d "%~dp0"

where java >nul 2>nul
if errorlevel 1 (
  echo [ERROR] Java was not found on PATH.
  exit /b 1
)
where javac >nul 2>nul
if errorlevel 1 (
  echo [ERROR] javac was not found. A JDK 8 installation is required, not only a JRE.
  exit /b 1
)

java -version 2>&1 | findstr /C:"1.8." >nul
if errorlevel 1 (
  echo [ERROR] The active Java runtime is not Java 8.
  echo         Set JAVA_HOME and PATH to a JDK 8 installation, then retry.
  exit /b 1
)
javac -version 2>&1 | findstr /C:"1.8." >nul
if errorlevel 1 (
  echo [ERROR] The active compiler is not Java 8. Set JAVA_HOME/PATH to JDK 8.
  exit /b 1
)

set "TOOLSDIR=%~dp0tools"
set "GRADLE_HOME=%TOOLSDIR%\gradle-4.10.3"
set "GRADLE_CMD=%GRADLE_HOME%\bin\gradle.bat"

if not exist "%GRADLE_CMD%" (
  echo [INFO] Downloading the pinned Gradle 4.10.3 distribution...
  if not exist "%TOOLSDIR%" mkdir "%TOOLSDIR%"
  powershell -NoProfile -ExecutionPolicy Bypass -Command "$ProgressPreference='SilentlyContinue'; [Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12; Invoke-WebRequest -UseBasicParsing -Uri 'https://services.gradle.org/distributions/gradle-4.10.3-bin.zip' -OutFile '%TOOLSDIR%\gradle-4.10.3-bin.zip'"
  if errorlevel 1 (
    echo [ERROR] Could not download Gradle. Check network access or install Gradle 4.10.3 manually.
    exit /b 1
  )
  powershell -NoProfile -ExecutionPolicy Bypass -Command "Expand-Archive -Force '%TOOLSDIR%\gradle-4.10.3-bin.zip' '%TOOLSDIR%'"
  if errorlevel 1 (
    echo [ERROR] Could not extract Gradle.
    exit /b 1
  )
)

call "%GRADLE_CMD%" --no-daemon clean build
if errorlevel 1 exit /b %errorlevel%

echo.
echo [SUCCESS] Built: %~dp0build\libs\NCOAddonOptimizer.jar
endlocal
