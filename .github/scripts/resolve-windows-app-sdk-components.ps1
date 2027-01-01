[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidatePattern('^\d+(\.\d+){2,3}(-[A-Za-z0-9.-]+)?$')]
    [string] $Version
)

$ErrorActionPreference = 'Stop'

function Get-Nuspec([string] $Package, [string] $PackageVersion) {
    $id = $Package.ToLowerInvariant()
    $v = $PackageVersion.ToLowerInvariant()
    Invoke-RestMethod "https://api.nuget.org/v3-flatcontainer/$id/$v/$id.nuspec" -MaximumRetryCount 3
}

function Get-DependencyVersion([xml] $Manifest, [string] $Package) {
    $versions = @($Manifest.SelectNodes("//*[local-name()='dependency']") |
        Where-Object { $_.id -eq $Package } |
        ForEach-Object { $_.version -replace '^\[([^\]]+)\]$', '$1' } |
        Sort-Object -Unique)
    if ($versions.Count -ne 1 -or $versions[0] -notmatch '^\d+(\.\d+){2,3}(-[A-Za-z0-9.-]+)?$') {
        throw "Expected one dependency version for $Package, found [$versions]."
    }
    $versions[0]
}

$manifest = Get-Nuspec Microsoft.WindowsAppSDK $Version
# Use the Gradle property spelling. NuGet package IDs are case-insensitive.
$components = [ordered]@{}
foreach ($name in 'Foundation', 'InteractiveExperiences', 'WinUi', 'Widgets', 'Ai', 'Ml', 'Search') {
    $components[$name] = Get-DependencyVersion $manifest "Microsoft.WindowsAppSDK.$name"
}
$winUi = Get-Nuspec Microsoft.WindowsAppSDK.WinUI $components.WinUi
$webView2 = Get-DependencyVersion $winUi Microsoft.Web.WebView2

foreach ($name in $components.Keys) {
    "-PkotlinWinRT.projections.windowsAppSdk${name}Version=$($components[$name])"
}
"-PkotlinWinRT.projections.webView2Version=$webView2"
