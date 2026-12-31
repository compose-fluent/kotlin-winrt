[CmdletBinding()]
param(
    [Parameter(Mandatory)][string] $WinApp,
    [Parameter(Mandatory,ParameterSetName='Package')][string] $Package,
    [Parameter(Mandatory,ParameterSetName='Layout')][string] $Layout,
    [Parameter(Mandatory)][string] $Evidence,
    [string] $RestoreLock,
    [switch] $Profile,
    [ValidateSet('attach','elevated')][string] $ProfileMode = 'attach',
    [switch] $CaptureScreenshot,
    [switch] $RecordVideo
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$WinApp = (Resolve-Path -LiteralPath $WinApp).Path
$evidenceRoot = [IO.Directory]::CreateDirectory($Evidence).FullName
$work = [IO.Directory]::CreateTempSubdirectory('kotlin-winrt-gallery-')
$inputDir = Join-Path $work.FullName 'input'
$deployment = Join-Path $work.FullName 'AppX'
$process = $null
$capture = $null
$app = @()
$trace = Join-Path $evidenceRoot 'performance'
$registrationAttempted = $false
$startedAt = Get-Date
function Invoke-GalleryWinApp([string] $Log, [string[]] $Arguments) {
    $stderr = Join-Path $evidenceRoot "$Log.stderr.txt"
    $manifestBusy = "IO_SharingViolation_File, $(Join-Path $trace 'capture.json')"
    $perf = $Arguments[0] -eq 'perf' -and $Arguments[1] -in @('mark','stop','analyze')
    $request = $Arguments
    $attempt = 1
    while ($true) {
        $output = & $WinApp @request 2> $stderr
        $exit = $LASTEXITCODE
        if ($exit -eq 0) {
            if ($Arguments[1] -eq 'mark' -and $request[1] -eq 'status') {
                # A marker may have reached the worker before the CLI reported the lock.
                $state = $output -join [Environment]::NewLine | ConvertFrom-Json
                if ($state.id -ne $Arguments[2]) { throw "Unexpected performance capture for $Log." }
                if ($state.markers.name -cnotcontains $Arguments[4]) {
                    $request = $Arguments
                    continue
                }
            }
            break
        }
        if (!$perf -or $attempt -eq 5) { break }
        try { $failure = Get-Content -LiteralPath $stderr -Raw | ConvertFrom-Json } catch { break }
        if ($failure.code -cne 'performance_error' -or $failure.partialOutput -ne $false -or $failure.message -ne $manifestBusy) { break }
        Write-Warning "WinApp is updating capture.json during $Log. Retrying (attempt $($attempt + 1) of 5)."
        Start-Sleep -Milliseconds (150 * $attempt)
        $attempt++
        if ($Arguments[1] -eq 'mark') { $request = @('perf','status',$Arguments[2],'--json') }
    }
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
    $entry = $xml.Package.Applications.Application
    $uwp = $entry.EntryPoint -ne 'Windows.FullTrustApplication'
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
            if ($dep.Name -eq 'Microsoft.VCLibs.140.00') {
                $extension = Join-Path ${env:ProgramFiles(x86)} 'Microsoft SDKs/Windows Kits/10/ExtensionSDKs/Microsoft.VCLibs/14.0/Appx/Retail/x64'
                if (Test-Path -LiteralPath $extension) { $archives = @($archives) + @(Get-ChildItem -LiteralPath $extension -File -Filter '*.appx') }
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
    $registrationAttempted = $true
    if ($uwp) {
        $deployment = $inputDir
        Add-AppxPackage -Register (Join-Path $deployment 'AppxManifest.xml')
        $registered = Get-AppxPackage -Name $xml.Package.Identity.Name | Where-Object InstallLocation -eq $deployment
        if (!$registered) { throw 'Windows did not register the isolated UWP Gallery.' }
        Add-Type -Path (Join-Path $PSScriptRoot 'GalleryUwpActivation.cs')
        $candidate = Get-Process -Id ([GalleryUwpActivation]::Activate($registered.PackageFamilyName + '!' + $entry.Id, 'ContentDialog'))
    } else {
        $argsForRun = @('run',$inputDir,'--output-appx-directory',$deployment,'--devtools','off','--detach','--json','--args','ContentDialog')
        if ($Profile) { $argsForRun += @('--profile',$trace,'--profile-mode',$ProfileMode,'--profile-duration-sec','180','--profile-max-size-mib','48') }
        $launch = (Invoke-GalleryWinApp 'launch' $argsForRun) | ConvertFrom-Json
        $capture = $launch.profile.captureId
        if ($Profile -and !$capture) { throw 'WinApp did not start the requested Gallery performance recording.' }
        if ([int]$launch.ProcessId -le 0 -or !$launch.AUMID) { throw 'WinApp did not identify the launched Gallery.' }
        $candidate = Get-Process -Id $launch.ProcessId
    }
    $image = $candidate.Path
    if (!$image -or ![IO.Path]::GetFullPath($image).StartsWith($deployment + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
        throw 'WinApp returned a process outside the isolated Gallery layout.'
    }
    $process = $candidate
    # Hold the process handle throughout the test, including cleanup after a crash.
    [void]$process.Handle
    $app = @('--app',[string]$process.Id,'--json')
    [void](Invoke-GalleryWinApp 'window-ready' (@('ui','wait-for','NavigationViewControl','--timeout','60000') + $app))
    if ($capture) { [void](Invoke-GalleryWinApp 'navigation-start' @('perf','mark',$capture,'--name','navigation-start','--json')) }
    [void](Invoke-GalleryWinApp 'dialog-button' (@('ui','wait-for','ShowDialog','--timeout','20000') + $app))
    [void](Invoke-GalleryWinApp 'open-dialog' (@('ui','invoke','ShowDialog') + $app))
    [void](Invoke-GalleryWinApp 'dialog-open' (@('ui','wait-for','Cancel','--type','Button','--timeout','10000') + $app))
    [void](Invoke-GalleryWinApp 'dismiss-dialog' (@('ui','send-keys','space','--via','send-input','--target','Cancel') + $app))
    [void](Invoke-GalleryWinApp 'dialog-result' (@('ui','wait-for','User cancelled the dialog','--timeout','10000') + $app))
    function Open-GalleryNavigationItem([string]$id) {
        $item = (& $WinApp ui wait-for $id --timeout 1500 @app) | ConvertFrom-Json
        if (!$item.found) {
            if (!$item.timedOut) { throw "Could not find $id in the Gallery navigation pane." }
            $toggle = if ($uwp) { 'UWPPaneToggleButton' } else { 'PART_PaneToggleButton' }
            [void](Invoke-GalleryWinApp "open-pane-$id" (@('ui','invoke',$toggle) + $app))
        }
        [void](Invoke-GalleryWinApp "ready-$id" (@('ui','wait-for',$id,'--timeout','10000') + $app))
        [void](Invoke-GalleryWinApp "open-$id" (@('ui','invoke',$id) + $app))
    }
    Open-GalleryNavigationItem 'SettingsItem'
    [void](Invoke-GalleryWinApp 'settings-page' (@('ui','wait-for','themeModeComboBox','--timeout','20000') + $app))
    if ($capture) { [void](Invoke-GalleryWinApp 'navigation-end' @('perf','mark',$capture,'--name','navigation-end','--json')) }
    # All controls always overflows, even on large desktops where the Settings page fits.
    Open-GalleryNavigationItem 'All'
    [void](Invoke-GalleryWinApp 'all-controls' (@('ui','wait-for','ItemGridView','--timeout','20000') + $app))
    if ($capture) { [void](Invoke-GalleryWinApp 'scroll-start' @('perf','mark',$capture,'--name','scroll-start','--json')) }
    [void](Invoke-GalleryWinApp 'scroll-controls' (@('ui','scroll','ItemGridView','--to','bottom') + $app))
    [void](Invoke-GalleryWinApp 'return-to-top' (@('ui','scroll','ItemGridView','--to','top') + $app))
    if ($capture) {
        [void](Invoke-GalleryWinApp 'scroll-end' @('perf','mark',$capture,'--name','scroll-end','--json'))
        [void](Invoke-GalleryWinApp 'perf-stop' @('perf','stop',$capture,'--json'))
        $capture = $null
        foreach ($view in 'frames','parsing','resources') {
            [void](Invoke-GalleryWinApp "startup-$view" @('perf','analyze',$trace,'--view',$view,'--to-marker','navigation-start','--json'))
            foreach ($phase in 'navigation','scroll') {
                [void](Invoke-GalleryWinApp "$phase-$view" @('perf','analyze',$trace,'--view',$view,'--from-marker',"$phase-start",'--to-marker',"$phase-end",'--json'))
            }
        }
    }
    if ($CaptureScreenshot) {
        $png = Join-Path $evidenceRoot 'all-controls.png'
        [void](Invoke-GalleryWinApp 'all-controls-screenshot' (@('ui','screenshot','--output',$png) + $app))
        if ((Get-Item -LiteralPath $png).Length -eq 0) { throw 'Empty Gallery screenshot.' }
    }
} catch {
    $_.Exception.Message | Set-Content -LiteralPath (Join-Path $evidenceRoot 'failure.txt')
    if ($process -and !$process.HasExited) {
        & $WinApp ui screenshot @app --output (Join-Path $evidenceRoot 'failure.png') *> (Join-Path $evidenceRoot 'screenshot.json')
        & $WinApp ui inspect @app --depth 12 *> (Join-Path $evidenceRoot 'inspect.json')
        if ($RecordVideo) {
            # WinApp record holds the desktop interaction lock for the duration of the recording.
            & $WinApp ui record @app --duration-sec 5 --fps 5 --max-edge 960 --output (Join-Path $evidenceRoot 'failure.mp4') *> (Join-Path $evidenceRoot 'record.json')
        }
    } elseif ($process) {
        "Gallery exited with code $($process.ExitCode)." | Add-Content -LiteralPath (Join-Path $evidenceRoot 'failure.txt')
        Get-WinEvent -FilterHashtable @{LogName='Application'; StartTime=$startedAt} -ErrorAction SilentlyContinue |
            Where-Object { $_.Message -and $_.Message.Contains([IO.Path]::GetFileName($image)) } |
            Select-Object -First 5 TimeCreated,Id,Message | Out-String | Add-Content -LiteralPath (Join-Path $evidenceRoot 'failure.txt')
    }
    throw
} finally {
    try {
        if ($capture) { & $WinApp perf stop $capture --json *> (Join-Path $evidenceRoot 'perf-cleanup.json') }
        if ($process) {
            if (!$process.HasExited) { $process.Kill(); [void]$process.WaitForExit(10000) }
        }
        # A launch can fail after registration and before the CLI returns its PID.
        if ($registrationAttempted -and (Get-AppxPackage -Name $xml.Package.Identity.Name | Where-Object InstallLocation -eq $deployment)) {
            $unregister = if ($uwp) { @('--manifest',(Join-Path $deployment 'AppxManifest.xml')) } else { @($inputDir,'--output-appx-directory',$deployment) }
            [void](Invoke-GalleryWinApp 'unregister' (@('unregister') + $unregister + '--json'))
        }
        $work.Delete($true)
    } finally {
        if ($process) { $process.Dispose() }
    }
}
