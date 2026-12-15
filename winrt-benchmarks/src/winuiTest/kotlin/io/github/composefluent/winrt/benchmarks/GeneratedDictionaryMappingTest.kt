package io.github.composefluent.winrt.benchmarks

import benchmarkcomponent.WrappedClass
import io.github.composefluent.winrt.runtime.IUnknownReference
import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.WinRTDictionaryProjection
import io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic
import io.github.composefluent.winrt.runtime.WinRTReferenceValueAdapter
import io.github.composefluent.winrt.runtime.WinRTReferenceValueAdapters
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class GeneratedDictionaryMappingTest {
    @Test
    fun separate_generated_mapping_owners_share_the_same_dictionary_view() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            val strings = WinRTReferenceValueAdapters.string
            val first = WinRTReferenceValueAdapters.nullableReference(
                WinRTReferenceValueAdapters.generatedRuntimeClass(WrappedClass::class, WrappedClass.Metadata.TYPE_HANDLE) {
                    WrappedClass.Metadata.wrap(it)
                }
            )
            val second = WinRTReferenceValueAdapters.nullableReference(
                WinRTReferenceValueAdapters.generatedRuntimeClass(WrappedClass::class, WrappedClass.Metadata.TYPE_HANDLE) {
                    WrappedClass.Metadata.wrap(it)
                }
            )
            val pointer = WinRTDictionaryProjection.fromManaged(mutableMapOf<String, WrappedClass?>(), strings, first)
            IUnknownReference(pointer.asRawComPtr()).use { owner ->
                fun project(mapping: WinRTReferenceValueAdapter<WrappedClass?>) = checkNotNull(
                    WinRTDictionaryProjection.fromAbi(owner.acquireOwnedPointer().asRawAddress(), strings, mapping)
                )
                val a = project(first)
                try {
                    val b = project(second)
                    try {
                        assertSame(a, b)
                        assertEquals(0, a.size)
                    } finally {
                        if (a !== b) b.close()
                    }
                } finally {
                    a.close()
                }
            }
        }
    }
}
