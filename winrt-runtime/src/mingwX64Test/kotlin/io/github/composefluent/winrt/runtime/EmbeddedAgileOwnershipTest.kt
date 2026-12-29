@file:OptIn(
    io.github.composefluent.winrt.runtime.InternalWinRTApi::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.runtime.NativeRuntimeApi::class,
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
)
@file:Suppress("DEPRECATION")

package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicInt
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private val embeddedType = WinRTTypeHandle("Test.EmbeddedAgile", Guid("751bb628-4319-4350-b783-0ce12d8217de"))
private val embeddedAlias = Guid("14df0a32-ce91-4884-b895-7a481f8b1fb5")
private val agile = WinRTObjectReferenceMarshalingType.Agile
private class EmbeddedWrapper(reference: InspectableReference) :
    WinRTObjectBase<InspectableReference>(reference, embeddedType)

private class FusedWrapper(bits: Long) :
    WinRTObjectBase<IInspectableReference>(null, embeddedType, bits, true, null) {
    init { ComWrappersSupport.registerFusedRuntimeClassWrapper(this) }
}

private fun embeddedHost() = WinRTInspectableComObject(
    listOf(
        WinRTInspectableInterfaceDefinition(embeddedType.interfaceId, emptyList()),
        WinRTInspectableInterfaceDefinition(embeddedAlias, emptyList()),
        WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), WinRTComInterfaceBaseKind.IUnknown),
    ),
    defaultInterfaceId = embeddedType.interfaceId,
    runtimeClassName = embeddedType.projectedTypeName,
)

private fun WinRTInspectableComObject.owned(iid: Guid = embeddedType.interfaceId) =
    checkNotNull(tryCreateDetachedReference(iid))

private fun WinRTInspectableComObject.wrap() = ComWrappersSupport.wrapOwnedSealedRuntimeClass(
    owned(), embeddedType, agile, EmbeddedWrapper::class, ::EmbeddedWrapper,
)

// Same delegating constructor and factory boundary as the generated sealed projection.
@WinRTMetadataType("Test.PublishingFixture", WinRTMetadataType.Kind.RuntimeClass)
private class PublishingFixture private constructor(reference: IInspectableReference, __winrtRegisterIdentity: Boolean) :
    WinRTObjectBase<IInspectableReference>(reference, embeddedType), WinRTNativeProjectionInput {
    init {
        if (__winrtRegisterIdentity) ComWrappersSupport.registerRuntimeClassWrapper(this, nativeObject)
    }

    constructor(pointer: Long) : this(ActivationFactory.create(pointer), Unit)

    private constructor(reference: IInspectableReference, __winrtWrapper: Unit) :
        this(castOwnedInspectableReference(reference, embeddedType.interfaceId), true)

    object ActivationFactory {
        fun create(pointer: Long) = winRTAdoptInspectableFactoryResult(pointer, 0, embeddedType.interfaceId, agile)
    }
}

class EmbeddedAgileOwnershipTest {
    private val saved = GC.autotune

    @BeforeTest
    fun enable() { GC.autotune = true }

    @AfterTest
    fun restore() {
        GC.autotune = saved
        ComWrappersSupport.clearRuntimeCache()
    }

    // Leave the allocating stack frame before collecting, including in debug builds.
    private fun drop(mode: Int, releases: AtomicInt) {
        embeddedHost().use { host ->
            host.addCleanupAction { releases.fetchAndAdd(1); Unit }
            if (mode == 3) {
                val value = FusedWrapper(host.owned().value)
                value.withLeasedObjectPointer {
                    assertSame(value, ComWrappersSupport.findObject(it.asRawAddress(), IWinRTObject::class))
                }
                assertFalse(value.hasMaterializedNativeObject)
                return
            }
            val target = when (mode) {
                0 -> host.wrap()
                1 -> ComWrappersSupport.createRcwForOwnedComObject(host.owned()) as IWinRTObject
                else -> {
                    val ref = InspectableReference(host.owned().asRawComPtr(), embeddedType.interfaceId, agile, unpublished = true)
                    EmbeddedWrapper(ref).also { ComWrappersSupport.registerRuntimeClassWrapper(it, ref) }
                }
            }
            assertTrue(target.nativeObject.ownsEmbeddedIdentity(target))
            repeat(8) { assertSame(target, ComWrappersSupport.findObject(target.nativeObject.pointer.asRawAddress(), IWinRTObject::class)) }
            winRTKeepAlive(target)
        }
    }

    @Test
    fun sweptReadersReleaseEachFinalReference() {
        val releases = AtomicInt(0)
        repeat(4) { drop(it, releases) }
        collect()
        assertEquals(4, releases.load())
    }

    @Test
    fun constructorPublishesButDirectFactoryCallsRemainPersistent() = embeddedHost().use { host ->
        val base = host.currentReferenceCount()
        val wrapper = PublishingFixture(host.owned().value)
        wrapper.nativeObject.use { assertTrue(it.ownsEmbeddedIdentity(wrapper)) }
        PublishingFixture.ActivationFactory.create(host.owned().value).use {
            assertFalse(it.isUnpublishedEmbeddedAgile)
        }
        assertEquals(base, host.currentReferenceCount())
    }

    @Test
    fun typedInterfacesSurviveReplacement() = embeddedHost().use { host ->
        val base = host.currentReferenceCount()
        host.createPrimaryReference().use { source ->
            val raw = source.pointer.asRawAddress()
            val typed = ComWrappersSupport.createRcwForComObject(raw, embeddedType) as IWinRTObject
            assertTrue(typed.nativeObject is IUnknownReference)
            assertTrue(typed.nativeObject.ownsEmbeddedIdentity(typed))
            val replacement = host.wrap()
            assertFalse(typed.nativeObject.ownsEmbeddedIdentity(typed))
            assertSame(replacement, host.wrap())
            assertFalse(typed.nativeObject.isDisposed)
            typed.nativeObject.close()
            replacement.nativeObject.close()
        }
        assertEquals(base, host.currentReferenceCount())
    }

    private fun extract(host: WinRTInspectableComObject) = host.wrap().let { it.nativeObject to WeakReference(it) }

    private fun retainOnlyReference(host: WinRTInspectableComObject) {
        val (reference, weak) = extract(host)
        collect()
        assertFalse(reference.isDisposed)
        assertSame(assertNotNull(weak.get()), host.wrap())
        winRTKeepAlive(reference)
    }

    @Test
    fun nativeObjectRootsTheExactWrapper() = embeddedHost().use { host ->
        val base = host.currentReferenceCount()
        retainOnlyReference(host)
        collect()
        assertEquals(base, host.currentReferenceCount())
    }

    @Test
    fun closeDefersReleaseToLastLeaseAndRetiresReader() = embeddedHost().use { host ->
        val base = host.currentReferenceCount()
        val wrapper = host.wrap()
        val ref = wrapper.nativeObject
        val raw = ref.pointer.asRawAddress()
        repeat(8) { assertSame(wrapper, host.wrap()) }
        ref.beginEmbeddedCall()
        ref.close()
        assertEquals(base + 1, host.currentReferenceCount())
        ref.endEmbeddedCall()
        assertNull(ComWrappersSupport.findObject(raw, EmbeddedWrapper::class))
        assertTrue(ref.comPtr.isDisposed)
        ref.close()
        ComWrappersSupport.clearRuntimeCache()
        collect()
        assertEquals(base, host.currentReferenceCount())
    }

    @Test
    fun promotionAndEvictionTransferOwnershipOnlyOnce() = embeddedHost().use { host ->
        val base = host.currentReferenceCount()
        repeat(3) { mode ->
            val wrapper = host.wrap()
            val ref = wrapper.nativeObject
            assertTrue(ref.ownsEmbeddedIdentity(wrapper))
            when (mode) {
                0 -> assertFalse(ref.comPtr.isDisposed)
                1 -> ref.tryInitializeReferenceTracker()
                else -> ComWrappersSupport.clearRuntimeCache()
            }
            assertFalse(ref.ownsEmbeddedIdentity(wrapper))
            ComWrappersSupport.clearRuntimeCache()
            collect()
            assertEquals(base + 1, host.currentReferenceCount())
            ref.close()
            ref.close()
            assertEquals(base, host.currentReferenceCount())
        }
    }

    private fun dropFallback(host: WinRTInspectableComObject, alias: Boolean) {
        val target = if (alias) {
            val pointer = host.owned(embeddedAlias)
            val ref = InspectableReference(pointer.asRawComPtr(), embeddedAlias, agile, unpublished = true)
            EmbeddedWrapper(ref).also {
                ComWrappersSupport.registerRuntimeClassWrapper(it, ref)
                assertEquals(pointer, ref.pointer.asRawAddress())
            }
        } else host.wrap()
        assertFalse(target.nativeObject.isUnpublishedEmbeddedAgile)
        assertFalse(target.nativeObject.ownsEmbeddedIdentity(target))
        winRTKeepAlive(target)
    }

    @Test
    fun aliasesAndFixedHeapUsePersistentCleaners() = embeddedHost().use { host ->
        val base = host.currentReferenceCount()
        dropFallback(host, alias = true)
        collect()
        assertEquals(base, host.currentReferenceCount())
        GC.autotune = false
        dropFallback(host, alias = false)
        collect()
        assertEquals(base, host.currentReferenceCount())
    }

    @Test
    fun concurrentPublicationPromotionClearAndClose() = embeddedHost().use { host ->
        val workers = List(3) { Worker.start() }
        val base = host.currentReferenceCount()
        try {
            repeat(100) {
                val readers = workers.map { it.execute(TransferMode.SAFE, { host }) { it.wrap() } }
                val wrapper = host.wrap()
                readers.forEach { assertSame(wrapper, it.result) }
                val ref = wrapper.nativeObject
                val promote = workers[0].execute(TransferMode.SAFE, { ref }) { it.comPtr }
                val clear = workers[1].execute(TransferMode.SAFE, { Unit }) { ComWrappersSupport.clearRuntimeCache() }
                val close = workers[2].execute(TransferMode.SAFE, { ref }) { it.close() }
                ref.close()
                val owner = promote.result
                clear.result
                close.result
                assertTrue(owner.isDisposed)
                assertTrue(ref.isDisposed)
                assertEquals(base, host.currentReferenceCount())
            }
        } finally {
            workers.forEach { it.requestTermination().result }
        }
    }

    private fun collect() = repeat(8) { GC.collect() }
}
