[CmdletBinding()]
param(
    [Parameter(Mandatory)][string] $Directory,
    [Parameter(Mandatory)][ValidatePattern('^\d+\.\d+\.\d+$')][string] $Version,
    [Parameter(Mandatory)][string] $Commit,
    [Parameter(Mandatory)][ValidatePattern('^[a-fA-F0-9]{64}$')][string] $ExpectedSignerSha256,
    [string] $WinApp
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'gallery-packages.ps1')
if (!$WinApp) { $WinApp = & (Join-Path $PSScriptRoot 'resolve-winapp.ps1') -Directory (Join-Path $env:RUNNER_TEMP 'winapp-cli') }
$certificate = (Resolve-Path -LiteralPath (Join-Path $Directory 'winui-gallery-signing.cer')).Path
$galleries = @(
    @{ File = "Kotlin-WinUI-Gallery-$Version-jvm.msix"; Identity = 'ComposeFluent.KotlinWinUIGallery' },
    @{ File = "Kotlin-WinUI-Gallery-$Version-mingwX64.msix"; Identity = 'ComposeFluent.KotlinWinUIGallery' },
    @{ File = "Kotlin-UWP-Gallery-$Version-mingwX64.msix"; Identity = 'ComposeFluent.KotlinWinUI2Gallery' }
)
$expected = @($galleries | ForEach-Object { $_.File }) + @('winui-gallery-signing.cer')
foreach ($gallery in $galleries) {
    $target = $gallery.File
    $path = (Resolve-Path -LiteralPath (Join-Path $Directory $target)).Path
    Confirm-GallerySignature $WinApp $path $certificate $ExpectedSignerSha256
    $package = [IO.Compression.ZipFile]::OpenRead($path)
    try {
        if ((Read-GalleryArchitecture $package $gallery.Identity "$Version.0") -ne 'x64') { throw "Expected x64 Gallery: $target" }
    } finally { $package.Dispose() }
    $bundle = [IO.Path]::ChangeExtension($path,'msixbundle')
    if (Test-Path -LiteralPath $bundle -PathType Leaf) {
        Confirm-GallerySignature $WinApp $bundle $certificate $ExpectedSignerSha256
        Test-GalleryBundle $bundle $gallery.Identity "$Version.0" $path
        $expected += [IO.Path]::GetFileName($bundle)
    }
}
foreach ($variant in @('idea-262', 'as-261', 'as-canary-262')) {
    $file = "kotlin-winrt-ide-$Version-$variant.zip"
    $expected += $file
    $metadata = Get-Content -LiteralPath (Join-Path $Directory "$variant.json") -Raw | ConvertFrom-Json
    if ($metadata.variant -cne $variant -or $metadata.pluginVersion -cne $Version -or
        $metadata.commit -cne $Commit -or $metadata.file -cne $file) { throw "Wrong IDE artifact provenance: $variant" }
    $hash = (Get-FileHash -LiteralPath (Join-Path $Directory $file) -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($hash -cne $metadata.sha256) { throw "Checksum mismatch: $file" }
}
$actual = @(Get-ChildItem -LiteralPath $Directory -File | Where-Object { $_.Extension -in @('.msix', '.msixbundle', '.zip', '.cer') } | ForEach-Object Name)
if (Compare-Object ($expected | Sort-Object) ($actual | Sort-Object)) { throw 'Missing or unexpected release assets.' }
$checksums = foreach ($file in $expected | Sort-Object) {
    $path = Join-Path $Directory $file
    if ((Get-Item -LiteralPath $path).Length -eq 0) { throw "Empty asset: $file" }
    $hash = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
    "$hash  $file"
}
$checksums | Set-Content -LiteralPath (Join-Path $Directory 'SHA256SUMS.txt') -Encoding utf8NoBOM
