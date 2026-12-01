package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.GradleException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile
import javax.xml.stream.XMLInputFactory

internal object AppPackageFileSupport {
    fun validatePackageExtension(path: Path, action: String, allowBundle: Boolean = false) {
        val extensions = if (allowBundle) listOf(".appx", ".msix", ".appxbundle", ".msixbundle") else listOf(".appx", ".msix")
        val fileName = path.fileName?.toString().orEmpty()
        if (extensions.none { fileName.endsWith(it, ignoreCase = true) }) {
            throw GradleException("Cannot $action appx/msix package because package file must end with ${extensions.joinToString(" or ")}: $path.")
        }
    }

    fun blockMapHashAlgorithm(path: Path): String? = runCatching {
        ZipFile(path.toFile()).use { archive ->
            val blockMap = archive.getEntry("AppxBlockMap.xml") ?: return null
            val factory = XMLInputFactory.newFactory().apply {
                setProperty(XMLInputFactory.SUPPORT_DTD, false)
                setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
            }
            archive.getInputStream(blockMap).use { input ->
                val reader = factory.createXMLStreamReader(input)
                try {
                    reader.nextTag()
                    when (reader.getAttributeValue(null, "HashMethod")?.lowercase()) {
                        "http://www.w3.org/2001/04/xmlenc#sha256" -> "SHA256"
                        "http://www.w3.org/2001/04/xmldsig-more#sha384" -> "SHA384"
                        "http://www.w3.org/2001/04/xmlenc#sha512" -> "SHA512"
                        else -> null
                    }
                } finally {
                    reader.close()
                }
            }
        }
    }.getOrNull()
}

/** Publish the output only after the tool has successfully written it beside the destination. */
internal fun writeWinAppArtifact(output: Path, produce: (Path) -> Unit) {
    val directory = Files.createDirectories(output.parent)
    val staging = Files.createTempDirectory(directory, ".winapp-")
    val result = staging.resolve(output.fileName)
    try {
        produce(result)
        check(Files.isRegularFile(result)) { "WinApp CLI did not write $result." }
        try {
            Files.move(result, output, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(result, output, StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        GradleFileOperations.deleteDirectory(staging)
    }
}
