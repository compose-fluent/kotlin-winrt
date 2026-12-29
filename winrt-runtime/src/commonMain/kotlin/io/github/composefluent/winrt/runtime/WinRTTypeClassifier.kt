@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

internal class WinRTIntrinsicType(
    val representativeType: KClass<*>,
    val canonicalRuntimeName: String,
    val signature: WinRTTypeSignature,
    val isTypeNamePrimitive: Boolean = true,
    val xamlLiteralParser: ((String) -> Any)? = null,
    val primitiveArrayType: KClass<*>? = null,
    val boxPrimitiveArray: ((Any) -> Array<*>)? = null,
)

/**
 * Shared intrinsic WinRT type classification corresponding to the primitive/object/string/guid
 * convergence points used by `.cswinrt/src/WinRT.Runtime/TypeNameSupport.cs`,
 * `Projections.cs`, and `GuidGenerator.cs`.
 */
internal object WinRTTypeClassifier {
    private fun intrinsicTypes() =
        arrayOf(
            WinRTIntrinsicType(
                representativeType = Byte::class,
                canonicalRuntimeName = "Int8",
                signature = WinRTTypeSignature.int8(),
                primitiveArrayType = ByteArray::class,
                boxPrimitiveArray = { (it as ByteArray).toTypedArray() },
            ),
            WinRTIntrinsicType(
                representativeType = UByte::class,
                canonicalRuntimeName = "UInt8",
                signature = WinRTTypeSignature.uint8(),
                primitiveArrayType = UByteArray::class,
                boxPrimitiveArray = { (it as UByteArray).toTypedArray() },
            ),
            WinRTIntrinsicType(
                representativeType = Short::class,
                canonicalRuntimeName = "Int16",
                signature = WinRTTypeSignature.int16(),
                primitiveArrayType = ShortArray::class,
                boxPrimitiveArray = { (it as ShortArray).toTypedArray() },
            ),
            WinRTIntrinsicType(
                representativeType = UShort::class,
                canonicalRuntimeName = "UInt16",
                signature = WinRTTypeSignature.uint16(),
                primitiveArrayType = UShortArray::class,
                boxPrimitiveArray = { (it as UShortArray).toTypedArray() },
            ),
            WinRTIntrinsicType(
                representativeType = Int::class,
                canonicalRuntimeName = "Int32",
                signature = WinRTTypeSignature.int32(),
                primitiveArrayType = IntArray::class,
                boxPrimitiveArray = { (it as IntArray).toTypedArray() },
            ),
            WinRTIntrinsicType(
                representativeType = UInt::class,
                canonicalRuntimeName = "UInt32",
                signature = WinRTTypeSignature.uint32(),
                primitiveArrayType = UIntArray::class,
                boxPrimitiveArray = { (it as UIntArray).toTypedArray() },
            ),
            WinRTIntrinsicType(
                representativeType = Long::class,
                canonicalRuntimeName = "Int64",
                signature = WinRTTypeSignature.int64(),
                primitiveArrayType = LongArray::class,
                boxPrimitiveArray = { (it as LongArray).toTypedArray() },
            ),
            WinRTIntrinsicType(
                representativeType = ULong::class,
                canonicalRuntimeName = "UInt64",
                signature = WinRTTypeSignature.uint64(),
                primitiveArrayType = ULongArray::class,
                boxPrimitiveArray = { (it as ULongArray).toTypedArray() },
            ),
            WinRTIntrinsicType(
                representativeType = Boolean::class,
                canonicalRuntimeName = "Boolean",
                signature = WinRTTypeSignature.boolean(),
                primitiveArrayType = BooleanArray::class,
                boxPrimitiveArray = { (it as BooleanArray).toTypedArray() },
            ),
            WinRTIntrinsicType(
                representativeType = Char::class,
                canonicalRuntimeName = "Char16",
                signature = WinRTTypeSignature.char16(),
                primitiveArrayType = CharArray::class,
                boxPrimitiveArray = { (it as CharArray).toTypedArray() },
            ),
            WinRTIntrinsicType(
                representativeType = Float::class,
                canonicalRuntimeName = "Single",
                signature = WinRTTypeSignature.float32(),
                primitiveArrayType = FloatArray::class,
                boxPrimitiveArray = { (it as FloatArray).toTypedArray() },
            ),
            WinRTIntrinsicType(
                representativeType = Double::class,
                canonicalRuntimeName = "Double",
                signature = WinRTTypeSignature.float64(),
                primitiveArrayType = DoubleArray::class,
                boxPrimitiveArray = { (it as DoubleArray).toTypedArray() },
            ),
            WinRTIntrinsicType(
                representativeType = String::class,
                canonicalRuntimeName = "String",
                signature = WinRTTypeSignature.string(),
                isTypeNamePrimitive = false,
            ),
            WinRTIntrinsicType(
                representativeType = Guid::class,
                canonicalRuntimeName = "Guid",
                signature = WinRTTypeSignature.guidValue(),
                isTypeNamePrimitive = false,
            ),
            WinRTIntrinsicType(
                representativeType = Any::class,
                canonicalRuntimeName = "Object",
                signature = WinRTTypeSignature.object_(),
                isTypeNamePrimitive = false,
            ),
            // CsWinRT TypeNameSupport uses the simple name TimeSpan while its
            // ABI signature remains the Windows.Foundation.TimeSpan struct.
            WinRTIntrinsicType(
                representativeType = kotlin.time.Duration::class,
                canonicalRuntimeName = "TimeSpan",
                signature = WinRTTypeSignature.struct("Windows.Foundation.TimeSpan", WinRTTypeSignature.int64()),
                isTypeNamePrimitive = false,
                xamlLiteralParser = TimeSpanProjection::parseXamlLiteral,
            ),
        )

    private val intrinsicTypesByType: Map<KClass<*>, WinRTIntrinsicType>
    private val intrinsicTypesByRuntimeName: Map<String, WinRTIntrinsicType>
    private val intrinsicTypesByPrimitiveArrayType: Map<KClass<*>, WinRTIntrinsicType>

    init {
        val types = intrinsicTypes()
        intrinsicTypesByType = buildMap(intrinsicClassKeyMapInitialCapacity(types.size)) {
            for (type in types) put(type.representativeType, type)
        }
        intrinsicTypesByRuntimeName = buildMap(types.size + 5) {
            for (type in types) put(type.canonicalRuntimeName, type)
            put("Char", getValue("Char16"))
            put("System.Object", getValue("Object"))
            put("Any", getValue("Object"))
            put("Windows.Foundation.TimeSpan", getValue("TimeSpan"))
            put("System.TimeSpan", getValue("TimeSpan"))
        }
        val arrays = types.count { it.primitiveArrayType != null }
        intrinsicTypesByPrimitiveArrayType = buildMap(intrinsicClassKeyMapInitialCapacity(arrays)) {
            for (type in types) type.primitiveArrayType?.let { put(it, type) }
        }
    }

    fun classify(type: KClass<*>): WinRTIntrinsicType? = intrinsicTypesByType[type]

    fun resolve(runtimeName: String): WinRTIntrinsicType? = intrinsicTypesByRuntimeName[runtimeName]

    fun primitiveArrayElementType(arrayType: KClass<*>): KClass<*>? =
        intrinsicTypesByPrimitiveArrayType[arrayType]?.representativeType

    fun arrayElementType(arrayType: KClass<*>): KClass<*>? =
        primitiveArrayElementType(arrayType)

    fun primitiveArrayTypeForElementType(elementType: KClass<*>): KClass<*>? =
        classify(elementType)?.primitiveArrayType

    fun isObjectRuntimeName(runtimeName: String): Boolean =
        resolve(runtimeName)?.representativeType == Any::class

    fun boxPrimitiveArray(value: Any): Array<*>? =
        intrinsicTypesByPrimitiveArrayType[value::class]?.boxPrimitiveArray?.invoke(value)

    fun isIntrinsicScalarOrObjectType(type: KClass<*>): Boolean = classify(type) != null
}
