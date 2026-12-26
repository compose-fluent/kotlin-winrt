package io.github.composefluent.winrt.runtime

import androidx.collection.MutableLongLongMap
import kotlinx.atomicfu.atomic
import windows.foundation.EventRegistrationToken

// Hashing and equality can run application code. The registration lock must
// support dropping and reacquiring just the current recursive entry.
internal expect class EventFacadeLock
internal expect fun createEventFacadeLock(): EventFacadeLock
internal expect inline fun <R> EventFacadeLock.withFacadeLock(block: () -> R): R
internal expect inline fun <R> EventFacadeLock.outsideEventBookkeeping(block: () -> R): R

open class WinRTEvent<T : Any> private constructor(
    // The private constructors pair each backend with its dispatch implementation.
    // The public callback constructor stores the subscribe function itself.
    internal val backend: Any,
    private val unsubscribe: ((EventRegistrationToken) -> Unit)?,
    private val unsubscribeHandler: ((T) -> Unit)?,
    // Mutually exclusive per-facade state. Only a custom callback (unsubscribe
    // != null) uses the equality watcher. A source owns its token sequence,
    // and a table keeps the original captured receiver alive without mutation.
    internal var backendState: Any?,
) {
    constructor(
        subscribe: (T) -> EventRegistrationToken,
        unsubscribe: (EventRegistrationToken) -> Unit,
        unsubscribeHandler: ((T) -> Unit)? = null,
    ) : this(subscribe, unsubscribe, unsubscribeHandler, null)

    @Suppress("UNCHECKED_CAST")
    internal open fun subscribeHandler(handler: T): EventRegistrationToken {
        val token = if (unsubscribe != null) (backend as (T) -> EventRegistrationToken)(handler)
        else (backend as EventSourceSubscription<T>).add(handler)
        return recordRegistration(handler, token)
    }

    @Suppress("UNCHECKED_CAST")
    internal open fun unsubscribeRegistration(token: EventRegistrationToken, handler: T?) {
        when {
            unsubscribe == null -> (backend as EventSourceSubscription<T>).remove(token, handler)
            handler != null && unsubscribeHandler != null -> unsubscribeHandler(handler)
            else -> unsubscribe(token)
        }
    }

    // CsWinRT 3 EventSourceState<T> stores its target delegate and token directly.
    // Keep the first two tokens with their handlers. Larger sets use both
    // indexes for lookup by token and removal of the last matching handler.
    private val lockSlot = atomic<EventFacadeLock?>(null)
    private val registrations = atomic<Any?>(null)
    // A one-shot token reservation lets the handler itself be the first
    // published entry. Never overwrite the token while a reader can still
    // observe that handler. Later entries use normal locked bookkeeping.
    // A callback already returned an immutable token object. Keep that exact
    // instance for custom unsubscribe callbacks. Tables need only the raw bits.
    private val initialClaim = atomic<Any?>(null)

    // A regular source may claim its first occurrence without allocating a
    // registration list or a lock. Promotion must win the same CAS, even when
    // already holding the lock, so it cannot restore a removed occurrence.
    @Suppress("UNCHECKED_CAST")
    private fun currentRegistrations(): Registrations<T>? {
        while (true) {
            val current = registrations.value ?: return null
            if (current is Registrations<*>) return current as Registrations<T>
            val token = when (this) {
                is SourceEvent -> firstSourceToken
                is TableEvent -> EventRegistrationToken(initialTokenValue)
                else -> initialClaim.value as EventRegistrationToken
            }
            val single = SmallRegistrations(current as T, token)
            if (registrations.compareAndSet(current, single)) return single
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun claimFirstSourceHandler(expected: T? = null): T? {
        val first = registrations.value ?: return null
        if (first is Registrations<*> || this !is SourceEvent || this is XamlSourceEvent) return null
        // Only a source facade stores the handler directly. Custom equality and
        // XAML lifetime tracking must still run through the locked bookkeeping.
        if (expected != null && (expected !== first || !hasIdentityEventHandlerEquality(first))) return null
        return if (registrations.compareAndSet(first, null)) first as T else null
    }

    private fun lockForRegistrations(): EventFacadeLock {
        lockSlot.value?.let { return it }
        val candidate = createEventFacadeLock()
        return if (lockSlot.compareAndSet(null, candidate)) candidate else checkNotNull(lockSlot.value)
    }

    constructor(eventSource: EventSource<T>) : this(EventSourceSubscription(eventSource), null, null, null)

    fun add(handler: T?): EventRegistrationToken {
        // CsWinRT EventRegistrationTokenTable<T>.AddEventHandler(null) is a no-op.
        if (handler == null) return EventRegistrationToken()
        if (this !is XamlSourceEvent) return subscribeHandler(handler)
        val owner = currentWinRTLifetime ?: return subscribeHandler(handler)
        val token = subscribeHandler(handler)
        val release = lockForRegistrations().withFacadeLock {
            // Publishing may call handler equality outside the lock. An occurrence
            // removed during that call must never acquire a pending release.
            if (!stillRegistered(handler, token)) return token
            track(token)
        }
        // Native add may already have closed the owner. Never remove under this lock.
        owner.own(release)
        return token
    }

    /** Use when the caller already pairs this token with a typed remove, e.g. a XAML connector. */
    fun addUnscoped(handler: T?): EventRegistrationToken =
        if (handler != null) subscribeHandler(handler) else EventRegistrationToken()

    internal fun publish(handler: T, token: EventRegistrationToken): EventRegistrationToken {
        // Only a source facade can identify the first token without a lookup.
        if (token.value == Long.MIN_VALUE && this is SourceEvent && handler !is Registrations<*> &&
            registrations.compareAndSet(null, handler)
        ) return token
        return recordRegistration(handler, token)
    }

    private fun recordRegistration(handler: T, token: EventRegistrationToken): EventRegistrationToken {
        // Subscribe can reenter add/remove, so read the current state afterwards.
        if (this !is SourceEvent && handler !is Registrations<*> && registrations.value == null) {
            val claimed = if (this is TableEvent) claimInitialToken(token.value)
                else initialClaim.compareAndSet(null, token)
            if (claimed && registrations.compareAndSet(null, handler)) return token
        }
        if (registrations.value == null && registrations.compareAndSet(null, SmallRegistrations(handler, token))) {
            return token
        }
        val lock = lockForRegistrations()
        lock.withFacadeLock {
            if (unsubscribe != null) adding(token)
            record(handler, token, lock)
        }
        return token
    }

    private fun record(handler: T, token: EventRegistrationToken, lock: EventFacadeLock) {
        while (true) {
            when (val current = currentRegistrations()) {
                null -> if (!registrations.compareAndSet(null, SmallRegistrations(handler, token))) continue
                is SmallRegistrations -> if (!current.tryAppend(handler, token)) {
                    // Source facades issue distinct synthetic tokens. When all handlers
                    // have identity equality, appending cannot run application code.
                    val deferOwners = this is SourceEvent && hasIdentityEventHandlerEquality(handler) &&
                        hasIdentityEventHandlerEquality(current.handler) &&
                        current.secondHandler?.let(::hasIdentityEventHandlerEquality) == true
                    val entries = MultipleRegistrations<T>(lock, deferOwners)
                    entries.record(current.handler, current.token)
                    current.secondHandler?.let { entries.record(it, current.secondToken) }
                    entries.record(handler, token)
                    registrations.value = entries
                    entries.initializeIndex()
                }
                is MultipleRegistrations -> current.add(handler, token)
            }
            return
        }
    }

    operator fun plusAssign(handler: T?) {
        if (handler != null && this is SourceEvent && this !is XamlSourceEvent) {
            subscribeDiscardingToken(handler)
        } else {
            add(handler)
        }
    }

    fun remove(token: EventRegistrationToken) {
        if (token.value == 0L) return
        // A direct table issues unique tokens and has no custom unsubscribe
        // callback. A racing promotion and removal compete for the same slot.
        if (this is TableEvent) {
            val first = registrations.value
            if (first != null && first !is Registrations<*> && token.value == initialTokenValue &&
                registrations.compareAndSet(first, null)
            ) {
                unsubscribeRegistration(token, null)
                return
            }
        }
        val first = if (token == firstSourceToken) claimFirstSourceHandler() else null
        if (first != null) unsubscribeRegistration(token, first)
        else removeRegistered(token, null)
    }

    private fun clearRegistrations() {
        // Publishing the next first handler can bypass the lock.
        if (unsubscribe != null) clearing()
        registrations.value = null
    }

    private fun takeRegistration(token: EventRegistrationToken): T? {
        if (unsubscribe != null) retiring(token)
        val current = currentRegistrations()
        val handler = when (current) {
            null -> null
            is SmallRegistrations -> when (token) {
                current.token -> {
                    val first = current.handler
                    if (!current.shiftSecond()) clearRegistrations()
                    first
                }
                current.secondToken -> current.removeSecond()
                else -> null
            }
            is MultipleRegistrations -> current.remove(token).also {
                if (current.isEmpty && registrations.value === current) clearRegistrations()
            }
        } ?: return null
        if (this is XamlSourceEvent) forget(token)
        return handler
    }

    fun remove(handler: T?): Boolean {
        if (handler == null) return false
        if (claimFirstSourceHandler(handler) == null) return removeRegistered(null, handler)
        unsubscribeRegistration(firstSourceToken, handler)
        return true
    }

    // Both removal forms claim the owner under the same lock and call the
    // subscriber only after releasing it. The first source handler bypasses this lookup.
    private fun removeRegistered(directToken: EventRegistrationToken?, handler: T?): Boolean {
        var owner: T? = null
        val lock = lockForRegistrations()
        val token = lock.withFacadeLock {
            val found = if (handler == null) {
                directToken
            } else {
                val current = currentRegistrations() ?: return false
                if (unsubscribe != null) {
                    lookup(current) { findRegistration(current, handler, lock) }
                } else {
                    findRegistration(current, handler, lock)
                }
            }
            if (found == null) return false
            owner = takeRegistration(found)
            // A zero token from a custom source has no native registration.
            if (found.value == 0L) return true
            found
        }
        unsubscribeRegistration(token, owner)
        return true
    }

    private fun findRegistration(
        current: Registrations<T>,
        handler: T,
        lock: EventFacadeLock,
    ): EventRegistrationToken? =
        when (current) {
            is SmallRegistrations -> {
                // Equality can remove the first subscription and shift the second
                // into its place while the bookkeeping lock is released.
                val first = current.handler
                val firstToken = current.token
                val second = current.secondHandler
                val secondToken = current.secondToken
                val match = lock.outsideEventBookkeeping {
                    when {
                        handler == second -> secondToken
                        handler == first -> firstToken
                        else -> null
                    }
                }
                // A nested or concurrent removal may have consumed this registration while comparing.
                val original = if (second != null && match === secondToken) second else first
                match?.takeIf { stillRegistered(original, it) }
            }
            is MultipleRegistrations -> current.tokenForRemoval(handler).takeIf { registrations.value === current }
        }

    private fun stillRegistered(handler: T, token: EventRegistrationToken): Boolean =
        when (val current = currentRegistrations()) {
            null -> false
            is SmallRegistrations -> (current.handler === handler && current.token == token) ||
                (current.secondHandler === handler && current.secondToken == token)
            is MultipleRegistrations -> current.contains(handler, token)
        }

    operator fun minusAssign(handler: T?) {
        remove(handler)
    }

    private sealed interface Registrations<T : Any>

    private class SmallRegistrations<T : Any>(
        handler: T,
        token: EventRegistrationToken,
    ) : Registrations<T> {
        var handler = handler
            private set
        var token = token
            private set
        var secondHandler: T? = null
            private set
        var secondToken = token
            private set

        fun tryAppend(handler: T, token: EventRegistrationToken): Boolean {
            if (secondHandler != null || token == this.token) return false
            secondHandler = handler
            secondToken = token
            return true
        }

        fun shiftSecond(): Boolean {
            handler = secondHandler ?: return false
            token = secondToken
            secondHandler = null
            return true
        }

        fun removeSecond(): T? = secondHandler.also {
            secondHandler = null
            secondToken = token
        }
    }

    private class HandlerTokens(private var first: EventRegistrationToken) {
        private var more: MutableList<EventRegistrationToken>? = null
        val last get() = more?.lastOrNull() ?: first

        fun append(token: EventRegistrationToken) {
            (more ?: mutableListOf<EventRegistrationToken>().also { more = it }).add(token)
        }

        fun removeAndIsEmpty(token: EventRegistrationToken): Boolean {
            val rest = more
            if (token != first) {
                rest?.remove(token)
            } else {
                if (rest.isNullOrEmpty()) return true
                first = rest.removeAt(0)
            }
            return false
        }
    }

    private class MultipleRegistrations<T : Any>(
        private val lock: EventFacadeLock,
        deferOwners: Boolean,
    ) : Registrations<T> {
        // Token order is authoritative and never invokes handler code. A custom
        // subscriber can reuse a token, in which case only its last owner handles
        // unsubscribe, but older registrations remain visible by handler.
        // Only identity adapters and unique, source-generated tokens reach this
        // buffer. Keep lookups linear while the pairs fit in its initial capacity.
        // Larger sets and custom equality still use the ordered indexes below.
        private var pending = if (deferOwners) ArrayList<Any>(INITIAL_REGISTRATION_SLOTS) else null
        private val smallPending get() = pending?.takeIf { it.size <= INITIAL_REGISTRATION_SLOTS }
        private var byToken: MutableMap<EventRegistrationToken, T>? = null
        private val owners: MutableMap<EventRegistrationToken, T>
            get() = byToken ?: linkedMapOf<EventRegistrationToken, T>().also { map ->
                pending?.let { entries ->
                    var i = 0
                    while (i < entries.size) {
                        @Suppress("UNCHECKED_CAST")
                        val handler = entries[i++] as T
                        map[entries[i++] as EventRegistrationToken] = handler
                    }
                }
                pending = null
                byToken = map
            }
        private var repeated: MutableList<Pair<T, EventRegistrationToken>>? = null
        private var index: MutableMap<T, HandlerTokens>? = null
        private var revision = 0L

        val isEmpty get() = pending?.isEmpty() ?: repeated?.isEmpty() ?: owners.isEmpty()

        // A small registration was unique before equality released the lock.
        // Promotion must not match a replacement installed under the same token.
        fun contains(handler: T, token: EventRegistrationToken): Boolean =
            owners[token] === handler && isUnique(token)

        private fun isUnique(token: EventRegistrationToken): Boolean =
            (repeated?.count { it.second == token } ?: 1) == 1

        fun record(handler: T, token: EventRegistrationToken) {
            pending?.let {
                it.ensureCapacity(it.size + 2)
                it.add(handler)
                it.add(token)
                return
            }
            if (repeated == null && owners.containsKey(token)) {
                repeated = owners.mapTo(mutableListOf()) { it.value to it.key }
            }
            repeated?.add(handler to token)
            owners[token] = handler
            revision++
        }

        // Hashing and equality may reenter any public operation. Hide the
        // derived index until the update finishes. A nested mutation or thrown
        // exception leaves ordered lookup available without replaying callbacks.
        private inline fun update(map: MutableMap<T, HandlerTokens>, block: () -> Unit) {
            val before = revision
            index = null
            block()
            if (revision == before) index = map
        }

        private fun MutableMap<T, HandlerTokens>.insert(handler: T, token: EventRegistrationToken) {
            val tokens = get(handler)
            if (tokens == null) put(handler, HandlerTokens(token)) else tokens.append(token)
        }

        // A null index during reentry or after a failed update must stay hidden.
        // Only defer a fresh index whose handlers cannot run user code. Until
        // the next add or handler lookup, token removal needs only owners.
        private var deferredIndex = false

        fun initializeIndex() {
            deferredIndex = pending != null || (repeated == null && owners.values.all(::hasIdentityEventHandlerEquality))
            if (!deferredIndex) buildIndex()
        }

        private fun ensureIndex() {
            if (deferredIndex) {
                deferredIndex = false
                buildIndex(identityOnly = true)
            }
        }

        private fun buildIndex(identityOnly: Boolean = false) {
            val map = mutableMapOf<T, HandlerTokens>()
            val before = revision
            val history = repeated
            if (history == null) {
                for ((token, handler) in owners) {
                    if (identityOnly) map.insert(handler, token)
                    else lock.outsideEventBookkeeping { map.insert(handler, token) }
                    if (revision != before) return
                }
            } else {
                for ((handler, token) in history) {
                    lock.outsideEventBookkeeping { map.insert(handler, token) }
                    if (revision != before) return
                }
            }
            index = map
        }

        fun add(handler: T, token: EventRegistrationToken) {
            if (pending != null && hasIdentityEventHandlerEquality(handler)) {
                record(handler, token)
                return
            }
            ensureIndex()
            record(handler, token)
            val map = index ?: return
            update(map) { lock.outsideEventBookkeeping { map.insert(handler, token) } }
        }

        fun tokenForRemoval(handler: T): EventRegistrationToken? {
            val entries = smallPending
            if (entries != null && hasIdentityEventHandlerEquality(handler)) {
                val position = entries.lastIndexOf(handler)
                return if (position < 0) null else entries[position + 1] as EventRegistrationToken
            }
            // A reused token needs ordered history. Avoid building an index
            // or dropping the lock before taking the snapshot in this case.
            val map = if (repeated == null) {
                ensureIndex()
                index
            } else null
            if (map != null) {
                var token: EventRegistrationToken? = null
                update(map) { token = lock.outsideEventBookkeeping { map[handler]?.last } }
                if (index === map) return token
                // Never retry the comparison against newer registrations. A
                // different token can be reused without invalidating this one.
                return token?.takeIf { owners.containsKey(it) && isUnique(it) }
            }
            val history = repeated
            val before = revision
            val snapshot = history?.toList() ?: owners.map { it.value to it.key }
            val found = lock.outsideEventBookkeeping { snapshot.lastOrNull { handler == it.first } } ?: return null
            val token = found.second
            if (history == null) return token.takeIf { contains(found.first, it) }
            // Equality can consume the match or install a newer owner of its token.
            if (revision != before &&
                history.lastOrNull { it.second == token } !== snapshot.lastOrNull { it.second == token }
            ) return null
            val position = history.indexOfFirst { it === found }
            if (position < 0) return null
            if (token.value == 0L || !owners.containsKey(token)) {
                // The older record has no owner. Zero tokens are local only,
                // so remove the selected occurrence even when another was added last.
                if (token.value == 0L) owners.remove(token)
                history.removeAt(position)
                index = null
                revision++
            }
            return token
        }

        @Suppress("UNCHECKED_CAST")
        fun remove(token: EventRegistrationToken): T? {
            smallPending?.let { entries ->
                val position = entries.lastIndexOf(token)
                if (position < 0) return null
                entries.removeAt(position)
                return entries.removeAt(position - 1) as T
            }
            val handler = owners.remove(token) ?: return null
            revision++
            repeated?.let { history ->
                // The owner map points at the last occurrence of this token.
                val position = history.indexOfLast { it.second == token }
                if (position >= 0) history.removeAt(position)
                if (history.any { it.second == token }) {
                    // An older occurrence now has no owner. The handler index
                    // cannot tell it apart from a later reuse of the same token.
                    index = null
                    return handler
                }
            }
            val map = index ?: return handler
            update(map) {
                lock.outsideEventBookkeeping {
                    if (map[handler]?.removeAndIsEmpty(token) == true) map.remove(handler)
                }
            }
            return handler
        }
    }

    companion object {
        /** Uses the source directly, without bound subscribe/unsubscribe function objects. */
        fun <T : Any> fromEventSource(eventSource: EventSource<T>): WinRTEvent<T> = SourceEvent(eventSource)

        /** Instance event property participating in an explicit [WinRTLifetime.capture]. */
        fun <T : Any> fromXamlEventSource(eventSource: EventSource<T>): WinRTEvent<T> = XamlSourceEvent(eventSource)
    }

    // The compiler has proved both callbacks forward to this same table.
    // Keep the original captured receiver alive as long as the facade escapes.
    internal class TableEvent<T : Any>(
        table: EventRegistrationTokenTable<T>,
        receiver: Any?,
    ) : WinRTEvent<T>(table, null, null, receiver) {
        // The table always issues a nonzero type hash. Reserve the bits once,
        // even if promotion wins, so a stale reader cannot observe another
        // token paired with the same bare handler.
        private val initialToken = atomic(0L)
        val initialTokenValue get() = initialToken.value
        fun claimInitialToken(value: Long): Boolean = initialToken.compareAndSet(0L, value)

        @Suppress("UNCHECKED_CAST")
        private val table get() = backend as EventRegistrationTokenTable<T>

        override fun subscribeHandler(handler: T): EventRegistrationToken =
            publish(handler, table.addEventHandler(handler))

        override fun unsubscribeRegistration(token: EventRegistrationToken, handler: T?) {
            table.removeEventHandler(token)
        }
    }

    // Each facade has its own token sequence. The shared native callback can serve several facades.
    private open class SourceEvent<T : Any>(source: EventSource<T>) :
        WinRTEvent<T>(source, null, null, null), EventSourceTokenIssuer {
        @Suppress("UNCHECKED_CAST")
        private val source get() = backend as EventSource<T>

        override var sequence: EventSourceTokenSequence?
            get() = backendState as EventSourceTokenSequence?
            set(value) { backendState = value }

        fun subscribeDiscardingToken(handler: T) {
            publish(handler, subscribeSource(source, this, handler, discardToken = true))
        }

        override fun subscribeHandler(handler: T): EventRegistrationToken =
            publish(handler, subscribeSource(source, this, handler))

        override fun unsubscribeRegistration(token: EventRegistrationToken, handler: T?) {
            if (handler != null) source.unsubscribe(checkNotNull(sequence), token)
        }
    }

    // Kept on the facade, never on the native callback's EventSourceState. The
    // lifetime can thus hold an active source, but the source cannot root its owner.
    private class Release(
        @kotlin.concurrent.Volatile var event: WinRTEvent<*>?,
        val token: EventRegistrationToken,
        var next: Release?,
    ) : WinRTLifetime.Revocable {
        override val revoked: Boolean get() = event == null
        override fun close() { event?.remove(token) }
    }

    private class XamlSourceEvent<T : Any>(source: EventSource<T>) : SourceEvent<T>(source) {
        // Protected by this facade's registration lock. Tokens are unique within
        // the facade. The last matching handler and explicit token use the same path.
        private var releases: Release? = null

        fun track(token: EventRegistrationToken): Release =
            Release(this, token, releases).also { releases = it }

        fun forget(token: EventRegistrationToken) {
            var previous: Release? = null
            var current = releases
            while (current != null) {
                if (current.token == token) {
                    if (previous == null) releases = current.next else previous.next = current.next
                    current.next = null
                    current.event = null
                    return
                }
                previous = current
                current = current.next
            }
        }
    }

    // A custom source can return the very same token object after it was removed.
    // Track only live additions during overlapping lookups. A blocked equals or
    // hashCode must not retain the history of all intervening removals.
    private class Updates {
        var readers = 1
        var revision = 0L
        var cleared = 0L
        var newest: EventRegistrationToken? = null
        var additions: MutableLongLongMap? = null
    }

    // A single reader watches just the sole possible token, or all tokens
    // (Unit). Only a second reader or a relevant retirement needs Updates.
    private var watching: Any?
        get() = backendState
        set(value) { backendState = value }

    private inline fun lookup(
        current: Registrations<T>,
        select: () -> EventRegistrationToken?,
    ): EventRegistrationToken? {
        val before = if (watching == null) {
            watching = if (current is SmallRegistrations && current.secondHandler == null) current.token else Unit
            0L
        } else {
            val state = changes()
            state.readers++
            state.revision
        }
        try {
            val token = select() ?: return null
            val changes = watching as? Updates ?: return token
            if (changes.cleared > before) return null
            val added = if (token == changes.newest) {
                changes.revision
            } else {
                changes.additions?.getOrDefault(token.value, 0L) ?: 0L
            }
            return token.takeIf { added <= before }
        } finally {
            val state = watching
            if (state !is Updates || --state.readers == 0) watching = null
        }
    }

    private fun changes() = watching as? Updates ?: Updates().also { watching = it }

    private fun adding(token: EventRegistrationToken) {
        // An append alone cannot replace a live entry. Duplicate tokens
        // already go through the ordered history's occurrence check.
        val state = watching as? Updates ?: return
        // One intervening registration is common. Only simultaneous
        // live tokens need a table of earlier revisions.
        val previous = state.newest
        if (previous != null && previous != token) {
            val live = state.additions ?: MutableLongLongMap().also { state.additions = it }
            live[previous.value] = state.revision
        }
        state.newest = token
        state.revision++
    }

    private fun retiring(token: EventRegistrationToken) {
        val candidate = watching ?: return
        if (candidate is EventRegistrationToken && candidate.value != token.value) return
        val state = changes()
        if (state.newest == token) state.newest = null
        state.additions?.remove(token.value)
    }

    private fun clearing() {
        if (watching == null) return
        val state = changes()
        state.cleared = ++state.revision
        state.newest = null
        state.additions = null
    }

    private class EventSourceSubscription<T : Any>(
        private val source: EventSource<T>,
    ) : EventSourceTokenIssuer {
        override var sequence: EventSourceTokenSequence? = null

        fun add(handler: T): EventRegistrationToken =
            subscribeSource(source, this, handler)

        fun remove(token: EventRegistrationToken, handler: T?) {
            if (handler != null) source.unsubscribe(checkNotNull(sequence), token)
        }
    }
}

internal interface EventSourceTokenIssuer {
    var sequence: EventSourceTokenSequence?
}

private fun <T : Any> subscribeSource(
    source: EventSource<T>, issuer: EventSourceTokenIssuer, handler: T, discardToken: Boolean = false,
): EventRegistrationToken {
    val registration = checkNotNull(source.subscribe(handler, issuer))
    val value = checkNotNull(issuer.sequence).reserve()
    val token = if (discardToken && value < Long.MIN_VALUE + initialSourceTokens.size) {
        initialSourceTokens[(value - Long.MIN_VALUE).toInt()]
    } else EventRegistrationToken(value)
    registration.token = token
    return token
}

private const val INITIAL_REGISTRATION_SLOTS = 8

// Only += can share immutable bookkeeping tokens for the initial handler pairs.
// Each token returned by add() still has its own identity.
private val initialSourceTokens = Array(INITIAL_REGISTRATION_SLOTS / 2) { EventRegistrationToken(Long.MIN_VALUE + it) }
private val firstSourceToken get() = initialSourceTokens[0]

@PublishedApi
internal fun <T : Any> winRTAuthoredTableEvent(table: EventRegistrationTokenTable<T>, receiver: Any?): WinRTEvent<T> =
    WinRTEvent.TableEvent(table, receiver)
