@file:OptIn(kotlin.native.concurrent.ObsoleteWorkersApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("DEPRECATION")

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_type_name_hash
import kotlinx.cinterop.*
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFailsWith

class TypeNameLookupCacheNativeTest {
    @Test
    fun fused_owned_getters_consume_empty_utf16_and_failed_outputs_on_both_receivers() {
        val iid = Guid("6378ab03-4900-49cd-bdc0-3f456d06b457")
        var text = ""
        var status = 0
        val stringGetter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            PlatformAbi.writePointer(args.single() as RawAddress, createOwnedHString(text))
            status
        }
        val typeGetter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            TypeProjection.copyTo(Int::class, args.single() as RawAddress)
            status
        }
        val definition = WinRTInspectableInterfaceDefinition(iid, listOf(stringGetter, typeGetter))
        WinRTInspectableComObject(listOf(definition)).use { host ->
            val initial = host.currentReferenceCount()
            val target = object : WinRTObjectBase<ComObjectReference>(null, null) {
                init { initializeFusedOwner(host.acquireReference(iid).value, canonical = false) }
            }
            try {
                IUnknownReference(iid, host.acquireReference(iid).asRawComPtr()).use { reference ->
                    for (value in listOf("", "a\u0000甲😀")) {
                        text = value
                        assertEquals(text, winRTNativeReadOwnedString(target, 6))
                        assertEquals(text, winRTNativeReadOwnedString(reference, 6))
                        assertEquals(Int::class, winRTNativeReadOwnedTypeName(target, 7))
                        assertEquals(Int::class, winRTNativeReadOwnedTypeName(reference, 7))
                    }
                    status = KnownHResults.E_FAIL.value
                    assertFailsWith<WinRTRuntimeException> { winRTNativeReadOwnedString(target, 6) }
                    assertFailsWith<WinRTRuntimeException> { winRTNativeReadOwnedTypeName(reference, 7) }
                }
            } finally {
                target.closeFusedEmbeddedIfUnpublished()
            }
            assertEquals(initial, host.currentReferenceCount())
        }
    }

    @Test
    fun owned_name_hash_matches_the_registered_string_for_each_utf16_tail_length() = memScoped {
        val name = "甲\u0000😀z".repeat(53)
        val chars = allocArray<UShortVar>(name.length)
        name.forEachIndexed { index, character -> chars[index] = character.code.toUShort() }
        for (length in 0..name.length) {
            assertEquals(name.take(length).hashCode(), kotlin_winrt_type_name_hash(chars, length.toUInt()).toInt())
        }
    }

    @Test
    fun owned_type_name_rechecks_registration_after_a_reentrant_getter() = memScoped {
        // ABI.System.Type projects by the complete name, including embedded NULs.
        val first = "Tests.甲\u0000Aa"
        val second = "Tests.甲\u0000BB"
        var registered: KClass<*> = Int::class
        val cache = TypeNameLookupCache { name ->
            when (name) {
                first -> registered
                second -> String::class
                else -> null
            }
        }
        var name = first
        var replace = false
        val getter = StableRef.create<() -> RawAddress> {
            if (replace) {
                replace = false
                registered = Long::class
                cache.clear()
            }
            createOwnedHString(name)
        }
        try {
            val table = alloc<COpaquePointerVar>()
            table.value = staticCFunction { self: COpaquePointer?, out: CPointer<COpaquePointerVar>? ->
                val read = self!!.reinterpret<COpaquePointerVar>()[1]!!.asStableRef<() -> RawAddress>().get()
                out!!.pointed.value = read().value.toCPointer()
                0
            }.reinterpret()
            val receiver = allocArray<COpaquePointerVar>(2)
            receiver[0] = table.ptr
            receiver[1] = getter.asCPointer()
            fun read() = cache.readOwnedTypeName(RawComPtr(receiver.rawValue.toLong()), 0)
            repeat(3) { assertEquals(Int::class, read()) }
            replace = true
            assertEquals(Long::class, read())
            name = second
            assertEquals(String::class, read())
            name = ""
            assertNull(read())
        } finally {
            getter.dispose()
        }
    }

    @Test
    fun borrowed_names_remain_distinct_while_readers_race_growth_and_invalidation() {
        // ABI.System.Type reads the same cache with borrowed UTF-16 and managed names.
        // Each pair collides under the UTF-16 polynomial hash.
        val names = List(48) { "Type${it}." } + listOf(253, 254, 255).map { "甲".repeat(it) }
        val keys = names.flatMap { prefix -> listOf(prefix + "Aa", prefix + "BB") }
        val cache = TypeNameLookupCache { if (it.endsWith("Aa")) Int::class else String::class }
        val strings = keys.map { HString.create(it) }
        val workers = List(3) { Worker.start() }
        try {
            val jobs = workers.map { worker ->
                worker.execute(TransferMode.SAFE, { cache to strings }) { (lookup, inputs) ->
                    repeat(32) { round ->
                        for (offset in inputs.indices) {
                            val index = (offset + round) % inputs.size
                            val expected = if (index % 2 == 0) Int::class else String::class
                            assertEquals(expected, lookup.getAbiName(inputs[index].handle))
                        }
                    }
                }
            }
            repeat(32) {
                cache.clear()
                for (key in keys) cache.get(key)
            }
            jobs.forEach { it.result }
        } finally {
            workers.forEach { it.requestTermination().result }
            strings.forEach { it.close() }
        }
    }
}
