package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import microsoft.ui.xaml.IXamlServiceProvider
import microsoft.ui.xaml.data.DataErrorsChangedEventArgs
import microsoft.ui.xaml.data.DataErrorsChangedEventHandler
import microsoft.ui.xaml.data.ICustomProperty
import microsoft.ui.xaml.data.ICustomPropertyProvider
import microsoft.ui.xaml.data.INotifyDataErrorInfo
import microsoft.ui.xaml.data.INotifyPropertyChanged
import microsoft.ui.xaml.data.PropertyChangedEventArgs
import microsoft.ui.xaml.data.PropertyChangedEventHandler
import microsoft.ui.xaml.input.CanExecuteChangedEventHandler
import microsoft.ui.xaml.input.ICommand
import microsoft.ui.xaml.interop.NotifyCollectionChangedAction
import microsoft.ui.xaml.interop.NotifyCollectionChangedEventArgs
import windows.foundation.EventRegistrationToken
import windows.foundation.IStringable

class XamlSystemProjectionRuntimeTest {
    @Test
    fun xaml_metadata_provider_xmlns_definitions_merge_in_provider_order() {
        val merged =
            mergeWinUIXamlXmlnsDefinitions(
                listOf(
                    listOf(
                        WinUIXamlXmlnsDefinition("http://schemas.microsoft.com/winfx/2006/xaml/presentation", "Microsoft.UI.Xaml"),
                    ),
                    listOf(
                        WinUIXamlXmlnsDefinition("using:WinUI3Package", "WinUI3Package"),
                    ),
                ),
            )

        assertEquals(
            listOf(
                WinUIXamlXmlnsDefinition("http://schemas.microsoft.com/winfx/2006/xaml/presentation", "Microsoft.UI.Xaml"),
                WinUIXamlXmlnsDefinition("using:WinUI3Package", "WinUI3Package"),
            ),
            merged,
        )
    }

    @Test
    fun xaml_runtime_cache_close_is_idempotent() {
        XamlSystemProjectionRuntimeHooks.closeRuntimeCaches()
        XamlSystemProjectionRuntimeHooks.closeRuntimeCaches()
    }

    @Test
    fun object_marshaler_reuses_and_balances_temporary_ccw_leases() {
        ComWrappersSupport.clearRegistriesForTests()
        val value = PlainBindableTarget("temporary")
        val first = WinRTObjectMarshaller.createMarshaler(value)
        val pointer = first.abi
        val baselineReferenceCount = WinRTInspectableComObject.tryProbeReferenceCount(pointer)
        first.close()

        assertEquals(1u, baselineReferenceCount)
        assertEquals(baselineReferenceCount, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
        repeat(32) {
            WinRTObjectMarshaller.createMarshaler(value).use { marshaler ->
                assertEquals(pointer, marshaler.abi)
                assertEquals(baselineReferenceCount, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            }
            assertEquals(baselineReferenceCount, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
        }
        ComWrappersSupport.clearRegistriesForTests()
        assertNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
    }

    @Test
    fun native_addref_outlives_temporary_object_marshaler_and_pins_managed_value() {
        val escaped = createEscapedObjectMarshalerReference()

        try {
            repeat(3) {
                PlatformFinalization.drain()
                assertNotNull(escaped.value.get())
                assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(escaped.pointer))
            }
        } finally {
            WinRTPlatformApi.releaseRaw(escaped.pointer)
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun native_publishers_can_query_the_declared_event_handler_interface_and_remove_its_token() {
        fun exercise(owner: Guid, type: KClass<*>, signature: WinRTTypeSignature, subscribe: (Any) -> Unit) {
            val expected = ParameterizedInterfaceId.createFromParameterizedInterface(
                Guid("9DE1C535-6AE1-11E0-84E1-18A905BCC53F"), signature,
            )
            var retained = RawAddress.Null
            var removed: Long? = null
            val methods = buildList {
                if (owner == IID.INotifyDataErrorInfo) add(WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { KnownHResults.E_FAIL.value })
                add(WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) { args ->
                    val queried = WinRTPlatformApi.queryInterfaceRaw(args[0] as RawAddress, expected)
                    if (queried.isSuccess) retained = queried.pointer
                    EventRegistrationToken.copyTo(EventRegistrationToken(42L), args[1] as RawAddress)
                    KnownHResults.S_OK.value
                })
                add(WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Int64) { args ->
                    removed = args[0] as Long
                    KnownHResults.S_OK.value
                })
            }
            val definition = WinRTInspectableInterfaceDefinition(owner, methods)
            WinRTInspectableComObject(listOf(definition), defaultInterfaceId = owner).use { host ->
                host.createPrimaryReference().use { source ->
                    val projection = ComWrappersSupport.createRcwForComObject(
                        source.pointer.asRawAddress(), WinRTTypeHandle(TypeNameSupport.getNameForType(type), owner), tryUseCache = false,
                    )
                    try {
                        (projection as IWinRTObject).nativeObject.use { subscribe(projection) }
                        assertFalse(PlatformAbi.isNull(retained), "$type requires $expected")
                        assertEquals(42L, removed)
                    } finally {
                        disposeComAbi(retained)
                    }
                }
            }
        }
        exercise(IID.ICommand, ICommand::class, WinRTTypeSignature.object_()) { command ->
            val handler: CanExecuteChangedEventHandler = { _, _ -> }
            (command as ICommand).addCanExecuteChanged(handler)
            command.removeCanExecuteChanged(handler)
        }
        if (!XamlProjectionConfiguration.supportsWinUIOnlyTypes) return
        val errors = WinRTTypeSignature.runtimeClass(
            "Microsoft.UI.Xaml.Data.DataErrorsChangedEventArgs", WinRTTypeSignature.guid(Guid("D026DD64-5F26-5F15-A86A-0DEC8A431796")),
        )
        exercise(IID.INotifyDataErrorInfo, INotifyDataErrorInfo::class, errors) { info ->
            val handler: DataErrorsChangedEventHandler = { _, _ -> }
            (info as INotifyDataErrorInfo).addErrorsChanged(handler)
            info.removeErrorsChanged(handler)
        }
    }

    @Test
    fun command_projection_round_trips_methods_and_event_handlers() {
        val command = TestCommand()

        ComWrappersSupport.createCCWForObject(command, IID.ICommand).use { reference ->
            val projected =
                ComWrappersSupport.createRcwForComObject(
                    reference.acquireOwnedPointer().asRawAddress(),
                    WinRTTypeHandle(TypeNameSupport.getNameForType(ICommand::class), IID.ICommand),
                ) as ICommand

            assertTrue(projected.canExecute("go"))
            assertFalse(projected.canExecute("stop"))

            projected.execute("payload")
            assertEquals(listOf<Any?>("payload"), command.executed)

            val received = mutableListOf<Pair<Any?, Any?>>()
            val handler: CanExecuteChangedEventHandler = { sender, args -> received += sender to args }
            projected.addCanExecuteChanged(handler)

            command.raise(sender = "sender", args = "args")
            assertEquals(listOf<Pair<Any?, Any?>>("sender" to "args"), received)

            projected.removeCanExecuteChanged(handler)
            command.raise(sender = "sender2", args = "args2")
            assertEquals(listOf<Pair<Any?, Any?>>("sender" to "args"), received)
        }
    }

    @Test
    fun failed_ccw_event_accessors_return_their_com_lease_and_preserve_the_primary_error() {
        var rejected = true
        var removes = 0
        val notifier = object : INotifyPropertyChanged {
            override fun addPropertyChanged(handler: PropertyChangedEventHandler) {
                if (rejected) throw WinRTIllegalStateException("add", KnownHResults.E_FAIL)
            }

            override fun removePropertyChanged(handler: PropertyChangedEventHandler) {
                removes++
                throw WinRTIllegalStateException("remove", KnownHResults.E_INVALIDARG)
            }
        }
        ComWrappersSupport.createCCWForObject(notifier, IID.MUX_INotifyPropertyChanged).use { publisher ->
            WinRTDelegateBridge.createUnitDelegate(IID.MUX_PropertyChangedEventHandler,
                listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.OBJECT)) { }.use { delegate ->
                delegate.createReference().use { caller ->
                    val pointer = caller.pointer.asRawAddress()
                    fun count() = assertNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                    val before = count()
                    assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> {
                        StandardDelegates.addEventHandler(publisher, 6, pointer)
                    }.hResult)
                    assertEquals(before, count())
                    rejected = false
                    val token = StandardDelegates.addEventHandler(publisher, 6, pointer)
                    assertEquals(before + 1u, count())
                    assertEquals(0, removes)
                    assertEquals(KnownHResults.E_INVALIDARG, assertFailsWith<WinRTRuntimeException> {
                        StandardDelegates.removeEventHandler(publisher, 7, token)
                    }.hResult)
                    StandardDelegates.removeEventHandler(publisher, 7, token)
                    assertEquals(1, removes)
                    assertEquals(before, count())
                }
            }
        }
    }

    @Test
    fun publisher_can_remove_a_subscription_after_the_last_com_reference_was_released() {
        val notifier = TestPropertyChangedNotifier()
        val id = IID.MUX_INotifyPropertyChanged
        var calls = 0
        WinRTDelegateBridge.createUnitDelegate(IID.MUX_PropertyChangedEventHandler,
            listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.OBJECT)) { calls++ }.use { callback ->
            callback.createReference().use { caller ->
                val pointer = caller.pointer.asRawAddress()
                val initial = assertNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                for (view in listOf(id, IID.WUX_INotifyPropertyChanged)) {
                    val publisher = ComWrappersSupport.createCCWForObject(notifier, id)
                    val address = publisher.pointer.asRawAddress()
                    val token = publisher.use { StandardDelegates.addEventHandler(it, 6, pointer) }
                    assertNull(WinRTInspectableComObject.tryProbeReferenceCount(address))
                    assertEquals(initial + 1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                    notifier.raise(null, PropertyChangedEventArgs(null))
                    assertEquals(1, calls)
                    ComWrappersSupport.createCCWForObject(notifier, view).use { next ->
                        StandardDelegates.removeEventHandler(next, 7, token)
                        StandardDelegates.removeEventHandler(next, 7, token)
                    }
                    assertEquals(initial, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                    notifier.raise(null, PropertyChangedEventArgs(null))
                    assertEquals(1, calls)
                    calls = 0
                }
            }
        }
    }

    @Test
    fun property_event_tokens_are_local_to_a_publisher_and_shared_across_its_xaml_views() {
        val first = TestPropertyChangedNotifier()
        val second = TestPropertyChangedNotifier()
        val id = IID.MUX_INotifyPropertyChanged
        var calls = 0
        ComWrappersSupport.createCCWForObject(first, id).use { source ->
            ComWrappersSupport.createCCWForObject(second, id).use { other ->
                val layout = CcwFactoryRegistry.findStaticDefinitions(first).single()
                kotlin.test.assertSame(layout, CcwFactoryRegistry.findStaticDefinitions(second).single())
                WinRTDelegateBridge.createUnitDelegate(IID.MUX_PropertyChangedEventHandler,
                    listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.OBJECT)) { calls++ }.use { callback ->
                    callback.createReference().use { caller ->
                        val pointer = caller.pointer.asRawAddress()
                        val initial = assertNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                        val token = StandardDelegates.addEventHandler(source, 6, pointer)
                        StandardDelegates.removeEventHandler(other, 7, token)
                        first.raise(null, PropertyChangedEventArgs(null))
                        second.raise(null, PropertyChangedEventArgs(null))
                        assertEquals(1, calls)
                        source.queryInterface(IID.WUX_INotifyPropertyChanged).getOrThrow().use { alias ->
                            StandardDelegates.removeEventHandler(alias, 7, token)
                        }
                        assertEquals(initial, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                        first.raise(null, PropertyChangedEventArgs(null))
                        assertEquals(1, calls)
                    }
                }
            }
        }
    }

    @Test
    fun native_property_changed_tokens_release_the_same_callable_that_was_subscribed() {
        // CsWinRT's INotifyPropertyChangedImpl puts the same managed handler in the table and
        // the subscription. C++/WinRT's remove slot relinquishes that subscription's COM ref.
        for ((publisherIid, handlerIid) in listOf(
            IID.WUX_INotifyPropertyChanged to IID.WUX_PropertyChangedEventHandler,
            IID.MUX_INotifyPropertyChanged to IID.MUX_PropertyChangedEventHandler,
        )) {
            var current: PropertyChangedEventHandler? = null
            var removed: PropertyChangedEventHandler? = null
            val notifier = object : INotifyPropertyChanged {
                override fun addPropertyChanged(handler: PropertyChangedEventHandler) { current = handler }
                override fun removePropertyChanged(handler: PropertyChangedEventHandler) { removed = handler }
            }
            var calls = 0
            ComWrappersSupport.createCCWForObject(notifier, publisherIid).use { publisher ->
                WinRTDelegateBridge.createUnitDelegate(handlerIid,
                    listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.OBJECT)) { calls++ }.use { handle ->
                    handle.createReference().use { caller ->
                        val pointer = caller.pointer.asRawAddress()
                        val initial = assertNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                        val token = StandardDelegates.addEventHandler(publisher, 6, pointer)
                        val listener = assertNotNull(current)
                        assertEquals(initial + 1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                        WinRTDelegateBridge.createProjectedDelegateArgument(listener).use { assertEquals(pointer, it.abi) }
                        listener(null, PropertyChangedEventArgs(null))
                        assertEquals(1, calls)
                        StandardDelegates.removeEventHandler(publisher, 7, token)
                        kotlin.test.assertSame(listener, removed)
                        assertEquals(initial, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                    }
                }
            }
        }
    }

    @Test
    fun xaml_projection_borrows_arguments_and_consumes_owned_results_on_managed_hits() {
        val notifier = TestPropertyChangedNotifier()
        val expected = INotifyPropertyChanged::class
        val type = WinRTTypeHandle(TypeNameSupport.getNameForType(expected), IID.MUX_INotifyPropertyChanged)
        assertNull(WinRTSystemProjectionMarshalers.objectFromOwnedAbi(RawAddress.Null, type, expected))
        ComWrappersSupport.createCCWForObject(notifier, type.interfaceId).use { owner ->
            val pointer = owner.pointer.asRawAddress()
            fun count() = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            val before = count()
            assertTrue(WinRTSystemProjectionMarshalers.objectFromAbi(pointer, type, expected) === notifier)
            assertEquals(before, count())
            val owned = owner.acquireOwnedPointer().asRawAddress()
            assertEquals(before + 1u, count())
            assertTrue(WinRTSystemProjectionMarshalers.objectFromOwnedAbi(owned, type, expected) === notifier)
            assertEquals(before, count())
        }
    }

    @Test
    fun property_changed_notifier_round_trips_projected_event_args() {
        val notifier = TestPropertyChangedNotifier()

        ComWrappersSupport.createCCWForObject(notifier, IID.MUX_INotifyPropertyChanged).use { reference ->
            val projected =
                ComWrappersSupport.createRcwForComObject(
                    reference.acquireOwnedPointer().asRawAddress(),
                    WinRTTypeHandle(
                        TypeNameSupport.getNameForType(INotifyPropertyChanged::class),
                        IID.MUX_INotifyPropertyChanged,
                    ),
                ) as INotifyPropertyChanged

            val received = mutableListOf<Pair<Any?, String?>>()
            val handler: PropertyChangedEventHandler = { sender, args -> received += sender to args.propertyName }
            projected.addPropertyChanged(handler)

            notifier.raise("vm", PropertyChangedEventArgs("Title"))
            assertEquals(listOf<Pair<Any?, String?>>("vm" to "Title"), received)

            projected.removePropertyChanged(handler)
            notifier.raise("vm2", PropertyChangedEventArgs("Ignored"))
            assertEquals(listOf<Pair<Any?, String?>>("vm" to "Title"), received)
        }
    }

    @Test
    fun projected_property_changed_callback_preserves_borrowed_values_and_handler_hresult() {
        // The two ABI arguments in C++/WinRT's PropertyChangedEventHandler::Invoke are borrowed.
        // CsWinRT's PropertyChangedEventHandlerImpl.Invoke translates exceptions at this boundary.
        val notifier = TestPropertyChangedNotifier()
        val sender = PlainBindableTarget("sender")
        val args = PropertyChangedEventArgs(null)
        ComWrappersSupport.createCCWForObject(notifier, IID.MUX_INotifyPropertyChanged).use { owner ->
            val projected = assertNotNull(INotifyPropertyChangedProjection.fromAbi(owner.acquireOwnedPointer().asRawAddress()))
            try {
                var calls = 0
                val listener = PropertyChangedEventHandler { receivedSender, receivedArgs ->
                    kotlin.test.assertSame(sender, receivedSender)
                    kotlin.test.assertSame(args, receivedArgs)
                    if (++calls == 1) throw WinRTAccessDeniedException("callback", KnownHResults.E_ACCESSDENIED)
                }
                projected.addPropertyChanged(listener)
                try {
                    val failure = kotlin.test.assertFailsWith<WinRTRuntimeException> { notifier.raise(sender, args) }
                    assertEquals(KnownHResults.E_ACCESSDENIED, failure.hResult)
                    notifier.raise(sender, args)
                    assertEquals(2, calls)
                } finally {
                    projected.removePropertyChanged(listener)
                }
                notifier.raise(sender, args)
                assertEquals(2, calls)
            } finally {
                (projected as IWinRTObject).nativeObject.close()
            }
        }
    }

    @Test
    fun shared_xaml_argument_getters_use_the_receiver_of_each_abi_call() {
        val first = NotifyCollectionChangedEventArgs(NotifyCollectionChangedAction.Add, newStartingIndex = 17)
        val second = first.copy(newStartingIndex = 39)
        fun index(owner: ComObjectReference) = owner.comPtr.withCallPointer { pointer ->
            RawAbiResultSupport.int32Result { out -> ComVtableInvoker.invokeArgs(pointer, 9, out) }
        }
        var released = 0
        fun observe(reference: ComObjectReference) {
            val binding = checkNotNull(winRTProjectionInboundBinding(reference.pointer.asRawAddress().value))
            binding.host.addCleanupAction { released++ }
        }
        ComWrappersSupport.createCCWForObject(first, IID.MUX_INotifyCollectionChangedEventArgs).use { a ->
            ComWrappersSupport.createCCWForObject(second, IID.WUX_INotifyCollectionChangedEventArgs).use { b ->
                observe(a)
                observe(b)
                val layout = CcwFactoryRegistry.findStaticDefinitions(first).single()
                kotlin.test.assertSame(layout, CcwFactoryRegistry.findStaticDefinitions(second).single())
                assertTrue(layout.supportsWeakManagedValue)
                assertEquals(listOf(17, 39, 17), listOf(index(a), index(b), index(a)))
            }
            assertEquals(1, released)
        }
        assertEquals(2, released)
        winRTKeepAlive(first)
        winRTKeepAlive(second)
    }

    @Test
    fun runtime_class_event_args_project_from_runtime_name() {
        val propertyChanged = PropertyChangedEventArgs("Name")
        val collectionChanged =
            NotifyCollectionChangedEventArgs(
                action = NotifyCollectionChangedAction.Replace,
                newItems = listOf("new"),
                oldItems = listOf("old"),
                newStartingIndex = 3,
                oldStartingIndex = 1,
            )
        val dataErrors = DataErrorsChangedEventArgs("Field")

        ComWrappersSupport.createCCWForObject(propertyChanged).use { reference ->
            val projected = ComWrappersSupport.createRcwForComObject(reference.acquireOwnedPointer().asRawAddress()) as PropertyChangedEventArgs
            assertEquals("Name", projected.propertyName)
        }

        ComWrappersSupport.createCCWForObject(collectionChanged).use { reference ->
            val projected = ComWrappersSupport.createRcwForComObject(reference.acquireOwnedPointer().asRawAddress()) as NotifyCollectionChangedEventArgs
            assertEquals(NotifyCollectionChangedAction.Replace, projected.action)
            assertEquals(listOf("new"), projected.newItems)
            assertEquals(listOf("old"), projected.oldItems)
            assertEquals(3, projected.newStartingIndex)
            assertEquals(1, projected.oldStartingIndex)
        }

        ComWrappersSupport.createCCWForObject(dataErrors).use { reference ->
            val projected = ComWrappersSupport.createRcwForComObject(reference.acquireOwnedPointer().asRawAddress()) as DataErrorsChangedEventArgs
            assertEquals("Field", projected.propertyName)
        }
    }

    @Test
    fun collection_change_consumes_each_owned_vector_once_even_if_the_second_getter_fails() {
        val vectorId = WinRTBindableInterfaceIds.IBindableVector
        val id = XamlProjectionConfiguration.select(IID.MUX_INotifyCollectionChangedEventArgs, IID.WUX_INotifyCollectionChangedEventArgs)
        val name = TypeNameSupport.getNameForType(NotifyCollectionChangedEventArgs::class)
        val zero = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            PlatformAbi.writeInt32(args.single() as RawAddress, 0)
            KnownHResults.S_OK.value
        }
        WinRTInspectableComObject(
            listOf(bindableVectorDefinition()), defaultInterfaceId = vectorId, managedValue = mutableListOf<Any?>(),
        ).use { items ->
            var countAtEntry = -1
            fun getter(status: HResult) = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                countAtEntry = items.currentReferenceCount()
                PlatformAbi.writePointer(args.single() as RawAddress, checkNotNull(items.tryCreateDetachedReference(vectorId)))
                status.value
            }
            for (status in listOf(KnownHResults.S_OK, KnownHResults.E_FAIL)) {
                val baseline = items.currentReferenceCount()
                // Guard both getters so duplicate releases cannot tear down the fixture.
                val guard = checkNotNull(items.tryCreateDetachedReference(vectorId))
                WinRTPlatformApi.addRefRaw(guard)
                val before = items.currentReferenceCount()
                val methods = listOf(zero, getter(KnownHResults.S_OK), getter(status), zero, zero)
                val definition = WinRTInspectableInterfaceDefinition(id, methods)
                WinRTInspectableComObject(listOf(definition), defaultInterfaceId = id, runtimeClassName = name).use { args ->
                    args.createPrimaryReference().use { source ->
                        fun read() = ComWrappersSupport.createRcwForComObject(
                            source.pointer.asRawAddress(), WinRTTypeHandle(name, id), tryUseCache = false,
                        ) as NotifyCollectionChangedEventArgs
                        if (status.isSuccess) {
                            val value = read()
                            assertEquals(emptyList(), value.newItems)
                            assertEquals(emptyList(), value.oldItems)
                        } else {
                            assertEquals(status, assertFailsWith<WinRTRuntimeException> { read() }.hResult)
                        }
                    }
                }
                val after = items.currentReferenceCount()
                repeat(after - baseline) { WinRTPlatformApi.releaseRaw(guard) }
                // A lost first reference and a leaked second reference could cancel in the final count.
                assertEquals(before, countAtEntry)
                assertEquals(before, after)
            }
        }
    }

    @Test
    fun property_getters_distinguish_null_from_failure_and_reclaim_written_references() {
        if (!XamlProjectionConfiguration.supportsWinUIOnlyTypes) return
        val id = IID.ICustomPropertyProvider
        WinRTInspectableComObject.inspectableBox(Any()).use { result ->
            fun method(signature: ComMethodSignature) = WinRTInspectableMethodDefinition(signature) { args ->
                if (NativeStringMarshaller.fromAbi(args.first() as RawAddress) == "missing") {
                    KnownHResults.S_OK.value
                } else {
                    PlatformAbi.writePointer(args.last() as RawAddress, checkNotNull(result.tryCreateDetachedReference(IID.IInspectable)))
                    KnownHResults.E_FAIL.value
                }
            }
            val methods = listOf(
                method(ComMethodSignatures.HResult_Ptr_Ptr),
                method(ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer, ComAbiValueKind.Pointer)),
            )
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(id, methods)), defaultInterfaceId = id).use { host ->
                host.createPrimaryReference().use { source ->
                    val type = WinRTTypeHandle(TypeNameSupport.getNameForType(ICustomPropertyProvider::class), id)
                    val provider = ComWrappersSupport.createRcwForComObject(
                        source.pointer.asRawAddress(), type, tryUseCache = false,
                    ) as ICustomPropertyProvider
                    (provider as IWinRTObject).nativeObject.use {
                        val baseline = result.currentReferenceCount()
                        val observed = listOf(false, true).map { indexed ->
                            fun read(name: String) = if (indexed) provider.getIndexedProperty(name, Int::class)
                                else provider.getCustomProperty(name)
                            assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { read("failed") }.hResult)
                            assertNull(read("missing"))
                            result.currentReferenceCount()
                        }
                        repeat(result.currentReferenceCount() - baseline) { result.releaseManagedReference() }
                        assertEquals(listOf(baseline, baseline), observed)
                    }
                }
            }
        }
    }

    @Test
    fun custom_property_provider_and_service_provider_round_trip() {
        val target = TestBindableTarget()
        val serviceProvider = TestServiceProvider()

        ComWrappersSupport.createCCWForObject(target, IID.ICustomPropertyProvider).use { reference ->
            val projected =
                ComWrappersSupport.createRcwForComObject(
                    reference.acquireOwnedPointer().asRawAddress(),
                    WinRTTypeHandle(
                        TypeNameSupport.getNameForType(ICustomPropertyProvider::class),
                        IID.ICustomPropertyProvider,
                    ),
                ) as ICustomPropertyProvider

            val property = projected.getCustomProperty("value")
            assertNotNull(property)
            assertEquals("value", property.name)
            assertEquals(Int::class, property.type)
            assertEquals(5, property.getValue(target))

            property.setValue(target, 9)
            assertEquals(9, target.value)
        }

        ComWrappersSupport.createCCWForObject(serviceProvider, IID.IServiceProvider).use { reference ->
            val projected =
                ComWrappersSupport.createRcwForComObject(
                    reference.acquireOwnedPointer().asRawAddress(),
                    WinRTTypeHandle(TypeNameSupport.getNameForType(IXamlServiceProvider::class), IID.IServiceProvider),
                ) as IXamlServiceProvider

            assertEquals("string-service", projected.getService(String::class))
            assertEquals(7, projected.getService(Int::class))
            assertNull(projected.getService(Double::class))
        }
    }

    @Test
    fun plain_objects_gain_istringable_projection() {
        ComWrappersSupport.createCCWForObject(42).use { reference ->
            val projected =
                ComWrappersSupport.createRcwForComObject(
                    reference.acquireOwnedPointer().asRawAddress(),
                    WinRTTypeHandle(TypeNameSupport.getNameForType(IStringable::class), IID.IStringable),
                ) as IStringable

            assertEquals("42", projected.toString())
        }
    }

    @Test
    fun plain_objects_gain_default_custom_property_provider_projection() {
        val target = PlainBindableTarget("plain-value")

        ComWrappersSupport.createCCWForObject(target, IID.ICustomPropertyProvider).use { reference ->
            val projected =
                ComWrappersSupport.createRcwForComObject(
                    reference.acquireOwnedPointer().asRawAddress(),
                    WinRTTypeHandle(
                        TypeNameSupport.getNameForType(ICustomPropertyProvider::class),
                        IID.ICustomPropertyProvider,
                    ),
                ) as ICustomPropertyProvider

            assertNull(projected.getCustomProperty("value"))
            assertNull(projected.getIndexedProperty("value", Int::class))
            assertEquals("plain-value", projected.getStringRepresentation())
        }
    }

    private class TestCommand : ICommand {
        val executed = mutableListOf<Any?>()
        private val handlers = linkedSetOf<CanExecuteChangedEventHandler>()

        override fun canExecute(parameter: Any?): Boolean = parameter != "stop"

        override fun execute(parameter: Any?) {
            executed += parameter
        }

        override fun addCanExecuteChanged(handler: CanExecuteChangedEventHandler) {
            handlers += handler
        }

        override fun removeCanExecuteChanged(handler: CanExecuteChangedEventHandler) {
            handlers -= handler
        }

        fun raise(
            sender: Any?,
            args: Any?,
        ) {
            handlers.toList().forEach { handler -> handler(sender, args) }
        }
    }

    private class TestPropertyChangedNotifier : INotifyPropertyChanged {
        private val handlers = linkedSetOf<PropertyChangedEventHandler>()

        override fun addPropertyChanged(handler: PropertyChangedEventHandler) {
            handlers += handler
        }

        override fun removePropertyChanged(handler: PropertyChangedEventHandler) {
            handlers -= handler
        }

        fun raise(
            sender: Any?,
            args: PropertyChangedEventArgs,
        ) {
            handlers.toList().forEach { handler -> handler(sender, args) }
        }
    }

    private class TestBindableTarget : WinRTBindableCustomPropertyImplementation {
        var value: Int = 5

        override fun getCustomProperty(name: String): ICustomProperty? =
            if (name == "value") {
                WinRTBindableCustomProperty(
                    canRead = true,
                    canWrite = true,
                    name = "value",
                    type = Int::class,
                    getValueCallback = { target -> (target as TestBindableTarget).value },
                    setValueCallback = { target, newValue ->
                        (target as TestBindableTarget).value = (newValue as Number).toInt()
                    },
                )
            } else {
                null
            }

        override fun getIndexedProperty(indexParameterType: KClass<*>?): ICustomProperty? = null
    }

    private class TestServiceProvider : IXamlServiceProvider {
        override fun getService(type: KClass<*>?): Any? =
            when (type) {
                String::class -> "string-service"
                Int::class -> 7
                else -> null
            }
    }

    private data class PlainBindableTarget(val label: String) {
        override fun toString(): String = label
    }

    private data class EscapedObjectMarshalerReference(
        val value: PlatformManagedWeakReference<PlainBindableTarget>,
        val pointer: RawAddress,
    )

    private fun createEscapedObjectMarshalerReference(): EscapedObjectMarshalerReference {
        ComWrappersSupport.clearRegistriesForTests()
        val value = PlainBindableTarget("native-owned")
        val weakValue = PlatformManagedWeakReference(value)
        val marshaler = WinRTObjectMarshaller.createMarshaler(value)
        WinRTPlatformApi.addRefRaw(marshaler.abi)
        return EscapedObjectMarshalerReference(weakValue, marshaler.abi).also {
            marshaler.close()
        }
    }
}
