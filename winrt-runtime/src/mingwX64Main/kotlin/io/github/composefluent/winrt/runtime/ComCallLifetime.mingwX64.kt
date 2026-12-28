@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("NOTHING_TO_INLINE")

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_invoke_i32
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_invoke_no_args

internal actual typealias NoNativeInline = kotlin.native.NoInline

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

@PublishedApi
internal inline fun winRTNativeHResultNoArgs(instance: RawComPtr, slot: Int): Int =
    kotlin_winrt_invoke_no_args(instance.value.toULong(), slot)

@kotlin.native.NoInline
private fun throwNativeCallHResult(hr: Int): Nothing = throw ExceptionHelpers.exceptionFor(HResult(hr), "WinRT call")

private inline fun checkedNoArgs(instance: RawComPtr, slot: Int) {
    val hr = winRTNativeHResultNoArgs(instance, slot)
    if (hr < 0) throwNativeCallHResult(hr)
}

private inline fun checkedPacked32(instance: RawComPtr, slot: Int): Int {
    val packed = winRTPackedResultNoArgs(instance, slot)
    val hr = winRTPackedScalarResultHResult(packed)
    if (hr < 0) throwNativeCallHResult(hr)
    return packed.toInt()
}

private inline fun checkedWriteI32(instance: RawComPtr, slot: Int, value: Int) {
    val hr = kotlin_winrt_invoke_i32(instance.value.toULong(), slot, value)
    if (hr < 0) throwNativeCallHResult(hr)
}

// Capture error info while the receiver is still leased, even on the slow path.
private inline fun <T> ComObjectReference.externalCall(call: (RawComPtr) -> T): T {
    val state = beginExternalReferenceCall()
    try {
        return call(externalCallPointer(state))
    } finally {
        endCallWithState(state)
    }
}

@PublishedApi
internal fun winRTNativeReadPacked32(target: WinRTObjectBase<*>, slot: Int): Int {
    val bits = target.embeddedPointerBits
    if (bits == 0L) return winRTNativeReadPacked32(target.nativeObject, slot)
    target.beginFusedEmbeddedCall()
    try {
        return checkedPacked32(RawComPtr(bits), slot)
    } finally {
        target.endFusedEmbeddedCall()
        winRTKeepAlive(target)
    }
}

@PublishedApi
internal fun winRTNativeReadPacked32(reference: ComObjectReference, slot: Int): Int {
    val raw = reference.embeddedCallPointer
    if (raw.value == 0L) return readPacked32Slow(reference, slot)
    reference.beginEmbeddedCall()
    try {
        return checkedPacked32(raw, slot)
    } finally {
        reference.endEmbeddedCall()
        winRTKeepAlive(reference)
    }
}

@kotlin.native.NoInline
private fun readPacked32Slow(reference: ComObjectReference, slot: Int) =
    reference.externalCall { checkedPacked32(it, slot) }

@PublishedApi
internal fun winRTNativeWriteI32(target: WinRTObjectBase<*>, slot: Int, value: Int): Unit {
    val bits = target.embeddedPointerBits
    if (bits == 0L) return winRTNativeWriteI32(target.nativeObject, slot, value)
    target.beginFusedEmbeddedCall()
    try {
        return checkedWriteI32(RawComPtr(bits), slot, value)
    } finally {
        target.endFusedEmbeddedCall()
        winRTKeepAlive(target)
    }
}

@PublishedApi
internal fun winRTNativeWriteI32(reference: ComObjectReference, slot: Int, value: Int): Unit {
    val raw = reference.embeddedCallPointer
    if (raw.value == 0L) return writeI32Slow(reference, slot, value)
    reference.beginEmbeddedCall()
    try {
        return checkedWriteI32(raw, slot, value)
    } finally {
        reference.endEmbeddedCall()
        winRTKeepAlive(reference)
    }
}

@kotlin.native.NoInline
private fun writeI32Slow(reference: ComObjectReference, slot: Int, value: Int) =
    reference.externalCall { checkedWriteI32(it, slot, value) }

@PublishedApi
internal fun winRTNativeInvokeNoArgs(target: WinRTObjectBase<*>, slot: Int): Unit {
    val bits = target.embeddedPointerBits
    if (bits == 0L) return winRTNativeInvokeNoArgs(target.nativeObject, slot)
    target.beginFusedEmbeddedCall()
    try {
        return checkedNoArgs(RawComPtr(bits), slot)
    } finally {
        target.endFusedEmbeddedCall()
        winRTKeepAlive(target)
    }
}

@PublishedApi
internal fun winRTNativeInvokeNoArgs(reference: ComObjectReference, slot: Int): Unit {
    val raw = reference.embeddedCallPointer
    if (raw.value == 0L) return invokeNoArgsSlow(reference, slot)
    reference.beginEmbeddedCall()
    try {
        return checkedNoArgs(raw, slot)
    } finally {
        reference.endEmbeddedCall()
        winRTKeepAlive(reference)
    }
}

@kotlin.native.NoInline
private fun invokeNoArgsSlow(reference: ComObjectReference, slot: Int) =
    reference.externalCall { checkedNoArgs(it, slot) }
