package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic

// Never evict a published reference. A reentrant call may still be borrowing it.
// Non-literal collection inputs are admitted only on repeated identity.
private class ConstantString(val text: String, val owner: Any, val handle: RawAddress)
private class StringSlot {
    val entry = atomic<ConstantString?>(null)
    val candidate = atomic<String?>(null)
}

private val literalSlots = Array(128) { StringSlot() }

internal fun cachedInputString(value: String, literal: Boolean = false): RawAddress {
    if (value.isEmpty() || (!literal && value.length > 1024)) return RawAddress.Null
    val slot = literalSlots[value.hashCode() and 127]
    val existing = slot.entry.value
    if (existing != null) {
        return if (existing.text === value || existing.text == value) existing.handle else RawAddress.Null
    }
    return publishInputString(slot, value, literal)
}

@RetainNativeEntry @NoNativeInline
private fun publishInputString(slot: StringSlot, value: String, literal: Boolean): RawAddress {
    if (!literal && slot.candidate.getAndSet(value) !== value) return RawAddress.Null
    return withObjectReferenceLock(slot) {
        val current = slot.entry.value
        if (current != null) return@withObjectReferenceLock if (current.text == value) current.handle else RawAddress.Null
        val (owner, handle) = createConstantString(value)
        slot.entry.value = ConstantString(value, owner, handle)
        slot.candidate.value = null
        handle
    }
}

internal expect fun createConstantString(value: String): Pair<Any, RawAddress>

// Only initialize a permanent reference for a selected WinRT projection.
// A cache collision must still use the original key and scoped storage.
@PublishedApi
internal fun cachedLiteralHString(owner: ComPtr?, value: String): RawAddress =
    if (owner == null) RawAddress.Null else cachedInputString(value, literal = true)

@PublishedApi
internal fun appendLiteralHString(list: MutableList<String>, value: String): Boolean =
    if (list is WinRTListProjection.FromAbiHelper<String>) list.appendLiteral(value)
    else list.add(value)

@PublishedApi
internal fun writeLiteralHString(receiver: IWinRTObject, slot: Int, value: String) {
    val input = cachedInputString(value, literal = true)
    if (receiver is WinRTObjectBase<*> && receiver.embeddedPointerBits != 0L && (input.value != 0L || value.isEmpty())) {
        receiver.beginFusedEmbeddedCall()
        try {
            invokeLiteralHString(receiver.embeddedPointerBits, slot, input.value)
        } finally {
            try {
                receiver.endFusedEmbeddedCall()
            } finally {
                winRTKeepAlive(receiver)
            }
        }
    } else writeLiteralHStringSlow(receiver, slot, value, input)
}

internal expect fun invokeLiteralHString(bits: Long, slot: Int, input: Long)

@RetainNativeEntry @NoNativeInline
private fun writeLiteralHStringSlow(receiver: IWinRTObject, slot: Int, value: String, input: RawAddress) {
    receiver.nativeObject.withLeasedPointer { active ->
        if (input.value != 0L || value.isEmpty()) {
            WinRTPlatformApi.checkSucceededRaw(winRTDirectInvokeHResultAddress(active, slot, input))
        } else withWinRTHStringReference(value) {
            WinRTPlatformApi.checkSucceededRaw(winRTDirectInvokeHResultAddress(active, slot, it))
        }
    }
}
