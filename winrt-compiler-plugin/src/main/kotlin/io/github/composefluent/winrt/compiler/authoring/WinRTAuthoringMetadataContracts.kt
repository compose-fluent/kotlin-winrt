package io.github.composefluent.winrt.compiler.authoring

import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.xamlMappedTypeName
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.isWinRTObjectTypeName
import io.github.composefluent.winrt.metadata.winRTMappedTypeForKotlinName
import io.github.composefluent.winrt.metadata.winRTMappedTypeForAbiName
import io.github.composefluent.winrt.runtime.Guid
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

data class IndexedWinRTType(
    val qualifiedName: String,
    val kind: String,
    val overridableInterfaces: List<String>,
    val baseTypeName: String,
    val iid: Guid? = null,
)

/** CsWinRT AotOptimizer.AddWinRTInterfaceToVtable gives ordinary managed models
 * mapped-interface CCWs without making them activatable exported components.
 * The runtime owns these adapters; explicit authoring still opts into a component.
 */
internal fun requiresComponentAuthoring(types: List<IndexedWinRTType>, explicit: Boolean): Boolean =
    types.isNotEmpty() && (explicit || types.any {
        it.kind != WinRTTypeKind.Interface.name || winRTMappedTypeForAbiName(it.qualifiedName.substringBefore('`'))?.mappedQualifiedName == null
    })

data class KotlinWinRTAuthoredTypeCandidate(
    val packageName: String,
    val className: String,
    val sourceTypeName: String,
    val winRTBaseClassName: String?,
    val winRTInterfaceNames: List<String>,
    val overridableInterfaceNames: List<String>,
    val isPublic: Boolean = true,
    val activatableFactoryInterfaceName: String? = null,
    val staticFactoryInterfaceNames: List<String> = emptyList(),
    /** Original KMP fragment; source generation must not move a platform class into common code. */
    val sourceSetName: String? = null,
)

/** Store candidates before applying the compilation-wide inheritance rule. An untouched
 * base can become exportable when the last derived source disappears. */
internal class AuthoringSourceFacts(
    val names: List<String>,
    val bases: Set<String>,
    private val candidates: List<KotlinWinRTAuthoredTypeCandidate>,
) {
    fun encode(): String = names.joinToString("\t") + "\n" + bases.joinToString("\t") + "\n" +
        KotlinWinRTAuthoringCandidateFile.encode(candidates)

    companion object {
        fun decode(value: String): AuthoringSourceFacts {
            val (names, bases, candidates) = value.split('\n', limit = 3)
            return AuthoringSourceFacts(names.split('\t').filter(String::isNotEmpty),
                bases.split('\t').filterTo(mutableSetOf(), String::isNotEmpty),
                KotlinWinRTAuthoringCandidateFile.decode(candidates.lines()))
        }

        fun eligible(facts: List<AuthoringSourceFacts>): List<KotlinWinRTAuthoredTypeCandidate> {
            val bases = facts.flatMapTo(hashSetOf()) { it.bases }
            return facts.asSequence().flatMap { it.candidates }.filterNot { it.sourceTypeName in bases }
                .distinctBy { it.sourceTypeName }.sortedBy { it.sourceTypeName }.toList()
        }
    }
}

data class KotlinWinRTAuthoredRuntimeClassAnnotation(
    val baseClassName: String? = null,
    val interfaceNames: List<String> = emptyList(),
    val overridableInterfaceNames: List<String> = emptyList(),
    val activatableFactoryInterfaceName: String? = null,
    val staticFactoryInterfaceNames: List<String> = emptyList(),
    val isPresent: Boolean = false,
) {
    val hasMetadata: Boolean
        get() = baseClassName != null ||
            interfaceNames.isNotEmpty() ||
            overridableInterfaceNames.isNotEmpty() ||
            activatableFactoryInterfaceName != null ||
            staticFactoryInterfaceNames.isNotEmpty()
}

data class KotlinWinRTProjectionTypeIndexRecord(
    val sourceTypeName: String,
    val winRTTypeName: String,
    val kind: String,
    val baseTypeName: String,
) {
    fun render(): String =
        listOf(sourceTypeName, winRTTypeName, kind, baseTypeName).joinToString("\t")
}

data class KotlinImports(
    val explicit: Map<String, String>,
    val wildcards: List<String>,
) {
    companion object {
        val Empty: KotlinImports = KotlinImports(emptyMap(), emptyList())
    }
}

object KotlinWinRTAuthoringCandidateFile {
    fun read(path: Path): List<KotlinWinRTAuthoredTypeCandidate> {
        if (!Files.exists(path)) {
            return emptyList()
        }
        return decode(Files.readAllLines(path), path.toString())
    }

    internal fun decode(lines: List<String>, path: String = "compiler state"): List<KotlinWinRTAuthoredTypeCandidate> =
        lines.mapIndexedNotNull { index, line ->
            if (line.isBlank()) {
                null
            } else {
                parseLine(line)
                    ?: throw IllegalArgumentException(
                        "kotlin-winrt authored candidate row ${index + 1} in $path is malformed.",
                    )
            }
        }

    fun write(path: Path, candidates: List<KotlinWinRTAuthoredTypeCandidate>) {
        path.parent?.let(Files::createDirectories)
        val content = encode(candidates)
        if (!Files.isRegularFile(path) || Files.readString(path) != content) path.writeText(content)
    }

    internal fun encode(candidates: List<KotlinWinRTAuthoredTypeCandidate>): String =
        candidates.joinToString(separator = "\n", postfix = if (candidates.isEmpty()) "" else "\n") { candidate ->
            listOf(
                candidate.packageName,
                candidate.className,
                candidate.sourceTypeName,
                candidate.winRTBaseClassName.orEmpty(),
                candidate.winRTInterfaceNames.joinToString(";"),
                candidate.overridableInterfaceNames.joinToString(";"),
                candidate.isPublic.toString(),
                candidate.activatableFactoryInterfaceName.orEmpty(),
                candidate.staticFactoryInterfaceNames.joinToString(";"),
            ).let { columns ->
                // Keep legacy standalone scans byte-compatible; the extra column
                // is needed only when Gradle supplies an original source fragment.
                if (candidate.sourceSetName == null) columns else columns + candidate.sourceSetName
            }.joinToString("\t")
        }

    private fun parseLine(line: String): KotlinWinRTAuthoredTypeCandidate? {
        val parts = line.split('\t')
        if (parts.size != 7 && parts.size != 9 && parts.size != 10) {
            return null
        }
        if (parts[0].isBlank() || parts[1].isBlank() || parts[2].isBlank()) {
            return null
        }
        val isPublic = parts[6].toBooleanStrictOrNull() ?: return null
        return KotlinWinRTAuthoredTypeCandidate(
            packageName = parts[0],
            className = parts[1],
            sourceTypeName = parts[2],
            winRTBaseClassName = parts[3].takeIf(String::isNotBlank),
            winRTInterfaceNames = parts[4].semicolonListOrNull() ?: return null,
            overridableInterfaceNames = parts[5].semicolonListOrNull() ?: return null,
            isPublic = isPublic,
            activatableFactoryInterfaceName = parts.getOrNull(7)?.takeIf(String::isNotBlank),
            staticFactoryInterfaceNames = parts.getOrNull(8)?.semicolonListOrNull() ?: emptyList(),
            sourceSetName = parts.getOrNull(9)?.takeIf(String::isNotBlank),
        )
    }
}

fun projectionTypeIndexRecordForSourceType(
    sourceTypeName: String,
    winRTTypes: Map<String, IndexedWinRTType>,
): KotlinWinRTProjectionTypeIndexRecord? {
    if (sourceTypeName.startsWith(PROJECTION_PACKAGE_PREFIX)) {
        return null
    }
    val winRTType = resolveIndexedWinRTTypeByProjectedName(sourceTypeName, winRTTypes) ?: return null
    return KotlinWinRTProjectionTypeIndexRecord(
        sourceTypeName = sourceTypeName,
        winRTTypeName = winRTType.qualifiedName,
        kind = winRTType.kind,
        baseTypeName = winRTType.baseTypeName,
    )
}

fun readAuthoringMetadataIndex(path: Path): Map<String, IndexedWinRTType> {
    require(Files.isRegularFile(path)) {
        "kotlin-winrt authoring metadata index $path does not exist."
    }
    return readAuthoringMetadataIndexRows(Files.readAllLines(path), path.toString())
}

fun readAuthoringMetadataIndexRows(
    lines: Iterable<String>,
    sourceName: String,
): Map<String, IndexedWinRTType> {
    val types = linkedMapOf<String, IndexedWinRTType>()
    lines.asSequence()
        .forEachIndexed { index, line ->
            if (line.isBlank()) {
                return@forEachIndexed
            } else {
                val type = parseAuthoringMetadataIndexLine(line)
                    ?: throw IllegalArgumentException(
                        "kotlin-winrt authoring metadata index row ${index + 1} in $sourceName must contain type name and kind columns.",
                    )
                require(!types.containsKey(type.qualifiedName)) {
                    "kotlin-winrt authoring metadata index row ${index + 1} in $sourceName duplicates type ${type.qualifiedName}."
                }
                types[type.qualifiedName] = type
            }
        }
    return AuthoringMetadataIndex(types)
}

/** CsWinRT helpers.h resolves names through the reader's type cache. Kotlin package
 * spelling additionally needs a case-insensitive lookup; build it once per immutable
 * index instead of scanning every WinMD type for each ordinary Kotlin declaration.
 */
private class AuthoringMetadataIndex(
    private val types: Map<String, IndexedWinRTType>,
) : AbstractMap<String, IndexedWinRTType>() {
    override val entries: Set<Map.Entry<String, IndexedWinRTType>> get() = types.entries
    override fun get(key: String): IndexedWinRTType? = types[key]
    override fun containsKey(key: String): Boolean = types.containsKey(key)

    private val insensitive = java.util.TreeMap<String, IndexedValue<IndexedWinRTType>>(String.CASE_INSENSITIVE_ORDER).apply {
        types.values.forEachIndexed { index, type ->
            putIfAbsent(type.qualifiedName, IndexedValue(index, type))
        }
    }

    fun findIgnoringCase(typeName: String, projectedName: String): IndexedWinRTType? {
        val source = insensitive[typeName]
        val projected = insensitive[projectedName]
        // The previous scan chose the first row matching either spelling, not
        // necessarily the source spelling. Preserve that order for ambiguous names.
        return when {
            source == null -> projected?.value
            projected == null || source.index <= projected.index -> source.value
            else -> projected.value
        }
    }
}

fun WinRTMetadataModel.authoringMetadataIndexTypes(): List<IndexedWinRTType> =
    namespaces
        .flatMap { namespace -> namespace.types }
        .map { type ->
            IndexedWinRTType(
                qualifiedName = type.qualifiedName,
                kind = type.kind.name,
                overridableInterfaces = type.implementedInterfaces
                    .filter { implementation -> implementation.isOverridable }
                    .map { implementation -> implementation.interfaceName }
                    .distinct()
                    .sorted(),
                baseTypeName = type.baseTypeName.orEmpty(),
                iid = type.iid,
            )
        }

fun writeAuthoringMetadataIndex(model: WinRTMetadataModel, output: Path) =
    writeAuthoringMetadataIndex(model.authoringMetadataIndexTypes(), output)

fun writeAuthoringMetadataIndex(
    types: Iterable<IndexedWinRTType>,
    output: Path,
) {
    val lines = types
        .distinctBy(IndexedWinRTType::qualifiedName)
        .sortedBy(IndexedWinRTType::qualifiedName)
        .map(::renderAuthoringMetadataIndexRow)
    val content = lines.joinToString(separator = "\n", postfix = if (lines.isEmpty()) "" else "\n")
    if (!Files.isRegularFile(output) || Files.readString(output) != content) {
        Files.writeString(output, content)
    }
}

fun renderAuthoringMetadataIndexRow(type: IndexedWinRTType): String =
    listOf(
        type.qualifiedName,
        type.kind,
        type.overridableInterfaces.distinct().sorted().joinToString(";"),
        type.baseTypeName,
        type.iid?.toString().orEmpty(),
    ).joinToString("\t")

private fun parseAuthoringMetadataIndexLine(line: String): IndexedWinRTType? {
    val parts = line.split('\t')
    if (parts.size !in 2..5 || parts[0].isBlank() || parts[1].isBlank()) {
        return null
    }
    if (parts[1] !in authoringMetadataIndexKinds) {
        return null
    }
    return IndexedWinRTType(
        qualifiedName = parts[0],
        kind = parts[1],
        overridableInterfaces = parseAuthoringMetadataIndexListField(parts.getOrElse(2) { "" })
            ?: return null,
        baseTypeName = parts.getOrElse(3) { "" },
        iid = parts.getOrNull(4)
            ?.takeIf(String::isNotBlank)
            ?.let { value -> runCatching { Guid(value) }.getOrNull() ?: return null },
    )
}

private val authoringMetadataIndexKinds = WinRTTypeKind.entries.map(WinRTTypeKind::name).toSet()

private fun parseAuthoringMetadataIndexListField(value: String): List<String>? =
    value.semicolonListOrNull()

fun inheritedOverridableInterfaceNames(
    winRTBase: IndexedWinRTType?,
    winRTTypes: Map<String, IndexedWinRTType>,
): List<String> {
    val names = linkedSetOf<String>()
    val visited = mutableSetOf<String>()
    var current = winRTBase
    while (current != null && visited.add(current.qualifiedName)) {
        names += current.overridableInterfaces
        val baseTypeName = current.baseTypeName
            .takeIf(String::isNotBlank)
            ?.takeUnless(::isWinRTObjectTypeName)
            ?: break
        current = requireNotNull(winRTTypes[baseTypeName]) {
            "kotlin-winrt authoring metadata index type ${current.qualifiedName} references missing base type $baseTypeName."
        }
    }
    return names.sorted()
}

fun resolveWinRTTypeName(
    typeName: String,
    packageName: String,
    imports: KotlinImports,
    winRTTypes: Map<String, IndexedWinRTType>,
): String? {
    val candidates = buildList {
        add(typeName)
        imports.explicit[typeName]?.let(::add)
        imports.wildcards.forEach { wildcard -> add("$wildcard.$typeName") }
        if (packageName.isNotBlank()) {
            add("$packageName.$typeName")
        }
    }
    return candidates
        .firstNotNullOfOrNull { candidate ->
            resolveIndexedWinRTTypeByProjectedName(candidate, winRTTypes)?.qualifiedName
        }
}

fun resolveIndexedWinRTType(
    typeName: String,
    packageName: String,
    imports: KotlinImports,
    winRTTypes: Map<String, IndexedWinRTType>,
): IndexedWinRTType? =
    resolveWinRTTypeName(typeName, packageName, imports, winRTTypes)?.let(winRTTypes::get)

fun resolveIndexedWinRTTypeByProjectedName(
    typeName: String,
    winRTTypes: Map<String, IndexedWinRTType>,
    xamlFramework: io.github.composefluent.winrt.runtime.XamlFramework? = null,
): IndexedWinRTType? {
    if (xamlFramework == null) winRTTypes[typeName]?.let { return it }
    val metadataName = winRTMappedTypeForKotlinName(typeName)?.abiQualifiedName
        ?: projectionPackageToMetadataName(typeName)
    val projectedName = xamlFramework?.xamlMappedTypeName(metadataName) ?: metadataName
    winRTTypes[projectedName]?.let { return it }
    if (projectedName != metadataName) return null
    return if (winRTTypes is AuthoringMetadataIndex) {
        winRTTypes.findIgnoringCase(typeName, projectedName)
    } else {
        winRTTypes.values.firstOrNull { type ->
            type.qualifiedName.equals(typeName, ignoreCase = true) ||
                type.qualifiedName.equals(projectedName, ignoreCase = true)
        }
    }
}

fun projectionPackageToMetadataName(typeName: String): String {
    return typeName.removePrefix(PROJECTION_PACKAGE_PREFIX)
        .split('.')
        .joinToString(".") { segment -> if (segment == "ui") "UI" else segment.replaceFirstChar(Char::uppercaseChar) }
}

private fun String.semicolonListOrNull(): List<String>? {
    if (isBlank()) {
        return emptyList()
    }
    val parts = split(';')
    if (parts.any(String::isBlank)) {
        return null
    }
    return parts
}

const val PROJECTION_PACKAGE_PREFIX: String = "io.github.composefluent.winrt.projections."
const val WINRT_AUTHORED_RUNTIME_CLASS_ANNOTATION: String =
    "io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass"
