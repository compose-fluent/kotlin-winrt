package io.github.composefluent.winrt.runtime

/**
 * One allocation per typed removal. The scope owns the head of the list. Newest entries come
 * first, so a complete disconnect needs no filtering, reversal or temporary collections.
 */
internal class XamlSubscription(
    private val key: Int,
    private var next: XamlSubscription?,
    private val publisher: ManagedWeakTarget<out Any>? = null,
    private val remove: () -> Unit,
) {
    /** Unlink a whole selection before any user code runs. Reentrant additions belong to the new head. */
    inline fun drain(key: Int?, source: Any? = null, publish: (XamlSubscription?) -> Unit): Throwable? {
        var pending: XamlSubscription? = this
        if (key == null) {
            publish(null)
        } else {
            var head: XamlSubscription? = this
            var previous: XamlSubscription? = null
            var tail: XamlSubscription? = null
            var item = head
            pending = null
            while (item != null) {
                val rest = item.next
                val target = item.publisher?.get()
                val expired = item.publisher != null && target == null
                if (expired || item.key == key && target === source) {
                    if (previous == null) head = rest else previous.next = rest
                    item.next = null
                    if (!expired) {
                        if (tail == null) pending = item else tail.next = item
                        tail = item
                    }
                } else previous = item
                item = rest
            }
            publish(head)
        }
        var failure: Throwable? = null
        while (pending != null) {
            val item = pending
            pending = item.next
            item.next = null
            failure = failure.attemptRelease { item.remove() }
        }
        return failure
    }
}
