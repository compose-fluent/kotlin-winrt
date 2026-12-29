package io.github.composefluent.winrt.consumer

import io.github.composefluent.winrt.consumer.producer.createFilter
import io.github.composefluent.winrt.consumer.producer.createLocalUri
import io.github.composefluent.winrt.consumer.reader.checkSource
import io.github.composefluent.winrt.consumer.reader.checkVector
import io.github.composefluent.winrt.runtime.RawComPtr
import io.github.composefluent.winrt.runtime.RuntimeScope

internal fun call(index: Int, takeOwnership: ((RawComPtr, Long) -> Unit)? = null) {
    RuntimeScope.initializeMultithreaded().use {
        when (index) {
            0 -> {
                val filter = createFilter()
                filter.nativeObject.use { filter.use(::checkVector) }
            }
            1 -> {
                val uri = createLocalUri()
                uri.nativeObject.use { checkSource(uri, takeOwnership) }
            }
            else -> error("Unknown call $index")
        }
    }
}
