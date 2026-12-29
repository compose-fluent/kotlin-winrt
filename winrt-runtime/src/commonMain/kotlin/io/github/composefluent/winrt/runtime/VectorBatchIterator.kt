package io.github.composefluent.winrt.runtime

/** Keep only projected elements between calls. Kotlin iterators have no close protocol. */
internal class VectorBatchIterator<T>(
    private val owner: FusedClosedCollectionOwner,
    private val slot: Int,
    private val adapter: WinRTReferenceValueAdapter<T>,
    private val mutable: MutableList<T>? = null,
) : MutableIterator<T> {
    private var batch: List<T> = emptyList()
    private var offset = 0
    private var cursor = 0
    private var finished = false
    private var removable = false

    override fun hasNext(): Boolean {
        if (offset < batch.size) return true
        if (finished) return false
        batch = readBatch()
        offset = 0
        finished = batch.isEmpty()
        return !finished
    }

    override fun next(): T {
        if (!hasNext()) throw NoSuchElementException()
        removable = true
        cursor++
        return batch[offset++]
    }

    override fun remove() {
        val list = mutable ?: throw UnsupportedOperationException()
        check(removable)
        list.removeAt(cursor - 1)
        cursor--
        removable = false
        batch = emptyList()
        offset = 0
    }

    @RetainNativeEntry @NoNativeInline
    private fun readBatch(): List<T> {
        val layout = adapter.elementAbiLayout
        val bytes = layout.byteSize * CAPACITY
        return acquireNativeStructScratchFrame(bytes + 4, maxOf(4L, layout.byteAlignment)).use { frame ->
            val items = frame.pointer
            val count = PlatformAbi.slice(items, bytes, 4)
            var failure: Throwable? = null
            try {
                owner.withVectorPointer { active ->
                    WinRTPlatformApi.checkSucceededRaw(
                        ComVtableInvoker.invokeArgs(active, slot, cursor.toUInt(), CAPACITY, items, count),
                    )
                }
                val actual = PlatformAbi.readInt32(count)
                check(actual in 0..CAPACITY) { "GetMany returned an invalid count of ${actual.toUInt()}" }
                List(actual) { adapter.readElement(adapter.elementAt(items, it)) }
            } catch (error: Throwable) {
                failure = error
                throw error
            } finally {
                // A failed call can leave a sparse output, even with count == 0.
                var error = failure
                for (index in CAPACITY - 1 downTo 0) {
                    error = error.attemptRelease { adapter.disposeElement(adapter.elementAt(items, index)) }
                }
                if (failure == null) error?.let { throw it }
            }
        }
    }

    private companion object {
        const val CAPACITY = 32
    }
}
