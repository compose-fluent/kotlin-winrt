package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

@PublishedApi
@OptIn(InternalWinRTApi::class)
internal inline fun borrowOwnedInspectable(value: WinRTManagedProjectionLifetimeOwner): RawAddress {
    val slot = value.winRTReadManagedProjectionBinding()
    if (slot is CompactCallOwner) return slot.borrowInspectable()
    return borrowOtherInspectable(value, slot)
}

@PublishedApi
@NoNativeInline
internal fun borrowOtherInspectable(value: WinRTManagedProjectionLifetimeOwner, slot: Any?): RawAddress {
    if (value is IWinRTObject || value is WinRTComposableObject || value is WinRTProjectedDelegate) return RawAddress.Null
    return when (slot) {
        is ComWrappersSupport.CachedCcwHosts -> slot.borrowInspectable()
        is WinRTManagedProjectionState -> slot.tryBorrowInspectableAbi()
        else -> RawAddress.Null
    }
}

@InternalWinRTApi
interface WinRTProjectedDelegate {
    fun createWinRTDelegateHandle(): WinRTDelegateHandle
}

@PublishedApi
internal fun beginProjectedObjectInput(value: Any?): Any? {
    if (value == null) return null
    borrowDefaultPointerForMarshaling(value, null)?.let { return it }
    val reference = (value as IWinRTObject).nativeObject
    reference.beginCall()
    return reference
}

@PublishedApi
internal fun projectedObjectInputPointer(owner: Any?): RawAddress = when (owner) {
    is WinRTObjectBase<*> -> RawAddress(owner.embeddedPointerBits)
    is ComObjectReference -> owner.pointerForActiveCall().asRawAddress()
    else -> RawAddress.Null
}

@PublishedApi
internal fun endProjectedObjectInput(owner: Any?) {
    if (owner is ComObjectReference) owner.endCall() else endInspectableInput(owner)
}

// A typed input can reuse the default vtable only when no explicit cache
// entry overrides it. Managed, composable and secondary views use normal lookup.
@PublishedApi
internal fun borrowDefaultPointerForMarshaling(value: Any?, type: WinRTTypeHandle?): Any? {
    if (value !is WinRTObjectBase<*> || value.embeddedPointerBits == 0L ||
        value !is WinRTNativeProjectionInput || value is WinRTManagedProjectionStateOwner ||
        value is WinRTComposableObject || !value.hasUnwrappableNativeObject
    ) return null
    if (type != null && (value.primaryTypeHandle?.interfaceId != type.interfaceId ||
            value.cachedInterfaceForMarshaling(type) != null)) return null
    value.beginFusedEmbeddedCall()
    return value
}

// Keep the exact leased reference across reentrant close, owner promotion or wrapper mutation.
// Only generated native inputs promise an inspectable ABI and a stable native identity.
@PublishedApi
@NoNativeInline
internal fun tryBeginInspectableInput(value: Any?): Any? {
    if (value is WinRTProjectedDelegate && value !is IWinRTObject) {
        return ProjectedDelegateCcwCache.acquireCallReference(value)
    }
    if (value !is WinRTObjectBase<*> || value !is WinRTNativeProjectionInput ||
        value is WinRTManagedProjectionStateOwner || value is WinRTComposableObject ||
        value is WinRTProjectedDelegate || !value.hasUnwrappableNativeObject
    ) return null
    if (value.embeddedPointerBits != 0L) {
        value.beginFusedEmbeddedCall()
        return value
    }
    val reference = value.nativeObject as? InspectableReference ?: return null
    if (!reference.hasEmbeddedOwner) return null
    reference.beginEmbeddedCall()
    return reference
}

@PublishedApi
@NoNativeInline
internal fun inspectableInputPointer(reference: Any?): RawAddress = when (reference) {
    is WinRTObjectBase<*> -> RawAddress(reference.embeddedPointerBits)
    is WinRTInspectableComObject -> reference.initialInspectableReference()
    is ComObjectReference -> reference.embeddedCallPointer.asRawAddress()
    else -> RawAddress.Null
}

@PublishedApi
@NoNativeInline
internal fun endInspectableInput(reference: Any?) {
    if (reference == null) return
    try {
        if (reference is WinRTObjectBase<*>) reference.endFusedEmbeddedCall()
        else if (reference is WinRTInspectableComObject) reference.releaseCallReference()
        else (reference as ComObjectReference).endEmbeddedCall()
    } finally {
        winRTKeepAlive(reference)
    }
}

/** The generated synchronous System.Object call owns this QI reference until its finally block. */
@InternalWinRTApi
fun tryAcquireWinRTNativeInspectableInput(value: Any?): RawAddress {
    if (value !is WinRTNativeProjectionInput || value is WinRTManagedProjectionStateOwner ||
        value is WinRTComposableObject || value is WinRTProjectedDelegate || value is ComObjectReference ||
        !value.hasUnwrappableNativeObject
    ) return RawAddress.Null
    return value.nativeObject.comPtr.tryAcquireScopedQueryInterfaceAbi(IID.IInspectable)
}

@InternalWinRTApi
fun releaseWinRTNativeInspectableInput(pointer: RawAddress, value: Any?) {
    try {
        disposeComAbi(pointer)
    } finally {
        winRTKeepAlive(value)
    }
}

@InternalWinRTApi
class WinRTObjectMarshaler internal constructor(
    val abi: RawAddress,
    private val owner: AutoCloseable?,
) : AutoCloseable {
    internal constructor(abi: RawAddress) : this(abi, owner = null)

    // Keep the callback constructor available to existing compiled callers.
    internal constructor(abi: RawAddress, cleanup: () -> Unit = {}) : this(abi, AutoCloseable(cleanup))

    @NoNativeInline
    override fun close() {
        owner?.close()
    }
}

@InternalWinRTApi
object WinRTObjectMarshaller {
    fun createMarshaler(
        value: Any?,
        declaredReferenceArrayElementType: KClass<*>? = null,
    ): WinRTObjectMarshaler = createMarshaler(value, declaredReferenceArrayElementType, scopedCall = false)

    /**
     * For generated synchronous calls only. The caller must close the result exactly once
     * in a finally block. Explicit [ComObjectReference] inputs, eligible RCWs and managed
     * delegates may hold temporary COM references without a per-call Cleaner.
     * Use [createMarshaler] when the result can outlive the call or be abandoned.
     */
    @NoNativeInline
    fun createInputMarshaler(value: Any?): WinRTObjectMarshaler =
        tryBorrowInput(value) ?: createMarshaler(value, declaredReferenceArrayElementType = null, scopedCall = true)

    private fun tryBorrowInput(value: Any?): WinRTObjectMarshaler? {
        val reference = tryBeginInspectableInput(value) ?: return null
        return try {
            WinRTObjectMarshaler(inspectableInputPointer(reference)) { endInspectableInput(reference) }
        } catch (failure: Throwable) {
            endInspectableInput(reference)
            throw failure
        }
    }

    // Arrange cleanup of the owner before using the address. A cache hit is already a lease.
    internal inline fun <R> handOffCallInput(value: Any, accept: (RawAddress, AutoCloseable) -> R): R {
        val cached = tryAcquireManagedInspectableLease(value)
        if (cached != null) return accept(cached.abi, cached)
        val input = tryBorrowInput(value) ?: createUncachedMarshaler(value, null, scopedCall = false)
        return accept(input.abi, input)
    }

    private fun createMarshaler(
        value: Any?,
        declaredReferenceArrayElementType: KClass<*>?,
        scopedCall: Boolean,
    ): WinRTObjectMarshaler {
        if (value == null) return WinRTObjectMarshaler(PlatformAbi.nullPointer)
        val cached = tryAcquireManagedInspectableLease(value)
        if (cached != null) return WinRTObjectMarshaler(cached.abi, cached)
        return createUncachedMarshaler(value, declaredReferenceArrayElementType, scopedCall)
    }

    private fun createUncachedMarshaler(
        value: Any,
        declaredReferenceArrayElementType: KClass<*>?,
        scopedCall: Boolean,
    ): WinRTObjectMarshaler =
        when (value) {
            is WinRTProjectedDelegate -> if (value is IWinRTObject) {
                WinRTBorrowedReferenceSupport.tryGetReference(value, interfaceType = null)?.let { createInspectableMarshaler(it) }
                    ?: createMarshalerCore(value, declaredReferenceArrayElementType, scopedCall)
            } else {
                if (scopedCall) createDelegateInputMarshaler(value) else createDelegateMarshaler(value)
            }
            else -> tryCreateUnwrappedInspectableMarshaler(value, scopedCall)
                ?: createMarshalerCore(value, declaredReferenceArrayElementType, scopedCall)
        }

    /** Uses the existing projected-object unwrap rules without creating temporary RCW wrappers. */
    private fun tryCreateUnwrappedInspectableMarshaler(value: Any, scopedCall: Boolean): WinRTObjectMarshaler? {
        val reference = WinRTBorrowedReferenceSupport.tryGetReference(
            value = value,
            interfaceType = null,
        ) ?: return null
        // Projected delegates have already selected their own marshaling path.
        if (scopedCall && value is ComObjectReference) {
            val copy = value.copyScopedInspectableInput()
            return ComWrappersSupport.withProjectionFailureCleanup(owner = copy) {
                WinRTObjectMarshaler(copy.pointerForCurrentContext().asRawAddress(), owner = copy)
            }
        }
        if (value is ComObjectReference || value is WinRTComposableObject) return createInspectableMarshaler(reference)
        if (scopedCall) {
            val pointer = reference.comPtr.tryAcquireScopedQueryInterfaceAbi(IID.IInspectable)
            if (PlatformAbi.isNull(pointer)) {
                return createInspectableMarshaler(reference)
            }
            return try {
                WinRTObjectMarshaler(pointer, AutoCloseable {
                    try {
                        disposeComAbi(pointer)
                    } finally {
                        winRTKeepAlive(value)
                    }
                })
            } catch (failure: Throwable) {
                disposeComAbi(pointer)
                throw failure
            }
        }
        val lease = reference.comPtr.tryAcquireScopedQueryInterfaceLease(IID.IInspectable)
            ?: return createInspectableMarshaler(reference)
        return try {
            WinRTObjectMarshaler(lease.abi, AutoCloseable {
                try {
                    lease.close()
                } finally {
                    winRTKeepAlive(value)
                }
            })
        } catch (error: Throwable) {
            lease.close()
            throw error
        }
    }

    /**
     * Generic object parameters are frequently sent back synchronously from a delegate. When the
     * object already owns a weak-cache CCW, its inspectable interface is stable for the duration
     * of the call and the cache can provide the same borrowed lease used by compiler-lowered
     * projected calls. Keep this probe limited to non-projected values; projected wrappers and
     * delegates retain their existing unwrapping and identity rules.
     */
    private fun tryAcquireManagedInspectableLease(value: Any): WinRTProjectionMarshaler? =
        if (value is IWinRTObject || value is ComObjectReference || value is WinRTProjectedDelegate) null
        else ComWrappersSupport.tryAcquireCachedCCWCallLease(value, IID.IInspectable)

    private fun createMarshalerCore(
        value: Any,
        declaredReferenceArrayElementType: KClass<*>?,
        scopedCall: Boolean,
    ): WinRTObjectMarshaler =
        when (value) {
            is WinRTProjectedDelegate -> createDelegateMarshaler(value)
            is RawAddress -> WinRTObjectMarshaler(value)
            is RawComPtr -> WinRTObjectMarshaler(value.asRawAddress())
            is ComObjectReference -> createInspectableMarshaler(value)
            else -> ComWrappersSupport.createCCWForObjectForMarshaling(
                value = value,
                interfaceId = IID.IInspectable,
                declaredReferenceArrayElementType = declaredReferenceArrayElementType,
                callScoped = scopedCall,
            ).let { marshaler ->
                try {
                    WinRTObjectMarshaler(marshaler.abi, marshaler)
                } catch (failure: Throwable) {
                    marshaler.close()
                    throw failure
                }
            }
        }

    fun fromAbi(pointer: RawAddress): Any? {
        if (PlatformAbi.isNull(pointer)) {
            return null
        }

        // Reuse the identity cache's existing weak hot entry. An unboxed value does
        // not wrap its source IReference and must never become a cached alias of it.
        ComWrappersSupport.findHotCachedRcwForComObject(pointer)?.let { return it }

        // Preserve the managed CCW identity probe before creating or reusing an RCW.
        WinRTInspectableComObject.findManagedValue(pointer)?.let { return it }
        return ComWrappersSupport.createRcwForComObject(pointer)
    }

    /**
     * Decodes an ABI-owned `System.Object` result and consumes its reference exactly once.
     * Borrowed callback/event arguments must continue using [fromAbi].
     */
    fun fromOwnedAbi(pointer: RawAddress): Any? =
        ComWrappersSupport.projectOwnedInspectable(pointer, tryUseCache = true, unwrapManaged = true)

    fun fromManaged(
        value: Any?,
        declaredReferenceArrayElementType: KClass<*>? = null,
    ): RawAddress {
        if (value == null) return PlatformAbi.nullPointer
        return when (value) {
            is WinRTProjectedDelegate -> {
                if (value is IWinRTObject) {
                    WinRTBorrowedReferenceSupport.tryGetReference(value, interfaceType = null)?.let {
                        return it.acquireOwnedInterfaceAbi(IID.IInspectable)
                    }
                }
                fromManagedDelegate(value)
            }
            is RawAddress -> value
            is RawComPtr -> value.asRawAddress()
            else -> ComWrappersSupport.acquireOwnedCcwForObject(value, IID.IInspectable, declaredReferenceArrayElementType)
        }
    }

    private fun createInspectableMarshaler(reference: ComObjectReference): WinRTObjectMarshaler {
        val owned = copyComReference(reference, IID.IInspectable)
        return ComWrappersSupport.withProjectionFailureCleanup(owned) {
            WinRTObjectMarshaler(owned.pointer.asRawAddress(), owned)
        }
    }

    private fun createDelegateMarshaler(value: WinRTProjectedDelegate): WinRTObjectMarshaler {
        // CsWinRT 3 WindowsRuntimeObjectMarshaller requests IInspectable directly from the CCW.
        // Keep one owned wrapper here so the public marshaler retains its finalization fallback.
        val reference = ProjectedDelegateCcwCache.createReference(value, IID.IInspectable)
        return WinRTObjectMarshaler(reference.pointer.asRawAddress(), reference)
    }

    private fun createDelegateInputMarshaler(value: WinRTProjectedDelegate): WinRTObjectMarshaler {
        // WindowsRuntimeObjectReferenceValue holds one CCW reference for the call.
        // Keep its exact host so reentrant cache replacement cannot change the owner
        // released by the generated finally block. Native AddRef owners outlive it.
        val host = ProjectedDelegateCcwCache.acquireCallReference(value)
        return try {
            WinRTObjectMarshaler(host.initialInspectableReference(), AutoCloseable { host.releaseCallReference() })
        } catch (failure: Throwable) {
            host.releaseCallReference()
            throw failure
        }
    }

    private fun fromManagedDelegate(value: WinRTProjectedDelegate): RawAddress =
        ProjectedDelegateCcwCache.acquireInspectableMarshalingReference(value)
}

internal object ProjectedDelegateCcwCache {
    private val handles = WeakKeyStateMap<WinRTProjectedDelegate, WinRTDelegateHandle>()
    @kotlin.concurrent.Volatile
    internal var generation = Any()
        private set

    /**
     * Acquires one owned ABI reference from the managed CCW, as in CsWinRT's
     * WindowsRuntimeObjectReferenceValue. The caller either releases it after a synchronous
     * call or transfers ownership to an ABI result; another owner must acquire its own reference.
     */
    fun acquireMarshalingReference(value: WinRTProjectedDelegate): RawAddress {
        val host = tryAcquireGeneratedHost(value)
        if (host != null) return host.initialPrimaryReference()
        return acquireMarshalingReference(value, { it.tryAcquireMarshalingReference() }) { _, reference -> reference }
    }

    fun acquireInspectableMarshalingReference(value: WinRTProjectedDelegate): RawAddress {
        val host = tryAcquireGeneratedHost(value)
        if (host != null) return host.initialInspectableReference()
        return acquireMarshalingReference(value, { it.tryAcquireInspectableMarshalingReference() }) { _, reference -> reference }
    }

    fun acquireCallReference(value: WinRTProjectedDelegate): WinRTInspectableComObject =
        tryAcquireGeneratedHost(value)
            ?: acquireMarshalingReference(value, { it.tryAcquireMarshalingReference() }) { handle, _ -> handle.host }

    // C++/WinRT make_delegate publishes a new concrete capture directly. The
    // compiler proves that this generated adapter has not escaped before entry.
    // Publish normal cache identity before calling native code: a callback may
    // return the delegate to Kotlin or start another marshaling operation.
    fun acquireFreshCallReference(value: WinRTProjectedDelegate): WinRTInspectableComObject {
        val storage = value as WinRTManagedDelegateStorage
        val factory = storage.preparedCcwFactory()!!
        val currentGeneration = generation
        val host = factory.createNativeOwnedHost(value)
        host.setGeneratedDelegateCacheGeneration(currentGeneration)
        storage.cachedDelegateCcw = host
        return host
    }

    fun acquireNativeCaptureCallReference(factory: WinRTNativeCaptureFactory, bits: Long): WinRTInspectableComObject {
        val currentGeneration = generation
        return factory.createNativeOwnedHost(bits).also { it.setGeneratedDelegateCacheGeneration(currentGeneration) }
    }

    private fun tryAcquireGeneratedHost(value: WinRTProjectedDelegate): WinRTInspectableComObject? {
        if (value !is WinRTManagedDelegateStorage) return null
        val currentGeneration = generation
        var candidate: WinRTInspectableComObject? = null
        try {
            while (true) {
                val previous = value.cachedDelegateCcw
                if (previous is WinRTInspectableComObject) {
                    // Hold a native owner before inspecting publication metadata or removing
                    // an obsolete entry. A retired host can be reused; a pointer-only CAS
                    // after a failed acquisition would otherwise permit an ABA replacement.
                    if (!PlatformAbi.isNull(previous.tryAcquirePrimaryReference(value))) {
                        if (previous.generatedDelegateCacheGeneration === currentGeneration) return previous
                        try {
                            value.clearCachedDelegateCcw(previous)
                        } finally {
                            previous.releaseKnownLocalReference()
                        }
                    }
                    continue
                }
                // Compatibility adapters keep their existing handle ownership path.
                if (previous != null) return null
                val ready = candidate ?: run {
                    val factory = value.preparedCcwFactory() ?: return null
                    factory.createNativeOwnedHost(value).also {
                        candidate = it
                        it.setGeneratedDelegateCacheGeneration(currentGeneration)
                    }
                }
                // C++/WinRT's generated delegate shape needs no global publication lock.
                // Kotlin additionally preserves managed adapter identity: publish one fully
                // initialized host, and release a losing candidate through normal ownership.
                if (value.publishDelegateCcwIfAbsent(ready)) {
                    candidate = null
                    return ready
                }
            }
        } finally {
            candidate?.releaseCallReference()
        }
    }

    private inline fun <T> acquireMarshalingReference(
        value: WinRTProjectedDelegate,
        acquire: (WinRTDelegateHandle) -> RawAddress,
        result: (WinRTDelegateHandle, RawAddress) -> T,
    ): T {
        while (true) {
            val handle = getOrCreate(value)
            val reference = acquire(handle)
            if (!PlatformAbi.isNull(reference)) {
                try {
                    handle.releaseManagedReferenceForNativeOwnership()
                } catch (failure: Throwable) {
                    WinRTPlatformApi.releaseRaw(reference)
                    throw failure
                }
                return result(handle, reference)
            }
            remove(value, handle)
        }
    }

    fun createReference(
        value: WinRTProjectedDelegate,
        interfaceId: Guid? = null,
    ): ComObjectReference {
        tryAcquireGeneratedHost(value)?.let { host ->
            return host.createReferenceFromOwnedPrimary(interfaceId ?: host.primaryInterfaceId)
        }
        while (true) {
            val handle = getOrCreate(value)
            handle.tryCreateInterfaceReference(interfaceId ?: handle.descriptor.interfaceId)?.let { reference ->
                try {
                    handle.releaseManagedReferenceForNativeOwnership()
                } catch (failure: Throwable) {
                    reference.close()
                    throw failure
                }
                return reference
            }
            remove(value, handle)
        }
    }

    private fun getOrCreate(value: WinRTProjectedDelegate): WinRTDelegateHandle {
        if (value !is WinRTManagedDelegateStorage) return handles.getOrPut(value) { createHandle(value) }
        val currentGeneration = generation
        cachedHandle(value, currentGeneration)?.let { return it }
        return withObjectReferenceLock(value) {
            cachedHandle(value, currentGeneration) ?: createHandle(value, currentGeneration).also {
                value.cachedDelegateCcw = it
            }
        }
    }

    private fun cachedHandle(
        value: WinRTManagedDelegateStorage,
        current: Any,
    ): WinRTDelegateHandle? = (value.cachedDelegateCcw as? WinRTDelegateHandle)?.takeIf { it.isCachedIn(current) }

    internal fun remove(value: WinRTProjectedDelegate, handle: WinRTDelegateHandle) {
        if (value is WinRTManagedDelegateStorage) {
            value.clearCachedDelegateCcw(handle)
        } else {
            handles.remove(value, handle)
        }
    }

    private fun createHandle(
        value: WinRTProjectedDelegate,
        current: Any? = null,
    ): WinRTDelegateHandle {
        val handle = value.createWinRTDelegateHandle()
        try {
            handle.registerCacheCleanup(value, current)
            return handle
        } catch (failure: Throwable) {
            handle.close()
            throw failure
        }
    }

    fun clearForTests() {
        handles.clear()
        generation = Any()
    }
}

@InternalWinRTApi
fun winRTObjectMarshaler(value: Any?): WinRTObjectMarshaler =
    WinRTObjectMarshaller.createMarshaler(value)
