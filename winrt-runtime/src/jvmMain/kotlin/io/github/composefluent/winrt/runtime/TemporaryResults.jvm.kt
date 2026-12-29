package io.github.composefluent.winrt.runtime

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandles

internal actual inline fun callTemporaryAsync(
    receiver: RawComPtr, slot: Int, arg: UInt, hasArg: Boolean, scalar: Boolean, allow: Boolean,
    consume: (Long, Int, Int) -> RawAddress,
): RawAddress {
    if (JvmNativeBridge.isAvailable) {
        acquireNativeStructScratchFrame(16, 8, clear = false).use { frame ->
            val tag = JvmNativeBridge.asyncCall(receiver.value, slot, arg.toInt(), if (hasArg) 1 else 0,
                if (scalar) 1 else 0, if (allow) 1 else 0, frame.pointer.value)
            return consume(frame.readInt64Carrier(), frame.readPointerAt(8).value.toInt(), tag)
        }
    }
    val pointer = if (hasArg) withVtablePointerResult(receiver, slot, arg, ::checkedAsyncPointer)
        else withVtablePointerResult(receiver, slot, ::checkedAsyncPointer)
    val agile = ComWrappersSupport.withProjectionFailureCleanup(pointer) {
        ComThreadingSupport.isFreeThreaded(pointer.asRawComPtr())
    }
    return consume(pointer.value, 0, if (agile) ASYNC_INACTIVE else ASYNC_STANDARD)
}

internal fun checkedAsyncPointer(hr: Int, pointer: RawAddress): RawAddress {
    if (hr < 0) throwOwnedInterfaceResultFailure(hr, pointer, "WinRT call")
    require(!PlatformAbi.isNull(pointer)) { "Required value was null." }
    return pointer
}

private object AsyncUpcall {
    @JvmStatic private fun invoke(id: Long, status: Int, hr: Int, bits: Long, resultsRead: Int) =
        dispatchAsyncHandler(id, status, hr, bits, resultsRead)
    private val descriptor = FunctionDescriptor.ofVoid(JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_LONG, JAVA_INT)
    val address = Linker.nativeLinker().upcallStub(
        MethodHandles.lookup().findStatic(javaClass, "invoke", descriptor.toMethodType()), descriptor, Arena.global(),
    ).address()
}

internal actual fun putDirectHandler(raw: RawComPtr, iid: Guid, id: Long, mode: Int) {
    if (JvmNativeBridge.isAvailable) {
        WinRTPlatformApi.checkSucceededRaw(JvmNativeBridge.asyncPut(raw.value, iid, id, AsyncUpcall.address, mode))
    } else putManagedAsyncHandler(raw, iid, id)
}

internal actual fun readOwnedVectorSize(pointer: RawAddress): UInt {
    val slot = WinRTCollectionSlots.VectorSize
    return ComWrappersSupport.withProjectionFailureCleanup(pointer) {
        val owned = if (JvmNativeBridge.isAvailable) JvmNativeBridge.ownedSize else null
        if (owned != null) {
            val result = owned.invokeExact(pointer.value, slot) as Long
            WinRTPlatformApi.checkSucceededRaw((result shr 32).toInt())
            result.toUInt()
        } else {
            val size = readScalarGetterBits(pointer, slot).toUInt()
            WinRTPlatformApi.releaseRaw(pointer)
            size
        }
    }
}

internal actual inline fun <T : Any> consumeAgileAsyncIfCompleted(
    active: RawComPtr,
    scalar: Boolean,
    resultsSlot: Int,
    checkCancellation: () -> Unit,
    decode: (Long) -> T,
    fallback: (RawComPtr) -> T,
    incomplete: (WinRTAsyncStatus?) -> Unit,
): T? {
    if (JvmNativeBridge.isAvailable) {
        // A failed IAsyncInfo query can leave both output words untouched.
        acquireNativeStructScratchFrame(16, 8).use { frame ->
            val hr = JvmNativeBridge.tryCompleted(active.value, resultsSlot, if (scalar) 1 else 0, frame.pointer.value)
            val status = WinRTAsyncStatus.fromAbi(frame.readPointerAt(8).value.toInt())
            if (status == WinRTAsyncStatus.Completed) return consumeCompletedAsync(checkCancellation) {
                WinRTPlatformApi.checkSucceededRaw(hr)
                decode(frame.readInt64Carrier())
            }
            WinRTPlatformApi.checkSucceededRaw(hr)
            incomplete(status)
            return null
        }
    }
    val status = WinRTValueBoxing.withQueriedInterface(active.asRawAddress(), WinRTAsyncInterfaceIds.IAsyncInfo) {
        WinRTAsyncStatus.fromAbi(readScalarGetterBits(it, WinRTAsyncInfoVftblSlots.Status).toInt())
    }
    if (status == WinRTAsyncStatus.Completed) return consumeCompletedAsync(checkCancellation) { fallback(active) }
    incomplete(status)
    return null
}
