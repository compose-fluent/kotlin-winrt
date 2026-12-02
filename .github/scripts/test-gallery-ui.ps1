[CmdletBinding()]
param(
    [Parameter(Mandatory)][string] $WinApp,
    [Parameter(Mandatory,ParameterSetName='Package')][string] $Package,
    [Parameter(Mandatory,ParameterSetName='Layout')][string] $Layout,
    [Parameter(Mandatory)][string] $Evidence,
    [string] $RestoreLock
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$WinApp = (Resolve-Path -LiteralPath $WinApp).Path
$evidenceRoot = [IO.Directory]::CreateDirectory($Evidence).FullName
$work = [IO.Directory]::CreateTempSubdirectory('kotlin-winrt-gallery-')
$inputDir = Join-Path $work.FullName 'input'
$deployment = Join-Path $work.FullName 'AppX'
$process = $null
$registrationAttempted = $false
$startedAt = Get-Date
function Invoke-GalleryWinApp([string] $Log, [string[]] $Arguments) {
    $output = & $WinApp @Arguments 2> (Join-Path $evidenceRoot "$Log.stderr.txt")
    $exit = $LASTEXITCODE
    $output | Set-Content -LiteralPath (Join-Path $evidenceRoot "$Log.json")
    if ($exit -ne 0) { throw "WinApp $Log failed ($exit). See $evidenceRoot." }
    $output -join [Environment]::NewLine
}
try {
    # Server 2022's inbox Appx module requires Windows PowerShell 5.1.
    Import-Module Appx -UseWindowsPowerShell -ErrorAction Stop -WarningAction SilentlyContinue
    if ($Package) {
        [void](Invoke-GalleryWinApp 'unpack' @('tool','makeappx','unpack','/p',(Resolve-Path -LiteralPath $Package).Path,'/d',$inputDir,'/o','--quiet'))
    } else {
        Copy-Item -LiteralPath (Resolve-Path -LiteralPath $Layout).Path -Destination $inputDir -Recurse
    }
    $xml = [xml](Get-Content -LiteralPath (Join-Path $inputDir 'AppxManifest.xml') -Raw)
    # The compiled resources.pri belongs to this identity. Hosted jobs have a fresh user profile.
    if (Get-AppxPackage -Name $xml.Package.Identity.Name) {
        throw "The Gallery identity is already registered. Run this test in a clean user session."
    }
    if ($RestoreLock) {
        . (Join-Path $PSScriptRoot 'gallery-packages.ps1')
        $lock = Get-Content -LiteralPath $RestoreLock -Raw | ConvertFrom-Json
        foreach ($dep in $xml.SelectNodes("/*[local-name()='Package']/*[local-name()='Dependencies']/*[local-name()='PackageDependency']")) {
            $installed = Get-AppxPackage -Name $dep.Name | Where-Object {
                $_.Publisher -eq $dep.Publisher -and [version]$_.Version -ge [version]$dep.MinVersion -and $_.Architecture -in @('X64','Neutral')
            }
            if ($installed) { continue }
            $archives = foreach ($nuget in $lock.packages) {
                $dir = Join-Path $lock.nuget_cache_dir ($nuget.name.ToLowerInvariant() + '/' + $nuget.version.ToLowerInvariant())
                if (!(Test-Path -LiteralPath $dir)) { continue }
                Get-ChildItem -LiteralPath $dir -Recurse -File | Where-Object Extension -in @('.appx','.msix')
            }
            $compatible = foreach ($archive in $archives) {
                $zip = [IO.Compression.ZipFile]::OpenRead($archive.FullName)
                try {
                    $manifest = Read-GalleryXml $zip 'AppxManifest.xml'
                    $id = $manifest.Package.Identity
                    if ($manifest.Package.Properties.Framework -eq 'true' -and $id.Name -ceq $dep.Name -and
                        $id.Publisher -ceq $dep.Publisher -and $id.ProcessorArchitecture -in @('x64','neutral') -and
                        [version]$id.Version -ge [version]$dep.MinVersion) {
                        [pscustomobject]@{ Path = $archive.FullName; Version = [version]$id.Version }
                    }
                } finally { $zip.Dispose() }
            }
            $framework = $compatible | Sort-Object Version -Descending | Select-Object -First 1
            if (!$framework) { throw "Missing Gallery framework $($dep.Name) $($dep.MinVersion)." }
            Add-AppxPackage -Path $framework.Path
        }
    }
    $argsForRun = @('run',$inputDir,'--output-appx-directory',$deployment,'--devtools','off','--detach','--json')
    $registrationAttempted = $true
    $launch = (Invoke-GalleryWinApp 'launch' $argsForRun) | ConvertFrom-Json
    if ([int]$launch.ProcessId -le 0 -or !$launch.AUMID) { throw 'WinApp did not identify the launched Gallery.' }
    $candidate = Get-Process -Id $launch.ProcessId
    $image = $candidate.Path
    if (!$image -or ![IO.Path]::GetFullPath($image).StartsWith($deployment + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
        throw 'WinApp returned a process outside the isolated Gallery layout.'
    }
    $process = $candidate
    # Hold the process handle throughout the test, including cleanup after a crash.
    [void]$process.Handle
    $app = @('--app',[string]$process.Id,'--json')
    [void](Invoke-GalleryWinApp 'window-ready' (@('ui','wait-for','NavigationViewControl','--timeout','60000') + $app))
    $settings = (& $WinApp ui wait-for SettingsItem --timeout 1500 @app) | ConvertFrom-Json
    if (!$settings.found) {
        if (!$settings.timedOut) { throw 'Could not inspect the Gallery navigation pane.' }
        [void](Invoke-GalleryWinApp 'open-navigation' (@('ui','invoke','PART_PaneToggleButton') + $app))
    }
    [void](Invoke-GalleryWinApp 'settings-ready' (@('ui','wait-for','SettingsItem','--timeout','10000') + $app))
    [void](Invoke-GalleryWinApp 'open-settings' (@('ui','invoke','SettingsItem') + $app))
    [void](Invoke-GalleryWinApp 'settings-page' (@('ui','wait-for','themeModeComboBox','--timeout','20000') + $app))
} catch {
    $_.Exception.Message | Set-Content -LiteralPath (Join-Path $evidenceRoot 'failure.txt')
    if ($process -and !$process.HasExited) {
        & $WinApp ui screenshot --app $process.Id --output (Join-Path $evidenceRoot 'failure.png') --json *> (Join-Path $evidenceRoot 'screenshot.json')
        & $WinApp ui inspect --app $process.Id --depth 12 --json *> (Join-Path $evidenceRoot 'inspect.json')
    } elseif ($process) {
        "Gallery exited with code $($process.ExitCode)." | Add-Content -LiteralPath (Join-Path $evidenceRoot 'failure.txt')
        Get-WinEvent -FilterHashtable @{LogName='Application'; StartTime=$startedAt} -ErrorAction SilentlyContinue |
            Where-Object { $_.Message -and $_.Message.Contains([IO.Path]::GetFileName($image)) } |
            Select-Object -First 5 TimeCreated,Id,Message | Out-String | Add-Content -LiteralPath (Join-Path $evidenceRoot 'failure.txt')
    }
    throw
} finally {
    try {
        if ($process) {
            if (!$process.HasExited) { $process.Kill(); [void]$process.WaitForExit(10000) }
            $process.Dispose()
        }
        # A launch can fail after registration and before the CLI returns its PID.
        if ($registrationAttempted) {
            Get-AppxPackage -Name $xml.Package.Identity.Name | Where-Object { $_.InstallLocation -eq $deployment } |
                ForEach-Object { Remove-AppxPackage -Package $_.PackageFullName }
        }
    } finally { $work.Delete($true) }
}
