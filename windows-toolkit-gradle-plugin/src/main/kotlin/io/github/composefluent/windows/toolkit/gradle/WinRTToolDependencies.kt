@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.metadata.WinRTMetadataSource
import io.github.composefluent.winrt.projections.generator.KotlinProjectionGenerator
import org.gradle.api.artifacts.Configuration
import org.gradle.api.Project
import org.gradle.api.artifacts.ExternalModuleDependency
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import java.io.File
import java.util.Properties
import java.nio.file.Files
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

internal fun configureKotlinWinRTCompilerPluginClasspath(project: Project) {
    val configuredConfigurations = mutableSetOf<String>()
    project.configurations
        .matching { configuration ->
            configuration.name.contains("compilerPluginClasspath", ignoreCase = true)
        }
        .configureEach { configuration ->
            if (configuredConfigurations.add(configuration.name)) {
                addKotlinWinRTCompilerPluginDependencies(project, configuration)
            }
        }
}

internal fun kotlinWinRTCompilerPluginClasspath(project: Project, native: Boolean = false): Configuration {
    val name = if (native) KOTLIN_WINRT_COMPILER_PLUGIN_CONFIGURATION + "Native" else KOTLIN_WINRT_COMPILER_PLUGIN_CONFIGURATION
    return project.configurations.findByName(name)
        ?: project.configurations.create(name).also { configuration ->
            configuration.isCanBeConsumed = false
            configuration.isCanBeResolved = true
            addKotlinWinRTCompilerPluginDependencies(project, configuration, native)
        }
}

private fun addKotlinWinRTCompilerPluginDependencies(project: Project, configuration: Configuration, native: Boolean = false) {
    // The toolkit may be applied before KGP. Select only when the classpath is requested,
    // after the consumer's Kotlin plugin is present, and retain project artifact build dependencies.
    configuration.dependencies.addAllLater(project.provider {
        val isNative = native || configuration.hierarchy.any { it.name == "kotlinNativeCompilerPluginClasspath" }
        val version = if (isNative) project.kotlinNativeCompilerVersion() else project.getKotlinPluginVersion()
        (listOf(kotlinWinRTCompilerPluginDependency(project, version)) + kotlinWinRTCompilerPluginRuntimeDependencies(project, version))
            .map(project.dependencies::create)
    })
}

internal fun kotlinWinRTGeneratorWorkerClasspath(project: Project) =
    project.files(
        kotlinWinRTPluginClasspathLocation(project),
        project.configurations.findByName(KOTLIN_WINRT_GENERATOR_WORKER_CONFIGURATION)
            ?: project.configurations.create(KOTLIN_WINRT_GENERATOR_WORKER_CONFIGURATION).also { configuration ->
                configuration.isCanBeConsumed = false
                configuration.isCanBeResolved = true
                val version = kotlinWinRTPluginVersion()
                val tools = listOf("winrt-runtime-contracts") + generatorWorkerModules
                val included = kotlinWinRTIncludedBuildArtifacts(project, tools)
                val jars = when {
                    included.isNotEmpty() -> included
                    generatorWorkerModules.all { project.rootProject.findProject(":$it") != null } -> null
                    else -> kotlinWinRTLocalGeneratorWorkerClasspath() ?: kotlinWinRTTestMetadataArtifacts(tools)
                }
                if (jars != null) {
                    project.dependencies.add(configuration.name, project.files(jars))
                } else {
                    generatorWorkerModules.forEach { module ->
                        project.dependencies.add(configuration.name,
                            kotlinWinRTProjectOrModuleDependency(project, ":$module", module, version))
                    }
                }
                project.dependencies.add(
                    configuration.name,
                    project.dependencies.create("com.squareup:kotlinpoet-jvm:1.18.1").also { dependency ->
                        (dependency as? ExternalModuleDependency)?.isTransitive = false
                    },
                )
            },
    )

private val generatorWorkerModules = listOf("winrt-runtime", "winrt-metadata", "winrt-generator")

private fun kotlinWinRTProjectOrModuleDependency(
    project: Project,
    projectPath: String,
    moduleName: String,
    version: String,
): Any =
    if (project.rootProject.findProject(projectPath) != null) {
        project.dependencies.project(mapOf("path" to projectPath))
    } else {
        "io.github.compose-fluent:$moduleName:$version"
    }

private fun kotlinWinRTPluginClasspathLocation(project: Project): Any =
    runCatching {
        val location = GenerateWinRTProjectionsTask::class.java.protectionDomain?.codeSource?.location
        requireNotNull(location) { "kotlin-winrt Gradle plugin code source is unavailable." }
        project.files(File(location.toURI()))
    }.getOrElse {
        project.files()
    }

private fun kotlinWinRTCompilerPluginDependency(project: Project, kotlinVersion: String): Any {
    val moduleName = KotlinWinRTCompilerVersions.artifact("winrt-compiler-plugin", kotlinVersion)
    kotlinWinRTPluginMetadataArtifact(project, moduleName)?.let { artifact ->
        return artifact
    }
    val localCompilerPlugin = project.rootProject.findProject(
        KotlinWinRTCompilerVersions.projectPath(":winrt-compiler-plugin", kotlinVersion),
    )
    return if (localCompilerPlugin != null) {
        project.dependencies.project(mapOf("path" to localCompilerPlugin.path))
    } else {
        "io.github.compose-fluent:$moduleName:${kotlinWinRTPluginVersion()}"
    }
}

internal fun kotlinWinRTRuntimeDependency(project: Project): Any {
    val dependency = kotlinWinRTLocalOrPluginUnderTestDependency(
        project = project,
        projectPath = ":winrt-runtime",
        moduleName = "winrt-runtime",
    ) ?: "io.github.compose-fluent:winrt-runtime:${kotlinWinRTPluginVersion()}"
    // Local/TestKit JARs have no POM to supply the split runtime contract transitively.
    return if (dependency is org.gradle.api.file.FileCollection) {
        project.files(dependency, kotlinWinRTPluginMetadataArtifact(project, "winrt-runtime-contracts"))
    } else dependency
}

internal fun kotlinWinRTRuntimeClasspathDependency(project: Project): Any {
    return kotlinWinRTLocalOrPluginUnderTestDependency(
        project = project,
        projectPath = ":winrt-runtime",
        moduleName = "winrt-runtime",
    )
        ?: kotlinWinRTStandaloneArtifact(kotlinWinRTCodeSourceFile("io.github.composefluent.winrt.runtime.ComObjectReference"))?.let(project::files)
        ?: "io.github.compose-fluent:winrt-runtime:${kotlinWinRTPluginVersion()}"
}

internal fun kotlinWinRTContractsClasspathDependency(project: Project): Any =
    kotlinWinRTPluginMetadataArtifact(project, "winrt-runtime-contracts")
        ?: project.rootProject.findProject(":winrt-runtime:contracts")?.let { contracts ->
            project.dependencies.project(mapOf("path" to contracts.path, "configuration" to "jvmRuntimeElements"))
        }
        ?: "io.github.compose-fluent:winrt-runtime-contracts-jvm:${kotlinWinRTPluginVersion()}"

internal fun kotlinWinRTAuthoringDependency(project: Project): Any {
    return kotlinWinRTLocalOrPluginUnderTestDependency(
        project = project,
        projectPath = ":winrt-authoring",
        moduleName = "winrt-authoring",
    ) ?: "io.github.compose-fluent:winrt-authoring:${kotlinWinRTPluginVersion()}"
}

internal fun kotlinWinRTAuthoringRuntimeClasspathDependency(project: Project): Any {
    return kotlinWinRTLocalOrPluginUnderTestDependency(
        project = project,
        projectPath = ":winrt-authoring",
        moduleName = "winrt-authoring",
    )
        ?: kotlinWinRTStandaloneArtifact(kotlinWinRTCodeSourceFile("io.github.composefluent.winrt.authoring.WinRTAuthoringHostExports"))?.let(project::files)
        ?: "io.github.compose-fluent:winrt-authoring:${kotlinWinRTPluginVersion()}"
}

/**
 * Native compilations consume KLIBs. The plugin's own classpath carries only the JVM JARs of
 * these modules, so outside the source build the multiplatform publication is the only usable
 * source: Gradle selects its mingwX64 variant through the compilation's attributes.
 */
internal fun kotlinWinRTNativeLibraryDependency(
    project: Project,
    projectPath: String,
    moduleName: String,
): Any {
    val localProject = project.rootProject.findProject(projectPath)
    return if (localProject != null) {
        project.dependencies.project(mapOf("path" to localProject.path))
    } else {
        "io.github.compose-fluent:$moduleName:${kotlinWinRTPluginVersion()}"
    }
}

private fun kotlinWinRTLocalOrPluginUnderTestDependency(
    project: Project,
    projectPath: String,
    moduleName: String,
): Any? {
    val localProject = project.rootProject.findProject(projectPath)
    if (localProject != null) {
        return project.dependencies.project(mapOf("path" to localProject.path))
    }
    return kotlinWinRTPluginMetadataArtifact(project, moduleName)
}

private fun kotlinWinRTCompilerPluginRuntimeDependencies(project: Project, kotlinVersion: String): List<Any> {
    val runtimeDependencies = mutableListOf<Any>()
    runtimeDependencies += kotlinWinRTCompilerPluginSupportDependency(
        project = project,
        projectPath = ":winrt-compiler-plugin:callsite-contract",
        moduleName = "callsite-contract",
    )
    runtimeDependencies += kotlinWinRTCompilerPluginSupportDependency(
        project = project,
        projectPath = KotlinWinRTCompilerVersions.projectPath(":winrt-compiler-plugin:callsite-lowering", kotlinVersion),
        moduleName = KotlinWinRTCompilerVersions.artifact("callsite-lowering", kotlinVersion),
    )
    // Compiler plugins execute on the JVM even when producing a Native KLIB.
    // File-based included-build artifacts do not carry transitive dependencies.
    runtimeDependencies += kotlinWinRTContractsClasspathDependency(project)
    // The compiler-plugin artifact is loaded from plugin-under-test metadata in consuming
    // builds, so its implementation dependencies are not brought in transitively.
    runtimeDependencies.add("org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:1.9.0")
    runtimeDependencies.add("org.jetbrains.kotlinx:kotlinx-serialization-json-jvm:1.9.0")
    runtimeDependencies += kotlinWinRTPluginMetadataArtifact(project, "winrt-metadata")
        ?: project.rootProject.findProject(":winrt-metadata")?.let { project.dependencies.project(mapOf("path" to it.path)) }
        ?: kotlinWinRTStandaloneArtifact(kotlinWinRTCodeSourceFile(WinRTMetadataSource::class.java))
            ?.let(project::files)
        ?: "io.github.compose-fluent:winrt-metadata:${kotlinWinRTPluginVersion()}"
    return runtimeDependencies
}

private fun kotlinWinRTCompilerPluginSupportDependency(
    project: Project,
    projectPath: String,
    moduleName: String,
): Any =
    kotlinWinRTLocalOrPluginUnderTestDependency(
        project = project,
        projectPath = projectPath,
        moduleName = moduleName,
    ) ?: "io.github.compose-fluent:$moduleName:${kotlinWinRTPluginVersion()}"

private fun kotlinWinRTLocalGeneratorWorkerClasspath(): List<File>? {
    val files = listOf(
        kotlinWinRTCodeSourceFile("io.github.composefluent.winrt.runtime.Guid"),
        kotlinWinRTCodeSourceFile("io.github.composefluent.winrt.runtime.ComObjectReference"),
        kotlinWinRTCodeSourceFile(WinRTMetadataSource::class.java),
        kotlinWinRTCodeSourceFile(KotlinProjectionGenerator::class.java),
    )
    if (files.any { file -> file == null || !file.exists() }) {
        return null
    }
    return files
        .filterNotNull()
        .distinctBy { file -> file.toPath().toAbsolutePath().normalize() }
}

internal fun winRTToolJarName(module: String, version: String): String {
    val artifact = when (module) {
        "winrt-runtime-contracts", "winrt-runtime", "winrt-authoring" -> "$module-jvm"
        else -> module
    }
    return "$artifact-$version.jar"
}

private fun kotlinWinRTTestMetadataArtifacts(modules: List<String>): List<File>? {
    val metadata = kotlinWinRTPluginUnderTestMetadataFile() ?: return null
    val classpath = Properties().run {
        metadata.inputStream().use(::load)
        getProperty("implementation-classpath").orEmpty()
    }.split(File.pathSeparatorChar).filter(String::isNotBlank).map(::File).distinct()
    val version = kotlinWinRTPluginVersion()
    return modules.map { module ->
        val name = winRTToolJarName(module, version)
        classpath.singleOrNull { (it.name == name || it.name == "$module.jar") && it.isFile } ?: return null
    }
}

private fun kotlinWinRTPluginUnderTestMetadataFile(): File? {
    KotlinWindowsToolkitPlugin::class.java.classLoader
        .getResourceAsStream("kotlin-winrt-test-metadata.properties")?.use { stream ->
            val metadataFile = Properties().apply { load(stream) }.getProperty("metadata-file")?.let(::File)
            if (metadataFile?.isFile == true) return metadataFile
        }
    val codeSource = kotlinWinRTCodeSourceFile(KotlinWindowsToolkitPlugin::class.java) ?: return null
    val sourcePath = codeSource.canonicalFile.toPath()
    var current = sourcePath.toFile()
    if (current.isFile) {
        current = current.parentFile ?: return null
    }
    while (current != current.parentFile) {
        // Maven caches can live below a build directory (notably TestKit's work directory).
        // Only this producer's classes/libs outputs may consume its test metadata; otherwise
        // a published Native consumer would receive the producer's JVM-only runtime JARs.
        val outputKind = current.toPath().relativize(sourcePath).firstOrNull()?.toString()
        if (outputKind in setOf("classes", "libs", "resources")) {
            val metadataFile = current.resolve("pluginUnderTestMetadata/plugin-under-test-metadata.properties")
            if (metadataFile.isFile) return metadataFile
        }
        if (current.name == "build") {
            break
        }
        current = current.parentFile ?: break
    }
    return null
}

private fun kotlinWinRTPluginMetadataArtifact(project: Project, moduleName: String): Any? {
    val modules = listOf(moduleName)
    val jars = if (project.isWinRTSourceBuild()) kotlinWinRTIncludedBuildArtifacts(project, modules)
        else kotlinWinRTTestMetadataArtifacts(modules)
    return jars?.singleOrNull()?.let(project::files)
}

private fun Project.isWinRTSourceBuild() = rootProject.name == "kotlin-winrt" && rootProject.buildFile.isFile

private fun kotlinWinRTIncludedBuildArtifacts(project: Project, modules: List<String>): List<File> {
    if (!project.isWinRTSourceBuild()) return emptyList()
    val codeSource = kotlinWinRTCodeSourceFile(KotlinWindowsToolkitPlugin::class.java)?.toPath() ?: return emptyList()
    var current = codeSource.toAbsolutePath().normalize()
    if (Files.isRegularFile(current)) {
        current = current.parent ?: return emptyList()
    }
    val includedRoot = generateSequence(current) { path -> path.parent }
        .firstOrNull { path ->
            path.fileName?.toString()?.equals("included-projects", ignoreCase = true) == true &&
                path.parent?.fileName?.toString()?.equals("build", ignoreCase = true) == true &&
                path.parent?.parent?.fileName?.toString()?.equals("windows-toolkit-gradle-plugin", ignoreCase = true) == true
        }
        ?: return emptyList()
    return includedWinRTToolArtifacts(includedRoot, kotlinWinRTPluginVersion(), modules)
}

internal fun kotlinWinRTCachedCompilerEmbeddable(project: Project, kotlinCompilerVersion: String): File? {
    val versionDirectory = project.gradle.gradleUserHomeDir
        .resolve("caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-compiler-embeddable/$kotlinCompilerVersion")
    if (!versionDirectory.isDirectory) {
        return null
    }
    return versionDirectory.walkTopDown()
        .firstOrNull { file ->
            file.isFile && file.name == "kotlin-compiler-embeddable-$kotlinCompilerVersion.jar"
        }
}

internal fun kotlinWinRTCodeSourceFile(type: Class<*>): File? {
    val location = type.protectionDomain?.codeSource?.location ?: return null
    return runCatching { File(location.toURI()) }.getOrNull()
}

/** Bundled tools belong to the Gradle plugin, never to an application's library classpath. */
private fun kotlinWinRTStandaloneArtifact(codeSource: File?): File? = codeSource?.takeUnless { file ->
    file.canonicalFile == kotlinWinRTCodeSourceFile(KotlinWindowsToolkitPlugin::class.java)?.canonicalFile
}

internal fun kotlinWinRTCodeSourceFile(typeName: String): File? =
    sequenceOf(
        KotlinWindowsToolkitPlugin::class.java.classLoader,
        Thread.currentThread().contextClassLoader,
        ClassLoader.getSystemClassLoader(),
    )
        .filterNotNull()
        .distinct()
        .mapNotNull { loader ->
            runCatching { Class.forName(typeName, false, loader) }
                .getOrNull()
                ?.let(::kotlinWinRTCodeSourceFile)
        }
        .firstOrNull()

private fun kotlinWinRTPluginVersion(): String =
    KotlinWindowsToolkitPlugin::class.java.`package`.implementationVersion
        ?: "0.1.0-SNAPSHOT"
