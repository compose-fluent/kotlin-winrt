@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.runtime.NativeRuntimeApi::class,
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
)

package io.github.composefluent.winrt.runtime

import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private val activationIid = Guid("6e9b2dba-ade0-49e5-bfc2-0f5eebc489ab")
private const val activationAliasId = "3c5ab4b5-fef1-4fe7-b3d0-bab578540510"
private val activationAlias = Guid(activationAliasId)

private class ActivatedReceiver private constructor(reference: IInspectableReference, publish: Boolean) :
    WinRTObjectBase<IInspectableReference>(reference, null), WinRTNativeProjectionInput {
    init {
        if (publish) ComWrappersSupport.registerRuntimeClassWrapper(this, nativeObject)
    }

    constructor() : this(ActivationFactory.activate(), true)
    constructor(reference: IInspectableReference) : this(reference, true)

    @get:WinRTActivationInt32Getter
    val value: Int get() = WinRTProjectionIntrinsic.getInt32(nativeObject, 6)

    @get:WinRTSecondaryInt32Getter(activationAliasId, 6)
    val secondary: Int get() = 17

    val ordinary: Int get() = value

    object ActivationFactory {
        var create: (() -> IInspectableReference)? = null
        var unpublished = 0

        fun activate(): IInspectableReference = checkNotNull(create).invoke()

        @PublishedApi
        internal fun __winrtActivateUnpublished(): ActivatedReceiver {
            unpublished++
            return ActivatedReceiver(activate(), false)
        }
    }
}

private class ActivationCall {
    var created: (IInspectableReference) -> Unit = {}
    var beforeReturn: () -> Unit = {}
    var hr = KnownHResults.S_OK
    var activationHr = KnownHResults.S_OK
    var getters = 0
    var activations = 0
    val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
        getters++
        beforeReturn()
        PlatformAbi.writeInt32(args.single() as RawAddress, Int.MIN_VALUE)
        hr.value
    }

    fun withHost(test: (WinRTInspectableComObject, RawAddress, RawAddress) -> Unit) {
        val definitions = listOf(
            WinRTInspectableInterfaceDefinition(activationIid, listOf(getter)),
            WinRTInspectableInterfaceDefinition(activationAlias, listOf(getter)),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), WinRTComInterfaceBaseKind.IUnknown),
        )
        WinRTInspectableComObject(definitions, defaultInterfaceId = activationIid).use { host ->
            host.createPrimaryReference().use { source ->
                host.createReference(activationAlias).use { alias ->
                    val factory = ActivatedReceiver.ActivationFactory
                    factory.unpublished = 0
                    factory.create = {
                        activations++
                        winRTAdoptInspectableFactoryResult(
                            source.acquireOwnedPointer().value, activationHr.value, activationIid,
                            WinRTObjectReferenceMarshalingType.Agile,
                        ).also(created)
                    }
                    val initial = host.currentReferenceCount()
                    try {
                        test(host, source.pointer.asRawAddress(), alias.pointer.asRawAddress())
                    } finally {
                        factory.create = null
                        beforeReturn = {}
                    }
                    // Native debug builds can keep expression temporaries alive in the caller's
                    // stack frame. Check Cleaner completion once the test body has returned.
                    repeat(4) { GC.collect() }
                    assertEquals(initial, host.currentReferenceCount())
                }
            }
        }
    }
}

class TemporaryActivationTest {
    @Test
    fun agile_default_activation_keeps_a_compact_owner_until_an_explicit_promotion() {
        var probes = 0
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(activationIid, emptyList())),
            defaultInterfaceId = activationIid,
            queryInterfaceFallback = { iid ->
                if (iid == IID.IReferenceTracker) probes++
                null
            },
        ).use { instance ->
            val activate = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                PlatformAbi.writePointer(args.single() as RawAddress, checkNotNull(instance.tryCreateDetachedReference(activationIid)))
                KnownHResults.S_OK.value
            }
            val definition = WinRTInspectableInterfaceDefinition(IID.IActivationFactory, listOf(activate))
            WinRTInspectableComObject(listOf(definition), defaultInterfaceId = IID.IActivationFactory).use { host ->
                val raw = checkNotNull(host.tryCreateDetachedReference(IID.IActivationFactory))
                ActivationFactoryReference(raw.asRawComPtr()).use { factory ->
                    val base = instance.currentReferenceCount()
                    for (promote in listOf(false, true)) {
                        probes = 0
                        factory.activateDefaultInstance(activationIid, WinRTObjectReferenceMarshalingType.Agile).use {
                            assertEquals(1, probes)
                            assertEquals(base + 1, instance.currentReferenceCount())
                            val key = beginTemporaryObjectActivation(it)
                            try {
                                assertTrue(it.hasEmbeddedOwner)
                            } finally {
                                endTemporaryObjectActivation(it, key)
                            }
                            assertNull(it.comPtr.installedSupport)
                            if (promote) assertTrue(it.comPtr.support.callsAreFreeThreaded)
                        }
                        assertEquals(base, instance.currentReferenceCount())
                    }
                }
            }
        }
    }

    @Test
    fun fresh_getter_retires_an_unobserved_entry_and_finalizes_the_real_owner() {
        val call = ActivationCall()
        call.withHost { _, address, _ ->
            assertEquals(Int.MIN_VALUE, ActivatedReceiver().value)
            assertNull(ComWrappersSupport.findObject<ActivatedReceiver>(address))
            call.hr = KnownHResults.E_FAIL
            val failure = assertFailsWith<WinRTRuntimeException> { ActivatedReceiver().value }
            assertEquals(call.hr, failure.hResult)
            assertNull(ComWrappersSupport.findObject<ActivatedReceiver>(address))
            call.activationHr = KnownHResults.E_NOINTERFACE
            val activation = assertFailsWith<WinRTRuntimeException> { ActivatedReceiver().value }
            assertEquals(call.activationHr, activation.hResult)
            assertEquals(2, call.getters)
            assertEquals(3, call.activations)
            assertEquals(3, ActivatedReceiver.ActivationFactory.unpublished)
        }
    }

    @Test
    fun fresh_secondary_getter_scopes_identity_and_keeps_the_queried_reference_during_reentry() {
        val call = ActivationCall()
        call.withHost { host, address, alias ->
            assertNotEquals(address, alias)
            val initial = host.currentReferenceCount()
            var duringGetter = -1
            call.beforeReturn = { duringGetter = host.currentReferenceCount() }
            assertEquals(Int.MIN_VALUE, ActivatedReceiver().secondary)
            assertEquals(initial + 2, duringGetter) // Real activation and independent secondary QI.
            assertEquals(1, ActivatedReceiver.ActivationFactory.unpublished)
            assertNull(ComWrappersSupport.findObject<ActivatedReceiver>(address))

            call.hr = KnownHResults.E_FAIL
            val failure = assertFailsWith<WinRTRuntimeException> { ActivatedReceiver().secondary }
            assertEquals(call.hr, failure.hResult)
            assertNull(ComWrappersSupport.findObject<ActivatedReceiver>(address))

            call.hr = KnownHResults.E_NOINTERFACE
            var observed: ActivatedReceiver? = null
            call.beforeReturn = { observed = ComWrappersSupport.findObject<ActivatedReceiver>(alias) }
            // QI succeeded. Preserve a failing getter's actual exception and its escaped receiver.
            val getterFailure = assertFailsWith<WinRTInvalidCastException> { ActivatedReceiver().secondary }
            assertEquals(call.hr, getterFailure.hResult)
            val winner = checkNotNull(observed)
            assertSame(winner, ComWrappersSupport.findObject<ActivatedReceiver>(address))
            call.hr = KnownHResults.S_OK
            observed = null
            assertEquals(Int.MIN_VALUE, ActivatedReceiver().secondary)
            assertSame(winner, observed)
            winner.nativeObject.close()
            assertNull(ComWrappersSupport.findObject<ActivatedReceiver>(alias))
            assertEquals(4, call.activations)
            assertEquals(4, call.getters)
            assertEquals(4, ActivatedReceiver.ActivationFactory.unpublished)
        }
    }

    @Test
    fun observation_by_another_interface_keeps_the_winner_on_reentry() {
        val call = ActivationCall()
        call.withHost { _, address, alias ->
            assertNotEquals(address, alias)
            var observed: ActivatedReceiver? = null
            call.beforeReturn = { observed = ComWrappersSupport.findObject<ActivatedReceiver>(alias) }
            assertEquals(Int.MIN_VALUE, ActivatedReceiver().value)
            val first = checkNotNull(observed)
            assertSame(first, ComWrappersSupport.findObject<ActivatedReceiver>(address))
            // A second wrapper for the same address keeps its own getter, without replacing the first identity.
            assertEquals(Int.MIN_VALUE, ActivatedReceiver().value)
            assertSame(first, observed)
            assertEquals(2, call.activations)
            assertEquals(2, call.getters)
            first.nativeObject.close()
            assertNull(ComWrappersSupport.findObject<ActivatedReceiver>(address))
            assertEquals(Int.MIN_VALUE, ActivatedReceiver().value)
            val next = checkNotNull(observed)
            assertTrue(first !== next)
            assertSame(next, ComWrappersSupport.findObject<ActivatedReceiver>(address))
            next.nativeObject.close()
        }
    }

    @Test
    fun a_second_activation_of_the_same_identity_promotes_the_first_without_replaying_either_getter() {
        val call = ActivationCall()
        call.withHost { host, address, alias ->
            assertNull(ComWrappersSupport.findObject<IWinRTObject>(address))
            val initial = host.currentReferenceCount()
            var first: IInspectableReference? = null
            call.created = { if (first == null) first = it }
            call.beforeReturn = {
                if (call.getters == 1) {
                    assertEquals(initial + 1, host.currentReferenceCount())
                    assertEquals(Int.MIN_VALUE, ActivatedReceiver().value)
                    assertNull(ComWrappersSupport.findObject<ActivatedReceiver>(address))
                } else {
                    assertEquals(initial + 2, host.currentReferenceCount())
                    val outer = checkNotNull(ComWrappersSupport.findObject<ActivatedReceiver>(alias))
                    assertSame(first, outer.nativeObject)
                    outer.nativeObject.close()
                    // Closing the published identity must leave both active calls alive.
                    assertEquals(initial + 2, host.currentReferenceCount())
                }
            }
            assertEquals(Int.MIN_VALUE, ActivatedReceiver().value)
            assertEquals(2, call.getters)
            assertEquals(2, call.activations)
        }
    }

    @Test
    fun close_during_reentry_preserves_the_getter_lease() = verifyClose { it() }

    @Test
    fun close_on_another_thread_preserves_the_getter_lease() {
        val worker = Worker.start()
        try {
            verifyClose { action -> worker.execute(TransferMode.SAFE, { action }) { it() }.result }
        } finally {
            worker.requestTermination().result
        }
    }

    private fun verifyClose(dispatch: (() -> Unit) -> Unit) {
        val call = ActivationCall()
        call.withHost { host, address, _ ->
            val initial = host.currentReferenceCount()
            var afterClose = -1
            call.beforeReturn = {
                dispatch {
                    val current = checkNotNull(ComWrappersSupport.findObject<ActivatedReceiver>(address))
                    current.nativeObject.close()
                    afterClose = host.currentReferenceCount()
                }
            }
            assertEquals(Int.MIN_VALUE, ActivatedReceiver().value)
            assertEquals(initial + 1, afterClose)
            assertEquals(initial, host.currentReferenceCount())
            afterClose = -1
            call.hr = KnownHResults.E_FAIL
            val failure = assertFailsWith<WinRTRuntimeException> { ActivatedReceiver().value }
            assertEquals(call.hr, failure.hResult)
            assertEquals(initial + 1, afterClose)
            assertEquals(initial, host.currentReferenceCount())
            assertEquals(2, call.activations)
            assertEquals(2, call.getters)
        }
    }

    private class Manual(override val nativeObject: ComObjectReference) : WinRTNativeProjectionInput {
        constructor() : this(ActivatedReceiver.ActivationFactory.activate()) {
            ComWrappersSupport.registerRuntimeClassWrapper(this, nativeObject)
        }

        @get:WinRTSecondaryInt32Getter(activationAliasId, 6)
        val secondary: Int get() = 17

        object ActivationFactory {
            fun __winrtActivateUnpublished(): Manual = error("Unrelated factory must not replace the constructor")
        }
    }

    @Test
    fun an_alias_or_noneligible_owner_falls_back_to_the_same_live_identity() {
        val call = ActivationCall()
        call.withHost { host, address, alias ->
            val initial = host.currentReferenceCount()
            val pointer = checkNotNull(host.tryCreateDetachedReference(activationAlias))
            winRTAdoptInspectableFactoryResult(
                pointer.value, 0, activationAlias, WinRTObjectReferenceMarshalingType.Agile,
            ).use { other ->
                val candidate = Manual(other)
                val key = beginTemporaryActivation(candidate)
                assertEquals(0L, key)
                endTemporaryActivation(candidate, key)
                assertSame(candidate, ComWrappersSupport.findObject<Manual>(address))
                assertSame(candidate, ComWrappersSupport.findObject<Manual>(alias))
            }
            assertNull(ComWrappersSupport.findObject<Manual>(address))
            assertNull(ComWrappersSupport.findObject<Manual>(alias))
            ActivatedReceiver.ActivationFactory.activate().use { owner ->
                val value = Manual(owner)
                val key = owner.comPtr.withCallPointer {
                    ComWrappersSupport.publishActivation(value, it.asRawAddress(), canScope = false)
                }
                assertEquals(0L, key)
                endTemporaryActivation(value, key)
                assertSame(value, ComWrappersSupport.findObject<Manual>(address))
            }
            assertEquals(initial, host.currentReferenceCount())
        }
    }

    @kotlin.native.NoInline
    private fun promoteAndForget(address: RawAddress): WeakReference<ActivatedReceiver> {
        assertNull(ComWrappersSupport.findObject<IWinRTObject>(address))
        val receiver = ActivatedReceiver.ActivationFactory.__winrtActivateUnpublished()
        val key = beginTemporaryActivation(receiver)
        try {
            assertNotEquals(0L, key, "An unused canonical address should be available for conditional publication")
            assertSame(receiver, ComWrappersSupport.findObject<ActivatedReceiver>(address))
        } finally {
            endTemporaryActivation(receiver, key)
        }
        return WeakReference(receiver)
    }

    @Test
    fun a_promoted_entry_does_not_root_the_wrapper_or_block_a_new_owner_at_the_same_address() {
        ActivationCall().withHost { host, address, _ ->
            val initial = host.currentReferenceCount()
            repeat(2) {
                val forgotten = promoteAndForget(address)
                repeat(4) { GC.collect() }
                assertNull(forgotten.get())
                assertNull(ComWrappersSupport.findObject<ActivatedReceiver>(address))
                assertEquals(initial, host.currentReferenceCount())
            }
        }
    }

    @Test
    fun retained_receivers_unmarked_getters_and_other_constructors_keep_normal_publication() {
        val call = ActivationCall()
        call.withHost { _, address, _ ->
            val held = ActivatedReceiver()
            assertEquals(Int.MIN_VALUE, held.value)
            assertSame(held, ComWrappersSupport.findObject<ActivatedReceiver>(address))
            held.nativeObject.close()
            assertEquals(Int.MIN_VALUE, ActivatedReceiver(ActivatedReceiver.ActivationFactory.activate()).value)
            checkNotNull(ComWrappersSupport.findObject<ActivatedReceiver>(address)).nativeObject.close()
            assertEquals(Int.MIN_VALUE, ActivatedReceiver().ordinary)
            checkNotNull(ComWrappersSupport.findObject<ActivatedReceiver>(address)).nativeObject.close()
            var captured: Manual? = null
            call.beforeReturn = { captured = ComWrappersSupport.findObject<Manual>(address) }
            assertEquals(Int.MIN_VALUE, Manual().secondary)
            checkNotNull(captured).nativeObject.close()
            assertEquals(0, ActivatedReceiver.ActivationFactory.unpublished)
            assertEquals(4, call.activations)
            assertEquals(4, call.getters)
        }
    }
}
