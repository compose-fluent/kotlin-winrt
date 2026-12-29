package io.github.composefluent.winrt.runtime

/** Thread-confined scratch storage. Platform frames own the actual memory and its lifetime. */
internal abstract class NativeScratchFrameStack<F : Any>(private val kind: String) {
    private var primary: F? = null
    private var nested: ArrayList<F>? = null
    private var depth = 0

    protected abstract fun createFrame(): F

    // Keep typed activation at the call site, including primitive size/alignment arguments.
    // A failed resize or initialization must leave the previous top and depth unchanged.
    protected inline fun acquireFrame(activate: (F) -> Unit): F {
        val frame = if (depth == 0) primary ?: createPrimary() else nestedFrame()
        activate(frame)
        depth++
        return frame
    }

    private fun createPrimary(): F = createFrame().also { primary = it }

    private fun nestedFrame(): F {
        val frames = nested ?: ArrayList<F>(1).also { nested = it }
        val index = depth - 1
        if (index < frames.size) return frames[index]
        return createFrame().also { frames.add(it) }
    }

    protected fun topFrame(): F? = when (depth) {
        0 -> null
        1 -> primary
        else -> checkNotNull(nested)[depth - 2]
    }

    internal fun release(frame: F) {
        check(topFrame() === frame) { "Native $kind frames must close in reverse acquisition order." }
        depth--
    }
}
