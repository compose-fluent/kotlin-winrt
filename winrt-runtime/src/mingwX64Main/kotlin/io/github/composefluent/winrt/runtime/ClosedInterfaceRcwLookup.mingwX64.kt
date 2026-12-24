package io.github.composefluent.winrt.runtime

import kotlin.concurrent.Volatile

// A fresh collection is commonly used without another projection of the
// same pointer. The next lookup can be the one that evicts a closed
// wrapper. Keep its weak handle in the table until a repeated hit.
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
    // Like shape, this is checked only under the storage lock.
    var observed: Boolean = false
        private set

    fun matches(key: Long, mapping: ClosedProjectionShape): Boolean =
        pointerKey == key && shape == mapping

    // A table hit can race a promotion of the same entry. Keep that reader.
    fun observe(key: Long, mapping: ClosedProjectionShape) {
        if (!matches(key, mapping)) remember(key, mapping)
        observed = true
    }

    fun remember(key: Long, mapping: ClosedProjectionShape, reference: RcwIdentityReference? = null) {
        observed = reference != null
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
        observed = false
        shape = null
        reader = null
    }
}
