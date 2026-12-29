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
    fun merge(kind: String, current: Map<String, String>): List<String> =
        merge(kind, current, { it }, { it })

    fun <T> merge(kind: String, current: Map<String, T>, serialize: (T) -> String, parse: (String) -> T): List<T> {
        val file = state.resolve("$kind.tsv")
        val latest = current.mapKeys { identity(it.key) }
        val rows = sortedMapOf<String, String>()
        val previous = if (Files.isRegularFile(file)) Files.readString(file) else null
        if (!latest.keys.containsAll(sources) && previous != null) {
            val lines = previous.lineSequence().iterator()
            check(lines.next() == HEADER) { "Incompatible Kotlin/WinRT compiler state in $file" }
            for (row in lines) if (row.isNotEmpty()) {
                val key = decode(row.substringBefore('\t'))
                if (key in sources && key !in latest) rows[key] = row.substringAfter('\t')
            }
        }
        // Gradle tracks these files as outputs, so removing one forces a non-incremental
        // invocation. If a partial invocation still lacks a source, never publish a subset.
        latest.forEach { (source, value) -> rows[source] = encode(serialize(value)) }
        check(rows.keys.containsAll(sources)) {
            "Incomplete Kotlin/WinRT state in $file. Recompile all sources. Missing: ${sources - rows.keys}"
        }
        val merged = rows.map { (source, encoded) -> latest[source] ?: parse(decode(encoded)) }
        val text = buildString {
            appendLine(HEADER)
            rows.forEach { (source, payload) -> append(encode(source)).append('\t').appendLine(payload) }
        }
        if (previous != text) {
            Files.createDirectories(state)
            Files.writeString(file, text)
        }
        return merged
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

internal fun <T> CompilationSourceContributions?.combine(
    kind: String, current: Map<String, T>, serialize: (T) -> String, parse: (String) -> T,
): List<T> = this?.merge(kind, current, serialize, parse) ?: current.values.toList()
