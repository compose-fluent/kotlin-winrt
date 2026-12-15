package io.github.composefluent.winrt.benchmarks

import benchmarkcomponent.BlittableStruct
import benchmarkcomponent.ClassWithMarshalingRoutines
import benchmarkcomponent.NonBlittable
import benchmarkcomponent.ProvideInt
import benchmarkcomponent.WrappedClass
import io.github.composefluent.winrt.runtime.IWinRTObject
import io.github.composefluent.winrt.runtime.WeakReference
import windows.foundation.EventHandler
import windows.foundation.Uri
import kotlin.time.Duration.Companion.microseconds

private class DelegateInputPerf {
    private val instance = ClassWithMarshalingRoutines()
    private val held = requireNotNull(instance.newIntDelegate)
    private var next = 0

    fun freshCapture(): Int {
        next = (next + 1) and 255
        val value = 1000 + next
        instance.callForInt(ProvideInt { value })
        check(instance.intProperty == value)
        return 1
    }

    fun heldNative(): Int {
        instance.callForInt(held)
        return instance.intProperty
    }

    fun close() {
        try {
            (held as IWinRTObject).nativeObject.close()
        } finally {
            instance.nativeObject.close()
        }
    }
}

private class DelegateResultPerf {
    private val instance = ClassWithMarshalingRoutines()
    private var previous: ProvideInt? = null

    fun observeFresh(): Int = if (instance.newIntDelegate != null) 1 else 0

    fun invokeFresh(): Int = instance.newIntDelegate!!.invoke()

    fun retainFresh(): Int {
        val fresh = instance.newIntDelegate
        val distinct = fresh != null && fresh !== previous
        previous = fresh
        return if (distinct) 1 else 0
    }

    fun verifyRetained() {
        check(previous?.invoke() == 4)
        previous = null
    }
}

private class ReflectionPerf {
    private lateinit var instance: ClassWithMarshalingRoutines
    private lateinit var instanceDictionary: MutableMap<String, WrappedClass?>
    private lateinit var managedObject: ManagedObjectWithInterfaces

    fun setup() {
        instance = ClassWithMarshalingRoutines()
        instanceDictionary = requireNotNull(instance.existingDictionary)
        managedObject = ManagedObjectWithInterfaces()
    }

    fun executeMarshalingForNewKeyValuePair(): Any? = instance.newTypeErasedKeyValuePairObject

    fun executeMarshalingForNewArray(): Any? = instance.newTypeErasedArrayObject

    fun executeMarshalingForNewNullable(): Any? = instance.newTypeErasedNullableObject

    fun executeMarshalingForExistingKeyvaluePair(): Any? = instance.existingTypeErasedKeyValuePairObject

    fun executeMarshalingForExistingArray(): Any? = instance.existingTypeErasedArrayObject

    fun executeMarshalingForExistingNullable(): Any? = instance.existingTypeErasedNullableObject

    fun readExistingNullable(): Int = instance.existingTypeErasedNullableObject as Int

    fun sumExistingArray(): Int {
        val values = instance.existingTypeErasedArrayObject as Array<*>
        var sum = 0
        for (value in values) sum += value as Int
        return sum
    }

    fun executeMarshalingForString(): Any = instance.defaultStringProperty

    fun executeMarshalingForCustomObject(): Any? = instance.newWrappedClassObject

    fun executeMarshalingForDelegate(): Int {
        val y = 1
        instance.callForInt(ProvideInt { y })
        return y
    }

    fun intEventSource() {
        val instance = ClassWithMarshalingRoutines()
        val x = 0
        val y = 1
        var z = 0
        instance.intProperty = x
        instance.callForInt(ProvideInt { y })
        val handler: EventHandler<Int> = { _, value -> z = value }
        instance.intPropertyChanged += handler
        instance.raiseIntChanged()
    }

    fun existingDictionaryLookup(): Int {
        return countExistingDictionaryHits100(instance)
    }

    fun existingDictionaryLookupCached(): Any? {
        val dictionary = requireNotNull(instance.existingDictionary)
        var cache: WrappedClass? = null
        repeat(1_000) { cache = dictionary["a"] }
        return cache
    }

    fun existingDictionaryLookup2(): Any? = instanceDictionary["a"]

    fun existingDictionaryLookup3(): Any? = requireNotNull(instance.existingDictionary)["a"]

    fun getNullableInt(): Int = requireNotNull(instance.nullableInt)

    fun setNullableInt() {
        instance.nullableInt = 4
    }

    fun getNullableBittableStruct(): Any = requireNotNull(instance.nullableBlittableStruct)

    fun setNullableBittableStruct() {
        instance.nullableBlittableStruct = BlittableStruct(2)
    }

    fun getNullableTimeSpan(): Any = requireNotNull(instance.nullableTimeSpan)

    fun setNullableTimeSpan() {
        instance.nullableTimeSpan = 10.microseconds
    }

    fun getNullableNonBittableStruct(): Any = requireNotNull(instance.nullableNonBlittableStruct)

    fun setNullableNonBittableStruct() {
        instance.nullableNonBlittableStruct = NonBlittable(true, "beta")
    }

    fun setNullableDelegate() {
        var z = 0
        val handler: EventHandler<Int> = { _, value -> z = value }
        instance.newTypeErasedNullableObject = handler
    }

    fun setNullableIntDelegate() {
        instance.boxedDelegate = ProvideInt { 4 }
    }

    fun getNullableIntDelegate(): Any? = instance.boxedDelegate as? ProvideInt

    fun getNewIntDelegate(): Any? = instance.newIntDelegate

    fun getExistingIntDelegate(): Any? = instance.existingIntDelegate

    fun createAndIterateList(): String {
        val list = requireNotNull(instance.newList())
        list.add("How")
        list.add("Are")
        list.add("You")
        var sentence = ""
        for (index in list.indices) sentence += list[index]
        return sentence
    }

    fun getUri(): Any? = instance.newUri

    fun setUri() {
        instance.newUri = Uri("https://github.com")
    }

    fun getExistingUri(): Any? = instance.existingUri

    fun getWinRTType(): Any? = instance.newType

    fun setWinRTType() {
        instance.newType = ClassWithMarshalingRoutines::class
    }

    fun setPrimitiveType() {
        instance.newType = Int::class
    }

    fun setNonWinRTType() {
        instance.newType = ReflectionPerf::class
    }

    fun getExistingWinRTType(): Any? = instance.existingType

    fun getWeakReferenceOfManagedObject() {
        instance.getWeakReference(managedObject)
    }

    fun getAndResolveWeakReferenceOfManagedObject(): Any? =
        instance.getAndResolveWeakReference(managedObject)

    fun getWeakReferenceOfNativeObject(): Any = WeakReference(instance)
}

private fun countExistingDictionaryHits100(instance: ClassWithMarshalingRoutines): Int {
    val dictionary = requireNotNull(instance.existingDictionary)
    var count = 0
    repeat(100) {
        if (dictionary["a"] != null) count++
    }
    return count
}

private fun retainExistingDictionaryValues1000(instance: ClassWithMarshalingRoutines): Int {
    val dictionary = requireNotNull(instance.existingDictionary)
    var previous: WrappedClass? = null
    var count = 0
    repeat(1000) { index ->
        val current = dictionary["a"]
        if (current != null && (index == 0 || current === previous)) count++
        previous = current
    }
    return count
}

internal fun reflectionScenarios(): List<BenchmarkScenario> =
    listOf(
        objectScenario("ExecuteMarshalingForNewKeyValuePair") { it.executeMarshalingForNewKeyValuePair() },
        objectScenario("ExecuteMarshalingForNewArray") { it.executeMarshalingForNewArray() },
        objectScenario("ExecuteMarshalingForNewNullable") { it.executeMarshalingForNewNullable() },
        objectScenario("ExecuteMarshalingForExistingKeyvaluePair") { it.executeMarshalingForExistingKeyvaluePair() },
        objectScenario("ExecuteMarshalingForExistingArray") { it.executeMarshalingForExistingArray() },
        objectScenario("ExecuteMarshalingForExistingNullable") { it.executeMarshalingForExistingNullable() },
        objectScenario("ExecuteMarshalingForString") { it.executeMarshalingForString() },
        objectScenario("ExecuteMarshalingForCustomObject") { it.executeMarshalingForCustomObject() },
        intScenario("ExecuteMarshalingForDelegate") { it.executeMarshalingForDelegate() },
        voidScenario("IntEventSource") { it.intEventSource() },
        intScenario("ExistingDictionaryLookup") { it.existingDictionaryLookup() },
        objectScenario("ExistingDictionaryLookupCached") { it.existingDictionaryLookupCached() },
        objectScenario("ExistingDictionaryLookup2") { it.existingDictionaryLookup2() },
        referenceObjectScenario(
            name = "ProjectionValuePerf.TryGetExistingDictionaryValue",
            create = ::ReflectionPerf,
            setup = ReflectionPerf::setup,
            invoke = ReflectionPerf::existingDictionaryLookup2,
        ),
        objectScenario("ExistingDictionaryLookup3") { it.existingDictionaryLookup3() },
        referenceValueScenario(
            name = "ProjectionValuePerf.CountExistingDictionaryHits100",
            create = { ClassWithMarshalingRoutines() },
            invoke = ::countExistingDictionaryHits100, checksum = Int::toLong, expectedSingleChecksum = 100,
        ),
        referenceValueScenario(
            name = "ProjectionValuePerf.RetainExistingDictionaryValues1000",
            create = { ClassWithMarshalingRoutines() },
            invoke = ::retainExistingDictionaryValues1000, checksum = Int::toLong, expectedSingleChecksum = 1000,
        ),
        intScenario("GetNullableInt") { it.getNullableInt() },
        voidScenario("SetNullableInt") { it.setNullableInt() },
        objectScenario("GetNullableBittableStruct") { it.getNullableBittableStruct() },
        voidScenario("SetNullableBittableStruct") { it.setNullableBittableStruct() },
        objectScenario("GetNullableTimeSpan") { it.getNullableTimeSpan() },
        voidScenario("SetNullableTimeSpan") { it.setNullableTimeSpan() },
        objectScenario("GetNullableNonBittableStruct") { it.getNullableNonBittableStruct() },
        voidScenario("SetNullableNonBittableStruct") { it.setNullableNonBittableStruct() },
        voidScenario("SetNullableDelegate") { it.setNullableDelegate() },
        voidScenario("SetNullableIntDelegate") { it.setNullableIntDelegate() },
        objectScenario("GetNullableIntDelegate") { it.getNullableIntDelegate() },
        objectScenario("GetNewIntDelegate") { it.getNewIntDelegate() },
        objectScenario("GetExistingIntDelegate") { it.getExistingIntDelegate() },
        stringScenario("CreateAndIterateList") { it.createAndIterateList() },
        objectScenario("GetUri") { it.getUri() },
        voidScenario("SetUri") { it.setUri() },
        objectScenario("GetExistingUri") { it.getExistingUri() },
        objectScenario("GetWinRTType") { it.getWinRTType() },
        voidScenario("SetWinRTType") { it.setWinRTType() },
        voidScenario("SetPrimitiveType") { it.setPrimitiveType() },
        voidScenario("SetNonWinRTType") { it.setNonWinRTType() },
        objectScenario("GetExistingWinRTType") { it.getExistingWinRTType() },
        voidScenario("GetWeakReferenceOfManagedObject") { it.getWeakReferenceOfManagedObject() },
        objectScenario("GetAndResolveWeakReferenceOfManagedObject") { it.getAndResolveWeakReferenceOfManagedObject() },
        objectScenario("GetWeakReferenceOfNativeObject") { it.getWeakReferenceOfNativeObject() },
        // One operation writes three different boxed types, keeping the per-type cache warm
        // while exercising the path that cannot reuse a single last-type entry.
        referenceVoidScenario(
            name = "ProjectionStressPerf.SetMixedNullableValues",
            create = ::ReflectionPerf,
            setup = ReflectionPerf::setup,
            invoke = {
                it.setNullableInt()
                it.setNullableBittableStruct()
                it.setNullableTimeSpan()
            },
        ),
        referenceValueScenario(
            name = "ProjectionDelegatePerf.PassFreshCapture",
            create = ::DelegateInputPerf,
            invoke = DelegateInputPerf::freshCapture,
            checksum = Int::toLong,
            cleanup = DelegateInputPerf::close,
            expectedSingleChecksum = 1L,
        ),
        referenceValueScenario(
            name = "ProjectionDelegatePerf.PassHeldNative",
            create = ::DelegateInputPerf,
            invoke = DelegateInputPerf::heldNative,
            checksum = Int::toLong,
            cleanup = DelegateInputPerf::close,
            expectedSingleChecksum = 4L,
        ),
        referenceValueScenario(
            name = "ProjectionDelegatePerf.ObserveFreshResult",
            create = ::DelegateResultPerf,
            invoke = DelegateResultPerf::observeFresh,
            checksum = Int::toLong,
            expectedSingleChecksum = 1L,
        ),
        referenceValueScenario(
            name = "ProjectionDelegatePerf.InvokeFreshResult",
            create = ::DelegateResultPerf,
            invoke = DelegateResultPerf::invokeFresh,
            checksum = Int::toLong,
            expectedSingleChecksum = 4L,
        ),
        referenceValueScenario(
            name = "ProjectionDelegatePerf.RetainFreshResult",
            create = ::DelegateResultPerf,
            invoke = DelegateResultPerf::retainFresh,
            checksum = Int::toLong,
            cleanup = DelegateResultPerf::verifyRetained,
            expectedSingleChecksum = 1L,
        ),
        // Unlike the historical object-return cases, every runner consumes the boxed value.
        // The pinned TestWinRT component stores 123 and {0, 42, 1729, -1} respectively.
        referenceValueScenario(
            name = "ProjectionValuePerf.ReadExistingNullable",
            create = ::ReflectionPerf,
            setup = ReflectionPerf::setup,
            invoke = ReflectionPerf::readExistingNullable,
            checksum = Int::toLong,
            expectedSingleChecksum = 123L,
        ),
        referenceValueScenario(
            name = "ProjectionValuePerf.SumExistingArray",
            create = ::ReflectionPerf,
            setup = ReflectionPerf::setup,
            invoke = ReflectionPerf::sumExistingArray,
            checksum = Int::toLong,
            expectedSingleChecksum = 1770L,
        ),
    )

private inline fun objectScenario(method: String, crossinline invoke: (ReflectionPerf) -> Any?): BenchmarkScenario =
    referenceObjectScenario("ReflectionPerf.$method", ::ReflectionPerf, ReflectionPerf::setup, invoke)

private inline fun intScenario(method: String, crossinline invoke: (ReflectionPerf) -> Int): BenchmarkScenario =
    referenceValueScenario("ReflectionPerf.$method", ::ReflectionPerf, ReflectionPerf::setup, invoke, Int::toLong)

private inline fun stringScenario(method: String, crossinline invoke: (ReflectionPerf) -> String): BenchmarkScenario =
    referenceValueScenario(
        name = "ReflectionPerf.$method",
        create = ::ReflectionPerf,
        setup = ReflectionPerf::setup,
        invoke = invoke,
        checksum = { value -> value.length.toLong() },
    )

private inline fun voidScenario(method: String, crossinline invoke: (ReflectionPerf) -> Unit): BenchmarkScenario =
    referenceVoidScenario("ReflectionPerf.$method", ::ReflectionPerf, ReflectionPerf::setup, invoke)
