package io.github.composefluent.winrt.projections.generator


import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.TypeSpec
import io.github.composefluent.winrt.metadata.WinRTActivationShape
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryKind
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryShape
import io.github.composefluent.winrt.metadata.WinRTAvailabilityMetadata
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeDefinition
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeValue
import io.github.composefluent.winrt.metadata.WinRTEnumMemberDefinition
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTGenericParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMetadataSource
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeLayout
import io.github.composefluent.winrt.metadata.WinRTTypeLayoutKind
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.ParameterizedInterfaceId
import io.github.composefluent.winrt.runtime.WinRTTypeSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

class KotlinProjectionAuthoringTest {
    @get:Rule
    val temporary = TemporaryFolder.builder().assureDeletion().build()

    @Test
    fun long_event_cache_types_keep_the_initializer_lambda_attached_to_run() {
        val handler = ClassName("windows.foundation", "TypedEventHandler").parameterizedBy(
            ClassName("windows.ui.core", "CoreWindow").copy(nullable = true),
            ClassName("windows.ui.core", "InputEnabledEventArgs").copy(nullable = true),
        )
        val implementation = TypeSpec.classBuilder("Implementation").apply {
            addManagedValueCacheProperty(
                "__winrtEventInputEnabled", WINRT_EVENT_CLASS_NAME.parameterizedBy(handler),
                CodeBlock.of("error(%S)\n", "uninitialized"),
            )
        }
        val source = FileSpec.builder("windows.ui.core", "CoreWindow")
            .addType(TypeSpec.classBuilder("CoreWindow").addType(implementation.build()).build())
            .build().toString()
        assertTrue(source, source.contains("kotlin.run {"))
    }

    @Test
    fun sealed_vector_size_getters_retain_their_reader_providers_in_generated_support() {
        val properties = listOf("IVector", "IVectorView").mapIndexed { index, collection ->
            WinRTPropertyDefinition(
                name = "Items$index",
                typeName = "Windows.Foundation.Collections.$collection<String>",
                getterMethodName = "get_Items$index",
                getterMethodRowId = 10 + index,
            )
        }
        val primary = WinRTTypeDefinition(
            namespace = "Sample", name = "IPrimary", kind = WinRTTypeKind.Interface,
            iid = Guid("12345678-1234-1234-1234-1234567890b0"),
            methods = properties.map {
                WinRTMethodDefinition(requireNotNull(it.getterMethodName), it.typeName,
                    isSpecialName = true, methodRowId = it.getterMethodRowId)
            },
            properties = properties,
        )
        val owner = WinRTTypeDefinition(
            namespace = "Sample", name = "Owner", kind = WinRTTypeKind.RuntimeClass,
            isSealedType = true, defaultInterfaceName = primary.qualifiedName,
            methods = primary.methods, properties = properties,
            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition(primary.qualifiedName, isDefault = true)),
        )
        val model = WinRTMetadataModel(namespaces = listOf(WinRTNamespace("Sample", listOf(primary, owner))))
        fun providersFor(shards: Int): Set<String> {
            val files = KotlinProjectionGenerator(emitSupportFiles = true, abiSupportShardCountOverride = shards).generate(model)
            val facade = files.single { it.relativePath.endsWith("/Owner.kt") }.contents
            val providers = Regex("""readerProvider\s*=\s*"([\w.]+)"""").findAll(facade)
                .map { it.groupValues[1] }.toSet()
            assertEquals(facade, 2, providers.size)
            for (provider in providers) {
                val holder = provider.substringBeforeLast('.').substringAfterLast('.')
                val support = files.single { it.relativePath.endsWith("/$holder.kt") }.contents
                assertTrue(support, support.contains("internal val ${provider.substringAfterLast('.')}:"))
            }
            return providers
        }
        assertEquals(providersFor(1), providersFor(4))
    }

    @Test
    fun sealed_class_reuses_each_secondary_field_for_its_exact_input_type() {
        // C++/WinRT consume_ passes the selected interface pointer to the ABI.
        val interfaces = listOf("IPrimary", "IFirst", "ISecond").mapIndexed { index, name ->
            WinRTTypeDefinition(namespace = "Sample", name = name, kind = WinRTTypeKind.Interface,
                iid = Guid("12345678-1234-1234-1234-1234567890b" + index))
        }
        val runtimeClass = WinRTTypeDefinition(
            namespace = "Sample", name = "Owner", kind = WinRTTypeKind.RuntimeClass,
            isSealedType = true, defaultInterfaceName = "Sample.IPrimary",
            implementedInterfaces = interfaces.mapIndexed { index, type ->
                WinRTInterfaceImplementationDefinition(type.qualifiedName, isDefault = index == 0)
            },
        )
        val model = WinRTMetadataModel(namespaces = listOf(WinRTNamespace(name = "Sample", types = interfaces + runtimeClass)))
        val source = KotlinProjectionGenerator().generate(model).single { it.relativePath.endsWith("/Owner.kt") }.contents.replace(Regex("\\s+"), " ")
        // Both interfaces have the same dispatch word. The handle selects the field.
        for (type in listOf("IFirst", "ISecond")) {
            assertTrue(source, source.contains("type.projectedTypeName == \"sample.$type\""))
            assertTrue(source, source.contains("type.interfaceId == $type.Metadata.IID"))
            assertTrue(source, source.contains("{ _" + type.replaceFirstChar(Char::lowercase) + "Cache }"))
        }
        assertTrue(source, source.contains("return super.resolveInterfaceForMarshaling(type)"))
        assertTrue(source, source.contains("WinRTNativeProjectionInput"))
        val openOwner = runtimeClass.copy(isSealedType = false)
        val openModel = WinRTMetadataModel(namespaces = listOf(WinRTNamespace(name = "Sample", types = interfaces + openOwner)))
        val openSource = KotlinProjectionGenerator().generate(openModel).single { it.relativePath.endsWith("/Owner.kt") }.contents
        assertFalse(openSource, openSource.contains("WinRTNativeProjectionInput"))
    }

    @Test
    fun generator_emits_struct_field_equality_and_consistent_hashes() {
        // CsWinRT code_writers.h: write_struct's field equality and XOR hash.
        fun struct(name: String, vararg fields: WinRTFieldDefinition) = WinRTTypeDefinition(
            namespace = "Sample.Values", name = name, kind = WinRTTypeKind.Struct,
            fields = fields.toList(),
        )
        val model = WinRTMetadataModel(namespaces = listOf(WinRTNamespace("Sample.Values", listOf(
            struct("Value", WinRTFieldDefinition("Other", "Int32")),
            struct("Nested", WinRTFieldDefinition("Value", "Sample.Values.Value")),
            struct("Floating", WinRTFieldDefinition("Single", "Single"), WinRTFieldDefinition("Double", "Double")),
            struct("LongFields",
                WinRTFieldDefinition("AFieldNameLongEnoughToWrapTheGeneratedComparisonAndHash", "Double"),
                WinRTFieldDefinition("ZFieldNameLongEnoughToWrapTheGeneratedComparisonAndHash", "Int32")),
            struct("Empty"),
        ))))
        val files = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val value = files.getValue("Value.kt").contents.normalizedSource()
        val nested = files.getValue("Nested.kt").contents.normalizedSource()
        val floating = files.getValue("Floating.kt").contents.normalizedSource()
        val longFields = files.getValue("LongFields.kt").contents.normalizedSource()
        val empty = files.getValue("Empty.kt").contents.normalizedSource()
        assertTrue(value, value.contains("override fun equals(other: Any?): Boolean = (other is Value && this.other == other.other)"))
        assertTrue(value, value.contains("override fun hashCode(): Int = (this.other.hashCode())"))
        assertTrue(nested, nested.contains("this.`value` == other.`value`"))
        assertTrue(nested, nested.contains("this.`value`.hashCode()"))
        assertTrue(floating, floating.contains("this.single == other.single"))
        assertTrue(floating, floating.contains("this.double == other.double"))
        assertTrue(floating, floating.contains("(if (this.single == 0f) 0 else this.single.hashCode())"))
        assertTrue(floating, floating.contains("(if (this.double == 0.0) 0 else this.double.hashCode())"))
        assertTrue(floating, floating.contains(" xor "))
        assertFalse(floating, floating.contains("this === other"))
        assertTrue(longFields, longFields.contains("override fun equals(other: Any?): Boolean = (other is LongFields"))
        assertTrue(longFields, longFields.contains("== other.zFieldNameLongEnoughToWrapTheGeneratedComparisonAndHash)"))
        assertTrue(longFields, longFields.contains("override fun hashCode(): Int = ((if"))
        assertTrue(longFields, longFields.contains("xor this.zFieldNameLongEnoughToWrapTheGeneratedComparisonAndHash.hashCode())"))
        assertTrue(empty, empty.contains("override fun equals(other: Any?): Boolean = (other is Empty)"))
        assertTrue(empty, empty.contains("override fun hashCode(): Int = (0)"))
    }

    @Test
    fun generated_struct_adapter_uses_resolved_offsets_for_access_and_cleanup() {
        // CsWinRT write_convert_to_{unmanaged,managed}_method_struct and
        // write_dispose_method_struct use the actual ABI fields, including packing and padding.
        val text = WinRTTypeDefinition(
            namespace = "Sample", name = "PaddedText", kind = WinRTTypeKind.Struct,
            fields = listOf(
                WinRTFieldDefinition("Flag", "UInt8", rowId = 1, offset = 0, abiSize = 1, abiAlignment = 1),
                WinRTFieldDefinition("Label", "String", rowId = 2, offset = 16, abiSize = 8, abiAlignment = 8),
            ),
            layout = WinRTTypeLayout(WinRTTypeLayoutKind.Explicit, packingSize = 8, classSize = 32),
            abiSize = 32, abiAlignment = 8,
        )
        // Overlapping owned fields cannot use the direct layout: it would delete the same HSTRING twice.
        val overlap = text.copy(name = "OverlappingText", fields = listOf(
            text.fields[1].copy(name = "First", offset = 0), text.fields[1].copy(name = "Second", offset = 0),
        ))
        val scalar = text.copy(name = "Scalar", fields = listOf(text.fields.first()), isBlittable = true)
        // CsWinRT BoxToUnmanaged<T> returns the exact value ABI; padding and ownership
        // must never become part of a cached byte snapshot.
        val packed = scalar.copy(name = "Packed", fields = listOf(
            WinRTFieldDefinition("X", "Single", offset = 0, abiSize = 4, abiAlignment = 4),
            WinRTFieldDefinition("Y", "Single", offset = 4, abiSize = 4, abiAlignment = 4),
        ), layout = WinRTTypeLayout(WinRTTypeLayoutKind.Explicit, packingSize = 4, classSize = 8), abiSize = 8, abiAlignment = 4)
        val gap = packed.copy(name = "Gap", fields = listOf(text.fields.first(), packed.fields.last()))
        val owned = packed.copy(name = "Owned", fields = listOf(text.fields.last().copy(offset = 0)),
            isBlittable = false, abiAlignment = 8, layout = WinRTTypeLayout(WinRTTypeLayoutKind.Explicit, packingSize = 8, classSize = 8))
        val pair = text.copy(name = "PairText", fields = text.fields + text.fields.last().copy(
            name = "Other", rowId = 3, offset = 24,
        ))
        val model = WinRTMetadataModel(namespaces = listOf(WinRTNamespace("Sample",
            listOf(text, overlap, scalar, packed, gap, owned, pair))))
        val files = KotlinProjectionGenerator().generate(model)
        val legacy = files.single { it.relativePath.endsWith("/OverlappingText.kt") }.contents.normalizedSource()
        assertTrue(legacy, legacy.contains("NativeStructLayout.sequential("))
        assertTrue(legacy, legacy.contains("layout.slice(source, 1)"))
        assertFalse(legacy, legacy.contains(".registerHStringStruct("))
        for ((name, mask) in listOf("Owned" to 1, "PaddedText" to 4, "PairText" to 12)) {
            val code = files.single { it.relativePath.endsWith("/$name.kt") }.contents.normalizedSource()
            assertTrue(code, code.contains(".registerHStringStruct("))
            assertTrue(code, code.contains("hstringMask = $mask"))
        }
        for (name in listOf("Scalar", "Gap", "Owned", "OverlappingText")) {
            val ordinary = files.single { it.relativePath.endsWith("/$name.kt") }.contents
            assertFalse(ordinary, ordinary.contains(".registerPackedStruct("))
        }
        val compact = files.single { it.relativePath.endsWith("/Packed.kt") }.contents
        assertTrue(compact, compact.contains(".registerPackedStruct("))
        assertTrue(compact, compact.contains(".or("))
        assertTrue(compact, compact.contains("value.x.toRawBits()"))
        assertTrue(compact, compact.contains("value.y.toRawBits()"))
        assertTrue(compact, compact.normalizedSource().contains("shl 32"))
        val aligned = files.single { it.relativePath.endsWith("/Scalar.kt") }.contents
        assertTrue(aligned, aligned.contains(".registerBlittableStruct("))
        for (name in listOf("Owned", "PaddedText", "OverlappingText")) {
            val source = files.single { it.relativePath.endsWith("/$name.kt") }.contents
            assertFalse(source, source.contains(".registerBlittableStruct("))
        }
        val value = files.single { it.relativePath.endsWith("/Scalar.kt") }.contents.normalizedSource()
        for (method in listOf("read", "write", "fromAbi", "copyTo")) {
            assertTrue(value, value.contains("inline fun $method("))
        }
        val source = files.single { it.relativePath.endsWith("/PaddedText.kt") }.contents.normalizedSource()
        for (method in listOf("read", "write", "fromAbi", "copyTo")) {
            assertFalse(source, source.contains("inline fun $method("))
            assertFalse(legacy, legacy.contains("inline fun $method("))
        }
        assertTrue(source, source.contains("NativeStructLayout.fromMetadata(32, 8,"))
        assertTrue(source, source.contains("NativeStructField(\"label\", 16, 8)"))
        assertTrue(source, source.contains("PlatformAbi.slice(destination, 16, 8)"))
        assertTrue(source, source.contains("PlatformAbi.slice(source, 16, 8)"))
        // C++/WinRT base.h passes owned HSTRING handles directly. The ABI field,
        // not a temporary Kotlin HString object, owns the transferred handle.
        assertTrue(source, source.contains("NativeStringMarshaller.toOwnedAbi(value.label)"))
        assertTrue(source, source.contains("NativeStringMarshaller.fromAbi("))
        assertTrue(source, source.contains("NativeStringMarshaller.disposeAbi("))
        assertFalse(source, Regex("""\bHString\b""").containsMatchIn(source))
        assertFalse(source, source.contains("layout.slice("))
    }

    @Test
    fun generator_rolls_back_owned_struct_writes() {
        // CsWinRT code_writers.h: struct CreateMarshaler's partial-initialization rollback.
        fun struct(name: String, vararg fields: WinRTFieldDefinition) = WinRTTypeDefinition(
            namespace = "Sample.Rollback", name = name, kind = WinRTTypeKind.Struct,
            fields = fields.toList(),
        )
        val model = WinRTMetadataModel(namespaces = listOf(WinRTNamespace("Sample.Rollback", listOf(
            struct("Text", WinRTFieldDefinition("Value", "String")),
            struct("Nested", WinRTFieldDefinition("Text", "Sample.Rollback.Text"), WinRTFieldDefinition("Tail", "String")),
            struct("Plain", WinRTFieldDefinition("Value", "Int32")),
            struct("NestedPlain", WinRTFieldDefinition("Prefix", "Boolean"), WinRTFieldDefinition("Payload", "Sample.Rollback.Plain")),
            struct("DeepPlain", WinRTFieldDefinition("Nested", "Sample.Rollback.NestedPlain")),
        ))))
        val files = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val text = files.getValue("Text.kt").contents
        val nested = files.getValue("Nested.kt").contents
        val plain = files.getValue("Plain.kt").contents
        assertTrue(text, text.contains("catch (failure: Throwable)"))
        assertTrue(text, text.contains("disposeAbi(destination)"))
        assertTrue(text, text.contains("zeroBytes(destination, layout.sizeBytes)"))
        assertTrue(nested, nested.contains("Text.Metadata.disposeAbi"))
        assertFalse(plain, plain.contains("zeroBytes(destination"))
        assertFalse(plain, plain.contains("catch (failure"))
        val deep = files.getValue("DeepPlain.kt").contents
        assertTrue(deep, deep.contains("NestedPlain.Metadata.copyTo("))
        assertFalse(deep, deep.contains("NestedPlain.Metadata.disposeAbi("))
        assertFalse(deep, deep.contains("zeroBytes(destination"))
        assertFalse(deep, deep.contains("catch (failure"))
    }

    @Test
    fun generator_emits_explicit_element_metadata_for_known_reference_arrays() {
        val expression = KotlinProjectionRenderer()
            .nonBlittableArrayElementMarshalerExpression(
                KotlinProjectionAbiTypeBinding(
                    kind = KotlinProjectionAbiValueKind.Object,
                    typeName = "System.Object",
                ),
            )
            .toString()

        assertTrue(expression, expression.contains("Marshaler.inspectableArray<kotlin.Any>()"))
        assertFalse(expression, expression.contains("inspectableAny()"))
    }

    @Test
    fun reference_array_classification_source_has_no_jvm_reflection_boundary() {
        val repositoryRoot = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
            .first { Files.isDirectory(it.resolve("winrt-runtime")) }
        val sourceFiles = listOf(
            repositoryRoot.resolve("winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/WinRTTypeClassifier.kt"),
            repositoryRoot.resolve("winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/ValueBoxingMetadata.kt"),
            repositoryRoot.resolve("winrt-runtime/src/jvmMain/kotlin/io/github/composefluent/winrt/runtime/ReferenceArrayComponentType.jvm.kt"),
        ).filter(Files::exists)
        val classificationSource = sourceFiles.joinToString("\n") { Files.readString(it) }

        listOf(".componentType", ".javaClass", "type.java").forEach { forbidden ->
            assertFalse("Reference-array classification must not contain '$forbidden'.", classificationSource.contains(forbidden))
        }
    }

    @Test
    fun generator_requires_support_files_for_projection_context_callers() {
        val error = runCatching {
            KotlinProjectionGenerator(
                emitSupportFiles = false,
                projectionContext = WinRTMetadataProjectionContext(
                    sources = listOf(WinRTMetadataSource.windowsSdk()),
                ),
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error!!.message.orEmpty().contains("emitSupportFiles=true"))
    }

    @Test
    fun generator_rejects_duplicate_normalized_output_paths() {
        val outputRoot = temporary.root.toPath()
        val files = listOf(
            KotlinProjectionFile("generated/../Sample.kt", "sample", "first"),
            KotlinProjectionFile("sample.kt", "sample", "second"),
        )

        val failure = runCatching { KotlinProjectionGenerator().writeFiles(files, outputRoot) }.exceptionOrNull()

        assertNotNull(failure)
        assertTrue(failure!!.message.orEmpty().contains("generated/../Sample.kt"))
        assertTrue(failure.message.orEmpty().contains("sample.kt"))
        assertEquals("first", outputRoot.resolve("Sample.kt").toFile().readText())
    }

    @Test
    fun generator_retains_existing_output_when_only_path_casing_changes() {
        val outputRoot = temporary.root.toPath()
        val existingOutput = outputRoot.resolve("Sample.kt")
        existingOutput.toFile().writeText("old")

        val summary = KotlinProjectionGenerator().writeFiles(
            listOf(KotlinProjectionFile("sample.kt", "sample", "current")),
            outputRoot,
        )

        assertEquals(0, summary.deletedStaleFiles)
        assertEquals("current", existingOutput.toFile().readText())
    }

    @Test
    fun generator_rejects_authoring_activation_factory_plan_with_missing_factory_interface() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            activation = WinRTActivationShape(
                                factories = listOf(
                                    WinRTAttributedFactoryShape(
                                        interfaceName = "Sample.Foundation.IMissingWidgetFactory",
                                        kind = WinRTAttributedFactoryKind.Activatable,
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching {
            KotlinProjectionGenerator(
                emitSupportFiles = true,
                projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
            ).generate(model)
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains(
                "Generator requires authored runtime class Sample.Foundation.Widget activation factory interface Sample.Foundation.IMissingWidgetFactory to be present in the metadata model before authoring support rendering.",
            ),
        )
    }

    @Test
    fun generator_rejects_authoring_activation_factory_plan_with_factory_interface_without_iid() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            activation = WinRTActivationShape(
                                factories = listOf(
                                    WinRTAttributedFactoryShape(
                                        interfaceName = "Sample.Foundation.IWidgetFactory",
                                        kind = WinRTAttributedFactoryKind.Activatable,
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching {
            KotlinProjectionGenerator(
                emitSupportFiles = true,
                projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
            ).generate(model)
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains(
                "Generator requires authored runtime class Sample.Foundation.Widget activation factory interface Sample.Foundation.IWidgetFactory to carry metadata IID before authoring support rendering.",
            ),
        )
    }

    @Test
    fun generator_renders_authoring_activation_factory_member_references_for_generic_factory_interfaces() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555554"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            genericParameterCount = 1,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateInstance",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    methodRowId = 13,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                            ),
                            activation = WinRTActivationShape(
                                factories = listOf(
                                    WinRTAttributedFactoryShape(
                                        interfaceName = "Sample.Foundation.IWidgetFactory<String>",
                                        kind = WinRTAttributedFactoryKind.Activatable,
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val activationFactoryPlan = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        ).generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("WinRTAuthoringActivationFactoryPlan.kt")
            .contents

        assertTrue(
            activationFactoryPlan,
            activationFactoryPlan.contains(
                "listOf(\"Sample.Foundation.IWidgetFactory<String>.CreateInstance\")",
            ),
        )
    }

    @Test
    fun generator_renders_parameterized_iids_for_authored_ccw_generic_interfaces() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IBox",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            genericParameterCount = 1,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IBox<String>",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IBox<String>", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        ).generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val ccwFactories = filesByName.getValue("WinRTAuthoringCcwFactories.kt").contents
        val authoringAbiClasses = filesByName.getValue("WinRTAuthoringAbiClasses.kt").contents

        assertTrue(ccwFactories, ccwFactories.contains("interfaceId ="))
        assertTrue(ccwFactories, ccwFactories.contains("defaultInterfaceId ="))
        assertTrue(ccwFactories, ccwFactories.contains("ParameterizedInterfaceId.createFromSignature(WinRTTypeSignature.parameterizedInterface(IBox.Metadata.IID,"))
        assertTrue(ccwFactories, ccwFactories.contains("WinRTTypeSignature.string()))"))
        assertFalse(ccwFactories, ccwFactories.contains("interfaceId = IBox.Metadata.IID"))
        assertFalse(ccwFactories, ccwFactories.contains("defaultInterfaceId = IBox.Metadata.IID"))
        assertTrue(authoringAbiClasses, authoringAbiClasses.contains("defaultInterfaceId: Guid ="))
        assertTrue(authoringAbiClasses, authoringAbiClasses.contains("ParameterizedInterfaceId.createFromSignature(WinRTTypeSignature.parameterizedInterface(IBox.Metadata.IID,"))
        assertTrue(authoringAbiClasses, authoringAbiClasses.contains("WinRTTypeSignature.string()))"))
        assertFalse(authoringAbiClasses, authoringAbiClasses.contains("defaultInterfaceId: Guid = IBox.Metadata.IID"))
    }

    @Test
    fun generator_maps_authored_stringable_interface_to_runtime_to_string_ccw_support() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "IStringable",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("96369f54-8eb6-48f0-abce-c1b211e627c3"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "ToString", returnTypeName = "String", methodRowId = 6),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "StringableWidget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Windows.Foundation.IStringable",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Windows.Foundation.IStringable", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        ).generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val ccwFactories = filesByName.getValue("WinRTAuthoringCcwFactories.kt").contents
        val authoringAbiClasses = filesByName.getValue("WinRTAuthoringAbiClasses.kt").contents
        val generatedContents = filesByName.values.joinToString("\n") { it.contents }

        assertFalse(filesByName.containsKey("IStringable.kt"))
        assertFalse(generatedContents, generatedContents.contains("IStringable.Metadata.IID"))
        assertTrue(ccwFactories, ccwFactories.contains("defaultInterfaceId = IID.IStringable"))
        assertFalse(ccwFactories, ccwFactories.contains("IStringable.Metadata.IID"))
        assertFalse(ccwFactories, ccwFactories.contains("interfaceId = IID.IStringable"))
        assertFalse(ccwFactories, ccwFactories.contains("value.toString()"))
        assertTrue(authoringAbiClasses, authoringAbiClasses.contains("defaultInterfaceId: Guid = IID.IStringable"))
        assertFalse(authoringAbiClasses, authoringAbiClasses.contains("IStringable.Metadata.IID"))
    }

    @Test
    fun generator_keeps_authored_default_interfaces_rendered_for_package_grouped_component_output() {
        val outputRoot = temporary.root.toPath()
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "GetName", returnTypeName = "String", methodRowId = 6),
                            ),
                        ),
                        sampleWidget(),
                    ),
                ),
            ),
        )

        KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
            suppressedProjectionTypeNames = setOf("Sample.Foundation.Widget"),
            groupProjectionFilesByPackageOnWrite = true,
        ).generateTo(model, outputRoot)

        val groupedPackageFile = outputRoot.resolve("sample/foundation/sample_foundation.kt").toFile().readText()
        val ccwFactories = outputRoot.resolve("io/github/composefluent/winrt/projections/support/WinRTAuthoringCcwFactories.kt").toFile().readText()

        assertTrue(groupedPackageFile, groupedPackageFile.contains("public interface IWidget"))
        assertFalse(groupedPackageFile, groupedPackageFile.contains("public class Widget"))
        assertTrue(ccwFactories, ccwFactories.contains("IWidget.Metadata.IID"))
    }

    @Test
    fun binary_type_metadata_preserves_the_jvm_owner_of_a_published_delegate_adapter() {
        fun files(payload: Int, metadata: Boolean, layout: PackageLayout = PackageLayout.Implementation): List<KotlinProjectionFile> {
            return listOf("Handler", "Payload").map { name ->
                val type = TypeSpec.classBuilder(name)
                if (metadata) {
                    type.addWinRTMetadataIdentity(
                        WinRTTypeDefinition(namespace = "Sample", name = name, kind = WinRTTypeKind.RuntimeClass),
                    )
                }
                val file = FileSpec.builder("sample", name)
                if (name == "Handler") {
                    file.addFunction(
                        FunSpec.builder("adaptWinRTDelegate")
                            .addAnnotation(PublishedApi::class)
                            .addModifiers(KModifier.INTERNAL)
                            .build(),
                    )
                } else {
                    type.addFunction(FunSpec.builder("value").addCode("/* %L */", "x".repeat(payload)).build())
                }
                KotlinProjectionFile("sample/$name.kt", "sample", "", kotlinPoetFile = file.addType(type.build()).build())
            }.groupByPackage(layout)
        }
        fun owner(files: List<KotlinProjectionFile>) =
            files.single { "fun adaptWinRTDelegate(" in it.contents }.relativePath

        // Leave less space than a single binary annotation. The old and new consumers
        // both call SampleKt.adaptWinRTDelegate directly from lowered JVM bytecode.
        val fixed = files(1_000, false).single().contents.length - 1_000
        val nearLimit = 220_000 - fixed - 10
        val before = files(nearLimit, false)
        val after = files(nearLimit, true)
        assertEquals(219_990, before.single().contents.length)
        assertEquals("sample/sample.kt", owner(before))
        assertEquals(owner(before), owner(after))
        assertTrue(after.any { "@WinRTMetadataType" in it.contents })
        val alreadySplit = files(nearLimit + 100, false)
        assertTrue(alreadySplit.size > 1)
        assertEquals(owner(alreadySplit), owner(files(nearLimit + 100, true)))
        assertEquals(owner(after), owner(files(nearLimit, true, PackageLayout.Reference)))
        for (length in listOf(220_000, 220_001)) {
            val full = files(length - fixed, false)
            val reference = files(length - fixed, false, PackageLayout.Reference)
            assertEquals(length == 220_000, full.size == 1)
            assertEquals(full.map { it.relativePath }, reference.map { it.relativePath })
        }
    }

    @Test
    fun activation_helpers_keep_the_existing_delegate_facade_and_are_emitted_in_full() {
        fun declaration(marshalingBehavior: Long): KotlinProjectionFile {
            val model = keywordPackagePropertyModel("Int")
            val namespace = model.namespaces.single()
            val types = namespace.types.map { type ->
                if (type.name != "AppInfo") type else type.copy(
                    isSealedType = true,
                    availability = WinRTAvailabilityMetadata(marshalingBehavior = marshalingBehavior),
                    activation = WinRTActivationShape(isActivatable = true),
                )
            }
            val plans = KotlinProjectionPlanner().plan(model.copy(namespaces = listOf(namespace.copy(types = types))))
            return KotlinProjectionRenderer().renderStructured(plans.single { it.type.name == "AppInfo" })
        }

        fun grouped(type: KotlinProjectionFile, payload: Int): List<KotlinProjectionFile> {
            val adapter = FileSpec.builder(type.packageName, "Adapter")
                .addFunction(
                    FunSpec.builder("adaptWinRTDelegate")
                        .addAnnotation(PublishedApi::class)
                        .addModifiers(KModifier.INTERNAL)
                        .addCode("/* %L */", "x".repeat(payload))
                        .build(),
                )
                .build()
            val file = KotlinProjectionFile("windows/applicationmodel/Adapter.kt", type.packageName, "", adapter)
            return listOf(type, file).groupByPackage()
        }

        val ordinary = declaration(3)
        val agile = declaration(2)
        // Size the boundary against the private fused constructor and inline call site.
        // The activation helper alone must still be excluded from shard accounting.
        val payload = 220_000 - (grouped(agile, 1_000).single().contents.length - 1_000) + 10
        val before = grouped(ordinary, payload).single()
        val after = grouped(agile, payload).single()
        assertEquals(before.relativePath, after.relativePath)
        assertFalse(before.contents.contains("__winrtActivateUnpublished"))
        assertTrue(after.contents.contains("@WinRTActivationInt32Getter"))
        assertTrue(after.contents.contains("internal fun __winrtActivateUnpublished()"))
        val reference = requireNotNull(agile.kotlinPoetFile).referenceDeclarations().toString()
        assertTrue(reference.contains("wrapOwnedSealedRuntimeClass"))
        assertTrue(reference.contains("AppInfo(reference, false)"))
        assertFalse(reference.contains("val reference = activate()"))
    }

    @Test
    fun grouped_projection_shards_keep_unrelated_shards_stable_when_a_type_is_added() {
        fun generatedFile(index: Int, payloadSize: Int): KotlinProjectionFile {
            val file = FileSpec.builder("sample.foundation", "Type$index")
                .addType(
                    TypeSpec.classBuilder("Type$index")
                        .addFunction(
                            FunSpec.builder("payload")
                                .returns(ClassName("kotlin", "String"))
                                .addCode(CodeBlock.of("return %S", "x".repeat(payloadSize)))
                                .build(),
                        )
                        .build(),
                )
                .build()
            return KotlinProjectionFile(
                relativePath = "sample/foundation/Type$index.kt",
                packageName = "sample.foundation",
                contents = "",
                kotlinPoetFile = file,
            )
        }

        val sourceFiles = (0 until 12)
            .map { index -> generatedFile(index, payloadSize = 25_000) }
        val initial = sourceFiles
            .groupByPackage()
            .associateBy(KotlinProjectionFile::relativePath)
        val expanded = (sourceFiles + generatedFile(99, payloadSize = 1_000))
            .toList()
            .groupByPackage()
            .associateBy(KotlinProjectionFile::relativePath)

        assertTrue("Expected the fixture to use more than one stable shard.", initial.size > 1)
        assertTrue(initial.values.all { it.contents.length <= 220_000 })
        assertEquals(initial, sourceFiles.reversed().groupByPackage().associateBy(KotlinProjectionFile::relativePath))
        val unchangedShards = initial.count { (path, file) -> expanded[path]?.contents == file.contents }
        assertTrue(
            "Adding one type should not rewrite every existing shard: initial=$initial expanded=$expanded",
            unchangedShards >= initial.size - 1,
        )

        val thresholdExpanded = (sourceFiles + generatedFile(100, payloadSize = 220_000))
            .groupByPackage()
            .associateBy(KotlinProjectionFile::relativePath)
        val thresholdUnchangedShards = initial.count { (path, file) ->
            thresholdExpanded[path]?.contents == file.contents
        }
        assertTrue(
            "Crossing the package size threshold should only affect related shards: " +
                "initial=$initial thresholdExpanded=$thresholdExpanded",
            thresholdUnchangedShards >= initial.size - 1,
        )
        val grown = sourceFiles.mapIndexed { index, file ->
            if (index == 0) generatedFile(0, 180_000) else file
        }.groupByPackage().associateBy(KotlinProjectionFile::relativePath)
        assertTrue(grown.values.all { it.contents.length <= 220_000 })
        assertTrue(initial.count { (path, file) -> grown[path]?.contents == file.contents } >= initial.size - 1)
    }

    @Test
    fun generator_limits_authoring_ccw_factories_to_suppressed_authored_runtime_classes() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "GetName", returnTypeName = "String", methodRowId = 6),
                            ),
                        ),
                        sampleWidget(),
                    ),
                ),
                WinRTNamespace(
                    name = "Windows.Sample",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Sample",
                            name = "IRuntimeOnly",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "Ping", returnTypeName = "Unit", methodRowId = 6),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Sample",
                            name = "RuntimeOnly",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Windows.Sample.IRuntimeOnly",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Windows.Sample.IRuntimeOnly", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val ccwFactories = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
            suppressedProjectionTypeNames = setOf("Sample.Foundation.Widget", "Windows.Sample.RuntimeOnly"),
            authoredRuntimeClassNames = setOf("Sample.Foundation.Widget"),
        ).generate(model)
            .single { it.relativePath.endsWith("WinRTAuthoringCcwFactories.kt") }
            .contents

        assertTrue(
            ccwFactories,
            ccwFactories.contains("AuthoredTypeCcwDefinitionHolder_Sample_Foundation_Widget"),
        )
        assertTrue(ccwFactories, ccwFactories.contains("IWidget.Metadata.IID"))
        assertFalse(
            ccwFactories,
            ccwFactories.contains("AuthoredTypeCcwDefinitionHolder_Windows_Sample_RuntimeOnly"),
        )
        assertFalse(ccwFactories, ccwFactories.contains("IRuntimeOnly.Metadata.IID"))

        // CsWinRT AuthoringExportTypesGenerator keeps native component exports even when
        // referenced SDK assemblies supply all imported projection declarations.
        val output = temporary.root.toPath()
        val summary = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
            suppressedProjectionTypeNames = model.namespaces.flatMap { it.types }.map { it.qualifiedName }.toSet(),
            authoredRuntimeClassNames = setOf("Sample.Foundation.Widget"),
            emitJvmAuthoringHostExports = false,
        ).generateAuthoringSupportTo(model, output)
        assertTrue(summary.renderedFiles > 0)
        val generated = output.toFile().walkTopDown().filter { it.isFile }.toList()
        val exports = generated.single { it.name == "WinRTAuthoringHostExports.kt" }.readText()
        assertTrue(exports, exports.contains("CName(\"DllGetActivationFactory\")"))
        assertTrue(exports, exports.contains("CName(\"DllCanUnloadNow\")"))
        assertFalse(generated.toString(), generated.any { it.name == "IWidget.kt" || it.name == "RuntimeOnly.kt" })
        assertFalse(generated.toString(), generated.any { it.name == "projection-registrar.tsv" })
        assertTrue(generated.any { it.name == "WinRTAuthoringServerActivationFactories.kt" })
        val mappings = generated.single { it.name == "AuthoringMetadataTypeMappingHelper.kt" }.readText()
        assertTrue(mappings, mappings.contains("Sample.Foundation.Widget"))
        assertFalse(mappings, mappings.contains("Windows.Sample.RuntimeOnly"))
    }

    @Test
    fun authoring_ccw_projects_async_runtime_class_returns_through_their_default_interface() {
        val asyncOperationIid = Guid("11111111-2222-3333-4444-555555555570")
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "IAsyncOperation",
                            kind = WinRTTypeKind.Interface,
                            iid = asyncOperationIid,
                            genericParameterCount = 1,
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Windows.Storage.Streams",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Storage.Streams",
                            name = "IDataReader",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555571"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "LoadAsync",
                                    returnTypeName = "Windows.Storage.Streams.DataReaderLoadOperation",
                                    parameters = listOf(WinRTParameterDefinition("count", "UInt")),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Storage.Streams",
                            name = "DataReaderLoadOperation",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Windows.Foundation.IAsyncOperation<UInt>",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.IAsyncOperation<UInt>",
                                    isDefault = true,
                                ),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "sample",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "sample",
                            name = "NativeDataReaderThing",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Windows.Storage.Streams.IDataReader",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Storage.Streams.IDataReader",
                                    isDefault = true,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val ccwFactories = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
            suppressedProjectionTypeNames = setOf("sample.NativeDataReaderThing"),
            authoredRuntimeClassNames = setOf("sample.NativeDataReaderThing"),
        ).generate(model)
            .single { it.relativePath.endsWith("WinRTAuthoringCcwFactories.kt") }
            .contents

        assertTrue(
            ccwFactories,
            ccwFactories.contains(
                "@WinRTProjectionInboundCallSite(returnAbiType = \"Windows.Foundation.IAsyncOperation<UInt>\")",
            ),
        )
        assertTrue(ccwFactories, ccwFactories.contains("WinRTAsyncOperationReference<UInt>? ="))
        assertTrue(ccwFactories, ccwFactories.contains("value.loadAsync(__arg0)"))
        assertFalse(ccwFactories, ccwFactories.contains("): DataReaderLoadOperation ="))
    }

    @Test
    fun authoring_ccw_routes_inherited_override_bridges_through_exclusive_base_owner() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IControl",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555571"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IControlOverrides",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555572"),
                            isExclusiveTo = true,
                            customAttributes = listOf(
                                WinRTCustomAttributeDefinition(
                                    typeName = "Windows.Foundation.Metadata.ExclusiveToAttribute",
                                    fixedArguments = listOf(
                                        WinRTCustomAttributeValue.TypeValue("Sample.UI.Control"),
                                    ),
                                ),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "OnPulse",
                                    returnTypeName = "Unit",
                                    methodRowId = 7,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "Control",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.UI.IControl",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.UI.IControl",
                                    isDefault = true,
                                ),
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.UI.IControlOverrides",
                                    isOverridable = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IDerivedControl",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555573"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "DerivedControl",
                            kind = WinRTTypeKind.RuntimeClass,
                            baseTypeName = "Sample.UI.Control",
                            defaultInterfaceName = "Sample.UI.IDerivedControl",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.UI.IDerivedControl",
                                    isDefault = true,
                                ),
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.UI.IControlOverrides",
                                    isOverridable = true,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val ccwFactories = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
            suppressedProjectionTypeNames = setOf("Sample.UI.DerivedControl"),
            authoredRuntimeClassNames = setOf("Sample.UI.DerivedControl"),
        ).generate(model)
            .single { it.relativePath.endsWith("WinRTAuthoringCcwFactories.kt") }
            .contents

        assertTrue(
            ccwFactories,
            ccwFactories.contains("(value as Control).__winrtAuthoringInvokeOnPulse()"),
        )
        assertFalse(ccwFactories, ccwFactories.contains("value.__winrtAuthoringInvokeOnPulse()"))
        assertTrue(
            ccwFactories,
            ccwFactories.contains("ComWrappersSupport.registerStaticCcwDefinition("),
        )
    }

    @Test
    fun support_renderer_rejects_authoring_activation_factory_member_references_with_missing_factory_interface() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            activation = WinRTActivationShape(
                                factories = listOf(
                                    WinRTAttributedFactoryShape(
                                        interfaceName = "Sample.Foundation.IMissingWidgetFactory",
                                        kind = WinRTAttributedFactoryKind.Activatable,
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val plans = KotlinProjectionPlanner().plan(model)

        val error = runCatching {
            KotlinProjectionSupportRenderer().render(
                model = model,
                plans = plans,
                context = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
            )
        }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message.contains(
                "Support renderer requires authored runtime class Sample.Foundation.Widget factory interface Sample.Foundation.IMissingWidgetFactory to be present before rendering authoring activation factory members.",
            ),
        )
    }

    @Test
    fun support_renderer_rejects_authored_metadata_mapping_without_projection_plan_before_support_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching {
            KotlinProjectionSupportRenderer().render(
                model = model,
                plans = emptyList(),
                context = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
            )
        }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message.contains(
                "Support renderer requires authored metadata type Sample.Foundation.Widget to have a projection plan before rendering authoring support files.",
            ),
        )
    }

    @Test
    fun support_renderer_rejects_authored_ccw_interface_without_projection_plan_before_support_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IVector<String>"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val plans = KotlinProjectionPlanner().plan(model)

        val error = runCatching {
            KotlinProjectionSupportRenderer().render(
                model = model,
                plans = plans,
                context = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
            )
        }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message.contains(
                "Support renderer requires authored runtime class Sample.Foundation.Widget CCW interface Windows.Foundation.Collections.IVector to have a projection plan before rendering inbound CallSites.",
            ),
        )
    }

    @Test
    fun support_renderer_rejects_authored_ccw_method_without_slot_metadata_before_support_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Refresh",
                                    returnTypeName = "Unit",
                                ),
                            ),
                        ),
                        sampleWidget(),
                    ),
                ),
            ),
        )
        val plans = KotlinProjectionPlanner().plan(model)

        val error = runCatching {
            KotlinProjectionSupportRenderer().render(
                model = model,
                plans = plans,
                context = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
            )
        }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message.contains(
                "Support renderer requires authored CCW binding Sample.Foundation.IWidget.REFRESH_SLOT to carry ABI slot metadata before rendering authoring CCW definitions.",
            ),
        )
    }

    @Test
    fun support_renderer_rejects_authored_ccw_binding_without_member_body_before_support_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Refresh",
                                    returnTypeName = "Unit",
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                        sampleWidget(),
                    ),
                ),
            ),
        )
        val plans = KotlinProjectionPlanner().plan(model).map { plan ->
            if (plan.type.qualifiedName != "Sample.Foundation.IWidget") {
                plan
            } else {
                plan.copy(
                    abiSlotBindings = plan.abiSlotBindings + KotlinProjectionAbiSlotBinding("BROKEN_SLOT", 8),
                    instanceMemberBindings = plan.instanceMemberBindings + KotlinProjectionInstanceMemberBinding(
                        bindingName = "BROKEN_SLOT",
                        ownerInterfaceQualifiedName = "Sample.Foundation.IWidget",
                        ownerCachePropertyName = "iWidget",
                        slotInterfaceQualifiedName = "Sample.Foundation.IWidget",
                        slotConstantName = "BROKEN_SLOT",
                        slot = 8,
                        returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                    ),
                )
            }
        }

        val error = runCatching {
            KotlinProjectionSupportRenderer().render(
                model = model,
                plans = plans,
                context = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
            )
        }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message.contains(
                "Support renderer requires authored CCW binding Sample.Foundation.IWidget.BROKEN_SLOT to map to an authored method, property, or event body before rendering authoring CCW definitions.",
            ),
        )
    }

    @Test
    fun runtime_owned_mapped_type_decision_is_declared_on_mapped_type_entries() {
        val runtimeOwned = listOf(
            "System.Object?",
            "Windows.Foundation.EventRegistrationToken",
            "Windows.Foundation.HResult",
            "Windows.Foundation.IClosable",
            "Microsoft.UI.Xaml.Interop.NotifyCollectionChangedAction",
            "Windows.UI.Xaml.Interop.NotifyCollectionChangedAction",
        )
        val notRuntimeOwned = listOf(
            "WinRT.Interop.HWND",
            "Windows.Foundation.IReference<Int32>",
        )

        assertEquals(emptyList<String>(), runtimeOwned.filterNot(::isRuntimeOwnedMappedTypeName))
        assertEquals(emptyList<String>(), notRuntimeOwned.filter(::isRuntimeOwnedMappedTypeName))
    }

    @Test
    fun mapped_type_simple_name_lookup_is_declared_on_mapped_type_entries() {
        val simpleLookup = listOf(
            "Object",
            "HWND",
            "DateTime",
            "TimeSpan",
            "EventHandler",
            "EventRegistrationToken",
            "HResult",
            "TypeName",
            "IClosable",
            "IReference",
            "IReferenceArray",
            "IPropertyValue",
        )
        val notSimpleLookup = listOf(
            "IBindableVector",
            "IXamlServiceProvider",
            "NotifyCollectionChangedAction",
            "ICommand",
        )

        assertEquals(emptyList<String>(), simpleLookup.filter { mappedTypeByAbiName(it) == null })
        assertEquals(emptyList<String>(), notSimpleLookup.filter { mappedTypeByAbiName(it) != null })
    }

    @Test
    fun custom_mapped_type_matrix_declares_projection_and_abi_ownership() {
        data class MappedTypeExpectation(
            val abiName: String,
            val abiKind: KotlinProjectionAbiValueKind?,
            val runtimeOwned: Boolean = false,
            val runtimeOwnedPublicDeclaration: Boolean = false,
            val simpleLookup: Boolean = false,
            val customStructFromAbi: String? = null,
            val customStructCopyTo: String? = null,
            val customObjectFromAbi: String? = null,
            val customObjectTypeHandle: String? = null,
            val readOnlyCollectionKind: KotlinProjectionReadOnlyCollectionKind? = null,
            val mutableCollectionKind: KotlinProjectionMutableCollectionKind? = null,
        )

        listOf(
            MappedTypeExpectation(
                "System.Object",
                KotlinProjectionAbiValueKind.Object,
                runtimeOwned = true,
                simpleLookup = true,
            ),
            MappedTypeExpectation(
                "Windows.Foundation.DateTime",
                KotlinProjectionAbiValueKind.Struct,
                runtimeOwned = true,
                simpleLookup = true,
                customStructFromAbi = "dateTimeFromAbi",
                customStructCopyTo = "copyDateTimeTo",
            ),
            MappedTypeExpectation(
                "Windows.Foundation.TimeSpan",
                KotlinProjectionAbiValueKind.Struct,
                runtimeOwned = true,
                simpleLookup = true,
                customStructFromAbi = "timeSpanFromAbi",
                customStructCopyTo = "copyTimeSpanTo",
            ),
            MappedTypeExpectation(
                "Windows.Foundation.HResult",
                KotlinProjectionAbiValueKind.Struct,
                runtimeOwned = true,
                simpleLookup = true,
                customStructFromAbi = "hResultFromAbi",
                customStructCopyTo = "copyHResultTo",
            ),
            MappedTypeExpectation(
                "Windows.UI.Xaml.Interop.TypeName",
                KotlinProjectionAbiValueKind.Struct,
                runtimeOwned = true,
                simpleLookup = true,
                customStructFromAbi = "typeNameFromAbi",
                customStructCopyTo = "copyTypeNameTo",
            ),
            MappedTypeExpectation(
                "Windows.Foundation.IReference",
                KotlinProjectionAbiValueKind.Reference,
                simpleLookup = true,
            ),
            MappedTypeExpectation(
                "Windows.Foundation.EventHandler",
                null,
                runtimeOwned = true,
                runtimeOwnedPublicDeclaration = true,
                simpleLookup = true,
            ),
            MappedTypeExpectation(
                "Windows.Foundation.TypedEventHandler",
                null,
                runtimeOwned = true,
                runtimeOwnedPublicDeclaration = true,
                simpleLookup = true,
            ),
            MappedTypeExpectation(
                "Windows.Foundation.IStringable",
                null,
                runtimeOwned = true,
                runtimeOwnedPublicDeclaration = true,
                simpleLookup = true,
            ),
            MappedTypeExpectation(
                "Windows.Foundation.IPropertyValue",
                KotlinProjectionAbiValueKind.PropertyValue,
                runtimeOwned = true,
                simpleLookup = true,
            ),
            MappedTypeExpectation(
                "Windows.Foundation.Collections.IVector",
                KotlinProjectionAbiValueKind.MappedVector,
                mutableCollectionKind = KotlinProjectionMutableCollectionKind.Vector,
            ),
            MappedTypeExpectation(
                "Windows.Foundation.Collections.IMapView",
                KotlinProjectionAbiValueKind.MappedMapView,
                readOnlyCollectionKind = KotlinProjectionReadOnlyCollectionKind.MapView,
            ),
            MappedTypeExpectation(
                "Microsoft.UI.Xaml.Interop.IBindableVector",
                KotlinProjectionAbiValueKind.MappedBindableVector,
                runtimeOwned = true,
                mutableCollectionKind = KotlinProjectionMutableCollectionKind.Vector,
            ),
            MappedTypeExpectation(
                "Microsoft.UI.Xaml.Data.INotifyPropertyChanged",
                KotlinProjectionAbiValueKind.ProjectedInterface,
                runtimeOwned = true,
                runtimeOwnedPublicDeclaration = true,
                customObjectFromAbi = "objectFromAbi",
                customObjectTypeHandle = "microsoft.ui.xaml.data.INotifyPropertyChanged",
            ),
            MappedTypeExpectation(
                "Microsoft.UI.Xaml.IXamlServiceProvider",
                KotlinProjectionAbiValueKind.ProjectedInterface,
                runtimeOwned = true,
                runtimeOwnedPublicDeclaration = true,
                customObjectFromAbi = "objectFromAbi",
                customObjectTypeHandle = "microsoft.ui.xaml.IXamlServiceProvider",
            ),
            MappedTypeExpectation(
                "Microsoft.UI.Xaml.Data.PropertyChangedEventArgs",
                KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
                runtimeOwned = true,
                runtimeOwnedPublicDeclaration = true,
                customObjectFromAbi = "objectFromAbi",
                customObjectTypeHandle = "microsoft.ui.xaml.data.PropertyChangedEventArgs",
            ),
            MappedTypeExpectation(
                "Microsoft.UI.Xaml.Data.PropertyChangedEventHandler",
                null,
                runtimeOwned = true,
                runtimeOwnedPublicDeclaration = true,
            ),
            MappedTypeExpectation(
                "Microsoft.UI.Xaml.Data.DataErrorsChangedEventHandler",
                null,
                runtimeOwned = true,
                runtimeOwnedPublicDeclaration = true,
            ),
            MappedTypeExpectation(
                "Microsoft.UI.Xaml.Input.ICommand",
                KotlinProjectionAbiValueKind.ProjectedInterface,
                runtimeOwned = true,
                runtimeOwnedPublicDeclaration = true,
                customObjectFromAbi = "objectFromAbi",
                customObjectTypeHandle = "microsoft.ui.xaml.input.ICommand",
            ),
            MappedTypeExpectation(
                "Windows.UI.Xaml.Interop.IBindableVectorView",
                KotlinProjectionAbiValueKind.MappedBindableVectorView,
                runtimeOwned = true,
                readOnlyCollectionKind = KotlinProjectionReadOnlyCollectionKind.VectorView,
            ),
            MappedTypeExpectation(
                "Windows.UI.Xaml.Interop.NotifyCollectionChangedEventArgs",
                KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
                runtimeOwned = true,
                runtimeOwnedPublicDeclaration = true,
                customObjectFromAbi = "objectFromAbi",
                customObjectTypeHandle = "windows.ui.xaml.interop.NotifyCollectionChangedEventArgs",
            ),
            MappedTypeExpectation(
                "Windows.UI.Xaml.Interop.NotifyCollectionChangedEventHandler",
                null,
                runtimeOwnedPublicDeclaration = true,
            ),
        ).forEach { expected ->
            val mappedType = mappedTypeByAbiName(expected.abiName)

            assertNotNull(expected.abiName, mappedType)
            assertEquals(expected.abiName, expected.abiKind, mappedType!!.abiValueKind)
            assertEquals(expected.abiName, expected.runtimeOwned, mappedType.isRuntimeOwnedProjection())
            assertEquals(expected.abiName, expected.runtimeOwnedPublicDeclaration, mappedType.runtimeOwnedPublicDeclaration)
            assertEquals(expected.abiName, expected.simpleLookup, mappedType.simpleAbiLookup)
            assertEquals(expected.abiName, expected.customStructFromAbi, mappedType.customStructAbi?.fromAbiFunctionName)
            assertEquals(expected.abiName, expected.customStructCopyTo, mappedType.customStructAbi?.copyToFunctionName)
            assertEquals(expected.abiName, expected.customObjectFromAbi, mappedType.customObjectAbi?.fromAbiFunctionName)
            assertEquals(expected.abiName, expected.customObjectTypeHandle, mappedType.customObjectAbi?.typeHandleName)
            assertEquals(expected.abiName, expected.readOnlyCollectionKind, mappedType.readOnlyCollectionKind)
            assertEquals(expected.abiName, expected.mutableCollectionKind, mappedType.mutableCollectionKind)
        }

        val planner = KotlinProjectionPlanner()

        assertEquals(
            KotlinProjectionAbiValueKind.String,
            planner.classifyAbiTypeBinding(
                typeName = "String",
                currentNamespace = "Sample.Foundation",
                typesByQualifiedName = emptyMap(),
            ).kind,
        )
        assertEquals(
            KotlinProjectionAbiValueKind.GuidValue,
            planner.classifyAbiTypeBinding(
                typeName = "Guid",
                currentNamespace = "Sample.Foundation",
                typesByQualifiedName = emptyMap(),
            ).kind,
        )
    }

    @Test
    fun planner_resolves_namespace_relative_mapped_abi_types() {
        val iterable = WinRTTypeDefinition(
            namespace = "Windows.Foundation.Collections",
            name = "IIterable",
            kind = WinRTTypeKind.Interface,
            genericParameters = listOf(WinRTGenericParameterDefinition("T0", 0)),
            iid = Guid("faa585ea-6214-4217-afda-7f46de5869b3"),
        )
        val typesByQualifiedName = mapOf(iterable.qualifiedName to iterable)

        val binding = KotlinProjectionPlanner().classifyAbiTypeBinding(
            typeName = "IIterable<String>",
            currentNamespace = "Windows.Foundation.Collections",
            typesByQualifiedName = typesByQualifiedName,
        )

        assertEquals(KotlinProjectionAbiValueKind.MappedIterable, binding.kind)
        assertEquals("Windows.Foundation.Collections.IIterable", binding.resolvedTypeName)
        assertEquals(KotlinProjectionAbiValueKind.String, binding.typeArguments.single().kind)
    }

    @Test
    fun planner_keeps_missing_winappsdk_redirect_targets_on_original_abi_names() {
        val compositor = WinRTTypeDefinition(
            namespace = "Windows.UI.Composition",
            name = "Compositor",
            kind = WinRTTypeKind.RuntimeClass,
            methods = listOf(
                WinRTMethodDefinition(
                    name = "CreateTargetForCurrentView",
                    returnTypeName = "Windows.UI.Composition.CompositionTarget",
                ),
            ),
        )
        val compositionTarget = WinRTTypeDefinition(
            namespace = "Windows.UI.Composition",
            name = "CompositionTarget",
            kind = WinRTTypeKind.RuntimeClass,
        )
        val typesByQualifiedName = mapOf(
            compositor.qualifiedName to compositor,
            compositionTarget.qualifiedName to compositionTarget,
        )

        val binding = KotlinProjectionPlanner(useWinUIXamlTypeRedirects = true).classifyAbiTypeBinding(
            typeName = "Windows.UI.Composition.CompositionTarget",
            currentNamespace = "Windows.UI.Composition",
            typesByQualifiedName = typesByQualifiedName,
        )

        assertEquals(KotlinProjectionAbiValueKind.ProjectedRuntimeClass, binding.kind)
        assertEquals("Windows.UI.Composition.CompositionTarget", binding.resolvedTypeName)
    }

    @Test
    fun generator_keeps_windows_composition_projection_separate_from_microsoft_composition() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.UI.Composition",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.UI.Composition",
                            name = "ICompositionObject",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.UI.Composition",
                            name = "CompositionObject",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Windows.UI.Composition.ICompositionObject",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.UI.Composition.ICompositionObject",
                                    isDefault = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.UI.Composition",
                            name = "ICompositor",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateTarget",
                                    returnTypeName = "Windows.UI.Composition.CompositionTarget",
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.UI.Composition",
                            name = "CompositionTarget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Windows.UI.Composition.ICompositionObject",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.UI.Composition.ICompositionObject",
                                    isDefault = true,
                                ),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Composition",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "ICompositionObject",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "CompositionObject",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Composition.ICompositionObject",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Microsoft.UI.Composition.ICompositionObject",
                                    isDefault = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "CompositionTarget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Composition.ICompositionObject",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Microsoft.UI.Composition.ICompositionObject",
                                    isDefault = true,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath }
        val windowsCompositionObject = filesByName.getValue("windows/ui/composition/CompositionObject.kt").contents
        val windowsCompositor = filesByName.getValue("windows/ui/composition/ICompositor.kt").contents

        assertFalse(windowsCompositionObject, windowsCompositionObject.contains("microsoft.ui.composition"))
        assertFalse(windowsCompositor, windowsCompositor.contains("microsoft.ui.composition"))
        assertTrue(windowsCompositionObject, windowsCompositionObject.contains("ICompositionObject {"))
        assertTrue(windowsCompositor, windowsCompositor.contains("CompositionTarget"))
    }

    @Test
    fun generator_emits_projection_registrar_compiler_input() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            baseTypeName = "Sample.Foundation.WidgetBase",
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetStatus",
                            kind = WinRTTypeKind.Enum,
                            baseTypeName = "System.Enum",
                            enumUnderlyingType = WinRTIntegralType.Int32,
                            enumMembers = listOf(WinRTEnumMemberDefinition("Ready", 0u)),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetPoint",
                            kind = WinRTTypeKind.Struct,
                            baseTypeName = "System.ValueType",
                            fields = listOf(WinRTFieldDefinition("X", "Int32")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }

        val registrar = filesByName.getValue("projection-registrar.tsv").contents
        val manifest = filesByName.getValue("compiler-support.tsv").contents
        val widget = filesByName.getValue("Widget.kt").contents

        val expectedKinds = mapOf(
            "IWidget" to "Interface", "Widget" to "RuntimeClass", "WidgetStatus" to "Enum",
            "WidgetPoint" to "Struct", "WidgetHandler" to "Delegate",
        )
        for ((name, kind) in expectedKinds) {
            val declaration = filesByName.getValue("$name.kt").contents
            val identity = declaration.substringAfter("@WinRTMetadataType(").substringBefore(")")
            assertTrue(declaration, identity.contains("name = \"Sample.Foundation.$name\""))
            assertTrue(declaration, identity.contains("kind = WinRTMetadataType.Kind.$kind"))
        }
        val signature = filesByName.getValue("IWidget.kt").contents
            .substringAfter("guidSignature = \"").substringBefore('"')
        assertTrue(signature, signature.equals("{11111111-2222-3333-4444-555555555555}", ignoreCase = true))

        assertFalse(filesByName.containsKey("WinRTProjectionRegistrar.kt"))
        assertTrue(registrar, registrar.contains("kotlinClassName\tprojectedTypeName\tkind\tbaseTypeName\tmetadataClassName\tinterfaceIid\tguidSignature"))
        assertTrue(registrar, registrar.contains("sample.foundation.IWidget\tSample.Foundation.IWidget\tInterface\t\tsample.foundation.IWidget.Metadata\t11111111-2222-3333-4444-555555555555\t{11111111-2222-3333-4444-555555555555}"))
        assertTrue(registrar, registrar.contains("sample.foundation.Widget\tSample.Foundation.Widget\tRuntimeClass\tSample.Foundation.WidgetBase\tsample.foundation.Widget.Metadata\t\trc(Sample.Foundation.Widget;{11111111-2222-3333-4444-555555555555})"))
        assertTrue(registrar, registrar.contains("sample.foundation.WidgetStatus\tSample.Foundation.WidgetStatus\tEnum\tSystem.Enum\tsample.foundation.WidgetStatus.Metadata\t\tenum(Sample.Foundation.WidgetStatus;i4)"))
        assertTrue(registrar, registrar.contains("sample.foundation.WidgetPoint\tSample.Foundation.WidgetPoint\tStruct\tSystem.ValueType\tsample.foundation.WidgetPoint.Metadata\t\tstruct(Sample.Foundation.WidgetPoint;i4)"))
        assertTrue(registrar, registrar.contains("sample.foundation.WidgetHandler\tSample.Foundation.WidgetHandler\tDelegate\t\tsample.foundation.WidgetHandler.Metadata\t22222222-3333-4444-5555-666666666666\tdelegate({22222222-3333-4444-5555-666666666666})"))
        assertTrue(manifest, manifest.contains("projection-registrar\tio.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic\tprojection-registrar.tsv\t5"))
        assertTrue(widget, widget.contains("WinRTProjectionSupportIntrinsic.ensureInitialized()"))
        filesByName.values
            .filter { file -> file.relativePath.contains("/projections/support/") }
            .forEach { file ->
                assertFalse(file.relativePath, file.contents.contains("cswinrt", ignoreCase = true))
            }
    }

    @Test
    fun open_definitions_retain_winmd_arity_without_a_closed_signature_or_registrar() {
        val ns = "Sample.Bridge"
        val pair = WinRTTypeDefinition(
            ns, "IPair", WinRTTypeKind.Interface,
            iid = Guid("21111111-2222-3333-4444-555555555555"),
            genericParameterCount = 2,
        )
        val callback = WinRTTypeDefinition(
            ns, "Callback", WinRTTypeKind.Delegate,
            iid = Guid("31111111-2222-3333-4444-555555555555"),
            genericParameterCount = 1,
            methods = listOf(WinRTMethodDefinition("Invoke", "Unit", listOf(WinRTParameterDefinition("arg", "T0")))),
        )
        val files = KotlinProjectionGenerator(emitSupportFiles = false)
            .generate(WinRTMetadataModel(namespaces = listOf(WinRTNamespace(ns, listOf(pair, callback)))))
        for ((file, name) in mapOf("IPair" to "IPair`2", "Callback" to "Callback`1")) {
            val source = files.single { it.relativePath.endsWith("/$file.kt") }.contents
            assertTrue(source, source.substringAfter("@WinRTMetadataType(").substringBefore(")")
                .contains("name = \"Sample.Bridge.$name\""))
        }
    }

    @Test
    fun generator_omits_suppressed_authored_types_from_projection_registrar_compiler_input() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "AuthoredWidget",
                            kind = WinRTTypeKind.RuntimeClass,
                            baseTypeName = "Sample.Foundation.WidgetBase",
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ProjectedWidget",
                            kind = WinRTTypeKind.RuntimeClass,
                            baseTypeName = "Sample.Foundation.WidgetBase",
                        ),
                    ),
                ),
            ),
        )

        val registrar = KotlinProjectionGenerator(
            emitSupportFiles = true,
            suppressedProjectionTypeNames = setOf("Sample.Foundation.AuthoredWidget"),
        )
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("projection-registrar.tsv")
            .contents

        assertFalse(registrar, registrar.contains("AuthoredWidget"))
        assertTrue(registrar, registrar.contains("sample.foundation.ProjectedWidget\tSample.Foundation.ProjectedWidget\tRuntimeClass\tSample.Foundation.WidgetBase\tsample.foundation.ProjectedWidget.Metadata"))
    }

    @Test
    fun generator_excludes_dependency_owned_types_from_type_shape_descriptors() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "DependencyOwnedWidget",
                            kind = WinRTTypeKind.RuntimeClass,
                            iid = Guid("11111111-2222-3333-4444-555555555601"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "LocalWidget",
                            kind = WinRTTypeKind.RuntimeClass,
                            iid = Guid("11111111-2222-3333-4444-555555555602"),
                        ),
                    ),
                ),
            ),
        )

        val typeShapeDescriptors = KotlinProjectionGenerator(
            emitSupportFiles = true,
            suppressedProjectionTypeNames = setOf("Sample.Foundation.DependencyOwnedWidget"),
        )
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("type-shape-descriptors.tsv")
            .contents

        assertFalse(typeShapeDescriptors, typeShapeDescriptors.contains("Sample.Foundation.DependencyOwnedWidget"))
        assertTrue(typeShapeDescriptors, typeShapeDescriptors.contains("Sample.Foundation.LocalWidget"))
    }

    @Test
    fun generator_records_large_projection_registrar_as_compiler_input() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = (0 until 130).map { index ->
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget$index",
                            kind = WinRTTypeKind.RuntimeClass,
                        )
                    },
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }

        val registrar = filesByName.getValue("projection-registrar.tsv").contents
        val manifest = filesByName.getValue("compiler-support.tsv").contents

        assertFalse(filesByName.containsKey("WinRTProjectionRegistrar.kt"))
        assertEquals(131, registrar.lineSequence().count { it.isNotBlank() })
        assertTrue(registrar, registrar.contains("sample.foundation.Widget0\tSample.Foundation.Widget0\tRuntimeClass\t\tsample.foundation.Widget0.Metadata\t"))
        assertTrue(registrar, registrar.contains("sample.foundation.Widget129\tSample.Foundation.Widget129\tRuntimeClass\t\tsample.foundation.Widget129.Metadata\t"))
        assertTrue(manifest, manifest.contains("projection-registrar\tio.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic\tprojection-registrar.tsv\t130"))
    }
}
