@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.CPointed
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.interpretCPointer
import kotlinx.cinterop.interpretNullablePointed
import kotlin.native.internal.GCUnsafeCall
import kotlin.native.internal.NativePtr

// CsWinRT uses native pointer casts for its ABI records (for example,
// InteropServices/Collections/IIteratorMethods.cs). Kotlin/Native 2.4's
// Long.toCPointer adds NativePtr.NULL and emits global-init/root-frame work.
// This leaf preserves the same Win64 bits, including zero, without dereferencing
// memory or crossing into COM. Actual foreign calls still use normal cinterop.
@GCUnsafeCall("kotlin_winrt_address_bits")
@PublishedApi
internal external fun nativeAddressBits(address: Long): NativePtr

@PublishedApi
internal inline fun <T : CPointed> Long.toNativeCPointer(): CPointer<T>? =
    interpretCPointer(nativeAddressBits(this))

@PublishedApi
internal inline fun <reified T : CPointed> nativePointed(pointer: NativePtr): T =
    interpretNullablePointed<T>(pointer) ?: throwNullNativePointer()

@PublishedApi
internal inline fun <reified T : CPointed> RawAddress.asNativePointed(): T =
    nativePointed(nativeAddressBits(value))

// The existing GUID reader copies exactly one unaligned Win64 word. This leaf
// reads native memory only. Calls through the loaded vtable use ordinary cinterop.
@GCUnsafeCall("kotlin_winrt_read_guid_word")
@PublishedApi
internal external fun readNativeWord(address: Long): Long

@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun checkedNativeWord(address: Long): Long {
    if (address == 0L) throwNullNativePointer()
    return readNativeWord(address)
}
