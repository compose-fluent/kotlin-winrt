package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

private object OwnedInspectableResultCallSite {
    @WinRTProjectionCallSite
    fun invoke(reference: ComObjectReference, slot: Int): InspectableReference =
        TODO("Lowered in the shared ownership parity fixture")
}

class CallSiteOwnershipParityTest {
    @Test
    fun a_reentrant_release_failure_balances_the_getter_output_and_preserves_the_hresult() {
        if (!PlatformRuntime.isWindows) return
        val iid = Guid("780186b7-0719-4e5b-9275-54902261a1ca")
        val resultDefinition = WinRTInspectableInterfaceDefinition(iid, emptyList())
        WinRTInspectableComObject(listOf(resultDefinition), defaultInterfaceId = iid).use { result ->
            for (status in listOf(KnownHResults.S_OK, KnownHResults.E_FAIL)) {
                lateinit var source: ComObjectReference
                var receiverPointer = RawAddress.Null
                var duringCall = 0u
                val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                    PlatformAbi.writePointer(args[0] as RawAddress, checkNotNull(result.tryCreateDetachedReference(iid)))
                    source.close()
                    duringCall = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(receiverPointer))
                    status.value
                }
                WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(getter))), defaultInterfaceId = iid).use { host ->
                    val releaseFailure = IllegalStateException("inner release")
                    val inner = checkNotNull(host.tryCreateDetachedReference(iid)).asRawComPtr()
                    val lifetime = WinRTNativeObjectLifetime.create(inner) { throw releaseFailure }
                    source = lifetime.use {
                        ComObjectReference(ComPtr.create(
                            checkNotNull(host.tryCreateDetachedReference(iid)).asRawComPtr(), iid,
                            nativeObjectLifetime = lifetime,
                        ))
                    }
                    receiverPointer = source.pointer.asRawAddress()
                    val baseline = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(receiverPointer))
                    if (status == KnownHResults.S_OK) {
                        assertSame(releaseFailure, assertFailsWith<IllegalStateException> {
                            winRTReadOwnedInterfaceGetter(source, GET_RESULT_SLOT)
                        })
                    } else {
                        val error = assertFailsWith<WinRTRuntimeException> {
                            winRTReadOwnedInterfaceGetter(source, GET_RESULT_SLOT)
                        }
                        assertEquals(status, error.hResult)
                        assertSame(releaseFailure, error.suppressedExceptions.single())
                    }
                    assertEquals(baseline, duringCall)
                    assertEquals(baseline - 2u, WinRTInspectableComObject.tryProbeReferenceCount(receiverPointer))
                    assertEquals(1, result.currentReferenceCount())
                }
            }
        }
    }

    @Test
    fun ordinary_getters_release_a_written_result_on_the_calling_thread_when_the_call_fails() {
        fun checkRead(indexed: Boolean = false, read: (ComObjectReference) -> Unit) {
            OwnedInspectableGetterHost.create(KnownHResults.E_FAIL.value, indexed).use { host ->
                val error = assertFailsWith<WinRTRuntimeException> { read(host.receiver) }
                assertEquals(KnownHResults.E_FAIL, error.hResult)
                assertEquals(1, host.addRefCalls)
                assertEquals(1, host.releaseCalls)
                assertEquals(platformCurrentThreadToken(), host.releaseThread)
            }
        }
        checkRead { WinRTReferenceProjectionInterop.getReferenceValue<Any?>(it, GET_RESULT_SLOT, IID.IInspectable) }
        checkRead { WinRTAsyncActionReference(it.comPtr).getCompletedHandler() }
        checkRead {
            WinRTIterableReference(it.pointer.asRawAddress(), IID.IInspectable, true).use { ref -> ref.first(IID.IUnknown) }
        }
        checkRead {
            WinRTBindableIteratorReference(it.pointer.asRawAddress(), preventReleaseOnDispose = true).use { ref -> ref.currentOrNull() }
        }
        checkRead(indexed = true) {
            WinRTBindableVectorReference(it.pointer.asRawAddress(), preventReleaseOnDispose = true).use { ref -> ref.getAtOrNull(0u) }
        }
    }

    @Test
    fun owned_com_result_matches_reference_abi_transfer_balance() {
        OwnedInspectableGetterHost.create(KnownHResults.S_OK.value).use { host ->
            host.invokeReferenceAbi().use { result ->
                assertTrue(PlatformAbi.samePointer(result.pointer, host.resultPointer.asRawComPtr()))
                assertEquals(1, host.addRefCalls)
                assertEquals(0, host.releaseCalls)
                assertEquals(1, host.referenceCount)
            }
            assertEquals(1, host.releaseCalls)
            assertEquals(0, host.referenceCount)

            OwnedInspectableResultCallSite.invoke(host.receiver, GET_RESULT_SLOT).use { result ->
                assertTrue(PlatformAbi.samePointer(result.pointer, host.resultPointer.asRawComPtr()))
                assertEquals(2, host.addRefCalls)
                assertEquals(1, host.releaseCalls)
                assertEquals(1, host.referenceCount)
            }
            assertEquals(2, host.releaseCalls)
            assertEquals(0, host.referenceCount)
        }
    }

    @Test
    fun partially_initialized_owned_com_result_is_released_after_hresult_failure() {
        OwnedInspectableGetterHost.create(KnownHResults.E_FAIL.value).use { host ->
            val failure = assertFailsWith<WinRTRuntimeException> {
                OwnedInspectableResultCallSite.invoke(host.receiver, GET_RESULT_SLOT)
            }

            assertEquals(KnownHResults.E_FAIL, failure.hResult)
            assertEquals(1, host.addRefCalls)
            assertEquals(1, host.releaseCalls)
            assertEquals(0, host.referenceCount)
        }
    }
}

/** Mirrors the out-parameter FromAbi/DisposeAbi ownership split in .cswinrt code_writers.h. */
private class OwnedInspectableGetterHost private constructor(
    private val scope: NativeScope,
    private val getterCallback: NativeCallbackHandle,
    private val addRefCallback: NativeCallbackHandle,
    private val releaseCallback: NativeCallbackHandle,
    val receiver: ComObjectReference,
    val resultPointer: RawAddress,
) : AutoCloseable {
    var addRefCalls: Int = 0
        private set

    var releaseCalls: Int = 0
        private set

    var releaseThread: Long = 0L
        private set

    var referenceCount: Int = 0
        private set

    fun invokeReferenceAbi(): InspectableReference =
        PlatformAbi.confinedScope().use { callScope ->
            val resultOut = PlatformAbi.allocatePointerSlot(callScope)
            val hResult = ComVtableInvoker.invokeArgs(
                instance = receiver.pointer,
                slot = GET_RESULT_SLOT,
                arg0 = resultOut,
            )
            val result = PlatformAbi.readPointer(resultOut)
            try {
                HResult(hResult).requireSuccess()
            } catch (error: Throwable) {
                if (!PlatformAbi.isNull(result)) {
                    WinRTPlatformApi.releaseRaw(result)
                }
                throw error
            }
            InspectableReference(result.asRawComPtr())
        }

    override fun close() {
        receiver.close()
        getterCallback.close()
        releaseCallback.close()
        addRefCallback.close()
        scope.close()
    }

    companion object {
        fun create(hResult: Int, indexed: Boolean = false): OwnedInspectableGetterHost {
            val scope = PlatformAbi.confinedScope()
            lateinit var host: OwnedInspectableGetterHost

            val addRefCallback = ComAbiInteropBridge.createRawInt32Callback(
                listOf(ComAbiValueKind.Pointer),
            ) {
                host.addRefCalls += 1
                host.referenceCount += 1
                host.referenceCount
            }
            val releaseCallback = ComAbiInteropBridge.createRawInt32Callback(
                listOf(ComAbiValueKind.Pointer),
            ) {
                host.releaseThread = platformCurrentThreadToken()
                host.releaseCalls += 1
                host.referenceCount -= 1
                check(host.referenceCount >= 0) { "Owned COM output was released more than once." }
                host.referenceCount
            }
            val resultVtable = PlatformAbi.allocatePointerArray(scope, IUnknownVftblSlots.Release + 1)
            PlatformAbi.writePointerAt(resultVtable, IUnknownVftblSlots.AddRef, addRefCallback.pointer)
            PlatformAbi.writePointerAt(resultVtable, IUnknownVftblSlots.Release, releaseCallback.pointer)
            val resultPointer = PlatformAbi.allocatePointerSlot(scope)
            PlatformAbi.writePointer(resultPointer, resultVtable)

            val getterCallback = ComAbiInteropBridge.createRawInt32Callback(
                if (indexed) listOf(ComAbiValueKind.Pointer, ComAbiValueKind.Int32, ComAbiValueKind.Pointer)
                else listOf(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
            ) { args ->
                WinRTPlatformApi.addRefRaw(resultPointer)
                PlatformAbi.writePointer(args.last() as RawAddress, resultPointer)
                hResult
            }
            val receiverVtable = PlatformAbi.allocatePointerArray(scope, WinRTAsyncActionVftblSlots.GetCompleted + 1)
            PlatformAbi.writePointerAt(receiverVtable, GET_RESULT_SLOT, getterCallback.pointer)
            PlatformAbi.writePointerAt(receiverVtable, WinRTAsyncActionVftblSlots.GetCompleted, getterCallback.pointer)
            val receiverPointer = PlatformAbi.allocatePointerSlot(scope)
            PlatformAbi.writePointer(receiverPointer, receiverVtable)
            val receiver = ComObjectReference(
                pointer = receiverPointer.asRawComPtr(),
                interfaceId = IID.IInspectable,
                preventReleaseOnDispose = true,
            )

            host = OwnedInspectableGetterHost(
                scope = scope,
                getterCallback = getterCallback,
                addRefCallback = addRefCallback,
                releaseCallback = releaseCallback,
                receiver = receiver,
                resultPointer = resultPointer,
            )
            return host
        }
    }
}


private const val GET_RESULT_SLOT: Int = 6
