@echo off
setlocal
pushd "%~dp0" || exit /b 3
set "PLAYWRIGHT_BROWSERS_PATH=0"
if not exist "build\health-env\Scripts\python.exe" (
    echo The local check environment is missing. See docs\MAINTENANCE.md.
    popd
    if "%~1"=="" pause
    exit /b 3
)
if "%~1"=="" (
    "build\health-env\Scripts\python.exe" -X utf8 -m tools.sitecheck --gemma
) else (
    "build\health-env\Scripts\python.exe" -X utf8 -m tools.sitecheck %*
)
set "result=%ERRORLEVEL%"
popd
if "%~1"=="" pause
exit /b %result%
