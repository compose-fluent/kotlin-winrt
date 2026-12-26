@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package io.github.composefluent.winrt.runtime

import java.lang.ref.Reference
import java.lang.ref.WeakReference
import java.lang.invoke.MethodHandles
import kotlin.concurrent.atomics.AtomicReference

internal actual const val supportsConditionalRcwPublication: Boolean = false
internal actual const val useTableOwnedDelegateResults: Boolean = false

internal actual class RcwIdentityMap actual constructor() {
    private val stripes = Array(16) { RcwIdentityStripe() }
    private fun stripe(hash: Long) = stripes[(hash ushr 60).toInt()]
    internal val size: Int get() = stripes.sumOf { it.size }
    internal val capacity: Int get() = stripes.sumOf { it.capacity }

    actual fun reference(key: Long): RcwIdentityReference? {
        val hash = rcwIdentityHash(key)
        return stripe(hash).find(key, hash)?.takeIf { it.get() != null }
    }

    actual fun lookupValue(key: Long, publication: RcwIdentityReaders): Any? =
        publication.get(key)?.getHotValue() ?: readValue(key, publication)

    actual fun readValue(key: Long, publication: RcwIdentityReaders): Any? {
        val hash = rcwIdentityHash(key)
        val entry = stripe(hash).find(key, hash) ?: return null
        // Only the queue worker unlinks collected entries. Readers never take a lock.
        val value = entry.get() ?: return null
        publication.publish(hash, entry)
        return value
    }

    actual fun put(key: Long, value: Any): RcwIdentityReference {
        val hash = rcwIdentityHash(key)
        val stripe = stripe(hash)
        return synchronized(stripe) {
            val current = stripe.find(key, hash)
            if (current != null && current.get() === value) current else stripe.store(key, hash, value)
        }.also { Reference.reachabilityFence(value) }
    }

    actual fun compareAndPublish(key: Long, expected: Any?, value: Any, publication: RcwIdentityReaders?): Any? {
        val hash = rcwIdentityHash(key)
        val stripe = stripe(hash)
        synchronized(stripe) {
            val current = stripe.find(key, hash)
            val target = current?.get()
            if (target != null && target !== expected) {
                publication?.publish(hash, current)
                return target
            }
            val replacement = stripe.store(key, hash, value)
            publication?.publish(hash, replacement)
            Reference.reachabilityFence(value)
            return null
        }
    }

    // The JVM uses its regular ReferenceQueue for all publications.
    actual fun tryPublishScoped(key: Long, value: IWinRTObject): Boolean = false
    actual fun retireUnobserved(key: Long, value: Any, activation: Boolean): Boolean = false

    actual fun tryPublishOwnedAgileObject(key: Long, target: IWinRTObject): Boolean = false
    actual fun detachEmbeddedIdentityOwnership(key: Long, target: IWinRTObject, persist: Boolean) = Unit
    actual fun tryPublishOwnedDelegate(key: Long, target: WinRTGeneratedDelegateReference): Boolean = false
    actual fun detachIdentityOwnership(key: Long, target: WinRTGeneratedDelegateReference, persist: Boolean) = Unit
    actual fun removeIfSame(key: Long, expected: Any): Boolean {
        val hash = rcwIdentityHash(key)
        val stripe = stripe(hash)
        synchronized(stripe) {
            if (stripe.find(key, hash)?.get() !== expected) return false
            stripe.remove(key, hash)
            return true
        }
    }

    actual fun remove(key: Long): Any? {
        val hash = rcwIdentityHash(key)
        val stripe = stripe(hash)
        return synchronized(stripe) { stripe.remove(key, hash)?.get() }
    }

    actual fun clear() = stripes.forEach { it.clear() }
}

private const val INITIAL_CAPACITY = 16
private val occupiedHandle = MethodHandles.arrayElementVarHandle(ByteArray::class.java)
private val keyHandle = MethodHandles.arrayElementVarHandle(LongArray::class.java)
private val entryHandle = MethodHandles.arrayElementVarHandle(Array<RcwIdentityReference>::class.java)

// Slot keys never change in a published table. A null entry in an occupied slot
// is a tombstone, reusable only by that key until the next rebuild.
private class IdentityTable(val capacity: Int) {
    private val occupied = ByteArray(capacity)
    private val keys = LongArray(capacity)
    private val entries = arrayOfNulls<RcwIdentityReference>(capacity)
    var used = 0
    var live = 0

    fun slot(key: Long, hash: Long, inserting: Boolean = false): Int {
        val mask = capacity - 1
        var index = (hash ushr 28).toInt() and mask
        while (occupiedHandle.getAcquire(occupied, index) as Byte != 0.toByte()) {
            if (keyHandle.getAcquire(keys, index) as Long == key) return index
            index = (index + 1) and mask
        }
        return if (inserting) index else -1
    }

    fun entry(index: Int) = entryHandle.getAcquire(entries, index) as RcwIdentityReference?

    fun find(key: Long, hash: Long): RcwIdentityReference? {
        val index = slot(key, hash)
        return if (index < 0) null else entry(index)
    }

    fun store(index: Int, reference: RcwIdentityReference) {
        if (entries[index] == null) live++ else entries[index]?.retire()
        entryHandle.setRelease(entries, index, reference)
        if (occupied[index] == 0.toByte()) {
            keyHandle.setRelease(keys, index, reference.key)
            occupiedHandle.setRelease(occupied, index, 1.toByte())
            used++
        }
    }

    fun delete(index: Int) {
        entries[index]?.retire()
        entryHandle.setRelease(entries, index, null as RcwIdentityReference?)
        live--
    }

    fun retireAll() {
        for (entry in entries) entry?.retire()
    }

    fun rebuild(newCapacity: Int): IdentityTable {
        val fresh = IdentityTable(newCapacity)
        for (reference in entries) {
            if (reference?.get() != null) fresh.store(fresh.slot(reference.key, rcwIdentityHash(reference.key), inserting = true), reference)
        }
        return fresh
    }
}

internal class RcwIdentityStripe {
    private val owner = WeakReference(this)
    @Volatile private var table = IdentityTable(INITIAL_CAPACITY)
    val capacity: Int get() = table.capacity
    val size: Int get() = synchronized(this) { table.live }

    fun find(key: Long, hash: Long) = table.find(key, hash)

    // Caller holds this stripe's monitor for the entire check and update.
    fun store(key: Long, hash: Long, value: Any): RcwIdentityReference {
        var current = table
        if (current.used >= current.capacity * 3 / 4) {
            val grow = current.live >= current.capacity / 2
            current = current.rebuild(if (grow) current.capacity * 2 else current.capacity)
            table = current
        }
        val reference = RcwIdentityReference(key, value, owner)
        current.store(current.slot(key, hash, inserting = true), reference)
        return reference
    }

    fun remove(key: Long, hash: Long, expected: RcwIdentityReference? = null): RcwIdentityReference? {
        val current = table
        val index = current.slot(key, hash)
        if (index < 0) return null
        val reference = current.entry(index) ?: return null
        if (expected != null && reference !== expected) return null
        current.delete(index)
        if (current.live == 0 && current.capacity > INITIAL_CAPACITY) table = IdentityTable(INITIAL_CAPACITY)
        return reference
    }

    @Synchronized
    fun clear() {
        table.retireAll()
        table = IdentityTable(INITIAL_CAPACITY)
    }
}

internal actual class RcwIdentityReference(
    actual val key: Long,
    value: Any,
    private val owner: WeakReference<RcwIdentityStripe>,
) : WeakReference<Any>(value, JvmReferenceReclaimer.queue), JvmReclaimableReference {
    @Volatile internal var retired = false
        private set

    fun retire() {
        retired = true
        if (get() != null) bumpRcwInvalidationEpoch()
    }

    actual override fun get(): Any? = super.get()

    // A collected wrapper can be replaced before its notification arrives.
    // Never retain the table through the queue or evict a newer owner.
    override fun reclaim() {
        val stripe = owner.get() ?: return
        synchronized(stripe) { stripe.remove(key, rcwIdentityHash(key), this) }
    }
}

@Suppress("NOTHING_TO_INLINE")
internal actual inline fun RcwIdentityReference.getHotValue(): Any? = get()

internal actual class ClosedInterfaceRcwIdentityCache actual constructor() {
    private val entries = WeakValueCache<ClosedInterfaceRcwIdentityKey, IWinRTObject>()
        .also { it.enableGcReclamation() }
    private val hotEntry = AtomicReference<WeakValueCacheReference<ClosedInterfaceRcwIdentityKey, IWinRTObject>?>(null)

    actual fun getHot(pointerKey: Long, shape: ClosedProjectionShape): IWinRTObject? {
        val hot = hotEntry.load()
        return if (hot != null && hot.key.pointerKey == pointerKey && hot.key.shape == shape) {
            hot.getHotValue()
        } else {
            null
        }
    }

    actual operator fun get(pointerKey: Long, shape: ClosedProjectionShape): IWinRTObject? =
        getHot(pointerKey, shape) ?: readEntry(pointerKey, shape)

    actual fun readEntry(pointerKey: Long, shape: ClosedProjectionShape): IWinRTObject? =
        entries.readValue(ClosedInterfaceRcwIdentityKey(pointerKey, shape), hotEntry)

    actual fun publishIfAbsent(pointerKey: Long, shape: ClosedProjectionShape, candidate: IWinRTObject): IWinRTObject? =
        entries.publishIfAbsent(ClosedInterfaceRcwIdentityKey(pointerKey, shape), candidate, hotEntry)

    actual operator fun set(pointerKey: Long, shape: ClosedProjectionShape, value: IWinRTObject) {
        val key = ClosedInterfaceRcwIdentityKey(pointerKey, shape)
        hotEntry.store(entries.put(key, value))
    }

    actual fun removeIfSame(pointerKey: Long, shape: ClosedProjectionShape, expected: IWinRTObject) {
        entries.removeIfSame(ClosedInterfaceRcwIdentityKey(pointerKey, shape), expected)
        val hot = hotEntry.load() ?: return
        if (hot.key.pointerKey == pointerKey && hot.key.shape == shape && hot.get() === expected) {
            hotEntry.compareAndSet(hot, null)
        }
    }

    actual fun clear() {
        hotEntry.store(null)
        entries.clear()
    }
}

private data class ClosedInterfaceRcwIdentityKey(val pointerKey: Long, val shape: ClosedProjectionShape)

@Suppress("NOTHING_TO_INLINE")
internal actual inline fun RcwIdentityReference.getHotValueWithPrevious(previous: Any?): Any? =
    if (retired) null else getHotValue()?.takeIf { previous == null || it === previous }
