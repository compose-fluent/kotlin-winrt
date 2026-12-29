@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.Directory
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinProjectExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile
import java.io.File
import org.gradle.jvm.tasks.Jar
import org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget

internal fun addGeneratedSourcesToKotlinMain(
    project: Project,
    generatedSources: org.gradle.api.provider.Provider<org.gradle.api.file.Directory>,
) {
    val kotlinExtension = project.extensions.findByType(KotlinProjectExtension::class.java) ?: return
    kotlinExtension.sourceSets.named("main").configure { sourceSet ->
        sourceSet.kotlin.srcDir(generatedSources)
    }
}

internal fun configureKotlinWinRTMultiplatformWinuiSourceSet(project: Project) {
    val kotlinExtension = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return
    val winuiMain = kotlinExtension.sourceSets.maybeCreate("winuiMain")
    val commonMain = kotlinExtension.sourceSets.maybeCreate("commonMain")
    winuiMain.dependsOnIfAbsent(commonMain)
    val winuiTest = kotlinExtension.sourceSets.maybeCreate("winuiTest")
    val commonTest = kotlinExtension.sourceSets.maybeCreate("commonTest")
    winuiTest.dependsOnIfAbsent(commonTest)
    kotlinExtension.targets.configureEach { target ->
        if (!target.isWinRTTarget()) return@configureEach
        target.compilations.named("main").configure { compilation ->
            compilation.defaultSourceSet.dependsOnIfAbsent(winuiMain)
        }
        target.compilations.matching { compilation -> compilation.name == "test" }.configureEach { compilation ->
            compilation.defaultSourceSet.dependsOnIfAbsent(winuiTest)
        }
    }
}

private fun KotlinSourceSet.dependsOnIfAbsent(sourceSet: KotlinSourceSet) {
    if (!dependsOn.contains(sourceSet)) {
        dependsOn(sourceSet)
    }
}

internal fun addGeneratedProjectionSourcesToKotlinMultiplatformWinuiMain(
    project: Project,
    generatedSources: org.gradle.api.provider.Provider<org.gradle.api.file.Directory>,
) {
    val kotlinExtension = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return
    kotlinExtension.sourceSets.matching { sourceSet -> sourceSet.name == "winuiMain" }.configureEach { sourceSet ->
        sourceSet.kotlin.srcDir(conditionalGeneratedProjectionSourceDirectory(project, generatedSources))
    }
}

internal fun conditionalGeneratedProjectionSourceDirectory(
    project: Project,
    generatedSources: org.gradle.api.provider.Provider<org.gradle.api.file.Directory>,
): org.gradle.api.provider.Provider<File> =
    project.provider {
        if (kotlinWinRTLocalGenerationRequired(project).get()) {
            generatedSources.get().asFile
        } else {
            project.layout.buildDirectory.dir("generated/kotlin-winrt-disabled").get().asFile
        }
    }

internal fun addGeneratedSourcesToKotlinMultiplatformWinuiMain(
    project: Project,
    generatedSources: org.gradle.api.provider.Provider<org.gradle.api.file.Directory>,
) {
    val kotlinExtension = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return
    kotlinExtension.sourceSets.matching { sourceSet -> sourceSet.name == "winuiMain" }.configureEach { sourceSet ->
        sourceSet.kotlin.srcDir(generatedSources)
    }
}

internal fun addGeneratedSourcesToKotlinMultiplatformWinuiMain(
    project: Project,
    generatedSourcesTask: TaskProvider<out Task>,
) {
    val kotlinExtension = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return
    kotlinExtension.sourceSets.matching { sourceSet -> sourceSet.name == "winuiMain" }.configureEach { sourceSet ->
        sourceSet.kotlin.srcDir(generatedSourcesTask)
    }
}

internal fun KotlinNativeCompile.isMingwX64CompileTask(): Boolean =
    target.equals("mingw_x64", ignoreCase = true) || target.equals("mingwX64", ignoreCase = true)

internal fun kotlinWinRTAuthoringTargetArtifactName(project: Project): Provider<String> =
    kotlinWinRTAuthoringTargetArtifactName(project, compileTaskName = null)

internal fun kotlinWinRTAuthoringTargetArtifactName(
    project: Project,
    compileTaskName: String?,
): Provider<String> =
    project.provider {
        kotlinWinRTJvmTargetJarArchiveFileName(project, compileTaskName)
            ?: kotlinWinRTJavaJarArchiveFileName(project)
            ?: "${project.name}.jar"
    }

private fun kotlinWinRTJvmTargetJarArchiveFileName(
    project: Project,
    compileTaskName: String?,
): String? =
    kotlinWinRTJvmTargetJarTaskNames(project, compileTaskName)
        .asSequence()
        .mapNotNull { taskName -> project.tasks.findByName(taskName) as? Jar }
        .firstOrNull()
        ?.archiveFileName
        ?.get()

private fun kotlinWinRTJavaJarArchiveFileName(project: Project): String? =
    (project.tasks.findByName("jar") as? Jar)?.archiveFileName?.get()

internal fun kotlinWinRTJvmTargetJarTask(
    project: Project,
    compileTaskName: String,
): TaskProvider<Jar>? =
    kotlinWinRTJvmTargetJarTaskNames(project, compileTaskName)
        .firstNotNullOfOrNull { taskName ->
            runCatching { project.tasks.named(taskName, Jar::class.java) }.getOrNull()
        }

internal fun kotlinWinRTJvmTargetJarArchiveFilePathCollection(
    project: Project,
    compileTaskName: String,
): org.gradle.api.file.FileCollection =
    project.files(
        project.provider {
            kotlinWinRTJvmTargetJarTaskNames(project, compileTaskName)
                .asSequence()
                .mapNotNull { taskName -> project.tasks.findByName(taskName) as? Jar }
                .map { task -> task.archiveFile.get().asFile }
                .firstOrNull()
                ?.let(::listOf)
                .orEmpty()
        },
    )

private fun kotlinWinRTJvmTargetJarTaskNames(
    project: Project,
    compileTaskName: String?,
): List<String> {
    val compileTargetName = compileTaskName
        ?.takeIf { taskName -> taskName.startsWith("compileKotlin") && taskName != "compileKotlin" }
        ?.removePrefix("compileKotlin")
        ?.replaceFirstChar(Char::lowercaseChar)
    if (!compileTargetName.isNullOrBlank()) {
        return listOf("${compileTargetName}Jar")
    }
    val kotlinExtension = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return emptyList()
    val jvmTargets = kotlinExtension.targets.withType(KotlinJvmTarget::class.java).map { target -> target.name }
    return if (jvmTargets.size == 1) {
        listOf("${jvmTargets.single()}Jar")
    } else {
        emptyList()
    }
}

internal fun kotlinWinRTNativeAuthoringTargetArtifactName(project: Project): Provider<String> =
    project.provider { "${kotlinNativeSharedLibraryFileStem(project.name)}.dll" }

internal fun kotlinNativeSharedLibraryFileStem(name: String): String =
    name
        .map { char -> if (char.isLetterOrDigit() || char == '_') char else '_' }
        .joinToString("")
        .trim('_')
        .ifBlank { "winrt_component" }
