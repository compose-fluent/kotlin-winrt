@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_matching_type_name_result
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.get
import kotlinx.cinterop.rawValue
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicArray
import kotlin.native.internal.GCUnsafeCall
import kotlin.native.internal.NativePtr
import kotlin.reflect.KClass
import platform.posix.memcmp

// Like the native runtime-class-name cache, compare up to 256 UTF-16 code
// units locally. Longer comparisons use cinterop so GC can suspend the thread.
private const val maxLeafNameLength = 256

@GCUnsafeCall("memcmp")
private external fun compareNameBytes(left: NativePtr, right: NativePtr, byteCount: ULong): Int

/** Both key representations probe the same entries. A borrowed HSTRING never escapes its call. */
internal actual class TypeNameLookupCache actual constructor(private val resolve: (String) -> KClass<*>?) {
    private class Entry(val hash: Int, val name: String, val type: KClass<*>?) {
        val blank = name.isBlank()
        val characters: ULong
            get() = if (blank || name.length > maxLeafNameLength) 0uL else name.nativeAddressOf(0).rawValue.toLong().toULong()
    }

    private val lock = PlatformLock()
    @Volatile private var entries = AtomicArray(arrayOfNulls<Entry>(16))
    // Hints index the captured table. A stale or racing hint must still match the entire name.
    @Volatile private var recentIndices = -1L
    private var size = 0
    private var revision = 0L

    actual fun get(name: String): KClass<*>? {
        val hash = spread(name.hashCode())
        probe(entries, hash) { entry, _ -> if (entry.name == name) return entry.type }
        while (true) {
            val started = lock.withLock {
                probe(entries, hash) { entry, _ -> if (entry.name == name) return entry.type }
                revision
            }
            // Registration retires this table while holding the mapping lock. Resolve
            // outside the cache lock and retry if the mapping changed in the meantime.
            val type = resolve(name)
            lock.withLock {
                if (started == revision) return store(hash, name, type)
            }
        }
    }

    fun readOwnedTypeName(instance: RawComPtr, slot: Int): KClass<*>? {
        val table = entries
        val indices = recentIndices
        val first = hint(table, indices.toInt())
        val second = hint(table, (indices ushr 32).toInt())
        val result = kotlin_winrt_matching_type_name_result(
            instance.value.toULong(), slot.toUInt(),
            first?.characters ?: 0uL, (first?.name?.length ?: 0).toUInt(),
            second?.characters ?: 0uL, (second?.name?.length ?: 0).toUInt(),
        )
        winRTKeepAlive(table)
        val name = RawAddress(result.getLongAt(0))
        if (PlatformAbi.isNull(name)) {
            WinRTPlatformApi.checkSucceededRaw(result.getIntAt(2))
            val matched = when (result.getIntAt(3)) {
                1 -> first
                2 -> second
                else -> null
            } ?: return null
            // COM may register a type reentrantly. Only the text survives invalidation.
            return if (entries === table) matched.type else get(matched.name)
        }
        try {
            WinRTPlatformApi.checkSucceededRaw(result.getIntAt(2))
            return lookupAbiName(name, { _, _ -> result.getIntAt(3) }) { index ->
                recentIndices = (recentIndices shl 32) or index.toLong()
            }
        } finally {
            WinRTPlatformApi.windowsDeleteStringRaw(name)
        }
    }

    private fun hint(table: AtomicArray<Entry?>, index: Int): Entry? =
        if (index in 0 until table.size) table.loadAt(index) else null

    actual fun getAbiName(handle: RawAddress): KClass<*>? = lookupAbiName(handle, { chars, length ->
        var polynomial = 0
        for (i in 0 until length) polynomial = polynomial * 31 + chars[i].toInt()
        polynomial
    }) {}

    private inline fun lookupAbiName(
        handle: RawAddress,
        polynomial: (CPointer<UShortVar>, Int) -> Int,
        remember: (Int) -> Unit,
    ): KClass<*>? = withHStringChars(handle, null) { chars, length ->
        // Probe using the UTF-16 polynomial hash. The stored key always uses String.hashCode().
        // The String lookup on a miss also covers a runtime with a different hash implementation.
        val hash = spread(polynomial(chars, length))
        probe(entries, hash) { entry, index ->
            val name = entry.name
            if (name.length != length) return@probe
            val stored = name.nativeAddressOf(0)
            val byteCount = length.toULong() * Char.SIZE_BYTES.toUInt()
            val equal = if (length <= maxLeafNameLength) {
                compareNameBytes(stored.rawValue, chars.rawValue, byteCount) == 0
            } else {
                memcmp(stored, chars, byteCount) == 0
            }
            winRTKeepAlive(name)
            if (equal) {
                if (entry.blank) return@withHStringChars null
                if (length <= maxLeafNameLength) remember(index)
                return@withHStringChars entry.type
            }
        }
        val text = chars.toLengthAwareKString(length)
        if (text.isBlank()) null else get(text)
    }

    actual fun clear() {
        lock.withLock {
            // A reader may still be probing the previous generation.
            if (size != 0) entries = AtomicArray(arrayOfNulls<Entry>(16))
            size = 0
            revision++
        }
    }

    private fun store(hash: Int, name: String, type: KClass<*>?): KClass<*>? {
        var table = entries
        if (size >= table.size - table.size / 4) {
            table = grow(table)
            entries = table
        }
        val index = probe(table, hash) { entry, _ -> if (entry.name == name) return entry.type }
        table.storeAt(index, Entry(hash, name.toNativePinnable(), type))
        size++
        return type
    }

    private fun spread(hash: Int): Int = hash xor (hash ushr 16)

    // A slot is published once. Match the entry we actually loaded; a writer may
    // fill a previously empty slot with a different name as soon as we return.
    private inline fun probe(table: AtomicArray<Entry?>, hash: Int, visit: (Entry, Int) -> Unit): Int {
        val mask = table.size - 1
        var index = hash and mask
        while (true) {
            val entry = table.loadAt(index) ?: return index
            if (entry.hash == hash) visit(entry, index)
            index = (index + 1) and mask
        }
    }

    private fun grow(table: AtomicArray<Entry?>): AtomicArray<Entry?> {
        val larger = AtomicArray(arrayOfNulls<Entry>(table.size * 2))
        for (i in 0 until table.size) {
            val entry = table.loadAt(i) ?: continue
            larger.storeAt(probe(larger, entry.hash) { _, _ -> }, entry)
        }
        return larger
    }
}
