#requires -Version 7.0
[CmdletBinding()]
param(
    [string]$Snapshot = (Join-Path $PSScriptRoot '../build/benchmark-live'),
    [string]$OutputDirectory = (Join-Path $PSScriptRoot '../build/perf-active/timing'),
    [ValidateRange(1, 20)][int]$Forks = 3,
    [string[]]$Runners = @('kotlin-native', 'cppwinrt', 'cswinrt', 'kotlin-jvm'),
    [string[]]$Scenarios = @(),
    [ValidateRange(0, 10000)][int]$WarmupRounds = 8,
    [ValidateRange(1, 2147483647)][int]$MinimumIterations,
    [ValidateRange(1, 10000)][int]$MeasurementRounds = 25,
    [ValidateRange(1, 3600)][int]$TimeoutSeconds = 180,
    [ValidateSet('Normal', 'AboveNormal')][string]$ProcessPriority = 'Normal',
    [ValidateRange(-1, 63)][int]$MainThreadProcessor = -1,
    [switch]$Memory,
    [switch]$FixedWork,
    [switch]$NativeGcDiagnostics,
    [string]$PreviousNativeManifest,
    [switch]$KeepForkFiles,
    [string]$RepeatRunner
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'BenchmarkProcessCpu.ps1')
. (Join-Path $PSScriptRoot 'BenchmarkProcessLaunch.ps1')
. (Join-Path $PSScriptRoot 'BenchmarkRuntimeAssets.ps1')
if ($Memory -and $NativeGcDiagnostics) { throw 'Run heap-retention and Native GC diagnostics separately.' }
if (!$PSBoundParameters.ContainsKey('Snapshot') -and !(Test-Path -LiteralPath (Join-Path $Snapshot 'snapshot.json') -PathType Leaf)) {
    throw 'Prepare the in-place Kotlin/Native and C++/WinRT binaries with :winrt-benchmarks:benchmarkNativeInPlace.'
}
$Snapshot = (Resolve-Path -LiteralPath $Snapshot).Path
$manifest = Get-Content (Join-Path $Snapshot 'snapshot.json') -Raw | ConvertFrom-Json
$live = $null -ne $manifest.PSObject.Properties['inputHashes']
if ($PSBoundParameters.ContainsKey('PreviousNativeManifest')) {
    if (!$live) { throw 'PreviousNativeManifest requires a benchmarkNativeInPlace manifest.' }
    $saved = Get-Item -LiteralPath $PreviousNativeManifest
    $baseline = Get-Content -LiteralPath $saved.FullName -Raw | ConvertFrom-Json
    $previous = Get-Item -LiteralPath (Join-Path $saved.DirectoryName 'previous.exe')
    $native = $manifest.runners | Where-Object name -EQ 'kotlin-native'
    $priorNative = $baseline.runners | Where-Object name -EQ 'kotlin-native'
    foreach ($inputFile in $manifest.inputHashes.PSObject.Properties) {
        if ($inputFile.Name -eq $native.executable) { continue }
        if ($baseline.inputHashes.PSObject.Properties[$inputFile.Name].Value -ne $inputFile.Value) {
            throw "The baseline and live manifest must share the same benchmark inputs: $($inputFile.Name)"
        }
    }
    if (($baseline.scenarioVersions | ConvertTo-Json -Compress) -cne ($manifest.scenarioVersions | ConvertTo-Json -Compress)) {
        throw 'Workload versions differ between the previous and current builds.'
    }
    $priorHash = $baseline.inputHashes.PSObject.Properties[$priorNative.executable].Value
    $manifest.inputHashes | Add-Member -NotePropertyName $previous.FullName -NotePropertyValue $priorHash
    $manifest.runners += [pscustomobject]@{
        name = 'kotlin-native-previous'; executable = $previous.FullName
        arguments = $native.arguments; environment = $native.environment
        managedMemory = $native.managedMemory; revision = $baseline.revision; trackedChanges = $baseline.trackedChanges
    }
}
if ($live -and !$PSBoundParameters.ContainsKey('Runners')) { $Runners = @($manifest.runners.name) }
$nativeRunners = @('kotlin-native','kotlin-native-previous')
$controls = @{
    'kotlin-native-abi' = '--native-abi-control'
    'kotlin-native-prepared' = '--prepared-transfer-control'
    'kotlin-native-closed' = '--closed-publisher-control'
}
foreach ($name in $Runners) {
    if (!$controls.ContainsKey($name)) { continue }
    $option = $controls[$name]
    if (!$Scenarios.Count) { throw "Select the scenarios supported by $option --list-scenarios." }
    $control = ($manifest.runners | Where-Object name -EQ 'kotlin-native').psobject.Copy()
    $control.name = $name
    $control.arguments = @($control.arguments) + $option
    $manifest.runners += $control
    $nativeRunners += $name
}
if ($PSBoundParameters.ContainsKey('RepeatRunner')) {
    $source = $manifest.runners | Where-Object name -EQ $RepeatRunner
    if (!$source -or $RepeatRunner -notin $Runners) { throw "Select the runner to repeat: $RepeatRunner" }
    $repeat = $source.psobject.Copy()
    $repeat.name = "$RepeatRunner-repeat"
    if ($repeat.name -in $manifest.runners.name) { throw "Runner name already in use: $($repeat.name)" }
    $manifest.runners += $repeat
    $Runners += $repeat.name
    if ($RepeatRunner -in $nativeRunners) { $nativeRunners += $repeat.name }
}
if ($NativeGcDiagnostics -and !($Runners | Where-Object { $_ -in $nativeRunners })) { throw 'Native GC diagnostics require a Kotlin/Native runner.' }
if ($live) { Test-BenchmarkInputHashes $manifest }
foreach ($runner in $manifest.runners) {
    if (!(Test-Path -LiteralPath $runner.executable -PathType Leaf)) {
        throw "Snapshot executable is missing (the snapshot may have been cleaned). Rebuild it to run again: $($runner.executable)"
    }
}
$catalogPath = if ($live) { $manifest.catalog } else { Join-Path $Snapshot 'catalogs/kotlin-native.txt' }
$catalog = @(Get-Content -LiteralPath $catalogPath | Where-Object { $_ })
foreach ($name in $Scenarios) { if ($name -notin $catalog) { throw "Unknown scenario: $name" } }
foreach ($name in $Runners) { if ($name -notin $manifest.runners.name) { throw "Unknown runner: $name" } }
if ($Scenarios.Count -eq 0) { $Scenarios = $catalog }
$OutputDirectory = [IO.Path]::GetFullPath($OutputDirectory)
$output = [IO.Directory]::CreateDirectory($OutputDirectory)
if (($output.Attributes -band [IO.FileAttributes]::ReparsePoint) -or (Get-ChildItem -LiteralPath $OutputDirectory -Force | Select-Object -First 1)) {
    throw "Measurement output must be an empty directory: $OutputDirectory"
}
$measurements = Join-Path $OutputDirectory 'measurements.jsonl'
# Claim the empty slot before launching a process, including when two callers arrive together.
[IO.File]::Open($measurements, [IO.FileMode]::CreateNew).Dispose()
$resultCount = 0
for ($fork = 1; $fork -le $Forks; $fork++) {
    # Every runner occupies every position in a full cycle of 2 * runner-count forks.
    # Reversing the second half also balances each pair's execution order.
    $rotation = ($fork - 1) % $Runners.Count
    $order = @(for ($index = 0; $index -lt $Runners.Count; $index++) { $Runners[($index + $rotation) % $Runners.Count] })
    if ([int][Math]::Floor(($fork - 1) / $Runners.Count) % 2 -eq 1) { [array]::Reverse($order) }
    foreach ($scenario in $Scenarios) {
        foreach ($name in $order) {
            $runner = $manifest.runners | Where-Object name -EQ $name
            $stem = "$name-$scenario-$fork"
            $resultPath = Join-Path $OutputDirectory "$stem.jsonl"
            # Keep startup arguments identical across runners. Even output-path
            # strings can perturb a managed process's initial allocation layout.
            $runnerOutputPath = Join-Path $OutputDirectory 'current-result.jsonl'
            if (Test-Path -LiteralPath $runnerOutputPath) { Remove-Item -LiteralPath $runnerOutputPath }
            $start = [Diagnostics.ProcessStartInfo]::new([string]$runner.executable)
            $start.WorkingDirectory = Split-Path -Parent $runner.executable
            $start.UseShellExecute = $false
            $start.CreateNoWindow = $true
            $start.RedirectStandardOutput = $true
            $start.RedirectStandardError = $true
            foreach ($arg in $runner.arguments) { $start.ArgumentList.Add([string]$arg) }
            if ($FixedWork) { $start.ArgumentList.Add('--fixed-work') }
            if ($PSBoundParameters.ContainsKey('MinimumIterations')) {
                $start.ArgumentList.Add('--iterations')
                $start.ArgumentList.Add([string]$MinimumIterations)
            }
            foreach ($arg in @('--filter', $scenario, '--warmup-rounds', [string]$WarmupRounds, '--measurement-rounds',
                    [string]$MeasurementRounds, '--output', $runnerOutputPath)) { $start.ArgumentList.Add($arg) }
            if ($Memory -and $runner.managedMemory) { $start.ArgumentList.Add('--memory') }
            if ($NativeGcDiagnostics -and $name -in $nativeRunners) {
                $start.ArgumentList.Add('--native-gc-diagnostics')
            }
            foreach ($property in $runner.environment.PSObject.Properties) {
                $start.Environment[$property.Name] = [string]$property.Value
            }
            $launch = $null
            $affinity = $null
            $samples = [Collections.Generic.List[object]]::new()
            $watch = [Diagnostics.Stopwatch]::StartNew()
            try {
                $launch = [WinRTBenchmarkSuspendedProcess]::Create($start,
                    (Join-Path $OutputDirectory "$stem.stdout.txt"),
                    (Join-Path $OutputDirectory "$stem.stderr.txt"),
                    $MainThreadProcessor, [Diagnostics.ProcessPriorityClass]::$ProcessPriority)
                $process = $launch.Process
                $processHandle = $process.Handle
                $affinity = [pscustomobject]@{ processId=$process.Id; mainThreadId=$launch.MainThreadId
                    requestedProcessor=$MainThreadProcessor; processorGroup=$launch.ProcessorGroup
                    effectiveAffinityMask=$launch.EffectiveAffinityMask
                    configurationBeforeResume=$true; appliesTo='initial thread; process affinity unchanged' }
                if ($KeepForkFiles) { $affinity | ConvertTo-Json | Set-Content (Join-Path $OutputDirectory "$stem-affinity.json") }
                $launch.Resume()
                while (-not $process.WaitForExit(50)) {
                    if ($watch.Elapsed.TotalSeconds -gt $TimeoutSeconds) { throw "Timeout: $stem" }
                    $process.Refresh()
                    $samples.Add([pscustomobject]@{ milliseconds = $watch.Elapsed.TotalMilliseconds
                        workingSetBytes = $process.WorkingSet64; privateBytes = $process.PrivateMemorySize64 })
                }
                $watch.Stop()
                if ($process.ExitCode -ne 0) { throw "Runner failed ($($process.ExitCode)): $stem" }
                $peaks = $launch.ReadMemoryCounters()
                # Preserve each completed result before the next process starts.
                Move-Item -LiteralPath $runnerOutputPath -Destination $resultPath
                $resultText = [IO.File]::ReadAllText($resultPath).TrimEnd()
                $result = @($resultText -split '\r?\n' | ForEach-Object { $_ | ConvertFrom-Json })
                if ($result.Count -ne 1 -or $result[0].scenario -ne $scenario) { throw "Wrong result: $stem" }
                $record = [pscustomobject]@{ runner = $name; scenario = $scenario; fork = $fork; affinity = $affinity
                    elapsedMilliseconds = $watch.Elapsed.TotalMilliseconds; result = $result[0]
                    totalProcessCpuMillis = $process.TotalProcessorTime.TotalMilliseconds
                    totalProcessCpuCycles = [WinRTBenchmarkProcessCpu]::ReadCycles($processHandle)
                    processCpuScope = 'whole-process-all-threads-including-startup-and-runtime; cycles-are-raw-not-time'
                    processMemoryScope = 'whole process including startup and teardown; kernel peaks at exit; samples every 50ms'
                    processPeakWorkingSetBytes = $peaks.PeakWorkingSetSize.ToUInt64()
                    processPeakCommitBytes = $peaks.PeakPagefileUsage.ToUInt64()
                    sampledPeakWorkingSetBytes = if ($samples.Count) { ($samples.workingSetBytes | Measure-Object -Maximum).Maximum } else { $null }
                    sampledPeakPrivateBytes = if ($samples.Count) { ($samples.privateBytes | Measure-Object -Maximum).Maximum } else { $null }
                    samples = @($samples.ToArray()) }
                $record | ConvertTo-Json -Depth 12 -Compress | Add-Content -LiteralPath $measurements
                $resultCount++
                if (!$KeepForkFiles) {
                    Remove-Item -LiteralPath $resultPath
                    foreach ($suffix in 'stdout', 'stderr') {
                        $log = Get-Item -LiteralPath (Join-Path $OutputDirectory "$stem.$suffix.txt")
                        if ($log.Length -eq 0 -or ($suffix -eq 'stdout' -and [IO.File]::ReadAllText($log.FullName).TrimEnd() -ceq $resultText)) {
                            Remove-Item -LiteralPath $log.FullName
                        }
                    }
                }
                Write-Host "$fork/$Forks $name $scenario : $($result[0].medianNsPerOp) ns/op"
            } catch {
                if (!$KeepForkFiles -and $null -ne $affinity) {
                    $affinity | ConvertTo-Json | Set-Content (Join-Path $OutputDirectory "$stem-affinity.json")
                }
                throw
            } finally {
                if ($null -ne $launch) { $launch.Dispose() }
            }
        }
    }
}
if ($live) { Test-BenchmarkInputHashes $manifest }
[pscustomobject]@{ schemaVersion = 1; snapshot = $manifest; mode = $(if ($NativeGcDiagnostics) {'native-gc-diagnostic'} elseif ($Memory) {'memory-diagnostic'} else {'timing'})
    forks = $Forks; scenarios = $Scenarios; runners = $Runners; resultCount = $resultCount
    warmupRounds = $WarmupRounds; measurementRounds = $MeasurementRounds
    fixedWork = [bool]$FixedWork
    minimumIterationsOverride = $(if ($PSBoundParameters.ContainsKey('MinimumIterations')) { $MinimumIterations } else { $null })
    hostInfo = [pscustomobject]@{ os = [Environment]::OSVersion.VersionString; processors = [Environment]::ProcessorCount
        powershell = $PSVersionTable.PSVersion.ToString(); processPriority = $ProcessPriority
        mainThreadProcessor = $MainThreadProcessor; launch = 'created-suspended-configured-before-resume'
        runnerOrder = 'rotated-and-reversed' } } |
    ConvertTo-Json -Depth 12 | Set-Content (Join-Path $OutputDirectory 'run.json')
