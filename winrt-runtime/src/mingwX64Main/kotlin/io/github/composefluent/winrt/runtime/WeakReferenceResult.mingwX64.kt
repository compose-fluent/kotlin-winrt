@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_get_weak_reference

// Keep the embedded read independent of the platform seams' thread-local initializers.
internal actual fun ComObjectReference.readWeakReferencePointer(): RawAddress {
    val bits = embeddedCallPointer.value
    if (!hasEmbeddedOwner || bits == 0L) return readWeakReferencePointerSlow()
    beginEmbeddedCall()
    val result = kotlin_winrt_get_weak_reference(bits.toULong())
    val weak = RawAddress(result.getLongAt(0))
    val hr = result.getIntAt(2)
    if (hr < 0 || !tryEndEmbeddedCall()) return finishEmbeddedWeakReferenceSlow(weak, hr)
    winRTKeepAlive(this)
    return weak
}

@RetainNativeEntry @NoNativeInline
private fun ComObjectReference.finishEmbeddedWeakReferenceSlow(weak: RawAddress, hr: Int): RawAddress {
    // Capture thread error information before a final Release can replace it.
    if (hr < 0) {
        try {
            throwOwnedInterfaceResultFailure(hr, weak, "IWeakReferenceSource.GetWeakReference")
        } catch (failure: Throwable) {
            ComWrappersSupport.rethrowAfterProjectionCleanup(failure) { endCallWithState(null) }
        }
    }
    try {
        endCallWithState(null)
    } catch (failure: Throwable) {
        if (weak != RawAddress.Null) ComWrappersSupport.failOwnedProjection(weak, failure)
        throw failure
    }
    return weak
}

@RetainNativeEntry @NoNativeInline
private fun ComObjectReference.readWeakReferencePointerSlow(): RawAddress {
    if (!comPtr.canUseScopedQueryInterfaceLease) return readWeakReferenceViaQuery()
    return readReservedOwnedAbiResult(beginCallWithState(), ::readAgileEventWeakReference)
}

@RetainNativeEntry @NoNativeInline
internal actual fun projectWeakReferenceMiss(pointer: RawAddress, type: WinRTTypeHandle): IWinRTObject? =
    ComWrappersSupport.projectUncachedWeakReference(pointer, type)
