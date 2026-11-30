# Every sample averages the same number of operations. Its arithmetic mean is
# total measured batch time / total measured operations, including GC work that
# falls inside a measured batch. Batch median/p95 are not per-call percentiles.
function Get-BenchmarkFixedWork($Record) {
    if ([int]$Record.schemaVersion -eq 3) { return $false }
    if ([int]$Record.schemaVersion -ne 4 -or $Record.fixedWork -isnot [bool]) {
        throw "Unsupported benchmark protocol for '$($Record.scenario)'."
    }
    return [bool]$Record.fixedWork
}

function Assert-BenchmarkWork($Record) {
    $fixed = Get-BenchmarkFixedWork $Record
    if ([int]$Record.schemaVersion -eq 3) { return }
    if ([long]$Record.validationOperations -ne 1 -or [long]$Record.calibrationOperations -lt 0 -or
        [long]$Record.measurementOperations -ne [long]$Record.measurementRounds * [long]$Record.iterations) {
        throw "Invalid operation accounting for '$($Record.scenario)'."
    }
    if ($fixed -and (
        [long]$Record.calibrationOperations -ne 0 -or
        [int]$Record.iterations -ne [int]$Record.minimumIterations -or
        [int]$Record.actualWarmupRounds -ne [int]$Record.warmupRounds -or
        [long]$Record.warmupOperations -ne [long]$Record.warmupRounds * [long]$Record.iterations)) {
        throw "Fixed-work operation mismatch for '$($Record.scenario)'."
    }
}

function Get-BenchmarkMeanNsPerOp($Record) {
    Assert-BenchmarkWork $Record
    $samples = @($Record.samplesNsPerOp)
    if ($samples.Count -eq 0 -or $samples.Count -ne $Record.measurementRounds -or $Record.iterations -le 0) {
        throw "Incomplete batch samples for '$($Record.scenario)'."
    }
    $total = 0.0
    foreach ($sample in $samples) {
        $value = [double]$sample
        if ($null -eq $sample -or $value -le 0 -or [double]::IsNaN($value) -or [double]::IsInfinity($value)) {
            throw "Invalid batch sample for '$($Record.scenario)': $sample."
        }
        $total += $value
    }
    $mean = $total / $samples.Count
    if ([double]::IsInfinity($mean)) { throw "Batch sample sum overflow for '$($Record.scenario)'." }
    return $mean
}
