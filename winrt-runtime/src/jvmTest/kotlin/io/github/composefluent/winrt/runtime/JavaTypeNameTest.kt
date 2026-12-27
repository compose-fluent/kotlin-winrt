package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass
import kotlin.test.*

class JavaTypeNameTest {
    @Test
    fun javaLiteralsShareTheCurrentGeneration() {
        assertSame(TypeProjection.resolveManagedTypeName(null), TypeProjection.resolveManagedJavaTypeName(null))
        for (type in listOf(Int::class, Boolean::class, Double::class, UInt::class, String::class,
            Any::class, KClass::class, Unit::class, IntArray::class, Array<String>::class,
            WinRTTypeKind::class, TypeProjection::class, JavaTypeNameTest::class)) {
            assertEquals(type, type.java.kotlin)
            val name = TypeProjection.resolveManagedJavaTypeName(type.java)
            assertSame(name, TypeProjection.resolveManagedTypeName(type))
            assertSame(name, TypeProjection.resolveManagedJavaTypeName(type.java))
            invalidateTypeProjectionNameCache()
            assertNotSame(name, TypeProjection.resolveManagedJavaTypeName(type.java))
        }
        val int = TypeProjection.resolveManagedJavaTypeName(Integer.TYPE)
        assertEquals("Int32", int.name)
        assertEquals(WinRTTypeKind.Primitive, int.kind)
    }
}
