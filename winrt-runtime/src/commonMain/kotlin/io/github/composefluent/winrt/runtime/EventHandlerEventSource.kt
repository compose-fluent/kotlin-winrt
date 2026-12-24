package io.github.composefluent.winrt.runtime

import windows.foundation.EventRegistrationToken
import windows.foundation.EventHandler

typealias EventHandlerCallback<TArgs> = (Any?, TArgs) -> Unit

/**
 * Kotlin event-handler helper corresponding to `.cswinrt/src/WinRT.Runtime/Interop/EventHandlerEventSource*.cs`.
 *
 * The CLR `System.EventHandler` / `System.EventHandler<T>` pair narrows here to the shared
 * Kotlin function type `(Any?, TArgs) -> Unit`, which still keeps the same sender/args shape
 * and event-source ownership model for generated projections.
 */
class EventHandlerEventSource<TArgs> : EventSource<EventHandler<TArgs>> {
    private val argsKind: WinRTDelegateValueKind
    private val abiEntryPoint: RawAddress
    private val hasStaticEntryPoint: Boolean
    private val delegateDescriptor: WinRTDelegateDescriptor

    constructor(
        objectReference: ComObjectReference,
        interfaceId: Guid,
        argsKind: WinRTDelegateValueKind,
        vtableIndexForAddHandler: Int,
        abiEntryPoint: RawAddress? = null,
        delegateDescriptor: WinRTDelegateDescriptor? = null,
    ) : super(objectReference, vtableIndexForAddHandler) {
        this.argsKind = argsKind
        this.abiEntryPoint = abiEntryPoint ?: RawAddress.Null
        this.hasStaticEntryPoint = abiEntryPoint != null
        this.delegateDescriptor = delegateDescriptor ?: closedDelegateDescriptor(interfaceId, argsKind)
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
        this.argsKind = argsKind
        this.abiEntryPoint = abiEntryPoint ?: RawAddress.Null
        this.hasStaticEntryPoint = abiEntryPoint != null
        this.delegateDescriptor = closedDelegateDescriptor(interfaceId, argsKind)
    }

    /** Closed generated metadata keeps the non-null entry point unboxed. */
    constructor(
        objectReference: ComObjectReference,
        argsKind: WinRTDelegateValueKind,
        vtableIndexForAddHandler: Int,
        delegateDescriptor: WinRTDelegateDescriptor,
        abiEntryPoint: RawAddress,
    ) : super(objectReference, vtableIndexForAddHandler) {
        this.argsKind = argsKind
        this.abiEntryPoint = abiEntryPoint
        this.hasStaticEntryPoint = true
        this.delegateDescriptor = delegateDescriptor
    }

    internal override fun createCompactRegistration(handler: EventHandler<TArgs>): RawAddress {
        val entry = if (hasStaticEntryPoint) abiEntryPoint else {
            if (FeatureSwitches.traceCcw || delegateDescriptor.returnKind != WinRTDelegateValueKind.UNIT) return RawAddress.Null
            platformRawEventEntryPoint(delegateDescriptor.functionSignature)
        }
        if (entry == RawAddress.Null) return RawAddress.Null
        val layout = preparedCompactDelegateLayout(WinRTDelegateCcwTemplates.static(delegateDescriptor, entry))
            ?: return RawAddress.Null
        return layout.createEventReference(if (hasStaticEntryPoint) handler else RawEventCallback(handler, argsKind))
    }

    internal override fun createRegistrationHost(handler: EventHandler<TArgs>): WinRTInspectableComObject {
        // The raw template exposes the same boxed callable as createMarshaler.
        // The vtable path owns the host directly through token publication.
        if (!hasStaticEntryPoint) return createPreparedDelegateCcwHost(
            delegateDescriptor, RawEventCallback(handler, argsKind), WinRTDelegateCcwTemplates.rawWords(delegateDescriptor),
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
        return WinRTDelegateBridge.createUnitDelegateRaw(delegateDescriptor, RawEventCallback(handler, argsKind))
    }

    // The raw and boxed entries share the same handler and argument shape. The
    // native host can retain this capture independently of the source wrapper.
    internal class RawEventCallback<T>(
        private val handler: EventHandler<T>,
        private val argsKind: WinRTDelegateValueKind,
    ) : WinRTRawDelegateCallback {
        // The compact path admits only a state that dispatches through itself.
        internal val eventState get() = handler as EventSourceState.Callback<*>

        @Suppress("UNCHECKED_CAST")
        override fun invoke(arguments: List<Any?>) = handler(arguments[0], arguments[1] as T)

        @Suppress("UNCHECKED_CAST")
        override fun invoke(arg0: Long, arg1: Long, arg2: Long, arg3: Long, arg4: Long, arg5: Long, arg6: Long): Int {
            handler(
                WinRTDelegateAbiMarshaller.decodeRawWordArgument(WinRTDelegateValueKind.OBJECT, arg0),
                WinRTDelegateAbiMarshaller.decodeRawWordArgument(argsKind, arg1) as T,
            )
            return KnownHResults.S_OK.value
        }
    }

    override fun createEventSourceState(): EventSourceState<EventHandler<TArgs>> =
        object : EventSourceState.Callback<EventHandler<TArgs>>(nativeObjectReference.pointer.asRawAddress(), eventIndex),
            EventHandler<TArgs> {
            override fun createEventInvoke(): EventHandler<TArgs> = this

            override fun invoke(sender: Any?, args: TArgs) {
                forEachHandler { handler -> handler(sender, args) }
            }
        }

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
