package io.github.composefluent.winrt.runtime

import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.util.concurrent.atomic.AtomicLong

private const val contextCallbackSlot = 3

internal actual fun apartmentTimeNanos(): Long = System.nanoTime()

internal actual fun dispatchForeignContextCallbackResult(reference: ContextCallbackReference, action: () -> Unit): Int =
    JvmContextCallbacks.dispatch(reference, action)

private object JvmContextCallbacks {
    private val actions = ConcurrentCacheMap<Long, () -> Unit>()
    private val nextId = AtomicLong()
    private val invoke = Linker.nativeLinker().downcallHandle(
        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS),
    )
    private val stub = ComAbiInteropBridge.createRawInt32Callback(parameterKinds = listOf(ComAbiValueKind.Pointer)) { args ->
        val data = args.singleOrNull() as? RawAddress ?: return@createRawInt32Callback KnownHResults.E_POINTER.value
        val userData = PlatformAbi.readPointerAt(data, 1)
        if (PlatformAbi.isNull(userData)) return@createRawInt32Callback KnownHResults.E_POINTER.value
        val action = actions[userData.value]
            ?: return@createRawInt32Callback KnownHResults.RO_E_CLOSED.value
        invokeContextCallbackAction(action)
    }

    fun dispatch(reference: ContextCallbackReference, action: () -> Unit): Int =
        acquireNativeStructScratchFrame(32, 8, clear = false).use { frame ->
            // ComCallData.pUserDefined is opaque. Pass the ID itself, never a
            // pointer to thread-confined storage that the STA must dereference.
            val id = nextId.incrementAndGet().let { if (it == 0L) nextId.incrementAndGet() else it }
            val data = frame.pointer
            PlatformAbi.writeInt64(data, 0L)
            PlatformAbi.writePointer(data, 8L, RawAddress(id))
            val iid = RawAddress(data.value + 16)
            IID.ICallbackWithNoReentrancyToApplicationSTA.writeTo(iid)
            actions[id] = action
            try {
                tryDispatchContextCallback {
                    reference.comPtr.withCallPointer { pointer ->
                        val self = pointer.asRawAddress().asMemorySegment()
                        invoke.invokeExact(
                            vtableEntry(self, contextCallbackSlot), self, stub.pointer.asMemorySegment(),
                            data.asMemorySegment(), iid.asMemorySegment(), 5, MemorySegment.NULL,
                        ) as Int
                    }
                }
            } finally {
                actions.remove(id)
            }
        }
}
