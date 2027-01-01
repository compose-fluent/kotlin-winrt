package io.github.composefluent.winrt.ide.templates

import java.net.HttpURLConnection
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.xpath.XPathFactory
import org.xml.sax.helpers.DefaultHandler

internal object WinRTPluginVersionResolver {
    private val metadata = URI("https://repo1.maven.org/maven2/io/github/compose-fluent/windows-toolkit-gradle-plugin/maven-metadata.xml")
    private const val MAX_BYTES = 1024 * 1024

    fun fetchVersions(
        includePrerelease: Boolean = false,
        open: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
    ): List<String> = try {
        val builder = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            isXIncludeAware = false
            isExpandEntityReferences = false
        }.newDocumentBuilder()
        builder.setErrorHandler(DefaultHandler())
        val document = builder.parse(download(open).inputStream())
        val versions = XPathFactory.newInstance().newXPath().evaluateExpression(
            "/metadata/versioning/release | /metadata/versioning/latest | /metadata/versioning/versions/version",
            document, javax.xml.xpath.XPathNodes::class.java,
        )
        versions.map { it.textContent.trim() }.filter {
            it.matches(WinRTBundledToolchain.versionPattern) && (includePrerelease || '-' !in it)
        }.distinct().sortedWith(newestFirst)
    } catch (_: Exception) {
        emptyList()
    }

    private fun download(open: (URI) -> HttpURLConnection): ByteArray {
        var uri = metadata
        repeat(6) {
            val connection = open(uri)
            try {
                connection.connectTimeout = 5_000
                connection.readTimeout = 5_000
                connection.instanceFollowRedirects = false
                when (connection.responseCode) {
                    200 -> return connection.inputStream.use { stream ->
                        stream.readNBytes(MAX_BYTES + 1).also { require(it.size <= MAX_BYTES) }
                    }
                    301, 302, 303, 307, 308 -> {
                        val location = requireNotNull(connection.getHeaderField("Location")).trim()
                        require(location.isNotEmpty())
                        uri = uri.resolve(location)
                        require(uri.scheme == "https" && uri.host != null && uri.userInfo == null)
                    }
                    else -> error("Unexpected Maven Central response")
                }
            } finally {
                connection.disconnect()
            }
        }
        error("Too many Maven Central redirects")
    }

    fun selectableVersions(fetchedVersions: List<String>, fallbackVersion: String = WinRTBundledToolchain.VERSION) =
        (listOf(fallbackVersion) + fetchedVersions).filter(WinRTBundledToolchain.versionPattern::matches)
            .distinct().sortedWith(newestFirst)

    fun resolveDefault(fetchedVersions: List<String>, fallbackVersion: String = WinRTBundledToolchain.VERSION) =
        selectableVersions(fetchedVersions, fallbackVersion).first()

    private val newestFirst = Comparator<String> { a, b -> compareVersions(b, a) }

    private fun compareVersions(a: String, b: String): Int {
        val left = a.substringBefore('-').split('.')
        val right = b.substringBefore('-').split('.')
        for (i in left.indices) {
            compareNumbers(left[i], right[i]).takeIf { it != 0 }?.let { return it }
        }
        if ('-' !in a || '-' !in b) return ('-' !in a).compareTo('-' !in b)
        val preA = a.substringAfter('-').split('.')
        val preB = b.substringAfter('-').split('.')
        for (i in 0 until minOf(preA.size, preB.size)) {
            val x = preA[i]
            val y = preB[i]
            val numericX = x.all(Char::isDigit)
            val numericY = y.all(Char::isDigit)
            val comparison = when {
                numericX && numericY -> compareNumbers(x, y)
                numericX != numericY -> if (numericX) -1 else 1
                else -> x.compareTo(y)
            }
            if (comparison != 0) return comparison
        }
        return preA.size.compareTo(preB.size)
    }

    private fun compareNumbers(a: String, b: String): Int {
        val x = a.trimStart('0')
        val y = b.trimStart('0')
        return if (x.length == y.length) x.compareTo(y) else x.length.compareTo(y.length)
    }
}
