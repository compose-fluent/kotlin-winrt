package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals

class WinAppHostScopeTest {
    // CsWinRT's UWP host selects system XAML separately from package identity and WASDK deployment.
    @Test
    fun uwp_host_requires_packaged_system_xaml_without_windows_app_sdk() {
        val configuration = WinAppHostConfiguration(
            packageIdentity = WinAppPackageIdentity.Packaged,
            windowsAppSdkDeployment = WindowsAppSdkDeploymentMode.None,
            applicationModel = WinAppApplicationModel.UWP,
            xamlFramework = XamlFramework.UWP,
        )
        assertEquals(null, configuration.windowsAppSdkVersion)
        assertFailsWith<IllegalArgumentException> {
            configuration.copy(packageIdentity = WinAppPackageIdentity.Unpackaged)
        }
        assertFailsWith<IllegalArgumentException> {
            configuration.copy(windowsAppSdkDeployment = WindowsAppSdkDeploymentMode.FrameworkDependent)
        }
        assertFailsWith<IllegalArgumentException> {
            configuration.copy(xamlFramework = XamlFramework.WinUI)
        }
        // Packaged desktop applications remain a distinct supported model.
        assertEquals(WinAppApplicationModel.Desktop,
            WinAppHostConfiguration(WinAppPackageIdentity.Packaged, WindowsAppSdkDeploymentMode.None).applicationModel)
    }

    @Test
    fun non_windows_application_host_fails_explicitly() {
        if (PlatformRuntime.isWindows) {
            return
        }

        assertFailsWith<IllegalStateException> {
            WinAppHostScope.initialize(
                WinAppHostConfiguration(
                    packageIdentity = WinAppPackageIdentity.Unpackaged,
                    windowsAppSdkDeployment = WindowsAppSdkDeploymentMode.None,
                ),
            )
        }
    }
}

/** Runs on a fresh platform thread in each target's test. */
internal fun verifyApplicationHostApartments() {
    // XamlCompiler CppWinRT_AppPass2.tt and CSharpAppPass1.tt use MTA for UWP
    // entries and STA for desktop entries. CsWinRT's AuthoringWuxConsumptionTest
    // uses STA for a desktop WindowsXamlManager island even though it uses UWP XAML.
    val uwp = WinAppHostConfiguration(
        WinAppPackageIdentity.Packaged,
        WindowsAppSdkDeploymentMode.None,
        applicationModel = WinAppApplicationModel.UWP,
        xamlFramework = XamlFramework.UWP,
    )
    FeatureSwitches.clearForTests()
    try {
        val desktop = WinAppHostConfiguration.fromStagedRuntimeAssets(
            WinAppPackageIdentity.Packaged, WindowsAppSdkDeploymentMode.FrameworkDependent,
        )
        assertFailsWith<IllegalStateException> {
            WinAppHostScope.initialize(desktop.copy(packageIdentity = WinAppPackageIdentity.Unpackaged))
        }
        assertFailsWith<IllegalArgumentException> {
            WinAppHostScope.ensureInitialized { throw IllegalArgumentException("configuration") }
        }
        RuntimeScope.singleThreaded {
            assertEquals(ApartmentType.SingleThreaded, RuntimeScope.currentApartmentType)
            // Deployment failed before COM, so selection of a different framework can proceed to COM.
            val conflict = assertFailsWith<IllegalStateException> { WinAppHostScope.initialize(uwp) }
            assertContains(conflict.message.orEmpty(), "SingleThreaded")
            assertContains(conflict.message.orEmpty(), "MultiThreaded")
            // The COM failure must also undo the tentative system XAML choice.
            WinAppHostScope.run(desktop) {
                assertEquals(true, WinAppHostScope.isActive)
                WinAppHostScope.ensureInitialized { error("Already hosted") }.close()
                assertEquals(42, WinAppHostScope.run { 42 })
                assertFailsWith<IllegalStateException> { WinAppHostScope.initialize(desktop) }
            }
            assertEquals(false, WinAppHostScope.isActive)
            assertEquals(ApartmentType.SingleThreaded, RuntimeScope.currentApartmentType)
            val alreadySelected = assertFailsWith<IllegalStateException> { WinAppHostScope.initialize(uwp) }
            assertContains(alreadySelected.message.orEmpty(), "XAML is already initialized for WinUI")
            assertEquals(XamlFramework.WinUI, XamlRuntime.framework)
        }
        assertEquals(null, RuntimeScope.currentApartmentType)
        FeatureSwitches.clearForTests()
        RuntimeScope.multiThreaded {
            assertEquals(ApartmentType.MultiThreaded, RuntimeScope.currentApartmentType)
            WinAppHostScope.initialize(uwp).use {
                val conflict = assertFailsWith<IllegalStateException> {
                    RuntimeScope.initializeSingleThreaded().close()
                }
                assertContains(conflict.message.orEmpty(), "RPC_E_CHANGED_MODE")
            }
            // Closing the host balances only its own initialization, not the enclosing MTA.
            val conflict = assertFailsWith<IllegalStateException> {
                RuntimeScope.initializeSingleThreaded().close()
            }
            assertContains(conflict.message.orEmpty(), "RPC_E_CHANGED_MODE")
        }
        RuntimeScope.initializeSingleThreaded().use {
            val conflict = assertFailsWith<IllegalStateException> {
                WinAppHostScope.initialize(uwp).close()
            }
            assertContains(conflict.message.orEmpty(), "RPC_E_CHANGED_MODE")
            // A failed host releases ownership, and desktop/system-XAML hosting stays STA.
            WinAppHostScope.initialize(uwp.copy(applicationModel = WinAppApplicationModel.Desktop)).use {
                val desktopConflict = assertFailsWith<IllegalStateException> {
                    RuntimeScope.initializeMultiThreaded().close()
                }
                assertContains(desktopConflict.message.orEmpty(), "RPC_E_CHANGED_MODE")
            }
        }
    } finally {
        FeatureSwitches.clearForTests()
        ComWrappersSupport.clearRegistriesForTests()
    }
}
