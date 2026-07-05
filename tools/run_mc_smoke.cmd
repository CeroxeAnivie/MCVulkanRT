@chcp 65001 >nul
@echo off
setlocal
python "%~dp0run_mc_smoke.py" %*
exit /b %ERRORLEVEL%
