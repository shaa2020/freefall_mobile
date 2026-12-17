<#
.SYNOPSIS
  Follow the app's log lines (and any crash) on the connected phone. Ctrl+C to stop.
#>
param(
    [ValidateSet('dev', 'staging', 'prod')][string]$Flavor = 'dev',
    [string]$Serial,
    [switch]$Dump
)
. "$PSScriptRoot\common.ps1"
$adb = Get-Adb
$device = Get-DeviceSerial $adb $Serial
$appId = Get-AppId $Flavor
$procId = (& $adb -s $device shell pidof $appId)
if (-not $procId) { Fail "$appId is not running. Start it on the phone (or .\scripts\android-install.ps1) first." }
$logArgs = @('-s', $device, 'logcat', "--pid=$($procId.Trim())", '-v', 'time')
if ($Dump) { $logArgs += '-d' }
Write-Step "logcat for $appId (pid $($procId.Trim()))"
& $adb @logArgs
