[CmdletBinding()]
param(
    [Parameter(Mandatory)][IO.FileInfo[]] $Packages,
    [Parameter(Mandatory)][string] $WinApp, [Parameter(Mandatory)][string] $Certificate,
    [Parameter(Mandatory)][string] $ExpectedSha256, [Parameter(Mandatory)][string] $Manifest,
    [Parameter(Mandatory)][string] $Directory, [Parameter(Mandatory)][string] $BaseName
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'gallery-packages.ps1')
$identity = ([xml](Get-Content -LiteralPath $Manifest -Raw)).Package.Identity
$archPackages = @{}
foreach ($file in $Packages) {
    Confirm-GallerySignature $WinApp $file.FullName $Certificate $ExpectedSha256
    $zip = [IO.Compression.ZipFile]::OpenRead($file.FullName)
    try { $arch = Read-GalleryArchitecture $zip $identity.Name $identity.Version } finally { $zip.Dispose() }
    if ($archPackages.ContainsKey($arch)) { throw "Duplicate signed package for $arch." }
    $archPackages[$arch] = $file
}
if (!$archPackages.ContainsKey('x64')) { throw 'Missing x64 Gallery package.' }
$dest = [IO.Directory]::CreateDirectory($Directory).FullName
$x64 = Join-Path $dest "$BaseName.msix"
Copy-Item -LiteralPath $archPackages.x64.FullName -Destination $x64
Copy-Item -LiteralPath $Certificate -Destination (Join-Path $dest 'winui-gallery-signing.cer')
if ($archPackages.Count -gt 1) {
    $members = [IO.Directory]::CreateTempSubdirectory('gallery-members-')
    try {
        foreach ($arch in $archPackages.Keys) { Copy-Item -LiteralPath $archPackages[$arch].FullName -Destination (Join-Path $members.FullName "$arch.msix") }
        $bundle = Join-Path $dest "$BaseName.msixbundle"
        & $WinApp tool makeappx bundle /o /bv $identity.Version /d $members.FullName /p $bundle --quiet
        if ($LASTEXITCODE -ne 0) { throw 'Gallery bundle creation failed.' }
        $cert = [Security.Cryptography.X509Certificates.X509Certificate2]::new($Certificate)
        try { & $WinApp tool signtool sign /fd SHA256 /sha1 $cert.Thumbprint $bundle --quiet } finally { $cert.Dispose() }
        if ($LASTEXITCODE -ne 0) { throw 'Gallery bundle signing failed.' }
        Confirm-GallerySignature $WinApp $bundle $Certificate $ExpectedSha256
        Test-GalleryBundle $bundle $identity.Name $identity.Version $x64
    } finally { $members.Delete($true) }
}
