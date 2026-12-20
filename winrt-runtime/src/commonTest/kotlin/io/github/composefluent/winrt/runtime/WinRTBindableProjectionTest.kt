package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.assertSame
import microsoft.ui.xaml.interop.NotifyCollectionChangedAction
import microsoft.ui.xaml.interop.NotifyCollectionChangedEventArgs

class WinRTBindableProjectionTest {
    @Test
    fun object_marshaling_keeps_observable_vector_and_notifications_on_the_same_ccw() {
        // CsWinRT ComWrappersSupport.GetInterfaceTableEntries exposes IList and
        // INotifyCollectionChanged together; ItemsSourceView must not snapshot IEnumerable.
        val values = WinRTObservableList<Any?>(listOf("old"))
        val changes = mutableListOf<NotifyCollectionChangedAction>()
        WinRTObjectMarshaller.createMarshaler(values).use { marshaler ->
            IUnknownReference(marshaler.abi.asRawComPtr(), preventReleaseOnDispose = true).use { objectReference ->
                objectReference.queryInterface(IID.MUX_INotifyCollectionChanged).getOrThrow().use { notifier ->
                    assertTrue(notifier.sameIdentity(objectReference))
                    WinRTDelegateBridge.createUnitDelegate(
                        IID.MUX_NotifyCollectionChangedEventHandler,
                        listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.OBJECT),
                    ) { args ->
                        assertSame(values, args[0])
                        changes += (args[1] as NotifyCollectionChangedEventArgs).action
                    }.use { handle ->
                        handle.createReference().use { handler ->
                            val token = StandardDelegates.addEventHandler(notifier, 6, handler)
                            try {
                                WinRTBindableVectorProjection.fromAbi(objectReference).use { vector ->
                                    assertTrue(vector.nativeObject.sameIdentity(notifier))
                                    values.add("new")
                                    assertEquals(listOf("old", "new"), vector.toList())
                                    values.removeAt(0)
                                    assertEquals(listOf("new"), vector.toList())
                                    vector[0] = "replacement"
                                    assertEquals(listOf<Any?>("replacement"), values)
                                }
                            } finally {
                                StandardDelegates.removeEventHandler(notifier, 7, token)
                            }
                            values.clear()
                            assertEquals(
                                listOf(NotifyCollectionChangedAction.Add, NotifyCollectionChangedAction.Remove, NotifyCollectionChangedAction.Replace),
                                changes,
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun object_marshaling_exposes_bindable_enumeration_and_preserves_managed_identity() {
        // CsWinRT Bindable.net5.cs IEnumerable.Do_Abi_First_0 operates on the original CCW.
        val sources: List<Any> = listOf(listOf("ComboBox", 2, null), setOf("NumberBox", 3))
        sources.forEach { values ->
            WinRTObjectMarshaller.createMarshaler(values).use { marshaler ->
                IUnknownReference(marshaler.abi.asRawComPtr(), preventReleaseOnDispose = true).use { borrowed ->
                    WinRTBindableIterableProjection.fromAbi(borrowed).use { projected ->
                        assertEquals((values as Iterable<*>).toList(), projected.toList())
                    }
                    assertSame(values, WinRTObjectMarshaller.fromAbi(marshaler.abi))
                }
            }
        }
    }

    @Test
    fun bindable_iterable_helpers_round_trip_non_generic_values() {
        val values = listOf("one", 2, null)
        val marshaler = WinRTBindableIterableProjection.createMarshaler(values)
            ?: error("IBindableIterable marshaler should not be null.")

        try {
            ComObjectReference(
                marshaler.abi.asRawComPtr(),
                WinRTBindableInterfaceIds.IBindableIterable,
                preventReleaseOnDispose = true,
            ).use { borrowed ->
                WinRTBindableIterableProjection.fromAbi(borrowed.acquireOwnedPointer().asRawAddress())!!.use { projected ->
                    assertEquals(values, projected.toList())
                    assertEquals(
                        WinRTTypeHandle("kotlin.collections.Iterable<kotlin.Any?>", WinRTBindableInterfaceIds.IBindableIterable),
                        projected.primaryTypeHandle,
                    )
                }
            }
        } finally {
            marshaler.close()
        }
    }

    @Test
    fun bindable_vector_helpers_mutate_managed_list_and_project_back() {
        val managed = mutableListOf<Any?>("one", 2, null)
        val abi = WinRTBindableVectorProjection.fromManaged(managed)
        var releases = 0
        checkNotNull(WinRTInspectableComObject.findRegisteredInboundBinding(abi)).host.addCleanupAction { releases++ }
        WinRTBindableVectorProjection.fromAbi(abi)!!.use { projected ->
            projected[1] = "two"
            projected.add("three")
            assertEquals(listOf("one", "two", null, "three"), projected.toList())
        }
        assertEquals(1, releases)
        assertEquals(listOf<Any?>("one", "two", null, "three"), managed)
    }

    @Test
    fun shared_bindable_slots_use_the_receiving_view_and_cursor_until_final_release() {
        var released = 0
        fun track(reference: ComObjectReference) {
            val binding = checkNotNull(WinRTInspectableComObject.findRegisteredInboundBinding(reference.pointer.asRawAddress()))
            binding.host.addCleanupAction { released++ }
        }
        val first = mutableListOf<Any?>(null, "one")
        val second = mutableListOf<Any?>("two")
        WinRTBindableVectorReference(WinRTBindableVectorProjection.fromManaged(first)).use { left ->
            track(left)
            WinRTBindableVectorReference(WinRTBindableVectorProjection.fromManaged(second)).use { right ->
                track(right)
                left.getView().use { a ->
                    track(a)
                    right.getView().use { b ->
                        track(b)
                        assertEquals(2u, a.size())
                        assertEquals(1u, b.size())
                        second += "change"
                        assertEquals(2u, b.size())
                        assertEquals(true to 0u, a.indexOf(PlatformAbi.nullPointer))
                        assertEquals(false to 0u, b.indexOf(PlatformAbi.nullPointer))
                        assertEquals("two", WinRTBindableObjectMarshaller.fromOwnedReference(b.getAtOrNull(0u)))
                        left.asIterable().use { iterable ->
                            iterable.first().use { cursor ->
                                track(cursor)
                                iterable.first().use { other ->
                                    track(other)
                                    assertTrue(cursor.moveNext())
                                    assertEquals("one", WinRTBindableObjectMarshaller.fromOwnedReference(cursor.currentOrNull()))
                                    assertEquals(null, other.currentOrNull())
                                    assertTrue(!cursor.moveNext())
                                    assertTrue(other.hasCurrent())
                                }
                            }
                        }
                    }
                }
            }
        }
        assertEquals(6, released)
    }

    @Test
    fun unsigned_insert_index_cannot_reach_the_managed_list_as_a_negative_position() {
        val backing = mutableListOf<Any?>()
        var calls = 0
        val list = object : MutableList<Any?> by backing {
            override fun add(index: Int, element: Any?) {
                calls++
                backing.add(index, element)
            }
        }
        WinRTBindableVectorReference(WinRTBindableVectorProjection.fromManaged(list)).use { vector ->
            assertFailsWith<WinRTIndexOutOfBoundsException> { vector.insertAt(UInt.MAX_VALUE, PlatformAbi.nullPointer) }
            assertEquals(0, calls)
            vector.insertAt(0u, PlatformAbi.nullPointer)
            assertEquals(1, calls)
            assertEquals(1u, vector.size())
        }
    }

    @Test
    fun bindable_vector_hosts_expose_reference_ccw_suffix_interfaces() {
        val abi = WinRTBindableVectorProjection.fromManaged(mutableListOf<Any?>("one"))
        try {
            ComObjectReference(
                abi.asRawComPtr(),
                WinRTBindableInterfaceIds.IBindableVector,
                preventReleaseOnDispose = true,
            ).use { reference ->
                listOf(
                    IID.IStringable,
                    IID.IWeakReferenceSource,
                    IID.IMarshal,
                    IID.IAgileObject,
                    IID.IInspectable,
                    IID.IReferenceTrackerTarget,
                ).forEach { iid ->
                    reference.queryInterface(iid).getOrThrow().use { queried ->
                        assertTrue(queried.sameIdentity(reference))
                    }
                }
            }
        } finally {
            IUnknownReference(abi.asRawComPtr(), WinRTBindableInterfaceIds.IBindableVector).close()
        }
    }

    @Test
    fun bindable_object_marshaller_round_trips_plain_managed_values_and_external_inspectables() {
        val boxedValue = WinRTBindableObjectMarshaller.fromOwnedAbi(WinRTBindableObjectMarshaller.fromManaged(42))
        assertEquals(42, boxedValue)

        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = Guid("D8D45091-15A2-46A3-9177-84FAD8A5DE8A"),
                    methods = emptyList(),
                ),
            ),
            runtimeClassName = "test.RuntimeClass",
        )
        val baseline = host.currentReferenceCount()
        val inspectablePointer = host.createReference(Guid("D8D45091-15A2-46A3-9177-84FAD8A5DE8A")).use { reference ->
            reference.asInspectable().use { inspectable ->
                inspectable.acquireOwnedPointer()
            }
        }

        val projected = WinRTBindableObjectMarshaller.fromOwnedAbi(inspectablePointer.asRawAddress())
        assertTrue(projected is IWinRTObject)
        assertEquals(IID.IInspectable, projected.nativeObject.interfaceId)
        val runtimeClassName = projected.nativeObject.asInspectable().use { it.getRuntimeClassName() }
        assertEquals("test.RuntimeClass", runtimeClassName)
        (projected as AutoCloseable).close()
        projected.close()
        assertEquals(baseline, host.currentReferenceCount())
        host.releaseManagedReference()
    }

    @Test
    fun bindable_unboxing_failure_releases_owned_inputs_and_leaves_borrowed_inputs_live() {
        val definition = WinRTInspectableInterfaceDefinition(
            interfaceId = IID.NullableInt,
            methods = listOf(WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) {
                KnownHResults.E_FAIL.value
            }),
        )
        WinRTInspectableComObject(
            listOf(definition), defaultInterfaceId = IID.NullableInt,
            runtimeClassName = "Windows.Foundation.IReference`1<Int32>",
        ).use { host ->
            val pointer = host.borrowCachedInterfacePointer(IID.IInspectable)
            val baseline = host.currentReferenceCount()
            fun checkFailure(read: () -> Any?) {
                assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { read() }.hResult)
                assertEquals(baseline, host.currentReferenceCount())
            }
            checkFailure { WinRTBindableObjectMarshaller.fromBorrowedAbi(pointer) }
            WinRTPlatformApi.addRefRaw(pointer)
            checkFailure { WinRTBindableObjectMarshaller.fromOwnedAbi(pointer) }
            WinRTPlatformApi.addRefRaw(pointer)
            checkFailure {
                WinRTBindableObjectMarshaller.fromOwnedReference(IUnknownReference(pointer.asRawComPtr(), IID.IInspectable))
            }
        }
    }

    @Test
    fun bindable_object_marshaller_projects_delegate_objects_with_reference_interface() {
        var callCount = 0
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("ABABABAB-1111-2222-3333-ABABABABABAB"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = descriptor.interfaceId,
            parameterKinds = emptyList(),
        ) {
            callCount += 1
        }
        val projected = object : WinRTProjectedDelegate {
            override fun createWinRTDelegateHandle(): WinRTDelegateHandle = handle
        }
        val abi = WinRTBindableObjectMarshaller.fromManaged(projected)

        try {
            ComObjectReference(abi.asRawComPtr(), IID.IInspectable, preventReleaseOnDispose = true).use { reference ->
                reference.queryInterface(descriptor.referenceInterfaceId()).getOrThrow().use { delegateReferenceValue ->
                    PlatformAbi.confinedScope().use { scope ->
                        val valueOut = PlatformAbi.allocatePointerSlot(scope)
                        val hr = ComVtableInvoker.invokeArgs(
                            instance = delegateReferenceValue.pointer,
                            slot = IInspectableVftblSlots.FirstCustom,
                            arg0 = valueOut,
                        )
                        HResult(hr).requireSuccess()
                        WinRTDelegateReference(PlatformAbi.readPointer(valueOut), descriptor).use { delegateReference ->
                            delegateReference.invoke(emptyList())
                        }
                    }
                }
            }
            assertEquals(1, callCount)
        } finally {
            try {
                IUnknownReference(abi.asRawComPtr(), IID.IInspectable).close()
            } finally {
                handle.close()
            }
        }
    }
}
