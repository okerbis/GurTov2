@echo off
setlocal EnableExtensions DisableDelayedExpansion
pushd "%~dp0" || exit /b 2
set "PY=%LOCALAPPDATA%\Jarvis\voice-py312\Scripts\python.exe"
if not exist "%PY%" (
    echo Existing JARVIS voice runtime not found. Run VOICE_SETUP.cmd first.
    pause
    popd
    exit /b 2
)
"%PY%" -X utf8 -m tools.check_agent %*
set "rc=%errorlevel%"
echo Agent check exit code %rc%
pause
popd
exit /b %rc%
