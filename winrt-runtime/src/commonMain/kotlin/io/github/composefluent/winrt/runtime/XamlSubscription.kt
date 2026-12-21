@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.runtime

/**
 * One allocation per typed removal. The scope owns the head of the list. Newest entries come
 * first, so a complete disconnect needs no filtering, reversal or temporary collections.
 */
internal class XamlSubscription(
    private val key: Int,
    private var next: XamlSubscription?,
    private val publisher: ManagedWeakTarget<out Any>? = null,
    private val receiver: WinUIXamlEventTarget? = null,
    var remove: (() -> Unit)? = null,
) {
    /** An add that throws has no token. It can have reentered and pushed other slots. */
    fun unlink(failed: XamlSubscription): XamlSubscription? {
        if (this === failed) return next
        var item: XamlSubscription? = this
        while (item != null && item.next !== failed) item = item.next
        item?.next = failed.next
        return this
    }

    fun detachReceivers() {
        var item: XamlSubscription? = this
        while (item != null) {
            item.receiver?.detach()
            item = item.next
        }
    }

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
                    item.receiver?.detach()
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
            failure = failure.attemptRelease { item.remove?.invoke() }
        }
        return failure
    }
}
