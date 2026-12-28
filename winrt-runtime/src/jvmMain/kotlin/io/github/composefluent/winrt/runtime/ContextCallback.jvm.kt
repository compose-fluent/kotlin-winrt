package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.WinRTJvmFfmDowncallHandles.ALL_MEMORY
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.foreign.ValueLayout.JAVA_LONG_UNALIGNED
import java.lang.invoke.MethodHandles
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

private const val contextCallbackSlot = 3

internal actual fun apartmentTimeNanos(): Long = System.nanoTime()

internal actual fun dispatchForeignContextCallbackResult(reference: ContextCallbackReference, action: () -> Unit): Int =
    JvmContextCallbacks.dispatch(reference, action)

private object JvmContextCallbacks {
    private class Slot {
        val ticket = AtomicLong()
        @Volatile var action: (() -> Unit)? = null

        fun get(id: Long): (() -> Unit)? {
            if (ticket.get() != id) return null
            val current = action
            return if (ticket.get() == id) current else null
        }
    }

    private val slots = Array(64) { Slot() }
    private val overflow = ConcurrentHashMap<Long, () -> Unit>()
    private val nextId = AtomicLong()
    private fun slot(id: Long) = slots[id.toInt() and (slots.size - 1)]

    // Negative tickets use the overflow table. Never expose a partially published slot.
    private fun register(action: () -> Unit): Long {
        val id = nextId.incrementAndGet()
        check(id > 0L) { "Context callback tickets exhausted" }
        val slot = slot(id)
        if (!slot.ticket.compareAndSet(0L, -1L)) {
            overflow[-id] = action
            return -id
        }
        slot.action = action
        slot.ticket.set(id)
        return id
    }

    private fun unregister(id: Long) {
        if (id < 0L) {
            overflow.remove(id)
        } else {
            val slot = slot(id)
            slot.action = null
            slot.ticket.set(0L)
        }
    }

    private val invoke = Linker.nativeLinker().downcallHandle(
        FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG),
    )
    private val descriptor = FunctionDescriptor.of(JAVA_INT, JAVA_LONG)
    private val stub = Linker.nativeLinker().upcallStub(
        MethodHandles.lookup().findStatic(javaClass, "callback", descriptor.toMethodType()), descriptor, Arena.global(),
    ).address()

    @JvmStatic
    private fun callback(data: Long): Int = tryDispatchContextCallback {
        if (data == 0L) return KnownHResults.E_POINTER.value
        val id = ALL_MEMORY.get(JAVA_LONG_UNALIGNED, data + 8L)
        if (id == 0L) return KnownHResults.E_POINTER.value
        val action = if (id < 0L) overflow[id] else slot(id).get(id)
        invokeContextCallbackAction(action ?: return KnownHResults.RO_E_CLOSED.value)
    }

    fun dispatch(reference: ContextCallbackReference, action: () -> Unit): Int =
        acquireNativeStructScratchFrame(32, 8, clear = false).use { frame ->
            // ComCallData.pUserDefined is opaque. Pass the ID itself, never a
            // pointer to thread-confined storage that the STA must dereference.
            val data = frame.pointer
            PlatformAbi.writeInt64(data, 0L)
            val iid = RawAddress(data.value + 16)
            IID.ICallbackWithNoReentrancyToApplicationSTA.writeTo(iid)
            val id = register(action)
            try {
                PlatformAbi.writePointer(data, 8L, RawAddress(id))
                tryDispatchContextCallback {
                    reference.comPtr.withCallPointer { pointer ->
                        val self = pointer.value
                        val vtable = ALL_MEMORY.get(JAVA_LONG_UNALIGNED, self)
                        val function = ALL_MEMORY.get(JAVA_LONG_UNALIGNED, vtable + contextCallbackSlot * 8L)
                        invoke.invokeExact(
                            MemorySegment.ofAddress(function), self, stub, data.value, iid.value, 5, 0L,
                        ) as Int
                    }
                }
            } finally {
                unregister(id)
            }
        }
}
