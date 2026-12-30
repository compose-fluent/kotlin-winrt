package io.github.composefluent.winrt.projections

import io.github.composefluent.winrt.runtime.RuntimeScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import windows.foundation.Point
import windows.foundation.Rect
import windows.foundation.Size
import windows.foundation.numerics.Matrix3x2
import windows.foundation.numerics.Matrix4x4
import windows.foundation.numerics.Quaternion
import windows.foundation.numerics.Vector2
import windows.foundation.numerics.Vector3
import windows.foundation.numerics.Vector4
import windows.graphics.PointInt32
import windows.graphics.RectInt32
import windows.graphics.SizeInt32
import windows.system.VirtualKeyModifiers
import windows.ui.text.FontWeight
import windows.web.http.HttpRequestMessage

class StructOperatorsTest {
    @Test fun flagsContainEveryRequestedBit() {
        val modifiers = VirtualKeyModifiers.Control or VirtualKeyModifiers.Shift
        assertTrue(VirtualKeyModifiers.Control in modifiers)
        assertTrue(modifiers in modifiers)
        assertTrue(VirtualKeyModifiers.None in modifiers)
        assertFalse((VirtualKeyModifiers.Control or VirtualKeyModifiers.Menu) in modifiers)
    }

    @Test fun vectorsUseComponentWiseProducts() {
        val v = Vector2(3f, 4f)
        assertEquals(25f, v.lengthSquared())
        assertEquals(5f, v.length())
        assertEquals(Vector2.Zero, v + -v)
        assertEquals(Vector2.One, Vector2.UnitX + Vector2.UnitY)
        assertEquals(Vector2(6f, 12f), v * Vector2(2f, 3f))
        assertEquals(Vector2.One, v / v)
        val u = Vector3(2f, 3f, 6f)
        assertEquals(7f, u.length())
        assertEquals(u, (u * 2f - u) / 1f)
        assertEquals(Vector3.UnitZ, u * Vector3.UnitZ / u)
        assertEquals(Vector4.One, Vector4.UnitX + Vector4.UnitY + Vector4.UnitZ + Vector4.UnitW)
        assertEquals(2f, Vector4.One.length())
    }

    @Test fun quaternionsMultiplyInHamiltonOrder() {
        val i = Quaternion(1f, 0f, 0f, 0f)
        val j = Quaternion(0f, 1f, 0f, 0f)
        val k = Quaternion(0f, 0f, 1f, 0f)
        assertEquals(k, i * j)
        assertEquals(-k, j * i)
        assertEquals(-Quaternion.Identity, i * i)
        val q = Quaternion(1f, 2f, 3f, 4f)
        assertEquals(q, q * Quaternion.Identity)
        assertEquals(q * 2f, q + q)
        assertEquals(i, i + q - q)
        assertEquals(30f, q.lengthSquared())
        assertEquals(1f, j.length())
    }

    @Test fun matricesUseRowVectorsAndComposeTranslationLast() {
        val a = Matrix3x2(1f, 2f, 3f, 4f, 5f, 6f)
        val b = Matrix3x2(7f, 8f, 9f, 10f, 11f, 12f)
        assertEquals(Matrix3x2(25f, 28f, 57f, 64f, 100f, 112f), a * b)
        assertEquals(a, a * Matrix3x2.Identity)
        assertEquals(-a, a - a * 2f)
        val translation = Matrix4x4.Identity.copy(m41 = 2f, m42 = 3f, m43 = 4f)
        val scale = Matrix4x4.Identity.copy(m11 = 3f, m22 = 4f, m33 = 5f)
        assertEquals(scale.copy(m41 = 6f, m42 = 12f, m43 = 20f), translation * scale)
        assertEquals(scale.copy(m41 = 2f, m42 = 3f, m43 = 4f), scale * translation)
        assertEquals(scale * 2f, scale + scale)
        assertEquals(-scale, Matrix4x4() - scale)
    }

    @Test fun geometryTruncatesComponentsTowardZero() {
        val p = Point(-2.75f, 4.5f)
        assertEquals(p, (p + p) / 2f)
        assertEquals(p, p * 2f - p)
        val integer = p.toPointInt32()
        assertEquals(PointInt32(-2, 4), integer)
        assertEquals(Point(-2f, 4f), (integer + integer - integer).toPoint())
        val size = Size(5f, 7f)
        assertEquals(SizeInt32(5, 7), (size * 2f / 2f).toSizeInt32())
        assertEquals(size, size.toSizeInt32().toSize())
        assertTrue(Size(-1f, 0f).isEmpty)
        assertFalse(Size(0f, 0f).isEmpty)
        val rect = Rect(-2f, 3f, 7f, 9f)
        assertEquals(RectInt32(-2, 3, 7, 9), rect.toRectInt32())
        assertEquals(rect, rect.toRectInt32().toRect())
    }

    @Test fun rectanglesIncludeTouchingEdgesAndIgnoreEmptyOperandsInUnion() {
        val a = Rect(1f, 2f, 4f, 6f)
        val b = Rect(3f, 4f, 4f, 6f)
        assertTrue(Point(5f, 8f) in a)
        assertEquals(Rect(3f, 4f, 2f, 4f), a.intersectOrNull(b))
        assertEquals(Rect(1f, 2f, 6f, 8f), a.union(b))
        assertEquals(Rect(5f, 4f, 0f, 4f), a.intersectOrNull(b.copy(x = 5f)))
        assertNull(a.intersectOrNull(b.copy(x = 6f)))
        val empty = b.copy(width = -1f)
        assertNull(empty.intersectOrNull(a))
        assertEquals(a, empty.union(a))
        assertEquals(a, a.union(empty))
    }

    @Test fun fontWeightPresetsMatchWinRT() {
        val weights = listOf(FontWeight.thin, FontWeight.extraLight, FontWeight.light, FontWeight.semiLight,
            FontWeight.normal, FontWeight.medium, FontWeight.semiBold, FontWeight.bold, FontWeight.extraBold,
            FontWeight.black, FontWeight.extraBlack)
        assertEquals(listOf(100, 200, 300, 350, 400, 500, 600, 700, 800, 900, 950), weights.map { it.weight.toInt() })
    }

    @Test fun readOnlyMapGetterPreservesMutationAcrossAbiCalls() {
        RuntimeScope.initializeMultithreaded().use {
            HttpRequestMessage().use { request ->
                val properties: MutableMap<String, Any?> = request.properties
                properties["example"] = "value"
                assertEquals("value", request.properties["example"])
            }
        }
    }
}
