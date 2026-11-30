package io.github.composefluent.winrt.runtime

/**
 * Prepared CCW metadata for one closed delegate type and its ABI invocation entry.
 *
 * Mirrors CsWinRT code_writers.h write_delegates_interface_entries_impl: the
 * generated type supplies the descriptor and Invoke entry once, while runtime
 * code owns the augmented interface table and each instance's lifetime. Closed
 * generic adapters can instead implement the shared compatibility callback.
 */
class WinRTDelegateFactory private constructor(
    private val descriptor: WinRTDelegateDescriptor,
    private val abiEntryPoint: RawAddress?,
) {
    internal constructor(descriptor: WinRTDelegateDescriptor, abiEntryPoint: RawAddress) :
        this(descriptor, abiEntryPoint as RawAddress?)

    // Closed generic adapters implement the compatibility callback themselves.
    // Their shared factory still creates a host directly, without a per-value handle.
    internal constructor(descriptor: WinRTDelegateDescriptor) : this(descriptor, null)

    @kotlin.concurrent.Volatile
    private var prepared: WinRTDelegateCcwTemplates.CachedDefinition? = null

    fun create(managedTarget: Any): WinRTDelegateHandle = create(managedTarget, initialNativeReference = false)

    internal fun createNativeOwned(managedTarget: Any): WinRTDelegateHandle =
        create(managedTarget, initialNativeReference = true)

    // The compiler proved a fresh handle is closed immediately after exporting
    // its sole typed reference. The typed owner can receive that reference directly.
    @PublishedApi
    internal fun createTransferredReference(managedTarget: Any): WinRTDelegateReference {
        if (useCompactManagedCcwOwner) {
            preparedCompactDelegateLayout(preparedDefinition())?.let { layout ->
                return layout.createTransferredReference(managedTarget, descriptor)
            }
        }
        return create(managedTarget).use { it.createReference() }
    }

    @Suppress("UNCHECKED_CAST")
    private fun create(managedTarget: Any, initialNativeReference: Boolean): WinRTDelegateHandle = WinRTDelegateHandle(
        descriptor = descriptor,
        callback = if (abiEntryPoint == null) managedTarget as (List<Any?>) -> Any? else null,
        managedTarget = managedTarget,
        definitionTemplate = preparedDefinition(),
        initialNativeReference = initialNativeReference,
    )

    // CsWinRT's generated delegate marshaller obtains its CCW directly from
    // ComWrappers. Static entries need no compatibility handle around this host.
    // The creating call owns the initial native reference before cache publication.
    internal fun createNativeOwnedHost(managedTarget: Any): WinRTInspectableComObject {
        val definition = preparedDefinition()
        return tryAcquireRecycledScopedDelegateHost(definition, managedTarget)
            ?: createPreparedDelegateCcwHost(descriptor, managedTarget, definition, initialNativeReference = true)
    }

    internal fun preparedDefinition(): WinRTCcwDefinition {
        val cached = prepared
        // Configuration resets are test-only. Retaining the generation check
        // keeps prepared and dynamically requested definitions semantically equal.
        return if (cached != null && cached.generation === WinRTDelegateCcwTemplates.generation) cached.definition else {
            val definition = if (abiEntryPoint == null) {
                WinRTDelegateCcwTemplates.CachedDefinition(
                    WinRTDelegateCcwTemplates.generation,
                    null,
                    WinRTDelegateCcwTemplates.compatibility(descriptor),
                )
            } else {
                WinRTDelegateCcwTemplates.prepareStatic(descriptor, abiEntryPoint)
            }
            definition.also { prepared = it }.definition
        }
    }
}

internal fun createPreparedDelegateCcwHost(
    descriptor: WinRTDelegateDescriptor,
    managedTarget: Any,
    definition: WinRTCcwDefinition,
    initialNativeReference: Boolean,
): WinRTInspectableComObject = WinRTInspectableComObject(
    interfaceDefinitions = definition.interfaceDefinitions,
    hiddenInterfaceDefinitions = definition.hiddenInterfaceDefinitions,
    defaultInterfaceId = definition.defaultInterfaceId,
    runtimeClassName = descriptor.runtimeClassName ?: definition.runtimeClassName,
    managedValue = managedTarget,
    weakManagedValue = definition.supportsWeakManagedValue,
    // A first native reference already pins the target. Idle managed/tracker
    // ownership still creates weak storage through the normal root transitions.
    deferManagedWeakReference = true,
    shapeCacheKey = definition,
    initialNativeReference = initialNativeReference,
)
