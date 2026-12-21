<#
.SYNOPSIS
  JARVIS Glasses - read-only environment audit for the Windows PC (Phase 1).

.DESCRIPTION
  Collects hardware, OS, developer tools, AI runtimes, Bluetooth, network, displays and any existing
  JARVIS folders, and writes audit-<timestamp>.json next to this script. It changes nothing, installs
  nothing and needs no administrator rights. Nothing is uploaded anywhere.

  Run in PowerShell (Windows 10/11):
    powershell -ExecutionPolicy Bypass -File .\tools\windows_audit.ps1
  Then:
    python tools\audit_report.py tools\audit-*.json
#>
$ErrorActionPreference = 'SilentlyContinue'
$ProgressPreference = 'SilentlyContinue'

function Get-ToolVersion([string]$exe, [string[]]$argList) {
    $cmd = Get-Command $exe -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $cmd) { return $null }
    $out = ''
    try { $out = (& $cmd.Source @argList 2>&1 | Out-String).Trim() } catch { $out = '' }
    [ordered]@{ path = $cmd.Source; version = ($out -split "`r?`n" | Select-Object -First 1) }
}

$audit = [ordered]@{ schema = 1; collected_at = (Get-Date).ToString('o') }

# --- OS --------------------------------------------------------------------------------------------
$os = Get-CimInstance Win32_OperatingSystem
$cv = Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion'
$audit.os = [ordered]@{
    caption = $os.Caption; version = $os.Version; build = $os.BuildNumber
    display_version = $cv.DisplayVersion; architecture = $os.OSArchitecture
    computer_name = $env:COMPUTERNAME; locale = (Get-Culture).Name
}

# --- CPU / RAM ------------------------------------------------------------------------------------------
$cpu = Get-CimInstance Win32_Processor | Select-Object -First 1
$audit.cpu = [ordered]@{ name = $cpu.Name.Trim(); cores = $cpu.NumberOfCores; threads = $cpu.NumberOfLogicalProcessors; max_mhz = $cpu.MaxClockSpeed }
$audit.ram_gb = [math]::Round(((Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory / 1GB), 1)

# --- GPU (registry qwMemorySize is accurate above 4 GB, unlike Win32_VideoController.AdapterRAM) -------
$gpus = @()
$classKey = 'HKLM:\SYSTEM\CurrentControlSet\Control\Class\{4d36e968-e325-11ce-bfc1-08002be10318}'
Get-ChildItem $classKey | Where-Object { $_.PSChildName -match '^\d{4}$' } | ForEach-Object {
    $p = Get-ItemProperty $_.PSPath
    if ($p.DriverDesc) {
        $bytes = $p.'HardwareInformation.qwMemorySize'
        if (-not $bytes) { $bytes = $p.'HardwareInformation.MemorySize' }
        $gpus += [ordered]@{ name = $p.DriverDesc; vram_gb = if ($bytes) { [math]::Round(([double]$bytes) / 1GB, 1) } else { $null }; driver = $p.DriverVersion }
    }
}
$nvsmi = Get-Command nvidia-smi -ErrorAction SilentlyContinue
if ($nvsmi) {
    $audit.nvidia_smi = (& $nvsmi.Source --query-gpu=name,memory.total,driver_version --format=csv,noheader 2>&1 | Out-String).Trim()
}
$audit.gpus = $gpus

# --- Storage ---------------------------------------------------------------------------------------------
$audit.disks = @(Get-CimInstance Win32_LogicalDisk -Filter 'DriveType=3' | ForEach-Object {
    [ordered]@{ drive = $_.DeviceID; size_gb = [math]::Round($_.Size / 1GB, 1); free_gb = [math]::Round($_.FreeSpace / 1GB, 1) }
})
$audit.physical_disks = @(Get-PhysicalDisk | ForEach-Object { [ordered]@{ name = $_.FriendlyName; media = "$($_.MediaType)"; size_gb = [math]::Round($_.Size / 1GB, 1) } })

# --- Developer tools -------------------------------------------------------------------------------------
$audit.tools = [ordered]@{
    python = Get-ToolVersion 'python' @('--version')
    py_launcher = Get-ToolVersion 'py' @('--version')
    git = Get-ToolVersion 'git' @('--version')
    node = Get-ToolVersion 'node' @('--version')
    java = Get-ToolVersion 'java' @('-version')
    adb = Get-ToolVersion 'adb' @('version')
    ollama = Get-ToolVersion 'ollama' @('--version')
    tailscale = Get-ToolVersion 'tailscale' @('version')
    winget = Get-ToolVersion 'winget' @('--version')
    ffmpeg = Get-ToolVersion 'ffmpeg' @('-version')
}
$sdkCandidates = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, "$env:LOCALAPPDATA\Android\Sdk") | Where-Object { $_ }
$audit.android_sdk = @($sdkCandidates | Where-Object { Test-Path $_ } | Select-Object -Unique)
$audit.android_studio = [bool](Test-Path "$env:ProgramFiles\Android\Android Studio")

# --- Ollama models (local API only) ------------------------------------------------------------------------
try {
    $tags = Invoke-RestMethod -Uri 'http://127.0.0.1:11434/api/tags' -TimeoutSec 3
    $audit.ollama_models = @($tags.models | ForEach-Object { [ordered]@{ name = $_.name; size_gb = [math]::Round($_.size / 1GB, 1) } })
    $audit.ollama_running = $true
} catch { $audit.ollama_running = $false; $audit.ollama_models = @() }

# --- Speech (Hebrew SAPI voices) -----------------------------------------------------------------------------
try {
    Add-Type -AssemblyName System.Speech
    $synth = New-Object System.Speech.Synthesis.SpeechSynthesizer
    $audit.sapi_voices = @($synth.GetInstalledVoices() | ForEach-Object { [ordered]@{ name = $_.VoiceInfo.Name; culture = $_.VoiceInfo.Culture.Name } })
} catch { $audit.sapi_voices = @() }
$audit.onecore_voices = @(Get-ChildItem 'HKLM:\SOFTWARE\Microsoft\Speech_OneCore\Voices\Tokens' | ForEach-Object { (Get-ItemProperty $_.PSPath).'(default)' })

# --- Bluetooth ------------------------------------------------------------------------------------------------
$audit.bluetooth = [ordered]@{
    radios = @(Get-PnpDevice -Class Bluetooth | Where-Object { $_.FriendlyName -match 'Radio|Adapter|Wireless|Intel|Realtek|Qualcomm|MediaTek|Broadcom' } |
        ForEach-Object { [ordered]@{ name = $_.FriendlyName; status = "$($_.Status)" } })
    paired_devices = @(Get-PnpDevice -Class Bluetooth | Where-Object { $_.InstanceId -like 'BTHENUM\{*' -or $_.InstanceId -like 'BTHLE*' } |
        Select-Object -ExpandProperty FriendlyName -Unique)
    service_running = ((Get-Service bthserv).Status -eq 'Running')
}

# --- Network ------------------------------------------------------------------------------------------------------
$audit.network = @(Get-NetIPAddress -AddressFamily IPv4 | Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' } |
    ForEach-Object { [ordered]@{ interface = $_.InterfaceAlias; ip = $_.IPAddress; prefix = $_.PrefixLength } })
$audit.network_profiles = @(Get-NetConnectionProfile | ForEach-Object { [ordered]@{ name = $_.Name; category = "$($_.NetworkCategory)"; interface = $_.InterfaceAlias } })
$audit.firewall_profiles = @(Get-NetFirewallProfile | ForEach-Object { [ordered]@{ name = $_.Name; enabled = [bool]$_.Enabled } })
$audit.port_8765_in_use = [bool](Get-NetTCPConnection -LocalPort 8765 -State Listen)

# --- Displays -------------------------------------------------------------------------------------------------------
Add-Type -AssemblyName System.Windows.Forms
$audit.monitors = @([System.Windows.Forms.Screen]::AllScreens | ForEach-Object {
    [ordered]@{ device = $_.DeviceName; primary = $_.Primary; x = $_.Bounds.X; y = $_.Bounds.Y; width = $_.Bounds.Width; height = $_.Bounds.Height }
})
$audit.monitor_names = @(Get-CimInstance -Namespace root\wmi -ClassName WmiMonitorID | ForEach-Object {
    -join ($_.UserFriendlyName | Where-Object { $_ -ne 0 } | ForEach-Object { [char]$_ })
})
$wlan = (netsh wlan show drivers 2>&1 | Out-String)
$audit.wireless_display_raw = @($wlan -split "`r?`n" | Where-Object { $_ -match 'Wireless Display|Miracast|תצוגה אלחוטית' } | ForEach-Object { $_.Trim() })

# --- Existing JARVIS code (names only, shallow) -----------------------------------------------------------------------
$roots = @($env:USERPROFILE, "$env:USERPROFILE\Documents", "$env:USERPROFILE\Desktop", "$env:USERPROFILE\source\repos", "$env:USERPROFILE\Projects", 'C:\dev', 'C:\src', 'C:\Projects') |
    Where-Object { Test-Path $_ } | Select-Object -Unique
$audit.jarvis_folders = @(foreach ($r in $roots) {
    Get-ChildItem -Path $r -Directory -Depth 2 -Filter '*jarvis*' -ErrorAction SilentlyContinue | Select-Object -First 20 -ExpandProperty FullName
}) | Select-Object -Unique

$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$out = Join-Path $PSScriptRoot "audit-$stamp.json"
$audit | ConvertTo-Json -Depth 6 | Out-File -FilePath $out -Encoding utf8
Write-Host "Audit written to $out"
Write-Host "Next: python $PSScriptRoot\audit_report.py `"$out`""
