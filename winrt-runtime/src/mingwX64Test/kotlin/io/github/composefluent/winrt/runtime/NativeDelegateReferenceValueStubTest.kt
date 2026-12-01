@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.CFunction
import kotlinx.cinterop.COpaque
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.invoke
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toCPointer
import kotlin.test.Test
import kotlin.test.assertEquals

class NativeDelegateReferenceValueStubTest {
    @Test
    fun value_returns_the_prepared_primary_interface_with_one_new_reference() {
        // CsWinRT write_reference_impl transfers one delegate reference. The native
        // entry shares QI's increment semantics for both pinned and borrowed roots.
        withReferenceValueRecord { instance, counter, result, primary ->
            for (count in listOf(2L, managedComBorrowReadyReferenceFlag or 1L)) {
                PlatformAbi.writeInt64(counter, count)
                PlatformAbi.writePointer(result, RawAddress.Null)
                assertEquals(KnownHResults.S_OK, HResult(invokeReferenceValueStub(instance, result)))
                assertEquals(primary, PlatformAbi.readPointer(result))
                assertEquals(count + 1L, PlatformAbi.readInt64(counter))
            }
        }
    }

    @Test
    fun value_preserves_arguments_and_count_when_reference_acquisition_needs_fallback() {
        withReferenceValueRecord { instance, counter, result, _ ->
            for (count in listOf(
                0L, 1L, managedComRootTransitionCount, Int.MAX_VALUE.toLong(),
                managedComBorrowReadyReferenceFlag,
                managedComBorrowReadyReferenceFlag or Int.MAX_VALUE.toLong(),
            )) {
                PlatformAbi.writeInt64(counter, count)
                PlatformAbi.writePointer(result, RawAddress.Null)
                assertEquals(referenceValueFallbackResult, invokeReferenceValueStub(instance, result))
                assertEquals(instance, PlatformAbi.readPointer(result))
                assertEquals(count, PlatformAbi.readInt64(counter))
            }
        }
    }

    @Test
    fun value_null_arguments_and_missing_storage_reach_the_original_fallback() {
        withReferenceValueRecord { instance, counter, result, _ ->
            PlatformAbi.writeInt64(counter, 2L)
            assertEquals(referenceValueFallbackResult, invokeReferenceValueStub(RawAddress.Null, result))
            assertEquals(RawAddress.Null, PlatformAbi.readPointer(result))
            assertEquals(referenceValueFallbackResult, invokeReferenceValueStub(instance, RawAddress.Null))
            PlatformAbi.writePointerAt(instance, managedComReferenceCounterSlot, RawAddress.Null)
            assertEquals(referenceValueFallbackResult, invokeReferenceValueStub(instance, result))
            assertEquals(instance, PlatformAbi.readPointer(result))
            PlatformAbi.writePointerAt(instance, managedComReferenceCounterSlot, counter)
            PlatformAbi.writePointerAt(instance, managedComQueryInterfaceTableSlot, RawAddress.Null)
            assertEquals(referenceValueFallbackResult, invokeReferenceValueStub(instance, result))
            assertEquals(instance, PlatformAbi.readPointer(result))
            assertEquals(2L, PlatformAbi.readInt64(counter))
        }
    }
}

private inline fun withReferenceValueRecord(block: (RawAddress, RawAddress, RawAddress, RawAddress) -> Unit) {
    PlatformAbi.confinedScope().use { scope ->
        val instance = PlatformAbi.allocateBytes(scope, managedComInterfaceObjectSizeBytes * 4)
        val counter = PlatformAbi.allocateBytes(scope, Long.SIZE_BYTES.toLong())
        val result = PlatformAbi.allocatePointerSlot(scope)
        val table = PlatformAbi.allocatePointerArray(scope, managedComQueryInterfaceTableHeaderWordCount)
        val entries = PlatformAbi.allocatePointerArray(scope, managedComQueryInterfaceTableEntryWordCount)
        val primaryOffset = managedComInterfaceObjectSizeBytes * 3
        PlatformAbi.writePointerAt(instance, managedComReferenceCounterSlot, counter)
        PlatformAbi.writePointerAt(instance, managedComQueryInterfaceTableSlot, table)
        PlatformAbi.writeInt64(table, 1L)
        PlatformAbi.writePointerAt(table, managedComQueryInterfaceTableEntriesWord, entries)
        PlatformAbi.writePointerAt(table, managedComQueryInterfaceTableObjectBaseWord, instance)
        PlatformAbi.writePointerAt(table, managedComQueryInterfaceTableForwardTargetWord, RawAddress.Null)
        PlatformAbi.writeInt64(RawAddress(entries.value + Long.SIZE_BYTES * 2), primaryOffset)
        block(instance, counter, result, RawAddress(instance.value + primaryOffset))
    }
}

private val referenceValueTestEntry by lazy {
    allocateWin64ExecutableCode(
        code = buildManagedComDelegateReferenceValueStub(staticCFunction(::referenceValueFallback).rawValue.toLong()),
        description = "the delegate Value test entry",
    )
}

private fun invokeReferenceValueStub(instance: RawAddress, result: RawAddress): Int {
    val callback = checkNotNull(referenceValueTestEntry.value.toCPointer<COpaque>())
        .reinterpret<CFunction<(COpaquePointer?, COpaquePointer?) -> Int>>()
    return callback.invoke(instance.value.toCPointer<COpaque>(), result.value.toCPointer<COpaque>())
}

private const val referenceValueFallbackResult = 0x1234

private fun referenceValueFallback(instance: COpaquePointer?, result: COpaquePointer?): Int {
    if (result != null) PlatformAbi.writePointer(result.asRawAddress(), instance.asRawAddress())
    return referenceValueFallbackResult
}
