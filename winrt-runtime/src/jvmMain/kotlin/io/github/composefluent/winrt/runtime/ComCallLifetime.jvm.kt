@file:Suppress("NOTHING_TO_INLINE")

package io.github.composefluent.winrt.runtime

@PublishedApi
internal actual const val inlineManagedProjectionCalls: Boolean = false

// JVM references always keep detached support. Let the JIT specialize these small
// calls instead of expanding every ownership branch into each generated ABI method.
@PublishedApi
internal actual fun beginComCall(reference: ComObjectReference) = beginComCallJvm(reference.comPtr.support)

@PublishedApi
internal actual fun pointerForActiveComCall(reference: ComObjectReference): RawComPtr =
    reference.comPtr.support.pointerForCurrentContext()

@PublishedApi
internal actual inline fun beginComCall(support: RawComObjectReferenceSupport) = beginComCallJvm(support)

@PublishedApi
internal actual inline fun endComCall(reference: ComObjectReference) = endComCallJvm(reference)

@PublishedApi
internal fun beginComCallJvm(support: RawComObjectReferenceSupport) = support.beginCall()

@PublishedApi
internal fun endComCallJvm(reference: ComObjectReference) {
    try {
        reference.comPtr.support.endCall()
    } finally {
        winRTKeepAlive(reference)
    }
}
