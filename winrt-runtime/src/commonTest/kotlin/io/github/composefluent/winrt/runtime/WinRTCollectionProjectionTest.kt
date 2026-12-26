package io.github.composefluent.winrt.runtime
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WinRTCollectionProjectionTest {
    @Test
    fun incoming_collection_arguments_keep_the_callers_reference_until_the_caller_releases_it() {
        val strings = WinRTReferenceValueAdapters.string
        fun checkInput(
            pointer: RawAddress,
            cached: Boolean = true,
            project: (RawAddress) -> AutoCloseable?,
        ) {
            var releases = 0
            checkNotNull(WinRTInspectableComObject.findRegisteredInboundBinding(pointer)).host.addCleanupAction { releases++ }
            fun count() = WinRTInspectableComObject.tryProbeReferenceCount(pointer)
            try {
                assertNull(project(RawAddress.Null))
                assertEquals(1u, count())
                checkNotNull(project(pointer)).use { received ->
                    assertEquals(2u, count())
                    if (cached) {
                        assertSame(received, project(pointer))
                        assertEquals(2u, count())
                    }
                }
                assertEquals(0, releases)
                assertEquals(1u, count())
            } finally {
                if (releases == 0) WinRTPlatformApi.releaseRaw(pointer)
            }
            assertEquals(1, releases)
        }
        val list = mutableListOf("value")
        val map = mutableMapOf("key" to "value")
        checkInput(WinRTIterableProjection.fromManaged(list, strings)) {
            WinRTIterableProjection.fromBorrowedAbi(it, strings)
        }
        checkInput(WinRTListProjection.fromManaged(list, strings)) {
            WinRTListProjection.fromBorrowedAbi(it, strings)
        }
        checkInput(WinRTReadOnlyListProjection.fromManaged(list, strings)) {
            WinRTReadOnlyListProjection.fromBorrowedAbi(it, strings)
        }
        checkInput(WinRTDictionaryProjection.fromManaged(map, strings, strings)) {
            WinRTDictionaryProjection.fromBorrowedAbi(it, strings, strings)
        }
        checkInput(WinRTReadOnlyDictionaryProjection.fromManaged(map, strings, strings)) {
            WinRTReadOnlyDictionaryProjection.fromBorrowedAbi(it, strings, strings)
        }
        val bindable = mutableListOf<Any?>("value")
        checkInput(WinRTBindableIterableProjection.fromManaged(bindable), cached = false) { WinRTBindableIterableProjection.fromBorrowedAbi(it) }
        checkInput(WinRTBindableVectorProjection.fromManaged(bindable), cached = false) { WinRTBindableVectorProjection.fromBorrowedAbi(it) }
        checkInput(WinRTBindableVectorViewProjection.fromManaged(bindable), cached = false) { WinRTBindableVectorViewProjection.fromBorrowedAbi(it) }
    }

    @Test
    fun vector_slots_distinguish_the_receiver_and_adapter_even_for_the_same_interface() {
        val strings = WinRTReferenceValueAdapters.string
        val decorated = object : WinRTReferenceValueAdapter<String>(
            strings.projectedTypeName, strings.typeSignature, { error("unused") }, { error("unused") },
        ) {
            override val abiValueIsComReference = false
            override fun createOutputMarshaler(value: String) = strings.createOutputMarshaler("[$value]")
            override fun projectOwnedAbi(pointer: RawAddress) = "<${strings.projectOwnedAbi(pointer)}>"
            override fun disposeAbi(pointer: RawAddress) = strings.disposeAbi(pointer)
        }
        val iid = vectorInterfaceIdFor(strings)
        val viewId = vectorViewInterfaceIdFor(strings)
        var releases = 0
        fun track(reference: ComObjectReference) {
            val binding = checkNotNull(WinRTInspectableComObject.findRegisteredInboundBinding(reference.pointer.asRawAddress()))
            binding.host.addCleanupAction { releases++ }
        }
        fun checkCollection(item: String, adapter: WinRTReferenceValueAdapter<String>, expected: String) {
            val source = mutableListOf(item, "tail")
            WinRTVectorReference(WinRTListProjection.fromManaged(source, adapter), iid).use { vector ->
                track(vector)
                vector.getView(viewId).use { snapshot ->
                    track(snapshot)
                    vector.removeAt(1u)
                    assertEquals(1u, vector.size())
                    assertEquals(2u, snapshot.size())
                    assertEquals(expected, vector.getElement(0u, strings))
                    assertEquals(expected, snapshot.getElement(0u, strings))
                    if (adapter === strings) {
                        val view = WinRTReadOnlyListProjection.fromBorrowedAbi(snapshot.pointer.asRawAddress(), strings)
                        checkNotNull(view).use { assertEquals(1, it.indexOf("tail")) }
                    }
                    checkNotNull(WinRTListProjection.fromBorrowedAbi(vector.pointer.asRawAddress(), adapter)).use { list ->
                        assertEquals(if (adapter === strings) item else "<$expected>", list[0])
                    }
                }
            }
            val iterable = WinRTIterableProjection.fromManaged(source, adapter)
            WinRTIterableReference(iterable, iterableInterfaceIdFor(strings)).use { owner ->
                track(owner)
                owner.first(iteratorInterfaceIdFor(strings)).use { cursor ->
                    track(cursor)
                    assertEquals(expected, cursor.currentElement(strings))
                    assertTrue(!cursor.moveNext())
                }
            }
        }
        checkCollection("left", strings, "left")
        checkCollection("middle", decorated, "[middle]")
        checkCollection("", strings, "")
        checkCollection("last", decorated, "[last]")
        assertEquals(16, releases)
    }

    @Test
    fun vector_rejects_unsigned_positions_before_projecting_the_element_or_mutating_the_list() {
        val strings = WinRTReferenceValueAdapters.string
        var reads = 0
        val adapter = object : WinRTReferenceValueAdapter<String>(
            strings.projectedTypeName, strings.typeSignature, { error("unused") }, { error("unused") },
        ) {
            override fun projectAbi(pointer: RawAddress): String = "value".also { reads++ }
        }
        val list = mutableListOf<String>()
        val abi = WinRTListProjection.fromManaged(list, adapter)
        WinRTVectorReference(abi, vectorInterfaceIdFor(adapter)).use { vector ->
            assertFailsWith<WinRTIndexOutOfBoundsException> { vector.setAt(UInt.MAX_VALUE, RawAddress.Null) }
            assertFailsWith<WinRTIndexOutOfBoundsException> { vector.insertAt(UInt.MAX_VALUE, RawAddress.Null) }
            assertEquals(0, reads)
            vector.insertAt(0u, RawAddress.Null)
            assertEquals(1, reads)
            assertEquals(listOf("value"), list)
        }
    }

    @Test
    fun string_vector_append_keeps_borrowed_input_through_nested_append_and_close() {
        val descriptor = WinRTListProjection.descriptor(WinRTReferenceValueAdapters.string)
        val observed = mutableListOf<String>()
        lateinit var list: WinRTListProjection.FromAbiHelper<String>
        var nested = false
        val append = WinRTInspectableMethodDefinition(ComMethodSignature.of(ComAbiValueKind.Pointer)) { args ->
            val input = args[0] as RawAddress
            val outer = !nested
            if (outer) {
                nested = true
                list.add("inner")
                list.close()
            }
            // Read only after reentry so overwriting the outer frame is observable.
            observed += NativeStringMarshaller.fromAbi(input)
            if (outer) KnownHResults.E_FAIL.value else KnownHResults.S_OK.value
        }
        val unused = WinRTInspectableMethodDefinition(ComMethodSignature.of()) { _: List<Any?> ->
            KnownHResults.E_NOTIMPL.value
        }
        val methods = List(WinRTCollectionSlots.VectorAppend - IInspectableVftblSlots.FirstCustom) { unused } + append
        val definition = WinRTInspectableInterfaceDefinition(descriptor.interfaceId, methods)
        WinRTInspectableComObject(listOf(definition), defaultInterfaceId = descriptor.interfaceId).use { host ->
            host.createPrimaryReference().use { reference ->
                list = checkNotNull(WinRTListProjection.fromAbi(reference.acquireOwnedPointer().asRawAddress(), descriptor))
                list.use {
                    val failure = assertFailsWith<WinRTRuntimeException> { it.add("outer\u0000value") }
                    assertEquals(KnownHResults.E_FAIL, failure.hResult)
                }
            }
        }
        assertEquals(listOf("inner", "outer\u0000value"), observed)
    }

    @Test
    fun string_vector_append_preserves_utf16_across_reentry_and_close() {
        val values = mutableListOf<String>()
        lateinit var projected: WinRTListProjection.FromAbiHelper<String>
        val managed = object : MutableList<String> by values {
            override fun add(element: String): Boolean {
                if (element == "outer") projected.add("nested")
                return values.add(element)
            }
        }
        val descriptor = WinRTListProjection.descriptor(WinRTReferenceValueAdapters.string)
        projected = checkNotNull(WinRTListProjection.fromAbi(WinRTListProjection.fromManaged(managed, descriptor), descriptor))
        val inputs = listOf("", "a\u0000b", "\uD83D\uDE03", "界".repeat(255), "x".repeat(256))
        projected.use { list ->
            inputs.forEach { list.add(it) }
            assertTrue(appendLiteralHString(list, "outer"))
            assertEquals(inputs + listOf("nested", "outer"), list.toList())
            assertEquals(1, list.indexOf("a\u0000b"))
            assertEquals(4, list.indexOf(inputs.last()))
            assertTrue("a" !in list)

            // First exposure may race after direct Native calls. All views own the same lifetime.
            val views = arrayOfNulls<ComObjectReference>(2)
            runReferenceContentionWorkers(views.size) { views[it] = list.nativeObject }
            views.forEach { assertSame(list.nativeObject, it) }
            assertEquals("outer", list.last())
            views[0]!!.close()
            assertFailsWith<WinRTObjectDisposedException> { list.indexOf("closed") }
            assertFailsWith<WinRTObjectDisposedException> { list.size }
            assertFailsWith<WinRTObjectDisposedException> { list[0] }
        }
        assertFailsWith<WinRTObjectDisposedException> { projected.add("closed") }
        assertFailsWith<WinRTObjectDisposedException> { appendLiteralHString(projected, "closed") }
        assertEquals(inputs + listOf("nested", "outer"), values.toList())
    }

    @Test
    fun restoring_a_closed_alias_preserves_a_winner_published_during_canonical_validation() {
        val primary = Guid("9a084ea8-7014-4f8e-b38d-2754b035cc05")
        val text = WinRTReferenceValueAdapters.string
        val iid = mapInterfaceIdFor(text, text)
        val definitions = listOf(primary, iid).map { WinRTInspectableInterfaceDefinition(it, emptyList()) }
        ComWrappersSupport.clearRuntimeCache()
        try {
            WinRTInspectableComObject(definitions, defaultInterfaceId = primary).use { host ->
                host.createPrimaryReference().use { root ->
                    root.queryInterface(iid).getOrThrow().use { view ->
                        val pointer = view.pointer.asRawAddress()
                        val alias = PlatformAbi.pointerKey(pointer)
                        val canonical = ComWrappersSupport.rcwCacheKey(pointer)
                        assertTrue(alias != canonical)
                        fun project() = requireNotNull(WinRTDictionaryProjection.fromAbi(
                            view.acquireOwnedPointer().asRawAddress(), text, text, iid,
                        ))
                        // Only IUnknown is invoked. Clearing the cache lets the same
                        // host supply two live views without a timing-dependent race.
                        project().use { previous ->
                            ComWrappersSupport.clearRuntimeCache()
                            project().use { winner ->
                                val stale = object : IWinRTObject {
                                    override val nativeObject get() = view
                                    override val primaryTypeHandle: WinRTTypeHandle? get() {
                                        ComWrappersSupport.cacheClosedInterfaceRcw(canonical, iid, winner)
                                        return null
                                    }
                                }
                                ComWrappersSupport.cacheClosedInterfaceRcw(alias, iid, previous)
                                ComWrappersSupport.cacheClosedInterfaceRcw(canonical, iid, stale)
                                val before = requireNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                                assertTrue(project() === winner, "The reentrant canonical winner must survive alias restoration")
                                assertTrue(ComWrappersSupport.findClosedInterfaceRcw(canonical, iid) === winner)
                                assertTrue(ComWrappersSupport.findClosedInterfaceRcw(alias, iid) === winner)
                                assertEquals(before, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                                winRTKeepAlive(stale)
                            }
                        }
                    }
                }
            }
        } finally {
            ComWrappersSupport.clearRuntimeCache()
        }
    }


    @Test
    fun generated_interface_elements_own_the_exact_view_and_keep_borrowed_calls_alive() {
        val primary = Guid("9a084ea8-7014-4f8e-b38d-2754b035cc05")
        val secondary = Guid("8bf9e164-827c-488a-9462-558c4be0adcf")
        val type = WinRTTypeHandle("Test.ISecondary", secondary)
        val signature = WinRTTypeSignature.guid(secondary)
        // WindowsRuntimeInterfaceMarshaller<T> exposes the requested interface on input.
        // The C++/WinRT typed GetAt binds its owned output directly to the returned view.
        class View(owner: IUnknownReference, known: WinRTTypeHandle) : WinRTObjectBase<IUnknownReference>(owner, known)
        val adapter = WinRTReferenceValueAdapters.generatedInterface(type.projectedTypeName, signature, type) { View(it, type) }
        val definitions = listOf(primary, secondary).map { WinRTInspectableInterfaceDefinition(it, emptyList()) }
        WinRTInspectableComObject(definitions, defaultInterfaceId = primary).use { host ->
            host.createPrimaryReference().use { primaryReference ->
                val first = View(IUnknownReference(primaryReference.acquireOwnedPointer(), primary), WinRTTypeHandle("Test.IPrimary", primary))
                val output = adapter.createOutputMarshaler(first).use { it.abi }
                try {
                    primaryReference.queryInterface(secondary).getOrThrow().use { witness ->
                        assertEquals(witness.pointer.asRawAddress(), output)
                        assertTrue(output != primaryReference.pointer.asRawAddress())
                    }
                    // The collection owns the input pointer, and the projected element outlives it.
                    val borrowed = adapter.projectAbi(output)
                    assertEquals(secondary, borrowed.nativeObject.interfaceId)
                    borrowed.nativeObject.close()
                    WinRTPlatformApi.addRefRaw(output)
                    val owned = adapter.projectOwnedAbi(output)
                    val ownerCount = host.currentReferenceCount()
                    adapter.withInputAbi(owned) { pointer ->
                        owned.nativeObject.close()
                        assertEquals(output, pointer)
                        assertTrue(host.currentReferenceCount() >= ownerCount)
                    }
                    assertEquals(ownerCount - 1, host.currentReferenceCount())
                    val failed = WinRTReferenceValueAdapters.generatedInterface<View>(type.projectedTypeName, signature, type) { error("conversion failed") }
                    WinRTPlatformApi.addRefRaw(output)
                    assertFailsWith<IllegalStateException> { failed.projectOwnedAbi(output) }
                } finally {
                    WinRTPlatformApi.releaseRaw(output)
                    first.getObjectReferenceForType(type).close()
                    first.nativeObject.close()
                }
            }
            assertEquals(1, host.currentReferenceCount())
        }
    }

    @Test
    fun returned_iterator_passes_its_remaining_elements_back_to_native() {
        if (!PlatformRuntime.isWindows) return
        // IIterator.Current is the ABI cursor. Kotlin's next() may already have consumed it.
        val element = WinRTReferenceValueAdapters.valueType(Int::class, "Int32", WinRTTypeSignature.int32())
        val signature = WinRTCollectionInterfaceIds.iteratorSignature(element.typeSignature)
        val iid = ParameterizedInterfaceId.createFromSignature(signature)
        val adapter = WinRTIteratorProjection.referenceAdapter("Iterator", signature, iid, element)
        val witness = adapter.createOutputMarshaler(listOf(13, 29).iterator()).use { it.abi }
        WinRTPlatformApi.addRefRaw(witness)
        val projected = adapter.projectOwnedAbi(witness)
        try {
            assertEquals(13, projected.next())
            adapter.withInputAbi(projected) { pointer ->
                WinRTIteratorReference(pointer, iid, preventReleaseOnDispose = true).use { remaining ->
                    assertTrue(remaining.hasCurrent())
                    assertEquals(29, remaining.currentElement(element))
                    assertEquals(false, remaining.moveNext())
                }
            }
        } finally {
            (projected as AutoCloseable).close()
            assertEquals(0u, WinRTPlatformApi.releaseRaw(witness))
        }
    }

    @Test
    fun nested_collection_adapters_transfer_owned_inputs_and_detach_outputs() {
        if (!PlatformRuntime.isWindows) return
        // C++/WinRT transfers the element returned by GetAt to its projected interface.
        fun <T : Any> verify(adapter: WinRTReferenceValueAdapter<T>, value: T, read: (T) -> Int) {
            val witness = adapter.createOutputMarshaler(value).use { it.abi }
            WinRTPlatformApi.addRefRaw(witness)
            val projected = adapter.projectOwnedAbi(witness)
            try {
                assertEquals(43, read(projected))
                assertSame(projected, adapter.projectAbi(witness))
                val out = Marshaler.referenceValueAdapter(adapter).fromManaged(projected) as RawAddress
                assertEquals(witness, out)
                WinRTPlatformApi.releaseRaw(out)
                adapter.withInputAbi(projected) { assertEquals(witness, it) }
                val nullable = WinRTReferenceValueAdapters.nullableReference(adapter)
                nullable.withInputAbi(null) { assertEquals(RawAddress.Null, it) }
                nullable.withInputAbi(projected) { assertEquals(witness, it) }
            } finally {
                (projected as IWinRTObject).nativeObject.close()
                assertEquals(0u, WinRTPlatformApi.releaseRaw(witness))
            }
        }
        val integer = WinRTReferenceValueAdapters.valueType(Int::class, "Int32", WinRTTypeSignature.int32())
        val string = WinRTReferenceValueAdapters.string
        verify(WinRTIterableProjection.referenceAdapter("Iterable", integer), listOf(43)) { it.first() }
        verify(WinRTReadOnlyListProjection.referenceAdapter("View", integer), listOf(43)) { it[0] }
        verify(WinRTListProjection.referenceAdapter("Vector", integer), mutableListOf(43)) { it[0] }
        verify(WinRTReadOnlyDictionaryProjection.referenceAdapter("MapView", string, integer), mapOf("a" to 43)) { it.getValue("a") }
        verify(WinRTDictionaryProjection.referenceAdapter("Map", string, integer), mutableMapOf("a" to 43)) { it.getValue("a") }
    }

    @Test
    fun iterator_flags_propagate_move_failure_and_read_the_boolean_byte() {
        val id = WinRTCollectionInterfaceIds.iterator(WinRTReferenceValueAdapters.string.typeSignature)
        val signature = ComMethodSignature.of(ComAbiValueKind.Pointer)
        val current = WinRTInspectableMethodDefinition(signature) { _ -> KnownHResults.E_NOTIMPL.value }
        val hasCurrent = WinRTInspectableMethodDefinition(signature) { args ->
            PlatformAbi.writeInt8(args[0] as RawAddress, 1)
            KnownHResults.S_OK.value
        }
        val move = WinRTInspectableMethodDefinition(signature) { _ -> KnownHResults.E_FAIL.value }
        val definition = WinRTInspectableInterfaceDefinition(id, listOf(current, hasCurrent, move))
        WinRTInspectableComObject(listOf(definition), defaultInterfaceId = id).use { host ->
            host.createPrimaryReference().use { reference ->
                WinRTIteratorReference(reference.acquireOwnedPointer().asRawAddress(), id).use { iterator ->
                    assertTrue(iterator.hasCurrent())
                    assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { iterator.moveNext() }.hResult)
                }
            }
        }
    }

    @Test
    fun first_releases_the_scoped_iterable_and_an_iterator_written_on_failure() {
        val strings = WinRTReferenceValueAdapters.string
        val pair = WinRTCollectionInterfaceIds.keyValuePairSignature(strings.typeSignature, strings.typeSignature)
        val iterableId = WinRTCollectionInterfaceIds.iterable(pair)
        val iteratorId = WinRTCollectionInterfaceIds.iterator(pair)
        val mapId = mapTypeHandleFor(strings, strings).interfaceId
        val reader = WinRTDictionaryProjection.ownedReader(strings, strings, mapId, iterableId, iteratorId)
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iteratorId, emptyList())), defaultInterfaceId = iteratorId).use { iteratorHost ->
            iteratorHost.createPrimaryReference().use { iterator ->
                val iteratorPointer = iterator.pointer.asRawAddress()
                val first = WinRTInspectableMethodDefinition(ComMethodSignature.of(ComAbiValueKind.Pointer)) { args ->
                    PlatformAbi.writePointer(args[0] as RawAddress, iterator.acquireOwnedPointer().asRawAddress())
                    KnownHResults.E_FAIL.value
                }
                val mapInterface = WinRTInspectableInterfaceDefinition(mapId, emptyList())
                val iterableInterface = WinRTInspectableInterfaceDefinition(iterableId, listOf(first))
                WinRTInspectableComObject(listOf(mapInterface, iterableInterface), defaultInterfaceId = mapId).use { mapHost ->
                    mapHost.createPrimaryReference().use { reference ->
                        val map = checkNotNull(reader.fromAbi(reference.acquireOwnedPointer().asRawAddress()))
                        (map as AutoCloseable).use {
                            val mapPointer = reference.pointer.asRawAddress()
                            val beforeMap = WinRTInspectableComObject.tryProbeReferenceCount(mapPointer)!!
                            val beforeIterator = WinRTInspectableComObject.tryProbeReferenceCount(iteratorPointer)!!
                            val error = assertFailsWith<WinRTRuntimeException> { map.entries.iterator() }
                            assertEquals(KnownHResults.E_FAIL, error.hResult)
                            assertEquals(beforeMap, WinRTInspectableComObject.tryProbeReferenceCount(mapPointer))
                            assertEquals(beforeIterator, WinRTInspectableComObject.tryProbeReferenceCount(iteratorPointer))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun prepared_map_and_view_readers_consume_owned_results_and_reuse_the_live_wrapper() {
        // C++/WinRT's closed IMap and IMapView consume the returned reference with the
        // declared IID. Each prepared reader also participates in Kotlin's weak identity cache.
        val adapter = WinRTReferenceValueAdapters.string
        val mapId = mapTypeHandleFor(adapter, adapter).interfaceId
        val viewId = mapViewTypeHandleFor(adapter, adapter).interfaceId
        val mapReader = WinRTDictionaryProjection.ownedReader(adapter, adapter, mapId)
        val viewReader = WinRTReadOnlyDictionaryProjection.ownedReader(adapter, adapter, viewId)
        assertEquals(null, mapReader.fromAbi(PlatformAbi.nullPointer))
        assertEquals(null, viewReader.fromAbi(PlatformAbi.nullPointer))
        DictionaryLookupFixture(mapId, viewId).use { fixture ->
            WinRTDictionaryProjection.fromAbi(fixture.owned(mapId), adapter, adapter, mapId)!!.use { map ->
                WinRTReadOnlyDictionaryProjection.fromAbi(fixture.owned(viewId), adapter, adapter, viewId)!!.use { view ->
                    assertSame(map, mapReader.fromAbi(fixture.owned(mapId)))
                    assertSame(view, viewReader.fromAbi(fixture.owned(viewId)))
                }
            }
            val reopened = requireNotNull(mapReader.fromAbi(fixture.owned(mapId)))
            try {
                assertSame<Any?>(reopened, WinRTDictionaryProjection.fromAbi(fixture.owned(mapId), adapter, adapter, mapId))
                assertTrue(reopened.isEmpty())
            } finally {
                (reopened as AutoCloseable).close()
            }
        }
    }

    @Test
    fun shared_dictionary_definitions_resolve_each_host_and_preserve_interface_identity() {
        // CsWinRT Runtime2 IDictionaryAdapter methods operate on the current CCW target.
        val keyAdapter = WinRTReferenceValueAdapters.string
        val valueAdapter = WinRTReferenceValueAdapters.object_
        val definitions = WinRTDictionaryProjection.ccwInterfaceDefinitions(keyAdapter, valueAdapter)
        val mapId = WinRTCollectionInterfaceIds.map(keyAdapter.typeSignature, valueAdapter.typeSignature)
        val iterableId = definitions.first().interfaceId
        for (managed in listOf(linkedMapOf<String, Any?>("first" to null), linkedMapOf())) {
            WinRTInspectableComObject(
                interfaceDefinitions = definitions,
                defaultInterfaceId = mapId,
                managedValue = managed,
            ).use { host ->
                WinRTMapReference(host.acquireReference(mapId), mapId).use { map ->
                    assertEquals(managed.size.toUInt(), map.size())
                    map.queryInterface(IID.IUnknown).getOrThrow().use { mapIdentity ->
                        host.createReference(iterableId).use { iterable ->
                            iterable.queryInterface(IID.IUnknown).getOrThrow().use { iterableIdentity ->
                                assertEquals(mapIdentity.pointer, iterableIdentity.pointer)
                            }
                        }
                    }
                    managed["second"] = "updated"
                    assertEquals(managed.size.toUInt(), map.size())
                    map.clear()
                    assertTrue(managed.isEmpty())
                }
            }
        }
    }

    @Test
    fun pair_outputs_share_the_layout_but_transfer_one_independent_reference_per_entry() {
        val strings = WinRTReferenceValueAdapters.string
        val pair = winRTKeyValuePairAdapter(strings, strings)
        var releases = 0
        fun output(name: String): RawAddress {
            val carrier = pair.createOutputMarshaler(mapOf(name to "value-$name").entries.first())
            val pointer = carrier.abi
            try {
                checkNotNull(WinRTInspectableComObject.findRegisteredInboundBinding(pointer)).host.addCleanupAction { releases++ }
                carrier.use { assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer)) }
            } catch (failure: Throwable) {
                pair.disposeAbi(pointer)
                throw failure
            }
            return pointer
        }
        val first = output("first")
        val second = output("second")
        try {
            assertEquals("second", pair.projectAbi(second).key)
            assertEquals("value-first", pair.projectAbi(first).value)
            assertEquals(0, releases)
        } finally {
            pair.disposeAbi(first)
            pair.disposeAbi(second)
        }
        assertEquals(2, releases)
    }

    @Test
    fun map_view_split_terminates_and_preserves_both_non_overlapping_snapshots() {
        val strings = WinRTReferenceValueAdapters.string
        val iid = WinRTCollectionInterfaceIds.mapView(strings.typeSignature, strings.typeSignature)
        var releases = 0
        fun track(view: WinRTMapViewReference) {
            val binding = checkNotNull(WinRTInspectableComObject.findRegisteredInboundBinding(view.pointer.asRawAddress()))
            binding.host.addCleanupAction { releases++ }
        }
        fun verify(view: WinRTMapViewReference, expected: Map<String, String>) {
            val merged = linkedMapOf<String, String>()
            val (first, second) = view.split(iid)
            first.use { left ->
                second.use { right ->
                    if (expected.size < 2) {
                        assertNull(left)
                        assertNull(right)
                    } else {
                        for (part in listOf(checkNotNull(left), checkNotNull(right))) {
                            track(part)
                            assertTrue(part.size().toInt() in 1 until expected.size)
                            val owned = part.acquireOwnedPointer().asRawAddress()
                            checkNotNull(WinRTReadOnlyDictionaryProjection.fromAbi(owned, strings, strings)).use { projected ->
                                for ((key, value) in projected) assertNull(merged.put(key, value))
                            }
                        }
                        assertEquals(expected, merged)
                    }
                }
            }
        }
        for (count in listOf(5, 1, 0)) {
            val items = (1..count).associate { it.toString() to "item-$it" }
            val pointer = WinRTReadOnlyDictionaryProjection.fromManaged(items, strings, strings)
            WinRTMapViewReference(pointer, iid).use { view ->
                track(view)
                verify(view, items)
            }
        }
        assertEquals(5, releases)
    }

    @Test
    fun map_slots_keep_custom_values_separate_and_release_them_while_the_key_adapter_is_live() {
        val strings = WinRTReferenceValueAdapters.string
        fun project(prefix: String): PlatformManagedWeakReference<WinRTReferenceValueAdapter<String>> {
            val values = object : WinRTReferenceValueAdapter<String>(
                strings.projectedTypeName, strings.typeSignature, { error("unused") }, { error("unused") },
            ) {
                override val abiValueIsComReference = false
                override fun createOutputMarshaler(value: String) = strings.createOutputMarshaler(prefix + value)
                override fun disposeAbi(pointer: RawAddress) = strings.disposeAbi(pointer)
            }
            val items = mutableMapOf("key" to "value")
            val map = WinRTDictionaryProjection.fromManaged(items, strings, values)
            checkNotNull(WinRTDictionaryProjection.fromAbi(map, strings, strings)).use { projected ->
                assertEquals(prefix + "value", projected["key"])
            }
            val view = WinRTReadOnlyDictionaryProjection.fromManaged(items, strings, values)
            checkNotNull(WinRTReadOnlyDictionaryProjection.fromAbi(view, strings, strings)).use { projected ->
                assertEquals(prefix + "value", projected["key"])
                assertEquals(prefix + "value", projected.entries.map { it.value }.single())
            }
            return PlatformManagedWeakReference(values)
        }
        val first = project("a-")
        val second = project("b-")
        repeat(10) {
            PlatformFinalization.drain()
            if (first.get() == null && second.get() == null) return
        }
        assertNull(first.get())
        assertNull(second.get())
    }

    @Test
    fun transferred_pair_releases_once_after_both_getters_or_a_failed_value_getter() {
        // C++/WinRT IKeyValuePair<K,V> getters write independently owned ABI
        // results. The projected snapshot consumes the enclosing pair on either path.
        val integer = WinRTReferenceValueAdapters.valueType(Int::class, "Int32", WinRTTypeSignature.int32(), IID.NullableInt)
        val pair = winRTKeyValuePairAdapter(WinRTReferenceValueAdapters.string, integer)
        for (fail in listOf(false, true)) {
            val entry = object : Map.Entry<String, Int> {
                override val key = "key"
                override val value: Int
                    get() {
                        if (fail) throw WinRTIllegalStateException("Value failed", KnownHResults.E_FAIL)
                        return 42
                    }
            }
            pair.marshaller(entry).use { reference ->
                val pointer = reference.pointer.asRawAddress()
                val count = requireNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                val owned = reference.acquireOwnedPointer().asRawAddress()
                if (fail) {
                    assertFailsWith<WinRTRuntimeException> { pair.projectOwnedAbi(owned) }
                } else {
                    val result = pair.projectOwnedAbi(owned)
                    assertEquals("key", result.key)
                    assertEquals(42, result.value)
                    IUnknownReference(reference.pointer, reference.interfaceId, preventReleaseOnDispose = true).use {
                        assertEquals(result, pair.projector(it))
                    }
                }
                assertEquals(count, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            }
        }
    }

    @Test
    fun null_key_value_pair_uses_projected_defaults_without_unboxing_null() {
        // CsWinRT Projections/KeyValuePair.cs FromAbi(0) returns default(KeyValuePair<K,V>).
        val integer = WinRTReferenceValueAdapters.valueType(Int::class, "Int32", WinRTTypeSignature.int32(), IID.NullableInt)
        val pair = winRTKeyValuePairAdapter(integer, WinRTReferenceValueAdapters.object_)
        val result = pair.projectAbi(PlatformAbi.nullPointer)
        assertEquals(0, result.key)
        assertEquals(null, result.value)
        assertFailsWith<WinRTInvalidCastException> { integer.projector(null) }
        val nested = winRTKeyValuePairAdapter(WinRTReferenceValueAdapters.string, pair)
            .projectAbi(PlatformAbi.nullPointer)
        // Kotlin's non-null HSTRING mapping deliberately uses "" for CLR default(string).
        assertEquals("", nested.key)
        assertEquals(0, nested.value.key)
        assertEquals(null, nested.value.value)
        assertEquals(null, WinRTReferenceValueAdapters.nullableReference(WinRTReferenceValueAdapters.inspectable).defaultValue())
    }

    @Test
    fun nullable_reference_elements_preserve_null_and_the_underlying_signature() {
        // CsWinRT MarshalInterface<T>.FromAbi/CreateMarshaler in Marshalers.cs.
        val allocated = mutableListOf<AutoCloseable>()
        try {
            val original = labelAdapter(allocated)
            val nullable = WinRTReferenceValueAdapters.nullableReference(original)
            assertSame(original.typeSignature, nullable.typeSignature)
            assertEquals(original.projectedTypeName, nullable.projectedTypeName)
            assertEquals(null, nullable.projectAbi(PlatformAbi.nullPointer))
            assertEquals(null, nullable.projectOwnedAbi(PlatformAbi.nullPointer))
            nullable.createInputMarshaler(null).use { assertTrue(PlatformAbi.isNull(it.abi)) }
            nullable.createOutputMarshaler(null).use { assertTrue(PlatformAbi.isNull(it.abi)) }
            nullable.createInputMarshaler("reference").use { assertEquals("reference", nullable.projectAbi(it.abi)) }
            assertFailsWith<IllegalArgumentException> {
                WinRTReferenceValueAdapters.nullableReference(WinRTReferenceValueAdapters.string)
            }
        } finally {
            allocated.asReversed().forEach(AutoCloseable::close)
        }
    }

    @Test
    fun explicit_dictionary_keys_keep_their_own_reference_across_reentrant_close_and_failure() {
        val keys = WinRTReferenceValueAdapters.object_
        val values = WinRTReferenceValueAdapters.string
        val type = keys.mapType(values, mutable = false)
        DictionaryLookupFixture(keys.mapType(values, mutable = true).interfaceId, type.interfaceId).use { fixture ->
            WinRTReadOnlyDictionaryProjection.FromAbiHelper(fixture.viewReference(), keys, values, type).use { view ->
                WinRTInspectableComObject.inspectableBox(Any()).use { box ->
                    fixture.present = true
                    box.createPrimaryReference().use { source ->
                        val address = source.pointer
                        IInspectableReference(address, preventReleaseOnDispose = true).use { borrowed ->
                            val before = box.currentReferenceCount()
                            var during = -1
                            fixture.onLookup = {
                                source.close()
                                during = box.currentReferenceCount()
                            }
                            assertEquals("previous", view[borrowed])
                            assertEquals(address.asRawAddress(), fixture.keySeen)
                            assertEquals(before, during)
                            assertEquals(before - 1, box.currentReferenceCount())
                        }
                    }
                    fixture.onLookup = null
                    fixture.lookupHr = KnownHResults.E_FAIL.value
                    box.createReference(IID.IUnknown).use { unknown ->
                        val before = box.currentReferenceCount()
                        assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { view[unknown] }.hResult)
                        assertEquals(before, box.currentReferenceCount())
                    }
                    assertEquals("LLH", fixture.trace.toString())
                    assertEquals(1, box.currentReferenceCount())
                }
            }
        }
    }

    @Test
    fun owned_vector_size_consumes_one_reference_on_success_and_failure() {
        val iid = WinRTCollectionInterfaceIds.vector(WinRTReferenceValueAdapters.string.typeSignature)
        val unused = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Int32_Ptr) { error("unexpected GetAt") }
        var status = KnownHResults.S_OK
        val size = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            PlatformAbi.writeInt32(args.single() as RawAddress, -1)
            status.value
        }
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(unused, size)))).use { vector ->
            val initial = vector.currentReferenceCount()
            fun read() = readOwnedVectorSize(checkNotNull(vector.tryCreateDetachedReference(iid)))
            assertEquals(UInt.MAX_VALUE, read())
            assertEquals(initial, vector.currentReferenceCount())
            status = KnownHResults.E_FAIL
            assertEquals(status, assertFailsWith<WinRTRuntimeException> { read() }.hResult)
            assertEquals(initial, vector.currentReferenceCount())
        }
    }

    @Test
    fun string_dictionary_keys_preserve_the_complete_borrowed_utf16_value() {
        // The borrowed key must survive the complete Lookup call.
        val strings = WinRTReferenceValueAdapters.string
        val mapType = mapTypeHandleFor(strings, strings)
        val viewType = mapViewTypeHandleFor(strings, strings)
        val keys = listOf("", "a", "a\u0000b", "\u6c49\ud83d\ude03", "\ud800", "x".repeat(63),
            "y".repeat(64), "z".repeat(255), "q".repeat(256), "r".repeat(4096))
        DictionaryLookupFixture(mapType.interfaceId, viewType.interfaceId).use { fixture ->
            WinRTDictionaryProjection.FromAbiHelper(fixture.mapReference(), strings, strings, mapType).use { projected ->
                val observed = mutableListOf<String>()
                fixture.present = true
                fixture.onLookup = { observed += NativeStringMarshaller.fromAbi(fixture.keySeen) }
                for (key in keys) assertEquals("previous", projected[key])
                assertEquals(keys, observed)
                assertEquals(keys.size, fixture.lookups)
            }
        }
    }

    @Test
    fun fused_map_checks_and_expected_hits_consume_exactly_one_owned_result() {
        for (literal in listOf(false, true)) verifyFusedMap(literal)
    }

    private fun verifyFusedMap(literal: Boolean) {
        val keys = WinRTReferenceValueAdapters.string
        val values = WinRTReferenceValueAdapters.object_
        val type = keys.mapType(values, mutable = true)
        val fallback = mapOf("k" to Any())
        assertTrue(hasNonNullTypedWinRTMapValue(fallback, "k", null, null))
        assertTrue(!hasNonNullTypedWinRTMapValue(fallback, "absent", null, null))
        DictionaryLookupFixture(type.interfaceId, keys.mapType(values, mutable = false).interfaceId).use { fixture ->
            WinRTDictionaryProjection.FromAbiHelper(fixture.mapReference(), keys, values, type).use { map ->
                val owner = map.nativeObject.comPtr
                val handle = if (literal) cachedLiteralHString(owner, "key") else RawAddress.Null
                fun checkValue() = if (literal) hasLiteralWinRTMapValue(map, "key", values, owner, handle)
                    else hasNonNullTypedWinRTMapValue(map, "key", values, owner)
                WinRTInspectableComObject.inspectableBox(Any()).use { box ->
                    box.createPrimaryReference().use { source ->
                        val count = box.currentReferenceCount()
                        val address = source.pointer.asRawAddress()
                        fixture.present = true
                        fixture.ownedResult = { source.acquireOwnedPointer().asRawAddress() }
                        assertTrue(checkValue())
                        assertEquals(count, box.currentReferenceCount())
                        if (literal) {
                            assertEquals(RawAddress.Null, cachedLiteralHString(owner, ""))
                            assertTrue(hasLiteralWinRTMapValue(map, "", values, owner, RawAddress.Null))
                        }
                        fun matched() = readStringMapWithHandle(owner, "key", values, handle, MAP_RELEASE_EXPECTED, address.value) { out, hit ->
                            if (hit) {
                                assertTrue(PlatformAbi.isNull(out))
                            } else {
                                assertEquals(address, out)
                                assertEquals(count + 1, box.currentReferenceCount())
                                WinRTPlatformApi.releaseRaw(out)
                            }
                            hit
                        }
                        assertEquals(true, matched())
                        val other = box.createPrimaryReference()
                        fixture.onLookup = other::close
                        assertEquals(false, matched())
                        fixture.onLookup = null
                        assertEquals(count, box.currentReferenceCount())
                        fixture.ownedResult = { RawAddress.Null }
                        assertTrue(!checkValue())
                        fixture.ownedResult = { source.acquireOwnedPointer().asRawAddress() }
                        fixture.writeValueOnFailure = true
                        fixture.lookupHr = KnownHResults.E_BOUNDS.value
                        assertTrue(!checkValue())
                        fixture.lookupHr = KnownHResults.E_FAIL.value
                        assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { checkValue() }.hResult)
                        fixture.present = false
                        fixture.trace.clear()
                        assertTrue(!checkValue())
                        assertTrue(!checkValue())
                        assertEquals("LHH", fixture.trace.toString())
                        assertEquals(count, box.currentReferenceCount())
                        map.close()
                        assertFailsWith<WinRTObjectDisposedException> { checkValue() }
                    }
                }
            }
        }
    }

    @Test
    fun dictionary_lookup_disambiguates_only_ambiguous_failures_and_remembers_misses() {
        val strings = WinRTReferenceValueAdapters.string
        val mapType = mapTypeHandleFor(strings, strings)
        val viewType = mapViewTypeHandleFor(strings, strings)
        for (failure in listOf(KnownHResults.E_FAIL.value, 0x80070002.toInt())) {
            DictionaryLookupFixture(mapType.interfaceId, viewType.interfaceId).use { fixture ->
                WinRTDictionaryProjection.FromAbiHelper(fixture.mapReference(), strings, strings, mapType).use { map ->
                    fixture.present = true
                    assertEquals("previous", map["hit"])
                    fixture.present = false
                    fixture.lookupHr = KnownHResults.E_BOUNDS.value
                    assertNull(map["bounds"])
                    assertEquals("LL", fixture.trace.toString())
                    fixture.lookupHr = failure
                    fixture.hasKeyHr = KnownHResults.E_BOUNDS.value
                    assertEquals(failure, assertFailsWith<WinRTRuntimeException> { map["error"] }.hResult?.value)
                    fixture.hasKeyHr = KnownHResults.S_OK.value
                    assertNull(map["missing"])
                    assertNull(map["again"])
                    assertEquals("LLLHLHH", fixture.trace.toString())
                }
            }
        }
    }

    @Test
    fun missing_dictionary_keys_adapt_get_and_preflight_put_and_remove() {
        // WinUI ResourceDictionary can fail Lookup with E_FAIL rather than E_BOUNDS.
        val allocated = mutableListOf<AutoCloseable>()
        try {
            for (keyAdapter in listOf(WinRTReferenceValueAdapters.string, labelAdapter(allocated))) {
                val valueAdapter = WinRTReferenceValueAdapters.string
                val mapType = mapTypeHandleFor(keyAdapter, valueAdapter)
                val viewType = mapViewTypeHandleFor(keyAdapter, valueAdapter)
                DictionaryLookupFixture(mapType.interfaceId, viewType.interfaceId).use { fixture ->
                    WinRTDictionaryProjection.FromAbiHelper(fixture.mapReference(), keyAdapter, valueAdapter, mapType).use { map ->
                        assertEquals(null, map["missing"])
                        assertEquals(null, map.remove("missing"))
                        assertEquals(null, map.put("missing", "value"))
                        assertEquals(1, fixture.lookups)
                        assertEquals("previous", map.put("missing", "replacement"))
                        assertEquals("previous", map.remove("missing"))
                        assertEquals(null, map["missing"])
                        assertEquals(3, fixture.lookups)
                    }
                    var returned = 0
                    val viewValues = object : WinRTReferenceValueAdapter<String>(
                        valueAdapter.projectedTypeName, valueAdapter.typeSignature, valueAdapter.projector, valueAdapter.marshaller,
                    ) {
                        override fun projectOwnedAbi(pointer: RawAddress) = valueAdapter.projectOwnedAbi(pointer)
                        override fun disposeAbi(pointer: RawAddress) {
                            returned++
                            valueAdapter.disposeAbi(pointer)
                        }
                    }
                    WinRTReadOnlyDictionaryProjection.FromAbiHelper(fixture.viewReference(), keyAdapter, viewValues, viewType).use { view ->
                        assertEquals(null, view["missing"])
                        assertEquals(4, fixture.lookups)
                        fixture.present = true
                        fixture.lookupHr = KnownHResults.E_FAIL.value
                        assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { view["key"] }.hResult)
                        assertEquals(5, fixture.lookups)
                        fixture.hasKeyHr = KnownHResults.S_OK.value
                        // Both failures deliver an independent HSTRING. Only Lookup can own one.
                        fixture.writeValueOnFailure = true
                        fixture.lookupHr = KnownHResults.E_BOUNDS.value
                        assertEquals(null, view["deleted-between-calls"])
                        fixture.lookupHr = KnownHResults.E_FAIL.value
                        assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { view["key"] }.hResult)
                        assertEquals(2, returned)
                        // The public adapter has a separate key factory and virtual lookup.
                        WinRTMapViewAdapter(
                            fixture.viewReference(),
                            viewType.interfaceId, viewType.interfaceId, viewType.interfaceId,
                            keyAdapter, viewValues, keyAdapter::createInputMarshaler,
                        ).use { custom ->
                            fixture.trace.clear()
                            fixture.lookupHr = KnownHResults.E_BOUNDS.value
                            assertNull(custom["removed"])
                            assertEquals("L", fixture.trace.toString())
                            assertEquals(3, returned)
                        }
                        fixture.lookupHr = KnownHResults.S_OK.value
                        fixture.value = ""
                        fixture.onHasKey = view::close
                        // A successful null HSTRING projects to "", even after reentrant Close.
                        assertEquals("", view["key"])
                        assertFailsWith<WinRTObjectDisposedException> { view["closed"] }
                    }
                }
            }
        } finally {
            allocated.closeAll()
        }
    }

    @Test
    fun dictionary_entry_operations_probe_each_key_once() {
        val text = WinRTReferenceValueAdapters.string
        val mapId = mapInterfaceIdFor(text, text)
        val viewId = mapViewInterfaceIdFor(text, text)
        DictionaryLookupFixture(mapId, viewId).use { fixture ->
            requireNotNull(WinRTDictionaryProjection.fromAbi(fixture.owned(mapId), text, text)).use { map ->
                requireNotNull(WinRTReadOnlyDictionaryProjection.fromAbi(fixture.owned(viewId), text, text)).use { view ->
                    val entry = mutableMapOf("key" to "previous").entries.single()
                    val other = mutableMapOf("key" to "different").entries.single()
                    val calls = mutableListOf<String>()
                    fun record(operation: () -> Unit) {
                        fixture.trace.clear()
                        operation()
                        calls += fixture.trace.toString()
                    }
                    fixture.present = true
                    record { assertTrue(view.entries.contains(entry)) }
                    record { assertTrue(map.entries.contains(entry)) }
                    record { assertTrue(!map.entries.remove(other)) }
                    record { assertTrue(map.entries.remove(entry)) }
                    record { assertTrue(!map.entries.remove(entry)) }
                    record { assertNull(map.remove("key")) }
                    fixture.present = true
                    record { assertEquals("previous", map.remove("key")) }
                    // H = HasKey, L = Lookup, R = Remove, recorded by the COM host.
                    assertEquals(listOf("HL", "HL", "HL", "HLR", "H", "H", "HLR"), calls)
                }
            }
        }
    }

    @Test
    fun int_dictionary_uses_the_value_abi_for_entries_and_updates() {
        val integer = WinRTReferenceValueAdapters.valueType(Int::class, "Int32", WinRTTypeSignature.int32(), IID.NullableInt)
        val iid = mapInterfaceIdFor(integer, integer)
        val backing = linkedMapOf<Int, Int>()
        WinRTInspectableComObject(
            WinRTDictionaryProjection.ccwInterfaceDefinitions(integer, integer),
            defaultInterfaceId = iid,
            managedValue = backing,
        ).use { host ->
            requireNotNull(WinRTDictionaryProjection.fromAbi(host.acquireReference(iid), integer, integer)).use { map ->
                val entry = mutableMapOf(-7 to Int.MIN_VALUE).entries.single()
                assertNull(map.put(entry.key, entry.value))
                assertEquals(entry.value, backing[entry.key])
                assertTrue(map.entries.contains(entry))
                assertTrue(map.entries.remove(entry))
                assertTrue(!map.entries.remove(entry))
                map[entry.key] = 0
                assertEquals(0, map.remove(entry.key))
                assertTrue(backing.isEmpty())
            }
        }
    }

    @Test
    fun map_adapter_keeps_one_custom_marshaler_through_entry_removal() {
        val text = WinRTReferenceValueAdapters.string
        val iid = mapInterfaceIdFor(text, text)
        DictionaryLookupFixture(iid, mapViewInterfaceIdFor(text, text)).use { fixture ->
            var marshaled = 0
            var seen: String? = null
            fixture.present = true
            fixture.onHasKey = { seen = NativeStringMarshaller.fromAbi(fixture.keySeen) }
            WinRTMapAdapter(fixture.mapReference(), IID.IUnknown, IID.IUnknown, text, text) { key ->
                marshaled++
                text.createInputMarshaler("mapped-$key")
            }.use { map ->
                assertTrue(map.entries.remove(mutableMapOf("key" to "previous").entries.single()))
                assertEquals(1, marshaled)
                assertEquals("mapped-key", seen)
                assertTrue(fixture.removedWithSameKey)
                assertEquals("HLR", fixture.trace.toString())
            }
        }
    }

    @Test
    fun dictionary_entries_distinguish_null_from_missing_and_concurrent_deletion() {
        val text = WinRTReferenceValueAdapters.string
        val values = WinRTReferenceValueAdapters.nullableReference(WinRTReferenceValueAdapters.inspectable)
        val mapId = mapInterfaceIdFor(text, values)
        val viewId = mapViewInterfaceIdFor(text, values)
        DictionaryLookupFixture(mapId, viewId).use { fixture ->
            fixture.value = null
            requireNotNull(WinRTDictionaryProjection.fromAbi(fixture.owned(mapId), text, values)).use { map ->
                val entry = mutableMapOf<String, IInspectableReference?>("key" to null).entries.single()
                assertTrue(!map.entries.contains(entry))
                assertTrue(!map.entries.remove(entry))
                fixture.present = true
                assertTrue(map.entries.contains(entry))
                fixture.lookupHr = KnownHResults.E_BOUNDS.value
                assertTrue(!map.entries.contains(entry))
                assertTrue(!map.entries.remove(entry))
                assertNull(map.remove("key"))
                assertTrue('R' !in fixture.trace)
                fixture.lookupHr = KnownHResults.S_OK.value
                fixture.removeHr = KnownHResults.E_BOUNDS.value
                assertTrue(!map.entries.remove(entry))
                assertNull(map.remove("key"))
                fixture.removeHr = KnownHResults.E_FAIL.value
                assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { map.entries.remove(entry) }.hResult)
                fixture.hasKeyHr = KnownHResults.E_BOUNDS.value
                assertEquals(KnownHResults.E_BOUNDS, assertFailsWith<WinRTRuntimeException> { map.remove("key") }.hResult)
                fixture.hasKeyHr = KnownHResults.S_OK.value
                fixture.removeHr = KnownHResults.S_OK.value
                fixture.trace.clear()
                assertTrue(map.entries.remove(entry))
                assertEquals("HLR", fixture.trace.toString())
                assertTrue(!fixture.present)
            }
        }
    }

    @Test
    fun string_dictionary_lookup_preserves_utf16_across_reentrant_calls() {
        // CsWinRT HStringMarshaller.ConvertToUnmanagedUnsafe: the terminator is
        // outside the logical length, and a borrowed header lives through the call.
        val keys = listOf("", "a\u0000b", "\ud800", "汉\ud83d\ude80", "a".repeat(63), "b".repeat(64), "长".repeat(4096))
        val backing = keys.mapIndexed { index, key -> key to "value-$index" }.toMap().toMutableMap()
        var reenter: (() -> Unit)? = null
        val managed = object : MutableMap<String, String> by backing {
            override fun containsKey(key: String): Boolean {
                val nested = reenter
                reenter = null
                nested?.invoke()
                return backing.containsKey(key)
            }
        }
        val text = WinRTReferenceValueAdapters.string
        val pointer = WinRTDictionaryProjection.fromManaged(managed, text, text)
        requireNotNull(WinRTDictionaryProjection.fromAbi(pointer, text, text)).use { map ->
            keys.forEach { key -> assertEquals(backing.getValue(key), map[key]) }
            reenter = { assertEquals(backing.getValue(keys.last()), map[keys.last()]) }
            assertEquals(backing.getValue(keys[1]), map[keys[1]])
            assertEquals(null, map["a"])
        }
    }

    @Test
    fun materialized_map_counts_preserve_unsigned_range_and_native_failures() {
        val text = WinRTReferenceValueAdapters.string
        val mapId = mapInterfaceIdFor(text, text)
        val viewId = mapViewInterfaceIdFor(text, text)
        DictionaryLookupFixture(mapId, viewId).use { fixture ->
            fun verify(map: Map<String, String>) {
                fixture.sizeBits = Int.MAX_VALUE
                assertEquals(Int.MAX_VALUE, map.size)
                fixture.sizeBits = Int.MIN_VALUE
                assertFailsWith<IllegalStateException> { map.entries.size }
                fixture.sizeHr = KnownHResults.E_FAIL.value
                assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { map.size }.hResult)
                fixture.sizeHr = KnownHResults.S_OK.value
            }
            checkNotNull(WinRTDictionaryProjection.fromAbi(fixture.owned(mapId), text, text)).use(::verify)
            checkNotNull(WinRTReadOnlyDictionaryProjection.fromAbi(fixture.owned(viewId), text, text)).use(::verify)
        }
    }

    @Test
    fun generated_map_count_checks_uint_range_hresult_and_reentrant_close() {
        // CsWinRT Runtime2 IMapMethods.Count and IReadOnlyDictionaryMethods.Count share the checked Size ABI.
        val text = WinRTReferenceValueAdapters.string
        val mapId = mapInterfaceIdFor(text, text)
        val viewId = mapViewInterfaceIdFor(text, text)
        DictionaryLookupFixture(mapId, viewId).use { fixture ->
            for ((iid, count) in listOf(mapId to WinRTDictionaryProjection::count, viewId to WinRTReadOnlyDictionaryProjection::count)) {
                IUnknownReference(fixture.owned(iid).asRawComPtr(), iid).use { reference ->
                    fixture.sizeBits = Int.MAX_VALUE
                    assertEquals(Int.MAX_VALUE, count(reference))
                    fixture.sizeBits = Int.MIN_VALUE
                    assertFailsWith<IllegalStateException> { count(reference) }
                    fixture.sizeHr = KnownHResults.E_FAIL.value
                    assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { count(reference) }.hResult)
                    fixture.sizeHr = KnownHResults.S_OK.value
                    fixture.sizeBits = 3
                    fixture.onSize = reference::close
                    assertEquals(3, count(reference))
                    assertFailsWith<WinRTObjectDisposedException> { count(reference) }
                    fixture.onSize = null
                }
            }
        }
    }

    @Test
    fun projecting_a_map_does_not_require_its_value_descriptor_for_key_only_operations() {
        // The closed TValue determines its ABI shape; resolving a custom struct's
        // descriptor belongs to its first value operation (CsWinRT IMapMethodsImpl).
        class LateValue
        val key = WinRTReferenceValueAdapters.string
        val value = WinRTReferenceValueAdapters.valueType(
            LateValue::class, "Test.LateValue", WinRTTypeSignature.struct("Test.LateValue", WinRTTypeSignature.int32()),
        )
        val id = mapInterfaceIdFor(key, value)
        DictionaryLookupFixture(id, mapViewInterfaceIdFor(key, value)).use { fixture ->
            requireNotNull(WinRTDictionaryProjection.fromAbi(fixture.owned(id), key, value)).use { map ->
                fixture.present = true
                fixture.onHasKey = {
                    // The outer call has already written true into its own output slot.
                    fixture.onHasKey = null
                    fixture.present = false
                    assertEquals(false, map.containsKey("absent"))
                }
                assertEquals(true, map.containsKey("a\u0000b"))
                val longKey = "x".repeat(255) + "\u0000"
                fixture.present = true
                fixture.onHasKey = { assertEquals(longKey, NativeStringMarshaller.fromAbi(fixture.keySeen)) }
                fixture.hasKeyHr = KnownHResults.E_BOUNDS.value
                val failure = assertFailsWith<WinRTRuntimeException> { map.containsKey(longKey) }
                assertEquals(KnownHResults.E_BOUNDS, failure.hResult)
                map.close()
                assertFailsWith<WinRTObjectDisposedException> { map.containsKey("closed") }
                assertEquals(0, fixture.lookups)
            }
        }
    }

    @Test
    fun closed_map_projection_consumes_its_owned_abi_on_descriptor_or_wrapper_failure() {
        // CsWinRT Attach: descriptor or wrapper construction must consume one owned reference exactly once.
        val text = WinRTReferenceValueAdapters.string
        val iid = mapInterfaceIdFor(text, text)
        val failure = IllegalStateException("descriptor failed")
        WinRTInspectableComObject(
            WinRTDictionaryProjection.ccwInterfaceDefinitions(text, text),
            defaultInterfaceId = iid,
            managedValue = mutableMapOf<String, String>(),
        ).use { host ->
            host.createReference(iid).use { original ->
                val p = original.pointer.asRawAddress()
                fun count() = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(p))
                val initial = count()
                val failing = object : WinRTReferenceValueAdapter<String>(
                    text.projectedTypeName, text.typeSignature, { error("unused") }, { error("unused") },
                ) {
                    override val projectionMapping: Any? get() = throw failure
                }
                assertSame(failure, assertFailsWith<IllegalStateException> {
                    WinRTDictionaryProjection.fromBorrowedAbi(p, text, failing)
                })
                assertEquals(initial, count())
                assertSame(failure, assertFailsWith<IllegalStateException> {
                    WinRTDictionaryProjection.fromAbi(original.acquireOwnedPointer().asRawAddress(), text, failing, iid)
                })
                assertEquals(initial, count())

                val transferred = original.acquireOwnedPointer().asRawAddress()
                assertEquals(initial + 1u, count())
                assertSame(failure, assertFailsWith<IllegalStateException> {
                    ComWrappersSupport.createRcwForOwnedInterfaceProjection<IWinRTObject>(
                        transferred, iid, { throw failure },
                    ) { _, _ -> error("Wrapper factory ran after descriptor failure") }
                })
                assertEquals(initial, count())

                lateinit var partial: IUnknownReference
                assertSame(failure, assertFailsWith<IllegalStateException> {
                    ComWrappersSupport.createRcwForOwnedInterfaceProjection<IWinRTObject>(
                        original.acquireOwnedPointer().asRawAddress(), iid, { WinRTTypeHandle("Test.Map", iid) },
                    ) { owner, _ ->
                        partial = IUnknownReference(owner)
                        throw failure
                    }
                })
                assertTrue(partial.isDisposed)
                partial.close()
                assertEquals(initial, count())
            }
        }
    }

    @Test
    fun map_output_uses_the_requested_interface_when_the_native_slot_is_different() {
        // CsWinRT IMap marshalling: GetThisPtr may copy the exact interface, but a
        // second closed IMap IID on the same identity has its own ABI pointer.
        val text = WinRTReferenceValueAdapters.string
        val value = WinRTReferenceValueAdapters.inspectable
        val first = mapInterfaceIdFor(text, text)
        val second = mapInterfaceIdFor(text, value)
        val interfaces = listOf(
            WinRTDictionaryProjection.ccwInterfaceDefinitions(text, text).single { it.interfaceId == first },
            WinRTDictionaryProjection.ccwInterfaceDefinitions(text, value).single { it.interfaceId == second },
        )
        WinRTInspectableComObject(interfaces, defaultInterfaceId = first, managedValue = mutableMapOf<String, Any?>()).use { host ->
            requireNotNull(WinRTDictionaryProjection.fromAbi(host.acquireReference(first), text, text, first)).use { map ->
                host.createReference(second).use { expected ->
                    val output = WinRTDictionaryProjection.fromManaged(map, text, text, second)
                    WinRTMapReference(output, second).use { actual ->
                        assertEquals(expected.pointer, actual.pointer)
                        assertEquals(0u, actual.size())
                    }
                }
            }
        }
    }

    @Test
    fun reentrant_closed_projection_releases_the_unpublished_owner() =
        checkUnpublishedOwner { publish -> publish() }

    @Test
    fun closed_projection_releases_the_unpublished_owner_when_another_thread_wins() =
        checkUnpublishedOwner { publish ->
            runReferenceContentionWorkers(1) {
                RuntimeScope.initializeMultithreaded().use { publish() }
            }
        }

    private fun checkUnpublishedOwner(publishDuringConstruction: (() -> Unit) -> Unit) =
        RuntimeScope.initializeMultithreaded().use {
            checkUnpublishedOwnerInApartment(publishDuringConstruction)
        }

    private fun checkUnpublishedOwnerInApartment(publishDuringConstruction: (() -> Unit) -> Unit) {
        val text = WinRTReferenceValueAdapters.string
        val iid = mapInterfaceIdFor(text, text)
        WinRTInspectableComObject(
            WinRTDictionaryProjection.ccwInterfaceDefinitions(text, text),
            defaultInterfaceId = iid,
            managedValue = mutableMapOf("key" to "value"),
        ).use { host ->
            host.createReference(iid).use { original ->
                val pointer = original.pointer.asRawAddress()
                fun count() = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                val initial = count()
                lateinit var winner: WinRTDictionaryProjection.FromAbiHelper<String, String>
                lateinit var unpublished: WinRTCollectionReferenceBase
                // Reenter while the real map wrapper selects its lookup implementation.
                var hasPublished = false
                val keys = object : WinRTReferenceValueAdapter<String>(
                    text.projectedTypeName, text.typeSignature, text.projector, text.marshaller,
                ) {
                    override fun <V> mapLookup(
                        reference: WinRTCollectionReferenceBase,
                        values: WinRTReferenceValueAdapter<V>,
                    ): (String) -> V? {
                        if (!hasPublished) {
                            unpublished = reference
                            hasPublished = true
                            val sameKeys = this
                            publishDuringConstruction {
                                winner = requireNotNull(WinRTDictionaryProjection.fromAbi(
                                    original.acquireOwnedPointer().asRawAddress(), sameKeys, text, iid,
                                ))
                            }
                        }
                        return text.mapLookup(reference, values)
                    }
                }
                val result = WinRTDictionaryProjection.fromAbi(
                    original.acquireOwnedPointer().asRawAddress(), keys, text, iid,
                )
                winner.use {
                    unpublished.use {
                        assertSame(winner, result)
                        assertEquals(initial + 1u, count())
                        assertTrue(unpublished.isDisposed)
                        assertEquals("value", winner["key"])
                    }
                }
                assertEquals(initial, count())
            }
        }
    }

    @Test
    fun a_reentrant_type_check_preserves_the_new_closed_projection() {
        val text = WinRTReferenceValueAdapters.string
        val iid = mapInterfaceIdFor(text, text)
        val address = 17L
        ComWrappersSupport.clearRuntimeCache()
        try {
            requireNotNull(WinRTDictionaryProjection.fromAbi(
                WinRTDictionaryProjection.fromManaged(mutableMapOf("key" to "replacement"), text, text), text, text, iid,
            )).use { replacement ->
                val previous = object : IWinRTObject {
                    override val nativeObject get() = replacement.nativeObject
                    override val primaryTypeHandle: WinRTTypeHandle? get() {
                        ComWrappersSupport.cacheClosedInterfaceRcw(address, iid, replacement)
                        return null
                    }
                }
                ComWrappersSupport.cacheClosedInterfaceRcw(address, iid, previous)
                assertNull(ComWrappersSupport.findClosedInterfaceRcw(address, iid))
                assertSame(replacement, ComWrappersSupport.findClosedInterfaceRcw(address, iid))
            }
        } finally { ComWrappersSupport.clearRuntimeCache() }
    }

    @Test
    fun publication_preserves_a_reentrant_replacement_of_an_invalid_entry() {
        val text = WinRTReferenceValueAdapters.string
        val iid = mapInterfaceIdFor(text, text)
        fun project(value: String) = requireNotNull(WinRTDictionaryProjection.fromAbi(
            WinRTDictionaryProjection.fromManaged(mutableMapOf("key" to value), text, text), text, text, iid,
        ))

        val canonical = 17L
        val alias = 18L
        ComWrappersSupport.clearRuntimeCache()
        try {
            project("candidate").use { candidate ->
                project("replacement").use { replacement ->
                    val stale = object : IWinRTObject {
                        override val nativeObject get() = replacement.nativeObject
                        override val primaryTypeHandle: WinRTTypeHandle? get() {
                            ComWrappersSupport.cacheClosedInterfaceRcw(canonical, iid, replacement)
                            return null
                        }
                    }
                    ComWrappersSupport.cacheClosedInterfaceRcw(canonical, iid, stale)
                    assertSame(replacement, ComWrappersSupport.publishClosedInterfaceRcw(candidate, canonical, alias, iid))
                    assertSame(replacement, ComWrappersSupport.findClosedInterfaceRcw(canonical, iid))
                    assertSame(replacement, ComWrappersSupport.findClosedInterfaceRcw(alias, iid))
                }
            }
        } finally { ComWrappersSupport.clearRuntimeCache() }
    }

    @Test
    fun canonical_closed_projection_wins_and_a_lone_live_alias_restores_it() {
        val text = WinRTReferenceValueAdapters.string
        val iid = mapInterfaceIdFor(text, text)
        fun project(value: String) = requireNotNull(WinRTDictionaryProjection.fromAbi(
            WinRTDictionaryProjection.fromManaged(mutableMapOf("key" to value), text, text), text, text, iid,
        ))

        // Exercise the address-keyed identity table directly. No ABI call uses these keys.
        val canonical = 1L
        val alias = 2L
        ComWrappersSupport.clearRuntimeCache()
        try {
            project("canonical").use { winner ->
                project("alias").use { other ->
                    ComWrappersSupport.cacheClosedInterfaceRcw(canonical, iid, winner)
                    ComWrappersSupport.cacheClosedInterfaceRcw(alias, iid, other)
                    assertSame(winner, ComWrappersSupport.findClosedInterfaceAfterDirectMiss(canonical, alias, iid))
                    assertSame(winner, ComWrappersSupport.findClosedInterfaceRcw(alias, iid))

                    winner.close()
                    ComWrappersSupport.cacheClosedInterfaceRcw(alias, iid, other)
                    assertSame(other, ComWrappersSupport.findClosedInterfaceAfterDirectMiss(canonical, alias, iid))
                    assertSame(other, ComWrappersSupport.findClosedInterfaceRcw(canonical, iid))
                }
            }
        } finally {
            ComWrappersSupport.clearRuntimeCache()
        }
    }

    @Test
    fun map_readers_preserve_the_requested_type_name_for_the_same_abi_signature() {
        val keys = WinRTReferenceValueAdapters.string
        fun numbers(name: String) = WinRTReferenceValueAdapters.valueType(Int::class, name, WinRTTypeSignature.int32())
        val source = numbers("Source.Int")
        val target = numbers("Target.Int")
        val items = mutableMapOf("a" to 42)
        val map = WinRTDictionaryProjection.fromManaged(items, keys, source)
        checkNotNull(WinRTDictionaryProjection.fromAbi(map, keys, target)).use {
            assertEquals(mapTypeHandleFor(keys, target), it.primaryTypeHandle)
            assertEquals(42, it["a"])
        }
        val view = WinRTReadOnlyDictionaryProjection.fromManaged(items, keys, source)
        checkNotNull(WinRTReadOnlyDictionaryProjection.fromAbi(view, keys, target)).use {
            assertEquals(mapViewTypeHandleFor(keys, target), it.primaryTypeHandle)
            assertEquals(42, it["a"])
        }
    }

    @Test
    fun dictionary_projection_preserves_each_requested_value_mapping_on_the_same_interface() {
        val strings = WinRTReferenceValueAdapters.string
        data class TextValue(val text: String)
        val wrappedText = object : WinRTReferenceValueAdapter<TextValue>(
            strings.projectedTypeName, strings.typeSignature,
            { error("String values are projected through the HSTRING ABI") },
            { error("String values are marshalled through the HSTRING ABI") },
        ) {
            override val abiValueIsComReference: Boolean get() = false
            override fun createInputMarshaler(value: TextValue) = strings.createInputMarshaler(value.text)
            override fun createOutputMarshaler(value: TextValue) = strings.createOutputMarshaler(value.text)
            override fun projectAbi(pointer: RawAddress) = TextValue(strings.projectAbi(pointer))
            override fun projectOwnedAbi(pointer: RawAddress) = TextValue(strings.projectOwnedAbi(pointer))
            override fun disposeAbi(pointer: RawAddress) = strings.disposeAbi(pointer)
        }
        val regularList = WinRTListProjection.referenceAdapter("List", strings)
        val wrappedList = WinRTListProjection.referenceAdapter("List", wrappedText)
        val nested = WinRTDictionaryProjection.fromManaged(mutableMapOf<String, MutableList<String>>(), strings, regularList)
        IUnknownReference(nested.asRawComPtr()).use { owner ->
            val regular = checkNotNull(WinRTDictionaryProjection.fromAbi(
                owner.acquireOwnedPointer().asRawAddress(), strings, regularList,
            ))
            try {
                val wrapped = checkNotNull(WinRTDictionaryProjection.fromAbi(
                    owner.acquireOwnedPointer().asRawAddress(), strings, wrappedList,
                ))
                try {
                    assertNotSame<Any>(regular, wrapped)
                } finally {
                    wrapped.close()
                }
            } finally {
                regular.close()
            }
        }
        for (wrappedFirst in listOf(false, true)) {
            val abi = WinRTDictionaryProjection.fromManaged(linkedMapOf("key" to "mapped"), strings, strings)
            IUnknownReference(abi.asRawComPtr()).use { owner ->
                fun readRegular() = checkNotNull(WinRTDictionaryProjection.fromAbi(
                    owner.acquireOwnedPointer().asRawAddress(), strings, strings))
                fun readWrapped() = checkNotNull(WinRTDictionaryProjection.fromAbi(
                    owner.acquireOwnedPointer().asRawAddress(), strings, wrappedText))
                val firstWrapped = if (wrappedFirst) readWrapped() else null
                val regular = readRegular()
                val wrapped = firstWrapped ?: readWrapped()
                try {
                    // Reject incompatible cached views before performing any typed element access.
                    assertNotSame<Any>(regular, wrapped)
                    assertSame(regular, readRegular())
                    assertSame(wrapped, readWrapped())
                    assertEquals(regular.nativeObject.pointer.asRawAddress(), wrapped.nativeObject.pointer.asRawAddress())
                    assertEquals("mapped", regular["key"])
                    assertEquals(TextValue("mapped"), wrapped["key"])
                    val witness = WinRTMapResultWitness()
                    val before = readWinRTMapWithPrevious(wrapped, "key", null, witness)
                    assertEquals(TextValue("mapped"), before)
                    val after = readWinRTMapWithPrevious(wrapped, "key", before, witness)
                    assertEquals(TextValue("mapped"), after)
                    assertNotSame(before, after)
                    wrapped.close()
                    assertEquals("mapped", regular["key"])
                } finally {
                    wrapped.close()
                    regular.close()
                }
            }
        }
    }

    @Test
    fun dictionary_reuses_views_for_equivalent_standard_adapter_factories() {
        val keys = WinRTReferenceValueAdapters.string
        fun <T> checkFactory(factory: () -> WinRTReferenceValueAdapter<T>) {
            val original = factory()
            val equivalent = factory()
            assertNotSame(original, equivalent)
            val pointer = WinRTDictionaryProjection.fromManaged(mutableMapOf<String, T>(), keys, original)
            IUnknownReference(pointer.asRawComPtr()).use { owner ->
                fun project(adapter: WinRTReferenceValueAdapter<T>) =
                    checkNotNull(WinRTDictionaryProjection.fromAbi(owner.acquireOwnedPointer().asRawAddress(), keys, adapter))
                val first = project(original)
                try {
                    val second = project(equivalent)
                    try {
                        assertSame(first, second)
                        assertEquals(0, second.size)
                    } finally {
                        if (second !== first) second.close()
                    }
                } finally {
                    first.close()
                }
            }
        }
        checkFactory { WinRTReferenceValueAdapters.valueType(Int::class, "Int32", WinRTTypeSignature.int32()) }
        checkFactory { WinRTReferenceValueAdapters.nullableReference(WinRTReferenceValueAdapters.inspectable) }
        checkFactory { WinRTIterableProjection.referenceAdapter("Iterable<String>", keys) }
        checkFactory { WinRTListProjection.referenceAdapter("MutableList<String>", keys) }
        checkFactory { WinRTReadOnlyListProjection.referenceAdapter("List<String>", keys) }
        checkFactory { WinRTDictionaryProjection.referenceAdapter("MutableMap<String, String>", keys, keys) }
        checkFactory { WinRTReadOnlyDictionaryProjection.referenceAdapter("Map<String, String>", keys, keys) }
        checkFactory { winRTKeyValuePairAdapter(keys, keys) }
        val signature = WinRTCollectionInterfaceIds.iteratorSignature(keys.typeSignature)
        val iteratorId = ParameterizedInterfaceId.createFromSignature(signature)
        checkFactory { WinRTIteratorProjection.referenceAdapter("Iterator<String>", signature, iteratorId, keys) }
    }

    @Test
    fun dictionary_from_abi_reuses_closed_interface_identity_and_consumes_duplicate_reference() {
        ComWrappersSupport.clearRuntimeCache()
        val adapter = WinRTReferenceValueAdapters.string
        val interfaceId = mapInterfaceIdFor(adapter, adapter)
        val abi = WinRTDictionaryProjection.fromManaged(
            linkedMapOf("existing" to "value"),
            adapter,
            adapter,
        )
        val owner = IUnknownReference(abi.asRawComPtr(), interfaceId)
        var projected: WinRTDictionaryProjection.FromAbiHelper<String, String>? = null

        try {
            val first = requireNotNull(
                WinRTDictionaryProjection.fromAbi(
                    owner.acquireOwnedPointer().asRawAddress(),
                    adapter,
                    adapter,
                    interfaceId,
                ),
            )
            projected = first
            val canonicalPointer = first.nativeObject.pointer.asRawAddress()
            val retainedReferenceCount = requireNotNull(
                WinRTInspectableComObject.tryProbeReferenceCount(canonicalPointer),
            )
            val duplicatePointer = owner.acquireOwnedPointer().asRawAddress()
            assertEquals(
                retainedReferenceCount + 1u,
                WinRTInspectableComObject.tryProbeReferenceCount(duplicatePointer),
            )

            val second = requireNotNull(
                WinRTDictionaryProjection.fromAbi(
                    duplicatePointer,
                    adapter,
                    adapter,
                    interfaceId,
                ),
            )

            assertSame(first, second)
            assertEquals(
                retainedReferenceCount,
                WinRTInspectableComObject.tryProbeReferenceCount(canonicalPointer),
            )
            assertEquals("value", second["existing"])

            first.close()
            projected = null
            val replacement = requireNotNull(
                WinRTDictionaryProjection.fromAbi(
                    owner.acquireOwnedPointer().asRawAddress(),
                    adapter,
                    adapter,
                    interfaceId,
                ),
            )
            projected = replacement
            assertNotSame(first, replacement)
            assertEquals("value", replacement["existing"])
        } finally {
            projected?.close()
            owner.close()
            ComWrappersSupport.clearRuntimeCache()
        }
    }

    @Test
    fun string_collection_helpers_round_trip_hstring_elements() {
        val adapter = WinRTReferenceValueAdapters.string
        val iterableAbi = WinRTIterableProjection.fromManaged(listOf("one", "two"), adapter)
        val map = linkedMapOf("existing" to "value")
        val mapAbi = WinRTDictionaryProjection.fromManaged(map, adapter, adapter)

        try {
            ComObjectReference(
                iterableAbi.asRawComPtr(),
                iterableInterfaceIdFor(adapter),
                preventReleaseOnDispose = true,
            ).use { owner ->
                ComObjectReference(
                    owner.pointer,
                    iterableInterfaceIdFor(adapter),
                    preventReleaseOnDispose = true,
                ).use { borrowed ->
                    WinRTIterableProjection.fromAbi(borrowed.acquireOwnedPointer().asRawAddress(), adapter)!!.use { projected ->
                        assertEquals(listOf("one", "two"), projected.toList())
                    }
                }
            }

            ComObjectReference(
                mapAbi.asRawComPtr(),
                mapInterfaceIdFor(adapter, adapter),
                preventReleaseOnDispose = true,
            ).use { owner ->
                ComObjectReference(
                    owner.pointer,
                    mapInterfaceIdFor(adapter, adapter),
                    preventReleaseOnDispose = true,
                ).use { borrowed ->
                    WinRTDictionaryProjection.fromAbi(
                        borrowed.acquireOwnedPointer().asRawAddress(),
                        adapter,
                        adapter,
                    )!!.use { projected ->
                        assertTrue(projected.containsKey("existing"))
                        assertEquals("value", projected["existing"])
                        assertTrue(!projected.containsKey("missing"))
                        assertEquals(null, projected["missing"])
                        projected["added"] = "new"
                        assertEquals(linkedMapOf("existing" to "value", "added" to "new"), projected.toMap())
                    }
                }
            }
        } finally {
            if (!PlatformAbi.isNull(iterableAbi)) {
                IUnknownReference(iterableAbi.asRawComPtr(), iterableInterfaceIdFor(adapter)).close()
            }
            if (!PlatformAbi.isNull(mapAbi)) {
                IUnknownReference(mapAbi.asRawComPtr(), mapInterfaceIdFor(adapter, adapter)).close()
            }
        }
    }

    @Test
    fun iterable_helpers_round_trip_through_from_managed_and_from_abi() {
        val allocated = mutableListOf<AutoCloseable>()
        val adapter = labelAdapter(allocated)
        val marshaler = WinRTIterableProjection.createMarshaler(listOf("one", "two"), adapter)
            ?: error("Iterable marshaler should not be null.")

        try {
            ComObjectReference(
                marshaler.abi.asRawComPtr(),
                iterableInterfaceIdFor(adapter),
                preventReleaseOnDispose = true,
            ).use { borrowed ->
                WinRTIterableProjection.fromAbi(borrowed.acquireOwnedPointer().asRawAddress(), adapter)!!.use { projected ->
                    assertEquals(listOf("one", "two"), projected.toList())
                    assertEquals(iterableTypeHandleFor(adapter), projected.primaryTypeHandle)
                }
            }
        } finally {
            marshaler.close()
            allocated.closeAll()
        }
    }

    @Test
    fun read_only_list_helpers_expose_vector_view_and_base_iterable() {
        val allocated = mutableListOf<AutoCloseable>()
        val adapter = labelAdapter(allocated)
        val abi = WinRTReadOnlyListProjection.fromManaged(listOf("one", "two"), adapter)

        try {
            ComObjectReference(abi.asRawComPtr(), vectorViewInterfaceIdFor(adapter)).use { owner ->
                ComObjectReference(owner.pointer, vectorViewInterfaceIdFor(adapter), preventReleaseOnDispose = true).use { borrowed ->
                    WinRTVectorViewReference(borrowed.acquireOwnedPointer().asRawAddress(), vectorViewInterfaceIdFor(adapter)).use { vectorView ->
                        assertEquals(2u, vectorView.size())
                        assertEquals("one", projectBorrowedForTest(vectorView.getAtOrNull(0u), adapter))
                        vectorView.queryInterface(iterableInterfaceIdFor(adapter)).getOrThrow().use { iterable ->
                            WinRTIterableReference(
                                iterable.acquireOwnedPointer().asRawAddress(),
                                iterableInterfaceIdFor(adapter),
                            ).use { base ->
                                val iterator = base.first(iteratorInterfaceIdFor(adapter))
                                iterator.use {
                                    assertTrue(it.hasCurrent())
                                    assertEquals("one", projectBorrowedForTest(it.currentOrNull(), adapter))
                                }
                            }
                        }
                    }
                    WinRTReadOnlyListProjection.fromAbi(borrowed.acquireOwnedPointer().asRawAddress(), adapter)!!.use { projected ->
                        assertSame(projected, WinRTReadOnlyListProjection.fromBorrowedAbi(abi, adapter))
                        val iid = vectorViewInterfaceIdFor(adapter)
                        val alternate = vectorViewInterfaceIdFor(WinRTReferenceValueAdapters.string)
                        assertEquals(alternate, adapter.collections.explicitViewShape(alternate).interfaceId)
                        val owned = borrowed.acquireOwnedPointer().asRawAddress()
                        assertSame(projected, WinRTReadOnlyListProjection.fromAbi(owned, adapter, iid))
                        val reader = WinRTReadOnlyListProjection.ownedReader(adapter, iid)
                        assertSame(projected, reader.fromAbi(borrowed.acquireOwnedPointer().asRawAddress()))
                        assertEquals(listOf("one", "two"), projected.toList())
                    }
                }
            }
        } finally {
            allocated.closeAll()
        }
    }

    @Test
    fun object_collection_ccw_outputs_null_values_as_null_inspectable_pointers() {
        val adapter = WinRTReferenceValueAdapters.object_
        val listAbi = WinRTReadOnlyListProjection.fromManaged(listOf<Any?>(null), adapter)
        val iterableAbi = WinRTIterableProjection.fromManaged(listOf<Any?>(null), adapter)

        try {
            ComObjectReference(
                listAbi.asRawComPtr(),
                vectorViewInterfaceIdFor(adapter),
                preventReleaseOnDispose = true,
            ).use { owner ->
                ComObjectReference(owner.pointer, vectorViewInterfaceIdFor(adapter), preventReleaseOnDispose = true).use { borrowed ->
                    WinRTVectorViewReference(borrowed.acquireOwnedPointer().asRawAddress(), vectorViewInterfaceIdFor(adapter)).use { vectorView ->
                        assertEquals(null, vectorView.getAtOrNull(0u))
                        assertEquals(listOf(null), vectorView.getMany(0u, 1))
                    }
                }
            }
            ComObjectReference(
                iterableAbi.asRawComPtr(),
                iterableInterfaceIdFor(adapter),
                preventReleaseOnDispose = true,
            ).use { owner ->
                ComObjectReference(owner.pointer, iterableInterfaceIdFor(adapter), preventReleaseOnDispose = true).use { borrowed ->
                    WinRTIterableReference(borrowed.acquireOwnedPointer().asRawAddress(), iterableInterfaceIdFor(adapter)).use { iterable ->
                        iterable.first(iteratorInterfaceIdFor(adapter)).use { iterator ->
                            assertTrue(iterator.hasCurrent())
                            assertEquals(null, iterator.currentOrNull())
                            assertEquals(listOf(null), iterator.getMany(1))
                        }
                    }
                }
            }
        } finally {
            if (!PlatformAbi.isNull(listAbi)) {
                IUnknownReference(listAbi.asRawComPtr()).close()
            }
            if (!PlatformAbi.isNull(iterableAbi)) {
                IUnknownReference(iterableAbi.asRawComPtr()).close()
            }
        }
    }

    @Test
    fun object_collection_outputs_preserve_the_callers_owned_references() {
        // CsWinRT Marshalers.cs FromManaged detaches the result independently of its carrier.
        LabelInspectableBox.create("owned-object").use { box ->
            val adapter = WinRTReferenceValueAdapters.object_
            val pointer = box.reference.pointer.asRawAddress()
            val baseline = WinRTInspectableComObject.tryProbeReferenceCount(pointer)!!
            val listAbi = WinRTReadOnlyListProjection.fromManaged(
                listOf<Any?>(box.reference, null, box.reference), adapter,
            )
            WinRTVectorViewReference(listAbi, vectorViewInterfaceIdFor(adapter)).use { view ->
                view.getAtOrNull(0u)!!.use { result ->
                    assertEquals(baseline + 1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                    assertEquals("owned-object", result.asInspectable().use { it.getRuntimeClassName() })
                }
                assertEquals(baseline, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                // A throwing factory did not take ownership of GetAt's independent reference.
                val rejected = object : WinRTVectorViewReference(listAbi, vectorViewInterfaceIdFor(adapter), true) {
                    override fun createUnknownReference(pointer: RawAddress, interfaceId: Guid): IUnknownReference =
                        error("Rejected interface")
                }
                rejected.use { assertFailsWith<IllegalStateException> { it.getAt(0u) } }
                assertEquals(baseline, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                val results = view.getMany(0u, 3)
                try {
                    assertEquals(3, results.size)
                    assertEquals(null, results[1])
                    assertEquals(baseline + 2u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                } finally {
                    results.forEach { it?.close() }
                }
                assertEquals(baseline, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            }
        }
    }

    @Test
    fun vector_get_many_snapshots_only_the_requested_range_before_marshaling() {
        for (mutable in listOf(false, true)) {
            val backing = MutableList(1024) { it.toString() }
            var reads = 0
            val source = object : MutableList<String> by backing {
                override fun get(index: Int): String = error("Unexpected indexed read")
                override fun listIterator(index: Int): MutableListIterator<String> {
                    val cursor = backing.listIterator(index)
                    return object : MutableListIterator<String> by cursor {
                        override fun next(): String = cursor.next().also { reads++ }
                    }
                }
            }
            val observed = mutableListOf<String>()
            val adapter = object : WinRTReferenceValueAdapter<String>(
                "String", WinRTTypeSignature.string(), { error("unused") }, { error("unused") },
            ) {
                override val abiValueIsComReference = false
                override fun createOutputMarshaler(value: String): WinRTObjectMarshaler {
                    observed += value
                    if (observed.size == 1) backing.clear()
                    return WinRTObjectMarshaler(RawAddress.Null)
                }
            }
            if (mutable) {
                val abi = WinRTListProjection.fromManaged(source, adapter)
                WinRTVectorReference(abi, vectorInterfaceIdFor(adapter)).use { it.getMany(2u, 3) }
            } else {
                val abi = WinRTReadOnlyListProjection.fromManaged(source, adapter)
                WinRTVectorViewReference(abi, vectorViewInterfaceIdFor(adapter)).use { it.getMany(2u, 3) }
            }
            assertEquals(listOf("2", "3", "4"), observed)
            assertEquals(3, reads)
        }
    }

    @Test
    fun collection_get_many_rolls_back_outputs_before_an_element_failure() {
        // CsWinRT Marshalers.cs CopyManagedArray releases each preceding detached ABI output.
        LabelInspectableBox.create("rollback-object").use { box ->
            val pointer = box.reference.pointer.asRawAddress()
            val baseline = WinRTInspectableComObject.tryProbeReferenceCount(pointer)!!
            var outputs = 0
            val adapter = WinRTReferenceValueAdapter<ComObjectReference>(
                projectedTypeName = "test.RollbackObject",
                typeSignature = WinRTTypeSignature.object_(),
                projector = { requireNotNull(it) },
                marshaller = { value ->
                    if (++outputs == 2) error("Intentional second-element failure")
                    cloneComReference(value)
                },
            )
            val listAbi = WinRTReadOnlyListProjection.fromManaged(
                listOf(box.reference, box.reference), adapter,
            )
            WinRTVectorViewReference(listAbi, vectorViewInterfaceIdFor(adapter)).use { view ->
                assertFailsWith<WinRTRuntimeException> { view.getMany(0u, 2) }
                assertEquals(2, outputs)
                assertEquals(baseline, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            }
        }
    }

    @Test
    fun get_many_clears_transferred_handles_when_the_second_carrier_fails_to_close() {
        val released = mutableListOf<String>()
        val adapter = object : WinRTReferenceValueAdapter<String>(
            "String", WinRTTypeSignature.string(), { error("unused") }, { error("unused") },
        ) {
            override val abiValueIsComReference = false
            override fun projectAbi(pointer: RawAddress): String = NativeStringMarshaller.fromAbi(pointer)

            override fun createOutputMarshaler(value: String): WinRTObjectMarshaler {
                val handle = NativeStringMarshaller.toOwnedAbi(value)
                return WinRTObjectMarshaler(handle) { if (value == "second") error("carrier close") }
            }
            override fun disposeAbi(pointer: RawAddress) {
                released += NativeStringMarshaller.fromAbi(pointer)
                NativeStringMarshaller.disposeAbi(pointer)
            }
        }
        val abi = WinRTReadOnlyListProjection.fromManaged(listOf("first", "second"), adapter)
        WinRTVectorViewReference(abi, vectorViewInterfaceIdFor(adapter)).use { view ->
            PlatformAbi.confinedScope().use { scope ->
                val data = PlatformAbi.allocatePointerArray(scope, 2)
                val count = PlatformAbi.allocateInt32Slot(scope)
                assertTrue(ComVtableInvoker.invokeArgs(view.pointer, 9, 0u, 2, data, count) < 0)
                assertEquals(listOf("second", "first"), released)
                repeat(2) { assertTrue(PlatformAbi.isNull(PlatformAbi.readPointerAt(data, it))) }
            }
        }

        val marshaler = Marshaler.referenceValueAdapter(adapter)
        released.clear()
        assertEquals("", marshaler.fromAbi(RawAddress.Null))
        val failure = assertFailsWith<IllegalStateException> { marshaler.fromManaged("second") }
        assertEquals("carrier close", failure.message)
        assertEquals(listOf("second"), released)
        released.clear()
        assertFailsWith<IllegalStateException> { marshaler.fromManagedArray(arrayOf("first", "second")) }
        assertEquals(listOf("second", "first"), released)
        released.clear()
        marshaler.fromManagedArray(arrayOf("ok"))!!.use { array ->
            assertEquals(listOf("ok"), marshaler.fromAbiArray(array.length, array.data))
        }
        assertEquals(listOf("ok"), released)
    }

    @Test
    fun object_dictionary_ccw_distinguishes_null_values_from_missing_keys() {
        val allocated = mutableListOf<AutoCloseable>()
        val keyAdapter = labelAdapter(allocated)
        val valueAdapter = WinRTReferenceValueAdapters.object_
        val readOnlyAbi = WinRTReadOnlyDictionaryProjection.fromManaged(
            linkedMapOf<String, Any?>("present" to null),
            keyAdapter,
            valueAdapter,
        )
        val mutableAbi = WinRTDictionaryProjection.fromManaged(
            linkedMapOf<String, Any?>("present" to null),
            keyAdapter,
            valueAdapter,
        )
        val key = LabelInspectableBox.create("present").also(allocated::add).reference

        try {
            ComObjectReference(
                readOnlyAbi.asRawComPtr(),
                mapViewInterfaceIdFor(keyAdapter, valueAdapter),
                preventReleaseOnDispose = true,
            ).use { owner ->
                ComObjectReference(owner.pointer, mapViewInterfaceIdFor(keyAdapter, valueAdapter), preventReleaseOnDispose = true).use { borrowed ->
                    WinRTMapViewReference(borrowed.acquireOwnedPointer().asRawAddress(), mapViewInterfaceIdFor(keyAdapter, valueAdapter)).use { mapView ->
                        assertTrue(mapView.hasKey(key))
                        assertEquals(null, mapView.lookupOrNull(key))
                        assertEquals(null, mapView.lookupOrNull(LabelInspectableBox.create("missing").also(allocated::add).reference))
                    }
                }
            }
            ComObjectReference(
                mutableAbi.asRawComPtr(),
                mapInterfaceIdFor(keyAdapter, valueAdapter),
                preventReleaseOnDispose = true,
            ).use { owner ->
                ComObjectReference(owner.pointer, mapInterfaceIdFor(keyAdapter, valueAdapter), preventReleaseOnDispose = true).use { borrowed ->
                    WinRTMapReference(borrowed.acquireOwnedPointer().asRawAddress(), mapInterfaceIdFor(keyAdapter, valueAdapter)).use { map ->
                        assertTrue(map.hasKey(key))
                        assertEquals(null, map.lookupOrNull(key))
                        assertEquals(null, map.lookupOrNull(LabelInspectableBox.create("missing").also(allocated::add).reference))
                    }
                }
            }
        } finally {
            if (!PlatformAbi.isNull(readOnlyAbi)) {
                IUnknownReference(readOnlyAbi.asRawComPtr(), mapViewInterfaceIdFor(keyAdapter, valueAdapter)).close()
            }
            if (!PlatformAbi.isNull(mutableAbi)) {
                IUnknownReference(mutableAbi.asRawComPtr(), mapInterfaceIdFor(keyAdapter, valueAdapter)).close()
            }
            allocated.closeAll()
        }
    }

    @Test
    fun object_dictionary_rcw_and_ccw_preserve_null_keys_and_values() {
        val adapter = WinRTReferenceValueAdapters.object_
        val managedKey = Any()
        val readOnlyManaged = linkedMapOf<Any?, Any?>(null to null, managedKey to managedKey)
        val mutableManaged = linkedMapOf<Any?, Any?>(null to null)
        val readOnlyAbi = WinRTReadOnlyDictionaryProjection.fromManaged(readOnlyManaged, adapter, adapter)
        val mutableAbi = WinRTDictionaryProjection.fromManaged(mutableManaged, adapter, adapter)

        try {
            ComObjectReference(
                readOnlyAbi.asRawComPtr(),
                mapViewInterfaceIdFor(adapter, adapter),
                preventReleaseOnDispose = true,
            ).use { owner ->
                ComObjectReference(owner.pointer, mapViewInterfaceIdFor(adapter, adapter), preventReleaseOnDispose = true).use { borrowed ->
                    WinRTMapViewReference(borrowed.acquireOwnedPointer().asRawAddress(), mapViewInterfaceIdFor(adapter, adapter)).use { mapView ->
                        assertTrue(mapView.hasKey(PlatformAbi.nullPointer))
                        assertEquals(null, mapView.lookupOrNull(PlatformAbi.nullPointer))
                    }
                    WinRTReadOnlyDictionaryProjection.fromAbi(
                        borrowed.acquireOwnedPointer().asRawAddress(),
                        adapter,
                        adapter,
                    )!!.use { projected ->
                        assertTrue(projected.containsKey(null))
                        assertEquals(null, projected[null])
                        WinRTObjectMarshaller.createMarshaler(managedKey).use { outer ->
                            val count = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(outer.abi))
                            assertSame(managedKey, projected[managedKey])
                            assertEquals(count, WinRTInspectableComObject.tryProbeReferenceCount(outer.abi))
                        }
                    }
                }
            }
            ComObjectReference(
                mutableAbi.asRawComPtr(),
                mapInterfaceIdFor(adapter, adapter),
                preventReleaseOnDispose = true,
            ).use { owner ->
                ComObjectReference(owner.pointer, mapInterfaceIdFor(adapter, adapter), preventReleaseOnDispose = true).use { borrowed ->
                    WinRTDictionaryProjection.fromAbi(
                        borrowed.acquireOwnedPointer().asRawAddress(),
                        adapter,
                        adapter,
                    )!!.use { projected ->
                        assertTrue(projected.containsKey(null))
                        assertEquals(null, projected[null])
                        projected[null] = null
                        assertTrue(mutableManaged.containsKey(null))
                        assertEquals(null, mutableManaged[null])
                        projected.remove(null)
                        assertTrue(!mutableManaged.containsKey(null))
                    }
                }
            }
        } finally {
            if (!PlatformAbi.isNull(readOnlyAbi)) {
                IUnknownReference(readOnlyAbi.asRawComPtr(), mapViewInterfaceIdFor(adapter, adapter)).close()
            }
            if (!PlatformAbi.isNull(mutableAbi)) {
                IUnknownReference(mutableAbi.asRawComPtr(), mapInterfaceIdFor(adapter, adapter)).close()
            }
        }
    }

    @Test
    fun mutable_list_helpers_mutate_managed_list_and_project_back() {
        val allocated = mutableListOf<AutoCloseable>()
        val adapter = labelAdapter(allocated)
        val managed = mutableListOf("one", "two")
        val abi = WinRTListProjection.fromManaged(managed, adapter)

        try {
            ComObjectReference(abi.asRawComPtr(), vectorInterfaceIdFor(adapter)).use { owner ->
                ComObjectReference(owner.pointer, vectorInterfaceIdFor(adapter), preventReleaseOnDispose = true).use { borrowed ->
                    WinRTVectorReference(borrowed.acquireOwnedPointer().asRawAddress(), vectorInterfaceIdFor(adapter)).use { vector ->
                        adapter.marshaller("updated").use { value ->
                            vector.setAt(0u, value)
                        }
                        adapter.marshaller("three").use { value ->
                            vector.append(value)
                        }
                        vector.removeAt(1u)
                    }

                    assertEquals(listOf("updated", "three"), managed)

                    val projected = checkNotNull(WinRTListProjection.fromAbi(borrowed.acquireOwnedPointer().asRawAddress(), adapter))
                    projected.use {
                        it.add("four")
                        assertEquals("three", it.set(1, "replacement"))
                        assertEquals("replacement", it.removeAt(1))
                        assertEquals(listOf("updated", "four"), it.toList())
                    }
                    // C++/WinRT dispatches through the vector the projection owns. A
                    // previously initialized adapter must share its disposal and call leases.
                    assertFailsWith<WinRTObjectDisposedException> { projected[0] }
                    assertFailsWith<WinRTObjectDisposedException> { projected.size }
                    assertEquals(listOf("updated", "four"), managed)
                }
            }
        } finally {
            allocated.closeAll()
        }
    }

    @Test
    fun vector_hosts_expose_reference_ccw_suffix_interfaces() {
        val allocated = mutableListOf<AutoCloseable>()
        val adapter = labelAdapter(allocated)
        val abi = WinRTListProjection.fromManaged(mutableListOf("one"), adapter)

        try {
            ComObjectReference(
                abi.asRawComPtr(),
                vectorInterfaceIdFor(adapter),
                preventReleaseOnDispose = true,
            ).use { reference ->
                reference.assertReferenceCcwInterfaces()
            }
        } finally {
            IUnknownReference(abi.asRawComPtr(), vectorInterfaceIdFor(adapter)).close()
            allocated.closeAll()
        }
    }

    @Test
    fun read_only_dictionary_helpers_round_trip_through_from_managed_and_from_abi() {
        val allocated = mutableListOf<AutoCloseable>()
        val keyAdapter = labelAdapter(allocated)
        val valueAdapter = labelAdapter(allocated)
        val managed = linkedMapOf("one" to "two", "three" to "four")
        val abi = WinRTReadOnlyDictionaryProjection.fromManaged(managed, keyAdapter, valueAdapter)

        try {
            ComObjectReference(abi.asRawComPtr(), mapViewInterfaceIdFor(keyAdapter, valueAdapter)).use { owner ->
                ComObjectReference(
                    owner.pointer,
                    mapViewInterfaceIdFor(keyAdapter, valueAdapter),
                    preventReleaseOnDispose = true,
                ).use { borrowed ->
                    WinRTReadOnlyDictionaryProjection.fromAbi(
                        borrowed.acquireOwnedPointer().asRawAddress(),
                        keyAdapter,
                        valueAdapter,
                    )!!.use { projected ->
                        assertEquals(managed, projected.toMap())
                        assertEquals(
                            mapViewTypeHandleFor(keyAdapter, valueAdapter),
                            projected.primaryTypeHandle,
                        )
                    }
                }
            }
        } finally {
            allocated.closeAll()
        }
    }

    @Test
    fun map_view_entries_compose_key_value_pair_and_nullable_value_helpers() {
        val keyAdapter = WinRTReferenceValueAdapters.string
        val valueAdapter = WinRTReferenceValueAdapters.valueType(
            projectedType = Int::class,
            projectedTypeName = "Int32",
            typeSignature = WinRTTypeSignature.int32(),
            nullableInterfaceId = IID.NullableInt,
        )
        val managed = linkedMapOf("one" to 1, "two" to 2)
        val abi = WinRTReadOnlyDictionaryProjection.fromManaged(managed, keyAdapter, valueAdapter)

        try {
            ComObjectReference(
                abi.asRawComPtr(),
                mapViewInterfaceIdFor(keyAdapter, valueAdapter),
                preventReleaseOnDispose = true,
            ).use { owner ->
                ComObjectReference(
                    owner.pointer,
                    mapViewInterfaceIdFor(keyAdapter, valueAdapter),
                    preventReleaseOnDispose = true,
                ).use { borrowed ->
                    WinRTReadOnlyDictionaryProjection.fromAbi(
                        borrowed.acquireOwnedPointer().asRawAddress(),
                        keyAdapter,
                        valueAdapter,
                    )!!.use { projected ->
                        assertEquals(managed, projected.toMap())
                        assertEquals(setOf("one" to 1, "two" to 2), projected.entries.map { it.key to it.value }.toSet())
                    }
                }
            }
        } finally {
            if (!PlatformAbi.isNull(abi)) {
                IUnknownReference(abi.asRawComPtr(), mapViewInterfaceIdFor(keyAdapter, valueAdapter)).close()
            }
        }
    }

    @Test
    fun mutable_dictionary_helpers_mutate_managed_map_and_project_back() {
        val allocated = mutableListOf<AutoCloseable>()
        val keyAdapter = labelAdapter(allocated)
        val valueAdapter = labelAdapter(allocated)
        val managed = linkedMapOf("one" to "two")
        val abi = WinRTDictionaryProjection.fromManaged(managed, keyAdapter, valueAdapter)

        try {
            ComObjectReference(abi.asRawComPtr(), mapInterfaceIdFor(keyAdapter, valueAdapter)).use { owner ->
                ComObjectReference(
                    owner.pointer,
                    mapInterfaceIdFor(keyAdapter, valueAdapter),
                    preventReleaseOnDispose = true,
                ).use { borrowed ->
                    WinRTDictionaryProjection.fromAbi(
                        borrowed.acquireOwnedPointer().asRawAddress(),
                        keyAdapter,
                        valueAdapter,
                    )!!.use { projected ->
                        projected["three"] = "four"
                        projected.remove("one")
                        assertEquals(linkedMapOf("three" to "four"), projected.toMap())
                        assertEquals(
                            mapTypeHandleFor(keyAdapter, valueAdapter),
                            projected.primaryTypeHandle,
                        )
                    }
                }
            }
            assertEquals(linkedMapOf("three" to "four"), managed)
        } finally {
            allocated.closeAll()
        }
    }

}

private class DictionaryLookupFixture(private val mapId: Guid, private val viewId: Guid) : AutoCloseable {
    var present = false
    val trace = StringBuilder()
    var lookups = 0
        private set
    var sizeBits = 0
    var sizeHr = KnownHResults.S_OK.value
    var onSize: (() -> Unit)? = null
    var hasKeyHr = KnownHResults.S_OK.value
    var lookupHr = KnownHResults.S_OK.value
    var writeValueOnFailure = false
    var removeHr = KnownHResults.S_OK.value
    var removedWithSameKey = false
        private set
    var onLookup: (() -> Unit)? = null
    var onHasKey: (() -> Unit)? = null
    var ownedResult: (() -> RawAddress)? = null
    var value: String? = "previous"
    var keySeen = RawAddress.Null
        private set
    private val pointer = ComAbiValueKind.Pointer
    private val one = ComMethodSignature.of(pointer)
    private val two = ComMethodSignature.of(pointer, pointer)
    private val unused = WinRTInspectableMethodDefinition(one) { _ -> error("Unexpected map operation") }
    private val reads = listOf(
        WinRTInspectableMethodDefinition(two) { args ->
            trace.append('L')
            lookups++
            keySeen = args[0] as RawAddress
            onLookup?.invoke()
            if (!present && lookupHr >= 0) return@WinRTInspectableMethodDefinition KnownHResults.E_FAIL.value
            if (lookupHr >= 0 || writeValueOnFailure) {
                PlatformAbi.writePointer(args[1] as RawAddress, ownedResult?.invoke() ?: value?.let(::createOwnedHString) ?: RawAddress.Null)
            }
            lookupHr
        },
        WinRTInspectableMethodDefinition(one) { args ->
            if (sizeHr >= 0) PlatformAbi.writeInt32(args[0] as RawAddress, sizeBits)
            onSize?.invoke()
            sizeHr
        },
        WinRTInspectableMethodDefinition(two) { args ->
            trace.append('H')
            keySeen = args[0] as RawAddress
            PlatformAbi.writeInt8(args[1] as RawAddress, if (present) 1 else 0)
            onHasKey?.invoke()
            hasKeyHr
        },
    )
    private val host = WinRTInspectableComObject(listOf(
        WinRTInspectableInterfaceDefinition(mapId, reads + listOf(
            unused,
            WinRTInspectableMethodDefinition(ComMethodSignature.of(pointer, pointer, pointer)) { args ->
                PlatformAbi.writeInt8(args[2] as RawAddress, if (present) 1 else 0)
                present = true
                KnownHResults.S_OK.value
            },
            WinRTInspectableMethodDefinition(one) { args ->
                trace.append('R')
                removedWithSameKey = args[0] == keySeen
                if (removeHr >= 0) present = false
                removeHr
            },
            unused,
        )),
        WinRTInspectableInterfaceDefinition(viewId, reads + unused),
    ), defaultInterfaceId = mapId)

    fun owned(iid: Guid): RawAddress = host.createReference(iid).use { it.acquireOwnedPointer().asRawAddress() }
    fun mapReference() = WinRTMapReference(owned(mapId), mapId)
    fun viewReference() = WinRTMapViewReference(owned(viewId), viewId)
    override fun close() = host.close()
}

private fun labelAdapter(allocated: MutableList<AutoCloseable>): WinRTReferenceValueAdapter<String> =
    WinRTReferenceValueAdapter(
        projectedTypeName = "test.LabelInspectable",
        typeSignature = WinRTTypeSignature.object_(),
        projector = { reference ->
            reference?.tryAsInspectable()?.use { inspectable ->
                inspectable.getRuntimeClassName()
            } ?: "<null>"
        },
        marshaller = { value ->
            LabelInspectableBox.create(value).also(allocated::add).reference
        },
    )

private class LabelInspectableBox private constructor(
    private val host: WinRTInspectableComObject,
    val reference: ComObjectReference,
) : AutoCloseable {
    override fun close() {
        reference.close()
        host.releaseManagedReference()
    }

    companion object {
        private val interfaceId = Guid("D8D45091-15A2-46A3-9177-84FAD8A5DE8A")

        fun create(label: String): LabelInspectableBox {
            val host = WinRTInspectableComObject(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(
                        interfaceId = interfaceId,
                        methods = emptyList(),
                    ),
                ),
                runtimeClassName = label,
            )
            return LabelInspectableBox(host, host.createReference(interfaceId))
        }
    }
}

private fun iterableTypeHandleFor(adapter: WinRTReferenceValueAdapter<*>): WinRTTypeHandle =
    WinRTTypeHandle("kotlin.collections.Iterable<${adapter.projectedTypeName}>", iterableInterfaceIdFor(adapter))

private fun iterableInterfaceIdFor(adapter: WinRTReferenceValueAdapter<*>): Guid =
    WinRTCollectionInterfaceIds.iterable(adapter.typeSignature)

private fun iteratorInterfaceIdFor(adapter: WinRTReferenceValueAdapter<*>): Guid =
    WinRTCollectionInterfaceIds.iterator(adapter.typeSignature)

private fun vectorViewInterfaceIdFor(adapter: WinRTReferenceValueAdapter<*>): Guid =
    WinRTCollectionInterfaceIds.vectorView(adapter.typeSignature)

private fun vectorInterfaceIdFor(adapter: WinRTReferenceValueAdapter<*>): Guid =
    WinRTCollectionInterfaceIds.vector(adapter.typeSignature)

private fun mapViewInterfaceIdFor(
    keyAdapter: WinRTReferenceValueAdapter<*>,
    valueAdapter: WinRTReferenceValueAdapter<*>,
): Guid = WinRTCollectionInterfaceIds.mapView(keyAdapter.typeSignature, valueAdapter.typeSignature)

private fun mapInterfaceIdFor(
    keyAdapter: WinRTReferenceValueAdapter<*>,
    valueAdapter: WinRTReferenceValueAdapter<*>,
): Guid = WinRTCollectionInterfaceIds.map(keyAdapter.typeSignature, valueAdapter.typeSignature)

private fun mapViewTypeHandleFor(
    keyAdapter: WinRTReferenceValueAdapter<*>,
    valueAdapter: WinRTReferenceValueAdapter<*>,
): WinRTTypeHandle = WinRTTypeHandle(
    "kotlin.collections.Map<${keyAdapter.projectedTypeName}, ${valueAdapter.projectedTypeName}>",
    mapViewInterfaceIdFor(keyAdapter, valueAdapter),
)

private fun mapTypeHandleFor(
    keyAdapter: WinRTReferenceValueAdapter<*>,
    valueAdapter: WinRTReferenceValueAdapter<*>,
): WinRTTypeHandle = WinRTTypeHandle(
    "kotlin.collections.MutableMap<${keyAdapter.projectedTypeName}, ${valueAdapter.projectedTypeName}>",
    mapInterfaceIdFor(keyAdapter, valueAdapter),
)

private fun <T> projectBorrowedForTest(
    reference: IUnknownReference?,
    adapter: WinRTReferenceValueAdapter<T>,
): T = try {
    adapter.projector(reference)
} finally {
    reference?.close()
}

private fun List<AutoCloseable>.closeAll() {
    asReversed().forEach { value ->
        runCatching { value.close() }
    }
}
