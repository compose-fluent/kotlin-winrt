package io.github.composefluent.winrt.runtime

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandles
import java.lang.ref.WeakReference

// Independent of CompactHandles: a weak observer may outlive its source and
// the source's numeric slot may already have been reused when Resolve runs.
internal object CompactWeakHandles {
    private val bridge = checkNotNull(JvmNativeBridge.bindings)
    private class Handle(target: Any) : WeakReference<Any>(target) {
        var next = -1
    }

    private val handles = ArrayList<Handle>()
    private var free = -1
    private var count = 0
    val live: Int get() = synchronized(this) { count }

    private fun callback(name: String, descriptor: FunctionDescriptor): Long {
        val method = MethodHandles.lookup().findStatic(javaClass, name, descriptor.toMethodType())
        return Linker.nativeLinker().upcallStub(method, descriptor, Arena.global()).address()
    }

    val registered: Boolean

    init {
        val resolve = callback("resolve", FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG))
        val destroy = callback("destroy", FunctionDescriptor.ofVoid(JAVA_LONG))
        registered = (bridge.weakInit.invokeExact(resolve, destroy, IID.IUnknown.abiLowBits, IID.IUnknown.abiHighBits,
            IID.IWeakReference.abiLowBits, IID.IWeakReference.abiHighBits) as Int) != 0
    }

    fun create(target: Any, cached: Boolean): RawAddress {
        val weak = Handle(target)
        val index = synchronized(this) {
            val slot = if (free < 0) handles.size.also { handles.add(weak) }
            else free.also { free = handles.set(it, weak).next }
            count++
            slot
        }
        val id = index + 1L
        try {
            val pointer = bridge.weakCreate.invokeExact(id, if (cached) 1 else 0) as Long
            if (pointer == 0L) throw OutOfMemoryError("Cannot allocate IWeakReference")
            return RawAddress(pointer)
        } catch (failure: Throwable) {
            destroy(id)
            throw failure
        }
    }

    @JvmStatic
    private fun destroy(id: Long) {
        synchronized(this) {
            val index = id.toInt() - 1
            // A final Release upcall cannot allocate or throw across the ABI.
            val handle = handles[index]
            handle.clear()
            handle.next = free
            free = index
            count--
        }
    }

    @JvmStatic
    private fun resolve(id: Long, iid: Long, out: Long): Int = try {
        InteropRuntimeHooks.resolveWeakReferenceAtAbi(iid, out) {
            synchronized(this) { handles[id.toInt() - 1].get() }
        }
    } catch (failure: Throwable) {
        winRTProjectionInboundFailure(failure)
    }
}

internal class JvmWeakReferenceSlot(target: Any) : ManagedWeakReferenceSlot {
    val pointer = CompactWeakHandles.create(target, cached = true)

    override fun tryAcquire(): RawAddress =
        if ((JvmNativeBridge.bindings!!.weakAcquire.invokeExact(pointer.value) as Int) != 0) pointer else RawAddress.Null

    override fun close() {
        JvmNativeBridge.bindings!!.weakRelease.invokeExact(pointer.value)
    }
}

internal actual fun createManagedWeakReferencePointer(target: Any): RawAddress {
    if (!JvmNativeBridge.isAvailable || !CompactWeakHandles.registered) {
        return InteropRuntimeHooks.createHostedWeakReferencePointer(target)
    }
    val reused = ComWrappersSupport.tryAcquireReusableWeakReference(target, ::JvmWeakReferenceSlot)
    return if (reused != RawAddress.Null) reused else CompactWeakHandles.create(target, cached = false)
}

private val getWeakReferenceCallback by lazy {
    ComAbiInteropBridge.createRawWordComMethodCallback(ComMethodSignatures.HResult_Ptr) { receiver, out, _, _, _, _, _ ->
        if (JvmNativeBridge.isAvailable && CompactWeakHandles.registered && receiver != 0L && out != 0L &&
            PlatformAbi.readPointerAt(RawAddress(receiver), managedComInboundBindingSlot).value < 0
        ) getCompactWeakReference(receiver, out)
        else getManagedWeakReferenceAtAbi(receiver, out)
    }
}

internal actual val managedWeakReferenceSourceEntryPoint: RawAddress by lazy {
    val fallback = getWeakReferenceCallback.pointer
    val bridge = JvmNativeBridge.bindings
    if (bridge == null || !CompactWeakHandles.registered) fallback
    else RawAddress(bridge.weakSource.invokeExact(fallback.value) as Long)
}
