package io.github.composefluent.winrt.compiler

import kotlin.test.*

class NativeProjectionEvidenceTest {
    @Test fun native_layout_is_bound_to_the_exact_producer_and_registrar() {
        val registration = KotlinWinRTProjectionRegistrarEntry("app.Widget", "App.Widget", "RuntimeClass",
            "App.Base", "app.Widget.Metadata", "", "rc(App.Widget;{iid})")
        val layout = NativeProjectionIdentityLayout(registration, NativeProjectionIdentityLayout.Factory.RuntimeClass,
            "IID", "App.IWidget", "app.IWidget", "{iid}")
        val text = NativeProjectionIdentityLayout.encode("app.dll", listOf(layout))
        fun read(document: String, owner: String = "app.dll", entry: KotlinWinRTProjectionRegistrarEntry = registration) =
            NativeProjectionIdentityLayout.decode(document.lines(), owner, listOf(entry))
        assertEquals(mapOf("app.Widget" to layout), read(text.replace("\n", "\r\n")))
        assertFailsWith<IllegalArgumentException> { read(text, "other.dll") }
        assertFailsWith<IllegalArgumentException> { read(text.substringBefore('\n')) }
        assertFailsWith<IllegalArgumentException> { read(text, entry = registration.copy(baseTypeName = "Other.Base")) }
        assertFailsWith<IllegalArgumentException> { read(text + text.substringAfter('\n')) }
        assertFailsWith<IllegalArgumentException> { read(text.replace("identities-v1", "identities-v2")) }
    }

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

    @Test fun publishing_preserves_the_decision_without_exporting_call_signatures() {
        val local = literal.copy(calls = setOf("App.Widget#read@internal.Owner(kotlin.Int)"))
        val text = local.forPublication().encode(uses)
        assertFalse("internal.Owner" in text)
        val published = NativeProjectionEvidence.decode(text, uses)
        assertFalse(published.provesIdentityOnly(uses))
        assertEquals(setOf("projected-call"), published.openBoundaries)
        assertEquals(published, published.forPublication())
        assertEquals(literal, literal.forPublication())
    }
}
