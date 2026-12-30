package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StructOperatorDemandTest {
    private val vector = WinRTTypeDefinition("Windows.Foundation.Numerics", "Vector2", WinRTTypeKind.Struct,
        fields = listOf(WinRTFieldDefinition("X", "Float"), WinRTFieldDefinition("Y", "Float")))

    @Test fun nativeSliceOnlyKeepsRequestedOperatorsAndTransitiveHelpers() {
        val model = modelIn(vector.namespace, vector)
        fun source(vararg members: String): String {
            val demand = NativeInstanceMemberDemand.create(model,
                members.mapTo(hashSetOf()) { "${vector.qualifiedName}\t$it" }, emptySet(), emptySet())
            return KotlinProjectionGenerator(nativeInstanceMemberDemand = demand,
                nativeStaticMemberDemand = setOf("${vector.qualifiedName}\tUnitX"))
                .generate(model).single { it.relativePath.endsWith("/Vector2.kt") }.contents
        }
        val unused = source()
        assertFalse(unused, "fun plus(" in unused || "fun length" in unused || "val One:" in unused)
        val selected = source("plus", "length")
        selected.assertContainsAll("operator fun plus(", "fun lengthSquared()", "fun length()", "val UnitX:")
        assertFalse(selected, "operator fun times(" in selected || "val UnitY:" in selected)
    }

    @Test fun geometryConversionOnlyNamesAnEmittedCounterpart() {
        val point = vector.copy(namespace = "Windows.Foundation", name = "Point")
        val integer = WinRTTypeDefinition("Windows.Graphics", "PointInt32", WinRTTypeKind.Struct,
            fields = listOf(WinRTFieldDefinition("X", "Int32"), WinRTFieldDefinition("Y", "Int32")))
        val model = modelOf(namespaceOf(point.namespace, point), namespaceOf(integer.namespace, integer))
        fun source(excluded: Set<String>) = KotlinProjectionGenerator(suppressedProjectionTypeNames = excluded)
            .generate(model).single { it.relativePath.endsWith("/Point.kt") }.contents
        assertFalse("PointInt32" in source(setOf(integer.qualifiedName)))
        assertTrue("fun toPointInt32()" in source(emptySet()))
    }
}
