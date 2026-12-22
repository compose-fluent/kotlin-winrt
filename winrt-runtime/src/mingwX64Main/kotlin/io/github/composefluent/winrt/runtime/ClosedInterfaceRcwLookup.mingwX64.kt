package io.github.composefluent.winrt.runtime

import kotlin.concurrent.Volatile

// A fresh collection is commonly used without another projection of the
// same pointer. Publish its key immediately, but only promote the table's
// external weak handle to a lock-free reader on a subsequent hit.
internal class ClosedInterfaceRcwLookup {
    class Reader(val shape: ClosedProjectionShape, val reference: RcwIdentityReference)

    @Volatile
    var pointerKey: Long = 0L
        private set
    @Volatile
    var reader: Reader? = null
        private set

    // Only storage-lock holders may consult the pending shape. An unlocked
    // pointer comparison is a negative hint, never proof of a matching key.
    private var shape: ClosedProjectionShape? = null

    fun matches(key: Long, mapping: ClosedProjectionShape): Boolean =
        pointerKey == key && shape == mapping

    fun remember(key: Long, mapping: ClosedProjectionShape, reference: RcwIdentityReference? = null) {
        if (reference != null) {
            if (reader?.reference === reference) return
            reader = Reader(mapping, reference)
        } else if (reader != null) {
            reader = null
        }
        if (shape !== mapping) shape = mapping
        pointerKey = key
    }

    fun clear() {
        pointerKey = 0L
        shape = null
        reader = null
    }
}
