package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.compiler.callsites.WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION

import io.github.composefluent.winrt.metadata.WinRTCustomAttributeDefinition
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeValue
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.projections.generator.KotlinProjectionGenerator
import io.github.composefluent.winrt.projections.generator.KotlinProjectionSupportRenderer
import io.github.composefluent.winrt.runtime.Guid
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ProjectionVisibilityTest {
    @Test
    fun identity_collects_visibility_across_unordered_descriptors_and_reports_physical_rows() {
        val project = ProjectBuilder.builder().build()
        val task = project.tasks.create("identity", GenerateWinRTIdentityTask::class.java)
        task.includeWindowsSdkExtensions.set(false)
        task.outputFile.set(project.layout.buildDirectory.file("identity.json"))
        val header = "projectedTypeName\tkey\tvalue\n"
        val first = project.file("a.tsv")
        val second = project.file("b.tsv")
        first.writeText(header + "Z\tPROJECTION_VISIBILITY\tinternal\nA\tKEY\t\nB\tPROJECTION_VISIBILITY\tpublic\n")
        second.writeText(header + "B\tPROJECTION_VISIBILITY\tinternal\nZ\tPROJECTION_VISIBILITY\tpublic\n")
        task.typeShapeDescriptorFiles.from(second, first)
        task.generate()
        val identity = readProjectionSurfaceIdentity(task.outputFile.get().asFile)
        assertEquals(listOf("A", "B", "Z"), identity.projectedTypes)
        assertEquals(listOf("B", "Z"), identity.internalProjectedTypes)

        fun malformed(input: String, detail: String) {
            first.writeText(input)
            val failure = assertThrows(GradleException::class.java) { task.generate() }
            assertEquals("Type shape descriptor '${first.absolutePath}' $detail.", failure.message)
        }
        malformed("", "is missing a header")
        malformed("other", "has malformed header 'other'")
        for (row in listOf("A", "A\tKEY", "A\t \t1", "\tKEY\t1", "A\tKEY\t1\t")) {
            malformed(header + "\nA\tKEY\t1\n" + row, "has malformed row 4")
        }
    }

    @Test
    fun identity_preserves_internal_ownership_and_records_visibility() {
        // Dependency ownership still needs the ABI descriptor, even when
        // the Kotlin declaration and compiler registration are absent.
        val files = KotlinProjectionGenerator(emitSupportFiles = true).generate(projectionVisibilityModel())
        assertFalse(files.any { it.relativePath.endsWith("IQueryOptionsAdditionalSearchSources.kt") })
        assertFalse(files.single { it.relativePath.endsWith("projection-registrar.tsv") }
            .contents.contains(HIDDEN_QUERY_INTERFACE))
        fun descriptors(renderer: KotlinProjectionSupportRenderer) =
            KotlinProjectionGenerator(emitSupportFiles = true, supportRenderer = renderer)
                .generate(projectionVisibilityModel())
                .single { it.relativePath.endsWith("type-shape-descriptors.tsv") }.contents

        val full = descriptors(KotlinProjectionSupportRenderer())
        val compact = descriptors(KotlinProjectionSupportRenderer(visibilityOnlyTypeDescriptors = true))
        assertTrue(full.contains("\tWRITES_ABI_DECLARATION\t"))
        assertEquals(full.lines().filterIndexed { i, line ->
            i == 0 || line.isEmpty() || line.contains("\tPROJECTION_VISIBILITY\t")
        }.joinToString("\n"), compact)
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val descriptor = project.layout.buildDirectory.file("shapes.tsv").get().asFile
        descriptor.parentFile.mkdirs()
        descriptor.writeText(compact)
        val task = project.tasks.named("generateWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()
        task.typeShapeDescriptorFiles.from(descriptor)
        task.generate()

        val identity = readProjectionSurfaceIdentity(task.outputFile.get().asFile)
        assertTrue(identity.projectedTypes.orEmpty().contains(HIDDEN_QUERY_INTERFACE))
        assertEquals(listOf(HIDDEN_QUERY_INTERFACE), identity.internalProjectedTypes)
        assertEquals(setOf(HIDDEN_QUERY_INTERFACE), dependencyInternalProjectedTypeNames(
            projectionVisibilityModel(), listOf(task.outputFile.get().asFile),
        ))
    }

    @Test
    fun downstream_shell_uses_internal_dependency_interface_through_abi_only() {
        val files = KotlinProjectionGenerator(
            projectionContext = WinRTMetadataProjectionContext(
                sources = emptyList(), inaccessibleDependencyTypes = setOf(HIDDEN_QUERY_INTERFACE),
            ),
            suppressedProjectionTypeNames = setOf(HIDDEN_QUERY_INTERFACE),
        ).generate(projectionVisibilityModel())
        assertFalse(files.any { it.relativePath.endsWith("IQueryOptionsAdditionalSearchSources.kt") })
        val source = files.single { it.relativePath.substringAfterLast('/') == "QueryOptions.kt" }.contents
        assertFalse(source, source.contains("IQueryOptionsAdditionalSearchSources.Metadata"))
        assertFalse(source, source.contains("import sample.search.IQueryOptionsAdditionalSearchSources"))
        assertTrue(source, source.contains("public val additionalSearchSourcesCount: Int"))
        assertTrue(source, source.contains(HIDDEN_QUERY_IID))
    }

    @Test
    fun producer_visibility_is_not_reconstructed_from_consumer_metadata() {
        val identity = Files.createTempFile("winrt-visibility-", ".json").toFile()
        identity.writeText("""{"schemaVersion":1,"projectionShapeVersion":1,
            "projectionOwner":"test:producer","projectionOwnerVersion":"1.0",
            "projectionRuntimeAbiVersion":1,"projectionCompilerProtocolVersion":${WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION},
            "projectedTypes":["$HIDDEN_QUERY_INTERFACE"],"internalProjectedTypes":[]}""")
        assertEquals(emptySet<String>(), dependencyInternalProjectedTypeNames(projectionVisibilityModel(), listOf(identity)))
    }
}

internal const val HIDDEN_QUERY_INTERFACE = "Sample.Search.IQueryOptionsAdditionalSearchSources"
internal const val HIDDEN_QUERY_IID = "11111111-2222-3333-4444-555555555555"

internal fun projectionVisibilityModel(): WinRTMetadataModel {
    val namespace = "Sample.Search"
    val hidden = WinRTTypeDefinition(
        namespace, "IQueryOptionsAdditionalSearchSources", WinRTTypeKind.Interface,
        iid = Guid(HIDDEN_QUERY_IID), isExclusiveTo = true,
        customAttributes = listOf(WinRTCustomAttributeDefinition(
            "Windows.Foundation.Metadata.ExclusiveToAttribute",
            fixedArguments = listOf(WinRTCustomAttributeValue.TypeValue("$namespace.QueryOptions")),
        )),
        properties = listOf(WinRTPropertyDefinition(
            "AdditionalSearchSourcesCount", "Int32",
            getterMethodName = "get_AdditionalSearchSourcesCount", getterMethodRowId = 1,
        )),
    )
    val visible = WinRTTypeDefinition(namespace, "IQueryOptions", WinRTTypeKind.Interface,
        iid = Guid("22222222-2222-3333-4444-555555555555"))
    val runtimeClass = WinRTTypeDefinition(namespace, "QueryOptions", WinRTTypeKind.RuntimeClass,
        defaultInterfaceName = "$namespace.IQueryOptions", isSealedType = true,
        implementedInterfaces = listOf(
            WinRTInterfaceImplementationDefinition("$namespace.IQueryOptions", isDefault = true),
            WinRTInterfaceImplementationDefinition(HIDDEN_QUERY_INTERFACE),
        ))
    return WinRTMetadataModel(listOf(WinRTNamespace(namespace, listOf(hidden, visible, runtimeClass))))
}
