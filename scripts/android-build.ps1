<#
.SYNOPSIS
  Build the Freefall Android app and print the APK path.
.EXAMPLE
  .\scripts\android-build.ps1                 # dev debug APK (talks to 127.0.0.1:8000 via adb reverse)
  .\scripts\android-build.ps1 -Flavor prod -BuildType release
#>
param(
    [ValidateSet('dev', 'staging', 'prod')][string]$Flavor = 'dev',
    [ValidateSet('debug', 'release')][string]$BuildType = 'debug',
    [switch]$Clean
)
. "$PSScriptRoot\common.ps1"

$sdk = Get-SdkDir
if (-not $sdk) { Fail 'Android SDK not found. Install Android Studio, open it once so it installs the SDK, or set ANDROID_HOME.' }
$env:ANDROID_HOME = $sdk
Set-JavaHome
Write-Step "Android SDK: $sdk"

$task = 'assemble' + $Flavor.Substring(0, 1).ToUpper() + $Flavor.Substring(1) + $BuildType.Substring(0, 1).ToUpper() + $BuildType.Substring(1)
$gradleArgs = @()
if ($Clean) { $gradleArgs += 'clean' }
$gradleArgs += @(":app:$task", '--console=plain')

Push-Location $AndroidDir
try {
    Write-Step "gradlew $($gradleArgs -join ' ')"
    Invoke-Native -File (Get-Gradlew) -Arguments $gradleArgs
} finally {
    Pop-Location
}

$apk = Get-ApkPath $Flavor $BuildType
if (-not $apk) { Fail "Gradle finished but no APK was found for $Flavor/$BuildType." }
$size = [math]::Round((Get-Item $apk).Length / 1MB, 1)
Write-Ok "APK: $apk ($size MB)"
if ($BuildType -eq 'release') { Write-Warn2 'Release APKs are unsigned until a signing config is added (docs/ANDROID_TESTING.md).' }
