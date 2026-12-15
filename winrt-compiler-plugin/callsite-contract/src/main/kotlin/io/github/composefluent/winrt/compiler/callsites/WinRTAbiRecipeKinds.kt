package io.github.composefluent.winrt.compiler.callsites

/** Shared vocabulary for generator planning and compiler-owned fallback recipes. */
enum class WinRTProjectionCallSiteAbiCarrier {
    ADDRESS,
    INT8,
    INT16,
    INT32,
    INT64,
    FLOAT32,
    FLOAT64,
}

enum class WinRTProjectionCallSiteRecipeKind {
    VALUE,
    HSTRING,
    GUID,
    ENUM,
    STRUCT,
    COM_REFERENCE,
    ARRAY,
    PROJECTION;

    /** Inspect only the storage participating in the recipe. The two planners keep their
     * own callable and type representations and never have to copy a recipe tree. */
    inline fun requiresNativeOwnership(
        childOwnsResources: () -> Boolean,
        hasDisposer: () -> Boolean,
        fieldOwnsResources: () -> Boolean,
    ): Boolean = when (this) {
        HSTRING, COM_REFERENCE, ARRAY -> true
        ENUM, PROJECTION -> childOwnsResources()
        STRUCT -> hasDisposer() || fieldOwnsResources()
        VALUE, GUID -> false
    }
}

enum class WinRTProjectionCallSiteValueTransform {
    IDENTITY,
    BOOLEAN,
    UNSIGNED,
    CHAR16,
}

enum class WinRTProjectionCallSiteSlotDirection {
    IN,
    REF,
    OUT,
    CALLER_OUT,
    PASS_ARRAY,
    FILL_ARRAY,
    RECEIVE_ARRAY,
    RETURN;

    /** Describes the slot's native resources, independently of the number of ABI carriers. */
    fun ownership(requiresNativeOwnership: Boolean): WinRTProjectionCallSiteOwnership {
        if (!requiresNativeOwnership) return WinRTProjectionCallSiteOwnership.NONE
        return when (this) {
            IN, PASS_ARRAY -> WinRTProjectionCallSiteOwnership.BORROWED
            REF, OUT, CALLER_OUT, FILL_ARRAY, RECEIVE_ARRAY, RETURN -> WinRTProjectionCallSiteOwnership.OWNED
        }
    }
}

enum class WinRTProjectionCallSiteOwnership {
    NONE,
    BORROWED,
    OWNED,
}
