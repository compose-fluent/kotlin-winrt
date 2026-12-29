@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
    kotlin.native.runtime.NativeRuntimeApi::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.alloc
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.rawValue
import kotlin.concurrent.atomicGet
import kotlin.native.internal.GCUnsafeCall
import kotlin.native.internal.NativePtr
import platform.windows.AcquireSRWLockExclusive
import platform.windows.InitializeSRWLock
import platform.windows.SRWLOCK
import kotlin.concurrent.Volatile
import kotlin.native.runtime.GC
import kotlin.native.ref.WeakReference
import kotlin.native.ref.WeakReferenceImpl
import kotlin.native.ref.createCleaner
import kotlin.native.ref.getWeakReferenceImpl
import kotlin.native.internal.ref.createUnretainedExternalRCRef
import kotlin.native.internal.ref.dereferenceExternalRCRefOrNull
import kotlin.native.internal.ref.disposeExternalRCRef
import kotlinx.atomicfu.atomic

private const val BYTE_LOW_BITS = 0x7f7f7f7f7f7f7f7fL
private const val SEVEN_LIVE_BITS = 0x0080808080808080L
private const val BYTE_ONES = 0x0101010101010101L

private const val NO_SWEEP_REQUEST = 0
private const val START_SWEEP = 1
private const val RESUME_SWEEP = 2

// A dead COM owner is released after tracing. Its external weak node is freed
// on the following collection. Allow room for both cohorts in the shard budget.
// A retained population still has to double before it requests another GC.
internal const val INITIAL_OWNERS_PER_SHARD = 512
private const val OWNED_COM_COLLECTION_BUDGET_PER_SHARD = INITIAL_OWNERS_PER_SHARD

// Closed interfaces share one table. Give it the same initial population
// budget as all ordinary identity shards together.
private const val INITIAL_CLOSED_IDENTITIES = INITIAL_OWNERS_PER_SHARD * RCW_SHARD_COUNT

// GC.schedule() collects the entire process. The requesting shard's live SRW
// lock address identifies it without retaining its Kotlin storage until the callback.
private val collectionRequestedBy = atomic(0L)

// Win64 user-space external weak handles leave their sign bit available to mark an owned COM reference.
private fun ownsComReference(bits: Long): Boolean = bits < 0L

private fun fingerprint(hash: Long): Long = ((hash ushr 32) and 0x7fL) or 0x80L

// Mask the high bit before adding so carry never crosses a byte boundary.
// A zero byte is the only lane whose high bit is clear in both operands.
private fun zeroByteBits(word: Long): Long =
    (((word and BYTE_LOW_BITS) + BYTE_LOW_BITS) or word).inv() and BYTE_LOW_BITS.inv()

internal actual const val supportsConditionalRcwPublication: Boolean = true
internal actual const val preferOwnedDelegateInsertion: Boolean = true

// Startup-only scheduling for weak identities is independent of COM ownership.
@OptIn(ExperimentalStdlibApi::class)
private object IdentityHeap {
    @Volatile var awaitingFirstCollection = GC.lastGCInfo == null

    fun requestInitialCollection(owner: Long): Boolean {
        if (!awaitingFirstCollection || !GC.autotune) return false
        // A collection may have finished before any table armed its cleanup.
        if (GC.lastGCInfo != null) {
            awaitingFirstCollection = false
            return false
        }
        return collectionRequestedBy.compareAndSet(0L, owner)
    }
}

internal actual val useTableOwnedDelegateResults: Boolean
    get() = GC.autotune // Per-shard growth budgets follow the surviving owner count.

internal actual class RcwIdentityMap actual constructor() {
    private val shards = Array(RCW_SHARD_COUNT) { NativeRcwIdentityStorage() }
    @Suppress("unused")
    private val cleanup = createCleaner(shards) { stores -> stores.forEach { it.close() } }

    internal val size: Int get() = try {
        NativeRcwIdentityStorage.totalSize(shards)
    } finally {
        winRTKeepAlive(this)
    }

    internal fun capacityFor(key: Long): Int = withShard(key) { store, _ -> store.capacity }

    actual fun reference(key: Long): RcwIdentityReference? = withShard(key) { store, hash -> store.reference(key, hash) }
    actual fun lookupValue(key: Long, publication: RcwIdentityReaders): Any? =
        publication.get(key)?.getHotValue() ?: readValue(key, publication)
    actual fun readValue(key: Long, publication: RcwIdentityReaders): Any? =
        withShard(key) { store, hash -> store.readValue(key, hash, publication) }
    actual fun put(key: Long, value: Any): RcwIdentityReference = withShard(key) { store, hash -> store.put(key, hash, value) }
    actual fun compareAndPublish(key: Long, expected: Any?, value: Any, publication: RcwIdentityReaders?): Any? =
        withShard(key) { store, hash -> store.compareAndPublish(key, hash, expected, value, publication) }
    actual fun tryPublishScoped(key: Long, value: IWinRTObject): Boolean =
        withShard(key) { store, hash -> store.tryPublishScoped(key, hash, value) }
    actual fun retireUnobserved(key: Long, value: Any, activation: Boolean): Boolean =
        withShard(key) { store, hash -> store.retireUnobserved(key, hash, value, activation) }
    actual fun tryPublishOwnedAgileObject(key: Long, target: IWinRTObject): Boolean {
        if (key == 0L || !useTableOwnedDelegateResults) return false
        // Eviction reads this property under the shard lock. Custom accessors
        // can reenter the map, acquire the object lock or return a different owner.
        if (target !is WinRTObjectBase<*> && target !is InspectableReference) return false
        if (target is WinRTObjectBase<*> && target.embeddedPointerBits != 0L) {
            if (target.embeddedPointerBits != key) return false
            return withShard(key) { store, hash -> store.tryPublishOwnedFused(key, hash, target) }
        }
        val reference = target.nativeObject
        if (!reference.isUnpublishedEmbeddedAgile || reference.embeddedCallPointer.value != key) return false
        return withShard(key) { store, hash -> store.tryPublishOwned(key, hash, target, reference) }
    }
    actual fun detachEmbeddedIdentityOwnership(key: Long, target: IWinRTObject, persist: Boolean) =
        withShard(key) { store, hash -> store.detachIdentityOwnership(key, hash, target, persist) }
    actual fun tryPublishOwnedDelegate(key: Long, target: WinRTGeneratedDelegateReference): Boolean =
        target.hasUnpublishedBinding() && withShard(key) { store, hash -> store.tryPublishOwnedDelegate(key, hash, target) }
    actual fun detachIdentityOwnership(key: Long, target: WinRTGeneratedDelegateReference, persist: Boolean) =
        withShard(key) { store, hash -> store.detachIdentityOwnership(key, hash, target, persist) }
    actual fun removeIfSame(key: Long, expected: Any): Boolean =
        withShard(key) { store, hash -> store.removeIfSame(key, hash, expected) }
    actual fun remove(key: Long): Any? = withShard(key) { store, hash -> store.remove(key, hash) }
    actual fun clear() {
        try {
            NativeRcwIdentityStorage.clearAll(shards)
        } finally {
            winRTKeepAlive(this)
        }
    }

    private inline fun <T> withShard(key: Long, action: (NativeRcwIdentityStorage, Long) -> T): T {
        val hash = rcwIdentityHash(key)
        return try {
            action(shards[rcwStorageIndex(hash)], hash)
        } finally {
            winRTKeepAlive(this)
        }
    }
}

// Closed collections and ordinary RCWs have independent identities. Use
// the same Native weak-handle table and GC sweep, with a second key in the
// collection table only.
internal actual class ClosedInterfaceRcwIdentityCache actual constructor() {
    private val lookup = ClosedInterfaceRcwLookup()
    private val storage = NativeRcwIdentityStorage(lookup)

    @Suppress("unused")
    private val cleanup = createCleaner(storage) { it.close() }

    actual fun getHot(pointerKey: Long, shape: ClosedProjectionShape): IWinRTObject? {
        val hot = lookup.reader
        if (hot != null) {
            return if (hot.key == pointerKey && hot.shape == shape) {
                hot.getHotValue() as IWinRTObject?
            } else null
        }
        if (pointerKey != lookup.pointerKey) return null
        return useStorage { it.readClosed(pointerKey, shape, hotOnly = true) }
    }

    actual operator fun get(pointerKey: Long, shape: ClosedProjectionShape): IWinRTObject? =
        getHot(pointerKey, shape) ?: readEntry(pointerKey, shape)

    actual fun readEntry(pointerKey: Long, shape: ClosedProjectionShape): IWinRTObject? =
        useStorage { it.readClosed(pointerKey, shape, hotOnly = false) }

    actual fun publishIfAbsent(pointerKey: Long, shape: ClosedProjectionShape, candidate: IWinRTObject): IWinRTObject? =
        useStorage { it.publishClosed(pointerKey, shape, candidate, replace = false) }

    actual operator fun set(pointerKey: Long, shape: ClosedProjectionShape, value: IWinRTObject) {
        useStorage { it.publishClosed(pointerKey, shape, value, replace = true) }
    }

    actual fun removeIfSame(pointerKey: Long, shape: ClosedProjectionShape, expected: IWinRTObject) {
        useStorage { it.removeClosed(pointerKey, shape, expected) }
    }

    actual fun tryPublishOwned(pointerKey: Long, shape: ClosedProjectionShape, target: IWinRTObject): Boolean {
        val reference = if (target is FusedClosedCollectionOwner) {
            if (!target.matchesUnpublishedFusedKey(pointerKey)) return false
            null
        } else target.nativeObject.also {
            if (!it.isUnpublishedEmbeddedAgile || it.embeddedCallPointer.value != pointerKey) return false
        }
        return useStorage { it.tryPublishOwned(pointerKey, closedRcwHash(pointerKey, shape), target, reference, shape) }
    }

    actual fun detachOwned(pointerKey: Long, shape: ClosedProjectionShape, target: IWinRTObject, persist: Boolean) =
        useStorage { it.detachIdentityOwnership(pointerKey, closedRcwHash(pointerKey, shape), target, persist, shape) }

    actual fun clear() = useStorage { it.clearClosed() }

    internal val size: Int get() = useStorage { it.closedSize }
    internal val capacity: Int get() = useStorage { it.capacity }

    private inline fun <T> useStorage(action: (NativeRcwIdentityStorage) -> T): T =
        try {
            action(storage)
        } finally {
            winRTKeepAlive(this)
        }
}

private fun closedRcwHash(key: Long, shape: ClosedProjectionShape): Long =
    rcwIdentityHash(key xor shape.hashCode().toUInt().toLong())

// A shard serializes all writers. Unlocked readers acquire the published key or
// control word before consulting the entry under the shard lock. A release store
// publishes the initialized entry without a full exchange on Win64.
@GCUnsafeCall("Kotlin_Arrays_getLongArrayAddressOfElement")
private external fun LongArray.rcwWordAddress(index: Int): NativePtr

@GCUnsafeCall("kotlin_winrt_publish_identity_word")
private external fun publishIdentityWord(address: NativePtr, value: Long)

@Suppress("NOTHING_TO_INLINE")
private inline fun LongArray.publishWord(index: Int, value: Long) {
    publishIdentityWord(rcwWordAddress(index), value)
    winRTKeepAlive(this)
}

@Suppress("NOTHING_TO_INLINE")
internal actual class PendingHotKeyCell actual constructor() {
    private val word = LongArray(1).toNativePinnable()
    actual inline fun get(): Long = word.atomicGet(0)
    actual inline fun set(v: Long) = word.publishWord(0, v)
}

@GCUnsafeCall("kotlin_winrt_cleared_identity_lanes")
private external fun clearedIdentityLanes(handles: NativePtr, live: Long): Long

// Neither leaf waits for ownership or calls Kotlin; blocking acquisition above
// uses the normal cinterop transition instead of GCUnsafeCall.
@GCUnsafeCall("TryAcquireSRWLockExclusive")
private external fun tryAcquireRcwStorageLock(pointer: Long): Byte

@GCUnsafeCall("ReleaseSRWLockExclusive")
private external fun releaseRcwStorageLock(pointer: Long)

// C++/WinRT slim_mutex owns its SRW storage directly. This private cache never
// recursively enters its lock or invokes a user factory/COM callback while held.
// Generic PlatformLock users retain their recursive synchronization contract.
@Suppress("NOTHING_TO_INLINE")
private class NativeRcwIdentityStorage(private val closedInterfaces: ClosedInterfaceRcwLookup? = null) {
    private val lockStorage = nativeHeap.alloc<SRWLOCK>().ptr
    // Keep the leaf acquire/release calls primitive. NativePtr conversion would
    // otherwise repeat its global-initialization check on every cache operation.
    private val lockWord = lockStorage.rawValue.toLong()

    @Suppress("unused")
    private val lockCleanup = createCleaner(lockStorage) { pointer -> nativeHeap.free(pointer.rawValue) }

    init { InitializeSRWLock(lockStorage) }

    private inline fun tryEnter(): Boolean = tryAcquireRcwStorageLock(lockWord).toInt() != 0

    private inline fun enter() {
        // A blocking wait must enter native state so the GC can stop this thread.
        if (!tryEnter()) enterContended()
    }

    @RetainNativeEntry @kotlin.native.NoInline
    private fun enterContended() {
        AcquireSRWLockExclusive(lockStorage)
    }

    private val spareReleaseBatch = atomic<FinalizerReleaseBatch?>(null)
    private var retiredPointers: FinalizerReleaseBatch? = null

    private inline fun exit() {
        if (retiredPointers == null) releaseRcwStorageLock(lockWord) else unlockAndReleasePointers()
    }

    private var ownedComCount = 0
    private val ownershipBudget = if (closedInterfaces == null) OWNED_COM_COLLECTION_BUDGET_PER_SHARD else INITIAL_CLOSED_IDENTITIES
    private var nextOwnershipCollection = ownershipBudget

    // Kotlin/Native schedules collections from its own heap. The COM objects held
    // by these weak entries live outside it. After a sweep, budget new growth
    // against the survivors so a large retained cohort does not repeatedly collect.
    private fun budgetOwnershipGrowth() {
        val growth = maxOf(ownedComCount, ownershipBudget)
        nextOwnershipCollection = minOf(Int.MAX_VALUE.toLong(), ownedComCount.toLong() + growth).toInt()
    }

    private fun deferPointer(key: Long) {
        val batch = retiredPointers ?: (spareReleaseBatch.getAndSet(null) ?: FinalizerReleaseBatch())
            .also { retiredPointers = it }
        batch.add(RawAddress(key))
    }

    // Final Release can call user code, enter an apartment or reenter the same identity map.
    @RetainNativeEntry @kotlin.native.NoInline
    private fun unlockAndReleasePointers() {
        val batch = checkNotNull(retiredPointers)
        retiredPointers = null
        releaseRcwStorageLock(lockWord)
        releaseRetiredPointers(batch)
    }

    private fun releaseRetiredPointers(batch: FinalizerReleaseBatch) {
        if (!WaitedFinalizerReleases.deferForTrackingOrWait { finishReleaseBatch(batch) }) finishReleaseBatch(batch)
    }

    private fun finishReleaseBatch(batch: FinalizerReleaseBatch) {
        try {
            batch.drain()
        } catch (_: Throwable) {
            // As with an individual Cleaner, the operation that discovered a dead entry
            // has already completed and cannot report its former owner's release failure.
        } finally {
            // A normal sweep scans at most 16 groups of seven live keys.
            if (batch.resetForReuse(128)) spareReleaseBatch.compareAndSet(null, batch)
        }
    }

    private inline fun <T> withLock(action: () -> T): T {
        enter()
        return try { action() } finally { exit() }
    }
    // Under the map lock a live slot holds either an external weak handle or a
    // published reader. The sign bit tracks COM ownership in either form.
    private inner class Slots(val size: Int) {
        // Under the storage lock, only between complete sweeps of this table.
        var sparseSurvivors = 0

        // Only the separate closed table needs the immutable shape in addition
        // to the pointer. Ordinary RCWs retain the pointer-only representation.
        private val shapes = if (closedInterfaces != null) arrayOfNulls<ClosedProjectionShape>(size) else null

        fun setShape(index: Int, shape: ClosedProjectionShape) {
            checkNotNull(shapes)[index] = shape
        }

        // Bare weak handles need no managed reader storage until the first promotion.
        private var readerPages: Array<Array<RcwIdentityReference?>?>? = null

        fun existingReader(index: Int): RcwIdentityReference? = readerPages?.get(index ushr 6)?.get(index and 63)

        fun writablePage(index: Int): Array<RcwIdentityReference?> {
            val pages = readerPages ?: arrayOfNulls<Array<RcwIdentityReference?>>((size + 63) ushr 6)
                .also { readerPages = it }
            val page = index ushr 6
            return pages[page] ?: arrayOfNulls<RcwIdentityReference>(minOf(size, 64)).also { pages[page] = it }
        }

        // Each eight-word group contains a control word followed by seven
        // full keys. The keys matched by a tag are adjacent to that tag. A
        // handle exists for each usable lane; no handle is reserved for the
        // control word. An index uses three low bits for its lane (0..6).
        private val groups = LongArray(size).toNativePinnable()
        private val handles = LongArray(size - (size ushr 3)).toNativePinnable()
        val groupCount: Int get() = size ushr 3
        private val homeShift = 32 + (groupCount - 1).countLeadingZeroBits()

        // Only the control word can be read without the lock. Full keys,
        // reader promotion and weak-handle lifetime stay under the writer lock.
        // The eighth control byte records which preferred lanes have spilled
        // past this group. Bits stay conservative until the next rebuild.
        private fun overflowBit(home: Int): Long = 1L shl (56 + home)

        fun mayContain(hash: Long): Boolean {
            val base = (hash ushr homeShift).toInt() * 8
            val word = groups.atomicGet(base)
            val tags = fingerprint(hash) * BYTE_ONES
            return (zeroByteBits(word xor tags) and SEVEN_LIVE_BITS) != 0L ||
                (word and overflowBit((hash ushr 16).toInt() and 7)) != 0L
        }

        fun key(index: Int): Long = groups[index + 1]
        fun handle(index: Int): Long = handles[index - (index ushr 3)]

        fun clearedLanes(group: Int): Long {
            val live = groups.atomicGet(group * 8) and SEVEN_LIVE_BITS
            if (live == 0L) return 0L
            val page = readerPages?.get(group ushr 3)
            var bare = live
            var cleared = 0L
            if (page != null) {
                var lanes = live
                while (lanes != 0L) {
                    val bit = lanes and -lanes
                    val lane = lanes.countTrailingZeroBits() ushr 3
                    val reader = page[(group and 7) * 8 + lane]
                    if (reader != null) {
                        bare = bare xor bit
                        if (reader.get() == null) cleared = cleared or bit
                    }
                    lanes = lanes xor bit
                }
            }
            if (bare != 0L) {
                cleared = cleared or clearedIdentityLanes(handles.rcwWordAddress(group * 7), bare)
                winRTKeepAlive(handles)
            }
            return cleared
        }

        inline fun forEachLiveInGroup(group: Int, visit: (Int) -> Unit) {
            val base = group * 8
            var live = groups.atomicGet(base) and SEVEN_LIVE_BITS
            while (live != 0L) {
                visit(base + (live.countTrailingZeroBits() ushr 3))
                live = live and (live - 1)
            }
        }

        inline fun forEachLive(visit: (Int) -> Unit) {
            for (group in 0 until groupCount) forEachLiveInGroup(group, visit)
        }

        fun unused(index: Int): Boolean =
            (groups.atomicGet(index and 7.inv()) ushr ((index and 7) * 8)).toByte() == 0.toByte()

        private fun setTag(index: Int, tag: Long, previous: Long = groups.atomicGet(index and 7.inv())) {
            val base = index and 7.inv()
            val shift = (index and 7) * 8
            groups.publishWord(base, (previous and (0xffL shl shift).inv()) or (tag shl shift))
        }

        private fun setHandle(index: Int, handle: Long) {
            handles[index - (index ushr 3)] = handle
        }

        fun install(index: Int, key: Long, hash: Long, handle: Long) {
            val control = groups.atomicGet(index and 7.inv())
            groups[index + 1] = key
            setHandle(index, handle)
            setTag(index, fingerprint(hash), control)
            if ((control ushr ((index and 7) * 8)).toByte() == 0.toByte()) occupied++
        }

        // C++/WinRT adopts a typed pointer directly. The projection's weak
        // identity lookup checks all key bits before returning a live wrapper.
        // Deleted tags continue the probe, empty tags terminate the group.
        fun locate(
            key: Long, hash: Long = rcwIdentityHash(key), inserting: Boolean = false,
            shape: ClosedProjectionShape? = null,
        ): Int {
            val wanted = fingerprint(hash) * BYTE_ONES
            val mask = groupCount - 1
            var group = (hash ushr homeShift).toInt()
            val home = (hash ushr 16).toInt() and 7
            val homeBit = 0x80L shl (home * 8)
            var firstFree = -1
            while (true) {
                val base = group * 8
                val word = groups.atomicGet(base)
                var matches = zeroByteBits(word xor wanted) and SEVEN_LIVE_BITS
                if ((matches and homeBit) != 0L) {
                    if (groups[base + home + 1] == key && (shape == null || shapes!![base + home] == shape)) return base + home
                    matches = matches xor homeBit
                }
                while (matches != 0L) {
                    val lane = matches.countTrailingZeroBits() ushr 3
                    if (groups[base + lane + 1] == key && (shape == null || shapes!![base + lane] == shape)) return base + lane
                    matches = matches and (matches - 1)
                }
                if (!inserting && word and overflowBit(home) == 0L) return -1
                val available = word.inv() and SEVEN_LIVE_BITS
                if (available != 0L) {
                    if (firstFree < 0) firstFree = base + freeLane(available, home, homeBit)
                    if ((zeroByteBits(word) and SEVEN_LIVE_BITS) != 0L) return firstFree.inv()
                }
                if (inserting && firstFree < 0) {
                    // The writer publishes every crossed group before the new entry.
                    val bit = overflowBit(home)
                    if (word and bit == 0L) groups.publishWord(base, word or bit)
                }
                group = (group + 1) and mask
            }
        }

        private fun freeLane(available: Long, home: Int, homeBit: Long): Int =
            if ((available and homeBit) != 0L) home else (available.countTrailingZeroBits() ushr 3)

        // The destination is private until the completed table is published.
        // Each live source key occurs once. A free lane in the new table is
        // always empty and no existing destination handle needs retirement.
        fun copyLiveFrom(source: Slots) {
            source.forEachLive { oldIndex ->
                val key = source.key(oldIndex)
                val shape = source.shapes?.get(oldIndex)
                val hash = if (shape == null) rcwIdentityHash(key) else closedRcwHash(key, shape)
                val home = (hash ushr 16).toInt() and 7
                val homeBit = 0x80L shl (home * 8)
                var base = (hash ushr homeShift).toInt() * 8
                var control = groups[base]
                while (control and SEVEN_LIVE_BITS == SEVEN_LIVE_BITS) {
                    groups[base] = control or overflowBit(home)
                    base = (base + 8) and (size - 1)
                    control = groups[base]
                }
                val lane = freeLane(control.inv() and SEVEN_LIVE_BITS, home, homeBit)
                val index = base + lane
                if (shape != null) setShape(index, shape)
                source.existingReader(oldIndex)?.let { writablePage(index)[index and 63] = it }
                groups[index + 1] = key
                setHandle(index, source.handle(oldIndex))
                groups[base] = control or (fingerprint(hash) shl (lane * 8))
            }
        }

        fun value(index: Int): Any? {
            val bits = handle(index)
            return if (bits and Long.MAX_VALUE == 0L) existingReader(index)?.get()
            else dereferenceExternalRCRefOrNull(nativeAddressBits(bits and Long.MAX_VALUE))
        }

        // The sign bit records COM ownership. Transfer a separate
        // Cleaner only when a live target loses its entry or exports its ComPtr.
        @RetainNativeEntry @kotlin.native.NoInline
        fun prepareReplacement(index: Int, current: Any?) {
            val bits = handle(index)
            if (!ownsComReference(bits)) return
            if (current == null) deferPointer(key(index)) else detachOwned(current as IWinRTObject, persist = true)
            setHandle(index, bits and Long.MAX_VALUE)
            ownedComCount--
        }

        // A cleared external weak handle never becomes live again. Do not resolve
        // it a second time while retiring the COM reference of a completed GC.
        @RetainNativeEntry @kotlin.native.NoInline
        fun prepareDead(index: Int) = prepareReplacement(index, null)

        fun detachAllOwned() = forEachLive { index ->
            if (ownsComReference(handle(index))) prepareReplacement(index, value(index))
        }

        private fun detachOwned(target: IWinRTObject, persist: Boolean) {
            if (target is WinRTGeneratedDelegateReference) target.detachBindingFromIdentity(persist)
            else if (target is WinRTObjectBase<*> && target.embeddedPointerBits != 0L) target.detachFusedFromIdentity(persist)
            else if (target is FusedClosedCollectionOwner && target.pointerBits != 0L) target.detachFusedFromIdentity(persist)
            else target.nativeObject.detachEmbeddedFromIdentity(target, persist)
        }

        fun detachTarget(index: Int, target: IWinRTObject, persist: Boolean) {
            val bits = handle(index)
            if (!ownsComReference(bits)) return
            val weak = bits and Long.MAX_VALUE
            if (value(index) !== target) return
            detachOwned(target, persist)
            setHandle(index, weak)
            ownedComCount--
            if (!persist) retireEntry(this, index)
        }

        fun reader(index: Int, value: Any): RcwIdentityReference =
            promoteReader(index) { RcwIdentityReference(key(index), value) }

        // Each storage instance is either entirely closed projections or ordinary RCWs.
        fun closedReader(index: Int, value: IWinRTObject): ClosedInterfaceRcwLookup.Reader =
            promoteReader(index) {
                ClosedInterfaceRcwLookup.Reader(key(index), value, shapes!![index]!!)
            } as ClosedInterfaceRcwLookup.Reader

        private inline fun promoteReader(index: Int, create: () -> RcwIdentityReference): RcwIdentityReference {
            val page = writablePage(index)
            val offset = index and 63
            page[offset]?.let { return it }
            val reader = create()
            val bits = handle(index)
            page[offset] = reader
            setHandle(index, bits and Long.MIN_VALUE)
            disposeExternalRCRef(nativeAddressBits(bits and Long.MAX_VALUE))
            return reader
        }

        // An empty lane or a group that no key ever crossed ends all probes.
        // An erased lane there can be reused without leaving a tombstone.
        fun retire(index: Int): Boolean {
            if (shapes != null) {
                if (closedInterfaces!!.matches(key(index), shapes[index]!!)) closedInterfaces.clear()
                shapes[index] = null
            }
            val control = groups.atomicGet(index and 7.inv())
            val canErase = control ushr 56 == 0L || zeroByteBits(control) and SEVEN_LIVE_BITS != 0L
            setTag(index, if (canErase) 0L else 1L, control)
            replaceHandle(index, 0L)
            return canErase
        }

        // Replacing a live key never removes its tag, including the interval
        // in which its old weak handle is being retired.
        fun replaceHandle(index: Int, newHandle: Long) {
            val bits = handle(index)
            val page = readerPages?.get(index ushr 6)
            val reader = page?.get(index and 63)
            if (reader != null) {
                reader.retire()
                page[index and 63] = null
            }
            if (reader == null) disposeExternalRCRef(nativeAddressBits(bits))
            setHandle(index, newHandle)
        }
    }

    // An immediate invocation owns its target through the call. Publish only the active
    // key and its strong target here. A reader creates a persistent weak record on demand.
    // This keeps streams of unobserved calls out of the hash table and its GC sweeps.
    @Volatile private var activeCallCount = 0
    private val callKeys = LongArray(RCW_READER_SLOT_COUNT).toNativePinnable()
    private val activeCalls = arrayOfNulls<IWinRTObject>(RCW_READER_SLOT_COUNT)
    // A scoped activation drops its identity at the end of the call, but its
    // COM owner remains live until collection. A table size limit misses these.
    private var startupActivationsLeft = INITIAL_OWNERS_PER_SHARD

    private inline fun observeActive(key: Long, hash: Long) {
        if (activeCallCount == 0) return
        val slot = rcwReaderIndex(hash)
        if (key != 0L && callKeys.atomicGet(slot) == key) publishObservedCall(key, hash, slot)
    }

    @kotlin.native.NoInline
    private fun publishObservedCall(key: Long, hash: Long, slot: Int) {
        val value = checkNotNull(activeCalls[slot])
        val found = slots.locate(key, hash, inserting = true)
        val index = reserveInsertion(key, hash, found)
        if (!cleanupArmed) {
            scheduleCleanup()
            cleanupArmed = true
        }
        // Ordinary activations already have a persistent owner. Only delegates need to attach one.
        if (value is WinRTGeneratedDelegateReference) value.persistUnpublishedOwnership()
        val handle = createUnretainedExternalRCRef(value)
        storeEntry(index, key, hash, handle.toLong(), replacing = found >= 0)
        // An unlocked negative probe may use either representation during promotion.
        callKeys.publishWord(slot, 0L)
        activeCalls[slot] = null
        activeCallCount--
    }

    private fun clearActiveCalls() {
        for (slot in activeCalls.indices) {
            (activeCalls[slot] as? WinRTGeneratedDelegateReference)?.noteClearedInvocation()
            callKeys.publishWord(slot, 0L)
            activeCalls[slot] = null
        }
        activeCallCount = 0
    }

    fun tryPublishScoped(key: Long, hash: Long, value: IWinRTObject): Boolean = withLock {
        assistGcCleanup()
        val slot = rcwReaderIndex(hash)
        if (key == 0L || activeCalls[slot] != null) return@withLock false
        if (slots.mayContain(hash)) {
            val index = slots.locate(key, hash)
            if (index >= 0) {
                if (slots.value(index) != null) return@withLock false
                retireClearedLookup(index)
            }
        }
        activeCalls[slot] = value
        activeCallCount++
        callKeys.publishWord(slot, key)
        true
    }

    fun retireUnobserved(key: Long, hash: Long, value: Any, activation: Boolean): Boolean {
        val requestCollection = withLock {
            val slot = rcwReaderIndex(hash)
            if (callKeys.atomicGet(slot) != key || activeCalls[slot] !== value) return false
            callKeys.publishWord(slot, 0L)
            activeCalls[slot] = null
            activeCallCount--
            // Temporary delegates release directly. Count only abandoned activations
            // and stop checking after this shard's initial budget has been spent.
            if (!activation || startupActivationsLeft == 0) return true
            if (--startupActivationsLeft != 0) return true
            requestStartupCollectionLocked()
        }
        if (requestCollection) GC.schedule()
        return true
    }

    // This branch runs at most once per shard. Keep its GC registration out of ordinary retirements.
    @kotlin.native.NoInline
    private fun requestStartupCollectionLocked(): Boolean {
        if (!IdentityHeap.awaitingFirstCollection) return false
        if (!cleanupArmed) {
            scheduleCleanup()
            cleanupArmed = true
        }
        return IdentityHeap.requestInitialCollection(lockWord)
    }

    private var slots = Slots(16)
    // Readers can finish against an old snapshot during growth. Each new
    // snapshot is published only after it contains every pre-existing key.
    @kotlin.concurrent.Volatile
    private var lookupSlots = slots
    private val lastReadKeys = LongArray(RCW_READER_SLOT_COUNT)
    private var repeatedReadSlots = 0
    private var count = 0
    private var occupied = 0
    private var sweepGroupCursor = 0
    private var cleanupArmed = false
    private val cooperativeSweepRequest = atomic(NO_SWEEP_REQUEST)
    // Both the cleaner and assisting mutators advance this budget under the shard lock.
    private var remainingSweepGroups = 0
    @kotlin.concurrent.Volatile
    private var closed = false

    private val sizeLocked: Int get() = count + activeCalls.count { it != null }

    // Erased values often miss twice (direct address and canonical identity).
    // Check the active call and table fingerprint before loading a weak reader.
    // A pending GC sweep must still reach the locked path on a miss.
    private inline fun needsLookup(key: Long, hash: Long): Boolean =
        (activeCallCount != 0 && callKeys.atomicGet(rcwReaderIndex(hash)) == key) || lookupSlots.mayContain(hash) ||
            cooperativeSweepRequest.value != NO_SWEEP_REQUEST

    fun reference(key: Long, hash: Long): RcwIdentityReference? =
        if (needsLookup(key, hash)) withLiveEntry(key, hash) { index, value -> slots.reader(index, value) } else null

    // Fold the negative probe into the map's GC frame before Native lowering.
    inline fun readValue(key: Long, hash: Long, publication: RcwIdentityReaders): Any? =
        if (needsLookup(key, hash)) readPresentValue(key, hash, publication) else null

    @kotlin.native.NoInline
    private fun readPresentValue(key: Long, hash: Long, publication: RcwIdentityReaders): Any? =
        withLiveEntry(key, hash) { index, value ->
            // An event sender may be projected twice and never read again.
            // Keep those reads in the table before allocating a weak reader.
            val readerIndex = rcwReaderIndex(hash)
            val bit = 1 shl readerIndex
            if (lastReadKeys[readerIndex] != key) {
                lastReadKeys[readerIndex] = key
                repeatedReadSlots = repeatedReadSlots and bit.inv()
            } else if (repeatedReadSlots and bit == 0) {
                repeatedReadSlots = repeatedReadSlots or bit
            } else {
                publication.publish(hash, slots.reader(index, value))
            }
            value
        }

    private inline fun <T> withLiveEntry(key: Long, hash: Long, read: (Int, Any) -> T): T? {
        return withLock {
            assistGcCleanup()
            observeActive(key, hash)
            val index = slots.locate(key, hash)
            if (index < 0) return@withLock null
            val value = slots.value(index)
            if (value == null) {
                retireClearedLookup(index)
                null
            } else read(index, value)
        }
    }

    fun put(key: Long, hash: Long, value: Any): RcwIdentityReference = withLock {
        assistGcCleanup()
        observeActive(key, hash)
        val found = slots.locate(key, hash, inserting = true)
        // A confirmed alias already owns the right weak handle. Preserve any
        // published reader too. Replacing the target retires the previous entry.
        val current = if (found >= 0) slots.value(found) else null
        if (current === value) return@withLock slots.reader(found, value)
        val index = reserveInsertion(key, hash, found)
        if (found >= 0) slots.prepareReplacement(index, current)
        val page = slots.writablePage(index)
        val entry = RcwIdentityReference(key, value)
        storeEntry(index, key, hash, 0L, replacing = found >= 0)
        page[index and 63] = entry
        if (!cleanupArmed) {
            cleanupArmed = true
            scheduleCleanup()
        }
        entry
    }

    fun compareAndPublish(key: Long, hash: Long, expected: Any?, value: Any, publication: RcwIdentityReaders?): Any? = withLock {
        assistGcCleanup()
        observeActive(key, hash)
        val found = slots.locate(key, hash, inserting = true)
        val currentValue = if (found >= 0) slots.value(found) else null
        if (currentValue != null && currentValue !== expected) {
            publication?.publish(hash, slots.reader(found, currentValue))
            return@withLock currentValue
        }
        val index = reserveInsertion(key, hash, found)
        if (found >= 0) slots.prepareReplacement(index, currentValue)
        val page = if (publication != null) slots.writablePage(index) else null
        val entry = if (page != null) RcwIdentityReference(key, value) else null
        val handle = if (entry == null) createUnretainedExternalRCRef(value).toLong() else 0L
        storeEntry(index, key, hash, handle, replacing = found >= 0)
        if (page != null) page[index and 63] = entry
        publication?.publish(hash, entry)
        if (!cleanupArmed) {
            cleanupArmed = true
            scheduleCleanup()
        }
        null
    }

    // A negative fingerprint check needs no lock. Positive probes always
    // recheck the address and both mapping keys under the storage lock.
    fun readClosed(key: Long, shape: ClosedProjectionShape, hotOnly: Boolean): IWinRTObject? {
        val hash = closedRcwHash(key, shape)
        if (!lookupSlots.mayContain(hash) && cooperativeSweepRequest.value == NO_SWEEP_REQUEST) return null
        return withLock {
            assistGcCleanup()
            val lookup = checkNotNull(closedInterfaces)
            if (hotOnly && !lookup.matches(key, shape)) return@withLock null
            val index = slots.locate(key, hash, shape = shape)
            if (index < 0) return@withLock null
            val value = slots.value(index) as IWinRTObject?
            if (value == null) retireClearedLookup(index)
            else if (hotOnly && lookup.observed) lookup.remember(key, shape, slots.closedReader(index, value))
            else lookup.observe(key, shape)
            value
        }
    }

    fun publishClosed(key: Long, shape: ClosedProjectionShape, candidate: IWinRTObject, replace: Boolean): IWinRTObject? {
        val requestCollection = withLock {
            assistGcCleanup()
            val lookup = checkNotNull(closedInterfaces)
            val hash = closedRcwHash(key, shape)
            val found = slots.locate(key, hash, inserting = true, shape = shape)
            if (found >= 0) {
                val current = slots.value(found) as IWinRTObject?
                if (current != null && (!replace || current === candidate)) {
                    lookup.observe(key, shape)
                    return current
                }
                slots.prepareReplacement(found, current)
            }
            val index = reserveInsertion(key, hash, found, shape)
            val handle = createUnretainedExternalRCRef(candidate).toLong()
            slots.setShape(index, shape)
            storeEntry(index, key, hash, handle, replacing = found >= 0)
            lookup.remember(key, shape)
            if (!cleanupArmed) {
                cleanupArmed = true
                scheduleCleanup()
            }
            // Before the first heap measurement, small wrappers can accumulate
            // thousands of external weak nodes and COM objects. Only signal new
            // identities during startup. Leave later cycles to the tuned heap.
            count == INITIAL_CLOSED_IDENTITIES && found < 0 && IdentityHeap.requestInitialCollection(lockWord)
        }
        if (requestCollection) GC.schedule()
        return null
    }

    fun removeClosed(key: Long, shape: ClosedProjectionShape, expected: IWinRTObject) {
        withLock {
            val index = slots.locate(key, closedRcwHash(key, shape), shape = shape)
            if (index >= 0 && slots.value(index) === expected) {
                slots.prepareReplacement(index, expected)
                retireEntry(slots, index)
            }
        }
    }

    fun clearClosed() = withLock { reset() }

    val closedSize: Int get() = withLock { count }
    val capacity: Int get() = lookupSlots.size

    @RetainNativeEntry @kotlin.native.NoInline
    fun tryPublishOwnedFused(key: Long, hash: Long, target: WinRTObjectBase<*>): Boolean =
        publishOwned(key, hash, target, null) { target.transferFusedToIdentity() }

    @RetainNativeEntry @kotlin.native.NoInline
    fun tryPublishOwnedDelegate(key: Long, hash: Long, target: WinRTGeneratedDelegateReference): Boolean =
        publishOwned(key, hash, target, null) {
            target.transferBindingToIdentity()
            true
        }

    fun tryPublishOwned(
        key: Long, hash: Long, target: IWinRTObject, reference: ComObjectReference?, shape: ClosedProjectionShape? = null,
    ): Boolean = publishOwned(key, hash, target, shape) {
        if (target is WinRTGeneratedDelegateReference) {
            target.transferBindingToIdentity()
            true
        } else reference?.transferEmbeddedToIdentity(target) ?: (target as FusedClosedCollectionOwner).transferFusedToIdentity()
    }

    private inline fun publishOwned(
        key: Long, hash: Long, target: IWinRTObject, shape: ClosedProjectionShape?, transfer: () -> Boolean,
    ): Boolean {
        val requestCollection = withLock {
            val location = reserveOwnedLocked(key, hash, shape)
            if (location == 0) return false
            val replacing = location > 0
            val index = if (replacing) location - 1 else location.inv()
            val handle = createUnretainedExternalRCRef(target)
            if (!transfer()) return abortOwnedTransfer(handle)
            storeEntry(index, key, hash, handle.toLong() or Long.MIN_VALUE, replacing = replacing)
            if (shape != null) {
                slots.setShape(index, shape)
                closedInterfaces!!.remember(key, shape)
            }
            ownedComCount++
            ownedComCount >= nextOwnershipCollection && requestOwnershipCollectionLocked()
        }
        if (requestCollection) scheduleGcCollection()
        return true
    }

    // Zero rejects a live duplicate. Positive locations replace a dead entry
    // (index + 1), negative locations encode a free lane as in Slots.locate.
    private inline fun reserveOwnedLocked(key: Long, hash: Long, shape: ClosedProjectionShape?): Int {
        assistGcCleanup()
        if (shape == null) observeActive(key, hash)
        val found = slots.locate(key, hash, inserting = true, shape = shape)
        val replacing = found >= 0
        if (replacing && slots.value(found) != null) return 0
        val index = reserveInsertion(key, hash, found, shape)
        if (!cleanupArmed) armCleanupLocked()
        if (replacing) slots.prepareDead(index)
        return if (replacing) index + 1 else index.inv()
    }

    @RetainNativeEntry @kotlin.native.NoInline
    private fun armCleanupLocked() {
        scheduleCleanup()
        cleanupArmed = true
    }

    @RetainNativeEntry @kotlin.native.NoInline
    private fun abortOwnedTransfer(handle: NativePtr): Boolean {
        disposeExternalRCRef(handle)
        return false
    }

    @RetainNativeEntry @kotlin.native.NoInline
    private fun requestOwnershipCollectionLocked(): Boolean {
        budgetOwnershipGrowth()
        // Claim while cleanup is armed and before a clear can empty this shard.
        return useTableOwnedDelegateResults && collectionRequestedBy.compareAndSet(0L, lockWord)
    }

    @RetainNativeEntry @kotlin.native.NoInline
    private fun scheduleGcCollection() = GC.schedule()

    fun detachIdentityOwnership(
        key: Long, hash: Long, target: IWinRTObject, persist: Boolean, shape: ClosedProjectionShape? = null,
    ) = withLock {
        val index = slots.locate(key, hash, shape = shape)
        if (index >= 0) slots.detachTarget(index, target, persist)
    }

    fun removeIfSame(key: Long, hash: Long, expected: Any): Boolean = withLock {
        observeActive(key, hash)
        val index = slots.locate(key, hash)
        if (index < 0) return@withLock false
        if (slots.value(index) !== expected) return@withLock false
        slots.prepareReplacement(index, expected)
        retireEntry(slots, index)
        true
    }

    fun remove(key: Long, hash: Long): Any? = withLock {
        observeActive(key, hash)
        val index = slots.locate(key, hash)
        if (index < 0) return@withLock null
        val value = slots.value(index)
        slots.prepareReplacement(index, value)
        retireEntry(slots, index)
        value
    }

    companion object {
        // A global clear and size snapshot take the four locks in the same order.
        // Every ordinary operation owns only the one lock selected by its COM identity.
        private inline fun <T> withAllLocks(stores: Array<NativeRcwIdentityStorage>, action: () -> T): T {
            var acquired = 0
            try {
                while (acquired < stores.size) {
                    stores[acquired].enter()
                    acquired++
                }
                return action()
            } finally {
                while (acquired > 0) stores[--acquired].exit()
            }
        }

        fun totalSize(stores: Array<NativeRcwIdentityStorage>): Int = withAllLocks(stores) {
            stores.sumOf { it.sizeLocked }
        }

        fun clearAll(stores: Array<NativeRcwIdentityStorage>) {
            val batches = arrayOfNulls<FinalizerReleaseBatch>(stores.size)
            try {
                withAllLocks(stores) {
                    try {
                        for (store in stores) {
                            store.clearActiveCalls()
                            store.reset()
                        }
                    } finally {
                        // No final Release may reenter a different shard while it is locked.
                        for (i in stores.indices) {
                            batches[i] = stores[i].retiredPointers
                            stores[i].retiredPointers = null
                        }
                    }
                }
            } finally {
                for (i in stores.indices) batches[i]?.let { stores[i].releaseRetiredPointers(it) }
            }
        }
    }

    fun close() {
        acknowledgeCollection()
        // GC.collect may wait for cleaners while a mutator holds this lock.
        // Retain storage for a later cleanup attempt instead of blocking it.
        if (!tryEnter()) {
            createCleaner(this) { it.close() }
            return
        }
        try {
            closed = true
            clearActiveCalls()
            cooperativeSweepRequest.value = NO_SWEEP_REQUEST
            remainingSweepGroups = 0
            // The storage owner is being collected; do not allocate replacement
            // arrays from its cleaner just to discard the old empty table.
            retireAllSlots()
            count = 0
        } finally {
            exit()
        }
    }

    // Lookups normally find a live target or an absent key. Keep disposal out of
    // their generated callers; the GC sweep already operates on cleared lanes.
    @kotlin.native.NoInline
    private fun retireClearedLookup(index: Int) {
        slots.prepareDead(index)
        retireEntry(slots, index)
    }

    private fun retireEntry(table: Slots, index: Int) {
        if (table.retire(index)) occupied--
        count--
    }

    // With the shard locked, a negative location identifies a free lane. Rebuilding
    // can move that lane, but cannot introduce the missing key.
    private fun reserveInsertion(key: Long, hash: Long, found: Int, shape: ClosedProjectionShape? = null): Int {
        if (found >= 0) return found
        val index = found.inv()
        if ((occupied + 1) * 4 < slots.size * 3 || !slots.unused(index)) return index
        return reserveInsertionGrow(key, hash, shape)
    }

    @RetainNativeEntry @kotlin.native.NoInline
    private fun reserveInsertionGrow(key: Long, hash: Long, shape: ClosedProjectionShape?): Int {
        rebuild(if (count * 2 < slots.size) slots.size else slots.size * 2)
        return slots.locate(key, hash, inserting = true, shape = shape).inv()
    }

    private fun storeEntry(index: Int, key: Long, hash: Long, handle: Long, replacing: Boolean) {
        if (replacing) {
            slots.replaceHandle(index, handle)
        } else {
            count++
            slots.install(index, key, hash, handle)
        }
    }

    @RetainNativeEntry @kotlin.native.NoInline
    private fun rebuild(capacity: Int) {
        // ComWrappers leaves weak identity reclamation to the GC. A Native weak
        // read during concurrent marking can mark its target alive: resolving
        // every target on growth can repeatedly retain otherwise dead RCWs and
        // their finalizer roots. Rehash only the records; post-GC cleanup (with
        // bounded mutator assistance when needed) retires cleared targets.
        val old = slots
        // Build in a local table. A failed page allocation cannot invalidate
        // the old table or transfer ownership of only part of its weak handles.
        val next = Slots(capacity)
        next.copyLiveFrom(old)
        slots = next
        lookupSlots = next
        occupied = count
        sweepGroupCursor = 0
        if (remainingSweepGroups != 0) remainingSweepGroups = next.groupCount
    }

    private fun retireAllSlots() {
        // The last GC retirement already disposed every handle and its reader.
        if (count == 0) return
        slots.detachAllOwned()
        slots.forEachLive { slots.retire(it) }
    }

    private fun reset() {
        val next = Slots(16)
        retireAllSlots()
        slots = next
        lookupSlots = next
        lastReadKeys.fill(0L)
        repeatedReadSlots = 0
        nextOwnershipCollection = ownershipBudget
        count = 0
        occupied = 0
        sweepGroupCursor = 0
        cooperativeSweepRequest.value = NO_SWEEP_REQUEST
        remainingSweepGroups = 0
    }

    private class CleanupAction(storage: NativeRcwIdentityStorage) : NativePostGcAction() {
        private val target = WeakReference(storage)

        override fun afterCollection() {
            target.get()?.collectDeadEntries(this)
        }
    }

    @RetainNativeEntry @kotlin.native.NoInline
    private fun scheduleCleanup(action: CleanupAction? = null) {
        if (closed) return
        (action ?: CleanupAction(this)).schedule()
    }

    private fun acknowledgeCollection() {
        if (collectionRequestedBy.value == lockWord) collectionRequestedBy.compareAndSet(lockWord, 0L)
    }

    // A short publication often overlaps one attempt. Keep retries bounded:
    // the collector cannot wait for a caller that may itself be waiting for GC.
    private fun tryEnterForSweep(): Boolean {
        repeat(3) { if (tryEnter()) return true }
        return false
    }

    private fun collectDeadEntries(action: CleanupAction) {
        // A contended shard can defer its sweep. The callback itself already
        // proves a collection took place, so future growth can request another.
        acknowledgeCollection()
        IdentityHeap.awaitingFirstCollection = false
        if (closed) return
        // GC.collect() can wait for cleaners while a mutator owns the map lock.
        // Never wait for that lock. Keep the cursor across attempts, and scan the
        // table itself instead of retaining another queue of replaced entries.
        var firstChunk = true
        while (true) {
            if (!tryEnterForSweep()) {
                cooperativeSweepRequest.value = if (firstChunk) START_SWEEP else RESUME_SWEEP
                scheduleCleanup(action)
                return
            }
            try {
                if (closed) return
                if (firstChunk) {
                    if (slots.sparseSurvivors != 0 && count > slots.sparseSurvivors) slots.sparseSurvivors = 0
                    remainingSweepGroups = slots.groupCount
                    cooperativeSweepRequest.value = NO_SWEEP_REQUEST
                    firstChunk = false
                }
                if (advanceSweep(16)) {
                    if (count == 0) {
                        reset()
                        // A publisher may have claimed after this callback began.
                        acknowledgeCollection()
                        cleanupArmed = false
                    } else {
                        budgetOwnershipGrowth()
                        scheduleCleanup(action)
                        // Active bursts can leave few survivors after every GC. Shrink only
                        // if the previous sparse table was still quiet at the next sweep.
                        // Migrate handles, leaving room for another ownership budget.
                        val budget = if (closedInterfaces == null) INITIAL_OWNERS_PER_SHARD else INITIAL_CLOSED_IDENTITIES
                        val minimum = 2 * budget
                        if (slots.size > minimum && count <= slots.size / 16) {
                            if (count <= slots.sparseSurvivors) rebuild(maxOf(minimum, slots.size / 4))
                            else slots.sparseSurvivors = count
                        }
                    }
                    return
                }
            } finally {
                exit()
            }
        }
    }

    // The caller owns the storage lock. Ordinary traffic does no unrelated weak
    // reads unless a completed collection could not finish its cleanup.
    private inline fun assistGcCleanup() {
        val request = cooperativeSweepRequest.value
        if (request != NO_SWEEP_REQUEST) assistRequestedSweep(request)
    }

    // Keep the sweep's managed references and GC frame off idle lookups and publications.
    @RetainNativeEntry @kotlin.native.NoInline
    private fun assistRequestedSweep(request: Int) {
        if (request == START_SWEEP) {
            remainingSweepGroups = slots.groupCount
            cooperativeSweepRequest.value = RESUME_SWEEP
        }
        if (advanceSweep(2)) {
            // A newer GC may have requested a fresh scan while this chunk held the lock.
            cooperativeSweepRequest.compareAndSet(RESUME_SWEEP, NO_SWEEP_REQUEST)
            budgetOwnershipGrowth()
        }
    }

    private fun advanceSweep(limit: Int): Boolean {
        remainingSweepGroups -= sweepGroups(minOf(remainingSweepGroups, limit))
        if (count == 0) remainingSweepGroups = 0
        return remainingSweepGroups == 0
    }

    private fun sweepGroups(limit: Int): Int {
        val table = slots
        val batch = minOf(limit, table.groupCount)
        repeat(batch) {
            val group = sweepGroupCursor
            var cleared = table.clearedLanes(group)
            while (cleared != 0L) {
                val index = group * 8 + (cleared.countTrailingZeroBits() ushr 3)
                table.prepareDead(index)
                retireEntry(table, index)
                cleared = cleared and (cleared - 1)
            }
            sweepGroupCursor = (group + 1) and (table.groupCount - 1)
        }
        return batch
    }


}

internal actual open class RcwIdentityReference(actual val key: Long, value: Any) {
    // The shard supplies a live target before publishing the reader. Only retirement
    // writes the slot afterwards, so an earlier read cannot republish a stale target.
    @Volatile
    internal var weakTarget: WeakReferenceImpl? = getWeakReferenceImpl(value)
        private set

    actual fun get(): Any? = weakTarget?.get()

    internal fun retire() {
        weakTarget = null
        bumpRcwInvalidationEpoch()
    }
}

@Suppress("NOTHING_TO_INLINE")
internal actual inline fun RcwIdentityReference.getHotValue(): Any? = weakTarget?.get()

@Suppress("NOTHING_TO_INLINE")
internal actual inline fun RcwIdentityReference.getHotValueWithPrevious(previous: Any?): Any? {
    // An entry has a single weak target for its entire lifetime. Retirement clears this slot.
    val weak = weakTarget ?: return null
    return previous ?: weak.get()
}
