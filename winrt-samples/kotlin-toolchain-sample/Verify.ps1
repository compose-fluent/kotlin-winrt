#requires -Version 7.3
[CmdletBinding()]
param(
    [string] $WinMD,
    [switch] $SkipPublication,
    [string] $Repository
)

$ErrorActionPreference = 'Stop'
if (-not $IsWindows) { throw 'Windows x64 is required.' }
if (-not $WinMD) {
    $kits = (Get-ItemProperty 'HKLM:\SOFTWARE\WOW6432Node\Microsoft\Windows Kits\Installed Roots').KitsRoot10
    $WinMD = Join-Path $kits 'UnionMetadata\10.0.26100.0\Windows.winmd'
}
$WinMD = (Resolve-Path -LiteralPath $WinMD).Path
if ($SkipPublication -and -not $Repository) { throw 'Supply -Repository with -SkipPublication.' }

function Invoke-KotlinToolchain {
    & .\kotlin.bat @args 2>&1 | ForEach-Object { "$_" }
    if ($LASTEXITCODE) { throw "kotlin $args failed ($LASTEXITCODE)" }
}

$workspace = [IO.Directory]::CreateTempSubdirectory('winrt-kt-').FullName
$previousOptions = $env:KOTLIN_CLI_JAVA_OPTIONS
$previousJava = $env:KOTLIN_CLI_JAVA_HOME
Push-Location
try {
    if ($Repository) {
        $Repository = [IO.Path]::GetFullPath($Repository, $PWD.Path)
    } else {
        $Repository = Join-Path $workspace 'repository'
    }
    Set-Location (Join-Path $PSScriptRoot '..\..')
    if (-not $SkipPublication) {
        $modules = @(
            'winrt-runtime:contracts', 'winrt-runtime', 'winrt-authoring',
            'winrt-compiler-plugin:callsite-contract', 'winrt-compiler-plugin:callsite-lowering',
            'winrt-compiler-plugin', 'winrt-metadata', 'winrt-generator', 'winrt-projections:windows-sdk'
        )
        $tasks = $modules | ForEach-Object { ':' + $_ + ':publishAllPublicationsToIdeToolchainRepository' }
        & .\gradlew.bat @tasks '-Pkotlin.publicationFormat=KOTLIN_ARCHIVE' '-Pwinrt.releaseTag=v0.1.0-b16' `
            "-Pwinrt.ide.repository=$Repository" --no-configuration-cache --max-workers=3
        if ($LASTEXITCODE) { throw "Local KAR publication failed ($LASTEXITCODE)" }
    }

    $group = Join-Path $Repository 'io\github\compose-fluent'
    foreach ($artifact in 'winrt-runtime', 'winrt-runtime-contracts', 'winrt-authoring', 'winrt-projections-windows-sdk') {
        $version = if ($artifact -eq 'winrt-projections-windows-sdk') { '10.0.26100.0' } else { '0.1.0-b16' }
        $base = Join-Path $group "$artifact\$version\$artifact-$version"
        Get-Item -LiteralPath "$base.kar.xz", "$base.module" | Select-Object Name, Length
    }

    # Run a clean copy so incremental compilation cannot hide the diagnostic probe.
    Set-Location $workspace
    Copy-Item "$PSScriptRoot\kotlin.bat", "$PSScriptRoot\project.yaml" .
    foreach ($module in 'shared', 'jvm-app', 'windows-app', 'winrt') {
        Copy-Item "$PSScriptRoot\$module" . -Recurse
    }
    New-Item -ItemType Directory .kotlin\sdk | Out-Null
    Copy-Item -LiteralPath $WinMD -Destination .kotlin\sdk\Windows.winmd
    $env:KOTLIN_CLI_JAVA_HOME = $env:JAVA_HOME
    $env:KOTLIN_CLI_JAVA_OPTIONS = $previousOptions + ' "-Dmaven.repo.local=' + $Repository.Replace('\', '/') + '"'

    Invoke-KotlinToolchain --version | Tee-Object -Variable cli
    if ("$cli" -notmatch 'Kotlin Toolchain version 0\.15\.0 ') { throw 'Expected Kotlin Toolchain 0.15.0' }

    # A compile-only use in this temporary copy must trigger the WinRT FIR checker.
    @'
package io.github.composefluent.winrt.samples.toolchain

import io.github.composefluent.winrt.runtime.WinRTSupportedOSPlatform

@WinRTSupportedOSPlatform("windows10.0.22621.0")
private fun requires22621() = windowsSmoke()

private fun checkMinimum() = requires22621()
'@ | Set-Content shared\src\MinimumProbe.kt

    foreach ($target in 'jvm', 'mingwX64') {
        $app = if ($target -eq 'jvm') { 'jvm-app' } else { 'windows-app' }
        Invoke-KotlinToolchain build -m $app -p $target | Tee-Object -Variable buildLog
        if ("$buildLog" -notmatch 'requires22621.*minimum configured Windows version is 10\.0\.19041\.0') {
            throw "Missing WinRT FIR diagnostic on $target"
        }
        $runArgs = @('run', '-m', $app)
        if ($target -eq 'jvm') {
            $runArgs += '--jvm-args=--enable-native-access=ALL-UNNAMED'
            $uri = Get-ChildItem build -Recurse -Filter Uri.class | Where-Object FullName -Like '*\windows\foundation\Uri.class'
            $bytecode = & "$env:JAVA_HOME\bin\javap.exe" -c $uri.FullName
            if ($LASTEXITCODE -or "$bytecode" -notmatch 'getHost\(\).*?winRTJvmGetString' -or
                "$bytecode" -match 'winRTProjectionCallSiteArguments') {
                throw 'Expected lowered calls in the generated Uri class'
            }
            Write-Output 'Verified generated Uri bytecode'
        }
        Invoke-KotlinToolchain test -m shared -p $target | Tee-Object -Variable testLog
        if ("$testLog" -notmatch 'Passed roundTrip') { throw "Smoke test did not pass on $target" }
        Invoke-KotlinToolchain @runArgs | Tee-Object -Variable runLog
        if ("$runLog" -notlike "*$target example.org WinRT #FF336699 length=5.0 bytes=4*") {
            throw "Unexpected WinRT output on $target"
        }
    }
} finally {
    Pop-Location
    $env:KOTLIN_CLI_JAVA_OPTIONS = $previousOptions
    $env:KOTLIN_CLI_JAVA_HOME = $previousJava
    if ((Split-Path $workspace) -eq [IO.Path]::GetTempPath().TrimEnd('\') -and
        (Split-Path $workspace -Leaf) -like 'winrt-kt-*') {
        Remove-Item -LiteralPath $workspace -Recurse -Force
    }
}
