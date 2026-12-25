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
    reference.pointerForCallState(reference.callOwner?.eagerSupport)

@PublishedApi
internal actual inline fun beginComCall(support: RawComObjectReferenceSupport) = support.beginCall()

@PublishedApi
internal actual inline fun endComCall(reference: ComObjectReference) =
    reference.endCallWithState(reference.callOwner?.eagerSupport)
