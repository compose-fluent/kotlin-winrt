package io.github.composefluent.winrt.projections

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import microsoft.ui.xaml.Duration
import microsoft.ui.xaml.DurationType
import microsoft.ui.xaml.Thickness

class XamlStructTest {
    @Test fun thicknessCombinesAllFourEdges() {
        val padding = Thickness(2.0, 3.0, 4.0, 5.0)
        assertEquals(Thickness(5.0, 7.0, 9.0, 11.0), padding * 2.0 + Thickness(1.0))
        assertEquals(Thickness(1.0, 2.0, 3.0, 4.0), padding - Thickness(1.0))
    }

    @Test fun durationPreservesTimeSpanAndSpecialKinds() {
        val duration = Duration(500.milliseconds)
        assertEquals(500.milliseconds, duration.timeSpan)
        assertEquals(DurationType.TimeSpan, duration.type)
        assertEquals(DurationType.Automatic, Duration.automatic.type)
        assertEquals(DurationType.Forever, Duration.forever.type)
        assertEquals(0.milliseconds, Duration.forever.timeSpan)
    }
}
