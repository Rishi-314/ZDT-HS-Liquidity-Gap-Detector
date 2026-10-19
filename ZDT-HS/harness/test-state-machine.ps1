param(
    [string]$BaseUrl = "http://localhost:8081"
)

function Hdr($t) {
    Write-Host ""
    Write-Host "=== $t ===" -ForegroundColor Cyan
}

function Get-CounterOrZero($name) {
    try {
        return (Invoke-RestMethod "$BaseUrl/actuator/metrics/$name" -TimeoutSec 5).measurements[0].value
    } catch {
        return 0
    }
}

# Step 1: set up clean state
Hdr "Setup - ensure v1 current and v2 loaded"

$body = @{ data = @(0.0) * 784; shape = @(1,1,28,28) } | ConvertTo-Json

Invoke-RestMethod -Uri "$BaseUrl/admin/models/load?versionId=v1&path=src/main/resources/models/model-v1.onnx" -Method Post -TimeoutSec 30 | Out-Null
Invoke-RestMethod -Uri "$BaseUrl/admin/models/swap?versionId=v1" -Method Post -TimeoutSec 30 | Out-Null
Invoke-RestMethod -Uri "$BaseUrl/admin/models/load?versionId=v2&path=src/main/resources/models/model-v2.onnx" -Method Post -TimeoutSec 30 | Out-Null

$current = Invoke-RestMethod "$BaseUrl/admin/models/current"
Write-Host "  current version = $current"

# Snapshot hs_err BEFORE
$hsErrBefore = Get-ChildItem "hs_err_pid*.log" -ErrorAction SilentlyContinue |
    Measure-Object | Select-Object -ExpandProperty Count
$evictBefore = Get-CounterOrZero "model.evict.count"
Write-Host "  evict.count before = $evictBefore"
Write-Host "  hs_err files before = $hsErrBefore"

# Step 2: fire slow request in background
Hdr "Firing 10-second slow request against $current"

$slowJob = Start-Job -ScriptBlock {
    param($url, $body)
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    try {
        $r = Invoke-RestMethod -Uri $url -Method Post -Body $body -ContentType "application/json" -TimeoutSec 30
        [pscustomobject]@{
            outcome = "OK"
            elapsed = $sw.Elapsed.TotalMilliseconds
            detail  = "returned $($r.Length) floats"
        }
    } catch {
        [pscustomobject]@{
            outcome = "ERR"
            elapsed = $sw.Elapsed.TotalMilliseconds
            detail  = $_.Exception.Message
        }
    }
} -ArgumentList "$BaseUrl/infer/slow?sleepMs=10000", $body

Start-Sleep -Seconds 1

# Step 3: swap mid-flight
Hdr "Swapping to v2 while slow request is in flight"

$swSwap = [System.Diagnostics.Stopwatch]::StartNew()
try {
    $swapResult = Invoke-RestMethod -Uri "$BaseUrl/admin/models/swap?versionId=v2" -Method Post -TimeoutSec 30
    $swSwap.Stop()
    Write-Host "  swap succeeded in $([math]::Round($swSwap.Elapsed.TotalMilliseconds, 1)) ms - '$swapResult'" -ForegroundColor Green
} catch {
    $swSwap.Stop()
    Write-Host "  swap FAILED in $([math]::Round($swSwap.Elapsed.TotalMilliseconds, 1)) ms: $($_.Exception.Message)" -ForegroundColor Red
}

# Step 4: wait for slow request
Hdr "Waiting for slow request to resolve..."

Wait-Job $slowJob | Out-Null
$slowResult = Receive-Job $slowJob
Remove-Job $slowJob

Write-Host "  slow request outcome: $($slowResult.outcome)"
Write-Host "  slow request elapsed: $([math]::Round($slowResult.elapsed, 1)) ms"
Write-Host "  detail:               $($slowResult.detail)"

# Step 5: verify
Start-Sleep -Milliseconds 500
Hdr "Verification"

$evictAfter = Get-CounterOrZero "model.evict.count"
$quarantined = Get-CounterOrZero "model.quarantined.count"
$hsErrAfter = Get-ChildItem "hs_err_pid*.log" -ErrorAction SilentlyContinue |
    Measure-Object | Select-Object -ExpandProperty Count
$newHsErr = $hsErrAfter - $hsErrBefore

Write-Host "  evict.count after  = $evictAfter  (delta = $($evictAfter - $evictBefore))"
Write-Host "  quarantined.count  = $quarantined"
Write-Host "  new hs_err files   = $newHsErr"

# Step 6: interpretation
Hdr "Result interpretation"

$passed = $true
if ($slowResult.elapsed -gt 3000) {
    Write-Host "  FAIL: slow request took $([math]::Round($slowResult.elapsed,1)) ms - should abort in <3s" -ForegroundColor Red
    $passed = $false
}
if ($newHsErr -gt 0) {
    Write-Host "  FAIL: $newHsErr new hs_err files - crash occurred" -ForegroundColor Red
    $passed = $false
}
if ($quarantined -gt 0) {
    Write-Host "  WARN: quarantine fired $quarantined times" -ForegroundColor Yellow
}
if ($slowResult.outcome -eq "ERR" -and $slowResult.detail -match "503") {
    Write-Host "  INFO: slow request returned 503 (correct)" -ForegroundColor Green
} elseif ($slowResult.outcome -eq "ERR" -and $slowResult.detail -match "500") {
    Write-Host "  WARN: slow request returned 500, not 503 - exception path not translating to ModelRetiredException" -ForegroundColor Yellow
}

if ($passed) {
    Write-Host "  PASS: slow request aborted in $([math]::Round($slowResult.elapsed,1)) ms; no new crashes; eviction clean" -ForegroundColor Green
} else {
    Write-Host "  FAIL: see above" -ForegroundColor Red
}