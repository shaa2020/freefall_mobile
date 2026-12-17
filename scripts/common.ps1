# Shared helpers for the Freefall Mobile scripts. Works in Windows PowerShell 5.1
# and PowerShell 7 (Windows, macOS, Linux). Dot-source it: . "$PSScriptRoot\common.ps1"

Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'

$script:RepoRoot = Split-Path -Parent $PSScriptRoot
$script:AndroidDir = Join-Path $RepoRoot 'android'
$script:BackendDir = Join-Path $RepoRoot 'backend'
$script:OnWindows = ($env:OS -eq 'Windows_NT')
$script:AppIdBase = 'app.freefall.mobile'

function Write-Step([string]$Text) { Write-Host "==> $Text" -ForegroundColor Cyan }
function Write-Ok([string]$Text) { Write-Host "OK  $Text" -ForegroundColor Green }
function Write-Warn2([string]$Text) { Write-Host "!!  $Text" -ForegroundColor Yellow }

function Fail([string]$Text) {
    Write-Host "ERROR: $Text" -ForegroundColor Red
    exit 1
}

# Run a native command; stop with its exit code if it fails.
function Invoke-Native {
    param([Parameter(Mandatory)][string]$File, [string[]]$Arguments = @())
    & $File @Arguments
    if ($LASTEXITCODE -ne 0) { Fail "'$File $($Arguments -join ' ')' failed with exit code $LASTEXITCODE" }
}

function Get-AppId([string]$Flavor) {
    switch ($Flavor) {
        'dev' { return "$AppIdBase.dev" }
        'staging' { return "$AppIdBase.staging" }
        'prod' { return $AppIdBase }
        default { Fail "Unknown flavor '$Flavor' (use dev, staging or prod)" }
    }
}

function Get-SdkDir {
    $candidates = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT)
    $localProps = Join-Path $AndroidDir 'local.properties'
    if (Test-Path $localProps) {
        $line = Get-Content $localProps | Where-Object { $_ -match '^sdk\.dir=' } | Select-Object -First 1
        if ($line) { $candidates += (($line -replace '^sdk\.dir=', '') -replace '\\:', ':' -replace '\\\\', '\') }
    }
    if ($OnWindows -and $env:LOCALAPPDATA) { $candidates += (Join-Path $env:LOCALAPPDATA 'Android\Sdk') }
    if ($env:HOME) { $candidates += (Join-Path $env:HOME 'Android/Sdk'); $candidates += (Join-Path $env:HOME 'Library/Android/sdk') }
    foreach ($c in $candidates) { if ($c -and (Test-Path $c)) { return (Resolve-Path $c).Path } }
    return $null
}

function Get-Adb {
    $sdk = Get-SdkDir
    $exe = 'adb'
    if ($OnWindows) { $exe = 'adb.exe' }
    if ($sdk) {
        $p = Join-Path (Join-Path $sdk 'platform-tools') $exe
        if (Test-Path $p) { return $p }
    }
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    Fail "adb not found. Install Android Studio (or the SDK platform-tools) and set ANDROID_HOME, e.g. `$env:ANDROID_HOME = `"$env:LOCALAPPDATA\Android\Sdk`""
}

function Get-Gradlew {
    if ($OnWindows) { return (Join-Path $AndroidDir 'gradlew.bat') }
    return (Join-Path $AndroidDir 'gradlew')
}

# Gradle needs a JDK 17+. When neither JAVA_HOME nor java on PATH is set, use the JDK bundled with Android Studio.
function Set-JavaHome {
    if ($env:JAVA_HOME -and (Test-Path $env:JAVA_HOME)) { return }
    if (Get-Command java -ErrorAction SilentlyContinue) { return }
    $candidates = @()
    if ($OnWindows) {
        foreach ($root in @($env:ProgramFiles, ${env:ProgramFiles(x86)}, $env:LOCALAPPDATA)) {
            if ($root) { $candidates += (Join-Path $root 'Android\Android Studio\jbr'); $candidates += (Join-Path $root 'Programs\Android Studio\jbr') }
        }
    } else {
        $candidates += @('/Applications/Android Studio.app/Contents/jbr/Contents/Home', '/opt/android-studio/jbr')
        if ($env:HOME) { $candidates += (Join-Path $env:HOME 'android-studio/jbr') }
    }
    foreach ($c in $candidates) {
        if ($c -and (Test-Path $c)) { $env:JAVA_HOME = $c; Write-Step "Java: $c (bundled with Android Studio)"; return }
    }
    Fail 'No Java found. Install Android Studio (it bundles a JDK) or set JAVA_HOME to a JDK 17 or later.'
}

function Get-Python {
    foreach ($name in @('py', 'python', 'python3')) {
        $cmd = Get-Command $name -ErrorAction SilentlyContinue
        if (-not $cmd) { continue }
        $args2 = @('-c', 'import sys; print(sys.version_info >= (3, 11))')
        if ($name -eq 'py') { $args2 = @('-3') + $args2 }
        $ok = & $cmd.Source @args2 2>$null
        if ($LASTEXITCODE -eq 0 -and "$ok".Trim() -eq 'True') {
            if ($name -eq 'py') { return @($cmd.Source, '-3') }
            return @($cmd.Source)
        }
    }
    Fail 'Python 3.11 or later not found. Install it from https://www.python.org/downloads/ (tick "Add python.exe to PATH").'
}

function Get-VenvPython {
    $venv = Join-Path $BackendDir '.venv'
    if ($OnWindows) { return (Join-Path $venv 'Scripts\python.exe') }
    return (Join-Path $venv 'bin/python')
}

# The one APK Gradle wrote for this variant, read from its output-metadata.json.
function Get-ApkPath([string]$Flavor, [string]$BuildType) {
    $dir = Join-Path $AndroidDir "app/build/outputs/apk/$Flavor/$BuildType"
    $meta = Join-Path $dir 'output-metadata.json'
    if (-not (Test-Path $meta)) { return $null }
    $json = Get-Content $meta -Raw | ConvertFrom-Json
    $file = $json.elements[0].outputFile
    $path = Join-Path $dir $file
    if (Test-Path $path) { return (Resolve-Path $path).Path }
    return $null
}

# Exactly one device (or the one named) in the 'device' state.
function Get-DeviceSerial([string]$Adb, [string]$Serial) {
    $lines = & $Adb devices | Select-Object -Skip 1 | Where-Object { $_.Trim() -ne '' }
    $ready = @()
    foreach ($l in $lines) {
        $parts = $l -split '\s+'
        if ($parts.Length -lt 2) { continue }
        if ($parts[1] -eq 'unauthorized') { Write-Warn2 "$($parts[0]) is unauthorized: unlock the phone and accept the 'Allow USB debugging' prompt." }
        elseif ($parts[1] -eq 'offline') { Write-Warn2 "$($parts[0]) is offline: unplug and replug the cable." }
        elseif ($parts[1] -eq 'device') { $ready += $parts[0] }
    }
    if ($Serial) {
        if ($ready -contains $Serial) { return $Serial }
        Fail "Device $Serial is not connected and ready. Connected: $($ready -join ', ')"
    }
    if ($ready.Count -eq 0) {
        Fail "No phone found. Connect the Pixel by USB, enable Developer options > USB debugging, accept the prompt, then run 'adb devices'."
    }
    if ($ready.Count -gt 1) { Fail "Several devices connected ($($ready -join ', ')). Pass -Serial <id>." }
    return $ready[0]
}

function Test-Backend([int]$Port) {
    try {
        $null = Invoke-WebRequest -UseBasicParsing -TimeoutSec 2 "http://127.0.0.1:$Port/v1/health"
        return $true
    } catch {
        return $false
    }
}
