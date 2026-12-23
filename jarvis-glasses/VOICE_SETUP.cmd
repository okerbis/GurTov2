@echo off
setlocal EnableExtensions DisableDelayedExpansion
pushd "%~dp0" || exit /b 2
set "PYTHON_MANAGER_AUTOMATIC_INSTALL=false"
set "PYLAUNCHER_ALLOW_INSTALL="
set "PY=.venv\Scripts\python.exe"
if exist "%PY%" goto run
set "PY=python"
:run
"%PY%" -X utf8 tools\voice_setup.py
set "rc=%errorlevel%"
popd
exit /b %rc%
