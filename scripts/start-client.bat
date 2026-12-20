@echo off
setlocal
cd /d "%~dp0\.."

if not exist out\bnb\client\ClientMain.class (
  echo [INFO] out\bnb\client\ClientMain.class not found.
  echo        The client module ^(M3: C-01..C-09^) is not implemented yet.
  echo        Run scripts\build.bat first once it is available.
  exit /b 1
)

set "HOST=%~1"
if "%HOST%"=="" set "HOST=127.0.0.1"
set "PORT=%~2"
if "%PORT%"=="" set "PORT=9527"
echo Starting client: %HOST%:%PORT% ...
java -Dfile.encoding=UTF-8 -cp out bnb.client.ClientMain %HOST% %PORT%
