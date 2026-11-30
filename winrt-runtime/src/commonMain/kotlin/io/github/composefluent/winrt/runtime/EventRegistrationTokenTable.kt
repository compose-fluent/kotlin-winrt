package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import kotlin.random.Random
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

    private val published = atomic<EventRegistrationTokenTableSnapshot<T>?>(null)
    private val lock = atomic<EventRegistrationLock?>(null)
    private var tokens: MutableMap<Int, T>? = null
    // Zero is an unused cursor. Its first published value carries a high bit
    // outside the token's 32-bit range, including when the next low word is zero.
    private val tokenCursor = atomic(0L)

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
            if (published.value == null) {
                if (published.compareAndSet(null, SingleRegistration(handler, token))) {
                    return EventRegistrationToken(composeTokenValue(delegateTypeHash, token))
                }
            } else {
                val value = tryAddToDictionary(handler, token)
                if (value != 0L) return EventRegistrationToken(value)
            }
        }
    }

    private fun reserveToken(): Int {
        if (tokenCursor.value == 0L) {
            val first = Random.nextInt()
            val next = (1L shl 32) or (first + 1).toUInt().toLong()
            if (tokenCursor.compareAndSet(0L, next)) return first
        }
        return tokenCursor.getAndIncrement().toInt()
    }

    // Like C++/WinRT event, raises keep the immutable handler snapshot they
    // observed. Only two simultaneously live registrations require a dictionary
    // and writer lock. Zero signals a racing transition back to a single slot.
    private fun tryAddToDictionary(handler: T, reservedToken: Int): Long = withEventRegistrationLock(this) {
        var token = reservedToken
        val entries = tokens
        if (entries != null) {
            while (entries.containsKey(token)) token = tokenCursor.getAndIncrement().toInt()
            entries[token] = handler
            published.value = composeHandlerSnapshot(entries)
            return@withEventRegistrationLock composeTokenValue(delegateTypeHash, token)
        }

        val single = published.value as? SingleRegistration<T> ?: return@withEventRegistrationLock 0L
        val previous = checkNotNull(single.singleHandler)
        while (token == single.token) token = tokenCursor.getAndIncrement().toInt()
        val dictionary = linkedMapOf<Int, T>()
        dictionary[single.token] = previous
        dictionary[token] = handler
        val snapshot = EventRegistrationTokenTableSnapshot(manyHandlers = listOf(previous, handler))
        if (!published.compareAndSet(single, snapshot)) return@withEventRegistrationLock 0L
        // Other writers must now acquire this lock before touching the map.
        tokens = dictionary
        composeTokenValue(delegateTypeHash, token)
    }

    fun removeEventHandler(token: EventRegistrationToken): T? {
        if (upper32Bits(token) != delegateTypeHash) return null
        val low = lower32Bits(token)
        while (true) {
            val current = published.value ?: return null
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
