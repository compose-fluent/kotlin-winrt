#requires -Version 7.0
param([Parameter(Mandatory)][string]$OutputDirectory)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'BenchmarkProcessLaunch.ps1')
if (Test-Path -LiteralPath $OutputDirectory) { throw 'Use a new test output directory.' }
$OutputDirectory = [IO.Path]::GetFullPath($OutputDirectory)
[void][IO.Directory]::CreateDirectory($OutputDirectory)
$working = Join-Path $OutputDirectory 'working directory'
[void][IO.Directory]::CreateDirectory($working)
$probe = Join-Path $OutputDirectory 'child probe.ps1'
@'
param([string]$ReportPath, [Parameter(ValueFromRemainingArguments)][AllowEmptyString()][string[]]$ProbeArguments)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
[IO.File]::WriteAllText($ReportPath, ([ordered]@{
    arguments = @($ProbeArguments); directory = (Get-Location).Path
    probeEnvironment = $env:KOTLIN_WINRT_LAUNCH_PROBE
} | ConvertTo-Json -Depth 5))
[Console]::Out.WriteLine('probe stdout')
[Console]::Error.WriteLine('probe stderr')
exit 23
'@ | Set-Content -LiteralPath $probe -Encoding utf8
$marker = Join-Path $working 'entered.json'
$probeArguments = @('', 'with spaces', '汉字 Ω', 'literal "quote"', 'C:\trailing\', 'dollar $ and backtick ' + [char]96)
$start = [Diagnostics.ProcessStartInfo]::new((Get-Process -Id $PID).Path)
$start.UseShellExecute = $false
$start.WorkingDirectory = $working
foreach ($arg in @('-NoLogo', '-NoProfile', '-File', $probe, $marker) + $probeArguments) { $start.ArgumentList.Add($arg) }
$start.Environment['KOTLIN_WINRT_LAUNCH_PROBE'] = 'configured-before-entry'
$allowed = (Get-Process -Id $PID).ProcessorAffinity.ToInt64()
$processor = 0
while (($allowed -band (1L -shl $processor)) -eq 0) { $processor++ }
$stdout = Join-Path $OutputDirectory 'completed.stdout.txt'
$stderr = Join-Path $OutputDirectory 'completed.stderr.txt'
$launch = [WinRTBenchmarkSuspendedProcess]::Create($start, $stdout, $stderr, $processor, 'AboveNormal')
try {
    Start-Sleep -Milliseconds 100
    if (Test-Path -LiteralPath $marker) { throw 'Child entered before Resume.' }
    if ($launch.Resumed -or $launch.Process.HasExited) { throw 'Child is not suspended and alive.' }
    if ($launch.EffectiveAffinityMask -ne (1UL -shl $processor)) { throw 'Initial thread affinity mismatch.' }
    if ($launch.Process.ProcessorAffinity.ToInt64() -ne $allowed) { throw 'Process affinity changed.' }
    if ($launch.Process.PriorityClass -ne 'AboveNormal') { throw 'Priority was not set before Resume.' }
    $initialThread = $launch.MainThreadId
    $launch.Resume()
    if (-not $launch.Process.WaitForExit(15000)) { throw 'Child completion timeout.' }
    if ($launch.Process.ExitCode -ne 23) { throw 'Exit code was not preserved.' }
    $peaks = $launch.ReadMemoryCounters()
    if (!$peaks.PeakWorkingSetSize.ToUInt64() -or !$peaks.PeakPagefileUsage.ToUInt64()) {
        throw 'Missing post-exit kernel memory counters.'
    }
} finally { $launch.Dispose() }
$report = Get-Content -LiteralPath $marker -Raw | ConvertFrom-Json
if ($report.directory -ne $working -or $report.probeEnvironment -ne 'configured-before-entry') { throw 'Child context mismatch.' }
if ($report.arguments.Count -ne $probeArguments.Count) { throw 'Argument count mismatch.' }
for ($i = 0; $i -lt $probeArguments.Count; $i++) {
    if ($report.arguments[$i] -cne $probeArguments[$i]) { throw "Argument quoting mismatch at $i." }
}
if ((Get-Content -LiteralPath $stdout -Raw).Trim() -ne 'probe stdout') { throw 'stdout mismatch.' }
if ((Get-Content -LiteralPath $stderr -Raw).Trim() -ne 'probe stderr') { throw 'stderr mismatch.' }

# Dispose must terminate this owned, still-suspended process without executing it.
$start.ArgumentList[4] = Join-Path $working 'must-not-enter.json'
$abandoned = [WinRTBenchmarkSuspendedProcess]::Create($start,
    (Join-Path $OutputDirectory 'abandoned.stdout.txt'), (Join-Path $OutputDirectory 'abandoned.stderr.txt'), $processor, 'Normal')
$abandonedId = $abandoned.Process.Id
$abandoned.Dispose()
$remaining = Get-Process -Id $abandonedId -ErrorAction SilentlyContinue
if ($null -ne $remaining -and -not $remaining.HasExited) { throw 'Owned suspended process survived disposal.' }
if (Test-Path -LiteralPath $start.ArgumentList[4]) { throw 'Disposed suspended child executed.' }

$missing = [Diagnostics.ProcessStartInfo]::new((Join-Path $OutputDirectory 'missing.exe'))
$missing.UseShellExecute = $false
$missing.WorkingDirectory = $working
$failed = $false
try {
    $unexpected = [WinRTBenchmarkSuspendedProcess]::Create($missing,
        (Join-Path $OutputDirectory 'failed.stdout.txt'), (Join-Path $OutputDirectory 'failed.stderr.txt'), $processor, 'Normal')
    $unexpected.Dispose()
} catch {
    if ($_.Exception.InnerException -isnot [ComponentModel.Win32Exception] -or $_.Exception.InnerException.NativeErrorCode -ne 2) { throw }
    $failed = $true
}
if (-not $failed) { throw 'Missing executable did not fail.' }
$closed = [IO.File]::Open((Join-Path $OutputDirectory 'failed.stdout.txt'), 'Open', 'ReadWrite', 'None')
$closed.Dispose()
# Existing observations are immutable: an accidental reused path must fail before launch.
$reused = $false
try {
    $unexpected = [WinRTBenchmarkSuspendedProcess]::Create($start, $stdout,
        (Join-Path $OutputDirectory 'must-not-create.stderr.txt'), $processor, 'Normal')
    $unexpected.Dispose()
} catch {
    if ($_.Exception.InnerException -isnot [ComponentModel.Win32Exception] -or $_.Exception.InnerException.NativeErrorCode -ne 80) { throw }
    $reused = $true
}
if (-not $reused -or (Get-Content -LiteralPath $stdout -Raw).Trim() -ne 'probe stdout') { throw 'Existing output was not preserved.' }
if (Test-Path -LiteralPath (Join-Path $OutputDirectory 'must-not-create.stderr.txt')) { throw 'Output creation continued after failure.' }
[ordered]@{ validated=$true; checks=@('pre-entry barrier','initial-thread affinity','unchanged process affinity',
    'priority before entry','argument quoting','environment','working directory','stdout','stderr','nonzero exit',
    'dispose suspended child','failed launch cleanup','immutable output paths'); processor=$processor; initialThreadId=$initialThread } |
    ConvertTo-Json -Depth 5 | Set-Content (Join-Path $OutputDirectory 'validation.json')
Write-Host 'Benchmark launch contract checks passed.'
