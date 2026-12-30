package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.flow.Flow
import windows.foundation.EventHandler
import windows.foundation.TypedEventHandler
import kotlin.jvm.JvmName

// Kotlin needs a nominal parameter type for SAM conversion on a generic extension.
// The resulting SAM goes through the same compiler lowering as an explicit handler.
fun <A> WinRTEvent<EventHandler<A>>.subscribe(handler: EventHandler<A>): AutoCloseable =
    subscribe<EventHandler<A>>(handler)

fun <S, A> WinRTEvent<TypedEventHandler<S, A>>.subscribe(handler: TypedEventHandler<S, A>): AutoCloseable =
    subscribe<TypedEventHandler<S, A>>(handler)

/** A cold flow of event arguments, with one registration per collector. */
@JvmName("eventHandlerAsFlow")
fun <A> WinRTEvent<EventHandler<A>>.asFlow(): Flow<A> =
    asFlow { emit -> EventHandler { _, args -> emit(args) } }

/** A cold flow of event arguments, with one registration per collector. */
@JvmName("typedEventHandlerAsFlow")
fun <S, A> WinRTEvent<TypedEventHandler<S, A>>.asFlow(): Flow<A> =
    asFlow { emit -> TypedEventHandler { _, args -> emit(args) } }

/** Returns the first event argument and detaches on completion or cancellation. */
@JvmName("eventHandlerAwaitOnce")
suspend fun <A> WinRTEvent<EventHandler<A>>.awaitOnce(): A =
    awaitOnce { complete -> EventHandler { _, args -> complete(args) } }

/** Returns the first event argument and detaches on completion or cancellation. */
@JvmName("typedEventHandlerAwaitOnce")
suspend fun <S, A> WinRTEvent<TypedEventHandler<S, A>>.awaitOnce(): A =
    awaitOnce { complete -> TypedEventHandler { _, args -> complete(args) } }

// Closed calls use the same factory-taking overloads as custom events. The plugin
// supplies the descriptor at the consumer, before erasure and Kotlin inlining.
@PublishedApi
internal fun <A> winRTEventHandlerFactory(descriptor: WinRTDelegateDescriptor): ((A) -> Unit) -> EventHandler<A> =
    { emit -> adaptWinRTEventHandler({ _: Any?, args: A -> emit(args) }, descriptor) }

@PublishedApi
internal fun <A : Any> winRTRequiredEventHandlerFactory(descriptor: WinRTDelegateDescriptor): ((A) -> Unit) -> EventHandler<A> =
    { emit -> adaptWinRTRequiredEventHandler({ _: Any?, args: A -> emit(args) }, descriptor) }

@PublishedApi
internal fun <S, A> winRTTypedEventHandlerFactory(
    descriptor: WinRTDelegateDescriptor,
): ((A) -> Unit) -> TypedEventHandler<S, A> =
    { emit -> adaptWinRTTypedEventHandler({ _: S, args: A -> emit(args) }, descriptor) }

@PublishedApi
internal fun <S, A : Any> winRTRequiredTypedEventHandlerFactory(
    descriptor: WinRTDelegateDescriptor,
): ((A) -> Unit) -> TypedEventHandler<S, A> =
    { emit -> adaptWinRTRequiredTypedEventHandler({ _: S, args: A -> emit(args) }, descriptor) }
