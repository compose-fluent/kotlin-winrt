package io.github.composefluent.winrt.runtime

import androidx.collection.MutableLongObjectMap
import kotlin.concurrent.atomics.AtomicReference
import kotlin.reflect.KClass
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout
import java.lang.ref.Cleaner
import java.lang.ref.PhantomReference
import java.lang.ref.Reference
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

internal actual class EventIndexTable<V> : HashMap<Int, V>() {
    actual operator fun set(key: Int, value: V) { put(key, value) }
}

internal actual fun <V> EventIndexTable<V>.stateAt(index: Int): V? = this[index]

internal actual fun <V> EventIndexTable<V>.removeAndIsEmpty(index: Int): Boolean {
    remove(index)
    return isEmpty()
}

internal actual fun createEventIndex(): EventIndexTable<EventSourceState.CacheReference> = EventIndexTable()

internal actual class EventPublisherTable actual constructor() {
    private var entries: MutableLongObjectMap<EventSourceCache.CacheEntry>? = null

    actual operator fun get(key: Long): EventSourceCache.CacheEntry? = entries?.get(key)

    actual fun put(key: Long, value: EventSourceCache.CacheEntry): EventSourceCache.CacheEntry? {
        val table = entries ?: MutableLongObjectMap<EventSourceCache.CacheEntry>().also { entries = it }
        return table.put(key, value)
    }

    actual fun afterPublication() = Unit

    actual fun remove(key: Long): EventSourceCache.CacheEntry? {
        val table = entries ?: return null
        val removed = table.remove(key)
        // Keep small tables for repeated subscribe/remove. Once a burst has
        // drained, drop the arrays without scanning them under the cache lock.
        if (table.capacity > 4096 && table.isEmpty()) entries = null
        return removed
    }

    actual fun drain(): List<EventSourceCache.CacheEntry> {
        val table = entries ?: return emptyList()
        val snapshot = buildList(table.size) { table.forEachValue { add(it) } }
        entries = null
        return snapshot
    }
}

actual class ConcurrentCacheMap<K, V> {
    private val delegate: ConcurrentHashMap<K, V>

    actual constructor() {
        delegate = ConcurrentHashMap()
    }

    internal actual constructor(initialCapacity: Int) {
        delegate = ConcurrentHashMap(initialCapacity)
    }

    actual operator fun get(key: K): V? = delegate[key]

    actual operator fun set(
        key: K,
        value: V,
    ) {
        delegate[key] = value
    }

    actual fun putIfAbsent(
        key: K,
        value: V,
    ): V? = delegate.putIfAbsent(key, value)

    actual fun remove(key: K): V? = delegate.remove(key)

    actual fun containsKey(key: K): Boolean = delegate.containsKey(key)

    actual fun computeIfAbsent(
        key: K,
        defaultValue: (K) -> V,
    ): V = delegate.computeIfAbsent(key, defaultValue)

    actual fun compute(
        key: K,
        remapping: (K, V?) -> V?,
    ): V? = delegate.compute(key, remapping)

    actual fun clear() {
        delegate.clear()
    }

    actual val size: Int
        get() = delegate.size

    actual val values: Collection<V>
        get() = delegate.values

    actual val entries: Set<Map.Entry<K, V>>
        get() = delegate.entries
}

actual class ConcurrentCacheSet<T> actual constructor() {
    private val delegate = ConcurrentHashMap.newKeySet<T>()

    actual fun add(value: T): Boolean = delegate.add(value)

    actual operator fun contains(value: T): Boolean = delegate.contains(value)

    actual fun clear() {
        delegate.clear()
    }
}

actual class WeakValueCache<K, V : Any> actual constructor() {
    private val referenceQueue = ReferenceQueue<V>()
    private val delegate = ConcurrentHashMap<K, WeakValueCacheEntry<K, V>>()

    internal actual fun enableGcReclamation() = Unit

    actual operator fun get(key: K): V? = readEntry(key) { _, value -> value }

    internal actual fun reference(key: K): WeakValueCacheReference<K, V>? = readEntry(key) { entry, _ -> entry }

    @OptIn(ExperimentalAtomicApi::class)
    internal actual fun readValue(key: K, publication: AtomicReference<WeakValueCacheReference<K, V>?>): V? =
        readEntry(key) { entry, value ->
            publication.store(entry)
            value
        }

    private inline fun <R : Any> readEntry(key: K, live: (WeakValueCacheEntry<K, V>, V) -> R): R? {
        val entry = delegate[key] ?: return null
        val value = entry.get()
        if (value == null) {
            delegate.remove(key, entry)
            return null
        }
        return live(entry, value)
    }

    actual operator fun set(
        key: K,
        value: V,
    ) {
        put(key, value)
    }

    internal actual fun put(
        key: K,
        value: V,
    ): WeakValueCacheReference<K, V> {
        drainClearedValues()
        return WeakValueCacheEntry(key, value, referenceQueue).also { entry ->
            delegate[key] = entry
        }
    }

    @OptIn(ExperimentalAtomicApi::class)
    internal actual fun publishIfAbsent(
        key: K, candidate: V, publication: AtomicReference<WeakValueCacheReference<K, V>?>,
    ): V? {
        drainClearedValues()
        val entry = WeakValueCacheEntry(key, candidate, referenceQueue)
        while (true) {
            val existing = delegate.putIfAbsent(key, entry)
            if (existing == null) {
                publication.store(entry)
                return null
            }
            existing.get()?.let {
                publication.store(existing)
                return it
            }
            delegate.remove(key, existing)
        }
    }

    internal actual fun removeIfSame(key: K, expected: V): Boolean {
        drainClearedValues()
        val entry = delegate[key] ?: return false
        return entry.get() === expected && delegate.remove(key, entry)
    }

    actual fun remove(key: K): V? {
        drainClearedValues()
        return delegate.remove(key)?.get()
    }

    actual fun clear() {
        delegate.clear()
        while (referenceQueue.poll() != null) {
            // Drain stale queue entries so they cannot accumulate across cache resets.
        }
    }

    internal actual val size: Int
        get() {
            drainClearedValues()
            return delegate.size
        }

    @Suppress("UNCHECKED_CAST")
    private fun drainClearedValues() {
        while (true) {
            val entry = referenceQueue.poll() as? WeakValueCacheEntry<K, V> ?: return
            delegate.remove(entry.key, entry)
        }
    }
}

private class WeakValueCacheEntry<K, V : Any>(
    override val key: K,
    value: V,
    referenceQueue: ReferenceQueue<V>,
) : WeakReference<V>(value, referenceQueue), WeakValueCacheReference<K, V>

internal actual inline fun <K, V : Any> WeakValueCacheReference<K, V>.getHotValue(): V? = get()

actual class WeakKeyStateMap<K : Any, V : Any> actual constructor(
    private val onValueEvicted: (V) -> Unit,
) {
    private val lock = Any()
    private val referenceQueue = ReferenceQueue<K>()
    private var reclamationOwner: WeakReference<WeakKeyStateMap<K, V>>? = null
    private val core = WeakKeyStateMapCore<K, V>(
        entryFactory = object : WeakKeyStateEntryFactory<K, V> {
            override fun create(
                key: K,
                value: V,
                identityHashCode: Int,
            ): WeakKeyStateEntry<K, V> {
                val queue: ReferenceQueue<in K> =
                    if (reclamationOwner == null) referenceQueue else JvmReferenceReclaimer.queue
                return JvmWeakKeyStateEntry(key, value, identityHashCode, queue, reclamationOwner)
            }
        },
    )

    internal actual fun enableGcReclamation() = synchronized(lock) {
        reclamationOwner = WeakReference(this)
    }

    internal fun reclaim(entry: WeakKeyStateEntry<K, V>) {
        mutate { core.sweep(entry) }
    }

    private inline fun <T> mutate(action: () -> T): T {
        var evicted: WeakKeyStateEntry<K, V>? = null
        var primary: Throwable? = null
        try {
            return synchronized(lock) {
                try { action() } finally { evicted = core.takeEvictions() }
            }
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            evicted?.releaseEvictedValues(onValueEvicted, primary)
        }
    }

    actual operator fun get(key: K): V? {
        val hash = System.identityHashCode(key)
        return core.fastValue(key, hash) ?: slowValue(key, hash, null)
    }

    actual fun getOrPut(key: K, defaultValue: () -> V): V {
        val hash = System.identityHashCode(key)
        return core.fastValue(key, hash) ?: slowValue(key, hash, defaultValue)!!
    }

    private fun slowValue(key: K, hash: Int, defaultValue: (() -> V)?): V? =
        mutate {
            drainClearedKeys()
            core.value(key, hash, defaultValue)
        }

    actual fun remove(key: K): V? = removeValue(key, null)

    actual fun remove(key: K, value: V): Boolean = removeValue(key, value) != null

    private fun removeValue(key: K, expected: V?): V? =
        mutate {
            drainClearedKeys()
            core.removeEntry(key, System.identityHashCode(key), expected)?.value
        }

    actual fun clear() {
        mutate {
            core.clear()
            while (referenceQueue.poll() != null) {
                // Drain stale queue entries so they cannot accumulate across test/runtime resets.
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun drainClearedKeys() {
        while (true) {
            val entry = referenceQueue.poll() as? JvmWeakKeyStateEntry<K, V> ?: return
            core.sweep(entry)
        }
    }
}

private class JvmWeakKeyStateEntry<K : Any, V : Any>(
    key: K,
    override val value: V,
    override val identityHashCode: Int,
    referenceQueue: ReferenceQueue<in K>,
    private val owner: WeakReference<WeakKeyStateMap<K, V>>?,
) : WeakReference<K>(key, referenceQueue), WeakKeyStateEntry<K, V>, JvmReclaimableReference {
    override var bucketNext: WeakKeyStateEntry<K, V>? = null

    override fun keyOrNull(): K? = get()

    override fun reclaim() {
        owner?.get()?.reclaim(this)
    }
}

internal interface JvmReclaimableReference {
    fun reclaim()
}

internal interface JvmBatchedReclaimableReference : JvmReclaimableReference {
    fun unlinkOwnedPointer(): Long
}

// RCW identity entries, CCW weak keys and COM pointer registrations share
// one queue. Idle maps do not depend on a later write to retire stale entries.
internal object JvmReferenceReclaimer {
    val queue = ReferenceQueue<Any>()
    private val workerLimit = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    @Volatile private var helpersStarted = false

    init {
        startWorker("KotlinWinRT-ReferenceReclaimer")
    }

    private class ReleaseBatch {
        private val buffer = Arena.ofAuto().allocate(64L * Long.SIZE_BYTES, 8)
        private var count = 0

        fun flush() {
            if (count == 0) return
            val size = count
            count = 0 // Never retry a partially completed Release loop.
            try {
                JvmNativeBridge.releaseBatch(buffer.address(), size)
            } finally {
                Reference.reachabilityFence(buffer)
            }
        }

        fun reclaimOwnedPointer(pointer: Long) {
            if (pointer == 0L) return
            if (WaitedFinalizerReleases.deferForTrackingOrWait { disposeComAbi(RawAddress(pointer)) }) {
                flush()
                return
            }
            buffer.setAtIndex(ValueLayout.JAVA_LONG, count.toLong(), pointer)
            if (++count == 64) flush()
        }

        fun reclaim(registration: JvmComPtrRegistration) {
            if (registration is JvmAgilePointerRegistration) {
                reclaimOwnedPointer(registration.takePointer())
                return
            }
            val support = registration.takeSupport() ?: return
            // Only plain owners have no custom release hooks. A tracked owner, context
            // dispatch or active lease must finish through the normal lifecycle.
            if (support.javaClass != RawComObjectReferenceSupport::class.java ||
                !support.canFinalizeOwnedPointer || support.loadLifetime() != 0
            ) {
                flush()
                closeComPtrSupportFromFinalizer(support)
                return
            }
            if (ReferenceTrackerManager.deferFinalizerRelease(support) || WaitedFinalizerReleases.defer(support)) {
                flush()
                return
            }
            val closing = Int.MIN_VALUE or RawComObjectReferenceSupport.FINALIZER_CLOSE
            if (!support.compareAndSetLifetime(0, closing)) {
                flush()
                support.close(ComReleaseOrigin.Finalizer)
                return
            }
            if (ReferenceTrackerManager.deferOwnerRelease(support, ComReleaseOrigin.Finalizer)) {
                flush()
                return
            }
            buffer.setAtIndex(ValueLayout.JAVA_LONG, count.toLong(), support.pointer.value)
            if (++count == 64) flush()
        }
    }

    private fun startWorker(name: String) {
        Thread({
            var consecutive = 0
            var batch: ReleaseBatch? = null
            while (true) {
                try {
                    val reference = queue.poll() ?: run {
                        batch?.flush()
                        consecutive = 0
                        queue.remove()
                    }
                    if (JvmNativeBridge.isAvailable) {
                        when (reference) {
                            is JvmComPtrRegistration -> {
                                val active = batch ?: ReleaseBatch().also { batch = it }
                                active.reclaim(reference)
                            }
                            is JvmBatchedReclaimableReference -> {
                                val active = batch ?: ReleaseBatch().also { batch = it }
                                active.reclaimOwnedPointer(reference.unlinkOwnedPointer())
                            }
                            else -> {
                                batch?.flush()
                                (reference as JvmReclaimableReference).reclaim()
                            }
                        }
                    } else {
                        (reference as JvmReclaimableReference).reclaim()
                    }
                    if (++consecutive == 1024) startHelpers()
                } catch (failure: Throwable) {
                    val thread = Thread.currentThread()
                    thread.uncaughtExceptionHandler.uncaughtException(thread, failure)
                }
            }
        }, name).apply {
            isDaemon = true
            start()
        }
    }

    private fun startHelpers() {
        if (helpersStarted || workerLimit == 1) return
        synchronized(this) {
            if (helpersStarted) return
            helpersStarted = true
            // Unlike CLR ComWrappers, JVM cannot account for the managed graph
            // pinned through native COM objects as GC memory pressure. A burst
            // of RCW releases also creates CCW weak-key work; one consumer can
            // fall behind until the heap fills. Use bounded platform threads
            // (virtual threads cannot preserve COM apartment affinity), only
            // after observing a sustained queue backlog. No per-owner state.
            for (index in 1 until workerLimit) {
                startWorker("KotlinWinRT-ReferenceReclaimer-$index")
            }
        }
    }
}

actual class FinalizationHook actual constructor() {
    actual fun create(
        cleanup: () -> Unit,
    ): AutoCloseable = JvmFinalizationRegistration(runtimeCleaner, cleanup)
}

private class JvmFinalizationRegistration(cleaner: Cleaner, cleanup: () -> Unit) : AutoCloseable {
    // Cleaner removes a cleaned registration from its list, but a retained
    // Cleanable still holds its action. Clear that action's captures explicitly.
    private val cleanable = cleaner.register(this, JvmFinalizationAction(cleanup))

    override fun close() = cleanable.clean()
}

private class JvmFinalizationAction(private var cleanup: (() -> Unit)?) : Runnable {
    override fun run() {
        // Cleanable.clean guarantees this action is invoked at most once.
        val action = cleanup
        cleanup = null
        action?.invoke()
    }
}

internal actual fun createComPtrFinalizationRegistration(
    target: Any,
    support: RawComObjectReferenceSupport,
): Any = JvmComPtrRegistration(target, support)

internal class JvmTrackerTargets(registration: Any) : ReferenceTrackerSource() {
    val weakTargets: WeakReference<ReferenceTrackerSource> =
        JvmTrackerLink(this, registration as JvmComPtrRegistration)
}

// This edge points to a phantom, never to its referent. System.gc() can clear
// phantoms before the queue worker has had a chance to claim them.
private class JvmTrackerLink(source: ReferenceTrackerSource, val owner: JvmComPtrRegistration) :
    WeakReference<ReferenceTrackerSource>(source)

internal actual fun enqueueCollectedTrackerOwners(
    entry: ReferenceTrackerGraph.Entry,
    releases: FinalizerReleaseBatch,
) {
    entry.forEachRegistration { registration ->
        val owner = (registration.source as? JvmTrackerLink)?.owner ?: return@forEachRegistration
        // Weak source loss alone is insufficient. Only this exact owner's cleared
        // phantom permits the walk to compete with explicit close and the worker.
        if (!owner.refersTo(null)) return@forEachRegistration
        val support = owner.takeSupport() ?: return@forEachRegistration
        releases.add(support)
    }
}

internal actual fun registerEmbeddedPointer(target: Any, raw: RawAddress): Any =
    JvmAgilePointerRegistration(target, raw.value).also { Reference.reachabilityFence(target) }

internal actual fun disarmEmbeddedPointer(registration: Any) {
    check((registration as JvmAgilePointerRegistration).takePointer() != 0L)
}

private class JvmAgilePointerRegistration(target: Any, private var pointer: Long) :
    JvmComPtrRegistration(target, null) {
    fun takePointer(): Long = synchronized(bucket) {
        val raw = pointer
        if (raw != 0L) {
            pointer = 0
            unlink()
        }
        raw
    }

    override fun reclaim() {
        val raw = takePointer()
        if (raw != 0L) WaitedFinalizerReleases.releaseAgilePointer(RawAddress(raw))
    }
}

private open class JvmComPtrRegistration(
    target: Any,
    private var support: RawComObjectReferenceSupport?,
) : PhantomReference<Any>(target, JvmReferenceReclaimer.queue), JvmReclaimableReference {
    protected val bucket = JvmComPtrRegistrations.forTarget(target)
    private var previous: JvmComPtrRegistration? = null
    private var next: JvmComPtrRegistration? = null

    init {
        synchronized(bucket) {
            next = bucket.head
            next?.previous = this
            bucket.head = this
        }
        Reference.reachabilityFence(target)
    }

    override fun reclaim() = release(fromFinalizer = true)

    protected fun unlink() {
        if (previous == null) bucket.head = next else previous!!.next = next
        next?.previous = previous
        previous = null
        next = null
        clear()
    }

    fun takeSupport(): RawComObjectReferenceSupport? {
        val released = synchronized(bucket) {
            val owned = support ?: return null
            unlink()
            support = null
            owned
        }
        return released
    }

    fun release(fromFinalizer: Boolean) {
        val released = takeSupport() ?: return
        // The bucket selects the winner once. Preserve its origin for apartment dispatch
        // and tracker completion. Never run COM or user callbacks under the bucket lock.
        if (fromFinalizer) closeComPtrSupportFromFinalizer(released) else closeComPtrSupport(released)
    }
}

private class JvmComPtrRegistrationBucket {
    var head: JvmComPtrRegistration? = null
}

private object JvmComPtrRegistrations {
    private val buckets = Array(64) { JvmComPtrRegistrationBucket() }

    fun forTarget(target: Any): JvmComPtrRegistrationBucket {
        val hash = System.identityHashCode(target)
        return buckets[(hash xor (hash ushr 16)) and (buckets.size - 1)]
    }
}

internal actual fun closeComPtrFinalizationRegistration(
    registration: Any,
    @Suppress("UNUSED_PARAMETER") support: RawComObjectReferenceSupport,
) {
    (registration as JvmComPtrRegistration).release(fromFinalizer = false)
}

// Pure COM-reference workloads use the existing queue consumer and do not need
// to start the generic Cleaner thread as a side effect of this file's initialization.
private val runtimeCleaner: Cleaner by lazy { Cleaner.create() }


// A CCW cleanup can follow each RCW in the same GC cycle. Keeping them
// off the pointer queue lets the COM workers batch adjacent Releases.
private object ProjectionCleanupQueue {
    val queue = ReferenceQueue<Any>()
    val finalizable = ConcurrentHashMap.newKeySet<FinalizableProjection>()

    init {
        Thread.ofPlatform().daemon().inheritInheritableThreadLocals(false)
            .name("KotlinWinRT-ProjectionCleanup").start {
                while (true) {
                    try {
                        when (val node = queue.remove()) {
                            is ManagedProjectionCcwCleanup -> node.invoke()
                            is FinalizableProjection -> {
                                finalizable.remove(node)
                                node.cleanup.get()?.invoke()
                            }
                            else -> error("Unexpected projection reference")
                        }
                    } catch (_: InterruptedException) {
                        // Process-wide service, like the reference reclaimer.
                    }
                }
            }
    }
}

// The intrusive registry already roots each cleanup until reset or reclamation.
// Share its weak referent with the compact slot. A resurrectable owner must
// instead wait for phantom reachability before dropping its native baseline.
private class FinalizableProjection(target: Any, val cleanup: WeakReference<ManagedProjectionCcwCleanup>) :
    PhantomReference<Any>(target, ProjectionCleanupQueue.queue)

internal actual abstract class PlatformProjectionCleanup actual constructor(target: Any?) :
    WeakReference<Any>(target, if (target == null || hasFinalizer.get(target.javaClass)) null else ProjectionCleanupQueue.queue) {
    init {
        if (target != null && hasFinalizer.get(target.javaClass)) {
            // The registry roots the cleanup until unlink. A reset can drop it early.
            ProjectionCleanupQueue.finalizable.add(FinalizableProjection(target, WeakReference(this as ManagedProjectionCcwCleanup)))
        }
    }
}

internal actual fun createManagedProjectionCcwFinalizationRegistration(
    target: Any,
    resource: ManagedProjectionCcwCleanup,
): Any = resource.also { Reference.reachabilityFence(target) }

@InternalWinRTApi
fun winRTManagedBindingHandle(owner: KClass<*>): java.lang.invoke.VarHandle =
    java.lang.invoke.MethodHandles.privateLookupIn(owner.java, java.lang.invoke.MethodHandles.lookup())
        .findVarHandle(owner.java, "__kotlinWinRTManagedProjectionBinding", Any::class.java)

@InternalWinRTApi
fun winRTCompareManagedBinding(handle: java.lang.invoke.VarHandle, owner: Any, expected: Any?, update: Any?): Boolean =
    handle.compareAndSet(owner, expected, update)

internal actual fun armCompactCcwCollection(registration: Any?): Boolean = false

// Reflection.getOrCreateKotlinClass allocates a ClassReference per call
// without kotlin-reflect. Cache only the type, never registration results.
private object CcwImplementationTypes : ClassValue<KClass<*>>() {
    override fun computeValue(type: Class<*>): KClass<*> = type.kotlin
}

internal actual fun ccwImplementationType(value: Any): KClass<*>? = CcwImplementationTypes.get(value.javaClass)
