package io.github.composefluent.winrt.ide.preview

import com.google.gson.JsonObject
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WinAppSourceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun native_tree_keeps_handles_and_depth_for_duplicate_names_across_roots() {
        val rows = com.google.gson.JsonParser.parseString("""[
            {"type":"Microsoft.UI.Xaml.Grid","name":"Root","handle":"10","children":[
                {"type":"Microsoft.UI.Xaml.Controls.Button","name":"Save","handle":"11","children":[]}]},
            {"type":"Microsoft.UI.Xaml.Controls.Button","name":"Save","handle":"12"}]""").asJsonArray
        assertEquals(listOf(WinAppTreeElement("10", "Grid · Root", 0), WinAppTreeElement("11", "Button · Save", 1),
            WinAppTreeElement("12", "Button · Save", 0)), winAppTreeElements(rows))
    }

    @Test fun packaged_xaml_uses_a_unique_source_root_inside_the_module() {
        val module = folder.newFolder("module").toPath()
        val roots = listOf("main", "winui").map { Files.createDirectories(module.resolve(it)) }
        val name = "Views/Page.xaml"
        fun create(root: java.nio.file.Path) = Files.writeString(Files.createDirectories(root.resolve("Views")).resolve("Page.xaml"), "<Page/>")
        create(roots.first())
        val paths = roots.map { it.toString() }
        assertEquals(roots.first().toRealPath(), winAppXamlSourceRoot(name, module, paths))
        create(roots.last())
        assertNull(winAppXamlSourceRoot(name, module, paths))
        val outside = folder.newFolder("outside").toPath()
        create(outside)
        assertNull(winAppXamlSourceRoot(name, module, listOf(outside.toString())))
        assertNull(winAppXamlSourceRoot("../Page.xaml", module, paths))
    }

    @Test fun navigation_requires_a_confirmed_local_declaration_from_the_selected_process() {
        val root = folder.newFolder("module").toPath()
        val file = Files.writeString(root.resolve("Page.xaml"), "<Page/>")
        val result = JsonObject().apply {
            addProperty("ok", true); addProperty("processId", 123); addProperty("file", "Page.xaml")
            addProperty("line", 1); addProperty("column", 2); addProperty("provenance", "disk-matched")
        }
        assertEquals(WinAppSource(file.toRealPath(), 0, 1), winAppSource(result, root, 123))
        assertNull(winAppSource(result, root, 124))
        result.addProperty("provenance", "likely")
        assertNull(winAppSource(result, root, 123))
        result.addProperty("provenance", "disk-matched")
        result.addProperty("path", folder.newFile("elsewhere.xaml").absolutePath)
        assertNull(winAppSource(result, root, 123))
    }
}
