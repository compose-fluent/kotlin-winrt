[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$ResultsDirectory,

    [Parameter(Mandatory = $true)]
    [string]$MarkdownOutput,

    [Parameter(Mandatory = $true)]
    [string]$JsonOutput
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'BenchmarkStatistics.ps1')

$runnerFiles = [ordered]@{
    "cppwinrt" = "cppwinrt.jsonl"
    "cswinrt" = "cswinrt.jsonl"
    "kotlin-native" = "kotlin-native.jsonl"
    "kotlin-jvm" = "kotlin-jvm.jsonl"
}

$recordsByRunner = [ordered]@{}
foreach ($entry in $runnerFiles.GetEnumerator()) {
    $path = Join-Path $ResultsDirectory $entry.Value
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        throw "Missing benchmark result for '$($entry.Key)': $path"
    }

    $records = @(
        Get-Content -LiteralPath $path |
            Where-Object { -not [string]::IsNullOrWhiteSpace($_) } |
            ForEach-Object { $_ | ConvertFrom-Json }
    )
    if ($records.Count -eq 0) {
        throw "Benchmark result '$path' contains no records."
    }
    foreach ($record in $records) {
        if ([int]$record.schemaVersion -notin @(3, 4)) {
            throw "Unsupported benchmark schema version '$($record.schemaVersion)' in '$path'."
        }
        if ([string]$record.runner -ne $entry.Key) {
            throw "Runner '$($record.runner)' in '$path' does not match expected runner '$($entry.Key)'."
        }
        $median = [double]$record.medianNsPerOp
        if ($median -le 0 -or [double]::IsNaN($median) -or [double]::IsInfinity($median)) {
            throw "Runner '$($entry.Key)' reported an invalid median for '$($record.scenario)': $median ns/op."
        }
        $null = Get-BenchmarkMeanNsPerOp $record
    }
    $recordsByRunner[$entry.Key] = $records
}

$referenceRecords = @($recordsByRunner["cppwinrt"])
$scenarioOrder = @($referenceRecords | ForEach-Object { [string]$_.scenario })
$uniqueScenarios = @($scenarioOrder | Select-Object -Unique)
if ($uniqueScenarios.Count -ne $scenarioOrder.Count) {
    throw "C++/WinRT result contains duplicate scenario records."
}

$referenceConfiguration = $referenceRecords[0]
$fixedWork = Get-BenchmarkFixedWork $referenceConfiguration
$recordsByScenario = [ordered]@{}
foreach ($runner in $runnerFiles.Keys) {
    $runnerRecords = @($recordsByRunner[$runner])
    $runnerScenarios = @($runnerRecords | ForEach-Object { [string]$_.scenario })
    if (@($runnerScenarios | Select-Object -Unique).Count -ne $runnerScenarios.Count) {
        throw "Runner '$runner' contains duplicate scenario records."
    }
    $difference = @(Compare-Object -ReferenceObject $scenarioOrder -DifferenceObject $runnerScenarios)
    if ($difference.Count -ne 0) {
        throw "Runner '$runner' did not execute the same scenario set as C++/WinRT."
    }

    $scenarioMap = [ordered]@{}
    foreach ($record in $runnerRecords) {
        if ([int]$record.warmupRounds -ne [int]$referenceConfiguration.warmupRounds -or
            [int]$record.measurementRounds -ne [int]$referenceConfiguration.measurementRounds -or
            [int]$record.minimumIterations -ne [int]$referenceConfiguration.minimumIterations -or
            (Get-BenchmarkFixedWork $record) -ne $fixedWork) {
            throw "Runner '$runner' used benchmark parameters that differ from C++/WinRT."
        }
        if (-not $fixedWork -and [int]$record.iterations -lt [Math]::Min(100000, [int]$record.minimumIterations)) {
            throw "Runner '$runner' calibrated '$($record.scenario)' below the requested minimum iteration count."
        }
        if ([int]$record.actualWarmupRounds -lt [int]$record.warmupRounds) {
            throw "Runner '$runner' warmed '$($record.scenario)' for fewer than the requested minimum rounds."
        }
        if ([int]$record.warmupRounds -gt 0 -and [long]$record.warmupOperations -le 0) {
            throw "Runner '$runner' reported no adaptive warmup operations for '$($record.scenario)'."
        }
        $scenarioMap[[string]$record.scenario] = $record
    }
    $recordsByScenario[$runner] = $scenarioMap
}

function Format-Number([double]$Value) {
    return $Value.ToString("0.00", [System.Globalization.CultureInfo]::InvariantCulture)
}

function Format-Ratio([double]$Value) {
    return $Value.ToString("0.000", [System.Globalization.CultureInfo]::InvariantCulture) + "x"
}

$rows = @()
foreach ($scenario in $scenarioOrder) {
    $cpp = $recordsByScenario["cppwinrt"][$scenario]
    $cs = $recordsByScenario["cswinrt"][$scenario]
    $kotlinNative = $recordsByScenario["kotlin-native"][$scenario]
    $kotlinJvm = $recordsByScenario["kotlin-jvm"][$scenario]

    $checksums = @(
        @(
            [long]$cpp.checksum,
            [long]$cs.checksum,
            [long]$kotlinNative.checksum,
            [long]$kotlinJvm.checksum
        ) | Select-Object -Unique
    )
    if ($checksums.Count -ne 1) {
        throw "Scenario '$scenario' produced different checksums across projections."
    }

    $cppMean = Get-BenchmarkMeanNsPerOp $cpp
    $csMean = Get-BenchmarkMeanNsPerOp $cs
    $nativeMean = Get-BenchmarkMeanNsPerOp $kotlinNative
    $jvmMean = Get-BenchmarkMeanNsPerOp $kotlinJvm
    $rows += [ordered]@{
        scenario = $scenario
        cppWinRTNsPerOp = $cppMean
        csWinRTNsPerOp = $csMean
        kotlinNativeNsPerOp = $nativeMean
        kotlinJvmNsPerOp = $jvmMean
        kotlinNativeVsCppWinRT = $nativeMean / $cppMean
        kotlinJvmVsCsWinRT = $jvmMean / $csMean
        csWinRTVsCppWinRT = $csMean / $cppMean
        batchDiagnostics = [ordered]@{
            cppwinrt = @{ medianNsPerOp = $cpp.medianNsPerOp; p95NsPerOp = $cpp.p95NsPerOp }
            cswinrt = @{ medianNsPerOp = $cs.medianNsPerOp; p95NsPerOp = $cs.p95NsPerOp }
            'kotlin-native' = @{ medianNsPerOp = $kotlinNative.medianNsPerOp; p95NsPerOp = $kotlinNative.p95NsPerOp }
            'kotlin-jvm' = @{ medianNsPerOp = $kotlinJvm.medianNsPerOp; p95NsPerOp = $kotlinJvm.p95NsPerOp }
        }
        checksum = [long]$cpp.checksum
    }
}

$runtimes = [ordered]@{}
foreach ($runner in $runnerFiles.Keys) {
    $runtimes[$runner] = [string]$recordsByRunner[$runner][0].runtime
}

$report = [ordered]@{
    schemaVersion = 4
    metric = 'meanNsPerOp'
    sampleScope = 'Total measured batch time / measured operations; batch median/p95 are not per-call percentiles. Deferred cleanup is outside measured batches.'
    generatedAtUtc = [DateTime]::UtcNow.ToString("O", [System.Globalization.CultureInfo]::InvariantCulture)
    configuration = [ordered]@{
        fixedWork = $fixedWork
        warmupRounds = [int]$referenceConfiguration.warmupRounds
        measurementRounds = [int]$referenceConfiguration.measurementRounds
        minimumIterations = [int]$referenceConfiguration.minimumIterations
        targetBatchMilliseconds = $(if ($fixedWork) { $null } else { 5 })
        minimumAdaptiveWarmupOperations = $(if ($fixedWork) { $null } else { 100000 })
        minimumAdaptiveWarmupMilliseconds = $(if ($fixedWork) { $null } else { 500 })
        maximumAdaptiveWarmupMilliseconds = $(if ($fixedWork) { $null } else { 1000 })
        warmupSettleRounds = $(if ($fixedWork) { 0 } else { 5 })
    }
    runtimes = $runtimes
    results = $rows
}

$markdown = @(
    "# WinRT Projection Benchmark",
    "",
    "All runners execute the selected scenarios from the 97-method .cswinrt/src/Benchmarks reference catalog and the documented supplemental catalog in x64 Release mode. Values are total measured batch time divided by measured operations (mean ns/op); lower is better. Batch median/p95 remain in JSON as diagnostics and do not measure individual-call latency. Deferred cleanup requires separate lifecycle measurements.",
    "",
    "- Fixed work: $fixedWork",
    "- Requested warmup rounds: $($referenceConfiguration.warmupRounds)",
    $(if ($fixedWork) { "- Exact requested batches; one validation operation; no calibration or adaptive warmup" } else { "- Adaptive mode: calibration targets 5 ms, capped at 100,000 operations; warmup reaches 100,000 operations and 500 ms, or 1,000 ms, then 5 settling batches. This does not guarantee JIT stabilization or equal lifecycle work." }),
    "- Measurement rounds: $($referenceConfiguration.measurementRounds)",
    "- Requested iterations per batch (exact in fixed mode, minimum subject to the cap in adaptive mode): $($referenceConfiguration.minimumIterations)",
    "",
    "| Scenario | C++/WinRT ns/op | CsWinRT ns/op | Kotlin/Native ns/op | Kotlin/JVM ns/op | K/N vs C++ | K/JVM vs Cs |",
    "| --- | ---: | ---: | ---: | ---: | ---: | ---: |"
)
foreach ($row in $rows) {
    $markdown += "| $($row.scenario) | $(Format-Number $row.cppWinRTNsPerOp) | $(Format-Number $row.csWinRTNsPerOp) | $(Format-Number $row.kotlinNativeNsPerOp) | $(Format-Number $row.kotlinJvmNsPerOp) | $(Format-Ratio $row.kotlinNativeVsCppWinRT) | $(Format-Ratio $row.kotlinJvmVsCsWinRT) |"
}
$markdown += @(
    "",
    "## Runtimes",
    ""
)
foreach ($runner in $runnerFiles.Keys) {
    $markdown += "- ``$runner``: $($runtimes[$runner])"
}
$markdownText = $markdown -join [Environment]::NewLine

foreach ($output in @($MarkdownOutput, $JsonOutput)) {
    $parent = Split-Path -Parent $output
    if (-not [string]::IsNullOrWhiteSpace($parent)) {
        New-Item -ItemType Directory -Path $parent -Force | Out-Null
    }
}
Set-Content -LiteralPath $MarkdownOutput -Value $markdownText -Encoding utf8
$report | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $JsonOutput -Encoding utf8

Write-Host "Benchmark report: $MarkdownOutput"
