# Used by Gallery builds and by both release verification jobs.
function Read-GalleryXml($Archive, [string] $Name) {
    $entry = $Archive.GetEntry($Name)
    if (!$entry) { throw "Package is missing $Name." }
    $reader = [IO.StreamReader]::new($entry.Open())
    try {
        $xml = [xml]::new()
        $xml.XmlResolver = $null
        $xml.Load($reader)
        return $xml
    } finally { $reader.Dispose() }
}

function Test-GalleryIdentity($Node, [string] $Name, [string] $Version) {
    if (!$Node -or $Node.GetAttribute('Name') -cne $Name -or $Node.GetAttribute('Version') -cne $Version -or
        $Node.GetAttribute('Publisher') -cne 'CN=ComposeFluent') { throw "Expected Gallery identity $Name $Version (CN=ComposeFluent)." }
}

function Read-GalleryArchitecture($Archive, [string] $Name, [string] $Version) {
    $xml = Read-GalleryXml $Archive 'AppxManifest.xml'
    Test-GalleryIdentity $xml.Package.Identity $Name $Version
    $arch = $xml.Package.Identity.GetAttribute('ProcessorArchitecture')
    $machine = @{ x86 = 0x14c; x64 = 0x8664; arm64 = 0xaa64 }
    $app = @($xml.Package.Applications.Application)
    if (!$machine.ContainsKey($arch) -or $app.Count -ne 1) { throw "Unexpected Gallery Application or architecture $arch." }
    $entry = $Archive.GetEntry($app[0].GetAttribute('Executable').Replace('\','/'))
    if (!$entry) { throw 'Gallery package is missing its declared executable.' }
    $reader = [IO.BinaryReader]::new($entry.Open())
    try {
        $header = $reader.ReadBytes(64)
        if ($header.Length -ne 64 -or [BitConverter]::ToUInt16($header,0) -ne 0x5a4d) { throw 'Invalid Gallery executable.' }
        $offset = [BitConverter]::ToInt32($header,60)
        if ($offset -lt 64 -or $offset -gt 1048576) { throw 'Invalid Gallery PE header.' }
        [void] $reader.ReadBytes($offset - 64)
        if ($reader.ReadUInt32() -ne 0x4550 -or $reader.ReadUInt16() -ne $machine[$arch]) {
            throw "Gallery executable architecture does not match $arch."
        }
    } finally { $reader.Dispose() }
    $arch
}

function Test-GalleryBundle([string] $Path, [string] $Name, [string] $Version, [string] $X64Package) {
    $zip = [IO.Compression.ZipFile]::OpenRead($Path)
    try {
        $manifest = Read-GalleryXml $zip 'AppxMetadata/AppxBundleManifest.xml'
        Test-GalleryIdentity $manifest.Bundle.Identity $Name $Version
        $architectures = @()
        foreach ($member in @($manifest.Bundle.Packages.Package)) {
            if ($member.GetAttribute('Type') -ne 'application') { continue }
            $entry = $zip.GetEntry($member.GetAttribute('FileName'))
            if (!$entry) { throw 'Missing application package inside the Gallery bundle.' }
            $stream = $entry.Open()
            try {
                $inner = [IO.Compression.ZipArchive]::new($stream, [IO.Compression.ZipArchiveMode]::Read, $true)
                try { $arch = Read-GalleryArchitecture $inner $Name $Version } finally { $inner.Dispose() }
            } finally { $stream.Dispose() }
            if ($arch -in $architectures -or $arch -ne $member.GetAttribute('Architecture') -or $Version -ne $member.GetAttribute('Version')) {
                throw "Duplicate or mismatched Gallery bundle member: $arch."
            }
            if ($arch -eq 'x64') {
                $stream = $entry.Open()
                try { $hash = (Get-FileHash -InputStream $stream).Hash } finally { $stream.Dispose() }
                if ($hash -ne (Get-FileHash -LiteralPath $X64Package).Hash) { throw 'The bundled x64 Gallery differs from the released x64 package.' }
            }
            $architectures += $arch
        }
        if ($architectures.Count -lt 2 -or 'x64' -notin $architectures) { throw 'Gallery bundles require x64 and another distinct architecture.' }
    } finally { $zip.Dispose() }
}

function Confirm-GallerySignature([string] $WinApp, [string] $Package, [string] $Certificate, [string] $ExpectedSha256) {
    if ($ExpectedSha256 -notmatch '^[a-fA-F0-9]{64}$' -or (Get-FileHash -LiteralPath $Certificate).Hash -ne $ExpectedSha256) {
        throw 'Gallery certificate differs from the independently supplied signing fingerprint.'
    }
    $cert = [Security.Cryptography.X509Certificates.X509Certificate2]::new($Certificate)
    $store = $null
    $added = $false
    try {
        # Adding a current-user root opens a Windows confirmation dialog. Hosted Windows runners
        # are disposable administrators. Trust only the pinned public certificate during SignTool verification.
        if ($env:RUNNER_ENVIRONMENT -eq 'github-hosted' -and $env:GITHUB_ACTIONS -eq 'true' -and
            $cert.Subject -ceq 'CN=ComposeFluent' -and $cert.Subject -ceq $cert.Issuer) {
            $store = [Security.Cryptography.X509Certificates.X509Store]::new('Root','LocalMachine')
            $store.Open('ReadWrite')
            if (!$store.Certificates.Contains($cert)) { $store.Add($cert); $added = $true }
        }
        Write-Host "Checking the Authenticode signature on $([IO.Path]::GetFileName($Package))."
        & (Join-Path $PSScriptRoot '../../windows-toolkit-gradle-plugin/src/main/resources/Verify-WinAppSignature.ps1') -WinApp $WinApp -Package $Package -ExpectedSigner $ExpectedSha256
    } finally {
        if ($added) { $store.Remove($cert) }
        if ($store) { $store.Dispose() }
        $cert.Dispose()
    }
}
