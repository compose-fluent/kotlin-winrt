package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

private class ErasedPropertySource(override val nativeObject: ComObjectReference) : IWinRTObject {
    @get:WinRTAbiContract("inspectable", 6)
    val result: Any? get() = error("the immediate cast must call the ABI getter exactly once")
}

class PropertyValuePicTest {
    @Test
    fun typed_getter_preserves_cast_failures_and_custom_reference_ownership() {
        val iid = Guid("376ade4d-5ed2-4bb3-87ab-e26471dab22b")
        val reference = Guid("548cefbd-bc8a-5fa0-8df2-957440fc8bf4")
        var calls = 0
        var reads = 0
        val value = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            reads++
            PlatformAbi.writeInt32(args.single() as RawAddress, 789)
            0
        }
        WinRTInspectableComObject(
            listOf(WinRTInspectableInterfaceDefinition(reference, listOf(value))),
            defaultInterfaceId = reference,
            runtimeClassName = "Windows.Foundation.IReference`1<Int32>",
        ).use { custom ->
            val initial = custom.currentReferenceCount()
            val method = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                calls++
                PlatformAbi.writePointer(args.single() as RawAddress,
                    if (calls == 1) RawAddress.Null else custom.acquireReference(reference))
                0
            }
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(method)))).use { host ->
                host.createReference(iid).use { owner ->
                    val source = ErasedPropertySource(owner)
                    assertFailsWith<NullPointerException> { source.result as Int }
                    assertEquals(789, source.result as Int)
                    assertFailsWith<ClassCastException> { source.result as String }
                    assertEquals(3, calls)
                    assertEquals(2, reads)
                    assertEquals(initial, custom.currentReferenceCount())
                }
            }
        }
    }

    @Test
    fun only_canonical_system_tables_are_learned() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.getActivationFactory("Windows.Foundation.PropertyValue",
                Guid("629bdbc8-d932-4ff4-96b9-8d96c5c1e858")).getOrThrow().use { factory ->
                acquireNativeStructScratchFrame(16, 8).use { frame ->
                    fun create(): RawAddress {
                        WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(factory.pointer, 10, 12345, frame.pointer))
                        return frame.readPointerAt(0)
                    }
                    assertEquals(12345, ComWrappersSupport.projectOwnedInspectable(create(), true, true))
                    val raw = create()
                    val code = propertyRead(raw, -1, 4, frame.pointer)
                    if (code == 0) WinRTPlatformApi.releaseRaw(raw)
                    assertEquals(4, code)
                    assertEquals(12345, frame.readInt32Carrier())
                    createPropertyValueHost(12345).use { host ->
                        host.createReference(IID.IPropertyValue).use { custom ->
                            val pointer = custom.pointer.asRawAddress()
                            learnPropertyTable(pointer, queryComIdentityKey(pointer))
                            assertEquals(0, propertyRead(pointer, -1, 4, frame.pointer))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun constant_input_has_stable_terminated_storage() {
        assertEquals(RawAddress.Null, cachedInputString("", true))
        val text = "Hello\u0000世界".repeat(300)
        val handle = cachedInputString(text, true)
        assertNotEquals(RawAddress.Null, handle)
        assertEquals(handle, cachedInputString(text, true))
        assertEquals(text, NativeStringMarshaller.fromAbi(handle))
    }
}
