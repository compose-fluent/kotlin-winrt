package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@WinRTMetadataType("Test.ScopedValue", WinRTMetadataType.Kind.RuntimeClass)
@WinRTAbiContract("activation", factory = "ActivationFactory", iidLow = 1, iidHigh = 2)
private class ScopedValue private constructor(ref: IInspectableReference?) :
    WinRTObjectBase<IInspectableReference>(ref, null) {
    @WinRTAbiContract("factoryConstructor", 6, factory = "createRaw")
    constructor(first: Int, second: () -> RawAddress) : this(null) {
        error("Scoped call unexpectedly constructed a wrapper")
    }

    object ActivationFactory {
        @PublishedApi
        @WinRTAbiContract("rawFactory", 6)
        internal fun createRaw(first: Int, second: () -> RawAddress): RawAddress {
            check(first == 1)
            return second()
        }
    }
}

@WinRTMetadataType("Test.ScopedTarget", WinRTMetadataType.Kind.RuntimeClass)
private class ScopedTarget(ref: ComObjectReference) : WinRTObjectBase<ComObjectReference>(ref, null) {
    @WinRTAbiContract("default", 6, input = "inspectable")
    fun put(value: Any?) { error("Expected direct dispatch") }
}

class ScopedActivationTest {
    private val iid = Guid("ae71ba32-c4ee-4c09-9430-6e4861a882e9")

    @Test
    fun lowered_call_preserves_order_and_releases_after_failure_or_disposal() {
        val trace = mutableListOf<String>()
        val put = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) {
            trace.add("put")
            KnownHResults.E_FAIL.value
        }
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(put))),
            defaultInterfaceId = iid).use { host ->
            host.createReference(iid).use { ref ->
                val target = ScopedTarget(ref)
                fun receiver() = target.also { trace.add("receiver") }
                fun first() = 1.also { trace.add("first") }
                fun second(): () -> RawAddress {
                    trace.add("second")
                    return {
                        trace.add("activate")
                        checkNotNull(host.tryCreateDetachedReference(iid))
                    }
                }
                fun invoke() = receiver().put(ScopedValue(first(), second()))
                val baseline = host.state.currentReferenceCount()
                val failure = assertFailsWith<WinRTRuntimeException> { invoke() }
                assertEquals(KnownHResults.E_FAIL, failure.hResult)
                assertEquals(listOf("receiver", "first", "second", "activate", "put"), trace)
                assertEquals(baseline, host.state.currentReferenceCount())
                trace.clear()
                fun fail(): Int = error("argument")
                assertFailsWith<IllegalStateException> { receiver().put(ScopedValue(fail(), second())) }
                assertEquals(listOf("receiver"), trace)
                trace.clear()
                ref.close()
                assertFailsWith<WinRTObjectDisposedException> { invoke() }
                assertEquals(listOf("receiver", "first", "second", "activate"), trace)
                assertEquals(1, host.state.currentReferenceCount())
            }
        }
    }

    @Test
    fun activation_selects_the_requested_vtable_and_rolls_back_partial_outputs() {
        WinRTInspectableComObject(listOf(
            WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList()),
            WinRTInspectableInterfaceDefinition(iid, emptyList()),
        ), defaultInterfaceId = IID.IInspectable).use { value ->
            var hr = KnownHResults.S_OK.value
            val create = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) {
                PlatformAbi.writePointer(it.single() as RawAddress, checkNotNull(value.tryCreateDetachedReference(IID.IInspectable)))
                hr
            }
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(IID.IActivationFactory, listOf(create))),
                defaultInterfaceId = IID.IActivationFactory).use { factoryHost ->
                ActivationFactoryReference(checkNotNull(factoryHost.tryCreateDetachedReference(IID.IActivationFactory)).asRawComPtr()).use { factory ->
                    for (id in listOf(IID.IInspectable, iid)) {
                        val raw = if (id == iid) winRTActivateRawDefaultInterface(factory, iid.abiLowBits, iid.abiHighBits)
                            else winRTActivateRawInspectable(factory)
                        try {
                            value.createReference(id).use { assertEquals(it.pointer.asRawAddress(), raw) }
                        } finally {
                            winRTReleaseActivation(raw)
                        }
                        assertEquals(1, value.state.currentReferenceCount())
                    }
                    assertFailsWith<WinRTRuntimeException> { winRTActivateRawDefaultInterface(factory, 123, 456) }
                    assertEquals(1, value.state.currentReferenceCount())
                    hr = KnownHResults.E_FAIL.value
                    assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> {
                        winRTActivateRawInspectable(factory)
                    }.hResult)
                    assertEquals(1, value.state.currentReferenceCount())
                }
            }
        }
    }
}
