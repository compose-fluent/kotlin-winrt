package io.github.composefluent.winrt.benchmarks

// Match the C++/WinRT STA worker's COWAIT_DISPATCH_CALLS | COWAIT_DISPATCH_WINDOW_MESSAGES.
internal const val nonAgileWorkerWaitFlags: Int = 0x08 or 0x10

internal interface NonAgileObjectPerf : AutoCloseable {
    fun constructAndQueryNonAgileObject()

    fun constructNonAgileObject()
}

internal expect fun createNonAgileObjectPerf(): NonAgileObjectPerf

internal fun nonAgileObjectScenarios(create: () -> NonAgileObjectPerf = ::createNonAgileObjectPerf): List<BenchmarkScenario> =
    listOf(
        nonAgileObjectScenario("ConstructAndQueryNonAgileObject", create) {
            it.constructAndQueryNonAgileObject()
        },
        nonAgileObjectScenario("ConstructNonAgileObject", create) {
            it.constructNonAgileObject()
        },
    )

private inline fun nonAgileObjectScenario(
    method: String,
    crossinline create: () -> NonAgileObjectPerf,
    crossinline invoke: (NonAgileObjectPerf) -> Unit,
): BenchmarkScenario =
    BenchmarkScenario("NonAgileObjectPerf.$method", 1) {
        val benchmark = create()
        PreparedBenchmarkScenario(
            runBatch = { iterations ->
                repeat(iterations) { invoke(benchmark) }
                iterations.toLong()
            },
            cleanup = benchmark::close,
        )
    }
