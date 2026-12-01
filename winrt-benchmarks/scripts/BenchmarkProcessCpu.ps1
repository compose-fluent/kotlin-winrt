# Windows reports these as raw cycles across all process threads, including
# user and kernel work. CPU timer frequency can vary; cycles are not nanoseconds.
# https://learn.microsoft.com/windows/win32/api/realtimeapiset/nf-realtimeapiset-queryprocesscycletime
if (-not ('WinRTBenchmarkProcessCpu' -as [type])) {
    Add-Type -TypeDefinition @'
using System;
using System.ComponentModel;
using System.Runtime.InteropServices;

public static class WinRTBenchmarkProcessCpu
{
    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool QueryProcessCycleTime(IntPtr process, out ulong cycles);

    public static ulong ReadCycles(IntPtr process)
    {
        ulong cycles;
        if (!QueryProcessCycleTime(process, out cycles))
            throw new Win32Exception(Marshal.GetLastWin32Error());
        return cycles;
    }
}
'@
}
