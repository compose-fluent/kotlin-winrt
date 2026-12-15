package io.github.composefluent.winrt.runtime

/** A fresh wrapper already owns the reference and its Cleaner. Only its identity entry is temporary. */
@PublishedApi
internal fun beginTemporaryActivation(receiver: WinRTNativeProjectionInput): Long {
    val reference = receiver.nativeObject
    var key = 0L
    try {
        reference.comPtr.withCallPointer { pointer ->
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
