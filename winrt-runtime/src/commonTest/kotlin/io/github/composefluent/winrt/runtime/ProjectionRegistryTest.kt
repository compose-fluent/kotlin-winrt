package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.projections.support.FallbackIndexedRuntimeClass
import io.github.composefluent.winrt.projections.support.GeneratedRegistrarRuntimeClass
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlin.jvm.JvmInline
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Instant
import windows.foundation.EventRegistrationToken
import windows.foundation.IClosableProjection

class ProjectionRegistryTest {
    @Test
    fun concurrent_first_lookups_see_completed_foundation_mappings() = runBlocking {
        val expected = "Windows.Foundation.IClosable"
        suspend fun readTogether(lookup: () -> String?) = coroutineScope {
            val start = CompletableDeferred<Unit>()
            val readers = List(4) {
                async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                    start.await()
                    lookup()
                }
            }
            start.complete(Unit)
            assertEquals(List(readers.size) { expected }, readers.awaitAll())
        }

        try {
            readTogether { TypeNameSupport.getNameForType(AutoCloseable::class) }
            repeat(8) {
                WinRTTypeRegistry.clearForTests()
                readTogether { Projections.findCustomAbiTypeNameForType(AutoCloseable::class) }
            }
        } finally {
            Projections.clearRegistriesForTests()
        }
    }

    @Test
    fun borrowed_type_name_input_survives_reentry_and_reports_hresult() {
        if (!PlatformRuntime.isWindows) return
        val iid = guidOf("d24d9e7e-95b9-4488-b793-6b391a36f125")
        val names = mutableListOf<Pair<String, Int>>()
        var hr = KnownHResults.S_OK
        lateinit var invoke: (KClass<*>?) -> Unit
        val setter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            val input = args.single() as RawAddress
            fun snapshot() = NativeStringMarshaller.fromAbi(PlatformAbi.readPointer(input)) to
                PlatformAbi.readInt32(PlatformAbi.slice(input, 8L, 4L))
            names += snapshot()
            if (names.size == 1) {
                invoke(String::class)
                names += snapshot()
            }
            hr.value
        }
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(iid, listOf(setter))),
        ).use { host ->
            host.createReference(iid).use { reference ->
                invoke = { type ->
                    reference.comPtr.withCallPointer { pointer ->
                        WinRTSystemProjectionMarshalers.putBorrowedTypeName(pointer, 6, type)
                    }
                }
                invoke(Int::class)
                invoke(null)
                hr = KnownHResults.E_FAIL
                assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { invoke(Int::class) }.hResult)
                assertEquals(listOf("Int32" to 0, "String" to 1, "Int32" to 0, "" to 0, "Int32" to 0), names)
            }
        }
    }

    @Test
    fun owned_type_name_getter_projects_its_output_and_propagates_a_failed_hresult() {
        if (!PlatformRuntime.isWindows) return
        val iid = guidOf("49a13a6b-cd8e-4310-a041-7fa8871f4a16")
        var result: kotlin.reflect.KClass<*>? = String::class
        var hr = KnownHResults.S_OK
        val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            WinRTSystemProjectionMarshalers.copyTypeNameTo(result, args.single() as RawAddress)
            hr.value
        }
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(iid, listOf(getter))),
        ).use { host ->
            host.createReference(iid).use { reference ->
                fun read() = reference.comPtr.withCallPointer { pointer ->
                    WinRTSystemProjectionMarshalers.getOwnedTypeName(pointer, 6)
                }
                assertEquals(String::class, read())
                result = null
                assertNull(read())
                result = Int::class
                hr = KnownHResults.E_FAIL
                assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { read() }.hResult)
                hr = KnownHResults.S_OK
                assertEquals(Int::class, read())
            }
        }
    }

    @Test
    fun built_in_runtime_factories_register_once_and_rebuild_after_test_reset() {
        val closableType = WinRTTypeHandle("Windows.Foundation.IClosable", IID.IDisposable)
        try {
            ComWrappersSupport.clearRegistriesForTests()
            assertNotNull(RcwProjectionFactoryRegistry.resolveRuntimeClassFactory(closableType, runtimeClassName = null))

            RcwProjectionFactoryRegistry.clearForTests()
            WinRTBuiltInProjectionRuntimeHooks.ensureRegistered()
            assertNull(RcwProjectionFactoryRegistry.resolveRuntimeClassFactory(closableType, runtimeClassName = null))

            ComWrappersSupport.clearRegistriesForTests()
            assertNotNull(RcwProjectionFactoryRegistry.resolveRuntimeClassFactory(closableType, runtimeClassName = null))
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun projections_registry_round_trips_custom_mappings_and_runtime_class_defaults() {
        ComWrappersSupport.clearRegistriesForTests()
        registerTestTypeDescriptors()
        val defaultInterfaceId = Guid("11111111-1111-1111-1111-111111111111")

        assertTrue(
            Projections.registerCustomAbiTypeMapping(
                publicType = SampleMappedType::class,
                helperType = SampleMappedTypeHelper::class,
                abiTypeName = "Contoso.IMappedType",
            ),
        )
        assertTrue(
            Projections.registerCustomAbiTypeMapping(
                publicType = SampleRuntimeClass::class,
                helperType = SampleRuntimeClassHelper::class,
                abiTypeName = "Contoso.SampleRuntimeClass",
                isRuntimeClass = true,
            ),
        )
        assertTrue(
            Projections.registerDefaultInterfaceType(
                runtimeClass = SampleRuntimeClass::class,
                defaultInterface = SampleDefaultInterface::class,
                defaultInterfaceId = defaultInterfaceId,
            ),
        )

        assertEquals(SampleMappedTypeHelper::class, Projections.findCustomHelperTypeMapping(SampleMappedType::class))
        assertEquals(SampleMappedType::class, Projections.findCustomPublicTypeForAbiType(SampleMappedTypeHelper::class))
        assertEquals(SampleMappedType::class, Projections.findCustomKClassForAbiTypeName("Contoso.IMappedType"))
        assertEquals("Contoso.IMappedType", Projections.findCustomAbiTypeNameForType(SampleMappedType::class))
        assertEquals(SampleDefaultInterface::class, Projections.tryGetDefaultInterfaceTypeForRuntimeClassType(SampleRuntimeClass::class))
        assertEquals(defaultInterfaceId, GuidGenerator.getIID(SampleRuntimeClass::class))
        assertTrue(Projections.isTypeWindowsRuntimeType(SampleRuntimeClass::class))
        assertFalse(Projections.isTypeWindowsRuntimeType(PlainManagedType::class))
    }

    @Test
    fun helper_and_default_interface_registration_do_not_synthesize_kotlin_type_names() {
        ComWrappersSupport.clearRegistriesForTests()

        assertTrue(
            Projections.registerCustomHelperTypeMapping(
                publicType = PlainManagedType::class,
                helperType = SampleMappedTypeHelper::class,
            ),
        )
        assertTrue(
            Projections.registerDefaultInterfaceType(
                runtimeClass = PlainManagedType::class,
                defaultInterface = SampleDefaultInterface::class,
            ),
        )

        assertEquals(SampleMappedTypeHelper::class, Projections.findCustomHelperTypeMapping(PlainManagedType::class))
        assertEquals(SampleDefaultInterface::class, Projections.tryGetDefaultInterfaceTypeForRuntimeClassType(PlainManagedType::class))
        assertNull(WinRTTypeRegistry.findByClass(PlainManagedType::class))
        assertNull(WinRTTypeRegistry.findByName(PlainManagedType::class.qualifiedName ?: ""))
        assertNull(TypeNameSupport.findKClassByNameCached(PlainManagedType::class.qualifiedName ?: ""))
        assertFalse(Projections.isTypeWindowsRuntimeType(PlainManagedType::class))
    }

    @Test
    fun type_name_support_resolves_registered_projection_types_and_base_type_fallbacks() {
        ComWrappersSupport.clearRegistriesForTests()
        registerTestTypeDescriptors()

        ComWrappersSupport.registerProjectionAssembly(SampleRuntimeClass::class)
        TypeNameSupport.registerProjectionTypeBaseTypeMapping(
            mapOf("Contoso.DerivedRuntimeClass" to "Contoso.SampleRuntimeClass"),
        )

        assertEquals(SampleRuntimeClass::class, TypeNameSupport.findRcwKClassByNameCached("Contoso.SampleRuntimeClass"))
        assertEquals(SampleRuntimeClass::class, TypeNameSupport.findRcwKClassByNameCached("Contoso.DerivedRuntimeClass"))
        assertEquals(String::class, TypeNameSupport.findKClassByNameCached("String"))
        assertNull(TypeNameSupport.findRcwKClassByNameCached("Contoso.Missing"))
    }

    @Test
    fun compiler_generated_projection_type_index_registers_structured_runtime_metadata() {
        ComWrappersSupport.clearRegistriesForTests()

        registerCompilerGeneratedProjectionTypeIndex(
            kClass = SampleRuntimeClass::class,
            projectedTypeName = "Contoso.GeneratedRuntimeClass",
            kind = "RuntimeClass",
            baseTypeName = "Contoso.SampleRuntimeClass",
        )

        val typeId = WinRTTypeRegistry.findByClass(SampleRuntimeClass::class) ?: error("Generated runtime class was not registered.")
        assertEquals("Contoso.GeneratedRuntimeClass", typeId.projectedTypeName)
        assertEquals("Contoso.GeneratedRuntimeClass", typeId.runtimeClassName)
        assertTrue(typeId.isRuntimeClass)
        assertTrue(typeId.isWindowsRuntimeType)
        assertTrue(typeId.aliases.contains("Contoso.GeneratedRuntimeClass"))
        assertEquals(SampleRuntimeClass::class, TypeNameSupport.findRcwKClassByNameCached("Contoso.GeneratedRuntimeClass"))

        TypeNameSupport.registerProjectionTypeBaseTypeMapping(
            mapOf("Contoso.DerivedGeneratedRuntimeClass" to "Contoso.GeneratedRuntimeClass"),
        )
        assertEquals(SampleRuntimeClass::class, TypeNameSupport.findRcwKClassByNameCached("Contoso.DerivedGeneratedRuntimeClass"))
    }

    @Test
    fun projection_mapping_initialization_does_not_load_fixed_projection_registrar_or_resource_indexes() {
        ComWrappersSupport.clearRegistriesForTests()

        ensureProjectionMappingsRegistered()

        assertNull(WinRTTypeRegistry.findByClass(GeneratedRegistrarRuntimeClass::class))
        assertNull(TypeNameSupport.findRcwKClassByNameCached("Contoso.GeneratedRegistrarRuntimeClass"))
        assertNull(WinRTTypeRegistry.findByClass(FallbackIndexedRuntimeClass::class))
        assertNull(TypeNameSupport.findRcwKClassByNameCached("Contoso.FallbackIndexedRuntimeClass"))
    }

    @Test
    fun generated_interface_projection_registry_wraps_by_type_handle_and_type_name() {
        ComWrappersSupport.clearRegistriesForTests()
        val typeHandle = WinRTTypeHandle(
            projectedTypeName = "Contoso.IGeneratedInterface",
            interfaceId = Guid("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"),
        )
        PlatformAbi.confinedScope().use { scope ->
            val nativeReference = IUnknownReference(
                PlatformAbi.allocatePointerSlot(scope).asRawComPtr(),
                typeHandle.interfaceId,
                preventReleaseOnDispose = true,
            )
            val projected = SampleGeneratedInterfaceProjection(nativeReference)

            assertTrue(
                ComWrappersSupport.registerInterfaceProjectionFactory(typeHandle) { instance ->
                    assertSame(nativeReference, instance)
                    projected
                },
            )

            assertSame(projected, ComWrappersSupport.wrapGeneratedInterfaceProjection(typeHandle, nativeReference))
            assertSame(projected, ComWrappersSupport.wrapGeneratedInterfaceProjection(typeHandle.projectedTypeName, nativeReference))
        }
    }

    @Test
    fun type_name_support_uses_non_winrt_runtime_class_lookup_hooks() {
        ComWrappersSupport.clearRegistriesForTests()
        ComWrappersSupport.registerTypeRuntimeClassNameLookup { type ->
            if (type == PlainManagedType::class) {
                "Contoso.LookupRegisteredRuntimeClass"
            } else {
                null
            }
        }

        assertEquals(
            "Contoso.LookupRegisteredRuntimeClass",
            TypeNameSupport.getNameForType(
                PlainManagedType::class,
                setOf(TypeNameGenerationFlag.ForGetRuntimeClassName),
            ),
        )
    }

    @Test
    fun type_extensions_and_guid_generator_follow_runtime_registry_contracts() {
        ComWrappersSupport.clearRegistriesForTests()
        registerTestTypeDescriptors()

        Projections.registerCustomAbiTypeMapping(
            publicType = SampleMappedType::class,
            helperType = SampleMappedTypeHelper::class,
            abiTypeName = "Contoso.IMappedType",
        )
        Projections.registerDefaultInterfaceType(
            runtimeClass = SampleRuntimeClass::class,
            defaultInterface = SampleDefaultInterface::class,
        )

        assertEquals(SampleAnnotatedHelper::class, TypeExtensions.findHelperType(SampleAnnotatedPublicType::class))
        assertEquals(SampleMappedTypeHelper::class, TypeExtensions.findHelperType(SampleMappedType::class))
        assertEquals(Guid("11111111-1111-1111-1111-111111111111"), GuidGenerator.getGuid(SampleDefaultInterface::class))
        assertEquals(Guid("22222222-2222-2222-2222-222222222222"), GuidGenerator.getIID(SampleMappedTypeHelper::class))
        assertEquals("struct(Contoso.SampleStruct;i4;string)", GuidGenerator.getSignature(SampleStruct::class))
        assertEquals(
            "rc(Contoso.SampleRuntimeClass;{11111111-1111-1111-1111-111111111111})",
            GuidGenerator.getSignature(SampleRuntimeClass::class),
        )
        assertEquals(
            ParameterizedInterfaceId.createFromSignature("rc(Contoso.SampleRuntimeClass;{11111111-1111-1111-1111-111111111111})"),
            GuidGenerator.createIID(SampleRuntimeClass::class),
        )
        assertEquals(
            ParameterizedInterfaceId.createFromSignature(
                "pinterface({3c2925fe-8519-45c1-aa79-197b6718c1c1};string;" +
                    "rc(Contoso.SampleRuntimeClass;{11111111-1111-1111-1111-111111111111}))",
            ),
            GuidGenerator.createIID(
                WinRTCollectionInterfaceIds.iMap,
                String::class,
                SampleRuntimeClass::class,
            ),
        )
    }

    @Test
    fun generated_enum_metadata_registers_composed_signature_and_values() {
        ComWrappersSupport.clearRegistriesForTests()
        val entries = TestProjectedEnum.entries.toTypedArray()

        assertTrue(
            Projections.registerEnumType(
                type = TestProjectedEnum::class,
                projectedTypeName = "Contoso.Priority",
                signature = "enum(Contoso.Priority;i4)",
                abiValue = TestProjectedEnum::abiValue,
                enumEntries = entries,
            ),
        )

        // A later mapping can add a boxed name without replacing the enum conversion table.
        val boxedName = WinRTReferenceTypeNames.boxedReference("Contoso.Priority")
        WinRTTypeRegistry.registerMetadata(TestProjectedEnum::class, "Contoso.Priority", boxedName = boxedName)
        val registered = WinRTTypeRegistry.findByClass(TestProjectedEnum::class)
            ?: error("Projected enum was not registered.")
        assertEquals("enum(Contoso.Priority;i4)", GuidGenerator.getSignature(TestProjectedEnum::class))
        assertEquals(boxedName, registered.boxedName)
        assertEquals(entries.toList(), registered.enumEntries?.toList())
        assertEquals(2, registered.enumAbiValue?.invoke(TestProjectedEnum.High))
        assertTrue(registered.isWindowsRuntimeType)
    }

    @Test
    fun generated_enum_contracts_preserve_open_signed_and_unsigned_abi_values() {
        ComWrappersSupport.clearRegistriesForTests()
        try {
            Projections.registerInt32EnumType(
                type = TestProjectedInt32Enum::class,
                projectedTypeName = "Contoso.SignedPriority",
                signature = "enum(Contoso.SignedPriority;i4)",
                enumEntries = emptyArray(),
            )
            Projections.registerUInt32EnumType(
                type = TestProjectedUInt32Enum::class,
                projectedTypeName = "Contoso.UnsignedPriority",
                signature = "enum(Contoso.UnsignedPriority;u4)",
                enumEntries = emptyArray(),
            )

            assertEquals(
                -7,
                WinRTTypeRegistry.findByClass(TestProjectedInt32Enum::class)
                    ?.enumAbiValue
                    ?.invoke(TestProjectedInt32Enum(-7)),
            )
            assertEquals(
                -1,
                WinRTTypeRegistry.findByClass(TestProjectedUInt32Enum::class)
                    ?.enumAbiValue
                    ?.invoke(TestProjectedUInt32Enum(UInt.MAX_VALUE)),
            )
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun guid_generator_uses_registered_default_interface_signature_when_kclass_cannot_represent_it() {
        ComWrappersSupport.clearRegistriesForTests()
        WinRTTypeRegistry.register<SampleGenericRuntimeClass>(
            projectedTypeName = "Contoso.SampleGenericRuntimeClass",
            runtimeClassName = "Contoso.SampleGenericRuntimeClass",
            isRuntimeClass = true,
            isWindowsRuntimeType = true,
        )
        Projections.registerCustomAbiTypeMapping(
            publicType = SampleGenericRuntimeClass::class,
            helperType = SampleRuntimeClassHelper::class,
            abiTypeName = "Contoso.SampleGenericRuntimeClass",
            isRuntimeClass = true,
        )
        Projections.registerDefaultInterfaceTypeName(
            runtimeClassName = "Contoso.SampleGenericRuntimeClass",
            defaultInterfaceName = "Contoso.IVector<String>",
            defaultInterfaceSignature = "pinterface({aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa};string)",
        )

        assertEquals(
            "rc(Contoso.SampleGenericRuntimeClass;pinterface({aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa};string))",
            GuidGenerator.getSignature(SampleGenericRuntimeClass::class),
        )
        assertEquals(
            "Contoso.IVector<String>",
            Projections.tryGetDefaultInterfaceTypeNameForRuntimeClassName("Contoso.SampleGenericRuntimeClass"),
        )
    }

    @Test
    fun intrinsic_type_classification_is_shared_across_runtime_helpers() {
        ComWrappersSupport.clearRegistriesForTests()

        assertEquals("Int8", TypeNameSupport.getNameForType(Byte::class))
        assertEquals(UByte::class, TypeNameSupport.findKClassByNameCached("UInt8"))
        assertEquals(Byte::class, TypeNameSupport.findKClassByNameCached("Int8"))
        assertEquals(Any::class, TypeNameSupport.findKClassByNameCached("Object"))
        assertEquals(Any::class, TypeNameSupport.findKClassByNameCached("System.Object"))
        assertEquals(Any::class, TypeNameSupport.findKClassByNameCached("Any"))
        assertEquals(Char::class, WinRTTypeClassifier.resolve("Char")?.representativeType)
        assertEquals(Duration::class, WinRTTypeClassifier.resolve("System.TimeSpan")?.representativeType)
        assertEquals(Duration::class, WinRTTypeClassifier.resolve("Windows.Foundation.TimeSpan")?.representativeType)
        assertTrue(Projections.isTypeWindowsRuntimeType(Char::class))
        assertEquals("i1", GuidGenerator.getSignature(Byte::class))
        assertEquals("u1", GuidGenerator.getSignature(UByte::class))
        assertEquals("cinterface(IInspectable)", GuidGenerator.getSignature(Any::class))
    }

    @Test
    fun intrinsic_type_classifier_excludes_projection_owned_mappings() {
        ComWrappersSupport.clearRegistriesForTests()

        assertNull(WinRTTypeClassifier.classify(EventRegistrationToken::class))
        assertNull(WinRTTypeClassifier.classify(AutoCloseable::class))
        assertNull(WinRTTypeClassifier.classify(KClass::class))

        assertEquals("Windows.Foundation.EventRegistrationToken", TypeNameSupport.getNameForType(EventRegistrationToken::class))
        assertEquals("Windows.Foundation.IClosable", TypeNameSupport.getNameForType(AutoCloseable::class))
        assertEquals("Windows.UI.Xaml.Interop.TypeName", TypeNameSupport.getNameForType(KClass::class))
    }

    @Test
    fun runtime_117_system_projection_mappings_follow_reference_owner_set() {
        ComWrappersSupport.clearRegistriesForTests()

        assertEquals(DateTimeProjection::class, TypeExtensions.findHelperType(Instant::class))
        assertEquals(TimeSpanProjection::class, TypeExtensions.findHelperType(Duration::class))
        assertEquals(IClosableProjection::class, TypeExtensions.findHelperType(AutoCloseable::class))
        assertEquals(
            "Windows.Foundation.IClosable",
            WinRTTypeRegistry.findByClass(IClosableProjection::class)?.projectedTypeName,
        )
        assertNull(TypeNameSupport.findKClassByNameCached(IClosableProjection::class.typeDisplayName()))
        assertTrue(Projections.isTypeWindowsRuntimeType(KClass::class))
        assertEquals(
            WinRTReferenceTypeNames.boxedReference("Windows.UI.Xaml.Interop.TypeName"),
            WinRTValueBoxing.boxedRuntimeClassNameForType(KClass::class),
        )
        assertEquals(WinRTTypeKind.Metadata, TypeProjection.resolveManagedTypeName(KClass::class).kind)
        assertEquals(
            "Windows.Foundation.IReference`1<Int32>",
            TypeNameSupport.getNameForType(Int::class, setOf(TypeNameGenerationFlag.GenerateBoxedName)),
        )
        assertEquals(
            "Windows.Foundation.IReferenceArray`1<Int32>",
            TypeNameSupport.getNameForType(IntArray::class),
        )
    }

    @Test
    fun erased_reference_array_guard_preserves_foreign_kclass_contract() {
        // CsWinRT TypeNameSupport.cs:578–605 owns reference-array name and boxing eligibility.
        val erasedArrayType = emptyArray<Any?>()::class
        val nameFailure = IllegalStateException("Foreign KClass name failed")
        var nameReads = 0
        var failNameRead = false
        val foreignType = object : KClass<Any> by Any::class {
            override val qualifiedName: String?
                get() {
                    nameReads += 1
                    if (failNameRead) throw nameFailure
                    return "kotlin.Array"
                }

            override fun equals(other: Any?): Boolean =
                error("The array guard must not call foreign KClass.equals")
        }

        assertTrue(isErasedReferenceArrayType(foreignType, erasedArrayType))
        assertEquals(1, nameReads)

        failNameRead = true
        val failure = assertFailsWith<IllegalStateException> {
            isErasedReferenceArrayType(foreignType, erasedArrayType)
        }
        assertSame(nameFailure, failure)
        assertEquals(2, nameReads)
    }

    @Test
    fun scoped_type_name_inputs_preserve_nested_values_and_recover_after_call_failure() {
        // CsWinRT Type.Pinnable / MarshalString.Pinnable keep each name live through its call scope.
        ComWrappersSupport.clearRegistriesForTests()
        registerTestTypeDescriptors()
        try {
            val callFailure = IllegalStateException("TypeName input call failed")
            WinRTSystemProjectionMarshalers.createTypeNameInputMarshaler(String::class).use { outer ->
                assertEquals(String::class, WinRTSystemProjectionMarshalers.typeNameFromAbi(outer.abi))
                assertEquals(1, PlatformAbi.readInt32(PlatformAbi.slice(outer.abi, 8L, 4L)))
                val failure = assertFailsWith<IllegalStateException> {
                    WinRTSystemProjectionMarshalers.createTypeNameInputMarshaler(SampleStruct::class).use { inner ->
                        assertEquals("Contoso.SampleStruct", NativeStringMarshaller.fromAbi(PlatformAbi.readPointer(inner.abi)))
                        assertEquals(1, PlatformAbi.readInt32(PlatformAbi.slice(inner.abi, 8L, 4L)))
                        WinRTSystemProjectionMarshalers.createTypeNameInputMarshaler(null).use { cleared ->
                            assertTrue(PlatformAbi.isNull(PlatformAbi.readPointer(cleared.abi)))
                            assertEquals(0, PlatformAbi.readInt32(PlatformAbi.slice(cleared.abi, 8L, 4L)))
                            assertNull(WinRTSystemProjectionMarshalers.typeNameFromAbi(cleared.abi))
                            assertEquals(String::class, WinRTSystemProjectionMarshalers.typeNameFromAbi(outer.abi))
                            assertEquals(SampleStruct::class, WinRTSystemProjectionMarshalers.typeNameFromAbi(inner.abi))
                            throw callFailure
                        }
                    }
                }
                assertSame(callFailure, failure)
                WinRTSystemProjectionMarshalers.createTypeNameInputMarshaler(Int::class).use { reused ->
                    assertEquals("Int32", NativeStringMarshaller.fromAbi(PlatformAbi.readPointer(reused.abi)))
                    assertEquals(0, PlatformAbi.readInt32(PlatformAbi.slice(reused.abi, 8L, 4L)))
                    assertEquals(Int::class, WinRTSystemProjectionMarshalers.typeNameFromAbi(reused.abi))
                    assertEquals(String::class, WinRTSystemProjectionMarshalers.typeNameFromAbi(outer.abi))
                }
            }
            WinRTSystemProjectionMarshalers.createTypeNameInputMarshaler(SampleStruct::class).use { reused ->
                assertEquals(SampleStruct::class, WinRTSystemProjectionMarshalers.typeNameFromAbi(reused.abi))
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun owned_type_name_copy_outlives_the_borrowed_name_scope() {
        // CsWinRT Type.FromManaged / CopyManaged create an owned name independent of input Pinnable.
        ComWrappersSupport.clearRegistriesForTests()
        registerTestTypeDescriptors()
        try {
            PlatformAbi.confinedScope().use { scope ->
                val owned = PlatformAbi.allocateBytes(scope, 16L, 8L)
                var copied = false
                try {
                    WinRTSystemProjectionMarshalers.createTypeNameInputMarshaler(SampleStruct::class).use { borrowed ->
                        WinRTSystemProjectionMarshalers.copyTypeNameTo(
                            WinRTSystemProjectionMarshalers.typeNameFromAbi(borrowed.abi),
                            owned,
                        )
                        copied = true
                    }
                    // Reusing borrowed storage must not overwrite the independently owned HSTRING.
                    WinRTSystemProjectionMarshalers.createTypeNameInputMarshaler(Int::class).use { reused ->
                        assertEquals(Int::class, WinRTSystemProjectionMarshalers.typeNameFromAbi(reused.abi))
                        assertEquals("Contoso.SampleStruct", NativeStringMarshaller.fromAbi(PlatformAbi.readPointer(owned)))
                        assertEquals(1, PlatformAbi.readInt32(PlatformAbi.slice(owned, 8L, 4L)))
                        assertEquals(SampleStruct::class, WinRTSystemProjectionMarshalers.typeNameFromAbi(owned))
                    }
                    assertEquals(SampleStruct::class, WinRTSystemProjectionMarshalers.typeNameFromAbi(owned))
                } finally {
                    if (copied) WinRTSystemProjectionMarshalers.disposeTypeNameAbi(owned)
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun explicit_runtime_metadata_registration_backfills_runtime_type_tables() {
        ComWrappersSupport.clearRegistriesForTests()
        WinRTTypeRegistry.registerMetadata(
            type = AnnotatedStruct::class,
            projectedTypeName = "Contoso.AnnotatedStruct",
            signature = "struct(Contoso.AnnotatedStruct;i4)",
        )
        WinRTTypeRegistry.registerMetadata(
            type = AnnotatedDefaultInterface::class,
            projectedTypeName = "Contoso.AnnotatedDefaultInterface",
            iid = Guid("44444444-4444-4444-4444-444444444444"),
        )
        WinRTTypeRegistry.registerMetadata(
            type = AnnotatedRuntimeClass::class,
            projectedTypeName = "Contoso.AnnotatedRuntimeClass",
            helperType = AnnotatedRuntimeClassHelper::class,
            guid = Guid("44444444-4444-4444-4444-444444444444"),
            runtimeClassName = "Contoso.AnnotatedRuntimeClass",
            defaultInterface = AnnotatedDefaultInterface::class,
            isRuntimeClass = true,
        )

        assertTrue(Projections.isTypeWindowsRuntimeType(AnnotatedStruct::class))
        assertEquals("Contoso.AnnotatedStruct", TypeNameSupport.getNameForType(AnnotatedStruct::class))
        assertEquals("struct(Contoso.AnnotatedStruct;i4)", GuidGenerator.getSignature(AnnotatedStruct::class))

        assertEquals(AnnotatedRuntimeClassHelper::class, TypeExtensions.findHelperType(AnnotatedRuntimeClass::class))
        assertEquals(AnnotatedDefaultInterface::class, Projections.tryGetDefaultInterfaceTypeForRuntimeClassType(AnnotatedRuntimeClass::class))
        assertEquals(
            "rc(Contoso.AnnotatedRuntimeClass;{44444444-4444-4444-4444-444444444444})",
            GuidGenerator.getSignature(AnnotatedRuntimeClass::class),
        )
        assertEquals(Guid("44444444-4444-4444-4444-444444444444"), GuidGenerator.getGuid(AnnotatedDefaultInterface::class))
    }

    @Test
    fun type_name_support_resolves_boxed_reference_runtime_names_like_reference_projection() {
        ComWrappersSupport.clearRegistriesForTests()
        registerTestTypeDescriptors()
        ComWrappersSupport.registerProjectionAssembly(TestProjectedEnum::class)

        assertEquals(String::class, TypeNameSupport.findKClassByNameCached("Windows.Foundation.IReference`1<String>"))
        assertEquals(KClass::class, TypeNameSupport.findKClassByNameCached("Windows.Foundation.IReference`1<Windows.UI.Xaml.Interop.TypeName>"))
        assertEquals(Exception::class, TypeNameSupport.findKClassByNameCached("Windows.Foundation.IReference`1<Windows.Foundation.HResult>"))
        assertEquals(IntArray::class, TypeNameSupport.findKClassByNameCached("Windows.Foundation.IReferenceArray`1<Int32>"))
        assertEquals(TestProjectedEnum::class, TypeNameSupport.findKClassByNameCached("Windows.Foundation.IReference`1<Contoso.Priority>"))
        assertEquals("Contoso.Priority", TypeNameSupport.getNameForType(TestProjectedEnum::class))
    }

    private interface SampleDefaultInterface

    private interface SampleGeneratedInterface

    private class SampleRuntimeClass

    private class SampleGenericRuntimeClass

    private class SampleMappedTypeHelper

    private class SampleRuntimeClassHelper

    private class SampleMappedType

    private class SampleAnnotatedPublicType

    private class SampleAnnotatedHelper

    private class SampleStruct

    private class PlainManagedType

    private class SampleGeneratedInterfaceProjection(
        override val nativeObject: ComObjectReference,
    ) : SampleGeneratedInterface, IWinRTObject

    @WinRTGuid("44444444-4444-4444-4444-444444444444")
    private interface AnnotatedDefaultInterface

    private class AnnotatedRuntimeClassHelper

    @WindowsRuntimeType("rc(Contoso.AnnotatedRuntimeClass;{44444444-4444-4444-4444-444444444444})")
    @WindowsRuntimeHelperType(AnnotatedRuntimeClassHelper::class)
    @WinRTDefaultInterface(AnnotatedDefaultInterface::class)
    private class AnnotatedRuntimeClass

    @WindowsRuntimeType("struct(Contoso.AnnotatedStruct;i4)")
    private class AnnotatedStruct

    private enum class TestProjectedEnum(
        val abiValue: Int,
    ) {
        Low(0),
        High(2),
    }

    @JvmInline
    private value class TestProjectedInt32Enum(
        override val abiValue: Int,
    ) : WinRTInt32EnumValue

    @JvmInline
    private value class TestProjectedUInt32Enum(
        override val abiValue: UInt,
    ) : WinRTUInt32EnumValue

    private fun registerTestTypeDescriptors() {
        WinRTTypeRegistry.register<SampleDefaultInterface>(
            projectedTypeName = SampleDefaultInterface::class.qualifiedName ?: SampleDefaultInterface::class.toString(),
            guid = Guid("11111111-1111-1111-1111-111111111111"),
            iid = Guid("11111111-1111-1111-1111-111111111111"),
            isWindowsRuntimeType = true,
        )
        WinRTTypeRegistry.register<SampleRuntimeClass>(
            projectedTypeName = "Contoso.SampleRuntimeClass",
            helperType = SampleRuntimeClassHelper::class,
            defaultInterface = SampleDefaultInterface::class,
            runtimeClassName = "Contoso.SampleRuntimeClass",
            isRuntimeClass = true,
            isWindowsRuntimeType = true,
        )
        WinRTTypeRegistry.register<SampleMappedType>(
            projectedTypeName = "Contoso.IMappedType",
            helperType = SampleMappedTypeHelper::class,
            isWindowsRuntimeType = true,
        )
        WinRTTypeRegistry.register<SampleMappedTypeHelper>(
            projectedTypeName = SampleMappedTypeHelper::class.qualifiedName ?: SampleMappedTypeHelper::class.toString(),
            guid = Guid("22222222-2222-2222-2222-222222222222"),
            iid = Guid("22222222-2222-2222-2222-222222222222"),
            isWindowsRuntimeType = true,
        )
        WinRTTypeRegistry.register<SampleAnnotatedPublicType>(
            projectedTypeName = SampleAnnotatedPublicType::class.qualifiedName ?: SampleAnnotatedPublicType::class.toString(),
            helperType = SampleAnnotatedHelper::class,
            isWindowsRuntimeType = true,
        )
        WinRTTypeRegistry.register<SampleAnnotatedHelper>(
            projectedTypeName = SampleAnnotatedHelper::class.qualifiedName ?: SampleAnnotatedHelper::class.toString(),
            guid = Guid("33333333-3333-3333-3333-333333333333"),
            iid = Guid("33333333-3333-3333-3333-333333333333"),
            isWindowsRuntimeType = true,
        )
        WinRTTypeRegistry.register<SampleStruct>(
            projectedTypeName = "Contoso.SampleStruct",
            signature = "struct(Contoso.SampleStruct;i4;string)",
            isWindowsRuntimeType = true,
        )
        WinRTTypeRegistry.register<TestProjectedEnum>(
            projectedTypeName = "Contoso.Priority",
            signature = "enum(Contoso.Priority;i4)",
            enumAbiValue = { value -> value.abiValue },
            isWindowsRuntimeType = true,
        )
    }
}
