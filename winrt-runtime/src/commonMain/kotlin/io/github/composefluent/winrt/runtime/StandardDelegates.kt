package io.github.composefluent.winrt.runtime

import windows.foundation.EventRegistrationToken

/**
 * Common standard-delegate ABI helpers corresponding to the event add/remove delegates
 * in `.cswinrt/src/WinRT.Runtime/Interop/StandardDelegates.cs`.
 */
internal object StandardDelegates {
    fun addEventHandler(
        objectReference: ComObjectReference,
        addHandlerSlot: Int,
        handler: ComObjectReference,
    ): EventRegistrationToken = try {
        addEventHandler(objectReference, addHandlerSlot, handler.pointer.asRawAddress())
    } finally {
        winRTKeepAlive(handler)
    }

    /** The caller owns the handler ABI reference for the duration of this call. */
    fun addEventHandler(
        objectReference: ComObjectReference,
        addHandlerSlot: Int,
        handler: RawAddress,
    ): EventRegistrationToken =
        EventRegistrationToken.fromAbiValue(addEventHandlerAbi(objectReference, addHandlerSlot, handler))

    fun addEventHandlerAbi(
        objectReference: ComObjectReference,
        addHandlerSlot: Int,
        handler: RawAddress,
    ): Long = try {
        acquireNativeScalarScratchFrame().use { tokenOut ->
            // A reentrant close may publish its own error info on the final Release.
            objectReference.comPtr.withCallPointer { leasedPointer ->
                HResult(
                    ComVtableInvoker.invokeArgs(
                        instance = leasedPointer,
                        slot = addHandlerSlot,
                        arg0 = handler,
                        arg1 = tokenOut.pointer,
                    ),
                ).requireSuccess("WinRT event add handler")
            }
            tokenOut.readInt64()
        }
    } finally {
        winRTKeepAlive(objectReference)
    }

    fun removeEventHandler(
        objectReference: ComObjectReference,
        removeHandlerSlot: Int,
        token: EventRegistrationToken,
    ) = removeEventHandlerAbi(objectReference, removeHandlerSlot, token.value)

    fun removeEventHandlerAbi(
        objectReference: ComObjectReference,
        removeHandlerSlot: Int,
        token: Long,
    ) {
        objectReference.comPtr.withCallPointer { pointer ->
            removeEventHandlerAbi(pointer, removeHandlerSlot, token)
        }
    }

    fun removeEventHandlerAbi(pointer: RawComPtr, removeHandlerSlot: Int, token: Long) {
        HResult(ComVtableInvoker.invokeArgs(pointer, removeHandlerSlot, token))
            .requireSuccess("WinRT event remove handler")
    }
}
