package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CollectionCallLifetimeTest {
    private val text = WinRTReferenceValueAdapters.string
    private val numbers = WinRTReferenceValueAdapters.valueType(Int::class, "Int", WinRTTypeSignature.int32())

    private fun withAgileCollection(map: Boolean, view: Boolean = false, block: (() -> IWinRTObject, () -> Int) -> Unit) {
        val layout = if (view) text.collections.hosts.viewLayout else text.collections.hosts.vectorLayout
        val iid = if (map) WinRTCollectionInterfaceIds.map(text.typeSignature, numbers.typeSignature)
            else layout.defaultInterfaceId
        val definitions = if (map) WinRTDictionaryProjection.ccwInterfaceDefinitions(text, numbers)
            else layout.interfaceDefinitions
        val agile = WinRTInspectableInterfaceDefinition(
            IID.IAgileObject, emptyList(), baseKind = WinRTComInterfaceBaseKind.IUnknown,
        )
        WinRTInspectableComObject(
            definitions + agile, defaultInterfaceId = iid,
            managedValue = if (map) mutableMapOf("key" to 1) else mutableListOf<String>(),
        ).use { host ->
            host.createPrimaryReference().use { source ->
                val initial = host.state.currentReferenceCount()
                block({
                    val raw = source.acquireOwnedPointer().asRawAddress()
                    if (map) checkNotNull(WinRTDictionaryProjection.fromAbi(raw, text, numbers))
                    else if (view) checkNotNull(WinRTReadOnlyListProjection.fromAbi(raw, text))
                    else checkNotNull(WinRTListProjection.fromAbi(raw, text))
                }, { host.state.currentReferenceCount() - initial })
                assertEquals(initial, host.state.currentReferenceCount())
            }
        }
    }

    @Test
    fun agile_collection_identity_survives_competing_publication_promotion_and_clear() {
        for (map in listOf(false, true)) withAgileCollection(map) { project, count ->
            val views = arrayOfNulls<IWinRTObject>(4)
            runReferenceContentionWorkers(views.size) { views[it] = project() }
            val winner = checkNotNull(views.first())
            views.forEach { assertSame(winner, it) }
            assertEquals(1, count())
            val reference = winner.nativeObject
            if (winner is WinRTListProjection.FromAbiHelper<*>) {
                @Suppress("UNCHECKED_CAST")
                val list = winner as MutableList<String>
                list.add("one")
                appendLiteralHString(list, "two")
                assertEquals(2, list.size)
                assertEquals("two", list[1])
            }
            assertEquals(useTableOwnedDelegateResults, reference.ownsEmbeddedIdentity(winner))
            reference.close()
            reference.close()
            assertEquals(0, count())

            val promoted = project()
            val owner = promoted.nativeObject.comPtr
            assertFalse(promoted.nativeObject.ownsEmbeddedIdentity(promoted))
            assertSame(promoted, project())
            assertEquals(1, count())
            owner.close()
            promoted.nativeObject.close()
            assertEquals(0, count())

            val detached = project()
            ComWrappersSupport.clearRegistriesForTests()
            assertFalse(detached.nativeObject.ownsEmbeddedIdentity(detached))
            assertEquals(1, count())
            detached.nativeObject.close()
        }
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun vectorOperationsAndCloseKeepTheReferenceLazy() {
        for (view in listOf(false, true)) withAgileCollection(false, view) { project, count ->
            val target = project() as FusedClosedCollectionOwner
            assertSame(target, project())
            val list = target as List<String>
            if (!view) {
                val mutable = list as MutableList<String>
                mutable.add("one")
                appendLiteralHString(mutable, "two")
                mutable.add(1, "insert")
                assertEquals("insert", mutable.set(1, "changed"))
                assertEquals("changed", mutable.removeAt(1))
                assertEquals(2, list.size)
                assertEquals("one", list[0])
                assertEquals(1, list.indexOf("two"))
                assertEquals("one", list.iterator().next())
                mutable.clear()
            }
            assertEquals(0, list.size)
            assertEquals(-1, list.indexOf("missing"))
            assertFalse(list.iterator().hasNext())
            target.close()
            target.close()
            assertEquals(0, count())
            if (useTableOwnedDelegateResults) {
                assertFalse(when (target) {
                    is WinRTListProjection.FromAbiHelper<*> -> target.hasMaterializedNativeObject
                    is WinRTReadOnlyListProjection.FromAbiHelper<*> -> target.hasMaterializedNativeObject
                })
            }
            assertTrue(target.nativeObject.isDisposed)
            assertEquals(0, count())
        }
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun promotionAndCloseRespectAnActiveVectorCall() {
        if (!useTableOwnedDelegateResults) return
        for (view in listOf(false, true)) withAgileCollection(false, view) { project, count ->
            val target = project() as FusedClosedCollectionOwner
            target.withVectorPointer { active ->
                runReferenceContentionWorkers(3) {
                    if (it == 0) target.close() else target.nativeObject
                }
                assertEquals(target.pointerBits, active.value)
                assertEquals(1, count())
                assertTrue(target.nativeObject.isDisposed)
            }
            assertEquals(0, count())
            val live = project() as FusedClosedCollectionOwner
            val values = live as List<String>
            runReferenceContentionWorkers(3) { worker ->
                when (worker) {
                    0 -> assertFalse(live.nativeObject.isDisposed)
                    1 -> {
                        val owned = if (view) WinRTReadOnlyListProjection.fromManaged(values, text)
                            else WinRTListProjection.fromManaged(values as MutableList<String>, text)
                        disposeComAbi(owned)
                    }
                    else -> {
                        val marshaler = if (view) WinRTReadOnlyListProjection.createMarshaler(values, text)
                            else WinRTListProjection.createMarshaler(values as MutableList<String>, text)
                        checkNotNull(marshaler).close()
                    }
                }
            }
            assertSame(live, project())
            assertEquals(0, values.size)
            live.close()
            assertEquals(0, count())
        }
    }

    @Test
    fun exportedVectorReferenceKeepsItsIdentityOwnerAlive() {
        if (!useTableOwnedDelegateResults) return
        for (view in listOf(false, true)) withAgileCollection(false, view) { project, count ->
            val reference = project().nativeObject
            WaitedFinalizerReleases.runAfter { PlatformFinalization.drain() }
            assertEquals(1, count())
            assertTrue(reference.ownsEmbeddedIdentity(project()))
            assertSame(reference, project().nativeObject)
            reference.close()
            assertEquals(0, count())
        }
    }

    private fun abandon(project: () -> IWinRTObject): PlatformManagedWeakReference<IWinRTObject> {
        val target = project()
        if (target is FusedClosedCollectionOwner) assertEquals(useTableOwnedDelegateResults, target.pointerBits != 0L)
        else assertEquals(useTableOwnedDelegateResults, target.nativeObject.ownsEmbeddedIdentity(target))
        return PlatformManagedWeakReference(target)
    }

    @Test
    fun collected_agile_collection_releases_its_single_reference() {
        for (kind in 0..2) withAgileCollection(kind == 1, kind == 2) { project, count ->
            val weak = abandon(project)
            for (attempt in 1..20) {
                WaitedFinalizerReleases.runAfter { PlatformFinalization.drain() }
                if (count() == 0) break
            }
            assertTrue(weak.get() == null)
            assertEquals(0, count())
        }
    }

    @Test
    fun fixed_carrier_calls_keep_the_pointer_alive_during_reentrant_close() {
        // CsWinRT ObjectReference.Lifecycle acquires a disposal-checked lease
        // before calling the ABI and delays native release until it returns.
        val iid = Guid("E2B185D8-CB1E-418F-A6C5-5BD87C3F3713")
        val signatures = listOf(
            ComMethodSignature.of(ComAbiValueKind.Pointer),
            ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
            ComMethodSignature.of(ComAbiValueKind.Int32, ComAbiValueKind.Pointer),
            ComMethodSignature.of(ComAbiValueKind.Int32, ComAbiValueKind.Pointer),
        )
        for (shape in signatures.indices) {
            lateinit var reference: CollectionCallProbe
            var pointer = RawAddress.Null
            var calls = 0
            var countBeforeClose = 0u
            val methods = signatures.mapIndexed { index, signature ->
                WinRTInspectableMethodDefinition(signature) { arguments ->
                    assertEquals(shape, index)
                    when (index) {
                        1 -> assertEquals(RawAddress(0x12345678L), arguments[0])
                        2 -> assertEquals(Int.MIN_VALUE, arguments[0])
                        3 -> assertEquals(UInt.MAX_VALUE, (arguments[0] as Int).toUInt())
                    }
                    calls++
                    countBeforeClose = WinRTInspectableComObject.tryProbeReferenceCount(pointer)!!
                    reference.close()
                    assertEquals(countBeforeClose, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                    PlatformAbi.writeInt32(arguments.last() as RawAddress, 42)
                    KnownHResults.S_OK.value
                }
            }
            WinRTInspectableComObject(
                listOf(WinRTInspectableInterfaceDefinition(iid, methods)), defaultInterfaceId = iid,
            ).use { host ->
                reference = CollectionCallProbe(host.acquireReference(iid), iid)
                pointer = reference.pointer.asRawAddress()
                try {
                    PlatformAbi.allocateBytesOwned(Long.SIZE_BYTES.toLong(), Long.SIZE_BYTES.toLong()).use { output ->
                        assertEquals(KnownHResults.S_OK.value, reference.call(shape, output.pointer))
                        assertEquals(42, PlatformAbi.readInt32(output.pointer))
                        assertEquals(countBeforeClose - 1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                        for (closedShape in signatures.indices) {
                            assertFailsWith<WinRTObjectDisposedException> {
                                reference.call(closedShape, output.pointer)
                            }
                        }
                        assertEquals(1, calls)
                    }
                } finally {
                    reference.close()
                }
            }
        }
    }
}

private class CollectionCallProbe(pointer: RawAddress, iid: Guid) : WinRTCollectionReferenceBase(pointer, iid) {
    fun call(shape: Int, output: RawAddress): Int = when (shape) {
        0 -> invokeSlot(6, output)
        1 -> invokeSlot(7, RawAddress(0x12345678L), output)
        2 -> invokeSlot(8, Int.MIN_VALUE, output)
        3 -> invokeSlot(9, UInt.MAX_VALUE, output)
        else -> error("Unknown test call shape")
    }
}
