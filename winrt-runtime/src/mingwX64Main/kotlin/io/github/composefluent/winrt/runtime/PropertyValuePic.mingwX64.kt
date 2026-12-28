@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_co_task_mem_free
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_property_read
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_property_read_wide
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_managed_owner_release

internal actual fun markPropertyTablePublished() = Unit

@Suppress("NOTHING_TO_INLINE")
internal actual inline fun readEmbeddedInterfacePointer(receiver: WinRTObjectBase<*>, bits: Long, slot: Int): RawAddress =
    withVtablePointerResult(RawComPtr(bits), slot) { hr, pointer ->
        if (hr < 0) throwOwnedInterfaceGetterFailure(receiver, hr, pointer)
        pointer
    }

@NoNativeInline
internal fun throwOwnedInterfaceGetterFailure(receiver: WinRTObjectBase<*>, hr: Int, pointer: RawAddress): Nothing {
    try {
        throwOwnedInterfaceResultFailure(hr, pointer, "WinRT call")
    } catch (failure: Throwable) {
        finishFailedGetter(receiver, failure)
    }
}

internal actual fun propertyRead(receiver: RawAddress, slot: Int, kind: Int, storage: RawAddress): Int =
    kotlin_winrt_property_read(receiver.value.toULong(), slot, kind, storage.value.toULong())

private const val MANAGED_OWNER_UNWRAP_CODE = 0x40000405
private const val INLINE_INT32_ARRAY_CODE = 0x40000404

@kotlin.native.NoInline
private fun discardWideProperty(code: Int, payload: RawAddress, count: Int, failure: Throwable): Nothing {
    when {
        (code == 0 || code == MANAGED_OWNER_UNWRAP_CODE) && payload != RawAddress.Null -> ComWrappersSupport.failOwnedProjection(payload, failure)
        code == 12 -> failure.attemptRelease { NativeStringMarshaller.disposeAbi(payload) }
        code > 1024 && code != INLINE_INT32_ARRAY_CODE -> failure.attemptRelease { decodeWidePropertySlow(code, payload, count, discard = true) }
    }
    throw failure
}

@kotlin.native.NoInline
private fun decodeWideProperty(code: Int, payload: RawAddress, count: Int): Any? {
    if (code == INLINE_INT32_ARRAY_CODE) return readBoxedInt32Array(payload, count)
    if (code == 4) return payload.value.toInt()
    if (code == 12) return try {
        NativeStringMarshaller.fromAbi(payload)
    } finally {
        NativeStringMarshaller.disposeAbi(payload)
    }
    if (code == 1028) {
        if (payload == RawAddress.Null) return null
        return try {
            readBoxedInt32Array(payload, count)
        } finally {
            kotlin_winrt_co_task_mem_free(payload.value.toULong())
        }
    }
    return decodeWidePropertySlow(code, payload, count, discard = false)
}

@kotlin.native.NoInline
private fun decodeWidePropertySlow(code: Int, payload: RawAddress, count: Int, discard: Boolean): Any? {
    val type = PropertyType.fromCode(code)
    if (code > 1024) {
        val adapter = checkNotNull(ValueBoxingInterop.adapterForPropertyTypeArray(type))
        if (discard) return adapter.disposeOwnedArray(count, payload)
        return adapter.consumeOwnedArray(count, payload)
    }
    return checkNotNull(ValueBoxingInterop.adapterForPropertyType(type)?.queriedScalarReader).fromBits(payload.value)
}

internal actual inline fun tryConsumeSystemProperty(pointer: RawAddress, hit: (Any?) -> Nothing) {
    val result = kotlin_winrt_property_read_wide(pointer.value.toULong(), -1, 0)
    val code = result.getIntAt(2)
    val payload = RawAddress(result.getLongAt(0))
    if (code < 0) throwOwnedInterfaceResultFailure(code, payload, "IPropertyValue")
    if (code > 0) hit(decodeWideProperty(code, payload, result.getIntAt(3)))
}

private inline fun <T> Any.readWideProperty(
    slot: Int, expected: Int, consume: (Int, RawAddress, Int) -> T,
): T {
    // Keep the tag and array length in one word across lease cleanup.
    var inlineArray: Array<Any?>? = null
    var status = 0L
    val payload = readPropertyAddress({ owned, failure ->
        discardWideProperty(status.toInt(), owned, (status ushr 32).toInt(), failure)
    }) { active ->
        val result = kotlin_winrt_property_read_wide(active.value.toULong(), slot, expected)
        status = result.getLongAt(1)
        val code = status.toInt()
        val raw = RawAddress(result.getLongAt(0))
        if (code < 0) throwOwnedInterfaceResultFailure(code, raw, "WinRT call")
        // Ending the lease can reenter COM and overwrite the borrowed TLS buffer.
        if (code == INLINE_INT32_ARRAY_CODE) inlineArray = readBoxedInt32Array(raw, result.getIntAt(3))
        raw
    }
    @Suppress("UNCHECKED_CAST")
    if (inlineArray != null) return inlineArray as T
    return consume(status.toInt(), payload, (status ushr 32).toInt())
}

private fun consumeInspectable(code: Int, payload: RawAddress, count: Int): Any? {
    if (code == 4) return payload.value.toInt()
    if (code == 11) return payload.value.toByte().toInt() != 0
    if (code == MANAGED_OWNER_UNWRAP_CODE) return consumeManagedInspectable(payload)
    if (code != 0) return decodeWideProperty(code, payload, count)
    return ComWrappersSupport.projectOwnedInspectableAfterPicMiss(payload, tryUseCache = true, unwrapManaged = true)
}

@Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
@RetainNativeEntry @NoNativeInline
private fun consumeManagedInspectable(payload: RawAddress): Any? {
    val live = if (ComWrappersSupport.hasPublishedProjection(payload)) null else knownCompactManagedOwnerValue(payload.value)
    if (live != null) {
        kotlin_winrt_managed_owner_release(payload.value)
        return live
    }
    return ComWrappersSupport.projectOwnedInspectableAfterPicMiss(payload, tryUseCache = true, unwrapManaged = true)
}

@NoNativeInline
private fun readOwnedInspectableSlow(receiver: ComObjectReference, slot: Int): Any? =
    receiver.readWideProperty(slot, 0, ::consumeInspectable)

private inline fun readEmbeddedInspectable(
    bits: Long, slot: Int, tryFinish: () -> Boolean, slow: (Int, RawAddress, Int) -> Any?,
): Any? {
    val result = kotlin_winrt_property_read_wide(bits.toULong(), slot, 0)
    val code = result.getIntAt(2)
    val payload = RawAddress(result.getLongAt(0))
    val count = result.getIntAt(3)
    if (code < 0 || code == INLINE_INT32_ARRAY_CODE || !tryFinish()) return slow(code, payload, count)
    return consumeInspectable(code, payload, count)
}

private inline fun finishInspectable(code: Int, payload: RawAddress, count: Int, finish: () -> Unit): Any? {
    val array = try {
        if (code < 0) throwOwnedInterfaceResultFailure(code, payload, "WinRT call")
        // Copy the borrowed TLS buffer before ending a potentially reentrant lease.
        if (code == INLINE_INT32_ARRAY_CODE) readBoxedInt32Array(payload, count) else null
    } catch (failure: Throwable) {
        ComWrappersSupport.rethrowAfterProjectionCleanup(failure) { finish() }
    }
    try {
        finish()
    } catch (failure: Throwable) {
        discardWideProperty(code, payload, count, failure)
    }
    return array ?: consumeInspectable(code, payload, count)
}

@PublishedApi
internal actual fun readOwnedInspectable(receiver: ComObjectReference, slot: Int): Any? {
    val bits = receiver.embeddedCallPointer.value
    if (bits == 0L) return readOwnedInspectableSlow(receiver, slot)
    receiver.beginEmbeddedCall()
    return readEmbeddedInspectable(bits, slot, {
        receiver.tryEndEmbeddedCall().also { winRTKeepAlive(receiver) }
    }) { code, payload, count -> finishInspectableSlow(receiver, code, payload, count) }
}

@NoNativeInline
private fun finishInspectableSlow(receiver: ComObjectReference, code: Int, payload: RawAddress, count: Int): Any? =
    finishInspectable(code, payload, count) {
        receiver.endEmbeddedCall()
        winRTKeepAlive(receiver)
    }

@PublishedApi
internal actual fun readOwnedInspectable(receiver: WinRTObjectBase<*>, slot: Int): Any? {
    val bits = receiver.embeddedPointerBits
    if (bits == 0L) return readOwnedInspectableSlow(receiver, slot)
    receiver.beginFusedEmbeddedCall()
    return readEmbeddedInspectable(bits, slot, {
        receiver.tryEndFusedEmbeddedCall().also { winRTKeepAlive(receiver) }
    }) { code, payload, count -> finishInspectableSlow(receiver, code, payload, count) }
}

@NoNativeInline
private fun finishInspectableSlow(receiver: WinRTObjectBase<*>, code: Int, payload: RawAddress, count: Int): Any? =
    finishInspectable(code, payload, count) {
        receiver.endFusedEmbeddedCall()
        winRTKeepAlive(receiver)
    }

@NoNativeInline
private fun readOwnedInspectableSlow(receiver: WinRTObjectBase<*>, slot: Int): Any? =
    readOwnedInspectable(receiver.nativeObject, slot)

private inline fun <T> readProperty(
    receiver: IWinRTObject, slot: Int, expected: Int, decode: (Long) -> T, cast: (Any?) -> T,
): T = (if (receiver is WinRTObjectBase<*>) receiver else receiver.nativeObject).readWideProperty(slot, expected) { code, payload, _ ->
    if (code > 0) decode(payload.value)
    else cast(ComWrappersSupport.projectOwnedInspectable(payload, tryUseCache = true, unwrapManaged = true))
}

@PublishedApi
internal actual fun readOwnedInspectableAsInt32(receiver: IWinRTObject, slot: Int): Int =
    readProperty(receiver, slot, 4, { it.toInt() }, { it as Int })

@PublishedApi
internal actual fun readOwnedInspectableAsInt64(receiver: IWinRTObject, slot: Int): Long =
    readProperty(receiver, slot, 6, { it }, { it as Long })

@PublishedApi
internal actual fun readOwnedInspectableAsSingle(receiver: IWinRTObject, slot: Int): Float =
    readProperty(receiver, slot, 8, { Float.fromBits(it.toInt()) }, { it as Float })

@PublishedApi
internal actual fun readOwnedInspectableAsDouble(receiver: IWinRTObject, slot: Int): Double =
    readProperty(receiver, slot, 9, { Double.fromBits(it) }, { it as Double })

@PublishedApi
internal actual fun readOwnedInspectableAsBoolean(receiver: IWinRTObject, slot: Int): Boolean =
    readProperty(receiver, slot, 11, { it.toByte().toInt() != 0 }, { it as Boolean })

@PublishedApi
internal actual fun readOwnedInspectableAsString(receiver: IWinRTObject, slot: Int): String =
    readProperty(receiver, slot, 12, { decodeWideProperty(12, RawAddress(it), 0) as String }, { it as String })
