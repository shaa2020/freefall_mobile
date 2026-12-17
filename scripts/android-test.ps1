<#
.SYNOPSIS
  Run the automated tests: backend (pytest), Android JVM tests (unit + Robolectric app flows),
  optionally the app end to end against a live backend, and a smoke test on the connected phone.
.EXAMPLE
  .\scripts\android-test.ps1                  # backend + Android JVM tests
  .\scripts\android-test.ps1 -E2E             # also drive the real app against a temporary backend
  .\scripts\android-test.ps1 -E2E -Device     # and install + launch + crash-check on the phone
  .\scripts\android-test.ps1 -Screenshots     # write screen PNGs to android\app\build\outputs\roborazzi
#>
param(
    [switch]$E2E,
    [switch]$Device,
    [switch]$Screenshots,
    [switch]$SkipBackend,
    [int]$Port = 8000
)
. "$PSScriptRoot\common.ps1"

$failures = @()

if (-not $SkipBackend) {
    & "$PSScriptRoot\dev-start.ps1" -SetupOnly
    if ($LASTEXITCODE -ne 0) { Fail 'Backend setup failed' }
    Write-Step 'Backend tests (pytest)'
    Push-Location $BackendDir
    try { & (Get-VenvPython) -m pytest -q -p no:cacheprovider; if ($LASTEXITCODE -ne 0) { $failures += 'backend' } } finally { Pop-Location }
}

$server = $null
$e2eUrl = ''
if ($E2E) {
    if (Test-Backend $Port) { Fail "A server already answers on port $Port. Stop it (or pass -Port) so the test uses a fresh one." }
    Write-Step "Starting a temporary backend (dev:echo) on port $Port"
    $tmpDb = Join-Path ([System.IO.Path]::GetTempPath()) ("ffm-e2e-" + [guid]::NewGuid().ToString('N') + '.sqlite3')
    $env:FFM_DB_PATH = $tmpDb
    $env:FFM_DEFAULT_MODEL = 'dev:echo'
    $server = Start-Process -FilePath (Get-VenvPython) -ArgumentList @('-m', 'freefall_mobile_api', '--port', "$Port") -PassThru -NoNewWindow
    $up = $false
    for ($i = 0; $i -lt 40 -and -not $up; $i++) {
        Start-Sleep -Milliseconds 250
        $up = Test-Backend $Port
    }
    if (-not $up) { Stop-Process -Id $server.Id -Force -ErrorAction SilentlyContinue; Fail 'The temporary backend did not start' }
    $e2eUrl = "http://127.0.0.1:$Port"
}

try {
    $sdk = Get-SdkDir
    if (-not $sdk) { Fail 'Android SDK not found (set ANDROID_HOME).' }
    $env:ANDROID_HOME = $sdk
    Set-JavaHome
    $gradleArgs = @(':app:testDevDebugUnitTest', '--console=plain')
    if ($e2eUrl) { $gradleArgs += "-Pe2e=$e2eUrl" }
    if ($Screenshots) { $gradleArgs += '-Pscreenshots=true' }
    Write-Step "Android JVM tests: gradlew $($gradleArgs -join ' ')"
    Push-Location $AndroidDir
    try { & (Get-Gradlew) @gradleArgs; if ($LASTEXITCODE -ne 0) { $failures += 'android' } } finally { Pop-Location }

    $results = Join-Path $AndroidDir 'app/build/test-results/testDevDebugUnitTest'
    if (Test-Path $results) {
        $total = 0; $failed = 0; $skipped = 0
        foreach ($f in Get-ChildItem $results -Filter '*.xml') {
            [xml]$x = Get-Content $f.FullName -Raw
            $total += [int]$x.testsuite.tests; $failed += [int]$x.testsuite.failures + [int]$x.testsuite.errors; $skipped += [int]$x.testsuite.skipped
        }
        Write-Host "Android JVM tests: $total run, $failed failed, $skipped skipped"
    }

    if ($Device) {
        Write-Step 'Device smoke test'
        & "$PSScriptRoot\android-build.ps1"
        if ($LASTEXITCODE -ne 0) { $failures += 'device-build' }
        else {
            & "$PSScriptRoot\android-install.ps1" -Port $Port
            if ($LASTEXITCODE -ne 0) { $failures += 'device' }
        }
    }
} finally {
    if ($server) {
        if ($Device) { Write-Warn2 "Stopping the temporary backend: run .\scripts\dev-start.ps1 to keep using the app." }
        Stop-Process -Id $server.Id -Force -ErrorAction SilentlyContinue
    }
}

if ($failures.Count -gt 0) { Fail ("Failed: " + ($failures -join ', ')) }
Write-Ok 'All requested tests passed'
