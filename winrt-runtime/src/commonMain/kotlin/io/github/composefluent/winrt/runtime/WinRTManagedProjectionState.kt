package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.reflect.KClass

/**
 * Object-owned CCW identity selected by [ComWrappersSupport].
 *
 * The compiler plugin injects one instance into source classes that implement a
 * [WinRTProjectedInterface]. Current generated owners also keep the finalization
 * registration in their own field. Older owners retain the weak-cache lifetime.
 */
@OptIn(ExperimentalAtomicApi::class)
class WinRTManagedProjectionState {
    @PublishedApi
    internal val binding = AtomicReference<WinRTManagedProjectionStateBinding?>(null)

    // Accessed under the owner's object-reference lock. Optional ABI bindings
    // may miss without discarding this canonical identity.
    internal var ownedBinding: WinRTManagedProjectionStateBinding? = null

    @PublishedApi
    internal inline fun tryBorrowInspectableAbi(): RawAddress {
        val snapshot = binding.load() ?: return RawAddress.Null
        val prepared = snapshot.inspectableAbi
        if (prepared != RawAddress.Null) return prepared

        val abi = snapshot.cache.tryBorrowAbi(IID.IInspectable)
        if (abi != RawAddress.Null) binding.compareAndSet(snapshot, snapshot.withInspectable(abi))
        return abi
    }

    @PublishedApi
    internal fun tryBorrowAbi(interfaceId: Guid): RawAddress = tryBorrowAbiInline(interfaceId)

    @PublishedApi
    internal inline fun tryBorrowAbiInline(interfaceId: Guid): RawAddress {
        val snapshot = binding.load() ?: return RawAddress.Null
        if (
            snapshot.borrowedInterfaceIdLowBits == interfaceId.abiLowBits &&
            snapshot.borrowedInterfaceIdHighBits == interfaceId.abiHighBits
        ) {
            return snapshot.borrowedAbi
        }

        val abi = snapshot.cache.tryBorrowAbi(interfaceId)
        if (!PlatformAbi.isNull(abi)) {
            binding.compareAndSet(snapshot, snapshot.withInterface(interfaceId, abi, null))
        }
        return abi
    }

    @PublishedApi
    internal fun tryAcquireCallLease(knownManagedValue: Any, interfaceId: Guid): WinRTProjectionMarshaler? =
        tryAcquireCallLeaseInline(knownManagedValue, interfaceId)

    @PublishedApi
    internal inline fun tryAcquireCallLeaseInline(
        knownManagedValue: Any,
        interfaceId: Guid,
    ): WinRTProjectionMarshaler? {
        val snapshot = binding.load() ?: return null
        if (
            snapshot.borrowedInterfaceIdLowBits == interfaceId.abiLowBits &&
            snapshot.borrowedInterfaceIdHighBits == interfaceId.abiHighBits
        ) {
            snapshot.borrowedCallLease?.let {
                if (it is CompactCallLease && !it.acquire()) return null
                return it
            }
        }

        val lease = snapshot.cache.tryAcquireCallLease(knownManagedValue, interfaceId) ?: return null
        binding.compareAndSet(snapshot, snapshot.withInterface(interfaceId, lease.abi, lease))
        return lease
    }

    internal fun invalidateBorrowedAbi(source: WinRTManagedProjectionAbiSource) {
        replaceBinding(source) { snapshot ->
            WinRTManagedProjectionStateBinding(snapshot.generation, snapshot.cache)
        }
    }

    internal fun detachBinding(source: WinRTManagedProjectionAbiSource) {
        replaceBinding(source) { null }
    }

    private inline fun replaceBinding(
        source: WinRTManagedProjectionAbiSource,
        replacement: (WinRTManagedProjectionStateBinding) -> WinRTManagedProjectionStateBinding?,
    ) {
        while (true) {
            val snapshot = binding.load() ?: return
            if (snapshot.cache !== source) return
            // An in-flight lookup may still try to publish against an empty snapshot.
            if (binding.compareAndSet(snapshot, replacement(snapshot))) return
        }
    }
}

/**
 * Implementation hook for object-owned managed CCW state.
 *
 * The compiler injects [WinRTManagedProjectionStateOwner] into managed implementations of
 * projected interfaces. Keeping this hook out of every generated interface avoids a shared
 * default method across the complete projection hierarchy; specialized manual implementations can
 * still opt into the null default when direct state access is useful.
 */
interface WinRTManagedProjectionStateAccess {
    fun winRTManagedProjectionState(): WinRTManagedProjectionState? = null
}

interface WinRTManagedProjectionStateOwner : WinRTManagedProjectionStateAccess

/** Compiler hook implemented only when the owner's exact runtime class is statically known. */
interface WinRTManagedProjectionTypeOwner : WinRTManagedProjectionStateOwner {
    fun winRTManagedProjectionImplementationType(): KClass<*>
}

/**
 * Compiler implementation hook. The registration must be stored directly on the
 * managed owner, never on its separately accessible state. Retaining a state
 * snapshot must not prevent collection of an otherwise abandoned CCW owner.
 */
interface WinRTManagedProjectionLifetimeOwner : WinRTManagedProjectionStateOwner {
    fun winRTAttachManagedProjectionFinalization(registration: Any)
}

@PublishedApi
internal class WinRTManagedProjectionStateBinding private constructor(
    val generation: Int,
    val cache: WinRTManagedProjectionAbiSource,
    val borrowedInterfaceIdLowBits: Long,
    val borrowedInterfaceIdHighBits: Long,
    borrowedAbi: RawAddress,
    val borrowedCallLease: WinRTProjectionMarshaler?,
    val inspectableAbi: RawAddress,
) : WinRTProjectionMarshaler.PlatformOwned(borrowedAbi) {
    // Retain the published getter and both constructors. Only the winning
    // first call receives this snapshot as an owned marshaler. Its one-shot
    // close state lives on the compact owner, independently of later bindings.
    val borrowedAbi: RawAddress get() = abi

    override fun close() {
        (cache as? CompactCallOwner)?.close()
    }

    // The existing constructor is also called by already compiled projection code.
    constructor(
        generation: Int,
        cache: WinRTManagedProjectionAbiSource,
        borrowedInterfaceIdLowBits: Long = 0L,
        borrowedInterfaceIdHighBits: Long = 0L,
        borrowedAbi: RawAddress = RawAddress.Null,
        borrowedCallLease: WinRTProjectionMarshaler? = null,
    ) : this(generation, cache, borrowedInterfaceIdLowBits, borrowedInterfaceIdHighBits, borrowedAbi, borrowedCallLease, RawAddress.Null)

    // System.Object always borrows IInspectable. Keep its pointer alongside the last
    // typed interface so alternating generated parameters can reuse both addresses.
    fun withInspectable(abi: RawAddress) = WinRTManagedProjectionStateBinding(
        generation, cache, borrowedInterfaceIdLowBits, borrowedInterfaceIdHighBits, borrowedAbi, borrowedCallLease, abi,
    )

    fun withInterface(iid: Guid, abi: RawAddress, lease: WinRTProjectionMarshaler?) = WinRTManagedProjectionStateBinding(
        generation, cache, iid.abiLowBits, iid.abiHighBits, abi, lease, inspectableAbi,
    )
}

@PublishedApi
internal interface WinRTManagedProjectionAbiSource {
    fun tryBorrowAbi(interfaceId: Guid): RawAddress

    fun tryAcquireCallLease(
        knownManagedValue: Any,
        interfaceId: Guid,
    ): WinRTProjectionMarshaler?
}
