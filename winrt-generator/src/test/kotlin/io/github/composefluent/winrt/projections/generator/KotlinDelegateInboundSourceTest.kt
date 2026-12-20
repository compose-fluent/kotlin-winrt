package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.*
import io.github.composefluent.winrt.runtime.Guid
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinDelegateInboundSourceTest {
    @Test
    fun interface_arguments_acquire_a_reference_before_publishing_the_projection() {
        val widget = WinRTTypeDefinition(
            "Sample", "IWidget", WinRTTypeKind.Interface, iid = Guid("11111111-2222-3333-4444-555555555581"),
        )
        val callback = WinRTTypeDefinition(
            "Sample", "Receive", WinRTTypeKind.Delegate, iid = Guid("11111111-2222-3333-4444-555555555582"),
            methods = listOf(WinRTMethodDefinition("Invoke", "Unit", listOf(WinRTParameterDefinition("item", "Sample.IWidget")))),
        )
        val source = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(WinRTMetadataModel(listOf(WinRTNamespace("Sample", listOf(widget, callback)))))
            .single { it.relativePath.endsWith("/Receive.kt") }.contents.replace(Regex("\\s+"), "")
        assertTrue(source, source.contains("acquireBorrowedInterfaceReference(WinRTDelegateBridge.borrowedInterfaceAbi(__args[0]),IWidget.Metadata.IID"))
        assertTrue(source, source.contains("?.let{IWidget.Metadata.wrap(it)}"))
        assertFalse(source, source.contains("wrap(__args[0]"))
    }

    @Test
    fun asynchronous_callback_inputs_keep_their_closed_metadata_without_an_outbound_result_codec() {
        val receiver = WinRTTypeDefinition(
            "Sample", "Receive", WinRTTypeKind.Delegate, iid = Guid("29472aee-eed5-437a-97f5-9ef4f900a81c"),
            methods = listOf(WinRTMethodDefinition("Invoke", "Unit", listOf(
                WinRTParameterDefinition("operation", "Windows.Foundation.IAsyncOperation<Int32>"),
                WinRTParameterDefinition("action", "Windows.Foundation.IAsyncAction"),
                WinRTParameterDefinition("unknown", "io.github.composefluent.winrt.runtime.IUnknownReference"),
            ))),
        )
        val files = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(WinRTMetadataModel(listOf(WinRTNamespace("Sample", listOf(receiver)))))
        val source = files.single { it.relativePath.endsWith("/Receive.kt") }.contents
        assertTrue(source, source.contains("fromBorrowedOperation<Int>"))
        assertTrue(source, source.contains("fromBorrowedAction("))
        assertTrue(source, source.contains("acquireBorrowedInterfaceReference("))
        assertFalse(source, source.contains("as WinRTAsyncOperationReference"))
        val support = files.single { it.relativePath.endsWith("/WinRTModulePlatformAbiCall.kt") }.contents
        val referenced = Regex("metadata_[a-f0-9]{16}").findAll(source).map { it.value }.toSet()
        assertTrue(source, referenced.size >= 2)
        for (name in referenced) assertTrue(name, support.contains("val $name"))
    }

    @Test
    fun typed_sources_share_only_the_managed_callback_when_multiple_closed_types_are_emitted() {
        val delegate = WinRTTypeDefinition(
            "Windows.Foundation", "TypedEventHandler", WinRTTypeKind.Delegate,
            iid = Guid("9de1c535-6ae1-11e0-84e1-18a905bcc53f"),
            genericParameterCount = 2,
            methods = listOf(WinRTMethodDefinition("Invoke", "System.Void", listOf(
                WinRTParameterDefinition("sender", "T0"), WinRTParameterDefinition("args", "T1"),
            ))),
        )
        fun helpers(vararg argumentTypes: String): String {
            val token = "Windows.Foundation.EventRegistrationToken"
            val events = argumentTypes.mapIndexed { i, type ->
                WinRTEventDefinition(
                    "Changed$i", "Windows.Foundation.TypedEventHandler<Sample.IWidget, $type>",
                    addMethodName = "add_Changed$i", removeMethodName = "remove_Changed$i",
                    addMethodRowId = 2 * i + 1, removeMethodRowId = 2 * i + 2,
                )
            }
            val owner = WinRTTypeDefinition(
                "Sample", "IWidget", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555553"),
                events = events,
                methods = events.flatMap { event ->
                    listOf(
                        WinRTMethodDefinition(
                            checkNotNull(event.addMethodName), token,
                            listOf(WinRTParameterDefinition("handler", event.delegateTypeName)),
                            isSpecialName = true, methodRowId = event.addMethodRowId,
                        ),
                        WinRTMethodDefinition(
                            checkNotNull(event.removeMethodName), "System.Void",
                            listOf(WinRTParameterDefinition("token", token)),
                            isSpecialName = true, methodRowId = event.removeMethodRowId,
                        ),
                    )
                },
            )
            val model = WinRTMetadataModel(listOf(
                WinRTNamespace("Windows.Foundation", listOf(delegate)), WinRTNamespace("Sample", listOf(owner)),
            ))
            return KotlinProjectionGenerator(
                emitSupportFiles = true,
                projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
            ).generate(model).filter { it.relativePath.contains("WinRTEventProjectionHelper") }
                .joinToString("\n") { it.contents }.replace(Regex("\\s+"), " ")
        }

        val single = helpers("Int32")
        assertTrue(single, single.contains("EventSourceState.Callback<TypedEventHandler<"))
        assertFalse(single.contains("typedEventHandlerState("))
        val shared = helpers("Int32", "Double")
        assertEquals(shared, 1, Regex("EventSourceState\\.Callback<").findAll(shared).count())
        assertTrue(shared, shared.contains("override fun createEventInvoke(): TypedEventHandler<S, A> = this"))
        assertEquals(shared, 2, Regex("typedEventHandlerState\\(RawAddress\\(").findAll(shared).count())
        assertEquals(shared, 2, Regex("::invokeEvent_\\w+").findAll(shared).map { it.value }.toSet().size)
        val borrowed = helpers(
            "Windows.Foundation.Collections.IVectorView<Int32>",
            "Windows.Foundation.IAsyncOperation<Int32>",
            "Windows.Foundation.IAsyncAction",
        )
        assertEquals(borrowed, 3, Regex("::invokeEvent_\\w+").findAll(borrowed).map { it.value }.toSet().size)
        assertFalse(borrowed, borrowed.contains("createProjectedDelegateHandle(handler)"))
    }

    @Test
    fun static_entry_accounts_for_native_this_and_result_parameters() {
        val namespace = "Sample.ScalarDelegates"
        for ((returnType, limit) in listOf("Int" to 20, "Unit" to 21)) {
            for (count in limit..limit + 1) {
                val declaration = WinRTTypeDefinition(namespace, "Callback", WinRTTypeKind.Delegate,
                    iid = Guid("509133d4-2ae5-4dcc-b257-000000000099"),
                    methods = listOf(WinRTMethodDefinition("Invoke", returnType,
                        parameters = List(count) { WinRTParameterDefinition("p$it", "Int") })))
                val source = KotlinProjectionGenerator().generate(
                    WinRTMetadataModel(listOf(WinRTNamespace(namespace, listOf(declaration)))))
                    .single { it.relativePath.endsWith("/Callback.kt") }.contents
                if (count == limit) assertTrue(source, source.contains("prepareDelegateStatic("))
                else assertFalse(source, source.contains("prepareDelegateStatic("))
            }
        }
    }

    @Test
    fun closed_scalar_delegates_use_typed_inbound_entries() {
        // CsWinRT code_writers.h write_abi_delegate -> write_managed_method_call.
        // Compile the real generator output on JVM and Native, including narrow unsigned,
        // floating-point and Unit carriers, and verify the exception/HRESULT boundary.
        val values = linkedMapOf(
            "Boolean" to "true", "Byte" to "(-7).toByte()", "UByte" to "UByte.MAX_VALUE",
            "Short" to "(-1234).toShort()", "UShort" to "UShort.MAX_VALUE", "Char" to "'\\uf123'",
            "Int" to "Int.MIN_VALUE", "UInt" to "UInt.MAX_VALUE", "Long" to "Long.MIN_VALUE",
            "ULong" to "ULong.MAX_VALUE", "Float" to "1.25f", "Double" to "2.5",
        )
        val namespace = "Io.Github.Composefluent.Winrt.Runtime.GeneratedDelegates"
        val declarations = (values.keys + "Unit").mapIndexed { index, type ->
            WinRTTypeDefinition(
                namespace = namespace,
                name = "${type}Callback",
                kind = WinRTTypeKind.Delegate,
                iid = Guid("509133d4-2ae5-4dcc-b257-${(index + 1).toString().padStart(12, '0')}"),
                methods = listOf(WinRTMethodDefinition(
                    name = "Invoke",
                    returnTypeName = type,
                    parameters = listOf(WinRTParameterDefinition("value", if (type == "Unit") "Int" else type)),
                )),
            )
        }
        val mixed = WinRTTypeDefinition(namespace, "MixedCallback", WinRTTypeKind.Delegate,
            iid = Guid("509133d4-2ae5-4dcc-b257-000000000098"),
            methods = listOf(WinRTMethodDefinition("Invoke", "Double", parameters = listOf(
                WinRTParameterDefinition("a", "Int"), WinRTParameterDefinition("b", "Double"),
                WinRTParameterDefinition("c", "Float"), WinRTParameterDefinition("d", "UInt"),
                WinRTParameterDefinition("e", "Long"), WinRTParameterDefinition("f", "Boolean"),
            ))))
        val files = KotlinProjectionGenerator(supportOwnerIdentity = "scalar-delegate-integration")
            .generate(WinRTMetadataModel(listOf(WinRTNamespace(namespace, declarations + mixed))))
        for (type in values.keys + "Unit") {
            val contents = files.single { it.relativePath.endsWith("/${type}Callback.kt") }.contents
            assertTrue(contents, contents.contains("prepareDelegateStatic("))
            assertTrue(contents, contents.contains("Metadata.CCW_FACTORY.create(this)"))
            assertFalse(contents, contents.contains("createDelegateStatic("))
            assertTrue(contents, contents.contains("@WinRTDelegateType("))
            assertTrue(contents, contents.contains("WinRTManagedDelegate<"))
            assertTrue(contents, contents.contains("WinRTManagedDelegateStorage()"))
            assertEquals(contents, 2, Regex("override val delegateCcwFactory:").findAll(contents).count())
            assertTrue(contents, Regex("crossinline\\s+__callback:").containsMatchIn(contents))
            assertTrue(contents, contents.contains("inlineAdapterFunction ="))
            assertTrue(contents, contents.contains("@WinRTProjectionParameter"))
            assertFalse(contents, contents.contains(") { __args ->"))
        }
        val output = System.getProperty("winrt.callsite.integration.output") ?: return
        files.forEach { file ->
            File(output, file.relativePath).apply { parentFile.mkdirs(); writeText(file.contents) }
        }
        val intAdapterName = Regex("internal\\s+fun (adaptWinRTDelegate_\\w+)")
            .find(files.single { it.relativePath.endsWith("/IntCallback.kt") }.contents)!!.groupValues[1]
        File(output, "GeneratedScalarDelegateIntegrationTest.kt").writeText(buildString {
            appendLine("package io.github.composefluent.winrt.runtime")
            appendLine("import ${namespace.lowercase()}.*")
            appendLine("import kotlin.test.*")
            appendLine("class GeneratedScalarDelegateIntegrationTest {")
            for ((type, value) in values) {
                appendLine("@Test fun round_trip_$type() {")
                appendLine("val target = ${type}Callback { value -> assertEquals($value, value); value }")
                appendLine("assertIs<WinRTManagedDelegateStorage>(target)")
                appendLine("target.createWinRTDelegateHandle().use { handle ->")
                appendLine("assertFailsWith<IllegalStateException> { handle.invokeForTesting(listOf($value)) }")
                appendLine("handle.createReference().use { reference ->")
                appendLine("handle.releaseManagedReferenceForNativeOwnership()")
                appendLine("assertEquals($value, reference.invoke(listOf($value)))")
                appendLine("} } }")
            }
            appendLine("""
                // CsWinRT WindowsRuntimeDelegateMarshaller uses one ComWrappers identity
                // per delegate. Generated Kotlin storage must preserve that lifetime.
                @Test fun managed_sam_reuses_identity_until_last_native_release() {
                    val target = IntCallback { it + 1 }
                    val owner = assertIs<WinRTManagedDelegateStorage>(target)
                    assertNotNull(owner.preparedCcwFactory())
                    val descriptor = IntCallback.Metadata.DESCRIPTOR
                    val first = MarshalDelegate.fromProjected(target)
                    val firstHost = assertIs<WinRTInspectableComObject>(owner.cachedDelegateCcw)
                    val second = MarshalDelegate.fromProjected(target)
                    assertEquals(first, second)
                    MarshalDelegate.disposeAbi(first, descriptor)
                    WinRTDelegateReference(second, descriptor).use { reference ->
                        assertEquals(42, reference.invoke(listOf(41)))
                        assertSame(firstHost, owner.cachedDelegateCcw)
                    }
                    assertNull(owner.cachedDelegateCcw)
                    assertFailsWith<WinRTObjectDisposedException> { firstHost.createReference(descriptor.interfaceId) }
                    val recreated = MarshalDelegate.fromProjected(target)
                    assertNotSame(firstHost, owner.cachedDelegateCcw)
                    MarshalDelegate.disposeAbi(recreated, descriptor)
                    assertNull(owner.cachedDelegateCcw)
                }

                @Test fun clearing_identity_does_not_let_old_cleanup_remove_a_new_host() {
                    val target = IntCallback { it }
                    val owner = assertIs<WinRTManagedDelegateStorage>(target)
                    val descriptor = IntCallback.Metadata.DESCRIPTOR
                    val old = MarshalDelegate.fromProjected(target)
                    val oldHost = owner.cachedDelegateCcw
                    ProjectedDelegateCcwCache.clearForTests()
                    val replacement = MarshalDelegate.fromProjected(target)
                    val replacementHost = assertNotNull(owner.cachedDelegateCcw)
                    assertNotSame(oldHost, replacementHost)
                    MarshalDelegate.disposeAbi(old, descriptor)
                    assertSame(replacementHost, owner.cachedDelegateCcw)
                    MarshalDelegate.disposeAbi(replacement, descriptor)
                    assertNull(owner.cachedDelegateCcw)
                }

                private fun increment(value: Int): Int = value + 1

                private fun statelessDelegate(): IntCallback = IntCallback { it + 1 }

                @Test fun stateless_sam_keeps_one_managed_and_native_identity() {
                    val first = statelessDelegate()
                    val second = statelessDelegate()
                    assertSame(first, second)
                    val firstAbi = MarshalDelegate.fromProjected(first)
                    val secondAbi = MarshalDelegate.fromProjected(second)
                    assertEquals(firstAbi, secondAbi)
                    MarshalDelegate.disposeAbi(firstAbi, IntCallback.Metadata.DESCRIPTOR)
                    MarshalDelegate.disposeAbi(secondAbi, IntCallback.Metadata.DESCRIPTOR)
                }

                private fun capturingLocalDelegate(seed: Int): IntCallback {
                    fun local(value: Int): Int = value + seed
                    return IntCallback { local(it) }
                }

                private fun capturingLambda(seed: Int): IntCallback = IntCallback { it + seed }

                @Test fun captured_lambda_keeps_capture_and_ccw_identity_in_one_object() {
                    // CsWinRT delegates own their ComWrappers identity. The generated
                    // Kotlin lambda also owns its captures, without another SAM wrapper.
                    val first = capturingLambda(1)
                    val second = capturingLambda(2)
                    assertIs<WinRTManagedDelegateStorage>(first)
                    assertFalse(first is WinRTManagedDelegate<*>)
                    assertNotSame(first, second)
                    assertNotEquals(first as Any, second as Any)
                    assertEquals(41, first(40))
                    assertEquals(42, second(40))
                    val pointer = MarshalDelegate.fromProjected(first)
                    WinRTDelegateReference(pointer, IntCallback.Metadata.DESCRIPTOR).use { reference ->
                        assertEquals(42, reference.invoke(listOf(41)))
                    }
                }

                @Test fun implicit_captures_through_local_functions_are_not_shared() {
                    val first = capturingLocalDelegate(1)
                    val second = capturingLocalDelegate(2)
                    assertNotSame(first, second)
                    assertEquals(41, first(40))
                    assertEquals(42, second(40))
                }

                @Test fun function_reference_sam_has_owned_identity_storage() {
                    val target = IntCallback(this::increment)
                    assertIs<WinRTManagedDelegate<*>>(target)
                    assertEquals(42, target(41))
                }

                @Test fun sam_adapter_preserves_callback_equality_and_hash_code() {
                    val callback = object : IntCallback {
                        override fun invoke(value: Int): Int = value
                    }
                    // The generated adapter must preserve whatever equality its input SAM
                    // backend provides, independently of identity used by ComWrappers.
                    val first = $intAdapterName(callback)
                    val second = $intAdapterName(callback)
                    assertEquals(first as Any, second as Any)
                    assertEquals(callback.hashCode(), first.hashCode())
                }

                private fun escapeDelegate(): Pair<PlatformManagedWeakReference<Any>, RawAddress> {
                    val captured = intArrayOf(1)
                    val target = IntCallback { it + captured[0] }
                    return PlatformManagedWeakReference<Any>(target) to MarshalDelegate.fromProjected(target)
                }

                private fun invokeAndReleaseEscapedDelegate(weak: PlatformManagedWeakReference<Any>, pointer: RawAddress) {
                    WinRTDelegateReference(pointer, IntCallback.Metadata.DESCRIPTOR).use { reference ->
                        repeat(3) { PlatformFinalization.drain() }
                        assertNotNull(weak.get())
                        assertEquals(42, reference.invoke(listOf(41)))
                    }
                }

                @Test fun native_ownership_roots_the_generated_sam_then_allows_collection() {
                    val (weak, pointer) = escapeDelegate()
                    // Native debug stack slots may keep assertNotNull's temporary alive.
                    // Return from that stack frame before checking collection.
                    invokeAndReleaseEscapedDelegate(weak, pointer)
                    repeat(10) { PlatformFinalization.drain() }
                    assertNull(weak.get())
                }

                @Test fun mixed_arguments_preserve_register_and_stack_carriers() {
                    val target = MixedCallback { a, b, c, d, e, f ->
                        assertEquals(-7, a); assertEquals(1.25, b); assertEquals(2.5f, c)
                        assertEquals(UInt.MAX_VALUE, d); assertEquals(Long.MIN_VALUE, e); assertTrue(f)
                        b + c
                    }
                    target.createWinRTDelegateHandle().use { handle -> handle.createReference().use { reference ->
                        // Match generated consumers; the compatibility invoker only carries six words.
                        val receiver: ComObjectReference = reference
                        val slot = WinRTDelegateVftblSlots.Invoke
                        val a = -7
                        val b = 1.25
                        val c = 2.5f
                        @WinRTProjectionParameter(abiType = "kotlin.UInt")
                        val d = UInt.MAX_VALUE
                        val e = Long.MIN_VALUE
                        val f = true
                        @WinRTProjectionCallSite
                        val actual: Double = winRTProjectionCallSiteArguments(
                            receiver, slot, a, b, c, d, e, f)
                        assertEquals(3.75, actual)
                    } }
                }
                @Test fun unit_callback_has_no_result_storage_and_preserves_target_identity() {
                    var first = 0
                    var second = 0
                    UnitCallback { first = it }.createWinRTDelegateHandle().use { a ->
                        UnitCallback { second = it }.createWinRTDelegateHandle().use { b ->
                            a.createReference().use { ar -> b.createReference().use { br ->
                                ar.invoke(listOf(11)); br.invoke(listOf(23)); ar.invoke(listOf(42))
                            } }
                        }
                    }
                    assertEquals(42, first)
                    assertEquals(23, second)
                }
                @Test fun callback_failures_cross_the_abi_as_hresult_and_clear_the_result() {
                    val target = IntCallback { throw WinRTAccessDeniedException("denied", KnownHResults.E_ACCESSDENIED) }
                    target.createWinRTDelegateHandle().use { handle ->
                        handle.createReference().use { reference ->
                            acquireNativeScalarScratchFrame().use { result ->
                                PlatformAbi.writeInt32(result.pointer, 123)
                                val hr = ComVtableInvoker.invokeArgs(reference.pointer, 3, 7, result.pointer)
                                assertEquals(KnownHResults.E_ACCESSDENIED.value, hr)
                                assertEquals(0, result.readInt32())
                            }
                        }
                    }
                }
            """.trimIndent())
            appendLine("}")
        })
    }
}
