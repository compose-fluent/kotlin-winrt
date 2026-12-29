@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.runtime

import windows.foundation.EventRegistrationToken
import windows.foundation.EventHandler
import windows.foundation.TypedEventHandler

private fun interface EventArgumentDecoder {
    fun decode(word: Long): Any?
}

private fun decodeEventSender(word: Long): Any? =
    if (word == 0L) null else WinRTObjectMarshaller.fromAbi(RawAddress(word))

typealias EventHandlerCallback<TArgs> = (Any?, TArgs) -> Unit

/**
 * Kotlin event-handler helper corresponding to `.cswinrt/src/WinRT.Runtime/Interop/EventHandlerEventSource*.cs`.
 *
 * The CLR `System.EventHandler` / `System.EventHandler<T>` pair narrows here to the shared
 * Kotlin function type `(Any?, TArgs) -> Unit`, which still keeps the same sender/args shape
 * and event-source ownership model for generated projections.
 */
class EventHandlerEventSource<TArgs> : EventSource<EventHandler<TArgs>> {
    private val binding: WinRTEventHandlerBinding<TArgs>

    constructor(
        objectReference: ComObjectReference,
        interfaceId: Guid,
        argsKind: WinRTDelegateValueKind,
        vtableIndexForAddHandler: Int,
        abiEntryPoint: RawAddress? = null,
        delegateDescriptor: WinRTDelegateDescriptor? = null,
    ) : super(objectReference, vtableIndexForAddHandler) {
        binding = WinRTEventHandlerBinding(argsKind, delegateDescriptor ?: closedDelegateDescriptor(interfaceId, argsKind), abiEntryPoint)
    }

    constructor(
        objectReference: ComObjectReference,
        interfaceId: Guid,
        argsKind: WinRTDelegateValueKind,
        addHandler: (ComObjectReference, ComObjectReference) -> EventRegistrationToken,
        removeHandler: (ComObjectReference, EventRegistrationToken) -> Unit,
        index: Int = 0,
        abiEntryPoint: RawAddress? = null,
    ) : super(objectReference, addHandler, removeHandler, index) {
        binding = WinRTEventHandlerBinding(argsKind, closedDelegateDescriptor(interfaceId, argsKind), abiEntryPoint)
    }

    /** Closed generated metadata keeps the non-null entry point unboxed. */
    constructor(
        objectReference: ComObjectReference,
        argsKind: WinRTDelegateValueKind,
        vtableIndexForAddHandler: Int,
        delegateDescriptor: WinRTDelegateDescriptor,
        abiEntryPoint: RawAddress,
    ) : super(objectReference, vtableIndexForAddHandler) {
        binding = WinRTEventHandlerBinding(argsKind, delegateDescriptor, abiEntryPoint)
    }

    internal override fun createCompactRegistration(handler: EventHandler<TArgs>) = binding.createCompactRegistration(handler)

    internal override fun createRegistrationHost(handler: EventHandler<TArgs>) = binding.createRegistrationHost(handler)

    override fun createMarshaler(handler: EventHandler<TArgs>) = binding.createMarshaler(handler)

    // The raw and boxed entries share the same handler and argument shape. The
    // native host can retain this capture independently of the source wrapper.
    internal class RawEventCallback<T>(
        private val handler: EventHandler<T>,
        argsKind: WinRTDelegateValueKind,
    ) : WinRTRawDelegateCallback {
        // Inline the hottest event payload shapes without an interface-table call.
        private val fastArgKind: Int = when (argsKind) {
            WinRTDelegateValueKind.INT32 -> FAST_ARG_INT32
            WinRTDelegateValueKind.OBJECT -> FAST_ARG_OBJECT
            WinRTDelegateValueKind.BOOLEAN -> FAST_ARG_BOOLEAN
            else -> FAST_ARG_OTHER
        }

        // Resolve uncommon ABI shapes once per registration.
        private val decodeArgs: EventArgumentDecoder? = when (argsKind) {
            WinRTDelegateValueKind.INT32,
            WinRTDelegateValueKind.OBJECT,
            WinRTDelegateValueKind.BOOLEAN -> null
            WinRTDelegateValueKind.INT64 -> EventArgumentDecoder { word -> word }
            WinRTDelegateValueKind.DOUBLE -> EventArgumentDecoder { word -> Double.fromBits(word) }
            else -> {
                val reader = argsKind.scalarReader
                if (reader != null) EventArgumentDecoder(reader::fromBits)
                else EventArgumentDecoder { word -> WinRTDelegateAbiMarshaller.decodeRawWordArgument(argsKind, word) }
            }
        }

        // The compact path admits only a state that dispatches through itself.
        internal val eventState get() = handler as EventSourceState.Callback<*>

        @Suppress("UNCHECKED_CAST")
        override fun invoke(arguments: List<Any?>) = handler(arguments[0], arguments[1] as T)

        @Suppress("UNCHECKED_CAST")
        override fun invoke(arg0: Long, arg1: Long, arg2: Long, arg3: Long, arg4: Long, arg5: Long, arg6: Long): Int {
            val sender = decodeEventSender(arg0)
            val args = when (fastArgKind) {
                FAST_ARG_INT32 -> arg1.toInt()
                FAST_ARG_OBJECT -> decodeEventSender(arg1)
                FAST_ARG_BOOLEAN -> (arg1.toInt() and 0xff) != 0
                else -> decodeArgs!!.decode(arg1)
            }
            handler(sender, args as T)
            return KnownHResults.S_OK.value
        }

        private companion object {
            const val FAST_ARG_INT32 = 0
            const val FAST_ARG_OBJECT = 1
            const val FAST_ARG_BOOLEAN = 2
            const val FAST_ARG_OTHER = 3
        }
    }

    override fun createEventSourceState() =
        binding.createEventSourceState(nativeObjectReference.pointer.asRawAddress(), eventIndex)

    private fun closedDelegateDescriptor(
        interfaceId: Guid,
        argsKind: WinRTDelegateValueKind,
    ): WinRTDelegateDescriptor =
        WinRTDelegateDescriptor(
            interfaceId = interfaceId,
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, argsKind),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
}

internal expect class EventEntryLifetime(address: RawAddress) {
    fun checkOpen()
}

/** Immutable ABI recipe, shared by every instance of a generated event. */
@InternalWinRTApi
abstract class WinRTEventBinding<T : Any>(entry: RawAddress? = null) {
    private val lifetime = entry?.let(::EventEntryLifetime)
    protected val abiEntryPoint = entry ?: RawAddress.Null

    fun createEvent(owner: Any, index: Int, xamlLifetime: Boolean): WinRTEvent<T> {
        lifetime?.checkOpen()
        return WinRTEvent.Projected(eventPublisher(owner), index, this, xamlLifetime)
    }

    internal fun checkOpen() = lifetime?.checkOpen()
    abstract fun createEventSourceState(pointer: RawAddress, eventIndex: Int): EventSourceState<T>
    abstract fun createMarshaler(handler: T): WinRTDelegateHandle
    internal open fun createCompactRegistration(handler: T): RawAddress = RawAddress.Null
    internal open fun createRegistrationHost(handler: T): WinRTInspectableComObject? = null
}

/** The projection supplies the closed ABI. The state itself is the managed
 * callback, so dispatch and subscription need no adapter or capturing lambda.
 * As with the generated subclasses, registration uses the base defaults.
 */
@InternalWinRTApi
class WinRTTypedEventHandlerBinding<S, A>(
    private val descriptor: WinRTDelegateDescriptor,
    entry: RawAddress,
) : WinRTEventBinding<TypedEventHandler<S, A>>(entry) {
    override fun createMarshaler(handler: TypedEventHandler<S, A>): WinRTDelegateHandle =
        WinRTDelegateBridge.createEventSourceDelegate(descriptor, handler, abiEntryPoint)

    override fun createEventSourceState(pointer: RawAddress, eventIndex: Int): EventSourceState<TypedEventHandler<S, A>> =
        State(pointer, eventIndex)

    private class State<S, A>(pointer: RawAddress, index: Int) :
        EventSourceState.Callback<TypedEventHandler<S, A>>(pointer, index), TypedEventHandler<S, A> {
        override fun createEventInvoke(): TypedEventHandler<S, A> = this
        override fun invoke(sender: S, args: A) = forEachHandler { it(sender, args) }
    }
}

@InternalWinRTApi
class WinRTEventHandlerBinding<TArgs>(
    private val argsKind: WinRTDelegateValueKind,
    private val delegateDescriptor: WinRTDelegateDescriptor,
    abiEntryPoint: RawAddress? = null,
) : WinRTEventBinding<EventHandler<TArgs>>(abiEntryPoint) {
    private val hasStaticEntryPoint = abiEntryPoint != null

    override fun createCompactRegistration(handler: EventHandler<TArgs>): RawAddress {
        val entry = if (hasStaticEntryPoint) abiEntryPoint else {
            if (FeatureSwitches.traceCcw || delegateDescriptor.returnKind != WinRTDelegateValueKind.UNIT) return RawAddress.Null
            platformRawEventEntryPoint(delegateDescriptor.functionSignature)
        }
        if (entry == RawAddress.Null) return RawAddress.Null
        val layout = preparedCompactDelegateLayout(WinRTDelegateCcwTemplates.static(delegateDescriptor, entry))
            ?: return RawAddress.Null
        return layout.createEventReference(if (hasStaticEntryPoint) handler else EventHandlerEventSource.RawEventCallback(handler, argsKind))
    }

    override fun createRegistrationHost(handler: EventHandler<TArgs>): WinRTInspectableComObject {
        // The raw template exposes the same boxed callable as createMarshaler.
        // The vtable path owns the host directly through token publication.
        if (!hasStaticEntryPoint) return createPreparedDelegateCcwHost(
            delegateDescriptor, EventHandlerEventSource.RawEventCallback(handler, argsKind), WinRTDelegateCcwTemplates.rawWords(delegateDescriptor),
            initialNativeReference = true,
        )
        return createPreparedDelegateCcwHost(
            delegateDescriptor, handler, WinRTDelegateCcwTemplates.static(delegateDescriptor, abiEntryPoint),
            initialNativeReference = true,
        )
    }

    override fun createMarshaler(handler: EventHandler<TArgs>): WinRTDelegateHandle {
        if (hasStaticEntryPoint) {
            return WinRTDelegateBridge.createEventSourceDelegate(
                descriptor = delegateDescriptor,
                managedTarget = handler,
                abiEntryPoint = abiEntryPoint,
            )
        }
        return WinRTDelegateBridge.createUnitDelegateRaw(delegateDescriptor, EventHandlerEventSource.RawEventCallback(handler, argsKind))
    }

    override fun createEventSourceState(pointer: RawAddress, eventIndex: Int): EventSourceState<EventHandler<TArgs>> =
        object : EventSourceState.Callback<EventHandler<TArgs>>(pointer, eventIndex),
            EventHandler<TArgs> {
            override fun createEventInvoke(): EventHandler<TArgs> = this

            override fun invoke(sender: Any?, args: TArgs) {
                forEachHandler { handler -> handler(sender, args) }
            }
        }
}
