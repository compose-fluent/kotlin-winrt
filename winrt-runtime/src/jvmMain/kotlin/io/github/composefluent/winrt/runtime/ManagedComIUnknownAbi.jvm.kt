package io.github.composefluent.winrt.runtime

import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout.JAVA_LONG

internal actual const val managedComQueryInterfaceTableHeaderWordCount = 5

// All callback handles live as long as this loader's shared vtables. The DLL
// obtains them from the receiver even when another runtime uses the same code.
private object ManagedEntries {
    val callbacks = arrayOf(fallbackQueryInterface(), fallbackAddRef(), fallbackRelease(), fallbackDelegateValue(),
        ComAbiInteropBridge.createRawWordComMethodCallback(ComMethodSignature.of(ComAbiValueKind.Pointer)) {
                self, out, _, _, _, _, _ ->
            if (self == 0L || out == 0L) KnownHResults.E_POINTER.value else {
                PlatformAbi.writeInt32(RawAddress(out), 0)
                0
            }
        })
    fun table(handles: Array<NativeCallbackHandle>) = Arena.global().allocate(32, 8).also { table ->
        for (i in 0..3) table.setAtIndex(JAVA_LONG, i.toLong(), handles[i].pointer.value)
    }
    val full = table(callbacks)
}

// The compact template routes transitions directly to its loader. Weak and
// metadata callbacks use the existing shape entries and adopt on demand.
private object CompactEntries {
    val callbacks = ManagedEntries.callbacks.copyOf().apply {
        this[1] = ComAbiInteropBridge.createRawWordComMethodCallback(IUnknownVftbl.AddRef) { self, _, _, _, _, _, _ ->
            addJvmCompact(self)
        }
        this[2] = ComAbiInteropBridge.createRawWordComMethodCallback(IUnknownVftbl.Release) { self, _, _, _, _, _, _ ->
            releaseJvmCompact(self)
        }
    }
    val table = ManagedEntries.table(callbacks)
}

internal actual val managedComFallbacks: Long
    get() = if (JvmNativeBridge.isAvailable) ManagedEntries.full.address() else 0L

internal val managedCompactFallbacks: Long get() = CompactEntries.table.address()

internal fun managedEntry(index: Int): NativeCallbackHandle =
    if (JvmNativeBridge.isAvailable) NativeCallbackHandle(JvmNativeBridge.fullEntry(index)) {}
    else ManagedEntries.callbacks[index]
