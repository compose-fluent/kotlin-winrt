#requires -Version 7.0
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'BenchmarkStatistics.ps1')

function Record([double[]]$Samples, [int]$Iterations = 100) {
    [pscustomobject]@{
        schemaVersion = 3; runner = 'kotlin-native'; runtime = 'aggregation-test'
        scenario = 'BatchDistribution'; warmupRounds = 1; actualWarmupRounds = 1
        warmupOperations = 100; measurementRounds = $Samples.Count
        minimumIterations = 1; iterations = $Iterations; checksum = 1
        samplesNsPerOp = $Samples; medianNsPerOp = 1.0; p95NsPerOp = 9.0
    }
}
function Assert-Close([double]$Actual, [double]$Expected) {
    if ([Math]::Abs($Actual - $Expected) -gt 1e-10) { throw "$Actual != $Expected" }
}
function Assert-Rejected($Record) {
    $rejected = $false
    try { $null = Get-BenchmarkMeanNsPerOp $Record } catch { $rejected = $true }
    if (-not $rejected) { throw 'Invalid samples were accepted.' }
}

# Six 100-operation batches regrouped into two 300-operation batches.
# Throughput is identical; batch medians need not be.
$fine = Record @(1, 1, 1, 1, 9, 9)
$coarse = Record @(1, (19.0 / 3)) 300
Assert-Close (Get-BenchmarkMeanNsPerOp $fine) (Get-BenchmarkMeanNsPerOp $coarse)
Assert-Close (Get-BenchmarkMeanNsPerOp $fine) (2200.0 / 600)
Assert-Rejected (Record @())
Assert-Rejected (Record @(1, [double]::NaN))
Assert-Rejected (Record @(1, [double]::PositiveInfinity))
Assert-Rejected (Record @(1, 0))
Assert-Rejected (Record @(1) 0)
$incomplete = Record @(1, 2)
$incomplete.measurementRounds = 3
Assert-Rejected $incomplete

# The faster workload has a worse batch median; both report paths must retain
# that diagnostic while comparing the full measured work (2 versus 2.6 ns/op).
$before = Record @(1, 1, 1, 1, 9)
$after = Record @(2, 2, 2, 2, 2)
$after.medianNsPerOp = 2.0
$after.p95NsPerOp = 2.0
$directory = Join-Path (Split-Path -Parent $PSScriptRoot) 'build/statistics-validation'
New-Item -ItemType Directory -Path $directory -Force | Out-Null
foreach ($side in @('before', 'after')) {
    $destination = Join-Path $directory $side
    New-Item -ItemType Directory -Path $destination -Force | Out-Null
    @{ resultCount = 2; forks = 2; runners = @('kotlin-native'); scenarios = @('BatchDistribution')
       mode = 'timing'; snapshot = @{} } | ConvertTo-Json -Depth 4 |
        Set-Content (Join-Path $destination 'run.json')
    $value = if ($side -eq 'before') { $before } else { $after }
    @(1, 2) | ForEach-Object {
        $row = @{ runner = 'kotlin-native'; scenario = 'BatchDistribution'; fork = $_; result = $value
           sampledPeakWorkingSetBytes = if ($side -eq 'before') { 1024 * $_ } else { $null }
           sampledPeakPrivateBytes = if ($side -eq 'before' -or $_ -eq 2) { 512 } else { $null } }
        if ($side -eq 'after') {
            $row.processPeakWorkingSetBytes = 2048 * $_
            $row.processPeakCommitBytes = 1024 * $_
        }
        $row | ConvertTo-Json -Compress -Depth 5
    } | Set-Content (Join-Path $destination 'measurements.jsonl')
}
$comparisonPath = Join-Path $directory 'comparison.json'
& (Join-Path $PSScriptRoot 'Compare-BenchmarkSnapshots.ps1') -Before (Join-Path $directory 'before') -After (Join-Path $directory 'after') -OutputPath $comparisonPath
$comparison = Get-Content $comparisonPath -Raw | ConvertFrom-Json
if ($comparison.schemaVersion -ne 2 -or $comparison.metric -ne 'meanNsPerOp') { throw 'Wrong comparison contract.' }
Assert-Close $comparison.results[0].beforeMeanNsPerOp 2.6
Assert-Close $comparison.results[0].afterOverBefore (2.0 / 2.6)
Assert-Close $comparison.results[0].afterMedianNsPerOp 2.0
Assert-Close $comparison.results[0].beforePeakWorkingSetBytes 1536
Assert-Close $comparison.results[0].beforePeakPrivateBytes 512
Assert-Close $comparison.results[0].afterProcessPeakWorkingSetBytes 3072
Assert-Close $comparison.results[0].afterProcessPeakCommitBytes 1536
if ($null -ne $comparison.results[0].beforeProcessPeakCommitBytes -or $null -ne $comparison.results[0].beforeProcessPeakWorkingSetBytes) {
    throw 'Historical records lack kernel memory peaks.'
}
if ($null -ne $comparison.results[0].afterPeakWorkingSetBytes -or $null -ne $comparison.results[0].afterPeakPrivateBytes) {
    throw 'A missing peak sample must leave its fork median unavailable.'
}

foreach ($runner in @('cppwinrt', 'cswinrt', 'kotlin-native', 'kotlin-jvm')) {
    $value = if ($runner.StartsWith('kotlin-')) { $after } else { $before }
    $value.runner = $runner
    $value | ConvertTo-Json -Compress | Set-Content (Join-Path $directory "$runner.jsonl")
}
$reportPath = Join-Path $directory 'report.json'
& (Join-Path $PSScriptRoot 'New-BenchmarkReport.ps1') -ResultsDirectory $directory -MarkdownOutput (Join-Path $directory 'report.md') -JsonOutput $reportPath
$report = Get-Content $reportPath -Raw | ConvertFrom-Json
if ($report.schemaVersion -ne 4 -or $report.metric -ne 'meanNsPerOp') { throw 'Wrong report contract.' }
Assert-Close $report.results[0].kotlinNativeVsCppWinRT (2.0 / 2.6)
Assert-Close $report.results[0].batchDiagnostics.cppwinrt.medianNsPerOp 1.0
Write-Host 'Validated fixed-work regrouping, invalid sample rejection, snapshot comparison and four-runner report.'

# Fixed-work records must preserve the exact requested execution contract.
$fixedRecord = Record @(2, 2) 100001
$fixedRecord.schemaVersion = 4
$fixedRecord.minimumIterations = 100001
$fixedRecord.warmupOperations = 100001
$fixedRecord | Add-Member NoteProperty fixedWork $true
$fixedRecord | Add-Member NoteProperty validationOperations 1L
$fixedRecord | Add-Member NoteProperty calibrationOperations 0L
$fixedRecord | Add-Member NoteProperty measurementOperations 200002L
Assert-Close (Get-BenchmarkMeanNsPerOp $fixedRecord) 2
foreach ($field in @('validationOperations', 'calibrationOperations', 'measurementOperations', 'warmupOperations', 'iterations', 'actualWarmupRounds')) {
    $invalid = $fixedRecord | ConvertTo-Json | ConvertFrom-Json
    $invalid.$field += 1
    Assert-Rejected $invalid
}
foreach ($runner in @('cppwinrt', 'cswinrt', 'kotlin-native', 'kotlin-jvm')) {
    $fixedRecord.runner = $runner
    $fixedRecord | ConvertTo-Json -Compress | Set-Content (Join-Path $directory "$runner.jsonl")
}
& (Join-Path $PSScriptRoot 'New-BenchmarkReport.ps1') -ResultsDirectory $directory -MarkdownOutput (Join-Path $directory 'fixed-report.md') -JsonOutput $reportPath
$fixedReport = Get-Content $reportPath -Raw | ConvertFrom-Json
if (-not $fixedReport.configuration.fixedWork -or $null -ne $fixedReport.configuration.targetBatchMilliseconds) {
    throw 'Fixed work reported as adaptive.'
}
$fixedRecord.fixedWork = $false
$fixedRecord.calibrationOperations = 200002L
$fixedRecord | ConvertTo-Json -Compress | Set-Content (Join-Path $directory 'kotlin-jvm.jsonl')
$mismatchRejected = $false
try {
    & (Join-Path $PSScriptRoot 'New-BenchmarkReport.ps1') -ResultsDirectory $directory -MarkdownOutput (Join-Path $directory 'mixed-report.md') -JsonOutput $reportPath
} catch { $mismatchRejected = $_.Exception.Message -like '*parameters that differ*' }
if (-not $mismatchRejected) { throw 'Report accepted mixed fixed/adaptive work.' }
$fixedRecord.runner = 'kotlin-native'
$fixedRecord.fixedWork = $true
$fixedRecord.calibrationOperations = 0L
$fixedRecord.minimumIterations = 1
$fixedRecord.iterations = 1
$fixedRecord.warmupOperations = 1L
$fixedRecord.measurementRounds = 5
$fixedRecord.measurementOperations = 5L
$fixedRecord.samplesNsPerOp = @(2, 2, 2, 2, 2)
@(1, 2) | ForEach-Object {
    @{ runner = 'kotlin-native'; scenario = 'BatchDistribution'; fork = $_; result = $fixedRecord
       sampledPeakWorkingSetBytes = 1024; sampledPeakPrivateBytes = 512 } | ConvertTo-Json -Compress -Depth 5
} | Set-Content (Join-Path $directory 'after/measurements.jsonl')
$mismatchRejected = $false
try {
    & (Join-Path $PSScriptRoot 'Compare-BenchmarkSnapshots.ps1') -Before (Join-Path $directory 'before') -After (Join-Path $directory 'after') -OutputPath $comparisonPath
} catch { $mismatchRejected = $_.Exception.Message -like '*Protocol/checksum mismatch*' }
if (-not $mismatchRejected) { throw 'Snapshot comparison accepted mixed fixed/adaptive work.' }
Write-Host 'Validated exact work counts, batches above adaptive cap, historical schema and mixed-mode rejection.'
