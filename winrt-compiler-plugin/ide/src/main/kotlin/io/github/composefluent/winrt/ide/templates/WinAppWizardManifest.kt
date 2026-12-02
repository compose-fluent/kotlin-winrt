package io.github.composefluent.winrt.ide.templates

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import org.w3c.dom.Element
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

internal object WinAppWizardManifest {
    val version: String by lazy {
        java.util.Properties().apply {
            checkNotNull(WinAppWizardManifest::class.java.getResourceAsStream("/winapp-cli.properties")).use(::load)
        }.getProperty("version")
    }

    fun supports(cli: Path): Boolean {
        val command = GeneralCommandLine(cli.toString(), "--version").withCharset(Charsets.UTF_8)
        val result = CapturingProcessHandler(command).runProcess(5000)
        return !result.isTimeout && result.exitCode == 0 && result.stdout.trim() == version
    }

    fun files(options: WinRTTemplateOptions): Map<String, ByteArray> {
        val cli = options.winAppExecutable
        if (cli == null) {
            val seed = checkNotNull(javaClass.getResourceAsStream("/templates/WinApp.appxmanifest")).use { it.readBytes() }
            return mapOf("AppxManifest.xml" to customize(seed, options))
        }
        require(supports(cli)) { "Select WinApp CLI $version or clear its path to use the bundled manifest." }
        val directory = Files.createTempDirectory("winrt-app-template-")
        try {
            val command = GeneralCommandLine(cli.toString(), "manifest", "generate", directory.toString(),
                "--template", "packaged", "--package-name", options.packageName, "--publisher-name", "CN=Developer",
                "--description", options.displayName, "--quiet").withWorkDirectory(directory.toFile()).withCharset(Charsets.UTF_8)
            val result = CapturingProcessHandler(command).runProcess(60_000)
            check(!result.isTimeout && result.exitCode == 0) { "WinApp manifest generation failed. " + (result.stderr + result.stdout).take(2000) }
            return buildMap {
                put("AppxManifest.xml", customize(Files.readAllBytes(directory.resolve("Package.appxmanifest")), options))
                Files.list(directory.resolve("Assets")).use { assets ->
                    assets.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".png", true) }
                        .forEach { put("Assets/" + it.fileName, Files.readAllBytes(it)) }
                }
            }
        } finally {
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
        }
    }

    private fun customize(seed: ByteArray, options: WinRTTemplateOptions): ByteArray {
        val doc = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder().parse(seed.inputStream())
        fun element(name: String) = doc.getElementsByTagNameNS("*", name).item(0) as Element
        element("Identity").apply { setAttribute("Name", options.packageName); setAttribute("ProcessorArchitecture", "x64") }
        element("DisplayName").textContent = options.displayName
        element("Application").apply { setAttribute("Id", "App"); setAttribute("Executable", options.name + ".exe") }
        element("VisualElements").apply {
            setAttribute("DisplayName", options.displayName)
            setAttribute("Description", options.displayName)
            val splash = doc.createElementNS(namespaceURI, "uap:SplashScreen")
            splash.setAttribute("Image", "Assets\\SplashScreen.png")
            appendChild(splash)
        }
        element("DefaultTile").apply {
            setAttribute("Square71x71Logo", "Assets\\SmallTile.png")
            setAttribute("Square310x310Logo", "Assets\\LargeTile.png")
        }
        // Gradle stamps the variant's min/tested versions while staging.
        element("TargetDeviceFamily").apply { removeAttribute("MinVersion"); removeAttribute("MaxVersionTested") }
        val output = StringWriter()
        TransformerFactory.newInstance().newTransformer().transform(DOMSource(doc), StreamResult(output))
        return output.toString().toByteArray(Charsets.UTF_8)
    }
}
