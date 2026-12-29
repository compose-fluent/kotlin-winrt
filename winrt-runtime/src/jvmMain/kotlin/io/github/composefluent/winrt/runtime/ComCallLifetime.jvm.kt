@file:Suppress("NOTHING_TO_INLINE")

package io.github.composefluent.winrt.runtime

@PublishedApi
internal actual const val inlineManagedProjectionCalls: Boolean = false

// Let the JIT specialize these small
// calls instead of expanding every ownership branch into each generated ABI method.
@PublishedApi
internal actual fun beginComCall(reference: ComObjectReference) {
    if (reference.embeddedCallPointer.value != 0L) reference.beginEmbeddedCall()
    else reference.beginExternalReferenceCall()
}

@PublishedApi
internal actual fun pointerForActiveComCall(reference: ComObjectReference): RawComPtr =
    reference.embeddedCallPointer.let { if (it.value != 0L) it else reference.externalCallPointer(reference.eagerCallSupport) }

@PublishedApi
internal actual inline fun beginComCall(support: RawComObjectReferenceSupport) = beginComCallJvm(support)

@PublishedApi
internal actual inline fun endComCall(reference: ComObjectReference) = endComCallJvm(reference)

@PublishedApi
internal fun beginComCallJvm(support: RawComObjectReferenceSupport) = support.beginCall()

@PublishedApi
internal fun endComCallJvm(reference: ComObjectReference) {
    if (reference.embeddedCallPointer.value != 0L) reference.finishEmbeddedJvm()
    else reference.endExternalReferenceCall(reference.eagerCallSupport)
}

private fun ComObjectReference.endExternalReferenceCall(state: RawComObjectReferenceSupport?) {
    try {
        if (state != null) state.endCall() else finishExternalReferenceCall()
    } finally {
        winRTKeepAlive(this)
    }
}

@PublishedApi
internal fun beginObjectCallJvm(target: WinRTObjectBase<*>) {
    if (target.embeddedPointerBits != 0L) target.beginFusedEmbeddedCall()
    else beginComCall(target.nativeObject)
}

@PublishedApi
internal fun pointerForActiveObjectCallJvm(target: WinRTObjectBase<*>): RawComPtr {
    val bits = target.embeddedPointerBits
    return if (bits != 0L) RawComPtr(bits) else pointerForActiveComCall(target.nativeObject)
}

@PublishedApi
internal fun endObjectCallJvm(target: WinRTObjectBase<*>) {
    if (target.embeddedPointerBits != 0L) target.finishEmbeddedJvm()
    else endComCallJvm(target.nativeObject)
}

// K2 copies the finally block to every exit. Keep the argument cleanup here once.
@PublishedApi
@JvmSynthetic
internal fun endProjectedInterfaceCallJvm(
    value: Any?,
    lease: ManagedProjectionCall?,
    owned: WinRTProjectionMarshaler?,
    borrowed: ComObjectReference?,
) {
    when {
        lease != null -> endManagedProjectionCall(lease, value as Any)
        owned != null -> releaseWinRTProjectionCallMarshaler(owned, value)
        borrowed != null -> borrowed.endCall()
    }
}

// A Unit signature avoids a synthetic KotlinNothingValueException at every call site.
private fun throwCallFailure(hr: Int) = ExceptionHelpers.throwExceptionForHR(hr, "WinRT call")

private fun checkedNoArgs(bits: Long, slot: Int) {
    val hr = winRTJvmInvokeVoidBits(bits, slot)
    if (hr < 0) throwCallFailure(hr)
}

private fun checkedPacked32(bits: Long, slot: Int): Int {
    val packed = winRTJvmPackedGetterBits(bits, slot)
    val hr = (packed ushr 32).toInt()
    if (hr < 0) throwCallFailure(hr)
    return packed.toInt()
}

private fun checkedWriteI32(bits: Long, slot: Int, value: Int) {
    val hr = winRTJvmInvokeI32Bits(bits, slot, value)
    if (hr < 0) throwCallFailure(hr)
}

// Capture error info while the receiver is still leased, even on the slow path.
private inline fun <T> ComObjectReference.externalCall(call: (RawComPtr) -> T): T {
    val state = beginExternalReferenceCall()
    try {
        return call(externalCallPointer(state))
    } finally {
        endExternalReferenceCall(state)
    }
}

@PublishedApi
@InternalWinRTApi
internal fun winRTJvmReadPacked32(target: WinRTObjectBase<*>, slot: Int): Int {
    val bits = target.embeddedPointerBits
    if (bits == 0L) return readPacked32Fallback(target, slot)
    return readEmbeddedPacked32(target, bits, slot)
}

private fun readPacked32Fallback(target: WinRTObjectBase<*>, slot: Int) =
    winRTJvmReadPacked32(target.nativeObject, slot)

private fun readEmbeddedPacked32(target: WinRTObjectBase<*>, bits: Long, slot: Int): Int {
    target.beginFusedEmbeddedCall()
    try {
        return checkedPacked32(bits, slot)
    } finally {
        target.finishEmbeddedJvm()
    }
}

@PublishedApi
@InternalWinRTApi
internal fun winRTJvmReadPacked32(reference: ComObjectReference, slot: Int): Int {
    val bits = reference.embeddedCallPointer.value
    if (bits == 0L) return readPacked32Slow(reference, slot)
    return readEmbeddedPacked32(reference, bits, slot)
}

private fun readEmbeddedPacked32(reference: ComObjectReference, bits: Long, slot: Int): Int {
    reference.beginEmbeddedCall()
    try {
        return checkedPacked32(bits, slot)
    } finally {
        reference.finishEmbeddedJvm()
    }
}

private fun readPacked32Slow(reference: ComObjectReference, slot: Int) =
    reference.externalCall { checkedPacked32(it.value, slot) }

@PublishedApi
@InternalWinRTApi
internal fun winRTJvmWriteI32(target: WinRTObjectBase<*>, slot: Int, value: Int): Unit {
    val bits = target.embeddedPointerBits
    if (bits == 0L) return writeI32Fallback(target, slot, value)
    return writeEmbeddedI32(target, bits, slot, value)
}

private fun writeI32Fallback(target: WinRTObjectBase<*>, slot: Int, value: Int) =
    winRTJvmWriteI32(target.nativeObject, slot, value)

private fun writeEmbeddedI32(target: WinRTObjectBase<*>, bits: Long, slot: Int, value: Int) {
    target.beginFusedEmbeddedCall()
    try {
        return checkedWriteI32(bits, slot, value)
    } finally {
        target.finishEmbeddedJvm()
    }
}

@PublishedApi
@InternalWinRTApi
internal fun winRTJvmWriteI32(reference: ComObjectReference, slot: Int, value: Int): Unit {
    val bits = reference.embeddedCallPointer.value
    if (bits == 0L) return writeI32Slow(reference, slot, value)
    return writeEmbeddedI32(reference, bits, slot, value)
}

private fun writeEmbeddedI32(reference: ComObjectReference, bits: Long, slot: Int, value: Int) {
    reference.beginEmbeddedCall()
    try {
        return checkedWriteI32(bits, slot, value)
    } finally {
        reference.finishEmbeddedJvm()
    }
}

private fun writeI32Slow(reference: ComObjectReference, slot: Int, value: Int) =
    reference.externalCall { checkedWriteI32(it.value, slot, value) }

@PublishedApi
@InternalWinRTApi
internal fun winRTJvmInvokeNoArgs(target: WinRTObjectBase<*>, slot: Int): Unit {
    val bits = target.embeddedPointerBits
    if (bits == 0L) return invokeNoArgsFallback(target, slot)
    return invokeEmbeddedNoArgs(target, bits, slot)
}

private fun invokeNoArgsFallback(target: WinRTObjectBase<*>, slot: Int) =
    winRTJvmInvokeNoArgs(target.nativeObject, slot)

private fun invokeEmbeddedNoArgs(target: WinRTObjectBase<*>, bits: Long, slot: Int) {
    target.beginFusedEmbeddedCall()
    try {
        return checkedNoArgs(bits, slot)
    } finally {
        target.finishEmbeddedJvm()
    }
}

@PublishedApi
@InternalWinRTApi
internal fun winRTJvmInvokeNoArgs(reference: ComObjectReference, slot: Int): Unit {
    val bits = reference.embeddedCallPointer.value
    if (bits == 0L) return invokeNoArgsSlow(reference, slot)
    return invokeEmbeddedNoArgs(reference, bits, slot)
}

private fun invokeEmbeddedNoArgs(reference: ComObjectReference, bits: Long, slot: Int) {
    reference.beginEmbeddedCall()
    try {
        return checkedNoArgs(bits, slot)
    } finally {
        reference.finishEmbeddedJvm()
    }
}

private fun invokeNoArgsSlow(reference: ComObjectReference, slot: Int) =
    reference.externalCall { checkedNoArgs(it.value, slot) }

private fun WinRTObjectBase<*>.finishEmbeddedJvm() {
    endFusedEmbeddedCall()
    winRTKeepAlive(this)
}

private fun ComObjectReference.finishEmbeddedJvm() {
    endEmbeddedCall()
    winRTKeepAlive(this)
}

internal actual fun mayBeManagedComObject(pointer: RawAddress): Boolean = true
internal actual fun tryUnwrapOwnedCompactManaged(pointer: RawAddress): Any? = null

internal actual fun invokeLiteralHString(bits: Long, slot: Int, input: Long) {
    val hr = winRTJvmInvokePtr(RawComPtr(bits), slot, input)
    if (hr < 0) throwCallFailure(hr)
}

@PublishedApi
@InternalWinRTApi
internal fun winRTJvmInvokeInspectable(target: WinRTObjectBase<*>, slot: Int, value: Any?) {
    val bits = target.embeddedPointerBits
    if (bits == 0L) return invokeInspectableFallback(target, slot, value)
    invokeEmbeddedInspectable(target, bits, slot, value)
}

private fun invokeInspectableFallback(target: WinRTObjectBase<*>, slot: Int, value: Any?) =
    winRTJvmInvokeInspectable(target.nativeObject, slot, value)

private fun invokeEmbeddedInspectable(target: WinRTObjectBase<*>, bits: Long, slot: Int, value: Any?) {
    target.beginFusedEmbeddedCall()
    try {
        invokeInspectableInput(bits, slot, value)
    } finally {
        target.finishEmbeddedJvm()
    }
}

@PublishedApi
@InternalWinRTApi
internal fun winRTJvmInvokeInspectable(reference: ComObjectReference, slot: Int, value: Any?) {
    val bits = reference.embeddedCallPointer.value
    if (bits == 0L) return invokeInspectableExternal(reference, slot, value)
    invokeEmbeddedInspectable(reference, bits, slot, value)
}

private fun invokeEmbeddedInspectable(reference: ComObjectReference, bits: Long, slot: Int, value: Any?) {
    reference.beginEmbeddedCall()
    try {
        invokeInspectableInput(bits, slot, value)
    } finally {
        reference.finishEmbeddedJvm()
    }
}

private fun invokeInspectableExternal(reference: ComObjectReference, slot: Int, value: Any?) {
    val state = reference.beginExternalReferenceCall()
    try {
        withInspectableInput(value) { checkedInspectable(reference.externalCallPointer(state).value, slot, it) }
    } finally {
        reference.endExternalReferenceCall(state)
    }
}

private fun invokeInspectableInput(bits: Long, slot: Int, value: Any?) {
    if (value == null) return checkedInspectable(bits, slot, 0L)
    invokeNonNullInspectable(bits, slot, value)
}

private fun invokeNonNullInspectable(bits: Long, slot: Int, value: Any) {
    val lease = tryBeginInspectableInput(value) ?: return invokeManagedInspectable(bits, slot, value)
    invokeLeasedInspectable(bits, slot, lease)
}

private fun invokeLeasedInspectable(bits: Long, slot: Int, lease: Any) {
    try {
        checkedInspectable(bits, slot, inspectableInputPointer(lease).value)
    } finally {
        endInspectableInput(lease)
    }
}

private fun invokeManagedInspectable(bits: Long, slot: Int, value: Any) {
    val borrowed = borrowInspectable(value)
    if (borrowed == 0L) return invokeMarshaledInspectable(bits, slot, value)
    invokeBorrowedInspectable(bits, slot, borrowed, value)
}

private fun invokeBorrowedInspectable(bits: Long, slot: Int, borrowed: Long, value: Any) {
    try {
        checkedInspectable(bits, slot, borrowed)
    } finally {
        java.lang.ref.Reference.reachabilityFence(value)
    }
}

private fun borrowInspectable(value: Any): Long =
    if (value is WinRTManagedProjectionLifetimeOwner) borrowLifetimeOwner(value)
    else borrowOtherInspectable(value)

@OptIn(InternalWinRTApi::class)
private fun borrowLifetimeOwner(value: WinRTManagedProjectionLifetimeOwner): Long {
    val slot = value.winRTReadManagedProjectionBinding()
    return if (slot is CompactCallOwner) slot.borrowInspectable().value else borrowOtherInspectable(value, slot).value
}

private fun borrowOtherInspectable(value: Any): Long = tryBorrowWinRTManagedInspectableAbi(value).value

private fun invokeMarshaledInspectable(bits: Long, slot: Int, value: Any) {
    val owned = WinRTObjectMarshaller.createInputMarshaler(value)
    try {
        checkedInspectable(bits, slot, owned.abi.value)
    } finally {
        owned.close()
    }
}

private fun checkedInspectable(bits: Long, slot: Int, input: Long) {
    val hr = winRTJvmInvokePtr(RawComPtr(bits), slot, input)
    if (hr < 0) throwCallFailure(hr)
}

private inline fun withInspectableInput(value: Any?, call: (Long) -> Unit) {
    if (value == null) return call(0L)
    val lease = tryBeginInspectableInput(value)
    var owned: WinRTObjectMarshaler? = null
    try {
        val address = if (lease != null) inspectableInputPointer(lease).value else borrowInspectable(value)
        if (lease == null && address == 0L) owned = WinRTObjectMarshaller.createInputMarshaler(value)
        call(owned?.abi?.value ?: address)
    } finally {
        if (lease != null) endInspectableInput(lease) else owned?.close()
        winRTKeepAlive(value)
    }
}
