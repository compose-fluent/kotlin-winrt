package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic

// C++/WinRT root_implements keeps ordinary ABI ownership independent of its
// optional weak/control state. Native and the JVM bridge defer the managed CCW host
// until an operation needs its weak, tracker or metadata state.
internal interface CompactManagedCcwOwner {
    fun tryBorrowAbi(interfaceId: Guid): RawAddress
    fun tryAcquireOwnedAbi(iidLow: Long, iidHigh: Long, knownManagedValue: Any): RawAddress
    fun tryAcquireOwnedAbi(interfaceId: Guid?, knownManagedValue: Any): RawAddress
    fun tryCreateOwnedReference(interfaceId: Guid?, knownManagedValue: Any): ComObjectReference?
    fun createScopedMarshaler(interfaceId: Guid, knownManagedValue: Any): WinRTProjectionMarshaler?
    fun tryAcquireCallLease(interfaceId: Guid, knownManagedValue: Any): WinRTProjectionMarshaler?
    fun hostOrNull(): WinRTInspectableComObject?
    // Only the registry calls this while it still owns the native baseline.
    fun targetWasCollected(): Boolean
    fun releaseBaseline()
}

internal inline val WinRTInspectableComObject.ManagedCcwShape.compactMarshalingType: WinRTObjectReferenceMarshalingType
    get() = if (referencesAreAgile) WinRTObjectReferenceMarshalingType.Agile else WinRTObjectReferenceMarshalingType.Unknown

internal inline fun WinRTDelegateHandle.compactHostWhileLocked(
    target: Any?,
    allocate: (Any) -> Long,
    resolve: (Long, Any?) -> WinRTInspectableComObject?,
): WinRTInspectableComObject? {
    var address = compactPrimary
    if (address == 0L) {
        if (target == null) return null
        address = allocate(target)
        if (address == 0L) address = compactPrimary
    }
    if (address == retiredCompactPrimary) return observedCompactHost
    return resolve(address, target)
}

internal inline fun WinRTDelegateHandle.transferCompactBaselineWhileLocked(
    host: () -> WinRTInspectableComObject?,
    retire: (Long) -> Unit,
) {
    try {
        // A cache can reacquire through its full host after the handoff.
        checkNotNull(host())
    } finally {
        val address = retireCompactPrimary()
        if (address != 0L && address != retiredCompactPrimary) retire(address)
    }
}

internal inline fun wrapCompactOwnedReference(pointer: RawAddress, adopt: (RawComPtr) -> ComPtr): ComObjectReference? {
    if (pointer == RawAddress.Null) return null
    // The compact vtable owns this count even if a callback subsequently
    // materializes the full host. The wrapper can release through IUnknown.
    val owner = adopt(pointer.asRawComPtr())
    return try {
        ComObjectReference(owner)
    } catch (failure: Throwable) {
        owner.close()
        throw failure
    }
}

// The sign bit closes admission. The last reader releases a retired baseline.
// Keep this a primitive counter: writing managed references on every cached
// call would invoke the Native GC barrier twice per call.
@PublishedApi
internal abstract class CompactCallOwner(value: Any, final override val abi: RawAddress) :
    ComWrappersSupport.CachedCcwHosts(value), CompactManagedCcwOwner, ManagedProjectionCall {
    final override val compactLifetime: CompactManagedCcwOwner get() = this

    private val readers = atomic(0)
    // Immutable for the lifetime of this cache, including overlapping and
    // reentrant calls. A different IID never changes the primary address.
    @PublishedApi internal abstract fun matchesFirstIid(iid: Guid): Boolean

    protected abstract fun pointerFor(interfaceId: Guid): RawAddress
    protected abstract fun dropBaseline()
    protected open fun disconnectWeakSource() = Unit
    protected val baselineAlive: Boolean get() = readers.value >= 0

    private fun enter(): Boolean {
        while (true) {
            val old = readers.value
            if (old < 0) return false
            if (readers.compareAndSet(old, old + 1)) return true
        }
    }

    private fun leave() {
        if (readers.decrementAndGet() == Int.MIN_VALUE) dropBaseline()
    }

    override fun releaseBaseline() {
        while (true) {
            val old = readers.value
            if (old < 0) return
            if (old == 0) {
                if (!readers.compareAndSet(0, Int.MIN_VALUE)) continue
                dropBaseline()
            } else {
                // An outstanding call can outlive registry replacement. Reserve one
                // reader so the last caller cannot free storage during disconnection.
                if (!readers.compareAndSet(old, (old + 1) or Int.MIN_VALUE)) continue
                try {
                    disconnectWeakSource()
                } finally {
                    leave()
                }
            }
            return
        }
    }

    // Compiler-scoped calls retain the original argument until release.
    protected abstract fun isUnescapedBorrowBaseline(): Boolean
    protected abstract fun finishEscapedOrAdoptedCall(target: Any?)

    @PublishedApi internal fun acquire(): Boolean = enter()

    internal fun releaseCall(target: Any?) {
        if (isUnescapedBorrowBaseline()) {
            leave()
            return
        }
        releaseEscapedOrAdoptedCall(target)
    }

    private fun releaseEscapedOrAdoptedCall(target: Any?) {
        try {
            finishEscapedOrAdoptedCall(target)
        } finally {
            leave()
        }
    }

    override fun tryBorrowAbi(interfaceId: Guid): RawAddress {
        val pointer = pointerFor(interfaceId)
        if (pointer == RawAddress.Null || !enter()) return RawAddress.Null
        try {
            return if (targetWasCollected()) RawAddress.Null else pointer
        } finally {
            leave()
        }
    }

    final override fun endCall(target: Any) {
        releaseCall(target)
        winRTKeepAlive(target)
    }

    // The generated call keeps the target alive through the ABI invocation.
    // The descriptor's interface layout is immutable even after host adoption.
    protected abstract val inspectableAbi: RawAddress

    final override fun borrowInspectable(): RawAddress =
        if (registered) inspectableAbi else RawAddress.Null

    @PublishedApi
    internal inline fun beginCall(iid: Guid): ManagedProjectionCall? {
        if (!matchesFirstIid(iid)) return acquireView(iid)
        return if (acquire()) this else null
    }

    // Explicit marshalers may outlive the argument. Only the caller's handle
    // owns the strong reference. It is never reachable from the registry.
    override fun createScopedMarshaler(interfaceId: Guid, knownManagedValue: Any): WinRTProjectionMarshaler? {
        val pointer = pointerFor(interfaceId)
        if (pointer == RawAddress.Null) return null
        val result = ScopedMarshaler(pointer, this, knownManagedValue)
        return if (enter()) result else null
    }

    private class ScopedMarshaler(abi: RawAddress, val owner: CompactCallOwner, target: Any) :
        WinRTProjectionMarshaler.PlatformOwned(abi) {
        private val retained = atomic<Any?>(target)
        override fun close() { retained.getAndSet(null)?.let { owner.endCall(it) } }
    }

    final override fun tryAcquireCallLease(knownManagedValue: Any, interfaceId: Guid): WinRTProjectionMarshaler? =
        tryAcquireCallLease(interfaceId, knownManagedValue)

    override fun tryAcquireCallLease(interfaceId: Guid, knownManagedValue: Any): WinRTProjectionMarshaler? =
        acquireView(interfaceId)

    @PublishedApi
    internal fun acquireView(interfaceId: Guid): CompactCallLease? {
        val pointer = pointerFor(interfaceId)
        if (pointer == RawAddress.Null) return null
        val lease = lastLease?.takeIf { it.abi == pointer } ?: CompactCallLease(pointer, this).also { lastLease = it }
        return if (acquire()) lease else null
    }
}

@PublishedApi
internal class CompactCallLease(abi: RawAddress, private val owner: CompactCallOwner) :
    WinRTProjectionMarshaler.PlatformOwned(abi) {
    fun acquire(): Boolean = owner.acquire()
    fun release(target: Any?) = owner.releaseCall(target)
    override fun close() = owner.releaseCall(null)
}

internal expect val useCompactManagedCcwOwner: Boolean

// The event lock keeps the publishing call's transferred reference alive.
internal expect fun compactEventHasOtherReferences(pointer: RawAddress): Boolean

internal expect fun createCompactManagedCcwOwner(
    value: Any,
    definition: WinRTCcwDefinition,
    firstInterfaceId: Guid?,
): CompactCallOwner?

internal interface WinRTDelegateHandleStorage {
    val delegateHost: WinRTInspectableComObject?
}

internal interface PreparedCompactDelegateLayout : WinRTDelegateHandleStorage {
    override val delegateHost: WinRTInspectableComObject? get() = null
    fun createTransferredReference(target: Any, type: WinRTDelegateDescriptor): WinRTDelegateReference
    fun createEventReference(target: Any): RawAddress
    fun tryCreatePrimaryReference(handle: WinRTDelegateHandle, target: Any): WinRTDelegateReference?
    fun tryAcquireMarshalingReference(handle: WinRTDelegateHandle, target: Any, inspectable: Boolean): RawAddress
    fun tryCreateInterfaceReference(handle: WinRTDelegateHandle, target: Any, interfaceId: Guid): ComObjectReference?
    fun hostOrNull(handle: WinRTDelegateHandle, target: Any?): WinRTInspectableComObject?
    fun transferBaseline(handle: WinRTDelegateHandle, target: Any?)
    fun close(handle: WinRTDelegateHandle)
}

internal expect fun preparedCompactDelegateLayout(definition: WinRTCcwDefinition): PreparedCompactDelegateLayout?

internal expect fun platformRawEventEntryPoint(signature: ComMethodSignature): RawAddress
