package io.github.composefluent.windows.toolkit.gradle

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import org.w3c.dom.Element

internal object ProjectPriManifestSupport {
    fun defaultLanguage(explicitLanguage: String, manifests: Iterable<File>): String =
        explicitLanguage.ifBlank {
            manifests.asSequence()
                .mapNotNull { file -> readManifestDefaultLanguage(file.toPath()) }
                .firstOrNull()
                ?: "en-US"
        }

    fun indexName(explicitIndexName: String, fallbackIndexName: String, manifests: Iterable<File>): String =
        explicitIndexName.ifBlank {
            manifests.asSequence()
                .mapNotNull { file -> readManifestIdentityName(file.toPath()) }
                .firstOrNull()
                ?: fallbackIndexName.ifBlank { "Application" }
        }

    fun makePriDefaultQualifier(language: String, qualifiers: Iterable<String>): String =
        (listOf("lang-$language") + qualifiers.filter(String::isNotBlank)).joinToString("_")

    fun fullIndexDefaultQualifiers(language: String, qualifiers: Iterable<String>): List<Pair<String, String>> {
        val qualifierValues = qualifiers
            .mapNotNull { qualifier ->
                val normalized = qualifier.trim()
                val separator = normalized.indexOf('-')
                if (separator <= 0) null else normalized.substring(0, separator).lowercase() to normalized.substring(separator + 1)
            }
            .toMap()
        return listOf(
            "Language" to language,
            "Contrast" to (qualifierValues["contrast"] ?: "standard"),
            "Scale" to (qualifierValues["scale"] ?: "100"),
            "HomeRegion" to (qualifierValues["homeregion"] ?: "001"),
            "TargetSize" to (qualifierValues["targetsize"] ?: "256"),
            "LayoutDirection" to (qualifierValues["layoutdirection"] ?: "LTR"),
            "DXFeatureLevel" to (qualifierValues["dxfeaturelevel"] ?: "DX9"),
            "Configuration" to (qualifierValues["configuration"] ?: ""),
            "AlternateForm" to (qualifierValues["alternateform"] ?: ""),
            "Platform" to (qualifierValues["platform"] ?: "UAP"),
        )
    }

    fun validatePackageManifest(manifest: Path): List<String> {
        if (!manifest.isRegularFile()) {
            return listOf("manifest file does not exist: $manifest")
        }
        val document = readXmlDocument(manifest) ?: return listOf("manifest XML could not be parsed: $manifest")
        return validatePackageManifestDocument(document)
    }

    /** Same validation for an unsaved IDE document; no temporary source overwrite. */
    fun validatePackageManifestText(text: String): List<String> {
        val document = runCatching {
            secureDocumentBuilderFactory().newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(text)))
        }.getOrNull() ?: return listOf("manifest XML could not be parsed")
        return validatePackageManifestDocument(document)
    }

    /** WinApp writes each referenced image and its qualified variants relative to this manifest. */
    fun requireSafeVisualAssetPaths(manifest: Path) {
        val document = requireNotNull(readXmlDocument(manifest)) { "Cannot read visual asset manifest $manifest." }
        fun checkPath(value: String) {
            if (value.isBlank()) return
            val relative = value.toSafeRelativePath("Manifest artwork")
            require(relative.root == null && ':' !in value && relative.toString().isNotEmpty()) {
                "Manifest artwork must name a file inside the package: $value"
            }
        }
        val elements = document.getElementsByTagName("*")
        for (index in 0 until elements.length) {
            val element = elements.item(index) as Element
            when (element.localName) {
                "Logo" -> if (element.parentNode.localName == "Properties") checkPath(element.textContent)
                "VisualElements", "DefaultTile" -> for (i in 0 until element.attributes.length) {
                    val attr = element.attributes.item(i)
                    if (attr.nodeName.lowercase() in WINAPP_IMAGE_ATTRIBUTES) checkPath(attr.nodeValue)
                }
                "SplashScreen" -> checkPath(element.getAttribute("Image"))
                "LockScreen" -> checkPath(element.getAttribute("BadgeLogo"))
            }
        }
    }

    private fun validatePackageManifestDocument(document: org.w3c.dom.Document): List<String> {
        val errors = mutableListOf<String>()
        val root = document.documentElement
        if (root == null || !root.localName.equals("Package", ignoreCase = true)) {
            errors += "manifest root element must be Package"
        }
        val identity = document.getElementsByTagNameNS("*", "Identity").item(0)
        if (identity == null) {
            errors += "manifest must contain an Identity element"
        } else {
            val attributes = identity.attributes
            val name = attributes?.getNamedItem("Name")?.nodeValue?.trim().orEmpty()
            val publisher = attributes?.getNamedItem("Publisher")?.nodeValue?.trim().orEmpty()
            val version = attributes?.getNamedItem("Version")?.nodeValue?.trim().orEmpty()
            if (name.isBlank()) {
                errors += "manifest Identity must declare Name"
            }
            if (publisher.isBlank()) {
                errors += "manifest Identity must declare Publisher"
            }
            if (version.isBlank()) {
                errors += "manifest Identity must declare Version"
            } else if (!APPX_VERSION.matches(version)) {
                errors += "manifest Identity Version must use four numeric components"
            }
        }
        val properties = document.getElementsByTagNameNS("*", "Properties").item(0)
        if (properties == null) {
            errors += "manifest must contain a Properties element"
        } else {
            val propertyElement = properties as? Element
            listOf("DisplayName", "PublisherDisplayName", "Logo").forEach { elementName ->
                if (propertyElement?.childElements(elementName)?.firstOrNull()?.textContent?.trim().isNullOrBlank()) {
                    errors += "manifest Properties must declare $elementName"
                }
            }
        }
        val applications = document.getElementsByTagNameNS("*", "Applications").item(0)
        if (applications == null) {
            errors += "manifest must contain an Applications element"
        } else {
            val applicationElements = applications.childElements("Application")
            if (applicationElements.isEmpty()) {
                errors += "manifest Applications must contain at least one Application element"
            }
            applicationElements.forEachIndexed { index, application ->
                val prefix = "manifest Application[$index]"
                val id = application.getAttribute("Id").trim()
                val executable = application.getAttribute("Executable").trim()
                val entryPoint = application.getAttribute("EntryPoint").trim()
                if (id.isBlank()) {
                    errors += "$prefix must declare Id"
                }
                if (executable.isBlank()) {
                    errors += "$prefix must declare Executable"
                }
                if (entryPoint.isBlank()) {
                    errors += "$prefix must declare EntryPoint"
                }
                val visualElementList = application.childElements("VisualElements")
                if (visualElementList.isEmpty()) {
                    errors += "$prefix must contain a VisualElements element"
                }
                visualElementList.forEach { visualElements ->
                    listOf("DisplayName", "Description", "BackgroundColor", "Square150x150Logo", "Square44x44Logo")
                        .forEach { attribute ->
                            if (visualElements.getAttribute(attribute).trim().isBlank()) {
                                errors += "$prefix VisualElements must declare $attribute"
                            }
                        }
                }
            }
        }
        return errors
    }

    fun validatePackageManifestPayload(
        manifest: Path,
        packageRoot: Path,
        deferredReferences: Set<Path> = emptySet(),
    ): List<String> {
        val document = readXmlDocument(manifest) ?: return listOf("manifest XML could not be parsed: $manifest")
        val errors = mutableListOf<String>()
        val properties = document.getElementsByTagNameNS("*", "Properties").item(0) as? Element
        val logo = properties?.childElements("Logo")?.firstOrNull()?.textContent?.trim().orEmpty()
        if (logo.isNotBlank()) {
            validatePackageFileReference(
                packageRoot = packageRoot,
                reference = logo,
                label = "manifest Properties Logo",
                allowResourceCandidates = true,
                deferredReferences = deferredReferences,
                errors = errors,
            )
        }
        val applications = document.getElementsByTagNameNS("*", "Applications").item(0) ?: return errors
        applications.childElements("Application").forEachIndexed { index, application ->
            val prefix = "manifest Application[$index]"
            val executable = application.getAttribute("Executable").trim()
            if (executable.isNotBlank()) {
                validatePackageFileReference(
                    packageRoot = packageRoot,
                    reference = executable,
                    label = "$prefix Executable",
                    allowResourceCandidates = false,
                    deferredReferences = deferredReferences,
                    errors = errors,
                )
            }
            application.childElements("VisualElements").forEach { visualElements ->
                VISUAL_ASSET_ATTRIBUTES.forEach { attribute ->
                    val reference = visualElements.getAttribute(attribute).trim()
                    if (reference.isNotBlank()) {
                        validatePackageFileReference(
                            packageRoot = packageRoot,
                            reference = reference,
                            label = "$prefix VisualElements $attribute",
                            allowResourceCandidates = true,
                            deferredReferences = deferredReferences,
                            errors = errors,
                        )
                    }
                }
            }
        }
        return errors
    }

    private fun readManifestDefaultLanguage(manifest: Path): String? {
        if (!manifest.isRegularFile()) return null
        val document = readXmlDocument(manifest) ?: return null
        val resources = document.getElementsByTagNameNS("*", "Resource")
        return (0 until resources.length).asSequence()
            .mapNotNull { index -> resources.item(index)?.attributes?.getNamedItem("Language")?.nodeValue?.trim() }
            .firstOrNull { it.isNotBlank() && !it.equals("x-generate", ignoreCase = true) }
    }

    private fun readManifestIdentityName(manifest: Path): String? {
        if (!manifest.isRegularFile()) return null
        val document = readXmlDocument(manifest) ?: return null
        val identities = document.getElementsByTagNameNS("*", "Identity")
        return (0 until identities.length).asSequence()
            .mapNotNull { index -> identities.item(index)?.attributes?.getNamedItem("Name")?.nodeValue?.trim() }
            .firstOrNull { it.isNotBlank() }
    }

    private fun readXmlDocument(path: Path) = runCatching {
        secureDocumentBuilderFactory().newDocumentBuilder().parse(path.toFile())
    }.getOrNull()

    private fun secureDocumentBuilderFactory() = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            runCatching { setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "") }
            runCatching { setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "") }
        }

    private fun org.w3c.dom.Node.childElements(localName: String): List<Element> =
        (0 until childNodes.length)
            .asSequence()
            .map { childNodes.item(it) }
            .filterIsInstance<Element>()
            .filter { it.localName.equals(localName, ignoreCase = true) }
            .toList()

    private fun validatePackageFileReference(
        packageRoot: Path,
        reference: String,
        label: String,
        allowResourceCandidates: Boolean,
        deferredReferences: Set<Path>,
        errors: MutableList<String>,
    ) {
        val relative = runCatching { reference.toSafeRelativePath(label) }.getOrElse { exception ->
            errors += exception.message ?: "$label must be a relative package file path: $reference"
            return
        }
        val target = packageRoot.resolve(relative).normalize()
        if (target.isRegularFile()) return
        if (allowResourceCandidates && target.hasQualifiedResourceCandidate()) return
        if (relative.normalize() in deferredReferences) return
        errors += "$label references missing package file: $reference"
    }

    private fun Path.hasQualifiedResourceCandidate(): Boolean {
        val file = fileName?.toString().orEmpty()
        val dot = file.lastIndexOf('.')
        if (dot <= 0 || dot == file.lastIndex) return false
        val stem = file.substring(0, dot)
        val extension = file.substring(dot)
        val directory = parent ?: return false
        if (!Files.isDirectory(directory)) return false
        Files.list(directory).use { stream ->
            return stream.anyMatch { candidate ->
                val candidateName = candidate.name
                candidate.isRegularFile() &&
                    candidateName.startsWith("$stem.", ignoreCase = true) &&
                    candidateName.endsWith(extension, ignoreCase = true)
            }
        }
    }
}

private val APPX_VERSION = Regex("""\d+\.\d+\.\d+\.\d+""")
private val VISUAL_ASSET_ATTRIBUTES = listOf(
    "Square150x150Logo",
    "Square44x44Logo",
    "Wide310x150Logo",
    "Square310x310Logo",
)
private val WINAPP_IMAGE_ATTRIBUTES = (VISUAL_ASSET_ATTRIBUTES + listOf(
    "Square71x71Logo", "AppList", "SmallTile", "MedTile", "WideTile", "LargeTile",
    "Logo", "StoreLogo", "SplashScreen", "BadgeLogo", "LockScreenLogo",
)).mapTo(mutableSetOf(), String::lowercase)
