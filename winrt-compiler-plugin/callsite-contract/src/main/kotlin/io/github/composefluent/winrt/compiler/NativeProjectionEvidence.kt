package io.github.composefluent.winrt.compiler

import java.security.MessageDigest
import java.util.HexFormat

/**
 * Optional evidence for a final Native link. Never changes the meaning of v4 rows.
 * A missing file (including a legacy dependency) cannot prove the absence of a use.
 * Call signatures describe the resolved Kotlin surface, not the WinMD slot layout.
 */
data class NativeProjectionEvidence(
    val classLiterals: Set<String> = emptySet(),
    val projectedValues: Set<String> = emptySet(),
    val calls: Set<String> = emptySet(),
    val openBoundaries: Set<String> = emptySet(),
) {
    fun provesIdentityOnly(usage: ProjectionUsage): Boolean =
        classLiterals.isNotEmpty() && usage.types.containsAll(classLiterals) &&
            projectedValues.isEmpty() && calls.isEmpty() && openBoundaries.isEmpty() &&
            usage.staticMembers.isEmpty() && usage.instanceMembers.isEmpty() &&
            usage.exposedTypes.isEmpty() && usage.constructionTypes.isEmpty()

    /** A consumer only needs to know that a projected call exists. Its signature
     * can contain private Kotlin receiver and argument types from the producer. */
    fun forPublication(): NativeProjectionEvidence = if (calls.isEmpty()) this else
        copy(calls = emptySet(), openBoundaries = openBoundaries + "projected-call")

    // Bind both documents, including absence of rows. A truncated proof must not
    // silently become a stronger one. Signatures and paths never enter a KLIB.
    fun encode(usage: ProjectionUsage): String {
        val rows = buildString {
            fun records(tag: Char, values: Set<String>) {
                values.sorted().forEach {
                    require(it.isNotBlank() && '\r' !in it && '\n' !in it && '\t' !in it)
                    append(tag).append('\t').appendLine(it)
                }
            }
            records('L', classLiterals)
            records('V', projectedValues)
            records('S', calls)
            records('O', openBoundaries)
        }
        return "$HEADER\n" + digest(usage, rows) + "\n" + rows
    }

    companion object {
        const val FILE_NAME = "native-projection-evidence.tsv"
        // A compiler diagnostic local to the consuming build. Never publish
        // filenames or Kotlin call sites as part of the dependency proof.
        const val INDEX_TRACE_FILE = "native-projection-type-name-index.tsv"
        const val INDEX_TRACE_HEADER = "file\toffset\tcaller\tlookup\tindex-source\tentries"
        /** A generated file containing one opt-in, lazily initialized interop object. */
        const val LAZY_OBJECT_MARKER = "KOTLIN_WINRT_LAZY_OBJECT_V1"
        private const val HEADER = "kotlin-winrt-native-evidence-v1"

        private fun digest(usage: ProjectionUsage, rows: String): String {
            val hash = MessageDigest.getInstance("SHA-256")
            hash.update(usage.encode(native = true).toByteArray())
            return HexFormat.of().formatHex(hash.digest(rows.toByteArray()))
        }

        fun decode(text: String, usage: ProjectionUsage): NativeProjectionEvidence {
            val lines = text.lineSequence().iterator()
            require(lines.hasNext() && lines.next() == HEADER) { "Unsupported Native projection evidence" }
            val expected = if (lines.hasNext()) lines.next() else ""
            val rows = mutableMapOf<Char, MutableSet<String>>()
            val body = buildString {
                for (row in lines) {
                    if (row.isEmpty()) continue
                    require(row.length > 2 && row[1] == '\t' && row[0] in "LVSO" &&
                        row.indexOf('\t', 2) < 0 && row.substring(2).isNotBlank() &&
                        rows.getOrPut(row[0]) { linkedSetOf() }.add(row.substring(2))) {
                        "Invalid Native projection evidence row: $row"
                    }
                    appendLine(row)
                }
            }
            require(expected == digest(usage, body)) {
                "Native projection evidence does not match its usage manifest. Rebuild the producer."
            }
            return NativeProjectionEvidence(rows['L'].orEmpty(), rows['V'].orEmpty(),
                rows['S'].orEmpty(), rows['O'].orEmpty())
        }

        fun merge(inputs: Collection<NativeProjectionEvidence>) = NativeProjectionEvidence(
            inputs.flatMapTo(sortedSetOf()) { it.classLiterals },
            inputs.flatMapTo(sortedSetOf()) { it.projectedValues },
            inputs.flatMapTo(sortedSetOf()) { it.calls },
            inputs.flatMapTo(sortedSetOf()) { it.openBoundaries },
        )
    }
}
