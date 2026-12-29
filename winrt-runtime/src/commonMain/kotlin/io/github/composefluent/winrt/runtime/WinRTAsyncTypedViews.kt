package io.github.composefluent.winrt.runtime

internal fun ComPtr.setAsyncHandler(slot: Int, handler: ComObjectReference) {
    val hr = handler.comPtr.withCallPointer { handlerPointer ->
        withCallPointer { pointer -> ComVtableInvoker.invokeArgs(pointer, slot, handlerPointer) }
    }
    WinRTPlatformApi.checkSucceededRaw(hr)
}

internal fun ComObjectReference.getAsyncHandler(slot: Int, handlerInterfaceId: Guid): ComObjectReference? {
    val pointer = winRTReadOwnedInterfaceGetter(this, slot)
    if (PlatformAbi.isNull(pointer)) return null
    return createReferenceForOwnedInterfaceResult(pointer, handlerInterfaceId, createReference = ::ComObjectReference)
}

internal fun ComPtr.getAsyncActionResults(slot: Int) {
    val hr = withCallPointer { pointer -> ComVtableInvoker.invoke(pointer, slot) }
    WinRTPlatformApi.checkSucceededRaw(hr)
}
