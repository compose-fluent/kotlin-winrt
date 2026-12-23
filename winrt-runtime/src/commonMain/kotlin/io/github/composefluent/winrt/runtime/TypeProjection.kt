package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import windows.foundation.FoundationBuiltInProjectionMappings

internal enum class WinRTTypeKind {
    Primitive,
    Metadata,
    Custom,
}

internal class ManagedTypeName(val type: KClass<*>?, val name: String, val kind: WinRTTypeKind) {
    val length = winRTStringLength(name)
    // CsWinRT TypeNameCache retains a string that is already UTF-16 and NUL-terminated.
    // Prepare Kotlin/Native's equivalent once per cache entry, not on every input call.
    val pinnedName = winRTPinString(name, length)
}

private val emptyManagedTypeName = ManagedTypeName(null, "", WinRTTypeKind.Primitive)

@OptIn(ExperimentalAtomicApi::class)
private object ManagedTypeNameCache {
    class Generation {
        val names = ConcurrentCacheMap<KClass<*>, ManagedTypeName>()

        // Publish the immutable key and classification together. A lookup racing
        // registration can only publish into the generation it already captured.
        @kotlin.concurrent.Volatile
        var recent: ManagedTypeName? = null
    }

    // Do not initialize TypeProjection's ABI layout or an OS-backed map on registration.
    private val entries = AtomicReference<Generation?>(null)

    fun current(): Generation? = entries.load()

    fun install(): Generation {
        // Publish only an empty generation. A racing registration can detach
        // either winner before classification, just as it can after current().
        val candidate = Generation()
        return entries.compareAndExchange(null, candidate) ?: candidate
    }

    fun invalidate() {
        // Replace, rather than clear: a classification already in progress must not
        // repopulate the new generation with metadata from before registration.
        entries.store(null)
    }
}

internal fun invalidateTypeProjectionNameCache() = ManagedTypeNameCache.invalidate()

@WindowsRuntimeType("struct(Windows.UI.Xaml.Interop.TypeName;string;enum(Windows.UI.Xaml.Interop.TypeKind;i4))")
internal object TypeProjection {
    val LAYOUT: NativeStructLayout =
        NativeStructLayout.sequential(
            NativeScalarFieldSpec("name", NativeStructScalarKind.ADDRESS),
            NativeScalarFieldSpec("kind", NativeStructScalarKind.INT32),
        )

    // CsWinRT 3 ABI.System.Type accesses its Name/Kind fields directly. Resolve our
    // immutable layout once, without field-name lookups on each ABI call.
    private val nameOffsetBytes = LAYOUT.field("name").offsetBytes
    private val kindOffsetBytes = LAYOUT.field("kind").offsetBytes

    internal fun resolveManagedTypeName(value: KClass<*>?): ManagedTypeName {
        if (value == null) {
            return emptyManagedTypeName
        }
        // CsWinRT 3 ABI.System.TypeMarshaller caches ManagedTypeReference (name/kind).
        // Native scratch frames and the strong string root remain scoped to each ABI call.
        val cache = ManagedTypeNameCache.current()
        val recent = cache?.recent
        val reference = if (recent != null && recent.type === value) recent else lookupManagedTypeName(cache, value)
        if (FeatureSwitches.traceCcw) traceManagedTypeName(value, reference)
        return reference
    }

    private fun lookupManagedTypeName(generation: ManagedTypeNameCache.Generation?, value: KClass<*>): ManagedTypeName {
        val cache = generation ?: ManagedTypeNameCache.install()
        val found = cache.names[value] ?: cache.names.computeIfAbsent(value, ::computeManagedTypeName)
        cache.recent = found
        return found
    }

    private fun traceManagedTypeName(value: KClass<*>, reference: ManagedTypeName) {
        println("winrt-typename: $value -> ${reference.name} (${reference.kind})")
    }

    private fun computeManagedTypeName(value: KClass<*>): ManagedTypeName {
        val intrinsic = WinRTTypeClassifier.classify(value)
        val kind =
            when {
                value == KClass::class -> WinRTTypeKind.Metadata
                isPrimitiveWinRTType(value) -> WinRTTypeKind.Primitive
                Projections.isTypeWindowsRuntimeType(value) -> WinRTTypeKind.Metadata
                else -> WinRTTypeKind.Custom
            }
        val typeName =
            if (kind == WinRTTypeKind.Custom) {
                value.qualifiedName ?: value.simpleName ?: "<anonymous>"
            } else {
                intrinsic?.canonicalRuntimeName ?: TypeNameSupport.getNameForType(value)
            }
        return ManagedTypeName(value, typeName, kind)
    }

    /** CsWinRT Type.Pinnable/GetAbi(ref) borrow the name only for the synchronous input call. */
    fun createInputMarshaler(value: KClass<*>?): WinRTProjectionMarshaler =
        resolveManagedTypeName(value).let { reference ->
            val length = reference.length
            val pinnedName = reference.pinnedName
            val kind = reference.kind
            val nameFrame = acquireScopedNativeHStringReferenceFrame(pinnedName, length)
            try {
                // CsWinRT TypeReference keeps the value and HSTRING reference in one scope.
                // Reuse this scope's ABI storage instead of borrowing a second scratch frame.
                val pointer = scopedNativeHStringReferenceScratch(nameFrame)
                PlatformAbi.writePointer(
                    pointer,
                    nameOffsetBytes,
                    scopedNativeHStringReferenceHandle(nameFrame, length),
                )
                // The Win64 TypeName has an Int32 kind followed by four padding bytes.
                PlatformAbi.writeInt64(
                    PlatformAbi.slice(pointer, kindOffsetBytes, Long.SIZE_BYTES.toLong()),
                    kind.ordinal.toLong(),
                )
                WinRTProjectionMarshaler.owned(pointer, TypeNameInputScope(nameFrame, pinnedName))
            } catch (error: Throwable) {
                try {
                    releaseInputFrame(nameFrame, pinnedName)
                } catch (cleanupError: Throwable) {
                    if (cleanupError !== error) error.addSuppressed(cleanupError)
                }
                throw error
            }
        }

    private class TypeNameInputScope(
        private val nameFrame: RawAddress,
        private var pinnedName: String?,
    ) : AutoCloseable {
        override fun close() {
            val name = pinnedName ?: return
            pinnedName = null
            releaseInputFrame(nameFrame, name)
        }
    }

    private fun releaseInputFrame(nameFrame: RawAddress, pinnedName: String) {
        try {
            winRTKeepAlive(pinnedName)
        } finally {
            releaseScopedNativeHStringReferenceFrame(nameFrame)
        }
    }

    fun copyTo(value: KClass<*>?, destination: RawAddress) {
        checkDestination(destination)
        if (value == null) {
            PlatformAbi.writePointer(destination, nameOffsetBytes, PlatformAbi.nullPointer)
            PlatformAbi.writeInt32(destination, kindOffsetBytes, WinRTTypeKind.Primitive.ordinal)
            return
        }
        val reference = resolveManagedTypeName(value)
        writeName(destination, reference.name, reference.kind)
    }

    /** Generated XAML schema can retain a closed generic identity after KClass erasure. */
    @Suppress("NOTHING_TO_INLINE")
    inline fun copyMetadataNameTo(name: String, destination: RawAddress) {
        checkDestination(destination)
        writeName(destination, name, WinRTTypeKind.Metadata)
    }

    // Validate the base before applying the nonzero field offset on Native.
    private fun checkDestination(destination: RawAddress) {
        check(!PlatformAbi.isNull(destination)) { "Cannot write a TypeName to a null pointer." }
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun writeName(destination: RawAddress, text: String, kind: WinRTTypeKind) {
        // Only the final field transfers ownership.
        PlatformAbi.writeInt32(destination, kindOffsetBytes, kind.ordinal)
        writeOwnedHString(PlatformAbi.slice(destination, nameOffsetBytes, NativeStructScalarKind.ADDRESS.sizeBytes), text)
    }

    fun fromAbi(source: RawAddress): KClass<*>? = TypeNameSupport.findKClassByAbiName(readName(source))

    fun disposeAbi(source: RawAddress) {
        val name = readName(source)
        if (!PlatformAbi.isNull(name)) WinRTPlatformApi.windowsDeleteStringRaw(name)
    }

    private fun readName(source: RawAddress): RawAddress =
        PlatformAbi.readPointer(PlatformAbi.slice(source, nameOffsetBytes, NativeStructScalarKind.ADDRESS.sizeBytes))
}

internal object WinRTBuiltInProjectionMappings {
    fun register() {
        registerAlwaysOnMappings()
        if (!FeatureSwitches.enableDefaultCustomTypeMappings) {
            return
        }

        CommonWinRTBuiltInProjectionMappings.register()
        FoundationBuiltInProjectionMappings.register()
        XamlSystemProjectionMappings.register()
    }

    private fun registerAlwaysOnMappings() {
        Projections.registerAbiMapping(
            type = KClass::class,
            projectedTypeName = "Windows.UI.Xaml.Interop.TypeName",
            helperType = TypeProjection::class,
            signature = "struct(Windows.UI.Xaml.Interop.TypeName;string;enum(Windows.UI.Xaml.Interop.TypeKind;i4))",
            boxedName = WinRTReferenceTypeNames.boxedReference("Windows.UI.Xaml.Interop.TypeName"),
        )
        TypeNameSupport.registerReferenceArrayType(
            elementType = KClass::class,
            arrayType = emptyArray<KClass<*>>()::class,
        )
    }

}
