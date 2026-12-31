package io.github.composefluent.winrt.ide.preview

import com.google.gson.JsonParser
import io.github.composefluent.winrt.ide.resources.WinAppManifestActions
import java.nio.file.Path
import org.junit.Assert.*
import org.junit.Test

class WinAppCommandsTest {
    private fun json(text: String) = JsonParser.parseString(text).asJsonObject

    @Test fun live_edits_preserve_literals_and_use_explicit_resource_modes() {
        assertEquals(listOf("set-property", "12", "Text", "a b"),
            livePropertyArgs("12", "Text", "a b", "literal").toList())
        for (kind in listOf("theme", "static")) {
            assertEquals(listOf("set-property", "12", "Background", "--resource", kind, "Accent"),
                livePropertyArgs("12", "Background", "Accent", kind).toList())
            assertThrows(IllegalArgumentException::class.java) { livePropertyArgs("12", "Style", " ", kind) }
        }
        for (index in 0..2) {
            val args = arrayOf("12", "Text", "ok")
            args[index] += "|"
            assertThrows(IllegalArgumentException::class.java) {
                livePropertyArgs(args[0], args[1], args[2], "literal")
            }
        }
    }

    @Test fun commands_preserve_pid_and_limit_scope_to_element_operations() {
        assertEquals(listOf("devtools", "logs", "--app", "34", "--json"), devToolsArgs(34, "logs"))
        assertEquals(listOf("devtools", "get-layout", "12", "--root", "10", "--app", "34", "--json"),
            devToolsArgs(34, "get-layout", "12", "--root", "10"))
        assertEquals(listOf("get-resource", "Accent"), resourceArgs("Accent", "").toList())
        assertEquals(listOf("get-resource", "Accent", "12", "--root", "10"),
            resourceArgs("Accent", "12", "--root", "10").toList())
        val result = propertyReport(json("""{"property":"Background","resourceKind":"themeResource",
            "resourceKey":"Accent","after":"#FFFFFFFF","matchesRequested":true}"""))
        assertTrue("themeResource" in result && "Accent" in result && "#FFFFFFFF" in result)
    }

    @Test fun tree_reads_preview_fields_when_the_element_has_no_name() {
        val tree = json("""{"elements":[{"handle":"12","type":"TextBlock",
            "preview":[{"name":"Text","value":"WinUI 3 controls"}]}]}""")
        assertEquals("TextBlock · WinUI 3 controls", winAppTreeElements(tree.getAsJsonArray("elements")).single().label)
    }

    @Test fun layout_combines_screen_bounds_and_selected_element_properties() {
        val text = layoutReport(json("""{"result":{"screen":{"x":12,"y":4,"w":100,"h":24},"desired":{"w":80,"h":20}}}"""),
            json("""{"properties":[{"name":"Margin","value":"4,0,4,0"},{"name":"Padding","value":"8"}]}"""))
        for (expected in listOf("(12, 4) 100 × 24", "80 × 20", "Margin · 4,0,4,0", "Padding · 8"))
            assertTrue(text, expected in text)
    }

    @Test fun compatible_keys_resolution_and_reactor_log_entries() {
        val keys = resourceReport(json("""{"result":{"prop":"Background","valueType":"Brush","keys":["Accent"],"partial":true}}"""))
        assertTrue("partial scan" in keys && "Accent" in keys)
        assertTrue("Blue" in resourceReport(json("""{"value":"Blue","source":"App"}""")))
        assertEquals("warning · keyedList · Duplicate", logReport(json(
            """{"processId":1,"entries":[{"level":"warning","kind":"keyedList","message":"Duplicate"}]}""")))
        assertEquals("No Reactor log entries.", logReport(json("""{"entries":[]}""")))
    }

    @Test fun ask_keeps_gallery_matches_when_learn_times_out() {
        assertEquals(listOf("ask", "WinUI Button", "--json"), askArguments(" WinUI Button "))
        val results = referenceResults("""{"matches":[{"scenarios":[{"id":"gallery-button-1","header":"Text"}]}],
            "docs":[],"docsError":"Timeout"}""")
        assertEquals(listOf("gallery-button-1" to "Text"), results.scenarios)
        assertEquals("Timeout", results.report)
        assertEquals("Button\nhttps://learn.microsoft.com/\nExample", referenceResults(
            """{"matches":[],"docs":[{"title":"Button","url":"https://learn.microsoft.com/","excerpt":"Example"}]}""").report)
    }

    @Test fun development_certificate_report_limits_output_to_public_fields() {
        assertEquals(listOf("cert", "info", "dev cert.pfx", "--json"),
            WinAppManifestActions.certificateArguments(Path.of("dev cert.pfx")))
        val text = WinAppManifestActions.certificateReport("""{"subject":"CN=Developer","issuer":"CN=Developer",
            "thumbprint":"123","serialNumber":"456","notBefore":"2026","notAfter":"2027",
            "hasPrivateKey":false,"password":"secret"}""")
        assertTrue("Expires · 2027" in text && "Private key · false" in text && "Thumbprint · 123" in text)
        assertFalse("secret" in text)
        assertThrows(IllegalArgumentException::class.java) { WinAppManifestActions.certificateReport("{}") }
    }

    @Test fun structured_metrics_preserve_dimensions_and_missing_values() {
        val metrics = layoutMetrics(json("""{"result":{"screen":{"x":-10,"y":2,"w":30,"h":40},"parent":{"name":"Grid"}}}"""),
            json("""{"result":{"properties":[{"name":"Padding","value":"4"}]}}"""))
        assertEquals("(-10, 2) 30 × 40", metrics.bounds)
        assertEquals("4", metrics.padding)
        assertNull(metrics.margin)
        assertEquals("name = Grid", metrics.fields["parent"])
    }

    @Test fun key_picker_and_log_filters_use_structured_fields() {
        assertEquals(listOf("A", "B"), compatibleKeys(json("""{"result":{"keys":["A","B"]}}""")))
        val logs = logEntries(json("""{"result":{"entries":[{"level":"WARN","message":"error"},{"level":"error","message":"failed"}]}}"""))!!
        assertEquals("WARN · error", logs.single { it.matches("Warning") }.line)
        assertEquals(1, logs.count { it.matches("Error") })
        assertEquals(2, logs.count { it.matches("All") })
        assertTrue(logs.none { it.matches("Info") })
    }

    @Test fun nested_tree_preserves_hierarchy_and_handles() {
        val tree = json("""{"elements":[{"handle":"1","type":"Panel","children":[{"handle":"2","type":"UI.Button","name":"Save"}]}]}""")
        assertEquals(WinAppTreeElement("2", "Button · Save", 1), winAppTreeElements(tree.getAsJsonArray("elements")).last())
    }
}
