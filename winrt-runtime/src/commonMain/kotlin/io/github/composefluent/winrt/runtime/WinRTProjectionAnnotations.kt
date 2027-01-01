package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
annotation class WinRTProjectedInterface

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class ProjectedRuntimeClass(
    val defaultInterfaceProperty: String = "",
    val defaultInterface: KClass<*> = Any::class,
)

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class ObjectReferenceWrapper(
    val objectReferenceField: String,
)

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class WindowsRuntimeType(
    val guidSignature: String = "",
)

/**
 * Identity of the WinMD definition behind a generated Kotlin declaration.
 *
 * [name] preserves namespace casing and the metadata arity suffix on generic definitions
 * (for example, Windows.Foundation.IAsyncOperation`1). It is independent of the projected
 * Kotlin package, a closed type's IID, and any language-specific bridge mapping.
 */
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
annotation class WinRTMetadataType(
    val name: String,
    val kind: Kind,
) {
    enum class Kind { RuntimeClass, Interface, Delegate, Enum, Struct }
}

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class WindowsRuntimeHelperType(
    val helperType: KClass<*>,
)

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class WinRTRuntimeClassName(
    val runtimeClassName: String,
)

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class WinRTAssemblyExportsType(
    val type: KClass<*>,
)

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class WinRTDefaultInterface(
    val type: KClass<*>,
)

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class WinRTDelegateType(
    /** Generic WinRT delegate definition IID before pinterface composition. */
    val genericInterfaceIid: String = "",
    /** Fully-qualified SAM adapter; generic adapters also receive a closed descriptor. */
    val adapterFunction: String = "",
    /** Generated inline adapter for lambda bodies with identity-based equality. */
    val inlineAdapterFunction: String = "",
    /** Closed descriptor property on the generated companion, for compiler-owned capture lowering. */
    val descriptorProperty: String = "",
    /** Prepared factory used by this generated delegate's default handle constructor. */
    val handleFactoryProperty: String = "",
)

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class GeneratedBindableCustomProperty(
    val propertyNames: Array<String> = [],
    val indexerPropertyTypes: Array<KClass<*>> = [],
)

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class GeneratedWinRTExposedType

@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
annotation class WinRTAuthoredRuntimeClass(
    val baseClassName: String = "",
    val interfaceNames: Array<String> = [],
    val overridableInterfaceNames: Array<String> = [],
    val activatableFactoryInterfaceName: String = "",
    val staticFactoryInterfaceNames: Array<String> = [],
)

/** Names the Kotlin property receiving implicit XAML child content. */
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
annotation class WinUIXamlContentProperty(val name: String)

/** Maps WinUI CreateFromStringAttribute.MethodName to a public companion/object factory. */
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
annotation class WinUIXamlCreateFromString(val methodName: String)

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class GeneratedWinRTExposedExternalType(
    val type: KClass<*>,
)

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CONSTRUCTOR, AnnotationTarget.FUNCTION, AnnotationTarget.FIELD)
annotation class DynamicWindowsRuntimeCast(
    val type: KClass<*>,
)

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class WuxMuxProjectedType

@Retention(AnnotationRetention.BINARY)
@Target(
    AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY, AnnotationTarget.CONSTRUCTOR,
    AnnotationTarget.FIELD, AnnotationTarget.FILE, AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.PROPERTY_SETTER,
)
annotation class WinRTSupportedOSPlatform(
    val value: String,
)

@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY, AnnotationTarget.CONSTRUCTOR, AnnotationTarget.FIELD)
@Repeatable
annotation class WinRTContractVersion(
    val contract: String,
    val version: Long,
)

@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY, AnnotationTarget.CONSTRUCTOR, AnnotationTarget.FIELD)
annotation class WinRTVersion(val value: Long)

@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY, AnnotationTarget.CONSTRUCTOR, AnnotationTarget.FIELD)
@RequiresOptIn(
    level = RequiresOptIn.Level.WARNING,
    message = "This Windows Runtime API is marked experimental in WinMD metadata.",
)
annotation class WinRTExperimental

@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
annotation class WinRTAttributeUsage(
    val targets: Long,
    val allowMultiple: Boolean = false,
)

@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY, AnnotationTarget.CONSTRUCTOR, AnnotationTarget.FIELD)
annotation class WinRTDefaultOverload

@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY, AnnotationTarget.CONSTRUCTOR, AnnotationTarget.FIELD)
annotation class WinRTOverload(
    val name: String,
)
