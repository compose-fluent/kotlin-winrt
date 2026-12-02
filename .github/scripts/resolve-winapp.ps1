[CmdletBinding()]
param([Parameter(Mandatory)][string] $Directory)
$ErrorActionPreference = 'Stop'
$pin = Get-Content (Join-Path $PSScriptRoot '../../windows-toolkit-gradle-plugin/src/main/resources/winapp-cli.properties') -Raw | ConvertFrom-StringData
$root = [IO.Directory]::CreateDirectory($Directory).FullName
$nupkg = Join-Path $root "winapp.$($pin.version).nupkg"
$id = 'microsoft.windows.sdk.buildtools.winapp'
if (!(Test-Path -LiteralPath $nupkg)) {
    Invoke-WebRequest "https://api.nuget.org/v3-flatcontainer/$id/$($pin.version)/$id.$($pin.version).nupkg" -OutFile $nupkg
}
if ((Get-FileHash -LiteralPath $nupkg -Algorithm SHA512).Hash -ne $pin.sha512) { throw 'WinApp NuGet package checksum mismatch.' }
$rid = [Runtime.InteropServices.RuntimeInformation]::OSArchitecture.ToString().ToLowerInvariant()
$prefix = "tools/win-$rid/"
$zip = [IO.Compression.ZipFile]::OpenRead($nupkg)
try {
    foreach ($entry in $zip.Entries.Where({ $_.FullName.StartsWith($prefix) -and $_.Name })) {
        [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, (Join-Path $root $entry.Name), $true)
    }
} finally { $zip.Dispose() }
$exe = Join-Path $root 'winapp.exe'
if ((& $exe --version) -ne $pin.version -or $LASTEXITCODE -ne 0) { throw 'Could not resolve the pinned WinApp CLI.' }
$exe
