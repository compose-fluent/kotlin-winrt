package io.github.composefluent.winrt.compiler

/**
 * Extra validation for a generated Native implementation. This file stays
 * next to its registrar, outside both KLIBs and published demand artifacts.
 * The v1 field names belong to the protocol, never to a property's ordinal.
 */
data class NativeProjectionIdentityLayout(
    val entry: KotlinWinRTProjectionRegistrarEntry,
    val factory: Factory,
    val iid: String,
    val defaultInterface: String = "",
    val defaultClass: String = "",
    val defaultSignature: String = "",
    val marshaling: String = "",
) {
    enum class Factory { None, Interface, RuntimeClass, SealedRuntimeClass }

    val iidField: String get() = if (entry.kind == "Interface") "IID" else "DEFAULT_INTERFACE_IID"

    init {
        require(entry.metadataClassName.isNotEmpty() && iid.isNotBlank())
        when (entry.kind) {
            "Interface" -> {
                require(factory == Factory.None || factory == Factory.Interface)
                require(entry.interfaceIid == iid && defaultInterface.isEmpty() && defaultClass.isEmpty() &&
                    defaultSignature.isEmpty() && marshaling.isEmpty())
            }
            "RuntimeClass" -> {
                require(factory != Factory.Interface && entry.interfaceIid.isEmpty())
                require(defaultInterface.isNotBlank() && defaultClass.isNotBlank() && defaultSignature.isNotBlank())
            }
            else -> error("Unsupported Native identity layout for ${entry.projectedTypeName}")
        }
    }

    companion object {
        const val FILE_NAME = "native-projection-identities.tsv"
        private const val VERSION = "kotlin-winrt-native-identities-v1"

        fun encode(owner: String, layouts: List<NativeProjectionIdentityLayout>): String = buildString {
            appendLine("$VERSION\t$owner\t${layouts.size}")
            for (layout in layouts) with(layout) {
                appendLine(listOf(factory.name, iid, defaultInterface, defaultClass, defaultSignature,
                    marshaling, entry.encode()).joinToString("\t"))
            }
        }

        fun decode(
            lines: List<String>, owner: String, registrations: List<KotlinWinRTProjectionRegistrarEntry>,
        ): Map<String, NativeProjectionIdentityLayout> {
            val header = lines.firstOrNull()?.split('\t').orEmpty()
            require(header.size == 3 && header[0] == VERSION && header[1] == owner) {
                "Incompatible Native identity layout for $owner. Regenerate the implementation."
            }
            val entries = registrations.associateBy { it.encode() }
            return buildMap {
                for (row in lines.drop(1)) {
                    if (row.isEmpty()) continue
                    val parts = row.split('\t', limit = 7)
                    require(parts.size == 7) { "Malformed Native identity layout for $owner" }
                    val entry = requireNotNull(entries[parts.last()]) {
                        "Native identity layout disagrees with the registrar for $owner: ${parts.last().substringBefore('\t')}"
                    }
                    val layout = NativeProjectionIdentityLayout(entry, Factory.valueOf(parts[0]), parts[1],
                        parts[2], parts[3], parts[4], parts[5])
                    require(put(entry.kotlinClassName, layout) == null) {
                        "Duplicate Native identity layout for $owner: ${entry.kotlinClassName}"
                    }
                }
                require(header[2].toIntOrNull() == size) { "Incomplete Native identity layout for $owner" }
            }
        }
    }
}
