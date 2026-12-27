package io.github.composefluent.winrt.runtime

/** A fresh wrapper already owns the reference and its Cleaner. Only its identity entry is temporary. */
@PublishedApi
internal fun beginTemporaryActivation(receiver: WinRTNativeProjectionInput): Long =
    beginTemporaryObjectActivation(receiver)

// An inherited projection can have a composable base. Its sealed activation may
// borrow identity for a getter without opting into direct marshaling as an input.
@PublishedApi
internal fun beginTemporaryObjectActivation(receiver: IWinRTObject): Long {
    if (receiver is WinRTObjectBase<*> && receiver.embeddedPointerBits != 0L) {
        return try {
            receiver.withLeasedObjectPointer { pointer ->
                ComWrappersSupport.publishActivation(receiver, pointer.asRawAddress(), canScope = true)
            }
        } catch (failure: Throwable) {
            ComWrappersSupport.rethrowAfterProjectionCleanup(failure) { receiver.nativeObject.close() }
        }
    }
    val reference = receiver.nativeObject
    var key = 0L
    try {
        reference.withLeasedPointer { pointer ->
            key = ComWrappersSupport.publishActivation(receiver, pointer.asRawAddress(), reference.canFinalizeOwnedPointer)
        }
        return key
    } catch (failure: Throwable) {
        // Leaving the protected call can fail after admission but before the caller has received the key.
        ComWrappersSupport.rethrowAfterProjectionCleanup(failure) {
            try {
                ComWrappersSupport.retireActivation(key, receiver)
            } finally {
                reference.close()
            }
        }
    }
}

@PublishedApi
internal fun endTemporaryActivation(receiver: WinRTNativeProjectionInput, key: Long) {
    ComWrappersSupport.retireActivation(key, receiver)
}

@PublishedApi
internal fun endTemporaryObjectActivation(receiver: IWinRTObject, key: Long) {
    ComWrappersSupport.retireActivation(key, receiver)
}
