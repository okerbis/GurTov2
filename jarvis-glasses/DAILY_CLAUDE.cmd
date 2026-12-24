@echo off
setlocal EnableExtensions DisableDelayedExpansion
pushd "%~dp0" || exit /b 2
call VOICE_SERVER.cmd --claude-questions --pair
set "rc=%errorlevel%"
if not "%rc%"=="0" pause
popd
exit /b %rc%
