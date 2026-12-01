package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class RuntimeClassProjectionCacheTest {
    // CsWinRT Runtime2 caches marshalling info by runtime class name. These tests
    // cover Kotlin's later-registration adaptation, plus the existing factory priority.
    @Test
    fun invalidation_during_resolution_cannot_republish_an_old_generation() {
        val cache = MetadataResolutionCache<String, Any>()
        val old = Any()
        val current = Any()
        assertSame(old, cache.getOrResolve("type") {
            cache.invalidate()
            assertSame(current, cache.getOrResolve("type") { current })
            old
        })
        assertSame(current, cache.getOrResolve("type") { error("Current resolution was lost") })
    }

    // C++/WinRT publishes resolved metadata once. Kotlin's dynamic generation
    // must also preserve a reentrant winner and must not cache unresolved names.
    @Test
    fun a_reentrant_publisher_wins_and_misses_remain_resolvable() {
        val cache = MetadataResolutionCache<String, Any>()
        assertNull(cache.getOrResolve("type") { null })
        val winner = Any()
        assertSame(winner, cache.getOrResolve("type") {
            assertSame(winner, cache.getOrResolve("type") { winner })
            Any()
        })
        assertSame(winner, cache.getOrResolve("type") { error("Cached winner was lost") })
    }

    @Test
    fun later_runtime_class_factory_takes_precedence_over_a_cached_value_plan() {
        if (!PlatformRuntime.isWindows) return
        ComWrappersSupport.clearRegistriesForTests()
        val name = WinRTReferenceTypeNames.boxedReference("Int32")
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(ValueBoxingInterop.createReferenceInterfaceDefinition(IID.NullableInt, 42)),
            defaultInterfaceId = IID.NullableInt,
            runtimeClassName = name,
        ).use { host ->
            assertEquals(42, projectOwned(host))
            assertEquals(42, projectOwned(host))
            ComWrappersSupport.registerRuntimeClassFactory(name) { it }
            (projectOwned(host) as IInspectableReference).use { reference ->
                assertEquals(name, reference.getRuntimeClassName())
            }
        }
        ComWrappersSupport.clearRegistriesForTests()
    }

    @Test
    fun borrowed_erased_scalar_releases_the_queried_reference_and_honors_late_factory() {
        // The C++ consumer borrows the object and owns the reference returned by as<IReference<T>>.
        // Kotlin's registered projection factory has precedence over built-in unboxing.
        if (!PlatformRuntime.isWindows) return
        ComWrappersSupport.clearRegistriesForTests()
        try {
            val name = WinRTReferenceTypeNames.boxedReference("Int32")
            var value = 47
            var result = KnownHResults.S_OK
            val type = WinRTInspectableInterfaceDefinition(
                interfaceId = IID.NullableInt,
                methods = listOf(WinRTInspectableMethodDefinition(
                    signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                ) { out ->
                    PlatformAbi.writeInt32(out.single() as RawAddress, value)
                    result.value
                }),
            )
            WinRTInspectableComObject(listOf(type), defaultInterfaceId = IID.NullableInt, runtimeClassName = name).use { host ->
                val pointer = host.borrowCachedInterfacePointer(IID.IInspectable)
                val baseline = kotlin.test.assertNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                assertEquals(47, WinRTObjectMarshaller.fromAbi(pointer))
                value = -81
                assertEquals(-81, WinRTObjectMarshaller.fromAbi(pointer))
                assertEquals(baseline, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                result = KnownHResults.E_ACCESSDENIED
                val failure = kotlin.test.assertFailsWith<WinRTRuntimeException> { WinRTObjectMarshaller.fromAbi(pointer) }
                assertEquals(result, failure.hResult)
                assertEquals(baseline, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                ComWrappersSupport.registerRuntimeClassFactory(name) { it }
                (WinRTObjectMarshaller.fromAbi(pointer) as IInspectableReference).use { projected ->
                    assertEquals(name, projected.getRuntimeClassName())
                }
                assertEquals(baseline, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun late_struct_registration_and_adapter_replacement_refresh_cached_projection() {
        if (!PlatformRuntime.isWindows) return
        ComWrappersSupport.clearRegistriesForTests()
        val name = WinRTReferenceTypeNames.boxedReference("Tests.CachedValue")
        assertNull(RcwProjectionFactoryRegistry.resolveDynamicProjectionPlan(name))
        registerValueAdapter(0)
        val iid = checkNotNull(ValueBoxingMetadata.descriptorForClass(CachedValue::class)?.nullableInterfaceId)
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(
                interfaceId = iid,
                methods = listOf(WinRTInspectableMethodDefinition(
                    signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                ) { arguments ->
                    PlatformAbi.writeInt32(arguments[0] as RawAddress, 7)
                    KnownHResults.S_OK.value
                }),
            )),
            defaultInterfaceId = iid,
            runtimeClassName = name,
        ).use { host ->
            assertEquals(CachedValue(7), projectOwned(host))
            registerValueAdapter(100)
            repeat(2) { assertEquals(CachedValue(107), projectOwned(host)) }
        }
        ComWrappersSupport.clearRegistriesForTests()
    }

    @Test
    fun cached_reference_array_adapter_is_refreshed_after_registration() {
        if (!PlatformRuntime.isWindows) return
        ComWrappersSupport.clearRegistriesForTests()
        registerValueAdapter(0)
        val iid = checkNotNull(ValueBoxingMetadata.descriptorForClass(CachedValue::class)?.referenceArrayInterfaceId)
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(ValueBoxingInterop.createReferenceArrayInterfaceDefinition(iid, arrayOf(CachedValue(7)))),
            defaultInterfaceId = iid,
            runtimeClassName = WinRTReferenceTypeNames.boxedReferenceArray("Tests.CachedValue"),
        ).use { host ->
            assertEquals(listOf(CachedValue(7)), (projectOwned(host) as Array<*>).toList())
            registerValueAdapter(100)
            assertEquals(listOf(CachedValue(107)), (projectOwned(host) as Array<*>).toList())
        }
        ComWrappersSupport.clearRegistriesForTests()
    }

    private fun projectOwned(host: WinRTInspectableComObject): Any? =
        host.createReference(IID.IInspectable).use { reference ->
            val pointer = reference.pointer.asRawAddress()
            WinRTPlatformApi.addRefRaw(pointer)
            ComWrappersSupport.createRcwForOwnedComObject(pointer, tryUseCache = false)
        }

    private fun registerValueAdapter(offset: Int) {
        WinRTValueBoxingRegistration.registerStruct(
            type = CachedValue::class,
            projectedTypeName = "Tests.CachedValue",
            signature = "struct(Tests.CachedValue;i4)",
            adapter = object : NativeStructAdapter<CachedValue> {
                override val layout = NativeStructLayout.sequential(NativeScalarFieldSpec("value", NativeStructScalarKind.INT32))
                override fun read(source: RawAddress) = CachedValue(PlatformAbi.readInt32(source) + offset)
                override fun write(value: CachedValue, destination: RawAddress) = PlatformAbi.writeInt32(destination, value.value)
            },
        )
    }

    private data class CachedValue(val value: Int)
}
