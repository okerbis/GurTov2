@echo off
setlocal
title JARVIS - USB check
echo.
echo   JARVIS   /   GLASSES USB CHECK
echo   Read only. No driver installation. No files saved.
echo.
echo   1. Unplug the glasses. Leave other USB devices as they are.
pause
powershell.exe -NoLogo -NoProfile -Command "$ErrorActionPreference='Stop'; try { function Snapshot { Get-PnpDevice -PresentOnly -ErrorAction Stop | Where-Object { $_.InstanceId -match '^(USB|HID|USBSTOR)\\' } }; Write-Host 'Reading baseline...'; $before=@((Snapshot).InstanceId); Write-Host '2. Connect only the glasses to this PC using the original cable.'; Read-Host '   Once connected, press Enter' | Out-Null; Write-Host 'Checking for new devices...'; Start-Sleep -Seconds 6; $added=@(Snapshot | Where-Object { $_.InstanceId -notin $before }); Write-Host '--- USB RESULT ---'; if (!$added.Count) { Write-Host 'No new USB interface detected. Charging alone does not establish data support.' }; foreach ($d in $added) { $id='unspecified'; if ($d.InstanceId -match 'VID_[0-9A-F]{4}&PID_[0-9A-F]{4}(&MI_[0-9A-F]{2})?') { $id=$Matches[0] }; Write-Host ('Class: {0}   Status: {1}   Hardware: {2}' -f $d.Class,$d.Status,$id) }; Write-Host '--- END ---' } catch { Write-Host 'Windows could not read the device list. Check Device Manager manually.'; exit 1 }"
pause
