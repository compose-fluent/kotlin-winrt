package io.github.composefluent.winrt.runtime

import java.lang.classfile.ClassFile
import java.lang.classfile.instruction.InvokeInstruction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@WinRTDelegateType
private fun interface JvmPresenceCallback {
    operator fun invoke(): Int
}

private class JvmPresenceSource(override val nativeObject: ComObjectReference) : WinRTNativeProjectionInput {
    var projectedReads = 0
    var fallback: JvmPresenceCallback? = null

    @get:WinRTDelegateResultGetter(6)
    val callback: JvmPresenceCallback?
        get() {
            projectedReads++
            return fallback
        }

    @get:WinRTDelegateResultGetter(6)
    val required: JvmPresenceCallback get() = checkNotNull(fallback)

    @get:WinRTDelegateResultGetter(5)
    val invalidSlot: JvmPresenceCallback? get() = fallback

    val unmarked: JvmPresenceCallback? get() = fallback

    @get:WinRTDelegateResultGetter(6)
    val otherType: Any? get() = fallback
}

private open class OverridablePresence(override val nativeObject: ComObjectReference) : WinRTNativeProjectionInput {
    @get:WinRTDelegateResultGetter(6)
    open val callback: JvmPresenceCallback? get() = null
}

private class NotAnExactProjection(override val nativeObject: ComObjectReference) : IWinRTObject {
    @get:WinRTDelegateResultGetter(6)
    val callback: JvmPresenceCallback? get() = null
}

private object JvmPresenceCalls {
    fun present(source: JvmPresenceSource) = source.callback != null
    fun missing(source: JvmPresenceSource) = null === source.callback
    fun overridable(source: OverridablePresence) = source.callback == null
    fun unsupported(source: NotAnExactProjection) = source.callback == null
    fun returned(source: JvmPresenceSource) = source.callback
    fun alias(source: JvmPresenceSource): Boolean {
        val alias = source.callback
        return alias != null
    }
    fun discarded(source: JvmPresenceSource) { source.callback }
    fun invoke(source: JvmPresenceSource) = source.callback!!.invoke()
    fun deferred(source: JvmPresenceSource): () -> Boolean {
        val value = source.callback
        return { value != null }
    }
}

class JvmDelegatePresenceTest {
    @Test
    fun only_direct_comparisons_bypass_the_projected_getter() {
        val owner = JvmPresenceCalls::class.java
        val bytes = checkNotNull(owner.getResourceAsStream("JvmPresenceCalls.class")).use { it.readBytes() }
        val methods = ClassFile.of().parse(bytes).methods().associate { method ->
            method.methodName().stringValue() to method.code().orElseThrow().elementStream().toList()
                .filterIsInstance<InvokeInstruction>().map { it.name().stringValue() }
        }
        for (name in listOf("present", "missing")) {
            val calls = methods.getValue(name)
            assertEquals(1, calls.count { it == "isTemporaryDelegateResultNull" }, calls.toString())
            assertFalse("getCallback" in calls)
        }
        for (name in listOf("returned", "alias", "discarded", "invoke", "deferred", "overridable", "unsupported")) {
            val calls = methods.getValue(name)
            assertEquals(1, calls.count { it == "getCallback" }, calls.toString())
            assertFalse("isTemporaryDelegateResultNull" in calls)
        }
    }

    @Test
    fun reentrant_close_keeps_the_getter_alive_and_releases_each_out_pointer() {
        val iid = Guid("e6704419-0998-43bf-9d14-d66ecfbc6f50")
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, emptyList()))).use { target ->
            val initial = target.currentReferenceCount()
            for (hr in listOf(KnownHResults.S_OK, KnownHResults.E_FAIL)) {
                var closeDuringCall: () -> Unit = {}
                var calls = 0
                val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                    calls++
                    PlatformAbi.writePointer(args.single() as RawAddress, checkNotNull(target.tryCreateDetachedReference(iid)))
                    closeDuringCall()
                    hr.value
                }
                WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(getter)))).use { publisher ->
                    val baseline = publisher.currentReferenceCount()
                    publisher.createPrimaryReference().use { owner ->
                        val source = JvmPresenceSource(owner)
                        var duringCall = -1
                        closeDuringCall = {
                            owner.close()
                            duringCall = publisher.currentReferenceCount()
                        }
                        if (hr == KnownHResults.S_OK) {
                            assertTrue(JvmPresenceCalls.present(source))
                        } else {
                            val failure = assertFailsWith<WinRTRuntimeException> { JvmPresenceCalls.present(source) }
                            assertEquals(hr, failure.hResult)
                        }
                        assertEquals(baseline + 1, duringCall)
                        assertEquals(baseline, publisher.currentReferenceCount())
                        assertEquals(initial, target.currentReferenceCount())
                        assertEquals(0, source.projectedReads)
                        assertEquals(1, calls)
                    }
                }
            }
        }
    }

    @Test
    @Suppress("SENSELESS_COMPARISON")
    fun failures_and_escapes_do_not_reissue_the_getter_or_leak_its_result() {
        val iid = Guid("73ebaece-6b56-45a2-8071-d30b7080683f")
        var calls = 0
        var present = true
        var code = KnownHResults.S_OK
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, emptyList()))).use { target ->
            val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                calls++
                val owned = if (present) checkNotNull(target.tryCreateDetachedReference(iid)) else RawAddress.Null
                PlatformAbi.writePointer(args.single() as RawAddress, owned)
                code.value
            }
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(getter)))).use { publisher ->
                publisher.createPrimaryReference().use { reference ->
                    val source = JvmPresenceSource(reference)
                    val initial = target.currentReferenceCount()
                    var receivers = 0
                    fun receiver(): JvmPresenceSource {
                        receivers++
                        return source
                    }
                    assertTrue(receiver().callback !== null)
                    assertFalse(null == receiver().callback)
                    assertTrue(JvmPresenceCalls.present(source))
                    assertFalse(JvmPresenceCalls.missing(source))
                    present = false
                    assertTrue(receiver().callback == null)
                    assertFalse(null !== receiver().callback)
                    assertEquals(4, receivers)
                    assertEquals(6, calls)
                    assertEquals(initial, target.currentReferenceCount())
                    for (writeResult in listOf(false, true)) {
                        present = writeResult
                        code = KnownHResults.E_FAIL
                        val error = assertFailsWith<WinRTRuntimeException> { JvmPresenceCalls.present(source) }
                        assertEquals(code, error.hResult)
                        assertEquals(initial, target.currentReferenceCount())
                    }
                    assertEquals(8, calls)
                    assertEquals(0, source.projectedReads)

                    assertNull(JvmPresenceCalls.returned(source))
                    assertFalse(JvmPresenceCalls.alias(source))
                    JvmPresenceCalls.discarded(source)
                    assertFailsWith<IllegalStateException> { source.required == null }
                    val previous = JvmPresenceCalls.deferred(source)
                    source.fallback = JvmPresenceCallback { 42 }
                    assertFalse(previous())
                    assertFalse(source.invalidSlot == null)
                    assertFalse(source.unmarked == null)
                    assertFalse(source.otherType == null)
                    assertTrue(JvmPresenceCalls.overridable(OverridablePresence(reference)))
                    assertTrue(JvmPresenceCalls.unsupported(NotAnExactProjection(reference)))
                    assertEquals(42, JvmPresenceCalls.invoke(source))
                    assertEquals(5, source.projectedReads)
                    assertEquals(8, calls)
                    assertEquals(initial, target.currentReferenceCount())
                }
            }
        }
    }
}
