param([Parameter(Mandatory)][string] $Package)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
Add-Type -AssemblyName System.Security
Add-Type @'
using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Runtime.InteropServices;

public static class WinAppCatalog {
    [DllImport("wintrust", CharSet = CharSet.Unicode, ExactSpelling = true, SetLastError = true)]
    static extern IntPtr CryptCATOpen(string path, uint flags, IntPtr provider, uint version, uint encoding);
    [DllImport("wintrust", ExactSpelling = true)]
    static extern IntPtr CryptCATEnumerateMember(IntPtr catalog, IntPtr previous);
    [DllImport("wintrust", ExactSpelling = true)]
    static extern bool CryptCATClose(IntPtr catalog);

    [StructLayout(LayoutKind.Sequential)]
    struct MemberPrefix { public uint Size; public IntPtr ReferenceTag; }

    public static HashSet<string> Members(string path) {
        var handle = CryptCATOpen(path, 0, IntPtr.Zero, 0x200, 0);
        if (handle == new IntPtr(-1)) throw new Win32Exception(Marshal.GetLastWin32Error());
        try {
            var tags = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            var member = IntPtr.Zero;
            while ((member = CryptCATEnumerateMember(handle, member)) != IntPtr.Zero) {
                var prefix = (MemberPrefix)Marshal.PtrToStructure(member, typeof(MemberPrefix));
                tags.Add(Marshal.PtrToStringUni(prefix.ReferenceTag));
            }
            return tags;
        } finally { CryptCATClose(handle); }
    }
}
'@
$archive = [IO.Compression.ZipFile]::OpenRead($Package)
try {
    $external = $archive.GetEntry('CodeIntegrityExternal.cat')
    $merged = $archive.GetEntry('AppxMetadata/CodeIntegrity.cat')
    if (!$external -or !$merged) { throw 'The signed Trusted Launch package needs both the external and merged code integrity catalogs. Use a SignTool that supports Trusted Launch.' }
    $originalFile = [IO.Path]::GetTempFileName()
    $signedFile = [IO.Path]::GetTempFileName()
    try {
        [IO.Compression.ZipFileExtensions]::ExtractToFile($external, $originalFile, $true)
        [IO.Compression.ZipFileExtensions]::ExtractToFile($merged, $signedFile, $true)
        $cms = New-Object Security.Cryptography.Pkcs.SignedCms
        $cms.Decode([IO.File]::ReadAllBytes($signedFile))
        if (!$cms.SignerInfos.Count) { throw 'The merged catalog has no signer.' }
        $cms.CheckSignature($true)
        $expected = [WinAppCatalog]::Members($originalFile)
        $actual = [WinAppCatalog]::Members($signedFile)
        if (!$expected.Count -or !$expected.IsSubsetOf($actual)) { throw 'The signed catalog is missing external catalog members.' }
        Write-Output "Verified $($expected.Count) external catalog members."
    } finally {
        [IO.File]::Delete($originalFile)
        [IO.File]::Delete($signedFile)
    }
} finally { $archive.Dispose() }
