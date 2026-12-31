@echo off
setlocal enabledelayedexpansion
cd /d "%~dp0\.."
set "ROOT=%CD%\"

rem Check JDK (17+ required)
where javac >nul 2>nul
if errorlevel 1 (
  echo [ERROR] javac not found. Please install JDK 17+ and add it to PATH.
  exit /b 1
)
set "JVER="
for /f "tokens=2" %%v in ('javac -version 2^>^&1') do set "JVER=%%v"
for /f "tokens=1 delims=." %%a in ("%JVER%") do set "JMAJOR=%%a"
if "%JMAJOR%"=="1" (
  echo [ERROR] JDK 17+ is required. Current javac: %JVER%
  exit /b 1
)
if %JMAJOR% LSS 17 (
  echo [ERROR] JDK 17+ is required. Current javac: %JVER%
  exit /b 1
)

rem Clean previous output
if exist out rmdir /s /q out
if exist out-test rmdir /s /q out-test

rem Build relative-path file lists (ASCII only, avoids argfile encoding issues)
set "SRC_LIST=%TEMP%\bnb_sources.txt"
set "TST_LIST=%TEMP%\bnb_tests.txt"
if exist "%SRC_LIST%" del "%SRC_LIST%"
if exist "%TST_LIST%" del "%TST_LIST%"
for /r src %%f in (*.java) do (
  set "P=%%f"
  set "P=!P:%ROOT%=!"
  >>"%SRC_LIST%" echo !P!
)
for /r test %%f in (*.java) do (
  set "P=%%f"
  set "P=!P:%ROOT%=!"
  >>"%TST_LIST%" echo !P!
)

rem Compile src -> out
javac --release 17 -encoding UTF-8 -d out @"%SRC_LIST%"
if errorlevel 1 (
  echo [ERROR] Failed to compile src.
  exit /b 1
)

rem Compile test -> out-test
javac --release 17 -encoding UTF-8 -cp out -d out-test @"%TST_LIST%"
if errorlevel 1 (
  echo [ERROR] Failed to compile test.
  exit /b 1
)

echo [OK] Build succeeded ^(JDK %JVER%^): src -^> out\ , test -^> out-test\
exit /b 0
