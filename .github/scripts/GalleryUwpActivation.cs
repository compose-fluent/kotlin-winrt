using System;
using System.Runtime.InteropServices;

public static class GalleryUwpActivation
{
    [ComImport, Guid("2E941141-7F97-4756-BA1D-9DECDE894A3D"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IApplicationActivationManager
    {
        [PreserveSig] int ActivateApplication([MarshalAs(UnmanagedType.LPWStr)] string id,
            [MarshalAs(UnmanagedType.LPWStr)] string arguments, uint options, out uint pid);
    }
    [ComImport, Guid("45BA127D-10A8-46EA-8AB7-56EA9078943C")]
    private class ApplicationActivationManager { }

    public static int Activate(string appId, string arguments)
    {
        var manager = (IApplicationActivationManager)new ApplicationActivationManager();
        try {
            uint pid;
            Marshal.ThrowExceptionForHR(manager.ActivateApplication(appId, arguments, 0, out pid));
            return checked((int)pid);
        } finally { Marshal.ReleaseComObject(manager); }
    }
}
