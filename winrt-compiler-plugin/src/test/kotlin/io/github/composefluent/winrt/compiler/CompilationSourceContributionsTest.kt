package io.github.composefluent.winrt.compiler

import io.github.composefluent.winrt.compiler.xaml.XamlSourceType
import io.github.composefluent.winrt.compiler.authoring.AuthoringSourceFacts
import io.github.composefluent.winrt.compiler.authoring.KotlinWinRTAuthoredTypeCandidate
import io.github.composefluent.winrt.metadata.*
import io.github.composefluent.winrt.runtime.ComObjectReference
import io.github.composefluent.winrt.runtime.Guid
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files

class CompilationSourceContributionsTest {
    @Test fun kmpInventoryIncludesExpectOnlyEmptyAndGeneratedSources() {
        val root = Files.createTempDirectory("winrt-kmp-inventory")
        try {
            val common = Files.writeString(root.resolve("Common.kt"), "package sample\nexpect fun target(): String")
            val actual = Files.writeString(root.resolve("Jvm.kt"), "package sample\nactual fun target() = \"jvm\"")
            val empty = Files.writeString(root.resolve("Empty.kt"), "// No declarations")
            val generated = Files.writeString(root.resolve("Generated.kt"),
                "package io.github.composefluent.winrt.generated\nobject Generated")
            val files = listOf(common, actual, empty, generated)
            val state = root.resolve("state")
            val inventory = Files.write(root.resolve("sources.txt"),
                listOf(root.toString(), state.toString()) + files.map { it.fileName.toString() })
            val classpath = listOf(Unit::class.java, Guid::class.java, ComObjectReference::class.java)
                .joinToString(File.pathSeparator) { File(it.protectionDomain.codeSource.location.toURI()).absolutePath }
            val diagnostics = ByteArrayOutputStream()
            val result = PrintStream(diagnostics).use { stream ->
                K2JVMCompiler().exec(stream, "-no-stdlib", "-no-reflect", "-jvm-target", "17",
                    "-Xmulti-platform", "-Xcommon-sources=$common", "-classpath", classpath,
                    "-Xplugin=${System.getProperty("winrt.test.fullPluginJar")}",
                    "-P", "plugin:io.github.composefluent.winrt.compiler:compilationSources=$inventory",
                    "-P", "plugin:io.github.composefluent.winrt.compiler:typeIndexOutput=${root.resolve("types.tsv")}",
                    "-d", root.resolve("classes").toString(), *files.map { it.toString() }.toTypedArray())
            }
            assertEquals(diagnostics.toString(), ExitCode.OK, result)
            val retained = requireNotNull(CompilationSourceContributions.read(inventory.toString()))
            assertEquals(files.size, retained.merge("declarations", emptyMap()).size)
            assertEquals(files.size, retained.merge("uses", emptyMap()).size)
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun partialIrCannotOverwriteMissingOrTruncatedState() {
        val root = Files.createTempDirectory("winrt-source-recovery")
        try {
            val state = root.resolve("state")
            val file = state.resolve("uses.tsv")
            val inventory = Files.write(root.resolve("inputs"), listOf(root.toString(), state.toString(), "A.kt", "B.kt"))
            val sources = requireNotNull(CompilationSourceContributions.read(inventory.toString()))
            val dirty = mapOf("A.kt" to "changed")
            assertTrue(runCatching { sources.merge("uses", dirty) }.exceptionOrNull() is IllegalStateException)
            assertTrue(Files.notExists(file))
            val full = mapOf("A.kt" to "a", "B.kt" to "b")
            sources.merge("uses", full)
            Files.write(file, Files.readAllLines(file).dropLast(1))
            val partial = Files.readString(file)
            assertTrue(runCatching { sources.merge("uses", dirty) }.exceptionOrNull() is IllegalStateException)
            assertEquals(partial, Files.readString(file))
            assertEquals(listOf("a", "b"), sources.merge("uses", full))
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun inheritanceIsRecomputedFromAllLiveFilesIncludingExternalSources() {
        val root = Files.createTempDirectory("winrt-source-inheritance")
        try {
            fun candidate(name: String) = KotlinWinRTAuthoredTypeCandidate("app", name, "app.$name",
                "Windows.UI.Xaml.Controls.Page", emptyList(), emptyList())
            val base = candidate("Base")
            val page = candidate("Page")
            val external = root.resolveSibling("shared").resolve("Base.kt").toString()
            val inputs = root.resolve("sources.txt")
            val paths = listOf(root.toString(), root.resolve("state").toString(), "../shared/Base.kt")
            Files.write(inputs, paths + "Page.kt")
            fun merge(vararg dirty: Pair<String, AuthoringSourceFacts>) = AuthoringSourceFacts.eligible(
                CompilationSourceContributions.read(inputs.toString()).combine("declarations", dirty.toMap(),
                    AuthoringSourceFacts::encode, AuthoringSourceFacts.Companion::decode))
            val parent = AuthoringSourceFacts(listOf("app.Base"), emptySet(), listOf(base))
            val child = AuthoringSourceFacts(listOf("app.Page"), setOf("app.Base"), listOf(page))
            assertEquals(listOf(page), merge(external to parent, "Page.kt" to child))
            assertEquals(listOf(page), merge())
            assertEquals(listOf(base), merge("Page.kt" to AuthoringSourceFacts(emptyList(), emptySet(), emptyList())))
            assertEquals(listOf(page), merge("Page.kt" to child))
            Files.write(inputs, paths)
            assertEquals(listOf(base), merge())
        } finally { root.toFile().deleteRecursively() }
    }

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
