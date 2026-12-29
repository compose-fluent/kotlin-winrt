package io.github.composefluent.winrt.benchmarks

import io.github.composefluent.winrt.runtime.assertCodeLengths
import kotlin.test.Test

class BenchmarkPerformanceInvariantsJvmTest {
    @Test
    fun fusedNullableInspectableCallsFitMaxInlineSize() {
        assertCodeLengths(
            "benchmarkcomponent.ClassWithMarshalingRoutines", 35,
            "setNewTypeErasedNullableObject", "setBoxedDelegate", "getWeakReference",
        )
        assertCodeLengths("benchmarkcomponent.ClassWithMultipleInterfaces", 35, "setDefaultObjectProperty")
    }

    @Test
    fun asyncTailCallsStaySmall() {
        assertCodeLengths(
            "io.github.composefluent.winrt.benchmarks.AsyncPerf", 64,
            "complete", "yieldComplete", "returnValue", "yieldReturn",
        )
    }
}
