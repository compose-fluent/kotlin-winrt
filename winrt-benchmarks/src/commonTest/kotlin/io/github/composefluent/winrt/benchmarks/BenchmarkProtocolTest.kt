package io.github.composefluent.winrt.benchmarks

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BenchmarkProtocolTest {
    // Matches cppwinrt/Program.cpp run_scenario: fixed work skips both calibration
    // passes and includes one correctness operation before the exact batch sequence.
    @Test
    fun fixedWorkExecutesOnlyRequestedBatchesAndClosesScenario() {
        for (warmupRounds in listOf(0, 2)) {
            for (iterations in listOf(7, 100_001)) {
                val batches = mutableListOf<Int>()
                var closed = false
                val scenario = BenchmarkScenario("FixedWork", 3L) {
                    PreparedBenchmarkScenario(
                        runBatch = { count -> batches.add(count); count * 3L },
                        cleanup = { closed = true },
                    )
                }
                val result = runBenchmarkSuite(
                    arrayOf("--fixed-work", "--iterations", iterations.toString(),
                        "--warmup-rounds", warmupRounds.toString(), "--measurement-rounds", "3"),
                    listOf(scenario),
                ).single()
                assertEquals(listOf(1) + List(warmupRounds + 3) { iterations }, batches)
                assertTrue(closed)
                assertTrue(result.fixedWork)
                assertEquals(iterations, result.iterations)
                assertEquals(warmupRounds, result.actualWarmupRounds)
                assertEquals(1L, result.validationOperations)
                assertEquals(0L, result.calibrationOperations)
                assertEquals(warmupRounds.toLong() * iterations, result.warmupOperations)
                assertEquals(3L * iterations, result.measurementOperations)
            }
        }
    }

    @Test
    fun adaptiveResultsAccountForEveryDiscardedCalibrationOperation() {
        var operations = 0L
        val scenario = BenchmarkScenario("AdaptiveWork", 1L) {
            PreparedBenchmarkScenario(runBatch = { count -> operations += count; count.toLong() })
        }
        val result = runBenchmarkSuite(
            arrayOf("--warmup-rounds", "0", "--measurement-rounds", "2", "--iterations", "100000"),
            listOf(scenario),
        ).single()
        assertFalse(result.fixedWork)
        assertEquals(200_000L, result.calibrationOperations)
        assertEquals(0L, result.warmupOperations)
        assertEquals(200_000L, result.measurementOperations)
        assertEquals(operations, result.validationOperations + result.calibrationOperations +
            result.warmupOperations + result.measurementOperations)
    }

    @Test
    fun fixedWorkStillRejectsAnInvalidMeasuredChecksumAndClosesScenario() {
        var calls = 0
        var closed = false
        val scenario = BenchmarkScenario("InvalidFixedWork", 1L) {
            PreparedBenchmarkScenario(
                runBatch = { count -> if (++calls == 1) 1L else count + 1L },
                cleanup = { closed = true },
            )
        }
        assertFailsWith<IllegalStateException> {
            runBenchmarkSuite(arrayOf("--fixed-work", "--warmup-rounds", "0"), listOf(scenario))
        }
        assertEquals(2, calls)
        assertTrue(closed)
    }

    @Test
    fun nativeGcDiagnosticsRemainOptInAndPreservePendingCleanup() {
        assertFalse(parseBenchmarkOptions(emptyArray()).nativeGcDiagnostics)
        assertTrue(parseBenchmarkOptions(arrayOf("--native-gc-diagnostics")).nativeGcDiagnostics)
        val snapshot = BenchmarkNativeGcSnapshot(1, 20, 5, null, 100, 40, 3, 8)
        assertTrue(snapshot.toJson().contains("\"cleanupNs\":null"))
        assertTrue(snapshot.toJson().contains("\"epoch\":1"))
    }

    @Test
    fun memoryDiagnosticsValidateWorkAndKeepUnavailableAllocationExplicit() {
        assertTrue(parseBenchmarkOptions(arrayOf("--memory")).memory)
        var operations = 0
        val prepared = PreparedBenchmarkScenario(runBatch = { count -> operations += count; count * 7L })
        val measured = measureBenchmarkMemory(prepared, 10, 70)
        assertEquals(10, operations)
        assertEquals(10, measured.operations)
        assertTrue(measured.heapBeforeBytes >= 0)
        assertTrue(measured.heapAfterBytes >= 0)
        assertFailsWith<IllegalStateException> { measureBenchmarkMemory(prepared, 1, 99) }
        assertTrue(BenchmarkMemoryResult(1, null, "unavailable", 20, 10).toJson()
            .contains("\"allocatedBytes\":null"))
    }

    @Test
    fun memoryModeClosesTheFixtureAfterItsExtraBatch() {
        val batches = mutableListOf<Int>()
        var closes = 0
        val scenario = BenchmarkScenario("RetainedFixture", 1L) {
            PreparedBenchmarkScenario(
                runBatch = { n -> check(closes == 0); batches.add(n); n.toLong() },
                cleanup = { closes++ },
            )
        }
        val result = runBenchmarkSuite(
            arrayOf("--fixed-work", "--warmup-rounds", "0", "--measurement-rounds", "1",
                "--iterations", "7", "--memory"), listOf(scenario),
        ).single()
        assertEquals(listOf(1, 7, 7), batches)
        assertEquals(1, closes)
        val memory = checkNotNull(result.memory)
        assertTrue(checkNotNull(memory.heapAfterScenarioCloseBytes) >= 0)
        assertTrue(memory.toJson().contains("\"heapAfterScenarioCloseBytes\":${memory.heapAfterScenarioCloseBytes}"))
    }

    @Test
    fun parsesSharedRunnerOptions() {
        assertEquals(
            BenchmarkOptions(
                warmupRounds = 2,
                measurementRounds = 4,
                iterations = 128,
                outputPath = "result.jsonl",
                filter = setOf(
                    "QueryInterfacePerf.QueryDefaultInterface",
                    "ReflectionPerf.ExecuteMarshalingForString",
                ),
                listScenarios = true,
            ),
            parseBenchmarkOptions(
                arrayOf(
                    "--warmup-rounds",
                    "2",
                    "--measurement-rounds",
                    "4",
                    "--iterations",
                    "128",
                    "--output",
                    "result.jsonl",
                    "--filter",
                    "QueryInterfacePerf.QueryDefaultInterface,ReflectionPerf.ExecuteMarshalingForString",
                    "--list-scenarios",
                ),
            ),
        )
    }

    @Test
    fun rejectsInvalidIterationCount() {
        assertFailsWith<IllegalStateException> {
            parseBenchmarkOptions(arrayOf("--iterations", "0"))
        }
    }

    @Test
    fun calculatesMedianAndNearestRankP95() {
        val odd = listOf(1.0, 2.0, 3.0, 4.0, 100.0)
        val even = listOf(1.0, 2.0, 3.0, 4.0)

        assertEquals(3.0, median(odd))
        assertEquals(2.5, median(even))
        assertEquals(100.0, nearestRankPercentile(odd, 0.95))
    }

    @Test
    fun adaptiveWarmupWaitsForOperationAndTimeThresholdsThenSettles() {
        val warmup = BenchmarkWarmup(minimumRounds = 2)

        repeat(499) {
            assertTrue(warmup.shouldContinue)
            warmup.recordBatch(iterations = 1_000, elapsedNs = 1_000_000L)
        }
        assertTrue(warmup.shouldContinue)
        warmup.recordBatch(iterations = 1_000, elapsedNs = 1_000_000L)
        repeat(4) {
            assertTrue(warmup.shouldContinue)
            warmup.recordBatch(iterations = 1_000, elapsedNs = 1_000_000L)
        }
        assertTrue(warmup.shouldContinue)
        warmup.recordBatch(iterations = 1_000, elapsedNs = 1_000_000L)

        assertFalse(warmup.shouldContinue)
        assertEquals(505, warmup.rounds)
        assertEquals(505_000L, warmup.operations)
    }

    @Test
    fun adaptiveWarmupCapsSlowScenariosByElapsedTime() {
        val warmup = BenchmarkWarmup(minimumRounds = 2)

        repeat(10) {
            warmup.recordBatch(iterations = 1, elapsedNs = 100_000_000L)
        }
        repeat(5) {
            assertTrue(warmup.shouldContinue)
            warmup.recordBatch(iterations = 1, elapsedNs = 100_000_000L)
        }

        assertFalse(warmup.shouldContinue)
        assertEquals(15, warmup.rounds)
        assertEquals(15L, warmup.operations)
    }

    @Test
    fun zeroWarmupRoundsDisableBenchmarkWarmup() {
        val warmup = BenchmarkWarmup(minimumRounds = 0)

        assertFalse(warmup.shouldContinue)
        assertEquals(0, warmup.rounds)
    }
}
