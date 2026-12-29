package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DelegateResultOwnershipTest {
    @Test fun managed_object_return_consumes_its_owned_result() = exercise(WinRTDelegateValueKind.OBJECT, false)
    @Test fun managed_unknown_return_gives_the_caller_a_distinct_reference() = exercise(WinRTDelegateValueKind.IUNKNOWN, false)
    @Test fun managed_inspectable_return_gives_the_caller_a_distinct_reference() = exercise(WinRTDelegateValueKind.IINSPECTABLE, false)
    @Test fun failed_object_return_releases_its_out_pointer() = exercise(WinRTDelegateValueKind.OBJECT, true)
    @Test fun failed_unknown_return_releases_its_out_pointer() = exercise(WinRTDelegateValueKind.IUNKNOWN, true)
    @Test fun failed_inspectable_return_releases_its_out_pointer() = exercise(WinRTDelegateValueKind.IINSPECTABLE, true)

    @Test
    fun argument_cleanup_failure_releases_the_successful_interface_result() {
        if (!PlatformRuntime.isWindows) return
        val failure = IllegalStateException("release argument")
        val adapter = IntAdapter { throw failure }
        val descriptor = WinRTDelegateDescriptor(
            Guid("048c22d6-b1ab-4a17-a963-953584dd7c52"),
            listOf(WinRTDelegateValueKind.STRUCT),
            WinRTDelegateValueKind.IINSPECTABLE,
            parameterStructAdapters = listOf(adapter),
        )
        RuntimeScope.initializeMultithreaded().use {
            WinRTInspectableComObject.inspectableBox(Any()).use { host ->
                host.createPrimaryReference().use { owner ->
                    val before = host.state.currentReferenceCount()
                    WinRTDelegateBridge.createDelegate(descriptor) { owner }.use { handle ->
                        handle.createReference().use { ref ->
                            assertSame(failure, assertFailsWith<IllegalStateException> { ref.invoke(listOf(17)) })
                        }
                    }
                    assertEquals(before, host.state.currentReferenceCount())
                }
            }
        }
    }

    @Test
    fun borrowed_string_result_is_independent_of_the_reference_frame() {
        if (!PlatformRuntime.isWindows) return
        val text = "a\u0000b"
        acquireNativeScalarScratchFrame().use { out ->
            HString.createReference(text).use { source ->
                WinRTDelegateAbiMarshaller.writeReturnValue(WinRTDelegateValueKind.HSTRING, source, out.pointer)
                assertNotEquals(source.handle, out.readPointer())
            }
            assertEquals(text, consumeOwnedHString(out.readPointer()))
        }
    }

    @Test
    fun argument_disposal_can_reenter_before_the_struct_result_is_read() {
        if (!PlatformRuntime.isWindows) return
        val disposed = mutableListOf<Int>()
        var nested: (() -> Unit)? = null
        val adapter = IntAdapter { value ->
            disposed += value
            if (value == 11) checkNotNull(nested).invoke()
        }
        val descriptor = WinRTDelegateDescriptor(
            Guid("52de1930-03fb-4a39-b0b4-2a985405576a"),
            listOf(WinRTDelegateValueKind.HSTRING, WinRTDelegateValueKind.STRUCT),
            WinRTDelegateValueKind.STRUCT,
            parameterStructAdapters = listOf(null, adapter),
            returnStructAdapter = adapter,
        )
        RuntimeScope.initializeMultithreaded().use {
            WinRTDelegateBridge.createDelegate(descriptor) { args ->
                val input = args[1] as Int
                check(args[0] == "call\u0000$input")
                input + 100
            }.use { handle ->
                handle.createReference().use { ref ->
                    nested = { assertEquals(112, ref.invoke(listOf("call\u000012", 12))) }
                    try {
                        assertEquals(111, ref.invoke(listOf("call\u000011", 11)))
                    } finally {
                        nested = null
                    }
                }
            }
        }
        assertEquals(listOf(11, 12, 112, 111), disposed)
    }

    private class IntAdapter(private val dispose: (Int) -> Unit) : NativeStructAdapter<Int> {
        override val layout = NativeStructLayout.sequential(NativeScalarFieldSpec("value", NativeStructScalarKind.INT32))
        override fun read(source: RawAddress) = PlatformAbi.readInt32(source)
        override fun write(value: Int, destination: RawAddress) = PlatformAbi.writeInt32(destination, value)
        override fun disposeAbi(source: RawAddress) = dispose(read(source))
    }

    private fun exercise(kind: WinRTDelegateValueKind, fail: Boolean) {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            val payload = Any()
            val id = Guid.fromAbiWords(0x2ace995fb9014583L, 0x02a3cbb27c614d4eL + kind.ordinal)
            val descriptor = WinRTDelegateDescriptor(id, emptyList(), kind)
            var released = 0
            WinRTInspectableComObject(
                interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList())),
                defaultInterfaceId = IID.IInspectable,
                managedValue = payload,
                cleanupAction = { released++ },
            ).use { host ->
                host.createPrimaryReference().use { owner ->
                    val baseline = host.state.currentReferenceCount()
                    // Keep an independent guard so a borrowed result cannot destroy the test's owner.
                    val guard = owner.acquireOwnedPointer().asRawAddress()
                    val before = host.state.currentReferenceCount()
                    var during = before
                    if (fail) {
                        var writeResult = true
                        val method = WinRTInspectableMethodDefinition(descriptor.functionSignature) { args ->
                            if (writeResult) {
                                PlatformAbi.writePointer(args.single() as RawAddress, owner.acquireOwnedPointer().asRawAddress())
                                writeResult = false
                            }
                            KnownHResults.E_FAIL.value
                        }
                        WinRTInspectableComObject(
                            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(
                                id, listOf(method), WinRTComInterfaceBaseKind.IUnknown,
                            )),
                            defaultInterfaceId = id,
                        ).use { fake ->
                            fake.createPrimaryReference().use { raw ->
                                WinRTDelegateReference.fromAbi(raw.acquireOwnedPointer().asRawAddress(), descriptor)!!.use { ref ->
                                    // The second failure leaves its out untouched. A reused slot must start at zero.
                                    repeat(2) { attempt ->
                                        val failure = assertFailsWith<WinRTRuntimeException> { ref.invoke(emptyList()) }
                                        assertEquals(KnownHResults.E_FAIL, failure.hResult)
                                        if (attempt == 0) during = host.state.currentReferenceCount()
                                    }
                                }
                            }
                        }
                    } else {
                        WinRTDelegateBridge.createDelegate(descriptor) { owner }.use { handle ->
                            handle.createReference().use { ref ->
                                val result = ref.invoke(emptyList())
                                during = host.state.currentReferenceCount()
                                if (kind == WinRTDelegateValueKind.OBJECT) {
                                    assertSame(payload, result)
                                } else {
                                    if (kind == WinRTDelegateValueKind.IUNKNOWN) assertIs<IUnknownReference>(result)
                                    else assertIs<IInspectableReference>(result)
                                    assertIs<ComObjectReference>(result).use { assertTrue(owner.sameIdentity(it)) }
                                }
                            }
                        }
                    }
                    val after = host.state.currentReferenceCount()
                    // Balance the guard and any leaked output before checking the
                    // observed counts, even when exercising a broken implementation.
                    repeat(after - baseline) { WinRTPlatformApi.releaseRaw(guard) }
                    assertEquals(if (fail || kind == WinRTDelegateValueKind.OBJECT) before else before + 1, during)
                    assertEquals(before, after)
                }
            }
            assertEquals(1, released)
        }
    }
}
