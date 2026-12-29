using System.Diagnostics;
using System.Runtime.InteropServices;

if (args.Length is < 1 or > 2) throw new ArgumentException("Host <absolute DLL path> [process count]");
var library = Path.GetFullPath(args[0]);
if (args.Length == 2)
{
    // Each child gets a fresh Kotlin/Native runtime and uninitialized projection companions.
    int count = int.Parse(args[1]);
    ArgumentOutOfRangeException.ThrowIfNegativeOrZero(count);
    for (int i = 0; i < count; i++)
    {
        var start = new ProcessStartInfo("dotnet") { UseShellExecute = false };
        start.ArgumentList.Add(typeof(Probe).Assembly.Location);
        start.ArgumentList.Add(library);
        using var child = Process.Start(start) ?? throw new InvalidOperationException("Cannot launch test host");
        if (!child.WaitForExit(60_000))
        {
            child.Kill();
            child.WaitForExit();
            throw new TimeoutException($"First use timed out in child {i + 1}");
        }
        if (child.ExitCode != 0) throw new InvalidOperationException($"Child {i + 1} exited with {child.ExitCode}");
    }
    Console.WriteLine($"WinRT parallel first use passed in {count} fresh processes");
    return 0;
}

var handle = NativeLibrary.Load(library);
var call = Marshal.GetDelegateForFunctionPointer<Probe>(NativeLibrary.GetExport(handle, "winrt_probe_call_with_receiver"));
int transfers = 0;
TakeOwnership receiver = (owned, expectedIdentity) =>
{
    if (owned == 0) return 1;
    nint inspectable = 0, unknown = 0;
    try
    {
        var iidInspectable = new Guid("AF86E2E0-B12D-4C6A-9C5A-D7AA65101E90");
        var iidUnknown = new Guid("00000000-0000-0000-C000-000000000046");
        if (Marshal.QueryInterface(owned, in iidInspectable, out inspectable) < 0 || inspectable == 0) return 2;
        if (Marshal.QueryInterface(inspectable, in iidUnknown, out unknown) < 0 || unknown != expectedIdentity) return 3;
#if WINDOWS
        // The Windows target supplies the C#/WinRT projection. Verify both the mapped URI
        // and the native identity represented by the object returned to C#.
        using var source = WinRT.MarshalInspectable<Windows.Media.Core.MediaSource>.FromAbi(owned);
        if (source is null || source.Uri != new Uri("file:///C:/WinRT/fixture.mp4")) return 5;
        var native = ((WinRT.IWinRTObject)source).NativeObject;
        nint projectedIdentity = 0;
        try
        {
            if (Marshal.QueryInterface(native.ThisPtr, in iidUnknown, out projectedIdentity) < 0 ||
                projectedIdentity != expectedIdentity) return 6;
        }
        finally
        {
            if (projectedIdentity != 0) Marshal.Release(projectedIdentity);
        }
#endif
        Interlocked.Increment(ref transfers);
        return 0;
    }
    catch (Exception ex)
    {
        Console.Error.WriteLine(ex);
        return 4;
    }
    finally
    {
        if (unknown != 0) Marshal.Release(unknown);
        if (inspectable != 0) Marshal.Release(inspectable);
        Marshal.Release(owned);
    }
};
var receive = Marshal.GetFunctionPointerForDelegate(receiver);
using var barrier = new Barrier(2);
var results = new int[] { -1, -1 };
var threads = Enumerable.Range(0, 2).Select(index => new Thread(() =>
{
    barrier.SignalAndWait();
    // Exercise the other projection afterwards to detect a poisoned initializer.
    results[index] = call(index, receive) | call(1 - index, receive);
})).ToArray();
foreach (var thread in threads) thread.Start();
foreach (var thread in threads) thread.Join();
GC.KeepAlive(receiver);
return results[0] | results[1] | (transfers == 2 ? 0 : 1);

[UnmanagedFunctionPointer(CallingConvention.Cdecl)]
delegate int Probe(int index, nint receive);

[UnmanagedFunctionPointer(CallingConvention.Cdecl)]
delegate int TakeOwnership(nint owned, nint expectedIdentity);
