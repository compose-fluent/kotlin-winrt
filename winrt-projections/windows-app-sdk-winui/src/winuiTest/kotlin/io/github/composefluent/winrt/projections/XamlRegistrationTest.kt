package io.github.composefluent.winrt.projections

import io.github.composefluent.winrt.runtime.IWinRTObject
import io.github.composefluent.winrt.runtime.WinAppHostConfiguration
import io.github.composefluent.winrt.runtime.WinAppHostScope
import io.github.composefluent.winrt.runtime.WinAppPackageIdentity
import io.github.composefluent.winrt.runtime.WindowsAppSdkDeployment
import io.github.composefluent.winrt.runtime.WindowsAppSdkDeploymentMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import microsoft.ui.composition.CompositionColorBrush
import microsoft.ui.composition.SpriteVisual
import microsoft.ui.dispatching.DispatcherQueueController
import microsoft.ui.xaml.DependencyProperty
import microsoft.ui.xaml.controls.Button
import microsoft.ui.xaml.hosting.ElementCompositionPreview
import microsoft.ui.xaml.hosting.WindowsXamlManager
import microsoft.ui.xaml.register
import microsoft.ui.xaml.registerAttached

class XamlRegistrationTest {
    @Test fun registerPropertiesAndCreateVisualsInXamlHost() {
        // Standalone projection tests do not deploy the Windows App SDK. The
        // KMP sample exercises the same contracts in both staged application hosts.
        val root = WindowsAppSdkDeployment.discoverRuntimeAssetsRoot()
        if (root == null || !SystemFileSystem.exists(Path(root, "windows-app-sdk.properties"))) {
            println("XAML integration needs staged Windows App SDK assets")
            return
        }
        val configuration = WinAppHostConfiguration.fromStagedRuntimeAssets(
            WinAppPackageIdentity.Unpackaged, WindowsAppSdkDeploymentMode.FrameworkDependent, root,
        )
        WinAppHostScope.initialize(configuration).use {
            assertNotNull(DispatcherQueueController.createOnCurrentThread()).withReference { queue ->
                try {
                    assertNotNull(WindowsXamlManager.initializeForCurrentThread()).useOwned {
                        Button().withReference { button ->
                            verifyRegistration(button)
                            verifyComposition(button)
                        }
                    }
                } finally {
                    queue.shutdownQueue()
                }
            }
        }
        println("XAML registration and composition passed")
    }

    private fun verifyRegistration(button: Button) {
        val label: DependencyProperty = DependencyProperty.register<Button, String>("TestLabel", "initial") { args ->
            tag = args.newValue
        }
        assertEquals("initial", button.getValue(label))
        button.setValue(label, "updated")
        assertEquals("updated", button.tag)
        val attached: DependencyProperty = DependencyProperty.registerAttached<Button, String>("TestHint") { args ->
            setValue(label, args.newValue)
        }
        button.setValue(attached, "attached")
        assertEquals("attached", button.tag)
        val empty = DependencyProperty.register<Button, String>("TestEmpty")
        assertNull(button.getValue(empty))
    }

    private fun verifyComposition(button: Button) {
        ElementCompositionPreview.getElementVisual(button).withReference { backing ->
            backing.compositor.withReference { compositor ->
                compositor.createSpriteVisual().useOwned { visual: SpriteVisual ->
                    compositor.createColorBrush().useOwned { brush: CompositionColorBrush ->
                        visual.brush = brush
                        assertEquals(brush, visual.brush)
                        visual.brush = null
                    }
                }
            }
        }
    }

    private inline fun <T> T.useOwned(block: (T) -> Unit) where T : IWinRTObject, T : AutoCloseable {
        withReference { it.use(block) }
    }

    // Keep the last COM release on the XAML thread before dismantling its queue.
    private inline fun <T : IWinRTObject> T.withReference(block: (T) -> Unit) {
        nativeObject.use { block(this) }
    }
}
