#requires -Version 7.0
[CmdletBinding()]
param([string]$BuildDirectory = (Join-Path $PSScriptRoot '../build'))

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'BenchmarkRuntimeAssets.ps1')

$build = (Resolve-Path -LiteralPath $BuildDirectory).Path
$slot = Join-Path $build 'perf-active'
$native = Join-Path $build 'bin/mingwX64/releaseExecutable/winrt-benchmarks.exe'
$live = Join-Path $build 'benchmark-live/snapshot.json'
$saved = Join-Path $slot 'previous.json'
$previous = Join-Path $slot 'previous.exe'

$resume = Test-Path -LiteralPath $saved
if ((Test-Path -LiteralPath $previous) -or ($resume -and (Test-Path -LiteralPath $live))) {
    throw "The previous benchmark slot is occupied: $slot"
}
# Moving the manifest first leaves the measured executable usable if the move
# is interrupted. A retry verifies its hash against the already reserved manifest.
$source = if ($resume) { $saved } else { $live }
$manifest = Get-Content -LiteralPath $source -Raw | ConvertFrom-Json
$runners = @($manifest.runners | Where-Object name -EQ 'kotlin-native')
if ($runners.Count -ne 1 -or [IO.Path]::GetFullPath($runners[0].executable) -ne [IO.Path]::GetFullPath($native) -or
    !$manifest.inputHashes.PSObject.Properties[$runners[0].executable]) {
    throw "Expected the in-place Kotlin/Native release runner in $source"
}
Test-BenchmarkInputHashes $manifest
[void][IO.Directory]::CreateDirectory($slot)
if (!$resume) { [IO.File]::Move($live, $saved) }
[IO.File]::Move($native, $previous)
$saved
