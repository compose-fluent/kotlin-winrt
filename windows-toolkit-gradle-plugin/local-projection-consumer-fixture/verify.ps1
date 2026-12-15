[CmdletBinding()]
param(
    [string[]] $CompilerVersion = @('2.5.0'),
    [ValidateRange(1, 10000)] [int] $Processes = 10,
    [switch] $SelectNamespaces,
    [switch] $ProjectedReceiver,
    [switch] $FreshCache
)

$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$gradle = Join-Path $repo 'gradlew.bat'
$work = Join-Path ([IO.Path]::GetTempPath()) ("kwrt-" + [Guid]::NewGuid().ToString('N').Substring(0, 10))
$artifacts = Join-Path $work 'maven'
New-Item -ItemType Directory -Path $work | Out-Null
Write-Host "Isolated projection test in $work"

function Invoke-FixtureGradle([string[]] $Tasks) {
    & $gradle @Tasks --no-configuration-cache --console=plain --max-workers=2
    if ($LASTEXITCODE -ne 0) { throw "Gradle failed (exit $LASTEXITCODE)." }
}

Push-Location $repo
try {
    Invoke-FixtureGradle @('-p', 'windows-toolkit-gradle-plugin', 'publishToMavenLocal', "-Dmaven.repo.local=$artifacts")
    $group = Join-Path $artifacts 'io/github/compose-fluent'
    if (Get-ChildItem -LiteralPath $group -Directory -Filter 'winrt-projections-*') {
        throw 'The toolchain repository contains prebuilt bindings.'
    }
    $versions = @(Get-ChildItem -LiteralPath "$group/windows-toolkit-gradle-plugin" -Directory)
    if ($versions.Count -ne 1) { throw "Expected a single local toolkit version in $group" }

    $hostProject = Join-Path $work 'host'
    New-Item -ItemType Directory -Path $hostProject | Out-Null
    Copy-Item "$PSScriptRoot/host/Program.cs", "$PSScriptRoot/host/Host.csproj" -Destination $hostProject
    $framework = if ($ProjectedReceiver) { 'net10.0-windows10.0.19041.0' } else { 'net10.0' }
    $hostOptions = if ($ProjectedReceiver) { '-p:ProjectedReceiver=true' } else { "-p:RestoreSources=$hostProject" }
    & dotnet build "$hostProject/Host.csproj" -c Release $hostOptions
    if ($LASTEXITCODE -ne 0) { throw 'Cannot build the .NET 10 first-use host.' }

    foreach ($version in $CompilerVersion) {
        if ($version -notmatch '^\d+\.\d+\.\d+$') { throw "Expected a Kotlin compiler version, got $version" }
        $consumer = Join-Path $work $version
        Write-Host "Consumer $consumer using $artifacts"
        New-Item -ItemType Directory -Path $consumer | Out-Null
        Copy-Item "$PSScriptRoot/*.gradle.kts", "$PSScriptRoot/gradle.properties" -Destination $consumer
        foreach ($module in 'bindings', 'producer', 'reader', 'app') {
            New-Item -ItemType Directory -Path "$consumer/$module" | Out-Null
            Copy-Item "$PSScriptRoot/$module/build.gradle.kts" -Destination "$consumer/$module"
            $sources = Join-Path $PSScriptRoot "$module/src"
            if (Test-Path -LiteralPath $sources) {
                Copy-Item -LiteralPath $sources -Recurse -Destination "$consumer/$module"
            }
        }
        $tasks = @('-p', $consumer, "-PcompilerVersion=$version", "-PtoolkitVersion=$($versions[0].Name)",
            "-PwinrtRepository=$artifacts", "-PselectNamespaces=$($SelectNamespaces.IsPresent.ToString().ToLowerInvariant())",
            ':app:runProjectedCalls', ':app:linkReleaseSharedMingwX64', '--profile')
        if ($FreshCache) { $tasks += @('--gradle-user-home', "$work/cache-$version") }
        Invoke-FixtureGradle $tasks
        $dll = Get-Item -LiteralPath "$consumer/app/build/bin/mingwX64/releaseShared/winrt_probe.dll"
        Get-Content -LiteralPath "$consumer/app/build/kotlin-winrt/native-demand/releaseShared/demand-report.txt"
        Write-Host "Kotlin $version linked $($dll.Length) bytes"
        & dotnet "$hostProject/bin/Release/$framework/Host.dll" $dll.FullName $Processes
        if ($LASTEXITCODE -ne 0) { throw "Parallel first use failed on Kotlin $version." }
    }
} finally {
    Pop-Location
}
