package io.github.composefluent.winrt.benchmarks

import benchmarkcomponent.ClassWithMarshalingRoutines
import benchmarkcomponent.EventOperations
import benchmarkcomponent.IEvents
import io.github.composefluent.winrt.runtime.EventRegistrationTokenTable
import io.github.composefluent.winrt.runtime.WinRTEvent
import windows.foundation.EventHandler
import windows.foundation.EventRegistrationToken

private class ManagedEvents : IEvents {
    private val intHandlers = EventRegistrationTokenTable.create<EventHandler<Int>>()
    private val doubleHandlers = EventRegistrationTokenTable.create<EventHandler<Double>>()

    override val intPropertyChanged = WinRTEvent<EventHandler<Int>>(
        subscribe = intHandlers::addEventHandler,
        unsubscribe = { token -> intHandlers.removeEventHandler(token) },
    )

    override val doublePropertyChanged = WinRTEvent<EventHandler<Double>>(
        subscribe = doubleHandlers::addEventHandler,
        unsubscribe = { token -> doubleHandlers.removeEventHandler(token) },
    )

    override fun raiseDoubleChanged() {
        doubleHandlers.forEachHandler { handler -> handler(this, 2.2) }
    }

    override fun raiseIntChanged() {
        intHandlers.forEachHandler { handler -> handler(this, 4) }
    }

    override fun addIntPropertyChanged(handler: EventHandler<Int>?): EventRegistrationToken =
        intPropertyChanged.add(handler)

    override fun removeIntPropertyChanged(token: EventRegistrationToken) {
        intPropertyChanged.remove(token)
    }

    override fun addDoublePropertyChanged(handler: EventHandler<Double>?): EventRegistrationToken =
        doublePropertyChanged.add(handler)

    override fun removeDoublePropertyChanged(token: EventRegistrationToken) {
        doublePropertyChanged.remove(token)
    }
}

internal class EventPerf {
    private lateinit var instance: ClassWithMarshalingRoutines
    private var z2 = 0
    private lateinit var instance2: ClassWithMarshalingRoutines
    private var z4 = 0
    private lateinit var events: ManagedEvents
    private lateinit var operations: EventOperations
    private lateinit var handler: EventHandler<Int>
    private lateinit var checkedHandler: EventHandler<Int>

    fun setup() {
        instance = ClassWithMarshalingRoutines()
        handler = { _, value -> z2 = value }
        instance.intPropertyChanged += handler

        instance2 = ClassWithMarshalingRoutines()
        checkedHandler = { sender, value ->
            z4 = if (sender == this) value else value * 3
        }
        instance2.intPropertyChanged += checkedHandler

        events = ManagedEvents()
        operations = EventOperations(events)
        operations.addIntEvent()
    }

    fun cleanup() {
        // Both subscriptions capture this fixture. Remove them before releasing the publishers.
        try {
            instance.nativeObject.use { instance.intPropertyChanged -= handler }
        } finally {
            try {
                instance2.nativeObject.use { instance2.intPropertyChanged -= checkedHandler }
            } finally {
                operations.nativeObject.use { operations.removeIntEvent() }
            }
        }
    }

    fun intEventOverhead(): Any {
        val instance = ClassWithMarshalingRoutines()
        var z = 0
        val handler: EventHandler<Int> = { _, value -> z = value }
        return instance
    }

    fun addMultipleEventsToNewEventSource(): Any {
        val instance = ClassWithMarshalingRoutines()
        var z = 0
        var y = 0.0
        val intHandler: EventHandler<Int> = { _, value -> z = value }
        val doubleHandler: EventHandler<Double> = { _, value -> y = value }
        instance.intPropertyChanged += intHandler
        instance.doublePropertyChanged += doubleHandler
        return instance
    }

    fun addAndInvokeIntEventOnNewEventSource(): Any {
        val instance = ClassWithMarshalingRoutines()
        var z = 0
        val handler: EventHandler<Int> = { _, value -> z = value }
        instance.intPropertyChanged += handler
        instance.raiseIntChanged()
        return instance
    }

    fun addAndInvokeMultipleIntEventsToSameEventSource(): Any {
        val instance = ClassWithMarshalingRoutines()
        var z = 0
        val first: EventHandler<Int> = { _, value -> z = value }
        val second: EventHandler<Int> = { _, value -> z = value * 2 }
        val third: EventHandler<Int> = { _, value -> z = value * 3 }
        instance.intPropertyChanged += first
        instance.intPropertyChanged += second
        instance.intPropertyChanged += third
        instance.raiseIntChanged()
        return instance
    }

    fun invokeIntEvent(): Int {
        instance.raiseIntChanged()
        return z2
    }

    fun invokeIntEventWithSenderCheck(): Int {
        instance2.raiseIntChanged()
        return z4
    }

    fun registerAndRaiseIntAndDouble(source: ClassWithMarshalingRoutines): Int {
        source.intProperty = 1
        var observed = 0
        source.intPropertyChanged += { _, value -> observed += value }
        source.doublePropertyChanged += { _, value -> observed += 16 * value.toInt() }
        source.raiseIntChanged()
        source.raiseDoubleChanged()
        return observed
    }

    fun raiseThreeIntHandlers(source: ClassWithMarshalingRoutines): Int {
        source.intProperty = 1
        var observed = 0
        source.intPropertyChanged += { _, value -> observed += value }
        source.intPropertyChanged += { _, value -> observed += 16 * value }
        source.intPropertyChanged += { _, value -> observed += 256 * value }
        source.raiseIntChanged()
        return observed
    }

    fun nativeIntEventOverhead(): Any = EventOperations(ManagedEvents())

    fun addNativeIntEventToNewEventSource(): Any =
        EventOperations(ManagedEvents()).also(EventOperations::addIntEvent)

    fun addMultipleNativeEventsToNewEventSource(): Any =
        EventOperations(ManagedEvents()).also {
            it.addIntEvent()
            it.addDoubleEvent()
        }

    fun addAndInvokeNativeIntEventOnNewEventSource(): Any =
        EventOperations(ManagedEvents()).also {
            it.addIntEvent()
            it.fireIntEvent()
        }

    fun invokeNativeIntEvent() {
        operations.fireIntEvent()
    }

    fun addAndRemoveNativeIntEventOnNewEventSource(): Any =
        EventOperations(ManagedEvents()).also {
            it.addIntEvent()
            it.removeIntEvent()
        }
}

// Match the thin Native runner's publisher lifetime, including release inside
// the measured operation. The ordinary suite keeps its GC-managed lifetime.
internal fun closedPublisherEventScenarios(): List<BenchmarkScenario> = listOf(
    closedPublisherScenario("RegisterAndRaiseIntAndDouble", 17, EventPerf::registerAndRaiseIntAndDouble),
    closedPublisherScenario("RaiseThreeIntHandlers", 273, EventPerf::raiseThreeIntHandlers),
)

private inline fun closedPublisherScenario(
    name: String, expected: Long, crossinline invoke: (EventPerf, ClassWithMarshalingRoutines) -> Int,
) = referenceValueScenario("ProjectionEventPerf.$name", ::EventPerf, invoke = { session ->
    val source = ClassWithMarshalingRoutines()
    source.nativeObject.use { invoke(session, source) }
}, checksum = Int::toLong, expectedSingleChecksum = expected)

internal fun eventScenarios(): List<BenchmarkScenario> =
    listOf(
        referenceValueScenario("ProjectionEventPerf.RegisterAndRaiseIntAndDouble", ::EventPerf,
            invoke = { it.registerAndRaiseIntAndDouble(ClassWithMarshalingRoutines()) }, checksum = Int::toLong, expectedSingleChecksum = 17),
        referenceValueScenario("ProjectionEventPerf.RaiseThreeIntHandlers", ::EventPerf,
            invoke = { it.raiseThreeIntHandlers(ClassWithMarshalingRoutines()) }, checksum = Int::toLong, expectedSingleChecksum = 273),
        objectScenario("IntEventOverhead") { it.intEventOverhead() },
        newIntEventScenario("AddIntEventToNewEventSource") { instance, handler ->
            instance.intPropertyChanged += handler
        },
        objectScenario("AddMultipleEventsToNewEventSource") { it.addMultipleEventsToNewEventSource() },
        objectScenario("AddAndInvokeIntEventOnNewEventSource") { it.addAndInvokeIntEventOnNewEventSource() },
        objectScenario("AddAndInvokeMultipleIntEventsToSameEventSource") { it.addAndInvokeMultipleIntEventsToSameEventSource() },
        intScenario("InvokeIntEvent") { it.invokeIntEvent() },
        intScenario("InvokeIntEventWithSenderCheck") { it.invokeIntEventWithSenderCheck() },
        newIntEventScenario("AddAndRemoveIntEventOnNewEventSource") { instance, handler ->
            instance.intPropertyChanged += handler
            instance.intPropertyChanged -= handler
        },
        objectScenario("NativeIntEventOverhead") { it.nativeIntEventOverhead() },
        objectScenario("AddNativeIntEventToNewEventSource") { it.addNativeIntEventToNewEventSource() },
        objectScenario("AddMultipleNativeEventsToNewEventSource") { it.addMultipleNativeEventsToNewEventSource() },
        objectScenario("AddAndInvokeNativeIntEventOnNewEventSource") { it.addAndInvokeNativeIntEventOnNewEventSource() },
        voidScenario("InvokeNativeIntEvent") { it.invokeNativeIntEvent() },
        objectScenario("AddAndRemoveNativeIntEventOnNewEventSource") { it.addAndRemoveNativeIntEventOnNewEventSource() },
    )

// Both paths use the same fixture, capture and returned publisher lifetime.
internal inline fun newIntEventScenario(
    method: String,
    crossinline operation: (ClassWithMarshalingRoutines, EventHandler<Int>) -> Unit,
): BenchmarkScenario = objectScenario(method) {
    val instance = ClassWithMarshalingRoutines()
    var z = 0
    val handler: EventHandler<Int> = { _, value -> z = value }
    operation(instance, handler)
    instance
}

private inline fun objectScenario(method: String, crossinline invoke: (EventPerf) -> Any?): BenchmarkScenario =
    referenceObjectScenario("EventPerf.$method", ::EventPerf, EventPerf::setup, invoke, EventPerf::cleanup)

private inline fun intScenario(method: String, crossinline invoke: (EventPerf) -> Int): BenchmarkScenario =
    referenceValueScenario("EventPerf.$method", ::EventPerf, EventPerf::setup, invoke, Int::toLong, EventPerf::cleanup)

private inline fun voidScenario(method: String, crossinline invoke: (EventPerf) -> Unit): BenchmarkScenario =
    referenceVoidScenario("EventPerf.$method", ::EventPerf, EventPerf::setup, invoke, EventPerf::cleanup)
