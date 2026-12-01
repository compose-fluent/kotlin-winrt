#requires -Version 7.0
# Start Native/C++ benchmarks only after their initial thread is configured.
# JVM main methods may run on a different thread; use the JVM benchmark's own pinning hook.
if (-not ('WinRTBenchmarkSuspendedProcess' -as [type])) {
    Add-Type -TypeDefinition @'
using System;
using System.ComponentModel;
using System.Diagnostics;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text;
using Microsoft.Win32.SafeHandles;

public sealed class WinRTBenchmarkSuspendedProcess : IDisposable
{
    public Process Process { get; private set; }
    public uint MainThreadId { get; private set; }
    public ushort ProcessorGroup { get; private set; }
    public ulong EffectiveAffinityMask { get; private set; }
    public bool Resumed { get; private set; }
    private IntPtr nativeProcess;
    private IntPtr initialThread;
    private bool disposed;

    [StructLayout(LayoutKind.Sequential)]
    public struct MemoryCounters
    {
        internal uint size, pageFaults;
        public UIntPtr PeakWorkingSetSize;
        internal UIntPtr workingSet, peakPagedPool, pagedPool, peakNonPagedPool, nonPagedPool, pagefile;
        public UIntPtr PeakPagefileUsage;
    }

    public MemoryCounters ReadMemoryCounters()
    {
        if (disposed) throw new ObjectDisposedException(nameof(WinRTBenchmarkSuspendedProcess));
        var counters = new MemoryCounters { size = (uint)Marshal.SizeOf<MemoryCounters>() };
        if (!K32GetProcessMemoryInfo(nativeProcess, ref counters, counters.size)) throw new Win32Exception();
        return counters;
    }

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool K32GetProcessMemoryInfo(IntPtr process, ref MemoryCounters counters, uint size);

    public static WinRTBenchmarkSuspendedProcess Create(
        ProcessStartInfo start, string stdoutPath, string stderrPath,
        int processor, ProcessPriorityClass priority)
    {
        if (start.UseShellExecute || start.Arguments.Length != 0)
            throw new ArgumentException("Use ArgumentList and UseShellExecute=false.");
        if (processor < -1 || processor > 63) throw new ArgumentOutOfRangeException(nameof(processor));
        if (priority != ProcessPriorityClass.Normal && priority != ProcessPriorityClass.AboveNormal)
            throw new ArgumentOutOfRangeException(nameof(priority));

        var owner = new WinRTBenchmarkSuspendedProcess();
        IntPtr environment = IntPtr.Zero, attributes = IntPtr.Zero, inherited = IntPtr.Zero;
        bool attributesInitialized = false;
        try
        {
            var security = new SecurityAttributes { length = Marshal.SizeOf<SecurityAttributes>(), inherit = true };
            using (var input = OpenFile("NUL", 0x80000000, 3, ref security))
            using (var output = OpenFile(stdoutPath, 0x40000000, 1, ref security))
            using (var error = OpenFile(stderrPath, 0x40000000, 1, ref security))
            {
                IntPtr bytes = IntPtr.Zero;
                InitializeProcThreadAttributeList(IntPtr.Zero, 1, 0, ref bytes);
                attributes = Marshal.AllocHGlobal(bytes);
                if (!InitializeProcThreadAttributeList(attributes, 1, 0, ref bytes)) throw new Win32Exception();
                attributesInitialized = true;
                var handles = new[] { input.DangerousGetHandle(), output.DangerousGetHandle(), error.DangerousGetHandle() };
                inherited = Marshal.AllocHGlobal(IntPtr.Size * handles.Length);
                Marshal.Copy(handles, 0, inherited, handles.Length);
                // Restrict inheritance to these three handles, not unrelated PowerShell handles.
                if (!UpdateProcThreadAttribute(attributes, 0, (IntPtr)0x20002, inherited,
                        (IntPtr)(IntPtr.Size * handles.Length), IntPtr.Zero, IntPtr.Zero)) throw new Win32Exception();
                var startup = new StartupInfoEx();
                startup.info.size = Marshal.SizeOf<StartupInfoEx>();
                startup.info.flags = 0x100; // STARTF_USESTDHANDLES
                startup.info.input = handles[0];
                startup.info.output = handles[1];
                startup.info.error = handles[2];
                startup.attributes = attributes;
                string block = string.Join("\0", start.Environment.OrderBy(kv => kv.Key, StringComparer.OrdinalIgnoreCase)
                    .Select(kv => kv.Key + "=" + (kv.Value ?? ""))) + "\0\0";
                environment = Marshal.StringToHGlobalUni(block);
                var command = new StringBuilder(Quote(start.FileName));
                foreach (string arg in start.ArgumentList) command.Append(' ').Append(Quote(arg));
                ProcessInfo processInfo;
                // SUSPENDED | UNICODE_ENVIRONMENT | EXTENDED_STARTUPINFO_PRESENT | NO_WINDOW.
                uint flags = 0x4 | 0x400 | 0x80000 | 0x8000000 | (uint)priority;
                if (!CreateProcessW(start.FileName, command, IntPtr.Zero, IntPtr.Zero, true, flags,
                        environment, start.WorkingDirectory, ref startup, out processInfo)) throw new Win32Exception();
                owner.nativeProcess = processInfo.process;
                owner.initialThread = processInfo.thread;
                owner.MainThreadId = processInfo.threadId;
                owner.Process = Process.GetProcessById((int)processInfo.processId);
                // Keep the managed process handle open before a fast child can exit.
                var retained = owner.Process.Handle;
                if (processor >= 0)
                {
                    UIntPtr allowed, system;
                    if (!GetProcessAffinityMask(owner.nativeProcess, out allowed, out system)) throw new Win32Exception();
                    ulong requested = 1UL << processor;
                    if ((allowed.ToUInt64() & requested) == 0)
                        throw new ArgumentException("Requested CPU is outside process affinity.");
                    if (SetThreadAffinityMask(owner.initialThread, (UIntPtr)requested) == UIntPtr.Zero)
                        throw new Win32Exception();
                }
                GroupAffinity affinity;
                if (!GetThreadGroupAffinity(owner.initialThread, out affinity)) throw new Win32Exception();
                owner.ProcessorGroup = affinity.group;
                owner.EffectiveAffinityMask = affinity.mask.ToUInt64();
            }
            return owner;
        }
        catch
        {
            owner.Dispose();
            throw;
        }
        finally
        {
            if (attributesInitialized) DeleteProcThreadAttributeList(attributes);
            if (attributes != IntPtr.Zero) Marshal.FreeHGlobal(attributes);
            if (inherited != IntPtr.Zero) Marshal.FreeHGlobal(inherited);
            if (environment != IntPtr.Zero) Marshal.FreeHGlobal(environment);
        }
    }

    public void Resume()
    {
        if (disposed || Resumed) throw new InvalidOperationException("Process is not awaiting its first resume.");
        uint previous = ResumeThread(initialThread);
        if (previous == uint.MaxValue) throw new Win32Exception();
        if (previous != 1) throw new InvalidOperationException("Unexpected initial thread suspend count.");
        Resumed = true;
    }

    public void Dispose()
    {
        if (disposed) return;
        disposed = true;
        try
        {
            // This handle belongs only to the child created above, including failed launches.
            if (nativeProcess != IntPtr.Zero && WaitForSingleObject(nativeProcess, 0) == 258)
            {
                if (!TerminateProcess(nativeProcess, 1)) throw new Win32Exception();
                if (WaitForSingleObject(nativeProcess, 5000) != 0)
                    throw new InvalidOperationException("Owned benchmark process did not terminate.");
            }
        }
        finally
        {
            Process?.Dispose();
            if (initialThread != IntPtr.Zero) CloseHandle(initialThread);
            if (nativeProcess != IntPtr.Zero) CloseHandle(nativeProcess);
        }
    }

    private static SafeFileHandle OpenFile(string name, uint access, uint disposition, ref SecurityAttributes security)
    {
        var handle = CreateFileW(name, access, 3, ref security, disposition, 0x80, IntPtr.Zero);
        if (!handle.IsInvalid) return handle;
        var failure = new Win32Exception();
        handle.Dispose();
        throw failure;
    }

    private static string Quote(string value)
    {
        var result = new StringBuilder("\"");
        int slashes = 0;
        foreach (char ch in value)
        {
            if (ch == '\\') { slashes++; continue; }
            if (ch == '"') result.Append('\\', slashes * 2 + 1).Append(ch);
            else result.Append('\\', slashes).Append(ch);
            slashes = 0;
        }
        return result.Append('\\', slashes * 2).Append('"').ToString();
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct SecurityAttributes { public int length; public IntPtr descriptor; [MarshalAs(UnmanagedType.Bool)] public bool inherit; }
    [StructLayout(LayoutKind.Sequential)]
    private struct StartupInfo
    {
        public int size; public IntPtr reserved, desktop, title;
        public uint x, y, width, height, charsX, charsY, fill, flags;
        public ushort show, reservedSize; public IntPtr reservedBytes, input, output, error;
    }
    [StructLayout(LayoutKind.Sequential)]
    private struct StartupInfoEx { public StartupInfo info; public IntPtr attributes; }
    [StructLayout(LayoutKind.Sequential)]
    private struct ProcessInfo { public IntPtr process, thread; public uint processId, threadId; }
    [StructLayout(LayoutKind.Sequential)]
    private struct GroupAffinity { public UIntPtr mask; public ushort group, reserved0, reserved1, reserved2; }

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CreateProcessW(string application, StringBuilder command, IntPtr processSecurity,
        IntPtr threadSecurity, bool inherit, uint flags, IntPtr environment, string directory,
        ref StartupInfoEx startup, out ProcessInfo process);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern SafeFileHandle CreateFileW(string name, uint access, uint share,
        ref SecurityAttributes security, uint disposition, uint flags, IntPtr template);
    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool InitializeProcThreadAttributeList(IntPtr list, int count, int flags, ref IntPtr bytes);
    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool UpdateProcThreadAttribute(IntPtr list, uint flags, IntPtr attribute,
        IntPtr value, IntPtr size, IntPtr previous, IntPtr returned);
    [DllImport("kernel32.dll")]
    private static extern void DeleteProcThreadAttributeList(IntPtr list);
    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetProcessAffinityMask(IntPtr process, out UIntPtr allowed, out UIntPtr system);
    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern UIntPtr SetThreadAffinityMask(IntPtr thread, UIntPtr mask);
    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetThreadGroupAffinity(IntPtr thread, out GroupAffinity affinity);
    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern uint ResumeThread(IntPtr thread);
    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool TerminateProcess(IntPtr process, uint exitCode);
    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern uint WaitForSingleObject(IntPtr handle, uint milliseconds);
    [DllImport("kernel32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CloseHandle(IntPtr handle);
}
'@
}
