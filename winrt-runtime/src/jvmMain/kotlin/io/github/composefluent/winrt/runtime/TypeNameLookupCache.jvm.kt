package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.WinRTJvmFfmDowncallHandles.ALL_MEMORY
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_CHAR
import java.lang.foreign.ValueLayout.JAVA_INT
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.reflect.KClass

internal actual class TypeNameLookupCache actual constructor(private val resolve: (String) -> KClass<*>?) {
    private class Entry(val name: String, val type: KClass<*>?, val next: Entry?) {
        val chars = if (name.length <= 256 && name.isNotBlank()) {
            Arena.ofAuto().allocate(name.length * 2L, 2).also { segment ->
                for (i in name.indices) segment.set(JAVA_CHAR, i * 2L, name[i])
            }
        } else null

        fun matches(address: Long, length: Int): Boolean {
            if (length != name.length) return false
            if (chars != null) {
                val bytes = length * 2L
                return MemorySegment.mismatch(chars, 0, bytes, ALL_MEMORY, address, address + bytes) == -1L
            }
            for (i in name.indices) if (name[i] != ALL_MEMORY.get(JAVA_CHAR, address + i * 2L)) return false
            return name.isNotBlank()
        }
    }

    private class Generation {
        val buckets = AtomicReferenceArray<Entry?>(256)
        @Volatile var lastMiss: Entry? = null
        @Volatile var first: Entry? = null
        @Volatile var second: Entry? = null

        fun remember(entry: Entry) {
            if (entry.chars == null || entry === first) return
            second = first
            first = entry
        }

        inline fun find(hash: Int, matches: (Entry) -> Boolean): Entry? {
            var entry = buckets.get(index(hash))
            while (entry != null) {
                if (entry.name.hashCode() == hash && matches(entry)) return entry
                entry = entry.next
            }
            return lastMiss?.takeIf { it.name.hashCode() == hash && matches(it) }
        }

        fun index(hash: Int) = (hash xor (hash ushr 16)) and (buckets.length() - 1)
    }

    // Registration often invalidates many times before the first lookup.
    private val generations = AtomicReference<Generation?>()
    private val generation: Generation
        get() = generations.get() ?: Generation().let { generations.compareAndExchange(null, it) ?: it }

    actual fun clear() { generations.set(null) }

    actual fun get(name: String): KClass<*>? {
        val hash = name.hashCode()
        while (true) {
            val current = generation
            current.find(hash) { it.name == name }?.let { return it.type }
            // Resolution may register a projection and retire this generation.
            val type = resolve(name)
            synchronized(current) {
                if (generations.get() === current) {
                    current.find(hash) { it.name == name }?.let { return it.type }
                    val index = current.index(hash)
                    if (type == null) current.lastMiss = Entry(name, null, null)
                    else current.buckets.set(index, Entry(name, type, current.buckets.get(index)))
                    return type
                }
            }
        }
    }

    fun readOwnedTypeName(instance: RawComPtr, slot: Int): KClass<*>? =
        acquireNativeStructScratchFrame(16, 8, clear = false).use { frame ->
            val current = generation
            val first = current.first
            val second = current.second
            val bridge = JvmNativeBridge.isAvailable
            val hr: Int
            var key = 0
            if (bridge) {
                try {
                    JvmNativeBridge.readMatchingTypeName(instance.asRawAddress().value, slot,
                        first?.chars?.address() ?: 0L, first?.name?.length ?: 0,
                        second?.chars?.address() ?: 0L, second?.name?.length ?: 0, frame.pointer.value)
                } finally {
                    // A reentrant getter can replace both hints and the generation.
                    winRTKeepAlive(first)
                    winRTKeepAlive(second)
                }
                hr = frame.segment.get(JAVA_INT, 8)
                key = frame.segment.get(JAVA_INT, 12)
            } else {
                frame.writePointerAt(0, RawAddress.Null)
                hr = ComVtableInvoker.invokeArgs(instance, slot, frame.pointer)
            }
            val handle = frame.readPointerAt(0)
            if (handle.value == 0L) {
                WinRTPlatformApi.checkSucceededRaw(hr)
                val match = when (key) {
                    1 -> first
                    2 -> second
                    else -> null
                } ?: return null
                return if (current === generations.get()) match.type else get(match.name)
            }
            try {
                WinRTPlatformApi.checkSucceededRaw(hr)
                lookup(handle, bridge, key)
            } finally {
                WinRTPlatformApi.windowsDeleteStringRaw(handle)
            }
        }

    actual fun getAbiName(handle: RawAddress): KClass<*>? = lookup(handle, false, 0)

    private fun lookup(handle: RawAddress, hasHash: Boolean, key: Int): KClass<*>? {
        if (handle.value == 0L) return null
        acquireNativeScalarScratchFrame(clear = false).use { frame ->
            val chars = WinRTPlatformApi.windowsGetStringRawBufferRaw(handle, frame.pointer)
            val length = frame.readInt32()
            require(length >= 0)
            if (length == 0) return null
            // The HSTRING owns this exact UTF-16 range for the duration of lookup.
            // Use the existing raw FFM view to avoid allocating a segment per hit.
            val address = chars.value
            check(address != 0L)
            var hash = key
            if (!hasHash) for (i in 0 until length) hash = hash * 31 + ALL_MEMORY.get(JAVA_CHAR, address + i * 2L).code
            val current = generation
            current.find(hash) { it.matches(address, length) }?.let {
                current.remember(it)
                return it.type
            }
            val text = PlatformAbi.readUtf16(chars, length)
            if (text.isBlank()) return null
            val type = get(text)
            current.find(hash) { it.name == text }?.let(current::remember)
            return type
        }
    }
}
