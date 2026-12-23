@echo off
setlocal EnableExtensions DisableDelayedExpansion
pushd "%~dp0" || exit /b 2
set "PY=%LOCALAPPDATA%\Jarvis\voice-py312\Scripts\python.exe"
if not exist "%PY%" (
    echo Run VOICE_SETUP.cmd first.
    exit /b 2
)
"%PY%" -X utf8 -m jarvis serve %*
set "rc=%errorlevel%"
popd
exit /b %rc%
