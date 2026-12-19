@file:Suppress("NOTHING_TO_INLINE")

package io.github.composefluent.winrt.runtime

@PublishedApi
internal actual const val inlineManagedProjectionCalls: Boolean = true

@PublishedApi
internal actual inline fun beginComCall(reference: ComObjectReference) {
    reference.beginCallWithState()
}

@PublishedApi
internal actual inline fun pointerForActiveComCall(reference: ComObjectReference): RawComPtr =
    if (reference.directOwner != null) reference.directOwner.pointerForActiveCall()
    else (reference as WinRTGeneratedDelegateReference).leasedPointer

@PublishedApi
internal actual inline fun beginComCall(support: RawComObjectReferenceSupport) = support.beginCall()

@PublishedApi
internal actual inline fun endComCall(reference: ComObjectReference) {
    try {
        val owner = reference.directOwner
        if (owner == null) {
            (reference as WinRTGeneratedDelegateReference).endDelegateCall()
            return
        }
        val state = owner.eagerSupport
        if (state != null) state.endCall() else (owner as ComPtr.AgilePointerOwner).endPointerCall()
    } finally {
        winRTKeepAlive(reference)
    }
}
