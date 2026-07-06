@chcp 65001 >nul
@echo off
setlocal
python "%~dp0monitor_mc_runtime.py" %*
exit /b %ERRORLEVEL%
