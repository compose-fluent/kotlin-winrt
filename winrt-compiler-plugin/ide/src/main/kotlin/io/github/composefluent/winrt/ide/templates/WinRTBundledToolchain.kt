package io.github.composefluent.winrt.ide.templates

import java.util.Properties
import java.util.zip.ZipInputStream

/** Only the wrapper and version defaults ship with the IDE plugin. */
internal object WinRTBundledToolchain {
    val versionPattern = Regex("""\d+\.\d+\.\d+(?:-[0-9A-Za-z][0-9A-Za-z.-]*)?""")
    val VERSION = WinRTBundledToolchain::class.java.getResourceAsStream("/templates/toolchain-version.txt")
        ?.bufferedReader()?.use { it.readText().trim() }?.takeIf(versionPattern::matches) ?: "0.2.0"
    val KOTLIN_VERSION: String = requireNotNull(
        WinRTBundledToolchain::class.java.getResourceAsStream("/templates/compiler-versions.properties"),
    ) { "The bundled compiler version matrix is missing." }.use { stream ->
        requireNotNull(Properties().apply { load(stream) }.getProperty("default")) { "The default Kotlin version is missing." }
    }

    private const val WRAPPER = "/templates/gradle-wrapper.zip"
    private val paths = setOf("gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties")
    fun available() = WinRTBundledToolchain::class.java.getResource(WRAPPER) != null

    fun files(): Map<String, ByteArray> = buildMap {
        // buildMap's receiver belongs to the IDE's Kotlin stdlib, not this plugin.
        val stream = requireNotNull(WinRTBundledToolchain::class.java.getResourceAsStream(WRAPPER)) {
            "The bundled Gradle wrapper is missing. Reinstall the plugin."
        }
        ZipInputStream(stream).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val name = entry.name
                require(name in paths && name !in keys) { "Invalid Gradle wrapper entry: $name" }
                put(name, zip.readAllBytes())
            }
        }
        require(keys == paths) { "The Gradle wrapper is incomplete." }
    }
}
