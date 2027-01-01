package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WinRTCastExtensionsTest {
    private interface Target
    private interface Unknown
    private interface WithoutFactory
    private class View(
        override val primaryTypeHandle: WinRTTypeHandle,
        override val nativeObject: ComObjectReference,
    ) : Target, IWinRTObject

    private val type = WinRTTypeHandle("Tests.IOptionalTarget", Guid("fe388219-8935-4920-b930-69fb32912dc0"))

    @Test
    fun kotlin_type_check_does_not_require_registration() {
        val value: Any = object : Unknown {}
        assertTrue(value.isWinRT<Unknown>())
        assertSame<Any?>(value, value.asWinRTOrNull<Unknown>())
        assertFalse(value.isWinRT(type))
        assertNull(value.winrtAsOrNull(type))
    }

    @Test
    fun probes_never_create_a_wrapper_and_casts_transfer_only_the_result() {
        var factories = 0
        WinRTTypeRegistry.register<Target>(
            projectedTypeName = type.projectedTypeName, iid = type.interfaceId, isWindowsRuntimeType = true,
        )
        ComWrappersSupport.registerTypedRcwFactory(type) { factories++; View(type, it) }
        assertFalse(Any().isWinRT<Target>())
        assertNull(Any().asWinRTOrNull<Target>())

        for (supported in listOf(false, true)) {
            val iid = if (supported) type.interfaceId else Guid("74470103-8626-49a7-ad30-b7e763733411")
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, emptyList()))).use { host ->
                host.createReference(IID.IInspectable).use { reference ->
                    val source = object : IWinRTObject { override val nativeObject = reference }
                    val initial = host.state.currentReferenceCount()
                    assertNull(source.asWinRTOrNull<Unknown>())
                    assertFalse(source.isWinRT<Unknown>())
                    repeat(3) {
                        assertEquals(supported, source.isWinRT<Target>())
                        assertEquals(supported, source.isWinRT(type))
                    }
                    assertEquals(0, factories)
                    assertEquals(initial, host.state.currentReferenceCount())

                    val typed = source.asWinRTOrNull<Target>()
                    if (supported) {
                        val view = assertIs<View>(typed)
                        view.nativeObject.use {
                            assertTrue(reference.sameIdentity(it))
                            assertSame(view, view.asWinRTOrNull<Target>())
                            assertSame(view, view.winrtAsOrNull(type))
                        }
                    } else assertNull(typed)
                    assertEquals(initial, host.state.currentReferenceCount())

                    val dynamic = source.winrtAsOrNull(type)
                    if (supported) {
                        assertIs<View>(dynamic).nativeObject.use { assertTrue(reference.sameIdentity(it)) }
                    } else assertNull(dynamic)
                    assertEquals(if (supported) 2 else 0, factories)
                    assertEquals(initial, host.state.currentReferenceCount())
                }
            }
        }
    }

    @Test
    fun supported_interface_without_a_kotlin_factory_releases_the_untyped_view() {
        val iid = Guid("f2297544-24dc-4696-b40a-cdfd5ba33905")
        WinRTTypeRegistry.register<WithoutFactory>("Tests.IWithoutFactory", iid = iid, isWindowsRuntimeType = true)
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, emptyList()))).use { host ->
            host.createReference(IID.IInspectable).use { source ->
                val initial = host.state.currentReferenceCount()
                assertTrue(source.isWinRT<WithoutFactory>())
                assertNull(source.asWinRTOrNull<WithoutFactory>())
                assertEquals(initial, host.state.currentReferenceCount())
            }
        }
    }

    @Test
    fun failed_factory_releases_the_query_and_propagates_the_error() {
        val handle = WinRTTypeHandle("Tests.IFailingFactory", Guid("6eb0a68f-ebdc-4c10-8091-f57395fee312"))
        ComWrappersSupport.registerTypedRcwFactory(handle) { error("factory") }
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(handle.interfaceId, emptyList()))).use { host ->
            host.createReference(IID.IInspectable).use { source ->
                val initial = host.state.currentReferenceCount()
                assertEquals("factory", assertFailsWith<IllegalStateException> { source.winrtAsOrNull(handle) }.message)
                assertEquals(initial, host.state.currentReferenceCount())
            }
        }
    }
}
