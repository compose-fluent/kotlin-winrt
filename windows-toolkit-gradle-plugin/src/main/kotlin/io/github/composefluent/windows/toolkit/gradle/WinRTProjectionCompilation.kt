@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.Action
import org.gradle.api.artifacts.Configuration
import org.gradle.api.Project
import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.file.Directory
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.TaskProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.KotlinApiPlugin
import org.jetbrains.kotlin.gradle.plugin.KotlinJvmFactory
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.Executable
import org.jetbrains.kotlin.gradle.tasks.CInteropProcess
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import java.io.File
import java.nio.file.Path
import java.security.MessageDigest
import org.gradle.jvm.tasks.Jar
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget
import kotlin.io.path.isDirectory

internal fun projectionModuleName(group: String, artifactName: String): String {
    val identity = "$group:$artifactName"
    val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
    return "winrt_" + digest.take(6).joinToString("") { "%02x".format(it) }
}

/** Shared KMP source roots need the final output locations without selecting a producer task.
 * Each compiler depends explicitly on its own generator and merger. */
internal class ProjectionProducer(
    val generator: TaskProvider<GenerateWinRTProjectionsTask>,
    val merger: TaskProvider<MergeWinRTCompilerSupportTask>,
) {
    val sources = generator.flatMap { it.outputDirectory.locationOnly }
    val authoringSources = generator.flatMap { it.authoringTypeDetailsOutputDirectory.locationOnly }
    val supportSources = merger.flatMap { it.outputDirectory.locationOnly }
    val metadataIndex = generator.flatMap { it.outputDirectory.file("kotlin-winrt-authoring/metadata-index.tsv") }
    val supportManifest = merger.flatMap { it.outputDirectory.file("compiler-support.tsv") }
}

/**
 * Gives generated JVM projections their own Kotlin compilation boundary.
 *
 * The generated source tree remains visible to KMP source sets so Native and metadata
 * compilations can consume it. JVM business compilations filter that tree and use the
 * standalone task's ABI directory as a library. This keeps a method-body edit in business
 * code from re-entering the fixed projection compiler invocation.
 */
internal fun configureStandaloneWinRTJvmProjectionCompilation(
    project: Project,
    implementation: ProjectionProducer,
    reference: ProjectionProducer,
    projectionAuthoringTargetArtifactName: Provider<String>,
    projectionSupportOwnerArtifactName: Provider<String>,
    compilerPluginClasspath: org.gradle.api.file.FileCollection,
) {
    project.pluginManager.apply(KotlinApiPlugin::class.java)
    val kotlinApi = project.plugins.getPlugin(KotlinApiPlugin::class.java) as KotlinJvmFactory
    val projectionRoots = ProjectionSourceRoots(project, implementation.sources, reference.sources,
        implementation.supportSources, reference.supportSources)
    // The JVM plugin callback can run before configureWinRTLibraryModel installs the
    // project-level provider. Resolve it at task execution so the standalone compiler sees the
    // final local/dependency-owned projection decision.
    val localGenerationRequired = project.provider {
        kotlinWinRTLocalGenerationRequired(project).get()
    }
    val isMultiplatformProject = project.extensions.findByType(KotlinMultiplatformExtension::class.java) != null

    // Both producers run jvm-abi-gen. Kotlin 2.5.0 collects class information in
    // unsynchronized maps, so parallel backend workers can corrupt the ABI inventory.
    val backendThreads = project.providers.gradleProperty("kotlinWinRT.jvmBackendThreads")
        .map(String::toInt).orElse(1)

    fun configureBusinessTask(businessTask: KotlinJvmCompile) {
        if (businessTask.name.contains("Test", ignoreCase = true) ||
            isXamlSemanticTask(businessTask.name) ||
            taskNameOwnsStaticProjectionSupport(businessTask.name)
        ) {
            return
        }

        val projectionTaskName = "compileKotlinWinRTProjection${
            businessTask.name.removePrefix("compileKotlin")
        }"
        val projectionOutput = project.layout.buildDirectory.dir(
            "classes/kotlin-winrt/projection/${businessTask.name}",
        )
        val projectGroup = project.group.toString()
        fun registerProjectionCompilation(
            name: String,
            producer: ProjectionProducer,
            output: Provider<Directory>,
        ): TaskProvider<out KotlinJvmCompile> {
            val projectionCompilerOptions = kotlinApi.createCompilerJvmOptions().apply {
                apiVersion.set(businessTask.compilerOptions.apiVersion)
                languageVersion.set(businessTask.compilerOptions.languageVersion)
                optIn.set(businessTask.compilerOptions.optIn)
                progressiveMode.set(businessTask.compilerOptions.progressiveMode)
                allWarningsAsErrors.set(businessTask.compilerOptions.allWarningsAsErrors)
                extraWarnings.set(businessTask.compilerOptions.extraWarnings)
                suppressWarnings.set(businessTask.compilerOptions.suppressWarnings)
                verbose.set(businessTask.compilerOptions.verbose)
                freeCompilerArgs.set(
                    businessTask.compilerOptions.freeCompilerArgs.zip(backendThreads) { args, threads ->
                        val filtered = withoutKotlinWinRTCompilerPluginOptions(args)
                        if (threads > 1 && filtered.none { it == "-Xbackend-threads" || it.startsWith("-Xbackend-threads=") }) {
                            filtered + "-Xbackend-threads=$threads"
                        } else filtered
                    },
                )
                javaParameters.set(businessTask.compilerOptions.javaParameters)
                jvmDefault.set(businessTask.compilerOptions.jvmDefault)
                jvmTarget.set(businessTask.compilerOptions.jvmTarget)
                noJdk.set(businessTask.compilerOptions.noJdk)
                moduleName.set(
                    // The projection is owned by its published artifact, independently
                    // of the importing application's root name (KGP's default prefix).
                    projectionAuthoringTargetArtifactName.map { artifactName ->
                        projectionModuleName(projectGroup, artifactName)
                    },
                )
            }
            val projectionTask = kotlinApi.registerKotlinJvmCompileTask(
                name,
                projectionCompilerOptions,
            )
            val projectionClasspath = configureWinRTJvmProjectionClasspath(
                project = project,
                taskName = name,
                businessCompilation = project.extensions.findByType(KotlinMultiplatformExtension::class.java)
                    ?.targets?.withType(KotlinJvmTarget::class.java)
                    ?.flatMap { target -> target.compilations }
                    ?.firstOrNull { compilation -> compilation.compileKotlinTaskName == businessTask.name },
            )
            projectionTask.configure(Action<KotlinJvmCompile> { task ->
                task.group = "kotlin-winrt"
                task.description = "Compiles generated WinRT projections independently from business sources."
                listOf(producer.sources, producer.supportSources).forEach { root ->
                    val directories = localGenerationRequired.zip(root) { required, directory ->
                        if (required) listOf(directory.asFile) else emptyList()
                    }
                    task.source(project.files(directories).asFileTree.matching { tree ->
                        tree.include { element -> element.isDirectory || isGeneratedWinRTProjectionSource(element.file) }
                    })
                }
                task.destinationDirectory.set(output)
                // The compiler plugin synthesizes module-wide registration and ABI helpers.
                // A partial IR module cannot replace those outputs coherently. Compile this fixed
                // projection boundary as a whole; unchanged tasks and business code stay incremental.
                (task as org.jetbrains.kotlin.gradle.tasks.KotlinCompile).incremental = false
                task.libraries.from(projectionClasspath)
                task.pluginClasspath.from(compilerPluginClasspath)
                val reference = configureJvmProjectionReferenceArtifact(project, task)
                task.pluginOptions.add(reference.map { directory ->
                    org.jetbrains.kotlin.gradle.plugin.CompilerPluginConfig().apply {
                        addPluginArgument(KOTLIN_WINRT_COMPILER_PLUGIN_ID,
                            org.jetbrains.kotlin.gradle.plugin.FilesSubpluginOption(
                                "compilerSupportReferenceOutputDirectory", listOf(directory.asFile),
                            ))
                    }
                })
                // KGP's file options keep machine/project paths out of the scalar
                // compiler arguments. Track their content separately for relocatable
                // projection bytecode, like CsWinRT's metadata/tool inputs.
                task.inputs.property("projectionRegistrationMode",
                    project.extensions.getByType(WindowsExtension::class.java).shrink.registrationMode)
                task.inputs.file(producer.metadataIndex).withPropertyName("winrtProjectionMetadata")
                    .withPathSensitivity(org.gradle.api.tasks.PathSensitivity.RELATIVE)
                task.inputs.files(producer.supportSources)
                    .withPropertyName("winrtProjectionSupport")
                    .withPathSensitivity(org.gradle.api.tasks.PathSensitivity.RELATIVE)
                addWinRTCompilerPluginOptions(
                    project = project,
                    freeCompilerArgs = task.compilerOptions.freeCompilerArgs,
                    pluginOptions = task.pluginOptions,
                    taskName = task.name,
                    metadataIndex = producer.metadataIndex,
                    outputs = compilerAuthoringOutputs(
                        outputDirectory = project.layout.dir(project.provider {
                            task.destinationDirectory.get().asFile
                        }),
                        projectName = project.name,
                    ),
                    authoringAssemblyName = project.provider { project.name },
                    authoringTargetArtifactName = projectionAuthoringTargetArtifactName,
                    projectionSupportOwnerArtifactName = projectionSupportOwnerArtifactName,
                    compilerSupportManifest = producer.supportManifest,
                )
                task.multiPlatformEnabled.set(false)
                task.dependsOn(producer.generator, producer.merger)
                // Empty sources let Gradle clean previous compiler outputs (NO-SOURCE).
                // onlyIf would preserve classes from a formerly owned SDK projection.
            })

            return projectionTask
        }
        val projectionTask = registerProjectionCompilation(projectionTaskName, implementation, projectionOutput)
        val referenceTaskName = "${projectionTaskName}Reference"
        val referenceTask = registerProjectionCompilation(
            referenceTaskName, reference,
            project.layout.buildDirectory.dir("classes/kotlin-winrt/reference-compiler/${businessTask.name}"),
        )
        project.tasks.register("verify${projectionTaskName.removePrefix("compile")}ReferenceAbi", VerifyWinRTReferenceAbiTask::class.java) { task ->
            task.group = "verification"
            task.description = "Checks independently compiled WinRT reference declarations against the implementation ABI."
            task.onlyIf("the project generates local WinRT projections") { localGenerationRequired.get() }
            task.implementationAbi.set(jvmProjectionReferenceArtifact(project, projectionTaskName))
            task.referenceAbi.set(jvmProjectionReferenceArtifact(project, referenceTaskName))
            task.reportFile.set(project.layout.buildDirectory.file("reports/kotlin-winrt/$projectionTaskName-abi.txt"))
            task.dependsOn(projectionTask, referenceTask)
        }

        businessTask.exclude { it.file in projectionRoots && isGeneratedWinRTProjectionSource(it.file) }
        // The prebuilt convention supplies a single post-processed directory for packaging.
        // Compiler and reference consumers continue using the original task outputs.
        val packagedClasses = project.extensions.findByName("${projectionTaskName}PackagedClasses")
            as? org.gradle.api.file.DirectoryProperty
        val projectionClasses = winRTJvmProjectionOutputFiles(
            packagedClasses ?: projectionTask.flatMap { it.destinationDirectory }, localGenerationRequired,
        )
        // Local projection compilation already emits the ABI. Keep the independent producer
        // for SDK overlays and IDE sync, where implementation generation can be absent.
        val abiProducer = if (compileUsesSdkOverlaySources(project, businessTask.name) || projectionIdeImport(project).get()) {
            referenceTask
        } else {
            projectionTask
        }
        val projectionReference = project.files(winRTJvmProjectionOutputFiles(
            jvmProjectionReferenceArtifact(project, abiProducer.name), localGenerationRequired,
        )).builtBy(abiProducer)
        businessTask.libraries.from(projectionReference)
        businessTask.friendPaths.from(projectionReference)

        val jarTaskNames = if (!isMultiplatformProject && businessTask.name == "compileKotlin") {
            listOf("jar")
        } else {
            // KGP publishes the target's main compilation. An auxiliary application
            // compilation must not replace that API artifact or register its tasks
            // again through the single-JVM-target fallback used for host lookup.
            project.extensions.findByType(KotlinMultiplatformExtension::class.java)
                ?.targets?.withType(KotlinJvmTarget::class.java)
                ?.filter { target -> target.compilations.findByName("main")?.compileKotlinTaskName == businessTask.name }
                ?.map { target -> "${target.name}Jar" }.orEmpty()
        }
        val businessReference = configureJvmIncrementalReferenceArtifact(project, businessTask)
        businessTask.pluginOptions.add(businessReference.map { directory ->
            org.jetbrains.kotlin.gradle.plugin.CompilerPluginConfig().apply {
                addPluginArgument(KOTLIN_WINRT_COMPILER_PLUGIN_ID,
                    org.jetbrains.kotlin.gradle.plugin.FilesSubpluginOption(
                        "compilerSupportReferenceOutputDirectory", listOf(directory.asFile),
                    ))
            }
        })
        configureJvmProjectionReferencePublication(project, businessTask, businessReference, projectionReference, jarTaskNames)
        project.tasks.withType(Jar::class.java)
            .matching { jar -> jar.name in jarTaskNames }
            .configureEach { jar ->
                // Authoring metadata and compiler indexes belong to the business compilation;
                // the projection compilation contributes only its fixed class files to the
                // published JVM artifact. Keeping these resource families out avoids duplicate
                // paths while preserving the static projection bytecode.
                jar.from(projectionClasses) { spec ->
                    spec.include("**/*.class")
                    spec.include("META-INF/winrt_*.kotlin_module")
                }
                jar.dependsOn(projectionTask)
            }

        if (!isMultiplatformProject) {
            project.tasks.withType(Jar::class.java)
                .matching { jar -> jar.name.endsWith("SourcesJar") || jar.name == "sourcesJar" }
                .configureEach { jar ->
                    jar.from(implementation.sources, implementation.supportSources)
                    jar.dependsOn(implementation.generator, implementation.merger)
                }
        }
    }
    // Kotlin target tasks are created while the Kotlin plugin configures its model. Registering a
    // task from a task collection callback is rejected by Gradle's mutation guard, so take a
    // stable snapshot after the model has been evaluated and then add the standalone tasks.
    project.afterEvaluate {
        val nonJvmTargetTasks = nonJvmTargetCompileTaskNames(project)
        val businessTasks = project.tasks.withType(KotlinJvmCompile::class.java)
            .toList()
            .filterNot { task ->
                task.name.contains("Test", ignoreCase = true) ||
                    taskNameOwnsStaticProjectionSupport(task.name) ||
                    task.name in nonJvmTargetTasks
            }
        businessTasks.forEach(::configureBusinessTask)

        // Test compilations do not inherit the custom `libraries` added to their corresponding
        // main compilation. Attach the fixed projection classes explicitly so tests can resolve
        // generated WinRT types without putting the generated sources back into the test compile.
        project.tasks.withType(KotlinJvmCompile::class.java)
            .filter { task -> task.isKotlinJvmTestCompileTask() }
            .forEach { testTask ->
                val projectionTaskName = testTask.kotlinWinRTProjectionTaskName()
                if (project.tasks.findByName(projectionTaskName) !is KotlinJvmCompile) {
                    return@forEach
                }
                val projectionTask = project.tasks.named(projectionTaskName, KotlinJvmCompile::class.java)
                val projectionClasses = winRTJvmProjectionOutputFiles(
                    projectionTask.flatMap { it.destinationDirectory }, localGenerationRequired,
                )
                testTask.libraries.from(projectionClasses)
                testTask.friendPaths.from(projectionClasses)
                testTask.dependsOn(projectionTask)
            }
        project.tasks.withType(Test::class.java)
            .forEach { testTask ->
                val projectionTaskName = testTask.kotlinWinRTProjectionTaskName()
                if (project.tasks.findByName(projectionTaskName) !is KotlinJvmCompile) {
                    return@forEach
                }
                val projectionTask = project.tasks.named(projectionTaskName, KotlinJvmCompile::class.java)
                testTask.setClasspath(
                    testTask.classpath.plus(
                        project.files(winRTJvmProjectionOutputFiles(
                            projectionTask.flatMap { it.destinationDirectory }, localGenerationRequired,
                        )),
                    ),
                )
                testTask.dependsOn(projectionTask)
            }
    }
}

/**
 * Resolves only the libraries that are part of the WinRT projection contract.
 *
 * The Kotlin compilation classpath is intentionally not used here: it contains arbitrary
 * business dependencies and often carries their producer tasks into the fixed projection
 * compiler. Project dependencies and external modules which publish the WinRT identity contract
 * remain available so imported projection types can be referenced without coupling this task to
 * ordinary libraries.
 */
private fun configureWinRTJvmProjectionClasspath(
    project: Project,
    taskName: String,
    businessCompilation: KotlinCompilation<*>?,
): org.gradle.api.artifacts.Configuration {
    val suffix = taskName.removePrefix("compileKotlinWinRTProjection")
    val configuration = project.configurations.maybeCreate(
        "kotlinWinRTProjection${suffix}CompileClasspath",
    ).apply {
        isCanBeConsumed = false
        isCanBeResolved = true
        attributes.attribute(
            org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.attribute,
            org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.jvm,
        )
        attributes.attribute(
            Usage.USAGE_ATTRIBUTE,
            project.objects.named(Usage::class.java, Usage.JAVA_API),
        )
        attributes.attribute(
            Category.CATEGORY_ATTRIBUTE,
            project.objects.named(Category::class.java, Category.LIBRARY),
        )
        attributes.attribute(
            LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE,
            project.objects.named(LibraryElements::class.java, LibraryElements.JAR),
        )
        attributes.attribute(
            Bundling.BUNDLING_ATTRIBUTE,
            project.objects.named(Bundling::class.java, Bundling.EXTERNAL),
        )
    }
    configuration.dependencies.add(
        project.dependencies.create("org.jetbrains.kotlin:kotlin-stdlib:${project.getKotlinPluginVersion()}"),
    )
    configuration.dependencies.add(
        project.dependencies.create(kotlinWinRTRuntimeClasspathDependency(project)),
    )
    configuration.dependencies.add(project.dependencies.create(kotlinWinRTContractsClasspathDependency(project)))
    configuration.dependencies.add(
        project.dependencies.create(kotlinWinRTAuthoringRuntimeClasspathDependency(project)),
    )

    val observed = linkedSetOf<String>()
    fun addWinRTProjectDependency(dependency: ProjectDependency) {
        if (!project.dependsOnWindowsToolkitProject(dependency)) return
        if (!observed.add("project:${dependency.path}")) return
        configuration.dependencies.add(dependency.copy())
    }
    val collectDependencies = {
        project.configurations
            .filter { it.name.isWinRTIdentityDependencySourceConfiguration() }
            .forEach { source ->
                source.dependencies.forEach { dependency ->
                    if (dependency is ProjectDependency) {
                        addWinRTProjectDependency(dependency)
                    }
                }
            }
        winRTProjectionExternalLibraryDependencies(project, businessCompilation).forEach { dependency ->
            configuration.dependencies.add(dependency.copy())
        }
    }
    // KGP finalizes source-set dependency declarations after afterEvaluate callbacks.
    configuration.withDependencies { collectDependencies() }
    return configuration
}

/**
 * Declared external modules of [compilation] which publish the WinRT identity contract.
 *
 * The generator leaves the types owned by such a module to that module, so generated sources
 * reference its projection instead of declaring the types again. The standalone projection
 * compilation therefore needs the module, exactly like a project dependency which applies this
 * plugin. Only the configurations of [compilation] are inspected: a library declared for another
 * target may publish no variant for this one.
 */
private fun winRTProjectionExternalLibraryDependencies(
    project: Project,
    compilation: KotlinCompilation<*>?,
): List<ExternalModuleDependency> {
    val declared = resourceDependencyConfigurationGraph(project, compilation)
        .filter { configuration -> configuration.name.isWinRTIdentityDependencySourceConfiguration() }
        .flatMap { configuration -> configuration.dependencies.toList() }
        .filterIsInstance<ExternalModuleDependency>()
        .filterNot { dependency -> dependency.isKotlinWinRTRuntimeOrAuthoringModule() }
    if (declared.isEmpty()) return emptyList()
    val identityDependencies = project.configurations
        .findByName(KOTLIN_WINRT_LIBRARY_DEPENDENCY_IDENTITY_CONFIGURATION) ?: return emptyList()
    val identityModules = kotlinWinRTIdentityModuleCoordinates(project, identityDependencies)
    val seen = linkedSetOf<String>()
    return declared.filter { dependency ->
        kotlinWinRTIdentityExternalModuleNames(dependency.name)
            .any { moduleName -> "${dependency.group}:$moduleName" in identityModules } &&
            seen.add(listOf(dependency.group, dependency.name, dependency.version).joinToString(":"))
    }
}

/** Resolve only the configured directories on first use. File membership remains live across generation. */
internal class ProjectionSourceRoots(project: Project, vararg directories: Provider<Directory>) {
    private val roots = project.objects.listProperty(Path::class.java).apply {
        set(project.provider { directories.map { it.get().asFile.toPath().toAbsolutePath().normalize() } })
        finalizeValueOnRead()
    }

    operator fun contains(file: File): Boolean {
        val path = file.toPath().toAbsolutePath().normalize()
        return roots.get().any(path::startsWith)
    }
}

/** Native registration and declarations belong to one KLIB, as projection assemblies do in CsWinRT. */
@OptIn(org.jetbrains.kotlin.gradle.InternalKotlinGradlePluginApi::class)
internal fun configureStandaloneWinRTNativeProjectionCompilation(
    project: Project,
    implementation: ProjectionProducer,
    reference: ProjectionProducer,
    nativeAuthoring: ProjectionProducer,
) {
    val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
    val localGenerationRequired = project.provider { kotlinWinRTLocalGenerationRequired(project).get() }
    val ideImport = projectionIdeImport(project)
    val nativeBusinessOverlays = project.tasks.register("generateWinRTNativeBusinessOverlays", GenerateWinRTSdkOverlaysTask::class.java) {
        it.group = "kotlin-winrt"
        it.description = "Generates Native business overlays from the public projection recipe."
        it.bindReference(reference.generator.flatMap { generator -> generator.outputDirectory })
        it.outputDirectory.set(project.layout.buildDirectory.dir("$NATIVE_BUSINESS_PROJECTION_ROOT/overlays"))
    }
    kotlin.targets.withType(KotlinNativeTarget::class.java).all { target ->
        if (!target.isMingwX64Target()) return@all
        val sharedProjectionSources = kotlin.sourceSets.maybeCreate("winRTProjectionMain").apply {
            // During IDE import winuiMain owns the reference declarations. Assigning
            // the same roots to isolated compilations lets the IDE move SDK symbols
            // into a module the shared business source set cannot depend on.
            this.kotlin.setSrcDirs(if (ideImport.get()) emptyList<Any>()
                else listOf(implementation.sources, implementation.supportSources))
            this.kotlin.include { element -> element.isDirectory || isGeneratedWinRTProjectionSource(element.file) }
        }
        // Register while KGP's model is open. No association with main: that would import
        // business sources/dependencies and reverse the artifact dependency direction.
        val projection = target.compilations.create("winRTProjection")
        val projectionReference = target.compilations.create("winRTProjectionReference")
        val sharedReferenceSources = kotlin.sourceSets.maybeCreate("winRTProjectionReferenceMain").apply {
            this.kotlin.setSrcDirs(if (ideImport.get()) emptyList<Any>() else listOf(
                reference.sources, reference.supportSources,
            ))
            this.kotlin.include { element -> element.isDirectory || isGeneratedWinRTProjectionSource(element.file) }
        }
        projectionReference.defaultSourceSet.kotlin.setSrcDirs(emptyList<String>())
        projectionReference.defaultSourceSet.dependsOn(sharedReferenceSources)
        projectionReference.compileTaskProvider.configure { task ->
            task.useProjectionSourceRoots(reference.sources, reference.supportSources)
            task.legacyUnpackedKlib?.set(false)
            task.dependsOn(reference.generator, reference.merger)
            task.onlyIf { localGenerationRequired.get() }
        }
        projection.defaultSourceSet.kotlin.setSrcDirs(emptyList<String>())
        projection.defaultSourceSet.dependsOn(sharedProjectionSources)
        projection.defaultSourceSet.dependencies {
            this.implementation(kotlinWinRTNativeLibraryDependency(project, ":winrt-runtime", "winrt-runtime"))
            this.implementation(kotlinWinRTNativeLibraryDependency(project, ":winrt-authoring", "winrt-authoring"))
        }
        projection.compileTaskProvider.configure { task ->
            task.useProjectionSourceRoots(implementation.sources, implementation.supportSources)
            task.inputs.property("projectionIdeImport", ideImport)
            task.doFirst {
                check(!ideImport.get()) { "WinRT implementation compilation cannot run in IDE import mode; run the build without idea.sync.active." }
            }
            // Keep the existing 2.4 compile output path. Published headers are packed separately.
            task.legacyUnpackedKlib?.set(false)
            // Empty projection inputs legitimately produce no registrar. A file
            // tree tracks its appearance/removal without requiring a missing file.
            task.inputs.files(implementation.supportSources.map { directory ->
                directory.asFileTree.matching { it.include("projection-registrar.tsv") }
            })
                .withPropertyName("winRTProjectionRegistrar")
                .withPathSensitivity(org.gradle.api.tasks.PathSensitivity.RELATIVE)
            task.dependsOn(implementation.generator)
            task.onlyIf { localGenerationRequired.get() }
        }
        project.afterEvaluate {
            // A reference KLIB and its implementation must have the same unique module name.
            // Capture the compiler INPUT, not a task-backed output provider: reference production
            // must never acquire an implicit dependency on the implementation compiler.
            val projectionModuleName = projectionModuleName(
                project.group.toString(), kotlinWinRTAuthoringTargetArtifactName(project).get(),
            )
            projection.compileTaskProvider.configure { it.compilerOptions.moduleName.set(projectionModuleName) }
            projectionReference.compileTaskProvider.configure { it.compilerOptions.moduleName.set(projectionModuleName) }
            project.configurations.getByName(projectionReference.compileDependencyConfigurationName)
                .extendsFrom(project.configurations.getByName(projection.compileDependencyConfigurationName))
            val compilerHome = project.kotlinNativeHome()
            project.tasks.register("verifyWinRTProjectionReferenceAbi${target.name.replaceFirstChar(Char::uppercase)}",
                VerifyWinRTNativeReferenceAbiTask::class.java) { task ->
                task.group = "verification"
                task.onlyIf("the project generates local WinRT projections") { localGenerationRequired.get() }
                task.dependsOn(projection.compileTaskProvider, projectionReference.compileTaskProvider)
                task.implementationKlib.set(project.layout.file(projection.compileTaskProvider.flatMap { it.outputFile }))
                task.referenceKlib.set(project.layout.file(projectionReference.compileTaskProvider.flatMap { it.outputFile }))
                task.compilerClasspath.from(compilerHome.map { File(it, "konan/lib/kotlin-native-compiler-embeddable.jar") })
                task.javaLauncher.set(project.extensions.getByType(org.gradle.jvm.toolchain.JavaToolchainService::class.java)
                    .launcherFor { it.languageVersion.set(org.gradle.jvm.toolchain.JavaLanguageVersion.of(25)) })
                task.reportDirectory.set(project.layout.buildDirectory.dir("reports/kotlin-winrt/${target.name}-reference-abi"))
            }
            // Every compiler consumes dependency contracts, including projection producers.
            // Otherwise a layered SDK reference pulls the lower SDK's implementation build.
            // Only nativeDemandConfiguration selects recipes for implementation generation.
            val syncing = ideImport.get()
            if (!syncing) target.compilations.forEach { compilation ->
                project.configurations.getByName(compilation.compileDependencyConfigurationName)
                    .attributes.attribute(WINRT_NATIVE_PROJECTION_ARTIFACT, "reference")
            }
            // KGP maps project dependencies through its standard target variants.
            // Selecting our build-only header variant during sync loses that mapping
            // and drops the dependency project's source modules from IDE resolution.
            val hasProjection = kotlinWinRTLocalGenerationRequired(project).get() && implementation.generator.get().emitProjectionSources.get()
            val prebuilt = project.plugins.hasPlugin("winrt.prebuilt-projection")
            val businessCompilations = target.compilations.filter { it != projection && it != projectionReference }
            // IDE fragments retain reference declarations. Build-only input replacement
            // must not hide those declarations from KGP's imported compilation model.
            if (!prebuilt && !syncing) {
                val replacedRoots = ProjectionSourceRoots(project, implementation.sources, implementation.supportSources,
                    reference.sources, reference.supportSources, implementation.authoringSources, reference.authoringSources)
                businessCompilations.forEach { business ->
                    business.compileTaskProvider.configure { task ->
                        val fragmentAdditions = linkedMapOf<String, org.gradle.api.file.ConfigurableFileCollection>()
                        // KGP also snapshots empty common fragments exposing the JVM
                        // output directories. Excluding their files does not remove those
                        // directory inputs. Order the producers if a mixed/publication
                        // graph requests them, without adding a Native dependency on them.
                        task.mustRunAfter(implementation.generator, implementation.merger)
                        task.exclude { it.file in replacedRoots }
                        // commonSources is also an input independently of K2 fragments.
                        // Do not invalidate Native when JVM regenerates SDK implementation files.
                        val originalCommonSources = project.files(task.commonSources.from.toList())
                        task.commonSources.setFrom(originalCommonSources.filter { it !in replacedRoots })
                        // Keep target-only TypeDetails in their original source-set slice.
                        business.allKotlinSourceSets.map { it.name }.forEach { sourceSetName ->
                            val details = nativeAuthoring.generator.flatMap {
                                it.authoringTypeDetailsOutputDirectory.dir("sourceSets/$sourceSetName")
                            }
                            task.source(details)
                            fragmentAdditions.getOrPut(sourceSetName) { project.files() }.from(details)
                            if (sourceSetName != business.defaultSourceSet.name) task.commonSources.from(details)
                        }
                        if (business.allKotlinSourceSets.any { it.name == "winuiMain" }) {
                            val authoringSupport = nativeAuthoring.generator.flatMap { it.outputDirectory.dir("authoring-support") }
                            val support = nativeAuthoring.merger.flatMap { it.outputDirectory }
                            task.source(authoringSupport, support)
                            // These files used to belong to winuiMain. Preserve common
                            // source semantics for OptionalExpectation JVM annotations.
                            task.commonSources.from(authoringSupport, support)
                            fragmentAdditions.getOrPut("winuiMain") { project.files() }.from(authoringSupport, support)
                            if (hasProjection) {
                                val overlays = nativeBusinessOverlays.flatMap { it.outputDirectory }
                                task.source(overlays)
                                task.commonSources.from(overlays)
                                fragmentAdditions.getValue("winuiMain").from(overlays)
                            }
                        }
                        // K2 uses fragment ownership rather than just -Xcommon-sources.
                        // Copy each task's fragment, preserving its refines/dependency graph.
                        task.multiplatformStructure.fragments.set(task.multiplatformStructure.fragments.get().map { fragment ->
                            fragment.copy(sources = project.files(fragment.sources.filter { it !in replacedRoots },
                                fragmentAdditions[fragment.fragmentName]))
                        })
                    }
                }
            }
            if (hasProjection && prebuilt) {
                val overlays = project.tasks.named("generateWinRTSdkBusinessOverlays", GenerateWinRTSdkOverlaysTask::class.java)
                val replacedRoots = ProjectionSourceRoots(project, implementation.sources, implementation.supportSources,
                    reference.sources, reference.supportSources)
                businessCompilations.forEach { compilation ->
                    compilation.compileTaskProvider.configure { task ->
                        task.exclude { it.file in replacedRoots }
                        task.source(overlays.flatMap { it.outputDirectory })
                    }
                }
            }
            target.binaries.configureEach { binary ->
                val implementations = nativeDemandConfiguration(project, binary.compilation)
                val mainOutput = binary.compilation.output.classesDirs
                // Test/custom compilations retain associated business code at the final link.
                // Reference projections remain compiler contracts, never implementation inputs.
                val localBusinessCompilations =
                    (binary.compilation.allAssociatedCompilations + binary.compilation)
                        .filter { it != projection && it != projectionReference }
                val localBusinessOutputs = project.files(localBusinessCompilations.map { it.output.classesDirs })
                val localReference = projectionReference.compileTaskProvider.flatMap { it.outputFile }
                fun configureDemandInputs(task: WinRTNativeDemandTask) {
                    task.onlyIf { mainOutput.files.any(File::exists) }
                    task.demandArtifacts.from(implementations.filter {
                        it.extension == "winrt-recipe" || it.name.endsWith(".winrt-uses")
                    })
                    if (hasProjection) task.demandArtifacts.from(project.tasks.named("${target.name}WinRTNativeRecipe", PackWinRTNativeRecipeTask::class.java).flatMap { it.outputFile })
                    task.finalExecutable.set(binary is Executable)
                    task.dependencyEvidence.set(implementations.incoming.artifacts.resolvedArtifacts.map(::nativeDependencyEvidence))
                    localBusinessCompilations.forEach { compilation ->
                        // Projection-only modules can have tests but no main business KLIB.
                        // Match PackWinRTNativeUsesTask and still require a manifest for
                        // every compilation that produced output.
                        val outputs = compilation.output.classesDirs
                        task.localUses.from(nativeProjectionUses(project, compilation.compileTaskProvider)
                            .filter { outputs.files.any(File::exists) })
                        task.localEvidence.from(nativeProjectionEvidence(project, compilation.compileTaskProvider)
                            .filter { outputs.files.any(File::exists) })
                    }
                }
                project.tasks.register("explain${binary.name.replaceFirstChar(Char::uppercaseChar)}WinRTDemand",
                    ExplainWinRTNativeDemandTask::class.java) { task ->
                    configureDemandInputs(task)
                    task.group = "help"
                    task.description = "Explains retained WinRT types and dependencies for ${binary.name}."
                    localBusinessCompilations.forEach { compilation ->
                        task.typeNameTraces.from(nativeProjectionDiagnostic(project, compilation.compileTaskProvider,
                            io.github.composefluent.winrt.compiler.NativeProjectionEvidence.INDEX_TRACE_FILE))
                    }
                    task.outputDirectory.set(project.layout.buildDirectory.dir("kotlin-winrt/native-demand-reports/${binary.name}"))
                }
                val demand = project.tasks.register("${binary.name}WinRTDemandImplementation", BuildWinRTNativeDemandTask::class.java) { task ->
                    configureDemandInputs(task)
                    val reuse = project.gradle.sharedServices.registerIfAbsent(
                        // Sibling projects can load the toolkit in distinct plugin classloaders (for
                        // example, an app with KSP and its background-task library). A build-wide
                        // service instance cannot cross that type boundary. Share within the project;
                        // the locked persistent cache below still allows cross-project reuse.
                        "kotlinWinRTNativeProjectionCompilation:${project.path}", NativeProjectionCompilationService::class.java) { spec ->
                        spec.parameters.projectIdentity.set(project.rootProject.projectDir.canonicalPath)
                        spec.parameters.cacheDirectory.set(sharedWinRTCacheDirectory(project, "native-projection-compilations-v1").toFile())
                    }
                    task.compilationReuse.set(reuse)
                    task.usesService(reuse)
                    task.referenceLibraries.from(binary.compilation.compileDependencyFiles)
                    if (hasProjection) task.referenceLibraries.from(project.files(localReference).builtBy(projectionReference.compileTaskProvider))
                    task.compilerClasspath.from(compilerHome.map { File(it, "konan/lib/kotlin-native-compiler-embeddable.jar") },
                        compilerHome.map { File(it, "konan/lib/trove4j.jar") })
                    // Native loads these builtins implicitly, outside explicit -library arguments.
                    task.compilerDistributionFiles.from(compilerHome.map { File(it, "klib/common") },
                        compilerHome.map { File(it, "klib/platform/mingw_x64") },
                        compilerHome.map { File(it, "konan/konan.properties") })
                    task.pluginClasspath.from(kotlinWinRTCompilerPluginClasspath(project, native = true))
                    task.javaLauncher.set(project.extensions.getByType(org.gradle.jvm.toolchain.JavaToolchainService::class.java)
                        .launcherFor { it.languageVersion.set(org.gradle.jvm.toolchain.JavaLanguageVersion.of(25)) })
                    task.compilerJvmArgs.set(project.providers.gradleProperty("kotlin.native.jvmArgs")
                        .map { it.split(Regex("\\s+")) }.orElse(listOf("-Xmx8192M", "-XX:+UseG1GC")))
                    task.outputDirectory.set(project.layout.buildDirectory.dir("kotlin-winrt/native-demand/${binary.name}"))
                }
                binary.linkTaskProvider.configure { task ->
                    task.libraries.setFrom(implementations.filter {
                        it != localReference.get() && it.exists() && (it.isDirectory || it.extension == "klib")
                    }, localBusinessOutputs, compilerHome.map { File(it, "klib/common/stdlib") },
                        demand.map { it.outputDirectory.get().asFileTree.matching { pattern -> pattern.include("*.klib") } })
                    task.dependsOn(demand)
                }
            }
            if (!hasProjection) {
                // Metadata-only models/resources still publish demand inputs without a projection KLIB.
                configureNativeDemandVariant(project, target, projectionReference, false)
                return@afterEvaluate
            }
            project.configurations.getByName(projection.defaultSourceSet.implementationConfigurationName)
                .withDependencies { dependencies ->
                    val seen = linkedSetOf<String>()
                    project.configurations.filter { it.name.isWinRTIdentityDependencySourceConfiguration() }
                        .flatMap { it.dependencies.toList() }
                        .filterIsInstance<ProjectDependency>()
                        .filter { dependency ->
                            project.dependsOnWindowsToolkitProject(dependency) && seen.add(dependency.path)
                        }.forEach { dependency -> dependencies.add(dependency.copy()) }
                    winRTProjectionExternalLibraryDependencies(project, target.compilations.getByName("main"))
                        .forEach { dependency -> dependencies.add(dependency.copy()) }
                }
            val referenceArtifact = projectionReference.compileTaskProvider.flatMap { it.outputFile }
            val compiledReference = project.files(referenceArtifact).builtBy(projectionReference.compileTaskProvider)
            // The local compiler sees the reference without asking IDE import to produce it.
            // Published variants provide the separate transitive dependency edge.
            val projectionLibraryReference = project.files(project.provider { referenceArtifact.get() })
            // The direct file reference above is intentionally not builtBy-linked: adding that
            // edge to a source-set dependency makes IDE metadata import compile the projection.
            // Metadata transforms still inspect the file during a regular build, so establish an
            // ordering edge without pulling the producer into sync-only task graphs.
            // The metadata transforms of the other projects inspect the KLIB as well, once it
            // reaches them through the published variant below; they need not apply this plugin.
            project.rootProject.allprojects { other ->
                other.tasks.matching { task -> isKotlinMetadataTransformTask(task.name) }.configureEach { task ->
                    task.mustRunAfter(projection.compileTaskProvider, projectionReference.compileTaskProvider)
                }
            }
            // cinterop passes the same business dependency files to its own compiler, so
            // Gradle rejects the undeclared read of the projection KLIB without this ordering.
            project.tasks.withType(CInteropProcess::class.java).configureEach { task ->
                if (task.konanTarget == target.konanTarget) {
                    task.mustRunAfter(projection.compileTaskProvider, projectionReference.compileTaskProvider)
                }
            }
            // Import uses declarations in winuiMain. Keep build-only friendship and
            // reference artifacts out of the IDE's test/friend module graph.
            if (!syncing) businessCompilations.forEach { business ->
                // Business overlays retain access to internal helpers from their own projection
                // module. Friendship is one-way; the projection never sees business declarations.
                business.associateWith(projectionReference)
                // The reference is private to this compiler invocation. Putting it on a
                // source-set dependency exports it beside the implementation to Native users.
                project.dependencies.add(business.compileDependencyConfigurationName, projectionLibraryReference)
                business.compileTaskProvider.configure { task ->
                    // Keep the producer edge on the build classpath only. A source-set file
                    // dependency with builtBy makes IDE import compile during sync; the
                    // associated compilation already exposes projection sources to the IDE.
                    task.libraries.from(compiledReference)
                }
            }
            // Publish the official ABI header, like CsWinRT reference assemblies.
            // The local reference compiler output remains private to overlay compilation.
            project.configurations.getByName(target.apiElementsConfigurationName).outgoing.artifact(
                nativeProjectionReferenceArtifact(project, projectionReference)) {
                it.classifier = "winrt-projection-reference"
                it.extension = "klib"
                it.type = "klib"
                it.builtBy(projectionReference.compileTaskProvider)
            }
            configureNativeProjectionReferenceVariants(project, target, projectionReference)
            configureNativeDemandVariant(project, target, projectionReference, true)
        }
    }
}
