package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTXmlDocumentation
import io.github.composefluent.winrt.metadata.WinRTMetadataModelCodec
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMetadataSource
import io.github.composefluent.winrt.projections.generator.NativeProjectionRecipe
import io.github.composefluent.winrt.compiler.NativeProjectionEvidence
import io.github.composefluent.winrt.compiler.ProjectionUsage
import java.nio.file.Files
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.*
import org.junit.Test

class ProjectionSourceCacheTest {
    @Test fun companion_inputs_follow_direct_and_prepared_winmd_files() {
        val project = ProjectBuilder.builder().build()
        val root = project.layout.buildDirectory.get().asFile.toPath()
        Files.createDirectories(root.resolve("en"))
        val direct = Files.createFile(root.resolve("Direct.winmd"))
        val prepared = Files.createFile(root.resolve("Prepared.winmd"))
        val manifest = root.resolve("resolved-sources.tsv")
        writePreparedMetadataCache(manifest, io.github.composefluent.winrt.metadata.WinRTMetadataCache(listOf(prepared)))
        val task = project.tasks.register("generateDocs", GenerateWinRTProjectionsTask::class.java).get().apply {
            metadataInputs.set(listOf(direct.toString()))
            metadataInputFiles.from(direct.toFile())
            windowsSdkRegistryRoots.set(emptyList())
        }
        assertEquals("", task.documentationFingerprint)
        Files.createFile(root.resolve("Direct.xml"))
        assertTrue(task.documentationFingerprint.isNotEmpty())
        assertEquals(WinRTXmlDocumentation.fingerprint(listOf(direct)), task.documentationFingerprint)
        task.preparedMetadataManifest.fileValue(manifest.toFile())
        assertEquals("", task.documentationFingerprint)
        val second = Files.createFile(root.resolve("en/Prepared.xml"))
        val key = task.documentationFingerprint
        assertEquals(WinRTXmlDocumentation.fingerprint(listOf(prepared)), key)
        Files.writeString(second, "<doc/>")
        assertNotEquals(key, task.documentationFingerprint)
    }

    @Test fun only_complete_executable_evidence_can_change_the_native_source_key() {
        val root = Files.createTempDirectory("native-projection-evidence").toFile()
        try {
            val input = root.resolve("native-projection-uses.tsv")
            val proof = root.resolve(NativeProjectionEvidence.FILE_NAME)
            val uses = ProjectionUsage(setOf("App.Widget"), emptySet(), emptySet(), emptySet(), emptySet())
            val manifests = mapOf(input to uses)
            val facts = NativeProjectionEvidence(classLiterals = uses.types)
            input.writeText(uses.encode(true))
            proof.writeText(facts.encode(uses))
            assertEquals(facts.copy(openBoundaries = setOf("non-executable")),
                nativeLinkEvidence(false, manifests, setOf(proof)))
            assertEquals(setOf("missing-local-evidence"), nativeLinkEvidence(true, manifests, emptySet()).openBoundaries)
            assertEquals(facts.copy(openBoundaries = setOf("legacy-dependency")),
                nativeLinkEvidence(true, manifests + (root.resolve("legacy.winrt-uses") to uses), setOf(proof)))
            assertEquals(setOf("unpaired-evidence"),
                nativeLinkEvidence(true, manifests, setOf(proof, root.resolve("extra.tsv"))).openBoundaries)
            assertEquals(facts, nativeLinkEvidence(true, manifests, setOf(proof)))
            fun key(extra: NativeProjectionEvidence?) = nativeDemandSourceKey(emptyList(), listOf(uses), "v1", extra)
            assertNotEquals(key(null), key(facts))
            assertEquals(key(null), key(facts.copy(openBoundaries = setOf("runtime-call"))))
            proof.writeText(facts.encode(uses.copy(exposedTypes = uses.types)))
            assertThrows(IllegalArgumentException::class.java) { nativeLinkEvidence(true, manifests, setOf(proof)) }
        } finally { root.deleteRecursively() }
    }

    @Test fun mixed_klibs_need_proof_from_every_producer_and_never_shrink_a_dll() {
        val root = Files.createTempDirectory("mixed-native-producers").toFile()
        try {
            val local = root.resolve("native-projection-uses.tsv")
            val proof = root.resolve(NativeProjectionEvidence.FILE_NAME)
            val app = ProjectionUsage(setOf("App.Local"), emptySet(), emptySet(), emptySet(), emptySet())
            val lib = app.copy(types = setOf("Lib.Remote"))
            val uses = listOf(app, lib)
            val all = ProjectionUsage.merge(uses)
            proof.writeText(NativeProjectionEvidence(classLiterals = app.types).encode(app))
            val pair = NativeDependencyEvidence(root.resolve("lib.winrt-uses"),
                root.resolve("other-directory/lib.winrt-evidence"))
            pair.proof.parentFile.mkdirs()
            pair.usage.writeText(lib.encode(true))
            val manifests = mapOf(local to app, pair.usage to lib)
            val facts = NativeProjectionEvidence(classLiterals = lib.types)
            pair.proof.writeText(facts.encode(lib))
            fun merged() = nativeLinkEvidence(true, manifests, setOf(proof), listOf(pair))
            assertTrue(merged().provesIdentityOnly(all))
            val dll = nativeLinkEvidence(false, manifests, setOf(proof), listOf(pair))
            assertEquals(all.types, dll.classLiterals)
            assertFalse(dll.provesIdentityOnly(all))
            assertFalse(nativeLinkEvidence(true, manifests, setOf(proof)).provesIdentityOnly(all))
            assertFalse(nativeLinkEvidence(true, manifests, emptySet(), listOf(pair)).provesIdentityOnly(all))
            val mixed = nativeLinkEvidence(true, manifests + (root.resolve("old.winrt-uses") to ProjectionUsage.merge(emptyList())),
                setOf(proof), listOf(pair))
            assertEquals(all.types, mixed.classLiterals)
            assertFalse(mixed.provesIdentityOnly(all))
            assertThrows(IllegalArgumentException::class.java) {
                nativeLinkEvidence(true, manifests, setOf(proof), listOf(pair, pair))
            }
            val optimized = nativeDemandSourceKey(emptyList(), uses, "v1", merged())
            pair.proof.writeText(facts.copy(openBoundaries = setOf("external-call")).encode(lib))
            assertFalse(merged().provesIdentityOnly(all))
            val open = nativeDemandSourceKey(emptyList(), uses, "v1", merged())
            assertNotEquals(optimized, open)
            assertEquals(nativeDemandSourceKey(emptyList(), uses, "v1"), open)
            pair.proof.writeText(facts.encode(app))
            val failure = assertThrows(IllegalArgumentException::class.java) { merged() }
            assertTrue(failure.message!!.contains(pair.proof.name))
        } finally { root.deleteRecursively() }
    }

    @Test fun registrarCodecAndNativeSourceInventoryParticipateInReuse() {
        val root = Files.createTempDirectory("native-source-snapshot")
        try {
            val codec = root.resolve("io/github/composefluent/winrt/compiler/KotlinWinRTProjectionRegistrarEntry.class")
            Files.createDirectories(codec.parent)
            Files.writeString(codec, "codec-1")
            val modified = Files.getLastModifiedTime(codec)
            val first = preparedStaticImplementationFingerprint(listOf(root))
            Files.writeString(codec, "codec-2")
            Files.setLastModifiedTime(codec, modified)
            assertNotEquals(first, preparedStaticImplementationFingerprint(listOf(root)))
            // Changing only the encoder can otherwise feed a stale sidecar to
            // a newer compiler while all generated .kt files still match.
            val layout = codec.resolveSibling("NativeProjectionIdentityLayout\$Companion.class")
            Files.writeString(layout, "layout-1")
            val oldLayout = preparedStaticImplementationFingerprint(listOf(root))
            Files.writeString(layout, "layout-2")
            val newLayout = preparedStaticImplementationFingerprint(listOf(root))
            assertNotEquals(oldLayout, newLayout)
            Files.writeString(codec.resolveSibling("NativeProjectionEvidenceCollector.class"), "only compiler discovery")
            assertEquals(newLayout, preparedStaticImplementationFingerprint(listOf(root)))
            val sources = Files.createDirectory(root.resolve("sources")).toFile()
            val state = root.resolve("snapshot").toFile()
            val source = sources.resolve("Probe.kt").apply { writeText("class Probe") }
            val snapshot = NativeDemandSourceSnapshot(listOf(1 to 2), listOf("roots=1"))
            snapshot.save(state, first, sources)
            assertEquals(snapshot, NativeDemandSourceSnapshot.load(state, first, sources, 1))
            assertNull(NativeDemandSourceSnapshot.load(state, "different", sources, 1))
            source.writeText("class Other")
            assertNull(NativeDemandSourceSnapshot.load(state, first, sources, 1))
            assertTrue(source.delete())
            assertNull(NativeDemandSourceSnapshot.load(state, first, sources, 1))
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun explain_reports_partial_facts_and_clears_stale_local_lookup_sites() {
        val project = ProjectBuilder.builder().build()
        val root = project.layout.buildDirectory.get().asFile.apply { mkdirs() }
        val uses = ProjectionUsage.merge(emptyList())
        val manifest = root.resolve("native-projection-uses.tsv").apply { writeText(uses.encode(true)) }
        val proof = root.resolve(NativeProjectionEvidence.FILE_NAME).apply {
            writeText(NativeProjectionEvidence(openBoundaries = setOf("runtime-call")).encode(uses))
        }
        val trace = root.resolve(NativeProjectionEvidence.INDEX_TRACE_FILE)
        val row = "Lookup.kt\t17\tread\tapp.Reader.current\tsemantic\t42"
        trace.writeText("${NativeProjectionEvidence.INDEX_TRACE_HEADER}\n$row\n")
        val output = root.resolve("reports")
        val task = project.tasks.register("explainDemand", ExplainWinRTNativeDemandTask::class.java).get().apply {
            localUses.from(manifest)
            localEvidence.from(proof)
            typeNameTraces.from(trace)
            outputDirectory.fileValue(output)
        }
        task.explain()
        assertEquals(listOf("fact\tvalue", "boundary\tnon-executable", "boundary\truntime-call"),
            output.resolve("evidence.tsv").readLines())
        val index = output.resolve("type-name-index.tsv")
        assertEquals(row, index.readLines().last())
        trace.writeText("${NativeProjectionEvidence.INDEX_TRACE_HEADER}\n")
        task.explain()
        assertEquals(listOf(NativeProjectionEvidence.INDEX_TRACE_HEADER), index.readLines())
        assertTrue(output.walkTopDown().none { it.extension == "kt" || it.extension == "klib" })
    }

    @Test fun native_recipe_reuse_keeps_snapshot_indices_independent_of_link_order() {
        val project = ProjectBuilder.builder().build()
        val root = project.layout.buildDirectory.get().asFile
        val recipes = listOf("parent", "child").map { name ->
            val input = root.resolve(name)
            NativeProjectionRecipe.write(input.toPath(), WinRTMetadataModel(emptyList()),
                WinRTMetadataProjectionContext(sources = emptyList()), emptySet(), emptySet(), emptySet(), "$name.dll")
            // A demand build may mix a pre-binary dependency with a new producer.
            val binary = input.resolve("model.bin").toPath()
            assertTrue(Files.isRegularFile(binary))
            if (name == "parent") {
                WinRTMetadataModelCodec.writeCompactAtomic(input.resolve("model.json").toPath(), WinRTMetadataModelCodec.read(binary))
                Files.delete(binary)
            }
            project.tasks.create("pack$name", PackWinRTNativeRecipeTask::class.java).apply {
                recipeDirectory.fileValue(input)
                moduleName.set(name)
                outputFile.fileValue(root.resolve("$name.winrt-recipe"))
                pack()
            }.outputFile.get().asFile
        }
        val sources = Files.createDirectory(root.resolve("sources").toPath())
        val dependencies = mapOf("child" to listOf("parent"), "parent" to emptyList())
        val (snapshot, modules) = prepareNativeDemandSources(recipes, emptyList(), sources, dependencies, null)
        assertEquals(listOf("parent", "child"), modules.keys.toList())
        assertEquals(NativeDemandModule(0, "child.dll", setOf("parent")), modules.getValue("child"))
        assertEquals(listOf(0 to 0, 0 to 0), snapshot.sizes)
        val reused = prepareNativeDemandSources(recipes.reversed(), emptyList(), sources, dependencies, snapshot)
        assertSame(snapshot, reused.first)
        assertEquals(modules, reused.second)
        val duplicate = runCatching {
            prepareNativeDemandSources(recipes + recipes.first(), emptyList(), sources, dependencies, null)
        }.exceptionOrNull()
        assertEquals("Duplicate Native projection module owners", duplicate?.message)
    }

    @Test fun native_overlays_only_reuse_complete_sources_from_the_bound_reference() {
        val project = ProjectBuilder.builder().build()
        val reference = project.layout.buildDirectory.dir("reference")
        val root = reference.get().asFile
        val recipe = root.resolve("kotlin-winrt-native-recipe")
        val prepared = root.resolve(NativeProjectionRecipe.BUSINESS_OVERLAYS_DIRECTORY)
        val source = prepared.resolve("sample/Adapter.kt")
        source.parentFile.mkdirs()
        source.writeText("class Adapter")
        val task = project.tasks.create("overlays", GenerateWinRTSdkOverlaysTask::class.java)
        task.bindReference(reference)
        task.outputDirectory.set(project.layout.buildDirectory.dir("business"))
        val output = task.outputDirectory.get().asFile.resolve("sample/Adapter.kt")
        assertEquals(recipe, task.overlayInputs.get().asFile)
        prepared.resolve(NativeProjectionRecipe.BUSINESS_OVERLAYS_MARKER).createNewFile()
        task.generate()
        assertEquals(source.readText(), output.readText())
        assertTrue(source.delete())
        task.generate()
        assertFalse(output.exists())

        val custom = root.resolve("custom")
        NativeProjectionRecipe.write(custom.toPath(), WinRTMetadataModel(emptyList()),
            WinRTMetadataProjectionContext(sources = emptyList()), emptySet(), emptySet(), emptySet(), "custom.dll")
        source.writeText("class OldAdapter")
        task.recipeDirectory.fileValue(custom)
        task.generate()
        assertEquals(custom, task.overlayInputs.get().asFile)
        assertFalse(output.exists())
    }

    @Test fun disabling_local_projection_clears_uncached_support_records() {
        val root = Files.createTempDirectory("uncached-projection-support")
        val support = Files.createDirectories(root.resolve("kotlin-winrt-support"))
        Files.writeString(support.resolve("compiler-support.tsv"), "stale projection registrar")
        Files.writeString(support.resolve("projection-registrar.tsv"), "stale owned types")
        Files.writeString(support.resolve("xaml-component-resources.tsv"), "stale component")
        val recipe = Files.createDirectories(root.resolve("kotlin-winrt-native-recipe"))
        Files.writeString(recipe.resolve("recipe.json"), "stale recipe")
        Files.writeString(recipe.resolve("model.json"), "stale model")
        val overlays = Files.createDirectories(root.resolve(NativeProjectionRecipe.BUSINESS_OVERLAYS_DIRECTORY))
        val marker = Files.createFile(overlays.resolve(NativeProjectionRecipe.BUSINESS_OVERLAYS_MARKER))
        val adapter = Files.writeString(overlays.resolve("Old.kt"), "class Old")
        val note = Files.writeString(overlays.resolve("README.txt"), "local note")
        Files.writeString(root.resolve("User.kt"), "class User")
        clearPreparedStaticSources(root)
        assertFalse(Files.exists(support.resolve("compiler-support.tsv")))
        assertFalse(Files.exists(support.resolve("projection-registrar.tsv")))
        assertFalse(Files.exists(support.resolve("xaml-component-resources.tsv")))
        assertFalse(Files.exists(recipe.resolve("recipe.json")))
        assertFalse(Files.exists(recipe.resolve("model.json")))
        assertFalse(Files.exists(marker))
        assertFalse(Files.exists(adapter))
        assertTrue(Files.exists(note))
        Files.writeString(adapter, "class UserSource")
        clearPreparedStaticSources(root)
        assertTrue(Files.exists(adapter))
        assertEquals("class User", Files.readString(root.resolve("User.kt")))
    }

    @Test fun implementation_changes_invalidate_only_the_composed_source_cache_key() {
        val contract = "a".repeat(64)
        val original = preparedProjectionImplementationKey(contract, "b".repeat(64))
        assertNotEquals(original, preparedProjectionImplementationKey(contract, "b".repeat(64), visibilityOnly = true))
        assertNotEquals(original, preparedProjectionImplementationKey(contract, "c".repeat(64)))
        assertNotEquals(original, preparedProjectionImplementationKey("d".repeat(64), "b".repeat(64)))
    }

    @Test
    fun cache_repairs_damaged_sources_and_preserves_user_files() {
        // CsWinRTGenerateProjection's input/output boundary, adapted to a shared Gradle cache.
        val root = Files.createTempDirectory("projection-task-cache")
        val output = Files.createDirectories(root.resolve("output"))
        val store = root.resolve("cache")
        val model = WinRTMetadataModel(emptyList())
        var generations = 0
        fun prepare(destination: java.nio.file.Path = output) = prepareProjectionSources(store, "a".repeat(64), destination, model) { target ->
            generations++
            Files.writeString(target.resolve("sample.kt"), "class Sample")
        }
        val cached = prepare()
        Files.writeString(output.resolve("User.kt"), "class User")
        prepare()
        assertEquals(1, generations)
        Files.delete(output.resolve("sample.kt"))
        prepare()
        assertEquals(1, generations)
        assertEquals("class Sample", Files.readString(output.resolve("sample.kt")))
        val source = cached.resolve("sample.kt")
        val modified = Files.getLastModifiedTime(source)
        Files.writeString(source, "class Broken")
        Files.setLastModifiedTime(source, modified)
        prepare()
        assertEquals(2, generations)
        assertEquals("class User", Files.readString(output.resolve("User.kt")))
        assertTrue(isPreparedStaticSourceValid(cached))
        val relocated = root.resolve("another-checkout/build/projections")
        prepare(relocated)
        assertEquals(2, generations)
        assertEquals("class Sample", Files.readString(relocated.resolve("sample.kt")))
        assertFalse(Files.exists(relocated.resolve("User.kt")))
    }

    @Test
    fun source_locations_do_not_change_key_but_projection_options_do() {
        val model = WinRTMetadataModel(emptyList())
        val root = Files.createTempDirectory("projection-key")
        fun key(path: String, excluded: Set<String> = emptySet(), owner: String = "sample.jar") = preparedProjectionKey(
            model, model, WinRTMetadataProjectionContext(
                sources = listOf(WinRTMetadataSource.path(root.resolve(path))), excludedTypes = excluded,
            ), emptySet(), emptySet(), owner, true,
        )
        assertEquals(key("first/metadata.winmd"), key("relocated/metadata.winmd"))
        assertNotEquals(key("first"), key("first", setOf("Sample.IProbe")))
        assertNotEquals(key("first"), key("first", owner = "other.jar"))
    }
}
