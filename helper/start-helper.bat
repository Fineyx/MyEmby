@echo off
chcp 65001 >nul
cd /d "%~dp0"
where py >nul 2>nul
if %errorlevel%==0 (
  py -3 myemby_helper.py %*
) else (
  python myemby_helper.py %*
)
echo.
pause
