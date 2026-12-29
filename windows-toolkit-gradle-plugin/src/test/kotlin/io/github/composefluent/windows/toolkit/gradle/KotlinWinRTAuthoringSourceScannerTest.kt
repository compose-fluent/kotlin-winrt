package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.compiler.authoring.KotlinWinRTAuthoredTypeCandidate
import io.github.composefluent.winrt.compiler.authoring.KotlinWinRTAuthoringCandidateFile
import io.github.composefluent.winrt.compiler.authoring.KotlinWinRTAuthoringMetadataModel
import io.github.composefluent.winrt.compiler.authoring.KotlinWinRTAuthoringTypeDetailsRenderer
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeDefinition
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeValue
import io.github.composefluent.winrt.metadata.WinRTEnumMemberDefinition
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

class KotlinWinRTAuthoringSourceScannerTest {
    private fun sampleRuntimeClass(name: String) =
        WinRTTypeDefinition(namespace = "Sample", name = name, kind = WinRTTypeKind.RuntimeClass)

    private fun sampleInterface(name: String, iid: String, vararg methods: WinRTMethodDefinition) =
        WinRTTypeDefinition(
            namespace = "Sample", name = name, kind = WinRTTypeKind.Interface,
            iid = io.github.composefluent.winrt.runtime.Guid(iid), methods = methods.toList(),
        )

    private fun method(name: String, result: String, vararg parameters: WinRTParameterDefinition) =
        WinRTMethodDefinition(name = name, returnTypeName = result, parameters = parameters.toList())

    private fun inArray(name: String, element: String) = WinRTParameterDefinition(
        name = name, typeName = "Array<$element>", typeSignature = WinRTTypeRef.array(WinRTTypeRef.named(element)),
    )

    private fun outArray(name: String, element: String) = WinRTParameterDefinition(
        name = name, typeName = "Array<$element>",
        direction = io.github.composefluent.winrt.metadata.WinRTParameterDirection.Out,
        typeIsByRef = true, isOutParameter = true,
        typeSignature = WinRTTypeRef.array(WinRTTypeRef.named(element), isByRef = true),
    )

    private fun metadataModelOf(namespace: String, vararg types: WinRTTypeDefinition) =
        WinRTMetadataModel(namespaces = listOf(WinRTNamespace(name = namespace, types = types.toList())))

    private fun assertRenderingFails(
        candidate: KotlinWinRTAuthoredTypeCandidate,
        metadata: WinRTMetadataModel,
        output: Path,
        diagnostic: String,
    ) {
        val failure = runCatching {
            KotlinWinRTAuthoringTypeDetailsRenderer.renderTo(listOf(candidate), metadata, output)
        }.exceptionOrNull()
        assertTrue("Expected IllegalArgumentException, got $failure", failure is IllegalArgumentException)
        assertContainsAll(failure!!.message.orEmpty(), diagnostic)
        assertFalse(Files.exists(output.resolve("sample/WinRT_${candidate.className}_TypeDetails.kt")))
    }

    private fun applicationCandidate(name: String, overrides: String = "Microsoft.UI.Xaml.IApplicationOverrides") =
        KotlinWinRTAuthoredTypeCandidate(
            packageName = "sample", className = name, sourceTypeName = "sample.$name",
            winRTBaseClassName = "Microsoft.UI.Xaml.Application",
            winRTInterfaceNames = listOf(overrides), overridableInterfaceNames = listOf(overrides),
        )

    private fun overrideCandidate(name: String, base: String, overrides: String) =
        KotlinWinRTAuthoredTypeCandidate(
            packageName = "sample", className = name, sourceTypeName = "sample.$name",
            winRTBaseClassName = base, winRTInterfaceNames = listOf(overrides),
            overridableInterfaceNames = listOf(overrides), isPublic = false,
        )

    private fun interfaceCandidate(name: String, interfaceName: String, isPublic: Boolean) =
        KotlinWinRTAuthoredTypeCandidate(
            packageName = "sample", className = name, sourceTypeName = "sample.$name",
            winRTBaseClassName = null, winRTInterfaceNames = listOf(interfaceName),
            overridableInterfaceNames = emptyList(), isPublic = isPublic,
        )

    private fun sampleOverrideCandidate(baseName: String) =
        overrideCandidate("Local$baseName", "Sample.$baseName", "Sample.I${baseName}Overrides")

    private fun renderSampleTypeDetails(candidate: KotlinWinRTAuthoredTypeCandidate, model: WinRTMetadataModel): String {
        val output = Files.createTempDirectory("kotlin-winrt-authoring-details-")
        try {
            KotlinWinRTAuthoringTypeDetailsRenderer.renderTo(listOf(candidate), model, output)
            return output.resolve("sample/WinRT_${candidate.className}_TypeDetails.kt").readText()
        } finally {
            output.toFile().deleteRecursively()
        }
    }

    @Test
    fun empty_compiler_candidates_replace_stale_fragment_details_without_loading_winmd() {
        val project = ProjectBuilder.builder().build()
        val root = project.layout.buildDirectory.get().asFile.toPath()
        val output = root.resolve("details")
        val stale = Files.createDirectories(output.resolve("sourceSets/main/sample")).resolve("WinRT_Old_TypeDetails.kt")
        Files.writeString(stale, "class Old")
        val candidates = Files.createFile(root.resolve("candidates.tsv"))
        val task = project.tasks.register("emptyDetails", GenerateWinRTCompilerAuthoredTypeDetailsTask::class.java).get()
        task.compilerCandidates.from(candidates)
        task.metadataInputs.set(listOf(root.resolve("missing.winmd").toString()))
        task.includeWindowsSdkExtensions.set(false)
        task.authoringAssemblyName.set("Sample")
        task.outputDirectory.set(output.toFile())
        task.generate()

        val registrar = output.resolve("io/github/composefluent/winrt/projections/support/WinRTAuthoringTypeDetailsRegistrar_Sample.kt")
        assertFalse(Files.exists(stale))
        assertTrue(registrar.readText().contains("registerOnce"))
        Files.delete(candidates)
        Files.delete(registrar)
        task.generate()
        assertTrue(Files.exists(registrar))
    }

    @Test
    fun recreates_generated_file_spelling_after_case_only_type_rename() {
        val output = Files.createTempDirectory("kotlin-winrt-authoring-case-")
        val candidate = applicationCandidate("Widget")
        KotlinWinRTAuthoringTypeDetailsRenderer.renderTo(listOf(candidate), model(), output)
        val renamed = candidate.copy(className = "WIDGET", sourceTypeName = "sample.WIDGET")
        KotlinWinRTAuthoringTypeDetailsRenderer.renderTo(listOf(renamed), model(), output)

        val names = Files.list(output.resolve("sample")).use { paths ->
            paths.map { it.fileName.toString() }.toList()
        }
        assertTrue(names.contains("WinRT_WIDGET_TypeDetails.kt"))
        assertFalse(names.contains("WinRT_Widget_TypeDetails.kt"))
        val generated = output.resolve("sample/WinRT_WIDGET_TypeDetails.kt")
        assertTrue(generated.readText().contains("WinRT_WIDGET_TypeDetails"))
        val modified = Files.getLastModifiedTime(generated)
        KotlinWinRTAuthoringTypeDetailsRenderer.renderTo(listOf(renamed), model(), output)
        assertEquals(modified, Files.getLastModifiedTime(generated))
    }

    @Test
    fun reads_authored_candidate_file_rows() {
        val input = Files.createTempFile("kotlin-winrt-authored-candidates-", ".tsv")
        input.writeText(
            "sample\tApp\tsample.App\tMicrosoft.UI.Xaml.Application\tMicrosoft.UI.Xaml.IApplicationOverrides\tMicrosoft.UI.Xaml.IApplicationOverrides\ttrue\n",
        )

        val candidate = KotlinWinRTAuthoringCandidateFile.read(input).single()

        assertEquals("sample", candidate.packageName)
        assertEquals("App", candidate.className)
        assertEquals("sample.App", candidate.sourceTypeName)
        assertEquals("Microsoft.UI.Xaml.Application", candidate.winRTBaseClassName)
        assertEquals(listOf("Microsoft.UI.Xaml.IApplicationOverrides"), candidate.winRTInterfaceNames)
        assertEquals(listOf("Microsoft.UI.Xaml.IApplicationOverrides"), candidate.overridableInterfaceNames)
        assertTrue(candidate.isPublic)
    }

    @Test
    fun rejects_invalid_authored_candidate_rows() {
        val prefix = "sample\tApp\tsample.App"
        val overrides = "Microsoft.UI.Xaml.IApplicationOverrides"
        val row = "$prefix\tMicrosoft.UI.Xaml.Application\t$overrides\t$overrides"
        for ((case, inputRow) in listOf(
            "malformed" to prefix,
            "list" to "$prefix\tMicrosoft.UI.Xaml.Application\t$overrides;;Other.Interface\t$overrides\ttrue",
            "visibility" to "$row\tnot-a-boolean",
            "extra-columns" to "$row\ttrue\textra",
        )) {
            val input = Files.createTempFile("kotlin-winrt-authored-candidates-$case-", ".tsv")
            input.writeText("$inputRow\n")
            val error = runCatching { KotlinWinRTAuthoringCandidateFile.read(input) }.exceptionOrNull()
            assertTrue("$case: $error", error is IllegalArgumentException)
            assertContainsAll(error!!.message.orEmpty(), "kotlin-winrt authored candidate row 1")
        }
    }

    @Test
    fun validates_matching_scanner_and_compiler_authored_candidate_files() {
        val scanner = Files.createTempFile("kotlin-winrt-scanner-candidates-", ".tsv")
        val compiler = Files.createTempFile("kotlin-winrt-compiler-candidates-", ".tsv")
        val candidates = listOf(
            interfaceCandidate("App", "Windows.Foundation.IStringable", isPublic = false),
        )
        KotlinWinRTAuthoringCandidateFile.write(scanner, candidates)
        KotlinWinRTAuthoringCandidateFile.write(compiler, candidates)

        validateAuthoredCandidateHandoff(scanner.toFile(), compiler.toFile())
    }

    @Test
    fun rejects_mismatched_scanner_and_compiler_authored_candidate_files() {
        val scanner = Files.createTempFile("kotlin-winrt-scanner-candidates-", ".tsv")
        val compiler = Files.createTempFile("kotlin-winrt-compiler-candidates-", ".tsv")
        KotlinWinRTAuthoringCandidateFile.write(scanner, emptyList())
        KotlinWinRTAuthoringCandidateFile.write(
            compiler,
            listOf(
                interfaceCandidate("App", "Windows.Foundation.IStringable", isPublic = false),
            ),
        )

        val error = runCatching {
            validateAuthoredCandidateHandoff(scanner.toFile(), compiler.toFile())
        }.exceptionOrNull()

        assertTrue(error is GradleException)
        assertTrue(error!!.message.orEmpty(), error.message.orEmpty().contains("Only compiler candidates: sample.App"))
    }

    @Test
    fun reports_changed_scanner_and_compiler_authored_candidate_files() {
        val scanner = Files.createTempFile("kotlin-winrt-scanner-candidates-changed-", ".tsv")
        val compiler = Files.createTempFile("kotlin-winrt-compiler-candidates-changed-", ".tsv")
        val scannerCandidate = interfaceCandidate("App", "Windows.Foundation.IStringable", isPublic = true)
        KotlinWinRTAuthoringCandidateFile.write(scanner, listOf(scannerCandidate))
        KotlinWinRTAuthoringCandidateFile.write(compiler, listOf(scannerCandidate.copy(isPublic = false)))

        val error = runCatching {
            validateAuthoredCandidateHandoff(scanner.toFile(), compiler.toFile())
        }.exceptionOrNull()

        assertTrue(error is GradleException)
        assertTrue(error!!.message.orEmpty(), error.message.orEmpty().contains("Changed candidates: sample.App"))
    }

    @Test
    fun validates_matching_scanner_and_compiler_authored_support_artifacts() {
        val scanner = Files.createTempFile("kotlin-winrt-scanner-authored-metadata-", ".tsv")
        val compiler = Files.createTempFile("kotlin-winrt-compiler-authored-metadata-", ".tsv")
        scanner.writeText("sample.App\tABI.sample.App\n")
        compiler.writeText("sample.App\tABI.sample.App\n")

        validateAuthoredArtifactHandoff(
            description = "authored metadata descriptor",
            scannerArtifact = scanner.toFile(),
            compilerArtifact = compiler.toFile(),
        )
    }

    @Test
    fun rejects_mismatched_scanner_and_compiler_authored_support_artifacts() {
        val scanner = Files.createTempFile("kotlin-winrt-scanner-authored-host-", ".json")
        val compiler = Files.createTempFile("kotlin-winrt-compiler-authored-host-", ".json")
        scanner.writeText("""{"activatableClasses":["sample.App"]}""")
        compiler.writeText("""{"activatableClasses":[]}""")

        val error = runCatching {
            validateAuthoredArtifactHandoff(
                description = "authored host manifest",
                scannerArtifact = scanner.toFile(),
                compilerArtifact = compiler.toFile(),
            )
        }.exceptionOrNull()

        assertTrue(error is GradleException)
        assertTrue(error!!.message.orEmpty(), error.message.orEmpty().contains("authored host manifest handoff mismatch"))
    }

    @Test
    fun host_handoff_compares_class_names_across_target_formats() {
        val scanner = Files.createTempFile("scanner-host", ".json")
        val compiler = Files.createTempFile("compiler-host", ".json")
        scanner.writeText("""{"assemblyName":"Lib","targetArtifact":"Lib.jar","activatableClasses":["Sample.App"]}""")
        compiler.writeText("""{"assemblyName":"Lib","activatableClassTargets":{"Sample.\u0041pp":"Lib.dll"}}""")
        validateAuthoredHostManifestHandoff(scanner.toFile(), compiler.toFile())
        compiler.writeText("""{"assemblyName":"Lib","activatableClassTargets":{"Sample.Other":"Lib.dll"}}""")
        val failure = runCatching { validateAuthoredHostManifestHandoff(scanner.toFile(), compiler.toFile()) }.exceptionOrNull()
        assertTrue(failure is GradleException)
    }

    @Test
    fun validates_type_details_handoff_when_only_formatting_differs() {
        val scanner = Files.createTempDirectory("kotlin-winrt-scanner-typedetails-")
        val compiler = Files.createTempDirectory("kotlin-winrt-compiler-typedetails-")
        val relativePath = Path.of("sample/WinRT_App_TypeDetails.kt")
        Files.createDirectories(scanner.resolve(relativePath).parent)
        Files.createDirectories(compiler.resolve(relativePath).parent)
        scanner.resolve(relativePath).writeText(
            """
            object WinRT_App_TypeDetails {
                val names = listOf("A", "B")
            }
            """.trimIndent(),
        )
        compiler.resolve(relativePath).writeText(
            """
            object WinRT_App_TypeDetails
            {
                val names =
                    listOf("A", "B")
            }
            """.trimIndent(),
        )

        validateAuthoredDirectoryHandoff(
            description = "authored TypeDetails",
            scannerDirectory = scanner.toFile(),
            compilerDirectory = compiler.toFile(),
        )
    }

    @Test
    fun rejects_type_details_handoff_when_tokens_differ() {
        val scanner = Files.createTempDirectory("kotlin-winrt-scanner-typedetails-")
        val compiler = Files.createTempDirectory("kotlin-winrt-compiler-typedetails-")
        val relativePath = Path.of("sample/WinRT_App_TypeDetails.kt")
        Files.createDirectories(scanner.resolve(relativePath).parent)
        Files.createDirectories(compiler.resolve(relativePath).parent)
        scanner.resolve(relativePath).writeText("object WinRT_App_TypeDetails { val name = \"A\" }")
        compiler.resolve(relativePath).writeText("object WinRT_App_TypeDetails { val name = \"B\" }")

        val error = runCatching {
            validateAuthoredDirectoryHandoff(
                description = "authored TypeDetails",
                scannerDirectory = scanner.toFile(),
                compilerDirectory = compiler.toFile(),
            )
        }.exceptionOrNull()

        assertTrue(error is GradleException)
        assertTrue(error!!.message.orEmpty(), error.message.orEmpty().contains("Changed files: sample/WinRT_App_TypeDetails.kt"))
    }

    @Test
    fun merges_scanned_authored_runtime_classes_into_projection_metadata_model() {
        val augmented = KotlinWinRTAuthoringMetadataModel.mergeAuthoredRuntimeClasses(
            model = model(),
            candidates = listOf(
                applicationCandidate("App"),
            ),
        )

        val authoredType = augmented.namespaces.single { namespace -> namespace.name == "sample" }.types.single()
        assertEquals(WinRTTypeKind.RuntimeClass, authoredType.kind)
        assertEquals("sample.App", authoredType.qualifiedName)
        assertEquals("Microsoft.UI.Xaml.Application", authoredType.baseTypeName)
        assertEquals("Microsoft.UI.Xaml.IApplicationOverrides", authoredType.defaultInterfaceName)
        assertTrue(authoredType.activation.isActivatable)
        assertTrue(authoredType.implementedInterfaces.single().isDefault)
        assertTrue(authoredType.implementedInterfaces.single().isOverridable)
    }

    @Test
    fun writes_authored_metadata_descriptor_for_scanned_candidates() {
        val output = Files.createTempFile("kotlin-winrt-authored-metadata-", ".tsv")

        KotlinWinRTAuthoringMetadataModel.writeDescriptor(
            candidates = listOf(
                applicationCandidate("App"),
            ),
            outputFile = output,
        )

        assertEquals(
            "sample.App\tMicrosoft.UI.Xaml.Application\tMicrosoft.UI.Xaml.IApplicationOverrides\tMicrosoft.UI.Xaml.IApplicationOverrides\ttrue\ttrue\t\t\n",
            output.readText(),
        )
    }

    @Test
    fun renders_generated_type_details_for_scanned_authored_type() {
        val output = Files.createTempDirectory("kotlin-winrt-authoring-details-")
        val candidate = applicationCandidate("App")

        KotlinWinRTAuthoringTypeDetailsRenderer.renderTo(
            candidates = listOf(candidate),
            metadataModel = model(),
            outputDirectory = output,
        )

        val generated = output.resolve("sample/WinRT_App_TypeDetails.kt").readText().replace(Regex("\\s+"), " ")
        assertContainsAll(generated,
            "object WinRT_App_TypeDetails", "fun register()",
            "ComWrappersSupport.registerStaticCcwDefinition(App::class, ccwDefinition)",
            "createCcwDefinition", "interfaceId = Guid(\"aaaaaaaa-1111-2222-3333-444444444444\")",
            "signature = ComMethodSignature.of(ComAbiValueKind.Pointer)",
            "@WinRTProjectionParameter(abiType = \"Microsoft.UI.Xaml.LaunchActivatedEventArgs\")",
            "__arg0: LaunchActivatedEventArgs?", "(value as ",
            "__winrtAuthoringInvokeOnLaunched(__arg0)",
        )
        // The compiler lowers the typed entrypoint, including HRESULT/error translation.
        assertContainsAll(generated, "winRTProjectionInboundEntryPoint(::invokeWinRTInbound_")
        assertContainsNone(generated,
            "rawArgs", "findDeclaredMethod", "getDeclaredMethod", "method.invoke",
            "InvocationTargetException", "E_NOTIMPL",
        )
        val registrar = output.resolve("io/github/composefluent/winrt/projections/support/WinRTAuthoringTypeDetailsRegistrar.kt").readText()
        assertContainsAll(registrar, "object WinRTAuthoringTypeDetailsRegistrar", "WinRT_App_TypeDetails.register()")
    }

    @Test
    fun renders_plain_authored_interface_methods_against_source_class() {
        val candidate = interfaceCandidate("NativeClosableThing", "Sample.ICustomClosable", isPublic = true)
        val metadataModel = metadataModelOf("Sample",
            WinRTTypeDefinition(
                namespace = "Sample",
                name = "ICustomClosable",
                kind = WinRTTypeKind.Interface,
                iid = io.github.composefluent.winrt.runtime.Guid("30d5a829-7fa4-4026-83bb-d75bae4ea99e"),
                methods = listOf(method("Close", "Void")),
            ),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel)
        assertContainsAll(generated, "(value as NativeClosableThing).close()")
        assertContainsNone(generated, "__winrtAuthoringInvokeClose", "Authored WinRT override")
    }

    @Test
    fun nullable_interface_return_uses_the_abi_type_identity() {
        // CsWinRT MarshalInterface<T>.FromManaged accepts null while retaining T's IID.
        val output = Files.createTempDirectory("kotlin-winrt-nullable-interface-")
        val candidate = KotlinWinRTAuthoredTypeCandidate("sample", "Node", "sample.Node", null,
            listOf("Sample.INode"), emptyList())
        val type = WinRTTypeDefinition(namespace = "Sample", name = "INode", kind = WinRTTypeKind.Interface,
            iid = io.github.composefluent.winrt.runtime.Guid("30d5a829-7fa4-4026-83bb-d75bae4ea99e"),
            methods = listOf(WinRTMethodDefinition(name = "GetNext", returnTypeName = "Sample.INode?",
                returnTypeSignature = io.github.composefluent.winrt.metadata.WinRTTypeRef.fromDisplayName("Sample.INode"))))
        KotlinWinRTAuthoringTypeDetailsRenderer.renderTo(listOf(candidate),
            WinRTMetadataModel(namespaces = listOf(WinRTNamespace("Sample", listOf(type)))), output)
        val generated = output.resolve("sample/WinRT_Node_TypeDetails.kt").readText()
        assertContainsAll(generated, "getNext()", "30d5a829-7fa4-4026-83bb-d75bae4ea99e", "): INode?")
    }

    @Test
    fun rejects_authored_type_details_for_missing_winrt_interface_metadata() {
        val output = Files.createTempDirectory("kotlin-winrt-authoring-missing-interface-details-")
        val candidate = applicationCandidate("App", "Microsoft.UI.Xaml.IMissingOverrides")

        assertRenderingFails(candidate, model(), output, "references missing WinRT interface")
    }

    @Test
    fun rejects_authored_type_details_for_non_interface_metadata() {
        val output = Files.createTempDirectory("kotlin-winrt-authoring-non-interface-details-")
        val candidate = applicationCandidate("App", "Microsoft.UI.Xaml.Application")

        assertRenderingFails(candidate, model(), output, "references non-interface WinRT type")
    }

    @Test
    fun rejects_authored_type_details_for_interface_without_iid_metadata() {
        val output = Files.createTempDirectory("kotlin-winrt-authoring-missing-iid-details-")
        val candidate = KotlinWinRTAuthoredTypeCandidate(
            packageName = "sample",
            className = "LocalStringable",
            sourceTypeName = "sample.LocalStringable",
            winRTBaseClassName = "Windows.Foundation.IStringable",
            winRTInterfaceNames = listOf("Windows.Foundation.IStringable"),
            overridableInterfaceNames = listOf("Windows.Foundation.IStringable"),
        )

        assertRenderingFails(candidate, model(), output, "without metadata IID")
    }

    @Test
    fun renders_authored_type_details_for_interface_events_without_explicit_accessor_methods() {
        assertWidgetChangedProjection(
            event = WinRTEventDefinition(name = "Changed", delegateTypeName = "Sample.WidgetChangedHandler"),
        )
    }

    @Test
    fun renders_authored_type_details_for_event_accessor_methods() {
        assertWidgetChangedProjection(
            methods = listOf(
                method("add_Changed", "Windows.Foundation.EventRegistrationToken",
                    WinRTParameterDefinition("handler", "Sample.WidgetChangedHandler"),
                ),
                method("remove_Changed", "Unit",
                    WinRTParameterDefinition("token", "Windows.Foundation.EventRegistrationToken"),
                ),
            ),
            event = WinRTEventDefinition(
                name = "Changed",
                delegateTypeName = "Sample.WidgetChangedHandler",
                addMethodName = "add_Changed",
                removeMethodName = "remove_Changed",
            ),
        )
    }

    private fun assertWidgetChangedProjection(
        event: WinRTEventDefinition,
        methods: List<WinRTMethodDefinition> = emptyList(),
    ) {
        val candidate = sampleOverrideCandidate("Widget")
        val metadataModel = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample",
                    types = listOf(
                        sampleRuntimeClass("Widget"),
                        WinRTTypeDefinition(
                            namespace = "Sample",
                            name = "WidgetChangedHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = io.github.composefluent.winrt.runtime.Guid("44444444-1111-2222-4444-555555555555"),
                            methods = listOf(
                                method("Invoke", "Unit",
                                    WinRTParameterDefinition("sender", "Sample.Widget"),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample",
                            name = "IWidgetOverrides",
                            kind = WinRTTypeKind.Interface,
                            iid = io.github.composefluent.winrt.runtime.Guid("33333333-1111-2222-4444-555555555555"),
                            methods = methods,
                            events = listOf(event),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "EventRegistrationToken",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition(name = "Value", typeName = "Int64")),
                        ),
                    ),
                ),
            ),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel)
        assertContainsAll(generated,
            "WidgetChangedHandler.Metadata.fromAbi(rawArgs[0] as RawAddress)", "(value as ",
            "__winrtAuthoringInvokeadd_Changed(__arg0)",
            "EventRegistrationToken.Metadata.copyTo(__result as EventRegistrationToken",
            "WinRTInspectableMethodDefinition(ComMethodSignature.of(ComAbiValueKind.Int64))",
            "val __arg0 = EventRegistrationToken.Metadata.fromAbiValue(rawArgs[0] as Long)",
            "__winrtAuthoringInvokeremove_Changed(__arg0)",
        )
    }

    @Test
    fun rejects_authored_type_details_for_static_interface_members() {
        val output = Files.createTempDirectory("kotlin-winrt-authoring-static-interface-details-")
        val candidate = overrideCandidate("LocalWidget", "Sample.Widget", "Sample.IWidgetStatics")
        val metadataModel = metadataModelOf("Sample",
            sampleRuntimeClass("Widget"),
            sampleInterface("IWidgetStatics", "33333333-1111-2222-4444-666666666666",
                WinRTMethodDefinition(name = "CreateDefault", returnTypeName = "Sample.Widget", isStatic = true),
            ),
        )

        try {
            KotlinWinRTAuthoringTypeDetailsRenderer.renderTo(
                candidates = listOf(candidate),
                metadataModel = metadataModel,
                outputDirectory = output,
            )
        } catch (error: IllegalArgumentException) {
            assertContainsAll(error.message.orEmpty(),
                "static method 'CreateDefault'",
                "TypeDetails instance CCW generation cannot expose static interface members",
            )
            assertFalse(Files.exists(output.resolve("sample/WinRT_LocalWidget_TypeDetails.kt")))
            return
        }

        throw AssertionError("Expected authored WinRT static interface members to fail closed.")
    }

    @Test
    fun renders_object_alias_override_parameters_through_object_marshaller() {
        val candidate = overrideCandidate("LocalContentControl", "Microsoft.UI.Xaml.Controls.ContentControl", "Microsoft.UI.Xaml.Controls.IContentControlOverrides")
        val metadataModel = metadataModelOf("Microsoft.UI.Xaml.Controls",
            WinRTTypeDefinition(namespace = "Microsoft.UI.Xaml.Controls", name = "ContentControl", kind = WinRTTypeKind.RuntimeClass),
            WinRTTypeDefinition(
                namespace = "Microsoft.UI.Xaml.Controls",
                name = "IContentControlOverrides",
                kind = WinRTTypeKind.Interface,
                iid = io.github.composefluent.winrt.runtime.Guid("2504174a-017e-5a2d-9c28-d97c66ae9937"),
                methods = listOf(
                    method("OnContentChanged", "Void",
                        WinRTParameterDefinition("oldContent", "System.Object"),
                        WinRTParameterDefinition("newContent", "Any"),
                    ),
                ),
            ),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel)
        assertContainsAll(generated,
            "WinRTObjectMarshaller.fromAbi(rawArgs[0] as RawAddress)",
            "WinRTObjectMarshaller.fromAbi(rawArgs[1] as RawAddress)",
        )
        assertTrue(
            generated,
            Regex("""ComMethodSignature\.of\(\s*ComAbiValueKind\.Pointer,\s*ComAbiValueKind\.Pointer\s*\)""").containsMatchIn(generated),
        )
        assertContainsNone(generated, "ComMethodSignature.of(ComAbiValueKind.Pointer, , ComAbiValueKind.Pointer)")
        assertContainsAll(generated,
            "Guid(\"2504174a-017e-5a2d-9c28-d97c66ae9937\")",
            "__winrtAuthoringInvokeOnContentChanged(__arg0, __arg1)",
            "(value as ContentControl).__winrtAuthoringInvokeOnContentChanged",
        )
        assertContainsNone(generated,
            "ContentControl::class.java", "Any::class.java, Any::class.java",
            "Object.Metadata.wrap",
        )
    }

    @Test
    fun renders_projected_struct_overrides_through_projection_metadata_types() {
        val candidate = sampleOverrideCandidate("Shape")
        val metadataModel = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(namespace = "Windows.Foundation", name = "Point", kind = WinRTTypeKind.Struct),
                        WinRTTypeDefinition(namespace = "Windows.Foundation", name = "Rect", kind = WinRTTypeKind.Struct),
                        WinRTTypeDefinition(namespace = "Windows.Foundation", name = "Size", kind = WinRTTypeKind.Struct),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample",
                    types = listOf(
                        sampleRuntimeClass("Shape"),
                        sampleInterface("IShapeOverrides", "2504174a-017e-5a2d-9c28-d97c66ae9940",
                            method("MeasureOverride", "Windows.Foundation.Size",
                                WinRTParameterDefinition("availableSize", "Windows.Foundation.Size"),
                            ),
                            WinRTMethodDefinition(
                                name = "GetPeerFromPointCore",
                                returnTypeName = "Windows.Foundation.Rect",
                                parameters = listOf(WinRTParameterDefinition("point", "Windows.Foundation.Point")),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel)
        assertContainsAll(generated,
            "import windows.foundation.Point", "import windows.foundation.Rect",
            "import windows.foundation.Size",
            "ComAbiValueKind.Struct(Size.Metadata.layout.abiLayout)",
            "Size.Metadata.fromAbi(rawArgs[0] as RawAddress)",
            "Point.Metadata.fromAbi(rawArgs[0] as RawAddress)",
            "Rect.Metadata.copyTo(__result as Rect",
        )
        assertContainsNone(generated,
            "import io.github.composefluent.winrt.runtime.Point",
            "import io.github.composefluent.winrt.runtime.Rect",
            "import io.github.composefluent.winrt.runtime.Size",
        )
    }

    @Test
    fun renders_runtime_class_override_parameters_through_metadata_wrap() {
        val candidate = sampleOverrideCandidate("PeerProvider")
        val metadataModel = metadataModelOf("Sample",
            sampleRuntimeClass("PeerProvider"),
            sampleRuntimeClass("Peer"),
            sampleInterface("IPeerProviderOverrides", "66666666-7777-8888-9999-aaaaaaaaaaaa",
                WinRTMethodDefinition(
                    name = "SetPeerCore",
                    returnTypeName = "Void",
                    parameters = listOf(WinRTParameterDefinition("peer", "Sample.Peer")),
                ),
                WinRTMethodDefinition(
                    name = "SetPeerInterfaceCore",
                    returnTypeName = "Void",
                    parameters = listOf(WinRTParameterDefinition("peer", "Sample.IPeer")),
                ),
            ),
            sampleInterface("IPeer", "77777777-7777-8888-9999-aaaaaaaaaaaa"),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel).replace(Regex("\\s+"), " ")
        // CsWinRT's projected parameter identity is retained for typed ABI lowering.
        assertContainsAll(generated,
            "@WinRTProjectionParameter(abiType = \"Sample.Peer\") __arg0: Peer?",
            "@WinRTProjectionParameter(abiType = \"Sample.IPeer\") __arg0: IPeer?",
        )
        assertContainsNone(generated, "rawArgs")
        assertContainsAll(generated,
            "(value as ", "__winrtAuthoringInvokeSetPeerCore(__arg0)",
            "__winrtAuthoringInvokeSetPeerInterfaceCore(__arg0)",
        )
    }

    @Test
    fun renders_authored_runtime_class_override_parameters_through_object_marshaller() {
        val output = Files.createTempDirectory("kotlin-winrt-authoring-authored-object-parameter-details-")
        val peerCandidate = interfaceCandidate("Peer", "Sample.IPeer", isPublic = true)
        val providerCandidate = sampleOverrideCandidate("PeerProvider")
        val metadataModel = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "sample",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "sample",
                            name = "Peer",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.IPeer",
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample",
                    types = listOf(
                        sampleInterface("IPeer", "11111111-2222-3333-4444-555555555555"),
                        sampleRuntimeClass("PeerProvider"),
                        sampleInterface("IPeerProviderOverrides", "66666666-7777-8888-9999-aaaaaaaaaaaa",
                            WinRTMethodDefinition(
                                name = "SetPeerCore",
                                returnTypeName = "Void",
                                parameters = listOf(WinRTParameterDefinition("peer", "sample.Peer")),
                            ),
                        ),
                    ),
                ),
            ),
        )

        KotlinWinRTAuthoringTypeDetailsRenderer.renderTo(
            candidates = listOf(peerCandidate, providerCandidate),
            metadataModel = metadataModel,
            outputDirectory = output,
        )

        val generated = output.resolve("sample/WinRT_LocalPeerProvider_TypeDetails.kt").readText()
        assertContainsAll(generated, "WinRTObjectMarshaller.fromAbi(rawArgs[0] as RawAddress) as Peer")
        assertContainsNone(generated, "Peer.Metadata.wrap")
        assertContainsAll(generated, "(value as ", "__winrtAuthoringInvokeSetPeerCore(__arg0)")
    }

    @Test
    fun rejects_unsupported_object_override_parameters() {
        val output = Files.createTempDirectory("kotlin-winrt-authoring-bad-object-parameter-details-")
        val candidate = sampleOverrideCandidate("PeerProvider")
        val metadataModel = metadataModelOf("Sample",
            sampleRuntimeClass("PeerProvider"),
            WinRTTypeDefinition(namespace = "Sample", name = "PeerCallback", kind = WinRTTypeKind.Unknown),
            sampleInterface("IPeerProviderOverrides", "66666666-7777-8888-9999-aaaaaaaaaaaa",
                WinRTMethodDefinition(
                    name = "SetPeerCallbackCore",
                    returnTypeName = "Void",
                    parameters = listOf(WinRTParameterDefinition("callback", "Sample.PeerCallback")),
                ),
            ),
        )

        assertRenderingFails(candidate, metadataModel, output, "unsupported object type 'Sample.PeerCallback'")
    }

    @Test
    fun renders_system_string_override_parameters_and_returns_through_hstring() {
        val candidate = overrideCandidate("LocalStringable", "Sample.IStringableBase", "Sample.IStringableOverrides")
        val metadataModel = metadataModelOf("Sample",
            WinRTTypeDefinition(
                namespace = "Sample",
                name = "IStringableBase",
                kind = WinRTTypeKind.RuntimeClass,
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.IStringableOverrides",
                        isOverridable = true,
                    ),
                ),
            ),
            sampleInterface("IStringableOverrides", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                WinRTMethodDefinition(
                    name = "Transform",
                    returnTypeName = "System.String",
                    parameters = listOf(WinRTParameterDefinition("value", "System.String")),
                ),
            ),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel)
        assertContainsAll(generated,
            "HString.fromHandle(rawArgs[0] as RawAddress, owner = false)", "(value as ",
            "__winrtAuthoringInvokeTransform(__arg0)", "PlatformAbi.writePointer(",
            "rawArgs[1] as RawAddress", "HString.create(", "__result", ".handle",
        )
    }

    @Test
    fun renders_object_override_returns_with_declared_interface_iid() {
        val candidate = sampleOverrideCandidate("PeerProvider")
        val metadataModel = metadataModelOf("Sample",
            sampleRuntimeClass("PeerProvider"),
            WinRTTypeDefinition(
                namespace = "Sample",
                name = "Peer",
                kind = WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.IPeer",
            ),
            sampleInterface("IPeer", "11111111-2222-3333-4444-555555555555"),
            WinRTTypeDefinition(
                namespace = "Sample",
                name = "IPeerProviderOverrides",
                kind = WinRTTypeKind.Interface,
                iid = io.github.composefluent.winrt.runtime.Guid("66666666-7777-8888-9999-aaaaaaaaaaaa"),
                methods = listOf(method("GetPeerCore", "Sample.Peer")),
            ),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel).replace(Regex("\\s+"), " ")
        // The typed return carries the declared class, so lowering queries its default
        // interface rather than detaching IInspectable. Invalid metadata is rejected below.
        assertContainsAll(generated,
            "@WinRTProjectionInboundCallSite(returnAbiType = \"Sample.Peer\")",
            "Peer? = ((value as PeerProvider).__winrtAuthoringInvokeGetPeerCore())",
            "winRTProjectionInboundEntryPoint(::invokeWinRTInbound_",
        )
        assertContainsNone(generated, "detachCCWForObject(__result, IID.IInspectable)")
    }


    @Test
    fun rejects_runtime_class_object_returns_without_default_interface_metadata() {
        val output = Files.createTempDirectory("kotlin-winrt-authoring-object-return-missing-default-")
        val candidate = sampleOverrideCandidate("PeerProvider")
        val metadataModel = metadataModelOf("Sample",
            sampleRuntimeClass("PeerProvider"),
            sampleRuntimeClass("Peer"),
            WinRTTypeDefinition(
                namespace = "Sample",
                name = "IPeerProviderOverrides",
                kind = WinRTTypeKind.Interface,
                iid = io.github.composefluent.winrt.runtime.Guid("66666666-7777-8888-9999-aaaaaaaaaaaa"),
                methods = listOf(method("GetPeerCore", "Sample.Peer")),
            ),
        )

        assertRenderingFails(candidate, metadataModel, output, "without default interface metadata")
    }

    @Test
    fun rejects_interface_object_returns_without_iid_metadata() {
        val output = Files.createTempDirectory("kotlin-winrt-authoring-object-return-missing-iid-")
        val candidate = sampleOverrideCandidate("PeerProvider")
        val metadataModel = metadataModelOf("Sample",
            sampleRuntimeClass("PeerProvider"),
            WinRTTypeDefinition(namespace = "Sample", name = "IPeer", kind = WinRTTypeKind.Interface),
            WinRTTypeDefinition(
                namespace = "Sample",
                name = "IPeerProviderOverrides",
                kind = WinRTTypeKind.Interface,
                iid = io.github.composefluent.winrt.runtime.Guid("66666666-7777-8888-9999-aaaaaaaaaaaa"),
                methods = listOf(method("GetPeerCore", "Sample.IPeer")),
            ),
        )

        assertRenderingFails(candidate, metadataModel, output, "without IID metadata")
    }

    @Test
    fun renders_system_fundamental_override_parameters_and_returns_through_scalar_abi_shapes() {
        val candidate = overrideCandidate("LocalFundamentals", "Sample.FundamentalBase", "Sample.IFundamentalOverrides")
        val metadataModel = metadataModelOf("Sample",
            WinRTTypeDefinition(
                namespace = "Sample",
                name = "FundamentalBase",
                kind = WinRTTypeKind.RuntimeClass,
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.IFundamentalOverrides",
                        isOverridable = true,
                    ),
                ),
            ),
            sampleInterface("IFundamentalOverrides", "99999999-1111-2222-3333-444444444444",
                WinRTMethodDefinition(
                    name = "SetEnabled",
                    returnTypeName = "Void",
                    parameters = listOf(WinRTParameterDefinition("value", "System.Boolean")),
                ),
                WinRTMethodDefinition(
                    name = "SetSymbol",
                    returnTypeName = "Void",
                    parameters = listOf(WinRTParameterDefinition("value", "System.Char")),
                ),
                WinRTMethodDefinition(
                    name = "SetAmount",
                    returnTypeName = "Void",
                    parameters = listOf(WinRTParameterDefinition("value", "System.Byte")),
                ),
                WinRTMethodDefinition(
                    name = "SetRatio",
                    returnTypeName = "Void",
                    parameters = listOf(WinRTParameterDefinition("value", "System.Single")),
                ),
                method("GetEnabled", "System.Boolean"),
                method("GetSymbol", "System.Char"),
                method("GetAmount", "System.UInt32"),
                method("GetRatio", "System.Single"),
            ),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel).replace(Regex("\\s+"), " ")
        for (kind in listOf("Int8", "Int16", "Float")) {
            assertContainsAll(generated, "signature = ComMethodSignature.of(ComAbiValueKind.$kind)")
        }
        for (type in listOf("UByte", "Boolean", "Char", "Float")) {
            assertContainsAll(generated, "@WinRTProjectionParameter(abiType = \"kotlin.$type\") __arg0: $type")
        }
        for (type in listOf("UInt", "Boolean", "Char", "Float")) {
            assertContainsAll(generated, "@WinRTProjectionInboundCallSite(returnAbiType = \"kotlin.$type\")")
        }
        assertContainsNone(generated, "rawArgs")
    }


    @Test
    fun renders_authored_interface_property_accessors_in_vtable_order() {
        val candidate = interfaceCandidate("LocalJsonValue", "Sample.IJsonValue", isPublic = true)
        val metadataModel = metadataModelOf("Sample",
            WinRTTypeDefinition(
                namespace = "Sample",
                name = "JsonValueType",
                kind = WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.Int32,
                enumMembers = listOf(WinRTEnumMemberDefinition("String", 3u)),
            ),
            WinRTTypeDefinition(
                namespace = "Sample",
                name = "IJsonValue",
                kind = WinRTTypeKind.Interface,
                iid = io.github.composefluent.winrt.runtime.Guid("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
                properties = listOf(
                    WinRTPropertyDefinition(
                        name = "ValueType",
                        typeName = "Sample.JsonValueType",
                        getterMethodName = "get_ValueType",
                        getterMethodRowId = 6,
                    ),
                ),
                methods = listOf(
                    WinRTMethodDefinition(name = "Stringify", returnTypeName = "System.String", methodRowId = 7),
                ),
            ),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel).replace(Regex("\\s+"), " ")
        val getterIndex = generated.indexOf("abiEntryPoint =")
        val methodIndex = generated.indexOf("(value as LocalJsonValue).stringify()")
        assertTrue(generated, getterIndex >= 0)
        assertTrue(generated, methodIndex > getterIndex)
        assertContainsAll(generated,
            "(value as LocalJsonValue).valueType",
            "@WinRTProjectionInboundCallSite(returnAbiType = \"Sample.JsonValueType\")",
        )
        assertContainsNone(generated, "(value as LocalJsonValue).get_ValueType()")
    }

    @Test
    fun renders_uint32_flags_enum_override_parameters_and_returns_through_unsigned_abi_carrier() {
        val candidate = overrideCandidate("LocalFlags", "Sample.FlagsBase", "Sample.IFlagsOverrides")
        val metadataModel = metadataModelOf("Sample",
            WinRTTypeDefinition(
                namespace = "Sample",
                name = "WidgetFlags",
                kind = WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.UInt32,
                enumMembers = listOf(WinRTEnumMemberDefinition("None", 0u), WinRTEnumMemberDefinition("Enabled", 1u)),
                customAttributes = listOf(WinRTCustomAttributeDefinition("System.FlagsAttribute")),
            ),
            WinRTTypeDefinition(
                namespace = "Sample",
                name = "FlagsBase",
                kind = WinRTTypeKind.RuntimeClass,
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.IFlagsOverrides",
                        isOverridable = true,
                    ),
                ),
            ),
            sampleInterface("IFlagsOverrides", "99999999-1111-2222-3333-444444444445",
                WinRTMethodDefinition(
                    name = "SetFlags",
                    returnTypeName = "Void",
                    parameters = listOf(WinRTParameterDefinition("flags", "Sample.WidgetFlags")),
                ),
                method("GetFlags", "Sample.WidgetFlags"),
            ),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel).replace(Regex("\\s+"), " ")
        assertContainsAll(generated,
            "signature = ComMethodSignature.of(ComAbiValueKind.Int32)",
            "@WinRTProjectionParameter(abiType = \"Sample.WidgetFlags\") __arg0: WidgetFlags",
            "@WinRTProjectionInboundCallSite(returnAbiType = \"Sample.WidgetFlags\")",
            "__winrtAuthoringInvokeGetFlags()", "__winrtAuthoringInvokeSetFlags(__arg0)",
        )
        assertContainsNone(generated, "rawArgs")
    }


    @Test
    fun renders_inherited_override_dispatch_against_declaring_winrt_base_class() {
        val candidate = overrideCandidate("LocalContentControl", "Microsoft.UI.Xaml.Controls.ContentControl", "Microsoft.UI.Xaml.IUIElementOverrides")
        val metadataModel = metadataModelOf("Microsoft.UI.Xaml",
            WinRTTypeDefinition(
                namespace = "Microsoft.UI.Xaml",
                name = "UIElement",
                kind = WinRTTypeKind.RuntimeClass,
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Microsoft.UI.Xaml.IUIElementOverrides",
                        isOverridable = true,
                    ),
                ),
            ),
            WinRTTypeDefinition(
                namespace = "Microsoft.UI.Xaml",
                name = "IUIElementOverrides",
                kind = WinRTTypeKind.Interface,
                iid = io.github.composefluent.winrt.runtime.Guid("bbbbbbbb-1111-2222-3333-444444444444"),
                isExclusiveTo = true,
                customAttributes = listOf(
                    WinRTCustomAttributeDefinition(
                        typeName = "Windows.Foundation.Metadata.ExclusiveToAttribute",
                        fixedArguments = listOf(WinRTCustomAttributeValue.TypeValue("Microsoft.UI.Xaml.UIElement")),
                    ),
                ),
                methods = listOf(method("OnDisconnectVisualChildren", "Void")),
            ),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel)
        assertContainsAll(generated,
            "(value as UIElement).__winrtAuthoringInvokeOnDisconnectVisualChildren",
            "__winrtAuthoringInvokeOnDisconnectVisualChildren()",
        )
        assertContainsNone(generated, "(value.winrtAs(", "ContentControl::__class.java", "findDeclaredMethod")
    }

    @Test
    fun renders_authored_nullable_reference_parameters_and_returns_through_reference_projection_helpers() {
        val candidate = sampleOverrideCandidate("SettingsOwner")
        val metadataModel = metadataModelOf("Sample",
            WinRTTypeDefinition(
                namespace = "Sample",
                name = "SettingsOwner",
                kind = WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.ISettingsOwner",
            ),
            sampleInterface("ISettingsOwner", "11111111-1111-1111-1111-111111111111"),
            WinRTTypeDefinition(
                namespace = "Windows.Foundation",
                name = "IReference",
                kind = WinRTTypeKind.Interface,
                genericParameterCount = 1,
            ),
            sampleInterface("ISettingsOwnerOverrides", "22222222-2222-2222-2222-222222222222",
                method("SetRetryCountCore", "Unit",
                    WinRTParameterDefinition(
                        name = "retryCount",
                        typeName = "Windows.Foundation.IReference<System.Int32>",
                        typeSignature = WinRTTypeRef.named(
                            "Windows.Foundation.IReference",
                            typeArguments = listOf(WinRTTypeRef.named("System.Int32")),
                        ),
                    ),
                ),
                method("GetDisplayNameCore", "Windows.Foundation.IReference<System.String>"),
            ),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel)
        assertContainsAll(generated,
            "WinRTReferenceProjection.fromAbi(rawArgs[0] as RawAddress",
            "ParameterizedInterfaceId.createFromParameterizedInterface(", "IID.IReference",
            "WinRTTypeSignature.int32()", "as Int?",
            "(value as SettingsOwner).__winrtAuthoringInvokeSetRetryCountCore(__arg0)",
            "WinRTReferenceProjection.fromManaged(__result", "WinRTTypeSignature.string()",
        )
        assertContainsNone(generated, "winrtAs(WinRTTypeHandle(", "detachCCWForObject(__result")
    }

    @Test
    fun renders_authored_delegate_parameters_and_returns_through_delegate_projection_helpers() {
        val candidate = sampleOverrideCandidate("WidgetOwner")
        val metadataModel = metadataModelOf("Sample",
            WinRTTypeDefinition(
                namespace = "Sample",
                name = "WidgetOwner",
                kind = WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.IWidgetOwner",
            ),
            sampleInterface("IWidgetOwner", "11111111-1111-1111-1111-111111111111"),
            WinRTTypeDefinition(
                namespace = "Sample",
                name = "WidgetHandler",
                kind = WinRTTypeKind.Delegate,
                iid = io.github.composefluent.winrt.runtime.Guid("33333333-3333-3333-3333-333333333333"),
                methods = listOf(
                    WinRTMethodDefinition(
                        name = "Invoke",
                        returnTypeName = "Unit",
                        parameters = listOf(WinRTParameterDefinition("name", "System.String")),
                    ),
                ),
            ),
            sampleInterface("IWidgetOwnerOverrides", "22222222-2222-2222-2222-222222222222",
                method("SetWidgetHandlerCore", "Unit",
                    WinRTParameterDefinition("handler", "Sample.WidgetHandler"),
                ),
                method("GetWidgetHandlerCore", "Sample.WidgetHandler"),
            ),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel)
        assertContainsAll(generated,
            "WidgetHandler.Metadata.fromAbi(rawArgs[0] as RawAddress)", "(value as ",
            "__winrtAuthoringInvokeSetWidgetHandlerCore(__arg0)",
            "MarshalDelegate.fromProjected(__result as WinRTProjectedDelegate)",
        )
        assertContainsNone(generated, "detachCCWForObject(__result")
    }

    @Test
    fun rejects_authored_delegate_parameter_without_iid_metadata() {
        val output = Files.createTempDirectory("kotlin-winrt-authoring-delegate-missing-iid-details-")
        val candidate = sampleOverrideCandidate("WidgetOwner")
        val metadataModel = metadataModelOf("Sample",
            WinRTTypeDefinition(
                namespace = "Sample",
                name = "WidgetOwner",
                kind = WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.IWidgetOwner",
            ),
            sampleInterface("IWidgetOwner", "11111111-1111-1111-1111-111111111111"),
            WinRTTypeDefinition(
                namespace = "Sample",
                name = "WidgetHandler",
                kind = WinRTTypeKind.Delegate,
                methods = listOf(method("Invoke", "Unit")),
            ),
            sampleInterface("IWidgetOwnerOverrides", "22222222-2222-2222-2222-222222222222",
                method("SetWidgetHandlerCore", "Unit",
                    WinRTParameterDefinition("handler", "Sample.WidgetHandler"),
                ),
            ),
        )

        try {
            KotlinWinRTAuthoringTypeDetailsRenderer.renderTo(
                candidates = listOf(candidate),
                metadataModel = metadataModel,
                outputDirectory = output,
            )
        } catch (error: IllegalArgumentException) {
            assertContainsAll(error.message.orEmpty(),
                "delegate 'Sample.WidgetHandler' used by 'handler' has no IID metadata",
            )
            return
        }

        throw AssertionError("Expected authored delegate parameter without IID metadata to fail closed.")
    }

    @Test
    fun renders_authored_collection_returns_through_generic_collection_projection_helpers() {
        val candidate = overrideCandidate("LocalAutomationPeer", "Microsoft.UI.Xaml.Automation.Peers.AutomationPeer", "Microsoft.UI.Xaml.Automation.Peers.IAutomationPeerOverrides")
        val metadataModel = metadataModelOf("Microsoft.UI.Xaml.Automation.Peers",
            WinRTTypeDefinition(
                namespace = "Microsoft.UI.Xaml.Automation.Peers",
                name = "AutomationPeer",
                kind = WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Microsoft.UI.Xaml.Automation.Peers.IAutomationPeer",
            ),
            WinRTTypeDefinition(
                namespace = "Microsoft.UI.Xaml.Automation.Peers",
                name = "IAutomationPeer",
                kind = WinRTTypeKind.Interface,
                iid = io.github.composefluent.winrt.runtime.Guid("11111111-1111-1111-1111-111111111111"),
            ),
            WinRTTypeDefinition(
                namespace = "Microsoft.UI.Xaml.Automation.Peers",
                name = "IAutomationPeerOverrides",
                kind = WinRTTypeKind.Interface,
                iid = io.github.composefluent.winrt.runtime.Guid("22222222-2222-2222-2222-222222222222"),
                methods = listOf(
                    method("GetChildrenCore", "Windows.Foundation.Collections.IVector<Microsoft.UI.Xaml.Automation.Peers.AutomationPeer>"),
                    method("GetControlledPeersCore", "Windows.Foundation.Collections.IVectorView<Microsoft.UI.Xaml.Automation.Peers.AutomationPeer>"),
                    method("GetControlledPeerInterfacesCore", "Windows.Foundation.Collections.IVectorView<Microsoft.UI.Xaml.Automation.Peers.IAutomationPeer>"),
                    method("GetDescribedByCore", "Windows.Foundation.Collections.IIterable<Microsoft.UI.Xaml.Automation.Peers.AutomationPeer>"),
                    method("FindSubElementsForTouchTargeting", "Windows.Foundation.Collections.IIterable<Windows.Foundation.Collections.IIterable<Microsoft.UI.Xaml.Automation.Peers.AutomationPeer>>"),
                    method("GetNamedPeersCore", "Windows.Foundation.Collections.IMapView<System.String, Microsoft.UI.Xaml.Automation.Peers.AutomationPeer>"),
                    method("GetMutableNamesCore", "Windows.Foundation.Collections.IMap<System.String, System.String>"),
                    method("GetPeerGroupsCore", "Windows.Foundation.Collections.IVectorView<Windows.Foundation.Collections.IMapView<System.String, Microsoft.UI.Xaml.Automation.Peers.AutomationPeer>>"),
                    method("GetRawChildrenCore", "Windows.Foundation.Collections.IVector<Object>"),
                    method("GetNamesCore", "Windows.Foundation.Collections.IVector<System.String>"),
                    method("SetNamesCore", "Unit",
                        WinRTParameterDefinition(
                            name = "names",
                            typeName = "Windows.Foundation.Collections.IVector<System.String>",
                            typeSignature = WinRTTypeRef.named(
                                "Windows.Foundation.Collections.IVector",
                                typeArguments = listOf(WinRTTypeRef.named("System.String")),
                            ),
                        ),
                    ),
                    method("SetNamedPeersCore", "Unit",
                        WinRTParameterDefinition(
                            name = "peers",
                            typeName = "Windows.Foundation.Collections.IMapView<System.String, Microsoft.UI.Xaml.Automation.Peers.AutomationPeer>",
                            typeSignature = WinRTTypeRef.named(
                                "Windows.Foundation.Collections.IMapView",
                                typeArguments = listOf(
                                    WinRTTypeRef.named("System.String"),
                                    WinRTTypeRef.named("Microsoft.UI.Xaml.Automation.Peers.AutomationPeer"),
                                ),
                            ),
                        ),
                    ),
                    method("SetPeerGroupsCore", "Unit",
                        WinRTParameterDefinition(
                            name = "peerGroups",
                            typeName = "Windows.Foundation.Collections.IVectorView<Windows.Foundation.Collections.IMapView<System.String, Microsoft.UI.Xaml.Automation.Peers.AutomationPeer>>",
                            typeSignature = WinRTTypeRef.named(
                                "Windows.Foundation.Collections.IVectorView",
                                typeArguments = listOf(
                                    WinRTTypeRef.named(
                                        "Windows.Foundation.Collections.IMapView",
                                        typeArguments = listOf(
                                            WinRTTypeRef.named("System.String"),
                                        WinRTTypeRef.named("Microsoft.UI.Xaml.Automation.Peers.AutomationPeer"),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                    method("StartBackgroundWorkCore", "Windows.Foundation.IAsyncAction"),
                    method("GetDeferredNameCore", "Windows.Foundation.IAsyncOperation<System.String>"),
                    method("StartBackgroundWorkWithProgressCore", "Windows.Foundation.IAsyncActionWithProgress<System.UInt32>"),
                    method("GetDeferredNameWithProgressCore", "Windows.Foundation.IAsyncOperationWithProgress<System.String, System.UInt32>"),
                    method("SetDeferredNameCore", "Unit",
                        WinRTParameterDefinition(
                            name = "deferredName",
                            typeName = "Windows.Foundation.IAsyncOperation<System.String>",
                            typeSignature = WinRTTypeRef.named(
                                "Windows.Foundation.IAsyncOperation",
                                typeArguments = listOf(WinRTTypeRef.named("System.String")),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel).replace(Regex("\\s+"), " ")
        assertContainsAll(generated,
            "WinRTListProjection.fromManaged(__result",
            "WinRTReadOnlyListProjection.fromManaged(__result",
            "WinRTIterableProjection.fromManaged(__result",
            "WinRTReadOnlyDictionaryProjection.fromManaged(__result",
            "WinRTDictionaryProjection.fromManaged(__result",
            "WinRTReferenceValueAdapter<Iterable<AutomationPeer?>>",
            "WinRTReferenceValueAdapter<Map<String, AutomationPeer?>>",
            "WinRTReferenceValueAdapter<IAutomationPeer>",
            "WinRTCollectionInterfaceIds.iterableSignature",
            "WinRTCollectionInterfaceIds.mapViewSignature",
            "WinRTReferenceValueAdapters.runtimeClass(AutomationPeer::class",
            "IAutomationPeer.Metadata.wrap(reference!!)", "WinRTReferenceValueAdapters.object_",
            "WinRTReferenceValueAdapters.string",
            "WinRTListProjection.fromAbi(rawArgs[0] as RawAddress", "(value as ",
            "__winrtAuthoringInvokeSetNamesCore(__arg0)",
            "WinRTReadOnlyDictionaryProjection.fromAbi(rawArgs[0]",
            "AutomationPeer).__winrtAuthoringInvokeSetNamedPeersCore(__arg0)",
            "WinRTReadOnlyListProjection.fromAbi(rawArgs[0]",
            "WinRTReadOnlyDictionaryProjection.fromAbi(reference.pointer.asRawAddress()",
            "AutomationPeer).__winrtAuthoringInvokeSetPeerGroupsCore(__arg0)",
        )
        assertTrue(Regex("""\bWinRTAsyncInterfaceIds\.IAsyncAction\b""").containsMatchIn(generated))
        assertContainsAll(generated,
            "WinRTAsyncInterfaceIds.IAsyncOperationGeneric",
            "WinRTAsyncInterfaceIds.IAsyncActionWithProgressGeneric",
            "WinRTAsyncInterfaceIds.IAsyncOperationWithProgressGeneric",
            "WinRTTypeSignature.uint32()", "WinRTAsyncOperationReference<String>",
            "WinRTObjectMarshaller.fromAbi(rawArgs[0]",
        )
        assertContainsNone(generated, "createCCWForObject(__result, IID.IInspectable)")
    }

    @Test
    fun renders_receive_array_returns_through_two_abi_out_slots() {
        val candidate = sampleOverrideCandidate("BufferOwner")
        val metadataModel = metadataModelOf("Sample",
            sampleRuntimeClass("BufferOwner"),
            sampleInterface("IThing", "55555555-3333-2222-1111-000000000000"),
            WinRTTypeDefinition(namespace = "Sample", name = "Point", kind = WinRTTypeKind.Struct),
            sampleInterface("IBufferOwnerOverrides", "44444444-3333-2222-1111-000000000000",
                method("GetNumbers", "Unit", outArray("numbers", "Int32")),
                method("GetNames", "Unit", outArray("names", "System.String")),
                method("GetThings", "Unit", outArray("things", "Sample.IThing")),
                method("GetPoints", "Unit", outArray("points", "Sample.Point")),
            ),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel).replace(Regex("\\s+"), " ")
        assertContainsAll(generated,
            "ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer)",
            "ComAbiValueKind.Pointer)) { value, rawArgs ->", "__winrtAuthoringInvokeGetNumbers()",
            "PlatformAbi.allocateBytesOwned(__result.size.toLong() * 4, 4)",
            "__result.forEachIndexed { __index, __element ->",
            "PlatformAbi.writeInt32(PlatformAbi.slice(__returnArrayData, __index.toLong() *",
            "PlatformAbi.writeInt32(rawArgs[0] as RawAddress, __result.size)",
            "PlatformAbi.writePointer(rawArgs[1] as RawAddress, __returnArrayData)",
        )
        assertContainsNone(generated, "__arg0", "rawArgs[2]")
        assertContainsAll(generated,
            "__winrtAuthoringInvokeGetNames()",
            "PlatformAbi.allocateBytesOwned(__result.size.toLong() * 8",
            "PlatformAbi.writePointer(PlatformAbi.slice(__returnArrayData, __index.toLong() *",
            "8, 8), HString.create(__element).handle)", "__winrtAuthoringInvokeGetThings()",
            "ComWrappersSupport.detachCCWForObject(__element",
            "Guid(\"55555555-3333-2222-1111-000000000000\")", "(value as ",
            "__winrtAuthoringInvokeGetPoints()",
            "PlatformAbi.allocateBytesOwned(__result.size.toLong() * Point.Metadata.layout.sizeBytes, Point.Metadata.layout.alignmentBytes)",
            "Point.Metadata.copyTo(__element", "Point, PlatformAbi.slice(__returnArrayData",
        )
    }

    @Test
    fun renders_non_trailing_receive_array_returns() {
        val candidate = sampleOverrideCandidate("BufferOwner")
        val metadataModel = metadataModelOf("Sample",
            sampleRuntimeClass("BufferOwner"),
            sampleInterface("IBufferOwnerOverrides", "55555555-3333-2222-1111-999999999999",
                method("GetNumbers", "Unit",
                    outArray("numbers", "Int32"),
                    WinRTParameterDefinition("kind", "Int32"),
                ),
            ),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel)
        assertContainsAll(generated,
            "val __arg1 = rawArgs[2] as Int", "(value as ",
            "__winrtAuthoringInvokeGetNumbers(__arg1)",
            "PlatformAbi.writeInt32(rawArgs[0] as RawAddress, __result.size)",
            "PlatformAbi.writePointer(rawArgs[1] as RawAddress, __returnArrayData)",
        )
    }

    @Test
    fun renders_read_only_array_parameters_from_two_abi_slots() {
        val candidate = sampleOverrideCandidate("BufferConsumer")
        val metadataModel = metadataModelOf("Sample",
            sampleRuntimeClass("BufferConsumer"),
            sampleInterface("IThing", "77777777-3333-2222-1111-000000000000"),
            WinRTTypeDefinition(namespace = "Sample", name = "Point", kind = WinRTTypeKind.Struct),
            sampleInterface("IBufferConsumerOverrides", "66666666-3333-2222-1111-000000000000",
                method("SetNumbers", "Unit", inArray("numbers", "Int32")),
                method("SetNames", "Unit", inArray("names", "System.String")),
                method("SetThings", "Unit", inArray("things", "Sample.IThing")),
                method("SetPoints", "Unit", inArray("points", "Sample.Point")),
            ),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel)
        assertContainsAll(generated,
            "ComMethodSignature.of(ComAbiValueKind.Int32",
            "ComAbiValueKind.Pointer)) { value, rawArgs ->",
            "val __arrayLength = rawArgs[0] as Int", "val __arrayData = rawArgs[1] as RawAddress",
            "Array(__arrayLength) { __index ->", "PlatformAbi.readInt32",
            "__winrtAuthoringInvokeSetNumbers(__arg0)",
            "HString.fromHandle(PlatformAbi.readPointer",
            "__winrtAuthoringInvokeSetNames(__arg0)",
            "IThing.Metadata.wrap(IInspectableReference", ".asRawComPtr()",
            "__winrtAuthoringInvokeSetThings(__arg0)",
            "Point.Metadata.fromAbi(PlatformAbi.slice(__arrayData", "(value as ",
            "__winrtAuthoringInvokeSetPoints(__arg0)",
        )
    }

    @Test
    fun supports_authored_collection_returns_with_struct_element_adapter() {
        val candidate = sampleOverrideCandidate("Shape")
        val metadataModel = metadataModelOf("Sample",
            sampleRuntimeClass("Shape"),
            WinRTTypeDefinition(namespace = "Sample", name = "Value", kind = WinRTTypeKind.Struct),
            sampleInterface("IShapeOverrides", "33333333-3333-3333-3333-333333333333",
                method("GetValuesCore", "Windows.Foundation.Collections.IVector<Sample.Value>"),
            ),
        )

        val generated = renderSampleTypeDetails(candidate, metadataModel)
        assertContainsAll(generated,
            "WinRTReferenceValueAdapters.valueType(", "Value::class",
            "WinRTTypeSignature.struct(\"Sample.Value\")", "WinRTListProjection.fromManaged(",
        )
    }

    @Test
    fun rejects_authored_collection_returns_with_missing_element_metadata() {
        val output = Files.createTempDirectory("kotlin-winrt-authoring-missing-collection-element-details-")
        val candidate = sampleOverrideCandidate("Shape")
        val metadataModel = metadataModelOf("Sample",
            sampleRuntimeClass("Shape"),
            sampleInterface("IShapeOverrides", "33333333-3333-3333-3333-333333333333",
                method("GetValuesCore", "Windows.Foundation.Collections.IVector<Sample.Value>"),
            ),
        )

        assertRenderingFails(candidate, metadataModel, output, "collection element type 'Sample.Value' without metadata")
    }

    @Test
    fun writes_authoring_host_manifest_for_scanned_authored_types() {
        val output = Files.createTempDirectory("kotlin-winrt-authoring-host-")
        val manifest = output.resolve("SampleComponent.host.json")
        KotlinWinRTAuthoringMetadataModel.writeHostManifest(
            assemblyName = "SampleComponent",
            candidates = listOf(
                applicationCandidate("App"),
            ),
            outputFile = manifest,
        )

        val json = manifest.readText()
        assertContainsAll(json,
            "\"model\": \"jvm-authoring-host\"", "\"assemblyName\": \"SampleComponent\"",
            "\"hostExportsClass\": \"io.github.composefluent.winrt.projections.support.WinRTAuthoringHostExports\"",
            "\"targetArtifact\": \"SampleComponent.jar\"",
            "\"activatableClasses\": [\"sample.App\"]",
            "\"activatableClassTargets\": {\"sample.App\": \"SampleComponent.jar\"}",
        )
    }

    private fun model(): WinRTMetadataModel =
        WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "Application",
                            kind = WinRTTypeKind.RuntimeClass,
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Microsoft.UI.Xaml.IApplicationOverrides",
                                    isOverridable = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "IApplicationOverrides",
                            kind = WinRTTypeKind.Interface,
                            iid = io.github.composefluent.winrt.runtime.Guid("aaaaaaaa-1111-2222-3333-444444444444"),
                            methods = listOf(
                                method("OnLaunched", "Void",
                                    WinRTParameterDefinition(
                                        name = "args",
                                        typeName = "Microsoft.UI.Xaml.LaunchActivatedEventArgs",
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(namespace = "Microsoft.UI.Xaml", name = "LaunchActivatedEventArgs", kind = WinRTTypeKind.RuntimeClass),
                    ),
                ),
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(namespace = "Windows.Foundation", name = "IStringable", kind = WinRTTypeKind.Interface),
                    ),
                ),
            ),
        )
}
