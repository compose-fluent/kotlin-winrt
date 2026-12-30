package io.github.composefluent.winrt.samples.kmp.library

import windows.foundation.EventRegistrationToken
import io.github.composefluent.winrt.samples.kmp.base.WinUIKmpBaseLibrarySample
import microsoft.ui.dispatching.DispatcherQueue
import microsoft.ui.dispatching.DispatcherQueueHandler
import microsoft.ui.dispatching.DispatcherQueueTimer
import microsoft.ui.xaml.Application
import microsoft.ui.xaml.DependencyProperty
import microsoft.ui.xaml.FocusState
import microsoft.ui.xaml.FrameworkElement
import microsoft.ui.xaml.LaunchActivatedEventArgs
import microsoft.ui.xaml.ResourceDictionary
import microsoft.ui.xaml.Window
import microsoft.ui.xaml.automation.AutomationProperties
import microsoft.ui.xaml.automation.peers.AccessibilityView
import microsoft.ui.xaml.automation.peers.AutomationNavigationDirection
import microsoft.ui.xaml.automation.peers.AutomationPeer
import microsoft.ui.xaml.automation.peers.AutomationPeerAnnotation
import microsoft.ui.xaml.automation.peers.FrameworkElementAutomationPeer
import microsoft.ui.xaml.automation.peers.PatternInterface
import microsoft.ui.xaml.controls.Button
import microsoft.ui.xaml.controls.Canvas
import microsoft.ui.xaml.controls.ContentControl
import microsoft.ui.xaml.controls.Grid
import microsoft.ui.xaml.controls.Panel
import microsoft.ui.xaml.controls.SwapChainPanel
import microsoft.ui.xaml.controls.TextBox
import microsoft.ui.xaml.controls.XamlControlsResources
import microsoft.ui.xaml.controls.canvasLeft
import microsoft.ui.xaml.controls.canvasTop
import microsoft.ui.xaml.dependencyProperty
import microsoft.ui.xaml.getValueOrDefault
import microsoft.ui.xaml.getValueOrNull
import microsoft.ui.xaml.getWinRTOrNull
import microsoft.ui.xaml.hosting.ElementCompositionPreview
import microsoft.ui.xaml.nullableDependencyProperty
import microsoft.ui.xaml.register
import microsoft.ui.xaml.registerAttached
import windows.system.display.DisplayRequest
import kotlin.time.Duration.Companion.milliseconds
import windows.foundation.Point
import windows.foundation.Rect
import windows.foundation.Size
import windows.foundation.TypedEventHandler

object WinUIKmpLibrarySample {
    private var activeApplication: WinUIKmpLibraryApp? = null

    fun start() {
        Application.start {
            println("winui-kmp-library: application callback invoked")
            activeApplication = WinUIKmpLibraryApp()
            println("winui-kmp-library: application created")
        }
        activeApplication?.close()
        activeApplication = null
    }

    @Suppress("unused")
    private fun launcherProjectionCompileSmoke() {
        WinUIKmpBaseLibrarySample.launcherProjectionCompileSmoke()
        DisplayRequest().requestActive()
        DisplayRequest().requestRelease()
    }
}

class WinUIKmpLibraryApp : Application(), AutoCloseable {
    private var activeWindow: Window? = null
    private val activeEventTokens = mutableListOf<EventRegistrationToken>()
    private var activeTimer: DispatcherQueueTimer? = null
    private var activeTimerToken: EventRegistrationToken? = null
    private var focusSmokeCompleted = false
    private var timerSmokeCompleted = false

    public override fun onLaunched(args: LaunchActivatedEventArgs?) {
        launchWithResources()
    }

    override fun close() {
        activeWindow = null
        activeTimer?.stop()
        activeTimerToken?.let { token ->
            activeTimer?.tick?.remove(token)
        }
        activeTimerToken = null
        activeTimer = null
        activeEventTokens.clear()
        focusSmokeCompleted = false
        timerSmokeCompleted = false
    }

    private fun launchWithResources() {
        if (WinUIKmpSamplePlatform.option("kotlin.winrt.samples.timerSmoke")) {
            println("winui-kmp-library: timer smoke using current thread dispatcher")
            runTimerSmoke(checkNotNull(DispatcherQueue.getForCurrentThread()))
            return
        }
        installXamlControlsResources()
        launchCore()
    }

    private fun installXamlControlsResources() {
        if (WinUIKmpSamplePlatform.option("kotlin.winrt.samples.skipXamlControlsResources")) {
            println("winui-kmp-library: install resources skipped")
            return
        }
        println("winui-kmp-library: install resources dictionary")
        val resources = checkNotNull(this.resources)
        println("winui-kmp-library: install resources merged dictionaries")
        val mergedDictionaries = resources.mergedDictionaries
        println("winui-kmp-library: install resources create controls resources")
        val controlsResources = loadXamlControlsResources()
        println("winui-kmp-library: install resources add")
        mergedDictionaries.add(controlsResources)
        println("winui-kmp-library: install resources done")
    }

    private fun loadXamlControlsResources(): ResourceDictionary {
        return XamlControlsResources()
    }

    private fun launchCore() {
        val window = Window()
        println("winui-kmp-library: window created")
        val panel = Canvas()
        println("winui-kmp-library: canvas created")
        val button = Button()
        println("winui-kmp-library: button created")
        val textBox = TextBox()
        println("winui-kmp-library: textBox created")
        val includeLocalAuthoredContent = !WinUIKmpSamplePlatform.option("kotlin.winrt.samples.skipLocalAuthoredContent")
        val localGridHost = if (includeLocalAuthoredContent) {
            WinUIKmpLocalGridHostPanel(panel).also {
                println("winui-kmp-library: local authored grid host created")
            }
        } else {
            println("winui-kmp-library: local authored grid host skipped")
            null
        }
        val localControl = if (includeLocalAuthoredContent) {
            WinUIKmpLocalContentControl().also {
                println("winui-kmp-library: local authored control created")
            }
        } else {
            println("winui-kmp-library: local authored control skipped")
            null
        }
        val localPanel = if (includeLocalAuthoredContent) {
            WinUIKmpLocalPanel().also {
                println("winui-kmp-library: local authored panel created")
            }
        } else {
            println("winui-kmp-library: local authored panel skipped")
            null
        }

        button.content = "KMP library WinUI"
        println("winui-kmp-library: button content set")
        check(button.content == "KMP library WinUI") {
            "Button.content did not round-trip assigned string: ${button.content}"
        }
        println("winui-kmp-library: button content round-trip")
        button.content = null
        check(button.content == null) {
            "Button.content did not round-trip cleared null content: ${button.content}"
        }
        println("winui-kmp-library: button null content round-trip")
        button.content = "KMP library WinUI"
        textBox.text = "initial"
        println("winui-kmp-library: textBox initial text set")
        if (localControl != null) {
            localControl.content = "Local authored control"
            check(localControl.sampleText == null && localControl.title == "")
            localControl.sampleText = "local metadata"
            check(localControl.title == "local metadata") {
                "Local authored DependencyProperty did not round-trip: ${localControl.sampleText}"
            }
            localControl.title = "updated"
            check(localControl.sampleText == "updated")
            localControl.sampleText = null
            val property = WinUIKmpLocalContentControl.SampleTextProperty
            check(localControl.getValueOrNull<String>(property) == null)
            check(localControl.getValueOrDefault(property, "fallback") == "fallback")
            localControl.linkedButton = button
            check(localControl.tag === button && localControl.linkedButton === button)
            localControl.linkedButton = null
            check(localControl.tag == null)
            val resources = checkNotNull(localControl.resources)
            resources["SampleLabel"] = "local metadata"
            localControl.sampleText = resources.getWinRTOrNull<String>("SampleLabel")
            check(localControl.sampleText == "local metadata" && resources.getWinRTOrNull<Int>("SampleLabel") == null)
            check(resources.getWinRTOrNull<String>("MissingLabel") == null)
            val label = DependencyProperty.register<WinUIKmpLocalContentControl, String>("Label", "initial") { args ->
                tag = args.newValue
            }
            check(localControl.getValue(label) == "initial")
            localControl.setValue(label, "changed")
            check(localControl.tag == "changed")
            localControl.tag = null
            val attached = DependencyProperty.registerAttached<WinUIKmpLocalContentControl, String>("Annotation") { args ->
                check(getValue(args.property) == args.newValue)
                check(args.newValue == "attached")
            }
            button.setValue(attached, "attached")
            check(button.getValue(attached) == "attached")
            val compositor = ElementCompositionPreview.getElementVisual(button).compositor
            compositor.createSpriteVisual().use { visual ->
                compositor.createColorBrush().use { brush ->
                    visual.brush = brush
                    check(visual.brush == brush)
                    visual.brush = null
                }
            }
            println("winui-kmp-library: local authored dependency property round-trip")
        } else {
            println("winui-kmp-library: local authored dependency property skipped")
        }
        println("winui-kmp-library: resolving canvas children")
        val children = panel.children
        println("winui-kmp-library: canvas children resolved size=${children.size}")
        println("winui-kmp-library: adding button to canvas")
        children.add(button)
        println("winui-kmp-library: button added")
        println("winui-kmp-library: adding textBox to canvas")
        children.add(textBox)
        println("winui-kmp-library: textBox added")
        if (localControl != null) {
            println("winui-kmp-library: adding local authored control to canvas")
            children.add(localControl)
            println("winui-kmp-library: local authored control added")
        }
        if (localPanel != null) {
            println("winui-kmp-library: adding local authored panel to canvas")
            children.add(localPanel)
            println("winui-kmp-library: local authored panel added")
        }
        check(children[0] is Button) {
            "Canvas.children[0] did not recover the Button runtime-class wrapper: ${children[0]?.let { it::class.qualifiedName }}"
        }
        println("winui-kmp-library: child runtime class recovered")
        button.canvasLeft = 24.0
        Canvas.setTop(button, 12.0)
        check(Canvas.getLeft(button) == 24.0 && button.canvasTop == 12.0) {
            "Canvas attached positioning did not round-trip"
        }
        println("winui-kmp-library: canvas attached positioning set")
        AutomationProperties.setAccessibilityView(button, AccessibilityView.Raw)
        println("winui-kmp-library: detached automation accessibility view set")
        button.clearValue(checkNotNull(AutomationProperties.accessibilityViewProperty) {
            "AutomationProperties.accessibilityViewProperty was not available."
        })
        println("winui-kmp-library: detached automation accessibility view cleared")
        if (!WinUIKmpSamplePlatform.option("kotlin.winrt.samples.skipWindowContent")) {
            window.content = localGridHost ?: panel
            println("winui-kmp-library: window content set")
        } else {
            println("winui-kmp-library: window content skipped")
        }
        if (localPanel != null && !WinUIKmpSamplePlatform.option("kotlin.winrt.samples.skipAutomationPeerSmoke")) {
            val localPanelPeer = checkNotNull(FrameworkElementAutomationPeer.createPeerForElement(localPanel))
            check(WinUIKmpLocalPanel.createAutomationPeerCalls == 1) {
                "Local authored Panel OnCreateAutomationPeer was not dispatched; calls=${WinUIKmpLocalPanel.createAutomationPeerCalls}, peer=$localPanelPeer"
            }
            println("winui-kmp-library: local authored panel automation peer override dispatched")
            localPanelPeer.getPeerFromPoint(Point(24f, 24f))
            val peerPoint = WinUIKmpLocalAutomationPeer.lastPeerFromPoint
            check(peerPoint != null && peerPoint.x == 24f && peerPoint.y == 24f) {
                "Authored AutomationPeer.GetPeerFromPointCore received $peerPoint"
            }
            println("winui-kmp-library: local authored automation peer point ABI round-tripped")
        } else {
            println("winui-kmp-library: local authored automation peer smoke skipped")
        }
        activeWindow = window
        if (WinUIKmpSamplePlatform.option("kotlin.winrt.samples.skipCallbackSmoke")) {
            println("winui-kmp-library: callbacks skipped")
            window.activate()
            println("winui-kmp-library: window activated native")
            return
        }
        registerCallbackSmoke(window, button, textBox, localGridHost)
        println("winui-kmp-library: callbacks registered")
        window.activate()
        println("winui-kmp-library: window activated native")
    }

    private fun registerCallbackSmoke(
        window: Window,
        button: Button,
        textBox: TextBox,
        localGridHost: WinUIKmpLocalGridHostPanel?,
    ) {
        println("winui-kmp-library: registering window activated")
        activeEventTokens += window.activated.add { _, _ ->
            println("winui-kmp-library: window activated callback")
            textBox.text = "activated"
        }
        println("winui-kmp-library: registering window visibility")
        activeEventTokens += window.visibilityChanged.add { _, _ ->
            println("winui-kmp-library: window visibility callback")
        }
        println("winui-kmp-library: registering button loaded")
        activeEventTokens += button.loaded.add { _, _ ->
            println("winui-kmp-library: button loaded callback")
        }
        if (!WinUIKmpSamplePlatform.option("kotlin.winrt.samples.skipLayoutUpdated")) {
            println("winui-kmp-library: registering button layout")
            activeEventTokens += button.layoutUpdated.add { _, _ ->
                println("winui-kmp-library: button layout callback")
                if (!focusSmokeCompleted) {
                    focusSmokeCompleted = true
                    if (localGridHost != null) {
                        check(localGridHost.measureOverrideCalls > 0) {
                            "Authored Grid.MeasureOverride was not dispatched."
                        }
                        check(localGridHost.arrangeOverrideCalls > 0) {
                            "Authored Grid.ArrangeOverride was not dispatched."
                        }
                        println("winui-kmp-library: local authored grid layout overrides dispatched")
                    }
                    runFocusSmoke(window, button, textBox)
                }
            }
        } else {
            println("winui-kmp-library: button layout skipped")
        }
        println("winui-kmp-library: registering button focus")
        activeEventTokens += button.gotFocus.add { _, _ ->
            println("winui-kmp-library: button focus callback")
        }
        println("winui-kmp-library: registering button pointer")
        activeEventTokens += button.pointerPressed.add { _, _ ->
            println("winui-kmp-library: button pointer callback")
        }
        println("winui-kmp-library: registering text changed")
        activeEventTokens += textBox.textChanged.add { _, _ ->
            println("winui-kmp-library: text changed callback")
        }
        println("winui-kmp-library: registering text changing")
        activeEventTokens += textBox.textChanging.add { _, _ ->
            println("winui-kmp-library: text changing callback")
        }
        println("winui-kmp-library: registering before text changing")
        activeEventTokens += textBox.beforeTextChanging.add { _, _ ->
            println("winui-kmp-library: before text changing callback")
        }
        println("winui-kmp-library: registering text getting focus")
        activeEventTokens += textBox.gettingFocus.add { _, _ ->
            println("winui-kmp-library: text getting focus callback")
        }
        println("winui-kmp-library: registering text losing focus")
        activeEventTokens += textBox.losingFocus.add { _, _ ->
            println("winui-kmp-library: text losing focus callback")
        }
        println("winui-kmp-library: registering text unloaded")
        activeEventTokens += textBox.unloaded.add { _, _ ->
            println("winui-kmp-library: text unloaded callback")
            if (WinUIKmpSamplePlatform.option("kotlin.winrt.samples.autoExitWinUI")) {
                checkNotNull(window.dispatcherQueue) {
                    "Window dispatcher queue was not available."
                }.tryEnqueue(DispatcherQueueHandler {
                    println("winui-kmp-library: unloaded auto exit enqueued")
                    exit()
                })
            }
        }
    }

    private fun runFocusSmoke(
        window: Window,
        button: Button,
        textBox: TextBox,
    ) {
        button.isTabStop = true
        textBox.isTabStop = true
        println("winui-kmp-library: focus smoke starting")
        val buttonFocused = button.focus(FocusState.Programmatic)
        println("winui-kmp-library: button focus result=$buttonFocused state=${button.focusState}")
        val textBoxFocused = textBox.focus(FocusState.Programmatic)
        println("winui-kmp-library: textBox focus result=$textBoxFocused state=${textBox.focusState}")
        check(buttonFocused || textBoxFocused) {
            "WinUI controls rejected programmatic focus after layout"
        }
        textBox.text = "changed"
        println("winui-kmp-library: textBox changed after focus")
        if (WinUIKmpSamplePlatform.option("kotlin.winrt.samples.autoExitWinUI")) {
            if (WinUIKmpSamplePlatform.option("kotlin.winrt.samples.timerSmoke")) {
                runTimerSmoke(checkNotNull(window.dispatcherQueue) {
                    "Window dispatcher queue was not available."
                })
                return
            }
            checkNotNull(window.dispatcherQueue) {
                "Window dispatcher queue was not available."
            }.tryEnqueue(DispatcherQueueHandler {
                println("winui-kmp-library: auto exit enqueued")
                exit()
            })
        }
    }

    private fun runTimerSmoke(dispatcherQueue: DispatcherQueue) {
        println("winui-kmp-library: timer smoke starting")
        val timer = checkNotNull(dispatcherQueue.createTimer())
        activeTimer = timer
        timer.interval = 16.milliseconds
        timer.isRepeating = false
        println("winui-kmp-library: timer interval=${timer.interval} repeating=${timer.isRepeating} runningBefore=${timer.isRunning}")
        val tickHandler: TypedEventHandler<DispatcherQueueTimer?, Any?> = { _, _ ->
            timerSmokeCompleted = true
            println("winui-kmp-library: timer tick callback running=${timer.isRunning}")
            timer.stop()
            exit()
        }
        activeTimerToken = timer.tick.add(tickHandler)
        println("winui-kmp-library: timer token=$activeTimerToken")
        timer.start()
        println("winui-kmp-library: timer started runningAfter=${timer.isRunning}")
        WinUIKmpSamplePlatform.scheduleTimerTimeout {
            dispatcherQueue.tryEnqueue(DispatcherQueueHandler {
                println("winui-kmp-library: timer timeout completed=$timerSmokeCompleted running=${timer.isRunning}")
                check(timerSmokeCompleted) {
                    "DispatcherQueueTimer did not tick before timeout."
                }
                exit()
            })
        }
    }
}

internal class WinUIKmpLocalContentControl : ContentControl() {
    init {
        println("winui-kmp-library: local authored control init")
    }

    var sampleText: String? by nullableDependencyProperty(SampleTextProperty)
    var title: String by dependencyProperty(SampleTextProperty, "")
    var linkedButton: Button? by nullableDependencyProperty(checkNotNull(FrameworkElement.tagProperty))

    companion object {
        val SampleTextProperty: DependencyProperty = run {
            println("winui-kmp-library: local authored control register SampleTextProperty start")
            val property = DependencyProperty.register<WinUIKmpLocalContentControl, String>("SampleText")
            println("winui-kmp-library: local authored control register SampleTextProperty done")
            property
        }
    }
}

internal class WinUIKmpLocalGridHostPanel(
    private val contentPanel: Canvas,
) : Grid() {
    val renderPanel: SwapChainPanel = SwapChainPanel()
    var measureOverrideCalls: Int = 0
        private set
    var arrangeOverrideCalls: Int = 0
        private set

    init {
        renderPanel.opacity = 0.999999
        children.also { gridChildren ->
            gridChildren.add(renderPanel)
            gridChildren.add(contentPanel)
        }
    }

    override fun onCreateAutomationPeer(): AutomationPeer? {
        return super.onCreateAutomationPeer()
    }

    override fun measureOverride(availableSize: Size): Size {
        measureOverrideCalls += 1
        renderPanel.measure(availableSize)
        contentPanel.measure(availableSize)
        return availableSize
    }

    override fun arrangeOverride(finalSize: Size): Size {
        arrangeOverrideCalls += 1
        val bounds = Rect(0f, 0f, finalSize.width, finalSize.height)
        renderPanel.arrange(bounds)
        contentPanel.arrange(bounds)
        return finalSize
    }
}

internal class WinUIKmpLocalPanel : Panel() {
    override fun onCreateAutomationPeer(): AutomationPeer {
        createAutomationPeerCalls += 1
        return WinUIKmpLocalAutomationPeer(exposeHitTestChild = true)
    }

    companion object {
        var createAutomationPeerCalls: Int = 0
            private set
    }
}

internal class WinUIKmpLocalAutomationPeer(
    private val exposeHitTestChild: Boolean = false,
) : AutomationPeer() {
    private val hitTestChild: AutomationPeer? =
        if (exposeHitTestChild) WinUIKmpLocalAutomationPeer() else null

    override fun getPeerFromPointCore(point: Point): AutomationPeer {
        println("winui-kmp-library: local authored automation peer getPeerFromPointCore point=${point.x},${point.y}")
        lastPeerFromPoint = point
        return hitTestChild ?: this
    }

    override fun getPatternCore(patternInterface: PatternInterface): Any? = null

    override fun navigateCore(direction: AutomationNavigationDirection): Any? = null

    override fun getElementFromPointCore(pointInWindowCoordinates: Point): Any? = null

    override fun getFocusedElementCore(): Any? = null

    override fun getChildrenCore(): MutableList<AutomationPeer?> =
        hitTestChild?.let { mutableListOf(it) } ?: mutableListOf()

    override fun getControlledPeersCore(): List<AutomationPeer> = emptyList()

    override fun getAnnotationsCore(): MutableList<AutomationPeerAnnotation?> = mutableListOf()

    override fun getDescribedByCore(): Iterable<AutomationPeer> = emptyList()

    override fun getFlowsToCore(): Iterable<AutomationPeer> = emptyList()

    override fun getFlowsFromCore(): Iterable<AutomationPeer> = emptyList()

    companion object {
        var lastPeerFromPoint: Point? = null
    }
}
