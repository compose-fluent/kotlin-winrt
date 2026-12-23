@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package io.github.composefluent.winrt.runtime

import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.atomics.AtomicReference

internal actual const val supportsConditionalRcwPublication: Boolean = false
internal actual const val useTableOwnedDelegateResults: Boolean = false

internal actual class RcwIdentityMap actual constructor() {
    private val queue = ReferenceQueue<Any>()
    private val entries = ConcurrentHashMap<Long, RcwIdentityReference>()

    actual fun reference(key: Long): RcwIdentityReference? = readEntry(key) { entry, _ -> entry }

    actual fun lookupValue(key: Long, publication: RcwIdentityReaders): Any? =
        publication.get(key)?.getHotValue() ?: readValue(key, publication)

    actual fun readValue(key: Long, publication: RcwIdentityReaders): Any? =
        readEntry(key) { entry, value ->
            publication.publish(rcwIdentityHash(key), entry)
            value
        }

    private inline fun <T : Any> readEntry(key: Long, live: (RcwIdentityReference, Any) -> T): T? {
        val entry = entries[key] ?: return null
        val value = entry.get()
        if (value == null) {
            entries.remove(key, entry)
            return null
        }
        return live(entry, value)
    }

    actual fun put(key: Long, value: Any): RcwIdentityReference {
        drain()
        val current = entries[key]
        if (current != null && current.get() === value) return current
        return RcwIdentityReference(key, value, queue).also { entries[key] = it }
    }

    actual fun compareAndPublish(key: Long, expected: Any?, value: Any, publication: RcwIdentityReaders?): Any? {
        drain()
        var proposed: RcwIdentityReference? = null
        while (true) {
            val current = entries[key]
            val target = current?.get()
            if (target != null && target !== expected) {
                publication?.publish(rcwIdentityHash(key), current)
                return target
            }
            val replacement = proposed ?: RcwIdentityReference(key, value, queue).also { proposed = it }
            val stored = if (current == null) entries.putIfAbsent(key, replacement) == null
                else entries.replace(key, current, replacement)
            if (stored) {
                publication?.publish(rcwIdentityHash(key), replacement)
                return null
            }
        }
    }

    // The JVM uses its regular ReferenceQueue for all publications.
    actual fun tryPublishScoped(key: Long, value: IWinRTObject): Boolean = false
    actual fun retireUnobserved(key: Long, value: Any, activation: Boolean): Boolean = false

    actual fun tryPublishOwnedDelegate(key: Long, target: WinRTGeneratedDelegateReference): Boolean = false
    actual fun detachIdentityOwnership(key: Long, target: WinRTGeneratedDelegateReference, persist: Boolean) = Unit
    actual fun removeIfSame(key: Long, expected: Any): Boolean {
        drain()
        val current = entries[key] ?: return false
        return current.get() === expected && entries.remove(key, current)
    }

    actual fun remove(key: Long): Any? {
        drain()
        return entries.remove(key)?.get()
    }

    actual fun clear() {
        entries.clear()
        while (queue.poll() != null) { }
    }

    private fun drain() {
        while (true) {
            val entry = queue.poll() as? RcwIdentityReference ?: return
            entries.remove(entry.key, entry)
        }
    }
}

internal actual class RcwIdentityReference(
    actual val key: Long,
    value: Any,
    queue: ReferenceQueue<Any>,
) : WeakReference<Any>(value, queue) {
    actual override fun get(): Any? = super.get()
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
internal actual inline fun RcwIdentityReference.getHotValueWithPrevious(previous: Any?): Any? = getHotValue()
