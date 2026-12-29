package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WinRTTypeIdTest {
    @Test
    fun late_registration_and_replacement_are_visible_through_all_type_lookups() {
        ComWrappersSupport.clearRegistriesForTests()
        val type = SampleRuntimeClass::class
        val name = "Contoso.Late"
        val alias = "Contoso.LateAlias"
        try {
            assertFalse(Projections.isTypeWindowsRuntimeType(type))
            assertNull(TypeNameSupport.findRcwKClassByNameCached(name))
            WinRTTypeRegistry.register(WinRTTypeId(type, name, helperType = FirstHelper::class,
                vftblType = FirstHelper::class, isWindowsRuntimeType = true))
            assertTrue(Projections.isTypeWindowsRuntimeType(type))
            assertEquals(type, TypeNameSupport.findRcwKClassByNameCached(name))
            assertEquals(FirstHelper::class, TypeExtensions.findHelperType(type))
            assertEquals(FirstHelper::class, TypeExtensions.findVftblType(type))
            assertNull(TypeNameSupport.findKClassByNameCached(alias))
            WinRTTypeRegistry.registerAlias(type, alias)
            assertEquals(type, TypeNameSupport.findKClassByNameCached(alias))

            WinRTTypeRegistry.update(type) {
                requireNotNull(it).copy(aliases = emptySet(), helperType = SecondHelper::class,
                    vftblType = SecondHelper::class, isWindowsRuntimeType = false)
            }
            assertNull(TypeNameSupport.findKClassByNameCached(alias))
            assertEquals(SecondHelper::class, TypeExtensions.findHelperType(type))
            assertEquals(SecondHelper::class, TypeExtensions.findVftblType(type))
            assertFalse(Projections.isTypeWindowsRuntimeType(type))
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun reentrant_registration_retries_an_invalidated_miss() {
        lateinit var cache: TypeNameLookupCache
        var resolutions = 0
        cache = TypeNameLookupCache {
            if (++resolutions == 1) {
                cache.clear()
                null
            } else SampleRuntimeClass::class
        }
        repeat(2) { assertEquals(SampleRuntimeClass::class, cache.get("Contoso.Late")) }
        assertEquals(2, resolutions)
    }

    @Test
    fun registry_registers_and_resolves_by_kclass_and_name() {
        WinRTTypeRegistry.clearForTests()
        TypeNameSupport.clearRegistriesForTests()

        val registered =
            WinRTTypeRegistry.register<SampleRuntimeClass>(
                projectedTypeName = "Contoso.SampleRuntimeClass",
                guid = Guid("11111111-1111-1111-1111-111111111111"),
                iid = Guid("11111111-1111-1111-1111-111111111111"),
                boxedName = "Windows.Foundation.IReference`1<Contoso.SampleRuntimeClass>",
                runtimeClassName = "Contoso.SampleRuntimeClass",
            )

        assertEquals(registered, WinRTTypeRegistry.find<SampleRuntimeClass>())
        assertEquals(registered, WinRTTypeRegistry.findByProjectedName("Contoso.SampleRuntimeClass"))
        assertNull(WinRTTypeRegistry.findByName("SampleRuntimeClass"))
        assertNull(WinRTTypeRegistry.findByName(SampleRuntimeClass::class.qualifiedName ?: ""))
    }

    @Test
    fun registry_does_not_resolve_projection_types_by_ambiguous_simple_name() {
        ComWrappersSupport.clearRegistriesForTests()

        WinRTTypeRegistry.register<SampleRuntimeClass>(
            projectedTypeName = "Contoso.SampleRuntimeClass",
            runtimeClassName = "Contoso.SampleRuntimeClass",
            aliases = setOf("Contoso.SampleAlias"),
        )

        assertEquals(SampleRuntimeClass::class, TypeNameSupport.findKClassByNameCached("Contoso.SampleRuntimeClass"))
        assertEquals(SampleRuntimeClass::class, TypeNameSupport.findKClassByNameCached("Contoso.SampleAlias"))
        assertNull(TypeNameSupport.findKClassByNameCached("SampleRuntimeClass"))
        assertNull(TypeNameSupport.findKClassByNameCached(SampleRuntimeClass::class.qualifiedName ?: ""))
    }

    @Test
    fun projection_registration_does_not_add_kotlin_qualified_name_alias() {
        ComWrappersSupport.clearRegistriesForTests()
        WinRTTypeRegistry.clearForTests()

        WinRTTypeRegistry.register<SampleRuntimeClass>(
            projectedTypeName = "Contoso.SampleRuntimeClass",
            runtimeClassName = "Contoso.SampleRuntimeClass",
        )
        TypeNameSupport.registerProjectionType(
            type = SampleRuntimeClass::class,
            runtimeClassName = "Contoso.SampleRuntimeClass",
        )

        assertEquals(SampleRuntimeClass::class, TypeNameSupport.findKClassByNameCached("Contoso.SampleRuntimeClass"))
        assertNull(TypeNameSupport.findKClassByNameCached(SampleRuntimeClass::class.qualifiedName ?: ""))
    }

    private class SampleRuntimeClass
    private class FirstHelper
    private class SecondHelper
}
