package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TypeProjectionCacheTest {
    @Test
    fun repeated_borrows_share_the_immutable_abi_block() {
        if (!PlatformRuntime.isWindows) return
        for (type in listOf(null, Int::class, String::class)) {
            TypeProjection.createInputMarshaler(type).use { first ->
                TypeProjection.createInputMarshaler(type).use { second ->
                    assertEquals(first.abi, second.abi)
                }
                assertEquals(type == null, PlatformAbi.isNull(PlatformAbi.readPointer(first.abi)))
            }
        }
    }

    @Test
    fun owned_getter_matches_both_hints_and_rechecks_reentrant_registration() {
        if (!PlatformRuntime.isWindows) return
        val iid = Guid("0979e7c2-bc81-48c2-bdd5-e9077a891687")
        val first = "Test.甲\u0000Aa"
        val second = "Test.甲\u0000BB"
        var text = first
        var replace = false
        val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            if (replace) {
                replace = false
                TypeNameSupport.registerProjectionType(Long::class, first)
            }
            TypeProjection.copyMetadataNameTo(text, args.single() as RawAddress)
            0
        }
        ComWrappersSupport.clearRegistriesForTests()
        try {
            TypeNameSupport.registerProjectionType(Int::class, first)
            TypeNameSupport.registerProjectionType(String::class, second)
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(getter)))).use { host ->
                host.createReference(iid).use { reference ->
                    fun read() = reference.comPtr.withCallPointer { readOwnedTypeNameForActiveCall(it, 6) }
                    repeat(3) {
                        text = first
                        assertEquals(Int::class, read())
                        text = second
                        assertEquals(String::class, read())
                    }
                    text = first
                    replace = true
                    assertEquals(Long::class, read())
                    text = "  "
                    assertEquals(null, read())
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun type_name_outputs_reject_a_null_base_before_writing_fields() {
        assertFailsWith<IllegalStateException> {
            WinRTSystemProjectionMarshalers.copyTypeNameTo(null, RawAddress.Null)
        }
        assertFailsWith<IllegalStateException> {
            WinRTSystemProjectionMarshalers.copyTypeNameTo(Int::class, RawAddress.Null)
        }
        assertFailsWith<IllegalStateException> {
            TypeProjection.copyMetadataNameTo("Test.Generic`1<String>", RawAddress.Null)
        }
    }

    @Test
    fun concurrent_first_reads_use_the_registered_name_after_each_replacement() {
        if (!PlatformRuntime.isWindows) return
        ComWrappersSupport.clearRegistriesForTests()
        try {
            Projections.registerCustomAbiTypeMapping(CacheProbe::class, CacheProbe::class, "Test.Initial")
            runBlocking {
                repeat(16) { generation ->
                    val name = "Test.Probe$generation"
                    val start = CompletableDeferred<Unit>()
                    val readers = List(4) {
                        async(Dispatchers.Default) {
                            start.await()
                            repeat(4) {
                                assertEquals(name to WinRTTypeKind.Metadata.ordinal, readType(CacheProbe::class))
                                assertEquals("Int32" to WinRTTypeKind.Primitive.ordinal, readType(Int::class))
                            }
                        }
                    }
                    WinRTTypeRegistry.register(WinRTTypeId(CacheProbe::class, name, isWindowsRuntimeType = true))
                    start.complete(Unit)
                    readers.awaitAll()
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun decoded_type_names_compare_the_full_text_and_follow_registration_changes() {
        if (!PlatformRuntime.isWindows) return
        // ABI.System.Type resolves an HSTRING by its length and contents.
        fun read(name: String) = PlatformAbi.confinedScope().use { scope ->
            val slot = PlatformAbi.allocateBytes(scope, TypeProjection.LAYOUT.sizeBytes, TypeProjection.LAYOUT.alignmentBytes)
            TypeProjection.copyMetadataNameTo(name, slot)
            try {
                TypeProjection.fromAbi(slot)
            } finally {
                TypeProjection.disposeAbi(slot)
            }
        }
        // Aa and BB collide under the polynomial hash; the embedded NUL is part of the key.
        val first = "Test.甲\u0000Aa"
        val second = "Test.甲\u0000BB"
        ComWrappersSupport.clearRegistriesForTests()
        try {
            assertEquals(null, read(first))
            TypeNameSupport.registerProjectionType(Int::class, first)
            TypeNameSupport.registerProjectionType(String::class, second)
            repeat(3) {
                assertEquals(Int::class, TypeNameSupport.findKClassByNameCached(first))
                assertEquals(Int::class, read(first))
                assertEquals(String::class, read(second))
            }
            TypeNameSupport.registerProjectionType(Long::class, first)
            assertEquals(Long::class, read(first))
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun cached_name_and_kind_follow_metadata_registration_and_reset() {
        if (!PlatformRuntime.isWindows) return
        // CsWinRT 3 ABI.System.Type.TypeNameCache caches ManagedTypeReference.
        // Kotlin additionally permits runtime metadata registration and test resets.
        ComWrappersSupport.clearRegistriesForTests()
        try {
            val custom = readType(CacheProbe::class)
            assertEquals(WinRTTypeKind.Custom.ordinal, custom.second)
            Projections.registerCustomAbiTypeMapping(CacheProbe::class, CacheProbe::class, "Test.CacheProbe")
            repeat(2) {
                assertEquals("Test.CacheProbe" to WinRTTypeKind.Metadata.ordinal, readType(CacheProbe::class))
            }
            WinRTTypeRegistry.register(WinRTTypeId(CacheProbe::class, "Test.RenamedProbe", isWindowsRuntimeType = true))
            assertEquals("Test.RenamedProbe" to WinRTTypeKind.Metadata.ordinal, readType(CacheProbe::class))
            ComWrappersSupport.clearRegistriesForTests()
            assertEquals(custom, readType(CacheProbe::class))
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun invalidation_does_not_change_an_active_borrowed_type_name() {
        if (!PlatformRuntime.isWindows) return
        ComWrappersSupport.clearRegistriesForTests()
        try {
            Projections.registerCustomAbiTypeMapping(CacheProbe::class, CacheProbe::class, "Test.OriginalProbe")
            TypeProjection.createInputMarshaler(CacheProbe::class).use { outer ->
                WinRTTypeRegistry.register(WinRTTypeId(CacheProbe::class, "Test.ReplacementProbe", isWindowsRuntimeType = true))
                assertEquals("Test.ReplacementProbe" to WinRTTypeKind.Metadata.ordinal, readType(CacheProbe::class))
                assertEquals("Test.OriginalProbe", PlatformAbi.readHString(PlatformAbi.readPointer(outer.abi)))
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun nested_type_names_and_string_scopes_preserve_their_abi_storage() {
        if (!PlatformRuntime.isWindows) return
        // CsWinRT TypeReference's HSTRING and TypeName share a call-scoped lifetime.
        // Exercise both embedded and overflow frames, including reuse after null input.
        ComWrappersSupport.clearRegistriesForTests()
        try {
            // A short name must leave the two scratch words available for TypeName itself.
            val shortName = "T.Probe"
            Projections.registerCustomAbiTypeMapping(CacheProbe::class, CacheProbe::class, shortName)
            fun verify(depth: Int, prefix: String) {
                if (depth == 0) return
                val isNull = depth % 2 == 0
                val name = if (isNull) "" else shortName
                val kind = if (isNull) WinRTTypeKind.Primitive else WinRTTypeKind.Metadata
                TypeProjection.createInputMarshaler(if (isNull) null else CacheProbe::class).use { type ->
                    val nested = "$prefix$depth"
                    withNativeHStringReferenceAbi(nested) { string, output ->
                        PlatformAbi.writePointer(output, string)
                        verify(depth - 1, prefix)
                        assertEquals(nested, PlatformAbi.readHString(string))
                        assertEquals(string, PlatformAbi.readPointer(output))
                        assertEquals(name, PlatformAbi.readHString(PlatformAbi.readPointer(type.abi)))
                        assertEquals(kind.ordinal, PlatformAbi.readInt32(TypeProjection.LAYOUT.slice(type.abi, "kind")))
                    }
                }
            }
            verify(8, "probe-")
            verify(8, "s-") // Reuse each frame with a shorter string and a new terminator.
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    private fun readType(type: KClass<*>): Pair<String, Int> =
        TypeProjection.createInputMarshaler(type).use { marshaler ->
            PlatformAbi.readHString(PlatformAbi.readPointer(marshaler.abi)) to
                PlatformAbi.readInt32(TypeProjection.LAYOUT.slice(marshaler.abi, "kind"))
        }

    private class CacheProbe
}
