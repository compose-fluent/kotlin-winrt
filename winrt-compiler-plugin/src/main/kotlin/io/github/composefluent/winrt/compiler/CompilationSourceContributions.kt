package io.github.composefluent.winrt.compiler

import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64

/**
 * A Kotlin incremental invocation sees only dirty files. Gradle supplies the live source set
 * independently of IR, including for a removal that otherwise has no dirty Kotlin declaration.
 * Keep relative identities in compiler state only. Published resources remain path-free.
 */
internal class CompilationSourceContributions private constructor(
    private val root: Path,
    private val state: Path,
    private val sources: Set<String>,
) {
    private fun identity(source: String): String {
        val path = runCatching { root.resolve(source).normalize() }.getOrNull() ?: return source
        return (if (path.root == root.root) root.relativize(path) else path).toString().replace('\\', '/')
    }

    /** Replace an entire file's contribution, including the empty set after removing its last use. */
    fun merge(kind: String, current: Map<String, String>): List<String> {
        val file = state.resolve("$kind.tsv")
        val latest = current.mapKeys { identity(it.key) }
        val values = sortedMapOf<String, String>()
        if (!latest.keys.containsAll(sources) && Files.isRegularFile(file)) {
            Files.newBufferedReader(file).use { input ->
                check(input.readLine() == HEADER) { "Incompatible Kotlin/WinRT compiler state in $file" }
                input.forEachLine { row ->
                    val key = decode(row.substringBefore('\t'))
                    if (key in sources && key !in latest) values[key] = decode(row.substringAfter('\t'))
                }
            }
        }
        values.putAll(latest)
        val text = buildString {
            appendLine(HEADER)
            values.forEach { (source, payload) ->
                append(encode(source)).append('\t').appendLine(encode(payload))
            }
        }
        Files.createDirectories(state)
        if (!Files.isRegularFile(file) || Files.readString(file) != text) Files.writeString(file, text)
        return values.values.toList()
    }

    companion object {
        private const val HEADER = "kotlin-winrt-source-contributions-v1"
        private fun encode(value: String) = Base64.getEncoder().encodeToString(value.toByteArray())
        private fun decode(value: String) = String(Base64.getDecoder().decode(value), Charsets.UTF_8)

        fun read(inventory: String?): CompilationSourceContributions? {
            if (inventory.isNullOrEmpty()) return null
            val lines = Files.readAllLines(Path.of(inventory))
            return CompilationSourceContributions(Path.of(lines[0]), Path.of(lines[1]), lines.drop(2).toSet())
        }
    }
}
