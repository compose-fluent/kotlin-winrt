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

private fun checkedNoArgs(instance: RawComPtr, slot: Int) {
    val hr = winRTJvmInvokeVoid(instance, slot)
    if (hr < 0) throwCallFailure(hr)
}

private fun checkedPacked32(instance: RawComPtr, slot: Int): Int {
    val packed = winRTJvmPackedGetter(instance, slot)
    val hr = (packed ushr 32).toInt()
    if (hr < 0) throwCallFailure(hr)
    return packed.toInt()
}

private fun checkedWriteI32(instance: RawComPtr, slot: Int, value: Int) {
    val hr = winRTJvmInvokeI32(instance, slot, value)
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
internal fun winRTJvmReadPacked32(target: WinRTObjectBase<*>, slot: Int): Int {
    val bits = target.embeddedPointerBits
    if (bits == 0L) return winRTJvmReadPacked32(target.nativeObject, slot)
    target.beginFusedEmbeddedCall()
    try {
        return checkedPacked32(RawComPtr(bits), slot)
    } finally {
        target.finishEmbeddedJvm()
    }
}

@PublishedApi
internal fun winRTJvmReadPacked32(reference: ComObjectReference, slot: Int): Int {
    val raw = reference.embeddedCallPointer
    if (raw.value == 0L) return readPacked32Slow(reference, slot)
    reference.beginEmbeddedCall()
    try {
        return checkedPacked32(raw, slot)
    } finally {
        reference.finishEmbeddedJvm()
    }
}

private fun readPacked32Slow(reference: ComObjectReference, slot: Int) =
    reference.externalCall { checkedPacked32(it, slot) }

@PublishedApi
internal fun winRTJvmWriteI32(target: WinRTObjectBase<*>, slot: Int, value: Int): Unit {
    val bits = target.embeddedPointerBits
    if (bits == 0L) return winRTJvmWriteI32(target.nativeObject, slot, value)
    target.beginFusedEmbeddedCall()
    try {
        return checkedWriteI32(RawComPtr(bits), slot, value)
    } finally {
        target.finishEmbeddedJvm()
    }
}

@PublishedApi
internal fun winRTJvmWriteI32(reference: ComObjectReference, slot: Int, value: Int): Unit {
    val raw = reference.embeddedCallPointer
    if (raw.value == 0L) return writeI32Slow(reference, slot, value)
    reference.beginEmbeddedCall()
    try {
        return checkedWriteI32(raw, slot, value)
    } finally {
        reference.finishEmbeddedJvm()
    }
}

private fun writeI32Slow(reference: ComObjectReference, slot: Int, value: Int) =
    reference.externalCall { checkedWriteI32(it, slot, value) }

@PublishedApi
internal fun winRTJvmInvokeNoArgs(target: WinRTObjectBase<*>, slot: Int): Unit {
    val bits = target.embeddedPointerBits
    if (bits == 0L) return winRTJvmInvokeNoArgs(target.nativeObject, slot)
    target.beginFusedEmbeddedCall()
    try {
        return checkedNoArgs(RawComPtr(bits), slot)
    } finally {
        target.finishEmbeddedJvm()
    }
}

@PublishedApi
internal fun winRTJvmInvokeNoArgs(reference: ComObjectReference, slot: Int): Unit {
    val raw = reference.embeddedCallPointer
    if (raw.value == 0L) return invokeNoArgsSlow(reference, slot)
    reference.beginEmbeddedCall()
    try {
        return checkedNoArgs(raw, slot)
    } finally {
        reference.finishEmbeddedJvm()
    }
}

private fun invokeNoArgsSlow(reference: ComObjectReference, slot: Int) =
    reference.externalCall { checkedNoArgs(it, slot) }

private fun WinRTObjectBase<*>.finishEmbeddedJvm() {
    endFusedEmbeddedCall()
    winRTKeepAlive(this)
}

private fun ComObjectReference.finishEmbeddedJvm() {
    endEmbeddedCall()
    winRTKeepAlive(this)
}
