package io.github.composefluent.winrt.projections

import io.github.composefluent.winrt.runtime.DerivedComposed
import io.github.composefluent.winrt.runtime.IWinRTObject
import io.github.composefluent.winrt.runtime.RuntimeScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import microsoft.ui.xaml.DependencyObject
import microsoft.ui.xaml.FrameworkElement
import microsoft.ui.xaml.ResourceDictionary
import microsoft.ui.xaml.Thickness
import microsoft.ui.xaml.UIElement
import microsoft.ui.xaml.automationHeadingLevel
import microsoft.ui.xaml.automationHelpText
import microsoft.ui.xaml.automationId
import microsoft.ui.xaml.automationName
import microsoft.ui.xaml.controls.canvasLeft
import microsoft.ui.xaml.controls.canvasTop
import microsoft.ui.xaml.controls.canvasZIndex
import microsoft.ui.xaml.controls.gridColumn
import microsoft.ui.xaml.controls.gridColumnSpan
import microsoft.ui.xaml.controls.gridRow
import microsoft.ui.xaml.controls.gridRowSpan
import microsoft.ui.xaml.controls.scrollViewerHorizontalScrollBarVisibility
import microsoft.ui.xaml.controls.scrollViewerHorizontalScrollMode
import microsoft.ui.xaml.controls.scrollViewerVerticalScrollBarVisibility
import microsoft.ui.xaml.controls.scrollViewerVerticalScrollMode
import microsoft.ui.xaml.controls.toolTip
import microsoft.ui.xaml.getWinRTOrNull
import windows.storage.streams.Buffer
import windows.storage.streams.IBuffer

class XamlExtensionsTest {
    // Exercise the projected map override without activating XAML on the test runner thread.
    private class Resources(private val valuesByKey: Map<String, Any?>) : ResourceDictionary(DerivedComposed.Instance) {
        override fun get(key: Any?): Any? = valuesByKey[key]
    }

    @Test fun resourceLookupPreservesValuesAndMisses() {
        val padding = Thickness(4.0)
        val resources = Resources(mapOf("title" to "Sample", "count" to 42, "padding" to padding))
        assertEquals("Sample", resources.getWinRTOrNull<String>("title"))
        assertEquals(42, resources.getWinRTOrNull<Int>("count"))
        assertEquals(padding, resources.getWinRTOrNull<Thickness>("padding"))
        assertNull(resources.getWinRTOrNull<Int>("title"))
        assertNull(resources.getWinRTOrNull<String>("missing"))
    }

    @Test fun resourceLookupQueriesAnErasedComInterfaceWithoutConsumingTheOwner() {
        RuntimeScope.initializeMultithreaded().use {
            val buffer = Buffer(32u)
            buffer.nativeObject.use { owner ->
                val resources = Resources(mapOf("object" to buffer, "reference" to owner))
                assertSame(buffer, resources.getWinRTOrNull<Buffer>("object"))
                val view = assertNotNull(resources.getWinRTOrNull<IBuffer>("reference"))
                val reference = (view as IWinRTObject).nativeObject
                reference.takeUnless { it === owner }.use { assertEquals(32u, view.capacity) }
                assertEquals(32u, buffer.capacity)
            }
        }
    }

    @Test fun attachedPropertyReferencesSurviveNativeSlicing() {
        val properties = listOf(
            FrameworkElement::gridRow, FrameworkElement::gridColumn,
            FrameworkElement::gridRowSpan, FrameworkElement::gridColumnSpan,
            UIElement::canvasLeft, UIElement::canvasTop, UIElement::canvasZIndex,
            DependencyObject::automationName, DependencyObject::automationId,
            DependencyObject::automationHelpText, DependencyObject::automationHeadingLevel,
            DependencyObject::toolTip, DependencyObject::scrollViewerHorizontalScrollBarVisibility,
            DependencyObject::scrollViewerVerticalScrollBarVisibility, DependencyObject::scrollViewerHorizontalScrollMode,
            DependencyObject::scrollViewerVerticalScrollMode,
        )
        assertEquals(16, properties.map { it.name }.distinct().size)
    }
}
