<#
.SYNOPSIS
  Install the latest build on the connected phone, point it at your PC's dev server, start it and check it runs.
.EXAMPLE
  .\scripts\android-install.ps1               # dev debug: install, adb reverse tcp:8000, launch, check
  .\scripts\android-install.ps1 -Build        # build first
  .\scripts\android-install.ps1 -Serial 3A1B2C3D
#>
param(
    [ValidateSet('dev', 'staging', 'prod')][string]$Flavor = 'dev',
    [ValidateSet('debug', 'release')][string]$BuildType = 'debug',
    [string]$Serial,
    [int]$Port = 8000,
    [switch]$Build,
    [switch]$NoLaunch
)
. "$PSScriptRoot\common.ps1"

if ($Build) { & "$PSScriptRoot\android-build.ps1" -Flavor $Flavor -BuildType $BuildType; if ($LASTEXITCODE -ne 0) { exit 1 } }

$apk = Get-ApkPath $Flavor $BuildType
if (-not $apk) { Fail "No $Flavor/$BuildType APK yet. Run .\scripts\android-build.ps1 first (or pass -Build)." }
$adb = Get-Adb
$device = Get-DeviceSerial $adb $Serial
$model = (& $adb -s $device shell getprop ro.product.model).Trim()
$release = (& $adb -s $device shell getprop ro.build.version.release).Trim()
Write-Step "Device: $model (Android $release, $device)"

Write-Step "Installing $apk"
Invoke-Native -File $adb -Arguments @('-s', $device, 'install', '-r', '-t', $apk)
$appId = Get-AppId $Flavor

if ($Flavor -eq 'dev') {
    # The phone's 127.0.0.1:$Port becomes this PC's 127.0.0.1:$Port. Survives until the cable is unplugged.
    Invoke-Native -File $adb -Arguments @('-s', $device, 'reverse', "tcp:$Port", "tcp:$Port")
    Write-Ok "adb reverse tcp:$Port tcp:$Port"
    if (Test-Backend $Port) {
        Write-Ok "Backend answers on http://127.0.0.1:$Port"
    } else {
        Write-Warn2 "No backend on http://127.0.0.1:$Port yet. Start it with .\scripts\dev-start.ps1 (the app shows 'Offline' until then)."
    }
}

if ($NoLaunch) { Write-Ok 'Installed.'; exit 0 }

Write-Step 'Launching'
& $adb -s $device logcat -c 2>$null
Invoke-Native -File $adb -Arguments @('-s', $device, 'shell', 'am', 'start', '-W', '-n', "$appId/app.freefall.mobile.MainActivity")
Start-Sleep -Seconds 4
$procId = (& $adb -s $device shell pidof $appId)
if (-not $procId) {
    Write-Host (& $adb -s $device logcat -d -b crash) -Separator "`n"
    Fail "$appId is not running after launch. Crash log above; full log: adb logcat -d"
}
$crashes = & $adb -s $device logcat -d -b crash
if ($crashes) { Write-Warn2 'Crash buffer is not empty:'; $crashes | Write-Host }
Write-Ok "$appId is running (pid $($procId.Trim())). Logs: .\scripts\android-logcat.ps1"
