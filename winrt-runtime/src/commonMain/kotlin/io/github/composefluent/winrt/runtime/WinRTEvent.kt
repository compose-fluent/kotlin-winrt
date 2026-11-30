package io.github.composefluent.winrt.runtime

import windows.foundation.EventRegistrationToken

open class WinRTEvent<T : Any> private constructor(
    private val subscribe: ((T) -> EventRegistrationToken)?,
    private val unsubscribe: ((EventRegistrationToken) -> Unit)?,
    private val unsubscribeHandler: ((T) -> Unit)?,
    @Suppress("UNUSED_PARAMETER") directSource: Unit,
) {
    constructor(
        subscribe: (T) -> EventRegistrationToken,
        unsubscribe: (EventRegistrationToken) -> Unit,
        unsubscribeHandler: ((T) -> Unit)? = null,
    ) : this(subscribe, unsubscribe, unsubscribeHandler, Unit)

    internal open fun subscribeHandler(handler: T): EventRegistrationToken = checkNotNull(subscribe)(handler)

    internal open fun unsubscribeRegistration(token: EventRegistrationToken, handler: T?) {
        if (handler != null && unsubscribeHandler != null) {
            unsubscribeHandler.invoke(handler)
        } else {
            checkNotNull(unsubscribe)(token)
        }
    }

    // CsWinRT 3 EventSourceState<T> stores its target delegate and token directly.
    // Keep the first two tokens with their handlers. Larger sets use both
    // indexes for lookup by token and removal of the last matching handler.
    private var registrations: Registrations<T>? = null

    constructor(eventSource: EventSource<T>) : this(EventSourceSubscription(eventSource))

    private constructor(subscription: EventSourceSubscription<T>) : this(
        subscribe = subscription::subscribe,
        unsubscribe = {},
        unsubscribeHandler = subscription::unsubscribe,
    )

    fun add(handler: T?): EventRegistrationToken {
        // CsWinRT EventRegistrationTokenTable<T>.AddEventHandler(null) is a no-op.
        if (handler == null) return EventRegistrationToken()
        val token = subscribeHandler(handler)
        // Subscribe can reenter add/remove, so read the current state afterwards.
        when (val current = registrations) {
            null -> registrations = SmallRegistrations(handler, token)
            is SmallRegistrations -> registrations = current.append(handler, token)
            is MultipleRegistrations -> current.add(handler, token)
        }
        return token
    }

    operator fun plusAssign(handler: T?) {
        add(handler)
    }

    fun remove(token: EventRegistrationToken) {
        if (token.value == 0L) return
        val handler = when (val current = registrations) {
            null -> null
            is SmallRegistrations -> when (token) {
                current.token -> {
                    registrations = current.secondHandler?.let { SmallRegistrations(it, current.secondToken) }
                    current.handler
                }
                current.secondToken -> current.removeSecond()
                else -> null
            }
            is MultipleRegistrations -> current.remove(token).also {
                if (current.tokensByHandler.isEmpty()) registrations = null
            }
        }
        // CsWinRT EventSource.Unsubscribe drops the handler before native removal.
        // This also lets a reentrant unsubscribe install a fresh registration.
        unsubscribeRegistration(token, handler)
    }

    fun remove(handler: T?): Boolean {
        if (handler == null) return false
        val token = when (val current = registrations) {
            null -> null
            is SmallRegistrations -> current.secondToken.takeIf { handler == current.secondHandler }
                ?: current.token.takeIf { handler == current.handler }
            is MultipleRegistrations -> current.tokensByHandler[handler]?.lastOrNull()
        } ?: return false
        remove(token)
        return true
    }

    operator fun minusAssign(handler: T?) {
        remove(handler)
    }

    private sealed interface Registrations<T : Any>

    private class SmallRegistrations<T : Any>(
        val handler: T,
        val token: EventRegistrationToken,
    ) : Registrations<T> {
        var secondHandler: T? = null
            private set
        var secondToken = token
            private set

        fun append(handler: T, token: EventRegistrationToken): Registrations<T> {
            val second = secondHandler
            if (second == null && token != this.token) {
                secondHandler = handler
                secondToken = token
                return this
            }
            // Custom subscription functions can reuse a token. The full indexes
            // preserve which handler owns its last registration.
            return MultipleRegistrations<T>().also { entries ->
                entries.add(this.handler, this.token)
                if (second != null) entries.add(second, secondToken)
                entries.add(handler, token)
            }
        }

        fun removeSecond(): T? = secondHandler.also {
            secondHandler = null
            secondToken = token
        }
    }

    private class MultipleRegistrations<T : Any> : Registrations<T> {
        val tokensByHandler = mutableMapOf<T, MutableList<EventRegistrationToken>>()
        private val handlersByToken = mutableMapOf<EventRegistrationToken, T>()

        fun add(handler: T, token: EventRegistrationToken) {
            tokensByHandler.getOrPut(handler) { mutableListOf() }.add(token)
            handlersByToken[token] = handler
        }

        fun remove(token: EventRegistrationToken): T? =
            handlersByToken.remove(token)?.also { handler ->
                val tokens = tokensByHandler[handler]
                tokens?.remove(token)
                if (tokens.isNullOrEmpty()) tokensByHandler.remove(handler)
            }
    }

    companion object {
        /** Uses the source directly, without bound subscribe/unsubscribe function objects. */
        fun <T : Any> fromEventSource(eventSource: EventSource<T>): WinRTEvent<T> = SourceEvent(eventSource)
    }

    // CsWinRT EventSourceState<T> owns the target delegate and token directly.
    // Kotlin's token facade also keeps its synthetic counter in the same wrapper.
    private class SourceEvent<T : Any>(private val source: EventSource<T>) :
        WinRTEvent<T>(null, null, null, Unit) {
        private var nextSyntheticToken = Long.MIN_VALUE

        override fun subscribeHandler(handler: T): EventRegistrationToken {
            source.subscribe(handler)
            return EventRegistrationToken(nextSyntheticToken++)
        }

        override fun unsubscribeRegistration(token: EventRegistrationToken, handler: T?) {
            if (handler != null) source.unsubscribe(handler)
        }
    }

    private class EventSourceSubscription<T : Any>(
        private val eventSource: EventSource<T>,
    ) {
        private var nextSyntheticToken = Long.MIN_VALUE

        fun subscribe(handler: T): EventRegistrationToken {
            eventSource.subscribe(handler)
            return EventRegistrationToken(nextSyntheticToken++)
        }

        fun unsubscribe(handler: T) {
            eventSource.unsubscribe(handler)
        }
    }
}
