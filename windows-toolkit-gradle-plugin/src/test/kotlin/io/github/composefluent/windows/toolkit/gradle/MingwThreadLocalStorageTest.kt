package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.internal.project.ProjectInternal
import org.gradle.testfixtures.ProjectBuilder
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MingwThreadLocalStorageTest {
    // This is a Kotlin/Native platform adaptation. CsWinRT's projection/ownership
    // contracts are unchanged; the compiler's KT-27654 UWP workaround is preserved.
    @Test
    fun desktop_links_use_windows_tls_without_changing_klibs_jvm_or_reusable_libraries() {
        val (project, kotlin, target) = fixture()
        target.binaries.sharedLib()
        target.binaries.getExecutable("RELEASE").freeCompilerArgs += "-Xbinary=latin1Strings=true"
        project.evaluate()

        assertTrue(target.binaries.getExecutable("RELEASE").linkTaskProvider.get()
            .toolOptions.freeCompilerArgs.get().contains(NATIVE_WINDOWS_TLS_ARGUMENT))
        assertTrue(target.binaries.getExecutable("RELEASE").freeCompilerArgs.contains("-Xbinary=latin1Strings=true"))
        assertTrue(target.binaries.getTest("DEBUG").linkTaskProvider.get()
            .toolOptions.freeCompilerArgs.get().contains(NATIVE_WINDOWS_TLS_ARGUMENT))
        assertFalse(target.binaries.getSharedLib("DEBUG").linkTaskProvider.get()
            .toolOptions.freeCompilerArgs.get().contains(NATIVE_WINDOWS_TLS_ARGUMENT))
        assertFalse(target.compilations.getByName("main").compileTaskProvider.get()
            .compilerOptions.freeCompilerArgs.get().contains(NATIVE_WINDOWS_TLS_ARGUMENT))
        assertFalse(kotlin.targets.getByName("jvm").compilations.getByName("main").compileTaskProvider.get()
            .compilerOptions.freeCompilerArgs.get().contains(NATIVE_WINDOWS_TLS_ARGUMENT))
    }

    @Test
    fun uwp_executables_keep_compiler_tls_defaults_while_tests_use_desktop_tls() {
        val (project, _, target) = fixture()
        project.extensions.getByType(WindowsExtension::class.java).application.applicationModel
            .set(WindowsApplicationModel.UWP)
        project.evaluate()

        assertFalse(target.binaries.getExecutable("RELEASE").linkTaskProvider.get()
            .toolOptions.freeCompilerArgs.get().contains(NATIVE_WINDOWS_TLS_ARGUMENT))
        assertTrue(target.binaries.getTest("DEBUG").linkTaskProvider.get()
            .toolOptions.freeCompilerArgs.get().contains(NATIVE_WINDOWS_TLS_ARGUMENT))
        assertFalse(target.binaries.getExecutable("RELEASE").linkTaskProvider.get().binaryOptions.containsKey(WINRT_RELEASE_INLINE_OPTION))
    }

    @Test
    fun named_uwp_application_only_keeps_its_own_executable_on_emulated_tls() {
        val (project, _, target) = fixture()
        project.extensions.getByType(WindowsExtension::class.java).application.variants.create("uwp") {
            it.variant("win32:main:releaseExecutable")
            it.applicationModel.set(WindowsApplicationModel.UWP)
        }
        project.evaluate()

        assertFalse(target.binaries.getExecutable("RELEASE").linkTaskProvider.get()
            .toolOptions.freeCompilerArgs.get().contains(NATIVE_WINDOWS_TLS_ARGUMENT))
        assertTrue(target.binaries.getExecutable("DEBUG").linkTaskProvider.get()
            .toolOptions.freeCompilerArgs.get().contains(NATIVE_WINDOWS_TLS_ARGUMENT))
    }

    @Test
    fun projection_inlining_defaults_only_on_optimized_applications_and_preserves_binary_overrides() {
        val (project, _, target) = fixture()
        val release = listOf(NativeBuildType.RELEASE)
        target.binaries.executable("configured", release) { binaryOption(WINRT_RELEASE_INLINE_OPTION, "7") }
        target.binaries.executable("raw", release) { freeCompilerArgs += "-Xbinary=$WINRT_RELEASE_INLINE_OPTION=18" }
        target.binaries.executable("rawPair", release) { freeCompilerArgs += listOf("-Xbinary", "$WINRT_RELEASE_INLINE_OPTION=18") }
        target.binaries.executable("unoptimized", release) { optimized = false }
        target.binaries.sharedLib()
        project.evaluate()
        val normal = target.binaries.getExecutable("RELEASE")
        val configured = target.binaries.getExecutable("configured", NativeBuildType.RELEASE)
        val raw = target.binaries.getExecutable("raw", NativeBuildType.RELEASE)
        val rawPair = target.binaries.getExecutable("rawPair", NativeBuildType.RELEASE)
        val unoptimized = target.binaries.getExecutable("unoptimized", NativeBuildType.RELEASE)
        assertEquals("20", normal.linkTaskProvider.get().binaryOptions[WINRT_RELEASE_INLINE_OPTION])
        assertEquals("7", configured.linkTaskProvider.get().binaryOptions[WINRT_RELEASE_INLINE_OPTION])
        assertFalse(raw.linkTaskProvider.get().binaryOptions.containsKey(WINRT_RELEASE_INLINE_OPTION))
        assertTrue(raw.freeCompilerArgs.contains("-Xbinary=$WINRT_RELEASE_INLINE_OPTION=18"))
        for (binary in listOf(rawPair, unoptimized, target.binaries.getTest("DEBUG"), target.binaries.getExecutable("DEBUG"), target.binaries.getSharedLib("RELEASE"))) {
            assertFalse(binary.linkTaskProvider.get().binaryOptions.containsKey(WINRT_RELEASE_INLINE_OPTION))
        }
    }

    @Test
    fun project_inline_threshold_leaves_per_binary_options_to_kotlin() {
        val (project, _, target) = fixture()
        project.extensions.extraProperties.set("kotlin.native.binary.$WINRT_RELEASE_INLINE_OPTION", "11")
        project.evaluate()
        val binary = target.binaries.getExecutable("RELEASE")
        binary.linkTaskProvider.get()
        assertFalse(binary.binaryOptions.containsKey(WINRT_RELEASE_INLINE_OPTION))
    }

    private fun fixture(): Triple<ProjectInternal, KotlinMultiplatformExtension, KotlinNativeTarget> {
        val project = ProjectBuilder.builder().withName("mingw-tls-test").build() as ProjectInternal
        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        kotlin.jvm()
        val target = kotlin.mingwX64("win32")
        target.binaries.executable()
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        return Triple(project, kotlin, target)
    }
}
