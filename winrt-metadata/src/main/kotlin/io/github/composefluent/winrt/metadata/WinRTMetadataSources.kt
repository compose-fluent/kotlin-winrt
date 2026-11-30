package io.github.composefluent.winrt.metadata

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.serialization.Serializable
import kotlin.io.path.createDirectories
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.streams.asSequence

enum class WinRTMetadataTarget {
    Net8,
    NetStandard20,
}

enum class WinRTWindowsSdkDiscoveryMode {
    EnvironmentOrDefaultRoot,
    WindowsHostRegistry,
}

data class WinRTMetadataFilter(
    val include: Set<String> = emptySet(),
    val exclude: Set<String> = emptySet(),
) {
    fun includes(name: String): Boolean {
        val included = include.isEmpty() || include.any { prefix -> name.startsWith(prefix) }
        val excluded = exclude.any { prefix -> name.startsWith(prefix) }
        return included && !excluded
    }

    fun includes(type: WinRTTypeDefinition): Boolean = includes(type.qualifiedName)

    fun normalized(): WinRTMetadataFilter =
        copy(
            include = include.map(String::trim).filter(String::isNotEmpty).toSortedSet(),
            exclude = exclude.map(String::trim).filter(String::isNotEmpty).toSortedSet(),
        )
}

data class WinRTMetadataProjectionContext(
    val sources: List<WinRTMetadataSource>,
    val outputFolder: Path? = null,
    val include: Set<String> = emptySet(),
    val exclude: Set<String> = emptySet(),
    val excludedTypes: Set<String> = emptySet(),
    val additionExclude: Set<String> = emptySet(),
    val target: WinRTMetadataTarget = WinRTMetadataTarget.Net8,
    val component: Boolean = false,
    val internal: Boolean = false,
    val embedded: Boolean = false,
    val publicEnums: Boolean = false,
    val publicExclusiveTo: Boolean = false,
    val idicExclusiveTo: Boolean = false,
    val partialFactory: Boolean = false,
    val verbose: Boolean = false,
    /** Dependency-owned declarations that Kotlin metadata does not expose to this module. */
    val inaccessibleDependencyTypes: Set<String> = emptySet(),
    /** WinUI 2 controls also use Microsoft.UI namespaces but retain the UWP XAML ABI. */
    val xamlFramework: io.github.composefluent.winrt.runtime.XamlFramework = io.github.composefluent.winrt.runtime.XamlFramework.WinUI,
) {
    val filter: WinRTMetadataFilter
        get() = WinRTMetadataFilter(include, exclude).normalized()

    val additionFilter: WinRTMetadataFilter
        get() = WinRTMetadataFilter(include, additionExclude).normalized()

    fun resolveCache(): WinRTMetadataCache = WinRTMetadataSourceResolver.resolve(sources)

    fun load(): WinRTMetadataModel = resolveCache().load()
}

sealed interface WinRTMetadataSource {
    data class PathSource(val path: Path) : WinRTMetadataSource
    data object LocalMachine : WinRTMetadataSource
    data class WindowsSdk(
        val version: String? = null,
        val includeExtensions: Boolean = false,
        val sdkRoot: Path? = null,
        val discoveryMode: WinRTWindowsSdkDiscoveryMode = WinRTWindowsSdkDiscoveryMode.EnvironmentOrDefaultRoot,
        /** Registry candidates supplied by an integration boundary; null means query the registry. */
        val registryRoots: List<Path>? = null,
    ) : WinRTMetadataSource
    data class NuGetPackage(
        val packagePath: Path,
    ) : WinRTMetadataSource
    data class NuGetPackageReference(
        val packageId: String,
        val version: String,
        val globalPackagesRoots: List<Path> = emptyList(),
    ) : WinRTMetadataSource

    companion object {
        fun path(path: Path): WinRTMetadataSource = PathSource(path)
        fun local(): WinRTMetadataSource = LocalMachine
        fun nugetPackage(packagePath: Path): WinRTMetadataSource = NuGetPackage(packagePath)
        fun nugetPackage(
            packageId: String,
            version: String,
            globalPackagesRoots: List<Path> = emptyList(),
        ): WinRTMetadataSource = NuGetPackageReference(packageId, version, globalPackagesRoots)
        fun windowsSdk(
            version: String? = null,
            includeExtensions: Boolean = false,
            sdkRoot: Path? = null,
            discoveryMode: WinRTWindowsSdkDiscoveryMode = WinRTWindowsSdkDiscoveryMode.EnvironmentOrDefaultRoot,
            registryRoots: List<Path>? = null,
        ): WinRTMetadataSource =
            WindowsSdk(
                version = version,
                includeExtensions = includeExtensions,
                sdkRoot = sdkRoot,
                discoveryMode = discoveryMode,
                registryRoots = registryRoots,
            )

        fun parse(value: String): WinRTMetadataSource {
            if (value.startsWith("nuget:", ignoreCase = true)) {
                val spec = value.substringAfter(':')
                val identitySeparator = spec.lastIndexOf('@')
                if (identitySeparator > 0 && identitySeparator < spec.lastIndex) {
                    return nugetPackage(
                        packageId = spec.substring(0, identitySeparator),
                        version = spec.substring(identitySeparator + 1),
                    )
                }
                return nugetPackage(Path.of(spec))
            }
            if (value == "local") {
                return local()
            }
            if (value == "sdk" || value == "sdk+") {
                return windowsSdk(includeExtensions = value.endsWith("+"))
            }
            val versionMatch = WINDOWS_SDK_VERSION_WITH_OPTIONAL_EXTENSIONS.matchEntire(value)
            if (versionMatch != null) {
                return windowsSdk(
                    version = versionMatch.groupValues[1],
                    includeExtensions = value.endsWith("+"),
                )
            }
            return path(Path.of(value))
        }

        fun parseInputs(values: List<String>): List<WinRTMetadataSource> =
            expandResponseFileArguments(values).map(::parse)

        fun parseInputs(vararg values: String): List<WinRTMetadataSource> = parseInputs(values.toList())

        private fun expandResponseFileArguments(values: List<String>): List<String> =
            values.flatMap { value -> expandResponseFileArgument(value, emptySet()) }

        private fun expandResponseFileArgument(value: String, responseStack: Set<Path>): List<String> {
            if (!value.startsWith("@") || value.length <= 1) {
                return listOf(value)
            }

            val responsePath = Path.of(value.drop(1))
            val extension = responsePath.name.substringAfterLast('.', missingDelimiterValue = "").lowercase()
            require(!responsePath.isDirectory() && extension !in setOf("winmd", "dll", "exe")) {
                "'@' is reserved for response files"
            }
            val responseKey = responsePath.toAbsolutePath().normalize()
            require(responseKey !in responseStack) {
                "Response file '$responsePath' recursively includes itself."
            }
            return tokenizeResponseFile(responsePath.readText())
                .flatMap { token -> expandResponseFileArgument(token, responseStack + responseKey) }
        }

        private fun tokenizeResponseFile(content: String): List<String> {
            return content
                .lineSequence()
                .flatMap(::tokenizeResponseFileLine)
                .toList()
        }

        private fun tokenizeResponseFileLine(line: String): Sequence<String> = sequence {
            if (line.firstOrNull() == '#') {
                return@sequence
            }
            var cursor = 0
            var firstArgument = true
            var inQuotes = false
            var argument = StringBuilder()
            while (true) {
                while (cursor < line.length && (line[cursor] == ' ' || line[cursor] == '\t')) {
                    cursor += 1
                }
                if (!firstArgument) {
                    yield(argument.toString())
                    argument = StringBuilder()
                }
                if (cursor >= line.length) {
                    break
                }
                while (true) {
                    var copyCharacter = true
                    var backslashCount = 0
                    while (cursor < line.length && line[cursor] == '\\') {
                        cursor += 1
                        backslashCount += 1
                    }
                    if (cursor < line.length && line[cursor] == '"') {
                        if (backslashCount % 2 == 0) {
                            if (inQuotes && cursor + 1 < line.length && line[cursor + 1] == '"') {
                                cursor += 1
                            } else {
                                copyCharacter = false
                                inQuotes = !inQuotes
                            }
                        }
                        backslashCount /= 2
                    }
                    repeat(backslashCount) { argument.append('\\') }
                    if (cursor >= line.length || (!inQuotes && (line[cursor] == ' ' || line[cursor] == '\t'))) {
                        break
                    }
                    if (copyCharacter) {
                        argument.append(line[cursor])
                    }
                    cursor += 1
                }
                firstArgument = false
            }
        }

        private val WINDOWS_SDK_VERSION_WITH_OPTIONAL_EXTENSIONS =
            Regex("""(\d+\.\d+\.\d+\.\d+)\+?""")
    }
}

data class WinRTNuGetPackageIdentity(
    val packageId: String,
    val version: String,
) {
    val normalizedPackageId: String = packageId.trim()
    val normalizedVersion: String = WinRTNuGetPackageResolver.normalizeVersion(version)

    init {
        require(normalizedPackageId.isNotEmpty()) { "NuGet package id must not be blank." }
        require(normalizedVersion.isNotEmpty()) { "NuGet package version must not be blank." }
    }

    override fun toString(): String = "$normalizedPackageId@$normalizedVersion"
}

data class WinRTNuGetResolvedPackage(
    val identity: WinRTNuGetPackageIdentity,
    val packageRoot: Path,
    val nuspecPath: Path?,
    val dependencies: List<WinRTNuGetPackageIdentity>,
)

/**
 * Resolver for packages already restored by Microsoft NuGet tooling.
 *
 * This intentionally follows NuGet global-packages layout semantics instead of inventing a
 * kotlin-winrt cache. Restore/download remains a plugin concern; metadata only consumes the
 * package roots that NuGet CLI/MSBuild/dotnet restore place in the global packages folder.
 */
object WinRTNuGetPackageResolver {
    fun normalizeVersion(value: String): String {
        val trimmed = value.trim()
        return if (
            trimmed.length > 2 &&
            ',' !in trimmed &&
            ((trimmed.startsWith("[") && trimmed.endsWith("]")) ||
                (trimmed.startsWith("(") && trimmed.endsWith(")")))
        ) {
            trimmed.substring(1, trimmed.length - 1).trim()
        } else {
            trimmed
        }
    }

    fun parseNuGetGlobalPackagesOutput(output: String): List<Path> =
        output.lineSequence()
            .map(String::trim)
            .filter { it.startsWith("global-packages:", ignoreCase = true) }
            .map { it.substringAfter(':').trim().trim('"') }
            .filter(String::isNotEmpty)
            .map(Path::of)
            .toList()

    fun defaultGlobalPackagesRoot(
        environment: Map<String, String> = System.getenv(),
        userHome: String? = System.getProperty("user.home"),
    ): Path {
        environment["NUGET_PACKAGES"]
            ?.takeIf(String::isNotBlank)
            ?.let(Path::of)
            ?.let { return it }

        require(!userHome.isNullOrBlank()) {
            "Cannot resolve NuGet global-packages root because user.home is not set and NUGET_PACKAGES is empty."
        }
        return Path.of(userHome, ".nuget", "packages")
    }

    fun globalPackagesRoots(
        explicitRoots: List<Path> = emptyList(),
        nugetLocalsOutput: String? = null,
        environment: Map<String, String> = System.getenv(),
        userHome: String? = System.getProperty("user.home"),
    ): List<Path> {
        val roots = buildList {
            addAll(explicitRoots)
            addAll(nugetLocalsOutput.orEmpty().let(::parseNuGetGlobalPackagesOutput))
            add(defaultGlobalPackagesRoot(environment, userHome))
        }
        return roots
            .map { it.toAbsolutePath().normalize() }
            .distinctBy { nuGetCanonicalPathKey(it) }
    }

    fun packageRoot(
        identity: WinRTNuGetPackageIdentity,
        globalPackagesRoots: List<Path> = globalPackagesRoots(),
    ): Path {
        val packageDirectoryName = identity.normalizedPackageId.lowercase()
        val versionCandidates = listOf(identity.normalizedVersion, identity.normalizedVersion.lowercase()).distinct()
        for (root in globalPackagesRoots) {
            val packageRoot = root.resolve(packageDirectoryName)
            for (version in versionCandidates) {
                val candidate = packageRoot.resolve(version)
                if (candidate.isDirectory()) {
                    return nuGetCanonicalizePath(candidate)
                }
                // `nuget install -OutputDirectory` uses id.version, unlike the
                // global-packages cache's id/version layout.
                val installed = root.resolve("${identity.normalizedPackageId}.$version")
                if (installed.isDirectory()) {
                    return nuGetCanonicalizePath(installed)
                }
            }
        }
        throw IllegalArgumentException(
            "NuGet package ${identity.normalizedPackageId}@${identity.normalizedVersion} was not found in global packages roots: " +
                globalPackagesRoots.joinToString(),
        )
    }

    fun resolve(
        identity: WinRTNuGetPackageIdentity,
        globalPackagesRoots: List<Path> = globalPackagesRoots(),
    ): WinRTNuGetResolvedPackage {
        val root = packageRoot(identity, globalPackagesRoots)
        return resolvePackageRoot(root, identity)
    }

    fun resolvePackageRoot(
        packageRoot: Path,
        identityOverride: WinRTNuGetPackageIdentity? = null,
    ): WinRTNuGetResolvedPackage {
        val root = nuGetCanonicalizePath(packageRoot)
        val identity = identityOverride ?: packageIdentity(root)
        return WinRTNuGetResolvedPackage(
            identity = identity,
            packageRoot = root,
            nuspecPath = findNuspec(root),
            dependencies = dependencies(root),
        )
    }

    fun resolveClosure(
        rootIdentity: WinRTNuGetPackageIdentity,
        globalPackagesRoots: List<Path> = globalPackagesRoots(),
    ): List<WinRTNuGetResolvedPackage> =
        resolveClosures(listOf(rootIdentity to globalPackagesRoots))

    internal fun resolveClosures(
        roots: List<Pair<WinRTNuGetPackageIdentity, List<Path>>>,
    ): List<WinRTNuGetResolvedPackage> {
        // Seed every direct reference before its transitive dependencies, so a
        // package's minimum dependency cannot load a second, older SDK alongside
        // the application's explicitly selected SDK.
        val queue = ArrayDeque(roots.map { (identity, paths) ->
            NuGetPackageRequest(identity, isDependency = false, globalPackagesRoots = paths)
        })
        val visited = linkedSetOf<String>()
        val resolvedByPackageId = mutableMapOf<String, WinRTNuGetResolvedPackage>()
        val resolved = mutableListOf<WinRTNuGetResolvedPackage>()
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            val globalPackagesRoots = current.globalPackagesRoots
            val requestedPackageIdKey = current.identity.normalizedPackageId.lowercase()
            if (current.isDependency) {
                resolvedByPackageId[requestedPackageIdKey]?.let { selected ->
                    val constraint = NuGetVersionConstraint.parse(current.identity.version)
                    val selectedVersion = requireNotNull(NuGetVersion.parse(selected.identity.normalizedVersion)) {
                        "Selected NuGet package ${selected.identity.normalizedPackageId} has an invalid version " +
                            "${selected.identity.normalizedVersion}."
                    }
                    if (!constraint.accepts(selectedVersion)) {
                        val conflicting = resolveDependency(current.identity, globalPackagesRoots)
                        throw IllegalArgumentException(
                            "NuGet dependency closure selected conflicting versions of " +
                                "${current.identity.normalizedPackageId}: nearest version " +
                                "${selected.identity.normalizedVersion} at ${selected.packageRoot} and " +
                                "${conflicting.identity.normalizedVersion} at ${conflicting.packageRoot} for " +
                                "constraint ${current.identity.version}.",
                        )
                    }
                    continue
                }
            }
            val currentResolved = if (current.isDependency) {
                resolveDependency(current.identity, globalPackagesRoots)
            } else {
                resolve(current.identity, globalPackagesRoots)
            }
            val key = nuGetCanonicalPathKey(currentResolved.packageRoot)
            val packageIdKey = currentResolved.identity.normalizedPackageId.lowercase()
            val existing = resolvedByPackageId[packageIdKey]
            require(existing == null || nuGetCanonicalPathKey(existing.packageRoot) == key) {
                "NuGet dependency closure selected conflicting versions of ${currentResolved.identity.normalizedPackageId}: " +
                    "${existing!!.identity.normalizedVersion} at ${existing.packageRoot} and " +
                    "${currentResolved.identity.normalizedVersion} at ${currentResolved.packageRoot}."
            }
            resolvedByPackageId.putIfAbsent(packageIdKey, currentResolved)
            if (!visited.add(key)) {
                continue
            }
            resolved += currentResolved
            currentResolved.dependencies.forEach { dependency ->
                queue.add(NuGetPackageRequest(dependency, isDependency = true, globalPackagesRoots = globalPackagesRoots))
            }
        }
        return resolved
    }

    private fun resolveDependency(
        identity: WinRTNuGetPackageIdentity,
        globalPackagesRoots: List<Path>,
    ): WinRTNuGetResolvedPackage {
        val root = dependencyPackageRoot(identity, globalPackagesRoots)
        return resolvePackageRoot(root)
    }

    private fun dependencyPackageRoot(
        identity: WinRTNuGetPackageIdentity,
        globalPackagesRoots: List<Path>,
    ): Path {
        val constraint = NuGetVersionConstraint.parse(identity.version)
        val packageDirectoryName = identity.normalizedPackageId.lowercase()
        val candidates = globalPackagesRoots.flatMap { root ->
            val packageRoot = root.resolve(packageDirectoryName)
            val globalCandidates = if (!packageRoot.isDirectory()) {
                emptyList()
            } else {
                Files.list(packageRoot).use { versions ->
                    versions.iterator().asSequence()
                        .filter(Path::isDirectory)
                        .mapNotNull { path ->
                            NuGetVersion.parse(path.fileName.toString())?.let { version -> version to path }
                        }
                        .toList()
                }
            }
            val installedCandidates = if (!root.isDirectory()) emptyList() else {
                val prefix = "$packageDirectoryName."
                Files.list(root).use { entries ->
                    entries.iterator().asSequence()
                        .filter(Path::isDirectory)
                        .filter { it.fileName.toString().startsWith(prefix, ignoreCase = true) }
                        .mapNotNull { path ->
                            NuGetVersion.parse(path.fileName.toString().substring(prefix.length))
                                ?.let { version -> version to path }
                        }.toList()
                }
            }
            globalCandidates + installedCandidates
        }
        return candidates
            .filter { (version) -> constraint.accepts(version) }
            .minWithOrNull(compareBy<Pair<NuGetVersion, Path>> { it.first }.thenBy { it.second.toString() })
            ?.second
            ?.let(::nuGetCanonicalizePath)
            ?: throw IllegalArgumentException(
                "NuGet dependency ${identity.normalizedPackageId}@${identity.version} was not found in global packages roots: " +
                    globalPackagesRoots.joinToString(),
            )
    }

    fun dependencies(packageRoot: Path): List<WinRTNuGetPackageIdentity> {
        val document = readNuspec(packageRoot) ?: return emptyList()
        val dependencyNodes = document.getElementsByTagNameNS("*", "dependency")
            .takeIf { it.length > 0 }
            ?: document.getElementsByTagName("dependency")
        return buildList {
            for (index in 0 until dependencyNodes.length) {
                val element = dependencyNodes.item(index) as? org.w3c.dom.Element ?: continue
                val id = element.getAttribute("id").takeIf(String::isNotBlank) ?: continue
                val version = element.getAttribute("version").takeIf(String::isNotBlank) ?: continue
                add(WinRTNuGetPackageIdentity(id, version))
            }
        }.distinctBy { "${it.normalizedPackageId.lowercase()}:${it.normalizedVersion.lowercase()}" }
    }

    private data class NuGetPackageRequest(
        val identity: WinRTNuGetPackageIdentity,
        val isDependency: Boolean,
        val globalPackagesRoots: List<Path>,
    )

    private data class NuGetVersionConstraint(
        val lower: NuGetVersion?,
        val lowerInclusive: Boolean,
        val upper: NuGetVersion?,
        val upperInclusive: Boolean,
    ) {
        fun accepts(version: NuGetVersion): Boolean {
            if (lower != null) {
                val comparison = version.compareTo(lower)
                if (comparison < 0 || (comparison == 0 && !lowerInclusive)) {
                    return false
                }
            }
            if (upper != null) {
                val comparison = version.compareTo(upper)
                if (comparison > 0 || (comparison == 0 && !upperInclusive)) {
                    return false
                }
            }
            return true
        }

        companion object {
            fun parse(value: String): NuGetVersionConstraint {
                val trimmed = value.trim()
                if (',' !in trimmed) {
                    val exact = trimmed.startsWith("[") && trimmed.endsWith("]")
                    val version = NuGetVersion.parse(trimmed.trim('[', ']', '(', ')'))
                        ?: throw IllegalArgumentException("Unsupported NuGet dependency version constraint: $value")
                    return if (exact) {
                        NuGetVersionConstraint(version, true, version, true)
                    } else {
                        NuGetVersionConstraint(version, true, null, false)
                    }
                }

                require(
                    (trimmed.startsWith("[") || trimmed.startsWith("(")) &&
                        (trimmed.endsWith("]") || trimmed.endsWith(")")),
                ) {
                    "Unsupported NuGet dependency version constraint: $value"
                }
                val bounds = trimmed.substring(1, trimmed.length - 1).split(',', limit = 2)
                val lower = bounds[0].trim().takeIf(String::isNotEmpty)?.let(NuGetVersion::parse)
                val upper = bounds[1].trim().takeIf(String::isNotEmpty)?.let(NuGetVersion::parse)
                return NuGetVersionConstraint(
                    lower = lower,
                    lowerInclusive = trimmed.startsWith("["),
                    upper = upper,
                    upperInclusive = trimmed.endsWith("]"),
                )
            }
        }
    }

    private data class NuGetVersion(
        val release: List<Int>,
        val prerelease: List<String>,
    ) : Comparable<NuGetVersion> {
        override fun compareTo(other: NuGetVersion): Int {
            repeat(maxOf(release.size, other.release.size)) { index ->
                val comparison = (release.getOrNull(index) ?: 0).compareTo(other.release.getOrNull(index) ?: 0)
                if (comparison != 0) {
                    return comparison
                }
            }
            if (prerelease.isEmpty() || other.prerelease.isEmpty()) {
                return when {
                    prerelease.isEmpty() && other.prerelease.isNotEmpty() -> 1
                    prerelease.isNotEmpty() && other.prerelease.isEmpty() -> -1
                    else -> 0
                }
            }
            repeat(maxOf(prerelease.size, other.prerelease.size)) { index ->
                val left = prerelease.getOrNull(index) ?: return -1
                val right = other.prerelease.getOrNull(index) ?: return 1
                val leftNumber = left.toIntOrNull()
                val rightNumber = right.toIntOrNull()
                val comparison = when {
                    leftNumber != null && rightNumber != null -> leftNumber.compareTo(rightNumber)
                    leftNumber != null -> -1
                    rightNumber != null -> 1
                    else -> left.compareTo(right, ignoreCase = true)
                }
                if (comparison != 0) {
                    return comparison
                }
            }
            return 0
        }

        companion object {
            fun parse(value: String): NuGetVersion? {
                val versionAndPrerelease = value.substringBefore('+').split('-', limit = 2)
                val release = versionAndPrerelease[0]
                    .split('.')
                    .map { it.toIntOrNull() ?: return null }
                if (release.isEmpty()) {
                    return null
                }
                val prerelease = versionAndPrerelease.getOrNull(1)
                    ?.split('.', '-')
                    ?.filter(String::isNotEmpty)
                    .orEmpty()
                return NuGetVersion(release, prerelease)
            }
        }
    }

    /** Reads the package's declared identity, including nonstandard local cache layouts. */
    fun packageIdentity(packageRoot: Path): WinRTNuGetPackageIdentity {
        val document = readNuspec(packageRoot) ?: return packageIdentityFromInstallDirectory(packageRoot)
        val metadataNodes = document.getElementsByTagNameNS("*", "metadata")
            .takeIf { it.length > 0 }
            ?: document.getElementsByTagName("metadata")
        val metadata = (0 until metadataNodes.length)
            .mapNotNull { metadataNodes.item(it) as? org.w3c.dom.Element }
            .firstOrNull()
            ?: throw IllegalArgumentException("NuGet package '$packageRoot' has no metadata node in its nuspec.")
        return WinRTNuGetPackageIdentity(
            packageId = metadata.childText("id"),
            version = metadata.childText("version"),
        )
    }

    private fun packageIdentityFromInstallDirectory(packageRoot: Path): WinRTNuGetPackageIdentity {
        val packageName = Files.list(packageRoot).use { stream ->
            stream.asSequence()
                .filter { it.isRegularFile() }
                .map { it.fileName.toString() }
                .firstOrNull { it.endsWith(".nupkg", ignoreCase = true) }
                ?.removeSuffix(".nupkg")
        } ?: packageRoot.fileName.toString()
        return parsePackageIdentityFromInstallName(packageName)
            ?: throw IllegalArgumentException("NuGet package root '$packageRoot' does not contain a .nuspec file and its directory name is not '<id>.<version>'.")
    }

    internal fun parsePackageIdentityFromInstallName(packageName: String): WinRTNuGetPackageIdentity? {
        val versionPattern = Regex("""^[0-9]+(?:\.[0-9]+){1,3}(?:[-+][A-Za-z0-9.-]+)?$""")
        return packageName.indices
            .asSequence()
            .filter { packageName[it] == '.' && it > 0 && it < packageName.lastIndex }
            .mapNotNull { separator ->
                val packageId = packageName.substring(0, separator)
                val version = packageName.substring(separator + 1)
                if (versionPattern.matches(version)) {
                    WinRTNuGetPackageIdentity(packageId, version)
                } else {
                    null
                }
            }
            .firstOrNull()
    }

    private fun findNuspec(packageRoot: Path): Path? =
        Files.list(packageRoot).use { stream ->
            stream.asSequence()
                .filter { it.isRegularFile() }
                .firstOrNull { it.name.endsWith(".nuspec", ignoreCase = true) }
        }

    private fun readNuspec(packageRoot: Path): org.w3c.dom.Document? {
        val builder = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder()
        findNuspec(packageRoot)?.let { return builder.parse(it.toFile()) }
        // NuGet install keeps the manifest inside the package archive. Consume
        // the same dependency manifest as restore rather than assuming a leaf package.
        val archive = Files.list(packageRoot).use { files ->
            files.asSequence().filter { it.isRegularFile() }
                .firstOrNull { it.name.endsWith(".nupkg", ignoreCase = true) }
        } ?: return null
        return ZipFile(archive.toFile()).use { zip ->
            val manifest = zip.entries().asSequence().firstOrNull {
                !it.isDirectory && '/' !in it.name && it.name.endsWith(".nuspec", ignoreCase = true)
            } ?: return@use null
            zip.getInputStream(manifest).use(builder::parse)
        }
    }

    private fun nuGetCanonicalizePath(path: Path): Path =
        runCatching { path.toAbsolutePath().normalize().toRealPath() }
            .getOrElse { runCatching { path.toAbsolutePath().normalize() }.getOrElse { path.normalize() } }

    private fun nuGetCanonicalPathKey(path: Path): String =
        nuGetCanonicalizePath(path).toString().let { value ->
            if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) value.lowercase() else value
        }
}

private fun org.w3c.dom.Element.childText(name: String): String {
    val nodes = getElementsByTagNameNS("*", name)
        .takeIf { it.length > 0 }
        ?: getElementsByTagName(name)
    for (index in 0 until nodes.length) {
        val element = nodes.item(index) as? org.w3c.dom.Element ?: continue
        return element.textContent.trim().takeIf(String::isNotEmpty)
            ?: throw IllegalArgumentException("NuGet nuspec <$name> must not be blank.")
    }
    throw IllegalArgumentException("NuGet nuspec is missing <$name>.")
}

enum class WinRTPackageAssetKind {
    Winmd,
    Resource,
    Native,
    Other,
}

data class WinRTPackageAsset(
    val packagePath: Path,
    val relativePath: String,
    val kind: WinRTPackageAssetKind,
    val extractedPath: Path? = null,
)

enum class WinRTMetadataSourceKind {
    Path,
    LocalMachine,
    WindowsSdk,
    NuGetPackage,
}

data class WinRTResolvedMetadataFile(
    val file: Path,
    val sourceKind: WinRTMetadataSourceKind,
    val sourceDescription: String,
)

@Serializable
data class WinRTWindowsSdkContract(
    val name: String,
    val version: String,
) {
    val majorVersion: Int
        get() = contractVersionComponents(version)?.first()
            ?: throw IllegalArgumentException("Invalid Windows SDK API contract version '$version' for '$name'.")

    fun normalized(): WinRTWindowsSdkContract {
        val normalizedName = name.trim()
        val normalizedVersion = version.trim()
        require(normalizedName.isNotEmpty()) {
            "Windows SDK API contract name cannot be blank."
        }
        require(contractVersionComponents(normalizedVersion) != null) {
            "Invalid Windows SDK API contract version '$version' for '$normalizedName'."
        }
        return copy(name = normalizedName, version = normalizedVersion)
    }
}

@Serializable
data class WinRTWindowsSdkSelection(
    val version: String,
    val contracts: List<WinRTWindowsSdkContract>,
) {
    fun contractMajorVersion(name: String): Int? = contracts
        .asSequence()
        .filter { contract -> contract.name == name }
        .maxOfOrNull(WinRTWindowsSdkContract::majorVersion)

    fun normalized(): WinRTWindowsSdkSelection = copy(
        version = version.trim(),
        contracts = contracts
            .map(WinRTWindowsSdkContract::normalized)
            .distinct()
            .sortedWith(compareBy(WinRTWindowsSdkContract::name, WinRTWindowsSdkContract::version)),
    )
}

data class WinRTMetadataCache(
    val files: List<Path>,
    val resolvedFiles: List<WinRTResolvedMetadataFile> = files.map {
        WinRTResolvedMetadataFile(
            file = it,
            sourceKind = WinRTMetadataSourceKind.Path,
            sourceDescription = it.toString(),
        )
    },
    val packageAssets: List<WinRTPackageAsset> = emptyList(),
    val windowsSdkSelections: List<WinRTWindowsSdkSelection> = emptyList(),
) {
    fun load(): WinRTMetadataModel = loadParsedModel()

    /** Loads the normalized model from a content-keyed persistent cache when possible. */
    fun load(modelCacheDirectory: Path): WinRTMetadataModel {
        val cacheFile = modelCacheDirectory.resolve(
            "${WinRTMetadataModelCodec.cacheKey(files)}.json",
        )
        if (Files.isRegularFile(cacheFile)) {
            runCatching { WinRTMetadataModelCodec.read(cacheFile) }
                .onSuccess { cached ->
                    // The codec already normalized and resolved layouts. Do not
                    // copy away that snapshot for an unchanged SDK selection.
                    return if (cached.windowsSdkSelections == windowsSdkSelections) cached
                        else cached.copy(windowsSdkSelections = windowsSdkSelections).normalized()
                }
                .onFailure { Files.deleteIfExists(cacheFile) }
        }

        val model = loadParsedModel()
        WinRTMetadataModelCodec.writeAtomic(cacheFile, model.copy(windowsSdkSelections = emptyList()))
        return model
    }

    private fun loadParsedModel(): WinRTMetadataModel = WinRTMetadataLoader.loadDiscoveredFiles(files)
        .copy(windowsSdkSelections = windowsSdkSelections)
        .normalized()
}

object WinRTMetadataSourceResolver {
    fun resolve(sources: List<WinRTMetadataSource>): WinRTMetadataCache {
        val packageReferences = sources.filterIsInstance<WinRTMetadataSource.NuGetPackageReference>()
        val packages = WinRTNuGetPackageResolver.resolveClosures(packageReferences.map { source ->
            WinRTNuGetPackageIdentity(source.packageId, source.version) to
                WinRTNuGetPackageResolver.globalPackagesRoots(explicitRoots = source.globalPackagesRoots)
        })
        val resolvedSources = sources.filterNot { it is WinRTMetadataSource.NuGetPackageReference }.map(::resolveSource) +
            packages.map { resolveNuGetPackageDirectory(it.packageRoot) }
        val seenFiles = linkedSetOf<String>()
        val resolvedFiles = resolvedSources
            .asSequence()
            .flatMap { source ->
                source.files
                    .asSequence()
                    .map { resolved -> resolved.copy(file = canonicalizePath(resolved.file)) }
                    .sortedBy { resolved -> canonicalPathKey(resolved.file) }
            }
            .map { resolved -> resolved.copy(file = canonicalizePath(resolved.file)) }
            .filter { resolved -> seenFiles.add(canonicalPathKey(resolved.file)) }
            .toList()
        val files = resolvedFiles.map(WinRTResolvedMetadataFile::file)
        val packageAssets = resolvedSources
            .flatMap(ResolvedMetadataSource::packageAssets)
            .distinctBy { asset -> "${canonicalPathKey(asset.packagePath)}:${asset.relativePath}" }
            .sortedWith(compareBy({ canonicalPathKey(it.packagePath) }, { it.relativePath }))
        val windowsSdkSelections = resolvedSources
            .flatMap(ResolvedMetadataSource::windowsSdkSelections)
            .map(WinRTWindowsSdkSelection::normalized)
            .distinct()
            .sortedWith { left, right -> compareWindowsSdkVersions(left.version, right.version) }
        return WinRTMetadataCache(files, resolvedFiles, packageAssets, windowsSdkSelections)
    }

    fun resolve(vararg sources: WinRTMetadataSource): WinRTMetadataCache = resolve(sources.toList())

    internal fun resolvePathInputs(paths: List<Path>): WinRTMetadataCache =
        resolve(paths.map(WinRTMetadataSource::path))

    private fun resolveSource(source: WinRTMetadataSource): ResolvedMetadataSource = when (source) {
        WinRTMetadataSource.LocalMachine -> ResolvedMetadataSource(
            localWinMetadataFiles().map { file ->
                WinRTResolvedMetadataFile(file, WinRTMetadataSourceKind.LocalMachine, "local")
            },
        )
        is WinRTMetadataSource.PathSource -> ResolvedMetadataSource(
            discoverPathSource(source.path).map { file ->
                WinRTResolvedMetadataFile(file, WinRTMetadataSourceKind.Path, source.path.toString())
            },
        )
        is WinRTMetadataSource.WindowsSdk -> resolveWindowsSdk(source)
        is WinRTMetadataSource.NuGetPackage -> resolveNuGetPackage(source.packagePath)
        is WinRTMetadataSource.NuGetPackageReference -> resolveNuGetPackageReference(source)
    }

    private fun resolveWindowsSdk(source: WinRTMetadataSource.WindowsSdk): ResolvedMetadataSource {
        val metadata = windowsSdkMetadata(source)
        return ResolvedMetadataSource(
            files = metadata.files.map { file ->
                WinRTResolvedMetadataFile(
                    file = file,
                    sourceKind = WinRTMetadataSourceKind.WindowsSdk,
                    sourceDescription = buildString {
                        append("sdk")
                        append(":").append(metadata.selection.version)
                        if (source.includeExtensions) append("+")
                    },
                )
            },
            windowsSdkSelections = listOf(metadata.selection),
        )
    }

    private fun discoverPathSource(path: Path): List<Path> = when {
        path.isDirectory() -> Files.list(path).use { stream ->
            stream.asSequence()
                .filter(Files::isRegularFile)
                .filter(::looksLikeCliMetadataCandidate)
                .toList()
        }

        path.isRegularFile() -> listOf(path)
        else -> throw IllegalArgumentException("Metadata path '$path' is not a file or directory.")
    }

    private fun localWinMetadataFiles(): List<Path> {
        val windir = System.getenv("windir") ?: System.getenv("WINDIR")
            ?: throw IllegalArgumentException("Cannot resolve 'local' metadata source because WINDIR is not set.")
        val metadataDirectory = Path.of(
            windir,
            if (is64BitProcess()) "System32" else "SysNative",
            "WinMetadata",
        )
        return discoverPathSource(metadataDirectory)
    }

    private fun windowsSdkMetadata(source: WinRTMetadataSource.WindowsSdk): ResolvedWindowsSdkMetadata {
        val (sdkRoot, version) = source.sdkRoot?.let { root ->
            root to (source.version ?: latestWindowsSdkVersion(root))
        } ?: locateWindowsSdkRoot(source.discoveryMode, source.version, source.registryRoots)
        val files = linkedSetOf<Path>()
        val platformXml = sdkRoot.resolve("Platforms").resolve("UAP").resolve(version).resolve("Platform.xml")
        val platformContracts = readApiContracts(platformXml)
        addFilesFromApiContracts(files, sdkRoot, version, platformXml, platformContracts)

        if (source.includeExtensions) {
            val extensionSdks = sdkRoot.resolve("Extension SDKs")
            if (extensionSdks.isDirectory()) {
                Files.list(extensionSdks).use { stream ->
                    stream.asSequence()
                        .map { it.resolve(version).resolve("SDKManifest.xml") }
                        .filter { it.isRegularFile() }
                        .sortedWith(compareBy { canonicalPathKey(it) })
                        .forEach { manifest ->
                            addFilesFromApiContracts(
                                files = files,
                                sdkRoot = sdkRoot,
                                sdkVersion = version,
                                xmlPath = manifest,
                                contracts = readApiContracts(manifest),
                            )
                        }
                }
            }
        }

        return ResolvedWindowsSdkMetadata(
            files = files.toList(),
            selection = WinRTWindowsSdkSelection(version, platformContracts).normalized(),
        )
    }

    private fun resolveNuGetPackage(packagePath: Path): ResolvedMetadataSource {
        val canonicalPackagePath = canonicalizePath(packagePath)
        return when {
            canonicalPackagePath.isDirectory() -> resolveNuGetPackageDirectory(canonicalPackagePath)
            canonicalPackagePath.isRegularFile() && canonicalPackagePath.name.endsWith(".nupkg", ignoreCase = true) ->
                resolveNuGetPackageArchive(canonicalPackagePath)
            else -> throw IllegalArgumentException("NuGet package '$packagePath' is not a package directory or .nupkg file.")
        }
    }

    private fun resolveNuGetPackageReference(source: WinRTMetadataSource.NuGetPackageReference): ResolvedMetadataSource {
        val packages = WinRTNuGetPackageResolver.resolveClosure(
            rootIdentity = WinRTNuGetPackageIdentity(source.packageId, source.version),
            globalPackagesRoots = WinRTNuGetPackageResolver.globalPackagesRoots(explicitRoots = source.globalPackagesRoots),
        )
        return packages
            .map { resolved -> resolveNuGetPackageDirectory(resolved.packageRoot) }
            .fold(ResolvedMetadataSource(emptyList())) { left, right ->
                ResolvedMetadataSource(
                    files = left.files + right.files,
                    packageAssets = left.packageAssets + right.packageAssets,
                )
            }
    }

    private fun resolveNuGetPackageDirectory(packagePath: Path): ResolvedMetadataSource {
        val assets = Files.walk(packagePath).use { stream ->
            stream.asSequence()
                .filter(Files::isRegularFile)
                .map { file ->
                    WinRTPackageAsset(
                        packagePath = packagePath,
                        relativePath = packagePath.relativize(file).toString().replace('\\', '/'),
                        kind = packageAssetKind(file.name),
                        extractedPath = file,
                    )
                }
                .toList()
        }
        return ResolvedMetadataSource(
            files = assets.filter { it.kind == WinRTPackageAssetKind.Winmd }.mapNotNull { asset ->
                asset.extractedPath?.let {
                    WinRTResolvedMetadataFile(it, WinRTMetadataSourceKind.NuGetPackage, packagePath.toString())
                }
            },
            packageAssets = assets,
        )
    }

    private fun resolveNuGetPackageArchive(packagePath: Path): ResolvedMetadataSource {
        val extractRoot = Files.createTempDirectory("kotlin-winrt-nuget-")
        val assets = ZipFile(packagePath.toFile()).use { zip ->
            zip.entries().asSequence()
                .filterNot { it.isDirectory }
                .map { entry ->
                    val kind = packageAssetKind(entry.name)
                    val extractedPath = extractRoot.resolve(entry.name).normalize()
                    require(extractedPath.startsWith(extractRoot)) {
                        "NuGet package '$packagePath' contains an invalid relative path '${entry.name}'."
                    }
                    extractedPath.parent?.createDirectories()
                    extractedPath.writeBytes(zip.getInputStream(entry).use { it.readAllBytes() })
                    WinRTPackageAsset(
                        packagePath = packagePath,
                        relativePath = entry.name,
                        kind = kind,
                        extractedPath = extractedPath,
                    )
                }
                .toList()
        }
        return ResolvedMetadataSource(
            files = assets.filter { it.kind == WinRTPackageAssetKind.Winmd }.mapNotNull { asset ->
                asset.extractedPath?.let {
                    WinRTResolvedMetadataFile(it, WinRTMetadataSourceKind.NuGetPackage, packagePath.toString())
                }
            },
            packageAssets = assets,
        )
    }

    private fun packageAssetKind(path: String): WinRTPackageAssetKind {
        val normalized = path.replace('\\', '/').lowercase()
        return when {
            normalized.endsWith(".winmd") -> WinRTPackageAssetKind.Winmd
            normalized.startsWith("resources/") ||
                normalized.contains("/resources/") ||
                normalized.contains(".resources/") ||
                normalized.endsWith(".pri") ||
                normalized.endsWith(".xbf") ||
                normalized.endsWith(".resw") ->
                WinRTPackageAssetKind.Resource
            normalized.startsWith("runtimes/") || normalized.endsWith(".dll") -> WinRTPackageAssetKind.Native
            else -> WinRTPackageAssetKind.Other
        }
    }

    private fun locateWindowsSdkRoot(
        discoveryMode: WinRTWindowsSdkDiscoveryMode,
        requestedVersion: String?,
        suppliedRegistryRoots: List<Path>?,
    ): Pair<Path, String> {
        if (discoveryMode == WinRTWindowsSdkDiscoveryMode.WindowsHostRegistry) {
            throw IllegalArgumentException(
                "Windows SDK registry/module-version discovery is a Windows-host integration boundary; provide sdkRoot or use EnvironmentOrDefaultRoot discovery.",
            )
        }

        val version = requestedVersion?.takeIf(String::isNotBlank)
        val registryRoots = suppliedRegistryRoots ?: WindowsSdkRootDiscovery.readRegistryKitsRoots().map(Path::of)
        WindowsSdkRootDiscovery.candidateRoots(registryRoots = registryRoots.map(Path::toString)).forEach { root ->
            if (!root.isDirectory()) {
                return@forEach
            }
            if (version != null) {
                if (root.resolve("Platforms").resolve("UAP").resolve(version).resolve("Platform.xml").isRegularFile()) {
                    return root to version
                }
            } else {
                latestWindowsSdkVersionOrNull(root)?.let { return root to it }
            }
        }
        throw IllegalArgumentException(
            "Could not find the Windows SDK root. Install Windows Kits 10 or set ${WindowsSdkRootDiscovery.environmentVariable} for a custom SDK location.",
        )
    }

    private fun latestWindowsSdkVersionOrNull(sdkRoot: Path): String? =
        runCatching { latestWindowsSdkVersion(sdkRoot) }.getOrNull()

    private fun latestWindowsSdkVersion(sdkRoot: Path): String {
        val platforms = sdkRoot.resolve("Platforms").resolve("UAP")
        if (!platforms.isDirectory()) {
            throw IllegalArgumentException("Could not find Windows SDK UAP platforms under $platforms.")
        }
        return Files.list(platforms).use { stream ->
            stream.asSequence()
                .filter { it.resolve("Platform.xml").isRegularFile() }
                .map { it.name }
                .filter { WINDOWS_SDK_VERSION.matches(it) }
                .sortedWith(::compareWindowsSdkVersions)
                .lastOrNull()
        } ?: throw IllegalArgumentException("Could not find a Windows SDK version with Platform.xml under $platforms.")
    }

    private fun readApiContracts(xmlPath: Path): List<WinRTWindowsSdkContract> {
        if (!xmlPath.isRegularFile()) {
            throw IllegalArgumentException("Could not read the Windows SDK metadata contract file at $xmlPath.")
        }
        val documentBuilder = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder()
        val document = documentBuilder.parse(xmlPath.toFile())
        val apiContracts = document.getElementsByTagNameNS("*", "ApiContract")
            .takeIf { it.length > 0 }
            ?: document.getElementsByTagName("ApiContract")
        val contracts = mutableListOf<WinRTWindowsSdkContract>()
        for (index in 0 until apiContracts.length) {
            val node = apiContracts.item(index)
            val attributes = node.attributes
            val name = attributes.getNamedItem("name")?.nodeValue
                ?: throw IllegalArgumentException("ApiContract in $xmlPath is missing a name attribute.")
            val version = attributes.getNamedItem("version")?.nodeValue
                ?: throw IllegalArgumentException("ApiContract '$name' in $xmlPath is missing a version attribute.")
            val contract = runCatching {
                WinRTWindowsSdkContract(name, version).normalized()
            }.getOrElse { failure ->
                throw IllegalArgumentException(
                    "ApiContract '$name' in $xmlPath has invalid version '$version'.",
                    failure,
                )
            }
            contracts += contract
        }
        return contracts
            .distinct()
            .sortedWith(compareBy(WinRTWindowsSdkContract::name, WinRTWindowsSdkContract::version))
    }

    private fun addFilesFromApiContracts(
        files: MutableSet<Path>,
        sdkRoot: Path,
        sdkVersion: String,
        xmlPath: Path,
        contracts: List<WinRTWindowsSdkContract>,
    ) {
        contracts.forEach { contract ->
            val file = sdkRoot
                .resolve("References")
                .resolve(sdkVersion)
                .resolve(contract.name)
                .resolve(contract.version)
                .resolve("${contract.name}.winmd")
            if (!file.isRegularFile()) {
                throw IllegalArgumentException("ApiContract '${contract.name}' in $xmlPath references missing WinMD $file.")
            }
            files.add(file)
        }
    }

    internal fun looksLikeCliMetadataCandidate(path: Path): Boolean =
        path.name.substringAfterLast('.', missingDelimiterValue = "").lowercase() in setOf("winmd", "dll", "exe")

    internal fun canonicalizePath(path: Path): Path =
        runCatching { path.toAbsolutePath().normalize().toRealPath() }
            .getOrElse { runCatching { path.toAbsolutePath().normalize() }.getOrElse { path.normalize() } }

    internal fun canonicalPathKey(path: Path): String =
        canonicalizePath(path).toString().let { value ->
            if (isWindows()) value.lowercase() else value
        }

    private fun is64BitProcess(): Boolean =
        System.getProperty("os.arch").contains("64")

    private fun isWindows(): Boolean =
        System.getProperty("os.name").startsWith("Windows", ignoreCase = true)

    private val WINDOWS_SDK_VERSION = Regex("""\d+\.\d+\.\d+\.\d+""")
}

private data class ResolvedMetadataSource(
    val files: List<WinRTResolvedMetadataFile>,
    val packageAssets: List<WinRTPackageAsset> = emptyList(),
    val windowsSdkSelections: List<WinRTWindowsSdkSelection> = emptyList(),
)

private data class ResolvedWindowsSdkMetadata(
    val files: List<Path>,
    val selection: WinRTWindowsSdkSelection,
)

private fun contractVersionComponents(version: String): List<Int>? {
    val components = version.trim().split('.')
    if (components.size != 4) {
        return null
    }
    val numbers = components.map { component -> component.toIntOrNull() ?: return null }
    return numbers.takeIf { values -> values.first() > 0 && values.drop(1).all { it >= 0 } }
}

internal fun compareWindowsSdkVersions(left: String, right: String): Int {
    val leftParts = left.split('.').map(String::toInt)
    val rightParts = right.split('.').map(String::toInt)
    for (index in 0 until maxOf(leftParts.size, rightParts.size)) {
        val comparison = leftParts.getOrElse(index) { 0 }.compareTo(rightParts.getOrElse(index) { 0 })
        if (comparison != 0) {
            return comparison
        }
    }
    return 0
}
