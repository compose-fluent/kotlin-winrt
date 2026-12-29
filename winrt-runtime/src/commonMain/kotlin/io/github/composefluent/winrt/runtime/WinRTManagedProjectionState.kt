package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import kotlin.reflect.KClass

/** Optional state for handwritten implementations and explicit state consumers. */
@InternalWinRTApi
class WinRTManagedProjectionState {
    private val binding = atomic<WinRTManagedProjectionStateBinding?>(null)

    internal fun snapshot() = binding.value
    internal fun publish(value: WinRTManagedProjectionStateBinding?) { binding.value = value }
    internal fun publishIfCurrent(expected: WinRTManagedProjectionStateBinding?, value: WinRTManagedProjectionStateBinding) =
        binding.compareAndSet(expected, value)

    // Accessed under the owner's object-reference lock. Optional ABI bindings
    // may miss without discarding this canonical identity.
    internal var ownedBinding: WinRTManagedProjectionStateBinding? = null

    @PublishedApi
    internal fun tryBorrowInspectableAbi(): RawAddress {
        val snapshot = binding.value ?: return RawAddress.Null
        val prepared = snapshot.inspectableAbi
        if (prepared != RawAddress.Null) return prepared

        val abi = snapshot.cache.tryBorrowAbi(IID.IInspectable)
        if (abi != RawAddress.Null) binding.compareAndSet(snapshot, snapshot.withInspectable(abi))
        return abi
    }

    @PublishedApi
    internal fun tryBorrowAbi(interfaceId: Guid): RawAddress {
        val snapshot = binding.value ?: return RawAddress.Null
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
    internal fun tryAcquireCallLease(
        knownManagedValue: Any,
        interfaceId: Guid,
    ): WinRTProjectionMarshaler? {
        val snapshot = binding.value ?: return null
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
            val snapshot = binding.value ?: return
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
@InternalWinRTApi
interface WinRTManagedProjectionStateAccess {
    fun winRTManagedProjectionState(): WinRTManagedProjectionState? = null
}

@InternalWinRTApi
interface WinRTManagedProjectionStateOwner : WinRTManagedProjectionStateAccess

// Only compiler-owned slots can publish a compact owner without a separate
// finalization hook. Handwritten owners keep serialized registration and attachment.
@InternalWinRTApi
interface WinRTCompiledProjectionLifetimeOwner : WinRTManagedProjectionLifetimeOwner

/** Compiler hook implemented only when the owner's exact runtime class is statically known. */
@InternalWinRTApi
interface WinRTManagedProjectionTypeOwner : WinRTManagedProjectionStateOwner {
    fun winRTManagedProjectionImplementationType(): KClass<*>
}

/**
 * Compiler implementation hook. The registration must be stored directly on the
 * managed owner, never on its separately accessible state. Retaining a state
 * snapshot must not prevent collection of an otherwise abandoned CCW owner.
 */
@InternalWinRTApi
interface WinRTManagedProjectionLifetimeOwner : WinRTManagedProjectionStateOwner {
    fun winRTAttachManagedProjectionFinalization(registration: Any)

    @InternalWinRTApi
    fun winRTReadManagedProjectionBinding(): Any?

    @InternalWinRTApi
    fun winRTWriteManagedProjectionBinding(binding: Any)

    // The compatibility writer only accepts published (non-null) bindings.
    @InternalWinRTApi
    fun winRTCompareAndSetManagedProjectionBinding(expected: Any?, update: Any?): Boolean =
        withObjectReferenceLock(this) {
            if (winRTReadManagedProjectionBinding() !== expected) return@withObjectReferenceLock false
            if (expected !== update) winRTWriteManagedProjectionBinding(requireNotNull(update))
            true
        }

    // Explicit consumers can request a stable, detachable state even before
    // publication. Generated calls never invoke this compatibility accessor.
    @OptIn(InternalWinRTApi::class)
    override fun winRTManagedProjectionState(): WinRTManagedProjectionState =
        withObjectReferenceLock(this) {
            var current = winRTReadManagedProjectionBinding()
            while (current !is WinRTManagedProjectionState) {
                val state = WinRTManagedProjectionState()
                if (current is ComWrappersSupport.CachedCcwHosts) current.attachStateView(state)
                if (winRTCompareAndSetManagedProjectionBinding(current, state)) return@withObjectReferenceLock state
                current = winRTReadManagedProjectionBinding()
            }
            current
        }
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
) {
    val borrowedAbi = borrowedAbi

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
