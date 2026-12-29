@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE", "NOTHING_TO_INLINE")

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_invoke_i32
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_invoke_ptr_i32
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_invoke_no_args
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_managed_owner_release
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_pointer_result
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_invoke_ptr
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_wide_result_word
import kotlinx.cinterop.Vector128
import kotlinx.cinterop.UShortVar
import kotlin.native.internal.GCUnsafeCall
import kotlin.reflect.KClass

internal actual typealias NoNativeInline = kotlin.native.NoInline
internal actual typealias RetainNativeEntry = kotlin.native.Retain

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
@InternalWinRTApi
internal inline fun winRTNativeHResultNoArgs(instance: RawComPtr, slot: Int): Int =
    kotlin_winrt_invoke_no_args(instance.value.toULong(), slot)

@RetainNativeEntry @NoNativeInline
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
@InternalWinRTApi
internal inline fun winRTNativeHResultWord(instance: RawComPtr, slot: Int, arg: Long): Int =
    kotlin_winrt_invoke_ptr(instance.value.toULong(), slot, arg.toULong())

@PublishedApi
@InternalWinRTApi
internal inline fun winRTNativeWideResultWord(instance: RawComPtr, slot: Int, arg: Long): Vector128 =
    kotlin_winrt_wide_result_word(instance.value.toULong(), slot, arg.toULong())

// A final Release can replace the thread's error info. Translate before ending the lease.
private inline fun finishLease(owner: Any, hr: Int, end: () -> Unit) {
    try {
        if (hr < 0) throwNativeCallHResult(hr)
    } finally {
        try {
            end()
        } finally {
            winRTKeepAlive(owner)
        }
    }
}

@RetainNativeEntry @NoNativeInline
private fun finishEmbeddedCallSlow(target: WinRTObjectBase<*>, hr: Int) =
    finishLease(target, hr) { target.endFusedEmbeddedCall() }

@RetainNativeEntry @NoNativeInline
private fun finishEmbeddedCallSlow(reference: ComObjectReference, hr: Int) =
    finishLease(reference, hr) { reference.endEmbeddedCall() }

// The target has already lost the fused fast path. Lease the materialized
// reference directly rather than entering another generated receiver dispatch.
private inline fun <T> ComObjectReference.withFallbackPointer(call: (RawComPtr) -> T): T {
    val state = beginCallWithState()
    try {
        return call(pointerForCallState(state))
    } finally {
        endCallWithState(state)
    }
}

@RetainNativeEntry @NoNativeInline
private fun readPacked32Fallback(target: WinRTObjectBase<*>, slot: Int) =
    target.nativeObject.withFallbackPointer { checkedPacked32(it, slot) }

@PublishedApi
@InternalWinRTApi
internal fun winRTNativeReadPacked32(target: WinRTObjectBase<*>, slot: Int): Int {
    val bits = target.embeddedPointerBits
    if (bits == 0L) return readPacked32Fallback(target, slot)
    target.beginFusedEmbeddedCall()
    val packed = winRTPackedResultNoArgs(RawComPtr(bits), slot)
    val hr = winRTPackedScalarResultHResult(packed)
    if (hr < 0 || !target.tryEndFusedEmbeddedCall()) finishEmbeddedCallSlow(target, hr)
    winRTKeepAlive(target)
    return packed.toInt()
}

@PublishedApi
@InternalWinRTApi
internal fun winRTNativeReadPacked32(reference: ComObjectReference, slot: Int): Int {
    val raw = reference.embeddedCallPointer
    if (raw.value == 0L) return readPacked32Slow(reference, slot)
    reference.beginEmbeddedCall()
    val packed = winRTPackedResultNoArgs(raw, slot)
    val hr = winRTPackedScalarResultHResult(packed)
    if (hr < 0 || !reference.tryEndEmbeddedCall()) finishEmbeddedCallSlow(reference, hr)
    winRTKeepAlive(reference)
    return packed.toInt()
}

@RetainNativeEntry @NoNativeInline
private fun readPacked32Slow(reference: ComObjectReference, slot: Int) =
    reference.externalCall { checkedPacked32(it, slot) }

@RetainNativeEntry @NoNativeInline
private fun writeI32Fallback(target: WinRTObjectBase<*>, slot: Int, value: Int) =
    target.nativeObject.withFallbackPointer { checkedWriteI32(it, slot, value) }

@PublishedApi
@InternalWinRTApi
internal fun winRTNativeWriteI32(target: WinRTObjectBase<*>, slot: Int, value: Int): Unit {
    val bits = target.embeddedPointerBits
    if (bits == 0L) return writeI32Fallback(target, slot, value)
    target.beginFusedEmbeddedCall()
    val hr = kotlin_winrt_invoke_i32(bits.toULong(), slot, value)
    if (hr < 0 || !target.tryEndFusedEmbeddedCall()) finishEmbeddedCallSlow(target, hr)
    winRTKeepAlive(target)
}

@PublishedApi
@InternalWinRTApi
internal fun winRTNativeWriteI32(reference: ComObjectReference, slot: Int, value: Int): Unit {
    val raw = reference.embeddedCallPointer
    if (raw.value == 0L) return writeI32Slow(reference, slot, value)
    reference.beginEmbeddedCall()
    val hr = kotlin_winrt_invoke_i32(raw.value.toULong(), slot, value)
    if (hr < 0 || !reference.tryEndEmbeddedCall()) finishEmbeddedCallSlow(reference, hr)
    winRTKeepAlive(reference)
}

@RetainNativeEntry @NoNativeInline
private fun writeI32Slow(reference: ComObjectReference, slot: Int, value: Int) =
    reference.externalCall { checkedWriteI32(it, slot, value) }

@RetainNativeEntry @NoNativeInline
private fun invokeNoArgsFallback(target: WinRTObjectBase<*>, slot: Int) =
    target.nativeObject.withFallbackPointer { checkedNoArgs(it, slot) }

@PublishedApi
@InternalWinRTApi
internal fun winRTNativeInvokeNoArgs(target: WinRTObjectBase<*>, slot: Int): Unit {
    val bits = target.embeddedPointerBits
    if (bits == 0L) return invokeNoArgsFallback(target, slot)
    target.beginFusedEmbeddedCall()
    val hr = winRTNativeHResultNoArgs(RawComPtr(bits), slot)
    if (hr < 0 || !target.tryEndFusedEmbeddedCall()) finishEmbeddedCallSlow(target, hr)
    winRTKeepAlive(target)
}

@PublishedApi
@InternalWinRTApi
internal fun winRTNativeInvokeNoArgs(reference: ComObjectReference, slot: Int): Unit {
    val raw = reference.embeddedCallPointer
    if (raw.value == 0L) return invokeNoArgsSlow(reference, slot)
    reference.beginEmbeddedCall()
    val hr = winRTNativeHResultNoArgs(raw, slot)
    if (hr < 0 || !reference.tryEndEmbeddedCall()) finishEmbeddedCallSlow(reference, hr)
    winRTKeepAlive(reference)
}

@RetainNativeEntry @NoNativeInline
private fun invokeNoArgsSlow(reference: ComObjectReference, slot: Int) =
    reference.externalCall { checkedNoArgs(it, slot) }

@RetainNativeEntry @NoNativeInline
private fun throwOwnedStringFailure(hr: Int, handle: Long): Nothing {
    try {
        throwNativeCallHResult(hr)
    } finally {
        if (handle != 0L) windowsDeleteStringDirect(handle)
    }
}

@RetainNativeEntry @NoNativeInline
private fun consumeNonEmptyOwnedHString(handle: Long): String {
    try {
        val length = (readNativeWord(handle) ushr 32).toInt()
        require(length >= 0) { "HSTRING length exceeds the supported Kotlin String size." }
        if (length == 0) return ""
        val chars = readNativeWord(handle + 16).toNativeCPointer<UShortVar>()
            ?: error("Non-empty HSTRING has a null UTF-16 buffer.")
        return chars.toLengthAwareKString(length)
    } finally {
        windowsDeleteStringDirect(handle)
    }
}

private inline fun finishStringLease(owner: Any, hr: Int, handle: Long, end: () -> Unit) {
    try {
        if (hr < 0) throwOwnedStringFailure(hr, handle)
    } finally {
        try {
            end()
        } catch (failure: Throwable) {
            if (hr >= 0 && handle != 0L) windowsDeleteStringDirect(handle)
            throw failure
        } finally {
            winRTKeepAlive(owner)
        }
    }
}

private inline fun readStringHandle(bits: Long, slot: Int): Long {
    val result = kotlin_winrt_pointer_result(bits.toULong(), slot)
    val handle = result.getLongAt(0)
    val hr = result.getIntAt(2)
    if (hr < 0) throwOwnedStringFailure(hr, handle)
    return handle
}

@PublishedApi
@InternalWinRTApi
internal fun winRTNativeReadOwnedString(target: WinRTObjectBase<*>, slot: Int): String {
    val bits = target.embeddedPointerBits
    if (bits == 0L) return readOwnedStringSlow(target, slot)
    target.beginFusedEmbeddedCall()
    val result = kotlin_winrt_pointer_result(bits.toULong(), slot)
    val handle = result.getLongAt(0)
    val hr = result.getIntAt(2)
    if (hr < 0 || !target.tryEndFusedEmbeddedCall()) finishOwnedStringCall(target, hr, handle)
    winRTKeepAlive(target)
    return if (handle == 0L) "" else consumeNonEmptyOwnedHString(handle)
}

@RetainNativeEntry @NoNativeInline
private fun finishOwnedStringCall(target: WinRTObjectBase<*>, hr: Int, handle: Long) =
    finishStringLease(target, hr, handle) { target.endFusedEmbeddedCall() }

@RetainNativeEntry @NoNativeInline
private fun readOwnedStringSlow(target: WinRTObjectBase<*>, slot: Int): String =
    winRTNativeReadOwnedString(target.nativeObject, slot)

@PublishedApi
@InternalWinRTApi
internal fun winRTNativeReadOwnedString(reference: ComObjectReference, slot: Int): String {
    val bits = reference.embeddedCallPointer.value
    if (bits == 0L) return readOwnedStringSlow(reference, slot)
    reference.beginEmbeddedCall()
    val result = kotlin_winrt_pointer_result(bits.toULong(), slot)
    val handle = result.getLongAt(0)
    val hr = result.getIntAt(2)
    if (hr < 0 || !reference.tryEndEmbeddedCall()) finishOwnedStringCall(reference, hr, handle)
    winRTKeepAlive(reference)
    return if (handle == 0L) "" else consumeNonEmptyOwnedHString(handle)
}

@RetainNativeEntry @NoNativeInline
private fun finishOwnedStringCall(reference: ComObjectReference, hr: Int, handle: Long) =
    finishStringLease(reference, hr, handle) { reference.endEmbeddedCall() }

@RetainNativeEntry @NoNativeInline
private fun readOwnedStringSlow(reference: ComObjectReference, slot: Int): String =
    reference.externalCall { consumeOwnedHString(RawAddress(readStringHandle(it.value, slot))) }

@PublishedApi
@InternalWinRTApi
internal fun winRTNativeReadOwnedTypeName(target: WinRTObjectBase<*>, slot: Int): KClass<*>? {
    val bits = target.embeddedPointerBits
    if (bits == 0L) return readOwnedTypeNameSlow(target, slot)
    target.beginFusedEmbeddedCall()
    return try {
        readOwnedTypeNameForActiveCall(RawComPtr(bits), slot)
    } finally {
        if (!target.tryEndFusedEmbeddedCall()) finishEmbeddedCallSlow(target, 0)
        winRTKeepAlive(target)
    }
}

@RetainNativeEntry @NoNativeInline
private fun readOwnedTypeNameSlow(target: WinRTObjectBase<*>, slot: Int): KClass<*>? =
    winRTNativeReadOwnedTypeName(target.nativeObject, slot)

@PublishedApi
@InternalWinRTApi
internal fun winRTNativeReadOwnedTypeName(reference: ComObjectReference, slot: Int): KClass<*>? {
    val bits = reference.embeddedCallPointer.value
    if (bits == 0L) return readOwnedTypeNameSlow(reference, slot)
    reference.beginEmbeddedCall()
    return try {
        readOwnedTypeNameForActiveCall(RawComPtr(bits), slot)
    } finally {
        if (!reference.tryEndEmbeddedCall()) finishEmbeddedCallSlow(reference, 0)
        winRTKeepAlive(reference)
    }
}

@RetainNativeEntry @NoNativeInline
private fun readOwnedTypeNameSlow(reference: ComObjectReference, slot: Int): KClass<*>? =
    reference.externalCall { readOwnedTypeNameForActiveCall(it, slot) }

internal actual fun mayBeManagedComObject(pointer: RawAddress): Boolean = nativeOwnerKind(pointer.value) != 0 || hasExternalAliases

@GCUnsafeCall("kotlin_winrt_is_unwrappable_managed_owner")
private external fun isUnwrappableManagedOwner(address: Long): Int

internal actual fun tryUnwrapOwnedCompactManaged(pointer: RawAddress): Any? {
    val address = pointer.value
    if (isUnwrappableManagedOwner(address) == 0) return null
    val live = knownCompactManagedOwnerValue(address) ?: return null
    kotlin_winrt_managed_owner_release(address)
    return live
}

// The receiver outlives argument preparation and cleanup. Resolve its current
// apartment only after the argument is ready, as in the expanded recipe.
@PublishedApi
@InternalWinRTApi
internal fun winRTNativeInvokeInspectableI32(receiver: ComObjectReference, slot: Int, value: Any?, arg: Int) {
    val state = receiver.beginCallWithState()
    try {
        val lease = if (value != null) tryBeginInspectableInput(value) else null
        var owned: WinRTObjectMarshaler? = null
        try {
            var address = when {
                value == null -> RawAddress.Null
                lease != null -> inspectableInputPointer(lease)
                else -> borrowManagedInspectableNative(value)
            }
            if (lease == null && value != null && address.value == 0L) {
                owned = createInspectableInputSlow(value)
                address = owned.abi
            }
            val active = receiver.pointerForCallState(state)
            val hr = kotlin_winrt_invoke_ptr_i32(active.value.toULong(), slot, address.value.toULong(), arg)
            winRTKeepAlive(value)
            if (hr < 0) throwNativeCallHResult(hr)
        } finally {
            if (lease != null) endInspectableInput(lease) else owned?.close()
        }
    } finally {
        receiver.endCallWithState(state)
    }
}

@RetainNativeEntry @NoNativeInline
private fun createInspectableInputSlow(value: Any) = WinRTObjectMarshaller.createInputMarshaler(value)

@PublishedApi
@InternalWinRTApi
internal fun winRTNativeInvokeInspectable(target: WinRTObjectBase<*>, slot: Int, value: Any?) {
    val bits = target.embeddedPointerBits
    if (bits == 0L) return invokeInspectableFallback(target, slot, value)
    target.beginFusedEmbeddedCall()
    try {
        invokeInspectableInput(slot, value, { bits }) { invokeBoxedInspectable(bits, slot, it) }
    } finally {
        if (!target.tryEndFusedEmbeddedCall()) finishEmbeddedCallSlow(target, 0)
        winRTKeepAlive(target)
    }
}

@RetainNativeEntry @NoNativeInline
private fun invokeInspectableFallback(target: WinRTObjectBase<*>, slot: Int, value: Any?) =
    winRTNativeInvokeInspectable(target.nativeObject, slot, value)

@PublishedApi
@InternalWinRTApi
internal fun winRTNativeInvokeInspectable(reference: ComObjectReference, slot: Int, value: Any?) {
    val bits = reference.embeddedCallPointer.value
    if (bits == 0L) return invokeInspectableExternal(reference, slot, value)
    reference.beginEmbeddedCall()
    try {
        invokeInspectableInput(slot, value, { bits }) { invokeBoxedInspectable(bits, slot, it) }
    } finally {
        if (!reference.tryEndEmbeddedCall()) finishEmbeddedCallSlow(reference, 0)
        winRTKeepAlive(reference)
    }
}

@RetainNativeEntry @NoNativeInline
private fun invokeInspectableExternal(reference: ComObjectReference, slot: Int, value: Any?) {
    val state = reference.beginExternalReferenceCall()
    try {
        invokeInspectableInput(slot, value, { reference.externalCallPointer(state).value }) {
            invokeMarshaledInspectable(slot, it) { reference.externalCallPointer(state).value }
        }
    } finally {
        reference.endCallWithState(state)
    }
}

private inline fun invokeInspectableInput(
    slot: Int, value: Any?, receiver: () -> Long, boxed: (Any) -> Unit,
) {
    if (value == null) return checkedInspectable(receiver(), slot, 0L)
    val input = tryBeginInspectableInput(value)
    if (input != null) {
        try {
            val address = if (input is WinRTObjectBase<*>) input.embeddedPointerBits else inspectableInputPointer(input).value
            checkedInspectable(receiver(), slot, address)
        } finally {
            if (input is WinRTObjectBase<*> && input.tryEndFusedEmbeddedCall()) winRTKeepAlive(input)
            else endInspectableInput(input)
        }
        return
    }
    val borrowed = borrowManagedInspectableNative(value)
    if (borrowed.value != 0L) {
        try {
            checkedInspectable(receiver(), slot, borrowed.value)
        } finally {
            winRTKeepAlive(value)
        }
    } else {
        boxed(value)
    }
}

@RetainNativeEntry @NoNativeInline
private fun invokeBoxedInspectable(bits: Long, slot: Int, value: Any) =
    invokeMarshaledInspectable(slot, value) { bits }

private inline fun invokeMarshaledInspectable(slot: Int, value: Any, receiver: () -> Long) {
    val owned = createInspectableInputSlow(value)
    try {
        checkedInspectable(receiver(), slot, owned.abi.value)
    } finally {
        owned.close()
    }
}

private inline fun checkedInspectable(bits: Long, slot: Int, input: Long) {
    val hr = kotlin_winrt_invoke_ptr(bits.toULong(), slot, input.toULong())
    if (hr < 0) throwNativeCallHResult(hr)
}
