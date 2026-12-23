@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicReference

/**
 * Common managed state reached from every ABI interface exposed by one CCW.
 *
 * This is the Kotlin equivalent of CsWinRT's `ComInterfaceDispatch.GetInstance` binding:
 * generated inbound entry points recover the managed value directly, while compatibility
 * callbacks can reach the owning host without maintaining a second platform registry shape.
 */
@PublishedApi
internal sealed class ManagedComInboundBinding(
    value: Any?,
    internal val weak: Boolean,
    @PublishedApi internal val interfaceObjectBaseWord: Long,
    @PublishedApi internal val interfaceObjectSizeBytes: Long,
    borrowReady: Boolean,
    referenceCounterStorage: RawAddress,
    referenceCounterStorageView: OwnedNativeAllocation,
    referenceCounterStorageOffsetBytes: Long,
    deferWeakReference: Boolean = false,
    initialNativeReference: Boolean = false,
    initialInboundPublication: Boolean = initialNativeReference,
    initializeReferenceCounter: Boolean = true,
) : ManagedComHostState(
    borrowReady = borrowReady,
    referenceCounterStorage = referenceCounterStorage,
    referenceCounterStorageView = referenceCounterStorageView,
    referenceCounterStorageOffsetBytes = referenceCounterStorageOffsetBytes,
    initialNativeReference = initialNativeReference,
    initialInboundPublication = initialInboundPublication,
    initializeReferenceCounter = initializeReferenceCounter,
) {
    // This binding is the CCW. Its reference counter is embedded in the ABI block,
    // which the host releases after inbound cache invalidation.
    final override fun disposeClosedHost(wasPublished: Boolean, allowScopedReuse: Boolean) {
        if (wasPublished) clearManagedComInboundHotEntry(this)
        if (allowScopedReuse && tryRecycleScopedDelegateHost(host)) return
        try {
            disposeReferenceCounterStorage(ownsStorage = false)
        } finally {
            host.cleanup()
        }
    }

    @PublishedApi
    @kotlin.concurrent.Volatile
    internal var weakReference = value
        .takeIf { weak && !deferWeakReference }
        ?.let(::PlatformManagedComInboundWeakReference)

    @PublishedApi
    @kotlin.concurrent.Volatile
    internal var strongValue = value.takeUnless { weak && !initialNativeReference }
        private set

    @kotlin.concurrent.Volatile
    private var trackerValue: Any? = null

    // The CCW itself is the dispatch instance. The platform root is installed after
    // the derived host has initialized its fields, immediately before attaching its records.
    @PublishedApi
    internal abstract val host: WinRTInspectableComObject
    internal abstract val platformHandle: RawAddress

    @PublishedApi
    internal inline fun get(): Any? = peek() ?: host.materializeNativeCapture()

    @PublishedApi
    internal inline fun peek(): Any? = strongValue ?: weakReference?.get()

    @PublishedApi
    internal inline fun containsInterfacePointer(thisWord: Long): Boolean {
        // The generated primary interface is normally the first record. Keep
        // repeated calls to that slot as cheap as an exact-pointer cache hit.
        if (thisWord == interfaceObjectBaseWord) return true
        val offset = thisWord - interfaceObjectBaseWord
        return offset.toULong() < interfaceObjectSizeBytes.toULong() &&
            offset and (managedComInterfaceObjectSizeBytes - 1L) == 0L
    }

    @PublishedApi
    internal fun publishHotEntry(): Boolean {
        if (!tryBeginInboundCachePublication()) {
            return false
        }
        try {
            managedComInboundHotEntry.store(this)
        } finally {
            endInboundCachePublication()
        }
        return true
    }

    private fun pin(): Boolean {
        if (!weak || strongValue != null) {
            return true
        }
        val value = get() ?: return false
        strongValue = value
        return true
    }

    private fun pinKnownValue(value: Any): Boolean {
        if (!weak) {
            return true
        }
        val pinnedValue = strongValue
        if (pinnedValue != null) {
            return pinnedValue === value
        }
        // A reader of an old managed cache entry must not repin a different
        // target after this host has been reused and then unpinned by COM.
        val weakTarget = weakReference
        if (weakTarget != null && weakTarget.get() !== value) return false
        // A reused native capture has no managed identity until materialization.
        // After observing the volatile pending marker cleared, reread the target:
        // materialization publishes it before clearing that marker. An old cache
        // reader must never replace this newly published identity with its SAM.
        if (host.hasPendingNativeCapture) return false
        val materialized = strongValue
        if (materialized != null) return materialized === value
        strongValue = value
        return true
    }

    internal fun setRecycledDelegateTarget(value: Any?) {
        strongValue = value
        trackerValue = null
    }

    override fun unpin() {
        if (weak) {
            // Native/tracker ownership transitions serialize this publication. A
            // delegate's first reference receives the known target from its handle;
            // allocate weak storage only if the host must survive without that root.
            if (weakReference == null) {
                strongValue?.let { weakReference = PlatformManagedComInboundWeakReference(it) }
            }
            strongValue = null
        }
    }

    override fun tryPin(knownManagedValue: Any?): Boolean =
        if (knownManagedValue == null) pin() else pinKnownValue(knownManagedValue)

    override fun tryPinTracker(): Boolean {
        if (!weak || trackerValue != null) return true
        trackerValue = get() ?: return false
        return true
    }

    override fun unpinTracker() {
        trackerValue = null
    }

    // A live COM owner has its own root. A cleared tracker value cannot be
    // collected again. Never acquire a fresh strong reference through get().
    override val trackerPinMayBeSoleRoot: Boolean
        get() = trackerValue != null && strongValue == null

    internal fun attach(
        objectMemory: RawAddress,
        objectMemoryView: OwnedNativeAllocation? = null,
        objectMemoryOffsetBytes: Long = 0L,
    ) {
        if (objectMemoryView != null) {
            objectMemoryView.writePointer(
                objectMemoryOffsetBytes + managedComInboundBindingSlot * Long.SIZE_BYTES.toLong(),
                platformHandle,
            )
        } else {
            PlatformAbi.writePointerAt(objectMemory, managedComInboundBindingSlot, platformHandle)
        }
    }

    internal fun disposeInboundBinding() {
        // Released hosts can remain reachable through a closed handle. Their binding
        // must no longer own the target, including hosts with a strong initial target.
        strongValue = null
        trackerValue = null
        platformDisposeManagedComInboundBindingHandle(this, platformHandle)
    }
}

@PublishedApi
internal val managedComInboundHotEntry = AtomicReference<ManagedComInboundBinding?>(null)

// ComWrappers allocates the interface records using the prepared type layout.
// Each record contains the vtable, binding, reference counter, and QI table.
@PublishedApi
internal const val managedComInterfaceObjectSizeBytes: Long = 4L * Long.SIZE_BYTES

internal fun clearManagedComInboundHotEntry(binding: ManagedComInboundBinding) {
    while (true) {
        val hot = managedComInboundHotEntry.load() ?: return
        if (hot !== binding || managedComInboundHotEntry.compareAndSet(hot, null)) {
            return
        }
    }
}

/**
 * Platform weak storage dedicated to managed CCW inbound dispatch.
 *
 * Common code owns weak-versus-strong transitions. The target implementation only
 * supplies the cheapest GC-correct weak read and deterministic handle disposal.
 */
@PublishedApi
internal expect class PlatformManagedComInboundWeakReference(value: Any) : AutoCloseable {
    @PublishedApi
    internal inline fun get(): Any?

    override fun close()
}

// Register the completed layout before exposing an interface that uses it.
internal expect fun platformRegisterManagedVtable(pointer: RawAddress)

internal expect fun platformCreateManagedComInboundBindingHandle(
    binding: ManagedComInboundBinding,
    canonicalObjectMemory: RawAddress,
): RawAddress

internal expect fun platformDisposeManagedComInboundBindingHandle(
    binding: ManagedComInboundBinding,
    platformHandle: RawAddress,
)

internal expect fun platformCreateInspectableQueryInterfaceCallback(): NativeCallbackHandle

internal expect fun platformCreateInspectableAddRefCallback(): NativeCallbackHandle

internal expect fun platformCreateInspectableReleaseCallback(): NativeCallbackHandle

@PublishedApi
internal inline fun winRTProjectionInboundManagedValue(thisWord: Long): Any? =
    platformWinRTProjectionInboundManagedValue(thisWord)

// Share dispatch across JVM callbacks and keep Native's compact-owner lookup inline.
@PublishedApi
internal expect fun platformWinRTProjectionInboundManagedValue(thisWord: Long): Any?

/**
 * Recovers the common inbound binding carried by a managed CCW interface pointer.
 *
 * The common hot binding recognizes every interface record in its immutable CCW allocation,
 * mirroring `ComInterfaceDispatch.GetInstance` without allocating a separate cache entry.
 * On a miss, Native reads the embedded binding handle and JVM resolves its platform registry.
 */
@PublishedApi
internal inline fun winRTProjectionInboundBinding(thisWord: Long): ManagedComInboundBinding? {
    if (thisWord == 0L) return null
    val hot = managedComInboundHotEntry.load()
    if (hot != null && hot.containsInterfacePointer(thisWord)) {
        return hot
    }
    val binding = platformWinRTProjectionInboundBinding(thisWord) ?: return null
    return if (binding.publishHotEntry()) binding else null
}

/** Converts one borrowed inbound COM pointer into the owned reference consumed by projection code. */
@PublishedApi
internal inline fun winRTProjectionInboundRetainAddress(address: RawAddress): RawAddress {
    if (!PlatformAbi.isNull(address)) {
        WinRTPlatformApi.addRefRaw(address)
    }
    return address
}

@PublishedApi
internal expect inline fun platformWinRTProjectionInboundBinding(thisWord: Long): ManagedComInboundBinding?

/**
 * Returns the inbound binding only when [thisWord] is known to use this runtime's CCW layout.
 *
 * Native verifies the IUnknown vtable prefix before reading the private binding slot. JVM verifies
 * that the vtable was allocated by this runtime before reading the canonical-address slot.
 */
internal expect fun platformTryWinRTProjectionInboundBinding(thisWord: Long): ManagedComInboundBinding?

internal expect inline fun platformReadRegisteredManagedValue(thisWord: Long, unregistered: () -> Any?): Any?

/** Releases a reference that was created directly from this runtime's own CCW interface table. */
internal fun tryReleaseManagedCcwReference(canonicalObjectMemory: RawAddress): Boolean {
    if (PlatformAbi.isNull(canonicalObjectMemory)) {
        return false
    }
    val binding = platformWinRTProjectionInboundBinding(canonicalObjectMemory.value) ?: return false
    binding.host.releaseKnownLocalReference()
    return true
}

@PublishedApi
internal const val managedComInboundBindingSlot = 1
@PublishedApi
internal const val managedComReferenceCounterSlot = 2
internal const val managedComQueryInterfaceTableSlot = 3
