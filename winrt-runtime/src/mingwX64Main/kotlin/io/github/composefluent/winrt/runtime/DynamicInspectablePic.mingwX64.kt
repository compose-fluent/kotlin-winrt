@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.*
import platform.windows.GetModuleHandleExW
import platform.windows.GetModuleHandleW
import platform.windows.HMODULEVar

private fun runtimeImageProbe() = Unit

internal actual fun pinExternalInspectableTable(table: Long): Boolean = memScoped {
    val module = alloc<HMODULEVar>()
    // FROM_ADDRESS | UNCHANGED_REFCOUNT for classification, then FROM_ADDRESS | PIN.
    if (GetModuleHandleExW(6u, table.toCPointer(), module.ptr) == 0) return false
    val owner = module.value ?: return false
    if (owner == GetModuleHandleW(null)) return false
    if (GetModuleHandleExW(6u, staticCFunction(::runtimeImageProbe).reinterpret(), module.ptr) == 0 ||
        module.value == owner) return false
    for (name in excludedInspectableModules) {
        if (GetModuleHandleW(name) == owner) return ExcludedInspectablePage.reject(table)
    }
    GetModuleHandleExW(5u, table.toCPointer(), module.ptr) != 0 && module.value == owner
}
