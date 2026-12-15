package io.github.composefluent.winrt.benchmarks

import io.github.composefluent.winrt.runtime.IUnknownReference
import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.WinRTDictionaryProjection
import io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic
import io.github.composefluent.winrt.runtime.WinRTReferenceValueAdapter
import io.github.composefluent.winrt.runtime.WinRTReferenceValueAdapters
import io.github.composefluent.winrt.runtime.WinRTTypeSignature
import kotlin.test.Test
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import windows.foundation.IWwwFormUrlDecoderEntry

class GeneratedInterfaceDictionaryMappingTest {
    @Test
    fun canonical_interface_mappings_share_views_and_independent_callbacks_keep_their_own_views() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            val type = IWwwFormUrlDecoderEntry.Metadata.TYPE_HANDLE
            val signature = WinRTTypeSignature.guid(IWwwFormUrlDecoderEntry.Metadata.IID)
            val text = WinRTReferenceValueAdapters.string
            fun canonical() = WinRTReferenceValueAdapters.generatedInterface(
                IWwwFormUrlDecoderEntry::class, type.projectedTypeName, signature, type,
            ) { IWwwFormUrlDecoderEntry.Metadata.wrap(it) }
            val sharedWrap: (IUnknownReference) -> IWwwFormUrlDecoderEntry = IWwwFormUrlDecoderEntry.Metadata::wrap
            fun legacyMapping() = WinRTReferenceValueAdapters.generatedInterface(type.projectedTypeName, signature, type, sharedWrap)
            val first = canonical()
            val custom = WinRTReferenceValueAdapters.generatedInterface(type.projectedTypeName, signature, type) {
                IWwwFormUrlDecoderEntry.Metadata.wrap(it)
            }
            val pointer = WinRTDictionaryProjection.fromManaged(mutableMapOf<String, IWwwFormUrlDecoderEntry>(), text, first)
            IUnknownReference(pointer.asRawComPtr()).use { owner ->
                fun project(mapping: WinRTReferenceValueAdapter<IWwwFormUrlDecoderEntry>) = checkNotNull(
                    WinRTDictionaryProjection.fromAbi(owner.acquireOwnedPointer().asRawAddress(), text, mapping)
                )
                val view = project(first)
                try {
                    val other = project(canonical())
                    try { assertSame(view, other) } finally { if (other !== view) other.close() }
                    project(custom).use { independent -> assertNotSame<Any>(view, independent) }
                    val legacy = project(legacyMapping())
                    try {
                        val repeated = project(legacyMapping())
                        try {
                            assertSame(legacy, repeated)
                            assertNotSame<Any>(view, repeated)
                        } finally {
                            if (repeated !== legacy) repeated.close()
                        }
                    } finally {
                        legacy.close()
                    }
                } finally {
                    view.close()
                }
            }
        }
    }
}
