package io.github.composefluent.winrt.runtime

import windows.foundation.EventHandler
import windows.foundation.TypedEventHandler

/**
 * Adapts the frontend's SAM value to the nominal WinRT delegate declaration.
 *
 * The compiler plugin passes the closed descriptor assembled from the exact IR
 * type arguments. Keeping the descriptor here preserves the common runtime path
 * while avoiding a generic CCW for every event accessor call.
 */
fun <TArgs> adaptWinRTEventHandler(
    callback: Any?,
    descriptor: WinRTDelegateDescriptor,
): EventHandler<TArgs> =
    when (callback) {
        is EventHandler<*> -> {
            @Suppress("UNCHECKED_CAST")
            EventHandlerValueAdapter(callback as EventHandler<TArgs>, descriptor)
        }
        is Function2<*, *, *> -> {
            @Suppress("UNCHECKED_CAST")
            FunctionEventHandlerValueAdapter(callback as (Any?, TArgs) -> Unit, descriptor)
        }
        else -> error("Unsupported EventHandler callback value: ${callback?.let { it::class }}")
    }

/** Adapts a closed `TypedEventHandler<TSender, TResult>` SAM value. */
fun <TSender, TResult> adaptWinRTTypedEventHandler(
    callback: Any?,
    descriptor: WinRTDelegateDescriptor,
): TypedEventHandler<TSender, TResult> =
    when (callback) {
        is TypedEventHandler<*, *> -> {
            @Suppress("UNCHECKED_CAST")
            TypedEventHandlerValueAdapter(callback as TypedEventHandler<TSender, TResult>, descriptor)
        }
        is Function2<*, *, *> -> {
            @Suppress("UNCHECKED_CAST")
            FunctionTypedEventHandlerValueAdapter(callback as (TSender, TResult) -> Unit, descriptor)
        }
        else -> error("Unsupported TypedEventHandler callback value: ${callback?.let { it::class }}")
    }

private abstract class AdaptedEventHandler<TArgs, TCallback : Any>(
    private val descriptor: WinRTDelegateDescriptor,
    callback: TCallback,
) : WinRTManagedDelegate<TCallback>(callback), EventHandler<TArgs>, (List<Any?>) -> Any? {
    override val delegateCcwFactory: WinRTDelegateFactory
        get() = descriptor.compatibilityCcwFactory()

    override fun createWinRTDelegateHandle(): WinRTDelegateHandle =
        delegateCcwFactory.create(this)

    @Suppress("UNCHECKED_CAST")
    override fun invoke(arguments: List<Any?>): Any? {
        invoke(arguments[0], arguments[1] as TArgs)
        return Unit
    }
}

// These final adapters inherit identity equality and hashing. Their callbacks
// cannot observe when the event builds its handler index.
internal fun hasIdentityEventHandlerEquality(handler: Any): Boolean =
    handler is EventHandlerValueAdapter<*> || handler is FunctionEventHandlerValueAdapter<*> ||
        handler is TypedEventHandlerValueAdapter<*, *> || handler is FunctionTypedEventHandlerValueAdapter<*, *>

private class EventHandlerValueAdapter<TArgs>(
    callback: EventHandler<TArgs>,
    descriptor: WinRTDelegateDescriptor,
) : AdaptedEventHandler<TArgs, EventHandler<TArgs>>(descriptor, callback) {
    override fun invoke(sender: Any?, args: TArgs) {
        managedDelegate.invoke(sender, args)
    }
}

private class FunctionEventHandlerValueAdapter<TArgs>(
    callback: (Any?, TArgs) -> Unit,
    descriptor: WinRTDelegateDescriptor,
) : AdaptedEventHandler<TArgs, (Any?, TArgs) -> Unit>(descriptor, callback) {
    override fun invoke(sender: Any?, args: TArgs) {
        managedDelegate(sender, args)
    }
}

private abstract class AdaptedTypedEventHandler<TSender, TResult, TCallback : Any>(
    private val descriptor: WinRTDelegateDescriptor,
    callback: TCallback,
) : WinRTManagedDelegate<TCallback>(callback), TypedEventHandler<TSender, TResult>, (List<Any?>) -> Any? {
    override val delegateCcwFactory: WinRTDelegateFactory
        get() = descriptor.compatibilityCcwFactory()

    override fun createWinRTDelegateHandle(): WinRTDelegateHandle =
        delegateCcwFactory.create(this)

    @Suppress("UNCHECKED_CAST")
    override fun invoke(arguments: List<Any?>): Any? {
        invoke(arguments[0] as TSender, arguments[1] as TResult)
        return Unit
    }
}

private class TypedEventHandlerValueAdapter<TSender, TResult>(
    callback: TypedEventHandler<TSender, TResult>,
    descriptor: WinRTDelegateDescriptor,
) : AdaptedTypedEventHandler<TSender, TResult, TypedEventHandler<TSender, TResult>>(descriptor, callback) {
    override fun invoke(sender: TSender, args: TResult) {
        managedDelegate.invoke(sender, args)
    }
}

private class FunctionTypedEventHandlerValueAdapter<TSender, TResult>(
    callback: (TSender, TResult) -> Unit,
    descriptor: WinRTDelegateDescriptor,
) : AdaptedTypedEventHandler<TSender, TResult, (TSender, TResult) -> Unit>(descriptor, callback) {
    override fun invoke(sender: TSender, args: TResult) {
        managedDelegate(sender, args)
    }
}
