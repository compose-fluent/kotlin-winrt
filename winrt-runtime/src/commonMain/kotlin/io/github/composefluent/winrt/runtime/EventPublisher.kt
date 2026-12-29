package io.github.composefluent.winrt.runtime

// Normalize external owners once. Only a sealed agile default interface can
// reach this protocol as a projection instead of a ComObjectReference.
internal fun eventPublisher(owner: Any): Any = when (owner) {
    is WinRTObjectBase<*> -> if (owner.embeddedPointerBits != 0L) owner else owner.nativeObject
    else -> owner as ComObjectReference
}

@kotlin.jvm.JvmInline
internal value class EventPublisher(private val owner: Any) {
    val pointer: RawComPtr
        get() {
            if (owner !is WinRTObjectBase<*>) return (owner as ComObjectReference).pointer
            // A closed wrapper's address may already belong to a new publisher.
            if (owner.isObjectDisposed) throwDisposedObjectReference()
            return RawComPtr(owner.embeddedPointerBits)
        }

    val interfaceId: Guid
        get() = if (owner is WinRTObjectBase<*>) checkNotNull(owner.primaryTypeHandle).interfaceId
        else (owner as ComObjectReference).interfaceId

    inline fun <T> withPointer(block: (RawComPtr) -> T): T =
        if (owner is WinRTObjectBase<*>) owner.withLeasedObjectPointer(block)
        else (owner as ComObjectReference).withLeasedPointer(block)

    fun readWeakReference(): RawAddress {
        if (owner !is WinRTObjectBase<*>) return (owner as ComObjectReference).readWeakReferencePointer()
        var owned = RawAddress.Null
        try {
            owner.withLeasedObjectPointer { owned = readAgileEventWeakReference(it) }
            return owned
        } catch (failure: Throwable) {
            if (owned != RawAddress.Null) ComWrappersSupport.failOwnedProjection(owned, failure)
            throw failure
        }
    }
}

internal expect fun readAgileEventWeakReference(pointer: RawComPtr): RawAddress

internal expect abstract class EventStateReference(state: EventSourceState<*>) {
    fun get(): EventSourceState<*>?
}
