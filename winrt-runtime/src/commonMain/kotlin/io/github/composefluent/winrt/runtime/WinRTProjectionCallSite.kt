package io.github.composefluent.winrt.runtime

/** HRESULT handling is a WinMD method fact; the lowering selects the platform implementation. */
@InternalWinRTApi
enum class WinRTCallSiteHResultPolicy {
    CHECK,
    IGNORE,
    RETURN,
}

/** One projected parameter's WinMD passing semantics. */
@InternalWinRTApi
enum class WinRTCallSiteParameterDirection {
    IN,
    REF,
    OUT,
    PASS_ARRAY,
    FILL_ARRAY,
}

/** Result shapes that cannot be inferred from the typed Kotlin return alone. */
@InternalWinRTApi
enum class WinRTCallSiteResultKind {
    INFER,
    CALLER_OWNED,
}

/**
 * Marks a typed projection call-site stub. The annotation contains only WinMD facts that are not
 * represented by the Kotlin declaration. New projections leave marshaling and lifetime to IR
 * planning; sourceGenerated remains readable for older source-marshaled projection artifacts.
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.LOCAL_VARIABLE)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTProjectionCallSite(
    val hResult: WinRTCallSiteHResultPolicy = WinRTCallSiteHResultPolicy.CHECK,
    val result: WinRTCallSiteResultKind = WinRTCallSiteResultKind.INFER,
    val returnAbiType: String = "",
    /** Legacy producer compatibility: only nested ABI stubs in an already-emitted body are lowered. */
    val sourceGenerated: Boolean = false,
    /** A final generated method that calls this slot on IWinRTObject.nativeObject directly. */
    val directReceiverSlot: Int = -1,
)

/** A fixed ABI signature: borrowed RawComPtr, vtable slot, carriers, and an Int HRESULT. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTAbiCallSite

/** A sealed default-interface getter returning an owned, closed IVector or IVectorView. */
@Target(AnnotationTarget.PROPERTY_GETTER)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTVectorResultGetter(val slot: Int, val iid: String, val view: Boolean)

/** The reader provider identifies the exact closed Kotlin collection mapping used by the getter. */
@Target(AnnotationTarget.PROPERTY_GETTER)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTMappedVectorResultGetter(val slot: Int, val view: Boolean, val readerProvider: String)

/** A sealed default-interface getter returning one ABI-owned delegate pointer. */
@Target(AnnotationTarget.PROPERTY_GETTER)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTDelegateResultGetter(val slot: Int)

/** A sealed agile projection whose no-argument activation and default Int32 getter support scoped registration. */
@Target(AnnotationTarget.PROPERTY_GETTER)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTActivationInt32Getter

/** Slots returning borrowed base interfaces on this sealed Fast ABI class. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTFastAbiBaseSlots(val firstSlot: Int, val count: Int)

/** Checked scalar getter on the default interface of a Fast ABI base. */
@Target(AnnotationTarget.PROPERTY_GETTER)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTFastAbiInt32Getter(val hierarchyIndex: Int, val slot: Int)

/** A checked Int32 getter dispatched through a fixed secondary WinRT interface. */
@Target(AnnotationTarget.PROPERTY_GETTER)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTSecondaryInt32Getter(val iid: String, val slot: Int)

/**
 * Explicit references to a local typed call site's arguments, in ABI parameter order.
 * Used only as the initializer of a @WinRTProjectionCallSite local. Lowering removes this
 * marker and its vararg array; arguments must be local variables in the same function.
 */
@InternalWinRTApi
fun <T> winRTProjectionCallSiteArguments(vararg arguments: Any?): T =
    error("WinRT call-site argument marker was not lowered (${arguments.size} arguments)")

/**
 * Marks a typed projected-interface CCW entry stub. The generated declaration contains the
 * projected member invocation and WinMD parameter facts; the compiler plugin owns ABI decoding,
 * result publication, and HRESULT completion.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTProjectionInboundCallSite(
    val returnAbiType: String = "",
)

/**
 * Compiler marker that resolves one semantic inbound CallSite to its statically generated ABI
 * callback. The function reference is consumed by the compiler plugin and never reaches runtime.
 */
@InternalWinRTApi
fun winRTProjectionInboundEntryPoint(callSite: Any): RawAddress =
    error("WinRT projected-interface inbound CallSite was not lowered by the compiler plugin: $callSite")

/** Adds WinMD direction or an otherwise ambiguous WinMD ABI type to one typed parameter. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.LOCAL_VARIABLE)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTProjectionParameter(
    val direction: WinRTCallSiteParameterDirection = WinRTCallSiteParameterDirection.IN,
    val abiType: String = "",
)

/** ABI facts attached once to a generated type or closed type helper, never to each call site. */
@InternalWinRTApi
enum class WinRTProjectionAbiTypeKind {
    ENUM,
    STRUCT,
    COM_REFERENCE,
    PROJECTION,
    ARRAY,
}

@InternalWinRTApi
enum class WinRTProjectionAbiCarrier {
    ADDRESS,
    INT8,
    INT16,
    INT32,
    INT64,
    FLOAT32,
    FLOAT64,
}

@InternalWinRTApi
enum class WinRTProjectionAbiValueTransform {
    IDENTITY,
    BOOLEAN,
    UNSIGNED,
    CHAR16,
}

@InternalWinRTApi
enum class WinRTProjectionAbiReferenceKind {
    NONE,
    UNKNOWN,
    INSPECTABLE,
}

@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTProjectionAbiType(
    val name: String = "",
    val kind: WinRTProjectionAbiTypeKind,
    val carrier: WinRTProjectionAbiCarrier = WinRTProjectionAbiCarrier.ADDRESS,
    val transform: WinRTProjectionAbiValueTransform = WinRTProjectionAbiValueTransform.IDENTITY,
    val size: Int = 0,
    val alignment: Int = 0,
    val reference: WinRTProjectionAbiReferenceKind = WinRTProjectionAbiReferenceKind.NONE,
)

@InternalWinRTApi
enum class WinRTProjectionAbiCodecRole {
    TO_ABI,
    FROM_ABI,
    /** Decodes a borrowed inbound ABI value without taking ownership of its reference. */
    FROM_BORROWED_ABI,
    CREATE_MARSHALER,
    /** With DISPOSE_ABI, writes into zeroed storage that remains disposable after a partial write. */
    COPY_TO_ABI,
    COPY_FROM_ABI,
    DISPOSE_ABI,
    /** Decodes the ownership-free, at-most-eight-byte value of a closed IReference<T> from Long bits.
     * The producer call, get_Value, and Release may be fused; this codec receives no COM ownership. */
    FROM_REFERENCE_VALUE,
    INVOKE_OWNED_GETTER,
    INVOKE_BORROWED_SETTER,
}

/**
 * Input marshaler owned by a runtime reference declaration. As with CsWinRT's
 * marshalling information, the declaration selects the adapter; lowering does
 * not enumerate runtime wrapper families. Outputs still need a closed codec.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTProjectionInputAdapter(
    val abiName: String,
    val owner: String,
    val function: String,
)

@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTProjectionAbiCodec(
    val role: WinRTProjectionAbiCodecRole,
    val type: String = "",
    /** FROM_ABI consumes an owned ABI value on both normal and exceptional return. */
    val consumesOwnedAbi: Boolean = false,
    /** CREATE_MARSHALER allows a synchronous caller to hold the native IInspectable QI directly. */
    val scopedNativeInspectable: Boolean = false,
)

/** Exact WinMD enum-member bits retained on the compatibility getter for use-site folding. */
@Target(AnnotationTarget.PROPERTY_GETTER)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTEnumConstant(
    val valueBits: Long,
)

/** The primary constructor parameters are ordered caller-owned ABI outputs. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTCallerOwnedResult
