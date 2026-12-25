package io.github.composefluent.winrt.runtime

internal actual fun activateInt32(
    active: RawComPtr, low: Long, high: Long, create: Int, base: Int, slot: Int, storage: RawAddress,
): Int {
    if (JvmNativeBridge.isAvailable) return JvmNativeBridge.activateInt32(active.value, low, high, create, base, slot, storage.value)
    val instance = PlatformAbi.slice(storage, 8, 8)
    val inner = PlatformAbi.slice(storage, 16, 8)
    val queried = PlatformAbi.slice(storage, 24, 8)
    val hr = if (create < 0) ComVtableInvoker.invokeArgs(active, 6, instance)
        else ComVtableInvoker.invokeArgs(active, create, RawAddress.Null, inner, instance)
    if (hr < 0) return hr
    val raw = PlatformAbi.readPointer(instance)
    if (raw.value == 0L) return KnownHResults.E_POINTER.value
    return withQueryInterfaceResult(raw, Guid.fromAbiWords(low, high)) { status, target ->
        PlatformAbi.writePointer(queried, target)
        if (status < 0) return@withQueryInterfaceResult status
        if (target.value == 0L) return@withQueryInterfaceResult KnownHResults.E_POINTER.value
        val pointer = if (base < 0) target else borrowedFastAbiBase(target.asRawComPtr(), base)
        val result = ComVtableInvoker.invokeArgs(pointer.asRawComPtr(), slot, storage)
        if (result >= 0) {
            for (i in 3 downTo 1) {
                val cell = PlatformAbi.slice(storage, i * 8L, 8)
                val owned = PlatformAbi.readPointer(cell)
                PlatformAbi.writePointer(cell, RawAddress.Null)
                if (owned.value != 0L) WinRTPlatformApi.releaseRaw(owned)
            }
        }
        result
    }
}
