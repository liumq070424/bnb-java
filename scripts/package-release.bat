@echo off
setlocal enabledelayedexpansion
cd /d "%~dp0\.."

rem D-06 最终交付打包脚本（默认干跑校验；传入版本号才生成 zip）
rem 用法:
rem   scripts\package-release.bat --dry-run
rem   scripts\package-release.bat v1.0
rem 注意：最终 v1.0 标签、压缩包与视频应在 D-05 录屏完成后由项目负责人执行；脚本不会创建 git tag。

set "DRY_RUN=0"
set "VERSION=v1.0"
if "%~1"=="--dry-run" (
  set "DRY_RUN=1"
) else if not "%~1"=="" (
  set "VERSION=%~1"
)

set "STAGE_PARENT=dist"
set "STAGE=%STAGE_PARENT%\bnb-java-%VERSION%"

rem 1. 必备交付物检查
for %%F in (README.md .gitignore src test scripts docs video\README.md music\summer_limited.wav) do (
  if not exist "%%F" (
    echo [ERROR] 缺少交付物: %%F
    exit /b 1
  )
)

if exist ".idea" echo [INFO] 检测到 .idea，打包时将排除。
dir /b *.iml >nul 2>nul && echo [INFO] 检测到 *.iml，打包时将排除。

rem 2. 组装暂存目录并排除产物/IDE/临时文件
if exist "%STAGE%" rmdir /s /q "%STAGE%"
if not exist "%STAGE_PARENT%" mkdir "%STAGE_PARENT%"
mkdir "%STAGE%"
robocopy src "%STAGE%\src" /E /NFL /NDL /NJH /NJS /NP /XD out out-test .idea .vscode __pycache__ dist logs /XF *.iml *.class *.jar *.tmp ~$* >nul
robocopy test "%STAGE%\test" /E /NFL /NDL /NJH /NJS /NP /XD out out-test .idea .vscode __pycache__ dist logs /XF *.iml *.class *.jar *.tmp ~$* >nul
robocopy scripts "%STAGE%\scripts" /E /NFL /NDL /NJH /NJS /NP /XD out out-test .idea .vscode __pycache__ dist logs /XF *.iml *.class *.jar *.tmp ~$* >nul
robocopy docs "%STAGE%\docs" /E /NFL /NDL /NJH /NJS /NP /XD out out-test .idea .vscode __pycache__ dist logs /XF *.iml *.class *.jar *.tmp ~$* >nul
robocopy video "%STAGE%\video" /E /NFL /NDL /NJH /NJS /NP /XD out out-test .idea .vscode __pycache__ dist logs /XF *.iml *.class *.jar *.tmp ~$* >nul
robocopy music "%STAGE%\music" /E /NFL /NDL /NJH /NJS /NP /XD out out-test .idea .vscode __pycache__ dist logs /XF *.iml *.class *.jar *.tmp ~$* >nul
copy /y README.md "%STAGE%\README.md" >nul
copy /y .gitignore "%STAGE%\.gitignore" >nul

rem 3. 校验排除结果与 video 占位
if not exist "%STAGE%\video\README.md" (
  echo [ERROR] 缺少 video\README.md 占位
  rmdir /s /q "%STAGE%"
  exit /b 1
)
if not exist "%STAGE%\music\summer_limited.wav" (
  echo [ERROR] 缺少背景音乐资源 music\summer_limited.wav
  rmdir /s /q "%STAGE%"
  exit /b 1
)
set "LEFTOVER="
for /r "%STAGE%" %%F in (*.class *.iml *.tmp ~$*) do set "LEFTOVER=1"
if defined LEFTOVER (
  echo [ERROR] 暂存目录仍包含禁止交付的文件
  rmdir /s /q "%STAGE%"
  exit /b 1
)

echo [INFO] 交付物清单校验通过，暂存目录：%STAGE%
if "%DRY_RUN%"=="1" (
  echo [DRY-RUN] 以下为将进入交付包的文件清单（未生成 zip）：
  dir /s /b "%STAGE%"
  rmdir /s /q "%STAGE%"
  rmdir "%STAGE_PARENT%" 2>nul
  echo [DRY-RUN] 校验完成；未创建 zip、未创建 git tag。
  exit /b 0
)

rem 4. 生成 zip（PowerShell Compress-Archive，无第三方依赖）
set "ZIP_PATH=%STAGE_PARENT%\bnb-java-%VERSION%.zip"
if exist "%ZIP_PATH%" del /q "%ZIP_PATH%"
powershell -NoProfile -Command "Compress-Archive -Path '%STAGE%\*' -DestinationPath '%ZIP_PATH%' -Force"
if errorlevel 1 (
  echo [ERROR] 生成 zip 失败
  rmdir /s /q "%STAGE%"
  exit /b 1
)
rmdir /s /q "%STAGE%"
echo [OK] 已生成交付包：%ZIP_PATH%
echo [INFO] 本脚本不创建 git tag；请负责人确认后再执行 git tag -a %VERSION% 与 git push。
exit /b 0
