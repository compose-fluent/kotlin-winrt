package io.github.composefluent.winrt.runtime

import kotlin.collections.AbstractList
import kotlin.collections.AbstractMutableList

/**
 * Runtime helper layer corresponding to `.cswinrt/src/WinRT.Runtime/Projections/Bindable.net5.cs`.
 *
 * This slice owns IBindable* RCW/CCW helpers plus the non-generic inspectable/object marshalling needed by
 * bindable collections. Full value-boxing and `IPropertyValue` parity remain in Runtime 1.17.
 */
typealias WinRTBindableProjectionMarshaler = WinRTProjectionMarshaler

// ComPtr owns both deterministic close and apartment-aware finalization.
internal class WinRTBindableInspectableValue(
    private val inspectable: IInspectableReference,
) : IWinRTObject, AutoCloseable {
    override val nativeObject: ComObjectReference
        get() = inspectable

    override val primaryTypeHandle: WinRTTypeHandle
        get() = bindableInspectableTypeHandle

    override fun close() = inspectable.close()

    override fun toString(): String = inspectable.tryGetRuntimeClassName() ?: "Inspectable(${inspectable.pointer.asRawAddress()})"
}

internal object WinRTBindableObjectMarshaller {
    fun createMarshaler(value: Any?): WinRTBindableProjectionMarshaler? {
        if (value == null) {
            return null
        }
        return WinRTBindableProjectionMarshaler.objectMarshaler(WinRTObjectMarshaller.createMarshaler(value))
    }

    fun fromManaged(value: Any?): RawAddress {
        if (value == null) {
            return PlatformAbi.nullPointer
        }
        return WinRTObjectMarshaller.fromManaged(value)
    }

    fun fromOwnedAbi(pointer: RawAddress): Any? {
        val result = ComWrappersSupport.withProjectionFailureCleanup(pointer) { fromBorrowedAbi(pointer) }
        disposeComAbi(pointer)
        return result
    }

    fun fromOwnedReference(reference: IUnknownReference?): Any? {
        if (reference == null) return null
        val managed = ComWrappersSupport.withProjectionFailureCleanup(reference) {
            WinRTInspectableComObject.findManagedValue(reference.pointer.asRawAddress())
        }
        if (managed != null) {
            reference.close()
            return managed
        }
        val inspectable = ComWrappersSupport.withProjectionFailureCleanup(reference) { reference.asInspectable() }
        ComWrappersSupport.withProjectionFailureCleanup(inspectable) { reference.close() }
        return project(inspectable)
    }

    fun fromBorrowedAbi(pointer: RawAddress): Any? {
        if (PlatformAbi.isNull(pointer)) return null
        WinRTInspectableComObject.findManagedValue(pointer)?.let { return it }
        val inspectable = acquireBorrowedInspectableReference(pointer) ?: throwNoInterface(IID.IInspectable)
        return project(inspectable)
    }

    private fun project(inspectable: IInspectableReference): Any {
        val value = ComWrappersSupport.withProjectionFailureCleanup(inspectable) {
            tryProjectInspectableValue(inspectable) ?: return WinRTBindableInspectableValue(inspectable)
        }
        inspectable.close()
        return value
    }
}

private fun retainBindableInput(pointer: RawAddress): RawAddress {
    if (!PlatformAbi.isNull(pointer)) WinRTPlatformApi.addRefRaw(pointer)
    return pointer
}

@InternalWinRTApi
object WinRTBindableIterableProjection {
    class FromAbiHelper internal constructor(
        private val iterable: WinRTBindableIterableReference,
    ) : Iterable<Any?>, IWinRTObject, AutoCloseable {
        override val nativeObject: ComObjectReference
            get() = iterable

        override val primaryTypeHandle: WinRTTypeHandle
            get() = bindableIterableTypeHandle

        override fun iterator(): Iterator<Any?> =
            WinRTBindableIteratorProjection.FromAbiHelper(iterable.first())

        override fun close() {
            iterable.close()
        }
    }

    fun createMarshaler(value: Iterable<Any?>?): WinRTBindableProjectionMarshaler? {
        if (value == null) {
            return null
        }
        borrowedProjectionMarshaler(value, bindableIterableTypeHandle)?.let { return it }
        return BindableCollectionAbi.iterableLayout.marshalCollection(value)
    }

    fun fromManaged(value: Iterable<Any?>?): RawAddress =
        if (value == null) {
            PlatformAbi.nullPointer
        } else {
            acquireProjectedAbiOr(value, bindableIterableTypeHandle) {
                BindableCollectionAbi.iterableLayout.detachCollection(value)
            }
        }

    fun fromBorrowedAbi(pointer: RawAddress): FromAbiHelper? =
        fromAbi(retainBindableInput(pointer))

    fun fromAbi(pointer: RawAddress): FromAbiHelper? {
        if (PlatformAbi.isNull(pointer)) return null
        val owner = ComWrappersSupport.withProjectionFailureCleanup(pointer) { WinRTBindableIterableReference(pointer) }
        return ComWrappersSupport.withProjectionFailureCleanup(owner) { FromAbiHelper(owner) }
    }

    fun fromAbi(reference: IUnknownReference): FromAbiHelper =
        checkNotNull(fromAbi(reference.queryOwnedInterfaceAbi(WinRTBindableInterfaceIds.IBindableIterable)))
}

@InternalWinRTApi
object WinRTBindableIteratorProjection {
    class FromAbiHelper internal constructor(
        private val iterator: WinRTBindableIteratorReference,
    ) : Iterator<Any?>, IWinRTObject, AutoCloseable {
        override val nativeObject: ComObjectReference
            get() = iterator

        override val primaryTypeHandle: WinRTTypeHandle
            get() = bindableIteratorTypeHandle

        private val state = IteratorState(iterator)

        override fun hasNext(): Boolean = state.hasCurrent

        override fun next(): Any? = state.takeNext()

        override fun close() {
            iterator.close()
        }
    }

    private val layout = iteratorLayout(
        WinRTBindableInterfaceIds.IBindableIterator,
        current = { target, result, _, _, _, _, _ ->
            val state = target as ManagedCollectionIterator<*>
            if (!state.hasCurrent) {
                KnownHResults.E_BOUNDS.value
            } else {
                RawAddress(result).writeReturnedPointer(WinRTBindableObjectMarshaller.fromManaged(state.current()))
                KnownHResults.S_OK.value
            }
        },
        getMany = { _, _, _, _, _, _, _ -> KnownHResults.E_NOTIMPL.value },
    )

    internal fun detachReference(managed: Iterator<Any?>): RawAddress =
        layout.detachCollection(ManagedCollectionIterator(managed))

    private class IteratorState(
        private val iterator: WinRTBindableIteratorReference,
    ) {
        var hasCurrent: Boolean = iterator.hasCurrent()
            private set
        private var currentValue: Any? = if (hasCurrent) {
            WinRTBindableObjectMarshaller.fromOwnedReference(iterator.currentOrNull())
        } else {
            null
        }

        fun takeNext(): Any? {
            if (!hasCurrent) {
                throw NoSuchElementException("IBindableIterator has no remaining elements.")
            }
            val value = currentValue
            hasCurrent = iterator.moveNext()
            currentValue = if (hasCurrent) {
                WinRTBindableObjectMarshaller.fromOwnedReference(iterator.currentOrNull())
            } else {
                null
            }
            return value
        }
    }
}

@InternalWinRTApi
object WinRTBindableVectorViewProjection {
    class FromAbiHelper internal constructor(
        private val vectorView: WinRTBindableVectorViewReference,
    ) : AbstractList<Any?>(), IWinRTObject, AutoCloseable {
        override val nativeObject: ComObjectReference
            get() = vectorView

        override val primaryTypeHandle: WinRTTypeHandle
            get() = bindableVectorViewTypeHandle

        override val size: Int
            get() = vectorView.size().toIntChecked("IBindableVectorView.Size")

        override fun get(index: Int): Any? {
            require(index >= 0) { "index must be non-negative." }
            return WinRTBindableObjectMarshaller.fromOwnedReference(vectorView.getAtOrNull(index.toUInt()))
        }

        override fun close() {
            vectorView.close()
        }
    }

    fun createMarshaler(value: List<Any?>?): WinRTBindableProjectionMarshaler? {
        if (value == null) {
            return null
        }
        borrowedProjectionMarshaler(value, bindableVectorViewTypeHandle)?.let { return it }
        return BindableCollectionAbi.viewLayout.marshalCollection(value)
    }

    fun fromManaged(value: List<Any?>?): RawAddress =
        if (value == null) {
            PlatformAbi.nullPointer
        } else {
            acquireProjectedAbiOr(value, bindableVectorViewTypeHandle) {
                BindableCollectionAbi.viewLayout.detachCollection(value)
            }
        }

    fun fromBorrowedAbi(pointer: RawAddress): FromAbiHelper? =
        fromAbi(retainBindableInput(pointer))

    fun fromAbi(pointer: RawAddress): FromAbiHelper? {
        if (PlatformAbi.isNull(pointer)) return null
        val owner = ComWrappersSupport.withProjectionFailureCleanup(pointer) { WinRTBindableVectorViewReference(pointer) }
        return ComWrappersSupport.withProjectionFailureCleanup(owner) { FromAbiHelper(owner) }
    }

    fun fromAbi(reference: IUnknownReference): FromAbiHelper =
        checkNotNull(fromAbi(reference.queryOwnedInterfaceAbi(WinRTBindableInterfaceIds.IBindableVectorView)))
}

@InternalWinRTApi
object WinRTBindableVectorProjection {
    class FromAbiHelper internal constructor(
        private val vector: WinRTBindableVectorReference,
    ) : AbstractMutableList<Any?>(), IWinRTObject, AutoCloseable {
        override val nativeObject: ComObjectReference
            get() = vector

        override val primaryTypeHandle: WinRTTypeHandle
            get() = bindableVectorTypeHandle

        override val size: Int
            get() = vector.size().toIntChecked("IBindableVector.Size")

        override fun get(index: Int): Any? {
            require(index >= 0) { "index must be non-negative." }
            return WinRTBindableObjectMarshaller.fromOwnedReference(vector.getAtOrNull(index.toUInt()))
        }

        override fun set(index: Int, element: Any?): Any? {
            val previous = get(index)
            WinRTBindableObjectMarshaller.createMarshaler(element).use { marshaler ->
                vector.setAt(index.toUInt(), marshaler?.abi ?: PlatformAbi.nullPointer)
            }
            return previous
        }

        override fun add(index: Int, element: Any?) {
            require(index >= 0) { "index must be non-negative." }
            WinRTBindableObjectMarshaller.createMarshaler(element).use { marshaler ->
                if (index == size) {
                    vector.append(marshaler?.abi ?: PlatformAbi.nullPointer)
                } else {
                    vector.insertAt(index.toUInt(), marshaler?.abi ?: PlatformAbi.nullPointer)
                }
            }
        }

        override fun removeAt(index: Int): Any? {
            val previous = get(index)
            vector.removeAt(index.toUInt())
            return previous
        }

        override fun clear() {
            vector.clear()
        }

        override fun close() {
            vector.close()
        }
    }

    fun createMarshaler(value: MutableList<Any?>?): WinRTBindableProjectionMarshaler? {
        if (value == null) {
            return null
        }
        borrowedProjectionMarshaler(value, bindableVectorTypeHandle)?.let { return it }
        return BindableCollectionAbi.vectorLayout.marshalCollection(value)
    }

    fun fromManaged(value: MutableList<Any?>?): RawAddress =
        if (value == null) {
            PlatformAbi.nullPointer
        } else {
            acquireProjectedAbiOr(value, bindableVectorTypeHandle) {
                BindableCollectionAbi.vectorLayout.detachCollection(value)
            }
        }

    fun fromBorrowedAbi(pointer: RawAddress): FromAbiHelper? =
        fromAbi(retainBindableInput(pointer))

    fun fromAbi(pointer: RawAddress): FromAbiHelper? {
        if (PlatformAbi.isNull(pointer)) return null
        val owner = ComWrappersSupport.withProjectionFailureCleanup(pointer) { WinRTBindableVectorReference(pointer) }
        return ComWrappersSupport.withProjectionFailureCleanup(owner) { FromAbiHelper(owner) }
    }

    fun fromAbi(reference: IUnknownReference): FromAbiHelper =
        checkNotNull(fromAbi(reference.queryOwnedInterfaceAbi(WinRTBindableInterfaceIds.IBindableVector)))
}

// A definition contains only ABI slots. Each COM identity supplies its own list or cursor.
internal fun bindableVectorDefinition(): WinRTInspectableInterfaceDefinition = BindableCollectionAbi.vector
internal fun bindableIterableDefinition(): WinRTInspectableInterfaceDefinition = BindableCollectionAbi.iterable

private object BindableCollectionAbi : CollectionVectorSlots<Any?>(ComAbiValueKind.Pointer) {
    override fun read(word: Long): Any? = WinRTBindableObjectMarshaller.fromBorrowedAbi(RawAddress(word))
    override fun write(destination: RawAddress, value: Any?) =
        destination.writeReturnedPointer(WinRTBindableObjectMarshaller.fromManaged(value))
    override fun createView(source: List<Any?>): RawAddress = viewLayout.detachCollection(source)

    val iterable = WinRTInspectableInterfaceDefinition(
        interfaceId = WinRTBindableInterfaceIds.IBindableIterable,
        methods = listOf(
            managedCollectionMethod(ComMethodSignatures.HResult_Ptr) { target, result, _, _, _, _, _ ->
                val cursor = (target as Iterable<*>).iterator()
                RawAddress(result).writeReturnedPointer(WinRTBindableIteratorProjection.detachReference(cursor))
                KnownHResults.S_OK.value
            },
        ),
    )
    val iterableLayout = WinRTCcwDefinition(listOf(iterable), iterable.interfaceId)

    private val view = view(WinRTBindableInterfaceIds.IBindableVectorView)
    val viewLayout = WinRTCcwDefinition(listOf(iterable, view), view.interfaceId)
    val vector = vector(WinRTBindableInterfaceIds.IBindableVector)
    val vectorLayout = WinRTCcwDefinition(listOf(iterable, vector), vector.interfaceId)
}

private val bindableInspectableTypeHandle =
    WinRTTypeHandle("kotlin.Any?", IID.IInspectable)

private val bindableIterableTypeHandle =
    WinRTTypeHandle("kotlin.collections.Iterable<kotlin.Any?>", WinRTBindableInterfaceIds.IBindableIterable)

private val bindableIteratorTypeHandle =
    WinRTTypeHandle("kotlin.collections.Iterator<kotlin.Any?>", WinRTBindableInterfaceIds.IBindableIterator)

private val bindableVectorViewTypeHandle =
    WinRTTypeHandle("kotlin.collections.List<kotlin.Any?>", WinRTBindableInterfaceIds.IBindableVectorView)

private val bindableVectorTypeHandle =
    WinRTTypeHandle("kotlin.collections.MutableList<kotlin.Any?>", WinRTBindableInterfaceIds.IBindableVector)
