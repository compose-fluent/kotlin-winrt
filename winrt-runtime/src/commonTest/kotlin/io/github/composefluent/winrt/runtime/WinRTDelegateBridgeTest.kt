package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@WinRTProjectionInboundCallSite
private fun invokeStaticIntEventHandler(
    handler: (Any?, Int) -> Unit,
    @WinRTProjectionParameter(abiType = "System.Object") sender: Any?,
    @WinRTProjectionParameter value: Int,
): Unit = handler(sender, value).also {
    TODO("Lowered while compiling the static delegate entry test")
}

@WinRTProjectionInboundCallSite(returnAbiType = "kotlin.Int")
private fun invokeStaticIntDelegate(
    target: () -> Int,
): Int = target().also {
    TODO("Lowered while compiling the static scalar delegate entry test")
}

@WinRTProjectionInboundCallSite(returnAbiType = "kotlin.Boolean")
private fun invokeStaticBooleanDelegate(
    target: () -> Boolean,
): Boolean = target().also {
    TODO("Lowered while compiling the static boolean delegate entry test")
}

@WinRTProjectionInboundCallSite(returnAbiType = "kotlin.Long")
private fun invokeStaticLongDelegate(
    target: () -> Long,
): Long = target().also {
    TODO("Lowered while compiling the static int64 delegate entry test")
}

class WinRTDelegateBridgeTest {
    @Test
    fun callback_interface_decoding_borrows_the_same_pointer_without_retaining_it() {
        assertEquals(RawAddress.Null, WinRTDelegateBridge.borrowedInterfaceAbi(null))
        assertFailsWith<IllegalStateException> { WinRTDelegateBridge.borrowedInterfaceAbi("invalid") }
        val handle = WinRTDelegateBridge.createUnitDelegate(
            Guid("ed4220ca-a86f-49d6-a33f-f466dff3fa54"), emptyList(),
        ) {}
        var releases = 0
        handle.addCleanupAction { releases++ }
        handle.use {
            it.createReference().use { ref ->
                val pointer = ref.pointer.asRawAddress()
                assertEquals(pointer, WinRTDelegateBridge.borrowedInterfaceAbi(ref))
                assertEquals(pointer, WinRTDelegateBridge.borrowedInterfaceAbi(ref.pointer))
                assertEquals(pointer, WinRTDelegateBridge.borrowedInterfaceAbi(pointer))
                ref.invoke(emptyList())
                assertEquals(0, releases)
            }
        }
        assertEquals(1, releases)
    }

    @Test
    fun delegate_callback_survives_native_ownership_through_the_shared_binding() {
        // CsWinRT EventHandler.Do_Abi_Invoke retrieves the delegate from its CCW;
        // the native reference, rather than redundant weak wrappers, pins the target.
        var cleanupCalls = 0
        fun createCapturedDelegate(): WinRTDelegateHandle {
            val value = intArrayOf(37)
            return WinRTDelegateBridge.createDelegate(
                iid = Guid("ed4220ca-a86f-49d6-a33f-f466dff3fa54"),
                parameterKinds = emptyList(), returnKind = WinRTDelegateValueKind.INT32,
            ) { value.single() }
        }
        val handle = createCapturedDelegate()
        handle.addCleanupAction { cleanupCalls++ }
        handle.createReference().use { reference ->
            handle.releaseManagedReferenceForNativeOwnership()
            PlatformFinalization.drain()
            assertEquals(37, reference.invoke(emptyList()))
            assertEquals(37, handle.invokeForTesting(emptyList()))
            handle.createReference().use { assertEquals(reference.pointer, it.pointer) }
            assertEquals(0, cleanupCalls)
        }
        assertEquals(1, cleanupCalls)
        handle.close()
        assertEquals(1, cleanupCalls)
    }

    @Test
    fun distinct_compatibility_callback_is_not_replaced_by_the_managed_target() {
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("447d2501-64c8-4acf-b746-5f41f978bd20"),
            parameterKinds = emptyList(), returnKind = WinRTDelegateValueKind.INT32,
        )
        val callback: (List<Any?>) -> Any? = { 17 }
        val target: (List<Any?>) -> Any? = { 99 }
        val handle = WinRTDelegateHandle(descriptor, callback, target)
        var cleanupTarget: Any? = null
        // CsWinRT ComInterfaceDispatch recovers the CCW target, not a separate
        // compatibility callback. Cleanup must keep that distinction after handoff.
        handle.addCleanupAction { cleanupTarget = it }
        try {
            handle.createReference().use { reference ->
                handle.releaseManagedReferenceForNativeOwnership()
                assertEquals(17, handle.invokeForTesting(emptyList()))
                assertEquals(17, reference.invoke(emptyList()))
            }
            assertSame(target, cleanupTarget)
        } finally {
            handle.close()
        }
    }

    @Test
    fun delegate_callback_projects_borrowed_pointer_using_its_declared_type() {
        // CsWinRT ComWrappersSupport.GetRuntimeClassForTypeCreation uses the static
        // parameter type when the native runtime class is unavailable or differs.
        val type = WinRTTypeHandle("test.DelegateParameter", IID.IInspectable)
        val projected = mutableListOf<IInspectableReference>()
        val expected = DelegateObjectPayload("typed argument")
        ComWrappersSupport.registerTypedRcwFactory(type) { reference ->
            projected += reference
            expected
        }
        val descriptor = createWinRTTypedDelegateDescriptor(
            Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f"),
            WinRTDelegateValueKind.UNIT,
            arrayOf(WinRTDelegateValueKind.IINSPECTABLE),
            type,
        )
        val host = WinRTInspectableComObject.inspectableBox("payload", "test.UnknownNativeClass")
        val pointer = host.detachReference(IID.IInspectable)
        try {
            WinRTDelegateBridge.createDelegate(descriptor) { arguments ->
                assertSame(expected, arguments.single())
            }.use { delegate ->
                delegate.invokeAbiForTesting(listOf(pointer))
                delegate.createReference().use { reference ->
                    assertEquals(KnownHResults.S_OK, reference.invokeAbi(listOf(pointer)))
                }
            }
            assertTrue(projected.isNotEmpty())
            assertEquals("test.UnknownNativeClass", projected.first().getRuntimeClassName())
        } finally {
            projected.forEach { it.close() }
            WinRTPlatformApi.releaseRaw(pointer)
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    private data class DelegateObjectPayload(val value: String)

    private data class TestPoint(val x: Float, val y: Float)

    private object TestPointAdapter : NativeStructAdapter<TestPoint> {
        override val layout: NativeStructLayout = NativeStructLayout.sequential(
            NativeScalarFieldSpec("x", NativeStructScalarKind.FLOAT32),
            NativeScalarFieldSpec("y", NativeStructScalarKind.FLOAT32),
        )

        override fun read(source: RawAddress): TestPoint =
            TestPoint(
                x = PlatformAbi.readFloat(layout.slice(source, "x")),
                y = PlatformAbi.readFloat(layout.slice(source, "y")),
            )

        override fun write(value: TestPoint, destination: RawAddress) {
            PlatformAbi.writeFloat(layout.slice(destination, "x"), value.x)
            PlatformAbi.writeFloat(layout.slice(destination, "y"), value.y)
        }
    }

    @Test
    fun delegate_handle_invokes_callback_with_matching_arguments() {
        var captured: List<Any?> = emptyList()
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f"),
            parameterKinds = listOf(
                WinRTDelegateValueKind.OBJECT,
                WinRTDelegateValueKind.INT64,
                WinRTDelegateValueKind.HSTRING,
            ),
        ) { args ->
            captured = args
        }

        handle.use {
            it.invokeForTesting(listOf("sender", 42L, "payload"))
        }

        assertEquals(listOf("sender", 42L, "payload"), captured)
    }

    @Test
    fun delegate_handle_decodes_abi_arguments() {
        var captured: List<Any?> = emptyList()
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f"),
            parameterKinds = listOf(
                WinRTDelegateValueKind.OBJECT,
                WinRTDelegateValueKind.INT64,
                WinRTDelegateValueKind.HSTRING,
            ),
        ) { args ->
            captured = args
        }

        HString.create("payload").use { hString ->
            handle.use {
                it.invokeAbiForTesting(listOf(PlatformAbi.nullPointer, 42L, hString.handle))
            }
        }

        assertNull(captured[0])
        assertEquals(42L, captured[1])
        assertEquals("payload", captured[2])
    }

    @Test
    fun delegate_handle_decodes_object_argument_through_object_marshaller() {
        val payload = DelegateObjectPayload("argument")
        var captured: Any? = null
        var observed = RawAddress.Null
        var during = 0u
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f"),
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT),
        ) { args ->
            captured = args.single()
            if (!PlatformAbi.isNull(observed)) during = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(observed))
        }

        ComWrappersSupport.createCCWForObject(payload, IID.IInspectable).use { objectReference ->
            handle.use {
                it.createReference().use { reference ->
                    assertEquals(
                        KnownHResults.S_OK,
                        reference.invokeAbi(listOf(objectReference.pointer.asRawAddress())),
                    )
                    assertSame(payload, captured)
                    captured = null
                    observed = objectReference.pointer.asRawAddress()
                    val before = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(observed))
                    assertEquals(KnownHResults.S_OK, reference.invokeAbi(listOf(objectReference)))
                    assertEquals(before + 1u, during)
                    assertEquals(before, WinRTInspectableComObject.tryProbeReferenceCount(observed))
                    assertSame(payload, captured)
                    captured = null
                    during = 0u
                    assertEquals(KnownHResults.S_OK, reference.invokeAbi(listOf(payload)))
                    assertEquals(before, during)
                    assertEquals(before, WinRTInspectableComObject.tryProbeReferenceCount(observed))
                }
            }
        }

        assertSame(payload, captured)
    }

    @Test
    fun delegate_reference_invokes_callback_through_vtable_invoke_slot() {
        var invocationCount = 0
        var lastPayload: String? = null
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f"),
            parameterKinds = listOf(WinRTDelegateValueKind.HSTRING),
        ) { args ->
            invocationCount += 1
            lastPayload = args.single() as String?
        }

        HString.create("message").use { payload ->
            handle.use {
                it.createReference().use { reference ->
                    assertEquals(KnownHResults.S_OK, reference.invokeAbi(listOf(payload.handle)))
                }
            }
        }

        assertEquals(1, invocationCount)
        assertEquals("message", lastPayload)
    }

    @Test
    fun delegate_reference_outlives_handle_while_addrefed_reference_exists() {
        var invocationCount = 0
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f"),
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT),
        ) {
            invocationCount += 1
        }

        val reference = handle.createReference()
        handle.close()

        reference.use {
            assertEquals(KnownHResults.S_OK, it.invokeAbi(listOf(PlatformAbi.nullPointer)))
            assertTrue(it.queryInterface(IID.IUnknown).getOrThrow().sameIdentity(it))
        }

        assertEquals(1, invocationCount)
    }

    @Test
    fun delegate_reference_supports_agile_object_query_interface() {
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f"),
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT),
        ) { }

        handle.use {
            it.createReference().use { reference ->
                reference.queryInterface(IID.IAgileObject).getOrThrow().use { agile ->
                    assertTrue(agile.sameIdentity(reference))
                }
            }
        }
    }

    @Test
    fun delegate_reference_supports_inspectable_object_query_interface() {
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f"),
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT),
        ) { }

        handle.use {
            it.createReference().use { reference ->
                reference.queryInterface(IID.IInspectable).getOrThrow().use { inspectable ->
                    assertTrue(inspectable.sameIdentity(reference))
                }
            }
        }
    }

    @Test
    fun delegate_ccw_iunknown_uses_default_delegate_interface_pointer() {
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f"),
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT),
        ) { }

        handle.use {
            it.createReference().use { reference ->
                reference.queryInterface(IID.IUnknown).getOrThrow().use { unknown ->
                    assertEquals(
                        PlatformAbi.pointerKey(reference.pointer.asRawAddress()),
                        PlatformAbi.pointerKey(unknown.pointer.asRawAddress()),
                    )
                }
            }
        }
    }

    @Test
    fun delegate_reference_exposes_standard_ccw_interfaces() {
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f"),
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT),
        ) { }

        handle.use {
            it.createReference().use { reference ->
                listOf(IID.IWeakReferenceSource, IID.IMarshal, IID.IAgileObject, IID.IInspectable, IID.IPropertyValue).forEach { iid ->
                    reference.queryInterface(iid).getOrThrow().use { queried ->
                        assertTrue(queried.sameIdentity(reference))
                    }
                }
                reference.queryInterface(IID.IPropertyValue).getOrThrow().use { propertyValue ->
                    assertEquals(
                        PropertyType.OtherType,
                        ValueBoxingInterop.readPropertyType(propertyValue.pointer),
                    )
                }
            }
        }
    }

    @Test
    fun delegate_reference_supports_hidden_reference_tracker_target_query_interface() {
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f"),
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT),
        ) { }

        handle.use {
            it.createReference().use { reference ->
                reference.queryInterface(IID.IReferenceTrackerTarget).getOrThrow().use { trackerTarget ->
                    assertTrue(trackerTarget.sameIdentity(reference))
                }
            }
        }
    }

    @Test
    fun delegate_reference_supports_nullable_delegate_reference_query_interface() {
        for (borrowedCall in listOf(false, true)) {
            // CsWinRT write_reference_impl checks the out pointer and transfers an
            // independent delegate reference from its static IReference entry.
            var invocationCount = 0
            var cleaned = 0
            val delegateIid = Guid("b60074f3-125b-534e-8f9c-9769bd3f0f64")
            val managedTarget: (List<Any?>) -> Any? = {
                invocationCount += 1
                Unit
            }
            val handle = WinRTDelegateBridge.createDelegate(
                descriptor = WinRTDelegateDescriptor(
                    interfaceId = delegateIid,
                    parameterKinds = listOf(WinRTDelegateValueKind.OBJECT),
                    returnKind = WinRTDelegateValueKind.UNIT,
                ),
                callback = managedTarget,
            )
            handle.addCleanupAction { cleaned++ }

            handle.use {
                val incoming = if (borrowedCall) {
                    // A cached borrowed call follows an initial owned acquisition.
                    handle.createReference().close()
                    handle.host.beginStaticCallLease(managedTarget)
                    IUnknownReference(
                        handle.host.initialPrimaryReference().asRawComPtr(),
                        delegateIid,
                        preventReleaseOnDispose = true,
                    )
                } else {
                    it.createReference()
                }
                incoming.use { reference ->
                    val nullableDelegateIid = it.descriptor.referenceInterfaceId()
                    assertEquals(Guid("dea1e123-12ea-5cb3-b923-abe74e426d9e"), nullableDelegateIid)
                    reference.queryInterface(nullableDelegateIid).getOrThrow().use { nullableDelegate ->
                        assertTrue(nullableDelegate.sameIdentity(reference))
                        assertEquals(
                            KnownHResults.E_POINTER,
                            HResult(ComVtableInvoker.invokeArgs(
                                instance = nullableDelegate.pointer,
                                slot = IInspectableVftblSlots.FirstCustom,
                                arg0 = RawAddress.Null,
                            )),
                        )
                        PlatformAbi.confinedScope().use { scope ->
                            val valueOut = PlatformAbi.allocatePointerSlot(scope)
                            val hr = ComVtableInvoker.invokeArgs(
                                instance = nullableDelegate.pointer,
                                slot = IInspectableVftblSlots.FirstCustom,
                                arg0 = valueOut,
                            )
                            HResult(hr).requireSuccess()
                            val delegatePointer = PlatformAbi.readPointer(valueOut)
                            assertEquals(reference.pointer.asRawAddress(), delegatePointer)
                            WinRTDelegateReference(delegatePointer, it.descriptor).use { value ->
                                nullableDelegate.close()
                                reference.close()
                                // A returned Value may escape the borrowed call. Its native
                                // reference must pin the target when that call completes.
                                if (borrowedCall) handle.host.endStaticCallLease(managedTarget)
                                handle.close()
                                assertEquals(0, cleaned)
                                value.invokeAbi(listOf(PlatformAbi.nullPointer)).requireSuccess()
                            }
                            assertEquals(1, cleaned)
                        }
                    }
                }
            }

            assertEquals(1, invocationCount)
            assertEquals(1, cleaned)
        }
    }

    @Test
    fun delegate_inspectable_get_iids_returns_com_task_allocated_interfaces() {
        val delegateIid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f")
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = delegateIid,
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT),
        ) { }

        handle.use {
            it.createReference().use { reference ->
                reference.queryInterface(IID.IInspectable).getOrThrow().use { inspectable ->
                    PlatformAbi.confinedScope().use { scope ->
                        val firstCountOut = PlatformAbi.allocateInt32Slot(scope)
                        val firstIdsOut = PlatformAbi.allocatePointerSlot(scope)
                        val firstHr = ComVtableInvoker.invokeArgs(
                            instance = inspectable.pointer,
                            slot = IInspectableVftblSlots.GetIids,
                            arg0 = firstCountOut,
                            arg1 = firstIdsOut,
                        )
                        HResult(firstHr).requireSuccess()
                        val firstIds = PlatformAbi.readPointer(firstIdsOut)
                        try {
                            val count = PlatformAbi.readInt32(firstCountOut)
                            val iids = (0 until count).map { index ->
                                PlatformAbi.readGuid(
                                    PlatformAbi.slice(
                                        firstIds,
                                        index.toLong() * Guid.BYTE_SIZE,
                                        Guid.BYTE_SIZE.toLong(),
                                    ),
                                )
                            }
                            // Mirrors .cswinrt/src/WinRT.Runtime/ComWrappersSupport.cs GetInterfaceTableEntries:
                            // delegate IID, IPropertyValue, IReference<TDelegate>, then the standard CCW suffix.
                            assertEquals(
                                listOf(
                                    delegateIid,
                                    IID.IPropertyValue,
                                    ParameterizedInterfaceId.createFromParameterizedInterface(
                                        IID.IReference,
                                        WinRTTypeSignature.delegate(delegateIid),
                                    ),
                                    IID.IStringable,
                                    IID.ICustomPropertyProvider,
                                    IID.IWeakReferenceSource,
                                    IID.IMarshal,
                                    IID.IAgileObject,
                                    IID.IInspectable,
                                    IID.IUnknown,
                                ),
                                iids,
                            )
                        } finally {
                            WinRTPlatformApi.coTaskMemFreeRaw(firstIds)
                        }

                        val secondCountOut = PlatformAbi.allocateInt32Slot(scope)
                        val secondIdsOut = PlatformAbi.allocatePointerSlot(scope)
                        val secondHr = ComVtableInvoker.invokeArgs(
                            instance = inspectable.pointer,
                            slot = IInspectableVftblSlots.GetIids,
                            arg0 = secondCountOut,
                            arg1 = secondIdsOut,
                        )
                        HResult(secondHr).requireSuccess()
                        val secondIds = PlatformAbi.readPointer(secondIdsOut)
                        try {
                            assertNotEquals(0L, PlatformAbi.pointerKey(secondIds))
                        } finally {
                            WinRTPlatformApi.coTaskMemFreeRaw(secondIds)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun delegate_inspectable_query_returns_explicit_inspectable_entry() {
        val delegateIid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53e")
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = delegateIid,
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT),
        ) { }

        handle.use {
            it.createReference().use { reference ->
                reference.queryInterface(IID.IInspectable).getOrThrow().use { inspectable ->
                    reference.queryInterface(IID.IStringable).getOrThrow().use { stringable ->
                        assertNotEquals(
                            PlatformAbi.pointerKey(stringable.pointer),
                            PlatformAbi.pointerKey(inspectable.pointer),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun dispatcher_queue_handler_instances_share_vtable_callbacks() {
        val first = WinRTDelegateBridge.createUnitDelegate(
            iid = IID.DispatcherQueueHandler,
            parameterKinds = emptyList(),
        ) { }
        val second = WinRTDelegateBridge.createUnitDelegate(
            iid = IID.DispatcherQueueHandler,
            parameterKinds = emptyList(),
        ) { }

        first.use { firstHandle ->
            second.use { secondHandle ->
                firstHandle.createReference().use { firstReference ->
                    secondHandle.createReference().use { secondReference ->
                        assertNotEquals(
                            PlatformAbi.pointerKey(firstReference.pointer),
                            PlatformAbi.pointerKey(secondReference.pointer),
                        )

                        val firstVtable = PlatformAbi.readPointer(firstReference.pointer.asRawAddress())
                        val secondVtable = PlatformAbi.readPointer(secondReference.pointer.asRawAddress())

                        assertEquals(
                            PlatformAbi.pointerKey(firstVtable),
                            PlatformAbi.pointerKey(secondVtable),
                        )
                        assertEquals(
                            PlatformAbi.pointerKey(PlatformAbi.readPointerAt(firstVtable, WinRTDelegateVftblSlots.Invoke)),
                            PlatformAbi.pointerKey(PlatformAbi.readPointerAt(secondVtable, WinRTDelegateVftblSlots.Invoke)),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun delegate_instances_with_same_interface_share_vtable_callbacks() {
        val delegateIid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc540")
        val first = WinRTDelegateBridge.createUnitDelegate(
            iid = delegateIid,
            parameterKinds = listOf(WinRTDelegateValueKind.INT32),
        ) { }
        val second = WinRTDelegateBridge.createUnitDelegate(
            iid = delegateIid,
            parameterKinds = listOf(WinRTDelegateValueKind.INT32),
        ) { }

        first.use { firstHandle ->
            second.use { secondHandle ->
                firstHandle.createReference().use { firstReference ->
                    secondHandle.createReference().use { secondReference ->
                        val firstVtable = PlatformAbi.readPointer(firstReference.pointer.asRawAddress())
                        val secondVtable = PlatformAbi.readPointer(secondReference.pointer.asRawAddress())

                        assertEquals(
                            PlatformAbi.pointerKey(firstVtable),
                            PlatformAbi.pointerKey(secondVtable),
                        )
                        assertEquals(
                            PlatformAbi.pointerKey(PlatformAbi.readPointerAt(firstVtable, WinRTDelegateVftblSlots.Invoke)),
                            PlatformAbi.pointerKey(PlatformAbi.readPointerAt(secondVtable, WinRTDelegateVftblSlots.Invoke)),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun delegate_instances_with_shared_template_invoke_their_own_callbacks() {
        val delegateIid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc543")
        var firstValue = 0
        var secondValue = 0
        val first = WinRTDelegateBridge.createUnitDelegate(
            iid = delegateIid,
            parameterKinds = listOf(WinRTDelegateValueKind.INT32),
        ) { arguments ->
            firstValue = arguments.single() as Int
        }
        val second = WinRTDelegateBridge.createUnitDelegate(
            iid = delegateIid,
            parameterKinds = listOf(WinRTDelegateValueKind.INT32),
        ) { arguments ->
            secondValue = arguments.single() as Int
        }

        first.use { firstHandle ->
            second.use { secondHandle ->
                firstHandle.createReference().use { reference ->
                    reference.invokeAbi(listOf(11)).requireSuccess()
                }
                secondHandle.createReference().use { reference ->
                    reference.invokeAbi(listOf(22)).requireSuccess()
                }
            }
        }

        assertEquals(11, firstValue)
        assertEquals(22, secondValue)
    }

    @Test
    fun delegate_vtable_routes_scalar_invocation_to_raw_word_handler() {
        val delegateIid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc5f0")
        var captured = 0
        WinRTDelegateBridge.createUnitDelegateRaw(
            iid = delegateIid,
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
            callback = { error("Compatibility callback path must not run for scalar delegate carriers.") },
            rawWordCallback = ComRawWordCallback { senderWord, valueWord, _, _, _, _, _ ->
                assertEquals(0L, senderWord)
                captured = valueWord.toInt()
                KnownHResults.S_OK.value
            },
        ).use { handle ->
            handle.createReference().use { reference ->
                val signature = WinRTDelegateAbiMarshaller.functionSignature(handle.descriptor)
                assertEquals(
                    KnownHResults.S_OK.value,
                    ComVtableInvoker.invokeGeneric(
                        instance = reference.pointer,
                        slot = WinRTDelegateVftblSlots.Invoke,
                        signature = signature,
                        args = longArrayOf(0L, 42L),
                    ),
                )
            }
        }
        assertEquals(42, captured)
    }

    @Test
    fun delegate_vtable_static_entry_recovers_the_exact_managed_target() {
        val delegateIid = Guid("66d14639-2616-4a28-832b-6f5b24981567")
        var captured = 0
        val target: (Any?, Int) -> Unit = { _, value -> captured = value }
        WinRTDelegateBridge.createUnitDelegateStatic(
            iid = delegateIid,
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
            managedTarget = target,
            abiEntryPoint = winRTProjectionInboundEntryPoint(::invokeStaticIntEventHandler),
            callback = { error("Compatibility callback path must not run for a static delegate entry.") },
        ).use { handle ->
            handle.createReference().use { reference ->
                reference.invokeAbi(listOf(null, 42)).requireSuccess()
            }
        }

        assertEquals(42, captured)
    }

    @Test
    fun delegate_instances_with_shared_static_template_recover_their_own_managed_targets() {
        val delegateIid = Guid("66d14639-2616-4a28-832b-6f5b24981568")
        val entryPoint = winRTProjectionInboundEntryPoint(::invokeStaticIntEventHandler)
        var firstValue = 0
        var secondValue = 0
        val firstTarget: (Any?, Int) -> Unit = { _, value -> firstValue = value }
        val secondTarget: (Any?, Int) -> Unit = { _, value -> secondValue = value }
        val first = WinRTDelegateBridge.createUnitDelegateStatic(
            iid = delegateIid,
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
            managedTarget = firstTarget,
            abiEntryPoint = entryPoint,
            callback = { error("Compatibility callback path must not run for a static delegate entry.") },
        )
        val second = WinRTDelegateBridge.createUnitDelegateStatic(
            iid = delegateIid,
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
            managedTarget = secondTarget,
            abiEntryPoint = entryPoint,
            callback = { error("Compatibility callback path must not run for a static delegate entry.") },
        )

        first.use { firstHandle ->
            second.use { secondHandle ->
                firstHandle.createReference().use { reference ->
                    reference.invokeAbi(listOf(null, 31)).requireSuccess()
                }
                secondHandle.createReference().use { reference ->
                    reference.invokeAbi(listOf(null, 47)).requireSuccess()
                }
            }
        }

        assertEquals(31, firstValue)
        assertEquals(47, secondValue)
    }

    @Test
    fun callback_free_static_delegate_entry_writes_scalar_return() {
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("66d14639-2616-4a28-832b-6f5b24981569"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.INT32,
        )
        val entryPoint = winRTProjectionInboundEntryPoint(::invokeStaticIntDelegate)
        WinRTDelegateBridge.createDelegateStatic(
            descriptor = descriptor,
            managedTarget = { 42 },
            abiEntryPoint = entryPoint,
        ).use { handle ->
            assertFailsWith<IllegalStateException> { handle.invokeForTesting(emptyList()) }
            handle.createReference().use { reference ->
                handle.releaseManagedReferenceForNativeOwnership()
                assertFailsWith<IllegalStateException> { handle.invokeForTesting(emptyList()) }
                assertEquals(42, reference.invoke(emptyList()))
            }
        }
    }

    @Test
    fun callback_free_static_delegate_entry_maps_target_failure_to_hresult() {
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("66d14639-2616-4a28-832b-6f5b2498156a"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.INT32,
        )
        val entryPoint = winRTProjectionInboundEntryPoint(::invokeStaticIntDelegate)
        WinRTDelegateBridge.createDelegateStatic(
            descriptor = descriptor,
            managedTarget = { throw WinRTAccessDeniedException("denied", KnownHResults.E_ACCESSDENIED) },
            abiEntryPoint = entryPoint,
        ).use { handle ->
            handle.createReference().use { reference ->
                assertEquals(
                    KnownHResults.E_ACCESSDENIED,
                    assertFailsWith<WinRTAccessDeniedException> {
                        reference.invoke(emptyList())
                    }.hResult,
                )
            }
        }
    }

    @Test
    fun callback_free_static_delegate_entry_supports_boolean_and_int64_carriers() {
        val booleanDescriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("66d14639-2616-4a28-832b-6f5b2498156b"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.BOOLEAN,
        )
        val longDescriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("66d14639-2616-4a28-832b-6f5b2498156c"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.INT64,
        )

        WinRTDelegateBridge.createDelegateStatic(
            descriptor = booleanDescriptor,
            managedTarget = { true },
            abiEntryPoint = winRTProjectionInboundEntryPoint(::invokeStaticBooleanDelegate),
        ).use { handle ->
            handle.createReference().use { reference ->
                assertEquals(true, reference.invoke(emptyList()))
            }
        }

        val expectedLong = Long.MIN_VALUE + 1234L
        WinRTDelegateBridge.createDelegateStatic(
            descriptor = longDescriptor,
            managedTarget = { expectedLong },
            abiEntryPoint = winRTProjectionInboundEntryPoint(::invokeStaticLongDelegate),
        ).use { handle ->
            handle.createReference().use { reference ->
                assertEquals(expectedLong, reference.invoke(emptyList()))
            }
        }
    }

    @Test
    fun callback_free_static_delegate_lifecycle_rejects_new_references_after_handle_close() {
        var invocationCount = 0
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("66d14639-2616-4a28-832b-6f5b2498156d"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.INT32,
        )
        val handle = WinRTDelegateBridge.createDelegateStatic(
            descriptor = descriptor,
            managedTarget = {
                invocationCount += 1
                7
            },
            abiEntryPoint = winRTProjectionInboundEntryPoint(::invokeStaticIntDelegate),
        )
        val reference = handle.createReference()

        handle.close()

        assertFailsWith<WinRTObjectDisposedException> {
            handle.createReference()
        }
        assertTrue(PlatformAbi.isNull(handle.tryAcquireMarshalingReference()))
        assertEquals(7, reference.invoke(emptyList()))
        assertEquals(1, invocationCount)

        reference.close()

        assertTrue(reference.isDisposed)
        assertFailsWith<WinRTObjectDisposedException> {
            reference.invoke(emptyList())
        }
    }

    @Test
    fun delegate_argument_uses_full_cswinrt_style_ccw() {
        val delegateIid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc541")
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = delegateIid,
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        val delegateReferenceIid = ParameterizedInterfaceId.createFromParameterizedInterface(
            IID.IReference,
            WinRTTypeSignature.delegate(delegateIid),
        )
        var invocationCount = 0

        WinRTDelegateBridge.createDelegateArgument(
            iid = delegateIid,
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
            callback = {
                invocationCount += 1
                Unit
            },
        ).use { marshaler ->
            assertNotEquals(0L, PlatformAbi.pointerKey(marshaler.abi))
            assertEquals(
                KnownHResults.S_OK,
                HResult(
                    ComVtableInvoker.invokeGeneric(
                        instance = marshaler.abi.asRawComPtr(),
                        slot = WinRTDelegateVftblSlots.Invoke,
                        signature = WinRTDelegateAbiMarshaller.functionSignature(descriptor),
                        args = LongArray(0),
                    ),
                ),
            )
            IUnknownReference(
                pointer = marshaler.abi.asRawComPtr(),
                interfaceId = delegateIid,
                preventReleaseOnDispose = true,
            ).use { borrowed ->
                listOf(
                    IID.IPropertyValue,
                    delegateReferenceIid,
                    IID.IStringable,
                    IID.ICustomPropertyProvider,
                    IID.IWeakReferenceSource,
                    IID.IMarshal,
                    IID.IAgileObject,
                    IID.IInspectable,
                ).forEach { iid ->
                    borrowed.queryInterface(iid).getOrThrow().use { queried ->
                        assertTrue(queried.sameIdentity(borrowed))
                    }
                }
                borrowed.queryInterface(IID.IPropertyValue).getOrThrow().use { propertyValue ->
                    assertEquals(
                        PropertyType.OtherType,
                        ValueBoxingInterop.readPropertyType(propertyValue.pointer),
                    )
                }
                borrowed.queryInterface(delegateReferenceIid).getOrThrow().use { referenceValue ->
                    PlatformAbi.confinedScope().use { scope ->
                        val valueOut = PlatformAbi.allocatePointerSlot(scope)
                        val hr = ComVtableInvoker.invokeArgs(
                            instance = referenceValue.pointer,
                            slot = IInspectableVftblSlots.FirstCustom,
                            arg0 = valueOut,
                        )
                        HResult(hr).requireSuccess()
                        WinRTDelegateReference(PlatformAbi.readPointer(valueOut), descriptor).use { delegateReference ->
                            assertEquals(KnownHResults.S_OK, delegateReference.invokeAbi(emptyList()))
                        }
                    }
                }
            }
        }

        assertEquals(2, invocationCount)
    }

    @Test
    fun delegate_argument_inspectable_get_iids_matches_reference_order() {
        val delegateIid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc542")
        val delegateReferenceIid = ParameterizedInterfaceId.createFromParameterizedInterface(
            IID.IReference,
            WinRTTypeSignature.delegate(delegateIid),
        )

        WinRTDelegateBridge.createDelegateArgument(
            iid = delegateIid,
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
            callback = { Unit },
        ).use { marshaler ->
            IUnknownReference(
                pointer = marshaler.abi.asRawComPtr(),
                interfaceId = delegateIid,
                preventReleaseOnDispose = true,
            ).asInspectable().use { inspectable ->
                PlatformAbi.confinedScope().use { scope ->
                    val countOut = PlatformAbi.allocateInt32Slot(scope)
                    val idsOut = PlatformAbi.allocatePointerSlot(scope)
                    val hr = ComVtableInvoker.invokeArgs(
                        instance = inspectable.pointer,
                        slot = IInspectableVftblSlots.GetIids,
                        arg0 = countOut,
                        arg1 = idsOut,
                    )
                    HResult(hr).requireSuccess()
                    val ids = PlatformAbi.readPointer(idsOut)
                    try {
                        val count = PlatformAbi.readInt32(countOut)
                        val iids = (0 until count).map { index ->
                            PlatformAbi.readGuid(
                                PlatformAbi.slice(
                                    ids,
                                    index.toLong() * Guid.BYTE_SIZE,
                                    Guid.BYTE_SIZE.toLong(),
                                ),
                            )
                        }
                        assertEquals(
                            listOf(
                                delegateIid,
                                IID.IPropertyValue,
                                delegateReferenceIid,
                                IID.IStringable,
                                IID.ICustomPropertyProvider,
                                IID.IWeakReferenceSource,
                                IID.IMarshal,
                                IID.IAgileObject,
                                IID.IInspectable,
                                IID.IUnknown,
                            ),
                            iids,
                        )
                    } finally {
                        WinRTPlatformApi.coTaskMemFreeRaw(ids)
                    }
                }
            }
        }
    }

    @Test
    fun delegate_invoke_rejects_a_missing_result_before_running_the_callback() {
        val descriptor = createWinRTDelegateDescriptor(
            Guid("e7879768-1c43-42a3-8bee-d4de96a196b7"),
            WinRTDelegateValueKind.INT32,
            WinRTDelegateValueKind.OBJECT,
        )
        WinRTDelegateBridge.createDelegate(descriptor) { error("Unexpected callback") }.use { handle ->
            handle.createReference().use { reference ->
                val hr = ComVtableInvoker.invokeArgs(
                    reference.pointer, WinRTDelegateVftblSlots.Invoke, RawAddress.Null, RawAddress.Null,
                )
                assertEquals(KnownHResults.E_POINTER, HResult(hr))
            }
        }
    }

    @Test
    fun delegate_invoke_keeps_the_result_after_both_array_slots_when_the_reader_changes() {
        val kinds = arrayOf(WinRTDelegateValueKind.UINT8_ARRAY)
        val descriptor = WinRTDelegateDescriptor(
            Guid("5205fe5d-8f7b-401d-b1c4-b553b3de329d"), kinds.asList(), WinRTDelegateValueKind.INT32,
        )
        kinds[0] = WinRTDelegateValueKind.INT32
        WinRTDelegateBridge.createDelegate(descriptor) { (it.single() as Int) + 37 }.use { handle ->
            handle.createReference().use { reference ->
                PlatformAbi.confinedScope().use { scope ->
                    val out = PlatformAbi.allocateInt64Slot(scope)
                    val hr = ComVtableInvoker.invokeArgs(
                        reference.pointer, WinRTDelegateVftblSlots.Invoke, 0, RawAddress.Null, out,
                    )
                    HResult(hr).requireSuccess()
                    assertEquals(37, PlatformAbi.readInt32(out))
                }
            }
        }
    }

    @Test
    fun delegate_invoke_returns_callback_hresult_instead_of_throwing_across_abi() {
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f"),
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT),
        ) {
            throw WinRTAccessDeniedException("denied", KnownHResults.E_ACCESSDENIED)
        }

        handle.use {
            it.createReference().use { reference ->
                assertEquals(KnownHResults.E_ACCESSDENIED, reference.invokeAbi(listOf(PlatformAbi.nullPointer)))
            }
        }
    }

    @Test
    fun delegate_invoke_maps_unexpected_callback_failure_to_e_fail() {
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f"),
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT),
        ) {
            error("boom")
        }

        handle.use {
            it.createReference().use { reference ->
                assertEquals(KnownHResults.E_FAIL, reference.invokeAbi(listOf(PlatformAbi.nullPointer)))
            }
        }
    }

    @Test
    fun delegate_descriptor_can_render_parameterized_typed_event_signature() {
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f"),
            parameterKinds = listOf(
                WinRTDelegateValueKind.OBJECT,
                WinRTDelegateValueKind.OBJECT,
            ),
        )

        val signature = descriptor.typedEventHandlerSignature(
            genericDelegateIid = descriptor.interfaceId,
            WinRTTypeSignature.object_(),
            WinRTTypeSignature.runtimeClass(
                "Microsoft.UI.Xaml.ResourceManagerRequestedEventArgs",
                WinRTTypeSignature.guid("c35f4cf1-fcd6-5c6b-9be2-4cfaefb68b2a"),
            ),
        )

        assertTrue(signature.render().startsWith("pinterface("))
    }

    @Test
    fun delegate_descriptor_caches_closed_reference_interface_id() {
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("b60074f3-125b-534e-8f9c-9769bd3f0f64"),
            parameterKinds = emptyList(),
        )

        val referenceInterfaceId = descriptor.referenceInterfaceId

        assertEquals(Guid("dea1e123-12ea-5cb3-b923-abe74e426d9e"), referenceInterfaceId)
        assertSame(referenceInterfaceId, descriptor.referenceInterfaceId)
        assertSame(referenceInterfaceId, descriptor.referenceInterfaceId())
    }

    @Test
    fun closed_delegate_handle_rejects_invocation() {
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f"),
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT),
        ) { }

        handle.close()
        assertFailsWith<IllegalStateException> {
            handle.invokeForTesting(listOf("sender"))
        }
    }

    @Test
    fun delegate_reference_decodes_string_return_value_from_native_delegate() {
        val handle = WinRTDelegateBridge.createDelegate(
            iid = Guid("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"),
            parameterKinds = listOf(WinRTDelegateValueKind.INT32),
            returnKind = WinRTDelegateValueKind.HSTRING,
        ) { args ->
            "value-${args.single() as Int}"
        }

        handle.use {
            it.createReference().use { reference ->
                assertEquals("value-42", reference.invoke(listOf(42)))
            }
        }
    }

    @Test
    fun delegate_reference_tracker_target_tracks_reference_tracker_refs() {
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f"),
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT),
        ) { }

        handle.use {
            it.createReference().use { reference ->
                reference.queryInterface(IID.IReferenceTrackerTarget).getOrThrow().use { trackerTarget ->
                    assertEquals(
                        1,
                        ComVtableInvoker.invoke(
                            trackerTarget.pointer,
                            ReferenceTrackerTargetVftblSlots.AddRefFromReferenceTracker,
                        ),
                    )
                    assertEquals(
                        2,
                        ComVtableInvoker.invoke(
                            trackerTarget.pointer,
                            ReferenceTrackerTargetVftblSlots.AddRefFromReferenceTracker,
                        ),
                    )
                    assertEquals(
                        1,
                        ComVtableInvoker.invoke(
                            trackerTarget.pointer,
                            ReferenceTrackerTargetVftblSlots.ReleaseFromReferenceTracker,
                        ),
                    )
                    assertEquals(
                        0,
                        ComVtableInvoker.invoke(
                            trackerTarget.pointer,
                            ReferenceTrackerTargetVftblSlots.ReleaseFromReferenceTracker,
                        ),
                    )
                }
            }
        }
    }

    @Test
    fun delegate_reference_decodes_object_return_value_through_object_marshaller() {
        val payload = DelegateObjectPayload("return")
        val handle = WinRTDelegateBridge.createDelegate(
            iid = Guid("abababab-abab-abab-abab-abababababab"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.OBJECT,
        ) {
            payload
        }

        handle.use {
            it.createReference().use { reference ->
                assertSame(payload, reference.invoke(emptyList()))
            }
        }
    }

    @Test
    fun delegate_reference_decodes_boolean_and_uint32_return_values_from_native_delegate() {
        val boolHandle = WinRTDelegateBridge.createDelegate(
            iid = Guid("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"),
            parameterKinds = listOf(WinRTDelegateValueKind.INT32),
            returnKind = WinRTDelegateValueKind.BOOLEAN,
        ) { args ->
            (args.single() as Int) > 0
        }
        val uintHandle = WinRTDelegateBridge.createDelegate(
            iid = Guid("cccccccc-cccc-cccc-cccc-cccccccccccc"),
            parameterKinds = listOf(WinRTDelegateValueKind.INT32),
            returnKind = WinRTDelegateValueKind.UINT32,
        ) { args ->
            ((args.single() as Int) + 10).toUInt()
        }

        boolHandle.use {
            it.createReference().use { reference ->
                assertEquals(true, reference.invoke(listOf(1)))
            }
        }
        uintHandle.use {
            it.createReference().use { reference ->
        assertEquals(15u, reference.invoke(listOf(5)))
            }
        }
    }

    @Test
    fun delegate_descriptor_supports_guid_and_struct_abi_shapes() {
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("dddddddd-dddd-dddd-dddd-dddddddddddd"),
            parameterKinds = listOf(WinRTDelegateValueKind.GUID, WinRTDelegateValueKind.STRUCT),
            returnKind = WinRTDelegateValueKind.STRUCT,
            parameterStructAdapters = listOf(null, TestPointAdapter),
            returnStructAdapter = TestPointAdapter,
        )

        val signature = WinRTDelegateAbiMarshaller.functionSignature(descriptor)
        assertEquals(
            listOf(
                ComAbiValueKind.Struct(NativeAbiLayout.GUID),
                ComAbiValueKind.Struct(TestPointAdapter.layout.abiLayout),
                ComAbiValueKind.Pointer,
            ),
            signature.explicitParameterKinds,
        )

        val id = Guid("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val point = TestPoint(1.5f, 2.5f)
        PlatformAbi.confinedScope().use { scope ->
            val idAbi = PlatformAbi.allocateBytes(scope, Guid.BYTE_SIZE.toLong())
            PlatformAbi.writeGuid(idAbi, id)
            val pointAbi = PlatformAbi.allocateBytes(scope, TestPointAdapter.layout.sizeBytes)
            TestPointAdapter.write(point, pointAbi)

            assertEquals(listOf(id, point), WinRTDelegateAbiMarshaller.decodeArguments(descriptor, listOf(idAbi, pointAbi)))

            val resultOut = WinRTDelegateAbiMarshaller.allocateReturnOut(descriptor, scope)
            WinRTDelegateAbiMarshaller.writeReturnValue(descriptor, TestPoint(3.5f, 4.5f), resultOut)

            assertEquals(TestPoint(3.5f, 4.5f), WinRTDelegateAbiMarshaller.decodeReturnValue(descriptor, resultOut))
        }
    }

    @Test
    fun delegate_reference_invokes_struct_signature_with_natural_ffm_alignment() {
        val handle = WinRTDelegateBridge.createDelegate(
            iid = Guid("f0f0f0f0-f0f0-f0f0-f0f0-f0f0f0f0f0f0"),
            parameterKinds = listOf(WinRTDelegateValueKind.STRUCT),
            returnKind = WinRTDelegateValueKind.STRUCT,
            parameterStructAdapters = listOf(TestPointAdapter),
            returnStructAdapter = TestPointAdapter,
        ) { args ->
            val point = args.single() as TestPoint
            TestPoint(point.x + 1.0f, point.y + 1.0f)
        }

        handle.use {
            it.createReference().use { reference ->
                assertEquals(TestPoint(2.5f, 3.5f), reference.invoke(listOf(TestPoint(1.5f, 2.5f))))
            }
        }
    }

    @Test
    fun delegate_struct_parameters_round_trip_register_and_indirect_sizes() {
        // CsWinRT code_writers.h write_abi_parameter emits typed structs; Win64
        // passes only 1/2/4/8-byte aggregates directly, including for callbacks.
        for (size in listOf(1, 2, 3, 4, 7, 8, 9, 16)) {
            val adapter = object : NativeStructAdapter<List<Byte>> {
                override val layout = NativeStructLayout.sequential(
                    *Array(size) { NativeScalarFieldSpec("b$it", NativeStructScalarKind.INT8) },
                )
                override fun read(source: RawAddress): List<Byte> =
                    List(size) { PlatformAbi.readInt8(layout.slice(source, "b$it")) }
                override fun write(value: List<Byte>, destination: RawAddress) {
                    value.forEachIndexed { index, byte ->
                        PlatformAbi.writeInt8(layout.slice(destination, "b$index"), byte)
                    }
                }
            }
            val input = List(size) { (0x91 + it * 7).toByte() }
            WinRTDelegateBridge.createDelegate(
                iid = Guid("527d41ce-d70e-49f9-91ca-56dd09a64191"),
                parameterKinds = listOf(WinRTDelegateValueKind.STRUCT),
                returnKind = WinRTDelegateValueKind.STRUCT,
                parameterStructAdapters = listOf(adapter),
                returnStructAdapter = adapter,
            ) { arguments ->
                assertEquals(input, arguments.single(), "$size-byte inbound struct")
                input.reversed()
            }.use { handle ->
                handle.createReference().use { reference ->
                    assertEquals(input.reversed(), reference.invoke(listOf(input)), "$size-byte result")
                }
            }

            // A pointer followed by a 7-byte struct carries two addresses on Win64.
            // At 8 bytes the second argument carries the value itself.
            if (size == 7 || size == 8) {
                val arguments = listOf<Any?>("a\u0000b", input)
                var received: List<Any?>? = null
                WinRTDelegateBridge.createDelegate(
                    iid = Guid("527d41ce-d70e-49f9-91ca-56dd09a64192"),
                    parameterKinds = listOf(WinRTDelegateValueKind.HSTRING, WinRTDelegateValueKind.STRUCT),
                    returnKind = WinRTDelegateValueKind.UNIT,
                    parameterStructAdapters = listOf(null, adapter),
                ) { values ->
                    received = values
                    Unit
                }.use { handle -> handle.createReference().use { it.invoke(arguments) } }
                assertEquals(arguments, received, "$size-byte struct after HSTRING")
            }
        }
    }

    @Test
    fun delegate_descriptor_expands_uint8_array_parameters() {
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee"),
            parameterKinds = listOf(WinRTDelegateValueKind.UINT8_ARRAY),
            returnKind = WinRTDelegateValueKind.UNIT,
        )

        assertEquals(
            listOf(ComAbiValueKind.Int32, ComAbiValueKind.Pointer),
            WinRTDelegateAbiMarshaller.functionSignature(descriptor).explicitParameterKinds,
        )

        val values = arrayOf(1.toUByte(), 2.toUByte(), 255.toUByte())
        WinRTDelegateAbiMarshaller.encodeArgumentsLease(descriptor, listOf(values)).use { encoded ->
            assertEquals(2, encoded.values.size)
            assertEquals(3, encoded.values[0])
            assertEquals(values.toList(), (WinRTDelegateAbiMarshaller.decodeArguments(descriptor, encoded.values).single() as Array<*>).toList())
        }
    }
}
