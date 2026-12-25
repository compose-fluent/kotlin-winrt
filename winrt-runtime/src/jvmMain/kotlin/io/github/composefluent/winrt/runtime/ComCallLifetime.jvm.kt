@file:Suppress("NOTHING_TO_INLINE")

package io.github.composefluent.winrt.runtime

@PublishedApi
internal actual const val inlineManagedProjectionCalls: Boolean = false

// Let the JIT specialize these small
// calls instead of expanding every ownership branch into each generated ABI method.
@PublishedApi
internal actual fun beginComCall(reference: ComObjectReference) {
    reference.beginCallWithState()
}

@PublishedApi
internal actual fun pointerForActiveComCall(reference: ComObjectReference): RawComPtr =
    reference.activePointer()

@PublishedApi
internal actual inline fun beginComCall(support: RawComObjectReferenceSupport) = beginComCallJvm(support)

@PublishedApi
internal actual inline fun endComCall(reference: ComObjectReference) = endComCallJvm(reference)

@PublishedApi
internal fun beginComCallJvm(support: RawComObjectReferenceSupport) = support.beginCall()

@PublishedApi
internal fun endComCallJvm(reference: ComObjectReference) {
    try {
        val state = reference.eagerCallSupport
        if (state != null) state.endCall() else reference.finishCompactCall()
    } finally {
        winRTKeepAlive(reference)
    }
}

// K2 copies the finally block to every exit. Keep the argument cleanup here once.
@PublishedApi
@JvmSynthetic
internal fun endProjectedInterfaceCallJvm(
    value: Any?,
    lease: WinRTProjectionMarshaler?,
    owned: WinRTProjectionMarshaler?,
    borrowed: ComObjectReference?,
) {
    when {
        lease != null -> releaseWinRTManagedProjectionCallLease(lease, value as Any)
        owned != null -> releaseWinRTProjectionCallMarshaler(owned, value)
        borrowed != null -> borrowed.endCall()
    }
}
