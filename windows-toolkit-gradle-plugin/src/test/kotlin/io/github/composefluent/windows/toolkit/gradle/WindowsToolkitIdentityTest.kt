@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.compiler.callsites.WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION

import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTAuthoredRuntimeClassDescriptor
import io.github.composefluent.winrt.metadata.WinRTPortableExecutableMetadataWriter
import io.github.composefluent.winrt.metadata.WinRTPortableExecutableInterfaceDescriptor
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.projections.generator.KotlinProjectionGenerator
import org.gradle.api.GradleException
import org.gradle.api.artifacts.Dependency
import org.gradle.api.attributes.Usage
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.bundling.Jar
import org.gradle.testfixtures.ProjectBuilder
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

class WindowsToolkitIdentityTest {
    @Test
    fun external_kmp_target_module_identity_resolution_also_checks_root_module() {
        assertEquals(
            listOf("skiko-winui-mingw", "skiko-winui"),
            kotlinWinRTIdentityExternalModuleNames("skiko-winui-mingw"),
        )
        assertEquals(
            listOf("projection-owner-mingwx64", "projection-owner"),
            kotlinWinRTIdentityExternalModuleNames("projection-owner-mingwx64"),
        )
        assertEquals(
            listOf("plain-library"),
            kotlinWinRTIdentityExternalModuleNames("plain-library"),
        )
    }

    @Test
    fun identity_task_writes_projection_identity_json() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        extension.packageReferences.winmd("sdk+")
        extension.application.runtimeAsset("SimpleMathComponent.dll")
        extension.packageReferences.namespace("Windows.Foundation")
        extension.packageReferences.type("Windows.Foundation.IStringable")
        extension.packageReferences.excludeAdditionNamespace("Microsoft.UI.Xaml.Media.Animation")
        extension.packageReferences.windowsSdk("10.0.26100.0", includeExtensions = true)
        extension.packageReferences.nugetPackage("Microsoft.WindowsAppSDK", "1.8.260416003")
        extension.packageReferences.namespace("Microsoft")
        extension.packageReferences.type("Windows.UI.Xaml.Interop.Type")
        extension.packageReferences.excludeNamespace("Windows")
        extension.packageReferences.excludeType("Microsoft.UI.Xaml.Controls.WebView2")

        val task = project.tasks.named("generateWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()
        task.generate()

        val json = Files.readString(task.outputFile.get().asFile.toPath())
        assertTrue(json.contains("\"model\": \"library\""))
        assertTrue(json.contains("\"projectionShapeVersion\": 1"))
        assertTrue(json.contains("\"metadataInputs\": [\"sdk+\"]"))
        assertFalse(json.contains("\"runtimeAssets\""))
        assertTrue(json.contains("\"runtimeAssetRecords\": ["))
        assertTrue(json.contains("\"authoredMetadataRecords\": ["))
        assertTrue(json.contains("\"authoringMetadataIndexRows\": ["))
        assertTrue(json.contains("\"authoredHostManifestRecords\": ["))
        assertTrue(json.contains("\"authoredTargetArtifactRecords\": ["))
        assertTrue(json.contains("\"compilerSupportFileRecords\": ["))
        assertFalse(json.contains("\"authoredMetadata\""))
        assertFalse(json.contains("\"authoringMetadataIndexes\""))
        assertFalse(json.contains("\"authoredTargetArtifacts\""))
        assertFalse(json.contains("\"compilerSupportManifests\""))
        assertFalse(json.contains("\"authoredHostManifests\""))
        assertTrue(json.contains("\"includeNamespaces\": [\"Windows.Foundation\", \"Microsoft\"]"))
        assertTrue(json.contains("\"includeTypes\": [\"Windows.Foundation.IStringable\""))
        assertTrue(json.contains("\"projectedTypes\": ["))
        assertTrue(json.contains("Windows.UI.Xaml.Interop.Type"))
        assertTrue(json.contains("\"excludeNamespaces\": [\"Windows\"]"))
        assertTrue(json.contains("\"excludeTypes\": [\"Microsoft.UI.Xaml.Controls.WebView2\""))
        assertTrue(json.contains("\"additionExcludeNamespaces\": [\"Microsoft.UI.Xaml.Media.Animation\"]"))
        assertTrue(json.contains("\"version\": \"10.0.26100.0\""))
        assertTrue(json.contains("\"includeExtensions\": true"))
        assertTrue(
            json.contains(
                "\"nugetPackages\": [\"Microsoft.WindowsAppSDK@1.8.260416003\"]",
            ),
        )
    }

    @Test
    fun identity_task_publishes_runtime_assets_as_portable_records() {
        val project = ProjectBuilder.builder().build()
        val runtimeDll = project.layout.buildDirectory.file("runtime/SampleRuntime.dll").get().asFile.toPath()
        Files.createDirectories(runtimeDll.parent)
        Files.writeString(runtimeDll, "sample-runtime")

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        extension.application.runtimeAsset(runtimeDll)
        val task = project.tasks.named("generateWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()
        task.generate()

        val json = Files.readString(task.outputFile.get().asFile.toPath())
        assertTrue(json.contains("\"runtimeAssetRecords\": ["))
        assertTrue(json.contains("\"fileName\":\"SampleRuntime.dll\""))
        assertTrue(json.contains("\"contentBase64\":\"${Base64.getEncoder().encodeToString("sample-runtime".toByteArray())}\""))
        assertFalse(json.contains("\"runtimeAssets\""))
        assertFalse(json.contains(runtimeDll.toString().replace("\\", "\\\\")))
    }

    @Test
    fun identity_tasks_follow_the_configured_output_and_ignore_stale_artifact_versions() {
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val build = project.layout.buildDirectory.get().asFile.toPath()
        fun host(path: Path, target: String): Path {
            Files.createDirectories(path.parent)
            return Files.writeString(path,
                """{"assemblyName":"Widget","targetArtifact":"$target","activatableClasses":["Demo.Widget"]}""")
        }
        val manual = host(build.resolve("manual.host.json"), "manual.jar")
        host(build.resolve("generated/kotlin-winrt/src/commonMain/kotlin/kotlin-winrt-authoring/old.host.json"), "old.jar")
        for ((name, generator) in listOf(
            "generateWinRTIdentity" to "generateWinRTProjections",
            "prepareWinRTIdentity" to "generateWinRTReferenceProjections",
        )) {
            val task = project.tasks.named(name, GenerateWinRTIdentityTask::class.java).get()
            task.authoredHostManifestFiles.from(manual)
            val producer = project.tasks.named(generator, GenerateWinRTProjectionsTask::class.java).get()
            val root = build.resolve("custom/$generator")
            producer.outputDirectory.set(root.toFile())
            producer.authoringAssemblyName.set("Widget")
            producer.authoringTargetArtifactName.set("Widget.dll")
            producer.additionalAuthoringTargetArtifactNames.set(listOf("Widget.dll", "widget-1.0.jar", ""))
            val directory = root.resolve("kotlin-winrt-authoring")
            host(directory.resolve("Widget.host.json"), "Widget.dll")
            host(directory.resolve("Widget-widget_1_0_jar.host.json"), "widget-1.0.jar")
            host(directory.resolve("Widget-widget_0_9_jar.host.json"), "widget-0.9.jar")

            task.generate()
            assertEquals(directory.resolve("Widget.winmd").toFile(), task.authoredMetadataFiles.singleFile)
            assertEquals(root.resolve("kotlin-winrt-support/projection-registrar.tsv").toFile(), task.projectionRegistrarFiles.singleFile)
            assertEquals(setOf("Widget.dll", "widget-1.0.jar", "manual.jar"),
                readAuthoredHostManifestRecords(task.outputFile.get().asFile).map { it.targetArtifact }.toSet())
        }
    }

    @Test
    fun identity_task_omits_local_metadata_input_paths_from_published_identity() {
        val project = ProjectBuilder.builder().build()
        val localWinmd = project.layout.buildDirectory.file("metadata/ProducerOnly.winmd").get().asFile.toPath()
        Files.createDirectories(localWinmd.parent)
        Files.writeString(localWinmd, "producer-winmd")

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        extension.packageReferences.winmd("sdk+")
        extension.packageReferences.winmd("10.0.26100.0+")
        extension.packageReferences.winmd("nuget:Contoso.Metadata@1.2.3")
        extension.packageReferences.winmd(localWinmd)
        extension.packageReferences.winmd("""nuget:D:\a\producer\metadata""")

        val task = project.tasks.named("generateWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()
        task.generate()

        val json = Files.readString(task.outputFile.get().asFile.toPath())
        assertTrue(json.contains("\"metadataInputs\": [\"sdk+\", \"10.0.26100.0+\", \"nuget:Contoso.Metadata@1.2.3\"]"))
        assertFalse(json.contains("ProducerOnly.winmd"))
        assertFalse(json.contains(localWinmd.toString().replace("\\", "\\\\")))
        assertFalse(json.contains("""D:\\a\\producer\\metadata"""))
    }

    @Test
    fun identity_task_derives_windows_sdk_shape_from_explicit_sdk_metadata_input() {
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        extension.packageReferences.winmd("10.0.26100.0+")

        val task = project.tasks.named("generateWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()
        task.generate()

        val json = Files.readString(task.outputFile.get().asFile.toPath())
        assertTrue(json.contains("\"metadataInputs\": [\"10.0.26100.0+\"]"))
        assertTrue(json.contains("\"declared\": true"))
        assertTrue(json.contains("\"version\": \"10.0.26100.0\""))
        assertTrue(json.contains("\"includeExtensions\": true"))
    }

    @Test
    fun identity_task_publishes_authored_metadata_as_portable_records() {
        val project = ProjectBuilder.builder().build()
        val authoredWinmd = project.layout.buildDirectory.file("authoring/SampleComponent.winmd").get().asFile.toPath()
        Files.createDirectories(authoredWinmd.parent)
        WinRTPortableExecutableMetadataWriter.writeAuthoredWinmd(
            assemblyName = "SampleComponent",
            runtimeClasses = listOf(WinRTAuthoredRuntimeClassDescriptor(
                runtimeClassName = "SampleComponent.Widget", interfaceNames = listOf("SampleComponent.IWidget"),
            )),
            outputFile = authoredWinmd,
        )

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val task = project.tasks.named("generateWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()
        task.authoredMetadataFiles.from(authoredWinmd)
        task.generate()

        val json = Files.readString(task.outputFile.get().asFile.toPath())
        assertTrue(json.contains("\"authoredMetadataRecords\": ["))
        assertTrue(json.contains("\"fileName\":\"SampleComponent.winmd\""))
        assertTrue(json.contains("\"contentBase64\":\"${Base64.getEncoder().encodeToString(Files.readAllBytes(authoredWinmd))}\""))
        assertTrue(json.contains("\"authoredTypes\": [\"SampleComponent.Widget\"]"))
        assertFalse(json.contains("\"authoredMetadata\""))
        assertFalse(json.contains(authoredWinmd.toString().replace("\\", "\\\\")))
    }

    @Test
    fun identity_task_publishes_authored_target_artifacts_as_portable_records() {
        val project = ProjectBuilder.builder().build()
        val authoredJar = project.layout.buildDirectory.file("libs/SampleComponent.jar").get().asFile.toPath()
        Files.createDirectories(authoredJar.parent)
        Files.writeString(authoredJar, "sample-jar")

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val task = project.tasks.named("generateWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()
        task.authoredTargetArtifactFiles.from(authoredJar)
        task.generate()
        // A projection-only library must not embed its ordinary published JAR.
        assertTrue(Files.readString(task.outputFile.get().asFile.toPath())
            .contains("\"authoredTargetArtifactRecords\": []"))
        val authoredWinmd = project.layout.buildDirectory.file("authoring/SampleComponent.winmd").get().asFile.toPath()
        Files.createDirectories(authoredWinmd.parent)
        WinRTPortableExecutableMetadataWriter.writeAuthoredWinmd(
            assemblyName = "SampleComponent",
            runtimeClasses = listOf(WinRTAuthoredRuntimeClassDescriptor(
                runtimeClassName = "SampleComponent.Widget", interfaceNames = listOf("SampleComponent.IWidget"),
            )),
            outputFile = authoredWinmd,
        )
        task.authoredMetadataFiles.from(authoredWinmd)
        task.generate()

        val json = Files.readString(task.outputFile.get().asFile.toPath())
        assertTrue(json.contains("\"authoredTargetArtifactRecords\": ["))
        assertTrue(json.contains("\"fileName\":\"SampleComponent.jar\""))
        assertTrue(json.contains("\"contentBase64\":\"${Base64.getEncoder().encodeToString("sample-jar".toByteArray())}\""))
        assertFalse(json.contains("\"authoredTargetArtifacts\""))
        assertFalse(json.contains(authoredJar.toString().replace("\\", "\\\\")))
    }

    @Test
    fun identity_task_reads_projection_registrar_projected_type_names() {
        val project = ProjectBuilder.builder().build()
        val root = Files.createTempDirectory("kotlin-winrt-identity-registrar-test-")
        val registrar = root.resolve("projection-registrar.tsv")
        val typeShapes = root.resolve("type-shape-descriptors.tsv")
        Files.writeString(
            registrar,
            """
            kotlinClassName	projectedTypeName	kind	baseTypeName	metadataClassName	interfaceIid	guidSignature
            windows.foundation.Uri	Windows.Foundation.Uri	RuntimeClass	System.Object	windows.foundation.Uri.Metadata		rc(Windows.Foundation.Uri;{11111111-2222-3333-4444-555555555555})
            windows.foundation.IStringable	Windows.Foundation.IStringable	Interface				{11111111-2222-3333-4444-555555555555}
            windows.applicationmodel.AppExecutionContext	Windows.ApplicationModel.AppExecutionContext	Enum	System.Enum			enum(Windows.ApplicationModel.AppExecutionContext;i4)
            windows.system.DisplayRequest	Windows.System.DisplayRequest	RuntimeClass	System.Object	windows.system.DisplayRequest.Metadata		rc(Windows.System.DisplayRequest;{22222222-3333-4444-5555-666666666666})
            windows.foundation.Uri	Windows.Foundation.Uri	RuntimeClass	System.Object	windows.foundation.Uri.Metadata		rc(Windows.Foundation.Uri;{11111111-2222-3333-4444-555555555555})
            """.trimIndent(),
        )
        Files.writeString(
            typeShapes,
            """
            projectedTypeName	key	value
            Microsoft.UI.Dispatching.DispatcherQueueShutdownStartingEventArgs	WRITES_WRAPPER_DECLARATION	true
            Microsoft.UI.Dispatching.DispatcherQueueShutdownStartingEventArgs	WRITES_ABI_DECLARATION	true
            Windows.ApplicationModel.DataTransfer.DataPackagePropertySet	WRITES_WRAPPER_DECLARATION	true
            """.trimIndent(),
        )
        val task = project.tasks.register(
            "generateWinRTIdentityWithRegistrarUnderTest",
            GenerateWinRTIdentityTask::class.java,
        ) { registeredTask ->
            registeredTask.outputFile.set(root.resolve("identity.json").toFile())
            registeredTask.metadataInputs.set(emptyList())
            registeredTask.includeNamespaces.set(emptyList())
            registeredTask.includeTypes.set(emptyList())
            registeredTask.projectionRegistrarFiles.from(registrar)
            registeredTask.typeShapeDescriptorFiles.from(typeShapes)
            registeredTask.excludeNamespaces.set(emptyList())
            registeredTask.excludeTypes.set(emptyList())
            registeredTask.additionExcludeNamespaces.set(emptyList())
            registeredTask.includeWindowsSdkExtensions.set(false)
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
        }.get()

        task.generate()

        val json = Files.readString(root.resolve("identity.json"))
        assertTrue(json.contains("\"Microsoft.UI.Dispatching.DispatcherQueueShutdownStartingEventArgs\""))
        assertTrue(json.contains("\"Windows.ApplicationModel.AppExecutionContext\""))
        assertTrue(json.contains("\"Windows.ApplicationModel.DataTransfer.DataPackagePropertySet\""))
        assertTrue(json.contains("\"Windows.Foundation.IStringable\""))
        assertTrue(json.contains("\"Windows.Foundation.Uri\""))
        assertTrue(json.contains("\"Windows.System.DisplayRequest\""))
    }

    @Test
    fun identity_task_rejects_malformed_projection_registrar_rows() {
        val project = ProjectBuilder.builder().build()
        val root = Files.createTempDirectory("kotlin-winrt-identity-bad-registrar-test-")
        val registrar = root.resolve("projection-registrar.tsv")
        Files.writeString(
            registrar,
            """
            kotlinClassName	projectedTypeName	kind	baseTypeName	metadataClassName	interfaceIid
            windows.foundation.Uri		RuntimeClass	System.Object	windows.foundation.Uri.Metadata	
            """.trimIndent(),
        )
        val task = project.tasks.register(
            "generateWinRTIdentityWithBadRegistrarUnderTest",
            GenerateWinRTIdentityTask::class.java,
        ) { registeredTask ->
            registeredTask.outputFile.set(root.resolve("identity.json").toFile())
            registeredTask.metadataInputs.set(emptyList())
            registeredTask.includeNamespaces.set(emptyList())
            registeredTask.includeTypes.set(emptyList())
            registeredTask.projectionRegistrarFiles.from(registrar)
            registeredTask.excludeNamespaces.set(emptyList())
            registeredTask.excludeTypes.set(emptyList())
            registeredTask.additionExcludeNamespaces.set(emptyList())
            registeredTask.includeWindowsSdkExtensions.set(false)
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
        }.get()

        try {
            task.generate()
        } catch (error: GradleException) {
            assertTrue(error.message.orEmpty().contains("malformed row 2"))
            assertFalse(Files.exists(root.resolve("identity.json")))
            return
        }

        throw AssertionError("Expected malformed projection registrar rows to fail closed.")
    }

    @Test
    fun identity_task_rejects_projection_registrar_rows_with_extra_columns() {
        val project = ProjectBuilder.builder().build()
        val root = Files.createTempDirectory("kotlin-winrt-identity-extra-registrar-test-")
        val registrar = root.resolve("projection-registrar.tsv")
        Files.writeString(
            registrar,
            """
            kotlinClassName	projectedTypeName	kind	baseTypeName	metadataClassName	interfaceIid
            windows.foundation.Uri	Windows.Foundation.Uri	RuntimeClass	System.Object	windows.foundation.Uri.Metadata		extra
            """.trimIndent(),
        )
        val task = project.tasks.register(
            "generateWinRTIdentityWithExtraRegistrarUnderTest",
            GenerateWinRTIdentityTask::class.java,
        ) { registeredTask ->
            registeredTask.outputFile.set(root.resolve("identity.json").toFile())
            registeredTask.metadataInputs.set(emptyList())
            registeredTask.includeNamespaces.set(emptyList())
            registeredTask.includeTypes.set(emptyList())
            registeredTask.projectionRegistrarFiles.from(registrar)
            registeredTask.excludeNamespaces.set(emptyList())
            registeredTask.excludeTypes.set(emptyList())
            registeredTask.additionExcludeNamespaces.set(emptyList())
            registeredTask.includeWindowsSdkExtensions.set(false)
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
        }.get()

        try {
            task.generate()
        } catch (error: GradleException) {
            assertTrue(error.message.orEmpty().contains("malformed row 2"))
            assertFalse(Files.exists(root.resolve("identity.json")))
            return
        }

        throw AssertionError("Expected projection registrar rows with extra columns to fail closed.")
    }

    @Test
    fun identity_task_rejects_projection_registrar_header_mismatch() {
        val project = ProjectBuilder.builder().build()
        val root = Files.createTempDirectory("kotlin-winrt-identity-bad-registrar-header-test-")
        val registrar = root.resolve("projection-registrar.tsv")
        Files.writeString(
            registrar,
            """
            kotlinClassName	projectedTypeName	kind
            windows.foundation.Uri	Windows.Foundation.Uri	RuntimeClass
            """.trimIndent(),
        )
        val task = project.tasks.register(
            "generateWinRTIdentityWithBadRegistrarHeaderUnderTest",
            GenerateWinRTIdentityTask::class.java,
        ) { registeredTask ->
            registeredTask.outputFile.set(root.resolve("identity.json").toFile())
            registeredTask.metadataInputs.set(emptyList())
            registeredTask.includeNamespaces.set(emptyList())
            registeredTask.includeTypes.set(emptyList())
            registeredTask.projectionRegistrarFiles.from(registrar)
            registeredTask.excludeNamespaces.set(emptyList())
            registeredTask.excludeTypes.set(emptyList())
            registeredTask.additionExcludeNamespaces.set(emptyList())
            registeredTask.includeWindowsSdkExtensions.set(false)
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
        }.get()

        try {
            task.generate()
        } catch (error: GradleException) {
            assertTrue(error.message.orEmpty().contains("malformed header"))
            assertFalse(Files.exists(root.resolve("identity.json")))
            return
        }

        throw AssertionError("Expected malformed projection registrar headers to fail closed.")
    }

    @Test
    fun merge_compiler_support_task_combines_local_and_dependency_support_tables() {
        val project = ProjectBuilder.builder().build()
        val root = Files.createTempDirectory("kotlin-winrt-compiler-support-merge-test-")
        val localRoot = root.resolve("local")
        val dependencyRoot = root.resolve("dependency")
        val outputRoot = root.resolve("merged")
        Files.createDirectories(localRoot)
        Files.createDirectories(dependencyRoot)
        Files.writeString(
            localRoot.resolve("compiler-support.tsv"),
            """
            kind	className	sourceFile	entries	owner
            projection-registrar	io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic	projection-registrar.tsv	1	local.jar
            generic-type-instantiation	io.github.composefluent.winrt.projections.support.WinRTGenericTypeInstantiations_local_jar	generic-instantiations.tsv	1	local.jar
            future-support	io.github.composefluent.winrt.projections.support.FutureSupport	future-support.tsv	1	local.jar
            xaml-component-resource	io.github.composefluent.winrt.projections.support.WinUIXamlComponentResources	xaml-component-resources.tsv	1	local.jar
            """.trimIndent(),
        )
        Files.writeString(
            localRoot.resolve("projection-registrar.tsv"),
            """
            kotlinClassName	projectedTypeName	kind	baseTypeName	metadataClassName	interfaceIid
            windows.foundation.Uri	Windows.Foundation.Uri	RuntimeClass	System.Object	windows.foundation.Uri.Metadata	
            """.trimIndent(),
        )
        Files.writeString(
            localRoot.resolve("generic-instantiations.tsv"),
            """
            typeName	typeSignature
            Windows.Foundation.IReference`1<Int>	pinterface({61c17706-2d65-11e0-9ae8-d48564015472};i4)
            """.trimIndent(),
        )
        Files.writeString(
            localRoot.resolve("future-support.tsv"),
            """
            key	value
            alpha	beta
            """.trimIndent(),
        )
        Files.writeString(
            localRoot.resolve("xaml-component-resources.tsv"),
            """
            runtimeClassName
            WinUI3Package.Shimmer_Resource
            """.trimIndent(),
        )
        Files.writeString(
            dependencyRoot.resolve("compiler-support.tsv"),
            """
            kind	className	sourceFile	entries	owner
            projection-registrar	io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic	projection-registrar.tsv	1	dependency.jar
            generic-type-instantiation	io.github.composefluent.winrt.projections.support.WinRTGenericTypeInstantiations_dependency_jar	generic-instantiations.tsv	1	dependency.jar
            xaml-component-resource	io.github.composefluent.winrt.projections.support.WinUIXamlComponentResources	xaml-component-resources.tsv	1	dependency.jar
            """.trimIndent(),
        )
        Files.writeString(
            dependencyRoot.resolve("projection-registrar.tsv"),
            """
            kotlinClassName	projectedTypeName	kind	baseTypeName	metadataClassName	interfaceIid
            windows.system.display.DisplayRequest	Windows.System.Display.DisplayRequest	RuntimeClass	System.Object	windows.system.display.DisplayRequest.Metadata	
            """.trimIndent(),
        )
        Files.writeString(
            dependencyRoot.resolve("generic-instantiations.tsv"),
            """
            typeName	typeSignature
            Windows.Foundation.IReference`1<String>	pinterface({61c17706-2d65-11e0-9ae8-d48564015472};string)
            """.trimIndent(),
        )
        Files.writeString(
            dependencyRoot.resolve("xaml-component-resources.tsv"),
            """
            runtimeClassName
            WinUI3Package.ModernDialogBoxContent_Resource
            """.trimIndent(),
        )
        val dependencyIdentity = root.resolve("dependency-identity.json")
        val dependencyCompilerSupportRecords = listOf(
            dependencyRoot.resolve("compiler-support.tsv"),
            dependencyRoot.resolve("projection-registrar.tsv"),
            dependencyRoot.resolve("generic-instantiations.tsv"),
            dependencyRoot.resolve("xaml-component-resources.tsv"),
        ).joinToString(prefix = "[", postfix = "]") { file ->
            """{"group":"dependency","fileName":${file.fileName.toString().toJsonString()},"content":${Files.readString(file).toJsonString()}}"""
        }
        Files.writeString(
            dependencyIdentity,
            """
            {
              "schemaVersion": 1,
              "projectionShapeVersion": $CURRENT_PROJECTION_SHAPE_VERSION,
              "projectionRuntimeAbiVersion": ${io.github.composefluent.winrt.runtime.WINRT_PROJECTION_RUNTIME_ABI_VERSION},
              "projectionCompilerProtocolVersion": ${io.github.composefluent.winrt.compiler.callsites.WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION},
              "projectionOwner": "test:compiler-support-dependency",
              "projectionOwnerVersion": "1.0",
              "compilerSupportFileRecords": $dependencyCompilerSupportRecords
            }
            """.trimIndent(),
        )
        val task = project.tasks.register(
            "mergeWinRTCompilerSupportUnderTest",
            MergeWinRTCompilerSupportTask::class.java,
        ) { registeredTask ->
            registeredTask.localCompilerSupportManifest.set(localRoot.resolve("compiler-support.tsv").toFile())
            registeredTask.dependencyIdentityFiles.from(dependencyIdentity)
            registeredTask.outputDirectory.set(outputRoot.toFile())
            registeredTask.emitXamlComponentResourceSources.set(true)
        }.get()

        // CsWinRT SourceGenerator2 local exports and imported projection facts have
        // different producers; both must survive one deterministic compiler manifest.
        val authoringRoot = Files.createDirectories(root.resolve("authoring"))
        Files.writeString(authoringRoot.resolve("compiler-support.tsv"),
            "kind\tclassName\tsourceFile\tentries\towner\n" +
                "authoring-type-details-registrar\tsample.LocalTypeDetails\tauthored.tsv\t1\t\n")
        Files.writeString(authoringRoot.resolve("authored.tsv"), "className\nsample.LocalTypeDetails\n")
        task.additionalLocalCompilerSupportManifests.from(authoringRoot.resolve("compiler-support.tsv"))

        val oldExtraction = task.temporaryDir.resolve("dependency-compiler-support")
        oldExtraction.mkdirs()
        oldExtraction.resolve("obsolete.tsv").writeText("old table")
        task.merge()

        assertFalse(oldExtraction.exists())
        val manifest = Files.readString(outputRoot.resolve("compiler-support.tsv"))
        val projectionSupport = Files.readString(outputRoot.resolve("projection-registrar.tsv"))
        val genericSupport = Files.readString(outputRoot.resolve("generic-instantiations.tsv"))
        val futureSupport = Files.readString(outputRoot.resolve("future-support.tsv"))
        assertTrue(manifest.contains("authoring-type-details-registrar\tsample.LocalTypeDetails"))
        assertTrue(Files.readString(outputRoot.resolve("authored.tsv")).contains("sample.LocalTypeDetails"))
        assertTrue(manifest.contains("kind\tclassName\tsourceFile\tentries\towner"))
        assertTrue(manifest.contains("projection-registrar\tio.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic\tprojection-registrar.tsv\t2\tlocal.jar"))
        assertTrue(manifest.contains("projection-registrar\tio.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic\tprojection-registrar.tsv\t2\tdependency.jar"))
        assertTrue(manifest.contains("future-support\tio.github.composefluent.winrt.projections.support.FutureSupport"))
        assertTrue(
            manifest.contains(
                "generic-type-instantiation\tio.github.composefluent.winrt.projections.support.WinRTGenericTypeInstantiations_local_jar\tgeneric-instantiations.tsv\t2\tlocal.jar",
            ),
        )
        assertTrue(
            manifest.contains(
                "generic-type-instantiation\tio.github.composefluent.winrt.projections.support.WinRTGenericTypeInstantiations_dependency_jar\tgeneric-instantiations.tsv\t2\tdependency.jar",
            ),
        )
        assertTrue(manifest.contains("xaml-component-resource\tio.github.composefluent.winrt.projections.support.WinUIXamlComponentResources"))
        assertFalse(manifest.contains("WinRTGenericTypeInstantiationRegistry"))
        assertTrue(projectionSupport.contains("Windows.Foundation.Uri"))
        assertTrue(projectionSupport.contains("Windows.System.Display.DisplayRequest"))
        assertTrue(genericSupport.contains("Windows.Foundation.IReference`1<Int>"))
        assertTrue(genericSupport.contains("Windows.Foundation.IReference`1<String>"))
        assertTrue(futureSupport.contains("alpha\tbeta"))
        val xamlResources = Files.readString(outputRoot.resolve("xaml-component-resources.tsv"))
        assertTrue(xamlResources.contains("WinUI3Package.ModernDialogBoxContent_Resource"))
        assertTrue(xamlResources.contains("WinUI3Package.Shimmer_Resource"))
        val xamlBootstrap = Files.readString(
            outputRoot.resolve("io/github/composefluent/winrt/projections/support/WinUIXamlComponentResources.kt"),
        )
        assertTrue(xamlBootstrap.contains("ActivationFactory.activateInstance(\"WinUI3Package.ModernDialogBoxContent_Resource\")"))
        assertTrue(xamlBootstrap.contains("ActivationFactory.activateInstance(\"WinUI3Package.Shimmer_Resource\")"))
    }

    @Test
    fun merge_compiler_support_task_rejects_retired_runtime_discovery_support_rows() {
        val project = ProjectBuilder.builder().build()
        val root = Files.createTempDirectory("kotlin-winrt-retired-compiler-support-test-")
        val localRoot = root.resolve("local")
        val outputRoot = root.resolve("merged")
        Files.createDirectories(localRoot)
        Files.writeString(
            localRoot.resolve("compiler-support.tsv"),
            """
            kind	className	sourceFile	entries
            event-source-mapping	io.github.composefluent.winrt.projections.support.WinRTEventProjectionHelpers	EventSourceMappings.kt	1
            """.trimIndent(),
        )
        Files.writeString(localRoot.resolve("EventSourceMappings.kt"), "object EventSourceMappings")
        val task = project.tasks.register(
            "mergeRetiredWinRTCompilerSupportUnderTest",
            MergeWinRTCompilerSupportTask::class.java,
        ) { registeredTask ->
            registeredTask.localCompilerSupportManifest.set(localRoot.resolve("compiler-support.tsv").toFile())
            registeredTask.outputDirectory.set(outputRoot.toFile())
        }.get()

        try {
            task.merge()
        } catch (error: GradleException) {
            assertTrue(error.message.orEmpty().contains("retired runtime-discovery support kind 'event-source-mapping'"))
            assertFalse(Files.exists(outputRoot.resolve("compiler-support.tsv")))
            return
        }

        throw AssertionError("Expected retired runtime-discovery compiler support rows to fail closed.")
    }

    @Test
    fun merge_compiler_support_task_rejects_malformed_manifest_rows() {
        val project = ProjectBuilder.builder().build()
        val root = Files.createTempDirectory("kotlin-winrt-malformed-compiler-support-test-")
        val localRoot = root.resolve("local")
        val outputRoot = root.resolve("merged")
        Files.createDirectories(localRoot)
        Files.writeString(
            localRoot.resolve("compiler-support.tsv"),
            """
            kind	className	sourceFile	entries
            projection-registrar	io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic	projection-registrar.tsv	1	owner	extra
            """.trimIndent(),
        )
        Files.writeString(
            localRoot.resolve("projection-registrar.tsv"),
            """
            kotlinClassName	projectedTypeName	kind	baseTypeName	metadataClassName	interfaceIid
            windows.foundation.Uri	Windows.Foundation.Uri	RuntimeClass	System.Object	windows.foundation.Uri.Metadata	
            """.trimIndent(),
        )
        val task = project.tasks.register(
            "mergeMalformedWinRTCompilerSupportUnderTest",
            MergeWinRTCompilerSupportTask::class.java,
        ) { registeredTask ->
            registeredTask.localCompilerSupportManifest.set(localRoot.resolve("compiler-support.tsv").toFile())
            registeredTask.outputDirectory.set(outputRoot.toFile())
        }.get()

        try {
            task.merge()
        } catch (error: GradleException) {
            assertTrue(error.message.orEmpty().contains("malformed row 2"))
            assertFalse(Files.exists(outputRoot.resolve("compiler-support.tsv")))
            return
        }

        throw AssertionError("Expected malformed compiler support manifest rows to fail closed.")
    }

    @Test
    fun merge_compiler_support_task_rejects_unexpected_manifest_headers() {
        val project = ProjectBuilder.builder().build()
        val root = Files.createTempDirectory("kotlin-winrt-bad-header-compiler-support-test-")
        val localRoot = root.resolve("local")
        val outputRoot = root.resolve("merged")
        Files.createDirectories(localRoot)
        Files.writeString(
            localRoot.resolve("compiler-support.tsv"),
            """
            kind	className	entries	sourceFile
            projection-registrar	io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic	1	projection-registrar.tsv
            """.trimIndent(),
        )
        Files.writeString(
            localRoot.resolve("projection-registrar.tsv"),
            """
            kotlinClassName	projectedTypeName	kind	baseTypeName	metadataClassName	interfaceIid
            windows.foundation.Uri	Windows.Foundation.Uri	RuntimeClass	System.Object	windows.foundation.Uri.Metadata	
            """.trimIndent(),
        )
        val task = project.tasks.register(
            "mergeBadHeaderWinRTCompilerSupportUnderTest",
            MergeWinRTCompilerSupportTask::class.java,
        ) { registeredTask ->
            registeredTask.localCompilerSupportManifest.set(localRoot.resolve("compiler-support.tsv").toFile())
            registeredTask.outputDirectory.set(outputRoot.toFile())
        }.get()

        try {
            task.merge()
        } catch (error: GradleException) {
            assertTrue(error.message.orEmpty().contains("unexpected header"))
            assertFalse(Files.exists(outputRoot.resolve("compiler-support.tsv")))
            return
        }

        throw AssertionError("Expected unexpected compiler support manifest headers to fail closed.")
    }

    @Test
    fun dependency_identity_include_types_suppress_downstream_projection_roots() {
        val project = ProjectBuilder.builder().build()
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/kotlin-winrt.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(
            dependencyIdentity.toPath(),
            """
            {
              "projectionOwner": "test:fixture-6", "projectionOwnerVersion": "1.0",
              "schemaVersion": 1,
              "projectionShapeVersion": 1,
              "projectionRuntimeAbiVersion": 1,
              "projectionCompilerProtocolVersion": ${WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION},
              "includeNamespaces": ["Microsoft.UI.Xaml.Automation"],
              "includeTypes": ["Windows.ApplicationModel.DataTransfer.DataPackageView"],
              "excludeNamespaces": ["Microsoft.UI.Xaml.Controls"],
              "excludeTypes": []
            }
            """.trimIndent(),
        )
        val model = WinRTMetadataModel(
            listOf(
                WinRTNamespace(
                    "Microsoft.UI.Xaml",
                    listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "DependencyProperty",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                    ),
                ),
                WinRTNamespace(
                    "Microsoft.UI.Xaml.Automation",
                    listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Automation",
                            name = "AutomationProperties",
                            kind = WinRTTypeKind.RuntimeClass,
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "AccessibilityViewProperty",
                                    typeName = "Microsoft.UI.Xaml.DependencyProperty",
                                ),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    "Microsoft.UI.Xaml.Controls",
                    listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Controls",
                            name = "Button",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                    ),
                ),
                WinRTNamespace(
                    "Windows.ApplicationModel.DataTransfer",
                    listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.ApplicationModel.DataTransfer",
                            name = "DataPackageView",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                    ),
                ),
            ),
        )

        assertEquals(
            listOf("Windows.ApplicationModel.DataTransfer.DataPackageView"),
            dependencyProjectedTypeNames(model, listOf(dependencyIdentity)).toList(),
        )
    }

    @Test
    fun dependency_identity_authoring_metadata_index_participates_in_downstream_authoring_discovery() {
        val project = ProjectBuilder.builder().build()
        val root = project.layout.buildDirectory.dir("dependency-authoring-index").get().asFile.toPath()
        val dependencyIdentity = root.resolve("kotlin-winrt.json")
        Files.createDirectories(root)
        Files.writeString(
            dependencyIdentity,
            """
            {
              "projectionOwner": "test:fixture-7", "projectionOwnerVersion": "1.0",
              "schemaVersion": 1,
              "projectionShapeVersion": 1,
              "projectionRuntimeAbiVersion": 1,
              "projectionCompilerProtocolVersion": ${WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION},
              "authoringMetadataIndexRows": ["Microsoft.UI.Xaml.Application\tRuntimeClass\tMicrosoft.UI.Xaml.IApplicationOverrides\t"]
            }
            """.trimIndent(),
        )

        val merged = mergedAuthoringMetadataIndexTypes(
            WinRTMetadataModel(emptyList()),
            listOf(dependencyIdentity.toFile()),
        )

        assertEquals(listOf("Microsoft.UI.Xaml.Application"), merged.map { it.qualifiedName })
        assertEquals("RuntimeClass", merged.single().kind)
        assertEquals(listOf("Microsoft.UI.Xaml.IApplicationOverrides"), merged.single().overridableInterfaces)
        // SDK metadata remains available to the compiler without claiming an RCW in this library.
        assertEquals(emptySet<String>(), dependencyProjectedTypeNames(WinRTMetadataModel(emptyList()), listOf(dependencyIdentity.toFile())))
    }

    @Test
    fun dependency_identity_authored_host_manifest_suppresses_downstream_authored_runtime_class_projection() {
        val project = ProjectBuilder.builder().build()
        val root = project.layout.buildDirectory.dir("dependency-authored-host").get().asFile.toPath()
        val dependencyIdentity = root.resolve("kotlin-winrt.json")
        Files.createDirectories(root)
        Files.writeString(
            dependencyIdentity,
            """
            {
              "projectionOwner": "test:fixture-8", "projectionOwnerVersion": "1.0",
              "schemaVersion": 1,
              "projectionRuntimeAbiVersion": 1,
              "projectionCompilerProtocolVersion": ${WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION},
              "includeTypes": [],
              "projectionShapeVersion": 1,
              "projectedTypes": [],
              "authoredHostManifestRecords": [
                {
                  "assemblyName": "dependency",
                  "hostExportsClass": "sample.DependencyHostExports",
                  "targetArtifact": "dependency.jar",
                  "activatableClasses": ["androidx.compose.ui.window.WinUIXamlApplication"],
                  "activatableClassTargets": {}
                }
              ]
            }
            """.trimIndent(),
        )

        assertEquals(
            setOf("androidx.compose.ui.window.WinUIXamlApplication"),
            dependencyProjectedTypeNames(WinRTMetadataModel(emptyList()), listOf(dependencyIdentity.toFile())),
        )
    }

    @Test
    fun dependency_identity_rejects_projected_types_without_contract_versions() {
        val project = ProjectBuilder.builder().build()
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/kotlin-winrt.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(
            dependencyIdentity.toPath(),
            """
            {
              "includeNamespaces": [],
              "includeTypes": [],
              "projectedTypes": ["SimpleMathComponent.SimpleMath"],
              "excludeNamespaces": [],
              "excludeTypes": []
            }
            """.trimIndent(),
        )
        val model = WinRTMetadataModel(
            listOf(
                WinRTNamespace(
                    "SimpleMathComponent",
                    listOf(
                        WinRTTypeDefinition(
                            namespace = "SimpleMathComponent",
                            name = "SimpleMath",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                    ),
                ),
            ),
        )

        org.junit.Assert.assertThrows(IllegalStateException::class.java) {
            dependencyProjectedTypeNames(model, listOf(dependencyIdentity))
        }
    }

    @Test
    fun dependency_identity_projected_types_bound_downstream_suppression_to_actual_generated_types() {
        val project = ProjectBuilder.builder().build()
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/kotlin-winrt.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(
            dependencyIdentity.toPath(),
            """
            {
              "projectionOwner": "test:fixture-9", "projectionOwnerVersion": "1.0",
              "schemaVersion": 1,
              "projectionRuntimeAbiVersion": 1,
              "projectionCompilerProtocolVersion": ${WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION},
              "includeNamespaces": ["Windows.Data.Json"],
              "includeTypes": [],
              "projectionShapeVersion": 1,
              "projectedTypes": ["SimpleMathComponent.SimpleMath"],
              "excludeNamespaces": [],
              "excludeTypes": []
            }
            """.trimIndent(),
        )
        val model = WinRTMetadataModel(
            listOf(
                WinRTNamespace(
                    "Windows.Data.Json",
                    listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Data.Json",
                            name = "JsonObject",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                    ),
                ),
                WinRTNamespace(
                    "SimpleMathComponent",
                    listOf(
                        WinRTTypeDefinition(
                            namespace = "SimpleMathComponent",
                            name = "SimpleMath",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                    ),
                ),
            ),
        )

        assertEquals(
            listOf("SimpleMathComponent.SimpleMath"),
            dependencyProjectedTypeNames(model, listOf(dependencyIdentity)).toList(),
        )
    }

    @Test
    fun dependency_identity_projection_surface_prevents_downstream_duplicate_generated_fqns() {
        val project = ProjectBuilder.builder().build()
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/kotlin-winrt.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(
            dependencyIdentity.toPath(),
            """
            {
              "projectionOwner": "test:fixture-10", "projectionOwnerVersion": "1.0",
              "schemaVersion": 1,
              "projectionRuntimeAbiVersion": 1,
              "projectionCompilerProtocolVersion": ${WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION},
              "includeNamespaces": ["Sample.Dependency"],
              "includeTypes": [],
              "projectionShapeVersion": 1,
              "projectedTypes": ["Sample.Dependency.SharedWidget", "Sample.Dependency.DerivedWidget"],
              "excludeNamespaces": [],
              "excludeTypes": []
            }
            """.trimIndent(),
        )
        val model = WinRTMetadataModel(
            listOf(
                WinRTNamespace(
                    "Sample.Dependency",
                    listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Dependency",
                            name = "SharedWidget",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Dependency",
                            name = "DerivedWidget",
                            kind = WinRTTypeKind.RuntimeClass,
                            baseTypeName = "Sample.Dependency.SharedWidget",
                        ),
                    ),
                ),
                WinRTNamespace(
                    "Sample.Application",
                    listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Application",
                            name = "AppWidget",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                    ),
                ),
            ),
        )

        val dependencyOwnedTypes = dependencyProjectedTypeNames(model, listOf(dependencyIdentity))
        val filesByPath = KotlinProjectionGenerator(
            emitSupportFiles = true,
            suppressedProjectionTypeNames = dependencyOwnedTypes,
        )
            .generate(model)
            .associateBy { it.relativePath }

        assertEquals(setOf("Sample.Dependency.DerivedWidget", "Sample.Dependency.SharedWidget"), dependencyOwnedTypes)
        assertFalse(filesByPath.containsKey("sample/dependency/DerivedWidget.kt"))
        assertFalse(filesByPath.containsKey("sample/dependency/SharedWidget.kt"))
        assertTrue(filesByPath.containsKey("sample/application/AppWidget.kt"))
        val registrar = filesByPath.getValue("kotlin-winrt-support/projection-registrar.tsv").contents
        assertFalse(registrar.contains("Sample.Dependency.SharedWidget"))
        assertTrue(registrar.contains("Sample.Application.AppWidget"))
    }

    @Test
    fun checked_in_projection_breadth_stays_on_smoke_surface_until_upstream_contracts_close() {
        val projectionsRoot = repositoryRoot().resolve("winrt-projections/src/main")
        val checkedInProjectionFiles = Files.walk(projectionsRoot).use { stream ->
            stream
                .filter(Files::isRegularFile)
                .map { path -> projectionsRoot.relativize(path).toString().replace('\\', '/') }
                .sorted()
                .toList()
        }

        assertEquals(
            listOf(
                "kotlin/io/github/composefluent/winrt/projections/ProjectionModuleMarker.kt",
                "winrt/SimpleMathComponent.dll",
                "winrt/SimpleMathComponent.winmd",
            ),
            checkedInProjectionFiles,
        )
    }

    @Test
    fun application_plugin_resolves_identity_configuration() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.runtimeAsset(project.layout.projectDirectory.file("SimpleMathComponent.dll").asFile.absolutePath)
        }

        val identityConfiguration = project.configurations.getByName("${KOTLIN_WINRT_IDENTITY_CONFIGURATION}ApplicationJvmMain")
        assertFalse(identityConfiguration.isCanBeConsumed)
        assertTrue(identityConfiguration.isCanBeResolved)
        assertEquals(
            KOTLIN_WINRT_IDENTITY_USAGE,
            identityConfiguration.attributes.getAttribute(org.gradle.api.attributes.Usage.USAGE_ATTRIBUTE)?.name,
        )
        project.tasks.named("generateWinAppIdentityJvmMain", GenerateWinAppIdentityTask::class.java).get()
        val stageRuntimeAssets = project.tasks.named("stageWindowsPackageRuntimeAssetsJvmMain", StageWindowsPackageRuntimeAssetsTask::class.java).get()
        assertTrue(stageRuntimeAssets.runtimeAssetFiles.files.any { it.name == "SimpleMathComponent.dll" })
        project.tasks.named("buildWinRTAuthoringHostJvmMain", BuildWinRTAuthoringHostTask::class.java).get()
        project.tasks.named("buildWinAppHostJvmMain", BuildWinAppHostTask::class.java).get()
        project.tasks.named("runWinAppHostJvmMain").get()
        assertEquals("buildWinAppHostJvmMain", project.extensions.extraProperties["kotlinWinAppHostTaskJvmMain"])
        assertEquals("runWinAppHostJvmMain", project.extensions.extraProperties["kotlinWinAppRunHostTaskJvmMain"])
    }

    @Test
    fun plugin_configures_authoring_scanner_classpath_without_application_boilerplate() {
        val project = ProjectBuilder.builder().build()
        project.repositories.mavenCentral()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application {}

        val scannerConfiguration = project.configurations.getByName(KOTLIN_WINRT_COMPILER_PLUGIN_CONFIGURATION)
        val task = project.tasks.named("generateWinRTProjections", GenerateWinRTProjectionsTask::class.java).get()
        val scannerClasspathNames = task.authoringScannerClasspath.files.map { it.name }.toSet()

        assertTrue(scannerConfiguration.dependencies.isNotEmpty())
        assertTrue(
            scannerClasspathNames.joinToString("\n"),
            scannerClasspathNames.any { it.contains("kotlin-compiler", ignoreCase = true) },
        )
    }

    @Test
    fun resolvable_identity_configuration_does_not_mutate_after_resolution() {
        val root = ProjectBuilder.builder().withName("root").build()
        val application = ProjectBuilder.builder().withName("app").withParent(root).build()
        val library = ProjectBuilder.builder().withName("lib").withParent(root).build()

        library.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        application.pluginManager.apply("java")
        application.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        application.dependencies.add("implementation", application.dependencies.project(mapOf("path" to ":lib")))
        application.extensions.getByType(WindowsExtension::class.java).application {}

        val identityConfiguration = application.configurations.getByName("${KOTLIN_WINRT_IDENTITY_CONFIGURATION}ApplicationJvmMain")
        identityConfiguration.incoming.artifactView { view ->
            view.isLenient = true
            view.attributes.attribute(
                Usage.USAGE_ATTRIBUTE,
                application.objects.named(Usage::class.java, KOTLIN_WINRT_IDENTITY_USAGE),
            )
        }.files.files

        application.dependencies.add("implementation", application.dependencies.create("sample:late-dependency:1.0"))

        assertEquals(org.gradle.api.artifacts.Configuration.State.RESOLVED, identityConfiguration.state)
    }

    @Test
    fun application_plugin_uses_gradle_application_main_class_for_native_host() {
        val project = ProjectBuilder.builder().withName("sample-app").build()

        project.pluginManager.apply("java")
        project.pluginManager.apply("application")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(org.gradle.api.plugins.JavaApplication::class.java).mainClass.set("sample.MainKt")
        project.extensions.getByType(WindowsExtension::class.java).application {}

        val task = project.tasks.named("buildWinAppHostJvmMain", BuildWinAppHostTask::class.java).get()

        assertEquals("sample.MainKt", task.mainClass.get())
        assertEquals("sample-app", task.executableBaseName.get())
        assertFalse(task.console.get())
    }

    @Test
    fun application_plugin_can_enable_console_native_host() {
        val project = ProjectBuilder.builder().withName("sample-app").build()

        project.pluginManager.apply("java")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.mainClass.set("sample.MainKt")
            application.console.set(true)
        }

        val task = project.tasks.named("buildWinAppHostJvmMain", BuildWinAppHostTask::class.java).get()

        assertTrue(task.console.get())
    }

    @Test
    fun application_plugin_uses_appx_resources_manifest_by_default_and_prefers_explicit_manifest() {
        val projectDir = Files.createTempDirectory("kotlin-appx-resources-default-test-")
        val appxResources = projectDir.resolve("src/main/appxResources")
        Files.createDirectories(appxResources)
        val defaultManifest = appxResources.resolve("AppxManifest.xml")
        val explicitManifest = projectDir.resolve("custom-AppxManifest.xml")
        Files.writeString(defaultManifest, appxManifestXml(identityName = "Default.Manifest"))
        Files.writeString(explicitManifest, appxManifestXml(identityName = "Explicit.Manifest"))

        val defaultProject = ProjectBuilder.builder()
            .withName("default-manifest-app")
            .withProjectDir(projectDir.toFile())
            .build()
        defaultProject.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        defaultProject.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.packageType.set(WindowsPackageType.Packaged)
        }
        val defaultStageTask = defaultProject.tasks
            .named("stageWinAppPackageJvmMain", StageWinAppPackageTask::class.java)
            .get()
        assertEquals(setOf(defaultManifest.toFile()), defaultStageTask.appxManifestFiles.files)
        val defaultRuntimeTask = defaultProject.tasks
            .named("stageWindowsPackageRuntimeAssetsJvmMain", StageWindowsPackageRuntimeAssetsTask::class.java)
            .get()
        assertEquals(setOf(defaultManifest.toFile()), defaultRuntimeTask.appxManifestFiles.files)

        val explicitProject = ProjectBuilder.builder()
            .withName("explicit-manifest-app")
            .withProjectDir(projectDir.toFile())
            .build()
        explicitProject.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        explicitProject.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.packageType.set(WindowsPackageType.Packaged)
            application.appxManifest(explicitManifest)
        }
        val explicitStageTask = explicitProject.tasks
            .named("stageWinAppPackageJvmMain", StageWinAppPackageTask::class.java)
            .get()
        assertEquals(setOf(explicitManifest.toFile()), explicitStageTask.appxManifestFiles.files)
    }

    @Test
    fun application_plugin_excludes_target_appx_resources_from_default_pri_scans() {
        val projectDir = Files.createTempDirectory("kotlin-appx-resources-pri-exclusion-test-")
        val appxResources = projectDir.resolve("src/main/appxResources")
        Files.createDirectories(appxResources.resolve("Assets"))
        Files.writeString(appxResources.resolve("Assets/Square44x44Logo.png"), "asset")
        Files.writeString(appxResources.resolve("AppxManifest.xml"), appxManifestXml())

        val project = ProjectBuilder.builder()
            .withName("appx-resources-pri-exclusion-app")
            .withProjectDir(projectDir.toFile())
            .build()
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.packageType.set(WindowsPackageType.Packaged)
        }

        val stageTask = project.tasks
            .named("stageWinAppPackageJvmMain", StageWinAppPackageTask::class.java)
            .get()
        assertTrue(stageTask.defaultAppxResourceRoots.get().contains(appxResources.toString()))
        assertFalse(stageTask.defaultProjectPriResourceFiles.files.any { it.toPath().startsWith(appxResources) })
        assertFalse(stageTask.defaultProjectPriLayoutFiles.files.any { it.toPath().startsWith(appxResources) })
        assertFalse(stageTask.defaultProjectPriContentFiles.files.any { it.toPath().startsWith(appxResources) })
    }

    @Test
    fun application_host_infers_kmp_jvm_target_runtime_classpath_and_jar() {
        val project = ProjectBuilder.builder().withName("sample-app").build()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).apply {
            jvm("winuiJvm")
            mingwX64("winuiMingw") {
                binaries {
                    executable()
                }
            }
        }
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.mainClass.set("sample.MainKt")
        }

        val hostTask = project.tasks.named("buildWinAppHostWinuiJvmMain", BuildWinAppHostTask::class.java).get()
        val hostDependencies = taskDependencyNames(hostTask)
        val stagePackageTask = project.tasks.named(
            "stageWinAppPackageWinuiJvmMain",
            StageWinAppPackageTask::class.java,
        ).get()
        val stagePackageDependencies = taskDependencyNames(stagePackageTask)
        val nativeRunTask = project.tasks.named("runReleaseExecutableWinuiMingw", Exec::class.java).get()

        assertTrue(project.configurations.getByName("winuiJvmRuntimeClasspath").isCanBeResolved)
        assertTrue("buildWinAppHost dependencies: $hostDependencies", "winuiJvmJar" in hostDependencies)
        assertFalse(
            "JVM variant must not link the unrelated mingw executable: $stagePackageDependencies",
            "linkReleaseExecutableWinuiMingw" in stagePackageDependencies,
        )
        assertFalse("buildWinAppHost must not depend on mingw native link tasks: $hostDependencies", "linkReleaseExecutableWinuiMingw" in hostDependencies)
        assertFalse(
            "an unrelated native run task must not stage the selected JVM application layout: ${taskDependencyNames(nativeRunTask)}",
            "stageWinAppPackageWinuiJvmMain" in taskDependencyNames(nativeRunTask),
        )
    }

    @Test
    fun application_host_uses_the_selected_non_main_jvm_compilation_archive() {
        val project = ProjectBuilder.builder().withName("sample-app").build()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        val target = kotlin.jvm("customJvm")
        val smokeCompilation = target.compilations.create("smoke")
        project.tasks.register("customJvmSmokeJar", Jar::class.java)
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.mainClass.set("sample.MainKt")
            application.variants.create("customJvmSmoke") { it.variant("customJvm:smoke") }
        }
        (project as org.gradle.api.internal.project.ProjectInternal).evaluate()

        val archiveTaskName = smokeCompilation.archiveTaskName ?: "customJvmSmokeJar"
        val hostTask = project.tasks.named("buildWinAppHostCustomJvmSmoke", BuildWinAppHostTask::class.java).get()
        val hostDependencies = taskDependencyNames(hostTask)

        assertTrue("Host dependencies: $hostDependencies", archiveTaskName in hostDependencies)
        assertFalse("The main compilation archive must not be selected.", "customJvmJar" in hostDependencies)
        assertTrue(project.configurations.getByName(smokeCompilation.runtimeDependencyConfigurationName).isCanBeResolved)
    }

    @Test
    fun application_host_task_graph_includes_generation_support_staging_and_host_prerequisites() {
        val project = ProjectBuilder.builder().withName("sample-app").build()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.mainClass.set("sample.MainKt")
        }

        val hostTask = project.tasks.named("buildWinAppHostWinuiJvmMain", BuildWinAppHostTask::class.java).get()
        val runTask = project.tasks.named("runWinAppHostWinuiJvmMain").get()
        val hostDependencies = taskDependencyNames(hostTask)
        val runDependencies = taskDependencyNames(runTask)

        listOf(
            "generateWinRTProjections",
            "mergeWinRTCompilerSupport",
            "stageWinAppPackageWinuiJvmMain",
            "stageWindowsPackageRuntimeAssetsWinuiJvmMain",
            "buildWinRTAuthoringHostWinuiJvmMain",
            "winuiJvmJar",
        ).forEach { expected ->
            assertTrue("buildWinAppHost dependencies: $hostDependencies", expected in hostDependencies)
        }
        assertTrue("runWinAppHost dependencies: $runDependencies", "buildWinAppHostWinuiJvmMain" in runDependencies)
    }

    @Test
    fun projected_nuget_restoration_is_deferred_to_winapp_tasks() {
        // CsWinRTPrepareProjection consumes resolved package inputs; it does not own restore.
        val project = ProjectBuilder.builder().withName("deferred-nuget").build()
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        extension.packageReferences.nugetPackage("Sample.Package", "1.0.0")
        extension.packageReferences.type("Sample.IProbe")
        extension.metadataInputs.add("nuget:Sample.Raw@2.0.0")
        val generation = project.tasks.named("generateWinRTProjections", GenerateWinRTProjectionsTask::class.java).get()
        val restore = project.tasks.named("restoreWinAppDependencies").get()
        val ideImport = project.tasks.register("prepareKotlinIdeaImport").get()
        assertTrue(generation.taskDependencies.getDependencies(generation).contains(restore))
        assertTrue(ideImport.taskDependencies.getDependencies(ideImport).contains(project.tasks.named("generateWinRTReferenceProjections").get()))
        assertFalse(ideImport.taskDependencies.getDependencies(ideImport).contains(generation))
        assertTrue(generation.nugetPackages.get().contains("Sample.Raw@2.0.0"))
        assertTrue((restore as RestoreWinAppDependenciesTask).nugetPackages.get().contains("Sample.Raw@2.0.0"))
        (project as org.gradle.api.internal.project.ProjectInternal).evaluate()
        assertFalse(Files.exists(project.projectDir.toPath().resolve(".gradle/kotlin-winrt/prepared-nuget")))
        assertTrue(generation.projectionSourceCacheDirectory.isPresent)
    }

    @Test
    fun configuration_defers_local_winmd_sources_to_generation_task() {
        val projectDir = localWinmdProject()

        // A distributed plugin has no plugin-under-test metadata beside its jar.
        // NuGet-only configuration must reuse its bundled generator dependencies even
        // when the consumer has not declared Maven repositories for Kotlin compilation.
        writeGradleFile(projectDir.resolve("settings.gradle.kts"), "rootProject.name = \"nuget-sync-without-maven\"")
        val pluginClasspath = GradleRunner.create().withPluginClasspath().pluginClasspath
        val pluginJar = pluginClasspath.single { it.name.startsWith("windows-toolkit-gradle-plugin-") && it.extension == "jar" }
        val distributedJar = projectDir.resolve("plugin-distribution/${pluginJar.name}")
        Files.createDirectories(distributedJar.parent)
        Files.copy(pluginJar.toPath(), distributedJar)
        val isolatedClasspath = pluginClasspath.map { if (it == pluginJar) distributedJar.toFile() else it }

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath(isolatedClasspath)
            .withArguments("help", "--offline", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":help")?.outcome)
        assertFalse(Files.exists(projectDir.resolve("build/generated/kotlin-winrt/src/jvmMain/kotlin")))
        // Configuration needs no tool resolution; execution resolves the compiler's dependencies.
        Files.writeString(projectDir.resolve("build.gradle"), "\nrepositories { mavenCentral() }\n",
            java.nio.file.StandardOpenOption.APPEND)
        val generation = GradleRunner.create().withProjectDir(projectDir.toFile())
            .withPluginClasspath(isolatedClasspath)
            .withArguments("generateWinRTProjections", "--offline", "--stacktrace").build()
        assertEquals(TaskOutcome.SUCCESS, generation.task(":generateWinRTProjections")?.outcome)
        assertTrue(
            Files.walk(projectDir.resolve("build/generated/kotlin-winrt/src/jvmMain/kotlin")).use { stream ->
                stream.anyMatch { path -> path.fileName.toString().endsWith(".kt") }
            },
        )
    }

    @Test
    fun prepared_static_materialization_removes_legacy_generated_shards_and_preserves_user_sources() {
        val root = Files.createTempDirectory("kotlin-winrt-static-shard-migration")
        val prepared = Files.createDirectories(root.resolve("prepared"))
        val output = Files.createDirectories(root.resolve("output"))
        Files.writeString(prepared.resolve("sample_0.kt"), "class Current")
        Files.writeString(output.resolve("sample.kt"), "@file:Suppress(\"KOTLIN_WINRT_GENERATED\")\nclass Old")
        Files.writeString(output.resolve("Overlay.kt"), "class Overlay")
        val businessOverlay = "// KOTLIN_WINRT_BUSINESS_OVERLAY\n@file:Suppress(\"KOTLIN_WINRT_GENERATED\")\nclass BusinessOverlay"
        Files.writeString(output.resolve("BusinessOverlay.kt"), businessOverlay)
        // A manifest may already exist from an earlier sync while task-owned shards
        // from before that sync still exist outside its inventory.
        Files.writeString(output.resolve(".kotlin-winrt-prepared-static-files.tsv"), "sample_0.kt\n")
        materializePreparedStaticSources(prepared, output)
        assertFalse(Files.exists(output.resolve("sample.kt")))
        assertEquals("class Current", Files.readString(output.resolve("sample_0.kt")))
        assertEquals("class Overlay", Files.readString(output.resolve("Overlay.kt")))
        assertEquals(businessOverlay, Files.readString(output.resolve("BusinessOverlay.kt")))
        Files.writeString(output.resolve("legacy.kt"), "@file:Suppress(\"KOTLIN_WINRT_GENERATED\")\nclass Legacy")
        clearPreparedStaticSources(output)
        assertFalse(Files.exists(output.resolve("sample_0.kt")))
        assertFalse(Files.exists(output.resolve("legacy.kt")))
        assertEquals("class Overlay", Files.readString(output.resolve("Overlay.kt")))
        assertEquals(businessOverlay, Files.readString(output.resolve("BusinessOverlay.kt")))
    }

    @Test
    fun local_winmd_sync_replaces_changed_inputs_and_filters_without_touching_user_sources() {
        // Gradle lifecycle adaptation: the same namespace writer input must be reflected
        // after configuration changes, as in cswinrt/main.cpp's filtered namespace output.
        val projectDir = Files.createTempDirectory("kotlin-winrt-nuget-sync-lifecycle-")
        writeMinimalGradleFixture(projectDir, "nuget-sync-lifecycle")
        for ((version, name) in listOf("1.0.0" to "IFirst", "2.0.0" to "ISecond")) {
            WinRTPortableExecutableMetadataWriter.writeProjectionFixtureWinmd(
                assemblyName = "Sample",
                interfaces = listOf(WinRTPortableExecutableInterfaceDescriptor(
                    interfaceName = "Sample.$name",
                    iid = "00000000-0000-0000-0000-000000000001",
                )),
                runtimeClasses = emptyList(),
                outputFile = projectDir.resolve("nuget-cache/sample.package/$version/metadata/Sample.winmd"),
            )
        }
        fun sync(version: String?, excluded: Boolean = false) {
            writeGradleFile(projectDir.resolve("build.gradle"), """
                plugins { id "io.github.compose-fluent.windows-toolkit" }
                windows {
                    packageReferences {
                        restoreNuGetPackages.set(false)
                        ${version?.let { "winmd file('nuget-cache/sample.package/$it/metadata/Sample.winmd').absolutePath\nnamespace 'Sample'" }.orEmpty()}
                        ${if (excluded) "excludeNamespace 'Sample'" else ""}
                    }
                }
            """.trimIndent())
            GradleRunner.create().withProjectDir(projectDir.toFile()).withPluginClasspath()
                .withArguments("generateWinRTProjections", "--offline", "--stacktrace").build()
        }
        val output = projectDir.resolve("build/generated/kotlin-winrt/src/jvmMain/kotlin")
        fun containsInterface(name: String): Boolean = Files.walk(output).use { files ->
            files.filter { Files.isRegularFile(it) && it.toString().endsWith(".kt") }
                .anyMatch { Files.readString(it).contains("interface $name") }
        }
        sync("1.0.0")
        assertTrue(containsInterface("IFirst"))
        val overlay = output.resolve("Overlay.kt")
        Files.writeString(overlay, "class Overlay")
        val firstFile = output.resolve("sample/sample.kt")
        val timestamp = Files.getLastModifiedTime(firstFile)
        sync("1.0.0")
        assertEquals(timestamp, Files.getLastModifiedTime(firstFile))
        sync("2.0.0")
        assertFalse(containsInterface("IFirst"))
        assertTrue(containsInterface("ISecond"))
        sync("2.0.0", excluded = true)
        assertFalse(containsInterface("ISecond"))
        sync(null)
        assertFalse(containsInterface("IFirst"))
        assertFalse(containsInterface("ISecond"))
        assertEquals("class Overlay", Files.readString(overlay))
    }

    @Test
    fun configuration_sync_defers_missing_nuget_until_restore_task() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-nuget-sync-missing-test-")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-nuget-sync-missing-test")
        fun configure(restore: Boolean) {
            writeGradleFile(projectDir.resolve("build.gradle"), """
                plugins { id "io.github.compose-fluent.windows-toolkit" }
                windows {
                    packageReferences {
                        restoreNuGetPackages.set($restore)
                        nugetPackage "Sample.Missing.Package", "1.0.0"
                        type "Sample.IProbe"
                    }
                }
            """.trimIndent())
        }
        configure(true)
        val offline = GradleRunner.create().withProjectDir(projectDir.toFile()).withPluginClasspath()
            .withArguments("help", "--offline", "--stacktrace").build()
        assertEquals(TaskOutcome.SUCCESS, offline.task(":help")?.outcome)
        configure(false)
        val disabled = GradleRunner.create().withProjectDir(projectDir.toFile()).withPluginClasspath()
            .withArguments("help", "--stacktrace").build()
        assertEquals(TaskOutcome.SUCCESS, disabled.task(":help")?.outcome)
        val generation = GradleRunner.create().withProjectDir(projectDir.toFile()).withPluginClasspath()
            .withArguments("generateWinRTProjections", "--stacktrace").buildAndFail()
        assertTrue(generation.output, generation.output.contains("no verified lock/cache"))
    }

    @Test
    fun configuration_cache_sync_repairs_deleted_local_winmd_sources() {
        assumeTrue(System.getProperty("os.name").contains("Windows", ignoreCase = true))
        val projectDir = localWinmdProject()

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("generateWinRTProjections", "--configuration-cache", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTProjections")?.outcome)
        assertTrue(
            Files.walk(projectDir.resolve("build/generated/kotlin-winrt/src/jvmMain/kotlin")).use { stream ->
                stream.anyMatch { path -> path.fileName.toString().endsWith(".kt") }
            },
        )
        assertTrue(result.output.contains("Configuration cache entry stored"))
        val output = projectDir.resolve("build/generated/kotlin-winrt/src/jvmMain/kotlin")
        val generated = Files.walk(output).use { paths -> paths.filter { it.toString().endsWith(".kt") }.toList() }
        val expected = generated.associateWith(Files::readString)
        // The first cold configuration observed absent cache/output paths before creating them.
        // Capture their settled state before asserting reuse and deletion invalidation.
        GradleRunner.create().withProjectDir(projectDir.toFile()).withPluginClasspath()
            .withArguments("generateWinRTProjections", "--configuration-cache", "--stacktrace").build()
        val repeat = GradleRunner.create().withProjectDir(projectDir.toFile()).withPluginClasspath()
            .withArguments("generateWinRTProjections", "--configuration-cache", "--stacktrace").build()
        assertTrue(repeat.output, repeat.output.contains("Reusing configuration cache"))
        Files.delete(generated.first())
        val repaired = GradleRunner.create().withProjectDir(projectDir.toFile()).withPluginClasspath()
            .withArguments("generateWinRTProjections", "--configuration-cache", "--stacktrace").build()
        assertTrue(repaired.output, repaired.output.contains("Reusing configuration cache"))
        expected.forEach { (path, contents) -> assertEquals(contents, Files.readString(path)) }
    }

    @Test
    fun ide_import_preparation_preserves_identity_producer_dependencies() {
        // CsWinRTIncludeProjection preserves generated Compile inputs across design-time passes.
        val project = ProjectBuilder.builder().withName("ide-identity-producer-test").build()
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val producer = project.tasks.register("produceIdentity")
        val generation = project.tasks.named("generateWinRTReferenceProjections", GenerateWinRTProjectionsTask::class.java).get()
        generation.dependencyIdentityFiles.from(
            project.files(project.layout.buildDirectory.file("producer/identity.json")).builtBy(producer),
        )
        val ideImport = project.tasks.register("prepareKotlinIdeaImport").get()
        assertTrue(ideImport.taskDependencies.getDependencies(ideImport).contains(generation))
        assertTrue(generation.taskDependencies.getDependencies(generation).contains(producer.get()))
        val generated = generation.outputDirectory.get().asFile.resolve("sample/sample.kt")
        generated.parentFile.mkdirs()
        val source = "@file:Suppress(\"KOTLIN_WINRT_GENERATED\")\ninterface IProbe"
        generated.writeText(source)
        (project as org.gradle.api.internal.project.ProjectInternal).evaluate()
        assertTrue("Deferred IDE preparation must retain the last generated projection", generated.isFile)
        assertEquals(source, generated.readText())
    }

    @Test
    fun projection_identity_does_not_require_native_linking_but_packaging_identity_does() {
        // CsWinRT projection input preparation precedes compilation; DLL packaging is a build concern.
        val root = ProjectBuilder.builder().withName("root").build()
        val producer = ProjectBuilder.builder().withName("producer").withParent(root).build()
        producer.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        producer.extensions.getByType(KotlinMultiplatformExtension::class.java).mingwX64 {
            binaries.sharedLib()
        }
        producer.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        (producer as org.gradle.api.internal.project.ProjectInternal).evaluate()

        val projectionIdentity = producer.tasks.named("prepareWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()
        val packagingIdentity = producer.tasks.named("generateWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()
        val link = producer.tasks.named("linkReleaseSharedMingwX64").get()
        assertFalse(link in projectionIdentity.taskDependencies.getDependencies(projectionIdentity))
        assertTrue(projectionIdentity.authoredTargetArtifactFiles.isEmpty)
        assertTrue(link in packagingIdentity.taskDependencies.getDependencies(packagingIdentity))

        val consumer = ProjectBuilder.builder().withName("consumer").withParent(root).build()
        consumer.pluginManager.apply("java")
        consumer.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        consumer.dependencies.add("implementation", consumer.dependencies.project(mapOf("path" to ":producer")))
        val generation = consumer.tasks.named("generateWinRTProjections", GenerateWinRTProjectionsTask::class.java).get()
        assertEquals(setOf(projectionIdentity.outputFile.get().asFile), generation.dependencyIdentityFiles.files)
        assertEquals(setOf(projectionIdentity), generation.dependencyIdentityFiles.buildDependencies.getDependencies(null))
    }

    @Test
    fun prepared_static_implementation_fingerprint_tracks_jar_and_classes_content() {
        val root = Files.createTempDirectory("kotlin-winrt-prepared-fingerprint-test-")
        val classesRoot = root.resolve("classes")
        Files.createDirectories(classesRoot.resolve("io/github/composefluent/winrt/projections/generator"))
        val classFile = classesRoot.resolve("io/github/composefluent/winrt/projections/generator/Generator.class")
        Files.write(classFile, byteArrayOf(1, 2, 3))

        val jar = root.resolve("generator.jar")
        fun writeJar(bytes: ByteArray) {
            JarOutputStream(Files.newOutputStream(jar)).use { output ->
                output.putNextEntry(JarEntry("io/github/composefluent/winrt/projections/generator/Generator.class"))
                output.write(bytes)
                output.closeEntry()
            }
        }
        writeJar(byteArrayOf(4, 5, 6))

        val initial = preparedStaticImplementationFingerprint(listOf(classesRoot, jar))
        assertEquals(
            initial,
            preparedStaticImplementationFingerprint(listOf(jar, classesRoot)),
        )

        val relocated = root.resolve("relocated")
        Files.createDirectories(relocated)
        Files.copy(jar, relocated.resolve("other.jar"))
        assertEquals(initial, preparedStaticImplementationFingerprint(listOf(classesRoot, relocated.resolve("other.jar"))))
        Files.writeString(classesRoot.resolve("unrelated-plugin-code.class"), "changed diagnostics")
        val lowering = classesRoot.resolve("io/github/composefluent/winrt/compiler/callsites/lowering/Backend.class")
        Files.createDirectories(lowering.parent)
        Files.writeString(lowering, "changed compiler lowering")
        assertEquals(initial, preparedStaticImplementationFingerprint(listOf(classesRoot, jar)))
        Files.write(classFile, byteArrayOf(1, 2, 4))
        val changedClasses = preparedStaticImplementationFingerprint(listOf(classesRoot, jar))
        assertFalse(changedClasses == initial)

        writeJar(byteArrayOf(4, 5, 7))
        val changedJar = preparedStaticImplementationFingerprint(listOf(classesRoot, jar))
        assertFalse(changedJar == changedClasses)
    }

    private fun localWinmdProject(): Path {
        val projectDir = Files.createTempDirectory("kotlin-winrt-nuget-sync-preparation-test-")
        val packageRoot = projectDir.resolve("nuget-cache/sample.package/1.0.0")
        WinRTPortableExecutableMetadataWriter.writeProjectionFixtureWinmd(
            assemblyName = "Sample",
            interfaces = listOf(
                WinRTPortableExecutableInterfaceDescriptor(
                    interfaceName = "Sample.IProbe",
                    iid = "00000000-0000-0000-0000-000000000001",
                ),
            ),
            runtimeClasses = emptyList(),
            outputFile = packageRoot.resolve("metadata/Sample.winmd"),
        )
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-nuget-sync-preparation-test")
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "io.github.compose-fluent.windows-toolkit"
            }

            windows {
                packageReferences {
                    restoreNuGetPackages.set(false)
                    winmd file("nuget-cache/sample.package/1.0.0/metadata/Sample.winmd").absolutePath
                    type "Sample.IProbe"
                }
            }
            """.trimIndent(),
        )
        return projectDir
    }
}
