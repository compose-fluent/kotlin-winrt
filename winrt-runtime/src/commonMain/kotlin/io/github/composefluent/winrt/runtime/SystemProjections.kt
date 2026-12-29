package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.Instant
import kotlin.time.toDuration

@WindowsRuntimeType("struct(Windows.Foundation.TimeSpan;i8)")
internal object TimeSpanProjection {
    private const val NANOS_PER_TICK: Long = 100L
    private val xamlClock = Regex("^([+-])?(?:(\\d+)\\.)?(\\d+):(\\d{1,2}):(\\d{1,2})(?:\\.(\\d{1,7}))?$")

    // CLR System.ComponentModel.TimeSpanConverter delegates to TimeSpan.Parse.
    // Kotlin has no CLR type converter, and XamlBindingHelper does not parse
    // this mapped struct. Keep the invariant XAML clock format at its owner.
    fun parseXamlLiteral(text: String): Duration {
        val match = requireNotNull(xamlClock.matchEntire(text.trim())) { "Invalid XAML TimeSpan: $text" }
        val sign = if (match.groupValues[1] == "-") -1L else 1L
        val days = match.groupValues[2].ifEmpty { "0" }.toLong()
        val hours = match.groupValues[3].toLong()
        val minutes = match.groupValues[4].toLong()
        val seconds = match.groupValues[5].toLong()
        require(hours <= 23 && minutes <= 59 && seconds <= 59) { "Invalid XAML TimeSpan: $text" }
        val totalSeconds = exactAdd(exactMultiply(exactAdd(exactMultiply(days, 24), hours), 3600),
            exactAdd(exactMultiply(minutes, 60), seconds))
        val fractionTicks = match.groupValues[6].padEnd(7, '0').toLong()
        val ticks = exactAdd(exactMultiply(sign * totalSeconds, 10_000_000), sign * fractionTicks)
        return (ticks / 10_000_000).toDuration(DurationUnit.SECONDS) +
            (ticks % 10_000_000 * NANOS_PER_TICK).toDuration(DurationUnit.NANOSECONDS)
    }

    fun fromAbi(value: Long): Duration =
        exactMultiply(value, NANOS_PER_TICK).toDuration(DurationUnit.NANOSECONDS)

    fun toAbi(value: Duration): Long =
        value.toLong(DurationUnit.NANOSECONDS) / NANOS_PER_TICK

    fun copyTo(value: Duration, destination: RawAddress) {
        PlatformAbi.writeInt64(destination, toAbi(value))
    }
}

@WindowsRuntimeType("struct(Windows.Foundation.DateTime;i8)")
internal object DateTimeProjection {
    private val managedUtcTicksAtNativeZero: Long = 504_911_232_000_000_000L
    private const val TICKS_PER_SECOND: Long = 10_000_000L
    private const val NANOS_PER_TICK: Long = 100L
    private const val EPOCH_ADJUST_SECONDS: Long = 62_135_596_800L

    fun fromAbi(value: Long): Instant {
        val utcTicks = exactAdd(value, managedUtcTicksAtNativeZero)
        val seconds = utcTicks.floorDiv(TICKS_PER_SECOND) - EPOCH_ADJUST_SECONDS
        val nanos = utcTicks.mod(TICKS_PER_SECOND) * NANOS_PER_TICK
        return Instant.fromEpochSeconds(seconds, nanos)
    }

    fun toAbi(value: Instant): Long {
        val utcTicks = exactAdd(
            exactMultiply(exactAdd(value.epochSeconds, EPOCH_ADJUST_SECONDS), TICKS_PER_SECOND),
            value.nanosecondsOfSecond.toLong() / NANOS_PER_TICK,
        )
        return exactSubtract(utcTicks, managedUtcTicksAtNativeZero)
    }

    fun copyTo(value: Instant, destination: RawAddress) {
        PlatformAbi.writeInt64(destination, toAbi(value))
    }
}

@WindowsRuntimeType("struct(Windows.Foundation.HResult;i4)")
internal object ExceptionProjection {
    fun fromAbi(value: Int): Exception = ExceptionHelpers.exceptionFor(HResult(value), "Windows.Foundation.HResult")

    fun toAbi(value: Exception): Int = ExceptionHelpers.getHRForException(value).value
}

/**
 * Public generator-facing facade for the built-in custom ABI mappings mirrored from
 * `.cswinrt/src/WinRT.Runtime/Projections.cs`.
 */
@InternalWinRTApi
object WinRTSystemProjectionMarshalers {
    fun dateTimeFromAbi(source: RawAddress): Instant =
        DateTimeProjection.fromAbi(PlatformAbi.readInt64(source))

    fun dateTimeFromAbiValue(value: Long): Instant =
        DateTimeProjection.fromAbi(value)

    fun dateTimeToAbi(value: Instant): Long =
        DateTimeProjection.toAbi(value)

    fun copyDateTimeTo(
        value: Instant,
        destination: RawAddress,
    ) {
        DateTimeProjection.copyTo(value, destination)
    }

    fun timeSpanFromAbi(source: RawAddress): Duration =
        TimeSpanProjection.fromAbi(PlatformAbi.readInt64(source))

    fun timeSpanFromAbiValue(value: Long): Duration =
        TimeSpanProjection.fromAbi(value)

    fun timeSpanToAbi(value: Duration): Long =
        TimeSpanProjection.toAbi(value)

    fun copyTimeSpanTo(
        value: Duration,
        destination: RawAddress,
    ) {
        TimeSpanProjection.copyTo(value, destination)
    }

    fun hResultFromAbi(source: RawAddress): Exception =
        ExceptionProjection.fromAbi(PlatformAbi.readInt32(source))

    fun hResultFromAbiValue(value: Int): Exception =
        ExceptionProjection.fromAbi(value)

    fun hResultToAbi(value: Exception): Int =
        ExceptionProjection.toAbi(value)

    fun copyHResultTo(
        value: Exception,
        destination: RawAddress,
    ) {
        PlatformAbi.writeInt32(destination, ExceptionProjection.toAbi(value))
    }

    /** Calls a single-input TypeName slot on an already leased receiver. */
    fun putBorrowedTypeName(instance: RawComPtr, slot: Int, value: KClass<*>?) =
        putBorrowedTypeNameForActiveCall(instance, slot, value)

    /** Invokes a TypeName getter on an already leased COM receiver and consumes its owned result. */
    fun getOwnedTypeName(instance: RawComPtr, slot: Int): KClass<*>? =
        readOwnedTypeNameForActiveCall(instance, slot)

    fun typeNameFromAbi(source: RawAddress): KClass<*>? =
        TypeProjection.fromAbi(source)

    /**
     * Borrows Type.Pinnable-style input storage for one generated synchronous ABI call.
     * Close on the acquiring thread in finally; the ABI address and HSTRING must not escape.
     * Owned outputs and array elements continue to use [copyTypeNameTo].
     */
    fun createTypeNameInputMarshaler(value: KClass<*>?): WinRTProjectionMarshaler =
        TypeProjection.createInputMarshaler(value)

    fun copyTypeNameTo(
        value: KClass<*>?,
        destination: RawAddress,
    ) {
        TypeProjection.copyTo(value, destination)
    }

    fun disposeTypeNameAbi(source: RawAddress) {
        TypeProjection.disposeAbi(source)
    }

    /** Consumes a transferred reference, including managed identity hits and failed casts. */
    fun <T : Any> objectFromOwnedAbi(
        pointer: RawAddress,
        typeHandle: WinRTTypeHandle,
        expectedType: KClass<T>,
    ): T? = try {
        objectFromAbi(pointer, typeHandle, expectedType)
    } finally {
        disposeComAbi(pointer)
    }

    /** Borrows a COM argument. A native projection acquires any reference it needs to retain. */
    fun <T : Any> objectFromAbi(
        pointer: RawAddress,
        typeHandle: WinRTTypeHandle,
        expectedType: KClass<T>,
    ): T? {
        if (PlatformAbi.isNull(pointer)) {
            return null
        }
        ComWrappersSupport.findObject(pointer, expectedType)?.let { return it }
        val projected = ComWrappersSupport.createRcwForComObject(pointer, typeHandle)
        if (expectedType.isInstance(projected)) {
            @Suppress("UNCHECKED_CAST")
            return projected as T
        }
        throw WinRTInvalidCastException(
            "Expected projected value assignable to ${expectedType.typeDisplayName()}.",
            KnownHResults.E_NOINTERFACE,
        )
    }

    fun createObjectReference(
        value: Any,
        interfaceId: Guid,
    ): ComObjectReference =
        ComWrappersSupport.createCCWForObject(value, interfaceId)

    fun createObjectReferenceOrNull(
        value: Any?,
        interfaceId: Guid,
    ): ComObjectReference =
        if (value == null) {
            ComObjectReference(PlatformAbi.nullComPtr, interfaceId, preventReleaseOnDispose = true)
        } else {
            createObjectReference(value, interfaceId)
        }
}

internal object CommonWinRTBuiltInProjectionMappings {
    fun register() {
        Projections.registerAbiMapping(
            type = Instant::class,
            projectedTypeName = "Windows.Foundation.DateTime",
            helperType = DateTimeProjection::class,
            signature = "struct(Windows.Foundation.DateTime;i8)",
        )

        Projections.registerAbiMapping(
            type = Duration::class,
            projectedTypeName = "Windows.Foundation.TimeSpan",
            helperType = TimeSpanProjection::class,
            signature = "struct(Windows.Foundation.TimeSpan;i8)",
        )

        Projections.registerAbiMapping(
            type = Exception::class,
            projectedTypeName = "Windows.Foundation.HResult",
            helperType = ExceptionProjection::class,
            signature = "struct(Windows.Foundation.HResult;i4)",
        )

        TypeNameSupport.registerReferenceArrayType(String::class, emptyArray<String>()::class)
        TypeNameSupport.registerReferenceArrayType(Guid::class, emptyArray<Guid>()::class)
        TypeNameSupport.registerReferenceArrayType(Instant::class, emptyArray<Instant>()::class)
        TypeNameSupport.registerReferenceArrayType(Duration::class, emptyArray<Duration>()::class)
        TypeNameSupport.registerReferenceArrayType(Exception::class, emptyArray<Exception>()::class)
        TypeNameSupport.registerReferenceArrayType(Any::class, emptyArray<Any?>()::class)
    }
}

private fun exactAdd(left: Long, right: Long): Long {
    val result = left + right
    if (((left xor result) and (right xor result)) < 0) {
        throw ArithmeticException("long overflow")
    }
    return result
}

private fun exactSubtract(left: Long, right: Long): Long {
    val result = left - right
    if (((left xor right) and (left xor result)) < 0) {
        throw ArithmeticException("long overflow")
    }
    return result
}

private fun exactMultiply(left: Long, right: Long): Long {
    val result = left * right
    if (left != 0L && result / left != right) {
        throw ArithmeticException("long overflow")
    }
    return result
}
