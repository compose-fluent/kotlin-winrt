package io.github.composefluent.windows.toolkit.gradle

import org.gradle.testkit.runner.GradleRunner
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WindowsPlatformOptionsTest {
    @get:Rule val root = TemporaryFolder()

    @Test fun jvm_and_mingw_follow_the_same_lazy_minimum_across_configuration_cache_reuse() {
        val project = root.root
        project.resolve("settings.gradle.kts").writeText("rootProject.name = \"windows-version\"")
        project.resolve("build.gradle.kts").writeText("""
            import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
            import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile

            plugins {
                kotlin("multiplatform")
                id("io.github.compose-fluent.windows-toolkit")
            }
            kotlin {
                jvm("winuiJvm")
                mingwX64()
            }
            val jvmArgs = tasks.named<KotlinJvmCompile>("compileKotlinWinuiJvm").get().compilerOptions.freeCompilerArgs
            val nativeArgs = tasks.named<KotlinNativeCompile>("compileKotlinMingwX64").get().compilerOptions.freeCompilerArgs
            windows {
                application.applicationModel = io.github.composefluent.windows.toolkit.gradle.WindowsApplicationModel.UWP
                xaml.minimumWindowsVersion = "10.0.20348.0"
                application.minWindowsVersion = providers.gradleProperty("appMinimum")
            }
            abstract class VerifyOptions : DefaultTask() {
                @get:Input abstract val jvmOptions: ListProperty<String>
                @get:Input abstract val nativeOptions: ListProperty<String>
                @TaskAction fun run() {
                    for (options in listOf(jvmOptions, nativeOptions)) {
                        check("plugin:io.github.composefluent.winrt.compiler:applicationModel=UWP" in options.get())
                        val minimum = options.get().single { it.startsWith("plugin:io.github.composefluent.winrt.compiler:minWindowsVersion=") }
                        println("checked " + minimum.substringAfterLast('='))
                    }
                }
            }
            tasks.register<VerifyOptions>("verifyOptions") {
                jvmOptions = jvmArgs
                nativeOptions = nativeArgs
            }
        """.trimIndent())
        fun verify(expected: String, vararg arguments: String) = GradleRunner.create()
            .withProjectDir(project).withPluginClasspath()
            .withArguments("verifyOptions", "--configuration-cache", "--offline", "--max-workers=1", *arguments)
            .build().also { result ->
                assertTrue(result.output, result.output.lines().count { it == "checked $expected" } == 2)
            }

        verify("10.0.20348.0")
        val override = "-PappMinimum=10.0.22621.0"
        verify("10.0.22621.0", override)
        val reused = verify("10.0.22621.0", override)
        assertTrue(reused.output, "Reusing configuration cache" in reused.output)
    }
}
