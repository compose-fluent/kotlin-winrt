package io.github.composefluent.winrt.benchmarks

import benchmarkcomponent.ClassWithMarshalingRoutines
import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic
import kotlin.test.Test
import kotlin.test.assertEquals
import windows.foundation.EventHandler
import windows.foundation.EventRegistrationToken

class ProjectedEventTokenTest {
    @Test
    fun token_removes_the_original_callback_occurrence_from_the_generated_event() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            val publisher = ClassWithMarshalingRoutines()
            try {
                val event = publisher.intPropertyChanged
                val calls = mutableListOf<Int>()
                val first = EventHandler<Int> { _, _ -> calls += 1 }
                val middle = EventHandler<Int> { _, _ -> calls += 2 }
                val a = event.add(first)
                val b = event.add(middle)
                val c = event.add(first)
                publisher.raiseIntChanged()
                assertEquals(listOf(1, 2, 1), calls)
                event.remove(EventRegistrationToken(a.value))
                calls.clear()
                publisher.raiseIntChanged()
                assertEquals(listOf(2, 1), calls)
                event.remove(b)
                event.remove(c)
                calls.clear()
                publisher.raiseIntChanged()
                assertEquals(emptyList(), calls)
            } finally {
                publisher.nativeObject.close()
            }
        }
    }
}
