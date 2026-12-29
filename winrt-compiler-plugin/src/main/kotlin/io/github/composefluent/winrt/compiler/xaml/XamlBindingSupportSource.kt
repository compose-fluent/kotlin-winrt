package io.github.composefluent.winrt.compiler.xaml

import io.github.composefluent.winrt.runtime.XamlFramework
import io.github.composefluent.winrt.metadata.xamlKotlinNamespace
import io.github.composefluent.winrt.metadata.xamlBindingConnectorTypeName
import io.github.composefluent.winrt.metadata.xamlComponentInterfaceNames
import io.github.composefluent.winrt.metadata.xamlTypeName
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

/** SDK roots referenced by emitted page/template and inspection code, independently of
 * the application's selected controls. XAMLC CSharpPagePass2/TypeInfoPass2 own these
 * references; the usual WinMD dependency closure supplies their signatures and bases.
 */
fun xamlCompilerSupportTypeNames(framework: XamlFramework, previewHost: Boolean = false): List<String> =
    framework.xamlComponentInterfaceNames + listOf(
        "Application", "Window", "DataTemplate", "Markup.IDataTemplateComponent", "Markup.IDataTemplateExtension",
        "Markup.XamlBindingHelper", "Markup.XamlMarkupHelper", "Markup.XamlReader",
        "Media.CompositionTarget", "Media.VisualTreeHelper", "Media.Imaging.RenderTargetBitmap", "Media.Animation.Storyboard",
        "Controls.ContentControl", "Controls.ItemsControl", "Controls.Canvas",
        "Media.ScaleTransform", "Automation.AutomationProperties",
        "Controls.TextBox", "Controls.ToggleSwitch", "Controls.ScrollViewer",
        "Controls.Primitives.ToggleButton", "Controls.Primitives.Selector", "Controls.Primitives.RangeBase",
    ).map(framework::xamlTypeName) + listOf(
        "Windows.Graphics.Capture.GraphicsCaptureSession", "Windows.Graphics.Capture.GraphicsCaptureItem",
        "Windows.Graphics.Capture.Direct3D11CaptureFramePool", "Windows.Graphics.Imaging.SoftwareBitmap",
        "Windows.Graphics.DirectX.Direct3D11.IDirect3DDevice", "Windows.Storage.Streams.Buffer",
    ) + when (framework) {
        XamlFramework.UWP -> listOf("Windows.System.DispatcherQueue", "Windows.UI.ViewManagement.ApplicationView", "Windows.UI.Xaml.Hosting.ElementCompositionPreview",
            "Windows.UI.Composition.CompositionVisualSurface", "Windows.UI.Composition.CompositionSurfaceBrush", "Windows.UI.Composition.SpriteVisual") +
            if (previewHost) listOf(framework.xamlTypeName("Controls.Grid")) else emptyList()
        XamlFramework.WinUI -> listOf("Microsoft.UI.Dispatching.DispatcherQueue", "Microsoft.UI.Windowing.OverlappedPresenter") +
            if (previewHost) listOf("Controls.Grid", "Controls.XamlControlsResources").map(framework::xamlTypeName) else emptyList()
    }

/** The three projected interfaces match CSharpPagePass2's generated template binding class. */
internal fun writeXamlBindingSupportSource(root: Path, assemblyName: String? = null, framework: XamlFramework = XamlFramework.WinUI) {
    val connectorInterfaces = framework.xamlComponentInterfaceNames.joinToString(", ") { it.substringAfterLast('.') }
    val bindingConnector = framework.xamlBindingConnectorTypeName.substringAfterLast('.')
    val suffix = assemblyName?.replace(Regex("[^A-Za-z0-9_]"), "_")?.let { "_$it" }.orEmpty()
    val className = "KotlinXamlBindingScopeConnector$suffix"
    val file = root.resolve("io/github/composefluent/winrt/generated/xaml/$className.kt")
    Files.createDirectories(file.parent)
    val pageClassName = "KotlinXamlPageBindingConnector$suffix"
    file.resolveSibling("$pageClassName.kt").writeText("""
        package io.github.composefluent.winrt.generated.xaml

        import io.github.composefluent.winrt.runtime.*
        import ${framework.xamlKotlinNamespace}.markup.*

        // The SDK invokes ordinary Connect and binding Connect independently.
        // Kotlin's native composition owner retains the live page. Forward
        // weakly, as template scopes do, to avoid a COM/managed ownership cycle.
        internal class $pageClassName(owner: WinUIXamlPageBindingOwner) : $connectorInterfaces {
            private val owner = WeakReference(owner)
            override fun connect(connectionId: Int, target: Any?) {
                owner.tryGetTarget()?._kotlinXamlConnectBindings(connectionId, target)
            }
            override fun getBindingConnector(connectionId: Int, target: Any?): IComponentConnector? =
                owner.tryGetTarget()?.asWinRT<$bindingConnector>()?.getBindingConnector(connectionId, target)
        }
    """.trimIndent() + "\n")
    file.writeText("""
        package io.github.composefluent.winrt.generated.xaml

        import io.github.composefluent.winrt.runtime.*
        import ${framework.xamlKotlinNamespace}.*
        import ${framework.xamlKotlinNamespace}.controls.ContainerContentChangingEventArgs
        import ${framework.xamlKotlinNamespace}.markup.*

        @OptIn(InternalWinRTApi::class)
        internal class $className(
            owner: WinUIXamlBindingScopeOwner,
            scopeId: Int,
            target: Any?,
            controlTemplate: Boolean,
            parent: WinUIXamlConnectionState? = null,
        ) : $connectorInterfaces, IDataTemplateComponent, IDataTemplateExtension {
            private val scope = WinUIXamlBindingScope(owner, scopeId)
            private val isControlTemplate = controlTemplate
            private var listening = false

            init {
                val root = requireNotNull(target).asWinRT<FrameworkElement>()
                try {
                    if (scope.attachTemplate(parent, root)) {
                        // The SDK can synchronously close the page at each handoff.
                        scope.setDataRoot(if (controlTemplate) root else root.dataContext)
                        if (!controlTemplate && scope.templateRoot != null) attachDataTemplate(root, target)
                        if (scope.templateRoot != null) XamlBindingHelper.setDataTemplateComponent(root, this)
                    }
                } catch (failure: Throwable) {
                    try { scope.close() } catch (cleanup: Throwable) {
                        if (cleanup !== failure) failure.addSuppressed(cleanup)
                    }
                    throw failure
                }
                // CSharpPagePass2 subscribes Loading only for the file root.
                // Template instances are initialized and recycled by the SDK.
            }

            private fun attachDataTemplate(root: FrameworkElement, target: Any?) {
                connect(scope.scopeId, target)
                if (scope.templateRoot == null) return
                // A copied handler must not pin a recycled template.
                val handler = weakXamlBindingCallback(this, $className::dataContextChanged)
                lateinit var token: windows.foundation.EventRegistrationToken
                scope.trackDataContext(
                    {
                        listening = true
                        try {
                            token = root.dataContextChanged.add(handler)
                        } catch (failure: Throwable) {
                            listening = false
                            throw failure
                        }
                    },
                    {
                        listening = false
                        root.dataContextChanged.remove(token)
                    },
                )
                if (scope.templateRoot != null) DataTemplate.setExtensionInstance(root, this)
            }

            private fun dataContextChanged(sender: FrameworkElement?, args: DataContextChangedEventArgs?) {
                if (!listening) return
                val value = requireNotNull(args).newValue
                if (listening) scope.initialize(value)
            }

            override fun connect(connectionId: Int, target: Any?) {
                // CSharpPagePass2.Connect uses the ControlTemplate connection
                // as the signal that its children have finished connecting.
                val complete = isControlTemplate && connectionId == scope.scopeId
                val element = if (complete) scope.templateRoot ?: return else target
                scope.connect(connectionId, element)
                if (complete) scope.initialize(element)
                if (scope.phaseOf(connectionId) != 0) XamlBindingHelper.suspendRendering(requireNotNull(target).asWinRT<UIElement>())
            }
            override fun getBindingConnector(connectionId: Int, target: Any?): IComponentConnector? =
                if (scope.templateRoot == null) null else if (connectionId == scope.scopeId) this else
                    scope.createConnector(connectionId, target)?.asWinRT<IComponentConnector>()

            override fun processBindings(item: Any?, itemIndex: Int, phase: Int, nextPhase: WinRTOut<Int>) {
                if (phase == 0) {
                    listening = false
                    scope.disconnectDataContext()
                }
                if (phase != 0) scope.phaseTargets(phase).forEach { XamlBindingHelper.resumeRendering(it.asWinRT<UIElement>()) }
                nextPhase.value = scope.processBindings(item, phase)
            }

            override fun processBindings(arg: ContainerContentChangingEventArgs?): Int {
                requireNotNull(arg)
                val next = WinRTOut<Int>()
                processBindings(arg.item, arg.itemIndex, arg.phase.toInt(), next)
                return next.value
            }

            override fun processBinding(phase: UInt): Boolean =
                throw UnsupportedOperationException("Use IDataTemplateComponent.ProcessBindings")
            override fun resetTemplate() = recycle()
            override fun recycle() {
                scope.recycle()
                scope.phasedTargets().forEach { XamlBindingHelper.suspendRendering(it.asWinRT<UIElement>()) }
            }
        }
    """.trimIndent() + "\n")
}
