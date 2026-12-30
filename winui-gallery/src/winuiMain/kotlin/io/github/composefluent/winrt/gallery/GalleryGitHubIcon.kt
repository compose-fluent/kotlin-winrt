// Generated from the MIT WinUI Gallery GitHubIconPath; see tools/import-github-path.py.
package io.github.composefluent.winrt.gallery

import microsoft.ui.xaml.controls.PathIcon
import microsoft.ui.xaml.media.*
import windows.foundation.Point
import windows.foundation.Size

internal fun githubIcon() = PathIcon().apply {
    data = PathGeometry().apply {
        checkNotNull(figures).add(PathFigure().apply {
            val segments = checkNotNull(this.segments)
            startPoint = Point(48.854f, 0f)
            segments.add(BezierSegment().apply { point1 = Point(21.839f, 0f); point2 = Point(0f, 22f); point3 = Point(0f, 49.217f) })
            segments.add(BezierSegment().apply { point1 = Point(0f, 70.973f); point2 = Point(13.993f, 89.389f); point3 = Point(33.405f, 95.907f) })
            segments.add(BezierSegment().apply { point1 = Point(35.832f, 96.397f); point2 = Point(36.721f, 94.848f); point3 = Point(36.721f, 93.545f) })
            segments.add(BezierSegment().apply { point1 = Point(36.721f, 92.404f); point2 = Point(36.641f, 88.493f); point3 = Point(36.641f, 84.418f) })
            segments.add(BezierSegment().apply { point1 = Point(23.051f, 87.352f); point2 = Point(20.221f, 78.551f); point3 = Point(20.221f, 78.551f) })
            segments.add(BezierSegment().apply { point1 = Point(18.037f, 72.847f); point2 = Point(14.801f, 71.381f); point3 = Point(14.801f, 71.381f) })
            segments.add(BezierSegment().apply { point1 = Point(10.353f, 68.366f); point2 = Point(15.125f, 68.366f); point3 = Point(15.125f, 68.366f) })
            segments.add(BezierSegment().apply { point1 = Point(20.059f, 68.692f); point2 = Point(22.648f, 73.418f); point3 = Point(22.648f, 73.418f) })
            segments.add(BezierSegment().apply { point1 = Point(27.015f, 80.914f); point2 = Point(34.052f, 78.796f); point3 = Point(36.883f, 77.492f) })
            segments.add(BezierSegment().apply { point1 = Point(37.287f, 74.314f); point2 = Point(38.582f, 72.114f); point3 = Point(39.957f, 70.892f) })
            segments.add(BezierSegment().apply { point1 = Point(29.118f, 69.751f); point2 = Point(17.714f, 65.514f); point3 = Point(17.714f, 46.609f) })
            segments.add(BezierSegment().apply { point1 = Point(17.714f, 41.231f); point2 = Point(19.654f, 36.831f); point3 = Point(22.728f, 33.409f) })
            segments.add(BezierSegment().apply { point1 = Point(22.243f, 32.187f); point2 = Point(20.544f, 27.134f); point3 = Point(23.214f, 20.371f) })
            segments.add(BezierSegment().apply { point1 = Point(23.214f, 20.371f); point2 = Point(27.339f, 19.067f); point3 = Point(36.64f, 25.423f) })
            segments.add(ArcSegment().apply { size = Size(46.97f, 46.97f); rotationAngle = 0.0; isLargeArc = false; sweepDirection = SweepDirection.Clockwise; point = Point(48.854f, 23.793f) })
            segments.add(BezierSegment().apply { point1 = Point(52.979f, 23.793f); point2 = Point(57.184f, 24.364f); point3 = Point(61.067f, 25.423f) })
            segments.add(BezierSegment().apply { point1 = Point(70.369f, 19.067f); point2 = Point(74.494f, 20.371f); point3 = Point(74.494f, 20.371f) })
            segments.add(BezierSegment().apply { point1 = Point(77.164f, 27.134f); point2 = Point(75.464f, 32.187f); point3 = Point(74.979f, 33.409f) })
            segments.add(BezierSegment().apply { point1 = Point(78.134f, 36.831f); point2 = Point(79.994f, 41.231f); point3 = Point(79.994f, 46.609f) })
            segments.add(BezierSegment().apply { point1 = Point(79.994f, 65.514f); point2 = Point(68.59f, 69.669f); point3 = Point(57.67f, 70.892f) })
            segments.add(BezierSegment().apply { point1 = Point(59.45f, 72.44f); point2 = Point(60.986f, 75.373f); point3 = Point(60.986f, 80.018f) })
            segments.add(BezierSegment().apply { point1 = Point(60.986f, 86.618f); point2 = Point(60.906f, 91.915f); point3 = Point(60.906f, 93.544f) })
            segments.add(BezierSegment().apply { point1 = Point(60.906f, 94.848f); point2 = Point(61.796f, 96.397f); point3 = Point(64.222f, 95.908f) })
            segments.add(BezierSegment().apply { point1 = Point(83.634f, 89.388f); point2 = Point(97.627f, 70.973f); point3 = Point(97.627f, 49.217f) })
            segments.add(BezierSegment().apply { point1 = Point(97.707f, 22f); point2 = Point(75.788f, 0f); point3 = Point(48.854f, 0f) })
            isClosed = true
        })
    }
}
