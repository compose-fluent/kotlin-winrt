package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.mpp.Executable
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType
import org.jetbrains.kotlin.gradle.plugin.mpp.TestExecutable

internal const val WINRT_RELEASE_INLINE_OPTION = "preCodegenInlineThreshold"

internal const val NATIVE_WINDOWS_TLS_PROPERTY = "kotlinWinRT.mingw.nativeTls"

// Kotlin/Native's mingw_x64 code-generation defaults retain -femulated-tls for
// KT-27654 (UWP). Desktop executables can use the Windows TLS implementation.
// Preserve the other flags from the supported compiler's konan.properties.
internal const val NATIVE_WINDOWS_TLS_ARGUMENT =
    "-Xoverride-konan-properties=clangFlags.mingw_x64=" +
        "-cc1 -emit-obj -disable-llvm-passes -x ir -ffunction-sections -fdata-sections"

/** Final-binary platform adaptation; it does not change projection or GC contracts. */
internal fun configureMingwDesktopLinkOptions(project: Project, windows: WindowsExtension) {
    val enabled = project.providers.gradleProperty(NATIVE_WINDOWS_TLS_PROPERTY)
        .map(String::toBooleanStrict).orElse(true)
    project.pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
        // Application declarations must be complete before deciding which executables
        // require UWP's compatibility path. Store plain arguments in the link task so
        // its configuration-cache state does not capture the application model.
        project.afterEvaluate {
            val windowsTls = enabled.get()
            val property = "kotlin.native.binary.$WINRT_RELEASE_INLINE_OPTION"
            // Read this individual Gradle input so a configuration-cache hit respects -P changes.
            val useReleaseInlining = project.providers.gradleProperty(property).orNull == null &&
                !project.extensions.extraProperties.has(property)
            if (!windowsTls && !useReleaseInlining) return@afterEvaluate
            val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
            kotlin.targets.withType(KotlinNativeTarget::class.java).configureEach { target ->
                if (!target.isMingwX64Target()) return@configureEach
                target.binaries.configureEach binary@ { binary ->
                    val desktop = when (binary) {
                        is TestExecutable -> true // KGP tests run in a desktop process.
                        is Executable -> {
                            val id = mingwWinAppVariant(target, binary).id
                            val owners = windows.application.variants.filter {
                                it.variantName.orNull?.equals(id, ignoreCase = true) == true
                            }
                            if (owners.isEmpty()) {
                                windows.application.applicationModel.get() != WindowsApplicationModel.UWP
                            } else {
                                owners.none { it.applicationModel.get() == WindowsApplicationModel.UWP }
                            }
                        }
                        // A library does not know whether its eventual host is UWP.
                        else -> false
                    }
                    if (!desktop) return@binary
                    binary.linkTaskProvider.configure { link ->
                        if (windowsTls) link.toolOptions.freeCompilerArgs.add(NATIVE_WINDOWS_TLS_ARGUMENT)
                        // Kotlin 2.4 can inline small projection helpers before inserting GC frames.
                        // Only a final optimized desktop application has the measured link profile.
                        if (useReleaseInlining && binary is Executable && binary.buildType == NativeBuildType.RELEASE &&
                            binary.optimized && WINRT_RELEASE_INLINE_OPTION !in binary.binaryOptions &&
                            link.toolOptions.freeCompilerArgs.get().none {
                                it.startsWith("-Xbinary=$WINRT_RELEASE_INLINE_OPTION=") || it.startsWith("$WINRT_RELEASE_INLINE_OPTION=")
                            }
                        ) {
                            binary.binaryOption(WINRT_RELEASE_INLINE_OPTION, "20")
                        }
                    }
                }
            }
        }
    }
}
