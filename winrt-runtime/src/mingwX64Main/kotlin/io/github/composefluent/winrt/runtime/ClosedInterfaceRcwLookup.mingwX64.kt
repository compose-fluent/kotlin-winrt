package io.github.composefluent.winrt.runtime

import kotlin.concurrent.Volatile

// A fresh collection is commonly used without another projection of the
// same pointer. The next lookup can be the one that evicts a closed
// wrapper. Keep its weak handle in the table until a repeated hit.
internal class ClosedInterfaceRcwLookup {
    // Publish the same reader the slot retires. A hot hit needs one immutable
    // key and mapping together with the slot's single weak target.
    class Reader(key: Long, value: IWinRTObject, val shape: ClosedProjectionShape) : RcwIdentityReference(key, value)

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

    fun remember(key: Long, mapping: ClosedProjectionShape, reference: Reader? = null) {
        observed = reference != null
        if (reader !== reference) reader = reference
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
