package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RuntimeClassNameCallTest {
    // CsWinRT Runtime2 WindowsRuntimeComWrappers.CreateObject reads the class
    // name from the already-owned inspectable and ignores failing HRESULTs.
    @Test
    fun fixed_class_name_call_preserves_hresult_null_and_utf16_results() {
        if (!PlatformRuntime.isWindows) return
        var result = KnownHResults.S_OK.value
        var name: String? = "Tests.Name"
        withClassNameProbe { _, output ->
            PlatformAbi.writePointer(output, name?.let(::createOwnedHString) ?: RawAddress.Null)
            result
        }.use { probe ->
            for (success in listOf(KnownHResults.S_OK, KnownHResults.S_FALSE)) {
                result = success.value
                for (text in listOf("Tests.Name", "Tests.\u6c49\u5b57", "Tests.\ud83d\ude80", "A\u0000B", "\ud800")) {
                    name = text
                    assertEquals(text, tryReadRuntimeClassName(probe.pointer))
                }
                name = null
                assertNull(tryReadRuntimeClassName(probe.pointer))
            }
            for (failure in listOf(KnownHResults.E_FAIL, KnownHResults.E_NOINTERFACE)) {
                result = failure.value
                assertNull(tryReadRuntimeClassName(probe.pointer))
            }
        }
    }

    @Test
    fun nested_class_name_call_does_not_overwrite_the_outer_stack_result() {
        if (!PlatformRuntime.isWindows) return
        var nested = false
        var queries = 0
        withClassNameProbe { pointer, output ->
            queries++
            PlatformAbi.writePointer(output, createOwnedHString(if (nested) "Tests.Inner" else "Tests.Outer"))
            if (!nested) {
                nested = true
                try {
                    assertEquals("Tests.Inner", tryReadRuntimeClassName(pointer))
                } finally {
                    nested = false
                }
            }
            KnownHResults.S_OK.value
        }.use { probe ->
            assertEquals("Tests.Outer", tryReadRuntimeClassName(probe.pointer))
            assertEquals(2, queries)
        }
    }

    // C++/WinRT get_class_name owns the current call's HSTRING. Native may reuse
    // decoded text, but must still observe the current content and HRESULT.
    @Test
    fun repeated_and_alternating_names_preserve_content_and_failed_calls() {
        if (!PlatformRuntime.isWindows) return
        var name: String? = null
        var result = KnownHResults.S_OK.value
        withClassNameProbe { _, output ->
            PlatformAbi.writePointer(output, name?.let(::createOwnedHString) ?: RawAddress.Null)
            result
        }.use { probe ->
            val names = listOf("Tests.One", "Tests.Two", "Tests.\u6c49\ud83d\ude80", "A\u0000B", "\ud800", "x".repeat(256), "x".repeat(257))
            repeat(4) {
                for (text in names + names.reversed()) {
                    name = text
                    repeat(3) { assertEquals(text, tryReadRuntimeClassName(probe.pointer)) }
                    name = null
                    result = KnownHResults.E_FAIL.value
                    assertNull(tryReadRuntimeClassName(probe.pointer))
                    result = KnownHResults.S_FALSE.value
                    name = text
                    assertEquals(text, tryReadRuntimeClassName(probe.pointer))
                    result = KnownHResults.S_OK.value
                }
            }
        }
    }

    @Test
    fun a_reentrant_name_read_does_not_return_the_nested_name() {
        if (!PlatformRuntime.isWindows) return
        var reenter = false
        var nested = false
        withClassNameProbe { pointer, output ->
            PlatformAbi.writePointer(output, createOwnedHString(if (nested) "Tests.Inner" else "Tests.Outer"))
            if (reenter && !nested) {
                nested = true
                try {
                    assertEquals("Tests.Inner", tryReadRuntimeClassName(pointer))
                } finally {
                    nested = false
                }
            }
            KnownHResults.S_OK.value
        }.use { probe ->
            repeat(4) {
                reenter = false
                assertEquals("Tests.Outer", tryReadRuntimeClassName(probe.pointer))
                reenter = true
                assertEquals("Tests.Outer", tryReadRuntimeClassName(probe.pointer))
            }
        }
    }

    @Test
    fun an_outer_result_matching_a_nested_read_uses_the_updated_name() {
        if (!PlatformRuntime.isWindows) return
        var reenter = false
        var nested = false
        withClassNameProbe { pointer, output ->
            PlatformAbi.writePointer(output, createOwnedHString(if (reenter) "Tests.Shared" else "Tests.Before"))
            if (reenter && !nested) {
                nested = true
                try {
                    assertEquals("Tests.Shared", tryReadRuntimeClassName(pointer))
                } finally {
                    nested = false
                }
            }
            KnownHResults.S_OK.value
        }.use { probe ->
            repeat(4) {
                reenter = false
                assertEquals("Tests.Before", tryReadRuntimeClassName(probe.pointer))
                reenter = true
                assertEquals("Tests.Shared", tryReadRuntimeClassName(probe.pointer))
            }
        }
    }

    private interface ProbeInterface
    private class ProbeClass

    @Test
    fun only_a_registered_interface_can_skip_runtime_class_discovery() {
        if (!PlatformRuntime.isWindows) return
        val iid = Guid("a7db1d2e-0194-4af3-817d-6ea74cddc943")
        val type = WinRTTypeHandle("tests.iprobe", iid)
        val late = WinRTTypeHandle("Tests.Late", iid)
        var reads = 0
        var references = 1
        ComWrappersSupport.clearRegistriesForTests()
        try {
            registerGeneratedProjectionTypeIndex(ProbeInterface::class, "Tests.IProbe", "Interface", "", iid.toString())
            ComWrappersSupport.registerTypedRcwFactory(type) { it.use { "interface" } }
            ComWrappersSupport.registerTypedRcwFactory(late) { it.use { "fallback" } }
            ComWrappersSupport.registerRuntimeClassFactory(late.projectedTypeName) { it.use { "class" } }
            withClassNameProbe { _, output ->
                reads++
                registerGeneratedProjectionTypeIndex(ProbeClass::class, late.projectedTypeName, "RuntimeClass", "", iid.toString())
                PlatformAbi.writePointer(output, createOwnedHString(late.projectedTypeName))
                KnownHResults.S_OK.value
            }.use { probe ->
                val table = PlatformAbi.readPointer(probe.pointer)
                val p = ComAbiValueKind.Pointer
                ComAbiInteropBridge.createRawInt32Callback(listOf(p, p, p)) { args ->
                    val id = PlatformAbi.readGuid(args[1] as RawAddress)
                    val supported = id == IID.IUnknown || id == IID.IInspectable || id == IID.IAgileObject || id == iid
                    PlatformAbi.writePointer(args[2] as RawAddress, if (supported) probe.pointer else RawAddress.Null)
                    if (supported) references++
                    if (supported) KnownHResults.S_OK.value else KnownHResults.E_NOINTERFACE.value
                }.use { query ->
                    ComAbiInteropBridge.createRawInt32Callback(listOf(p)) { ++references }.use { add ->
                        ComAbiInteropBridge.createRawInt32Callback(listOf(p)) { --references }.use { release ->
                            PlatformAbi.writePointerAt(table, 0, query.pointer)
                            PlatformAbi.writePointerAt(table, 1, add.pointer)
                            PlatformAbi.writePointerAt(table, 2, release.pointer)
                            assertEquals("interface", ComWrappersSupport.createRcwForComObject(probe.pointer, type, false))
                            assertEquals(0, reads)
                            assertEquals("class", ComWrappersSupport.createRcwForComObject(probe.pointer, late, false))
                            assertEquals(1, reads)
                            assertEquals(1, references)
                        }
                    }
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    private fun withClassNameProbe(callback: (RawAddress, RawAddress) -> Int): ClassNameProbe {
        val scope = PlatformAbi.confinedScope()
        try {
            val table = PlatformAbi.allocatePointerArray(scope, 6)
            val pointer = PlatformAbi.allocatePointerArray(scope, 1)
            PlatformAbi.writePointer(pointer, table)
            val method = ComAbiInteropBridge.createRawInt32Callback(List(2) { ComAbiValueKind.Pointer }) { arguments ->
                callback(arguments[0] as RawAddress, arguments[1] as RawAddress)
            }
            PlatformAbi.writePointerAt(table, 4, method.pointer)
            return ClassNameProbe(pointer) {
                try { method.close() } finally { scope.close() }
            }
        } catch (failure: Throwable) {
            scope.close()
            throw failure
        }
    }

    private class ClassNameProbe(val pointer: RawAddress, val cleanup: () -> Unit) : AutoCloseable {
        override fun close() = cleanup()
    }
}
