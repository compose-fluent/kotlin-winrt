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
    if (existing != null) return if (existing.text == value) existing.handle else RawAddress.Null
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

@PublishedApi
internal fun writeLiteralHString(receiver: IWinRTObject, slot: Int, value: String) {
    val input = cachedInputString(value, literal = true)
    receiver.nativeObject.withLeasedPointer { active ->
        if (input.value != 0L || value.isEmpty()) {
            WinRTPlatformApi.checkSucceededRaw(winRTDirectInvokeHResultAddress(active, slot, input))
        } else withWinRTHStringReference(value) {
            WinRTPlatformApi.checkSucceededRaw(winRTDirectInvokeHResultAddress(active, slot, it))
        }
    }
}
