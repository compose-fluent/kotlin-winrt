package io.github.composefluent.windows.toolkit.gradle

import kotlinx.serialization.json.*
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ResolveWinUIXamlCompilerTaskTest {
    private fun packageFile(root: Path, version: String = "1.0.0", protocol: Int = 3, unsafe: Boolean = false,
        host: String = xamlHostArch(), genHost: String = host): Path {
        val executable = root.resolve("XamlCompiler.exe")
        Files.writeString(executable, "tooling fixture")
        val manifest = buildJsonObject {
            put("schemaVersion", 1); put("protocolVersion", protocol); put("version", version)
            put("execution", buildJsonObject { put("kind", "executable"); put("arguments", JsonArray(listOf("input.json", "output.json").map(::JsonPrimitive))) })
            put("runtime", buildJsonObject { put("kind", "net-framework"); put("minimumRelease", 461808) })
            put("features", JsonArray(listOf(JsonPrimitive("properties"))))
            put("compatibility", buildJsonObject { put("genXbfHost", genHost) })
            put("host", host); put("executable", "XamlCompiler.exe")
            put("files", buildJsonObject { put("XamlCompiler.exe", xamlSha256(executable)) })
        }
        return root.resolve("compiler.zip").also { path ->
            ZipOutputStream(Files.newOutputStream(path)).use { zip ->
                listOf("kotlin-xamlc.json" to manifest.toString(), "XamlCompiler.exe" to "tooling fixture")
                    .plus(if (unsafe) listOf("../escaped.txt" to "invalid") else emptyList()).forEach { (name, content) ->
                        zip.putNextEntry(ZipEntry(name)); zip.write(content.toByteArray()); zip.closeEntry()
                    }
            }
        }
    }

    @Test fun validates_package_identity_integrity_and_safe_paths_before_replacing_output() {
        val root = Files.createTempDirectory("xaml-tool-package-")
        val archive = packageFile(root)
        val output = root.resolve("installed")
        extractXamlCompiler(archive, output, "1.0.0")
        assertTrue(Files.isRegularFile(output.resolve("XamlCompiler.exe")))
        assertTrue(runCatching { extractXamlCompiler(archive, output, "2.0.0") }.isFailure)
        assertEquals("tooling fixture", Files.readString(output.resolve("XamlCompiler.exe")))
        assertTrue(runCatching { extractXamlCompiler(packageFile(root, protocol = 2), output, "1.0.0") }.isFailure)
        assertTrue(runCatching { extractXamlCompiler(packageFile(root, unsafe = true), output, "1.0.0") }.isFailure)
        assertFalse(Files.exists(root.resolve("escaped.txt")))
        Files.writeString(output.resolve("XamlCompiler.exe"), "tampered")
        assertTrue(runCatching { validateXamlCompilerPackage(output, "1.0.0") }.isFailure)
    }

    @Test fun checks_both_hosts_and_finds_both_arm64_sdk_layouts() {
        val root = Files.createTempDirectory("xaml-arm-")
        val output = root.resolve("installed")
        val archive = packageFile(root, protocol = 4, host = "win-arm64")
        extractXamlCompiler(archive, output, "1.0.0", "win-arm64")
        assertThrows(IllegalArgumentException::class.java) {
            validateXamlCompilerPackage(output, expectedHostArch = "win-x64")
        }
        assertThrows(IllegalArgumentException::class.java) {
            extractXamlCompiler(packageFile(root, host = "win-arm64", genHost = "win-x64"), output, "1.0.0", "win-arm64")
        }
        val refs = listOf(root.resolve("References/1/Example.winmd").toFile())
        for (folder in listOf("bin/1", "bin/1/XamlCompiler")) {
            val tools = root.resolve(folder)
            Files.createFile(Files.createDirectories(tools.resolve("arm64")).resolve("GenXbf.dll"))
            assertEquals(tools.toFile(), findUWPGenXbfDirectory(refs, "1", "win-arm64"))
        }
    }

    @Test fun offline_resolution_requires_a_verified_archive() {
        val root = Files.createTempDirectory("xaml-tool-offline-")
        val archive = packageFile(root)
        val hash = xamlSha256(archive)
        val cache = root.resolve("cache/$hash").also(Files::createDirectories)
        Files.copy(archive, cache.resolve("compiler.zip"))
        val project = ProjectBuilder.builder().withProjectDir(root.toFile()).build()
        val task = project.tasks.register("resolve", ResolveWinUIXamlCompilerTask::class.java).get()
        task.compilerVersion.set("1.0.0")
        task.archiveSha256.set(hash)
        task.archiveUrl.set("https://example.invalid/compiler.zip")
        task.offline.set(true)
        task.cacheDirectory.set(root.resolve("cache").toFile())
        task.outputDirectory.set(root.resolve("installed").toFile())
        task.resolve()
        Files.writeString(cache.resolve("compiler.zip"), "corrupt")
        assertTrue(runCatching { task.resolve() }.exceptionOrNull()?.message.orEmpty().contains("offline"))
    }

    @Test fun protocol_three_requires_property_capability_and_retains_the_executable_contract() {
        val root = Files.createTempDirectory("xaml-tool-properties-")
        extractXamlCompiler(packageFile(root), root.resolve("installed"), "1.0.0")
        val manifestPath = root.resolve("installed/kotlin-xamlc.json")
        val original = Json.parseToJsonElement(Files.readString(manifestPath)).jsonObject
        val contract = buildJsonObject {
            original.forEach { (name, value) -> put(name, value) }
            put("protocolVersion", 3)
            put("execution", buildJsonObject { put("kind", "executable"); put("arguments", JsonArray(listOf("input.json", "output.json").map(::JsonPrimitive))) })
            put("runtime", buildJsonObject { put("kind", "net-framework"); put("minimumRelease", 461808) })
            put("features", JsonArray(listOf(JsonPrimitive("properties"))))
        }
        Files.writeString(manifestPath, contract.toString())
        assertEquals(3, validateXamlCompilerPackage(root.resolve("installed"))["protocolVersion"]!!.jsonPrimitive.int)
        Files.writeString(manifestPath, JsonObject(contract + ("features" to JsonArray(emptyList()))).toString())
        assertTrue(runCatching { validateXamlCompilerPackage(root.resolve("installed")) }.exceptionOrNull()?.message.orEmpty()
            .contains("x:Properties"))
    }

    @Test fun resolution_waits_for_another_project_holding_the_shared_cache_entry() {
        val root = Files.createTempDirectory("xaml-tool-shared-")
        val archive = packageFile(root)
        val hash = xamlSha256(archive)
        val cache = root.resolve("cache/$hash").also(Files::createDirectories)
        Files.copy(archive, cache.resolve("compiler.zip"))
        val project = ProjectBuilder.builder().withProjectDir(root.toFile()).build()
        val task = project.tasks.register("resolve", ResolveWinUIXamlCompilerTask::class.java).get()
        task.compilerVersion.set("1.0.0")
        task.archiveSha256.set(hash)
        task.archiveUrl.set("https://example.invalid/compiler.zip")
        task.offline.set(true)
        task.cacheDirectory.set(root.resolve("cache").toFile())
        task.outputDirectory.set(root.resolve("installed").toFile())
        val holderEntered = CountDownLatch(1)
        val releaseHolder = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val holder = executor.submit {
                withWinRTCacheLock(cache.resolve("download.lock")) {
                    holderEntered.countDown()
                    check(releaseHolder.await(10, TimeUnit.SECONDS))
                }
            }
            assertTrue(holderEntered.await(10, TimeUnit.SECONDS))
            val resolver = executor.submit { task.resolve() }
            // A second file lock in this JVM would fail immediately instead of waiting.
            assertTrue(runCatching { resolver.get(500, TimeUnit.MILLISECONDS) }.exceptionOrNull() is TimeoutException)
            releaseHolder.countDown()
            holder.get(10, TimeUnit.SECONDS)
            resolver.get(10, TimeUnit.SECONDS)
            assertTrue(Files.isRegularFile(root.resolve("installed/XamlCompiler.exe")))
        } finally {
            releaseHolder.countDown()
            executor.shutdownNow()
        }
    }
}
