package io.github.composefluent.winrt.runtime

import windows.foundation.EventHandler
import windows.foundation.EventRegistrationToken

/**
 * Owns successive, freshly constructed contents of one UI slot. Replacing the content or
 * closing the host ends its lifetime. Temporary unload, reattachment and template recycling
 * leave it alone. Cache owners should keep their own [WinRTLifetime] instead of handing back
 * a previously retired instance.
 *
 * [readContent] returns the mounted Kotlin instance after a failed [install].
 * [observeUnload] runs immediately before detaching a mounted root. Return a removable
 * listener that signals the actual unload, or null for content that isn't loaded.
 * XAML can post descendant Unloaded events separately. Supply CompositionTarget.rendering
 * as [rendering] to wait for the subsequent frame, then [enqueue] on this UI thread.
 * Without these hooks the caller must provide the same ordering in [enqueue] itself.
 * A false enqueue result indicates dispatcher shutdown.
 */
class WinUIXamlContentHost<T : Any>(
    private val readContent: () -> Any?,
    private val install: (T) -> Unit,
    private val enqueue: (() -> Unit) -> Boolean,
    private val rendering: WinRTEvent<EventHandler<Any?>>? = null,
    private val observeUnload: ((T, () -> Unit) -> AutoCloseable?)? = null,
) : AutoCloseable {
    private class Mount<T : Any>(val value: T, val lifetime: WinRTLifetime)
    private enum class Phase { Attached, Detached, Ready }

    // One listener per replacement attempt. A late signal from a rolled-back attempt cannot
    // release the next generation, even if the same root is subsequently replaced for real.
    private inner class Retirement(val mount: Mount<T>) {
        var committed = false
        var phase = Phase.Attached
        val listener = observeUnload?.invoke(mount.value) {
            checkThread()
            if (phase == Phase.Attached) {
                phase = if (rendering == null) Phase.Ready else Phase.Detached
                if (committed && !replacing) schedule()
            }
        }

        init {
            if (listener == null) phase = Phase.Ready
        }
    }

    private val thread = platformCurrentThreadToken()
    private var active: Mount<T>? = null
    private val retired = mutableListOf<Retirement>()
    private var replacing = false
    private var closed = false
    private var scheduled = false
    private var frameToken: EventRegistrationToken? = null

    val content: T? get() = active?.value

    private fun checkThread() {
        check(thread == platformCurrentThreadToken()) { "XAML host accessed from a different thread" }
    }

    /** On failure [content] still describes the committed generation, even for a throwing setter. */
    fun replace(create: WinRTLifetime.() -> T): T {
        checkThread()
        check(!closed && !replacing) { "XAML host is closed or already replacing content" }
        replacing = true
        val next = WinRTLifetime()
        var failure: Throwable? = null
        var pending: Retirement? = null
        try {
            val value = next.capture(create)
            check(!closed && !next.isClosed) { "XAML host closed during construction" }
            check(value !== content && retired.none { it.mount.value === value }) {
                "Replacement requires a fresh content instance"
            }
            val mount = Mount(value, next)
            pending = active?.let { Retirement(it) }
            check(!closed) { "XAML host closed before installation" }
            try {
                install(value)
            } catch (error: Throwable) {
                var mounted: Any? = content
                error.attemptRelease { mounted = readContent() }
                if (mounted !== value) {
                    if (mounted !== content) active = null
                    throw error
                }
                failure = error
            }
            active = mount
        } catch (error: Throwable) {
            failure = error.attemptRelease { next.close() }
        }
        if (pending != null) {
            if (active === pending.mount) {
                failure = failure.attemptRelease { pending.listener?.close() }
            } else {
                pending.committed = true
                retired.add(pending)
            }
        }
        if (!closed && retired.isNotEmpty()) failure = failure.attemptRelease { schedule() }
        replacing = false
        if (closed) failure = failure.attemptRelease { finishClose() }
        failure?.let { throw it }
        return checkNotNull(content) { "XAML host closed during installation" }
    }

    private fun schedule() {
        val frames = rendering
        if (frames != null && frameToken == null && retired.any { it.phase == Phase.Detached }) {
            try {
                val token = frames.addUnscoped { _, _ -> afterFrame() }
                if (closed) frames.remove(token) else frameToken = token
            } catch (error: Throwable) {
                finishFrame()
                error.attemptRelease { dispatch() }
                throw error
            }
        }
        if (retired.any { it.phase == Phase.Ready }) dispatch()
    }

    private fun finishFrame() {
        for (item in retired) if (item.phase == Phase.Detached) item.phase = Phase.Ready
    }

    private fun afterFrame() {
        checkThread()
        val token = frameToken ?: return
        frameToken = null
        // Freeze the set before calling out. A newer detach must see its own rendering boundary.
        finishFrame()
        val failure = null.attemptRelease { rendering?.remove(token) }
        failure.attemptRelease { dispatch() }?.let { throw it }
    }

    private fun dispatch() {
        if (scheduled) return
        scheduled = true
        val accepted = try {
            enqueue(::drain)
        } catch (error: Throwable) {
            error.attemptRelease { drain() }
            throw error
        }
        if (!accepted) drain()
    }

    private fun drain() {
        checkThread()
        var failure: Throwable? = null
        while (true) {
            val index = retired.indexOfFirst { closed || it.phase == Phase.Ready }
            if (index < 0) break
            val previous = retired.removeAt(index)
            previous.committed = false
            failure = failure.attemptRelease { previous.listener?.close() }
            failure = failure.attemptRelease { previous.mount.lifetime.close() }
        }
        scheduled = false
        failure?.let { throw it }
    }

    private fun finishClose() {
        val current = active
        active = null
        val token = frameToken
        frameToken = null
        val unhook = null.attemptRelease { if (token != null) rendering?.remove(token) }
        val failure = unhook.attemptRelease { drain() }
        failure.attemptRelease { current?.lifetime?.close() }?.let { throw it }
    }

    override fun close() {
        checkThread()
        if (closed) return
        closed = true
        if (!replacing) finishClose()
    }
}
