[CmdletBinding()]
param(
    [string[]] $CompilerVersion = @('2.5.0'),
    [ValidateRange(1, 10000)] [int] $Processes = 10,
    [switch] $SelectNamespaces,
    [switch] $ProjectedReceiver,
    [switch] $CheckIdentity,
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
        foreach ($module in 'bindings', 'producer', 'reader', 'app', 'identity') {
            New-Item -ItemType Directory -Path "$consumer/$module" | Out-Null
            Copy-Item "$PSScriptRoot/$module/build.gradle.kts" -Destination "$consumer/$module"
            $sources = Join-Path $PSScriptRoot "$module/src"
            if (Test-Path -LiteralPath $sources) {
                Copy-Item -LiteralPath $sources -Recurse -Destination "$consumer/$module"
            }
        }
        $options = @('-p', $consumer, "-PcompilerVersion=$version", "-PtoolkitVersion=$($versions[0].Name)",
            "-PwinrtRepository=$artifacts", "-PselectNamespaces=$($SelectNamespaces.IsPresent.ToString().ToLowerInvariant())")
        if ($FreshCache) { $options += @('--gradle-user-home', "$work/cache-$version") }
        $tasks = $options + @(':app:runProjectedCalls', ':app:linkReleaseSharedMingwX64', '--profile')
        if ($CheckIdentity) { $tasks += ':bindings:publishAllPublicationsToFixtureRepository' }
        Invoke-FixtureGradle $tasks
        $dll = Get-Item -LiteralPath "$consumer/app/build/bin/mingwX64/releaseShared/winrt_probe.dll"
        Get-Content -LiteralPath "$consumer/app/build/kotlin-winrt/native-demand/releaseShared/demand-report.txt"
        Write-Host "Kotlin $version linked $($dll.Length) bytes"
        & dotnet "$hostProject/bin/Release/$framework/Host.dll" $dll.FullName $Processes
        if ($LASTEXITCODE -ne 0) { throw "Parallel first use failed on Kotlin $version." }
        if (!$CheckIdentity) { continue }

        # Resolve the completed Maven publication. Reuse the output path and remove
        # the last object use at the end to catch stale incremental factory decisions.
        foreach ($probe in 'construct', 'typed', 'erased', 'identity') {
            Invoke-FixtureGradle ($options + @("-PidentityProbe=$probe",
                ':identity:explainReleaseExecutableWinRTDemand', ':identity:linkReleaseExecutableMingwX64'))
            $output = "$consumer/identity/build/kotlin-winrt"
            $implementation = "$output/native-demand/releaseExecutable"
            $report = "$output/native-demand-reports/releaseExecutable"
            $facts = Get-Content -LiteralPath "$implementation/demand-report.txt"
            $closed = $probe -eq 'identity'
            if ("identity-only-link=$([int]$closed)" -notin $facts) {
                throw "Unexpected link policy for $probe on Kotlin $version."
            }
            $uri = Import-Csv -Delimiter "`t" -LiteralPath "$report/types.tsv" |
                Where-Object type -eq 'Windows.Foundation.Uri'
            $policy = if ($closed) { 'omit' } else { 'preserve' }
            $activation = $probe -in 'construct', 'erased'
            if (@($uri).Count -ne 1 -or $uri.'rcw-policy' -ne $policy -or
                $uri.'construction-demand' -ne $activation.ToString()) {
                throw "Unexpected Uri wrapping or activation demand for $probe on Kotlin $version."
            }
            $sources = @(Get-ChildItem -LiteralPath "$implementation/sources" -Recurse -File -Filter '*.kt')
            if (!$sources.Count) { throw "Missing implementation sources for $probe." }
            $factory = 'ComWrappersSupport\.register(InterfaceProjection|SealedRuntimeClass|RuntimeClass)Factory\('
            $registered = Select-String -LiteralPath $sources.FullName -Pattern $factory -Quiet
            if ($registered -eq $closed) { throw "Unexpected factory registration for $probe." }
            & "$consumer/identity/build/bin/mingwX64/releaseExecutable/winrt_identity.exe"
            if ($LASTEXITCODE -ne 0) { throw "Uri probe $probe failed on Kotlin $version." }
        }
    }
} finally {
    Pop-Location
}
