package io.github.composefluent.winrt.runtime

internal object WinRTDelegateAbiMarshaller {
    fun functionSignature(descriptor: WinRTDelegateDescriptor): ComMethodSignature =
        ComMethodSignature(buildList {
            descriptor.parameterKinds.forEachIndexed { index, kind ->
                addAll(abiKindsForParameter(kind, descriptor.parameterStructAdapter(index)))
            }
            if (descriptor.returnKind != WinRTDelegateValueKind.UNIT) add(ComAbiValueKind.Pointer)
        })

    fun decodeArguments(
        parameterKinds: List<WinRTDelegateValueKind>,
        abiArguments: List<Any?>,
    ): List<Any?> {
        require(expectedAbiArgumentCount(parameterKinds) == abiArguments.size) {
            "ABI argument count ${abiArguments.size} must match delegate ABI parameter count ${expectedAbiArgumentCount(parameterKinds)}."
        }

        return decodeArgumentList(parameterKinds, abiArguments) { _, _ -> null }
    }

    fun decodeArguments(
        descriptor: WinRTDelegateDescriptor,
        abiArguments: List<Any?>,
    ): List<Any?> {
        val resultSlots = if (descriptor.returnKind == WinRTDelegateValueKind.UNIT) 0 else 1
        return decodeDeclaredArguments(descriptor, abiArguments, descriptor.functionSignature.explicitParameterKinds.size - resultSlots)
    }

    // The final word of a returning Invoke is its out pointer. The closed descriptor
    // supplies both the full arity and the input layout, including two-word arrays.
    fun decodeInvocationArguments(descriptor: WinRTDelegateDescriptor, rawArguments: List<Any?>): List<Any?> =
        decodeDeclaredArguments(descriptor, rawArguments, descriptor.functionSignature.explicitParameterKinds.size)

    private fun decodeDeclaredArguments(
        descriptor: WinRTDelegateDescriptor,
        abiArguments: List<Any?>,
        expectedSize: Int,
    ): List<Any?> {
        require(abiArguments.size == expectedSize) {
            "ABI argument count ${abiArguments.size} must match delegate ABI parameter count $expectedSize."
        }

        return decodeArgumentList(
            descriptor.parameterKinds,
            abiArguments,
            typeHandleAt = { descriptor.parameterTypeHandles.getOrNull(it) },
        ) { index, _ -> descriptor.parameterStructAdapter(index) }
    }

    internal fun decodeRawWordArgument(
        kind: WinRTDelegateValueKind,
        word: Long,
        adapter: NativeStructAdapter<*>? = null,
    ): Any? =
        decodeArgument(
            kind = kind,
            abiValue = when (kind) {
                WinRTDelegateValueKind.OBJECT,
                WinRTDelegateValueKind.HSTRING,
                WinRTDelegateValueKind.IUNKNOWN,
                WinRTDelegateValueKind.IINSPECTABLE,
                -> RawAddress(word)
                WinRTDelegateValueKind.BOOLEAN,
                WinRTDelegateValueKind.INT8,
                WinRTDelegateValueKind.UINT8,
                -> word.toByte()
                WinRTDelegateValueKind.INT16,
                WinRTDelegateValueKind.UINT16,
                WinRTDelegateValueKind.CHAR16,
                -> word.toShort()
                WinRTDelegateValueKind.INT32,
                WinRTDelegateValueKind.UINT32,
                -> word.toInt()
                WinRTDelegateValueKind.INT64,
                WinRTDelegateValueKind.UINT64,
                -> word
                WinRTDelegateValueKind.FLOAT -> Float.fromBits(word.toInt())
                WinRTDelegateValueKind.DOUBLE -> Double.fromBits(word)
                WinRTDelegateValueKind.UNIT -> Unit
                WinRTDelegateValueKind.GUID,
                WinRTDelegateValueKind.STRUCT,
                WinRTDelegateValueKind.UINT8_ARRAY,
                -> error("Delegate kind $kind does not have a single raw-word callback carrier.")
            },
            adapter = adapter,
        )

    fun encodeArgumentsLease(
        descriptor: WinRTDelegateDescriptor,
        arguments: List<Any?>,
    ): EncodedDelegateArguments {
        require(descriptor.parameterKinds.size == arguments.size) {
            "ABI argument count ${arguments.size} must match delegate parameter count ${descriptor.parameterKinds.size}."
        }
        val cleanup = ArrayList<AutoCloseable>(arguments.size)
        return ComWrappersSupport.withProjectionFailureCleanup({ closeDelegateArguments(cleanup) }) {
            val values = ArrayList<Any?>(descriptor.functionSignature.explicitParameterKinds.size)
            forEachEncodedArgument(descriptor, arguments, cleanup) { values.add(it) }
            EncodedDelegateArguments(values, cleanup)
        }
    }

    // C++/WinRT writes each prepared parameter directly into its ABI call.
    // Only signatures that can create temporaries need an owning cleanup frame.
    inline fun <R> withArgumentWords(
        descriptor: WinRTDelegateDescriptor,
        arguments: List<Any?>,
        hasResultSlot: Boolean,
        crossinline call: (LongArray) -> R,
    ): R {
        try {
            return if (descriptor.mayOwnArguments) {
                val owned = ArrayList<AutoCloseable>(arguments.size)
                AutoCloseable { closeDelegateArguments(owned) }.use {
                    call(encodeArgumentWords(descriptor, arguments, hasResultSlot, owned))
                }
            } else {
                call(encodeArgumentWords(descriptor, arguments, hasResultSlot, null))
            }
        } finally {
            // Keep borrowed wrappers alive through call failure and argument cleanup.
            winRTKeepAlive(arguments)
        }
    }

    private fun encodeArgumentWords(
        descriptor: WinRTDelegateDescriptor,
        arguments: List<Any?>,
        hasResultSlot: Boolean,
        cleanup: MutableList<AutoCloseable>?,
    ): LongArray {
        val kinds = descriptor.functionSignature.explicitParameterKinds
        val words = LongArray(kinds.size)
        var index = 0
        forEachEncodedArgument(descriptor, arguments, cleanup) { value ->
            words[index] = ComAbiWord.fromDynamic(kinds[index], value)
            index++
        }
        val arity = if (hasResultSlot) index + 1 else index
        require(arity == words.size) { "ABI argument count $arity must match COM signature arity ${words.size}." }
        return words
    }

    fun allocateReturnOut(
        kind: WinRTDelegateValueKind,
        scope: NativeScope,
    ): RawAddress =
        when (kind) {
            WinRTDelegateValueKind.UNIT -> PlatformAbi.nullPointer
            WinRTDelegateValueKind.OBJECT,
            WinRTDelegateValueKind.HSTRING,
            WinRTDelegateValueKind.IUNKNOWN,
            WinRTDelegateValueKind.IINSPECTABLE,
            WinRTDelegateValueKind.UINT8_ARRAY,
            -> PlatformAbi.allocatePointerSlot(scope)
            WinRTDelegateValueKind.GUID -> PlatformAbi.allocateBytes(scope, Guid.BYTE_SIZE.toLong())
            WinRTDelegateValueKind.STRUCT -> error("STRUCT return allocation requires a NativeStructAdapter.")

            WinRTDelegateValueKind.BOOLEAN ->
                PlatformAbi.allocateInt8Slot(scope)

            WinRTDelegateValueKind.INT8,
            WinRTDelegateValueKind.UINT8,
            -> PlatformAbi.allocateInt8Slot(scope)

            WinRTDelegateValueKind.INT16,
            WinRTDelegateValueKind.UINT16,
            WinRTDelegateValueKind.CHAR16 ->
                PlatformAbi.allocateBytes(scope, 2)

            WinRTDelegateValueKind.INT32,
            WinRTDelegateValueKind.UINT32,
            -> PlatformAbi.allocateInt32Slot(scope)

            WinRTDelegateValueKind.INT64 ->
                PlatformAbi.allocateInt64Slot(scope)

            WinRTDelegateValueKind.UINT64 ->
                PlatformAbi.allocateInt64Slot(scope)

            WinRTDelegateValueKind.FLOAT ->
                PlatformAbi.allocateBytes(scope, 4)

            WinRTDelegateValueKind.DOUBLE ->
                PlatformAbi.allocateDoubleSlot(scope)
        }

    fun decodeReturnValue(kind: WinRTDelegateValueKind, resultOut: RawAddress): Any? =
        when (kind) {
            WinRTDelegateValueKind.UNIT -> Unit
            // An Invoke result transfers one owned reference. The input decoder
            // deliberately borrows the same ABI shapes.
            WinRTDelegateValueKind.OBJECT -> WinRTObjectMarshaller.fromOwnedAbi(PlatformAbi.readPointer(resultOut))
            WinRTDelegateValueKind.IUNKNOWN,
            WinRTDelegateValueKind.IINSPECTABLE -> {
                val pointer = PlatformAbi.readPointer(resultOut)
                if (PlatformAbi.isNull(pointer)) null
                else if (kind == WinRTDelegateValueKind.IUNKNOWN) {
                    winRTAdoptProjectedInterfaceReference(pointer, IID.IUnknown)
                } else {
                    createReferenceForOwnedInterfaceResult(pointer, IID.IInspectable, createReference = ::InspectableReference)
                }
            }

            WinRTDelegateValueKind.GUID -> PlatformAbi.readGuid(resultOut)
            WinRTDelegateValueKind.STRUCT -> error("STRUCT return decode requires a NativeStructAdapter.")
            WinRTDelegateValueKind.UINT8_ARRAY -> error("UINT8_ARRAY return decode requires array length metadata.")
            WinRTDelegateValueKind.HSTRING -> {
                val handle = PlatformAbi.readPointer(resultOut)
                if (PlatformAbi.isNull(handle)) {
                    null
                } else {
                    consumeOwnedHString(handle)
                }
            }
            else -> checkNotNull(kind.scalarReader).read(resultOut)
        }

    fun allocateReturnOut(
        descriptor: WinRTDelegateDescriptor,
        scope: NativeScope,
    ): RawAddress =
        if (descriptor.returnKind == WinRTDelegateValueKind.STRUCT) {
            PlatformAbi.allocateBytes(scope, descriptor.requireReturnStructAdapter().layout.sizeBytes)
        } else {
            allocateReturnOut(descriptor.returnKind, scope)
        }

    fun decodeReturnValue(descriptor: WinRTDelegateDescriptor, resultOut: RawAddress): Any? =
        if (descriptor.returnKind == WinRTDelegateValueKind.STRUCT) {
            val adapter = descriptor.requireReturnStructAdapter()
            try {
                adapter.readProjected(resultOut)
            } finally {
                adapter.disposeAbi(resultOut)
            }
        } else {
            decodeReturnValue(descriptor.returnKind, resultOut)
        }

    // The call may have written an owned pointer even on HRESULT failure.
    // A struct adapter can dispose only a fully initialized successful result.
    fun discardReturnAfterFailure(
        descriptor: WinRTDelegateDescriptor,
        resultOut: RawAddress,
        initialized: Boolean,
        failure: Throwable,
    ): Nothing = ComWrappersSupport.rethrowAfterProjectionCleanup(failure) {
        when (descriptor.returnKind) {
            WinRTDelegateValueKind.OBJECT,
            WinRTDelegateValueKind.IUNKNOWN,
            WinRTDelegateValueKind.IINSPECTABLE -> disposeComAbi(PlatformAbi.readPointer(resultOut))
            WinRTDelegateValueKind.HSTRING -> NativeStringMarshaller.disposeAbi(PlatformAbi.readPointer(resultOut))
            WinRTDelegateValueKind.STRUCT -> if (initialized) descriptor.requireReturnStructAdapter().disposeAbi(resultOut)
            else -> Unit
        }
    }

    fun writeReturnValue(
        kind: WinRTDelegateValueKind,
        value: Any?,
        resultOut: RawAddress,
    ) {
        when (kind) {
            WinRTDelegateValueKind.UNIT -> Unit
            WinRTDelegateValueKind.OBJECT -> PlatformAbi.writePointer(resultOut, WinRTObjectMarshaller.fromManaged(value))
            WinRTDelegateValueKind.IUNKNOWN -> PlatformAbi.writePointer(resultOut, ownInterfaceResult(value, IID.IUnknown))
            WinRTDelegateValueKind.IINSPECTABLE -> PlatformAbi.writePointer(resultOut, ownInterfaceResult(value, IID.IInspectable))
            WinRTDelegateValueKind.BOOLEAN -> PlatformAbi.writeInt8(resultOut, encodeBoolean(value))
            WinRTDelegateValueKind.INT8 -> PlatformAbi.writeInt8(resultOut, encodeInt8(value))
            WinRTDelegateValueKind.UINT8 -> PlatformAbi.writeInt8(resultOut, encodeUInt8(value))
            WinRTDelegateValueKind.INT16 -> PlatformAbi.writeInt16(resultOut, encodeInt16(value))
            WinRTDelegateValueKind.UINT16 -> PlatformAbi.writeInt16(resultOut, encodeUInt16(value))
            WinRTDelegateValueKind.INT32 -> PlatformAbi.writeInt32(resultOut, encodeInt32(value))
            WinRTDelegateValueKind.UINT32 -> PlatformAbi.writeInt32(resultOut, encodeUInt32(value))
            WinRTDelegateValueKind.INT64 -> PlatformAbi.writeInt64(resultOut, encodeInt64(value))
            WinRTDelegateValueKind.UINT64 -> PlatformAbi.writeInt64(resultOut, encodeUInt64(value))
            WinRTDelegateValueKind.FLOAT -> PlatformAbi.writeFloat(resultOut, encodeFloat(value))
            WinRTDelegateValueKind.DOUBLE -> PlatformAbi.writeDouble(resultOut, encodeDouble(value))
            WinRTDelegateValueKind.CHAR16 -> PlatformAbi.writeInt16(resultOut, encodeChar16(value))
            WinRTDelegateValueKind.GUID -> PlatformAbi.writeGuid(resultOut, encodeGuid(value))
            WinRTDelegateValueKind.STRUCT -> error("STRUCT return write requires a NativeStructAdapter.")
            WinRTDelegateValueKind.UINT8_ARRAY -> error("UINT8_ARRAY return write requires array length metadata.")
            WinRTDelegateValueKind.HSTRING -> PlatformAbi.writePointer(resultOut, encodeHStringValue(value))
        }
    }

    fun writeReturnValue(
        descriptor: WinRTDelegateDescriptor,
        value: Any?,
        resultOut: RawAddress,
    ) {
        if (descriptor.returnKind == WinRTDelegateValueKind.STRUCT) {
            descriptor.requireReturnStructAdapter().writeProjected(value, resultOut)
        } else {
            writeReturnValue(descriptor.returnKind, value, resultOut)
        }
    }

    private fun decodeArgument(kind: WinRTDelegateValueKind, abiValue: Any?, adapter: NativeStructAdapter<*>?): Any? =
        when (kind) {
            WinRTDelegateValueKind.UNIT -> Unit
            WinRTDelegateValueKind.OBJECT -> decodeObject(abiValue)
            WinRTDelegateValueKind.IUNKNOWN -> decodeUnknownReference(abiValue)
            WinRTDelegateValueKind.IINSPECTABLE -> decodeInspectableReference(abiValue)
            WinRTDelegateValueKind.BOOLEAN -> decodeBoolean(abiValue)
            WinRTDelegateValueKind.INT8 -> decodeInt8(abiValue)
            WinRTDelegateValueKind.UINT8 -> decodeUInt8(abiValue)
            WinRTDelegateValueKind.INT16 -> decodeInt16(abiValue)
            WinRTDelegateValueKind.UINT16 -> decodeUInt16(abiValue)
            WinRTDelegateValueKind.INT32 -> decodeInt32(abiValue)
            WinRTDelegateValueKind.UINT32 -> decodeUInt32(abiValue)
            WinRTDelegateValueKind.INT64 -> decodeInt64(abiValue)
            WinRTDelegateValueKind.UINT64 -> decodeUInt64(abiValue)
            WinRTDelegateValueKind.FLOAT -> decodeFloat(abiValue)
            WinRTDelegateValueKind.DOUBLE -> decodeDouble(abiValue)
            WinRTDelegateValueKind.CHAR16 -> decodeChar16(abiValue)
            WinRTDelegateValueKind.GUID -> decodeGuid(abiValue)
            WinRTDelegateValueKind.STRUCT -> decodeStruct(abiValue, adapter)
            WinRTDelegateValueKind.UINT8_ARRAY -> error("UINT8_ARRAY argument decode requires length and data ABI arguments.")
            WinRTDelegateValueKind.HSTRING -> decodeHString(abiValue)
        }

    private fun encodeArgument(
        kind: WinRTDelegateValueKind,
        abiValue: Any?,
        cleanup: MutableList<AutoCloseable>?,
        adapter: NativeStructAdapter<*>?,
    ): Any? =
        when (kind) {
            WinRTDelegateValueKind.UNIT -> error("UNIT is not a valid ABI parameter kind.")
            WinRTDelegateValueKind.OBJECT -> encodeObject(abiValue, cleanup)
            WinRTDelegateValueKind.IUNKNOWN -> encodeUnknownReference(abiValue)
            WinRTDelegateValueKind.IINSPECTABLE -> encodeInspectableReference(abiValue)
            WinRTDelegateValueKind.BOOLEAN -> encodeBoolean(abiValue)
            WinRTDelegateValueKind.INT8 -> encodeInt8(abiValue)
            WinRTDelegateValueKind.UINT8 -> encodeUInt8(abiValue)
            WinRTDelegateValueKind.INT16 -> encodeInt16(abiValue)
            WinRTDelegateValueKind.UINT16 -> encodeUInt16(abiValue)
            WinRTDelegateValueKind.INT32 -> encodeInt32(abiValue)
            WinRTDelegateValueKind.UINT32 -> encodeUInt32(abiValue)
            WinRTDelegateValueKind.INT64 -> encodeInt64(abiValue)
            WinRTDelegateValueKind.UINT64 -> encodeUInt64(abiValue)
            WinRTDelegateValueKind.FLOAT -> encodeFloat(abiValue)
            WinRTDelegateValueKind.DOUBLE -> encodeDouble(abiValue)
            WinRTDelegateValueKind.CHAR16 -> encodeChar16(abiValue)
            WinRTDelegateValueKind.GUID -> encodeGuidArgument(abiValue, cleanup)
            WinRTDelegateValueKind.STRUCT -> encodeStructArgument(abiValue, cleanup, adapter)
            WinRTDelegateValueKind.UINT8_ARRAY -> error("UINT8_ARRAY argument encode requires flattened length and data ABI arguments.")
            WinRTDelegateValueKind.HSTRING -> encodeHStringArgument(abiValue, cleanup)
        }

    private fun decodeObject(abiValue: Any?): Any? = when (abiValue) {
        null -> null
        is ComObjectReference -> WinRTObjectMarshaller.fromAbi(abiValue.pointer.asRawAddress())
        is RawAddress ->
            if (PlatformAbi.isNull(abiValue)) {
                null
            } else {
                WinRTObjectMarshaller.fromAbi(abiValue)
            }
        else -> error("Unsupported ABI object argument: ${abiValue::class.qualifiedName}")
    }

    private fun decodeUnknownReference(abiValue: Any?): IUnknownReference? =
        decodeObjectReference(abiValue)?.let { reference ->
            reference as? IUnknownReference ?: IUnknownReference(reference.pointer)
        }

    private fun decodeInspectableReference(abiValue: Any?): IInspectableReference? =
        decodeUnknownReference(abiValue)?.asInspectable()

    private fun decodeObjectReference(abiValue: Any?): ComObjectReference? = when (abiValue) {
        null -> null
        is ComObjectReference -> abiValue
        is RawAddress ->
            if (PlatformAbi.isNull(abiValue)) {
                null
            } else {
                IUnknownReference(abiValue.asRawComPtr(), preventReleaseOnDispose = true)
            }
        else -> error("Unsupported ABI object reference argument: ${abiValue::class.qualifiedName}")
    }

    private fun decodeBoolean(abiValue: Any?): Boolean = when (abiValue) {
        is Byte -> abiValue.toInt() != 0
        is Int -> abiValue != 0
        else -> error("Unsupported ABI boolean argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun decodeInt8(abiValue: Any?): Byte = when (abiValue) {
        is Byte -> abiValue
        is Int -> abiValue.toByte()
        else -> error("Unsupported ABI int8 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun decodeUInt8(abiValue: Any?): UByte = when (abiValue) {
        is UByte -> abiValue
        is Byte -> abiValue.toUByte()
        is Int -> abiValue.toUByte()
        else -> error("Unsupported ABI uint8 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun decodeInt16(abiValue: Any?): Short = when (abiValue) {
        is Short -> abiValue
        is Int -> abiValue.toShort()
        else -> error("Unsupported ABI int16 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun decodeUInt16(abiValue: Any?): UShort = when (abiValue) {
        is UShort -> abiValue
        is Short -> abiValue.toUShort()
        is Int -> abiValue.toUShort()
        else -> error("Unsupported ABI uint16 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun decodeInt32(abiValue: Any?): Int = when (abiValue) {
        is Int -> abiValue
        is Long -> abiValue.toInt()
        else -> error("Unsupported ABI int32 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun decodeUInt32(abiValue: Any?): UInt = when (abiValue) {
        is UInt -> abiValue
        is Int -> abiValue.toUInt()
        is Long -> abiValue.toInt().toUInt()
        else -> error("Unsupported ABI uint32 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun decodeInt64(abiValue: Any?): Long = when (abiValue) {
        is Long -> abiValue
        is Int -> abiValue.toLong()
        else -> error("Unsupported ABI int64 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun decodeUInt64(abiValue: Any?): ULong = when (abiValue) {
        is ULong -> abiValue
        is Long -> abiValue.toULong()
        is Int -> abiValue.toULong()
        else -> error("Unsupported ABI uint64 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun decodeFloat(abiValue: Any?): Float = when (abiValue) {
        is Float -> abiValue
        is Double -> abiValue.toFloat()
        else -> error("Unsupported ABI float argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun decodeDouble(abiValue: Any?): Double = when (abiValue) {
        is Double -> abiValue
        is Float -> abiValue.toDouble()
        else -> error("Unsupported ABI double argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun decodeChar16(abiValue: Any?): Char = when (abiValue) {
        is Char -> abiValue
        is Short -> abiValue.toInt().toChar()
        is Int -> abiValue.toChar()
        else -> error("Unsupported ABI char16 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun decodeHString(abiValue: Any?): String? = when (abiValue) {
        null -> null
        is String -> abiValue
        is HString -> abiValue.toKString()
        is ReferencedHString -> abiValue.toKString()
        is RawAddress ->
            if (PlatformAbi.isNull(abiValue)) {
                null
            } else {
                HString.fromHandle(abiValue, owner = false).toKString()
            }
        else -> error("Unsupported ABI HSTRING argument: ${abiValue::class.qualifiedName}")
    }

    private fun decodeGuid(abiValue: Any?): Guid = when (abiValue) {
        is Guid -> abiValue
        is RawAddress -> PlatformAbi.readGuid(abiValue)
        else -> error("Unsupported ABI GUID argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun decodeStruct(abiValue: Any?, adapter: NativeStructAdapter<*>?): Any? {
        val source = abiValue as? RawAddress
            ?: error("Unsupported ABI struct argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
        return adapter?.readProjected(source) ?: source
    }

    private fun encodeObject(
        abiValue: Any?,
        cleanup: MutableList<AutoCloseable>? = null,
    ): RawAddress {
        if (cleanup == null) {
            return when (abiValue) {
                null -> PlatformAbi.nullPointer
                is RawAddress -> abiValue
                is RawComPtr -> abiValue.asRawAddress()
                else -> error("Outbound ABI object arguments require an EncodedDelegateArguments lease.")
            }
        }

        val marshaler = WinRTObjectMarshaller.createMarshaler(abiValue)
        cleanup += marshaler
        return marshaler.abi
    }

    // A low-level raw result has already transferred its reference. Managed
    // callback values keep their own reference after the receiver closes its copy.
    private fun ownInterfaceResult(value: Any?, iid: Guid): RawAddress = when (value) {
        null -> RawAddress.Null
        is RawAddress -> value
        is RawComPtr -> value.asRawAddress()
        is ComObjectReference -> value.acquireOwnedInterfaceAbi(iid)
        is IWinRTObject -> value.nativeObject.acquireOwnedInterfaceAbi(iid)
        else -> error("Unsupported outbound ABI interface result: ${value::class.qualifiedName}")
    }

    private fun encodeUnknownReference(abiValue: Any?): RawAddress = when (abiValue) {
        null -> PlatformAbi.nullPointer
        is IUnknownReference -> abiValue.pointer.asRawAddress()
        is IInspectableReference -> abiValue.pointer.asRawAddress()
        is ComObjectReference -> abiValue.pointer.asRawAddress()
        is IWinRTObject -> abiValue.nativeObject.pointer.asRawAddress()
        is RawAddress -> abiValue
        is RawComPtr -> abiValue.asRawAddress()
        else -> error("Unsupported outbound ABI unknown reference argument: ${abiValue::class.qualifiedName}")
    }

    private fun encodeInspectableReference(abiValue: Any?): RawAddress = when (abiValue) {
        null -> PlatformAbi.nullPointer
        is IInspectableReference -> abiValue.pointer.asRawAddress()
        is IUnknownReference -> abiValue.pointer.asRawAddress()
        is ComObjectReference -> abiValue.pointer.asRawAddress()
        is IWinRTObject -> abiValue.nativeObject.pointer.asRawAddress()
        is RawAddress -> abiValue
        is RawComPtr -> abiValue.asRawAddress()
        else -> error("Unsupported outbound ABI inspectable reference argument: ${abiValue::class.qualifiedName}")
    }

    private fun encodeBoolean(abiValue: Any?): Byte = when (abiValue) {
        is Boolean -> if (abiValue) 1.toByte() else 0.toByte()
        is Byte -> abiValue
        is Int -> if (abiValue != 0) 1.toByte() else 0.toByte()
        else -> error("Unsupported outbound ABI boolean argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun encodeInt8(abiValue: Any?): Byte = when (abiValue) {
        is Byte -> abiValue
        is Int -> abiValue.toByte()
        else -> error("Unsupported outbound ABI int8 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun encodeUInt8(abiValue: Any?): Byte = when (abiValue) {
        is UByte -> abiValue.toByte()
        is Byte -> abiValue
        is Int -> abiValue.toByte()
        else -> error("Unsupported outbound ABI uint8 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun encodeInt16(abiValue: Any?): Short = when (abiValue) {
        is Short -> abiValue
        is Int -> abiValue.toShort()
        else -> error("Unsupported outbound ABI int16 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun encodeUInt16(abiValue: Any?): Short = when (abiValue) {
        is UShort -> abiValue.toShort()
        is Short -> abiValue
        is Int -> abiValue.toShort()
        else -> error("Unsupported outbound ABI uint16 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun encodeInt32(abiValue: Any?): Int = when (abiValue) {
        is Int -> abiValue
        is Long -> abiValue.toInt()
        else -> error("Unsupported outbound ABI int32 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun encodeUInt32(abiValue: Any?): Int = when (abiValue) {
        is UInt -> abiValue.toInt()
        is Int -> abiValue
        is Long -> abiValue.toInt()
        else -> error("Unsupported outbound ABI uint32 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun encodeInt64(abiValue: Any?): Long = when (abiValue) {
        is Long -> abiValue
        is Int -> abiValue.toLong()
        else -> error("Unsupported outbound ABI int64 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun encodeUInt64(abiValue: Any?): Long = when (abiValue) {
        is ULong -> abiValue.toLong()
        is Long -> abiValue
        is Int -> abiValue.toLong()
        else -> error("Unsupported outbound ABI uint64 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun encodeFloat(abiValue: Any?): Float = when (abiValue) {
        is Float -> abiValue
        is Double -> abiValue.toFloat()
        else -> error("Unsupported outbound ABI float argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun encodeDouble(abiValue: Any?): Double = when (abiValue) {
        is Double -> abiValue
        is Float -> abiValue.toDouble()
        else -> error("Unsupported outbound ABI double argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun encodeChar16(abiValue: Any?): Short = when (abiValue) {
        is Char -> abiValue.code.toShort()
        is Short -> abiValue
        is Int -> abiValue.toShort()
        else -> error("Unsupported outbound ABI char16 argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun encodeGuid(abiValue: Any?): Guid = when (abiValue) {
        is Guid -> abiValue
        is RawAddress -> PlatformAbi.readGuid(abiValue)
        else -> error("Unsupported outbound ABI GUID value: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun encodeGuidArgument(
        abiValue: Any?,
        cleanup: MutableList<AutoCloseable>?,
    ): RawAddress = when (abiValue) {
        is RawAddress -> abiValue
        else -> {
            check(cleanup != null) {
                "Unsupported outbound ABI GUID argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}"
            }
            val scope = PlatformAbi.confinedScope()
            cleanup += scope
            val destination = PlatformAbi.allocateBytes(scope, Guid.BYTE_SIZE.toLong())
            PlatformAbi.writeGuid(destination, encodeGuid(abiValue))
            destination
        }
    }

    private fun encodeStructArgument(
        abiValue: Any?,
        cleanup: MutableList<AutoCloseable>?,
        adapter: NativeStructAdapter<*>?,
    ): RawAddress = when (abiValue) {
        is RawAddress -> abiValue
        else -> {
            val structAdapter = adapter ?: error("Outbound ABI struct argument requires a NativeStructAdapter.")
            check(cleanup != null) {
                "Unsupported outbound ABI struct argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}"
            }
            val scope = PlatformAbi.confinedScope()
            cleanup += scope
            val destination = PlatformAbi.allocateBytes(scope, structAdapter.layout.sizeBytes)
            val initialized = AutoCloseable {
                try { structAdapter.disposeAbi(destination) } finally { scope.close() }
            }
            structAdapter.writeProjected(abiValue, destination)
            cleanup[cleanup.lastIndex] = initialized
            destination
        }
    }

    private fun encodeHStringArgument(
        abiValue: Any?,
        cleanup: MutableList<AutoCloseable>? = null,
    ): RawAddress = when (abiValue) {
        null -> PlatformAbi.nullPointer
        is RawAddress -> abiValue
        is HString -> abiValue.handle
        is ReferencedHString -> abiValue.handle
        is String -> {
            check(cleanup != null) {
                "Unsupported outbound ABI HSTRING argument: ${abiValue::class.qualifiedName}"
            }
            HString.create(abiValue).also { hstring ->
                cleanup += hstring
            }.handle
        }
        else -> error("Unsupported outbound ABI HSTRING argument: ${abiValue::class.qualifiedName}")
    }

    private fun encodeHStringValue(abiValue: Any?): RawAddress = when (abiValue) {
        null -> PlatformAbi.nullPointer
        is String -> createOwnedHString(abiValue)
        is HString -> createOwnedHString(abiValue.toKString())
        is ReferencedHString -> createOwnedHString(abiValue.toKString())
        is RawAddress -> abiValue
        else -> error("Unsupported outbound ABI HSTRING return value: ${abiValue::class.qualifiedName}")
    }

    private fun abiKindFor(kind: WinRTDelegateValueKind, adapter: NativeStructAdapter<*>?): ComAbiValueKind =
        when (kind) {
            WinRTDelegateValueKind.UNIT -> error("UNIT does not have an ABI layout.")
            WinRTDelegateValueKind.OBJECT,
            WinRTDelegateValueKind.HSTRING,
            WinRTDelegateValueKind.IUNKNOWN,
            WinRTDelegateValueKind.IINSPECTABLE,
            WinRTDelegateValueKind.UINT8_ARRAY,
            -> ComAbiValueKind.Pointer

            WinRTDelegateValueKind.BOOLEAN ->
                ComAbiValueKind.Int8

            WinRTDelegateValueKind.INT8,
            WinRTDelegateValueKind.UINT8,
            -> ComAbiValueKind.Int8

            WinRTDelegateValueKind.INT16,
            WinRTDelegateValueKind.UINT16,
            WinRTDelegateValueKind.CHAR16 ->
                ComAbiValueKind.Int16

            WinRTDelegateValueKind.INT32,
            WinRTDelegateValueKind.UINT32,
            -> ComAbiValueKind.Int32

            WinRTDelegateValueKind.INT64 ->
                ComAbiValueKind.Int64

            WinRTDelegateValueKind.UINT64 ->
                ComAbiValueKind.Int64

            WinRTDelegateValueKind.FLOAT ->
                ComAbiValueKind.Float

            WinRTDelegateValueKind.DOUBLE ->
                ComAbiValueKind.Double

            WinRTDelegateValueKind.GUID ->
                ComAbiValueKind.Struct(NativeAbiLayout.GUID)

            WinRTDelegateValueKind.STRUCT ->
                ComAbiValueKind.Struct((adapter ?: error("STRUCT ABI kind requires a NativeStructAdapter.")).layout.abiLayout)
        }

    private fun abiKindsForParameter(kind: WinRTDelegateValueKind, adapter: NativeStructAdapter<*>?): List<ComAbiValueKind> =
        when (kind) {
            WinRTDelegateValueKind.UINT8_ARRAY -> listOf(ComAbiValueKind.Int32, ComAbiValueKind.Pointer)
            else -> listOf(abiKindFor(kind, adapter))
        }

    private fun expectedAbiArgumentCount(parameterKinds: List<WinRTDelegateValueKind>): Int =
        parameterKinds.sumOf { kind -> if (kind == WinRTDelegateValueKind.UINT8_ARRAY) 2 else 1 }

    private inline fun decodeArgumentList(
        parameterKinds: List<WinRTDelegateValueKind>,
        abiArguments: List<Any?>,
        typeHandleAt: (Int) -> WinRTTypeHandle? = { null },
        adapterAt: (Int, WinRTDelegateValueKind) -> NativeStructAdapter<*>?,
    ): List<Any?> {
        if (parameterKinds.isEmpty()) return emptyList()
        val decoded = ArrayList<Any?>(parameterKinds.size)
        var abiIndex = 0
        parameterKinds.forEachIndexed { parameterIndex, kind ->
            if (kind == WinRTDelegateValueKind.UINT8_ARRAY) {
                decoded.add(decodeUInt8Array(abiArguments[abiIndex], abiArguments[abiIndex + 1]))
                abiIndex += 2
            } else {
                val typeHandle = typeHandleAt(parameterIndex)
                decoded.add(if (typeHandle == null) {
                    decodeArgument(kind, abiArguments[abiIndex], adapterAt(parameterIndex, kind))
                } else {
                    // CsWinRT ComWrappersSupport.GetRuntimeClassForTypeCreation retains the
                    // declared type when selecting the RCW for a borrowed callback argument.
                    val value = abiArguments[abiIndex]
                    val pointer = when (value) {
                        null -> PlatformAbi.nullPointer
                        is RawAddress -> value
                        is RawComPtr -> value.asRawAddress()
                        is ComObjectReference -> value.pointer.asRawAddress()
                        else -> error("Expected a projected delegate parameter pointer.")
                    }
                    ComWrappersSupport.createRcwForComObject(pointer, typeHandle)
                })
                abiIndex += 1
            }
        }
        return decoded
    }

    private inline fun forEachEncodedArgument(
        descriptor: WinRTDelegateDescriptor,
        arguments: List<Any?>,
        cleanup: MutableList<AutoCloseable>?,
        emit: (Any?) -> Unit,
    ) {
        val parameterKinds = descriptor.parameterKinds
        val input = arguments.iterator()
        parameterKinds.forEachIndexed { index, kind ->
            val value = input.next()
            if (kind == WinRTDelegateValueKind.UINT8_ARRAY) {
                withUInt8ArrayArgument(value, checkNotNull(cleanup)) { length, data ->
                    emit(length)
                    emit(data)
                }
            } else {
                emit(encodeArgument(kind, value, cleanup, descriptor.parameterStructAdapter(index)))
            }
        }
    }

    private fun decodeUInt8Array(lengthAbi: Any?, dataAbi: Any?): Array<UByte> {
        val length = decodeInt32(lengthAbi)
        val data = dataAbi as? RawAddress
            ?: error("Unsupported ABI UInt8 array data argument: ${dataAbi?.let { it::class.qualifiedName } ?: "null"}")
        if (PlatformAbi.isNull(data)) return emptyArray()
        require(length >= 0) { "Negative UInt8 array length: $length" }
        return WinRTAbiArray.readUInt8Array(length, data)
    }

    private inline fun withUInt8ArrayArgument(
        value: Any?, cleanup: MutableList<AutoCloseable>, emit: (Int, RawAddress) -> Unit,
    ) {
        val capacity = when (value) {
            null -> 0
            is ByteArray -> value.size
            is Array<*> -> value.size
            else -> error("Unsupported outbound ABI UInt8 array argument: ${value::class.qualifiedName}")
        }
        if (capacity == 0) {
            emit(0, PlatformAbi.nullPointer)
            return
        }
        val array = WinRTAbiArray.allocateInput(capacity, 1, 1)
        cleanup += array
        if (value is ByteArray) {
            copyPackedArrayToAbi(value, array.data)
            emit(capacity, array.data)
        } else {
            // The erased delegate API also accepts heterogeneous arrays. Compact the
            // accepted values into the owned buffer as they are observed.
            var length = 0
            for (element in value as Array<*>) {
                if (element is UByte) {
                    PlatformAbi.writeInt8(PlatformAbi.slice(array.data, length.toLong(), 1L), element.toByte())
                    length++
                }
            }
            emit(length, if (length == 0) PlatformAbi.nullPointer else array.data)
        }
    }
}

private fun WinRTDelegateDescriptor.requireReturnStructAdapter(): NativeStructAdapter<*> =
    returnStructAdapter ?: error("Delegate STRUCT return requires a NativeStructAdapter.")

@Suppress("UNCHECKED_CAST")
private fun NativeStructAdapter<*>.readProjected(source: RawAddress): Any? =
    (this as NativeStructAdapter<Any?>).read(source)

@Suppress("UNCHECKED_CAST")
private fun NativeStructAdapter<*>.writeProjected(value: Any?, destination: RawAddress) {
    (this as NativeStructAdapter<Any?>).write(value, destination)
}

internal class EncodedDelegateArguments(
    val values: List<Any?>,
    private val cleanup: List<AutoCloseable>,
) : AutoCloseable {
    override fun close() {
        closeDelegateArguments(cleanup)
    }
}

private fun closeDelegateArguments(owned: List<AutoCloseable>) {
    when (owned.size) {
        0 -> return
        1 -> owned[0].close()
        else -> closeAllAutoCloseables(owned.asReversed())
    }
}
