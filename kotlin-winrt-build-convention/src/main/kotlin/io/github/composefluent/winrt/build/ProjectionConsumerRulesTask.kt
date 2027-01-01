package io.github.composefluent.winrt.build

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.*

@CacheableTask
abstract class ProjectionConsumerRulesTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val classes: DirectoryProperty

    @get:OutputFile abstract val rules: RegularFileProperty

    @TaskAction
    fun generate() {
        val pkg = "io.github.composefluent.winrt.projections.support"
        val support = classes.get().asFile.resolve(pkg.replace('.', '/'))
        val lines = support.listFiles().orEmpty().filter { it.extension == "class" }.mapNotNull {
            val name = it.nameWithoutExtension
            when {
                name.startsWith("WinRTProjectionSupportAnchor_") && name.endsWith("Kt") ->
                    "-keep class $pkg.$name { public static void *Initialize(); }"
                name.startsWith("WinRTProjectionIndex_") ->
                    "-keep class $pkg.$name { *; }"
                // The runtime protects named inbound entry points. Direct ABI calls
                // must remain eligible for shrinking in prebuilt projections too.
                name.startsWith("WinRTModulePlatformAbiCall_") ->
                    "-keep,allowshrinking,allowoptimization class $pkg.$name { *; }"
                else -> null
            }
        }
        rules.get().asFile.writeText(lines.sorted().joinToString("\n", postfix = "\n"))
    }
}
