package io.github.composefluent.winrt.runtime

/**
 * Owns one successful COM apartment initialization on the creating thread.
 *
 * This mirrors C++/WinRT `init_apartment`: a scope is created only after
 * `CoInitializeEx` succeeds and closing it performs exactly one matching
 * `CoUninitialize`.
 */
class RuntimeScope private constructor(
    private val ownerThread: Long,
) : AutoCloseable {
    private var closed = false

    override fun close() {
        check(platformCurrentThreadToken() == ownerThread) {
            "RuntimeScope must be closed on its creating thread."
        }
        if (closed) {
            return
        }
        closed = true
        PlatformRuntimeInitialization.uninitializeCom()
    }

    companion object {
        fun initializeSingleThreaded(): RuntimeScope =
            initialize(ApartmentType.SingleThreaded)

        fun initializeMultiThreaded(): RuntimeScope =
            initialize(ApartmentType.MultiThreaded)

        @Deprecated("Use initializeMultiThreaded() or multiThreaded { ... }", ReplaceWith("initializeMultiThreaded()"))
        fun initializeMultithreaded(): RuntimeScope = initializeMultiThreaded()

        inline fun <R> singleThreaded(block: (RuntimeScope) -> R): R = initializeSingleThreaded().use(block)

        inline fun <R> multiThreaded(block: (RuntimeScope) -> R): R = initializeMultiThreaded().use(block)

        /** Null when this runtime does not own the thread's original COM initialization. */
        val currentApartmentType: ApartmentType? get() = currentRuntimeApartment?.type

        private fun initialize(apartmentType: ApartmentType): RuntimeScope {
            check(!platformCurrentThreadIsVirtual()) {
                "RuntimeScope cannot initialize a COM apartment on a JVM virtual thread."
            }
            val comResult = PlatformRuntimeInitialization.initializeCom(apartmentType)
            if (comResult == KnownHResults.RPC_E_CHANGED_MODE) {
                val existing = currentApartmentType?.let { " ($it)" }.orEmpty()
                error(
                    "CoInitializeEx requested $apartmentType but this thread already has a different " +
                        "COM apartment$existing (RPC_E_CHANGED_MODE, $comResult).",
                )
            }
            comResult.requireSuccess("CoInitializeEx")
            return RuntimeScope(platformCurrentThreadToken())
        }
    }
}
