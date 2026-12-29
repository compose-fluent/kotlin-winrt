package io.github.composefluent.winrt.runtime

// Callers synchronize access. Keep the key paths specialized to avoid boxing.
private fun maxSize(capacity: Int) = capacity - (capacity ushr 2)

private fun tableCapacity(entries: Int): Int {
    require(entries in 0..maxSize(1 shl 30))
    var capacity = 4
    while (entries > maxSize(capacity)) capacity *= 2
    return capacity
}

private fun home(key: Long, mask: Int): Int {
    val mixed = (key xor (key ushr 32)) * -7046029254386353131L
    return (mixed ushr 32).toInt() and mask
}

private fun home(key: Int, mask: Int): Int {
    val mixed = key * -1640531527
    return (mixed xor (mixed ushr 16)) and mask
}

// Move an entry only if its cyclic probe path crosses the hole. The caller
// clears the final slot, leaving every remaining entry reachable from home.
private inline fun closeGap(
    start: Int,
    mask: Int,
    occupied: (Int) -> Boolean,
    homeAt: (Int) -> Int,
    move: (Int, Int) -> Unit,
): Int {
    var hole = start
    var probe = (hole + 1) and mask
    while (occupied(probe)) {
        val home = homeAt(probe)
        if (((hole - home) and mask) < ((probe - home) and mask)) {
            move(probe, hole)
            hole = probe
        }
        probe = (probe + 1) and mask
    }
    return hole
}

@Suppress("UNCHECKED_CAST")
internal class PrimitiveLongObjectMap<V : Any>(initialCapacity: Int = 8) {
    private var keys = LongArray(tableCapacity(initialCapacity))
    private var values = arrayOfNulls<Any?>(keys.size)

    val capacity: Int get() = keys.size
    var size: Int = 0
        private set

    fun isEmpty(): Boolean = size == 0

    private fun slotFor(key: Long): Int {
        val mask = capacity - 1
        var slot = home(key, mask)
        while (values[slot] != null && keys[slot] != key) slot = (slot + 1) and mask
        return slot
    }

    operator fun get(key: Long): V? = values[slotFor(key)] as V?

    operator fun set(key: Long, value: V) {
        put(key, value)
    }

    fun put(key: Long, value: V): V? {
        var slot = slotFor(key)
        val previous = values[slot]
        if (previous == null) {
            if (size == maxSize(capacity)) {
                grow()
                slot = slotFor(key)
            }
            keys[slot] = key
            size++
        }
        values[slot] = value
        return previous as V?
    }

    private fun grow() {
        val oldKeys = keys
        val oldValues = values
        val newCapacity = tableCapacity(maxSize(capacity) + 1)
        val newKeys = LongArray(newCapacity)
        val newValues = arrayOfNulls<Any?>(newCapacity)
        val mask = newCapacity - 1
        for (i in oldKeys.indices) {
            val key = oldKeys[i]
            if (oldValues[i] == null) continue
            var slot = home(key, mask)
            while (newValues[slot] != null) slot = (slot + 1) and mask
            newKeys[slot] = key
            newValues[slot] = oldValues[i]
        }
        keys = newKeys
        values = newValues
    }

    fun remove(key: Long): V? {
        val slot = slotFor(key)
        val previous = values[slot] ?: return null
        val mask = capacity - 1
        val hole = closeGap(slot, mask, { values[it] != null }, { home(keys[it], mask) }) { from, to ->
            keys[to] = keys[from]
            values[to] = values[from]
        }
        values[hole] = null
        size--
        return previous as V
    }

    fun clear() {
        values.fill(null)
        size = 0
    }

    inline fun forEachValue(action: (V) -> Unit) {
        for (value in values) if (value != null) action(value as V)
    }
}

@Suppress("UNCHECKED_CAST")
internal class PrimitiveIntObjectMap<V : Any>(initialCapacity: Int = 8) {
    private var keys = IntArray(tableCapacity(initialCapacity))
    private var values = arrayOfNulls<Any?>(keys.size)

    val capacity: Int get() = keys.size
    var size: Int = 0
        private set

    fun isEmpty(): Boolean = size == 0

    private fun slotFor(key: Int): Int {
        val mask = capacity - 1
        var slot = home(key, mask)
        while (values[slot] != null && keys[slot] != key) slot = (slot + 1) and mask
        return slot
    }

    operator fun get(key: Int): V? = values[slotFor(key)] as V?

    operator fun set(key: Int, value: V) {
        put(key, value)
    }

    fun put(key: Int, value: V): V? {
        var slot = slotFor(key)
        val previous = values[slot]
        if (previous == null) {
            if (size == maxSize(capacity)) {
                grow()
                slot = slotFor(key)
            }
            keys[slot] = key
            size++
        }
        values[slot] = value
        return previous as V?
    }

    private fun grow() {
        val oldKeys = keys
        val oldValues = values
        val newCapacity = tableCapacity(maxSize(capacity) + 1)
        val newKeys = IntArray(newCapacity)
        val newValues = arrayOfNulls<Any?>(newCapacity)
        val mask = newCapacity - 1
        for (i in oldKeys.indices) {
            val key = oldKeys[i]
            if (oldValues[i] == null) continue
            var slot = home(key, mask)
            while (newValues[slot] != null) slot = (slot + 1) and mask
            newKeys[slot] = key
            newValues[slot] = oldValues[i]
        }
        keys = newKeys
        values = newValues
    }

    fun remove(key: Int): V? {
        val slot = slotFor(key)
        val previous = values[slot] ?: return null
        val mask = capacity - 1
        val hole = closeGap(slot, mask, { values[it] != null }, { home(keys[it], mask) }) { from, to ->
            keys[to] = keys[from]
            values[to] = values[from]
        }
        values[hole] = null
        size--
        return previous as V
    }

    fun clear() {
        values.fill(null)
        size = 0
    }

    inline fun forEachValue(action: (V) -> Unit) {
        for (value in values) if (value != null) action(value as V)
    }
}

internal class PrimitiveLongLongMap(initialCapacity: Int = 8) {
    private var keys = LongArray(tableCapacity(initialCapacity))
    private var values = LongArray(keys.size)
    private var hasZeroKey = false
    private var zeroValue = 0L

    val capacity: Int get() = keys.size
    var size: Int = 0
        private set

    fun isEmpty(): Boolean = size == 0

    private fun slotFor(key: Long): Int {
        val mask = capacity - 1
        var slot = home(key, mask)
        while (keys[slot] != 0L && keys[slot] != key) slot = (slot + 1) and mask
        return slot
    }

    fun getOrDefault(key: Long, defaultValue: Long): Long {
        if (key == 0L) return if (hasZeroKey) zeroValue else defaultValue
        val slot = slotFor(key)
        return if (keys[slot] == 0L) defaultValue else values[slot]
    }

    operator fun set(key: Long, value: Long) {
        if (key == 0L) {
            if (!hasZeroKey) size++
            hasZeroKey = true
            zeroValue = value
            return
        }
        var slot = slotFor(key)
        if (keys[slot] == 0L) {
            if (size - (if (hasZeroKey) 1 else 0) == maxSize(capacity)) {
                grow()
                slot = slotFor(key)
            }
            keys[slot] = key
            size++
        }
        values[slot] = value
    }

    private fun grow() {
        val oldKeys = keys
        val oldValues = values
        val newCapacity = tableCapacity(maxSize(capacity) + 1)
        val newKeys = LongArray(newCapacity)
        val newValues = LongArray(newCapacity)
        val mask = newCapacity - 1
        for (i in oldKeys.indices) {
            val key = oldKeys[i]
            if (key == 0L) continue
            var slot = home(key, mask)
            while (newKeys[slot] != 0L) slot = (slot + 1) and mask
            newKeys[slot] = key
            newValues[slot] = oldValues[i]
        }
        keys = newKeys
        values = newValues
    }

    fun remove(key: Long) {
        if (key == 0L) {
            if (hasZeroKey) size--
            hasZeroKey = false
            return
        }
        val slot = slotFor(key)
        if (keys[slot] == 0L) return
        val mask = capacity - 1
        val hole = closeGap(slot, mask, { keys[it] != 0L }, { home(keys[it], mask) }) { from, to ->
            keys[to] = keys[from]
            values[to] = values[from]
        }
        keys[hole] = 0L
        size--
    }

    fun clear() {
        keys.fill(0L)
        hasZeroKey = false
        size = 0
    }
}
