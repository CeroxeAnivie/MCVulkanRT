@chcp 65001 >nul
@echo off
setlocal
rem The Python harness owns the complete chain: verifyCaptureCandidate/remap,
rem atomic deployment, launch, and evidence validation.  The version directory
rem is auto-discovered by default, so this command is the one-click entry point.
python "%~dp0run_mc_smoke.py" --build-and-deploy %*
exit /b %ERRORLEVEL%
