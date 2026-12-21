@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.runtime

/**
 * The scope owns one node per typed removal. Store the arguments on that node instead
 * of allocating a second, bound removal closure. Only the revocable receiver can be
 * shared with the native callback. It must never reference this list.
 */
internal sealed class XamlSubscription(
    private val key: Int,
    private var next: XamlSubscription?,
) {
    protected open val receiver: WinUIXamlEventTarget? get() = null
    protected open val publisher: ManagedWeakTarget<out Any>? get() = null
    protected abstract fun remove()

    class Event<Source : Any, Registration>(
        key: Int,
        next: XamlSubscription?,
        source: Source,
        template: Boolean = false,
        override val receiver: WinUIXamlEventTarget? = null,
    ) : XamlSubscription(key, next) {
        override val publisher = if (template) ManagedWeakTarget.of(source) else null
        private val strongSource = if (template) null else source
        private var registration: Registration? = null
        private var remover: ((Source, Registration) -> Unit)? = null

        fun attach(token: Registration, remove: (Source, Registration) -> Unit) {
            registration = token
            remover = remove
        }

        override fun remove() {
            // A synchronous disconnect can retire the reserved node during add.
            // The presence of the remover distinguishes this from a valid null token.
            val release = remover ?: return
            val source = strongSource ?: publisher?.get() ?: return
            @Suppress("UNCHECKED_CAST")
            release(source, registration as Registration)
        }
    }

    class Property<Source : Any, Key : Any>(
        phase: Int,
        next: XamlSubscription?,
        private val source: Source,
        private val property: Key,
        private val token: Long,
        private val remover: (Source, Key, Long) -> Unit,
    ) : XamlSubscription(phase, next) {
        override fun remove() = remover(source, property, token)
    }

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
            failure = failure.attemptRelease { item.remove() }
        }
        return failure
    }
}
