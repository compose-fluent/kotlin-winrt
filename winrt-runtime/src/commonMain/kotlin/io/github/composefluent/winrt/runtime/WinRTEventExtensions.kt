package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import windows.foundation.EventRegistrationToken

/** Registers one occurrence of [handler]. Closing the subscription removes it at most once. */
fun <T : Any> WinRTEvent<T>.subscribe(handler: T): AutoCloseable =
    EventSubscriptionHandle(this, add(handler))

private class EventSubscriptionHandle(event: WinRTEvent<*>, private val token: EventRegistrationToken) : AutoCloseable {
    private val source = atomic<WinRTEvent<*>?>(event)

    override fun close() {
        source.getAndSet(null)?.remove(token)
    }
}

/**
 * Each collector registers its own handler. Emission never blocks the event thread.
 * Use Flow.buffer to configure buffering. Events arriving while the buffer is full can be dropped.
 *
 * Construct generic delegates at the call site, e.g. `event.asFlow { emit -> EventHandler<Int> { _, n -> emit(n) } }`.
 * The WinRT plugin lowers SAMs before Kotlin inlining, so even a reified runtime helper
 * constructing EventHandler or TypedEventHandler would lack a closed ABI descriptor.
 */
fun <T : Any, R> WinRTEvent<T>.asFlow(createHandler: (emit: (R) -> Unit) -> T): Flow<R> = callbackFlow {
    val subscription = subscribe(createHandler { trySend(it) })
    awaitClose { subscription.close() }
}

/** Waits for the first event or cancellation. Construct the concrete delegate as in [asFlow]. */
suspend fun <T : Any, R> WinRTEvent<T>.awaitOnce(createHandler: (complete: (R) -> Unit) -> T): R =
    suspendCancellableCoroutine { continuation ->
        val once = EventAwaiter(continuation)
        continuation.invokeOnCancellation { cause -> once.cancel(cause) }
        if (continuation.isActive) once.attach(subscribe(createHandler(once)))
    }

private class EventAwaiter<R>(private val continuation: CancellableContinuation<R>) : (R) -> Unit {
    // null while add is in flight, then the subscription. Unit claims either state
    // before remove can reenter the handler, even if the event fired inside add.
    private val registration = atomic<Any?>(null)

    fun attach(subscription: AutoCloseable) {
        if (!registration.compareAndSet(null, subscription)) subscription.close()
    }

    override fun invoke(value: R) {
        val previous = registration.getAndSet(Unit)
        if (previous === Unit) return
        continuation.resumeWith(runCatching {
            (previous as AutoCloseable?)?.close()
            value
        })
    }

    fun cancel(cause: Throwable?) {
        val subscription = registration.getAndSet(Unit) as? AutoCloseable ?: return
        try {
            subscription.close()
        } catch (failure: Throwable) {
            cause?.addSuppressed(failure)
        }
    }
}
