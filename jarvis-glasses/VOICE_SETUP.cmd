@echo off
rem JARVIS PC voice (Kokoro, British male voice bm_george): one-time setup and CPU benchmark.
rem Installs only into this project's .venv and downloads the model into %LOCALAPPDATA%\Jarvis\models\kokoro.
rem No administrator rights, no system-wide installs, no paid services.
setlocal EnableExtensions DisableDelayedExpansion
pushd "%~dp0" || exit /b 2
if not defined LOCALAPPDATA exit /b 2
set "PYLAUNCHER_ALLOW_INSTALL="
set "PYTHON_MANAGER_AUTOMATIC_INSTALL=false"
set "OUT=%LOCALAPPDATA%\Jarvis\checks\voice-%RANDOM%"
mkdir "%OUT%" >nul 2>&1
echo JARVIS voice setup
echo  - installs kokoro-onnx and onnxruntime into .venv (about 60 MB)
echo  - downloads the Kokoro model (about 200 MB) and checks its SHA-256
echo  - benchmarks the voice on this CPU and writes a sample WAV
echo Press Ctrl+C to cancel.
pause

if exist ".venv\Scripts\python.exe" goto :have_venv
py -3 -m venv .venv || python -m venv .venv || goto :nopython
".venv\Scripts\python.exe" -m pip install --disable-pip-version-check -e ".[windows]" || goto :failed
:have_venv
set "PY=.venv\Scripts\python.exe"
echo.
echo [1/3] Installing the voice runtime into .venv ...
%PY% -m pip install --disable-pip-version-check -e ".[tts]" >"%OUT%\pip.log" 2>&1 || goto :pipfailed
echo [2/3] Downloading the model ...
%PY% tools\fetch_kokoro.py || goto :failed
echo [3/3] Benchmarking bm_george on this CPU ...
%PY% tools\tts_benchmark.py --wav "%OUT%\george-sample.wav" --out "%OUT%\voice-benchmark.txt" || goto :failed
echo.
echo Done. Restart JARVIS:  .venv\Scripts\python.exe -m jarvis serve
echo Share privately (do not commit): "%OUT%\voice-benchmark.txt"
echo Listen to the sample: "%OUT%\george-sample.wav"
start "" "%OUT%"
popd
exit /b 0

:nopython
echo Python 3.11+ was not found. Install it from python.org, then run this again.
popd
exit /b 2
:pipfailed
echo Installing the voice runtime failed. Details: "%OUT%\pip.log"
popd
exit /b 1
:failed
echo Voice setup did not finish. The phone keeps using its own voice until it does.
popd
exit /b 1
