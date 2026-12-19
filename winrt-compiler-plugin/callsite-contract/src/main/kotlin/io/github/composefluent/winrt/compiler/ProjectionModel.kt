package io.github.composefluent.winrt.compiler

/**
 * A type's portable identity travels from WinMD planning through both compilers. The registrar's
 * historical name and JVM descriptor are retained for tools compiled against the original API.
 * No KotlinPoet, IR, ClassLoader or WinRT objects cross this boundary.
 */
data class KotlinWinRTProjectionRegistrarEntry(
    val kotlinClassName: String,
    val projectedTypeName: String,
    val kind: String,
    val baseTypeName: String,
    val metadataClassName: String,
    val interfaceIid: String,
    val guidSignature: String = "",
) {
    fun encode(): String = listOf(kotlinClassName, projectedTypeName, kind, baseTypeName, metadataClassName,
        interfaceIid, guidSignature).joinToString("\t")

    companion object {
        private const val IDENTITY_HEADER = "kotlinClassName\tprojectedTypeName\tkind\tbaseTypeName\tmetadataClassName"
        const val LEGACY_HEADER = "$IDENTITY_HEADER\tinterfaceIid"
        const val HEADER = "$LEGACY_HEADER\tguidSignature"
        val headers: Set<String> = setOf(LEGACY_HEADER, HEADER)
        // Only identity readers may consume the original five-column inventory without IIDs.
        val identityHeaders: Set<String> = headers + IDENTITY_HEADER
        private val kinds = setOf("Interface", "RuntimeClass", "Enum", "Struct", "Delegate")
        val order = compareBy(KotlinWinRTProjectionRegistrarEntry::kotlinClassName,
            KotlinWinRTProjectionRegistrarEntry::projectedTypeName)

        fun decode(header: String, line: String): KotlinWinRTProjectionRegistrarEntry? {
            val parts = line.split('\t')
            val size = when (header) {
                IDENTITY_HEADER -> 5
                LEGACY_HEADER -> 6
                HEADER -> 7
                else -> return null
            }
            if (parts.size != size || parts[0].isBlank() || parts[1].isBlank() || parts[2] !in kinds) return null
            return KotlinWinRTProjectionRegistrarEntry(
                parts[0], parts[1], parts[2], parts[3], parts[4], parts.getOrNull(5).orEmpty(), parts.getOrNull(6).orEmpty(),
            )
        }
    }
}

/** The declaring type is part of the identity, including for callable references and overload sets. */
data class ProjectionMemberId(val owner: String, val name: String) {
    init {
        require(owner.isNotBlank() && name.isNotBlank() && '\t' !in owner && '\t' !in name)
    }

    fun encode(): String = "$owner\t$name"

    companion object {
        fun decode(value: String): ProjectionMemberId {
            require('\t' in value) { "Missing member owner: $value" }
            return ProjectionMemberId(value.substringBefore('\t'), value.substringAfter('\t'))
        }
    }
}

/**
 * Direct uses only. Inherited members, ABI-only interfaces and implementation dependencies
 * are computed from the producer's complete contracts, never inferred from a pruned surface.
 */
data class ProjectionUsage(
    val types: Set<String>,
    val staticMembers: Set<String>,
    val instanceMembers: Set<String>,
    val exposedTypes: Set<String>,
    val constructionTypes: Set<String>,
) {
    /** Referring to a member or constructor may be the only reference to its owner. */
    fun roots(): Set<String> = buildSet {
        addAll(types)
        staticMembers.forEach { add(ProjectionMemberId.decode(it).owner) }
        instanceMembers.forEach { add(ProjectionMemberId.decode(it).owner) }
        addAll(exposedTypes)
        addAll(constructionTypes)
    }

    fun encode(native: Boolean): String = buildString {
        appendLine(if (native) NATIVE_HEADER else HEADER)
        fun rows(tag: Char, values: Set<String>) {
            values.sorted().forEach { append(tag).append('\t').appendLine(it) }
        }
        rows('T', types)
        rows('M', staticMembers)
        rows('I', instanceMembers)
        rows('E', exposedTypes)
        rows('C', constructionTypes)
    }

    companion object {
        // A published Native contract keeps its existing version and meaning.
        const val NATIVE_HEADER = "kotlin-winrt-native-uses-v4"
        const val HEADER = "kotlin-winrt-projection-uses-v1"

        fun decode(lines: List<String>, native: Boolean): ProjectionUsage {
            require(lines.firstOrNull() == if (native) NATIVE_HEADER else HEADER) {
                "Unsupported projection usage manifest. Rebuild its producer with the current compiler plugin."
            }
            val types = linkedSetOf<String>()
            val statics = linkedSetOf<String>()
            val instances = linkedSetOf<String>()
            val exposed = linkedSetOf<String>()
            val constructed = linkedSetOf<String>()
            for (line in lines.asSequence().drop(1).filter(String::isNotBlank)) {
                val parts = line.split('\t')
                val kind = parts.first()
                require(parts.all(String::isNotBlank) && when (kind) {
                    "T", "E", "C" -> parts.size == 2
                    "M", "I" -> parts.size == 3
                    else -> false
                }) { "Invalid projection use: $line" }
                types += parts[1]
                when (kind) {
                    "M" -> statics += ProjectionMemberId(parts[1], parts[2]).encode()
                    "I" -> instances += ProjectionMemberId(parts[1], parts[2]).encode()
                    "E" -> exposed += parts[1]
                    "C" -> constructed += parts[1]
                }
            }
            return ProjectionUsage(types, statics, instances, exposed, constructed)
        }

        fun merge(inputs: List<ProjectionUsage>): ProjectionUsage = ProjectionUsage(
            inputs.flatMapTo(sortedSetOf()) { it.roots() },
            inputs.flatMapTo(sortedSetOf()) { it.staticMembers },
            inputs.flatMapTo(sortedSetOf()) { it.instanceMembers },
            inputs.flatMapTo(sortedSetOf()) { it.exposedTypes },
            inputs.flatMapTo(sortedSetOf()) { it.constructionTypes },
        )
    }
}
