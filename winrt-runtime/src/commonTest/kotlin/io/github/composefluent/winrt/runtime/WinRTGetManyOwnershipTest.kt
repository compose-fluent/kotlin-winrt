package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class WinRTGetManyOwnershipTest {
    @Test
    fun projected_vectors_and_views_cross_batch_boundaries() {
        fun <T> exercise(adapter: WinRTReferenceValueAdapter<T>, element: (Int) -> T) {
            for (size in listOf(0, 1, 3, 32, 33, 64, 65, 100)) {
                val source = MutableList(size, element)
                fun verify(iterator: Iterator<T>) {
                    for (expected in source) {
                        assertEquals(true, iterator.hasNext())
                        assertEquals(true, iterator.hasNext()) // A second probe must not advance or refill.
                        assertEquals(expected, iterator.next())
                    }
                    assertEquals(false, iterator.hasNext())
                    assertFailsWith<NoSuchElementException> { iterator.next() }
                }
                val view = WinRTReadOnlyListProjection.fromManaged(source, adapter)
                checkNotNull(WinRTReadOnlyListProjection.fromAbi(view, adapter)).use { verify(it.iterator()) }
                val raw = WinRTListProjection.fromManaged(source, adapter)
                checkNotNull(WinRTListProjection.fromAbi(raw, adapter)).use { vector ->
                    verify(vector.iterator())
                    if (size > 1) {
                        val cursor = vector.iterator()
                        cursor.next()
                        val second = source[1]
                        cursor.remove()
                        assertFailsWith<IllegalStateException> { cursor.remove() }
                        assertEquals(second, cursor.next())
                    }
                }
            }
        }
        exercise(WinRTReferenceValueAdapters.string) { "item-$it" }
        exercise(WinRTReferenceValueAdapters.valueType(Int::class, "Int", WinRTTypeSignature.Int32Type)) { it - 50 }
        exercise(WinRTReferenceValueAdapters.object_) { Any() }
    }

    @Test
    fun short_batches_and_failed_projection_release_all_string_slots() {
        val iid = Guid("b09575b8-3ce0-4390-88ad-127bac86f671")
        var live = 0
        var fail = false
        val strings = object : WinRTReferenceValueAdapter<String>("String", WinRTTypeSignature.string(),
            { error("unexpected projector") }, { error("unexpected marshaler") }) {
            override fun projectAbi(pointer: RawAddress): String {
                val text = NativeStringMarshaller.fromAbi(pointer)
                if (fail && text == "1") error("projection failed")
                return text
            }

            override fun disposeAbi(pointer: RawAddress) {
                if (pointer.value != 0L) live--
                NativeStringMarshaller.disposeAbi(pointer)
            }
        }
        val calls = mutableListOf<Int>()
        val methods = List(3) {
            WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { error("unexpected GetAt or Size") }
        } + WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Int32_Int32_Ptr_Ptr) { args ->
            val start = args[0] as Int
            calls += start
            check(args[1] == 32)
            val count = minOf(3, 7 - start)
            repeat(count) { index ->
                PlatformAbi.writePointerAt(args[2] as RawAddress, index, createOwnedHString((start + index).toString()))
                live++
            }
            PlatformAbi.writeInt32(args[3] as RawAddress, count)
            0
        }
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, methods)), defaultInterfaceId = iid).use { host ->
            val view = WinRTReadOnlyListProjection.fromAbi(host.acquireReference(iid), strings, iid)
            checkNotNull(view).use {
                for (item in it) { assertEquals("0", item); break }
                assertEquals(0, live)
                fail = true
                assertFailsWith<IllegalStateException> { it.iterator().next() }
                assertEquals(0, live)
                fail = false
                calls.clear()
                assertEquals(List(7) { index -> index.toString() }, it.iterator().asSequence().toList())
                assertEquals(listOf(0, 3, 6, 7), calls)
                assertEquals(0, live)
            }
        }
    }

    @Test
    fun break_and_failure_release_the_complete_interface_batch() {
        WinRTInspectableComObject.inspectableBox(Any()).use { item ->
            val baseline = item.currentReferenceCount()
            var projected = 0
            var fail = false
            val adapter = object : WinRTReferenceValueAdapter<Int>(
                "Object", WinRTTypeSignature.object_(), { error("unexpected projector") }, { error("unexpected marshaler") },
            ) {
                override fun detachOutputAbi(value: Int) = item.acquireReference(IID.IInspectable)
                override fun projectAbi(pointer: RawAddress): Int {
                    if (fail && projected == 3) error("projection failed")
                    return projected++
                }
            }
            val raw = WinRTListProjection.fromManaged(MutableList(100) { it }, adapter)
            checkNotNull(WinRTListProjection.fromAbi(raw, adapter)).use { vector ->
                for (value in vector) { assertEquals(0, value); break }
                assertEquals(32, projected)
                assertEquals(baseline, item.currentReferenceCount())
                fail = true
                projected = 0
                assertFailsWith<IllegalStateException> { vector.iterator().next() }
                assertEquals(baseline, item.currentReferenceCount())
            }
        }
    }

    @Test
    fun vector_and_iterator_keep_one_owner_per_alias_across_failed_and_retried_batches() {
        val iteratorId = Guid("7ab6a5fc-d3ba-4e22-b674-2ca47b0ce841")
        val vectorId = Guid("06a8358c-41cf-47f7-abab-b87bd213f124")
        val calls = mutableListOf<Pair<Int?, Int>>()
        WinRTInspectableComObject.inspectableBox(Any()).use { item ->
            val baseline = item.currentReferenceCount()
            var fail = false
            fun read(start: Int?, capacity: Int, items: RawAddress, count: RawAddress): Int {
                calls += start to capacity
                PlatformAbi.writePointerAt(items, 0, item.acquireReference(IID.IInspectable))
                // On failure even a partially written count cannot describe the owned slots.
                val last = if (fail) capacity - 1 else 2
                PlatformAbi.writePointerAt(items, last, item.acquireReference(IID.IInspectable))
                PlatformAbi.writeInt32(count, if (fail) 1 else 3)
                return if (fail) KnownHResults.E_FAIL.value else KnownHResults.S_OK.value
            }
            fun placeholders(n: Int) = List(n) {
                WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { error("wrong GetMany slot") }
            }
            val iteratorMethods = placeholders(3) +
                WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Int32_Ptr_Ptr) { args ->
                    read(null, args[0] as Int, args[1] as RawAddress, args[2] as RawAddress)
                }
            val vectorMethods = placeholders(10) +
                WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Int32_Int32_Ptr_Ptr) { args ->
                    read(args[0] as Int, args[1] as Int, args[2] as RawAddress, args[3] as RawAddress)
                }
            WinRTInspectableComObject(
                listOf(
                    WinRTInspectableInterfaceDefinition(iteratorId, iteratorMethods),
                    WinRTInspectableInterfaceDefinition(vectorId, vectorMethods),
                ),
                defaultInterfaceId = iteratorId,
            ).use { host ->
                WinRTIteratorReference(host.acquireReference(iteratorId), iteratorId).use { iterator ->
                    WinRTVectorReference(host.acquireReference(vectorId), vectorId).use { vector ->
                        assertFailsWith<IllegalArgumentException> { iterator.getMany(-1) }
                        assertFailsWith<IllegalArgumentException> { vector.getMany(0u, -1) }
                        // Exercise the 1 KiB scratch limit and the first heap-backed batch on x64.
                        for (capacity in listOf(128, 129)) {
                            val kept = vector.getMany(7u, capacity)
                            try {
                                assertEquals(3, kept.size)
                                assertNull(kept[1])
                                assertEquals(baseline + 2, item.currentReferenceCount())
                                fail = true
                                val error = assertFailsWith<WinRTRuntimeException> { iterator.getMany(capacity) }
                                assertEquals(KnownHResults.E_FAIL, error.hResult)
                                assertEquals(baseline + 2, item.currentReferenceCount())
                                fail = false
                                val retry = iterator.getMany(capacity)
                                try {
                                    assertEquals(3, retry.size)
                                    assertNotNull(retry[0])
                                    assertNull(retry[1])
                                    assertNotNull(retry[2])
                                    assertEquals(baseline + 4, item.currentReferenceCount())
                                } finally {
                                    retry.forEach { it?.close() }
                                }
                                assertEquals(baseline + 2, item.currentReferenceCount())
                            } finally {
                                kept.forEach { it?.close() }
                            }
                            assertEquals(baseline, item.currentReferenceCount())
                            assertEquals(listOf(7 to capacity, null to capacity, null to capacity), calls)
                            calls.clear()
                        }
                    }
                }
            }
        }
    }
}
