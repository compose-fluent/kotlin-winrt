package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private const val TRACKED_OBJECT = "test.TrackedInspectableInput"
private const val SCOPED_OBJECT = "test.ScopedInspectableInput"

@WinRTProjectionAbiType(name = SCOPED_OBJECT, kind = WinRTProjectionAbiTypeKind.PROJECTION,
    carrier = WinRTProjectionAbiCarrier.ADDRESS, reference = WinRTProjectionAbiReferenceKind.INSPECTABLE)
internal object ScopedInspectableInputCodec {
    @WinRTProjectionAbiCodec(role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER,
        type = SCOPED_OBJECT, scopedNativeInspectable = true)
    fun createMarshaler(value: Any?): WinRTObjectMarshaler = WinRTObjectMarshaller.createInputMarshaler(value)
}

@WinRTProjectionAbiType(
    name = TRACKED_OBJECT,
    kind = WinRTProjectionAbiTypeKind.PROJECTION,
    carrier = WinRTProjectionAbiCarrier.ADDRESS,
    reference = WinRTProjectionAbiReferenceKind.INSPECTABLE,
)
internal object TrackedInspectableInputCodec {
    val events = mutableListOf<String>()
    var failOn: Any? = null

    @WinRTProjectionAbiCodec(role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER, type = TRACKED_OBJECT)
    fun createMarshaler(value: Any?): WinRTObjectMarshaler {
        if (value === failOn) error("input preparation failed")
        val inner = WinRTObjectMarshaller.createMarshaler(value)
        events += "create"
        return WinRTObjectMarshaler(inner.abi) {
            events += "close"
            inner.close()
        }
    }
}

@WinRTProjectionCallSite
private fun consumeTrackedInputs(
    receiver: ComObjectReference,
    slot: Int,
    @WinRTProjectionParameter(abiType = TRACKED_OBJECT) first: Any?,
    @WinRTProjectionParameter(abiType = TRACKED_OBJECT) second: Any?,
    @WinRTProjectionParameter(abiType = TRACKED_OBJECT) third: Any?,
): Unit = TODO("lower tracked inspectable inputs")

@WinRTProjectionCallSite
private fun consumeScopedAndTrackedInput(
    receiver: ComObjectReference, slot: Int,
    @WinRTProjectionParameter(abiType = SCOPED_OBJECT) first: Any?,
    @WinRTProjectionParameter(abiType = TRACKED_OBJECT) second: Any?,
): Unit = TODO("lower scoped and custom inspectable inputs")

@WinRTProjectionCallSite
private fun consumeInspectable(
    receiver: ComObjectReference, slot: Int,
    @WinRTProjectionParameter(abiType = SCOPED_OBJECT) value: Any?,
): Unit = TODO("lower inspectable input")

@WinRTProjectionCallSite
private fun consumeInspectable(
    receiver: WinRTObjectBase<*>, slot: Int,
    @WinRTProjectionParameter(abiType = SCOPED_OBJECT) value: Any?,
): Unit = TODO("lower embedded inspectable input")

class InspectableInputConvergenceTest {
    @Test
    fun singleInspectableKeepsBothOwnersLeasedThroughReentrantFailure() {
        val iid = Guid("73fd14f4-c863-47b4-a618-2333480be338")
        val type = WinRTTypeHandle("Test.Input", iid)
        val seen = mutableListOf<RawAddress>()
        var callback: (() -> Unit)? = null
        val method = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            seen += args.single() as RawAddress
            callback?.invoke()
            KnownHResults.S_OK.value
        }
        val definition = WinRTInspectableInterfaceDefinition(iid, listOf(method))
        WinRTInspectableComObject(listOf(definition), defaultInterfaceId = iid).use { host ->
            val baseline = host.currentReferenceCount()
            val managed = Any()
            val cached = ComWrappersSupport.createCCWForObjectForMarshaling(managed, IID.IInspectable)
            try {
                host.createPrimaryReference().use { reference ->
                    consumeInspectable(reference, 6, null)
                    consumeInspectable(reference, 6, 42)
                    consumeInspectable(reference, 6, managed)
                    assertEquals(RawAddress.Null, seen[0])
                    assertTrue(seen[1].value != 0L)
                    assertEquals(tryBorrowWinRTManagedInspectableAbi(managed), seen[2])
                }
            } finally {
                cached.close()
            }
            fun fused() = object : WinRTObjectBase<ComObjectReference>(null, type), WinRTNativeProjectionInput {
                init { initializeFusedOwner(host.acquireReference(iid).value, canonical = false) }
            }
            val expected = HResult(0x80040172u.toInt())
            val details = WinRTRestrictedErrorInfo("inspectable failure", "argument callback", null, null)
            val receiver = fused()
            val input = fused()
            try {
                consumeInspectable(receiver, 6, null)
                callback = {
                    val before = host.currentReferenceCount()
                    receiver.nativeObject.close()
                    input.nativeObject.close()
                    assertEquals(before, host.currentReferenceCount())
                    throw WinRTRuntimeException("inspectable failure", expected, restrictedErrorInfo = details)
                }
                val failure = assertFailsWith<WinRTRuntimeException> { consumeInspectable(receiver, 6, input) }
                assertEquals(expected, failure.hResult)
                assertEquals(details.restrictedDescription, failure.restrictedErrorInfo?.restrictedDescription)
                assertEquals(RawAddress(input.embeddedPointerBits), seen.last())
                assertEquals(baseline, host.currentReferenceCount())
            } finally {
                input.closeFusedEmbeddedIfUnpublished()
                receiver.closeFusedEmbeddedIfUnpublished()
            }
        }
    }


    private class NativeInput(reference: ComObjectReference) :
        WinRTObjectBase<ComObjectReference>(reference, null), WinRTNativeProjectionInput

    @Test
    fun embedded_inspectable_is_borrowed_and_close_waits_for_the_exact_lease() {
        val iid = Guid("97b2a001-750d-4d16-b62c-1a007eb8f84a")
        WinRTInspectableComObject(listOf(
            WinRTInspectableInterfaceDefinition(iid, emptyList()),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), WinRTComInterfaceBaseKind.IUnknown),
        ), defaultInterfaceId = iid).use { host ->
            fun owned() = checkNotNull(host.tryCreateDetachedReference(iid)).asRawComPtr()
            val raw = owned()
            val ref = InspectableReference(raw, iid, WinRTObjectReferenceMarshalingType.Agile)
            val value = NativeInput(ref)
            val sink = WinRTInspectableMethodDefinition(ComMethodSignature.of(
                ComAbiValueKind.Pointer, ComAbiValueKind.Pointer,
            )) { args ->
                assertEquals(raw.asRawAddress(), args.first())
                assertEquals(2, host.currentReferenceCount())
                KnownHResults.S_OK.value
            }
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, listOf(sink)))).use { receiver ->
                receiver.createPrimaryReference().use { consumeScopedAndTrackedInput(it, 6, value, null) }
            }
            assertTrue(ref.hasEmbeddedOwner)
            WinRTObjectMarshaller.createInputMarshaler(value).use {
                assertEquals(raw.asRawAddress(), it.abi)
                assertEquals(2, host.currentReferenceCount())
                ref.close()
                assertEquals(2, host.currentReferenceCount())
            }
            assertEquals(1, host.currentReferenceCount())
            assertFailsWith<WinRTObjectDisposedException> { WinRTObjectMarshaller.createInputMarshaler(value) }
            IUnknownReference(owned(), iid).use { assertEquals(null, tryBeginInspectableInput(NativeInput(it))) }
            InspectableReference(owned(), iid, WinRTObjectReferenceMarshalingType.Standard).use {
                assertEquals(null, tryBeginInspectableInput(NativeInput(it)))
            }
            InspectableReference(owned(), iid, isAggregated = true).use {
                assertEquals(null, tryBeginInspectableInput(NativeInput(it)))
            }
        }
    }

    @Test
    fun alternating_owned_reads_validate_disposal_and_replacement() {
        fun host() = WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList())))
        fun wrap(host: WinRTInspectableComObject): NativeInput {
            val reference = InspectableReference(checkNotNull(host.tryCreateDetachedReference(IID.IInspectable)).asRawComPtr())
            return NativeInput(reference).also { ComWrappersSupport.registerRuntimeClassWrapper(it, reference) }
        }
        fun read(host: WinRTInspectableComObject) =
            WinRTObjectMarshaller.fromOwnedAbi(checkNotNull(host.tryCreateDetachedReference(IID.IInspectable)))
        host().use { a ->
            host().use { b ->
                val first = wrap(a)
                val second = wrap(b)
                repeat(16) {
                    assertTrue(read(a) === first)
                    assertTrue(read(b) === second)
                }
                first.nativeObject.close()
                val replacement = wrap(a)
                assertTrue(read(a) === replacement)
                assertTrue(read(b) === second)
                replacement.nativeObject.close()
                second.nativeObject.close()
            }
        }
    }

    @Test
    fun scoped_inspectable_outlives_reentrant_close_and_unwinds_on_later_preparation_failure() {
        checkScopedInput(explicit = false)
        checkScopedInput(explicit = true)
    }

    private fun checkScopedInput(explicit: Boolean) {
        // C++/WinRT passes IInspectable const&, and the callee AddRefs a pointer it retains.
        WinRTInspectableComObject.inspectableBox(Any()).use { argumentHost ->
            argumentHost.createPrimaryReference().use { reference ->
                val value: Any = if (explicit) reference else object : WinRTNativeProjectionInput {
                    override val nativeObject = reference
                }
                val inspectable = reference.asInspectable().use { it.pointer.asRawAddress() }
                val before = requireNotNull(WinRTInspectableComObject.tryProbeReferenceCount(inspectable))
                var escaped = RawAddress.Null
                val method = WinRTInspectableMethodDefinition(ComMethodSignature.of(
                    ComAbiValueKind.Pointer, ComAbiValueKind.Pointer,
                )) { args ->
                    assertEquals(inspectable, args[0])
                    reference.close()
                    WinRTPlatformApi.addRefRaw(inspectable)
                    escaped = inspectable
                    KnownHResults.E_FAIL.value
                }
                val iid = Guid("81bcbe1f-80e1-478f-a72a-326b2c1613a4")
                try {
                    WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(method))),
                        defaultInterfaceId = iid).use { host ->
                        host.createPrimaryReference().use { receiver ->
                            TrackedInspectableInputCodec.failOn = receiver
                            assertFailsWith<IllegalStateException> { consumeScopedAndTrackedInput(receiver, 6, value, receiver) }
                            assertEquals(before, WinRTInspectableComObject.tryProbeReferenceCount(inspectable))
                            val failure = assertFailsWith<WinRTRuntimeException> { consumeScopedAndTrackedInput(receiver, 6, value, null) }
                            assertEquals(KnownHResults.E_FAIL, failure.hResult)
                        }
                    }
                    assertEquals(inspectable, escaped)
                    assertEquals(before, WinRTInspectableComObject.tryProbeReferenceCount(escaped))
                } finally {
                    TrackedInspectableInputCodec.failOn = null
                    if (!PlatformAbi.isNull(escaped)) WinRTPlatformApi.releaseRaw(escaped)
                }
            }
        }
    }

    @Test
    fun converged_inputs_preserve_borrowing_and_cleanup_on_all_exit_paths() {
        // CsWinRT code_writers.h: prepare marshalers, invoke once, dispose in finally.
        val iid = Guid("4271cf6c-dcef-44f1-bda1-b208ef29605e")
        var calls = 0
        var fail = false
        val method = WinRTInspectableMethodDefinition(ComMethodSignature.of(
            ComAbiValueKind.Pointer, ComAbiValueKind.Pointer, ComAbiValueKind.Pointer,
        )) { args ->
            calls++
            assertTrue(PlatformAbi.isNull(args[2] as RawAddress))
            if (fail) KnownHResults.E_FAIL.value else 0
        }
        val managed = Any()
        WinRTInspectableComObject.inspectableBox(managed).use { argumentHost ->
            argumentHost.createPrimaryReference().use { argument ->
                WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(method))),
                    defaultInterfaceId = iid).use { host ->
                    host.createPrimaryReference().use { receiver ->
                        val events = TrackedInspectableInputCodec.events
                        val pointer = argument.pointer.asRawAddress()
                        val before = WinRTInspectableComObject.tryProbeReferenceCount(pointer)
                        val cached = ComWrappersSupport.createCCWForObjectForMarshaling(managed, IID.IInspectable)
                        try {
                            assertTrue(!PlatformAbi.isNull(tryBorrowWinRTManagedInspectableAbi(managed)))
                            // ComObjectReference requires an owned factory; managed identity can borrow its CCW.
                            events.clear()
                            consumeTrackedInputs(receiver, 6, argument, managed, null)
                            assertEquals(listOf("create", "close"), events)
                            assertEquals(before, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                            assertEquals(1, calls)

                            events.clear()
                            fail = true
                            assertFailsWith<WinRTRuntimeException> {
                                consumeTrackedInputs(receiver, 6, argument, managed, null)
                            }
                            assertEquals(listOf("create", "close"), events)
                            assertEquals(before, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                            assertEquals(2, calls)

                            events.clear()
                            TrackedInspectableInputCodec.failOn = receiver
                            assertFailsWith<IllegalStateException> {
                                consumeTrackedInputs(receiver, 6, argument, receiver, null)
                            }
                            assertEquals(listOf("create", "close"), events)
                            assertEquals(before, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                            assertEquals(2, calls)
                        } finally {
                            cached.close()
                            TrackedInspectableInputCodec.failOn = null
                            events.clear()
                        }
                    }
                }
            }
        }
    }
}
