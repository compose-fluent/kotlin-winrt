package io.github.composefluent.winrt.ide.project

import java.io.IOException
import java.nio.file.Path

/** Gradle can use Windows 8.3 names where VFS uses long names. Resolve the
 * existing prefix even for deleted files and outputs that have yet to be built. */
internal fun winRTSourcePath(path: Path): Path {
    val absolute = path.toAbsolutePath()
    var ancestor = absolute
    while (true) {
        try {
            val real = ancestor.toRealPath()
            return if (ancestor == absolute) real else real.resolve(ancestor.relativize(absolute)).normalize()
        } catch (_: IOException) {
            ancestor = ancestor.parent ?: return absolute.normalize()
        }
    }
}

internal fun withinSourceRoot(path: String, root: String): Boolean = runCatching {
    winRTSourcePath(Path.of(path)).startsWith(winRTSourcePath(Path.of(root)))
}.getOrDefault(false)
