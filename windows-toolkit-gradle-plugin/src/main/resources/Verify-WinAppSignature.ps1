[CmdletBinding()]
param(
    [Parameter(Mandatory)][string] $WinApp,
    [Parameter(Mandatory)][string] $Package,
    [ValidatePattern('^([a-fA-F0-9]{40}|[a-fA-F0-9]{64})$')][string] $ExpectedSigner
)
$ErrorActionPreference = 'Stop'
$path = (Resolve-Path -LiteralPath $Package).Path
& $WinApp tool signtool verify /pa $path --quiet | Out-Host
if ($LASTEXITCODE -ne 0) { throw "Authenticode verification failed for $path (exit $LASTEXITCODE)." }
if ($ExpectedSigner) {
    $signer = (Get-AuthenticodeSignature -LiteralPath $path).SignerCertificate
    if (!$signer) { throw "Windows did not report a signer for $path." }
    $digest = if ($ExpectedSigner.Length -eq 40) { $signer.Thumbprint } else {
        $sha = [Security.Cryptography.SHA256]::Create()
        try { [BitConverter]::ToString($sha.ComputeHash($signer.RawData)).Replace('-', '') } finally { $sha.Dispose() }
    }
    if ($digest -ne $ExpectedSigner) { throw "Unexpected signing certificate for $path ($digest)." }
}
