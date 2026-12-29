package io.github.composefluent.winrt.gallery.validation

import io.github.composefluent.winrt.gallery.*
import io.github.composefluent.winrt.gallery.basicinput.ButtonPage
import io.github.composefluent.winrt.gallery.pages.AllControlsPage
import kotlin.time.Clock
import kotlin.time.TimeSource
import microsoft.ui.xaml.FrameworkElement
import microsoft.ui.xaml.UIElement
import microsoft.ui.xaml.automation.peers.ButtonAutomationPeer
import microsoft.ui.xaml.automation.peers.ToggleButtonAutomationPeer
import microsoft.ui.xaml.media.CompositionTarget
import windows.foundation.EventRegistrationToken

/** Explicit --measure-xaml=Button runs only. Rendering is the XAML frame boundary before presentation. */
internal class ButtonFrameValidation {
    private enum class Step { Open, Click, Disable, Enable, Settings, All, Bottom, Top, Reopen, Leave }

    private val originMs = Clock.System.now().toEpochMilliseconds()
    private val origin = TimeSource.Monotonic.markNow()
    private fun nanos() = origin.elapsedNow().inWholeNanoseconds

    private val steps = buildList {
        add(Step.Open)
        repeat(35) {
            add(Step.Click)
            add(Step.Disable)
            add(Step.Enable)
        }
        repeat(12) {
            add(Step.Settings)
            add(Step.All)
            add(Step.Bottom)
            add(Step.Top)
            add(Step.Reopen)
        }
        add(Step.Leave)
    }

    private val starts = LongArray(steps.size)
    private val frames = LongArray(steps.size)
    private val elapsed = LongArray(steps.size)
    private val callbacks = IntArray(steps.size)
    private var index = 0
    private var ready = true
    private var samples = LongArray(steps.size * 4)
    private var sampleCount = 0
    private var previousFrame = 0L
    private var route = ""
    private var visible: FrameworkElement? = null
    private var subscription: EventRegistrationToken? = null
    private var standard: ButtonAutomationPeer? = null
    private var toggle: ToggleButtonAutomationPeer? = null
    private var scrollTarget: Any? = null
    private var button: ButtonPage? = null

    fun created(page: ButtonPage) {
        if (index < steps.size) button = page
    }

    fun displayed(id: String, page: UIElement) {
        if (index == steps.size) return
        route = id
        visible = page as? FrameworkElement
        if (id == "Button" && subscription == null) {
            subscription = CompositionTarget.rendering.add { _, _ ->
                try {
                    onFrame()
                } catch (failure: Throwable) {
                    unsubscribe()
                    report("failure " + failure.stackTraceToString())
                    throw failure
                }
            }
        }
    }

    private fun onFrame() {
        val now = nanos()
        if (sampleCount == samples.size) samples = samples.copyOf(samples.size * 2)
        samples[sampleCount++] = now
        val gap = if (previousFrame == 0L) 0L else now - previousFrame
        previousFrame = now
        if (!ready || index == steps.size) return
        callbacks[index]++
        check(now - starts[index] < 15_000_000_000L) { "Timed out waiting for ${steps[index]} on $route" }
        if (!completed(steps[index])) return
        frames[index] = gap
        elapsed[index] = now - starts[index]
        ready = false
        index++
        check(checkNotNull(visible?.galleryDispatcher).tryEnqueue {
            try {
                if (index == steps.size) finish() else runNext()
            } catch (failure: Throwable) {
                unsubscribe()
                report("failure " + failure.stackTraceToString())
                throw failure
            }
        })
    }

    private fun runNext() {
        val step = steps[index]
        if (step == Step.Click) {
            val page = checkNotNull(button)
            if (standard == null) {
                standard = ButtonAutomationPeer(page.standardButton)
                toggle = ToggleButtonAutomationPeer(page.disableButton)
            }
            page.textOutput.text = ""
        }
        if (step == Step.Leave || step == Step.Settings) {
            button = null
            standard = null
            toggle = null
        }
        if (step == Step.Bottom || step == Step.Top) {
            val items = checkNotNull((visible as AllControlsPage).Items)
            scrollTarget = if (step == Step.Bottom) items.last() else items.first()
        } else scrollTarget = null

        starts[index] = nanos()
        when (step) {
            Step.Open -> error("Only the launch route opens the first page")
            Step.Click -> checkNotNull(standard).invoke()
            Step.Disable, Step.Enable -> checkNotNull(toggle).toggle()
            Step.Settings, Step.Leave -> GalleryNavigationHost.navigate("Settings")
            Step.All -> GalleryNavigationHost.navigate("All")
            Step.Bottom, Step.Top -> (visible as AllControlsPage).itemGridView.scrollIntoView(scrollTarget)
            Step.Reopen -> GalleryNavigationHost.navigate("Button")
        }
        ready = true
    }

    private fun completed(step: Step): Boolean = when (step) {
        Step.Open, Step.Reopen -> route == "Button" && button?.isLoaded == true
        Step.Click -> checkNotNull(button).standardClickApplied()
        Step.Disable, Step.Enable -> checkNotNull(button).disableStateApplied(step == Step.Disable)
        Step.Settings, Step.Leave -> route == "Settings" && visible?.isLoaded == true
        Step.All -> route == "All" && visible?.isLoaded == true
        Step.Bottom, Step.Top -> (visible as AllControlsPage).itemGridView.containerFromItem(scrollTarget) != null
    }

    private fun unsubscribe() {
        subscription?.let { CompositionTarget.rendering.remove(it) }
        subscription = null
        button = null
        standard = null
        toggle = null
        scrollTarget = null
        visible = null
    }

    private fun finish() {
        unsubscribe()
        report(buildString {
            appendLine("step,index,startNs,latencyNs,frameGapNs,callbacks")
            steps.forEachIndexed { i, step ->
                appendLine("$step,$i,${starts[i]},${elapsed[i]},${frames[i]},${callbacks[i]}")
            }
            appendLine("originMs,$originMs")
            append("renderingNs")
            repeat(sampleCount) { append(',').append(samples[it]) }
            appendLine()
            append("end")
        })
    }

    private fun report(text: String) {
// #if WINUI3
        println("GalleryFrames $text")
// #else
        galleryLog("GalleryFrames $text")
// #endif
    }
}
