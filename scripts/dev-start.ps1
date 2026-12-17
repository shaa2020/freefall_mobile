<#
.SYNOPSIS
  Set up (first run) and start the Freefall Mobile development backend on http://127.0.0.1:8000.
.DESCRIPTION
  Creates backend\.venv, installs the Freefall brain (provider layer only) and the API,
  then runs it. Provider keys are read from your environment only, never from the app:
    $env:ANTHROPIC_API_KEY = '...'   # Claude (default model when set)
  With no key the keyless dev:echo model is the default, so the app works end to end.
  If a phone is connected, adb reverse is set so the app reaches this server over USB.
.EXAMPLE
  .\scripts\dev-start.ps1
  .\scripts\dev-start.ps1 -Model anthropic:claude-sonnet-5-5
  .\scripts\dev-start.ps1 -SetupOnly
#>
param(
    [int]$Port = 8000,
    [string]$Model,
    [switch]$SetupOnly,
    [switch]$Reinstall,
    [switch]$NoReverse
)
. "$PSScriptRoot\common.ps1"

$py = Get-VenvPython
$stamp = Join-Path $BackendDir '.venv/.freefall-installed'
if ($Reinstall -or -not (Test-Path $stamp)) {
    $sys = @(Get-Python)
    $sysExe = $sys[0]
    $sysArgs = @()
    if ($sys.Count -gt 1) { $sysArgs = $sys[1..($sys.Count - 1)] }
    if (-not (Test-Path $py)) {
        Write-Step "Creating backend\.venv"
        Invoke-Native -File $sysExe -Arguments ($sysArgs + @('-m', 'venv', (Join-Path $BackendDir '.venv')))
    }
    Write-Step 'Installing the Freefall brain (provider layer) and the mobile API'
    Invoke-Native -File $py -Arguments @('-m', 'pip', 'install', '--quiet', '--upgrade', 'pip')
    # --no-deps: the API uses only the brain's providers, config and redaction (httpx + stdlib);
    # the desktop agent's screen-capture and input dependencies are not needed on a server.
    Invoke-Native -File $py -Arguments @('-m', 'pip', 'install', '--quiet', '--no-deps', '-e', (Join-Path $RepoRoot 'brain'))
    Invoke-Native -File $py -Arguments @('-m', 'pip', 'install', '--quiet', '-e', ($BackendDir + '[dev]'))
    Set-Content -Path $stamp -Value (Get-Date -Format o)
    Write-Ok 'Backend installed'
}
if ($SetupOnly) { exit 0 }

if (-not $env:FFM_DB_PATH) { $env:FFM_DB_PATH = Join-Path $BackendDir 'data/freefall-mobile.sqlite3' }
if ($Model) {
    $env:FFM_DEFAULT_MODEL = $Model
} elseif (-not $env:FFM_DEFAULT_MODEL) {
    if ($env:ANTHROPIC_API_KEY -or $env:CLAUDE_API_KEY) {
        $env:FFM_DEFAULT_MODEL = 'anthropic:claude-opus-5-5'
    } else {
        $env:FFM_DEFAULT_MODEL = 'dev:echo'
        Write-Warn2 "ANTHROPIC_API_KEY is not set: using the keyless dev:echo model. Set the key in this window to talk to Claude: `$env:ANTHROPIC_API_KEY = '...'"
    }
}
Write-Step "Default model: $($env:FFM_DEFAULT_MODEL)"

if (-not $NoReverse) {
    $adbCmd = $null
    try { $adbCmd = Get-Adb } catch { }
    if ($adbCmd) {
        $devices = & $adbCmd devices | Select-Object -Skip 1 | Where-Object { $_ -match '\sdevice$' }
        foreach ($d in $devices) {
            $serial = ($d -split '\s+')[0]
            & $adbCmd -s $serial reverse "tcp:$Port" "tcp:$Port" | Out-Null
            if ($LASTEXITCODE -eq 0) { Write-Ok "adb reverse tcp:$Port tcp:$Port on $serial" }
        }
    }
}

Write-Step "Starting http://127.0.0.1:$Port (Ctrl+C to stop)"
& $py -m freefall_mobile_api --host 127.0.0.1 --port $Port
exit $LASTEXITCODE
