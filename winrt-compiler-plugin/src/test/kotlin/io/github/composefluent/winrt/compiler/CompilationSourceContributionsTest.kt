package io.github.composefluent.winrt.compiler

import io.github.composefluent.winrt.compiler.xaml.XamlSourceType
import io.github.composefluent.winrt.metadata.*
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

class CompilationSourceContributionsTest {
    @Test fun partialIrReplacesSourcesAndRemovesDeletedOrRenamedContributions() {
        val root = Files.createTempDirectory("winrt-source-merge")
        try {
            fun inventory(vararg files: String): CompilationSourceContributions {
                val input = root.resolve("sources.txt")
                Files.write(input, listOf(root.toString(), root.resolve("state").toString()) + files)
                return requireNotNull(CompilationSourceContributions.read(input.toString()))
            }
            val a = root.resolve("one/Page.kt").toString()
            val b = root.resolve("two/Page.kt").toString()
            val c = root.resolve("one/Renamed.kt").toString()
            val initial = inventory("one/Page.kt", "two/Page.kt")
            for (native in listOf(false, true)) {
                fun usage(name: String) = ProjectionUsage(setOf(name), setOf("$name\t*"),
                    setOf("$name\tread"), setOf(name), setOf(name))
                fun merge(state: CompilationSourceContributions, vararg current: Pair<String, ProjectionUsage>) =
                    ProjectionUsage.merge(state.merge("usage-$native", current.associate { (path, use) ->
                        path to use.encode(native)
                    }).map { ProjectionUsage.decode(it.lines(), native) })
                val keep = usage("App.Keep")
                val renamed = usage("App.New")
                merge(initial, a to usage("App.Remove"), b to keep)
                assertEquals(keep, merge(initial, a to ProjectionUsage.merge(emptyList())))
                assertEquals(ProjectionUsage.merge(listOf(renamed, keep)),
                    merge(inventory("one/Renamed.kt", "two/Page.kt"), c to renamed))
                assertEquals(renamed, merge(inventory("one/Renamed.kt")))
            }

            fun type(name: String) = XamlSourceType(WinUIXamlApplicationTypeDescriptor(name),
                WinUIXamlApplicationTypeMembers(properties = listOf(
                    WinUIXamlApplicationProperty("Label", WinRTTypeRef.named("String")))),
                buildJsonObject { put("ClassName", name) })
            val keep = type("App.Keep")
            val replace = type("App.New")
            XamlSourceType.merge(initial, mapOf(a to listOf(type("App.Old")), b to listOf(keep)))
            assertEquals(listOf(keep, replace), XamlSourceType.merge(initial, mapOf(a to listOf(replace))))
            assertEquals(listOf(keep), XamlSourceType.merge(inventory("two/Page.kt"), emptyMap()))
        } finally { root.toFile().deleteRecursively() }
    }
}
