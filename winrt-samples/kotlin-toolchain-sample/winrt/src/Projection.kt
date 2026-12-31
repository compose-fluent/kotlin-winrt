package io.github.composefluent.winrt.toolchain

import io.github.composefluent.winrt.projections.generator.main as generateProjections
import org.jetbrains.amper.plugins.Configurable
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.isRegularFile

@Configurable
interface ProjectionSettings {
    /** A Windows SDK union WinMD or a standalone component WinMD. */
    val metadata: Path

    /** Fully qualified WinRT types to project, including their required dependencies. */
    val types: List<String>

    val xaml: XamlSettings
}

@TaskAction
@OptIn(ExperimentalPathApi::class)
fun projectWinMD(@Input metadata: Path, types: List<String>, @Output sources: Path) {
    require(metadata.isRegularFile()) { "Missing WinMD file: $metadata" }
    require(types.isNotEmpty() && types.none(String::isBlank)) { "Specify at least one WinRT type" }

    // A smaller selection must not leave old declarations in the compilation.
    sources.deleteRecursively()
    generateProjections(buildList {
        add("--output")
        add(sources.toString())
        add("--winmd")
        add(metadata.toString())
        for (type in types) {
            add("--type")
            add(type)
        }
    }.toTypedArray())
}
