package io.github.composefluent.winrt.runtime

/**
 * C++/WinRT implements_delegate stores a concrete capture beside its COM state.
 * The compiler supplies an immutable, reference-free payload and its static Invoke.
 * Kotlin identity is materialized only when an ABI operation requests that identity.
 * The entry point is exclusive to this payload layout, never a managed-target entry.
 */
@PublishedApi
internal class WinRTNativeCaptureFactory(
    internal val descriptor: WinRTDelegateDescriptor,
    abiEntryPoint: RawAddress,
    // Only generated static fields may retain their reference-free materializer
    // on an idle bridge. Dynamic factories can capture arbitrary managed state.
    internal val staticMaterializer: Boolean = false,
    // The compiler proves an exact, unchanged return of the sole scalar capture.
    // Zero retains the ordinary Kotlin body; this is never inferred at runtime.
    returnCaptureByteWidth: Int = 0,
    internal val materialize: (Long) -> WinRTProjectedDelegate,
) {
    init {
        require(returnCaptureByteWidth == 0 || returnCaptureByteWidth == 1 ||
            returnCaptureByteWidth == 2 || returnCaptureByteWidth == 4 || returnCaptureByteWidth == 8)
    }

    private val delegateFactory = WinRTDelegateFactory(
        descriptor,
        if (returnCaptureByteWidth == 0) abiEntryPoint
        else platformNativeCaptureReturnEntry(abiEntryPoint, returnCaptureByteWidth),
    )

    // Native retains one immutable type template, never a per-instance capture.
    @kotlin.concurrent.Volatile
    internal var platformTemplate: NativeCaptureTemplate? = null

    internal fun preparedDefinition(): WinRTCcwDefinition = delegateFactory.preparedDefinition()

    @PublishedApi
    internal fun createTransferredReference(bits: Long): WinRTDelegateReference =
        createOwnedNativeCaptureReference(this, bits)

    internal fun createHostedReference(bits: Long): WinRTDelegateReference {
        val shape = WinRTInspectableComObject.cachedShape(preparedDefinition())
        val marshalingType = if (shape.referencesAreAgile) WinRTObjectReferenceMarshalingType.Agile
            else WinRTObjectReferenceMarshalingType.Unknown
        val owned = ProjectedDelegateCcwCache.acquireNativeCaptureCallReference(this, bits).initialPrimaryReference()
        return WinRTDelegateReference.adoptPrimary(owned, descriptor, marshalingType)
    }

    internal fun runtimeClassName(definition: WinRTCcwDefinition): String? =
        descriptor.runtimeClassName ?: definition.runtimeClassName

    internal fun createNativeOwnedHost(bits: Long): WinRTInspectableComObject {
        val definition = delegateFactory.preparedDefinition()
        return tryAcquireRecycledScopedDelegateHost(definition, null, this, bits)
            ?: WinRTInspectableComObject(
                interfaceDefinitions = definition.interfaceDefinitions,
                hiddenInterfaceDefinitions = definition.hiddenInterfaceDefinitions,
                defaultInterfaceId = definition.defaultInterfaceId,
                runtimeClassName = descriptor.runtimeClassName ?: definition.runtimeClassName,
                managedValue = null,
                weakManagedValue = definition.supportsWeakManagedValue,
                deferManagedWeakReference = true,
                shapeCacheKey = definition,
                initialNativeReference = true,
                reserveNumericPayload = true,
                publishInitialInboundBinding = false,
            ).also { host ->
                try {
                    host.initializeNativeCapture(this, bits)
                } catch (failure: Throwable) {
                    host.releaseKnownLocalReference()
                    throw failure
                }
            }
    }
}

// Selection runs once per factory. The ABI leaf shares the existing host layout
// and native ownership; it must not enter Kotlin or materialize the managed SAM.
internal expect fun platformNativeCaptureReturnEntry(fallback: RawAddress, byteWidth: Int): RawAddress

/** Called only by the compiler's static payload entry, with a live incoming COM owner. */
@PublishedApi
internal inline fun winRTProjectionInboundNativeCapture(thisWord: Long): Long =
    platformReadNativeCapturePayload(thisWord)

// The generated entry owns a live CCW pointer with this fixed payload layout.
// Platform adaptation must not repeat general pointer/shape validation here.
@PublishedApi
internal expect fun platformReadNativeCapturePayload(thisWord: Long): Long

@PublishedApi
@InternalWinRTApi
internal inline fun winRTNativeCaptureFloatBits(value: Float): Long = value.toRawBits().toLong()

@PublishedApi
@InternalWinRTApi
internal inline fun winRTNativeCaptureDoubleBits(value: Double): Long = value.toRawBits()

@PublishedApi
@InternalWinRTApi
internal inline fun winRTNativeCaptureBitsFloat(bits: Long): Float = Float.fromBits(bits.toInt())

@PublishedApi
@InternalWinRTApi
internal inline fun winRTNativeCaptureBitsDouble(bits: Long): Double = Double.fromBits(bits)
