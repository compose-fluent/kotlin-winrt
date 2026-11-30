package io.github.composefluent.winrt.runtime

internal fun ComPtr.setAsyncHandler(slot: Int, handler: ComObjectReference) {
    val hr = handler.comPtr.withCallPointer { handlerPointer ->
        withCallPointer { pointer -> ComVtableInvoker.invokeArgs(pointer, slot, handlerPointer) }
    }
    WinRTPlatformApi.checkSucceededRaw(hr)
}

internal fun ComPtr.getAsyncHandler(slot: Int, handlerInterfaceId: Guid): ComObjectReference? =
    RawObjectAbiSupport.nullableObjectResult(
        invoke = { resultOut ->
            withCallPointer { pointer -> ComVtableInvoker.invokeArgs(pointer, slot, resultOut) }
        },
        wrap = { pointer -> ComObjectReference(pointer.asRawComPtr(), handlerInterfaceId) },
    )

internal fun ComPtr.getAsyncActionResults(slot: Int) {
    val hr = withCallPointer { pointer -> ComVtableInvoker.invoke(pointer, slot) }
    WinRTPlatformApi.checkSucceededRaw(hr)
}
