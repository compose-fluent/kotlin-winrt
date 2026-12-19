package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.metadata.WinRTMetadataCache
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMetadataModelCodec
import io.github.composefluent.winrt.metadata.WinRTPortableExecutableInterfaceDescriptor
import io.github.composefluent.winrt.metadata.WinRTPortableExecutableMetadataWriter
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMetadataSource
import io.github.composefluent.winrt.metadata.WinRTWindowsSdkSelection
import io.github.composefluent.winrt.metadata.filterProjectionSurface
import io.github.composefluent.winrt.projections.generator.KotlinProjectionGenerator
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Gradle cache policy around the cswinrt/main.cpp input-cache and generator boundary. */
class WinRTBuildCacheTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun prepared_surface_matches_standalone_generation_without_reopening_or_merging_its_inputs() {
        fun input(name: String, id: Int) = temporary.newFile("$name.winmd").toPath().also { file ->
            WinRTPortableExecutableMetadataWriter.writeProjectionFixtureWinmd(
                assemblyName = name,
                interfaces = listOf(WinRTPortableExecutableInterfaceDescriptor(
                    interfaceName = "Sample.I$name", iid = "00000000-0000-0000-0000-00000000000$id")),
                runtimeClasses = emptyList(), outputFile = file,
            )
        }
        val files = listOf(input("First", 1), input("Second", 2))
        val context = WinRTMetadataProjectionContext(files.map(WinRTMetadataSource::path),
            include = setOf("Sample.IFirst", "Sample.ISecond"), exclude = setOf("Sample.ISecond"),
            excludedTypes = setOf("Sample.ISecond"), inaccessibleDependencyTypes = setOf("Sample.ISecond"))
        val sdk = listOf(WinRTWindowsSdkSelection("10.0.1.0", emptyList()))
        val original = context.resolveCache().copy(windowsSdkSelections = sdk).load(temporary.newFolder("metadata").toPath())
        val surface = original.filterProjectionSurface(types = context.include, excludedTypes = context.excludedTypes)
            .withWindowsSdkSelections(original.windowsSdkSelections)
        assertEquals(setOf("Sample.IFirst"), surface.typesByQualifiedName.keys)
        // A standalone generator still needs to discover the missing type from the files.
        val local = WinRTMetadataModel(emptyList(), sdk)
        val detached = context.copy(sources = listOf(WinRTMetadataSource.path(temporary.root.toPath().resolve("missing.winmd"))))
        for (reference in listOf(false, true)) {
            fun generator(inputs: WinRTMetadataProjectionContext) = KotlinProjectionGenerator(
                emitSupportFiles = true, projectionContext = inputs,
                supportOwnerIdentity = "sample.dll", referenceProjection = reference,
            )
            val expected = temporary.newFolder("original-$reference")
            val actual = temporary.newFolder("prepared-$reference")
            if (reference) generator(context).generateReferenceTo(local, expected.toPath())
            else generator(context).generateTo(local, expected.toPath())
            generator(detached).generatePreparedTo(surface, actual.toPath())
            if (reference) {
                val recipe = actual.toPath().resolve("kotlin-winrt-native-recipe/model.json")
                assertEquals(surface, WinRTMetadataModelCodec.read(recipe))
            }
            fun filesIn(root: java.io.File) = root.walkTopDown().filter { it.isFile }
                .map { it.relativeTo(root).invariantSeparatorsPath }.toSet()
            val paths = filesIn(expected)
            assertEquals(paths, filesIn(actual))
            paths.forEach { path -> assertEquals(path, -1L, Files.mismatch(expected.resolve(path).toPath(), actual.resolve(path).toPath())) }
        }
    }

    @Test fun prepared_metadata_resolves_owned_files_after_the_output_moves() {
        val output = temporary.newFolder("prepared").toPath()
        val owned = Files.createDirectories(output.resolve("dependency-authored-metadata")).resolve("Base.winmd")
        Files.writeString(owned, "authored")
        val external = Files.writeString(temporary.newFolder("z-sdk").toPath().resolve("Base.winmd"), "external")
        val manifest = "resolved-sources.tsv"
        val selections = listOf("10.0.9.0", "10.0.10.0").map { WinRTWindowsSdkSelection(it, emptyList()) }
        val inputs = WinRTMetadataCache(listOf(external, owned), windowsSdkSelections = selections)
        val key = WinRTMetadataModelCodec.cacheKey(inputs.files)
        writePreparedMetadataCache(output.resolve(manifest), inputs)

        val restored = Files.move(output, output.resolveSibling("restored"))
        val cache = readPreparedMetadataCache(restored.resolve(manifest))
        assertEquals(listOf(external, restored.resolve(output.relativize(owned))), cache.files)
        assertEquals(key, WinRTMetadataModelCodec.cacheKey(cache.files))
        assertEquals(selections, cache.windowsSdkSelections)
        assertTrue(cache.resolvedFiles.all { it.sourceDescription == it.file.toString() })
    }

    private fun entry(store: Path, id: Int): Path {
        val path = store.resolve(id.toString(16).padStart(64, '0'))
        Files.createDirectories(path.resolve("sources"))
        Files.writeString(path.resolve("sources/sample.kt"), "class Sample$id")
        writePreparedStaticManifest(path.resolve("manifest.tsv"), emptyList(), WinRTMetadataModel(emptyList()))
        Files.setLastModifiedTime(path, FileTime.fromMillis(id.toLong()))
        return path
    }

    @Test fun retains_current_and_two_recent_entries_without_touching_unknown_directories() {
        val store = temporary.newFolder("store").toPath()
        val entries = (1..6).map { entry(store, it) }
        val unknown = Files.createDirectories(store.resolve("user-files"))
        Files.writeString(unknown.resolve("notes.txt"), "keep")
        val incomplete = Files.createDirectories(store.resolve("f".repeat(64)))
        // Old configuration reactivated: access recency, not key or creation order, decides retention.
        withPreparedSourceStoreLock(store) { retainRecentPreparedSources(store, entries.first()) }
        assertTrue(Files.isDirectory(entries.first()))
        entries.subList(1, 4).forEach { assertFalse(Files.exists(it)) }
        entries.takeLast(2).forEach { assertTrue(Files.isDirectory(it)) }
        assertEquals("keep", Files.readString(unknown.resolve("notes.txt")))
        assertTrue(Files.isDirectory(incomplete))
        assertFalse(materializeCachedPreparedSources(entries[1].resolve("sources"), store.resolve("output")))
        assertFalse(Files.exists(store.resolve("output")))
    }

    @Test fun cached_copy_repairs_outputs_and_corruption_is_a_miss() {
        val store = temporary.newFolder("store").toPath()
        val cached = entry(store, 1)
        val output = temporary.newFolder("output").toPath()
        assertTrue(materializeCachedPreparedSources(cached.resolve("sources"), output))
        Files.delete(output.resolve("sample.kt"))
        assertTrue(materializeCachedPreparedSources(cached.resolve("sources"), output))
        assertEquals("class Sample1", Files.readString(output.resolve("sample.kt")))
        Files.writeString(cached.resolve("sources/sample.kt"), "corrupt")
        assertFalse(materializeCachedPreparedSources(cached.resolve("sources"), output))
        assertEquals("class Sample1", Files.readString(output.resolve("sample.kt")))
    }

    @Test fun reader_and_eviction_share_the_same_lock() {
        val store = temporary.newFolder("store").toPath()
        val cached = entry(store, 1)
        val readerEntered = CountDownLatch(1)
        val releaseReader = CountDownLatch(1)
        val writerStarted = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val reader = executor.submit {
                withPreparedSourceStoreLock(store) {
                    readerEntered.countDown()
                    check(releaseReader.await(10, TimeUnit.SECONDS))
                    assertTrue(isPreparedStaticSourceValid(cached.resolve("sources")))
                }
            }
            assertTrue(readerEntered.await(10, TimeUnit.SECONDS))
            val writer = executor.submit {
                writerStarted.countDown()
                withPreparedSourceStoreLock(store) { retainRecentPreparedSources(store, entry(store, 2), 1) }
            }
            assertTrue(writerStarted.await(10, TimeUnit.SECONDS))
            assertFalse(writer.isDone)
            releaseReader.countDown()
            reader.get(10, TimeUnit.SECONDS)
            writer.get(10, TimeUnit.SECONDS)
            assertFalse(Files.exists(cached))
        } finally {
            releaseReader.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun projects_share_model_caches_but_not_generated_sources() {
        val gradleHome = temporary.newFolder("gradle-home")
        val first = ProjectBuilder.builder().withProjectDir(temporary.newFolder("first"))
            .withGradleUserHomeDir(gradleHome).build()
        val second = ProjectBuilder.builder().withProjectDir(temporary.newFolder("second"))
            .withGradleUserHomeDir(gradleHome).build()
        for (name in listOf("metadata-models")) {
            assertEquals(sharedWinRTCacheDirectory(first, name), sharedWinRTCacheDirectory(second, name))
            assertTrue(sharedWinRTCacheDirectory(first, name).startsWith(gradleHome.toPath()))
        }
        assertNotEquals(first.projectDir, second.projectDir)
    }
}
