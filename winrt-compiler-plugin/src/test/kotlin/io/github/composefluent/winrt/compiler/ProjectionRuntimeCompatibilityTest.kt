package io.github.composefluent.winrt.compiler

import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.GuidGenerator
import io.github.composefluent.winrt.runtime.WINRT_PROJECTION_RUNTIME_ABI_VERSION
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.org.objectweb.asm.ClassReader
import org.jetbrains.org.objectweb.asm.tree.ClassNode
import org.jetbrains.org.objectweb.asm.tree.MethodInsnNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectionRuntimeCompatibilityTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun checks_resolved_runtime_binaries_instead_of_embedded_tool_versions() {
        val current = WINRT_PROJECTION_RUNTIME_ABI_VERSION
        for ((contracts, implementation) in listOf(
            current to current, 1 to 1, current to 1, 1 to current, 99 to current, current to 99, current to null,
        )) {
            val root = temporary.newFolder()
            val library = root.resolve("Runtime.kt").apply {
                writeText("package io.github.composefluent.winrt.runtime\n" +
                    "const val WINRT_PROJECTION_RUNTIME_ABI_VERSION: Int = $contracts\n" +
                    implementation?.let { "const val WINRT_RUNTIME_IMPLEMENTATION_ABI_VERSION: Int = $it\n" }.orEmpty())
            }
            val stdlib = File(Unit::class.java.protectionDomain.codeSource.location.toURI()).absolutePath
            val libraryOutput = root.resolve("runtime")
            assertEquals(ExitCode.OK, compile(listOf("-classpath", stdlib, "-d", libraryOutput.path, library.path)).first)
            val source = root.resolve("Consumer.kt").apply { writeText("fun answer(): Int = 42") }
            val manifest = root.resolve("compiler-support.tsv").apply { writeText("kind\tclassName\tsourceFile\tentries\n") }
            val plugins = System.getProperty("winrt.test.callsitePluginClasspath").split(File.pathSeparator) +
                System.getProperty("winrt.test.fullPluginJar")
            val (exit, diagnostics) = compile(listOf("-classpath", listOf(stdlib, libraryOutput.path).joinToString(File.pathSeparator),
                "-Xplugin=${plugins.joinToString(",")}",
                "-P", "plugin:io.github.composefluent.winrt.compiler:compilerSupportManifest=${manifest.path}",
                "-d", root.resolve("consumer").path, source.path))
            val compatible = contracts == current && implementation == current
            assertEquals(diagnostics, if (compatible) ExitCode.OK else ExitCode.COMPILATION_ERROR, exit)
            if (!compatible) assertTrue(diagnostics, diagnostics.contains("Incompatible resolved Kotlin/WinRT runtime", ignoreCase = true))
        }
    }

    @Test fun bootstrap_compiles_closed_iids_and_preserves_dynamic_type_arguments() {
        // C++/WinRT guid_of<IVectorView<hstring>> resolves the complete signature at compile time.
        val root = temporary.newFolder()
        val source = root.resolve("Closed.kt").apply {
            writeText("""
                import io.github.composefluent.winrt.runtime.*
                import kotlin.reflect.KClass
                fun closed() = GuidGenerator.createIID(Guid("BBE1FA4C-B0E3-4583-BAEF-1F1B2E483E56"), String::class)
                fun dynamic(type: KClass<*>) = GuidGenerator.createIID(Guid("BBE1FA4C-B0E3-4583-BAEF-1F1B2E483E56"), type)
            """.trimIndent())
        }
        val classes = listOf(Unit::class.java, Guid::class.java, GuidGenerator::class.java)
        val classpath = classes.map { File(it.protectionDomain.codeSource.location.toURI()).path }
            .distinct().joinToString(File.pathSeparator)
        val plugins = System.getProperty("winrt.test.callsitePluginClasspath").split(File.pathSeparator).joinToString(",")
        val output = root.resolve("consumer")
        val (exit, diagnostics) = compile(listOf("-classpath", classpath, "-Xplugin=$plugins", "-d", output.path, source.path))
        assertEquals(diagnostics, ExitCode.OK, exit)
        val owner = ClassNode().apply { ClassReader(output.resolve("ClosedKt.class").readBytes()).accept(this, 0) }
        fun runtimeCalls(name: String) = owner.methods.single { it.name == name }.instructions.toArray()
            .filterIsInstance<MethodInsnNode>().count { it.name == "createIID" }
        assertEquals(0, runtimeCalls("closed"))
        assertEquals(1, runtimeCalls("dynamic"))
        java.net.URLClassLoader(arrayOf(output.toURI().toURL()), javaClass.classLoader).use { loader ->
            val consumer = loader.loadClass("ClosedKt")
            val expected = Guid("2F13C006-A03A-5F69-B090-75A43E33423E")
            val closed = consumer.getMethod("closed")
            val first = closed.invoke(null)
            assertEquals(expected, first)
            org.junit.Assert.assertNotSame(first, closed.invoke(null))
            assertEquals(expected, consumer.getMethod("dynamic", kotlin.reflect.KClass::class.java).invoke(null, String::class))
        }
    }

    @Test fun top_level_lookups_install_the_same_lazy_index_as_the_published_initializer() {
        val root = temporary.newFolder()
        val iid = "d75ebfaa-fd99-4477-bf8b-e0ed3a19e53e"
        val source = root.resolve("Consumer.kt").apply {
            writeText("""
                package indexedconsumer
                import io.github.composefluent.winrt.runtime.*
                var hits = 0
                interface First { companion object Metadata { init { hits++ } } }
                interface Late { companion object Metadata { init { error("unrelated metadata") } } }
                fun lookup() = requireRegisteredWinRTInterfaceTypeHandle(First::class).interfaceId
                fun cast(value: Any) = value.asWinRT<First>()
                fun reference() = ::requireRegisteredWinRTInterfaceTypeHandle
            """.trimIndent())
        }
        val input = root.resolve("projection-registrar.tsv").apply {
            writeText("kotlinClassName\tprojectedTypeName\tkind\tbaseTypeName\tmetadataClassName\tinterfaceIid\n" +
                "indexedconsumer.First\tIndexedConsumer.First\tInterface\t\tindexedconsumer.First.Metadata\t$iid\n" +
                "indexedconsumer.Late\tIndexedConsumer.Late\tInterface\t\tindexedconsumer.Late.Metadata\t\n")
        }
        val anchor = root.resolve("WinRTProjectionSupportAnchor.kt").apply {
            writeText("""
                @file:JvmName("ProjectionFacade")
                @file:JvmMultifileClass
                package indexedconsumer
                fun anchor() = io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic.ensureInitialized()
            """.trimIndent())
        }
        val manifest = root.resolve("compiler-support.tsv").apply {
            writeText("kind\tclassName\tsourceFile\tentries\n" +
                "projection-registrar\tio.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic\t${input.name}\t2\n")
        }
        val classes = listOf(Unit::class.java, Guid::class.java, GuidGenerator::class.java)
        val classpath = classes.map { File(it.protectionDomain.codeSource.location.toURI()).path }
            .distinct().joinToString(File.pathSeparator)
        val plugins = System.getProperty("winrt.test.callsitePluginClasspath").split(File.pathSeparator) +
            System.getProperty("winrt.test.fullPluginJar")
        val output = root.resolve("classes")
        val support = root.resolve("support")
        val option = "plugin:io.github.composefluent.winrt.compiler:"
        val (exit, diagnostics) = compile(listOf("-classpath", classpath, "-Xplugin=${plugins.joinToString(",")}",
            "-opt-in=io.github.composefluent.winrt.runtime.InternalWinRTApi",
            "-P", "${option}compilerSupportManifest=${manifest.path}",
            "-P", "${option}compilerSupportClassOutputDirectory=${support.path}",
            "-d", output.path, source.path, anchor.path), target = Runtime.version().feature().toString())
        assertEquals(diagnostics, ExitCode.OK, exit)
        val owner = ClassNode().apply { ClassReader(output.resolve("indexedconsumer/ConsumerKt.class").readBytes()).accept(this, 0) }
        for (name in listOf("lookup", "cast", "reference")) {
            val calls = owner.methods.single { it.name == name }.instructions.toArray().filterIsInstance<MethodInsnNode>()
            assertTrue(name, calls.any { it.name.startsWith("kotlinWinRTProjectionSupportInitialize_") })
        }
        val entry = projectionSupportInitializerInternalName(readProjectionRegistrarEntries(input.toPath()))
        val bridge = ClassNode().apply { ClassReader(support.resolve("$entry.class").readBytes()).accept(this, 0) }
        val forward = bridge.methods.single { it.name == "initialize" }.instructions.toArray()
            .filterIsInstance<MethodInsnNode>().single()
        assertEquals("indexedconsumer/ProjectionFacade", forward.owner)
        assertTrue(forward.name.startsWith("kotlinWinRTProjectionSupportInitialize_"))
        assertTrue(support.walk().none { it.name.contains("_Chunk") })
        java.net.URLClassLoader(arrayOf(output.toURI().toURL(), support.toURI().toURL()), javaClass.classLoader).use { loader ->
            val consumer = loader.loadClass("indexedconsumer.ConsumerKt")
            assertEquals(0, consumer.getMethod("getHits").invoke(null))
            assertEquals(Guid(iid), consumer.getMethod("lookup").invoke(null))
            loader.loadClass(entry.replace('/', '.')).getMethod("initialize").invoke(null)
            assertEquals(1, consumer.getMethod("getHits").invoke(null))
        }
    }

    @OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)
    @Test fun isolated_index_installs_dependency_without_embedding_its_rows() {
        isolatedIndex("direct")
    }

    @OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)
    @Test fun shrinkable_anchor_has_no_projected_class_constants_and_installs_dependencies() {
        isolatedIndex("shrinkable")
    }

    @OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)
    private fun isolatedIndex(mode: String) {
        val root = temporary.newFolder()
        val iid = if (mode == "direct") "d75ebfaa-fd99-4477-bf8b-e0ed3a19e53f" else "d75ebfaa-fd99-4477-bf8b-e0ed3a19e540"
        val libraries = listOf(Unit::class.java, Guid::class.java, GuidGenerator::class.java)
            .map { File(it.protectionDomain.codeSource.location.toURI()).path }.distinct()
        val plugins = System.getProperty("winrt.test.callsitePluginClasspath").split(File.pathSeparator) +
            System.getProperty("winrt.test.fullPluginJar")
        val option = "plugin:io.github.composefluent.winrt.compiler:"
        fun table(owner: String) = if (owner == "Imported") "projection-registrar-0.tsv" else "projection-registrar-1.tsv"
        fun produce(owner: String, dependency: File? = null): File {
            val anchor = "WinRTProjectionSupportAnchor_$owner"
            val source = root.resolve("$anchor.kt").apply {
                writeText("""
                    package io.github.composefluent.winrt.projections.support
                    import io.github.composefluent.winrt.runtime.*
                    var hits$owner = 0
                    interface $owner { companion object Metadata { init { hits$owner++ } } }
                    fun ${anchor}Initialize() = WinRTProjectionSupportIntrinsic.ensureInitialized()
                """.trimIndent())
            }
            val pkg = "io.github.composefluent.winrt.projections.support"
            root.resolve(table(owner)).writeText(
                "kotlinClassName\tprojectedTypeName\tkind\tbaseTypeName\tmetadataClassName\tinterfaceIid\n" +
                    "$pkg.$owner\tIsolated.$mode.$owner\tInterface\t\t$pkg.$owner.Metadata\t" +
                    (if (dependency == null) iid else "") + "\n")
            val manifest = root.resolve("$owner-manifest.tsv").apply {
                writeText("kind\tclassName\tsourceFile\tentries\towner\n" +
                    (if (dependency == null) listOf(owner) else listOf(owner, "Imported")).joinToString("") {
                        "projection-registrar\tio.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic\t${table(it)}\t1\t$it\n"
                    })
            }
            val output = root.resolve(owner)
            val classpath = (libraries + listOfNotNull(dependency?.path)).joinToString(File.pathSeparator)
            val (exit, diagnostics) = compile(listOf("-classpath", classpath, "-Xplugin=${plugins.joinToString(",")}",
                "-opt-in=io.github.composefluent.winrt.runtime.InternalWinRTApi",
                "-P", "${option}compilerSupportManifest=${manifest.path}",
                "-P", "${option}projectionSupportOwnerArtifactName=$owner",
                "-P", "${option}isolatedProjection=true",
                "-P", "${option}projectionRegistrationMode=$mode",
                "-d", output.path, source.path), Runtime.version().feature().toString())
            assertEquals(diagnostics, ExitCode.OK, exit)
            if (mode == "shrinkable") {
                val anchors = output.walk().filter { it.extension == "class" && it.name.startsWith(anchor) }.toList()
                assertTrue(anchors.isNotEmpty())
                for (file in anchors) {
                    val reader = ClassReader(file.readBytes())
                    val buffer = CharArray(reader.maxStringLength)
                    for (index in 1 until reader.itemCount) {
                        val offset = reader.getItem(index)
                        if (offset == 0 || reader.readByte(offset - 1) != 7) continue // CONSTANT_Class
                        val name = reader.readUTF8(offset, buffer)
                        assertTrue(name, name.substringAfterLast('/').substringBefore('$') !in setOf("Local", "Imported", "Absent"))
                    }
                    assertTrue(!file.readText(Charsets.ISO_8859_1).contains("kotlinWinRTProjectionBlock_"))
                }
            }
            return output
        }
        val imported = produce("Imported")
        val local = produce("Local", imported)
        val bytes = local.walk().filter { it.extension == "class" }.joinToString { it.readText(Charsets.ISO_8859_1) }
        assertTrue("Isolated.$mode.Local" in bytes && "Isolated.$mode.Imported" !in bytes)
        val pkg = "io.github.composefluent.winrt.projections.support"
        val optional = produce("Absent", imported)
        java.net.URLClassLoader(arrayOf(optional.toURI().toURL()), javaClass.classLoader).use { loader ->
            loader.loadClass("$pkg.WinRTProjectionSupportAnchor_AbsentKt")
                .getMethod("WinRTProjectionSupportAnchor_AbsentInitialize").invoke(null)
        }
        java.net.URLClassLoader(arrayOf(local.toURI().toURL(), imported.toURI().toURL()), javaClass.classLoader).use { loader ->
            loader.loadClass("$pkg.WinRTProjectionSupportAnchor_LocalKt")
                .getMethod("WinRTProjectionSupportAnchor_LocalInitialize").invoke(null)
            val facade = loader.loadClass("$pkg.WinRTProjectionSupportAnchor_ImportedKt")
            assertEquals(0, facade.getMethod("getHitsImported").invoke(null))
            val type = loader.loadClass("$pkg.Imported").kotlin
            assertEquals(Guid(iid), io.github.composefluent.winrt.runtime.requireRegisteredWinRTInterfaceTypeHandle(type).interfaceId)
            assertEquals(1, facade.getMethod("getHitsImported").invoke(null))
        }
    }

    @Test fun external_consumer_initializes_independent_projection_owners() {
        val root = temporary.newFolder()
        val target = Runtime.version().feature().toString()
        val libraries = listOf(Unit::class.java, Guid::class.java, GuidGenerator::class.java)
            .map { File(it.protectionDomain.codeSource.location.toURI()).path }.distinct()
        val pkg = "io.github.composefluent.winrt.projections.support"
        val producers = root.resolve("producers")
        val owners = listOf("First", "Second")
        val source = root.resolve("Anchors.kt").apply {
            writeText("package $pkg\nvar calls = \"\"\n" + owners.joinToString("\n") {
                "interface $it\n@PublishedApi internal fun WinRTProjectionSupportAnchor_${it}_dllInitialize() { calls += \"$it\" }"
            })
        }
        val producer = compile(listOf("-classpath", libraries.joinToString(File.pathSeparator),
            "-d", producers.path, source.path), target)
        assertEquals(producer.second, ExitCode.OK, producer.first)
        val manifest = root.resolve("manifest.tsv").apply {
            writeText("kind\tclassName\tsourceFile\tentries\towner\n" + owners.joinToString("") {
                val table = "projection-registrar-${owners.indexOf(it)}.tsv"
                root.resolve(table).writeText(
                    "kotlinClassName\tprojectedTypeName\tkind\tbaseTypeName\tmetadataClassName\tinterfaceIid\n" +
                        "$pkg.$it\tExample.$it\tInterface\t\t\t\n")
                "projection-registrar\tio.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic\t$table\t1\t$it.dll\n"
            })
        }
        val consumer = root.resolve("Consumer.kt").apply {
            writeText("""
                fun run(): String {
                    io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic.ensureInitialized()
                    return $pkg.calls
                }
            """.trimIndent())
        }
        val output = root.resolve("consumer")
        val plugins = System.getProperty("winrt.test.callsitePluginClasspath").split(File.pathSeparator) +
            System.getProperty("winrt.test.fullPluginJar")
        val option = "plugin:io.github.composefluent.winrt.compiler:"
        val (exit, diagnostics) = compile(listOf("-classpath", (libraries + producers.path).joinToString(File.pathSeparator),
            "-Xplugin=${plugins.joinToString(",")}", "-opt-in=io.github.composefluent.winrt.runtime.InternalWinRTApi",
            "-P", "${option}compilerSupportManifest=${manifest.path}", "-P", "${option}projectionSupportMode=external",
            "-d", output.path, consumer.path), target)
        assertEquals(diagnostics, ExitCode.OK, exit)
        java.net.URLClassLoader(arrayOf(output.toURI().toURL(), producers.toURI().toURL()), javaClass.classLoader).use {
            assertEquals("FirstSecond", it.loadClass("ConsumerKt").getMethod("run").invoke(null))
        }
    }

    private fun compile(arguments: List<String>, target: String = "17"): Pair<ExitCode, String> {
        val diagnostics = ByteArrayOutputStream()
        val exit = PrintStream(diagnostics).use { output ->
            K2JVMCompiler().exec(output, *(listOf("-no-stdlib", "-no-reflect", "-jvm-target", target) + arguments).toTypedArray())
        }
        return exit to diagnostics.toString(Charsets.UTF_8.name())
    }
}
