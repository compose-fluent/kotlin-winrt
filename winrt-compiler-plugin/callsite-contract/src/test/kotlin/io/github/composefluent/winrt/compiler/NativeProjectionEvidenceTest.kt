package io.github.composefluent.winrt.compiler

import kotlin.test.*

class NativeProjectionEvidenceTest {
    private val uses = ProjectionUsage(setOf("App.Widget", "App.IWidget"), emptySet(), emptySet(), emptySet(), emptySet())
    private val literal = NativeProjectionEvidence(classLiterals = setOf("App.Widget"))

    @Test fun preserves_v4_and_rejects_stale_truncated_and_duplicate_proofs() {
        val previous = uses.encode(true)
        val facts = literal.copy(openBoundaries = setOf("external", "callback"))
        val text = facts.encode(uses)
        assertEquals(facts, NativeProjectionEvidence.decode(text.replace("\n", "\r\n"), uses))
        assertEquals(previous, uses.encode(true))
        assertEquals(text, facts.copy(openBoundaries = setOf("callback", "external")).encode(uses))
        assertFailsWith<IllegalArgumentException> { NativeProjectionEvidence.decode(text, uses.copy(types = emptySet())) }
        assertFailsWith<IllegalArgumentException> { NativeProjectionEvidence.decode(text.substringBefore("O\t"), uses) }
        assertFailsWith<IllegalArgumentException> { NativeProjectionEvidence.decode(text + "O\texternal\n", uses) }
    }

    @Test fun any_open_input_or_observable_value_preserves_factories() {
        assertTrue(literal.provesIdentityOnly(uses))
        assertFalse(NativeProjectionEvidence().provesIdentityOnly(uses))
        for (additional in listOf(
            NativeProjectionEvidence(projectedValues = setOf("App.Widget")),
            NativeProjectionEvidence(calls = setOf("App.Widget#read(kotlin.Int)")),
            NativeProjectionEvidence(openBoundaries = setOf("external")),
        )) assertFalse(NativeProjectionEvidence.merge(listOf(literal, additional)).provesIdentityOnly(uses))
        assertFalse(literal.provesIdentityOnly(uses.copy(constructionTypes = uses.types)))
        assertFalse(literal.provesIdentityOnly(uses.copy(exposedTypes = uses.types)))
        assertFalse(literal.provesIdentityOnly(uses.copy(instanceMembers = setOf("App.Widget\tread"))))
        assertFalse(literal.provesIdentityOnly(uses.copy(staticMembers = setOf("App.Widget\t*"))))
    }
}
