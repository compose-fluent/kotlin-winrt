package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.compiler.xaml.xamlCompilerSupportTypeNames
import io.github.composefluent.winrt.metadata.xamlKotlinNamespace
import io.github.composefluent.winrt.runtime.XamlFramework
import org.gradle.api.Project
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.SourceSetContainer
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask
import org.jetbrains.kotlin.gradle.tasks.KotlinCompileTool
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget
import java.io.File

// Match every class/object token unless it is unambiguously non-public on
// the same line. Comments, split modifiers and other ambiguous cases may
// cause extra work, but must never hide an inferred public model.
private val schemaDeclaration = Regex(
    """\b(?:(private|internal)[ \t]+(?:(?:data|sealed|enum|abstract|open|final|value|actual|expect)[ \t]+)*)?(?:class|object)\b"""
)

internal fun File.mayDeclareXamlModel(): Boolean = useLines { lines ->
    lines.any { line -> schemaDeclaration.findAll(line).any { it.groups[1] == null } }
}

internal fun isXamlSemanticTask(name: String) = name.startsWith("compileKotlinWinRTXamlSemantic") ||
    name.startsWith("compileKotlinWinRTXamlLibrarySemantic") ||
    name.startsWith("compileWinRTXamlLibrarySemantic") ||
    name.startsWith("compileWinRTXamlSemantic")

// Kotlin 2.4.0 exposes no public factory for cloning KMP fragments into a standalone
// compilation. Keep this version-coupled adaptation here, never in runtime contracts.
@OptIn(org.jetbrains.kotlin.gradle.InternalKotlinGradlePluginApi::class)
internal fun configureWinUIXamlPipeline(
    project: Project,
    extension: WindowsExtension,
    sourceRoots: Provider<List<File>>,
    metadataManifest: Provider<RegularFile>,
    metadataIndex: Provider<RegularFile>,
    candidates: TaskProvider<GenerateWinRTAuthoringCandidatesTask>,
    compilerPluginClasspath: FileCollection,
) {
    val xamlSourceRoots = project.provider {
        (sourceRoots.get() + winRTMainSourceSets(project).flatMap { sourceSet ->
            sourceSet.resources.srcDirs + project.file("src/${sourceSet.name}/appxResources")
        } + if (project.extensions.findByType(KotlinMultiplatformExtension::class.java) == null)
            project.extensions.findByType(SourceSetContainer::class.java)?.findByName("main")?.resources?.srcDirs.orEmpty() +
                project.file("src/main/appxResources") else emptyList()).distinctBy { it.toPath().toAbsolutePath().normalize() }
    }
    val hasXaml = extension.xaml.enabled.orElse(project.provider {
        xamlSourceRoots.get().any(File::hasXamlFiles)
    })
    // Generated connectors and template/inspection helpers have SDK dependencies
    // which do not occur in the selected page's inheritance or method signatures.
    // Keep them in the same root selection used by metadata, local projection
    // ownership, identity and caching, including consumers of prebuilt SDKs.
    extension.packageReferences.compilerRequiredTypes.addAll(project.provider {
        val framework = extension.xaml.framework.get()
        val previewHost = extension.applicationEnabled.get()
        // A source producer can run after metadata preparation. Honor the
        // explicit switch without consulting the previous build's output.
        when (extension.xaml.enabled.orNull) {
            true -> xamlCompilerSupportTypeNames(framework, previewHost)
            false -> emptyList()
            null -> requiredXamlProjectionTypes(xamlSourceRoots.get(), framework, previewHost)
        }
    })
    project.extensions.extraProperties.set("kotlinWinRTXamlSourcesPresent", hasXaml)
    val exportsLibrarySchema = project.provider { !extension.applicationEnabled.get() && !hasXaml.get() &&
        extension.xaml.exportLibrarySchema.get() &&
        sourceRoots.get().filterNot { isKotlinWindowsToolkitPluginOwnedAuthoringSourceRoot(it.toPath()) }
            .any { root -> root.isDirectory && root.walkTopDown().any { it.isFile && it.extension == "kt" && it.mayDeclareXamlModel() } } }
    // Removing the last XAML file removes its compilations from the graph. Their
    // tasks cannot clean previous output, so dispose only the owned XAML branches.
    // The plain Kotlin model-library exporter remains an independent producer.
    val removeStaleXaml = project.tasks.register("removeStaleWinRTXamlOutputs", RemoveStaleWinUIXamlOutputsTask::class.java) { task ->
        task.xamlSourcesPresent.set(hasXaml)
        task.exportsLibrarySchema.set(exportsLibrarySchema)
        task.generatedDirectory.set(project.layout.buildDirectory.dir("generated/kotlin-winrt/xaml"))
        task.intermediateDirectory.set(project.layout.buildDirectory.dir("intermediates/kotlin-winrt/xaml"))
    }
    candidates.configure { it.dependsOn(removeStaleXaml) }
    project.tasks.withType(GenerateAppxResourcesArtifactTask::class.java).configureEach { it.dependsOn(removeStaleXaml) }
    // Projection-disabled packages still supply XAML compiler metadata and the
    // matching GenXbf. Resolve them through the existing authoritative restore.
    val restore = project.tasks.named("restoreWinAppDependencies", RestoreWinAppDependenciesTask::class.java)
    val compilerPackageReferences = project.tasks.register("resolveWinRTXamlReferences",
        ResolveWinUIXamlReferencesTask::class.java) { task ->
        task.group = "kotlin-winrt"
        task.description = "Resolves compiler-only WinMD references after WinApp restore."
        // Cleanup owns the parent directory; run it before recreating this input.
        task.dependsOn(removeStaleXaml)
        task.nugetPackages.set(project.provider {
            extension.packageReferences.nugetPackages.filterNot { it.generateProjection }
                .map { "${it.packageId}@${it.version.get()}" }
        })
        task.restoreLockFiles.from(restore.flatMap { it.winmdLockFile })
        task.outputFile.set(project.layout.buildDirectory.file("intermediates/kotlin-winrt/xaml/compiler-references.txt"))
    }
    project.tasks.withType(GenerateWinUIXamlApplicationHeaderTask::class.java).configureEach {
        it.xamlFramework.set(extension.xaml.framework)
        it.referenceManifests.from(compilerPackageReferences.flatMap { task -> task.outputFile })
    }
    project.tasks.withType(CompileWinUIXamlTask::class.java).configureEach {
        it.xamlFramework.set(extension.xaml.framework)
        it.windowsSdkVersion.set(extension.windowsSdkVersion)
        it.referenceManifests.from(compilerPackageReferences.flatMap { task -> task.outputFile })
    }
    project.tasks.withType(StageWindowsPackageRuntimeAssetsTask::class.java).configureEach { task ->
        if (task.name == "stageWinRTXamlSdkPreviewRuntime") return@configureEach
        // Providers belong to the complete application dependency graph, including
        // programmatic entry points whose XAML and WinUI 2 controls live in libraries.
        task.xamlPreparedMetadataManifest.set(metadataManifest)
        task.xamlReferenceManifests.from(compilerPackageReferences.flatMap { it.outputFile })
    }
    val localCompilerDirectory = extension.xaml.compilerDirectory
    val sourceRootOwners = project.provider { winRTSourceRootOwners(project) }
    val resolveCompiler = project.tasks.register("resolveWinRTXamlCompiler", ResolveWinUIXamlCompilerTask::class.java) { task ->
        task.hostArch.set(extension.xaml.hostArch)
        task.compilerVersion.set(extension.xaml.compilerVersion)
        task.archiveUrl.set(extension.xaml.archiveUrl)
        task.archiveSha256.set(extension.xaml.archiveSha256)
        task.offline.set(project.gradle.startParameter.isOffline)
        task.cacheDirectory.set(project.gradle.gradleUserHomeDir.resolve("caches/kotlin-winrt/xamlc"))
        task.outputDirectory.set(project.layout.buildDirectory.dir("tools/kotlin-xamlc"))
        task.onlyIf { hasXaml.get() && !localCompilerDirectory.isPresent }
    }
    fun configure(task: CompileWinUIXamlTask) {
        task.group = "kotlin-winrt"
        task.sourceRoots.from(xamlSourceRoots)
        task.preparedMetadataManifest.set(metadataManifest)
        task.compilerDirectory.set(extension.xaml.compilerDirectory.orElse(resolveCompiler.flatMap { it.outputDirectory }))
        // DirectoryProperty.orElse can lose producer inference through an absent override.
        // The resolver skips itself for local overrides, but must precede input validation.
        task.dependsOn(resolveCompiler)
        task.hostArch.set(extension.xaml.hostArch)
        task.genXbfDirectory.set(extension.xaml.genXbfDirectory)
        task.minimumWindowsVersion.set(extension.xaml.minimumWindowsVersion)
        task.projectName.set(project.name)
        task.windowsAppSdkVersion.set(project.provider {
            extension.packageReferences.nugetPackages.firstOrNull {
                it.packageId.equals("Microsoft.WindowsAppSDK", true)
            }?.version?.orNull
        })
        task.onlyIf { hasXaml.get() }
    }
    val applicationHeader = project.tasks.register("generateWinRTXamlApplicationHeader",
        GenerateWinUIXamlApplicationHeaderTask::class.java) { task ->
        task.group = "kotlin-winrt"
        task.description = "Exports adjacent Kotlin XAML type declarations for XamlCompiler pass 1."
        // Only markup selects the declarations this header describes. A library without XAML
        // takes the references and dependency schemas written here, and none of its sources.
        task.sourceRoots.from(hasXaml.flatMap { enabled ->
            if (enabled) xamlSourceRoots else project.providers.provider { emptyList<File>() }
        })
        task.sourceRootOwners.set(sourceRootOwners.map { owners -> owners.mapValues { (_, owner) -> if (owner == "commonMain") "winuiMain" else owner } })
        task.metadataIndex.set(metadataIndex)
        task.preparedMetadataManifest.set(metadataManifest)
        task.scannerClasspath.from(compilerPluginClasspath)
        task.scannerClasspath.from(kotlinWinRTAuthoringScannerRuntimeClasspath(project))
        task.scannerJvmArgs.set(listOf("-Xmx512m", "-Xss512k", "-XX:+UseSerialGC", "-XX:ReservedCodeCacheSize=32m"))
        task.outputFile.set(project.layout.buildDirectory.file("generated/kotlin-winrt/xaml/application/KotlinXaml.winmd"))
        task.sourceOutputDirectory.set(project.layout.buildDirectory.dir("generated/kotlin-winrt/xaml/application/src"))
        task.emitSources.set(hasXaml)
        task.previewHost.set(extension.applicationEnabled)
        task.onlyIf { hasXaml.get() || exportsLibrarySchema.get() }
        task.dependsOn(removeStaleXaml)
    }
    val analyzeAll = project.tasks.register("analyzeWinRTXaml") { it.group = "kotlin-winrt" }
    project.tasks.withType(GenerateWinRTProjectionsTask::class.java).matching {
        it.name == "generateWinRTProjections" || it.name == "generateWinRTNativeAuthoring"
    }.configureEach { task ->
        task.xamlRegistrars.set(hasXaml.flatMap { enabled ->
            if (enabled) applicationHeader.flatMap { it.sourceOutputDirectory.file("registrars.tsv") } else project.providers.provider { null }
        })
    }
    // This transformer is stored with the configuration cache because its input is a
    // task output; it must not capture the Project.
    val dependencySchemas = applicationHeader.flatMap { it.sourceOutputDirectory }.map {
        it.dir("dependency-schemas").asFileTree.matching { spec -> spec.include("*.KotlinXaml.winmd") }
    }
    project.tasks.withType(GenerateWinRTIdentityTask::class.java).matching {
        it.name == "generateWinRTIdentity"
    }.configureEach { task ->
        task.dependsOn(removeStaleXaml)
        task.xamlSchemaFiles.from(hasXaml.flatMap { enabled ->
            if (enabled) applicationHeader.map { listOf(it.outputFile.get().asFile) }
            else project.providers.provider { emptyList<File>() }
        })
    }
    project.tasks.withType(CompileWinUIXamlTask::class.java).configureEach { it.referenceFiles.from(dependencySchemas) }
    fun compilationInputs(suffix: String, roots: Provider<List<File>>): Pair<TaskProvider<GenerateWinUIXamlApplicationHeaderTask>, TaskProvider<CompileWinUIXamlTask>> {
        val header = project.tasks.register("generateWinRTXamlApplicationHeader$suffix", GenerateWinUIXamlApplicationHeaderTask::class.java) { task ->
            task.sourceRoots.from(roots)
            task.sourceRootOwners.set(sourceRootOwners)
            task.metadataIndex.set(metadataIndex)
            task.preparedMetadataManifest.set(metadataManifest)
            task.scannerClasspath.from(compilerPluginClasspath, kotlinWinRTAuthoringScannerRuntimeClasspath(project))
            task.scannerJvmArgs.set(listOf("-Xmx512m", "-XX:+UseSerialGC"))
            task.outputFile.set(project.layout.buildDirectory.file("generated/kotlin-winrt/xaml/$suffix/application/KotlinXaml.winmd"))
            task.sourceOutputDirectory.set(project.layout.buildDirectory.dir("generated/kotlin-winrt/xaml/$suffix/application/src"))
            task.emitSources.set(false)
            task.referenceFiles.from(dependencySchemas)
        }
        val declarations = project.tasks.register("analyzeWinRTXaml$suffix", CompileWinUIXamlTask::class.java) { task ->
            configure(task)
            task.sourceRoots.setFrom(roots)
            task.applicationHeaderWinmd.set(header.flatMap { it.outputFile })
            task.applicationItemsFile.set(header.flatMap { it.applicationItemsFile })
            task.outputDirectory.set(project.layout.buildDirectory.dir("generated/kotlin-winrt/xaml/$suffix/declarations"))
        }
        analyzeAll.configure { it.dependsOn(declarations) }
        candidates.configure { it.compilationXamlDeclarations.from(declarations.flatMap { it.semanticDeclarationsFile }) }
        return header to declarations
    }
    candidates.configure { task ->
        task.xamlSupportSources.from(hasXaml.flatMap { enabled ->
            // File collections resolve their providers while calculating task dependencies.
            // A project without XAML must contribute a present, empty collection.
            if (enabled) applicationHeader.map { listOf(it.sourceOutputDirectory.get().asFile) }
            else project.providers.provider { emptyList<File>() }
        })
        task.sourceRootOwners.putAll(hasXaml.flatMap { enabled ->
            if (!enabled) project.providers.provider { emptyMap<String, String>() }
            else sourceRootOwners.flatMap { owners -> applicationHeader.flatMap { it.sourceOutputDirectory }.map { output ->
                owners.values.distinct().associate { owner -> output.dir("sourceSets/$owner").asFile.absolutePath to owner } +
                    (output.dir("shared").asFile.absolutePath to "winuiMain")
            } }
        })
    }
    // This callback is registered after standalone projection compilation. Its libraries are
    // already attached to each business compilation, so no final application output is needed.
    project.afterEvaluate {
        val library = exportsLibrarySchema.get()
        val shrink = extension.shrink
        val userRules = if (shrink.keepTypes.get().isNotEmpty() || shrink.keepNamespaces.get().isNotEmpty() ||
            shrink.preserveAllXamlControls.get()) {
            project.tasks.register("generateWinRTKeepRules", GenerateWinRTKeepRulesTask::class.java) { task ->
                task.keepTypes.set(shrink.keepTypes)
                task.keepNamespaces.set(shrink.keepNamespaces)
                task.preserveAllXamlControls.set(shrink.preserveAllXamlControls)
                task.xamlPackage.set(extension.xaml.framework.map { it.xamlKotlinNamespace })
                task.rules.set(project.layout.buildDirectory.file("generated/kotlin-winrt/proguard/winrt-user-keep.pro"))
            }
        } else null
        val markup = hasXaml.get()
        val moduleName = project.name
        val kmp = project.extensions.findByType(KotlinMultiplatformExtension::class.java)
        val resourceTasks = kmp?.targets?.withType(KotlinJvmTarget::class.java)?.map {
            it.compilations.getByName("main").processResourcesTaskName
        } ?: listOf("processResources")
        project.tasks.withType(org.gradle.api.tasks.AbstractCopyTask::class.java).matching {
            it.name in resourceTasks
        }.configureEach { resources ->
            if (markup) resources.from(applicationHeader.flatMap { it.sourceOutputDirectory.file("winrt-xaml-keep.pro") }) {
                it.into("META-INF/proguard")
                it.rename { "winrt-xaml-keep-$moduleName.pro" }
            }
            if (userRules != null) resources.from(userRules.flatMap { it.rules }) { it.into("META-INF/proguard") }
        }
        if (!library && !markup) return@afterEvaluate
        if (!library && kmp != null) {
            winRTMainSourceSets(project).forEach { sourceSet ->
                sourceSet.kotlin.srcDir(applicationHeader.flatMap { it.sourceOutputDirectory.dir("sourceSets/${sourceSet.name}") })
            }
            kmp.sourceSets.getByName("winuiMain").kotlin.srcDir(applicationHeader.flatMap { it.sourceOutputDirectory.dir("shared") })
        }
        // A source root can belong to several KMP compilations. Scan it once while deciding
        // which compilers need XAML inputs, before realizing any tasks.
        val hasMarkup = mutableMapOf<File, Boolean>()
        var publishSchema = true
        fun <T> compile(
            business: TaskProvider<T>,
            compilation: KotlinCompilation<*>?,
            kind: WinAppVariantKind,
        ) where T : KotlinCompilationTask<*>, T : KotlinCompileTool {
            val suffix = business.name.removePrefix("compileKotlin").ifBlank { "Main" }
            if (library) {
                configureWinUIXamlLibraryPipeline(project, metadataManifest, applicationHeader, dependencySchemas,
                    business, suffix, publishSchema)
                // The published identity uses one schema, preferring the first JVM compilation.
                publishSchema = false
                return
            }
            val roots = if (compilation != null) project.provider { winUIXamlCompilationSourceRoots(project, compilation) }
                else xamlSourceRoots
            if (extension.xaml.enabled.orNull != true && roots.get().none { root ->
                    hasMarkup.getOrPut(root) { root.hasXamlFiles() }
                }) return
            val (header, declarations) = compilationInputs(suffix, roots)
            val semanticRoot = project.layout.buildDirectory.dir("intermediates/kotlin-winrt/xaml/$suffix/semantic")
            val symbols = semanticRoot.map { it.file("symbols.json") }
            val schema = semanticRoot.map { it.file("KotlinXaml.winmd") }
            val declarationFile = declarations.flatMap { it.declarationsFile }
            val headerFile = header.flatMap { it.outputFile }
            val references = declarations.flatMap { it.outputDirectory.file("references.txt") }
            val options = project.provider {
                listOf("xamlDeclarations=${declarationFile.get().asFile.absolutePath}",
                    "xamlSemanticOutput=${symbols.get().asFile.absolutePath}", "xamlCompile=true",
                    "xamlApplicationHeader=${headerFile.get().asFile.absolutePath}",
                    "xamlReferencesFile=${references.get().asFile.absolutePath}")
                    .flatMap { listOf("-P", "plugin:io.github.composefluent.winrt.compiler:$it") }
            }
            val sourceGeneration = project.tasks.matching { it.name == "ksp" + business.name.removePrefix("compile") }
            val implementation = project.tasks.register("compileWinRTXaml$suffix", CompileWinUIXamlTask::class.java) { task ->
                configure(task)
                task.sourceRoots.setFrom(roots)
                task.semanticSymbols.set(symbols)
                task.semanticWinmd.set(schema)
                task.applicationItemsFile.set(header.flatMap { it.applicationItemsFile })
                task.outputDirectory.set(project.layout.buildDirectory.dir("generated/kotlin-winrt/xaml/$suffix/final"))
                task.dependsOn(business, sourceGeneration)
                val exportedSymbols = symbols.get().asFile
                task.onlyIf("Kotlin XAML semantic export exists") { exportedSymbols.isFile }
            }
            business.configure { task ->
                if (kmp == null) task.source(applicationHeader.flatMap { it.sourceOutputDirectory })
                task.compilerOptions.freeCompilerArgs.addAll(options)
                // A contract change must refresh inferred signatures in unchanged files too.
                task.inputs.files(headerFile, declarationFile, references, project.providers.xamlReferenceInputs(references),
                    dependencySchemas, metadataManifest)
                    .withPropertyName("winrtXamlSemanticInputs")
                task.outputs.file(symbols)
                task.outputs.file(schema)
                task.dependsOn(declarations, sourceGeneration)
                task.finalizedBy(implementation)
            }
            configureWinUIXamlPackageResources(project, roots, implementation, business.name, kind,
                compilation?.defaultSourceSet?.name)
        }
        val nonJvmTasks = nonJvmTargetCompileTaskNames(project)
        val jvm = kmp?.targets?.withType(KotlinJvmTarget::class.java)?.flatMap { it.compilations }
            ?.associateBy { it.compileTaskProvider.name }.orEmpty()
        val tasks = project.tasks.withType(KotlinJvmCompile::class.java)
        tasks.names.filterNot { it.contains("Test", true) || it.startsWith("compileKotlinWinRT") || it in nonJvmTasks }
            .forEach { name -> compile(tasks.named(name), jvm[name], WinAppVariantKind.Jvm) }
        kmp?.targets?.withType(KotlinNativeTarget::class.java)?.filter { it.konanTarget.name == "mingw_x64" }
            ?.forEach { target ->
                val compilation = target.compilations.getByName("main")
                compile(compilation.compileTaskProvider, compilation, WinAppVariantKind.MingwX64)
            }
    }
}

private fun File.hasXamlFiles(): Boolean =
    isDirectory && walkTopDown().any { it.isFile && it.extension.equals("xaml", true) }

internal fun requiredXamlProjectionTypes(sourceRoots: Iterable<File>, framework: XamlFramework, previewHost: Boolean): List<String> {
    // The header scanner owns a page only when its adjacent Kotlin class exists.
    // Resource-only libraries emit an empty schema marker and need no SDK helpers.
    val hasPages = sourceRoots.any { root -> root.isDirectory && root.walkTopDown().any { source ->
        source.isFile && source.extension.equals("xaml", true) && File(source.parentFile, source.nameWithoutExtension + ".kt").isFile
    } }
    return if (hasPages) xamlCompilerSupportTypeNames(framework, previewHost) else emptyList()
}
