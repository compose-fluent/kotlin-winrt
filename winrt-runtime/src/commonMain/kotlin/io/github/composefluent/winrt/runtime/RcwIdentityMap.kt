@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicArray

internal expect val supportsConditionalRcwPublication: Boolean
internal expect val useTableOwnedDelegateResults: Boolean
internal expect val preferOwnedDelegateInsertion: Boolean

internal const val RCW_READER_INDEX_BITS = 4
internal const val RCW_READER_SLOT_COUNT = 1 shl RCW_READER_INDEX_BITS
internal const val RCW_SHARD_COUNT = 4

internal fun rcwIdentityHash(key: Long): Long = (key xor (key ushr 32)) * -7046029254386353131L
internal fun rcwReaderIndex(hash: Long): Int = (hash ushr (Long.SIZE_BITS - RCW_READER_INDEX_BITS)).toInt()

// Bits 24 and 25 do not select a Native table group, fingerprint or preferred lane.
internal fun rcwStorageIndex(hash: Long): Int = ((hash ushr 24) and (RCW_SHARD_COUNT - 1).toLong()).toInt()

internal class RcwIdentityReaders {
    // A Native shard admits a reader after observing reuse in its own slot.
    // Keep those slots distinct when publishing readers outside the shard lock.
    private val slots = AtomicArray(
        arrayOfNulls<RcwIdentityReference>(if (supportsConditionalRcwPublication) RCW_SHARD_COUNT * RCW_READER_SLOT_COUNT else 1),
    )

    @Suppress("NOTHING_TO_INLINE")
    private inline fun index(hash: Long): Int =
        if (supportsConditionalRcwPublication) rcwStorageIndex(hash) * RCW_READER_SLOT_COUNT + rcwReaderIndex(hash) else 0

    @Suppress("NOTHING_TO_INLINE")
    inline fun get(key: Long): RcwIdentityReference? {
        val reader = slots.loadAt(index(rcwIdentityHash(key)))
        return if (reader != null && reader.key == key) reader else null
    }

    fun publish(hash: Long, reader: RcwIdentityReference?) = slots.storeAt(index(hash), reader)

    fun remove(key: Long) {
        val index = index(rcwIdentityHash(key))
        while (true) {
            val reader = slots.loadAt(index) ?: return
            if (reader.key != key || slots.compareAndSetAt(index, reader, null)) return
        }
    }

    fun clear() {
        for (i in 0 until slots.size) slots.storeAt(i, null)
    }
}

// CsWinRT 3 WindowsRuntimeComWrappers delegates pointer-to-weak-RCW identity to
// CLR ComWrappers. Keep that storage platform-owned: Native must not box pointer
// keys or maintain a second queue entry for every identity publication.
internal expect class RcwIdentityMap() {
    fun reference(key: Long): RcwIdentityReference?
    // Full lookup may reuse a weak reader. Callers that already probed it
    // can read the table directly and still contribute to reader publication.
    fun lookupValue(key: Long, publication: RcwIdentityReaders): Any?
    fun readValue(key: Long, publication: RcwIdentityReaders): Any?
    fun put(key: Long, value: Any): RcwIdentityReference
    // Null means candidate was published; otherwise returns the intervening live target.
    fun compareAndPublish(key: Long, expected: Any?, value: Any, publication: RcwIdentityReaders?): Any?
    // A caller can keep a generated wrapper visible through a single protected call.
    // On an ordinary read it becomes a normal weak entry. False selects regular publication.
    fun tryPublishScoped(key: Long, value: IWinRTObject): Boolean
    // Only abandoned activations contribute to the Native startup collection.
    fun retireUnobserved(key: Long, value: Any, activation: Boolean): Boolean
    fun tryPublishOwnedAgileObject(key: Long, target: IWinRTObject): Boolean
    fun detachEmbeddedIdentityOwnership(key: Long, target: IWinRTObject, persist: Boolean)
    fun tryPublishOwnedDelegate(key: Long, target: WinRTGeneratedDelegateReference): Boolean
    fun detachIdentityOwnership(key: Long, target: WinRTGeneratedDelegateReference, persist: Boolean)
    fun removeIfSame(key: Long, expected: Any): Boolean
    fun remove(key: Long): Any?
    fun clear()
}

internal expect class RcwIdentityReference {
    val key: Long
    fun get(): Any?
}

internal expect inline fun RcwIdentityReference.getHotValue(): Any?
internal expect inline fun RcwIdentityReference.getHotValueWithPrevious(previous: Any?): Any?

// The key is the full (COM address, closed mapping) pair. A null publish
// result means the candidate won. Validation and COM calls stay in the caller.
internal expect class ClosedInterfaceRcwIdentityCache() {
    fun tryPublishOwned(pointerKey: Long, shape: ClosedProjectionShape, target: IWinRTObject): Boolean
    fun detachOwned(pointerKey: Long, shape: ClosedProjectionShape, target: IWinRTObject, persist: Boolean)
    fun getHot(pointerKey: Long, shape: ClosedProjectionShape): IWinRTObject?
    operator fun get(pointerKey: Long, shape: ClosedProjectionShape): IWinRTObject?
    fun readEntry(pointerKey: Long, shape: ClosedProjectionShape): IWinRTObject?
    fun publishIfAbsent(pointerKey: Long, shape: ClosedProjectionShape, candidate: IWinRTObject): IWinRTObject?
    operator fun set(pointerKey: Long, shape: ClosedProjectionShape, value: IWinRTObject)
    fun removeIfSame(pointerKey: Long, shape: ClosedProjectionShape, expected: IWinRTObject)
    fun clear()
}
