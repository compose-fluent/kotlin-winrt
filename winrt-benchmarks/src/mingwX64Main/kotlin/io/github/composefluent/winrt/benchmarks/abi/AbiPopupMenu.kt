@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.benchmarks.abi

import io.github.composefluent.winrt.benchmarks.ApartmentPopupMenu
import io.github.composefluent.winrt.runtime.IID
import io.github.composefluent.winrt.runtime.NativePointerResult
import io.github.composefluent.winrt.runtime.RawAddress
import io.github.composefluent.winrt.runtime.WinRTPlatformApi
import io.github.composefluent.winrt.runtime.guidOf
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_interface_result_at_slot
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_packed_result_no_args
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_pointer_result
import io.github.composefluent.winrt.runtime.withWinRTHStringReference
import kotlin.concurrent.Volatile

// Pinned Windows.UI.Popups.0.h: IPopupMenu's first method returns IVector<IUICommand>.
private val popupMenuIid = guidOf("4e9bc6dc-880d-47fc-a0a1-72b639e62559")

internal class AbiPopupMenu : ApartmentPopupMenu {
    private var localMenu = 0L // STA only

    @Volatile
    private var agileReference = 0L

    override fun createOnSta(forCaller: Boolean) {
        // Match C++/WinRT ActivateInstance<PopupMenu>: activate, QI the default
        // interface, then release the owned IInspectable and factory in this STA.
        val factory = withWinRTHStringReference("Windows.UI.Popups.PopupMenu") {
            WinRTPlatformApi.roGetActivationFactoryRaw(it, IID.IActivationFactory).requireOwnedPointer()
        }
        val next = try {
            val inspectable = kotlin_winrt_pointer_result(factory.toULong(), 6).checkedOwnedPointer()
            check(inspectable != 0L)
            try {
                popupMenuInterface(inspectable, 0)
            } finally {
                release(inspectable)
            }
        } finally {
            release(factory)
        }
        release(localMenu)
        localMenu = next
        readCommandsSize(next)
        // The caller resolves its own proxy. The raw STA pointer never crosses threads.
        val nextReference = if (forCaller) {
            WinRTPlatformApi.roGetAgileReferenceRaw(RawAddress(next), popupMenuIid).requireOwnedPointer()
        } else 0L
        release(agileReference)
        agileReference = nextReference
    }

    override fun queryOnCaller() {
        val proxy = popupMenuInterface(agileReference, 3) // IAgileReference::Resolve
        try {
            readCommandsSize(proxy)
        } finally {
            release(proxy)
        }
    }

    override fun closeOnSta() {
        release(agileReference)
        agileReference = 0L
        release(localMenu)
        localMenu = 0L
    }

    private fun popupMenuInterface(source: Long, slot: Int): Long {
        check(source != 0L)
        val result = kotlin_winrt_interface_result_at_slot(source.toULong(), slot.toUInt(),
            popupMenuIid.abiLowBits.toULong(), popupMenuIid.abiHighBits.toULong()).checkedOwnedPointer()
        check(result != 0L)
        return result
    }

    private fun readCommandsSize(menu: Long) {
        val vector = kotlin_winrt_pointer_result(menu.toULong(), 6).checkedOwnedPointer()
        check(vector != 0L)
        try {
            val result = kotlin_winrt_packed_result_no_args(vector.toULong(), 7) // IVector::get_Size
            check((result shr 32).toInt() >= 0 && result.toInt() == 0) { "Fresh PopupMenu.Commands must be empty" }
        } finally {
            release(vector)
        }
    }

    private fun NativePointerResult.requireOwnedPointer(): Long {
        if (hResultValue < 0) {
            release(pointer.value)
            error("PopupMenu ABI call failed with HRESULT ${hResultValue.toUInt().toString(16)}")
        }
        check(pointer.value != 0L)
        return pointer.value
    }

    private fun release(pointer: Long) {
        if (pointer != 0L) WinRTPlatformApi.releaseRaw(RawAddress(pointer))
    }
}
