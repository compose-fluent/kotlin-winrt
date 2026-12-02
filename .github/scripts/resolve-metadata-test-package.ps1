[CmdletBinding()]
param([string] $LockFile = 'winrt-samples/build/generated/kotlin-winrt/winapp/.winapp/winmds.lock.json')
$ErrorActionPreference = 'Stop'
$lock = Get-Content -LiteralPath $LockFile -Raw | ConvertFrom-Json
# Windows App SDK 2.x ships Microsoft.UI.Xaml.winmd and its runtime assets in the WinUI package.
$packages = @($lock.packages | Where-Object name -eq 'Microsoft.WindowsAppSDK.WinUI')
if ($packages.Count -ne 1) { throw "Expected one Windows App SDK WinUI package in $LockFile." }
$id = $packages[0].name.ToLowerInvariant()
$version = $packages[0].version
$archive = Join-Path $lock.nuget_cache_dir "$id/$version/$id.$version.nupkg"
(Get-Item -LiteralPath $archive -ErrorAction Stop).FullName
