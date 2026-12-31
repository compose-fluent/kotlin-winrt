package io.github.composefluent.winrt.ide.preview

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class WinUIXamlDesignDocumentCacheTest {
    @Test fun rootDesignDimensionsSupplyViewportDefaults() {
        val page = WinUIXamlDesignDocument.prepare("""
            <Grid xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"
                xmlns:b="http://schemas.microsoft.com/expression/blend/2008" b:DesignWidth="920.0" b:DesignHeight="480">
                <Grid b:DesignWidth="123"/>
            </Grid>""")
        assertEquals(920 to 480, page.defaultViewport())
        assertEquals(800 to 480, page.copy(designWidth = null).defaultViewport())
    }

    @Test fun sourceAndMetadataChangesCannotReuseTransformedMarkup() {
        val root = Files.createTempDirectory("design-document")
        try {
            val cache = WinUIXamlDesignDocumentCache(root, "Page.xaml")
            val key = WinUIXamlDesignDocumentCache.key(listOf("source", "dictionary", "winmd"))
            val document = WinUIXamlDesignDocument("<Grid />", listOf("Event handler excluded"), 900, 520)
            cache.write(key, document)
            assertEquals(document, WinUIXamlDesignDocumentCache(root, "Page.xaml").read(key))
            listOf(0, 1, 2).forEach { changed ->
                val inputs = mutableListOf("source", "dictionary", "winmd")
                inputs[changed] += " changed"
                assertNull(cache.read(WinUIXamlDesignDocumentCache.key(inputs)))
            }
            assertNull(WinUIXamlDesignDocumentCache(root, "Other.xaml").read(key))
            Files.list(root).use { paths -> paths.forEach { Files.writeString(it, "broken") } }
            assertNull(cache.read(key))
        } finally { root.toFile().deleteRecursively() }
    }
}
