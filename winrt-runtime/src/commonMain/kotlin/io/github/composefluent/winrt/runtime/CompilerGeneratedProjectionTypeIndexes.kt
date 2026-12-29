package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

/**
 * CsWinRT 3 resolves generated metadata names through its type maps and gives each projected
 * type one implementation assembly (ImplGenerator.EmitTypeForwards). Kotlin has no assembly
 * forwarding: a shared runtime must reject two distinct KClass identities for that name.
 * Custom/runtime-owned aliases remain the responsibility of WinRTTypeRegistry.
 */
internal object GeneratedProjectionTypeOwners {
    data class Owner(val type: KClass<*>, val kind: String, val base: String, val iid: Guid?)
    val lock get() = Projections.mappingRegistrationLock
    val owners = mutableMapOf<String, Owner>()
}

internal fun clearGeneratedProjectionTypeOwnersForTests() = GeneratedProjectionTypeOwners.lock.withLock {
    GeneratedProjectionTypeOwners.owners.clear()
}

@Suppress("UNCHECKED_CAST")
@InternalWinRTApi
public fun registerGeneratedProjectionTypeIndex(
    kClass: KClass<*>,
    projectedTypeName: String,
    kind: String,
    baseTypeName: String,
) {
    registerGeneratedProjectionTypeIndex(kClass, projectedTypeName, kind, baseTypeName, interfaceIid = "")
}

@Suppress("UNCHECKED_CAST")
@InternalWinRTApi
public fun registerGeneratedProjectionTypeIndex(
    kClass: KClass<*>,
    projectedTypeName: String,
    kind: String,
    baseTypeName: String,
    interfaceIid: String,
) {
    if (projectedTypeName.isBlank()) {
        return
    }
    registerResolvedGeneratedProjectionTypeIndex(
        kClass, projectedTypeName, kind, baseTypeName, interfaceIid.takeIf(String::isNotBlank)?.let(::Guid),
    )
}

// JVM indexed slots have already validated and decoded the IID for identity checks.
internal fun registerResolvedGeneratedProjectionTypeIndex(
    kClass: KClass<*>,
    projectedTypeName: String,
    kind: String,
    baseTypeName: String,
    iid: Guid?,
    defaultInterface: KClass<*>? = null,
    defaultInterfaceName: String? = null,
    defaultInterfaceSignature: String? = null,
) {
    GeneratedProjectionTypeOwners.lock.withLock {
        projectionTypeDirectory?.checkOwner(projectedTypeName, kClass, kind, baseTypeName, iid)
        val previous = GeneratedProjectionTypeOwners.owners[projectedTypeName]
        require(previous == null || (previous.type == kClass && previous.kind == kind &&
            previous.base == baseTypeName && (previous.iid == null || iid == null || previous.iid == iid))) {
            "Conflicting generated WinRT projection '$projectedTypeName': " +
                "${previous?.type} and $kClass must share one type identity and compatible metadata. " +
                "Use one projection dependency; types from different JVM class loaders are distinct."
        }
        if (previous == null || (previous.iid == null && iid != null)) {
            GeneratedProjectionTypeOwners.owners[projectedTypeName] = GeneratedProjectionTypeOwners.Owner(
                kClass, kind, baseTypeName, iid,
            )
        }
        if (previous == null && kind == "RuntimeClass" && baseTypeName.isMeaningfulProjectionBaseTypeName()) {
            TypeNameSupport.registerProjectionTypeBaseTypeMapping(mapOf(projectedTypeName to baseTypeName))
        }
        WinRTTypeRegistry.registerGenerated(
            kClass, projectedTypeName, kind, iid, defaultInterface, defaultInterfaceName, defaultInterfaceSignature,
        )
    }
}

internal fun registerCompilerGeneratedProjectionTypeIndex(
    kClass: KClass<*>,
    projectedTypeName: String,
    kind: String,
    baseTypeName: String,
) {
    registerGeneratedProjectionTypeIndex(kClass, projectedTypeName, kind, baseTypeName)
}

internal fun registerCompilerGeneratedProjectionTypeIndex(
    kClass: KClass<*>,
    projectedTypeName: String,
    kind: String,
    baseTypeName: String,
    interfaceIid: String,
) {
    registerGeneratedProjectionTypeIndex(kClass, projectedTypeName, kind, baseTypeName, interfaceIid)
}

private fun String.isMeaningfulProjectionBaseTypeName(): Boolean =
    isNotBlank() && !WinRTTypeClassifier.isObjectRuntimeName(this)

