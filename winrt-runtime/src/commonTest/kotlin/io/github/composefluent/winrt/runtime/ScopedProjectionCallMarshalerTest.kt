package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

@WinRTProjectedInterface
private interface ScopedCallProjection : WinRTManagedProjectionStateAccess {
    companion object Metadata {
        val TYPE_HANDLE = WinRTTypeHandle("io.github.composefluent.winrt.runtime.ScopedCallProjection", Guid("ad0b70c7-ed34-4e80-8e2c-2528e8cbf084"))
        fun wrap(reference: IUnknownReference): ScopedCallProjection = ScopedCallProjectionRcw(reference)
    }
}

private class ScopedCallProjectionRcw(override val nativeObject: ComObjectReference) :
    ScopedCallProjection, IWinRTObject {
    override val primaryTypeHandle: WinRTTypeHandle get() = ScopedCallProjection.TYPE_HANDLE
}

private class ScopedCallManagedValue : ScopedCallProjection

@WinRTProjectionCallSite
private fun invokeScopedProjectionInput(
    receiver: ComObjectReference,
    slot: Int,
    @WinRTProjectionParameter(abiType = "io.github.composefluent.winrt.runtime.ScopedCallProjection") value: ScopedCallProjection?,
): Unit = TODO("Lowered to the shared projected-interface input recipe")

@WinRTProjectionCallSite
private fun invokeScopedProjectionPair(
    receiver: ComObjectReference,
    slot: Int,
    @WinRTProjectionParameter(abiType = "io.github.composefluent.winrt.runtime.ScopedCallProjection") first: ScopedCallProjection,
    @WinRTProjectionParameter(abiType = "io.github.composefluent.winrt.runtime.ScopedCallProjection") second: ScopedCallProjection,
): Unit = TODO("Lowered to two nested projected-interface input scopes")

class ScopedProjectionCallMarshalerTest {
    // CsWinRT WindowsRuntimeInterfaceMarshaller<T>.ConvertToUnmanaged keeps native identity
    // and transfers disposal to the caller. Only the compiler-owned call scope can avoid
    // the additional managed-value-retaining facade used by the public marshaler.
    @Test
    fun cold_scoped_input_reuses_lease_and_preserves_escaped_reference() {
        ComWrappersSupport.clearRegistriesForTests()
        registerManagedValue()
        val value = ScopedCallManagedValue()
        var escaped = RawAddress.Null
        try {
            val first = winRTProjectionCallMarshaler(value, ScopedCallProjection.TYPE_HANDLE)
            val nested = winRTProjectionCallMarshaler(value, ScopedCallProjection.TYPE_HANDLE)
            // C++/WinRT preserves the ABI identity, not a managed marshaler object.
            // Native may own the first call before adopting the reusable host lease.
            assertEquals(first.abi, nested.abi)
            val repeated = winRTProjectionCallMarshaler(value, ScopedCallProjection.TYPE_HANDLE)
            assertSame(nested, repeated)
            releaseWinRTProjectionCallMarshaler(repeated, value)
            winRTProjectionMarshaler(value, ScopedCallProjection.TYPE_HANDLE).use { publicMarshaler ->
                assertNotSame(first, publicMarshaler)
                assertEquals(first.abi, publicMarshaler.abi)
            }
            escaped = first.abi
            WinRTPlatformApi.addRefRaw(escaped)
            releaseWinRTProjectionCallMarshaler(nested, value)
            releaseWinRTProjectionCallMarshaler(first, value)
            assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(escaped))
            ComWrappersSupport.clearRegistriesForTests()
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(escaped))
            assertSame(value, ComWrappersSupport.findObject(escaped, ScopedCallManagedValue::class))
        } finally {
            if (!PlatformAbi.isNull(escaped)) WinRTPlatformApi.releaseRaw(escaped)
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun scoped_input_keeps_native_identity_and_balances_owned_reference() {
        WinRTInspectableComObject(
            listOf(WinRTInspectableInterfaceDefinition(ScopedCallProjection.TYPE_HANDLE.interfaceId, emptyList())),
            defaultInterfaceId = ScopedCallProjection.TYPE_HANDLE.interfaceId,
        ).use { host ->
            host.createPrimaryReference().use { reference ->
                val value = ScopedCallProjectionRcw(reference)
                val pointer = reference.pointer.asRawAddress()
                val before = WinRTInspectableComObject.tryProbeReferenceCount(pointer)!!
                val marshaler = winRTProjectionCallMarshaler(value, ScopedCallProjection.TYPE_HANDLE)
                assertEquals(pointer, marshaler.abi)
                assertEquals(before + 1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                releaseWinRTProjectionCallMarshaler(marshaler, value)
                assertEquals(before, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            }
        }
    }

    @Test
    fun scoped_missing_interface_and_null_preserve_marshaling_contract() {
        ComWrappersSupport.clearRegistriesForTests()
        registerManagedValue()
        val value = ScopedCallManagedValue()
        try {
            val missing = WinRTTypeHandle("Test.IMissing", Guid("eaef213e-3aa5-4fcf-9f21-3583fc0de93c"))
            val failure = assertFailsWith<WinRTRuntimeException> {
                winRTProjectionCallMarshaler(value, missing)
            }
            assertEquals(KnownHResults.E_NOINTERFACE, failure.hResult)
            val marshaler = winRTProjectionCallMarshaler(value, ScopedCallProjection.TYPE_HANDLE)
            releaseWinRTProjectionCallMarshaler(marshaler, value)
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(marshaler.abi))
            val nullMarshaler = winRTProjectionCallMarshaler(null, ScopedCallProjection.TYPE_HANDLE)
            assertTrue(PlatformAbi.isNull(nullMarshaler.abi))
            releaseWinRTProjectionCallMarshaler(nullMarshaler, null)
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun generated_cold_input_finally_preserves_native_escape_after_failure() {
        ComWrappersSupport.clearRegistriesForTests()
        registerManagedValue()
        val value = ScopedCallManagedValue()
        var escaped = RawAddress.Null
        val receiverId = Guid("ac229edd-ae19-4ca5-87d2-bbd7c2739818")
        val method = WinRTInspectableMethodDefinition(ComMethodSignature.of(ComAbiValueKind.Pointer)) { args ->
            escaped = args[0] as RawAddress
            assertSame(value, ComWrappersSupport.findObject(escaped, ScopedCallManagedValue::class))
            WinRTPlatformApi.addRefRaw(escaped)
            KnownHResults.E_FAIL.value
        }
        try {
            WinRTInspectableComObject(
                listOf(WinRTInspectableInterfaceDefinition(receiverId, listOf(method))),
                defaultInterfaceId = receiverId,
            ).use { host ->
                host.createPrimaryReference().use { receiver ->
                    assertFailsWith<WinRTRuntimeException> { invokeScopedProjectionInput(receiver, 6, value) }
                }
            }
            assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(escaped))
            ComWrappersSupport.clearRegistriesForTests()
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(escaped))
            assertSame(value, ComWrappersSupport.findObject(escaped, ScopedCallManagedValue::class))
        } finally {
            if (!PlatformAbi.isNull(escaped)) WinRTPlatformApi.releaseRaw(escaped)
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun generated_native_input_releases_the_call_scope_after_reentrant_close_and_failure() {
        val type = ScopedCallProjection.TYPE_HANDLE
        WinRTInspectableComObject(
            listOf(WinRTInspectableInterfaceDefinition(type.interfaceId, emptyList())),
            defaultInterfaceId = type.interfaceId,
        ).use { host ->
            host.createPrimaryReference().use { reference ->
                val projection = object : WinRTObjectBase<ComObjectReference>(reference, type),
                    WinRTNativeProjectionInput, ScopedCallProjection {}
                val pointer = reference.pointer.asRawAddress()
                val receiverId = Guid("f892a020-0153-49a8-af11-b8499aeadae0")
                var escaped = RawAddress.Null
                val method = WinRTInspectableMethodDefinition(ComMethodSignature.of(ComAbiValueKind.Pointer)) { args ->
                    assertEquals(pointer, args[0])
                    reference.close()
                    WinRTPlatformApi.addRefRaw(pointer)
                    escaped = pointer
                    KnownHResults.E_FAIL.value
                }
                try {
                    WinRTInspectableComObject(
                        listOf(WinRTInspectableInterfaceDefinition(receiverId, listOf(method))),
                        defaultInterfaceId = receiverId,
                    ).use { receiverHost ->
                        receiverHost.createPrimaryReference().use { receiver ->
                            val failure = assertFailsWith<WinRTRuntimeException> { invokeScopedProjectionInput(receiver, 6, projection) }
                            assertEquals(KnownHResults.E_FAIL, failure.hResult)
                        }
                    }
                    assertEquals(pointer, escaped)
                    assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(escaped))
                } finally {
                    if (!PlatformAbi.isNull(escaped)) WinRTPlatformApi.releaseRaw(escaped)
                }
            }
        }
    }

    @Test
    fun generated_inputs_closed_in_a_failing_callback_release_in_reverse_order() {
        val events = mutableListOf<String>()
        val iid = ScopedCallProjection.TYPE_HANDLE.interfaceId
        fun reference(name: String): IUnknownReference {
            val host = WinRTInspectableComObject(
                listOf(WinRTInspectableInterfaceDefinition(iid, emptyList())),
                defaultInterfaceId = iid,
                cleanupAction = { events += name },
            )
            return IUnknownReference(host.detachReference(iid).asRawComPtr(), iid)
        }
        reference("first").use { first ->
            reference("second").use { second ->
                val receiverId = Guid("443b92fd-271d-4b37-8368-36e7cbf35dd7")
                val signature = ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer)
                val method = WinRTInspectableMethodDefinition(signature) { _ ->
                    first.close()
                    second.close()
                    events += "callback"
                    KnownHResults.E_FAIL.value
                }
                WinRTInspectableComObject(
                    listOf(WinRTInspectableInterfaceDefinition(receiverId, listOf(method))),
                    defaultInterfaceId = receiverId,
                ).use { host ->
                    host.createPrimaryReference().use { receiver ->
                        val failure = assertFailsWith<WinRTRuntimeException> {
                            invokeScopedProjectionPair(receiver, 6, ScopedCallProjection.wrap(first), ScopedCallProjection.wrap(second))
                        }
                        assertEquals(KnownHResults.E_FAIL, failure.hResult)
                        assertEquals(listOf("callback", "second", "first"), events)
                    }
                }
            }
        }
    }

    private fun registerManagedValue() {
        ComWrappersSupport.registerStaticCcwDefinition(
            ScopedCallManagedValue::class,
            WinRTCcwDefinition(
                listOf(WinRTInspectableInterfaceDefinition(ScopedCallProjection.TYPE_HANDLE.interfaceId, emptyList())),
                defaultInterfaceId = ScopedCallProjection.TYPE_HANDLE.interfaceId,
            ),
        )
    }
}
