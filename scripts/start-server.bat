@echo off
setlocal
cd /d "%~dp0\.."

if not exist out\bnb\server\ServerMain.class (
  echo [INFO] out\bnb\server\ServerMain.class not found.
  echo        Please run scripts\build.bat first. (JDK 17+ required)
  exit /b 1
)

set "PORT=%~1"
if "%PORT%"=="" set "PORT=9527"
echo Starting server on port %PORT% ...
java -Dfile.encoding=UTF-8 -cp out bnb.server.ServerMain %PORT%
