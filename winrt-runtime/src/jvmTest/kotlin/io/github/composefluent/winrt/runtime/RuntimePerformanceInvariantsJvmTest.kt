package io.github.composefluent.winrt.runtime

import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals

class RuntimePerformanceInvariantsJvmTest {
    @Test
    fun wrapperLayouts() {
        // AtomicFU marks its volatile backing fields synthetic. They still occupy instance storage.
        fun checkLayout(type: Class<*>, expected: Int, vararg atomics: String) {
            val fields = type.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
            assertEquals(expected, fields.size, type.name)
            assertEquals(
                atomics.map { "$it\$volatile" }.toSet(),
                fields.filter { it.isSynthetic }.map { it.name }.toSet(),
                type.name,
            )
        }
        checkLayout(WinRTObjectBase::class.java, 6, "embeddedLeases", "embeddedRegistration")
        checkLayout(ComObjectReference::class.java, 7, "leases", "registration", "referenceState")
    }

    @Test
    fun bridgeHandlesAndAbi() {
        val handles = Class.forName(
            "io.github.composefluent.winrt.runtime.JvmNativeBridge\$BridgeHandles", false, javaClass.classLoader,
        )
        val flags = Modifier.PUBLIC or Modifier.STATIC or Modifier.FINAL
        assertEquals(59, handles.declaredFields.count { it.modifiers and flags == flags })
        if (System.getProperty("kotlin.winrt.jvmBridge", "on") != "off" && JvmNativeBridge.isAvailable) {
            assertEquals(8u, JvmNativeBridge.abiVersion.toUInt())
        }
    }

    @Test
    fun hotHelpersFitMaxInlineSize() {
        val facade = "io.github.composefluent.winrt.runtime.ComCallLifetime_jvmKt"
        assertCodeLengths(
            facade, 35,
            "winRTJvmReadPacked32", "readEmbeddedPacked32", "winRTJvmWriteI32", "writeEmbeddedI32",
            "winRTJvmInvokeNoArgs", "invokeEmbeddedNoArgs", "finishEmbeddedJvm",
            "winRTJvmInvokeInspectable", "invokeEmbeddedInspectable",
            overloads = 2,
        )
        assertCodeLengths(
            facade, 35,
            "readPacked32Fallback", "writeI32Fallback", "invokeNoArgsFallback", "invokeInspectableFallback",
            "invokeInspectableInput", "invokeNonNullInspectable", "invokeLeasedInspectable",
            "invokeManagedInspectable", "invokeBorrowedInspectable", "borrowInspectable", "borrowLifetimeOwner",
            "checkedInspectable",
        )
    }
}
