@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_matching_type_name_fast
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
        val length = name.length
        val chars = if (blank || length > maxLeafNameLength) 0uL else name.nativeAddressOf(0).rawValue.toLong().toULong()
    }

    private class Generation {
        @Volatile var entries = AtomicArray(arrayOfNulls<Entry>(16))
        @Volatile var first: Entry? = null
        @Volatile var second: Entry? = null
    }

    private val lock = PlatformLock()
    @Volatile private var generation = Generation()
    private var size = 0

    actual fun get(name: String): KClass<*>? {
        val hash = spread(name.hashCode())
        probe(generation.entries, hash) { entry, _ -> if (entry.name == name) return entry.type }
        while (true) {
            val started = lock.withLock {
                probe(generation.entries, hash) { entry, _ -> if (entry.name == name) return entry.type }
                generation
            }
            // Registration retires this table while holding the mapping lock. Resolve
            // outside the cache lock and retry if the mapping changed in the meantime.
            val type = resolve(name)
            lock.withLock {
                if (started === generation) return store(hash, name, type)
            }
        }
    }

    fun readOwnedTypeName(instance: RawComPtr, slot: Int): KClass<*>? {
        val current = generation
        val first = current.first
        val second = current.second
        val result = kotlin_winrt_matching_type_name_fast(
            instance.value.toULong(), slot.toUInt(),
            first?.chars ?: 0uL, (first?.length ?: 0).toUInt(),
            second?.chars ?: 0uL, (second?.length ?: 0).toUInt(),
        )
        winRTKeepAlive(first)
        winRTKeepAlive(second)
        val name = RawAddress(result.getLongAt(0))
        val hr = result.getIntAt(2)
        if (name.value == 0L && hr >= 0) {
            val matched = when (result.getIntAt(3)) {
                1 -> first
                2 -> second
                else -> null
            } ?: return null
            // COM may register a type reentrantly. Only the text survives invalidation.
            return if (generation === current) matched.type else get(matched.name)
        }
        return readOwnedTypeNameMiss(name, hr, result.getIntAt(3), current)
    }

    @NoNativeInline
    private fun readOwnedTypeNameMiss(name: RawAddress, hr: Int, hash: Int, current: Generation): KClass<*>? {
        try {
            WinRTPlatformApi.checkSucceededRaw(hr)
            return lookupAbiName(name, { _, _ -> hash }) { entry ->
                // Never publish a pre-clear hit into a replacement generation.
                current.second = current.first
                current.first = entry
            }
        } finally {
            if (name.value != 0L) windowsDeleteStringDirect(name.value)
        }
    }

    actual fun getAbiName(handle: RawAddress): KClass<*>? = lookupAbiName(handle, { chars, length ->
        var polynomial = 0
        for (i in 0 until length) polynomial = polynomial * 31 + chars[i].toInt()
        polynomial
    }) {}

    private inline fun lookupAbiName(
        handle: RawAddress,
        polynomial: (CPointer<UShortVar>, Int) -> Int,
        remember: (Entry) -> Unit,
    ): KClass<*>? = withHStringChars(handle, null) { chars, length ->
        // Probe using the UTF-16 polynomial hash. The stored key always uses String.hashCode().
        // The String lookup on a miss also covers a runtime with a different hash implementation.
        val hash = spread(polynomial(chars, length))
        probe(generation.entries, hash) { entry, _ ->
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
                if (length <= maxLeafNameLength) remember(entry)
                return@withHStringChars entry.type
            }
        }
        val text = chars.toLengthAwareKString(length)
        if (text.isBlank()) null else get(text)
    }

    actual fun clear() {
        lock.withLock {
            // A reader may still be probing the previous generation.
            generation = Generation()
            size = 0
        }
    }

    private fun store(hash: Int, name: String, type: KClass<*>?): KClass<*>? {
        var table = generation.entries
        if (size >= table.size - table.size / 4) {
            table = grow(table)
            generation.entries = table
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
