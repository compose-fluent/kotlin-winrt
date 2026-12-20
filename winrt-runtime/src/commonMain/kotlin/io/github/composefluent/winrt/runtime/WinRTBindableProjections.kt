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

    internal class ToAbiHelper(managed: Iterable<Any?>) {
        private val host = createCollectionHost(managed, BindableCollectionAbi.iterableLayout)

        fun createMarshaler(): WinRTBindableProjectionMarshaler =
            WinRTProjectionMarshaler.hosted(host, WinRTBindableInterfaceIds.IBindableIterable)

        fun detachReference(): RawAddress = host.detachReference(WinRTBindableInterfaceIds.IBindableIterable)
    }

    fun createMarshaler(value: Iterable<Any?>?): WinRTBindableProjectionMarshaler? {
        if (value == null) {
            return null
        }
        borrowedProjectionMarshaler(value, bindableIterableTypeHandle)?.let { return it }
        return ToAbiHelper(value).createMarshaler()
    }

    fun fromManaged(value: Iterable<Any?>?): RawAddress =
        if (value == null) {
            PlatformAbi.nullPointer
        } else {
            acquireProjectedAbiOr(value, bindableIterableTypeHandle) { ToAbiHelper(value).detachReference() }
        }

    fun fromAbi(pointer: RawAddress): FromAbiHelper? =
        if (PlatformAbi.isNull(pointer)) {
            null
        } else {
            FromAbiHelper(WinRTBindableIterableReference(pointer, WinRTBindableInterfaceIds.IBindableIterable))
        }

    fun fromAbi(reference: IUnknownReference): FromAbiHelper {
        val owned = reference.queryOwnedInterfaceAbi(WinRTBindableInterfaceIds.IBindableIterable)
        return FromAbiHelper(ComWrappersSupport.withProjectionFailureCleanup(owned) { WinRTBindableIterableReference(owned) })
    }
}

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

    private val iteratorDefinition = WinRTInspectableInterfaceDefinition(
        interfaceId = WinRTBindableInterfaceIds.IBindableIterator,
        methods = listOf(
            managedCollectionMethod(ComMethodSignatures.HResult_Ptr) { target, result, _, _, _, _, _ ->
                val state = target as ManagedIteratorState
                if (!state.hasCurrent) return@managedCollectionMethod KnownHResults.E_BOUNDS.value
                RawAddress(result).writeReturnedPointer(WinRTBindableObjectMarshaller.fromManaged(state.currentValue))
                KnownHResults.S_OK.value
            },
            managedCollectionMethod(ComMethodSignatures.HResult_Ptr) { target, result, _, _, _, _, _ ->
                RawAddress(result).writeBoolean((target as ManagedIteratorState).hasCurrent)
                KnownHResults.S_OK.value
            },
            managedCollectionMethod(ComMethodSignatures.HResult_Ptr) { target, result, _, _, _, _, _ ->
                RawAddress(result).writeBoolean((target as ManagedIteratorState).moveNext())
                KnownHResults.S_OK.value
            },
            managedCollectionMethod(ComMethodSignatures.HResult_Int32_Ptr_Ptr) { _, _, _, _, _, _, _ ->
                KnownHResults.E_NOTIMPL.value
            },
        ),
    )
    private val iteratorLayout = WinRTCcwDefinition(listOf(iteratorDefinition), iteratorDefinition.interfaceId)

    internal class ToAbiHelper(managed: Iterator<Any?>) {
        private val host = createCollectionHost(ManagedIteratorState(managed), iteratorLayout)

        fun createMarshaler(): WinRTBindableProjectionMarshaler =
            WinRTProjectionMarshaler.hosted(host, WinRTBindableInterfaceIds.IBindableIterator)

        fun detachReference(): RawAddress = host.detachReference(WinRTBindableInterfaceIds.IBindableIterator)
    }

    internal fun detachReference(managed: Iterator<Any?>): RawAddress =
        ToAbiHelper(managed).detachReference()

    private class ManagedIteratorState(
        iterator: Iterator<Any?>,
    ) {
        private val iterator = iterator
        var hasCurrent: Boolean = iterator.hasNext()
            private set
        var currentValue: Any? = if (hasCurrent) iterator.next() else null
            private set

        fun moveNext(): Boolean {
            hasCurrent = iterator.hasNext()
            currentValue = if (hasCurrent) iterator.next() else null
            return hasCurrent
        }
    }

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

    internal class ToAbiHelper(managed: List<Any?>) {
        private val host = createCollectionHost(managed, BindableCollectionAbi.viewLayout)

        fun createMarshaler(): WinRTBindableProjectionMarshaler =
            WinRTProjectionMarshaler.hosted(host, WinRTBindableInterfaceIds.IBindableVectorView)

        fun detachReference(): RawAddress = host.detachReference(WinRTBindableInterfaceIds.IBindableVectorView)
    }

    fun createMarshaler(value: List<Any?>?): WinRTBindableProjectionMarshaler? {
        if (value == null) {
            return null
        }
        borrowedProjectionMarshaler(value, bindableVectorViewTypeHandle)?.let { return it }
        return ToAbiHelper(value).createMarshaler()
    }

    fun fromManaged(value: List<Any?>?): RawAddress =
        if (value == null) {
            PlatformAbi.nullPointer
        } else {
            acquireProjectedAbiOr(value, bindableVectorViewTypeHandle) { ToAbiHelper(value).detachReference() }
        }

    fun fromAbi(pointer: RawAddress): FromAbiHelper? =
        if (PlatformAbi.isNull(pointer)) {
            null
        } else {
            FromAbiHelper(WinRTBindableVectorViewReference(pointer, WinRTBindableInterfaceIds.IBindableVectorView))
        }

    fun fromAbi(reference: IUnknownReference): FromAbiHelper {
        val owned = reference.queryOwnedInterfaceAbi(WinRTBindableInterfaceIds.IBindableVectorView)
        return FromAbiHelper(ComWrappersSupport.withProjectionFailureCleanup(owned) { WinRTBindableVectorViewReference(owned) })
    }
}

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

    internal class ToAbiHelper(managed: MutableList<Any?>) {
        private val host = createCollectionHost(managed, BindableCollectionAbi.vectorLayout)
        fun createMarshaler(): WinRTBindableProjectionMarshaler =
            WinRTProjectionMarshaler.hosted(host, WinRTBindableInterfaceIds.IBindableVector)

        fun detachReference(): RawAddress = host.detachReference(WinRTBindableInterfaceIds.IBindableVector)
    }

    fun createMarshaler(value: MutableList<Any?>?): WinRTBindableProjectionMarshaler? {
        if (value == null) {
            return null
        }
        borrowedProjectionMarshaler(value, bindableVectorTypeHandle)?.let { return it }
        return ToAbiHelper(value).createMarshaler()
    }

    fun fromManaged(value: MutableList<Any?>?): RawAddress =
        if (value == null) {
            PlatformAbi.nullPointer
        } else {
            acquireProjectedAbiOr(value, bindableVectorTypeHandle) { ToAbiHelper(value).detachReference() }
        }

    fun fromAbi(pointer: RawAddress): FromAbiHelper? =
        if (PlatformAbi.isNull(pointer)) {
            null
        } else {
            FromAbiHelper(WinRTBindableVectorReference(pointer, WinRTBindableInterfaceIds.IBindableVector))
        }

    fun fromAbi(reference: IUnknownReference): FromAbiHelper {
        val owned = reference.queryOwnedInterfaceAbi(WinRTBindableInterfaceIds.IBindableVector)
        return FromAbiHelper(ComWrappersSupport.withProjectionFailureCleanup(owned) { WinRTBindableVectorReference(owned) })
    }
}

// A definition contains only ABI slots. Each COM identity supplies its own list or cursor.
internal fun bindableVectorDefinition(): WinRTInspectableInterfaceDefinition = BindableCollectionAbi.vector
internal fun bindableIterableDefinition(): WinRTInspectableInterfaceDefinition = BindableCollectionAbi.iterable

private object BindableCollectionAbi {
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

    private val getAt = managedCollectionMethod(ComMethodSignatures.HResult_Int32_Ptr) { target, index, result, _, _, _, _ ->
        val list = target as List<*>
        val position = index.toInt()
        if (position !in list.indices) return@managedCollectionMethod KnownHResults.E_BOUNDS.value
        RawAddress(result).writeReturnedPointer(WinRTBindableObjectMarshaller.fromManaged(list[position]))
        KnownHResults.S_OK.value
    }
    private val size = managedCollectionMethod(ComMethodSignatures.HResult_Ptr) { target, result, _, _, _, _, _ ->
        RawAddress(result).writeUInt32((target as List<*>).size.toUInt())
        KnownHResults.S_OK.value
    }
    private val indexOf = managedCollectionMethod(ComMethodSignatures.HResult_Ptr_Ptr_Ptr) { target, raw, index, found, _, _, _ ->
        val value = WinRTBindableObjectMarshaller.fromBorrowedAbi(RawAddress(raw))
        val position = (target as List<*>).indexOf(value)
        RawAddress(found).writeBoolean(position >= 0)
        RawAddress(index).writeUInt32(position.coerceAtLeast(0).toUInt())
        KnownHResults.S_OK.value
    }
    private val view = WinRTInspectableInterfaceDefinition(
        interfaceId = WinRTBindableInterfaceIds.IBindableVectorView,
        methods = listOf(getAt, size, indexOf),
    )
    val viewLayout = WinRTCcwDefinition(listOf(iterable, view), view.interfaceId)

    @Suppress("UNCHECKED_CAST")
    val vector = WinRTInspectableInterfaceDefinition(
        interfaceId = WinRTBindableInterfaceIds.IBindableVector,
        methods = listOf(
            getAt,
            size,
            managedCollectionMethod(ComMethodSignatures.HResult_Ptr) { target, result, _, _, _, _, _ ->
                val reference = WinRTBindableVectorViewProjection.ToAbiHelper(target as List<*>).detachReference()
                RawAddress(result).writeReturnedPointer(reference)
                KnownHResults.S_OK.value
            },
            indexOf,
            managedCollectionMethod(ComMethodSignatures.HResult_Int32_Ptr) { target, index, raw, _, _, _, _ ->
                val list = target as MutableList<Any?>
                val position = index.toInt()
                if (position !in list.indices) return@managedCollectionMethod KnownHResults.E_BOUNDS.value
                list[position] = WinRTBindableObjectMarshaller.fromBorrowedAbi(RawAddress(raw))
                KnownHResults.S_OK.value
            },
            managedCollectionMethod(ComMethodSignatures.HResult_Int32_Ptr) { target, index, raw, _, _, _, _ ->
                val list = target as MutableList<Any?>
                val position = index.toInt()
                if (position !in 0..list.size) return@managedCollectionMethod KnownHResults.E_BOUNDS.value
                list.add(position, WinRTBindableObjectMarshaller.fromBorrowedAbi(RawAddress(raw)))
                KnownHResults.S_OK.value
            },
            managedCollectionMethod(ComMethodSignatures.HResult_Int32) { target, index, _, _, _, _, _ ->
                val list = target as MutableList<*>
                val position = index.toInt()
                if (position !in list.indices) return@managedCollectionMethod KnownHResults.E_BOUNDS.value
                list.removeAt(position)
                KnownHResults.S_OK.value
            },
            managedCollectionMethod(ComMethodSignatures.HResult_Ptr) { target, raw, _, _, _, _, _ ->
                (target as MutableList<Any?>).add(WinRTBindableObjectMarshaller.fromBorrowedAbi(RawAddress(raw)))
                KnownHResults.S_OK.value
            },
            managedCollectionMethod(ComMethodSignatures.HResult) { target, _, _, _, _, _, _ ->
                val list = target as MutableList<*>
                if (list.isEmpty()) return@managedCollectionMethod KnownHResults.E_BOUNDS.value
                list.removeAt(list.lastIndex)
                KnownHResults.S_OK.value
            },
            managedCollectionMethod(ComMethodSignatures.HResult) { target, _, _, _, _, _, _ ->
                (target as MutableList<*>).clear()
                KnownHResults.S_OK.value
            },
        ),
    )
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
