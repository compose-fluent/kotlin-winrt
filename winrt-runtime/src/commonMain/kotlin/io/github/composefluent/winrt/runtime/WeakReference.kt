package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic

/**
 * Combines a platform managed weak reference with a shared IWeakReference RCW.
 * CsWinRT 3 delegates RCW resurrection to ComWrappers; Kotlin keeps the equivalent
 * managed-first lookup and native fallback here, with platform-owned weak storage.
 */
class WeakReference<T : Any>(
    target: T? = null,
) {
    @kotlin.concurrent.Volatile
    private var managedTarget = ManagedWeakTarget.of(target)
    private var nativeWeakReference = target?.let { WeakReferenceInterop.tryCreateNativeWeakReference(it) }
    // Managed-only targets can expire without a COM lookup. During a mutation
    // or native resolve the published lock also serializes reentrant callbacks.
    private val targetAccess = atomic<Any?>(null)

    init {
        if (nativeWeakReference == null) targetAccess.value = ManagedOnly
    }

    private object ManagedOnly
    internal object PreviouslyAccessed

    fun setTarget(target: T?) {
        withTargetAccess {
            val managed = ManagedWeakTarget.of(target)
            val native = target?.let { WeakReferenceInterop.tryCreateNativeWeakReference(it) }
            nativeWeakReference = native
            managedTarget = managed
        }
    }

    /** CsWinRT EventSourceCache resolves IUnknown directly for identity/liveness.
     * Comparing a live projection does not require resurrecting another typed RCW. */
    internal fun matchesTarget(target: Any): Boolean = withTargetAccess {
        if (managedTarget.get() === target) return@withTargetAccess true
        val native = nativeWeakReference ?: return@withTargetAccess false
        val current = ComWrappersSupport.tryUnwrapObject(target) ?: return@withTargetAccess false
        current.use { reference ->
            native.withResolvedProjectedWeakReference(IID.IUnknown) { pointer ->
                if (PlatformAbi.isNull(pointer)) false
                else createReferenceForOwnedInterfaceResult(pointer, IID.IUnknown) { IUnknownReference(it) }
                    .use { it.sameIdentity(reference) }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun tryGetTarget(): T? {
        val observed = managedTarget
        if (observed.handle == null) return null
        observed.get()?.let { return it }
        if (targetAccess.value === ManagedOnly) return null
        return withTargetAccess {
            val current = managedTarget
            current.get()?.let { return@withTargetAccess it }
            val native = nativeWeakReference
            if (native == null) {
                managedTarget = ManagedWeakTarget.of(null)
                return@withTargetAccess null
            }
            val resolved = WeakReferenceInterop.resolveNativeWeakReference(native) as T?
            // Resolve may reenter setTarget on this thread.
            if (resolved != null && current.handle === managedTarget.handle && native === nativeWeakReference) {
                managedTarget = ManagedWeakTarget.of(resolved)
            }
            resolved
        }
    }


    // Keep AtomicFU field intrinsics in the declaring class when callers inline the lock.
    private fun observedTargetAccess(): Any? = targetAccess.value
    private fun replaceTargetAccess(expected: Any?, update: Any): Boolean = targetAccess.compareAndSet(expected, update)

    internal inline fun <R> withTargetAccess(block: () -> R): R {
        while (true) {
            val observed = observedTargetAccess()
            if (observed is PlatformLock) return observed.withLock(block)
            // Keep a per-owner gate on its second slow access, so frequently
            // retargeted or repeatedly expired owners pay the normal lock cost.
            if (observed === PreviouslyAccessed) {
                val gate = PlatformLock()
                if (replaceTargetAccess(observed, gate)) return gate.withLock(block)
                continue
            }
            if (observed is WeakTargetAccess) {
                // A second caller (including a reentrant callback) first claims
                // this gate for the owner. Its lender can no longer recycle it.
                if (replaceTargetAccess(observed, observed.gate)) return observed.gate.withLock(block)
                continue
            }
            val active = WeakTargetAccess.take()
            active.gate.enter()
            if (replaceTargetAccess(observed, active)) {
                try {
                    return block()
                } finally {
                    val reusable = replaceTargetAccess(active, PreviouslyAccessed)
                    active.gate.exit()
                    if (reusable) active.recycle()
                }
            }
            active.gate.exit()
            active.recycle()
        }
    }
}

// Each nested resolution gets its own recursive gate. The thread-local list
// contains only idle gates and carries no references to a target or weak owner.
internal class WeakTargetAccess private constructor() {
    val gate = PlatformLock()
    private var next: WeakTargetAccess? = null

    fun recycle() {
        next = idleWeakTargetAccess
        idleWeakTargetAccess = this
    }

    companion object {
        fun take(): WeakTargetAccess {
            val idle = idleWeakTargetAccess ?: return WeakTargetAccess()
            idleWeakTargetAccess = idle.next
            idle.next = null
            return idle
        }
    }
}

internal expect var idleWeakTargetAccess: WeakTargetAccess?

// The owner replaces the handle on retargeting. Its platform storage only needs a read.
@kotlin.jvm.JvmInline
internal value class ManagedWeakTarget<T : Any> private constructor(val handle: Any?) {
    @Suppress("UNCHECKED_CAST")
    fun get(): T? = handle?.let(::readManagedWeakTarget) as T?

    companion object {
        fun <T : Any> of(target: T?): ManagedWeakTarget<T> =
            ManagedWeakTarget(target?.let(::createManagedWeakTarget))
    }
}

internal expect fun createManagedWeakTarget(target: Any): Any
internal expect fun readManagedWeakTarget(handle: Any): Any?


// CsWinRT 3 ManagedWeakReference stores the platform weak reference directly.
// Mutability belongs to the owner; immutable handles need no extra wrapper on either target.
internal expect class PlatformManagedWeakReference<T : Any>(referred: T) {
    fun get(): T?
}

internal expect class PlatformLock() {
    fun enter()

    fun exit()
}

internal inline fun <R> PlatformLock.withLock(block: () -> R): R {
    enter()
    try {
        return block()
    } finally {
        exit()
    }
}

internal object WeakReferenceInterop {
    // The projected weak interface is shared. Keeping the RCW in the owner field
    // retains it until retargeting or collection; other owners keep their own reference.
    @Suppress("NOTHING_TO_INLINE")
    inline fun tryCreateNativeWeakReference(target: Any): IWinRTObject? {
        val winrtObject = target as? IWinRTObject
        if (winrtObject?.hasUnwrappableNativeObject == true) {
            return try {
                if (target is WinRTObjectBase<*> && target.embeddedPointerBits != 0L) {
                    val weak = target.withLeasedObjectPointer { readAgileEventWeakReference(it) }
                    ComWrappersSupport.projectOwnedWeakReference(weak, projectedWeakReferenceType)
                } else winrtObject.nativeObject.tryGetProjectedWeakReference()
            } finally {
                winRTKeepAlive(target)
            }
        }

        return tryCreateUnwrappedWeakReference(target)
    }

    private fun tryCreateUnwrappedWeakReference(target: Any): IWinRTObject? {
        val unwrapped = ComWrappersSupport.tryUnwrapObject(target) ?: return null
        return unwrapped.use { reference ->
            reference.tryGetProjectedWeakReference()
        }
    }

    fun resolveNativeWeakReference(reference: IWinRTObject): Any? =
        reference.withResolvedProjectedWeakReference(IID.IUnknown) { pointer ->
            if (PlatformAbi.isNull(pointer)) return@withResolvedProjectedWeakReference null
            // Resolve transfers one IUnknown in the current apartment. Reprojection may
            // find a cached RCW or query for IInspectable before acquiring its own owner.
            try {
                ComWrappersSupport.createRcwForComObject(pointer)
            } finally {
                disposeComAbi(pointer)
            }
        }
}
