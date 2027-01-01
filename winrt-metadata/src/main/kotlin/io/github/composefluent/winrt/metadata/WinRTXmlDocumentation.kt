package io.github.composefluent.winrt.metadata

import java.nio.file.Files
import java.nio.file.Path
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

data class WinRTXmlMember(
    val summary: String,
    val remarks: String,
    val returns: String,
    val params: Map<String, String>,
)

class WinRTXmlDocumentation private constructor(private val members: Map<String, WinRTXmlMember>) {
    private val methods = buildMap {
        for ((key, value) in members) if (key.startsWith("M:")) putIfAbsent(key.substringBefore('('), value)
    }

    operator fun get(key: String): WinRTXmlMember? =
        members[key] ?: if (key.startsWith("M:")) {
            val name = key.substringBefore('(')
            members[name] ?: methods[name]
        } else null

    companion object {
        val EMPTY = WinRTXmlDocumentation(emptyMap())

        fun companions(winmd: Path): List<Path> {
            val name = winmd.fileName.toString().substringBeforeLast('.') + ".xml"
            return listOf(name, "en-US/$name", "en/$name").map(winmd::resolveSibling).filter { Files.isRegularFile(it) }
        }

        // Preserve per-WinMD fallback boundaries as well as merge order. The same two XML
        // files may be alternatives for one assembly or independent inputs for two.
        fun fingerprint(paths: List<Path>): String = buildString {
            paths.forEachIndexed { index, path ->
                val files = companions(path)
                if (files.isNotEmpty()) {
                    append(index).append(':').append(WinRTMetadataModelCodec.cacheKey(files)).append('|')
                }
            }
        }

        fun load(paths: Iterable<Path>): WinRTXmlDocumentation {
            val entries = linkedMapOf<String, WinRTXmlMember>()
            for (path in paths) {
                for (file in companions(path)) {
                    val handler = DocumentationHandler()
                    try {
                        val parser = SAXParserFactory.newDefaultInstance().apply {
                            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                        }.newSAXParser()
                        Files.newInputStream(file).buffered().use { parser.parse(it, handler) }
                    } catch (_: Exception) {
                        // A companion can be incomplete during package restore. Discard partial entries.
                        continue
                    }
                    if (handler.entries.isEmpty()) continue
                    handler.entries.forEach { (key, value) -> entries.putIfAbsent(key, value) }
                    break
                }
            }
            return if (entries.isEmpty()) EMPTY else WinRTXmlDocumentation(entries)
        }
    }
}

private class DocumentationHandler : DefaultHandler() {
    val entries = linkedMapOf<String, WinRTXmlMember>()
    private var key: String? = null
    private val sections = mutableMapOf<String, String>()
    private val params = linkedMapOf<String, String>()
    private var param = ""
    private val text = StringBuilder()
    private val whitespace = Regex("\\s+")
    private val paragraphs = mutableListOf<String>()

    private fun paragraph() {
        val line = text.toString().trim().replace(whitespace, " ")
        if (line.isNotEmpty()) paragraphs.add(line)
        text.clear()
    }

    override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
        when (qName) {
            "member" -> {
                key = attributes.getValue("name")
                sections.clear()
                params.clear()
            }
            "summary", "remarks", "returns", "param" -> {
                text.clear()
                paragraphs.clear()
                param = attributes.getValue("name").orEmpty()
            }
            "para" -> paragraph()
            "c" -> text.append('`')
            "paramref", "typeparamref" -> attributes.getValue("name")?.let { text.append("`$it`") }
            "see" -> (attributes.getValue("cref") ?: attributes.getValue("langword"))?.let {
                text.append("`${it.substringBefore('(').substringAfter(':').substringAfterLast('.')}`")
            }
        }
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
        text.append(ch, start, length)
    }

    override fun endElement(uri: String, localName: String, qName: String) {
        when (qName) {
            "para" -> paragraph()
            "c" -> text.append('`')
            "summary", "remarks", "returns", "param" -> {
                paragraph()
                val value = paragraphs.joinToString("\n\n")
                if (value.isBlank()) return
                if (qName == "param") {
                    if (param.isNotBlank()) params[param] = value
                } else sections[qName] = value
            }
            "member" -> {
                val name = key ?: return
                if (sections.isNotEmpty() || params.isNotEmpty()) {
                    entries[name] = WinRTXmlMember(sections["summary"].orEmpty(), sections["remarks"].orEmpty(),
                        sections["returns"].orEmpty(), params.toMap())
                }
                key = null
            }
        }
    }
}
