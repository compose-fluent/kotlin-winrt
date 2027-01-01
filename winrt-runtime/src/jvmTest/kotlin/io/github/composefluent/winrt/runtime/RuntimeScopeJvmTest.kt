package io.github.composefluent.winrt.runtime

import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RuntimeScopeJvmTest {
    @Test
    fun context_token_preserves_live_scalar_output_across_reentry_and_failure() {
        if (!PlatformRuntime.isWindows) return
        runOnFreshPlatformThread {
            RuntimeScope.initializeSingleThreaded().use {
                val token = Context.getContextToken()
                acquireNativeScalarScratchFrame().use { outer ->
                    PlatformAbi.writeInt64(outer.pointer, -1L)
                    val failure = IllegalStateException("context consumer")
                    val thrown = assertFailsWith<IllegalStateException> {
                        WinRTPlatformApi.withContextTokenResult { hr, current ->
                            HResult(hr).requireSuccess()
                            assertEquals(token, current)
                            assertEquals(token, Context.getContextToken())
                            throw failure
                        }
                    }
                    assertSame(failure, thrown)
                    assertEquals(-1L, outer.readInt64())
                }
            }
        }
    }

    @Test
    fun owned_apartment_shares_its_callback_until_the_last_capture_is_released() {
        if (!PlatformRuntime.isWindows) return
        for (initialize in listOf(
            RuntimeScope.Companion::initializeSingleThreaded,
            RuntimeScope.Companion::initializeMultithreaded,
        )) {
            runOnFreshPlatformThread {
                val outer = initialize()
                val inner = initialize()
                val apartment = checkNotNull(currentRuntimeApartment)
                val first = checkNotNull(Context.tryCapture { callback, _ -> callback })
                val second = checkNotNull(Context.tryCapture { callback, _ -> callback })
                try {
                    assertSame(first, second)
                    outer.close()
                    assertSame(apartment, currentRuntimeApartment)
                    first.releaseCapture()
                    assertFalse(second.comPtr.isDisposed)
                    inner.close()
                    assertNull(currentRuntimeApartment)
                    assertFalse(second.comPtr.isDisposed)
                } finally {
                    outer.close()
                    inner.close()
                    second.releaseCapture()
                }
                assertTrue(second.comPtr.isDisposed)
            }
        }
    }

    @Test
    fun externally_initialized_apartment_keeps_ownership_of_its_teardown() {
        if (!PlatformRuntime.isWindows) return
        for ((type, initialize) in listOf(
            ApartmentType.SingleThreaded to RuntimeScope.Companion::initializeSingleThreaded,
            ApartmentType.MultiThreaded to RuntimeScope.Companion::initializeMultithreaded,
        )) {
            runOnFreshPlatformThread {
                assertEquals(KnownHResults.S_OK.value, WinRTPlatformApi.coInitializeExRaw(type))
                try {
                    initialize().use {
                        assertNull(currentRuntimeApartment)
                        Context.tryCapture { callback, _ -> callback.releaseCapture() }
                    }
                    Context.getContextToken()
                } finally {
                    WinRTPlatformApi.coUninitializeRaw()
                }
            }
        }
    }

    @Test
    fun application_model_selects_the_entry_apartment_and_preserves_conflicts() {
        if (!PlatformRuntime.isWindows) return
        runOnFreshPlatformThread(::verifyApplicationHostApartments)
    }

    @Test
    fun application_cleanup_preserves_later_failures_as_suppressed_on_jvm() {
        val first = IllegalStateException("first cleanup failure")
        val second = IllegalArgumentException("second cleanup failure")

        val failure = assertFailsWith<IllegalStateException> {
            closeAllAutoCloseables(
                listOf(
                    AutoCloseable { throw first },
                    AutoCloseable { throw second },
                ),
            )
        }

        assertSame(first, failure)
        assertEquals(listOf(second), failure.suppressed.toList())
    }

    @Test
    fun close_on_another_thread_does_not_release_the_apartment() {
        if (!PlatformRuntime.isWindows) {
            return
        }

        runOnFreshPlatformThread {
            val scope = RuntimeScope.initializeMultithreaded()
            val failure = AtomicReference<Throwable?>()
            val otherThread = Thread {
                failure.set(runCatching { scope.close() }.exceptionOrNull())
            }
            otherThread.start()
            otherThread.join()

            assertIs<IllegalStateException>(failure.get())
            activateJsonObject()
            scope.close()
        }
    }

    @Test
    fun fresh_mta_thread_activates_winrt_and_closes_its_apartment() {
        if (!PlatformRuntime.isWindows) {
            return
        }

        // C++/WinRT init_apartment succeeds before its caller makes ordinary WinRT calls.
        runOnFreshPlatformThread {
            RuntimeScope.initializeMultithreaded().use {
                activateJsonObject()
            }
        }
    }

    @Test
    fun fresh_sta_thread_activates_winrt_and_closes_its_apartment() {
        if (!PlatformRuntime.isWindows) {
            return
        }

        runOnFreshPlatformThread {
            RuntimeScope.initializeSingleThreaded().use {
                activateJsonObject()
            }
        }
    }

    @Test
    fun mta_to_sta_conflict_preserves_the_existing_apartment() {
        if (!PlatformRuntime.isWindows) {
            return
        }

        runOnFreshPlatformThread {
            RuntimeScope.initializeMultithreaded().use {
                activateJsonObject()
                assertChangedMode { RuntimeScope.initializeSingleThreaded() }
                activateJsonObject()
            }
        }
    }

    @Test
    fun sta_to_mta_conflict_preserves_the_existing_apartment() {
        if (!PlatformRuntime.isWindows) {
            return
        }

        runOnFreshPlatformThread {
            RuntimeScope.initializeSingleThreaded().use {
                activateJsonObject()
                assertChangedMode { RuntimeScope.initializeMultithreaded() }
                activateJsonObject()
            }
        }
    }

    @Test
    fun virtual_thread_is_rejected_before_com_initialization() {
        val failure = AtomicReference<Throwable?>()
        val virtualThread = Thread.ofVirtual().start {
            failure.set(runCatching { RuntimeScope.initializeMultithreaded() }.exceptionOrNull())
        }
        virtualThread.join()

        assertIs<IllegalStateException>(failure.get())
    }

    @Test
    fun application_host_is_unique_and_can_be_reacquired_after_close() {
        if (!PlatformRuntime.isWindows) {
            return
        }

        val failure = AtomicReference<Throwable?>()
        val worker = Thread {
            var first: WinAppHostScope.Scope? = null
            try {
                val configuration = WinAppHostConfiguration(
                    packageIdentity = WinAppPackageIdentity.Unpackaged,
                    windowsAppSdkDeployment = WindowsAppSdkDeploymentMode.None,
                )
                first = WinAppHostScope.initialize(configuration)
                assertFailsWith<IllegalStateException> {
                    WinAppHostScope.initialize(configuration)
                }
                first.close()
                first = null
                WinAppHostScope.initialize(configuration).close()
            } catch (error: Throwable) {
                failure.set(error)
            } finally {
                first?.let { runCatching { it.close() } }
            }
        }
        worker.start()
        worker.join()

        assertNull(failure.get())
    }

    private fun activateJsonObject() {
        WinRTRuntime.activateInstance("Windows.Data.Json.JsonObject").getOrThrow().use { instance ->
            assertEquals("Windows.Data.Json.JsonObject", instance.getRuntimeClassName())
        }
    }

    private fun assertChangedMode(initialize: () -> RuntimeScope) {
        val result = runCatching(initialize)
        val failure = result.exceptionOrNull()
        if (failure == null) {
            result.getOrThrow().close()
            throw AssertionError("CoInitializeEx unexpectedly accepted a conflicting apartment type.")
        }
        val error = assertIs<IllegalStateException>(failure)
        kotlin.test.assertContains(error.message.orEmpty(), "different COM apartment")
        kotlin.test.assertContains(error.message.orEmpty(), "0x80010106")
    }

    private fun runOnFreshPlatformThread(block: () -> Unit) {
        val failure = AtomicReference<Throwable?>()
        val worker = Thread {
            try {
                block()
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        worker.start()
        worker.join(30_000)
        assertFalse(worker.isAlive, "Timed out while running a WinRT apartment test on a platform thread.")
        failure.get()?.let { error ->
            throw AssertionError("WinRT apartment test failed on its platform thread.", error)
        }
    }
}
