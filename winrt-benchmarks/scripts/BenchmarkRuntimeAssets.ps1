function Get-BenchmarkAssetHash([string]$Path) {
    $stream = [IO.File]::OpenRead($Path)
    try {
        $sha = [Security.Cryptography.SHA256]::Create()
        try { [Convert]::ToBase64String($sha.ComputeHash($stream)) }
        finally { $sha.Dispose() }
    } finally { $stream.Dispose() }
}

function Copy-BenchmarkAssetIfChanged([string]$Source, [string]$DestinationDirectory) {
    $destination = Join-Path $DestinationDirectory ([IO.Path]::GetFileName($Source))
    if ((Test-Path -LiteralPath $destination -PathType Leaf) -and
        (Get-BenchmarkAssetHash $destination) -ceq (Get-BenchmarkAssetHash $Source)) {
        return
    }
    Copy-Item -LiteralPath $Source -Destination $destination -Force
}

function Test-BenchmarkInputHashes($Manifest) {
    foreach ($inputFile in $Manifest.inputHashes.PSObject.Properties) {
        if ((Get-FileHash -LiteralPath $inputFile.Name).Hash -ne $inputFile.Value) {
            throw "Benchmark input changed. Refresh the live manifest before measuring: $($inputFile.Name)"
        }
    }
}
