package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame

class RuntimeScopeTest {
    @Test
    fun multithreaded_scope_initializes_runtime() {
        if (!PlatformRuntime.isWindows) {
            val failure = assertFailsWith<WinRTRuntimeException> {
                RuntimeScope.initializeMultiThreaded()
            }
            assertIs<WinRTUnsupportedOperationException>(failure)
            return
        }
        val scope = RuntimeScope.initializeMultiThreaded()
        scope.close()
        scope.close()
    }

    @Test
    fun non_windows_runtime_initialization_reports_unsupported() {
        if (PlatformRuntime.isWindows) {
            return
        }

        assertEquals(KnownHResults.E_NOTSUPPORTED, ComRuntime.initializeMultithreaded())
        assertEquals(KnownHResults.E_NOTSUPPORTED, WinRTRuntime.initializeMultithreaded())
    }

    @Test
    fun same_apartment_scope_can_be_nested_without_shared_cleanup() {
        if (!PlatformRuntime.isWindows) {
            return
        }

        val outer = RuntimeScope.initializeMultiThreaded()
        try {
            val inner = RuntimeScope.initializeMultiThreaded()
            inner.close()
            inner.close()
        } finally {
            outer.close()
        }
    }

    @Test
    fun none_deployment_does_not_acquire_an_owner() {
        assertNull(
            WindowsAppSdkDeployment.initialize(
                WindowsAppSdkDeploymentConfiguration(
                    mode = WindowsAppSdkDeploymentMode.None,
                    packageIdentity = WinAppPackageIdentity.Packaged,
                ),
            ),
        )
    }

    @Test
    fun sdk_versions_pack_unsigned_components_without_truncation() {
        assertEquals(WindowsAppSdkVersion(0x10008, null, 0x0001000800000000L), WindowsAppSdkVersion.of(1, 8))
        assertEquals(WindowsAppSdkVersion(0x10008, "preview", 0x00020003ffff0004L),
            WindowsAppSdkVersion.of(1, 8, 2, 3, 65535, 4, "preview"))
        assertEquals(-1L, WindowsAppSdkVersion.of(1, 8, 65535, 65535, 65535, 65535).minVersion)
        assertFailsWith<IllegalArgumentException> { WindowsAppSdkVersion.of(-1, 0) }
        assertFailsWith<IllegalArgumentException> { WindowsAppSdkVersion.of(1, 65536) }
        assertFailsWith<IllegalArgumentException> { WindowsAppSdkVersion.of(1, 8, minBuild = -1) }
        assertFailsWith<IllegalArgumentException> { WindowsAppSdkVersion.of(1, 8, minRevision = 65536) }
    }

    @Test
    fun cleanup_preserves_first_failure_and_suppresses_later_failures() {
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
    }

    @Test
    fun externally_initialized_deployment_has_one_releasable_owner() {
        if (!PlatformRuntime.isWindows) {
            return
        }

        val configuration = WindowsAppSdkDeploymentConfiguration(
            mode = WindowsAppSdkDeploymentMode.ExternallyInitialized,
            packageIdentity = WinAppPackageIdentity.Unpackaged,
        )
        val first = WindowsAppSdkDeployment.initialize(configuration)
        checkNotNull(first)
        try {
            assertFailsWith<IllegalStateException> {
                WindowsAppSdkDeployment.initialize(configuration)
            }
        } finally {
            first.close()
            first.close()
        }

        WindowsAppSdkDeployment.initialize(configuration)?.close()
    }
}
