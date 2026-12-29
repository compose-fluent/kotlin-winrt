@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_module_handle_from_address
import kotlinx.cinterop.staticCFunction
import platform.windows.GetModuleHandleW

private fun runtimeImageProbe() = Unit

internal actual fun pinExternalInspectableTable(table: Long): Boolean {
    // FROM_ADDRESS | UNCHANGED_REFCOUNT for classification, then FROM_ADDRESS | PIN.
    val owner = kotlin_winrt_module_handle_from_address(6u, table.toULong())
    if (owner == 0UL) return false
    if (owner == (GetModuleHandleW(null)?.rawValue?.toLong() ?: 0L).toULong()) return false
    val self = kotlin_winrt_module_handle_from_address(
        6u,
        staticCFunction(::runtimeImageProbe).rawValue.toLong().toULong(),
    )
    if (self == 0UL || self == owner) return false
    for (name in excludedInspectableModules) {
        if ((GetModuleHandleW(name)?.rawValue?.toLong() ?: 0L).toULong() == owner) {
            return ExcludedInspectablePage.reject(table)
        }
    }
    return kotlin_winrt_module_handle_from_address(5u, table.toULong()) == owner
}
