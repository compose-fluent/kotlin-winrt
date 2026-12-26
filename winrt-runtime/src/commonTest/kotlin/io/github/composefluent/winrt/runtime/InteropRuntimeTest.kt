package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class InteropRuntimeTest {
    @Test
    fun sta_dispatch_to_mta_preserves_context_and_callback_failure() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            val expected = Context.getContextToken()
            assertNotNull(Context.getContextCallback()).use { callback ->
                runReferenceContentionWorkers(1) {
                    RuntimeScope.initializeSingleThreaded().use {
                        assertTrue(expected != Context.getContextToken())
                        var observed = RawAddress.Null
                        assertTrue(dispatchForeignContextCallback(callback) { observed = Context.getContextToken() })
                        assertEquals(expected, observed)
                        assertTrue(dispatchForeignContextCallbackResult(callback) { error("failure") } < 0)
                        assertTrue(dispatchForeignContextCallback(callback) {})
                    }
                }
            }
        }
    }

    @Test
    fun concurrent_handoff_preparations_preserve_the_owner_and_respect_close() {
        if (!PlatformRuntime.isWindows) return
        // An explicit C++/WinRT make_agile handoff registers on the producer.
        // Force context tracking for a real MTA object so multiple producers can race.
        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.activateInstance("Windows.Data.Json.JsonObject").getOrThrow().use { original ->
                val reference = IUnknownReference(createProjectedResultOwner(
                    original.acquireOwnedPointer(), original.interfaceId, WinRTObjectReferenceMarshalingType.Standard,
                ))
                reference.use {
                    assertNotNull(reference.directOwner?.eagerSupport?.objectContext)
                    runReferenceContentionWorkers(4) {
                        RuntimeScope.initializeMultithreaded().use {
                            reference.prepareForCrossApartmentAccess()
                            assertTrue(reference.sameIdentity(original))
                        }
                    }
                    reference.prepareForCrossApartmentAccess()
                }
                assertFailsWith<WinRTObjectDisposedException> { reference.prepareForCrossApartmentAccess() }
                original.prepareForCrossApartmentAccess()
                assertFalse(original.isDisposed)
            }
        }
    }

    @Test
    fun cached_sta_pointer_remains_valid_during_concurrent_owner_close() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.activateInstance("Windows.Data.Json.JsonObject").getOrThrow().use { source ->
                // Force the standard path even when Resolve returns an agile interface.
                val owner = createProjectedResultOwner(
                    source.acquireOwnedPointer(), source.interfaceId, WinRTObjectReferenceMarshalingType.Standard,
                )
                owner.use {
                    runReferenceContentionWorkers(1) {
                        RuntimeScope.initializeSingleThreaded().use {
                            val first = owner.resolveContextPointer()
                            owner.withCallPointer { active ->
                                assertEquals(first, active)
                                runReferenceContentionWorkers(1) {
                                    RuntimeScope.initializeMultithreaded().use { owner.close() }
                                }
                                assertTrue(owner.isDisposed)
                                val identity = tryQueryComInterface(active.asRawAddress(), IID.IUnknown)
                                assertFalse(PlatformAbi.isNull(identity))
                                WinRTPlatformApi.releaseRaw(identity)
                            }
                            assertFailsWith<WinRTObjectDisposedException> { owner.resolveContextPointer() }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun resolved_contexts_keep_one_owned_proxy_per_token() {
        if (!PlatformRuntime.isWindows) return
        // C++/WinRT agile_ref resolves a typed owner. The Kotlin cache additionally
        // retains one owner per calling context and closes duplicate resolutions.
        RuntimeScope.initializeMultithreaded().use {
            fun capture() = assertNotNull(Context.getContextCallback())
            val first = capture()
            val second = capture()
            val third = capture()
            ForeignContextReferences(10L, first).use { references ->
                assertTrue(references[10L] === first)
                assertNull(references[11L])
                capture().also { duplicate ->
                    assertTrue(references.publish(10L, duplicate) === first)
                    assertTrue(duplicate.isDisposed)
                }
                assertTrue(references.publish(11L, second) === second)
                assertTrue(references.publish(12L, third) === third)
                capture().also { duplicate ->
                    assertTrue(references.publish(11L, duplicate) === second)
                    assertTrue(duplicate.isDisposed)
                }
                assertTrue(references[12L] === third)
                val racing = List(4) { capture() }
                runReferenceContentionWorkers(racing.size) { worker ->
                    RuntimeScope.initializeMultithreaded().use { references.publish(13L, racing[worker]) }
                }
                val winner = assertNotNull(references[13L])
                assertEquals(1, racing.count { !it.isDisposed })
                assertTrue(racing.any { it === winner })
            }
            assertTrue(first.isDisposed && second.isDisposed && third.isDisposed)
        }
    }

    @Test
    fun apartment_capture_and_uninitialization_service_queued_final_releases() {
        if (!PlatformRuntime.isWindows) return
        // ContextAwareObjectReference returns the final Release to the original apartment.
        // Exercise Kotlin's deferred equivalent with the actual COM context token and callback.
        RuntimeScope.initializeMultithreaded().use {
            assertNotNull(Context.getContextCallback()).use { callback ->
                val iid = IID.IContextCallback
                assertNotNull(ObjectReferenceContext.capture(callback.pointer, iid.abiLowBits, iid.abiHighBits, iid, false)).use { owner ->
                    val events = mutableListOf<Int>()
                    owner.deferToOriginalContext {
                        events += 1
                        owner.deferToOriginalContext { events += 3 }
                        error("a failing cleaner must not strand the rest of its batch")
                    }
                    owner.deferToOriginalContext { events += 2 }
                    Context.tryCapture { captured, _ -> captured.releaseCapture() }
                    assertEquals(listOf(1, 2, 3), events)

                    val nested = RuntimeScope.initializeMultithreaded()
                    owner.deferToOriginalContext { events += 4 }
                    nested.close()
                    assertEquals(listOf(1, 2, 3, 4), events)

                    val borrowed = RawComObjectReferenceSupport.create(
                        pointer = callback.pointer, interfaceIdLowBits = iid.abiLowBits,
                        interfaceIdHighBits = iid.abiHighBits, knownInterfaceId = iid,
                        preventReleaseOnDispose = true, marshalingType = WinRTObjectReferenceMarshalingType.Standard,
                        afterRelease = { events += 5 },
                    )
                    WaitedFinalizerReleases.runAfter {
                        closeComPtrSupportFromFinalizer(borrowed)
                        assertEquals(4, events.size)
                        drainDeferredComReleasesForCurrentContext()
                        assertEquals(listOf(1, 2, 3, 4, 5), events)
                    }
                }
            }
        }
    }

    @Test
    fun typed_agile_registration_preserves_identity_for_an_interface_without_a_registered_proxy() {
        if (!PlatformRuntime.isWindows) return
        val localInterface = guidOf("18b3f091-7da0-4101-97df-28843af442d4")
        RuntimeScope.initializeMultithreaded().use {
            WinRTInspectableComObject(
                interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(localInterface, emptyList())),
            ).use { host ->
                host.createReference(localInterface).use { typed ->
                    AgileReference(typed.pointer.asRawAddress(), localInterface).use { agile ->
                        assertNotNull(agile.get()).use { assertTrue(it.sameIdentity(typed)) }
                    }
                }
            }
        }
    }

    @Test
    fun context_interface_result_survives_a_nested_failed_lookup_and_dispatches() {
        if (!PlatformRuntime.isWindows) return
        val unsupported = guidOf("25153bc4-b1cf-40ab-91ae-15abdf14442e")
        RuntimeScope.initializeMultithreaded().use {
            WinRTPlatformApi.withObjectContextResult(IID.IContextCallback) { hr, pointer ->
                assertEquals(KnownHResults.S_OK.value, hr)
                assertFalse(PlatformAbi.isNull(pointer))
                ContextCallbackReference(pointer).use { context ->
                    WinRTPlatformApi.withObjectContextResult(unsupported) { failed, empty ->
                        assertEquals(KnownHResults.E_NOINTERFACE.value, failed)
                        assertTrue(PlatformAbi.isNull(empty))
                    }
                    var calls = 0
                    assertTrue(dispatchForeignContextCallback(context) { calls++ })
                    assertEquals(1, calls)
                }
            }
        }
    }

    @Test
    fun agile_reference_resolves_same_identity_for_winrt_object() {
        if (!PlatformRuntime.isWindows) {
            return
        }

        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.activateInstance("Windows.Data.Json.JsonObject").getOrThrow().use { instance ->
                AgileReference(instance).use { agileReference ->
                    val resolved = agileReference.get()
                    assertNotNull(resolved)
                    resolved.use {
                        assertTrue(it.sameIdentity(instance))
                    }
                }
                // C++/WinRT agile_ref<IJsonObject> registers and resolves the same interface.
                val jsonObject = guidOf("064E24DD-29C2-4F83-9AC1-9EE11578BEB3")
                instance.queryInterface(jsonObject).getOrThrow().use { typed ->
                    AgileReference(typed.pointer.asRawAddress(), jsonObject).use { agile ->
                        assertNotNull(agile.getReference(jsonObject)).use { resolved ->
                            assertEquals(jsonObject, resolved.interfaceId)
                            assertTrue(resolved.sameIdentity(instance))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun context_owner_can_reenter_current_context_without_throwing() {
        if (!PlatformRuntime.isWindows) {
            return
        }

        RuntimeScope.initializeMultithreaded().use {
            val contextToken = Context.getContextToken()
            val contextCallback = Context.getContextCallback()
            assertNotNull(contextCallback)
            contextCallback.use {
                var invoked = false
                Context.callInContext(
                    contextCallback = it,
                    contextToken = contextToken,
                    callback = { _: Unit -> invoked = true },
                    state = Unit,
                )
                assertTrue(invoked)
            }
        }
    }

    @Test
    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    fun foreign_release_does_not_retry_an_action_that_entered_and_failed() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            val original = Context.getContextToken()
            WinRTInspectableComObject.inspectableBox(Any()).use { host ->
                host.createPrimaryReference().use { source ->
                    val iid = IID.IInspectable
                    val calls = kotlin.concurrent.atomics.AtomicInt(0)
                    val failure = IllegalStateException("release failed after returning the pointer")
                    // Borrow to make a second release observable without freeing native storage twice.
                    val owner = RawComObjectReferenceSupport.create(
                        source.pointer, iid.abiLowBits, iid.abiHighBits, iid,
                        preventReleaseOnDispose = true, marshalingType = WinRTObjectReferenceMarshalingType.Standard,
                        afterRelease = {
                            if (calls.fetchAndAdd(1) == 0) assertEquals(original, Context.getContextToken())
                            throw failure
                        },
                    )
                    val closed = checkNotNull(Context.getContextCallback()).also { it.close() }
                    try {
                        runReferenceContentionWorkers(1) {
                            RuntimeScope.initializeSingleThreaded().use {
                                assertFalse(owner.isCallableInCurrentContext)
                                assertTrue(failure === assertFailsWith<IllegalStateException> { owner.close() })

                                // If dispatch failed before entry, cleanup still belongs to the caller.
                                var fallbacks = 0
                                val result = Context.callInContext(
                                    closed, original, { error("closed callback entered") }, { fallbacks++ }, Unit,
                                )
                                assertTrue(result.isFailure)
                                assertEquals(1, fallbacks)
                            }
                        }
                        assertEquals(1, calls.load())
                    } finally {
                        owner.close()
                    }
                }
            }
        }
    }

    @Test
    fun synchronous_context_callback_keeps_nested_state_separate_and_reports_failure() {
        if (!PlatformRuntime.isWindows) return
        // CsWinRT ContextCallback.CallInContextUnsafe passes per-call state through
        // ComCallData.pUserDefined and returns the callback's HRESULT to its caller.
        RuntimeScope.initializeMultithreaded().use {
            checkNotNull(Context.getContextCallback()).use { context ->
                val calls = mutableListOf<Int>()
                assertTrue(dispatchForeignContextCallback(context) {
                    calls += 1
                    check(dispatchForeignContextCallback(context) { calls += 2 })
                    calls += 3
                })
                assertFalse(dispatchForeignContextCallback(context) { error("callback failure") })
                assertTrue(dispatchForeignContextCallback(context) { calls += 4 })
                assertEquals(listOf(1, 2, 3, 4), calls)
            }
        }
    }

    @Test
    fun weak_reference_source_resolves_same_identity_for_winrt_object() {
        if (!PlatformRuntime.isWindows) {
            return
        }

        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.activateInstance("Windows.Data.Json.JsonObject").getOrThrow().use { instance ->
                val weakReference = instance.tryGetWeakReference()
                assertNotNull(weakReference)
                weakReference.use {
                    val resolved = it.resolve(IID.IUnknown)
                    assertNotNull(resolved)
                    resolved.use { resolvedReference ->
                        assertTrue(resolvedReference.sameIdentity(instance))
                    }
                }
            }
        }
    }
}
