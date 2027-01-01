package io.github.composefluent.winrt.ide.templates

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class WinRTPluginVersionResolverTest {
    private val resolver = WinRTPluginVersionResolver
    private val xml = """
        <metadata><versioning>
          <release>0.3.0</release><latest>0.4.1</latest>
          <versions>
            <version>0.10.0</version><version>0.4.1</version><version>0.1.0</version>
            <version>1.0.0-SNAPSHOT</version><version>0.10.0-rc.2</version>
            <version>0.10.0-rc.10</version><version>invalid</version>
          </versions>
        </versioning></metadata>
    """.trimIndent()

    private fun response(uri: URI, status: Int = 200, body: String = xml, location: String? = null) =
        object : HttpURLConnection(uri.toURL()) {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun getResponseCode(): Int {
                assertFalse(instanceFollowRedirects)
                assertEquals(5000, connectTimeout)
                assertEquals(5000, readTimeout)
                return status
            }
            override fun getHeaderField(name: String) = if (name == "Location") location else null
            override fun getInputStream() = body.byteInputStream()
        }

    @Test fun publishedVersionsIncludeReleaseAndLatestAndSortNumerically() {
        val versions = resolver.fetchVersions { response(it) }
        assertEquals(listOf("0.10.0", "0.4.1", "0.3.0", "0.1.0"), versions)
        assertEquals("0.10.0", resolver.resolveDefault(versions, "0.2.0"))
        assertEquals(listOf("1.0.0-SNAPSHOT", "0.10.0", "0.10.0-rc.10", "0.10.0-rc.2", "0.4.1", "0.3.0", "0.1.0"),
            resolver.fetchVersions(includePrerelease = true) { response(it) })
    }

    @Test fun fallbackIsAFloorAndRemainsSelectableOnce() {
        assertEquals("0.2.0", resolver.resolveDefault(listOf("0.1.0"), "0.2.0"))
        assertEquals(listOf("0.2.0", "0.1.0"), resolver.selectableVersions(listOf("0.1.0"), "0.2.0"))
        assertEquals(listOf("0.2.1", "0.2.0"), resolver.selectableVersions(listOf("0.2.0", "0.2.1"), "0.2.0"))
        assertEquals(WinRTBundledToolchain.VERSION, resolver.resolveDefault(emptyList()))
    }

    @Test fun missingOfflineMalformedAndUnsafeResponsesFallBack() {
        for (versions in listOf(
            resolver.fetchVersions { response(it, 404) },
            resolver.fetchVersions { throw IOException("offline") },
            resolver.fetchVersions { response(it, body = "<metadata>") },
            resolver.fetchVersions { response(it, body = "<metadata/>") },
            resolver.fetchVersions { response(it, body = "<!DOCTYPE metadata>$xml") },
        )) {
            assertTrue(versions.isEmpty())
            assertEquals("0.2.0", resolver.resolveDefault(versions, "0.2.0"))
        }
    }

    @Test fun redirectsAreBoundedAndRequireHttpsWithoutCredentials() {
        val versions = resolver.fetchVersions {
            if (it.path == "/published") response(it) else response(it, 307, location = "/published")
        }
        assertEquals("0.10.0", versions.first())
        for (target in listOf("http://example.org/", "https://user@example.org/", "file:///metadata.xml")) {
            var calls = 0
            assertTrue(resolver.fetchVersions { calls++; response(it, 302, location = target) }.isEmpty())
            assertEquals(1, calls)
        }
        var calls = 0
        assertTrue(resolver.fetchVersions { calls++; response(it, 301, location = "/loop") }.isEmpty())
        assertEquals(6, calls)
    }
}
