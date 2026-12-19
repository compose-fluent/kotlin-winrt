package io.github.composefluent.windows.toolkit.gradle

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CompilerSupportInputsTest {
    @get:Rule val root = TemporaryFolder()

    @Test
    fun merge_and_identity_follow_only_tables_referenced_by_generated_manifests() {
        val project = root.root
        project.resolve("settings.gradle.kts").writeText("rootProject.name = \"support-inputs\"")
        project.resolve("build.gradle.kts").writeText("""
            import io.github.composefluent.windows.toolkit.gradle.GenerateWinRTIdentityTask
            import io.github.composefluent.windows.toolkit.gradle.MergeWinRTCompilerSupportTask

            plugins { id("io.github.compose-fluent.windows-toolkit") apply false }
            val producer = tasks.register<Sync>("copySupport") {
                from("inputs")
                into(layout.buildDirectory.dir("producer"))
            }
            val primary = producer.map { it.destinationDir.resolve("local/compiler-support.tsv") }
            val extraManifest = producer.map { it.destinationDir.resolve("extra/compiler-support.tsv") }
            tasks.register<MergeWinRTCompilerSupportTask>("mergeTables") {
                localCompilerSupportManifest = layout.file(primary)
                additionalLocalCompilerSupportManifests.from(extraManifest)
                outputDirectory = layout.buildDirectory.dir("merged")
            }
            tasks.register<GenerateWinRTIdentityTask>("publishIdentity") {
                compilerSupportManifestFiles.from(primary, extraManifest)
                includeWindowsSdkExtensions = false
                outputFile = layout.buildDirectory.file("identity.json")
            }
        """.trimIndent())
        fun support(name: String) = root.newFolder("inputs", name).let { folder ->
            folder.resolve("compiler-support.tsv").writeText(
                "kind\tclassName\tsourceFile\tentries\towner\nprojection-registrar\tSample.$name\t$name.tsv\t1\tSample\n",
            )
            folder.resolve("$name.tsv").apply { writeText("className\nSample.$name.Initial\n") }
        }
        val local = support("local")
        val extra = support("extra")
        val merged = project.resolve("build/merged")
        val identity = project.resolve("build/identity.json")
        val runner = GradleRunner.create().withProjectDir(project).withPluginClasspath()
            .withArguments("mergeTables", "publishIdentity", "--configuration-cache", "--no-build-cache", "--offline", "--stacktrace")
        fun run(expected: TaskOutcome) = runner.build().apply {
            assertEquals(expected, task(":mergeTables")?.outcome)
            assertEquals(expected, task(":publishIdentity")?.outcome)
        }

        run(TaskOutcome.SUCCESS)
        assertTrue(identity.readText().contains("Sample.extra.Initial"))
        local.writeText("className\nSample.local.Updated\n")
        assertTrue(run(TaskOutcome.SUCCESS).output.contains("Reusing configuration cache"))
        assertEquals(local.readText(), merged.resolve(local.name).readText())
        assertTrue(identity.readText().contains("Sample.local.Updated"))
        local.resolveSibling("unreferenced.tsv").writeText("ignored")
        run(TaskOutcome.UP_TO_DATE)
        assertTrue(extra.delete())
        run(TaskOutcome.SUCCESS)
        assertFalse(merged.resolve(extra.name).exists())
        assertFalse(identity.readText().contains("Sample.extra.Initial"))
    }
}
