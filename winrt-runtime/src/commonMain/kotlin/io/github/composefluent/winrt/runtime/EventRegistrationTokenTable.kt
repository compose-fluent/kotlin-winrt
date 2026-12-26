package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import kotlin.reflect.KClass
import windows.foundation.EventRegistrationToken

/**
 * Immutable event-handler state published by [EventRegistrationTokenTable].  The single-handler
 * field keeps the common one-registration raise path free of a collection lookup; multi-handler
 * snapshots retain registration order and duplicate registrations exactly as before.
 */
@PublishedApi
internal open class EventRegistrationTokenTableSnapshot<out T : Any>(
    @PublishedApi
    internal val singleHandler: T? = null,
    @PublishedApi
    internal val manyHandlers: List<T>? = null,
)

/**
 * Stores handler -> token mappings for CCW-sourced WinRT events.
 *
 * `.cswinrt` uses `typeof(T).GetHashCode()` for the upper 32 bits of each token.
 * Use the Kotlin runtime type's hash for the same purpose, without materializing a display
 * name on every table creation. Tokens are opaque runtime values; their type hash need not
 * be stable across processes or targets. The upper 32 bits must remain non-zero.
 */
class EventRegistrationTokenTable<T : Any> private constructor(
    private val delegateTypeHash: Int,
) {
    private class SingleRegistration<out T : Any>(handler: T, val token: Int) :
        EventRegistrationTokenTableSnapshot<T>(singleHandler = handler)

    private class PairRegistration<T : Any>(
        val firstToken: Int,
        val secondToken: Int,
        first: T,
        second: T,
    ) : EventRegistrationTokenTableSnapshot<T>(manyHandlers = listOf(first, second))

    private val published = atomic<EventRegistrationTokenTableSnapshot<T>?>(null)
    private val lock = atomic<EventRegistrationLock?>(null)
    private var tokens: MutableMap<Int, T>? = null
    @PublishedApi
    internal fun snapshotForInvocation(): EventRegistrationTokenTableSnapshot<T>? = published.value

    @PublishedApi
    internal val handlerSnapshot: EventRegistrationTokenTableSnapshot<T>?
        get() = snapshotForInvocation()?.takeIf { it.singleHandler != null || it.manyHandlers != null }


    internal fun lockForMutation(): EventRegistrationLock =
        lock.value ?: initializeLock()

    private fun initializeLock(): EventRegistrationLock {
        // CsWinRT synchronizes each dictionary independently. Publish per-table
        // synchronization without serializing unrelated events through a global lock.
        // AtomicFU keeps the nullable reference in the table, with no atomic wrapper.
        val candidate = EventRegistrationLock()
        return if (lock.compareAndSet(null, candidate)) candidate else checkNotNull(lock.value)
    }

    fun addEventHandler(handler: T?): EventRegistrationToken {
        if (handler == null) return EventRegistrationToken()
        val token = reserveToken()
        while (true) {
            when (val current = published.value) {
                null -> if (published.compareAndSet(null, SingleRegistration(handler, token))) {
                    return EventRegistrationToken(composeTokenValue(delegateTypeHash, token))
                }
                is SingleRegistration -> {
                    var next = token
                    while (next == current.token) next = reserveToken()
                    val pair = PairRegistration(current.token, next, checkNotNull(current.singleHandler), handler)
                    if (published.compareAndSet(current, pair)) {
                        return EventRegistrationToken(composeTokenValue(delegateTypeHash, next))
                    }
                }
                else -> {
                    val value = tryAddToDictionary(handler, token)
                    if (value != 0L) return EventRegistrationToken(value)
                }
            }
        }
    }

    // One sequence across tables. The locked collision checks below also
    // protect long-lived entries when the low word wraps.
    private fun reserveToken(): Int = sequence.incrementAndGet()

    // Like C++/WinRT event, raises keep the immutable handler snapshot they
    // observed. Only three simultaneously live registrations require a dictionary
    // and writer lock. Zero signals a racing transition back to a single slot.
    private fun tryAddToDictionary(handler: T, reservedToken: Int): Long = withEventRegistrationLock(this) {
        var token = reservedToken
        val entries = tokens
        if (entries != null) {
            while (entries.containsKey(token)) token = reserveToken()
            entries[token] = handler
            published.value = composeHandlerSnapshot(entries)
            return@withEventRegistrationLock composeTokenValue(delegateTypeHash, token)
        }

        val pair = published.value as? PairRegistration<T> ?: return@withEventRegistrationLock 0L
        val previous = checkNotNull(pair.manyHandlers)
        while (token == pair.firstToken || token == pair.secondToken) token = reserveToken()
        val dictionary = linkedMapOf<Int, T>()
        dictionary[pair.firstToken] = previous[0]
        dictionary[pair.secondToken] = previous[1]
        dictionary[token] = handler
        val snapshot = EventRegistrationTokenTableSnapshot(manyHandlers = listOf(previous[0], previous[1], handler))
        if (!published.compareAndSet(pair, snapshot)) return@withEventRegistrationLock 0L
        // Other writers must now acquire this lock before touching the map.
        tokens = dictionary
        composeTokenValue(delegateTypeHash, token)
    }

    fun removeEventHandler(token: EventRegistrationToken): T? {
        if (upper32Bits(token) != delegateTypeHash) return null
        val low = lower32Bits(token)
        while (true) {
            val current = published.value ?: return null
            if (current is PairRegistration<T>) {
                val handlers = checkNotNull(current.manyHandlers)
                val index = when (low) {
                    current.firstToken -> 0
                    current.secondToken -> 1
                    else -> return null
                }
                val remaining = if (index == 0) current.secondToken else current.firstToken
                if (published.compareAndSet(current, SingleRegistration(handlers[1 - index], remaining))) return handlers[index]
                continue
            }
            if (current !is SingleRegistration<T>) {
                return withEventRegistrationLock(this) {
                    val entries = checkNotNull(tokens)
                    entries.remove(low)?.also { published.value = composeHandlerSnapshot(entries) }
                }
            }
            if (current.token != low) return null
            if (published.compareAndSet(current, null)) return current.singleHandler
        }
    }


    /**
     * Invokes the current handler snapshot without allocating an iterator or copying the token
     * table. The inline body lets Native callers keep the event-specific callback at the call
     * site, matching the update-time composition used by `.cswinrt`.
     */
    inline fun forEachHandler(action: (T) -> Unit) {
        val snapshot = snapshotForInvocation() ?: return
        val singleHandler = snapshot.singleHandler
        if (singleHandler != null) {
            action(singleHandler)
            return
        }

        val manyHandlers = snapshot.manyHandlers ?: return
        val count = manyHandlers.size
        var index = 0
        while (index < count) {
            action(manyHandlers[index])
            index += 1
        }
    }

    private fun composeHandlerSnapshot(tokens: Map<Int, T>): EventRegistrationTokenTableSnapshot<T> {
        return when (tokens.size) {
            0 -> emptyDictionarySnapshot
            1 -> EventRegistrationTokenTableSnapshot(singleHandler = tokens.values.first())
            else -> EventRegistrationTokenTableSnapshot(manyHandlers = tokens.values.toList())
        }
    }

    companion object {
        private val sequence = atomic(0)
        private val emptyDictionarySnapshot = EventRegistrationTokenTableSnapshot<Nothing>()
        private const val zeroHashReplacement = 0x5FC74196

        inline fun <reified T : Any> create(): EventRegistrationTokenTable<T> =
            create(T::class)

        fun <T : Any> create(delegateType: KClass<out T>): EventRegistrationTokenTable<T> =
            EventRegistrationTokenTable(nonZeroTypeHash(delegateType.hashCode()))

        internal fun <T : Any> create(typeIdentity: String): EventRegistrationTokenTable<T> =
            EventRegistrationTokenTable(nonZeroTypeHash(typeIdentity.hashCode()))

        private fun nonZeroTypeHash(hash: Int): Int {
            return if (hash == 0) {
                zeroHashReplacement
            } else {
                hash
            }
        }

        private fun composeTokenValue(
            typeHash: Int,
            tokenLow32Bits: Int,
        ): Long =
            (((typeHash.toUInt().toULong()) shl 32) or tokenLow32Bits.toUInt().toULong()).toLong()

        private fun upper32Bits(token: EventRegistrationToken): Int =
            (token.value.toULong() shr 32).toInt()

        private fun lower32Bits(token: EventRegistrationToken): Int = token.value.toInt()
    }
}
