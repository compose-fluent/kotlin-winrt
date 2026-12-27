@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package io.github.composefluent.winrt.runtime

import java.lang.ref.Reference
import java.lang.ref.WeakReference
import java.lang.invoke.MethodHandles
import kotlinx.atomicfu.atomic

internal actual const val supportsConditionalRcwPublication: Boolean = true
internal actual const val preferOwnedDelegateInsertion: Boolean = false
internal actual const val useTableOwnedDelegateResults: Boolean = true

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

    actual fun tryPublishScoped(key: Long, value: IWinRTObject): Boolean {
        val hash = rcwIdentityHash(key)
        return stripe(hash).publishScoped(key, hash, value)
    }

    actual fun retireUnobserved(key: Long, value: Any, activation: Boolean): Boolean =
        stripe(rcwIdentityHash(key)).retireScoped(key, value)

    actual fun tryPublishOwnedAgileObject(key: Long, target: IWinRTObject): Boolean {
        if (key == 0L || target !is WinRTObjectBase<*> && target !is InspectableReference) return false
        if (target is WinRTObjectBase<*> && target.embeddedPointerBits != 0L) {
            if (target.embeddedPointerBits != key || !target.isFusedUnpublished) return false
            return publishOwned(key, target) { target.transferFusedToIdentity() }
        }
        val reference = target.nativeObject
        if (!reference.isUnpublishedEmbeddedAgile || reference.embeddedCallPointer.value != key) return false
        return publishOwned(key, target) { reference.transferEmbeddedToIdentity(target) }
    }

    actual fun tryPublishOwnedDelegate(key: Long, target: WinRTGeneratedDelegateReference): Boolean =
        key != 0L && target.ownsAgileDelegatePointer(key) && publishOwned(key, target) { target.transferBindingToIdentity() }

    private inline fun publishOwned(key: Long, target: IWinRTObject, transfer: () -> Boolean): Boolean {
        if (hasFinalizer.get(target.javaClass)) return false
        val hash = rcwIdentityHash(key)
        val stripe = stripe(hash)
        synchronized(stripe) {
            if (stripe.find(key, hash)?.get() != null) return false
            val entry = stripe.prepare(key, target)
            if (!transfer()) return false
            entry.arm()
            stripe.install(hash, entry)
            Reference.reachabilityFence(target)
            return true
        }
    }

    actual fun detachEmbeddedIdentityOwnership(key: Long, target: IWinRTObject, persist: Boolean) =
        detach(key, target, persist)

    actual fun detachIdentityOwnership(key: Long, target: WinRTGeneratedDelegateReference, persist: Boolean) =
        detach(key, target, persist)

    private fun detach(key: Long, target: IWinRTObject, persist: Boolean) {
        val hash = rcwIdentityHash(key)
        val stripe = stripe(hash)
        synchronized(stripe) {
            val entry = stripe.find(key, hash)
            if (entry?.get() === target) entry.detach(target, persist)
        }
        Reference.reachabilityFence(target)
    }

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

// A finalizable subclass may resurrect after weak references have cleared.
internal val hasFinalizer = object : ClassValue<Boolean>() {
    override fun computeValue(type: Class<*>): Boolean {
        var current = type
        while (current != Any::class.java) {
            if (current.declaredMethods.any { it.name == "finalize" && it.parameterCount == 0 }) return true
            current = current.superclass
        }
        return false
    }
}

private fun nextTableCapacity(currentCapacity: Int, survivors: Int): Int {
    if (survivors >= currentCapacity / 2) return currentCapacity * 2
    var target = currentCapacity
    while (target > INITIAL_CAPACITY && survivors <= target / 8) target = target ushr 1
    return target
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

    fun rebuild(): IdentityTable {
        var survivors = 0
        for (reference in entries) {
            if (reference != null && reference.get() != null) survivors++
        }
        val fresh = IdentityTable(nextTableCapacity(capacity, survivors))
        for (reference in entries) {
            if (reference == null) continue
            if (reference.get() == null) reference.retire()
            else fresh.store(fresh.slot(reference.key, rcwIdentityHash(reference.key), inserting = true), reference)
        }
        return fresh
    }
}

internal class RcwIdentityStripe {
    private val owner = WeakReference(this)
    @Volatile private var table = IdentityTable(INITIAL_CAPACITY)
    val capacity: Int get() = table.capacity
    val size: Int get() = synchronized(this) { table.live }

    // One protected invocation per stripe. A collision takes the regular path.
    // Publish the weak entry before clearing the volatile key on first observation.
    @Volatile private var scopedKey = 0L
    private var scoped: IWinRTObject? = null

    @Synchronized
    fun publishScoped(key: Long, hash: Long, value: IWinRTObject): Boolean {
        if (key == 0L || scoped != null || table.find(key, hash)?.get() != null) return false
        scoped = value
        scopedKey = key
        return true
    }

    @Synchronized
    fun retireScoped(key: Long, value: Any): Boolean {
        if (scopedKey != key || scoped !== value) return false
        scopedKey = 0L
        scoped = null
        return true
    }

    fun find(key: Long, hash: Long): RcwIdentityReference? {
        if (scopedKey == key && key != 0L) synchronized(this) {
            if (scopedKey == key) {
                val value = checkNotNull(scoped)
                if (value is WinRTGeneratedDelegateReference) value.persistUnpublishedOwnership()
                val entry = store(key, hash, value)
                retireScoped(key, value)
                return entry
            }
        }
        return table.find(key, hash)
    }

    // Caller holds this stripe's monitor for the entire check and update.
    fun store(key: Long, hash: Long, value: Any): RcwIdentityReference {
        val reference = prepare(key, value)
        install(hash, reference)
        return reference
    }

    fun prepare(key: Long, value: Any): RcwIdentityReference {
        var current = table
        if (current.used >= current.capacity * 3 / 4) {
            current = current.rebuild()
            table = current
        }
        return RcwIdentityReference(key, value, owner)
    }

    fun install(hash: Long, reference: RcwIdentityReference) {
        table.store(table.slot(reference.key, hash, inserting = true), reference)
    }

    fun remove(key: Long, hash: Long, expected: RcwIdentityReference? = null): RcwIdentityReference? {
        if (expected == null) find(key, hash)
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
        (scoped as? WinRTGeneratedDelegateReference)?.noteClearedInvocation()
        scopedKey = 0L
        scoped = null
        table.retireAll()
        table = IdentityTable(INITIAL_CAPACITY)
    }
}

internal actual class RcwIdentityReference(
    actual val key: Long,
    value: Any,
    private val owner: WeakReference<RcwIdentityStripe>,
) : WeakReference<Any>(value, JvmReferenceReclaimer.queue), JvmBatchedReclaimableReference {
    @Volatile internal var retired = false
        private set

    private val ownedPointer = atomic(0L)

    fun arm() { ownedPointer.value = key }

    // The stripe serializes live transfers with retirement. Never enter COM here.
    fun detach(target: IWinRTObject, persist: Boolean) {
        if (ownedPointer.value == 0L) return
        if (target is WinRTGeneratedDelegateReference) target.detachBindingFromIdentity(persist)
        else if (target is WinRTObjectBase<*> && target.embeddedPointerBits != 0L) target.detachFusedFromIdentity(persist)
        else target.nativeObject.detachEmbeddedFromIdentity(target, persist)
        ownedPointer.getAndSet(0L)
        Reference.reachabilityFence(target)
    }

    fun retire() {
        retired = true
        val target = get()
        if (target != null) {
            if (ownedPointer.value != 0L) detach(target as IWinRTObject, persist = true)
            bumpRcwInvalidationEpoch()
        } else if (ownedPointer.value != 0L) {
            // Replacement or rebuild can precede the VM's pending notification.
            enqueue()
        }
    }

    actual override fun get(): Any? = super.get()

    override fun unlinkOwnedPointer(): Long {
        if (!retired) {
            owner.get()?.let { stripe ->
                synchronized(stripe) {
                    if (!retired) stripe.remove(key, rcwIdentityHash(key), this)
                }
            }
        }
        return ownedPointer.getAndSet(0L)
    }

    // A collected wrapper can be replaced before its notification arrives.
    // Never retain the table through the queue or evict a newer owner.
    override fun reclaim() {
        val pointer = unlinkOwnedPointer()
        if (pointer != 0L && !WaitedFinalizerReleases.deferForTrackingOrWait { disposeComAbi(RawAddress(pointer)) }) {
            disposeComAbi(RawAddress(pointer))
        }
    }
}

@Suppress("NOTHING_TO_INLINE")
internal actual inline fun RcwIdentityReference.getHotValue(): Any? = if (retired) null else get()

private val closedShapeHandle = MethodHandles.arrayElementVarHandle(Array<ClosedProjectionShape>::class.java)
private val closedEntryHandle = MethodHandles.arrayElementVarHandle(Array<ClosedRcwIdentityReference>::class.java)

private fun closedRcwHash(key: Long, shape: ClosedProjectionShape): Long =
    rcwIdentityHash(key xor shape.hashCode().toUInt().toLong())

// Closed collection identities follow the same 16-stripe lock-free-read table
// as RcwIdentityMap so fresh list/map publications do not contend on a single
// monitor with the background GC reclaimer thread.
internal actual class ClosedInterfaceRcwIdentityCache actual constructor() {
    private val stripes = Array(16) { ClosedIdentityStripe() }
    @Volatile private var hot: ClosedRcwIdentityReference? = null

    private fun stripe(hash: Long) = stripes[(hash ushr 60).toInt()]

    actual fun getHot(pointerKey: Long, shape: ClosedProjectionShape): IWinRTObject? {
        val entry = hot ?: return null
        return if (!entry.retired && entry.key == pointerKey && (entry.shape === shape || entry.shape == shape)) {
            entry.get()
        } else {
            null
        }
    }

    actual operator fun get(pointerKey: Long, shape: ClosedProjectionShape): IWinRTObject? =
        getHot(pointerKey, shape) ?: readEntry(pointerKey, shape)

    actual fun readEntry(pointerKey: Long, shape: ClosedProjectionShape): IWinRTObject? {
        val hash = closedRcwHash(pointerKey, shape)
        val entry = stripe(hash).find(pointerKey, shape, hash) ?: return null
        val value = entry.get() ?: return null
        hot = entry
        return value
    }

    actual fun publishIfAbsent(pointerKey: Long, shape: ClosedProjectionShape, candidate: IWinRTObject): IWinRTObject? {
        val hash = closedRcwHash(pointerKey, shape)
        val stripe = stripe(hash)
        synchronized(stripe) {
            val current = stripe.find(pointerKey, shape, hash)
            val existing = current?.get()
            if (existing != null) {
                hot = current
                return existing
            }
            val entry = stripe.store(pointerKey, shape, hash, candidate)
            hot = entry
            Reference.reachabilityFence(candidate)
            return null
        }
    }

    actual operator fun set(pointerKey: Long, shape: ClosedProjectionShape, value: IWinRTObject) {
        val hash = closedRcwHash(pointerKey, shape)
        val stripe = stripe(hash)
        synchronized(stripe) {
            val current = stripe.find(pointerKey, shape, hash)
            val entry = if (current != null && current.get() === value) current
            else stripe.store(pointerKey, shape, hash, value)
            hot = entry
            Reference.reachabilityFence(value)
        }
    }

    actual fun tryPublishOwned(pointerKey: Long, shape: ClosedProjectionShape, target: IWinRTObject): Boolean {
        val reference = if (target is FusedClosedCollectionOwner) {
            if (!target.matchesUnpublishedFusedKey(pointerKey)) return false
            null
        } else target.nativeObject.also {
            if (!it.isUnpublishedEmbeddedAgile || it.embeddedCallPointer.value != pointerKey) return false
        }
        if (hasFinalizer.get(target.javaClass)) return false
        val hash = closedRcwHash(pointerKey, shape)
        val stripe = stripe(hash)
        synchronized(stripe) {
            if (stripe.find(pointerKey, shape, hash)?.get() != null) return false
            val entry = stripe.prepare(pointerKey, shape, target)
            if (!(reference?.transferEmbeddedToIdentity(target) ?: (target as FusedClosedCollectionOwner).transferFusedToIdentity())) return false
            entry.arm()
            stripe.install(hash, entry)
            Reference.reachabilityFence(target)
            return true
        }
    }

    actual fun detachOwned(pointerKey: Long, shape: ClosedProjectionShape, target: IWinRTObject, persist: Boolean) {
        val hash = closedRcwHash(pointerKey, shape)
        val stripe = stripe(hash)
        synchronized(stripe) {
            val entry = stripe.find(pointerKey, shape, hash)
            if (entry?.get() === target) {
                entry.detach(target, persist)
                if (!persist) {
                    stripe.remove(pointerKey, shape, hash, entry)
                    if (hot === entry) hot = null
                }
            }
        }
        Reference.reachabilityFence(target)
    }

    actual fun removeIfSame(pointerKey: Long, shape: ClosedProjectionShape, expected: IWinRTObject) {
        val hash = closedRcwHash(pointerKey, shape)
        val stripe = stripe(hash)
        synchronized(stripe) {
            val entry = stripe.find(pointerKey, shape, hash)
            if (entry?.get() === expected) {
                stripe.remove(pointerKey, shape, hash, entry)
                if (hot === entry) hot = null
            }
        }
    }

    actual fun clear() {
        hot = null
        stripes.forEach { it.clear() }
    }
}

private class ClosedTable(val capacity: Int) {
    private val occupied = ByteArray(capacity)
    private val keys = LongArray(capacity)
    private val shapes = arrayOfNulls<ClosedProjectionShape>(capacity)
    private val entries = arrayOfNulls<ClosedRcwIdentityReference>(capacity)
    var used = 0
    var live = 0

    fun slot(key: Long, shape: ClosedProjectionShape, hash: Long, inserting: Boolean = false): Int {
        val mask = capacity - 1
        var index = (hash ushr 28).toInt() and mask
        while (occupiedHandle.getAcquire(occupied, index) as Byte != 0.toByte()) {
            if (keyHandle.getAcquire(keys, index) as Long == key) {
                val existingShape = closedShapeHandle.getAcquire(shapes, index) as ClosedProjectionShape?
                if (existingShape === shape || existingShape == shape) return index
            }
            index = (index + 1) and mask
        }
        return if (inserting) index else -1
    }

    fun entry(index: Int) = closedEntryHandle.getAcquire(entries, index) as ClosedRcwIdentityReference?

    fun find(key: Long, shape: ClosedProjectionShape, hash: Long): ClosedRcwIdentityReference? {
        val index = slot(key, shape, hash)
        return if (index < 0) null else entry(index)
    }

    fun store(index: Int, reference: ClosedRcwIdentityReference) {
        val previous = entries[index]
        if (previous == null) live++ else previous.retire()
        closedEntryHandle.setRelease(entries, index, reference)
        if (occupied[index] == 0.toByte()) {
            keyHandle.setRelease(keys, index, reference.key)
            closedShapeHandle.setRelease(shapes, index, reference.shape)
            occupiedHandle.setRelease(occupied, index, 1.toByte())
            used++
        }
    }

    fun delete(index: Int) {
        entries[index]?.retire()
        closedEntryHandle.setRelease(entries, index, null as ClosedRcwIdentityReference?)
        live--
    }

    fun retireAll() {
        for (entry in entries) entry?.retire()
    }

    fun rebuild(): ClosedTable {
        var survivors = 0
        for (reference in entries) {
            if (reference != null && reference.get() != null) survivors++
        }
        val fresh = ClosedTable(nextTableCapacity(capacity, survivors))
        for (reference in entries) {
            if (reference == null) continue
            if (reference.get() == null) reference.retire()
            else {
                val hash = closedRcwHash(reference.key, reference.shape)
                fresh.store(fresh.slot(reference.key, reference.shape, hash, inserting = true), reference)
            }
        }
        return fresh
    }
}

private class ClosedIdentityStripe {
    private val owner = WeakReference(this)
    @Volatile private var table = ClosedTable(INITIAL_CAPACITY)

    fun find(key: Long, shape: ClosedProjectionShape, hash: Long): ClosedRcwIdentityReference? =
        table.find(key, shape, hash)

    fun store(key: Long, shape: ClosedProjectionShape, hash: Long, value: IWinRTObject): ClosedRcwIdentityReference {
        val reference = prepare(key, shape, value)
        install(hash, reference)
        return reference
    }

    fun prepare(key: Long, shape: ClosedProjectionShape, value: IWinRTObject): ClosedRcwIdentityReference {
        var current = table
        if (current.used >= current.capacity * 3 / 4) {
            current = current.rebuild()
            table = current
        }
        return ClosedRcwIdentityReference(key, shape, value, owner)
    }

    fun install(hash: Long, reference: ClosedRcwIdentityReference) {
        table.store(table.slot(reference.key, reference.shape, hash, inserting = true), reference)
    }

    fun remove(
        key: Long, shape: ClosedProjectionShape, hash: Long, expected: ClosedRcwIdentityReference? = null,
    ): ClosedRcwIdentityReference? {
        val current = table
        val index = current.slot(key, shape, hash)
        if (index < 0) return null
        val reference = current.entry(index) ?: return null
        if (expected != null && reference !== expected) return null
        current.delete(index)
        if (current.live == 0 && current.capacity > INITIAL_CAPACITY) table = ClosedTable(INITIAL_CAPACITY)
        return reference
    }

    @Synchronized
    fun clear() {
        table.retireAll()
        table = ClosedTable(INITIAL_CAPACITY)
    }
}

private class ClosedRcwIdentityReference(
    val key: Long,
    val shape: ClosedProjectionShape,
    target: IWinRTObject,
    private val owner: WeakReference<ClosedIdentityStripe>,
) : WeakReference<IWinRTObject>(target, JvmReferenceReclaimer.queue), JvmBatchedReclaimableReference {
    @Volatile internal var retired = false
        private set

    private val ownedPointer = atomic(0L)

    fun arm() { ownedPointer.value = key }

    fun detach(target: IWinRTObject, persist: Boolean) {
        if (ownedPointer.value == 0L) return
        if (target is FusedClosedCollectionOwner && target.pointerBits != 0L) target.detachFusedFromIdentity(persist)
        else target.nativeObject.detachEmbeddedFromIdentity(target, persist)
        ownedPointer.getAndSet(0L)
        Reference.reachabilityFence(target)
    }

    fun retire() {
        retired = true
        val target = get()
        if (target != null) {
            if (ownedPointer.value != 0L) detach(target, persist = true)
            clear()
        } else if (ownedPointer.value != 0L) {
            enqueue()
        }
    }

    override fun unlinkOwnedPointer(): Long {
        if (!retired) {
            owner.get()?.let { stripe ->
                synchronized(stripe) {
                    if (!retired) stripe.remove(key, shape, closedRcwHash(key, shape), this)
                }
            }
        }
        return ownedPointer.getAndSet(0L)
    }

    override fun reclaim() {
        val pointer = unlinkOwnedPointer()
        if (pointer != 0L && !WaitedFinalizerReleases.deferForTrackingOrWait { disposeComAbi(RawAddress(pointer)) }) {
            disposeComAbi(RawAddress(pointer))
        }
    }
}

@Suppress("NOTHING_TO_INLINE")
internal actual inline fun RcwIdentityReference.getHotValueWithPrevious(previous: Any?): Any? =
    if (retired) null else getHotValue()?.takeIf { previous == null || it === previous }
