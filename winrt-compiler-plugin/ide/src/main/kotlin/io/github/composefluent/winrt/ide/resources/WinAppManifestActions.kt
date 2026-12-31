package io.github.composefluent.winrt.ide.resources

import com.google.gson.JsonParser
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import io.github.composefluent.winrt.ide.gradle.WinRTModuleData
import io.github.composefluent.winrt.ide.project.WinAppClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

internal object WinAppManifestActions {
    fun certificateArguments(path: Path) = listOf("cert", "info", path.toString(), "--json")

    fun certificateReport(json: String): String {
        val cert = JsonParser.parseString(json).asJsonObject
        val fields = listOf("subject" to "Subject", "issuer" to "Issuer", "thumbprint" to "Thumbprint",
            "serialNumber" to "Serial number", "notBefore" to "Valid from", "notAfter" to "Expires",
            "hasPrivateKey" to "Private key")
        return fields.joinToString("\n") { (key, label) ->
            val value = requireNotNull(cert[key]?.takeIf { it.isJsonPrimitive }) { "Missing certificate field $key." }
            "$label · ${value.asString}"
        }
    }

    suspend fun addAlias(project: Project, module: WinRTModuleData, text: String, appId: String, alias: String): String =
        withContext(Dispatchers.IO) {
            val directory = Files.createTempDirectory("winrt-manifest-alias-")
            val copy = directory.resolve("AppxManifest.xml")
            try {
                Files.writeString(copy, text)
                project.service<WinAppClient>().run(module, listOf("manifest", "add-alias", "--manifest", copy.toString(),
                    "--app-id", appId, "--name", alias), directory)
                Files.readString(copy).replace("\r\n", "\n")
            } finally {
                Files.deleteIfExists(copy)
                Files.deleteIfExists(directory)
            }
        }

    suspend fun certificate(project: Project, module: WinRTModuleData, text: String, publisher: String, create: Boolean): String =
        withContext(Dispatchers.IO) {
            require(publisher.isNotBlank()) { "The manifest requires a publisher." }
            val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(publisher.toByteArray())).take(16)
            val dir = Path.of(module.buildDirectory, "kotlin-winrt", "dev-certificates", hash)
            val pfx = dir.resolve("devcert.pfx")
            val client = project.service<WinAppClient>()
            if (create) {
                val copy = Files.createTempFile(Files.createDirectories(dir), "manifest-", ".xml")
                try {
                    Files.writeString(copy, text)
                    client.run(module, listOf("cert", "generate", "--manifest", copy.toString(), "--output", pfx.toString(),
                        "--export-cer", "--if-exists", "skip", "--json"), dir)
                } finally { Files.deleteIfExists(copy) }
            }
            require(Files.isRegularFile(pfx)) { "Create the development certificate first." }
            val info = client.run(module, certificateArguments(pfx), dir)
            "$pfx\n${certificateReport(info)}"
        }
}
