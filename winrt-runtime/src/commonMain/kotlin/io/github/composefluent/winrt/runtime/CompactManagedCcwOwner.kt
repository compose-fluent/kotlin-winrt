package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic

// C++/WinRT root_implements keeps ordinary ABI ownership independent of its
// optional weak/control state. Native and the JVM bridge defer the managed CCW host
// until an operation needs its weak, tracker or metadata state.
internal interface CompactManagedCcwOwner : AutoCloseable {
    fun tryBorrowAbi(interfaceId: Guid): RawAddress
    fun tryAcquireOwnedAbi(iidLow: Long, iidHigh: Long, knownManagedValue: Any): RawAddress
    fun tryAcquireOwnedAbi(interfaceId: Guid?, knownManagedValue: Any): RawAddress
    fun tryCreateOwnedReference(interfaceId: Guid?, knownManagedValue: Any): ComObjectReference?
    fun tryCreateFirstMarshaler(interfaceId: Guid, knownManagedValue: Any): WinRTProjectionMarshaler?
    fun tryAcquireCallLease(interfaceId: Guid, knownManagedValue: Any): WinRTProjectionMarshaler?
    fun hostOrNull(): WinRTInspectableComObject?
    // Only the registry calls this while it still owns the native baseline.
    fun targetWasCollected(): Boolean
    fun releaseBaseline()
}

// The sign bit closes admission. The last reader releases a retired baseline.
// Keep this a primitive counter: writing managed references on every cached
// call would invoke the Native GC barrier twice per call.
internal abstract class CompactCallOwner(abi: RawAddress) :
    WinRTProjectionMarshaler.PlatformOwned(abi), CompactManagedCcwOwner {
    private val readers = atomic(0)
    private object Closed
    private val firstLease = atomic<Any?>(null)

    protected abstract fun pointerFor(interfaceId: Guid): RawAddress
    protected abstract fun dropBaseline()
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
            if (readers.compareAndSet(old, old or Int.MIN_VALUE)) {
                if (old == 0) dropBaseline()
                return
            }
        }
    }

    // Compiler-scoped calls retain the original argument until release.
    protected abstract fun isUnescapedBorrowBaseline(): Boolean
    protected abstract fun finishEscapedOrAdoptedCall(target: Any?)

    internal fun acquire(): Boolean = enter()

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

    // Preserve the first marshaler's idempotent close, including after reuse.
    override fun tryCreateFirstMarshaler(interfaceId: Guid, knownManagedValue: Any): WinRTProjectionMarshaler? {
        if (firstLease.value != null) return null
        val pointer = pointerFor(interfaceId)
        if (pointer == RawAddress.Null) return null
        // The cache may already have been created for another tear-off.
        val first = if (pointer == abi) this else WinRTProjectionMarshaler.owned(pointer, this)
        if (!enter()) return null
        if (!firstLease.compareAndSet(null, knownManagedValue)) {
            leave()
            return null
        }
        return first
    }

    override fun close() {
        val target = firstLease.getAndSet(Closed)
        if (target != null && target !== Closed) {
            releaseCall(target)
            winRTKeepAlive(target)
        }
    }

    @kotlin.concurrent.Volatile
    private var last: CompactCallLease? = null

    override fun tryAcquireCallLease(interfaceId: Guid, knownManagedValue: Any): WinRTProjectionMarshaler? {
        val pointer = pointerFor(interfaceId)
        if (pointer == RawAddress.Null) return null
        val lease = last?.takeIf { it.abi == pointer } ?: CompactCallLease(pointer, this).also { last = it }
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
): CompactManagedCcwOwner?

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
