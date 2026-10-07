param(
    [Parameter(Mandatory=$true)][ValidateSet('A','B','C')][string]$Experiment,
    [int]$ProcessId = 0,
    [string]$BaseUrl = "http://localhost:8081"
)

if ($ProcessId -le 0) {
    Write-Host "Provide -ProcessId <PID>. Get it with: jcmd | findstr ZdtHsApplication" -ForegroundColor Red
    exit 1
}

$ErrorActionPreference = "Continue"

function Hdr($t) {
    Write-Host ""
    Write-Host "============================================================" -ForegroundColor Cyan
    Write-Host " $t" -ForegroundColor Cyan
    Write-Host "============================================================" -ForegroundColor Cyan
}

function Snap($label) {
    & "$PSScriptRoot\snapshot.ps1" -Label $label -ProcessId $ProcessId
}

function Metric($name) {
    try {
        (Invoke-RestMethod "$BaseUrl/actuator/metrics/$name" -TimeoutSec 5).measurements[0].value
    } catch { 0 }
}

# set up known state
try {
    Invoke-RestMethod -Uri "$BaseUrl/admin/models/load?versionId=v1&path=src/main/resources/models/model-v1.onnx" -Method Post -TimeoutSec 30 | Out-Null
    Invoke-RestMethod -Uri "$BaseUrl/admin/models/swap?versionId=v1" -Method Post -TimeoutSec 30 | Out-Null
} catch {}

switch ($Experiment) {

'A' {
    Hdr "EXPERIMENT A - Fast traffic, no slow requests, no swaps"

    Snap "expA-t0"

    Write-Host ""
    Write-Host ">>> Firing 8 workers for 60 seconds (pure fast /infer)..." -ForegroundColor Yellow
    & "$PSScriptRoot\load-generator.ps1" -Workers 8 -DurationSeconds 60

    Snap "expA-t60"
    Write-Host ""
    Write-Host "forced.evict.count (must be unchanged): $(Metric 'model.forced.evict.count')"
    Write-Host "evict.count:                            $(Metric 'model.evict.count')"
}

'B' {
    Hdr "EXPERIMENT B - 10% slow requests + concurrent swaps"

    Snap "expB-t0"

    Write-Host ""
    Write-Host ">>> Starting swap loop and mixed load concurrently..." -ForegroundColor Yellow

    $swapJob = Start-Job -ScriptBlock {
        param($harness)
        & "$harness\swap-loop.ps1" -DurationSeconds 180 -IntervalMs 2000
    } -ArgumentList $PSScriptRoot

    $loadJob = Start-Job -ScriptBlock {
        param($harness)
        & "$harness\load-generator.ps1" -Workers 8 -DurationSeconds 180 -SlowPercent 10 -SlowSleepMs 5000
    } -ArgumentList $PSScriptRoot

    Start-Sleep -Seconds 90
    Snap "expB-t90"

    Wait-Job $swapJob, $loadJob | Out-Null
    Write-Host ""
    Write-Host "=== Swap loop result ===" -ForegroundColor Cyan
    Receive-Job $swapJob
    Write-Host ""
    Write-Host "=== Load generator result ===" -ForegroundColor Cyan
    Receive-Job $loadJob
    Remove-Job $swapJob, $loadJob

    Start-Sleep -Seconds 3
    Snap "expB-t180"

    Write-Host ""
    Write-Host "forced.evict.count: $(Metric 'model.forced.evict.count')"
    Write-Host "evict.count:        $(Metric 'model.evict.count')"
    Write-Host "load.count:         $(Metric 'model.load.count')"
}

'C' {
    Hdr "EXPERIMENT C - Aggressive swaps (300 ms interval), fast load only"

    Snap "expC-t0"

    Write-Host ""
    Write-Host ">>> Starting aggressive swap loop + fast load concurrently..." -ForegroundColor Yellow

    $swapJob = Start-Job -ScriptBlock {
        param($harness)
        & "$harness\swap-loop.ps1" -DurationSeconds 120 -IntervalMs 300
    } -ArgumentList $PSScriptRoot

    $loadJob = Start-Job -ScriptBlock {
        param($harness)
        & "$harness\load-generator.ps1" -Workers 8 -DurationSeconds 120
    } -ArgumentList $PSScriptRoot

    Start-Sleep -Seconds 60
    Snap "expC-t60"

    Wait-Job $swapJob, $loadJob | Out-Null
    Write-Host ""
    Write-Host "=== Swap loop result ===" -ForegroundColor Cyan
    Receive-Job $swapJob
    Write-Host ""
    Write-Host "=== Load generator result ===" -ForegroundColor Cyan
    Receive-Job $loadJob
    Remove-Job $swapJob, $loadJob

    Start-Sleep -Seconds 3
    Snap "expC-t120"

    Write-Host ""
    Write-Host "Swap loop was 344 swaps. Check WS delta from expC-t0 to expC-t120." -ForegroundColor Yellow
    Write-Host "forced.evict.count delta: should be 0 (no slow requests)" -ForegroundColor Yellow
}
}