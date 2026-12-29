package io.github.composefluent.winrt.runtime

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class GeneratedProjectionOwnershipTest {
    private class First
    private class Second

    @BeforeTest fun prepare() = WinRTTypeRegistry.clearForTests()
    @AfterTest fun cleanup() = WinRTTypeRegistry.clearForTests()

    @OptIn(InternalWinRTApi::class)
    @Test fun exclusive_default_uses_owner_identity_and_keeps_winmd_signature() {
        val name = "Ownership.Widget"
        val iid = Guid("11111111-2222-3333-4444-555555555555")
        val handle = WinRTTypeHandle(name, iid)
        registerGeneratedProjectionTypeIndex(First::class, name, "RuntimeClass", "")
        Projections.registerGeneratedRuntimeClass(First::class, handle, "", First::class, "Ownership.IWidget", "{$iid}")
        assertSame(WinRTTypeRegistry.findByClass(First::class), WinRTTypeRegistry.findByTypeHandle(handle))
        assertEquals("Ownership.IWidget", Projections.tryGetDefaultInterfaceTypeNameForRuntimeClassName(name))
        assertEquals(iid, GuidGenerator.getIID(First::class))
        assertEquals("rc($name;{$iid})", GuidGenerator.getSignature(First::class))
    }

    @OptIn(InternalWinRTApi::class)
    @Test fun generated_class_enriches_sparse_indexes_once_and_keeps_dynamic_aliases() {
        val name = "Ownership.Typed"
        val handle = WinRTTypeHandle(name, Guid("00000000-0000-0000-c000-000000000046"))
        val signature = "{${handle.interfaceId}}"
        fun install() = Projections.registerGeneratedRuntimeClass(
            First::class, handle, "Ownership.Base", Second::class, "Ownership.IWidget", signature,
        )
        registerGeneratedProjectionTypeIndex(First::class, name, "RuntimeClass", "Ownership.Base")
        WinRTTypeRegistry.registerAlias(First::class, "Ownership.Alias")
        install()
        val descriptor = assertNotNull(WinRTTypeRegistry.findByClass(First::class))
        val info = assertNotNull(WinRTTypeRegistry.findRuntimeClassInfo(name))
        val generation = WinRTTypeRegistry.referenceArgumentGeneration
        registerGeneratedProjectionTypeIndex(First::class, name, "RuntimeClass", "Ownership.Base")
        install()
        assertSame(generation, WinRTTypeRegistry.referenceArgumentGeneration)
        assertSame(descriptor, WinRTTypeRegistry.findByTypeHandle(handle))
        assertSame(descriptor, WinRTTypeRegistry.findByHelperClass(First::class))
        assertSame(descriptor, WinRTTypeRegistry.findByName("Ownership.Alias"))
        assertSame(info, WinRTTypeRegistry.findRuntimeClassInfo(name))
        assertEquals(handle.interfaceId, descriptor.guid)
        assertEquals(handle.interfaceId, descriptor.iid)
        assertEquals(Second::class, descriptor.defaultInterface)
        assertEquals(WinRTRuntimeClassInfo(name, "Ownership.IWidget", signature, true), info)
        assertFailsWith<IllegalArgumentException> {
            Projections.registerGeneratedRuntimeClass(
                Second::class, handle, "Ownership.Base", First::class, "Ownership.Conflict", signature,
            )
        }
        assertNull(Projections.findCustomHelperTypeMapping(Second::class))
        assertSame(info, WinRTTypeRegistry.findRuntimeClassInfo(name))
        assertFalse(Projections.registerCustomAbiTypeMapping(First::class, First::class, name, true))
        assertFalse(Projections.registerDefaultInterfaceType(First::class, Second::class, handle.interfaceId))
    }

    // CsWinRT 3 EmitTypeForwards + WindowsRuntimeMetadataTypeMapGroup: one implementation
    // identity per generated metadata name; no string-name equivalence across class loaders.
    @Test fun repeat_registration_is_allowed_but_a_different_type_cannot_replace_it() {
        registerGeneratedProjectionTypeIndex(First::class, "Ownership.Widget", "RuntimeClass", "")
        registerGeneratedProjectionTypeIndex(First::class, "Ownership.Widget", "RuntimeClass", "")
        assertFailsWith<IllegalArgumentException> {
            registerGeneratedProjectionTypeIndex(Second::class, "Ownership.Widget", "RuntimeClass", "")
        }
        assertEquals(First::class, WinRTTypeRegistry.findByName("Ownership.Widget")?.kClass)
    }

    @Test fun legacy_iid_can_be_enriched_but_conflicting_metadata_is_rejected() {
        val iid = "00000000-0000-0000-c000-000000000046"
        registerGeneratedProjectionTypeIndex(First::class, "Ownership.IWidget", "Interface", "")
        registerGeneratedProjectionTypeIndex(First::class, "Ownership.IWidget", "Interface", "", iid)
        registerGeneratedProjectionTypeIndex(First::class, "Ownership.IWidget", "Interface", "")
        assertEquals(Guid(iid), WinRTTypeRegistry.findByName("Ownership.IWidget")?.iid)
        assertFailsWith<IllegalArgumentException> {
            registerGeneratedProjectionTypeIndex(First::class, "Ownership.IWidget", "Interface", "", "00000000-0000-0000-0000-000000000001")
        }
        assertFailsWith<IllegalArgumentException> {
            registerGeneratedProjectionTypeIndex(First::class, "Ownership.IWidget", "RuntimeClass", "")
        }
    }
}
