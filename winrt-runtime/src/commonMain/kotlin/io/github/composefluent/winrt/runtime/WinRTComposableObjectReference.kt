package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi

@OptIn(ExperimentalAtomicApi::class)
@InternalWinRTApi
class WinRTComposableObjectReference internal constructor(
    val instance: IInspectableReference,
    val inner: IInspectableReference?,
    private val composed: IInspectableReference?,
    val outer: ComObjectReference,
    val isAggregatedReferenceTrackerObject: Boolean,
    private val outerHost: WinRTInspectableComObject,
    cleanup: () -> Unit,
    private val managedValue: Any? = null,
) : AutoCloseable {
    // The outer IID and its local interface record are fixed for this host.
    // Forwarding changes the QI table, not the address of a local record.
    // This is still a borrow under the caller's existing lifetime guarantee.
    private val outerInterfaceId = outer.interfaceId
    private val outerInterfacePointer = outerHost.tryBorrowCachedInterfacePointer(outerInterfaceId)

    private val cleanupState = ComposableObjectCleanup(
        instance.comPtr.support, inner?.comPtr?.support, composed?.comPtr?.support, outer.comPtr.support,
        cleanup,
    )
    private val finalizationRegistration = registerComposableObjectFinalizer(
        cleanupState, ActiveComposableObjectReferences.register(this),
    )

    internal fun tryCreateStaticCallLease(
        interfaceId: Guid,
        identityVerifiedManagedValue: Any,
    ): WinRTProjectionMarshaler? {
        val abi = outerHost.tryAcquireReference(interfaceId, identityVerifiedManagedValue)
        if (abi == RawAddress.Null) return null
        return WinRTProjectionMarshaler.managed(abi, outerHost)
    }

    /**
     * Gets an owned reference for an interface implemented by the composed native
     * identity.  Derived projected classes must use this path for public base
     * interfaces; the managed outer host only exposes the authored override
     * interfaces and is not a valid substitute for those interfaces.
     */
    internal fun tryCreateNativeCallMarshaler(interfaceId: Guid): WinRTProjectionMarshaler? {
        // CsWinRT exposes the factory's inner object as NativeObject for an
        // aggregated composable.  Query that identity first when a projected
        // value crosses an ABI boundary.
        val source = instance
        val result = source.queryInterface(interfaceId)
        return result.getOrNull()?.let(WinRTProjectionMarshaler::owned)
    }

    /**
     * Gets an owned reference for a public interface implemented by the composed
     * native identity.  This is the reference counterpart of
     * [tryCreateNativeCallMarshaler] for APIs that need to return a COM object
     * reference rather than a call marshaler.
     */
    internal fun tryCreateNativeCallReference(interfaceId: Guid): ComObjectReference? {
        // Public interfaces on an aggregated composable are obtained from the
        // factory's inner/native identity, matching CsWinRT NativeObject.
        val source = instance
        val result = source.queryInterface(interfaceId)
        return result.getOrNull()
    }

    @PublishedApi
    internal fun tryBorrowStaticCallAbi(interfaceId: Guid): RawAddress =
        // The host's cached table contains the authored override interfaces. For
        // inherited public interfaces (for example Layout on a custom
        // VirtualizingLayout), that table entry is the managed outer CCW and is
        // not the native composable instance that WinUI expects. Let the normal
        // unwrap/QI path resolve those interfaces from `instance` instead.
        if (interfaceId == outerInterfaceId) {
            outerInterfacePointer
        } else {
            RawAddress.Null
        }

    override fun close() {
        try {
            cleanupState.closeReferences(instance, inner, composed, outer)
        } finally {
            try { finalizationRegistration.close() } finally { winRTKeepAlive(managedValue) }
        }
    }

    internal companion object {
        fun closeRuntimeReferences() {
            ActiveComposableObjectReferences.closeAll()
        }
    }
}

interface WinRTComposableObject {
    val winRTComposableObjectReference: WinRTComposableObjectReference?
}

private object ActiveComposableObjectReferences {
    private val lock = PlatformLock()
    private val references = mutableSetOf<PlatformManagedWeakReference<WinRTComposableObjectReference>>()

    fun register(reference: WinRTComposableObjectReference): PlatformManagedWeakReference<WinRTComposableObjectReference> =
        lock.withLock {
            // Finalization unregisters its own token. Scanning every live object here
            // makes constructing N composables quadratic while holding the global lock.
            PlatformManagedWeakReference(reference).also { references += it }
        }

    fun unregister(reference: PlatformManagedWeakReference<WinRTComposableObjectReference>) {
        lock.withLock {
            references -= reference
        }
    }

    fun closeAll() {
        val snapshot = lock.withLock {
            references.mapNotNull { it.get() }
        }
        closeAllAutoCloseables(snapshot.asReversed())
    }
}

@OptIn(ExperimentalAtomicApi::class)
private class ComposableObjectCleanup(
    private val instance: RawComObjectReferenceSupport,
    private val inner: RawComObjectReferenceSupport?,
    private val composed: RawComObjectReferenceSupport?,
    private val outer: RawComObjectReferenceSupport,
    private val cleanup: () -> Unit,
) {
    private val closed = AtomicInt(0)

    // The cleaner owns only raw support states. Explicit close must also dispose
    // each wrapper's own cached interface views, even when two wrappers share support.
    fun closeFromFinalizer() = closeDistinct(instance, inner, composed, outer) { closeComPtrSupportFromFinalizer(it) }

    fun closeReferences(
        instance: ComObjectReference, inner: ComObjectReference?, composed: ComObjectReference?, outer: ComObjectReference,
    ) = closeDistinct(instance, inner, composed, outer) { it.close() }

    private fun <T : Any> closeDistinct(first: T, inner: T?, composed: T?, outer: T, release: (T) -> Unit) {
        // Select the first occurrence before closing anything. Pointer equality would
        // conflate separate owners of the same COM interface.
        val second = inner?.takeUnless { it == first }
        val third = composed?.takeUnless { it == first || it == second }
        val fourth = outer.takeUnless { it == first || it == second || it == third }
        if (!closed.compareAndSet(0, 1)) return

        fun Throwable?.closePart(part: T?): Throwable? = if (part == null) this else attemptRelease { release(part) }
        null.closePart(first).closePart(second).closePart(third).closePart(fourth)
            .attemptRelease(cleanup)?.let { throw it }
    }
}

private val composableObjectFinalizationHook = FinalizationHook()

// This function's cleaner closure captures only native support states and a weak
// registry token. Capturing a property through `this` would root its own target.
private fun registerComposableObjectFinalizer(
    cleanup: ComposableObjectCleanup,
    registration: PlatformManagedWeakReference<WinRTComposableObjectReference>,
): AutoCloseable = composableObjectFinalizationHook.create {
    try {
        cleanup.closeFromFinalizer()
    } finally {
        ActiveComposableObjectReferences.unregister(registration)
    }
}

/** Closes every resource while preserving the first failure and later failures as suppressed. */
internal fun closeAllAutoCloseables(resources: Iterable<AutoCloseable>) {
    var failure: Throwable? = null
    resources.forEach { resource ->
        try {
            resource.close()
        } catch (error: Throwable) {
            failure?.addSuppressed(error) ?: run { failure = error }
        }
    }
    failure?.let { throw it }
}
