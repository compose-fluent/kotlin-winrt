package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ComObjectReferenceOwnershipTest {
    @Test
    fun owned_cast_keeps_agile_result_embedded_and_consumes_source_once() {
        var releases = 0
        val source = reference { releases++ }
        assertSame(source, castOwnedInspectableReference(source, IID.IInspectable))
        val result = castOwnedInspectableReference(source, IID.IAgileObject)
        assertTrue(source.isDisposed)
        assertTrue(result.hasEmbeddedOwner)
        assertEquals(IID.IAgileObject, result.interfaceId)
        assertEquals(result.pointer, result.embeddedCallPointer)
        assertEquals(0, releases)
        result.close()
        result.close()
        assertEquals(1, releases)
    }

    @Test
    fun projection_rollback_closes_once_and_preserves_the_primary_failure() {
        // C++/WinRT drops an adopted interface during unwind. A Kotlin close may
        // also throw, so its failure must remain attached to the original one.
        val projectionFailure = IllegalArgumentException("projection")
        val closeFailure = IllegalStateException("close")
        var closes = 0
        val owner = AutoCloseable {
            closes++
            throw closeFailure
        }
        assertEquals(7, ComWrappersSupport.withProjectionFailureCleanup(owner) { 7 })
        assertEquals(0, closes)
        val caught = assertFailsWith<IllegalArgumentException> {
            ComWrappersSupport.withProjectionFailureCleanup(owner) { throw projectionFailure }
        }
        assertSame(projectionFailure, caught)
        assertEquals(listOf(closeFailure), caught.suppressedExceptions)
        assertEquals(1, closes)
    }

    // CsWinRT IInspectable.net5.cs/IWinRTObject.net5.cs retain lazy QI references on the RCW.
    // Kotlin's explicit owner close must release that graph without waiting for GC.
    @Test
    fun parent_close_releases_lazy_interfaces_and_tolerates_already_closed_children() {
        var cleanupCount = 0
        val parent = reference { cleanupCount++ }
        assertTrue(parent.hasEmbeddedOwner)
        val first = acquireInterfaceReference(parent, IID.IInspectable)
        assertTrue(first.hasEmbeddedOwner)
        assertTrue(parent.hasEmbeddedOwner)
        val second = acquireInterfaceReference(parent, IID.IInspectable)
        first.close()
        assertEquals(0, cleanupCount)

        parent.close()
        parent.close()
        second.close()

        assertTrue(first.isDisposed)
        assertTrue(second.isDisposed)
        assertEquals(1, cleanupCount)
    }

    @Test
    fun projection_cache_initialization_preserves_owned_children_and_closed_state() {
        // CsWinRT retains its QI/type cache for the RCW lifetime. Kotlin also closes the
        // lazy interface children attached before and after a caller observes that cache.
        for (alreadyOwned in 0..2) {
            var releases = 0
            val parent = reference { releases++ }
            val children = List(alreadyOwned) { parent.ownInterfaceReference(reference { releases++ }) }
            val state = parent.projectedObjectState
            val last = parent.ownInterfaceReference(reference { releases++ })
            parent.close()
            assertSame(state, parent.projectedObjectState)
            assertTrue(children.all { it.isDisposed } && last.isDisposed)
            assertEquals(alreadyOwned + 2, releases)
        }

        val closed = reference {}
        closed.close()
        val state = closed.projectedObjectState
        val late = reference {}
        assertFailsWith<WinRTObjectDisposedException> { closed.ownInterfaceReference(late) }
        assertTrue(late.isDisposed)
        assertSame(state, closed.projectedObjectState)
    }

    @Test
    fun independent_query_reference_survives_parent_close() {
        var cleanupCount = 0
        val parent = reference { cleanupCount++ }
        val independent = parent.queryInterface(IID.IInspectable).getOrThrow()
        assertTrue(independent is IInspectableReference && independent.hasEmbeddedOwner)
        parent.tryQueryInterface(IID.IUnknown)!!.use { assertTrue(it.hasEmbeddedOwner) }
        assertTrue(parent.hasEmbeddedOwner)

        parent.close()
        assertEquals(0, cleanupCount)
        independent.close()
        assertEquals(1, cleanupCount)
    }

    @Test
    fun registration_after_parent_close_releases_the_incoming_reference() {
        var parentCleanup = 0
        var childCleanup = 0
        val parent = reference { parentCleanup++ }
        val child = reference { childCleanup++ }
        parent.close()

        assertFailsWith<WinRTObjectDisposedException> { parent.ownInterfaceReference(child) }
        assertTrue(child.isDisposed)
        assertEquals(1, parentCleanup)
        assertEquals(1, childCleanup)
    }

    @Test
    fun child_release_cannot_reopen_the_parent_while_it_is_releasing_children() {
        val order = mutableListOf<String>()
        val parent = reference { order += "parent" }
        val late = reference { order += "late" }
        parent.ownInterfaceReference(reference {
            order += "child"
            parent.close()
            assertFailsWith<WinRTObjectDisposedException> { parent.ownInterfaceReference(late) }
        })
        parent.close()
        parent.close()
        assertEquals(listOf("child", "late", "parent"), order)
    }

    @Test
    fun child_close_failure_still_releases_other_children_and_parent() {
        var cleanupCount = 0
        val parent = reference { cleanupCount++ }
        val firstFailure = IllegalStateException("first child")
        val secondFailure = IllegalStateException("second child")
        val first = parent.ownInterfaceReference(failingReference(firstFailure))
        val second = parent.ownInterfaceReference(failingReference(secondFailure))
        val last = acquireInterfaceReference(parent, IID.IInspectable)

        val actual = assertFailsWith<IllegalStateException> { parent.close() }
        assertSame(firstFailure, actual)
        assertEquals(listOf(secondFailure), actual.suppressedExceptions)
        assertTrue(first.isDisposed)
        assertTrue(second.isDisposed)
        assertTrue(last.isDisposed)
        assertTrue(parent.isDisposed)
        assertEquals(1, cleanupCount)
        parent.close()
    }

    @Test
    fun sealedProjectionBalancesFailedConstructionAndRepeatedLookup() {
        var releases = 0
        val type = WinRTTypeHandle("test.InterfaceOwnership", IID.IInspectable)
        val source = reference { releases++ }
        fun project(fail: Boolean) = ComWrappersSupport.wrapOwnedSealedRuntimeClass(
            source.acquireOwnedPointer().asRawAddress(), type, WinRTObjectReferenceMarshalingType.Agile,
            SingleInterfaceOptimizedObject::class,
        ) {
            if (fail) error("construction failed")
            SingleInterfaceOptimizedObject(type, it)
        }
        assertFailsWith<IllegalStateException> { project(true) }
        val first = project(false)
        assertSame(first, project(false))
        source.close()
        assertEquals(0, releases)
        first.nativeObject.close()
        assertEquals(1, releases)
    }

    private fun reference(cleanup: () -> Unit): IInspectableReference {
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(IID.IInspectable, IID.IAgileObject).map { WinRTInspectableInterfaceDefinition(it, emptyList()) },
            defaultInterfaceId = IID.IInspectable,
            runtimeClassName = "test.InterfaceOwnership",
            cleanupAction = { cleanup() },
        )
        return IInspectableReference(host.detachReference(IID.IInspectable).asRawComPtr())
    }

    private fun failingReference(failure: Throwable): ComObjectReference {
        val inner = reference {}
        return object : ComObjectReference(inner.comPtr) {
            override fun close() {
                super.close()
                throw failure
            }
        }
    }
}
