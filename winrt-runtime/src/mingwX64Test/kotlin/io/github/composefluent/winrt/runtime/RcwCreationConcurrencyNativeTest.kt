@file:OptIn(kotlin.native.concurrent.ObsoleteWorkersApi::class, kotlin.concurrent.atomics.ExperimentalAtomicApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)
package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertSame
import kotlin.test.assertFalse
import platform.windows.GetTickCount64
import platform.windows.Sleep

class RcwCreationConcurrencyNativeTest {
    // CsWinRT RuntimeWrapperCache allows racing factories, but publishes one live identity.
    @Test
    fun racing_native_factories_publish_one_live_wrapper() = runPublicationRace(false)

    @Test
    fun generated_sealed_native_factories_publish_one_live_wrapper() = runPublicationRace(true)

    @Test
    fun racing_native_alias_factories_publish_one_live_wrapper() = runPublicationRace(false, true)

    @Test
    fun generated_sealed_alias_factories_publish_one_live_wrapper() = runPublicationRace(true, true)

    private fun runPublicationRace(generatedSealed: Boolean, aliases: Boolean = false) {
        ComWrappersSupport.clearRegistriesForTests()
        val entered = AtomicInt(0)
        val candidates = List(2) { AtomicReference<IWinRTObject?>(null) }
        val aliasId = Guid("70c963a8-67b5-431e-a3b2-e6c19a12c467")
        val host = if (aliases) WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList()),
                WinRTInspectableInterfaceDefinition(aliasId, emptyList()),
            ),
            runtimeClassName = "test.NativeRcwRace",
        ) else WinRTInspectableComObject.inspectableBox(null, "test.NativeRcwRace")
        val factory: (IInspectableReference) -> IWinRTObject = { reference ->
            val candidate = object : IWinRTObject { override val nativeObject: ComObjectReference = reference }
            val slot = entered.fetchAndAdd(1)
            candidates[slot].store(candidate)
            val deadline = GetTickCount64() + 10_000uL
            while (entered.load() < 2 && GetTickCount64() < deadline) Sleep(1u)
            check(entered.load() == 2) { "Native factory ran inside the publication lock" }
            if (!generatedSealed) ComWrappersSupport.registerRuntimeClassWrapper(candidate, reference)
            candidate
        }
        ComWrappersSupport.registerRuntimeClassFactory("test.NativeRcwRace", factory)
        val payload = Triple(host, factory, generatedSealed)
        val workers = List(2) { Worker.start() }
        try {
            val futures = workers.mapIndexed { index, worker ->
                val iid = if (aliases && index == 0) aliasId else IID.IInspectable
                worker.execute(TransferMode.SAFE, { payload to iid }) { (payload, iid) ->
                    val (host, factory, generatedSealed) = payload
                    val pointer = host.createReference(iid).use { it.acquireOwnedPointer().asRawAddress() }
                    if (generatedSealed) {
                        ComWrappersSupport.wrapGeneratedSealedRuntimeClass(
                            IInspectableReference(pointer.asRawComPtr(), iid), IWinRTObject::class, factory,
                        )
                    } else {
                        ComWrappersSupport.createRcwForOwnedComObject(pointer) as IWinRTObject
                    }
                }
            }
            assertSame(futures[0].result, futures[1].result)
            candidates.forEach { assertFalse(requireNotNull(it.load()).nativeObject.isDisposed) }
        } finally {
            workers.forEach { it.requestTermination().result }
            candidates.forEach { it.load()?.nativeObject?.close() }
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun invalidated_observation_does_not_remove_a_reentrant_publication() {
        // C++/WinRT's conditional ownership publication retains an intervening
        // winner. Native cache validation may invoke user code before invalidation.
        ComWrappersSupport.clearRegistriesForTests()
        val host = WinRTInspectableComObject.inspectableBox(null, "test.ReentrantInvalidation")
        val observedReference = host.createReference(IID.IInspectable)
        val winnerReference = host.createReference(IID.IInspectable)
        val candidateReference = host.createReference(IID.IInspectable)
        val winner = object : IWinRTObject { override val nativeObject = winnerReference }
        val candidate = object : IWinRTObject { override val nativeObject = candidateReference }
        var replaceDuringValidation = false
        val observed = object : IWinRTObject {
            override val nativeObject: ComObjectReference
                get() {
                    if (replaceDuringValidation) {
                        replaceDuringValidation = false
                        observedReference.close()
                        ComWrappersSupport.registerRuntimeClassWrapper(winner, winnerReference)
                    }
                    return observedReference
                }
        }
        try {
            ComWrappersSupport.registerRuntimeClassWrapper(observed, observedReference)
            replaceDuringValidation = true
            ComWrappersSupport.registerRuntimeClassWrapper(candidate, candidateReference)
            assertSame(winner, ComWrappersSupport.findObject<IWinRTObject>(winnerReference.pointer.asRawAddress()))
            assertFalse(winnerReference.isDisposed)
            assertFalse(candidateReference.isDisposed)
        } finally {
            observedReference.close()
            winnerReference.close()
            candidateReference.close()
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }
}
