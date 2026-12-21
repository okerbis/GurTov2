@echo off
setlocal EnableExtensions DisableDelayedExpansion
pushd "%~dp0" || exit /b 2
if not exist "tools\windows_audit.ps1" goto :extract
if not exist "tools\windows_smoke_test.py" goto :extract
if not defined LOCALAPPDATA goto :badDir
set "OUT=%LOCALAPPDATA%\Jarvis\checks\run-%RANDOM%-%RANDOM%"
mkdir "%OUT%" || goto :badDir
set "SHARE=%OUT%\SHARE.txt"
set "PS=%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe"
set "RC=0"
set "PYLAUNCHER_ALLOW_INSTALL="
set "PYTHON_MANAGER_AUTOMATIC_INSTALL=false"
echo JARVIS Glasses - Windows diagnostics
echo No installs or uploads. The smoke test reads screen pixels in memory only.
echo Close sensitive windows first. Press Ctrl+C to cancel.
pause
echo JARVIS Windows checks>"%SHARE%"
echo Running Windows audit...
"%PS%" -NoProfile -NonInteractive -File ".\tools\windows_audit.ps1" -ReportDir "%OUT%" >"%OUT%\audit-local.log" 2>&1
if errorlevel 1 goto :partial
if not exist "%OUT%\audit-summary.txt" goto :partial
echo Audit: OK>>"%SHARE%"
type "%OUT%\audit-summary.txt" >>"%SHARE%"
goto :python

:partial
set "RC=1"
echo Audit: INCOMPLETE - inspect audit-local.log privately>>"%SHARE%"
echo Full audit unavailable. Keeping current policy. Checking basic specs...
"%PS%" -NoProfile -NonInteractive -Command "$ErrorActionPreference='Stop'; $sys=Get-CimInstance Win32_ComputerSystem; $os=Get-CimInstance Win32_OperatingSystem; 'Windows build: '+$os.BuildNumber; 'RAM GB: '+[math]::Round($sys.TotalPhysicalMemory / 1GB,1); 'CPU: '+(Get-CimInstance Win32_Processor | Select-Object -First 1).Name; Get-CimInstance Win32_VideoController | ForEach-Object { 'Video adapter: '+$_.Name }" >>"%SHARE%" 2>>"%OUT%\audit-local.log"

:python
set "CHECK=import sys;sys.exit(sys.version_info[:2] < (3,11))"
if not exist ".venv\Scripts\python.exe" goto :launcher
".venv\Scripts\python.exe" -I -c "%CHECK%" >nul 2>&1
if errorlevel 1 goto :launcher
set "PY=.venv\Scripts\python.exe"
goto :smoke

:launcher
py -3 -I -c "%CHECK%" >nul 2>&1
if errorlevel 1 goto :path
set "PY=py -3"
goto :smoke

:path
python -I -c "%CHECK%" >nul 2>&1
if errorlevel 1 goto :missing
set "PY=python"
goto :smoke

:missing
echo Smoke: NOT RUN - Python 3.11+ required>>"%SHARE%"
set "RC=2"
goto :report

:smoke
echo Running read-only desktop checks...
%PY% -I -X utf8 tools\windows_smoke_test.py --report-dir "%OUT%" >"%OUT%\smoke-status.txt" 2>"%OUT%\smoke-local.log"
if errorlevel 1 (
    set "RC=1"
    echo Smoke: INCOMPLETE - check results and private smoke-local.log>>"%SHARE%"
) else (
    echo Smoke: completed>>"%SHARE%"
)
type "%OUT%\smoke-status.txt" >>"%SHARE%"

:report
echo.
type "%SHARE%"
echo.
echo Review SHARE.txt before sharing. Keep all other local files private.
echo Results folder: "%OUT%"
start "" "%SystemRoot%\explorer.exe" /select,"%SHARE%"
pause
popd
exit /b %RC%

:extract
echo Extract the whole archive first. Run CHECK_WINDOWS.cmd inside jarvis-glasses.
goto :fail
:badDir
echo Cannot create a new local report directory.
:fail
pause
popd
exit /b 2
