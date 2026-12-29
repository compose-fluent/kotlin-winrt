@file:OptIn(kotlin.native.runtime.NativeRuntimeApi::class, kotlin.experimental.ExperimentalNativeApi::class)

package io.github.composefluent.winrt.runtime

import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

private fun interface TemporaryNumber {
    operator fun invoke(): Int

    companion object {
        val type = WinRTTypeHandle("Test.TemporaryNumber", Guid("cd20a180-ad32-4369-9de8-25cc85216b21"))
        private fun createRcw(owner: WinRTObjectReferenceOwner?): WinRTGeneratedDelegateReference =
            object : WinRTGeneratedDelegateReference(owner), TemporaryNumber {
                override val primaryTypeHandle get() = type
                override fun invoke() = WinRTProjectionIntrinsic.getInt32(nativeObject, WinRTDelegateVftblSlots.Invoke)
            }
        object Invocation : WinRTTemporaryDelegateInvocation(type, ::createRcw, reusable = true)
        fun __winrtReadTemporaryDelegate(receiver: IWinRTObject, slot: Int) = Invocation.readOwnedPointer(receiver, slot)
        fun __winrtInvokeTemporary(pointer: Long): Int =
            Invocation.consumeScalarAfterLookup(pointer, Invocation.cachedCandidate(pointer), Long::toInt) {
                (it as TemporaryNumber)()
            }
    }
}

// Matching names and arity do not give a synchronous temporary helper ownership across suspension.
private fun interface SuspendingNumber {
    suspend operator fun invoke(): Int

    companion object {
        fun __winrtReadTemporaryDelegate(receiver: IWinRTObject, slot: Int): Long = error("unexpected temporary read")
        fun __winrtInvokeTemporary(pointer: Long): Int = error("unexpected temporary invocation")
    }
}

private class TemporaryDelegateSource(override val nativeObject: ComObjectReference) : IWinRTObject {
    // The distinct values expose which public expression was lowered. An escaping
    // result, or a user-supplied message for its null check, keeps its ordinary getter.
    @get:WinRTDelegateResultGetter(6)
    val callback: TemporaryNumber? get() = TemporaryNumber { -127 }

    @get:WinRTDelegateResultGetter(6)
    val suspending: SuspendingNumber? get() = SuspendingNumber {
        kotlinx.coroutines.yield()
        27
    }
}

class TemporaryDelegateInvocationTest {
    @Test
    fun a_suspending_invoke_keeps_the_original_getter_and_continuation() = kotlinx.coroutines.runBlocking {
        val iid = Guid("47f1d855-6e24-431b-9f92-b082cf90aa47")
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, emptyList()))).use { host ->
            host.createReference(iid).use { owner ->
                val source = TemporaryDelegateSource(owner)
                assertEquals(27, source.suspending!!())
                assertEquals(27, source.suspending?.invoke())
                val held = source.suspending
                assertEquals(27, requireNotNull(held)())
            }
        }
    }

    @Test
    fun fresh_delegate_keeps_its_reference_when_promoted_and_closed_inside_invoke() {
        verifyCloseDuringInvoke { it() }
    }

    @Test
    @OptIn(kotlin.native.concurrent.ObsoleteWorkersApi::class)
    fun fresh_agile_delegate_survives_promotion_and_close_on_another_thread_during_invoke() {
        val worker = Worker.start()
        try {
            verifyCloseDuringInvoke { observe ->
                // Join before Invoke returns so the worker must see the published, leased identity.
                worker.execute(TransferMode.SAFE, { observe }) { it() }.result
            }
        } finally {
            worker.requestTermination().result
        }
    }

    private fun verifyCloseDuringInvoke(dispatch: (() -> Unit) -> Unit) {
        val iid = TemporaryNumber.type.interfaceId
        var observe: () -> Unit = {}
        var result = KnownHResults.S_OK
        val method = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            dispatch(observe)
            PlatformAbi.writeInt32(args.single() as RawAddress, 37)
            result.value
        }
        val interfaces = listOf(
            WinRTInspectableInterfaceDefinition(iid, listOf(method), baseKind = WinRTComInterfaceBaseKind.IUnknown),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), baseKind = WinRTComInterfaceBaseKind.IUnknown),
        )
        WinRTInspectableComObject(interfaces, defaultInterfaceId = iid).use { host ->
            host.createPrimaryReference().use { source ->
                val initial = host.currentReferenceCount()
                fun call() = TemporaryNumber.__winrtInvokeTemporary(source.acquireOwnedPointer().value)
                // Exercise retirement after both outcomes before a callback observes the shell.
                assertEquals(37, call())
                assertEquals(initial, host.currentReferenceCount())
                result = KnownHResults.E_FAIL
                assertEquals(result, assertFailsWith<WinRTRuntimeException> { call() }.hResult)
                assertEquals(initial, host.currentReferenceCount())
                result = KnownHResults.S_OK
                var countAfterClose = -1
                observe = {
                    val observed = checkNotNull(ComWrappersSupport.findObject(source.pointer.asRawAddress(), TemporaryNumber::class))
                    (observed as WinRTGeneratedDelegateReference).comPtr.close()
                    countAfterClose = host.currentReferenceCount()
                }
                assertEquals(37, call())
                assertEquals(initial + 1, countAfterClose)
                assertEquals(initial, host.currentReferenceCount())
                countAfterClose = -1
                result = KnownHResults.E_FAIL
                assertEquals(result, assertFailsWith<WinRTRuntimeException> { call() }.hResult)
                assertEquals(initial + 1, countAfterClose)
                assertEquals(initial, host.currentReferenceCount())

                // Force the narrower race between successful publication and
                // entry. A reserved call must not override the observer's close.
                val invocation = TemporaryNumber.Companion.Invocation
                val pointer = source.acquireOwnedPointer().value
                assertFailsWith<WinRTObjectDisposedException> {
                    invocation.consumeWithScope(pointer, invocation.cachedCandidate(pointer), { error("Unexpected cached result") }) { key, candidate ->
                        dispatch(observe)
                        ComWrappersSupport.invokeTemporaryScalar(key, candidate, invocation)
                    }
                }
                assertEquals(initial, host.currentReferenceCount())
            }
        }
    }

    @Test
    fun cached_scalar_invocation_consumes_the_owned_pointer_through_failure_and_reentrant_close() {
        val type = TemporaryNumber.type
        val invocation = object : WinRTTemporaryDelegateInvocation(type, { error("Already cached") }) {}
        var observe: () -> Unit = {}
        var result = KnownHResults.E_FAIL
        val method = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            observe()
            PlatformAbi.writeInt32(args.single() as RawAddress, -193713)
            result.value
        }
        val interfaces = listOf(
            WinRTInspectableInterfaceDefinition(type.interfaceId, listOf(method), baseKind = WinRTComInterfaceBaseKind.IUnknown),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), baseKind = WinRTComInterfaceBaseKind.IUnknown),
        )
        WinRTInspectableComObject(interfaces, defaultInterfaceId = type.interfaceId).use { host ->
            host.createPrimaryReference().use { source ->
                val initial = host.currentReferenceCount()
                val cached = constructGeneratedDelegate(source.acquireOwnedPointer(), type.interfaceId) { owner ->
                    object : WinRTGeneratedDelegateReference(owner) { override val primaryTypeHandle get() = type }
                }
                cached.use {
                    fun call(): Int {
                        val pointer = source.acquireOwnedPointer().value
                        kotlin.test.assertTrue(invocation.matchesOwnedPointer(pointer, cached))
                        return invocation.invokeOwnedScalar(pointer, cached).toInt()
                    }
                    kotlin.test.assertFalse(invocation.matchesOwnedPointer(0L, cached))
                    assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { call() }.hResult)
                    assertEquals(initial + 1, host.currentReferenceCount())
                    result = KnownHResults.S_OK
                    observe = {
                        cached.close()
                        kotlin.test.assertFalse(invocation.matchesOwnedPointer(source.pointer.value, cached))
                        assertEquals(initial + 1, host.currentReferenceCount())
                    }
                    assertEquals(-193713, call())
                    assertEquals(initial, host.currentReferenceCount())
                }
            }
        }
    }

    @Test
    fun only_an_unobserved_stateless_shell_can_be_reused() {
        val type = TemporaryNumber.type
        var constructions = 0
        val invocation = object : WinRTTemporaryDelegateInvocation(type, { owner ->
            constructions++
            object : WinRTGeneratedDelegateReference(owner), TemporaryNumber {
                override val primaryTypeHandle get() = type
                override fun invoke() = 23
            }
        }, reusable = true) {}
        val interfaces = listOf(
            WinRTInspectableInterfaceDefinition(type.interfaceId, emptyList()),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), baseKind = WinRTComInterfaceBaseKind.IUnknown),
        )
        WinRTInspectableComObject(interfaces, defaultInterfaceId = type.interfaceId).use { host ->
            host.createPrimaryReference().use { source ->
                val initial = host.currentReferenceCount()
                var observed: TemporaryNumber? = null
                fun call(observe: Boolean) {
                    val raw = source.acquireOwnedPointer().asRawAddress()
                    val result = invocation.consumeAfterLookup(raw.value, invocation.cachedCandidate(raw.value)) { target ->
                        if (observe) {
                            observed = ComWrappersSupport.findObject(raw, TemporaryNumber::class)
                            kotlin.test.assertSame<Any?>(target, observed)
                        }
                        (target as TemporaryNumber)()
                    }
                    assertEquals(23, result)
                }
                WaitedFinalizerReleases.runAfter {
                    repeat(3) {
                        call(false)
                        assertEquals(initial, host.currentReferenceCount())
                    }
                }
                assertEquals(1, constructions)
                call(true)
                val retained = checkNotNull(observed)
                assertEquals(initial + 1, host.currentReferenceCount())
                call(false)
                assertEquals(23, retained())
                (retained as WinRTGeneratedDelegateReference).close()
                assertEquals(initial, host.currentReferenceCount())
                repeat(3) { call(false) }
                assertEquals(2, constructions)
                var otherConstructions = 0
                val other = object : WinRTTemporaryDelegateInvocation(type, { owner ->
                    otherConstructions++
                    object : WinRTGeneratedDelegateReference(owner), TemporaryNumber {
                        override val primaryTypeHandle get() = type
                        override fun invoke() = 71
                    }
                }, reusable = true) {}
                repeat(3) {
                    val pointer = source.acquireOwnedPointer().value
                    assertEquals(71, other.consumeAfterLookup(pointer, other.cachedCandidate(pointer)) { (it as TemporaryNumber)() })
                    call(false)
                }
                assertEquals(2, constructions)
                assertEquals(1, otherConstructions)
                assertEquals(initial, host.currentReferenceCount())
            }
        }
    }

    @Test
    fun an_unobserved_agile_delegate_drains_its_call_and_an_observed_delegate_keeps_its_owner() {
        // A C++/WinRT delegate keeps its incoming reference through Invoke. Native needs
        // a persistent Kotlin Cleaner only when an observer takes ownership beyond that use.
        val type = TemporaryNumber.type
        val interfaces = listOf(
            WinRTInspectableInterfaceDefinition(type.interfaceId, emptyList()),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), baseKind = WinRTComInterfaceBaseKind.IUnknown),
        )
        WinRTInspectableComObject(interfaces, defaultInterfaceId = type.interfaceId).use { host ->
            host.createPrimaryReference().use { source ->
                val initial = host.currentReferenceCount()
                fun acquire() = constructUnpublishedGeneratedDelegate(source.acquireOwnedPointer(), type.interfaceId) { supplied ->
                    object : WinRTGeneratedDelegateReference(supplied) {
                        override val primaryTypeHandle get() = type
                    }
                }
                val temporary = acquire()
                kotlin.test.assertTrue(temporary.hasUnpublishedBinding())
                temporary.beginDelegateCall()
                temporary.finishScopedOwnership(false) // The identity table was cleared during Invoke.
                assertEquals(initial + 1, host.currentReferenceCount())
                temporary.endDelegateCall()
                assertEquals(initial, host.currentReferenceCount())
                kotlin.test.assertFalse(temporary.hasUnpublishedBinding())
                val retiredOwner = temporary.comPtr
                kotlin.test.assertTrue(retiredOwner.isDisposed)
                retiredOwner.close()
                assertEquals(initial, host.currentReferenceCount())

                val observed = acquire()
                observed.persistUnpublishedOwnership()
                kotlin.test.assertFalse(observed.hasUnpublishedBinding())
                val owner = observed.comPtr
                observed.finishScopedOwnership(false)
                kotlin.test.assertFalse(owner.isDisposed)
                observed.close()
                assertEquals(initial, host.currentReferenceCount())

                val shared = acquire()
                val materialized = shared.comPtr
                kotlin.test.assertFalse(shared.hasUnpublishedBinding())
                kotlin.test.assertFalse(materialized.isDisposed)
                shared.finishScopedOwnership(true)
                assertEquals(initial, host.currentReferenceCount())
            }
        }
    }

    // Like C++/WinRT's consumer, the owned result lives through Invoke and releases on
    // either HRESULT. A published Kotlin RCW may override invocation for that identity.
    @Test
    fun temporary_scalar_invocation_preserves_identity_null_hresult_and_escaping_results() {
        val iid = TemporaryNumber.type.interfaceId
        val sourceIid = Guid("68eb3473-1ef1-4d5a-9c1e-8907f3b165d5")
        var value = Int.MIN_VALUE
        var present = true
        var getHr = KnownHResults.S_OK.value
        var invokeHr = KnownHResults.S_OK.value
        var calls = 0
        var observe: () -> Unit = {}
        val invoke = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            ++calls
            observe()
            PlatformAbi.writeInt32(args.single() as RawAddress, value)
            invokeHr
        }
        val definition = WinRTInspectableInterfaceDefinition(iid, listOf(invoke), baseKind = WinRTComInterfaceBaseKind.IUnknown)
        WinRTInspectableComObject(listOf(definition)).use { target ->
            val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                val p = if (present) checkNotNull(target.tryCreateDetachedReference(iid)) else PlatformAbi.nullPointer
                PlatformAbi.writePointer(args.single() as RawAddress, p)
                getHr
            }
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(sourceIid, listOf(getter)))).use { publisher ->
                publisher.createReference(sourceIid).use { owner ->
                    val source = TemporaryDelegateSource(owner)
                    val initial = target.currentReferenceCount()
                    assertEquals(Int.MIN_VALUE, requireNotNull(source.callback)())
                    value = Int.MAX_VALUE
                    assertEquals(Int.MAX_VALUE, checkNotNull(source.callback)())
                    assertEquals(Int.MAX_VALUE, source.callback!!())
                    assertEquals(Int.MAX_VALUE, source.callback?.invoke())
                    assertEquals(4, calls)
                    fun checkedLocal(): Int {
                        val delegate = source.callback
                        return checkNotNull(delegate)()
                    }
                    var fallbacks = 0
                    fun fallback(): Int { fallbacks++; return -193713 }
                    fun safeLocal(): Int {
                        val delegate = source.callback
                        return delegate?.invoke() ?: fallback()
                    }
                    assertEquals(Int.MAX_VALUE, checkedLocal())
                    assertEquals(Int.MAX_VALUE, safeLocal())
                    assertEquals(Int.MAX_VALUE, source.callback?.invoke() ?: fallback())
                    assertEquals(0, fallbacks)
                    assertEquals(initial, target.currentReferenceCount())

                    // Clearing the cache inside Invoke must not strand the unobserved
                    // apartment-bound owner until collection, even if Invoke fails.
                    observe = { ComWrappersSupport.clearRuntimeCache() }
                    assertEquals(Int.MAX_VALUE, checkedLocal())
                    assertEquals(initial, target.currentReferenceCount())
                    invokeHr = KnownHResults.E_FAIL.value
                    assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { checkedLocal() }.hResult)
                    assertEquals(initial, target.currentReferenceCount())
                    invokeHr = KnownHResults.S_OK.value

                    target.createReference(iid).use { witness ->
                        var observed: TemporaryNumber? = null
                        val capture = {
                            observed = checkNotNull(ComWrappersSupport.findObject(witness.pointer.asRawAddress(), TemporaryNumber::class))
                        }
                        observe = capture
                        assertEquals(Int.MAX_VALUE, checkNotNull(source.callback)())
                        assertEquals(Int.MAX_VALUE, checkedLocal())
                        val held = checkNotNull(observed)
                        assertEquals(Int.MAX_VALUE, held())
                        kotlin.test.assertSame(held, observed)
                        (held as IWinRTObject).nativeObject.close()

                        // An observed owner must survive the same clear.
                        observe = {
                            capture()
                            ComWrappersSupport.clearRuntimeCache()
                        }
                        assertEquals(Int.MAX_VALUE, checkedLocal())
                        observe = {}
                        val escaped = checkNotNull(observed)
                        assertEquals(Int.MAX_VALUE, escaped())
                        (escaped as IWinRTObject).nativeObject.close()
                    }
                    assertEquals(initial, target.currentReferenceCount())
                    val escaping = source.callback
                    assertEquals(-127, checkNotNull(escaping)())
                    assertEquals(-127, requireNotNull(source.callback) { "custom" }())
                    present = false
                    assertNull(source.callback?.invoke())
                    assertEquals(-193713, source.callback?.invoke() ?: fallback())
                    assertEquals(1, fallbacks)
                    assertEquals(-193713, safeLocal())
                    assertEquals(2, fallbacks)
                    assertFailsWith<IllegalStateException> { checkedLocal() }
                    assertFailsWith<IllegalArgumentException> { requireNotNull(source.callback)() }
                    assertFailsWith<IllegalStateException> { checkNotNull(source.callback)() }
                    assertFailsWith<NullPointerException> { source.callback!!() }
                    present = true
                    getHr = KnownHResults.E_FAIL.value
                    assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { checkNotNull(source.callback)() }.hResult)
                    assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { safeLocal() }.hResult)
                    getHr = KnownHResults.S_OK.value
                    invokeHr = KnownHResults.E_FAIL.value
                    assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { checkedLocal() }.hResult)
                    assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { checkNotNull(source.callback)() }.hResult)
                    repeat(6) { WaitedFinalizerReleases.runAfter { kotlin.native.runtime.GC.collect() } }
                    assertEquals(initial, target.currentReferenceCount())
                    invokeHr = KnownHResults.S_OK.value
                    val cached = checkNotNull(ComWrappersSupport.createRcwForOwnedGeneratedDelegate<WinRTGeneratedDelegateReference>(
                        checkNotNull(target.tryCreateDetachedReference(iid)), TemporaryNumber.type,
                    ) { input -> object : WinRTGeneratedDelegateReference(input), TemporaryNumber {
                        override val primaryTypeHandle get() = TemporaryNumber.type
                        override fun invoke() = 59
                    } })
                    cached.use {
                        val held = target.currentReferenceCount()
                        assertEquals(59, requireNotNull(source.callback)())
                        assertEquals(59, source.callback?.invoke())
                        assertEquals(held, target.currentReferenceCount())
                    }
                    repeat(6) { WaitedFinalizerReleases.runAfter { kotlin.native.runtime.GC.collect() } }
                    assertEquals(initial, target.currentReferenceCount())
                }
            }
        }
    }
}
