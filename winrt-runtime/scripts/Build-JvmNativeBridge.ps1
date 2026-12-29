param([Parameter(Mandatory)][string]$OutputDirectory, [switch]$TestFixture)
$ErrorActionPreference = 'Stop'
$vswhere = @(${env:ProgramFiles(x86)}, $env:ProgramFiles) |
    ForEach-Object { Join-Path $_ 'Microsoft Visual Studio\Installer\vswhere.exe' } |
    Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
if (!$vswhere) { throw 'Visual Studio Installer vswhere.exe not found' }
$vs = & $vswhere -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
if (!$vs) { throw 'MSVC x64 build tools not found' }
$vcvars = Join-Path $vs 'VC\Auxiliary\Build\vcvars64.bat'
$source = (Resolve-Path "$PSScriptRoot\..\src\jvmNative\c\kotlin_winrt_bridge.c").Path
$target = (New-Item -ItemType Directory -Force -Path "$OutputDirectory\runtimes\win-x64\native").FullName
$options = '/std:c11 /W4 /WX'
if ($TestFixture) {
    $source = (Resolve-Path "$PSScriptRoot\..\src\jvmTest\cpp\PropertyPicFixture.cpp").Path
    $options = '/std:c++20 /EHsc'
}
$dll = [IO.Path]::GetFileNameWithoutExtension($source) + '.dll'
$work = New-Item -ItemType Directory -Path (Join-Path $env:TEMP ([guid]::NewGuid().ToString()))
Push-Location $work.FullName
try {
    @"
@echo off
call "$vcvars" || exit /b 1
cl.exe /nologo $options /O2 /Oi /LD /MT "$source" /link /Brepro kernel32.lib ole32.lib oleaut32.lib runtimeobject.lib || exit /b 1
dumpbin /dependents $dll
"@ | Set-Content -Encoding Default build.cmd
    & .\build.cmd
    if ($LASTEXITCODE) { throw "Bridge build failed ($LASTEXITCODE)" }
    Copy-Item -LiteralPath $dll -Destination $target -Force
} finally {
    Pop-Location
    Get-ChildItem -LiteralPath $work.FullName -File | Remove-Item -Force
    Remove-Item -LiteralPath $work.FullName
}
