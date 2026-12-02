[CmdletBinding()]
param([Parameter(Mandatory)][string[]] $GradleArguments)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$gradle = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../../gradlew.bat')).Path
for ($attempt = 1; $attempt -le 2; $attempt++) {
    $linkOutputFailed = $false
    & $gradle @GradleArguments --console=plain 2>&1 | ForEach-Object {
        $line = $_.ToString()
        if ($line -match "^\s*ld\.lld: error: failed to write output '.+\.exe': not supported\s*$") {
            $linkOutputFailed = $true
        }
        Write-Host $line
    }
    $exitCode = $LASTEXITCODE
    if ($exitCode -eq 0 -or !$linkOutputFailed -or $attempt -eq 2) { exit $exitCode }

    # LLVM finished linking but Windows rejected the final write. Gradle can reuse the compiled inputs.
    Write-Warning 'Windows rejected the linked executable. Retrying the Gradle build once.'
}
