[CmdletBinding()]
param([Parameter(Mandatory)][string] $Directory)
$ErrorActionPreference = 'Stop'
$pin = Get-Content (Join-Path $PSScriptRoot '../../windows-toolkit-gradle-plugin/src/main/resources/winapp-cli.properties') -Raw | ConvertFrom-StringData
$expectedVersion = $pin.version.Trim()
$expectedSha512 = $pin.sha512.Trim()
$root = [IO.Directory]::CreateDirectory($Directory).FullName
$nupkg = Join-Path $root "winapp.$expectedVersion.nupkg"
$id = 'microsoft.windows.sdk.buildtools.winapp'
if (!(Test-Path -LiteralPath $nupkg)) {
    Invoke-WebRequest "https://api.nuget.org/v3-flatcontainer/$id/$expectedVersion/$id.$expectedVersion.nupkg" -OutFile $nupkg
}
if ((Get-FileHash -LiteralPath $nupkg -Algorithm SHA512).Hash -ne $expectedSha512) { throw 'WinApp NuGet package checksum mismatch.' }
$rid = [Runtime.InteropServices.RuntimeInformation]::OSArchitecture.ToString().ToLowerInvariant()
$prefix = "tools/win-$rid/"
$zip = [IO.Compression.ZipFile]::OpenRead($nupkg)
try {
    foreach ($entry in $zip.Entries.Where({ $_.FullName.Replace('\', '/').StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase) -and $_.Name })) {
        [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, (Join-Path $root $entry.Name), $true)
    }
} finally { $zip.Dispose() }
$exe = Join-Path $root 'winapp.exe'
if (!(Test-Path -LiteralPath $exe)) { throw "Pinned WinApp CLI executable was not extracted from ${prefix}: $exe" }
$matchedVersion = ''
$lastExit = -1
$lastText = ''
for ($attempt = 1; $attempt -le 3; $attempt++) {
    $raw = (& $exe --version 2>&1 | Out-String)
    $lastExit = $LASTEXITCODE
    $clean = [regex]::Replace($raw.Replace("`0", ''), '\x1B\[[0-9;]*[A-Za-z]', '').Trim()
    $lastText = $clean
    $match = [regex]::Match($clean, '\b\d+\.\d+\.\d+(?:[-+][A-Za-z0-9.-]+)?\b')
    $matchedVersion = if ($match.Success) { $match.Value } else { '' }
    if ($lastExit -eq 0 -and $matchedVersion -ceq $expectedVersion) { break }
    if ($attempt -lt 3) { Start-Sleep -Milliseconds 500 }
}
if ($lastExit -ne 0 -or $matchedVersion -cne $expectedVersion) {
    throw "Could not resolve the pinned WinApp CLI ($exe): exit=$lastExit expected='$expectedVersion' matched='$matchedVersion' output='$lastText'."
}
$exe
